package com.dreambody.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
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
import java.util.ArrayDeque;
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
 * Reads what Health Connect will give, one request at a time: the last 30 days first, so today
 * shows quickly, then older history. Asking for everything at once, or for years of daily totals,
 * can leave Health Connect answering nothing for minutes. All callbacks run on the main thread.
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
    private static final int RECENT_DAYS = 30;
    private boolean failed;
    private boolean history;
    private boolean full;
    // Requests still to make. Each is handed a "done" to call when it has its answer.
    private final ArrayDeque<Task> tasks = new ArrayDeque<>();
    // Names of requests that did not answer in time.
    private final Set<String> open = new TreeSet<>();
    private int turn;
    // Unanswered requests in a row. After three, Health Connect is not going to answer this time.
    private int misses;
    private long shown;
    private static HealthSync running;
    private static Consumer<String> queued;
    private static boolean queuedFull;
    private final Handler clock = new Handler(Looper.getMainLooper());
    private Runnable patience;
    private static final long PATIENCE_MS = 20_000;

    private static final class Task {
        final String name;
        final Consumer<Runnable> run;

        Task(String name, Consumer<Runnable> run) {
            this.name = name;
            this.run = run;
        }
    }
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

    /** full: also re-read older history. It is read anyway until it has come through once. */
    static void read(Context context, boolean full, Consumer<String> done) {
        HealthConnectManager manager = context.getSystemService(HealthConnectManager.class);
        if (manager == null) {
            done.accept("{\"status\":\"error\"}");
            return;
        }
        // One sync at a time: overlapping ones slow each other down and can hit Health Connect's limits.
        if (running != null) {
            queued = done;
            queuedFull |= full;
            return;
        }
        HealthSync sync = new HealthSync(manager, context, done);
        sync.full = full || !sync.prefs().getBoolean("history_read", false);
        running = sync;
        try {
            sync.plan(context);
            sync.shown = SystemClock.elapsedRealtime();
            sync.next();
        } catch (RuntimeException e) {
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

    private SharedPreferences prefs() {
        return context.getSharedPreferences("health", Context.MODE_PRIVATE);
    }

    private void plan(Context context) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        history = allowed(context, HISTORY);
        for (int i = 0; i < PERMISSIONS.length; i++) {
            if (!allowed(context, i)) denied.put(NAMES[i]);
        }
        LocalDate recent = today.minusDays(RECENT_DAYS - 1);
        Instant end = today.plusDays(1).atStartOfDay(zone).toInstant();

        if (allowed(context, 4)) {
            add("today's heart rate", next -> heart(today, today.atStartOfDay(zone).toInstant(), end, zone, next));
        }
        window(context, recent, today.plusDays(1), zone, true);
        if (allowed(context, 0)) add("Steps records", next -> rawSteps(today, next));
        // Show what has arrived before going further back.
        add("showing", next -> {
            deliver(true);
            next.run();
        });
        if (full && history) {
            LocalDate to = recent;
            for (int year = 0; year < ALL_YEARS; year++) {
                LocalDate from = to.minusYears(1);
                window(context, from, to, zone, false);
                to = from;
            }
        }
    }

    /** Requests for one stretch of days: from "first" up to, not including, "until". */
    private void window(Context c, LocalDate first, LocalDate until, ZoneId zone, boolean recent) {
        Instant start = first.atStartOfDay(zone).toInstant();
        Instant end = until.atStartOfDay(zone).toInstant();

        if (allowed(c, 0)) add("Steps", next -> steps(first, until, next));
        if (allowed(c, 1)) {
            add("SleepSession", next -> all(SleepSessionRecord.class, start, end, new ArrayList<>(), -1,
                    list -> sleep(list, LocalDate.now(zone), zone), next));
        }
        if (allowed(c, 2)) {
            add("RestingHeartRate", next -> all(RestingHeartRateRecord.class, start, end, new ArrayList<>(), -1, list -> {
                Map<LocalDate, List<RestingHeartRateRecord>> byDay = new TreeMap<>();
                for (RestingHeartRateRecord r : list) {
                    byDay.computeIfAbsent(date(r.getTime(), zone), k -> new ArrayList<>()).add(r);
                }
                byDay.forEach((date, records) -> {
                    double sum = 0;
                    for (RestingHeartRateRecord r : records) sum += r.getBeatsPerMinute();
                    put(day(date), "rhr", Math.round(sum / records.size()));
                });
            }, next));
        }
        if (allowed(c, 3)) {
            add("Weight", next -> all(WeightRecord.class, start, end, new ArrayList<>(), -1, list -> {
                list.sort(Comparator.comparing(WeightRecord::getTime));
                // In time order, so the last reading of each day wins.
                for (WeightRecord r : list) {
                    put(day(date(r.getTime(), zone)), "weight",
                            Math.round(r.getWeight().getInGrams() / 100.0) / 10.0);
                }
            }, next));
        }
        extras(c, start, end, first, until, zone, recent);
    }

    private void add(String name, Consumer<Runnable> run) {
        tasks.add(new Task(name, run));
    }

    /** Makes the next request, and moves on without it if it takes too long. */
    private void next() {
        if (patience != null) clock.removeCallbacks(patience);
        int mine = ++turn;
        Task task = tasks.poll();
        if (task == null) {
            finishAll();
            return;
        }
        if (SystemClock.elapsedRealtime() - shown > 8_000) deliver(true);
        patience = () -> {
            if (turn != mine) return;
            open.add(task.name);
            if (++misses >= 3) tasks.clear();
            next();
        };
        clock.postDelayed(patience, PATIENCE_MS);
        // Posted, so a long run of quick answers cannot pile up on the stack.
        task.run.accept(() -> clock.post(() -> {
            if (turn != mine) return;
            misses = 0;
            next();
        }));
    }

    private void finishAll() {
        if (full && !failed && open.isEmpty()) prefs().edit().putBoolean("history_read", true).apply();
        deliver(false);
        running = null;
        Consumer<String> waiting = queued;
        boolean again = queuedFull;
        queued = null;
        queuedFull = false;
        if (waiting != null) read(context, again, waiting);
    }

    /** Everything else the health app may hold. Each reading is filed under its own day. */
    private void extras(Context c, Instant start, Instant end, LocalDate first, LocalDate until, ZoneId zone,
                        boolean recent) {
        average(c, 6, "HeartRateVariability", HeartRateVariabilityRmssdRecord.class, start, end, zone, "hrv",
                r -> r.getTime(), r -> r.getHeartRateVariabilityMillis());
        average(c, 7, "OxygenSaturation", OxygenSaturationRecord.class, start, end, zone, "spo2",
                r -> r.getTime(), r -> r.getPercentage().getValue());
        average(c, 8, "RespiratoryRate", RespiratoryRateRecord.class, start, end, zone, "resp",
                r -> r.getTime(), r -> r.getRate());
        average(c, 9, "BodyFat", BodyFatRecord.class, start, end, zone, "fat",
                r -> r.getTime(), r -> r.getPercentage().getValue());
        average(c, 10, "Vo2Max", Vo2MaxRecord.class, start, end, zone, "vo2",
                r -> r.getTime(), r -> r.getVo2MillilitersPerMinuteKilogram());
        average(c, 12, "BloodGlucose", BloodGlucoseRecord.class, start, end, zone, "glucose",
                r -> r.getTime(), r -> r.getLevel().getInMillimolesPerLiter());
        average(c, 13, "BodyTemperature", BodyTemperatureRecord.class, start, end, zone, "temp",
                r -> r.getTime(), r -> r.getTemperature().getInCelsius());

        if (allowed(c, 11)) {
            add("BloodPressure", next -> all(BloodPressureRecord.class, start, end, new ArrayList<>(), -1, list -> {
                list.sort(Comparator.comparing(BloodPressureRecord::getTime));
                for (BloodPressureRecord r : list) {
                    put(day(date(r.getTime(), zone)), "bp",
                            Math.round(r.getSystolic().getInMillimetersOfMercury()) + "/"
                                    + Math.round(r.getDiastolic().getInMillimetersOfMercury()));
                }
            }, next));
        }

        // Daily totals are slow to work out, and Health Connect fills in resting energy even for
        // days nothing was worn, so they are only asked for recent days.
        if (recent) {
            daily(c, 15, "calories burned", TotalCaloriesBurnedRecord.ENERGY_TOTAL, first, until, "burn",
                    // Health Connect counts energy in small calories.
                    v -> v.getInCalories() / 1000);
            daily(c, 16, "active calories", ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL, first, until, "active",
                    v -> v.getInCalories() / 1000);
            daily(c, 14, "distance", DistanceRecord.DISTANCE_TOTAL, first, until, "km", v -> v.getInMeters() / 1000);
            daily(c, 18, "floors", FloorsClimbedRecord.FLOORS_CLIMBED_TOTAL, first, until, "floors", v -> v);
        }

        if (allowed(c, 17)) {
            add("ExerciseSession", next -> all(ExerciseSessionRecord.class, start, end, new ArrayList<>(), -1, list -> {
                // Counted afresh each time, so a repeated read cannot double it.
                Map<LocalDate, long[]> byDay = new TreeMap<>();
                for (ExerciseSessionRecord r : list) {
                    long[] total = byDay.computeIfAbsent(date(r.getStartTime(), zone), k -> new long[2]);
                    total[0] += (r.getEndTime().getEpochSecond() - r.getStartTime().getEpochSecond()) / 60;
                    total[1]++;
                }
                byDay.forEach((date, total) -> {
                    put(day(date), "exMin", total[0]);
                    put(day(date), "exCount", total[1]);
                });
            }, next));
        }
    }

    /** One number per day: the average of that day's readings, to one decimal place. */
    private <T extends Record> void average(Context c, int permission, String name, Class<T> type, Instant start,
                                            Instant end, ZoneId zone, String key, Function<T, Instant> time,
                                            ToDoubleFunction<T> value) {
        if (!allowed(c, permission)) return;
        add(name, next -> all(type, start, end, new ArrayList<>(), -1, list -> {
            Map<LocalDate, DoubleSummaryStatistics> byDay = new TreeMap<>();
            for (T r : list) {
                byDay.computeIfAbsent(date(time.apply(r), zone), k -> new DoubleSummaryStatistics())
                        .accept(value.applyAsDouble(r));
            }
            byDay.forEach((date, v) -> put(day(date), key, Math.round(v.getAverage() * 10) / 10.0));
        }, next));
    }

    /** One total per day, de-duplicated by Health Connect across apps. */
    private <T> void daily(Context c, int permission, String name, AggregationType<T> type, LocalDate first,
                           LocalDate until, String key, ToDoubleFunction<T> value) {
        if (!allowed(c, permission)) return;
        add(name, next -> {
            AggregateRecordsRequest<T> request = new AggregateRecordsRequest.Builder<T>(
                    new LocalTimeRangeFilter.Builder()
                            .setStartTime(first.atStartOfDay())
                            .setEndTime(until.atStartOfDay())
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
                            next.run();
                        }

                        @Override
                        public void onError(HealthConnectException error) {
                            failed = true;
                            next.run();
                        }
                    });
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

    private void heart(LocalDate today, Instant start, Instant end, ZoneId zone, Runnable next) {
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
                        next.run();
                    }

                    @Override
                    public void onError(HealthConnectException error) {
                        failed = true;
                        next.run();
                    }
                });
    }

    private boolean allowed(Context context, int i) {
        return context.checkSelfPermission(PERMISSIONS[i]) == PackageManager.PERMISSION_GRANTED;
    }

    private void steps(LocalDate first, LocalDate until, Runnable next) {
        AggregateRecordsRequest<Long> request = new AggregateRecordsRequest.Builder<Long>(
                new LocalTimeRangeFilter.Builder()
                        .setStartTime(first.atStartOfDay())
                        .setEndTime(until.atStartOfDay())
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
                        next.run();
                    }

                    @Override
                    public void onError(HealthConnectException error) {
                        failed = true;
                        next.run();
                    }
                });
    }

    /**
     * The daily total above only counts apps on Health Connect's priority list, so a tracker that
     * is not on it shows nothing. For recent days with no total, add up its records directly,
     * taking the one app with the most steps so two trackers are not counted twice.
     */
    private void rawSteps(LocalDate today, Runnable next) {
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
        }, next);
    }

    /** Reads every page of a record type, then hands over the whole list. */
    private <T extends Record> void all(Class<T> type, Instant start, Instant end, List<T> found, long page,
                                        Consumer<List<T>> use, Runnable next) {
        ReadRecordsRequestUsingFilters.Builder<T> builder = new ReadRecordsRequestUsingFilters.Builder<>(type)
                .setTimeRangeFilter(range(start, end))
                .setPageSize(1000);
        if (page != -1) builder.setPageToken(page);
        manager.readRecords(builder.build(), main,
                new OutcomeReceiver<ReadRecordsResponse<T>, HealthConnectException>() {
                    @Override
                    public void onResult(ReadRecordsResponse<T> response) {
                        found.addAll(response.getRecords());
                        long token = response.getNextPageToken();
                        if (token != -1) {
                            all(type, start, end, found, token, use, next);
                            return;
                        }
                        use.accept(found);
                        next.run();
                    }

                    @Override
                    public void onError(HealthConnectException error) {
                        failed = true;
                        use.accept(found);
                        next.run();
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

    /** more: further requests are still to come. */
    private void deliver(boolean more) {
        shown = SystemClock.elapsedRealtime();
        JSONObject result = new JSONObject();
        put(result, "status", "ok");
        put(result, "failed", failed);
        put(result, "more", more);
        if (!open.isEmpty()) put(result, "waitingFor", String.join(", ", open));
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
