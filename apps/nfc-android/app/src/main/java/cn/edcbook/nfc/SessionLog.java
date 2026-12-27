package cn.edcbook.nfc;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

final class SessionLog {
    private static final String TAG = "EDCBookNfc";
    private static final int MAX_MEMORY_CHARS = 512 * 1024;
    private static final StringBuilder text = new StringBuilder();
    private static FileOutputStream output;
    private static boolean initialized;
    private static boolean fileFailureLogged;

    private SessionLog() {}

    @SuppressWarnings("deprecation")
    private static String appVersion(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            final long code = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
            return info.versionName + " (" + code + ")";
        } catch (PackageManager.NameNotFoundException error) {
            return "unknown";
        }
    }

    static synchronized void init(Context context) {
        if (!BuildConfig.DEBUG || initialized) return;
        initialized = true;
        final long now = System.currentTimeMillis();
        text.append("EDCBook NFC session log\n")
                .append("started=").append(format(now, "yyyy-MM-dd HH:mm:ss.SSS")).append('\n')
                .append("device=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
                .append("android=").append(Build.VERSION.RELEASE)
                .append(" sdk=").append(Build.VERSION.SDK_INT).append('\n')
                .append("appVersion=").append(appVersion(context)).append('\n')
                .append("package=").append(context.getPackageName()).append("\n\n");
        try {
            File destination = new File(context.getFilesDir(),
                    "nfc-session-" + format(now, "yyyyMMdd-HHmmss") + ".txt");
            output = new FileOutputStream(destination, true);
            writeFile(text.toString());
        } catch (IOException error) {
            Log.e(TAG, "会话日志文件创建失败", error);
        }
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            e("未捕获异常，thread=" + thread.getName(), error);
            if (previous != null) previous.uncaughtException(thread, error);
        });
        d("会话日志初始化完成");
    }

    static void d(String message) {
        if (!BuildConfig.DEBUG) return;
        append("D", message == null ? "null" : message, null);
    }

    static void e(String message, Throwable error) {
        if (!BuildConfig.DEBUG) return;
        append("E", message == null ? "null" : message, error);
    }

    static String hex(byte[] bytes) {
        if (!BuildConfig.DEBUG) return "";
        if (bytes == null) return "null";
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format(Locale.US, "%02X", value));
        return result.toString();
    }

    static synchronized String snapshot() {
        return text.toString();
    }

    static void createDocument(Activity activity, int requestCode) {
        if (!BuildConfig.DEBUG) return;
        d("请求导出会话日志");
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TITLE,
                "EDCBookNfc-" + format(System.currentTimeMillis(), "yyyyMMdd-HHmmss") + ".txt");
        try {
            activity.startActivityForResult(intent, requestCode);
        } catch (ActivityNotFoundException error) {
            e("系统没有可用的日志保存界面", error);
            throw error;
        }
    }

    static void export(Context context, Uri uri) throws IOException {
        if (!BuildConfig.DEBUG) return;
        if (uri == null) throw new IOException("未选择日志文件");
        try (OutputStream stream = context.getContentResolver().openOutputStream(uri, "wt")) {
            if (stream == null) throw new IOException("无法打开日志文件");
            stream.write(snapshot().getBytes(StandardCharsets.UTF_8));
            stream.flush();
        }
        d("会话日志导出完成");
    }

    private static synchronized void append(String level, String message, Throwable error) {
        final long now = System.currentTimeMillis();
        StringBuilder line = new StringBuilder(message.length() + 80);
        line.append(format(now, "yyyy-MM-dd HH:mm:ss.SSS"))
                .append(" elapsed=").append(SystemClock.elapsedRealtime())
                .append(" thread=").append(Thread.currentThread().getName())
                .append(' ').append(level).append(' ').append(message);
        if (error != null) line.append('\n').append(Log.getStackTraceString(error));
        line.append('\n');
        if (text.length() == 0) text.append("EDCBook NFC session log\n\n");
        text.append(line);
        if (text.length() > MAX_MEMORY_CHARS) {
            text.delete(0, text.length() - MAX_MEMORY_CHARS);
        }
        if ("E".equals(level)) Log.e(TAG, message, error);
        else Log.d(TAG, line.toString());
        writeFile(line.toString());
    }

    private static void writeFile(String value) {
        if (output == null) return;
        try {
            output.write(value.getBytes(StandardCharsets.UTF_8));
            output.flush();
        } catch (IOException error) {
            if (!fileFailureLogged) {
                fileFailureLogged = true;
                Log.e(TAG, "会话日志写入失败", error);
            }
        }
    }

    private static String format(long time, String pattern) {
        return new SimpleDateFormat(pattern, Locale.US).format(new Date(time));
    }
}
