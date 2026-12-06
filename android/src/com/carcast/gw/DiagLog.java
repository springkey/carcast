package com.carcast.gw;

import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 环形事件日志：记录启动、断流、方向重建、端口变更、客户端回收等关键事件。
 * 用途是定位 r7（切 App 断流）这类"现场不留痕"的问题，界面可查看最近若干条。
 */
public final class DiagLog {

    private static final int CAP = 100;
    private static final String[] LINES = new String[CAP];
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private static int count = 0;
    private static int next = 0;

    public static synchronized void log(String event, String detail) {
        String line = FMT.format(new Date()) + "  " + event
                + (detail == null || detail.length() == 0 ? "" : "  | " + detail);
        LINES[next] = line;
        next = (next + 1) % CAP;
        if (count < CAP) count++;
        Log.i("CarCast", line);
    }

    /** 按时间顺序返回最近的日志（最多 max 条）。 */
    public static synchronized List<String> snapshot(int max) {
        int total = max > 0 && max < count ? max : count;
        List<String> out = new ArrayList<String>(total);
        int start = (next - total + CAP) % CAP;
        for (int i = 0; i < total; i++) {
            String l = LINES[(start + i) % CAP];
            if (l != null) out.add(l);
        }
        return out;
    }

    public static synchronized void clear() {
        for (int i = 0; i < CAP; i++) LINES[i] = null;
        count = 0;
        next = 0;
    }

    public static synchronized int size() {
        return count;
    }

    private DiagLog() {}
}