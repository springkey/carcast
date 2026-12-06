package com.carcast.gw;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Path;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * 车机网页 → 手机 的触控注入（v1.8.0）。
 *
 * 普通应用没有 INJECT_EVENTS 权限，免 root 的唯一正当路径是 AccessibilityService：
 * 用户必须在系统设置里手动开启「车映投屏 控制」，之后才能 dispatchGesture 模拟点击/滑动。
 * 本类不做任何常驻监听（onAccessibilityEvent 空实现），只在收到 /input 时出手。
 */
public class InputInjector extends AccessibilityService {

    private static volatile InputInjector sInst;
    private static Handler main;

    public static boolean ready() {
        return sInst != null;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInst = this;
        main = new Handler(Looper.getMainLooper());
        Live.ctrlOn = true;
        DiagLog.log("ctrl_on", "车机控制已开启");
    }

    @Override
    public boolean onUnbind(Intent intent) {
        sInst = null;
        Live.ctrlOn = false;
        DiagLog.log("ctrl_off", "车机控制已关闭");
        return super.onUnbind(intent);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 不监听事件：本服务只用于注入手势
    }

    @Override
    public void onInterrupt() {
    }

    // ------------------------------------------------------------------ 指令分发

    /** 车机网页发来的归一化指令，返回 JSON 给页面 */
    static String handle(String json) {
        Live.inputCount++;
        if (json == null || json.length() == 0) return "{\"ok\":false,\"err\":\"empty\"}";
        final InputInjector s = sInst;
        if (s == null) return "{\"ok\":false,\"err\":\"noctrl\"}";
        final String k = str(json, "k");
        if (k == null) return "{\"ok\":false,\"err\":\"nokey\"}";

        final int W = Live.shotW > 0 ? Live.shotW : 1080;
        final int H = Live.shotH > 0 ? Live.shotH : 2340;

        if ("tap".equals(k)) {
            float x = px(num(json, "x", 0.5f), W), y = px(num(json, "y", 0.5f), H);
            s.tap(x, y);
            return "{\"ok\":true,\"k\":\"tap\"}";
        }
        if ("swipe".equals(k)) {
            float x1 = px(num(json, "x1", 0.5f), W), y1 = px(num(json, "y1", 0.5f), H);
            float x2 = px(num(json, "x2", 0.5f), W), y2 = px(num(json, "y2", 0.5f), H);
            long ms = (long) Math.max(60f, Math.min(1500f, num(json, "ms", 220f)));
            s.swipe(x1, y1, x2, y2, ms);
            return "{\"ok\":true,\"k\":\"swipe\"}";
        }
        if ("key".equals(k)) {
            String v = str(json, "v");
            boolean ok = s.key(v);
            return "{\"ok\":" + (ok ? "true" : "false") + ",\"k\":\"key\"}";
        }
        if ("text".equals(k)) {
            String v = str(json, "v");
            boolean ok = s.text(v);
            return "{\"ok\":" + (ok ? "true" : "false") + ",\"k\":\"text\"}";
        }
        return "{\"ok\":false,\"err\":\"unknown\"}";
    }

    private static float px(float n, int size) {
        return Math.max(0f, Math.min(1f, n)) * size;
    }

    // ------------------------------------------------------------------ 手势注入

    private void tap(final float x, final float y) {
        post(new Runnable() {
            public void run() {
                Path p = new Path();
                p.moveTo(x, y);
                GestureDescription.Builder b = new GestureDescription.Builder();
                b.addStroke(new GestureDescription.StrokeDescription(p, 0, 60));
                dispatchGesture(b.build(), null, null);
            }
        });
    }

    private void swipe(final float x1, final float y1, final float x2, final float y2, final long ms) {
        post(new Runnable() {
            public void run() {
                Path p = new Path();
                p.moveTo(x1, y1);
                p.lineTo(x2, y2);
                GestureDescription.Builder b = new GestureDescription.Builder();
                b.addStroke(new GestureDescription.StrokeDescription(p, 0, ms));
                dispatchGesture(b.build(), null, null);
            }
        });
    }

    private void post(Runnable r) {
        if (main != null) main.post(r);
        else r.run();
    }

    /** 全局按键：返回 / 主页 / 最近任务 / 通知栏 */
    private boolean key(String v) {
        if (v == null) return false;
        int action;
        if ("back".equals(v)) action = GLOBAL_ACTION_BACK;
        else if ("home".equals(v)) action = GLOBAL_ACTION_HOME;
        else if ("recents".equals(v)) action = GLOBAL_ACTION_RECENTS;
        else if ("notify".equals(v)) action = GLOBAL_ACTION_NOTIFICATIONS;
        else return false;
        boolean ok = performGlobalAction(action);
        DiagLog.log("input_key", v + " ok=" + ok);
        return ok;
    }

    /** 往当前焦点输入框写字 */
    private boolean text(String v) {
        if (v == null) return false;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        AccessibilityNodeInfo f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (f == null) {
            DiagLog.log("input_text", "没有聚焦的输入框");
            return false;
        }
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, v);
        boolean ok = f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        DiagLog.log("input_text", "len=" + v.length() + " ok=" + ok);
        return ok;
    }

    // ------------------------------------------------------------------ 极简 JSON 取值

    private static String str(String j, String key) {
        String p = "\"" + key + "\"";
        int i = j.indexOf(p);
        if (i < 0) return null;
        i = j.indexOf(':', i + p.length());
        if (i < 0) return null;
        i++;
        while (i < j.length() && (j.charAt(i) == ' ' || j.charAt(i) == '"')) i++;
        int e = i;
        while (e < j.length() && j.charAt(e) != '"' && j.charAt(e) != ',' && j.charAt(e) != '}') e++;
        return j.substring(i, e);
    }

    private static float num(String j, String key, float def) {
        String v = str(j, key);
        if (v == null) return def;
        try {
            return Float.parseFloat(v);
        } catch (Throwable t) {
            return def;
        }
    }
}
