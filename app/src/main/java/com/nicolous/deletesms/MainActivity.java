package com.nicolous.deletesms;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad * 2, pad, pad);
        TextView text = new TextView(this);
        text.setTextSize(16);
        text.setText("1. Turn on Delete-sms in Accessibility.\n\n"
                + "2. In WhatsApp, end a message with #d\n\n"
                + "3. Keep that chat open. After the blue tick it is deleted for everyone.\n\n"
                + "WhatsApp must be in English. Turn the service off to stop.");
        Button open = new Button(this);
        open.setText("Open Accessibility settings");
        open.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        root.addView(text);
        root.addView(open);
        setContentView(root);
    }
}
