package com.mica.browser.app;

import android.app.Activity;
import android.os.Bundle;
import android.widget.FrameLayout;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

/**
 * Debug-only dispatcher probe. This is NOT MainActivity and does not restore browser state.
 * The fallback callback deliberately consumes BACK, so tests never navigate into user tasks.
 */
@android.annotation.TargetApi(33)
public final class BackDispatchTestActivity extends Activity {
    public interface Owner {
        void onCreate(BackDispatchTestActivity activity, FrameLayout root);
        void onResume();
        boolean consumeBack();
        void onFallback();
        void onDestroy();
    }

    public interface Factory { Owner create(); }
    public static volatile Factory factory;
    private Owner owner;
    private OnBackInvokedCallback callback;
    private OnBackInvokedCallback fallback;
    public int registrations;
    public int unregistrations;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Factory current = factory;
        if (current == null) { finish(); return; }
        owner = current.create();
        FrameLayout root = new FrameLayout(this);
        root.setFocusableInTouchMode(true);
        setContentView(root);
        root.requestFocus();
        owner.onCreate(this, root);
        // Same-priority callbacks are dispatched newest first. Keeping a consuming sentinel
        // underneath proves unregister behavior without finishing or exposing another task.
        fallback = () -> owner.onFallback();
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, fallback);
        registerPrimary();
    }

    public void registerPrimary() {
        if (owner == null || callback != null) return;
        callback = () -> {
            if (!owner.consumeBack()) owner.onFallback();
        };
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
        registrations++;
    }

    public void unregisterPrimary() {
        if (callback == null) return;
        getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(callback);
        callback = null;
        unregistrations++;
    }

    @Override protected void onResume() {
        super.onResume();
        if (owner != null) owner.onResume();
    }

    @Override protected void onDestroy() {
        try {
            unregisterPrimary();
            if (fallback != null) {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(fallback);
                fallback = null;
            }
            if (owner != null) owner.onDestroy();
        } finally {
            super.onDestroy();
        }
    }
}
