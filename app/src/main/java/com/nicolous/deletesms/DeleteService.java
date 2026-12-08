package com.nicolous.deletesms;

import android.accessibilityservice.AccessibilityService;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Toast;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Drives WhatsApp's own menus: long-press a read message ending in #d,
 * tap Delete, tap "Delete for everyone". Never taps "Delete for me".
 */
public class DeleteService extends AccessibilityService {
    private static final String TAG = "DeleteSms";
    private static final String TRIGGER = "#d";
    private static final long STEP_MS = 700;
    private static final int MAX_TRIES = 6;

    private final Handler handler = new Handler(Looper.getMainLooper());
    /** Messages already attempted, so a failure never loops. */
    private final Set<String> attempted = new HashSet<>();
    private boolean busy;
    private String pkg;

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (busy) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || root.getPackageName() == null) return;
        pkg = root.getPackageName().toString();

        for (AccessibilityNodeInfo message : byId(root, "message_text")) {
            CharSequence text = message.getText();
            if (text == null || !text.toString().trim().endsWith(TRIGGER)) continue;
            AccessibilityNodeInfo row = rowOf(message);
            if (row == null || !isRead(row)) continue;
            List<AccessibilityNodeInfo> date = byId(row, "date");
            String key = text + "|" + (date.isEmpty() ? "" : date.get(0).getText());
            if (!attempted.add(key)) continue;

            AccessibilityNodeInfo target = message;
            while (target != null && !target.isLongClickable()) target = target.getParent();
            if (target == null) target = row;
            if (target.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
                busy = true;
                handler.postDelayed(() -> tapDelete(0), STEP_MS);
            } else {
                Log.w(TAG, "long press failed");
            }
            return;
        }
    }

    private void tapDelete(int tries) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null && click(find(root, "Delete"))) {
            handler.postDelayed(() -> tapForEveryone(0), STEP_MS);
        } else if (tries < MAX_TRIES) {
            handler.postDelayed(() -> tapDelete(tries + 1), STEP_MS);
        } else {
            abort("Delete button not found");
        }
    }

    private void tapForEveryone(int tries) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null && click(find(root, "Delete for everyone"))) {
            Toast.makeText(this, "Delete for everyone tapped", Toast.LENGTH_SHORT).show();
            handler.postDelayed(() -> {
                // Some versions ask once more with an OK button.
                AccessibilityNodeInfo r = getRootInActiveWindow();
                if (r != null) click(find(r, "OK"));
                busy = false;
            }, STEP_MS);
        } else if (tries < MAX_TRIES) {
            handler.postDelayed(() -> tapForEveryone(tries + 1), STEP_MS);
        } else {
            abort("\"Delete for everyone\" not offered");
        }
    }

    private void abort(String why) {
        Log.w(TAG, why);
        Toast.makeText(this, why, Toast.LENGTH_LONG).show();
        performGlobalAction(GLOBAL_ACTION_BACK);
        busy = false;
    }

    private List<AccessibilityNodeInfo> byId(AccessibilityNodeInfo node, String id) {
        return node.findAccessibilityNodeInfosByViewId(pkg + ":id/" + id);
    }

    /** The direct child of the chat list that contains this node. */
    private AccessibilityNodeInfo rowOf(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo parent = node.getParent();
        while (parent != null) {
            if ("android:id/list".equals(parent.getViewIdResourceName())) return node;
            node = parent;
            parent = node.getParent();
        }
        return null;
    }

    /** Only your own messages carry a status icon; "Read" is the blue tick. */
    private boolean isRead(AccessibilityNodeInfo row) {
        for (AccessibilityNodeInfo status : byId(row, "status")) {
            CharSequence d = status.getContentDescription();
            Log.d(TAG, "status=" + d);
            if (d != null && d.toString().trim().equalsIgnoreCase("Read")) return true;
        }
        return false;
    }

    /** Exact match on text or content description. */
    private AccessibilityNodeInfo find(AccessibilityNodeInfo node, String label) {
        if (node == null) return null;
        if (matches(node.getText(), label) || matches(node.getContentDescription(), label)) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo hit = find(node.getChild(i), label);
            if (hit != null) return hit;
        }
        return null;
    }

    private static boolean matches(CharSequence value, String label) {
        return value != null && value.toString().trim().equalsIgnoreCase(label);
    }

    private boolean click(AccessibilityNodeInfo node) {
        while (node != null && !node.isClickable()) node = node.getParent();
        return node != null && node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    @Override
    public void onInterrupt() {
        handler.removeCallbacksAndMessages(null);
        busy = false;
    }
}
