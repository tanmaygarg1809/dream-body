package com.dreambody.app;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.health.connect.AggregateRecordsGroupedByPeriodResponse;
import android.health.connect.AggregateRecordsRequest;
import android.health.connect.HealthConnectException;
import android.health.connect.HealthConnectManager;
import android.health.connect.LocalTimeRangeFilter;
import android.health.connect.ReadRecordsRequestUsingFilters;
import android.health.connect.ReadRecordsResponse;
import android.health.connect.TimeInstantRangeFilter;
import android.health.connect.datatypes.ActiveCaloriesBurnedRecord;
import android.health.connect.datatypes.AggregationType;
import android.health.connect.datatypes.BloodGlucoseRecord;
import android.health.connect.datatypes.BloodPressureRecord;
import android.health.connect.datatypes.BodyFatRecord;
import android.health.connect.datatypes.BodyTemperatureRecord;
import android.health.connect.datatypes.DistanceRecord;
import android.health.connect.datatypes.ExerciseSessionRecord;
import android.health.connect.datatypes.FloorsClimbedRecord;
import android.health.connect.datatypes.HeartRateVariabilityRmssdRecord;
import android.health.connect.datatypes.OxygenSaturationRecord;
import android.health.connect.datatypes.RespiratoryRateRecord;
import android.health.connect.datatypes.TotalCaloriesBurnedRecord;
import android.health.connect.datatypes.Vo2MaxRecord;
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
import java.time.Period;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.DoubleSummaryStatistics;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.TreeMap;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/**
 * Reads everything Health Connect will give: all past data when the person has allowed history
 * access, otherwise the last 30 days. All callbacks run on the main thread.
 */
@RequiresApi(34)
final class HealthSync {
    static final String[] PERMISSIONS = {
            "android.permission.health.READ_STEPS",
            "android.permission.health.READ_SLEEP",
            "android.permission.health.READ_RESTING_HEART_RATE",
            "android.permission.health.READ_WEIGHT",
            "android.permission.health.READ_HEART_RATE",
            // Lets the reads above go back further than 30 days.
            "android.permission.health.READ_HEALTH_DATA_HISTORY",
            "android.permission.health.READ_HEART_RATE_VARIABILITY",
            "android.permission.health.READ_OXYGEN_SATURATION",
            "android.permission.health.READ_RESPIRATORY_RATE",
            "android.permission.health.READ_BODY_FAT",
            "android.permission.health.READ_VO2_MAX",
            "android.permission.health.READ_BLOOD_PRESSURE",
            "android.permission.health.READ_BLOOD_GLUCOSE",
            "android.permission.health.READ_BODY_TEMPERATURE",
            "android.permission.health.READ_DISTANCE",
            "android.permission.health.READ_TOTAL_CALORIES_BURNED",
            "android.permission.health.READ_ACTIVE_CALORIES_BURNED",
            "android.permission.health.READ_EXERCISE",
            "android.permission.health.READ_FLOORS_CLIMBED",
    };
    private static final int HISTORY = 5;
    // Names for PERMISSIONS, in the same order, to tell the person what is switched off.
    private static final String[] NAMES = {"steps", "sleep", "resting heart rate", "weight", "heart rate", "past data",
            "heart rate variability", "blood oxygen", "breathing rate", "body fat", "VO2 max", "blood pressure",
            "blood glucose", "body temperature", "distance", "total calories", "active calories", "exercise", "floors"};
    private static final int ALL_YEARS = 10;
    // Stage detail is only kept for about a year, to stay within the app's storage.
    private static final int STAGE_DAYS = 400;

    private final HealthConnectManager manager;
    private final Context context;
    private final Executor main;
    private final Consumer<String> done;
    private final JSONObject days = new JSONObject();
    // Steps, sleep, resting heart rate, weight, today's heart rate and the thirteen extras.
    private int waiting = 18;
    private boolean failed;
    private boolean history;
    // Record types asked for and not yet answered, so a stall can be named.
    private final Set<String> open = new TreeSet<>();
    private static HealthSync running;
    private static Consumer<String> queued;
    private final Handler clock = new Handler(Looper.getMainLooper());
    private final Runnable slow = () -> {
        // Hand over what has arrived. The rest is sent as well if it turns up later.
        deliver(true);
        release(this);
    };
    private static final long PATIENCE_MS = 25_000;
    private final JSONArray denied = new JSONArray();

