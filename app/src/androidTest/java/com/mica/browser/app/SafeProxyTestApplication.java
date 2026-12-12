package com.mica.browser.app;

import android.app.Application;

/**
 * Application for the explicitly selected safe proxy test runner only.
 * Does not initialize MicaApp, App, Prefs, I18n, stores, schedulers, or networking.
 * The target UID and data access permissions are unchanged: this is not a sandbox.
 */
public final class SafeProxyTestApplication extends Application {
    private volatile boolean created;

    @Override public void onCreate() {
        super.onCreate();
        created = true;
    }

    public boolean wasCreated() {
        return created;
    }
}
