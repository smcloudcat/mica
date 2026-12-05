package com.mica.browser;

import android.app.Application;

import com.mica.browser.app.CrashLog;
import com.mica.browser.data.Prefs;

/** 应用入口：尽早初始化偏好与崩溃日志（进程起来后立刻生效）。 */
public class MicaApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        Prefs.init(this);
        CrashLog.install(this);
    }
}
