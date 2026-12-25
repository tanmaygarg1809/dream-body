package com.dreambody.app;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.graphics.drawable.ColorDrawable;
import android.view.View;
import android.webkit.JavascriptInterface;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning;
import org.json.JSONObject;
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

public class MainActivity extends Activity {
    private static final int PICK_PHOTO = 1;
    private static final int HEALTH = 2;
    private static final int NOTIFY = 3;
    private ValueCallback<Uri[]> pending;
    private File cameraFile;
    private WebView web;
    // A photo that came back after Android had closed and restarted the app.
    private Uri lost;
    private boolean askedNotify;

    /** Matches the phone's status and navigation bars to the page. */
    private void applyTheme(boolean light) {
        int page = light ? 0xFFFFFFFF : 0xFF0F1113;
        web.setBackgroundColor(page);
        getWindow().setBackgroundDrawable(new ColorDrawable(page));
        getWindow().setStatusBarColor(page);
        getWindow().setNavigationBarColor(light ? 0xFFF6F7F9 : 0xFF191C20);
        View root = getWindow().getDecorView();
        int dark = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        int flags = root.getSystemUiVisibility();
        root.setSystemUiVisibility(light ? flags | dark : flags & ~dark);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        cameraFile = new File(getCacheDir(), "meal.jpg");
        web = new WebView(this);
        applyTheme(getPreferences(MODE_PRIVATE).getBoolean("light", false));
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false);

