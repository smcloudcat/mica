package com.mica.browser.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * Debug-only lifecycle shell for instrumentation; absent from release APKs.
 * No browser state is restored. Without a test-installed factory it immediately finishes.
 */
public final class LifecycleTestActivity extends Activity {
    public interface Owner {
        void onCreate(LifecycleTestActivity activity);
        void onResume();
        void onDestroy();
        void onPickerRequest(int requestCode);
    }

    public interface Factory { Owner create(); }
    public static volatile Factory factory;
    private Owner owner;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Factory current = factory;
        if (current == null) { finish(); return; }
        owner = current.create();
        owner.onCreate(this);
    }

    @Override protected void onResume() {
        super.onResume();
        if (owner != null) owner.onResume();
    }

    @Override public void startActivityForResult(Intent intent, int requestCode) {
        // This shell must never launch an external picker, even without an owner.
        if (owner != null) owner.onPickerRequest(requestCode);
    }

    @Override protected void onDestroy() {
        try {
            if (owner != null) owner.onDestroy();
        } finally {
            super.onDestroy();
        }
    }
}
