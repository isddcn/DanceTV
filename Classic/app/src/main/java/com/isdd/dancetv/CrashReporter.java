package com.isdd.dancetv;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 全局崩溃捕获：任何未捕获异常导致闪退前，把版本/设备/完整堆栈写入文件。
 * 优先写到公共 Download/jdtv_crash（用户可取出发给开发者），失败退回 APP 私有目录。
 * 同时记录"上次崩溃文件"到 SharedPreferences，供下次启动弹窗提示。
 */
public final class CrashReporter implements Thread.UncaughtExceptionHandler {
    private static final String TAG = "CrashReporter";
    private static final String PREFS = "crash_reporter";
    private static final String KEY_LAST = "last_crash_file";
    public static final String PUBLIC_DIR = "jdtv_crash";

    private final Context app;
    private final Thread.UncaughtExceptionHandler previous;

    private CrashReporter(Context c) {
        this.app = c.getApplicationContext();
        this.previous = Thread.getDefaultUncaughtExceptionHandler();
    }

    public static void install(Context c) {
        Thread.setDefaultUncaughtExceptionHandler(new CrashReporter(c));
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 上次崩溃日志文件绝对路径，没有则 null。 */
    public static String lastCrashFile(Context c) {
        String p = prefs(c).getString(KEY_LAST, null);
        if (p == null) return null;
        return new File(p).exists() ? p : null;
    }

    public static void clearLastCrash(Context c) {
        prefs(c).edit().remove(KEY_LAST).commit();
    }

    @Override public void uncaughtException(Thread t, Throwable e) {
        String saved = null;
        try { saved = writeCrash(t, e); } catch (Throwable ignored) {}
        if (saved != null) {
            try { prefs(app).edit().putString(KEY_LAST, saved).commit(); } catch (Throwable ignored) {}
        }
        if (previous != null) {
            previous.uncaughtException(t, e);
        } else {
            Log.e(TAG, "uncaught", e);
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(10);
        }
    }

    /** 返回写成功的绝对路径；优先公共目录，失败退回私有目录。 */
    private String writeCrash(Thread t, Throwable e) throws IOException {
        String now = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String fname = "jdtv_crash_" + now + ".txt";
        File dir = new File("/sdcard/Download/" + PUBLIC_DIR);
        File f = new File(dir, fname);
        if (!ensureDir(dir) || !canWrite(dir)) {
            f = new File(app.getExternalFilesDir(null), fname);
            ensureDir(f.getParentFile());
        }
        PrintWriter pw = null;
        try {
            pw = new PrintWriter(new FileWriter(f, false));
            pw.println("========== 舞动TV 崩溃报告 ==========");
            pw.println("崩溃时间: " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()));
            try {
                PackageInfo pi0 = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
                pw.println("应用版本: " + pi0.versionName + " (code " + pi0.versionCode + ")");
            } catch (Exception ex) {
                pw.println("应用版本: 未知 (" + ex + ")");
            }
            pw.println("设备型号: " + Build.MANUFACTURER + " " + Build.MODEL);
            pw.println("系统版本: Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
            pw.println("线程: " + (t == null ? "?" : t.getName()));
            try {
                PackageInfo pi = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
                pw.println("包名: " + pi.packageName + "  安装时间: "
                        + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(pi.firstInstallTime)));
            } catch (Exception ignored) {}
            pw.println("----------------------------------------");
            pw.println("异常堆栈:");
            e.printStackTrace(pw);
            Throwable cause = e.getCause();
            while (cause != null) {
                pw.println("---- Caused by ----");
                cause.printStackTrace(pw);
                cause = cause.getCause();
            }
            pw.println("========================================");
            pw.flush();
            return f.getAbsolutePath();
        } finally {
            if (pw != null) pw.close();
        }
    }

    private static boolean ensureDir(File d) {
        return d != null && (d.exists() || d.mkdirs());
    }

    private static boolean canWrite(File d) {
        try {
            File probe = new File(d, ".probe");
            boolean ok = probe.createNewFile();
            probe.delete();
            return ok;
        } catch (Exception ex) {
            return false;
        }
    }

    /** 列出所有崩溃日志文件（公共目录 + 私有目录），按文件名倒序。 */
    public static File[] listCrashFiles(Context c) {
        java.util.List<File> out = new java.util.ArrayList<>();
        File[] a = new File("/sdcard/Download/" + PUBLIC_DIR).listFiles();
        if (a != null) for (File f : a) if (f.getName().endsWith(".txt")) out.add(f);
        File[] b = c.getExternalFilesDir(null).listFiles();
        if (b != null) for (File f : b) if (f.getName().startsWith("jdtv_crash_") && f.getName().endsWith(".txt")) out.add(f);
        java.util.Collections.sort(out, (x, y) -> y.getName().compareTo(x.getName()));
        return out.toArray(new File[0]);
    }

    public static String readText(File f) {
        StringBuilder sb = new StringBuilder();
        java.io.BufferedReader br = null;
        try {
            br = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
        } catch (Exception ex) {
            sb.append("读取失败: ").append(ex);
        } finally {
            if (br != null) try { br.close(); } catch (Exception ignored) {}
        }
        return sb.toString();
    }
}