        WebViewAssetLoader assets = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .addPathHandler("/lost/", path -> {
                    try {
                        return lost == null ? null : new WebResourceResponse("image/jpeg", null,
                                getContentResolver().openInputStream(lost));
                    } catch (java.io.IOException | SecurityException e) {
                        return null;
                    }
                })
                .build();
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return assets.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                offerLost();
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (pending != null) pending.onReceiveValue(null);
                pending = callback;
                // Restoring a backup picks a file, not a photo.
                if (String.join(",", params.getAcceptTypes()).contains("json")) {
                    startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT)
                            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK_PHOTO);
                    return true;
                }
                cameraFile.delete();
                Uri output = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".files", cameraFile);
                Intent camera = new Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                        .putExtra(MediaStore.EXTRA_OUTPUT, output)
                        .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                camera.setClipData(ClipData.newRawUri("photo", output));
                // The "Snap food" button asks for the camera only, with no chooser in between.
                if (params.isCaptureEnabled()) {
                    try {
                        startActivityForResult(camera, PICK_PHOTO);
                    } catch (ActivityNotFoundException e) {
                        pending = null;
                        return false;
                    }
                    return true;
                }
                Intent gallery = new Intent(Intent.ACTION_GET_CONTENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("image/*");
                Intent chooser = Intent.createChooser(gallery, "Choose a photo")
                        .putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{camera});
                startActivityForResult(chooser, PICK_PHOTO);
                return true;
            }
        });
        // Only the bundled page is ever loaded, so only it can call this.
        web.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void theme(boolean light) {
                runOnUiThread(() -> {
                    getPreferences(MODE_PRIVATE).edit().putBoolean("light", light).apply();
                    applyTheme(light);
                });
            }

            @JavascriptInterface
            public void scanBarcode() {
                runOnUiThread(() -> scan());
            }

            @JavascriptInterface
            public void dinner(boolean on, String loggedDay) {
                Reminder.dinner(MainActivity.this, on, loggedDay);
                if (on) runOnUiThread(() -> askNotifications());
            }

            @JavascriptInterface
            public void backup(String json) {
                Backup.write(MainActivity.this, json);
            }

            @JavascriptInterface
            public void resetHealth() {
                getSharedPreferences("health", MODE_PRIVATE).edit().clear().apply();
            }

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
            public String takeWater() {
                return WaterWidget.take(MainActivity.this);
            }

            @JavascriptInterface
            public void setWater(String day, int ml, int goal) {
                WaterWidget.set(MainActivity.this, day, ml, goal);
            }

            @JavascriptInterface
            public void resetWater() {
                WaterWidget.reset(MainActivity.this);
            }

            @JavascriptInterface
            public void openHealth() {
                runOnUiThread(() -> healthSettings());
            }

            @JavascriptInterface
            public void addWidget() {
                runOnUiThread(() -> pinWidget());
            }
        }, "Health");
        setContentView(web);
        web.loadUrl("https://appassets.androidplatform.net/assets/index.html");
    }

    /** Google's own barcode screen, so the app needs no camera permission. */
    private void scan() {
        GmsBarcodeScannerOptions options = new GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8,
                        Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E)
                .enableAutoZoom()
                .build();
        GmsBarcodeScanning.getClient(this, options).startScan()
                .addOnSuccessListener(code -> web.evaluateJavascript(
                        "window.onBarcode(" + JSONObject.quote(code.getRawValue()) + ")", null))
                .addOnFailureListener(e -> web.evaluateJavascript(
                        "window.onBarcode(null," + JSONObject.quote(String.valueOf(e.getMessage())) + ")", null));
    }

    /** Health Connect's own screen for this app, where each kind of data can be switched on. */
    private void healthSettings() {
        try {
            startActivity(new Intent("android.health.connect.action.MANAGE_HEALTH_PERMISSIONS")
                    .putExtra(Intent.EXTRA_PACKAGE_NAME, getPackageName()));
        } catch (ActivityNotFoundException | SecurityException e) {
            try {
                startActivity(new Intent("android.health.connect.action.HEALTH_HOME_SETTINGS"));
            } catch (ActivityNotFoundException | SecurityException missing) {
                Toast.makeText(this, "Open Settings and search for Health Connect", Toast.LENGTH_LONG).show();
            }
        }
    }

    private void pinWidget() {
        AppWidgetManager manager = AppWidgetManager.getInstance(this);
        if (manager.isRequestPinAppWidgetSupported()) {
            manager.requestPinAppWidget(new ComponentName(this, WaterWidget.class), null, null);
        } else {
            Toast.makeText(this, "Long-press your home screen, choose Widgets, then Dream Body", Toast.LENGTH_LONG).show();
        }
    }

    /** Copies glasses tapped on the widget into the app's log. */
    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.evaluateJavascript("window.pullWater && window.pullWater()", null);
    }

    private void setReminder(int day) {
        Reminder.save(this, day);
        if (day > 0) askNotifications();
    }

    /** Once per run: either reminder needs this on Android 13 and newer. */
    private void askNotifications() {
        if (!askedNotify && Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            askedNotify = true;
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, NOTIFY);
        }
    }

    private void offerLost() {
        if (lost != null) web.evaluateJavascript("window.onLostPhoto && window.onLostPhoto()", null);
    }

    /** ask: true when the person tapped the button, so we may show the permission screen. */
    private void health(boolean ask) {
        if (Build.VERSION.SDK_INT < 34) {
            if (ask) send("{\"status\":\"unsupported\"}");
            return;
        }
        if (HealthSync.hasAny(this)) {
            HealthSync.read(this, ask, this::send);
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
        if (HealthSync.hasAny(this)) HealthSync.read(this, true, this::send);
        else send("{\"status\":\"denied\"}");
    }

    /** Back closes the open panel or returns to Home before leaving the app. */
    @Override
    public void onBackPressed() {
        web.evaluateJavascript("!!(window.appBack && window.appBack())", handled -> {
            if (!"true".equals(handled)) finish();
        });
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request != PICK_PHOTO) return;
        if (pending == null) {
            // The app was restarted while the camera or gallery was open.
            if (result != RESULT_OK) return;
            if (data != null && data.getData() != null) lost = data.getData();
            else if (cameraFile.length() > 0) {
                lost = FileProvider.getUriForFile(this, getPackageName() + ".files", cameraFile);
            }
            offerLost();
            return;
        }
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