    static boolean hasAny(Context context) {
        for (int i = 0; i < PERMISSIONS.length; i++) {
            if (i != HISTORY && context.checkSelfPermission(PERMISSIONS[i]) == PackageManager.PERMISSION_GRANTED) return true;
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
        // One read at a time: overlapping ones slow each other down and can hit Health Connect's limits.
        if (running != null) {
            queued = done;
            return;
        }
        HealthSync sync = new HealthSync(manager, context, done);
        running = sync;
        sync.clock.postDelayed(sync.slow, PATIENCE_MS);
        try {
            sync.start(context);
        } catch (RuntimeException e) {
            sync.clock.removeCallbacks(sync.slow);
            running = null;
            done.accept("{\"status\":\"error\"}");
        }
    }

    private HealthSync(HealthConnectManager manager, Context context, Consumer<String> done) {
        this.manager = manager;
        this.context = context.getApplicationContext();
        this.main = context.getMainExecutor();
        this.done = done;
    }

    private void start(Context context) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        history = allowed(context, HISTORY);
        for (int i = 0; i < PERMISSIONS.length; i++) {
            if (!allowed(context, i)) denied.put(NAMES[i]);
        }
        LocalDate first = history ? today.minusYears(ALL_YEARS) : today.minusDays(29);
        Instant start = first.atStartOfDay(zone).toInstant();
        Instant end = today.plusDays(1).atStartOfDay(zone).toInstant();

        if (allowed(context, 4)) {
            heart(today, today.atStartOfDay(zone).toInstant(), end, zone);
        } else finish();

        extras(context, start, end, first, today, zone);

        if (allowed(context, 0)) steps(first, today);
        else finish();

        if (allowed(context, 1)) {
            all(SleepSessionRecord.class, start, end, new ArrayList<>(), -1, list -> sleep(list, today, zone));
        } else finish();

        if (allowed(context, 2)) {
            all(RestingHeartRateRecord.class, start, end, new ArrayList<>(), -1, list -> {
                Map<LocalDate, List<RestingHeartRateRecord>> byDay = new TreeMap<>();
                for (RestingHeartRateRecord r : list) {
                    byDay.computeIfAbsent(date(r.getTime(), zone), k -> new ArrayList<>()).add(r);
                }
                byDay.forEach((date, records) -> {
                    double sum = 0;
                    for (RestingHeartRateRecord r : records) sum += r.getBeatsPerMinute();
                    put(day(date), "rhr", Math.round(sum / records.size()));
                });
            });
        } else finish();

        if (allowed(context, 3)) {
            all(WeightRecord.class, start, end, new ArrayList<>(), -1, list -> {
                list.sort(Comparator.comparing(WeightRecord::getTime));
                // In time order, so the last reading of each day wins.
                for (WeightRecord r : list) {
                    put(day(date(r.getTime(), zone)), "weight",
                            Math.round(r.getWeight().getInGrams() / 100.0) / 10.0);
                }
            });
        } else finish();
    }

