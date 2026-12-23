package com.dreambody.app;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.core.content.FileProvider;
import androidx.webkit.WebViewAssetLoader;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

public class MainActivity extends Activity {
    private static final int PICK_PHOTO = 1;
    private static final int HEALTH = 2;
    private static final int NOTIFY = 3;
    private ValueCallback<Uri[]> pending;
    private File cameraFile;
    private WebView web;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        cameraFile = new File(getCacheDir(), "meal.jpg");
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false);

        WebViewAssetLoader assets = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return assets.shouldInterceptRequest(request.getUrl());
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (pending != null) pending.onReceiveValue(null);
                pending = callback;
                cameraFile.delete();
                Uri output = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".files", cameraFile);
                Intent camera = new Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                        .putExtra(MediaStore.EXTRA_OUTPUT, output)
                        .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                camera.setClipData(ClipData.newRawUri("photo", output));
                Intent gallery = new Intent(Intent.ACTION_GET_CONTENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("image/*");
                Intent chooser = Intent.createChooser(gallery, "Food photo")
                        .putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{camera});
                startActivityForResult(chooser, PICK_PHOTO);
                return true;
            }
        });
        // Only the bundled page is ever loaded, so only it can call this.
        web.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void connect() {
                runOnUiThread(() -> health(true));
            }

            @JavascriptInterface
            public void sync() {
                runOnUiThread(() -> health(false));
            }

            @JavascriptInterface
            public void remind(int day) {
                runOnUiThread(() -> setReminder(day));
            }

            @JavascriptInterface
            public void askClaude(String text, String image) {
                runOnUiThread(() -> openClaude(text, image));
            }
        }, "Health");
        setContentView(web);
        web.loadUrl("https://appassets.androidplatform.net/assets/index.html");
    }

    /** Hands a question, and optionally a photo, to the Claude app. */
    private void openClaude(String text, String image) {
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("question", text));
        Intent send = new Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, text).setType("text/plain");
        if (!image.isEmpty()) {
            File file = new File(getCacheDir(), "share.jpg");
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(Base64.decode(image, Base64.DEFAULT));
            } catch (IOException e) {
                Toast.makeText(this, "Could not prepare the photo", Toast.LENGTH_LONG).show();
                return;
            }
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", file);
            send.setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            send.setClipData(ClipData.newRawUri("photo", uri));
        }
        try {
            startActivity(new Intent(send).setPackage("com.anthropic.claude"));
        } catch (ActivityNotFoundException e) {
            startActivity(Intent.createChooser(send, "Open with Claude"));
        }
    }

    private void setReminder(int day) {
        Reminder.save(this, day);
        if (day > 0 && Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, NOTIFY);
        }
    }

    /** ask: true when the person tapped the button, so we may show the permission screen. */
    private void health(boolean ask) {
        if (Build.VERSION.SDK_INT < 34) {
            if (ask) send("{\"status\":\"unsupported\"}");
            return;
        }
        if (HealthSync.hasAny(this)) {
            HealthSync.read(this, this::send);
            if (ask && !HealthSync.hasAll(this)) requestPermissions(HealthSync.PERMISSIONS, HEALTH);
        } else if (ask) {
            requestPermissions(HealthSync.PERMISSIONS, HEALTH);
        }
    }

    private void send(String json) {
        web.evaluateJavascript("window.onHealth && window.onHealth(" + json + ")", null);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        if (request != HEALTH || Build.VERSION.SDK_INT < 34) return;
        if (HealthSync.hasAny(this)) HealthSync.read(this, this::send);
        else send("{\"status\":\"denied\"}");
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request != PICK_PHOTO || pending == null) return;
        Uri[] chosen = null;
        if (result == RESULT_OK) {
            if (data != null && data.getData() != null) {
                chosen = new Uri[]{data.getData()};
            } else if (cameraFile.length() > 0) {
                chosen = new Uri[]{FileProvider.getUriForFile(this, getPackageName() + ".files", cameraFile)};
            }
        }
        pending.onReceiveValue(chosen);
        pending = null;
    }
}
