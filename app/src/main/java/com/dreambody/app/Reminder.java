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
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;

/** Weekly "add your measurements" notification. Each firing schedules the next. */
public class Reminder extends BroadcastReceiver {
    private static final String SHOW = "com.dreambody.app.SHOW_REMINDER";

    /** day: 0 is off, 1 is Sunday through 7 Saturday. */
    static void save(Context context, int day) {
        context.getSharedPreferences("reminder", Context.MODE_PRIVATE).edit().putInt("day", day).apply();
        schedule(context);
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
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(
                    "weekly", "Weekly check-in", NotificationManager.IMPORTANCE_DEFAULT));
            PendingIntent open = PendingIntent.getActivity(context, 0,
                    new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
            manager.notify(1, new Notification.Builder(context, "weekly")
                    .setSmallIcon(R.drawable.icon_notify)
                    .setContentTitle("Weekly check-in")
                    .setContentText("Add your body measurements in Dream Body.")
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build());
        }
        // Also runs after a restart, app update or clock change, which clear or shift alarms.
        schedule(context);
    }
}
