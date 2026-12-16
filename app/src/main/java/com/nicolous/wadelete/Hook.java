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
import java.lang.reflect.Modifier;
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
 * Deletes for everyone your own messages ending in #d, some seconds after the blue tick,
 * by calling WhatsApp's own methods. Nothing here depends on obfuscated names: every piece is
 * found from the code itself at startup (see resolve()), so it follows WhatsApp updates.
 */
public class Hook implements IXposedHookLoadPackage {
    private static final long MAX_DELAY_SECONDS = 86400;
    private static final long GIVE_UP_MS = 48 * 3600_000L;
    private static final int ATTEMPTS = 3;
    /** Settings and pending deletes, kept inside WhatsApp's own storage. */
    private volatile SharedPreferences prefs;
    private volatile Object store;     // CachedMessageStore
    private Method loadByRow;
    private volatile Context app;
    private static final int READ = 13;

    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final Set<String> handled = ConcurrentHashMap.newKeySet();
    private volatile Object sender;   // owner of the queue method
    private volatile Object builder;  // owner of the build method
    private Class<?> messageClass;    // WhatsApp's message class
    private Method build;             // (message, time) -> revoke message
    private Method queue;             // (revoke message[, boolean]) -> void
    private Field keyField, idField, fromMeField, jidField;
    private volatile Field rowField;

    /** Same two steps the builder does (new revoke message with a fresh key), without needing its instance. */
    private Object buildDirect(Object message) throws Exception {
        Class<?> revokeClass = build.getReturnType();
        Object key = keyOf(message);
        Object jid = jidField.get(key);
        Class<?> keyClass = keyField.getType();
        Object newKey = null;
        for (java.lang.reflect.Constructor<?> c : keyClass.getDeclaredConstructors()) {
            Class<?>[] t = c.getParameterTypes();
            if (t.length == 3 && t[0].isInstance(jid) && t[1] == String.class && t[2] == boolean.class) {
                c.setAccessible(true);
                String newId = ("3EB0" + java.util.UUID.randomUUID().toString().replace("-", "")
                        .substring(0, 18)).toUpperCase();
                newKey = c.newInstance(jid, newId, true);
                break;
            }
        }
        if (newKey == null) throw new NoSuchMethodException("key constructor");
        Object revoke = null;
        for (java.lang.reflect.Constructor<?> c : revokeClass.getDeclaredConstructors()) {
            Class<?>[] t = c.getParameterTypes();
            if (t.length == 3 && t[0] == messageClass && t[1] == keyClass && t[2] == long.class) {
                c.setAccessible(true);
                revoke = c.newInstance(message, newKey, System.currentTimeMillis());
                break;
            }
        }
        if (revoke == null) throw new NoSuchMethodException("revoke constructor");
        for (Method m : build.getDeclaringClass().getDeclaredMethods()) {
            Class<?>[] t = m.getParameterTypes();
            if (Modifier.isStatic(m.getModifiers()) && m.getReturnType() == void.class && t.length == 2
                    && t[0] == messageClass && t[1].isAssignableFrom(revokeClass)) {
                m.setAccessible(true);
                m.invoke(null, message, revoke);
                break;
            }
        }
        log("built revoke directly");
        return revoke;
    }
    private final Set<Class<?>> ownerClasses = new java.util.LinkedHashSet<>();
    private final List<Object> owners = Collections.synchronizedList(new java.util.ArrayList<>());

