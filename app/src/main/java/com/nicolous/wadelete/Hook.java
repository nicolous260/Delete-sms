package com.nicolous.wadelete;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Deletes for everyone your own text messages ending in #d, some seconds after the blue tick,
 * by calling WhatsApp's own methods. X.* names are valid only for the version below.
 */
public class Hook implements IXposedHookLoadPackage {
    private static final String VERSION = "2.26.47.82";
    private static final long MAX_DELAY_SECONDS = 86400;
    private static final long GIVE_UP_MS = 48 * 3600_000L;
    private static final int ATTEMPTS = 3;
    /** Settings and pending deletes, kept inside WhatsApp's own storage. */
    private volatile SharedPreferences prefs;
    private volatile Object store;     // CachedMessageStore
    private Method loadByRow;
    private volatile Context app;
    private static final int READ = 13;
    private static final int TYPE_TEXT = 0;

    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final Set<String> handled = ConcurrentHashMap.newKeySet();
    private volatile Object sender;   // X.13d
    private volatile Object builder;  // X.EFC
    private Class<?> messageClass;    // X.17U
    private Method build;             // X.EFC.A01(message, time)
    private Method queue;             // X.13d.A04

    private static void log(String s) { XposedBridge.log("WADelete: " + s); }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (!lp.packageName.equals("com.whatsapp")) return;
        if (!lp.processName.equals(lp.packageName)) return;
        XposedHelpers.findAndHookMethod(Application.class, "attach", Context.class, new XC_MethodHook() {
            private boolean done;
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (done) return;
                done = true;
                Context context = (Context) p.args[0];
                app = context;
                try {
                    String version = context.getPackageManager()
                            .getPackageInfo(context.getPackageName(), 0).versionName;
                    if (!VERSION.equals(version)) {
                        log("OFF: made for " + VERSION + ", found " + version);
                        return;
                    }
                    prefs = context.getSharedPreferences("wadelete", Context.MODE_PRIVATE);
                    prepare(context.getClassLoader());
                    hookReceipt(context.getClassLoader(), lp.appInfo.sourceDir);
                    new Handler(Looper.getMainLooper()).post(() -> listen());
                    worker.schedule(() -> restore(), 15, TimeUnit.SECONDS);
                } catch (Throwable t) {
                    log("OFF: setup failed: " + t);
                }
            }
        });
    }

    private void prepare(ClassLoader cl) throws Exception {
        messageClass = XposedHelpers.findClass("X.17U", cl);
        Class<?> revoke = XposedHelpers.findClass("X.FnX", cl);
        Class<?> senderClass = XposedHelpers.findClass("X.13d", cl);
        Class<?> builderClass = XposedHelpers.findClass("X.EFC", cl);
        build = builderClass.getDeclaredMethod("A01", messageClass, long.class);
        build.setAccessible(true);

        for (Method m : senderClass.getDeclaredMethods()) {
            if (!m.getName().equals("A04")) continue;
            Class<?>[] types = m.getParameterTypes();
            boolean isStatic = java.lang.reflect.Modifier.isStatic(m.getModifiers());
            int wanted = isStatic ? 2 : 1;
            if (types.length == wanted && types[wanted - 1].isAssignableFrom(revoke)) queue = m;
        }
        if (queue == null) throw new NoSuchMethodException("X.13d.A04");
        queue.setAccessible(true);
        log("queue method: " + queue);

        // Remember the instances WhatsApp itself creates.
        XposedBridge.hookAllConstructors(senderClass, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) { sender = p.thisObject; }
        });
        XposedBridge.hookAllConstructors(builderClass, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) { builder = p.thisObject; }
        });
        // Fallback if the sender was created before the hook above.
        XC_MethodHook fromArgs = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                if (p.args.length > 0 && senderClass.isInstance(p.args[0])) sender = p.args[0];
                else if (senderClass.isInstance(p.thisObject)) sender = p.thisObject;
            }
        };
        XposedBridge.hookAllMethods(senderClass, "A00", fromArgs);
        XposedBridge.hookAllMethods(senderClass, "A01", fromArgs);
    }

    private void hookReceipt(ClassLoader cl, String apk) throws Exception {
        System.loadLibrary("dexkit");
        try (DexKitBridge bridge = DexKitBridge.create(apk)) {
            List<MethodData> found = bridge.findMethod(FindMethod.create().matcher(
                    MethodMatcher.create().addUsingString("INSERT_RECEIPT_USER").paramCount(1)));
            if (found.size() != 1) { log("OFF: receipt method matches: " + found.size()); return; }
            XposedBridge.hookMethod(found.get(0).getMethodInstance(cl), new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    Object arg = p.args[0];
                    Collection<?> items = arg instanceof Collection
                            ? (Collection<?>) arg : Collections.singletonList(arg);
                    for (Object item : items) inspect(item);
                }
            });
            try { findStore(bridge, cl); }
            catch (Throwable t) { log("restore unavailable: " + t); }
            log("READY");
        }
    }

    private void findStore(DexKitBridge bridge, ClassLoader cl) throws Exception {
        for (MethodData data : bridge.findMethod(FindMethod.create().matcher(
                MethodMatcher.create().addUsingString("CachedMessageStore/getMessage/rowId")))) {
            if (!data.isMethod()) continue;
            Method m = data.getMethodInstance(cl);
            if (m.getParameterTypes().length != 1 || m.getParameterTypes()[0] != long.class) continue;
            m.setAccessible(true);
            loadByRow = m;
            XposedBridge.hookAllConstructors(m.getDeclaringClass(), new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) { store = p.thisObject; }
            });
            return;
        }
        throw new NoSuchMethodException("message store");
    }

    /** The settings app talks to us here. Only apps holding our signature permission can send. */
    private void listen() {
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    SharedPreferences.Editor edit = prefs.edit();
                    if (intent.hasExtra("enabled")) {
                        edit.putBoolean("enabled", intent.getBooleanExtra("enabled", true));
                        edit.putString("trigger", intent.getStringExtra("trigger"));
                        edit.putInt("delay", intent.getIntExtra("delay", 10));
                        edit.putBoolean("toast", intent.getBooleanExtra("toast", true));
                    }
                    if (intent.getBooleanExtra("cancel", false))
                        for (String key : prefs.getAll().keySet())
                            if (key.startsWith("p:")) edit.remove(key);
                    edit.commit();
                    int pending = 0;
                    for (String key : prefs.getAll().keySet()) if (key.startsWith("p:")) pending++;
                    Bundle status = new Bundle();
                    status.putInt("pending", pending);
                    status.putInt("total", prefs.getInt("total", 0));
                    status.putBoolean("restore", loadByRow != null);
                    setResultExtras(status);
                    setResultCode(1);
                }
            };
            IntentFilter filter = new IntentFilter("com.nicolous.wadelete.CONFIG");
            String permission = "com.nicolous.wadelete.permission.CONFIG";
            if (android.os.Build.VERSION.SDK_INT >= 33)
                app.registerReceiver(receiver, filter, permission, null, Context.RECEIVER_EXPORTED);
            else app.registerReceiver(receiver, filter, permission, null);
        } catch (Throwable t) {
            log("settings link failed: " + t);
        }
    }

    /** Reschedules deletes that were waiting when WhatsApp stopped. */
    private void restore() {
        for (java.util.Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            if (!entry.getKey().startsWith("p:")) continue;
            try {
                String id = entry.getKey().substring(2);
                String[] parts = String.valueOf(entry.getValue()).split("\\|");
                long row = Long.parseLong(parts[0]);
                long due = Long.parseLong(parts[1]);
                if (System.currentTimeMillis() - due > GIVE_UP_MS) { forget(id); continue; }
                if (!handled.add(id)) continue;
                long wait = Math.max(0, due - System.currentTimeMillis());
                worker.schedule(() -> resume(id, row, 1), wait, TimeUnit.MILLISECONDS);
                log("restored pending delete");
            } catch (Throwable t) {
                log("restore: " + t);
            }
        }
    }

    private void resume(String id, long row, int attempt) {
        try {
            Object message = null;
            if (store != null && loadByRow != null) message = loadByRow.invoke(store, row);
            if (message == null) {
                if (attempt < 10) worker.schedule(() -> resume(id, row, attempt + 1), 30, TimeUnit.SECONDS);
                else log("FAILED: could not reload message, will retry on next start");
                return;
            }
            Object key = field(message, "A0j");
            // Never delete unless it is exactly the saved message and still a text message.
            if (!id.equals(XposedHelpers.getObjectField(key, "A01"))
                    || !XposedHelpers.getBooleanField(key, "A02")
                    || (Integer) field(message, "A0i") != TYPE_TEXT) {
                forget(id);
                return;
            }
            delete(message, id, 1);
        } catch (Throwable t) {
            log("resume: " + t);
        }
    }

    private void forget(String id) { prefs.edit().remove("p:" + id).apply(); }

    private Object field(Object message, String name) throws Exception {
        Field f = messageClass.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(message);
    }

    /** Receipt item: A00 = status, A04 = the message itself. */
    private void inspect(Object item) {
        try {
            if (XposedHelpers.getIntField(item, "A00") != READ) return;
            Object message = XposedHelpers.getObjectField(item, "A04");
            if (!messageClass.isInstance(message)) return;
            if ((Integer) field(message, "A0i") != TYPE_TEXT) return;
            Object text = field(message, "A0R");
            if (!(text instanceof String)) return;
            if (!prefs.getBoolean("enabled", true)) return;
            long delay = delayFor((String) text);
            if (delay < 0) return;

            Object key = field(message, "A0j");
            if (!XposedHelpers.getBooleanField(key, "A02")) return;  // only your own
            String chat = String.valueOf(XposedHelpers.getObjectField(key, "A00"));
            if (chat.endsWith("@g.us") || chat.endsWith("@broadcast") || chat.endsWith("@newsletter")) return;
            String id = (String) XposedHelpers.getObjectField(key, "A01");
            if (!handled.add(id)) return;

            log("BLUE TICK, deleting in " + delay + "s");
            long row = ((Number) field(message, "A0k")).longValue();
            prefs.edit().putString("p:" + id, row + "|" + (System.currentTimeMillis() + delay * 1000)).apply();
            worker.schedule(() -> delete(message, id, 1), delay, TimeUnit.SECONDS);
        } catch (Throwable t) {
            log("inspect: " + t);
        }
    }

    /** Seconds to wait for "#d", "#d30", "#d5m" or "#d1h" at the end; -1 if there is no trigger. */
    private long delayFor(String text) {
        String trigger = prefs.getString("trigger", "#d").trim();
        if (trigger.isEmpty()) return -1;  // never match every message
        Matcher m = Pattern.compile(Pattern.quote(trigger) + "(?:(\\d{1,4})([smh])?)?\\s*$").matcher(text);
        if (!m.find()) return -1;
        if (m.group(1) == null) return Math.max(0, Math.min(prefs.getInt("delay", 10), MAX_DELAY_SECONDS));
        long value = Long.parseLong(m.group(1));
        if ("m".equals(m.group(2))) value *= 60;
        if ("h".equals(m.group(2))) value *= 3600;
        return Math.min(value, MAX_DELAY_SECONDS);
    }

    private void retry(Object message, String id, int attempt, String why) {
        log("FAILED (try " + attempt + "): " + why);
        if (attempt < ATTEMPTS) {
            worker.schedule(() -> delete(message, id, attempt + 1), 5, TimeUnit.SECONDS);
        } else {
            forget(id);
            toast("Auto-delete failed. Delete the message by hand.");
        }
    }

    private void toast(String text) {
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(app, text, Toast.LENGTH_SHORT).show());
    }

    /** Same two steps as a manual "Delete for everyone". */
    private void delete(Object message, String id, int attempt) {
        try {
            // Switched off or cancelled while waiting.
            if (!prefs.getBoolean("enabled", true)) { forget(id); return; }
            if (!prefs.contains("p:" + id)) return;
            if ((Integer) field(message, "A0i") != TYPE_TEXT) { forget(id); return; }
            if (sender == null) { retry(message, id, attempt, "sender not captured"); return; }
            if (builder == null) builder = XposedHelpers.newInstance(build.getDeclaringClass());
            Object revoke = build.invoke(builder, message, System.currentTimeMillis());
            if (revoke == null) { retry(message, id, attempt, "nothing built"); return; }
            if (java.lang.reflect.Modifier.isStatic(queue.getModifiers())) queue.invoke(null, sender, revoke);
            else queue.invoke(sender, revoke);
            prefs.edit().remove("p:" + id).putInt("total", prefs.getInt("total", 0) + 1).apply();
            log("DELETE QUEUED");
            if (prefs.getBoolean("toast", true)) toast("Delete for everyone sent");
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            retry(message, id, attempt, android.util.Log.getStackTraceString(cause));
        }
    }
}
