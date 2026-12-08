package com.nicolous.wadelete;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public class SettingsActivity extends Activity {
    private static final int BG = 0xFF0B0D10;
    private static final int CARD = 0xFF15181E;
    private static final int FIELD = 0xFF1E222B;
    private static final int TEXT = 0xFFF2F4F7;
    private static final int MUTED = 0xFF8B93A1;
    private static final int ACCENT = 0xFF3DDC97;
    private static final int WARN = 0xFFFFB454;
    private static final int[] PRESETS = {10, 30, 300, 3600};
    private static final String[] PRESET_NAMES = {"10s", "30s", "5m", "1h"};

    private SharedPreferences prefs;
    private Switch enabled, toast;
    private EditText trigger, delay;
    private TextView status, pending, total;
    private final TextView[] chips = new TextView[PRESETS.length];

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFitsSystemWindows(true);
        LinearLayout root = column();
        root.setPadding(dp(20), dp(28), dp(20), dp(28));
        scroll.addView(root);

        root.addView(text("WA Delete", 30, TEXT, true));
        root.addView(text("Delete for everyone after the blue tick", 14, MUTED, false));

        LinearLayout overview = card(root);
        status = text("Checking WhatsApp...", 15, MUTED, true);
        overview.addView(status);
        LinearLayout stats = new LinearLayout(this);
        stats.setPadding(0, dp(14), 0, 0);
        pending = stat(stats, "Pending");
        total = stat(stats, "Deleted");
        overview.addView(stats);

        LinearLayout main = card(root);
        enabled = toggle(main, "Auto-delete", prefs.getBoolean("enabled", true));
        toast = toggle(main, "Notice after deleting", prefs.getBoolean("toast", true));

        LinearLayout rules = card(root);
        rules.addView(text("Trigger", 13, MUTED, false));
        trigger = input(rules, prefs.getString("trigger", "#d"), InputType.TYPE_CLASS_TEXT);
        rules.addView(text("Wait after blue tick, in seconds", 13, MUTED, false));
        delay = input(rules, String.valueOf(prefs.getInt("delay", 10)), InputType.TYPE_CLASS_NUMBER);
        LinearLayout row = new LinearLayout(this);
        for (int i = 0; i < PRESETS.length; i++) {
            final int seconds = PRESETS[i];
            TextView chip = text(PRESET_NAMES[i], 14, TEXT, true);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(0, dp(10), 0, dp(10));
            chip.setOnClickListener(v -> {
                delay.setText(String.valueOf(seconds));
                mark(seconds);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(i == 0 ? 0 : dp(8), 0, 0, 0);
            row.addView(chip, lp);
            chips[i] = chip;
        }
        rules.addView(row);
        mark(prefs.getInt("delay", 10));

        root.addView(button("Save and apply", ACCENT, BG, v -> save()));
        root.addView(button("Cancel pending deletes", CARD, WARN, v -> send(new Intent().putExtra("cancel", true), "Pending deletes cancelled")));

        LinearLayout help = card(root);
        help.addView(text("Per message", 15, TEXT, true));
        help.addView(text("#d  default wait\n#d30  30 seconds\n#d5m  5 minutes\n#d1h  1 hour (up to 24h)", 14, MUTED, false));

        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        send(new Intent(), null);
    }

    private void save() {
        String word = trigger.getText().toString().trim();
        if (word.length() < 2) {
            trigger.setError("Use at least 2 characters");
            return;
        }
        int seconds;
        try {
            seconds = Math.min(86400, Integer.parseInt(delay.getText().toString().trim()));
        } catch (NumberFormatException e) {
            delay.setError("Enter a number");
            return;
        }
        prefs.edit().putBoolean("enabled", enabled.isChecked()).putString("trigger", word)
                .putInt("delay", seconds).putBoolean("toast", toast.isChecked()).apply();
        mark(seconds);
        send(new Intent()
                .putExtra("enabled", enabled.isChecked())
                .putExtra("trigger", word)
                .putExtra("delay", seconds)
                .putExtra("toast", toast.isChecked()), "Applied in WhatsApp");
    }

    /** Sends to the hook inside WhatsApp and shows what it answers. */
    private void send(Intent intent, String done) {
        intent.setAction("com.nicolous.wadelete.CONFIG").setPackage("com.whatsapp")
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        sendOrderedBroadcast(intent, null, new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent i) {
                Bundle reply = getResultExtras(false);
                if (getResultCode() != 1 || reply == null) {
                    status.setText("Not connected. Open WhatsApp, then return here.");
                    status.setTextColor(WARN);
                    pending.setText("-");
                    total.setText("-");
                    if (done != null) Toast.makeText(context, "Not applied", Toast.LENGTH_SHORT).show();
                    return;
                }
                status.setText(reply.getBoolean("restore")
                        ? "Connected to WhatsApp" : "Connected. Restart recovery unavailable.");
                status.setTextColor(reply.getBoolean("restore") ? ACCENT : WARN);
                pending.setText(String.valueOf(reply.getInt("pending")));
                total.setText(String.valueOf(reply.getInt("total")));
                if (done != null) Toast.makeText(context, done, Toast.LENGTH_SHORT).show();
            }
        }, null, 0, null, null);
    }

    private void mark(int seconds) {
        for (int i = 0; i < chips.length; i++) {
            boolean on = PRESETS[i] == seconds;
            chips[i].setBackground(shape(on ? ACCENT : FIELD, 12));
            chips[i].setTextColor(on ? BG : TEXT);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout card = column();
        card.setBackground(shape(CARD, 20));
        card.setPadding(dp(18), dp(18), dp(18), dp(18));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(16);
        parent.addView(card, lp);
        return card;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setLineSpacing(0, 1.2f);
        return t;
    }

    private TextView stat(LinearLayout row, String name) {
        LinearLayout box = column();
        TextView number = text("-", 28, TEXT, true);
        box.addView(number);
        box.addView(text(name, 13, MUTED, false));
        row.addView(box, new LinearLayout.LayoutParams(0, -2, 1));
        return number;
    }

    private Switch toggle(LinearLayout parent, String name, boolean on) {
        Switch s = new Switch(this);
        s.setText(name);
        s.setTextSize(16);
        s.setTextColor(TEXT);
        s.setChecked(on);
        s.setPadding(0, dp(8), 0, dp(8));
        int[][] states = {{android.R.attr.state_checked}, {}};
        s.setThumbTintList(new ColorStateList(states, new int[]{ACCENT, MUTED}));
        s.setTrackTintList(new ColorStateList(states, new int[]{ACCENT, Color.DKGRAY}));
        parent.addView(s, new LinearLayout.LayoutParams(-1, -2));
        return s;
    }

    private EditText input(LinearLayout parent, String value, int type) {
        EditText e = new EditText(this);
        e.setInputType(type);
        e.setText(value);
        e.setTextColor(TEXT);
        e.setBackground(shape(FIELD, 12));
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(8), 0, dp(14));
        parent.addView(e, lp);
        return e;
    }

    private TextView button(String name, int fill, int color, View.OnClickListener click) {
        TextView b = text(name, 16, color, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(shape(fill, 16));
        b.setPadding(0, dp(16), 0, dp(16));
        b.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(14);
        b.setLayoutParams(lp);
        return b;
    }
}