    /** The builder is created lazily by WhatsApp. Ask the objects that own it (they hold it in a provider). */
    private Object findBuilder() {
        if (builder != null) return builder;
        List<Object> copy;
        synchronized (owners) { copy = new java.util.ArrayList<>(owners); }
        for (Object owner : copy) {
            for (Class<?> c = owner.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    try {
                        if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                        f.setAccessible(true);
                        Object v = f.get(owner);
                        if (v == null) continue;
                        if (build.getDeclaringClass().isInstance(v)) return builder = v;
                        Method get = null;
                        for (Method m : v.getClass().getMethods())
                            if (m.getName().equals("get") && m.getParameterTypes().length == 0
                                    && m.getReturnType() == Object.class) get = m;
                        if (get == null) continue;
                        Object got = get.invoke(v);
                        if (got != null && build.getDeclaringClass().isInstance(got)) return builder = got;
                    } catch (Throwable ignored) { }
                }
            }
        }
        return null;
    }
    private final List<Field[]> keyCands = new java.util.ArrayList<>();

    /** The key field is the first candidate that really holds a key on this message. */
    private Object keyOf(Object message) throws Exception {
        Field[] known = keyShape;
        if (known != null) { Object k = known[0].get(message); if (k != null) return k; }
        for (Field[] c : keyCands) {
            Object k = c[0].get(message);
            if (k == null || c[1].get(k) == null) continue;
            keyShape = c;
            keyField = c[0]; idField = c[1]; fromMeField = c[2]; jidField = c[3];
            return k;
        }
        return null;
    }
    private volatile Field[] keyShape;
    private List<Field> stringFields = new java.util.ArrayList<>();
    private List<Field> longFields = new java.util.ArrayList<>();
    private final java.util.Map<Class<?>, Field[]> itemFields = new ConcurrentHashMap<>();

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
                    log("WhatsApp " + version);
                    prefs = context.getSharedPreferences("wadelete", Context.MODE_PRIVATE);
                    resolve(context.getClassLoader(), lp.appInfo.sourceDir);
                    new Handler(Looper.getMainLooper()).post(() -> listen());
                    worker.schedule(() -> restore(), 15, TimeUnit.SECONDS);
                } catch (Throwable t) {
                    log("OFF: setup failed: " + t);
                }
            }
        });
    }

    /** Finds every piece of WhatsApp we need from its code, not from its names. */
    private void resolve(ClassLoader cl, String apk) throws Exception {
        System.loadLibrary("dexkit");
        try (DexKitBridge bridge = DexKitBridge.create(apk)) {
            // 1. The "Delete for everyone" action. It builds the revoke message and queues it,
            //    so the two calls we need are among its calls.
            boolean flow = false;
            for (MethodData md : bridge.findMethod(FindMethod.create().matcher(
                    MethodMatcher.create().addUsingString("UserActionsMessageDeletion/userActionRevokeMessages")))) {
                try {
                    if (analyseDelete(md, cl)) { flow = true; break; }
                } catch (Throwable t) { log("flow candidate: " + t); }
            }
            if (!flow) { log("OFF: delete-for-everyone flow not found"); return; }
            readMessageShape();
            capture();
            log("delete: build=" + build.getDeclaringClass().getName() + "." + build.getName()
                    + " queue=" + queue.getDeclaringClass().getName() + "." + queue.getName());

            // 2. Read receipts. Hook every plausible handler, duplicates are ignored later.
            List<Method> receipts = new java.util.ArrayList<>();
            List<Method> lists = new java.util.ArrayList<>();
            for (MethodData md : bridge.findMethod(FindMethod.create().matcher(
                    MethodMatcher.create().addUsingString("INSERT_RECEIPT_USER").paramCount(1)))) {
                try {
                    Method m = md.getMethodInstance(cl);
                    if (!Collection.class.isAssignableFrom(m.getParameterTypes()[0])) continue;
                    receipts.add(m);
                    if (List.class.isAssignableFrom(m.getReturnType())) lists.add(m);
                } catch (Throwable ignored) { }
            }
            if (!lists.isEmpty()) receipts = lists;
            if (receipts.isEmpty()) { log("OFF: receipt handler not found"); return; }
            for (Method m : receipts) {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        Object arg = p.args[0];
                        Collection<?> items = arg instanceof Collection
                                ? (Collection<?>) arg : Collections.singletonList(arg);
                        for (Object item : items) inspect(item);
                    }
                });
                log("receipt: " + m.getDeclaringClass().getName() + "." + m.getName());
            }
            try { findStore(bridge, cl); }
            catch (Throwable t) { log("restore unavailable: " + t); }
            ready = true;
            log("READY");
        }
    }
    private volatile boolean ready;

    /** From the delete action's own calls: a (message, long) -> revoke builder and a queue method. */
    private boolean analyseDelete(MethodData action, ClassLoader cl) throws Exception {
        java.util.Map<Method, Integer> counts = new java.util.LinkedHashMap<>();
        for (MethodData call : action.getInvokes()) {
            try {
                Method m = call.getMethodInstance(cl);
                counts.merge(m, 1, Integer::sum);
            } catch (Throwable ignored) { }
        }
        Method builderMethod = null;
        for (Method m : counts.keySet()) {
            Class<?>[] t = m.getParameterTypes();
            if (Modifier.isStatic(m.getModifiers()) || t.length != 2 || t[1] != long.class) continue;
            Class<?> ret = m.getReturnType();
            if (ret == t[0] || !t[0].isAssignableFrom(ret) || ret == Object.class) continue;
            builderMethod = m;
            break;
        }
        if (builderMethod == null) return false;
        for (Method m : counts.keySet()) {
            String n = m.getDeclaringClass().getName();
            if (n.startsWith("java.") || n.startsWith("android.") || n.startsWith("kotlin.")
                    || n.startsWith("androidx.") || n.startsWith("dalvik.")) continue;
            ownerClasses.add(m.getDeclaringClass());
        }
        Class<?> msg = builderMethod.getParameterTypes()[0];
        Class<?> revoke = builderMethod.getReturnType();
        Method best = null;
        int bestCount = 0;
        for (java.util.Map.Entry<Method, Integer> e : counts.entrySet()) {
            Method m = e.getKey();
            Class<?>[] t = m.getParameterTypes();
            if (Modifier.isStatic(m.getModifiers()) || m.getReturnType() != void.class) continue;
            if (m.getDeclaringClass().isAssignableFrom(msg) || m.getDeclaringClass() == builderMethod.getDeclaringClass()) continue;
            boolean shape = (t.length == 1 && t[0] == msg)
                    || (t.length == 2 && t[0] == msg && t[1] == boolean.class);
            if (!shape || !t[0].isAssignableFrom(revoke)) continue;
            if (e.getValue() > bestCount) { best = m; bestCount = e.getValue(); }
        }
        if (best == null) return false;
        messageClass = msg;
        build = builderMethod;
        queue = best;
        build.setAccessible(true);
        queue.setAccessible(true);
        return true;
    }

    /** Which fields of the message hold the key (chat, id, from-me), the text and the row id. */
    private void readMessageShape() throws Exception {
        for (Field f : messageClass.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            f.setAccessible(true);
            Class<?> t = f.getType();
            if (t == String.class) stringFields.add(f);
            else if (t == long.class) longFields.add(f);
            else if (!t.isPrimitive()) {
                Field id = null, from = null, jid = null;
                int strings = 0, bools = 0, all = 0;
                for (Field k : t.getDeclaredFields()) {
                    if (Modifier.isStatic(k.getModifiers())) continue;
                    k.setAccessible(true);
                    all++;
                    if (k.getType() == String.class) { strings++; id = k; }
                    else if (k.getType() == boolean.class) { bools++; from = k; }
                    else if (!k.getType().isPrimitive()) jid = k;
                }
                if (strings == 1 && bools == 1 && jid != null && all == 3)
                    keyCands.add(new Field[]{f, id, from, jid});
            }
        }
        if (keyCands.isEmpty()) throw new NoSuchFieldException("message key");
        log("key candidates: " + keyCands.size());
        if (false) {
        }
    }

    /** Remember the objects WhatsApp itself creates and uses. */
    private void capture() {
        XC_MethodHook senderHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) { if (p.thisObject != null) sender = p.thisObject; }
            @Override
            protected void afterHookedMethod(MethodHookParam p) { if (p.thisObject != null) sender = p.thisObject; }
        };
        XC_MethodHook builderHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) { if (p.thisObject != null) builder = p.thisObject; }
            @Override
            protected void afterHookedMethod(MethodHookParam p) { if (p.thisObject != null) builder = p.thisObject; }
        };
        XC_MethodHook ownerHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (p.thisObject != null && owners.size() < 200) owners.add(p.thisObject);
            }
        };
        for (Class<?> c : ownerClasses) {
            try { XposedBridge.hookAllConstructors(c, ownerHook); } catch (Throwable ignored) { }
        }
        log("owners watched: " + ownerClasses.size());
        XposedBridge.hookAllConstructors(queue.getDeclaringClass(), senderHook);
        XposedBridge.hookAllConstructors(build.getDeclaringClass(), builderHook);
        // Sending any message uses these, so the instances are known before the first blue tick.
        for (Method m : queue.getDeclaringClass().getDeclaredMethods())
            if (!Modifier.isStatic(m.getModifiers()) && !m.isSynthetic()) {
                try { XposedBridge.hookMethod(m, senderHook); } catch (Throwable ignored) { }
            }
        for (Method m : build.getDeclaringClass().getDeclaredMethods())
            if (!Modifier.isStatic(m.getModifiers()) && !m.isSynthetic()) {
                try { XposedBridge.hookMethod(m, builderHook); } catch (Throwable ignored) { }
            }
    }

    private void findStore(DexKitBridge bridge, ClassLoader cl) throws Exception {
        for (MethodData data : bridge.findMethod(FindMethod.create().matcher(
                MethodMatcher.create().addUsingString("CachedMessageStore/getMessage/rowId")))) {
            if (!data.isMethod()) continue;
            Method m = data.getMethodInstance(cl);
            boolean hasLong = false;
            for (Class<?> t : m.getParameterTypes()) if (t == long.class) hasLong = true;
            if (!hasLong || !messageClass.isAssignableFrom(m.getReturnType())) continue;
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

    private Object loadRow(long row, boolean flag) throws Exception {
        Class<?>[] types = loadByRow.getParameterTypes();
        Object[] args = new Object[types.length];
        boolean isStatic = Modifier.isStatic(loadByRow.getModifiers());
        for (int i = 0; i < types.length; i++) {
            if (types[i] == long.class) args[i] = row;
            else if (types[i] == boolean.class) args[i] = flag;
            else if (isStatic && i == 0) args[i] = store;
        }
        return loadByRow.invoke(isStatic ? null : store, args);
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
                        edit.putBoolean("media", intent.getBooleanExtra("media", false));
                        edit.putBoolean("groups", intent.getBooleanExtra("groups", false));
                    }
                    if (intent.hasExtra("chat")) {
                        String c = intent.getStringExtra("chat");
                        String m = intent.getStringExtra("mode");
                        if (c != null && c.length() < 100) {
                            if (m == null || m.isEmpty()) edit.remove("c:" + c);
                            else if (m.equals("auto") || m.equals("never")) edit.putString("c:" + c, m);
                        }
                    }
                    if (intent.getBooleanExtra("clearhist", false)) edit.remove("hist");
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
                    status.putBoolean("ready", ready);
                    java.util.Map<String, long[]> chats = new java.util.HashMap<>();
                    for (java.util.Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
                        String k = e.getKey();
                        if (k.startsWith("s:") && e.getValue() instanceof Long)
                            chats.computeIfAbsent(k.substring(2), x -> new long[1])[0] = (Long) e.getValue();
                        else if (k.startsWith("c:")) chats.computeIfAbsent(k.substring(2), x -> new long[1]);
                    }
                    List<String> names = new java.util.ArrayList<>(chats.keySet());
                    Collections.sort(names, (x, y) -> Long.compare(chats.get(y)[0], chats.get(x)[0]));
                    java.util.ArrayList<String> out = new java.util.ArrayList<>();
                    for (String n : names) {
                        if (out.size() >= 60) break;
                        out.add(n + "|" + prefs.getString("c:" + n, "") + "|" + chats.get(n)[0] + "|" + prefs.getString("v:" + n, ""));
                    }
                    status.putStringArrayList("chats", out);
                    String h = prefs.getString("hist", "");
                    status.putStringArrayList("hist", h.isEmpty() ? new java.util.ArrayList<>()
                            : new java.util.ArrayList<>(java.util.Arrays.asList(h.split("\n"))));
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
                if (row <= 0) { forget(id); continue; }  // row id unknown, cannot reload it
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
            if (store != null && loadByRow != null) {
                message = loadRow(row, false);
                if (message == null) message = loadRow(row, true);
            }
            if (message == null) {
                if (attempt < 10) worker.schedule(() -> resume(id, row, attempt + 1), 30, TimeUnit.SECONDS);
                else log("FAILED: could not reload message, will retry on next start");
                return;
            }
            Object key = keyOf(message);
            if (key == null) { forget(id); return; }
            // Never delete unless it is exactly the saved message and it is yours.
            if (!id.equals(idField.get(key)) || !fromMeField.getBoolean(key)) {
                forget(id);
                return;
            }
            delete(message, id, 1);
        } catch (Throwable t) {
            log("resume: " + t);
        }
    }

    private void forget(String id) { prefs.edit().remove("p:" + id).apply(); }

    /** Receipt item: finds its status (the one int) and its message (the field of the message type). */
    private Field[] shapeOf(Class<?> c) {
        return itemFields.computeIfAbsent(c, k -> {
            Field status = null, message = null;
            for (Field f : k.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                if (f.getType() == int.class && status == null) status = f;
                else if (messageClass.isAssignableFrom(f.getType()) && message == null) message = f;
            }
            return new Field[]{status, message};
        });
    }

    private final java.util.Map<String, Long> noted = new ConcurrentHashMap<>();

    /** Remember which chats you wrote in, so the settings app can list them. */
    private String previewOf(Object message, String id) {
        String preview = "";
        try {
            for (Field f : stringFields) {
                Object v = f.get(message);
                if (v instanceof String && !v.equals(id) && ((String) v).length() > preview.length()
                        && ((String) v).length() < 500) preview = (String) v;
            }
        } catch (Throwable ignored) { }
        preview = preview.replace('|', ' ').replace('\n', ' ');
        if (preview.length() > 30) preview = preview.substring(0, 30) + "...";
        return preview;
    }

    /** Last 40 results, newest first: time|chat|preview|ok. */
    private synchronized void addHistory(Object message, String id, boolean ok) {
        try {
            Object key = keyOf(message);
            String chat = key == null ? "?" : String.valueOf(jidField.get(key));
            String line = System.currentTimeMillis() + "|" + chat + "|" + previewOf(message, id) + "|" + (ok ? "1" : "0");
            String old = prefs.getString("hist", "");
            String[] rows = old.isEmpty() ? new String[0] : old.split("\n");
            StringBuilder sb = new StringBuilder(line);
            for (int i = 0; i < Math.min(rows.length, 39); i++) sb.append('\n').append(rows[i]);
            prefs.edit().putString("hist", sb.toString()).apply();
        } catch (Throwable t) { log("history: " + t); }
    }

    private void noteChat(String chat, Object message, String id) {
        long now = System.currentTimeMillis();
        Long last = noted.get(chat);
        if (last != null && now - last < 20_000) return;
        noted.put(chat, now);
        String preview = previewOf(message, id);
        prefs.edit().putLong("s:" + chat, now).putString("v:" + chat, preview).apply();
    }

    private void inspect(Object item) {
        try {
            Field[] shape = shapeOf(item.getClass());
            if (shape[0] == null || shape[1] == null) return;
            Object message = shape[1].get(item);
            if (message == null || !messageClass.isInstance(message)) return;
            if (build.getReturnType().isInstance(message)) return;  // a delete notice, never delete those

            Object key = keyOf(message);
            if (key == null) return;
            if (!fromMeField.getBoolean(key)) return;  // only your own
            String chat = String.valueOf(jidField.get(key));
            if (chat.endsWith("@broadcast") || chat.endsWith("@newsletter")) return;
            if (chat.endsWith("@g.us") && !prefs.getBoolean("groups", false)
                    && !prefs.getString("c:" + chat, "").equals("auto")) return;
            noteChat(chat, message, (String) idField.get(key));
            if (!prefs.getBoolean("enabled", true)) return;
            String mode = prefs.getString("c:" + chat, "");
            if (mode.equals("never")) return;

            long delay = -1;
            if (mode.equals("auto")) {
                delay = Math.max(0, Math.min(prefs.getInt("delay", 10), MAX_DELAY_SECONDS));
            } else {
                for (Field f : stringFields) {
                    Object v = f.get(message);
                    if (!(v instanceof String)) continue;
                    long d = delayFor((String) v);
                    if (d >= 0) { delay = d; break; }
                }
            }
            if (delay < 0) return;
            int status = shape[0].getInt(item);
            String id = (String) idField.get(key);
            if (status != READ) {
                if (seen.add(id + ":" + status)) log("status " + status + " (waiting for " + READ + ")");
                return;
            }
            if (!handled.add(id)) return;

            log("BLUE TICK" + (mode.equals("auto") ? " (chat auto)" : "") + ", deleting in " + delay + "s");
            long row = rowOf(message, id);
            prefs.edit().putString("p:" + id, row + "|" + (System.currentTimeMillis() + delay * 1000)).apply();
            worker.schedule(() -> delete(message, id, 1), delay, TimeUnit.SECONDS);
        } catch (Throwable t) {
            log("inspect: " + t + " at " + (t.getStackTrace().length > 0 ? t.getStackTrace()[0] : ""));
        }
    }
    private final Set<String> seen = ConcurrentHashMap.newKeySet();

    /** The row id is the long field that reloads this very message; checked, not assumed. */
    private long rowOf(Object message, String id) {
        try {
            Field known = rowField;
            if (known != null) return known.getLong(message);
            if (store == null || loadByRow == null) return 0;
            for (Field f : longFields) {
                long v = f.getLong(message);
                if (v <= 0) continue;
                Object back = loadRow(v, false);
                if (back != null && id.equals(idField.get(keyOf(back)))) { rowField = f; return v; }
            }
        } catch (Throwable t) { log("row: " + t); }
        return 0;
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
            addHistory(message, id, false);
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
            if (sender == null) { retry(message, id, attempt, "sender not captured"); return; }
            Object revoke;
            if (findBuilder() != null) revoke = build.invoke(builder, message, System.currentTimeMillis());
            else revoke = buildDirect(message);
            if (revoke == null) { retry(message, id, attempt, "nothing built"); return; }
            if (queue.getParameterTypes().length == 2) queue.invoke(sender, revoke, prefs.getBoolean("media", false));
            else queue.invoke(sender, revoke);
            prefs.edit().remove("p:" + id).putInt("total", prefs.getInt("total", 0) + 1).apply();
            log("DELETE QUEUED");
            addHistory(message, id, true);
            if (prefs.getBoolean("toast", true)) toast("Delete for everyone sent");
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            retry(message, id, attempt, android.util.Log.getStackTraceString(cause));
        }
    }
}
