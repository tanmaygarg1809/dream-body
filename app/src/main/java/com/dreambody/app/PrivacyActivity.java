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
        text.setText("Dream Body reads the health data you allow, such as activity, sleep, heart, "
                + "body and vital readings, to show it in your log. They are stored on this phone. "
                + "If you use the AI coach, your recent log is sent to Google Gemini. If you set up the weekly email, "
                + "it is sent to your own Google script. Food photos go to Google Gemini when you ask for an estimate.");
        setContentView(text);
    }
}
