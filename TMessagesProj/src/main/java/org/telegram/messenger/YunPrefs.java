package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 本定制版自己的开关，独立存储。
 * 不往 UserConfig / SharedConfig 里加字段，减少和上游 GitHub 代码的冲突。
 */
public final class YunPrefs {

    public static final String TAB_CHATS = "chats";
    public static final String TAB_CONTACTS = "contacts";
    public static final String TAB_MUSIC = "music";
    public static final String TAB_VIDEO = "video";
    public static final String TAB_SETTINGS = "settings";

    private YunPrefs() {
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("yun_prefs", Context.MODE_PRIVATE);
    }

    public static boolean isTabVisible(String tab) {
        return prefs().getBoolean("tab_" + tab, true);
    }

    public static void setTabVisible(String tab, boolean visible) {
        prefs().edit().putBoolean("tab_" + tab, visible).apply();
    }
}
