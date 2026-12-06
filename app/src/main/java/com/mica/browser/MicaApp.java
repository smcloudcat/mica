package com.mica.browser;

import android.app.Application;

import com.mica.browser.app.CrashLog;
import com.mica.browser.data.Prefs;
import com.mica.browser.update.UpdateScheduler;
import com.mica.browser.web.AdBlocker;

/** 应用入口：尽早初始化偏好与崩溃日志（进程起来后立刻生效）。 */
public class MicaApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        Prefs.init(this);
        CrashLog.install(this);
        // 广告规则在后台线程解析，不占启动时间
        AdBlocker.init(this);
        // 自动检查更新（24h 内只查一次，失败静默）
        UpdateScheduler.onCreate(this);
    }
}
