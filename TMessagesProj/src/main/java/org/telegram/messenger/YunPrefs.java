package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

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

    private static final String KEY_VIDEO_BASE_URL = "video_base_url";
    public static final String VIDEO_BASE_URL_DEFAULT = "http://192.168.8.101";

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

    /** 短视频/图片服务的基地址，例如 http://192.168.8.101（不带结尾斜杠）。 */
    public static String getVideoBaseUrl() {
        String value = prefs().getString(KEY_VIDEO_BASE_URL, VIDEO_BASE_URL_DEFAULT);
        if (TextUtils.isEmpty(value)) {
            value = VIDEO_BASE_URL_DEFAULT;
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    public static void setVideoBaseUrl(String value) {
        prefs().edit().putString(KEY_VIDEO_BASE_URL, value).apply();
    }
}
