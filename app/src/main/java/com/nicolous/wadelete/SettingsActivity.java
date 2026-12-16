package com.nicolous.wadelete;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.ContactsContract;
import java.util.ArrayList;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public class SettingsActivity extends Activity {
    private static final int BG = 0xFF101112;
    private static final int CARD = 0xFF191A1C;
    private static final int FIELD = 0xFF222326;
    private static final int SELECTED = 0xFF2E3033;
    private static final int LINE = 0x14ECEDEE;
    private static final int TEXT = 0xFFECEDEE;
    private static final int SECONDARY = 0xFFB4B7BC;
    private static final int MUTED = 0xFF868A91;
    private static final int TICK = 0xFF53BDEB;
    private static final int WARN = 0xFFD9A45B;
    private static final int[] PRESETS = {10, 30, 300, 3600};
    private static final String[] PRESET_NAMES = {"10s", "30s", "5m", "1h"};

    private SharedPreferences prefs;
    private Switch enabled, toast, media, groups;
    private LinearLayout historyList;
    private EditText trigger, delay;
    private TextView status, pending, total, delayLabel;
    private LinearLayout chatList;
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
        root.setPadding(dp(24), dp(32), dp(24), dp(32));
        scroll.addView(root);

        root.addView(text("WA Delete", 28, TEXT, true));
        root.addView(text("Delete for everyone after the blue tick", 14, MUTED, false));

        LinearLayout overview = card(root);
        status = text("Checking WhatsApp", 16, SECONDARY, true);
        status.setCompoundDrawablePadding(dp(8));
        status.setGravity(Gravity.CENTER_VERTICAL);
        tick(MUTED);
        overview.addView(status);
        LinearLayout stats = new LinearLayout(this);
        stats.setPadding(0, dp(16), 0, 0);
        pending = stat(stats, "Pending");
        total = stat(stats, "Deleted");
        overview.addView(stats);

        LinearLayout main = card(root);
        enabled = toggle(main, "Auto-delete", prefs.getBoolean("enabled", true));
        toast = toggle(main, "Notify after delete", prefs.getBoolean("toast", true));
        media = toggle(main, "Also remove media file from this phone", prefs.getBoolean("media", false));
        groups = toggle(main, "Include groups (deletes after the first person reads)", prefs.getBoolean("groups", false));

        LinearLayout rules = card(root);
        rules.addView(text("Trigger", 14, MUTED, false));
        trigger = input(rules, prefs.getString("trigger", "#d"), InputType.TYPE_CLASS_TEXT);
        delayLabel = text("", 14, MUTED, false);
        rules.addView(delayLabel);
        delay = input(rules, String.valueOf(prefs.getInt("delay", 10)), InputType.TYPE_CLASS_NUMBER);
        delay.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) { }
            @Override public void afterTextChanged(Editable e) { describeDelay(); }
        });
        LinearLayout row = new LinearLayout(this);
        for (int i = 0; i < PRESETS.length; i++) {
            final int seconds = PRESETS[i];
            TextView chip = text(PRESET_NAMES[i], 14, TEXT, true);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(0, dp(12), 0, dp(12));
            chip.setFocusable(true);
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
        describeDelay();

        root.addView(button("Save", TEXT, BG, v -> save()));
        root.addView(button("Cancel pending", CARD, WARN,
                v -> send(new Intent().putExtra("cancel", true), "Pending deletes cancelled")));

        LinearLayout chatsCard = card(root);
        chatsCard.addView(text("Chats", 16, TEXT, true));
        chatsCard.addView(text("Default uses the trigger. Always deletes every message you send there after the blue tick. Never ignores the trigger.", 14, MUTED, false));
        chatList = column();
        chatsCard.addView(chatList);

        LinearLayout historyCard = card(root);
        historyCard.addView(text("History", 16, TEXT, true));
        historyCard.addView(text("Last 40 deletes. Message text is kept only as a short preview on this phone.", 14, MUTED, false));
        historyList = column();
        historyCard.addView(historyList);
        historyCard.addView(button("Clear history", FIELD, SECONDARY,
                v -> send(new Intent().putExtra("clearhist", true), "History cleared")));

        LinearLayout help = card(root);
        help.addView(text("Per message", 16, TEXT, true));
        help.addView(text("#d  default wait\n#d30  30 seconds\n#d5m  5 minutes\n#d1h  1 hour, up to 24 hours\n\nIn a chat set to Always, no tag is needed.", 14, MUTED, false));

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
                .putExtra("toast", toast.isChecked())
                .putExtra("media", media.isChecked())
                .putExtra("groups", groups.isChecked()), "Saved");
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
                    status.setText("Open WhatsApp, then return");
                    status.setTextColor(WARN);
                    tick(MUTED);
                    pending.setText("-");
                    total.setText("-");
                    if (done != null) Toast.makeText(context, "Not applied, open WhatsApp", Toast.LENGTH_SHORT).show();
                    return;
                }
                boolean restore = reply.getBoolean("restore");
                status.setText(restore ? "Connected" : "Connected, restart recovery off");
                status.setTextColor(restore ? TEXT : WARN);
                tick(TICK);
                pending.setText(String.valueOf(reply.getInt("pending")));
                total.setText(String.valueOf(reply.getInt("total")));
                renderChats(reply.getStringArrayList("chats"));
                renderHistory(reply.getStringArrayList("hist"));
                if (done != null) Toast.makeText(context, done, Toast.LENGTH_SHORT).show();
            }
        }, null, 0, null, null);
    }

    private static final String[] MODES = {"", "auto", "never"};
    private static final String[] MODE_NAMES = {"Default", "Always", "Never"};

    private void renderChats(ArrayList<String> chats) {
        chatList.removeAllViews();
        if (checkSelfPermission(android.Manifest.permission.READ_CONTACTS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            TextView names = text("Show contact names", 14, TICK, true);
            names.setPadding(0, dp(12), 0, dp(4));
            names.setOnClickListener(v -> requestPermissions(
                    new String[]{android.Manifest.permission.READ_CONTACTS}, 1));
            chatList.addView(names);
        }
        if (chats == null || chats.isEmpty()) {
            TextView none = text("Chats appear here after you send a message", 14, MUTED, false);
            none.setPadding(0, dp(12), 0, 0);
            chatList.addView(none);
            return;
        }
        for (String entry : chats) {
            String[] part = entry.split("\\|", -1);
            if (part.length < 2) continue;
            final String chat = part[0];
            String mode = part[1];
            String digits = chat.contains("@") ? chat.substring(0, chat.indexOf('@')) : chat;
            boolean phone = chat.endsWith("@s.whatsapp.net");
            String name = phone ? nameFor(digits) : null;
            String label = chat.endsWith("@g.us") ? "Group" : name != null ? name : phone ? "+" + digits
                    : "Chat ending " + digits.substring(Math.max(0, digits.length() - 4));
            String preview = part.length > 3 ? part[3] : "";
            String when = "";
            try {
                long ago = (System.currentTimeMillis() - Long.parseLong(part[2])) / 60000;
                when = ago < 1 ? "now" : ago < 60 ? ago + "m ago" : ago < 1440 ? ago / 60 + "h ago" : ago / 1440 + "d ago";
            } catch (Exception ignored) { }
            String detail = (when.isEmpty() ? "" : "Last sent " + when) + (preview.isEmpty() ? "" : ": " + preview);

            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));
            LinearLayout who = column();
            who.addView(text(label, 16, TEXT, false));
            if (!detail.isEmpty()) who.addView(text(detail, 12, MUTED, false));
            row.addView(who, new LinearLayout.LayoutParams(0, -2, 1));

            int index = 0;
            for (int i = 0; i < MODES.length; i++) if (MODES[i].equals(mode)) index = i;
            final int next = (index + 1) % MODES.length;
            TextView chip = text(MODE_NAMES[index], 14, index == 0 ? SECONDARY : index == 1 ? WARN : TEXT, true);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(16), dp(10), dp(16), dp(10));
            chip.setBackground(pressable(shape(index == 0 ? FIELD : SELECTED, 8)));
            chip.setFocusable(true);
            chip.setOnClickListener(v -> send(new Intent().putExtra("chat", chat).putExtra("mode", MODES[next]), null));
            row.addView(chip);
            chatList.addView(row);
        }
    }

    private void renderHistory(ArrayList<String> rows) {
        historyList.removeAllViews();
        if (rows == null || rows.isEmpty()) {
            TextView none = text("Nothing deleted yet", 14, MUTED, false);
            none.setPadding(0, dp(12), 0, 0);
            historyList.addView(none);
            return;
        }
        java.text.DateFormat fmt = new java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault());
        for (String row : rows) {
            String[] p = row.split("\\|", -1);
            if (p.length < 4) continue;
            String chat = p[1];
            String digits = chat.contains("@") ? chat.substring(0, chat.indexOf('@')) : chat;
            String who = chat.endsWith("@g.us") ? "Group"
                    : chat.endsWith("@s.whatsapp.net") ? orNumber(digits)
                    : "Chat ending " + digits.substring(Math.max(0, digits.length() - 4));
            boolean ok = p[3].equals("1");
            String when;
            try { when = fmt.format(new java.util.Date(Long.parseLong(p[0]))); } catch (Exception e) { when = ""; }
            LinearLayout line = column();
            line.setPadding(0, dp(8), 0, dp(8));
            line.addView(text(who + "  " + (ok ? "deleted" : "failed"), 16, ok ? TEXT : WARN, false));
            line.addView(text(when + (p[2].isEmpty() ? "" : "  " + p[2]), 12, MUTED, false));
            historyList.addView(line);
        }
    }

    private String orNumber(String digits) {
        String name = nameFor(digits);
        return name != null ? name : "+" + digits;
    }

    private String nameFor(String number) {
        if (checkSelfPermission(android.Manifest.permission.READ_CONTACTS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) return null;
        try (Cursor c = getContentResolver().query(Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode("+" + number)),
                new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) { }
        return null;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        send(new Intent(), null);
    }

    private void mark(int seconds) {
        for (int i = 0; i < chips.length; i++) {
            boolean on = PRESETS[i] == seconds;
            GradientDrawable fill = shape(on ? SELECTED : FIELD, 8);
            if (on) fill.setStroke(dp(1), MUTED);
            chips[i].setBackground(pressable(fill));
            chips[i].setTextColor(on ? TEXT : SECONDARY);
            chips[i].setSelected(on);
        }
    }

    /** Double tick beside the status: blue once WhatsApp answers. */
    private void tick(int color) {
        Drawable ticks = getDrawable(R.drawable.ticks).mutate();
        ticks.setTint(color);
        status.setCompoundDrawablesRelativeWithIntrinsicBounds(ticks, null, null, null);
    }

    private void describeDelay() {
        String label = "Wait after blue tick, in seconds";
        try {
            int s = Math.min(86400, Integer.parseInt(delay.getText().toString().trim()));
            String readable = s >= 3600 ? s / 3600 + "h " + (s % 3600) / 60 + "m"
                    : s >= 60 ? s / 60 + "m " + s % 60 + "s" : s + "s";
            label += " (" + readable.replace(" 0m", "").replace(" 0s", "") + ")";
            if (chips[PRESETS.length - 1] != null) mark(s);
        } catch (NumberFormatException ignored) {
            // Empty while typing.
        }
        delayLabel.setText(label);
    }

    private RippleDrawable pressable(GradientDrawable fill) {
        return new RippleDrawable(ColorStateList.valueOf(0x33868A91), fill, null);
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
        GradientDrawable fill = shape(CARD, 16);
        fill.setStroke(dp(1), LINE);
        card.setBackground(fill);
        card.setPadding(dp(20), dp(20), dp(20), dp(20));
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
        number.setFontFeatureSettings("tnum");
        box.addView(number);
        box.addView(text(name, 14, MUTED, false));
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
        s.setThumbTintList(new ColorStateList(states, new int[]{TEXT, MUTED}));
        s.setTrackTintList(new ColorStateList(states, new int[]{SECONDARY, SELECTED}));
        parent.addView(s, new LinearLayout.LayoutParams(-1, -2));
        return s;
    }

    private EditText input(LinearLayout parent, String value, int type) {
        EditText e = new EditText(this);
        e.setInputType(type);
        e.setText(value);
        e.setTextColor(TEXT);
        e.setBackground(shape(FIELD, 8));
        e.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(8), 0, dp(16));
        parent.addView(e, lp);
        return e;
    }

    private TextView button(String name, int fill, int color, View.OnClickListener click) {
        TextView b = text(name, 16, color, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(pressable(shape(fill, 8)));
        b.setFocusable(true);
        b.setPadding(0, dp(16), 0, dp(16));
        b.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(12);
        b.setLayoutParams(lp);
        return b;
    }
}
