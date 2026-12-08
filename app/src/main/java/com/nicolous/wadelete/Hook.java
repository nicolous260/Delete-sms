package com.nicolous.wadelete;

import android.app.Application;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** Stage 1: logs only. Nothing is deleted or modified. */
public class Hook implements IXposedHookLoadPackage {
    private static final String TRIGGER = "#d";
    private static final int STATUS_READ = 13;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Set<Long> seen = ConcurrentHashMap.newKeySet();
    private Context app;
    private final java.util.concurrent.atomic.AtomicInteger built =
            new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger samples =
            new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.Map<Runnable, Throwable> posted =
            Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private final ThreadLocal<Runnable> current = new ThreadLocal<>();
    private final ThreadLocal<List<String>> frames =
            ThreadLocal.withInitial(java.util.ArrayList::new);

    private static void log(String s) { XposedBridge.log("WADelete: " + s); }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (!lp.packageName.equals("com.whatsapp") && !lp.packageName.equals("com.whatsapp.w4b")) return;
        if (!lp.processName.equals(lp.packageName)) return;
        XposedHelpers.findAndHookMethod(Application.class, "attach", Context.class, new XC_MethodHook() {
            private boolean done;
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (done) return;
                done = true;
                app = (Context) p.args[0];
                try { hookReceipt(app.getClassLoader(), lp.appInfo.sourceDir); }
                catch (Throwable t) { log("receipt hook failed: " + t); }
                try { traceDeeper(app.getClassLoader()); }
                catch (Throwable t) { log("deep trace failed: " + t); }
                try { traceRevoke(); }
                catch (Throwable t) { log("trace hook failed: " + t); }
            }
        });
    }

    private void hookReceipt(ClassLoader cl, String apk) throws Exception {
        System.loadLibrary("dexkit");
        try (DexKitBridge bridge = DexKitBridge.create(apk)) {
            List<MethodData> found = bridge.findMethod(FindMethod.create().matcher(
                    MethodMatcher.create().addUsingString("INSERT_RECEIPT_USER").paramCount(1)));
            if (found.size() != 1) { log("receipt method matches: " + found.size()); return; }
            XposedBridge.hookMethod(found.get(0).getMethodInstance(cl), new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    Object arg = p.args[0];
                    Collection<?> items = arg instanceof Collection
                            ? (Collection<?>) arg : Collections.singletonList(arg);
                    for (Object item : items) inspect(item);
                }
            });
            log("receipt hook ready: " + found.get(0).getDescriptor());
        }
    }

    private void inspect(Object item) {
        if (item == null) return;
        if (samples.incrementAndGet() <= 20) log("RECEIPT " + describe(item));
        try {
            boolean read = false;
            java.util.ArrayList<Long> ids = new java.util.ArrayList<>();
            for (Class<?> c = item.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    if (f.getType() == int.class && f.getInt(item) == STATUS_READ) read = true;
                    if (f.getType() == long.class) ids.add(f.getLong(item));
                }
            }
            if (read) worker.execute(() -> check(ids));
        } catch (Throwable t) { log("inspect: " + t); }
    }

    private void check(List<Long> ids) {
        String path = app.getDatabasePath("msgstore.db").getPath();
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY)) {
            for (long id : ids) {
                try (Cursor c = db.rawQuery(
                        "SELECT key_id, text_data FROM message WHERE _id=? AND from_me=1",
                        new String[]{String.valueOf(id)})) {
                    if (!c.moveToFirst()) continue;
                    String text = c.getString(1);
                    if (text != null && text.trim().endsWith(TRIGGER) && seen.add(id))
                        log("BLUE TICK row=" + id + " key=" + c.getString(0));
                }
            }
        } catch (Throwable t) { log("db: " + t); }
    }

    // Class names below are specific to WhatsApp 2.26.47.82.
    private void traceDeeper(ClassLoader cl) {
        XC_MethodHook remember = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                Runnable r = null;
                for (Object a : p.args)
                    if (a instanceof android.os.Message) r = ((android.os.Message) a).getCallback();
                if (r != null && r.getClass().getName().equals("X.Hg9")) posted.put(r, new Throwable());
            }
        };
        XposedBridge.hookAllMethods(android.os.Handler.class, "enqueueMessage", remember);

        XposedBridge.hookAllMethods(XposedHelpers.findClass("X.Hg9", cl), "run", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                current.set((Runnable) p.thisObject);
                frames.get().clear();
            }
            @Override
            protected void afterHookedMethod(MethodHookParam p) { current.remove(); }
        });

        String[][] path = {{"X.13d", "A01"}, {"X.13d", "A00"}, {"X.0UD", "A0A"},
                {"X.1Yo", "A01"}, {"X.6xK", "BMx"}, {"X.6zF", "A00"}};
        for (String[] m : path) {
            try {
                XposedBridge.hookAllMethods(XposedHelpers.findClass(m[0], cl), m[1], new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (current.get() == null || frames.get().size() >= 30) return;
                        StringBuilder b = new StringBuilder(p.method.toString());
                        if (p.thisObject != null) b.append("\n  this ").append(describe(p.thisObject));
                        for (Object a : p.args) b.append("\n  arg ").append(describe(a));
                        frames.get().add(b.toString());
                    }
                });
            } catch (Throwable t) { log("skip " + m[0] + ": " + t); }
        }
        // Who builds the revoke message, and who queues it.
        XposedBridge.hookAllConstructors(XposedHelpers.findClass("X.FnX", cl), new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (built.incrementAndGet() > 15) return;
                StringBuilder b = new StringBuilder("NEW REVOKE ").append(p.method);
                for (Object a : p.args) b.append("\n  arg ").append(describe(a));
                log(b.append('\n').append(path()).toString());
            }
        });
        XposedBridge.hookAllConstructors(XposedHelpers.findClass("X.Hg9", cl), new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                boolean revoke = false;
                for (Object a : p.args)
                    if (a != null && a.getClass().getName().equals("X.FnX")) revoke = true;
                if (!revoke) return;
                StringBuilder b = new StringBuilder("QUEUE REVOKE ").append(p.method);
                for (Object a : p.args) b.append("\n  arg ").append(a == null ? "null" : a.getClass().getName());
                log(b.append('\n').append(path()).toString());
            }
        });
        log("deep trace ready");
    }

    /** WhatsApp's own frames, without the hook framework noise. */
    private static String path() {
        StringBuilder b = new StringBuilder();
        for (StackTraceElement e : new Throwable().getStackTrace()) {
            String c = e.getClassName();
            if (c.startsWith("X.") || c.startsWith("com.whatsapp"))
                b.append("  at ").append(c).append('.').append(e.getMethodName()).append('\n');
        }
        return b.toString();
    }

    /** Class names and numbers only: no message text or phone numbers. */
    private static String describe(Object o) {
        if (o == null) return "null";
        if (o instanceof Number || o instanceof Boolean) return o.toString();
        StringBuilder b = new StringBuilder(o.getClass().getName()).append(" {");
        for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(o);
                    String shown = v == null ? "null"
                            : f.getType().isPrimitive() ? v.toString() : v.getClass().getName();
                    b.append(f.getName()).append('=').append(shown).append(' ');
                } catch (Throwable ignored) { }
                if (b.length() > 1500) return b.append("...}").toString();
            }
        }
        return b.append('}').toString();
    }

    /** Logs the call path when you delete a message for everyone by hand. */
    private void traceRevoke() {
        XposedHelpers.findAndHookMethod(SQLiteDatabase.class, "insertWithOnConflict",
                String.class, String.class, ContentValues.class, int.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                if (!"message_revoked".equals(p.args[0])) return;
                log("REVOKE TRACE\n" + Log.getStackTraceString(new Throwable()));
                Runnable task = current.get();
                if (task == null) { log("TASK unknown"); return; }
                log("TASK " + describe(task));
                Throwable origin = posted.get(task);
                log(origin == null ? "QUEUED unknown" : "QUEUED FROM\n" + Log.getStackTraceString(origin));
                for (String frame : frames.get()) log("FRAME " + frame);
            }
        });
        log("trace hook ready");
    }
}
