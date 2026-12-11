package com.mica.browser.browser;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.mica.browser.app.AppExecutors;
import com.mica.browser.data.Db;
import com.mica.browser.data.Prefs;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Application-scoped serial writer; never captures an Activity, BrowserTab or WebView. */
public final class TabSessionRepository {
    private static TabSessionRepository instance;
    private final Db database;
    private final Context application;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService writer;
    private final TabSnapshotQueue queue;

    public static synchronized TabSessionRepository get(Context context) {
        if (instance == null) instance = new TabSessionRepository(context.getApplicationContext());
        return instance;
    }

    private TabSessionRepository(Context application) {
        this.application = application;
        // Binding a helper does not open SQLite; binding now prevents a queued task from
        // following a subsequently-swapped Db singleton into a different user's/test DB.
        database = Db.get(application);
        writer = Executors.newSingleThreadExecutor(AppExecutors.factory("tab-session"));
        queue = new TabSnapshotQueue(writer, snapshot -> {
            List<Db.TabRow> rows = new ArrayList<>();
            for (TabSnapshot.Entry row : snapshot.rows) rows.add(new Db.TabRow(row.url, row.title));
            // Existing SQLite transaction atomically replaces rows AND selection; failure rolls back.
            database.saveTabs(rows, snapshot.selectedIndex);
        }, error -> Log.w("MicaTabs", "保存标签快照失败，保留上次会话", error));
    }

    /** Device-test barrier only. Never used by lifecycle/save/restore paths. */
    public boolean awaitIdleForTests(long timeout, TimeUnit unit) throws InterruptedException {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Do not wait for session storage on the main thread");
        }
        java.util.concurrent.CountDownLatch drained = new java.util.concurrent.CountDownLatch(1);
        writer.execute(drained::countDown);
        return drained.await(timeout, unit);
    }

    /** Device fixture must drain before closing its isolated database or restoring singletons. */
    public void shutdownForTests() { writer.shutdown(); }

    public long newOwner() { return queue.newOwner(); }

    /** Best effort only: process death before the worker commits can lose the newest snapshot. */
    public void save(long owner, TabSnapshot snapshot) { queue.save(owner, snapshot); }

    public boolean isCurrentOwner(long owner) { return queue.isCurrentOwner(owner); }

    /** Reads SQLite and the legacy preference off-main; applies only to the current owner. */
    public TabSessionRestore.Request restoreAsync(long owner, TabSessionRestore.Callback callback) {
        final long observedGeneration = queue.generation();
        return TabSessionRestore.start(writer, task -> {
                    if (!main.post(task)) throw new java.util.concurrent.RejectedExecutionException("Main looper stopped");
                },
                () -> readCommitted(Prefs.getInt(application, "tab_cur", 0)),
                () -> queue.submittedAfter(observedGeneration),
                () -> queue.isCurrentOwner(owner), callback);
    }

    /** Synchronous worker/test utility; preserves the pending-first compatibility contract. */
    public TabSnapshot restore(int legacySelectedIndex) {
        requireWorker();
        TabSnapshot pending = queue.pending();
        if (pending != null) return pending;
        TabSnapshot committed = readCommitted(legacySelectedIndex);
        pending = queue.pending();
        return pending != null ? pending : committed;
    }

    private static void requireWorker() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Do not read session storage on the main thread");
        }
    }

    /** Production restore fallback must never freeze a pending save that could later fail. */
    private TabSnapshot readCommitted(int legacySelectedIndex) {
        requireWorker();
        Db.TabSession stored = database.loadTabSession(legacySelectedIndex);
        List<TabSnapshot.Entry> rows = new ArrayList<>();
        for (Db.TabRow row : stored.rows) {
            rows.add(new TabSnapshot.Entry(row.url, row.title, false, false));
        }
        return TabSnapshot.capture(rows, stored.selectedIndex);
    }
}
