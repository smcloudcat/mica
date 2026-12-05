package com.mica.browser.app;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 全局线程调度。
 *
 * <p>原来代码里散落着 37 处 {@code new Thread(...)}：没有名字、不能取消、出问题也没法统一
 * 收口。这里提供三种用途明确的执行器：
 * <ul>
 *   <li>{@link #io()}：网络 / 磁盘（可并发，数量有上限）</li>
 *   <li>{@link #single()}：需要串行的后台任务（订阅解析、插件安装）</li>
 *   <li>{@link #main()}：主线程投递，替换各处零散的 Handler</li>
 * </ul>
 * 所有线程都是 daemon，进程退出时不会拖住。
 */
public final class AppExecutors {

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile ExecutorService io;
    private static volatile ExecutorService single;

    private AppExecutors() {}

    public static ExecutorService io() {
        if (io == null) {
            synchronized (AppExecutors.class) {
                if (io == null) {
                    io = Executors.newFixedThreadPool(4, r -> {
                        Thread t = new Thread(r, "mica-io");
                        t.setDaemon(true);
                        return t;
                    });
                }
            }
        }
        return io;
    }

    public static ExecutorService single() {
        if (single == null) {
            synchronized (AppExecutors.class) {
                if (single == null) {
                    single = Executors.newSingleThreadExecutor(r -> {
                        Thread t = new Thread(r, "mica-bg");
                        t.setDaemon(true);
                        return t;
                    });
                }
            }
        }
        return single;
    }

    public static void run(Runnable r) {
        io().execute(r);
    }

    public static void runSerial(Runnable r) {
        single().execute(r);
    }

    public static void main(Runnable r) {
        MAIN.post(r);
    }

    public static void mainDelayed(Runnable r, long delayMs) {
        MAIN.postDelayed(r, delayMs);
    }
}
