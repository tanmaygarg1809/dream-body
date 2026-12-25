package com.dreambody.app;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;

/** Weekly "add your measurements" notification. Each firing schedules the next. */
public class Reminder extends BroadcastReceiver {
    private static final String SHOW = "com.dreambody.app.SHOW_REMINDER";
    private static final String DINNER = "com.dreambody.app.SHOW_DINNER";

    /** day: 0 is off, 1 is Sunday through 7 Saturday. */
    static void save(Context context, int day) {
        context.getSharedPreferences("reminder", Context.MODE_PRIVATE).edit().putInt("day", day).apply();
        schedule(context);
    }

    /** loggedDay: today's date once dinner is logged or the day is finished, else empty. */
    static void dinner(Context context, boolean on, String loggedDay) {
        context.getSharedPreferences("reminder", Context.MODE_PRIVATE).edit()
                .putBoolean("dinner", on).putString("logged", loggedDay).apply();
        scheduleDinner(context);
    }

    private static void scheduleDinner(Context context) {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        PendingIntent fire = PendingIntent.getBroadcast(context, 2,
                new Intent(context, Reminder.class).setAction(DINNER),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        alarms.cancel(fire);
        if (!context.getSharedPreferences("reminder", Context.MODE_PRIVATE).getBoolean("dinner", false)) return;
        ZonedDateTime now = ZonedDateTime.now();
        ZonedDateTime next = now.withHour(20).withMinute(30).withSecond(0).withNano(0);
        if (!next.isAfter(now)) next = next.plusDays(1);
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toInstant().toEpochMilli(), fire);
    }

    private static void notify(Context context, int id, String title, String text) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
                "weekly", "Reminders", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open = PendingIntent.getActivity(context, 0,
                new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        manager.notify(id, new Notification.Builder(context, "weekly")
                .setSmallIcon(R.drawable.icon_notify)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build());
    }

    private static void schedule(Context context) {
        int day = context.getSharedPreferences("reminder", Context.MODE_PRIVATE).getInt("day", 0);
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        PendingIntent fire = PendingIntent.getBroadcast(context, 0,
                new Intent(context, Reminder.class).setAction(SHOW),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        alarms.cancel(fire);
        if (day < 1 || day > 7) return;
        ZonedDateTime now = ZonedDateTime.now();
        DayOfWeek weekday = DayOfWeek.SUNDAY.plus(day - 1);
        ZonedDateTime next = now.with(TemporalAdjusters.nextOrSame(weekday))
                .withHour(10).withMinute(0).withSecond(0).withNano(0);
        if (!next.isAfter(now)) next = next.plusWeeks(1);
        alarms.set(AlarmManager.RTC_WAKEUP, next.toInstant().toEpochMilli(), fire);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (SHOW.equals(intent.getAction())) {
            notify(context, 1, "Weekly check-in", "Add your body measurements in Dream Body.");
        } else if (DINNER.equals(intent.getAction())) {
            String logged = context.getSharedPreferences("reminder", Context.MODE_PRIVATE).getString("logged", "");
            if (!LocalDate.now().toString().equals(logged)) {
                notify(context, 2, "Dinner not logged yet", "Add it now, then tap Finished logging.");
            }
        }
        // Also runs after a restart, app update or clock change, which clear or shift alarms.
        schedule(context);
        scheduleDinner(context);
    }
}
