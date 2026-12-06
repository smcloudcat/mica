package com.mica.browser.app;

import android.content.Context;

/**
 * 进程级 Application 上下文。
 *
 * <p>只有真正拿不到 Context 的地方才用它（日志、崩溃兜底、后台任务）。
 * 能传 Context 就别用静态的 —— 静态引用在测试里很容易变成脏状态。</p>
 */
public final class App {

    private static volatile Context ctx;

    private App() {}

    public static void init(Context c) {
        if (c == null) return;
        ctx = c.getApplicationContext();
    }

    /** 可能为 null（单元测试、极早期初始化阶段），调用方需自行兜底。 */
    public static Context get() {
        return ctx;
    }
}