    /** Everything else the health app may hold. Each reading is filed under its own day. */
    private void extras(Context c, Instant start, Instant end, LocalDate first, LocalDate today, ZoneId zone) {
        average(c, 6, HeartRateVariabilityRmssdRecord.class, start, end, zone, "hrv",
                r -> r.getTime(), r -> r.getHeartRateVariabilityMillis());
        average(c, 7, OxygenSaturationRecord.class, start, end, zone, "spo2",
                r -> r.getTime(), r -> r.getPercentage().getValue());
        average(c, 8, RespiratoryRateRecord.class, start, end, zone, "resp",
                r -> r.getTime(), r -> r.getRate());
        average(c, 9, BodyFatRecord.class, start, end, zone, "fat",
                r -> r.getTime(), r -> r.getPercentage().getValue());
        average(c, 10, Vo2MaxRecord.class, start, end, zone, "vo2",
                r -> r.getTime(), r -> r.getVo2MillilitersPerMinuteKilogram());
        average(c, 12, BloodGlucoseRecord.class, start, end, zone, "glucose",
                r -> r.getTime(), r -> r.getLevel().getInMillimolesPerLiter());
        average(c, 13, BodyTemperatureRecord.class, start, end, zone, "temp",
                r -> r.getTime(), r -> r.getTemperature().getInCelsius());

        if (allowed(c, 11)) {
            all(BloodPressureRecord.class, start, end, new ArrayList<>(), -1, list -> {
                list.sort(Comparator.comparing(BloodPressureRecord::getTime));
                for (BloodPressureRecord r : list) {
                    put(day(date(r.getTime(), zone)), "bp",
                            Math.round(r.getSystolic().getInMillimetersOfMercury()) + "/"
                                    + Math.round(r.getDiastolic().getInMillimetersOfMercury()));
                }
            });
        } else finish();

        daily(c, 14, DistanceRecord.DISTANCE_TOTAL, first, today, "km", v -> v.getInMeters() / 1000);
        // Health Connect counts energy in small calories.
        daily(c, 15, TotalCaloriesBurnedRecord.ENERGY_TOTAL, first, today, "burn", v -> v.getInCalories() / 1000);
        daily(c, 16, ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL, first, today, "active", v -> v.getInCalories() / 1000);
        daily(c, 18, FloorsClimbedRecord.FLOORS_CLIMBED_TOTAL, first, today, "floors", v -> v);

        if (allowed(c, 17)) {
            all(ExerciseSessionRecord.class, start, end, new ArrayList<>(), -1, list -> {
                for (ExerciseSessionRecord r : list) {
                    JSONObject day = day(date(r.getStartTime(), zone));
                    long minutes = (r.getEndTime().getEpochSecond() - r.getStartTime().getEpochSecond()) / 60;
                    put(day, "exMin", day.optLong("exMin") + minutes);
                    put(day, "exCount", day.optInt("exCount") + 1);
                }
            });
        } else finish();
    }

    /** One number per day: the average of that day's readings, to one decimal place. */
    private <T extends Record> void average(Context c, int permission, Class<T> type, Instant start, Instant end,
                                            ZoneId zone, String key, Function<T, Instant> time,
                                            ToDoubleFunction<T> value) {
        if (!allowed(c, permission)) {
            finish();
            return;
        }
        all(type, start, end, new ArrayList<>(), -1, list -> {
            Map<LocalDate, DoubleSummaryStatistics> byDay = new TreeMap<>();
            for (T r : list) {
                byDay.computeIfAbsent(date(time.apply(r), zone), k -> new DoubleSummaryStatistics())
                        .accept(value.applyAsDouble(r));
            }
            byDay.forEach((date, v) -> put(day(date), key, Math.round(v.getAverage() * 10) / 10.0));
        });
    }

