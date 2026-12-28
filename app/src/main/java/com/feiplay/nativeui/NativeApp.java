package com.feiplay.nativeui;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.server.ControlManager;

/** 复用 Kore core 初始化（Hawk/数据库/本地服务），界面层全新原生。 */
public class NativeApp extends App {
    @Override
    protected void onClientCreate() {
        try { Ui.applyTheme(); } catch (Throwable ignored) {}
        // 崩溃日志（设置-日志与诊断真显示）：写 externalFiles/diagnostics/crash_*.log，保留最近 20 份
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
            try {
                java.io.File dir = new java.io.File(getExternalFilesDir(null), "diagnostics");
                dir.mkdirs();
                String name = "crash_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss",
                        java.util.Locale.ROOT).format(new java.util.Date()) + ".log";
                java.io.FileWriter w = new java.io.FileWriter(new java.io.File(dir, name));
                w.write("FeiPlay 原生版崩溃日志\n线程：" + thread.getName() + "\n");
                java.io.PrintWriter pw = new java.io.PrintWriter(w);
                e.printStackTrace(pw);
                pw.close();
                java.io.File[] logs = dir.listFiles((d, n) -> n.startsWith("crash_"));
                if (logs != null && logs.length > 20) {
                    java.util.Arrays.sort(logs, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
                    for (int i = 0; i < logs.length - 20; i++) logs[i].delete();
                }
            } catch (Throwable ignored) {}
            if (prev != null) prev.uncaughtException(thread, e);
        });
        // 本地服务（9978）供 Python 源代理/本地配置用，后台起不挡首帧。
        new Thread(() -> {
            try { Thread.sleep(1_200); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            try { ControlManager.get().startServer(); } catch (Throwable ignored) {}
        }, "local-server-start").start();
    }
}
