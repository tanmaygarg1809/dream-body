package com.dreambody.app;

import android.content.Context;
import android.content.pm.PackageManager;
import android.health.connect.AggregateRecordsRequest;
import android.health.connect.AggregateRecordsResponse;
import android.health.connect.HealthConnectException;
import android.health.connect.HealthConnectManager;
import android.health.connect.ReadRecordsRequestUsingFilters;
import android.health.connect.ReadRecordsResponse;
import android.health.connect.TimeInstantRangeFilter;
import android.health.connect.datatypes.HeartRateRecord;
import android.health.connect.datatypes.Record;
import android.health.connect.datatypes.RestingHeartRateRecord;
import android.health.connect.datatypes.SleepSessionRecord;
import android.health.connect.datatypes.StepsRecord;
import android.health.connect.datatypes.WeightRecord;
import android.os.OutcomeReceiver;

import androidx.annotation.RequiresApi;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Reads the last 30 days from Health Connect. All callbacks run on the main thread. */
@RequiresApi(34)
final class HealthSync {
    static final String[] PERMISSIONS = {
            "android.permission.health.READ_STEPS",
            "android.permission.health.READ_SLEEP",
            "android.permission.health.READ_RESTING_HEART_RATE",
            "android.permission.health.READ_WEIGHT",
            "android.permission.health.READ_HEART_RATE",
    };
    private static final int DAYS = 30;

    private final HealthConnectManager manager;
    private final Executor main;
    private final Consumer<String> done;
    private final JSONObject days = new JSONObject();
    // Four reads for each day, plus one for today's heart rate.
    private int waiting = DAYS * 4 + 1;
    private boolean failed;

    static boolean hasAny(Context context) {
        for (String p : PERMISSIONS) {
            if (context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) return true;
        }
        return false;
    }

