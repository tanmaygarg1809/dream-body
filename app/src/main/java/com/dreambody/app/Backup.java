package com.dreambody.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** Keeps one copy of the log in Downloads, where it survives removing the app. */
final class Backup {
    static void write(Context context, String json) {
        ContentResolver files = context.getContentResolver();
        SharedPreferences prefs = context.getSharedPreferences("backup", Context.MODE_PRIVATE);
        String known = prefs.getString("uri", null);
        if (known != null && put(files, Uri.parse(known), json)) return;
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, "dream-body-backup.json");
        values.put(MediaStore.Downloads.MIME_TYPE, "application/json");
        Uri made = files.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (made != null && put(files, made, json)) prefs.edit().putString("uri", made.toString()).apply();
    }

    private static boolean put(ContentResolver files, Uri uri, String json) {
        try (OutputStream out = files.openOutputStream(uri, "wt")) {
            if (out == null) return false;
            out.write(json.getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (Exception e) {
            Log.w("DreamBody", "Backup not written", e);
            return false;
        }
    }
}
