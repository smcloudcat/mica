package com.mica.browser.browser;

import android.content.Context;
import android.os.Looper;
import android.util.Log;

import com.mica.browser.app.AppExecutors;
import com.mica.browser.data.Db;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Application-scoped serial writer; never captures an Activity, BrowserTab or WebView. */
public final class TabSessionRepository {
    private static TabSessionRepository instance;
    private final Db database;
    private final ExecutorService writer;
    private final TabSnapshotQueue queue;

    public static synchronized TabSessionRepository get(Context context) {
        if (instance == null) instance = new TabSessionRepository(context.getApplicationContext());
        return instance;
    }

    private TabSessionRepository(Context application) {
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
        return queue.awaitIdle(timeout, unit);
    }

    /** Device fixture must drain before closing its isolated database or restoring singletons. */
    public void shutdownForTests() { writer.shutdown(); }

    public long newOwner() { return queue.newOwner(); }

    /** Best effort only: process death before the worker commits can lose the newest snapshot. */
    public void save(long owner, TabSnapshot snapshot) { queue.save(owner, snapshot); }

    /**
     * Restore remains synchronous for the current startup contract. A recreated Activity first
     * sees the newest pending immutable snapshot instead of racing a not-yet-committed write.
     */
    public TabSnapshot restore(int legacySelectedIndex) {
        TabSnapshot pending = queue.pending();
        if (pending != null) return pending;
        Db.TabSession stored = database.loadTabSession(legacySelectedIndex);
        List<TabSnapshot.Entry> rows = new ArrayList<>();
        for (Db.TabRow row : stored.rows) {
            rows.add(new TabSnapshot.Entry(row.url, row.title, false, false));
        }
        TabSnapshot restored = TabSnapshot.capture(rows, stored.selectedIndex);
        // A concurrent producer may have submitted while the database read was in progress.
        pending = queue.pending();
        return pending != null ? pending : restored;
    }
}
