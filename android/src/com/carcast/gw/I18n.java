package com.carcast.gw;

import java.util.Locale;

/**
 * 极简双语取词（v1.9.1）：中文系统用中文，其余语言用英文。
 *
 * 为什么不用 values-* 资源表：界面文案大量拼接（状态行、自检结论、日志标题），
 * 拆成资源要额外处理占位符与语序，反而更难维护；这里统一成 T(zh, en) 直取。
 * 系统切语言时 Activity 未在 configChanges 里声明 locale，会被重建，refresh() 随之重读。
 */
public final class I18n {

    public static volatile boolean EN = false;

    public static void refresh() {
        Locale l = Locale.getDefault();
        EN = !(l != null && "zh".equalsIgnoreCase(l.getLanguage()));
    }

    public static String T(String zh, String en) {
        return EN ? en : zh;
    }

    private I18n() {
    }
}
