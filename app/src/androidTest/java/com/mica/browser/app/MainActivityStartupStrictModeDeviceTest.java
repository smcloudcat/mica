package com.mica.browser.app;

import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.StrictMode;
import android.os.strictmode.Violation;
import android.test.InstrumentationTestCase;
import android.test.InstrumentationTestRunner;
import android.util.Log;

import com.mica.browser.MainActivity;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Opt-in REAL MainActivity startup audit, not an isolated host or process-cold benchmark.
 *
 * Run this class ALONE in a fresh instrumentation invocation on a disposable API29+ AVD:
 * -e micaStartupDisposableAvd I_ACCEPT_REAL_APP_SIDE_EFFECTS
 * -e micaStartupMode report (or assert-zero for the strict acceptance gate).
 * With either argument absent/invalid it never launches MainActivity. Physical devices are
 * rejected even with opt-in. The host must select the dedicated emulator serial explicitly.
 *
 * Instrumentation has already run MicaApp.onCreate: its IO, content providers, class loading
 * before preCreated, and process startup are NOT measured. No preferences, database, plugin,
 * WebView, or proxy APIs are warmed/reset by this test. App state is real: startup may seed
 * plugins, restore tabs/URLs, start a proxy/watchdog, update subscriptions, or show permissions.
 * A fresh Activity is not fresh app data, an OS-cache-cold start, or a process-cold measurement.
 *
 * Window: onActivityPreCreated (before the FIRST line of MainActivity.onCreate, including
 * Prefs.init before super) through five seconds after onActivityPostResumed. This captures
 * bounded async restore deliveries, not completion of arbitrary network/startup work. StrictMode
 * reports only instrumented disk accesses; app suppression/native IO can escape detection.
 * All reported framework/WebView events count in assert-zero; stack origin hints are NOT an
 * allowlist. Report mode is inventory only and MUST NOT be described as a zero-IO pass.
 *
 * Cleanup restores the exact prior MAIN thread policy, unregisters callbacks, removes the
 * deadline callback, and finishes the tracked Activity even when launch/assertion fails.
 * Finish does NOT stop process-global services/workers/proxy: force-stop the target package
 * after the invocation, and discard/reset the dedicated AVD outside this test as appropriate.
 */
@SuppressWarnings("deprecation")
public final class MainActivityStartupStrictModeDeviceTest extends InstrumentationTestCase {
    private static final String TAG = "MainStartupDiskAudit";
    private static final long OBSERVE_AFTER_RESUME_MS = 5000;

