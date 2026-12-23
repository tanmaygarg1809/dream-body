package com.dreambody.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.RemoteViews;

import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalDate;
import java.util.Locale;

/**
 * Home screen water counter. "total_date" is what the widget shows; "pending_date" holds taps
 * that the app has not yet copied into its own log.
 */
public class WaterWidget extends AppWidgetProvider {
    private static final String ADD = "com.dreambody.app.WATER_ADD";
    private static final String REMOVE = "com.dreambody.app.WATER_REMOVE";
    private static final int GLASS = 250;

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("water", Context.MODE_PRIVATE);
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        String action = intent.getAction();
        if (ADD.equals(action)) tap(c, GLASS);
        else if (REMOVE.equals(action)) tap(c, -GLASS);
        else super.onReceive(c, intent);
    }

    @Override
    public void onUpdate(Context c, AppWidgetManager manager, int[] ids) {
        draw(c);
    }

    private static synchronized void tap(Context c, int ml) {
        String day = LocalDate.now().toString();
        SharedPreferences p = prefs(c);
        int total = p.getInt("total_" + day, 0);
        int change = Math.max(ml, -total);
        p.edit().putInt("total_" + day, total + change)
                .putInt("pending_" + day, p.getInt("pending_" + day, 0) + change)
                .apply();
        draw(c);
    }

    /** Hands the waiting taps to the app, as {"2026-12-24": 500}, and forgets them. */
    static synchronized String take(Context c) {
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor edit = p.edit();
        JSONObject out = new JSONObject();
        for (String key : p.getAll().keySet()) {
            if (!key.startsWith("pending_")) continue;
            try {
                out.put(key.substring(8), p.getInt(key, 0));
            } catch (JSONException ignored) {
                continue;
            }
            edit.remove(key);
        }
        edit.apply();
        return out.toString();
    }

    /** Forgets every glass, when the person starts again. */
    static synchronized void reset(Context c) {
        prefs(c).edit().clear().apply();
        draw(c);
    }

    /** The app's figure for a day, so the widget matches what the app shows. */
    static synchronized void set(Context c, String day, int ml, int goal) {
        SharedPreferences p = prefs(c);
        p.edit().putInt("total_" + day, Math.max(0, ml + p.getInt("pending_" + day, 0)))
                .putInt("goal", goal)
                .apply();
        draw(c);
    }

    private static PendingIntent action(Context c, String name) {
        return PendingIntent.getBroadcast(c, 0, new Intent(c, WaterWidget.class).setAction(name),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static void draw(Context c) {
        SharedPreferences p = prefs(c);
        RemoteViews view = new RemoteViews(c.getPackageName(), R.layout.widget_water);
        view.setTextViewText(R.id.amount, String.format(Locale.UK, "%.2f / %.1f L",
                p.getInt("total_" + LocalDate.now(), 0) / 1000f, p.getInt("goal", 2500) / 1000f));
        view.setOnClickPendingIntent(R.id.add, action(c, ADD));
        view.setOnClickPendingIntent(R.id.remove, action(c, REMOVE));
        view.setOnClickPendingIntent(R.id.info, PendingIntent.getActivity(c, 0,
                new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE));
        AppWidgetManager.getInstance(c).updateAppWidget(new ComponentName(c, WaterWidget.class), view);
    }
}
