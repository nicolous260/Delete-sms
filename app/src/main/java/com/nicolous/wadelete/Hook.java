package com.nicolous.wadelete;

import android.app.Application;
import android.content.Context;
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
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Deletes for everyone your own text messages ending in #d, some seconds after the blue tick,
 * by calling WhatsApp's own methods. X.* names are valid only for the version below.
 */
public class Hook implements IXposedHookLoadPackage {
    private static final String VERSION = "2.26.47.82";
    private static final long MAX_DELAY_SECONDS = 3600;
    private static final int ATTEMPTS = 3;
    private final XSharedPreferences prefs = new XSharedPreferences("com.nicolous.wadelete", "settings");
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
                    prepare(context.getClassLoader());
                    hookReceipt(context.getClassLoader(), lp.appInfo.sourceDir);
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
            log("READY");
        }
    }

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
            prefs.reload();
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
            worker.schedule(() -> delete(message, 1), delay, TimeUnit.SECONDS);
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

    private void retry(Object message, int attempt, String why) {
        log("FAILED (try " + attempt + "): " + why);
        if (attempt < ATTEMPTS) worker.schedule(() -> delete(message, attempt + 1), 5, TimeUnit.SECONDS);
        else toast("Auto-delete failed. Delete the message by hand.");
    }

    private void toast(String text) {
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(app, text, Toast.LENGTH_SHORT).show());
    }

    /** Same two steps as a manual "Delete for everyone". */
    private void delete(Object message, int attempt) {
        try {
            prefs.reload();
            if (!prefs.getBoolean("enabled", true)) return;  // switched off while waiting
            if (sender == null) { retry(message, attempt, "sender not captured"); return; }
            if (builder == null) builder = XposedHelpers.newInstance(build.getDeclaringClass());
            Object revoke = build.invoke(builder, message, System.currentTimeMillis());
            if (revoke == null) { retry(message, attempt, "nothing built"); return; }
            if (java.lang.reflect.Modifier.isStatic(queue.getModifiers())) queue.invoke(null, sender, revoke);
            else queue.invoke(sender, revoke);
            log("DELETE QUEUED");
            if (prefs.getBoolean("toast", true)) toast("Delete for everyone sent");
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            retry(message, attempt, android.util.Log.getStackTraceString(cause));
        }
    }
}
