package com.nicolous.wadelete;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public class SettingsActivity extends Activity {
    private LinearLayout root;

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad * 2, pad, pad);
        scroll.addView(root);
        setContentView(scroll);

        SharedPreferences prefs;
        try {
            // LSPosed makes this readable from inside WhatsApp.
            prefs = getSharedPreferences("settings", Context.MODE_WORLD_READABLE);
        } catch (SecurityException e) {
            label("Enable this module in LSPosed, then open this screen again.");
            return;
        }

        label("WA Delete Hook");
        Switch enabled = toggle("Auto-delete", prefs.getBoolean("enabled", true));
        label("Trigger at the end of a message");
        EditText trigger = input(prefs.getString("trigger", "#d"), InputType.TYPE_CLASS_TEXT);
        label("Default wait after blue tick (seconds, max 3600)");
        EditText delay = input(String.valueOf(prefs.getInt("delay", 10)), InputType.TYPE_CLASS_NUMBER);
        Switch toast = toggle("Show a notice after deleting", prefs.getBoolean("toast", true));

        Button save = new Button(this);
        save.setText("Save");
        root.addView(save);
        label("Per message: #d uses the default, #d30 waits 30 seconds, #d5m 5 minutes, #d1h 1 hour.");

        save.setOnClickListener(v -> {
            String word = trigger.getText().toString().trim();
            if (word.length() < 2) {
                trigger.setError("Use at least 2 characters");
                return;
            }
            int seconds;
            try {
                seconds = Math.min(3600, Integer.parseInt(delay.getText().toString().trim()));
            } catch (NumberFormatException e) {
                delay.setError("Enter a number");
                return;
            }
            prefs.edit().putBoolean("enabled", enabled.isChecked()).putString("trigger", word)
                    .putInt("delay", seconds).putBoolean("toast", toast.isChecked()).apply();
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
        });
    }

    private void label(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(16);
        view.setPadding(0, 24, 0, 8);
        root.addView(view);
    }

    private Switch toggle(String text, boolean on) {
        Switch view = new Switch(this);
        view.setText(text);
        view.setTextSize(16);
        view.setChecked(on);
        view.setPadding(0, 24, 0, 8);
        root.addView(view);
        return view;
    }

    private EditText input(String value, int type) {
        EditText view = new EditText(this);
        view.setInputType(type);
        view.setText(value);
        root.addView(view);
        return view;
    }
}
