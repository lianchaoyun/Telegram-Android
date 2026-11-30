package org.telegram.messenger;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * 临时诊断工具：把未捕获的闪退堆栈保存到本地并发通知，
 * 下次启动时由主界面弹出，方便截图/复制给开发者定位问题。
 */
public final class YunCrashReporter {

    private static boolean installed;

    private YunCrashReporter() {
    }

    public static void install() {
        if (installed || ApplicationLoader.applicationContext == null) {
            return;
        }
        installed = true;
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, exception) -> {
            try {
                StringWriter stringWriter = new StringWriter();
                exception.printStackTrace(new PrintWriter(stringWriter));
                String stack = stringWriter.toString();
                if (stack.length() > 4000) {
                    stack = stack.substring(0, 4000);
                }
                ApplicationLoader.applicationContext
                        .getSharedPreferences("yun_crash", Context.MODE_PRIVATE)
                        .edit()
                        .putString("last", stack)
                        .putLong("time", System.currentTimeMillis())
                        .commit();
                showNotification(stack);
            } catch (Throwable ignore) {
            }
            if (previous != null) {
                previous.uncaughtException(thread, exception);
            }
        });
    }

    private static void showNotification(String stack) {
        Context context = ApplicationLoader.applicationContext;
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                    new NotificationChannel("yun_crash", "崩溃日志", NotificationManager.IMPORTANCE_HIGH));
        }
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(context, "yun_crash")
                : new Notification.Builder(context);
        builder.setSmallIcon(R.drawable.notification);
        builder.setContentTitle("Yun 闪退日志（请截图发给开发者）");
        builder.setContentText(stack.length() > 200 ? stack.substring(0, 200) : stack);
        builder.setStyle(new Notification.BigTextStyle().bigText(stack));
        builder.setAutoCancel(true);
        try {
            manager.notify(987654321, builder.build());
        } catch (Throwable ignore) {
        }
    }

    public static String takeLastCrash() {
        try {
            SharedPreferences prefs = ApplicationLoader.applicationContext
                    .getSharedPreferences("yun_crash", Context.MODE_PRIVATE);
            String last = prefs.getString("last", null);
            long time = prefs.getLong("time", 0);
            prefs.edit().clear().apply();
            if (last != null && System.currentTimeMillis() - time < 24 * 60 * 60 * 1000L) {
                return last;
            }
        } catch (Throwable ignore) {
        }
        return null;
    }
}
