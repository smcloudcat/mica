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
 *
 * <h3>哪些线程<b>不能</b>进池</h3>
 * <p>池化只适合「会结束的短任务」。像内核看门狗（{@code Process.waitFor()}）、
 * 内核日志读取（阻塞在 {@code read()}）、DNS 收包循环这类**生命周期等于整个功能
 * 生命期**的线程，一旦塞进固定池就会永久占住一个池位：池子只有 4 个位，占满 4 个
 * 之后所有 IO 任务全部排队 —— 表现为「网络请求莫名卡住」。这类线程用
 * {@link #daemon(String, Runnable)} 起独立线程，统一命名与 daemon 标记，但生命周期
 * 归调用方自己管。</p>
 */
public final class AppExecutors {

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile ExecutorService io;
    private static volatile ExecutorService single;
    private static volatile ExecutorService bulk;

    private AppExecutors() {}

    public static ExecutorService io() {
        if (io == null) {
            synchronized (AppExecutors.class) {
                if (io == null) {
                    io = Executors.newFixedThreadPool(4, factory("io"));
                }
            }
        }
        return io;
    }

    public static ExecutorService single() {
        if (single == null) {
            synchronized (AppExecutors.class) {
                if (single == null) {
                    single = Executors.newSingleThreadExecutor(factory("bg"));
                }
            }
        }
        return single;
    }

    public static void run(Runnable r) {
        io().execute(r);
    }

    /**
     * 长任务执行器：几十秒到几分钟的活（完整版 APK 下载、规则库全量同步）。
     *
     * <p>单独一条线程而不是塞进 {@link #io()}：一次大文件下载会占住池位好几分钟，
     * 期间网页资源加载、图标下载全部延迟 —— 用户感知就是「一更新浏览器就变卡」。</p>
     */
    public static ExecutorService bulk() {
        if (bulk == null) {
            synchronized (AppExecutors.class) {
                if (bulk == null) {
                    bulk = Executors.newSingleThreadExecutor(factory("bulk"));
                }
            }
        }
        return bulk;
    }

    public static void runBulk(Runnable r) {
        bulk().execute(r);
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

    // ---------------------------------------------------------------- 长驻线程

    /**
     * 起一个带名字的独立守护线程，返回线程本身（调用方可用它做 join / interrupt）。
     *
     * <p>给长驻阻塞线程用（看门狗、读流循环、收包循环）。这些不能进 {@link #io()}：
     * 它们不会结束，会永久占用池位把其他 IO 任务饿死。上面的类注释有详述。</p>
     */
    public static Thread daemon(String name, Runnable body) {
        Thread t = build(name, body);
        t.start();
        return t;
    }

    /** 只创建不启动，给需要先把引用存进字段再启动的场景（避免启动即回调的竞态）。 */
    public static Thread daemonThread(String name, Runnable body) {
        return build(name, body);
    }

    private static Thread build(String name, Runnable body) {
        Thread t = new Thread(body, name == null || name.isEmpty() ? "mica-bg" : "mica-" + name);
        t.setDaemon(true);
        return t;
    }

    /** 统一的线程工厂，给自建 Executor 复用（保证命名与 daemon 一致）。 */
    public static java.util.concurrent.ThreadFactory factory(String name) {
        return r -> build(name, r);
    }
}