    /** One total per day, de-duplicated by Health Connect across apps. */
    private <T> void daily(Context c, int permission, AggregationType<T> type, LocalDate first, LocalDate today,
                           String key, ToDoubleFunction<T> value) {
        if (!allowed(c, permission)) {
            finish();
            return;
        }
        AggregateRecordsRequest<T> request = new AggregateRecordsRequest.Builder<T>(
                new LocalTimeRangeFilter.Builder()
                        .setStartTime(first.atStartOfDay())
                        .setEndTime(today.plusDays(1).atStartOfDay())
                        .build())
                .addAggregationType(type)
                .build();
        manager.aggregateGroupByPeriod(request, Period.ofDays(1), main,
                new OutcomeReceiver<List<AggregateRecordsGroupedByPeriodResponse<T>>, HealthConnectException>() {
                    @Override
                    public void onResult(List<AggregateRecordsGroupedByPeriodResponse<T>> groups) {
                        for (AggregateRecordsGroupedByPeriodResponse<T> group : groups) {
                            T total = group.get(type);
                            if (total == null) continue;
                            double v = Math.round(value.applyAsDouble(total) * 10) / 10.0;
                            if (v > 0) put(day(group.getStartTime().toLocalDate()), key, v);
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

    /** A night belongs to the day you wake up on. */
    private void sleep(List<SleepSessionRecord> list, LocalDate today, ZoneId zone) {
        Map<LocalDate, List<SleepSessionRecord>> byDay = new TreeMap<>();
        for (SleepSessionRecord s : list) {
            byDay.computeIfAbsent(date(s.getEndTime(), zone), k -> new ArrayList<>()).add(s);
        }
        byDay.forEach((date, all) -> {
            // Two trackers can record the same night. Mixing them counts everything twice, so use one.
            String source = pickSource(all);
            List<SleepSessionRecord> night = new ArrayList<>();
            for (SleepSessionRecord s : all) {
                if (source(s).equals(source)) night.add(s);
            }
            night.sort(Comparator.comparing(SleepSessionRecord::getStartTime));
            long seconds = 0;
            Instant covered = Instant.MIN;
            for (SleepSessionRecord s : night) {
                Instant from = s.getStartTime().isAfter(covered) ? s.getStartTime() : covered;
                if (s.getEndTime().isAfter(from)) {
                    seconds += s.getEndTime().getEpochSecond() - from.getEpochSecond();
                    covered = s.getEndTime();
                }
            }
            // Stages as [minutes, type], in time order, for the sleep bar.
            JSONArray stages = new JSONArray();
            for (SleepSessionRecord s : night) {
                for (SleepSessionRecord.Stage stage : s.getStages()) {
                    long length = stage.getEndTime().getEpochSecond() - stage.getStartTime().getEpochSecond();
                    int type = stage.getType();
                    if (type == 1 || type == 3 || type == 7) seconds -= length;
                    stages.put(new JSONArray().put(Math.round(length / 60.0)).put(type));
                }
            }
            JSONObject day = day(date);
            put(day, "sleepFrom", source);
            put(day, "bed", clock(night.get(0).getStartTime()));
            put(day, "woke", clock(covered));
            if (seconds > 0) put(day, "sleep", Math.round(seconds / 36.0) / 100.0);
            if (stages.length() > 0 && date.isAfter(today.minusDays(STAGE_DAYS))) put(day, "stages", stages);
        });
    }

    /** Latest reading and a short trend for today. */
    private static String source(Record record) {
        return record.getMetadata().getDataOrigin().getPackageName();
    }

    /** The FITTR ring when it covered at least half as much as the longest tracker, else the longest. */
    private static String pickSource(List<SleepSessionRecord> night) {
        Map<String, Long> seconds = new TreeMap<>();
        for (SleepSessionRecord s : night) {
            seconds.merge(source(s), s.getEndTime().getEpochSecond() - s.getStartTime().getEpochSecond(), Long::sum);
        }
        String best = "";
        long longest = 0;
        for (Map.Entry<String, Long> e : seconds.entrySet()) {
            if (e.getValue() > longest) {
                best = e.getKey();
                longest = e.getValue();
            }
        }
        for (Map.Entry<String, Long> e : seconds.entrySet()) {
            if (e.getKey().contains("fittr") && e.getValue() * 2 >= longest) return e.getKey();
        }
        return best;
    }

    private void heart(LocalDate today, Instant start, Instant end, ZoneId zone) {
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
                            JSONObject day = day(today);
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

    private void steps(LocalDate first, LocalDate today) {
        AggregateRecordsRequest<Long> request = new AggregateRecordsRequest.Builder<Long>(
                new LocalTimeRangeFilter.Builder()
                        .setStartTime(first.atStartOfDay())
                        .setEndTime(today.plusDays(1).atStartOfDay())
                        .build())
                .addAggregationType(StepsRecord.STEPS_COUNT_TOTAL)
                .build();
        manager.aggregateGroupByPeriod(request, Period.ofDays(1), main,
                new OutcomeReceiver<List<AggregateRecordsGroupedByPeriodResponse<Long>>, HealthConnectException>() {
                    @Override
                    public void onResult(List<AggregateRecordsGroupedByPeriodResponse<Long>> groups) {
                        for (AggregateRecordsGroupedByPeriodResponse<Long> group : groups) {
                            Long total = group.get(StepsRecord.STEPS_COUNT_TOTAL);
                            if (total != null && total > 0) put(day(group.getStartTime().toLocalDate()), "steps", total);
                        }
                        rawSteps(today);
                    }

                    @Override
                    public void onError(HealthConnectException error) {
                        failed = true;
                        rawSteps(today);
                    }
                });
    }

    /**
     * The daily total above only counts apps on Health Connect's priority list, so a tracker that
     * is not on it shows nothing. For recent days with no total, add up its records directly,
     * taking the one app with the most steps so two trackers are not counted twice.
     */
    private void rawSteps(LocalDate today) {
        ZoneId zone = ZoneId.systemDefault();
        all(StepsRecord.class, today.minusDays(13).atStartOfDay(zone).toInstant(),
                today.plusDays(1).atStartOfDay(zone).toInstant(), new ArrayList<>(), -1, list -> {
            Map<LocalDate, Map<String, Long>> byDay = new TreeMap<>();
            for (StepsRecord r : list) {
                byDay.computeIfAbsent(date(r.getStartTime(), zone), k -> new TreeMap<>())
                        .merge(source(r), r.getCount(), Long::sum);
            }
            byDay.forEach((date, sources) -> {
                long most = 0;
                for (long count : sources.values()) most = Math.max(most, count);
                if (most > 0 && !day(date).has("steps")) put(day(date), "steps", most);
            });
        });
    }

    /** Reads every page of a record type, then hands over the whole list. */
    private <T extends Record> void all(Class<T> type, Instant start, Instant end, List<T> found, long page,
                                        Consumer<List<T>> use) {
        ReadRecordsRequestUsingFilters.Builder<T> builder = new ReadRecordsRequestUsingFilters.Builder<>(type)
                .setTimeRangeFilter(range(start, end))
                .setPageSize(1000);
        if (page != -1) builder.setPageToken(page);
        open.add(type.getSimpleName().replace("Record", ""));
        manager.readRecords(builder.build(), main,
                new OutcomeReceiver<ReadRecordsResponse<T>, HealthConnectException>() {
                    @Override
                    public void onResult(ReadRecordsResponse<T> response) {
                        found.addAll(response.getRecords());
                        long next = response.getNextPageToken();
                        if (next != -1) {
                            all(type, start, end, found, next, use);
                            return;
                        }
                        open.remove(type.getSimpleName().replace("Record", ""));
                        use.accept(found);
                        finish();
                    }

                    @Override
                    public void onError(HealthConnectException error) {
                        failed = true;
                        open.remove(type.getSimpleName().replace("Record", ""));
                        use.accept(found);
                        finish();
                    }
                });
    }

    private JSONObject day(LocalDate date) {
        JSONObject day = days.optJSONObject(date.toString());
        if (day == null) {
            day = new JSONObject();
            put(days, date.toString(), day);
        }
        return day;
    }

    private static LocalDate date(Instant time, ZoneId zone) {
        return time.atZone(zone).toLocalDate();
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
        clock.removeCallbacks(slow);
        deliver(false);
        release(this);
    }

    private static void release(HealthSync sync) {
        if (running != sync) return;
        running = null;
        Consumer<String> next = queued;
        queued = null;
        if (next != null) read(sync.context, next);
    }

    private void deliver(boolean timedOut) {
        JSONObject result = new JSONObject();
        put(result, "status", "ok");
        put(result, "failed", failed);
        if (timedOut) put(result, "waitingFor", String.join(", ", open));
        put(result, "history", history);
        put(result, "denied", denied);
        put(result, "days", days);
        done.accept(result.toString());
    }

    private static String clock(Instant time) {
        ZonedDateTime local = time.atZone(ZoneId.systemDefault());
        return String.format(java.util.Locale.UK, "%02d:%02d", local.getHour(), local.getMinute());
    }
}
