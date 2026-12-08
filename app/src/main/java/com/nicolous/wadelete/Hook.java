package com.nicolous.wadelete;

import android.app.Application;
import android.content.Context;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** Logs only; deletes nothing. X.* names are specific to WhatsApp 2.26.47.82. */
public class Hook implements IXposedHookLoadPackage {
    private static final String TRIGGER = "#d";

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
                ClassLoader cl = ((Context) p.args[0]).getClassLoader();
                try { hookReceipt(cl, lp.appInfo.sourceDir); }
                catch (Throwable t) { log("receipt hook failed: " + t); }
                for (String name : new String[]{"X.EFC", "X.EqV", "X.FnX", "X.1YM"}) signatures(cl, name, null);
                signatures(cl, "X.13d", "A04");
                try { traceBuilder(cl); }
                catch (Throwable t) { log("builder hook failed: " + t); }
            }
        });
    }

    private void signatures(ClassLoader cl, String name, String only) {
        try {
            Class<?> c = XposedHelpers.findClass(name, cl);
            StringBuilder b = new StringBuilder("SIG ").append(name)
                    .append(" extends ").append(c.getSuperclass().getName());
            for (Field f : c.getDeclaredFields()) b.append("\n  field ").append(f.toString());
            if (only == null)
                for (Constructor<?> k : c.getDeclaredConstructors()) b.append("\n  new ").append(k.toString());
            for (Method m : c.getDeclaredMethods())
                if (only == null || m.getName().equals(only)) b.append("\n  fun ").append(m.toString());
            log(b.length() > 3000 ? b.substring(0, 3000) : b.toString());
        } catch (Throwable t) { log("SIG " + name + " failed: " + t); }
    }

    private void traceBuilder(ClassLoader cl) {
        XposedBridge.hookAllMethods(XposedHelpers.findClass("X.EFC", cl), "A01", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                StringBuilder b = new StringBuilder("EFC ").append(p.method);
                if (p.thisObject != null) b.append("\n  this ").append(describe(p.thisObject));
                for (Object a : p.args) {
                    b.append("\n  arg ").append(describe(a));
                    if (a instanceof Collection)
                        for (Object item : (Collection<?>) a) b.append("\n    item ").append(item == null ? "null" : item.getClass().getName());
                }
                log(b.toString());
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
            log("receipt hook ready");
        }
    }

    /** Receipt item: A00 = status (13 = read), A04 = the message itself. */
    private void inspect(Object item) {
        try {
            if (XposedHelpers.getIntField(item, "A00") != 13) return;
            Object message = XposedHelpers.getObjectField(item, "A04");
            for (Class<?> c = message.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    Object v = f.get(message);
                    if (v instanceof String && ((String) v).trim().endsWith(TRIGGER)) {
                        log("BLUE TICK " + message.getClass().getName() + " text field " + c.getName() + "." + f.getName());
                        return;
                    }
                }
            }
        } catch (Throwable t) { log("inspect: " + t); }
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
                if (b.length() > 600) return b.append("...}").toString();
            }
        }
        return b.append('}').toString();
    }
}