    public void testOptInRealMainActivityStartupDiskAudit() throws Exception {
        Bundle args = ((InstrumentationTestRunner) getInstrumentation()).getArguments();
        String mode = args.getString("micaStartupMode", "");
        if (!"I_ACCEPT_REAL_APP_SIDE_EFFECTS".equals(args.getString("micaStartupDisposableAvd"))
                || !("report".equals(mode) || "assert-zero".equals(mode))) {
            Bundle disabled = new Bundle();
            disabled.putString("micaStartupAudit", "DISABLED: explicit disposable-AVD acknowledgment and report/assert-zero mode required; no Activity launched");
            getInstrumentation().sendStatus(0, disabled);
            return;
        }
        assertTrue("Only a disposable API29+ AVD is supported", Build.VERSION.SDK_INT >= 29);
        assertTrue("Refusing physical/unknown device; host must also select the dedicated AVD serial",
                "ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE));

        Application app = (Application) getInstrumentation().getTargetContext().getApplicationContext();
        Audit audit = new Audit();
        try {
            getInstrumentation().runOnMainSync(() -> app.registerActivityLifecycleCallbacks(audit));
            Intent intent = new Intent(getInstrumentation().getTargetContext(), MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            Activity launched = getInstrumentation().startActivitySync(intent);
            assertSame("preCreated must capture the actual framework-launched MainActivity",
                    launched, audit.activity);
            assertTrue("No post-resume audit deadline within 30 seconds (permission/dialog/startup failure?)",
                    audit.closed.await(30, TimeUnit.SECONDS));
            getInstrumentation().waitForIdleSync();
        } finally {
            getInstrumentation().runOnMainSync(() -> {
                audit.closeWindow();
                app.unregisterActivityLifecycleCallbacks(audit);
                if (audit.activity != null && !audit.activity.isDestroyed()) audit.activity.finish();
            });
            // StrictMode may deliver penalties via a later main-loop message. Keep the collector
            // alive across cleanup and idle drains. Cleanup IO itself uses the restored policy.
            getInstrumentation().waitForIdleSync();
            getInstrumentation().runOnMainSync(() -> { });
            getInstrumentation().waitForIdleSync();
        }

        assertTrue("MainActivity never reached onActivityPreCreated", audit.installed);
        assertTrue("MainActivity never reached onActivityPostResumed", audit.resumed);
        assertTrue("Audit policy mask changed before the window closed; coverage is incomplete",
                audit.policyMaskIntact);
        assertEquals("Listener must execute on the real main thread", 0, audit.offMainCallbacks);
        List<Violation> events;
        synchronized (audit.events) { events = new ArrayList<>(audit.events); }
        Bundle result = new Bundle();
        result.putString("micaStartupAudit", "report".equals(mode)
                ? "REPORT_ONLY_NOT_ZERO_IO_ACCEPTANCE" : "STRICT_ZERO_IO_GATE");
        result.putString("micaStartupScope", "Activity preCreated to postResumed+5000ms; Application.onCreate excluded");
        result.putInt("micaStartupDiskViolations", events.size());
        for (int i = 0; i < events.size(); i++) {
            Violation event = events.get(i);
            String stack = Log.getStackTraceString(event);
            // One event per status bundle avoids stuffing a whole startup inventory into Binder.
            Bundle detail = new Bundle();
            detail.putInt("micaStartupEvent", i + 1);
            detail.putString("micaStartupOriginHint", originHint(event));
            detail.putString("micaStartupStack", stack);
            getInstrumentation().sendStatus(0, detail);
            Log.w(TAG, "event=" + (i + 1) + " originHint=" + originHint(event) + "\n" + stack);
        }
        getInstrumentation().sendStatus(0, result);
        if ("assert-zero".equals(mode)) {
            assertEquals("All startup disk violations count, including framework/WebView; inspect report stacks",
                    0, events.size());
        }
    }

    private static String originHint(Violation violation) {
        // Prefer the first app frame as an attribution hint, preserving the full original stack.
        // A WebView/framework call from app code is NOT proof of app-owned disk implementation.
        for (StackTraceElement frame : violation.getStackTrace()) {
            if (frame.getClassName().startsWith("com.mica.browser.")
                    && !frame.getClassName().equals(MainActivityStartupStrictModeDeviceTest.class.getName())) {
                return "app-call-chain: " + frame;
            }
        }
        return "framework/webview-or-unattributed (inspect complete stack)";
    }

    private static final class Audit implements Application.ActivityLifecycleCallbacks {
        final Handler main = new Handler(Looper.getMainLooper());
        final CountDownLatch closed = new CountDownLatch(1);
        final List<Violation> events = new ArrayList<>();
        final Runnable deadline = this::closeWindow;
        volatile MainActivity activity;
        StrictMode.ThreadPolicy previous;
        StrictMode.ThreadPolicy installedPolicy;
        boolean active;
        boolean installed;
        boolean resumed;
        boolean policyMaskIntact;
        int offMainCallbacks;

        @Override public void onActivityPreCreated(Activity target, Bundle state) {
            if (!(target instanceof MainActivity)) return;
            if (activity != null) throw new AssertionError("Unexpected second MainActivity; run this class alone");
            if (Looper.myLooper() != Looper.getMainLooper()) throw new AssertionError("preCreated not on main");
            activity = (MainActivity) target;
            previous = StrictMode.getThreadPolicy();
            // Build from scratch: do not inherit penaltyDeath or an old listener. Exact policy
            // restoration happens in closeWindow, before finish/onPause/onDestroy cleanup.
            installedPolicy = new StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads().detectDiskWrites()
                    .penaltyListener(Runnable::run, violation -> {
                        if (Looper.myLooper() != Looper.getMainLooper()) offMainCallbacks++;
                        synchronized (events) { events.add(violation); }
                    }).build();
            StrictMode.setThreadPolicy(installedPolicy);
            active = true;
            installed = true;
        }

        @Override public void onActivityPostResumed(Activity target) {
            if (target != activity || resumed) return;
            resumed = true;
            main.postDelayed(deadline, OBSERVE_AFTER_RESUME_MS);
        }

        void closeWindow() {
            main.removeCallbacks(deadline);
            if (active) {
                // getThreadPolicy returns a new wrapper, so identity/equals is not valid.
                // Public toString exposes the mask; this cannot prove no temporary suppression
                // or same-mask listener substitution happened inside framework/app code.
                policyMaskIntact = StrictMode.getThreadPolicy().toString()
                        .equals(installedPolicy.toString());
                StrictMode.setThreadPolicy(previous);
                active = false;
            }
            closed.countDown();
        }

        @Override public void onActivityCreated(Activity a, Bundle b) { }
        @Override public void onActivityStarted(Activity a) { }
        @Override public void onActivityResumed(Activity a) { }
        @Override public void onActivityPaused(Activity a) { }
        @Override public void onActivityStopped(Activity a) { }
        @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
        @Override public void onActivityDestroyed(Activity a) { }
    }
}
