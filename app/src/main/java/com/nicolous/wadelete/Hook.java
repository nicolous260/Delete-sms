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

    /** Logs the call path when you delete a message for everyone by hand. */
    private void traceRevoke() {
        XposedHelpers.findAndHookMethod(SQLiteDatabase.class, "insertWithOnConflict",
                String.class, String.class, ContentValues.class, int.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                if ("message_revoked".equals(p.args[0]))
                    log("REVOKE TRACE\n" + Log.getStackTraceString(new Throwable()));
            }
        });
        log("trace hook ready");
    }
}
