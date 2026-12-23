package com.dreambody.app;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/** Shown when the person asks Health Connect why this app wants access. */
public class PrivacyActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView text = new TextView(this);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        text.setPadding(pad, pad * 3, pad, pad);
        text.setTextSize(18);
        text.setText("Dream Body reads your steps, sleep, resting heart rate and weight to show them "
                + "in your log. They are stored only on this phone and are not sent anywhere. "
                + "Food photos and their notes are sent to Google Gemini only if you add your own API key.");
        setContentView(text);
    }
}