    static boolean hasAll(Context context) {
        for (String p : PERMISSIONS) {
            if (context.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    static void read(Context context, Consumer<String> done) {
        HealthConnectManager manager = context.getSystemService(HealthConnectManager.class);
        if (manager == null) {
            done.accept("{\"status\":\"error\"}");
            return;
        }
        new HealthSync(manager, context, done).start(context);
    }

    private HealthSync(HealthConnectManager manager, Context context, Consumer<String> done) {
        this.manager = manager;
        this.main = context.getMainExecutor();
        this.done = done;
    }

    private void start(Context context) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        for (int i = 0; i < DAYS; i++) {
            LocalDate date = today.minusDays(i);
            JSONObject day = new JSONObject();
            put(days, date.toString(), day);
            ZonedDateTime midnight = date.atStartOfDay(zone);
            Instant start = midnight.toInstant();
            Instant end = date.plusDays(1).atStartOfDay(zone).toInstant();

            if (i == 0) {
                if (allowed(context, 4)) heart(day, start, end, zone);
                else finish();
            }

            if (allowed(context, 0)) steps(day, start, end);
            else finish();

            // A night belongs to the day you wake up on.
            if (allowed(context, 1)) {
                records(SleepSessionRecord.class, midnight.minusHours(12).toInstant(), end, list -> {
                    list.removeIf(s -> s.getEndTime().isBefore(start) || !s.getEndTime().isBefore(end));
                    list.sort(Comparator.comparing(SleepSessionRecord::getStartTime));
                    long seconds = 0;
                    Instant covered = Instant.MIN;
                    for (SleepSessionRecord s : list) {
                        Instant from = s.getStartTime().isAfter(covered) ? s.getStartTime() : covered;
                        if (s.getEndTime().isAfter(from)) {
                            seconds += s.getEndTime().getEpochSecond() - from.getEpochSecond();
                            covered = s.getEndTime();
                        }
                    }
                    // Stages as [minutes, type], in time order, for the sleep bar.
                    JSONArray stages = new JSONArray();
                    for (SleepSessionRecord s : list) {
                        for (SleepSessionRecord.Stage stage : s.getStages()) {
                            long length = stage.getEndTime().getEpochSecond() - stage.getStartTime().getEpochSecond();
                            int type = stage.getType();
                            if (type == 1 || type == 3 || type == 7) seconds -= length;
                            stages.put(new JSONArray().put(Math.round(length / 60.0)).put(type));
                        }
                    }
                    if (!list.isEmpty()) {
                        put(day, "bed", clock(list.get(0).getStartTime()));
                        put(day, "woke", clock(covered));
                    }
                    if (seconds > 0) put(day, "sleep", Math.round(seconds / 36.0) / 100.0);
                    if (stages.length() > 0) put(day, "stages", stages);
                });
            } else finish();

            if (allowed(context, 2)) {
                records(RestingHeartRateRecord.class, start, end, list -> {
                    if (list.isEmpty()) return;
                    double sum = 0;
                    for (RestingHeartRateRecord r : list) sum += r.getBeatsPerMinute();
                    put(day, "rhr", Math.round(sum / list.size()));
                });
            } else finish();

            if (allowed(context, 3)) {
                records(WeightRecord.class, start, end, list -> {
                    if (list.isEmpty()) return;
                    list.sort(Comparator.comparing(WeightRecord::getTime));
                    double grams = list.get(list.size() - 1).getWeight().getInGrams();
                    put(day, "weight", Math.round(grams / 100.0) / 10.0);
                });
            } else finish();
        }
    }

    /** Latest reading and a short trend for today. Call after the day objects exist. */
    private void heart(JSONObject day, Instant start, Instant end, ZoneId zone) {
        ReadRecordsRequestUsingFilters<HeartRateRecord> request =
                new ReadRecordsRequestUsingFilters.Builder<>(HeartRateRecord.class)
                        .setTimeRangeFilter(range(start, end))
                        .setAscending(false)
                        .build();
        manager.readRecords(request, main,
                new OutcomeReceiver<ReadRecordsResponse<HeartRateRecord>, HealthConnectException>() {
                    @Override
                    public void onResult(ReadRecordsResponse<HeartRateRecord> response) {
                        List<HeartRateRecord.HeartRateSample> samples = new ArrayList<>();
                        for (HeartRateRecord r : response.getRecords()) samples.addAll(r.getSamples());
                        samples.sort(Comparator.comparing(HeartRateRecord.HeartRateSample::getTime));
                        if (!samples.isEmpty()) {
                            HeartRateRecord.HeartRateSample last = samples.get(samples.size() - 1);
                            put(day, "hr", last.getBeatsPerMinute());
                            put(day, "hrAt", DateTimeFormatter.ofPattern("HH:mm").format(last.getTime().atZone(zone)));
                            JSONArray series = new JSONArray();
                            int points = Math.min(24, samples.size());
                            for (int i = 0; i < points; i++) {
                                int at = points == 1 ? 0 : i * (samples.size() - 1) / (points - 1);
                                series.put(samples.get(at).getBeatsPerMinute());
                            }
                            put(day, "hrSeries", series);
                        }
                        finish();
                    }

                    @Override
                    public void onError(HealthConnectException error) {
                        failed = true;
                        finish();
                    }
                });
    }

    private boolean allowed(Context context, int i) {
        return context.checkSelfPermission(PERMISSIONS[i]) == PackageManager.PERMISSION_GRANTED;
    }

    private void steps(JSONObject day, Instant start, Instant end) {
        AggregateRecordsRequest<Long> request = new AggregateRecordsRequest.Builder<Long>(range(start, end))
                .addAggregationType(StepsRecord.STEPS_COUNT_TOTAL)
                .build();
        manager.aggregate(request, main,
                new OutcomeReceiver<AggregateRecordsResponse<Long>, HealthConnectException>() {
                    @Override
                    public void onResult(AggregateRecordsResponse<Long> response) {
                        Long total = response.get(StepsRecord.STEPS_COUNT_TOTAL);
                        if (total != null && total > 0) put(day, "steps", total);
                        finish();
                    }

                    @Override
                    public void onError(HealthConnectException error) {
                        failed = true;
                        finish();
                    }
                });
    }

    private <T extends Record> void records(Class<T> type, Instant start, Instant end, Consumer<List<T>> use) {
        ReadRecordsRequestUsingFilters<T> request = new ReadRecordsRequestUsingFilters.Builder<>(type)
                .setTimeRangeFilter(range(start, end))
                .build();
        manager.readRecords(request, main,
                new OutcomeReceiver<ReadRecordsResponse<T>, HealthConnectException>() {
                    @Override
                    public void onResult(ReadRecordsResponse<T> response) {
                        use.accept(new ArrayList<>(response.getRecords()));
                        finish();
                    }

                    @Override
                    public void onError(HealthConnectException error) {
                        failed = true;
                        finish();
                    }
                });
    }

    private static TimeInstantRangeFilter range(Instant start, Instant end) {
        return new TimeInstantRangeFilter.Builder().setStartTime(start).setEndTime(end).build();
    }

    private static void put(JSONObject target, String key, Object value) {
        try {
            target.put(key, value);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private void finish() {
        if (--waiting > 0) return;
        JSONObject result = new JSONObject();
        put(result, "status", "ok");
        put(result, "failed", failed);
        put(result, "days", days);
        done.accept(result.toString());
    }

    private static String clock(Instant time) {
        ZonedDateTime local = time.atZone(ZoneId.systemDefault());
        return String.format(java.util.Locale.UK, "%02d:%02d", local.getHour(), local.getMinute());
    }
}
