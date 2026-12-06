package com.mica.browser;

import android.app.Application;

import com.mica.browser.app.App;
import com.mica.browser.app.CrashLog;
import com.mica.browser.app.Logs;
import com.mica.browser.data.Prefs;
import com.mica.browser.i18n.I18n;
import com.mica.browser.update.UpdateScheduler;
import com.mica.browser.web.AdBlocker;

/** 应用入口：尽早初始化偏好与崩溃日志（进程起来后立刻生效）。 */
public class MicaApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        App.init(this);
        Prefs.init(this);
        // 语言要在任何界面取词之前定好（自绘视图从静态出口拿文案）
        I18n.init(this);
        CrashLog.install(this);
        // 留一条启动痕迹：排查用户问题时能确认版本、构建类型与日志级别
        Logs.d("boot", "Mica 启动 · 详细日志=" + Logs.verbose()
                + " · SDK=" + android.os.Build.VERSION.SDK_INT);
        // 广告规则在后台线程解析，不占启动时间
        AdBlocker.init(this);
        // 自动检查更新（24h 内只查一次，失败静默）
        UpdateScheduler.onCreate(this);
    }
}
