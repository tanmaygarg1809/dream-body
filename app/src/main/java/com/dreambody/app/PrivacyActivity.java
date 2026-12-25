package com.dreambody.app;

import android.app.Activity;
import android.os.Bundle;
import android.widget.ScrollView;
import android.widget.TextView;

/** Shown when the person asks Health Connect why this app wants access. */
public class PrivacyActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView text = new TextView(this);
        ScrollView scroll = new ScrollView(this);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        text.setPadding(pad, pad * 3, pad, pad);
        text.setTextSize(18);
        text.setText("Dream Body reads the health data you allow, such as activity, sleep, heart, "
                + "body and vital readings, to show it in your log. The log is kept on this phone, "
                + "and a copy is saved to Downloads unless you turn that off.\n\n"
                + "Sent to Google Gemini, only when you use these features: food and label photos; "
                + "typed or spoken meals; food names for nutrient estimates; diet preferences and "
                + "allergies for meal plans; and coach questions, with your last 14 days of log, "
                + "health readings and your notes about yourself.\n\n"
                + "Barcode numbers are sent to openfoodfacts.org. If you set up the weekly email, "
                + "your recent log goes to your own Google script, which may use Gemini for comments. "
                + "Progress photos are never sent.");
        scroll.addView(text);
        setContentView(scroll);
    }
}
