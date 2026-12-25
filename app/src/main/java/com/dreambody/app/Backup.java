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
    private static final String NAME = "dream-body-backup.json";

    /**
     * The new copy is written in full before the old one is removed, so an interrupted write
     * never leaves the only backup half written.
     */
    static synchronized void write(Context context, String json) {
        ContentResolver files = context.getContentResolver();
        SharedPreferences prefs = context.getSharedPreferences("backup", Context.MODE_PRIVATE);
        String known = prefs.getString("uri", null);
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, NAME);
        values.put(MediaStore.Downloads.MIME_TYPE, "application/json");
        values.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri made = null;
        try {
            made = files.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (made == null) return;
            if (!put(files, made, json)) {
                files.delete(made, null, null);
                return;
            }
            ContentValues ready = new ContentValues();
            ready.put(MediaStore.Downloads.IS_PENDING, 0);
            files.update(made, ready, null, null);
            prefs.edit().putString("uri", made.toString()).apply();
        } catch (RuntimeException e) {
            Log.w("DreamBody", "Backup not written", e);
            return;
        }
        if (known == null) return;
        try {
            files.delete(Uri.parse(known), null, null);
            // The old name is free again now.
            ContentValues rename = new ContentValues();
            rename.put(MediaStore.Downloads.DISPLAY_NAME, NAME);
            files.update(made, rename, null, null);
        } catch (RuntimeException e) {
            // The person moved or removed the old file: the new copy is still complete.
            Log.w("DreamBody", "Old backup not replaced", e);
        }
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
