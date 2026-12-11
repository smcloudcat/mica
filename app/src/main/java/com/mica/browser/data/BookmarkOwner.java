package com.mica.browser.data;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/** Bounded per-screen bookmark work. No Android/UI objects belong in Store or jobs. */
public final class BookmarkOwner {
    public interface Store {
        boolean query(String url);
        boolean toggle(String url, String title);
    }
    public interface Delivery { boolean post(Runnable runnable); }
    public interface Listener {
        void result(long tabId, String url, boolean marked, boolean mutation, RuntimeException error);
    }
    private static final class Job {
        final long tabId, generation;
        final String url, title;
        final boolean mutation;
        Job(long tabId, String url, String title, long generation, boolean mutation) {
            this.tabId = tabId; this.url = url; this.title = title;
            this.generation = generation; this.mutation = mutation;
        }
    }
    private final Executor worker;
    private final Delivery delivery;
    private final Store store;
    private Listener listener;
    private long tabId, generation;
    private String url;
    private Job pendingRead, pendingToggle;
    private boolean running, toggleBusy, closed;

    public BookmarkOwner(Executor worker, Delivery delivery, Store store, Listener listener) {
        this.worker = worker; this.delivery = delivery; this.store = store; this.listener = listener;
    }

    /** Select null URL for home/no page. Same-key updates coalesce while work is outstanding. */
    public synchronized boolean select(long id, String selectedUrl) {
        if (closed) return false;
        boolean changed = tabId != id || !java.util.Objects.equals(url, selectedUrl);
        if (changed) { tabId = id; url = selectedUrl; generation++; }
        if (changed || !running) {
            pendingRead = valid(url) ? new Job(id, url, null, generation, false) : null;
            pump();
        }
        return changed;
    }

    /** At most one accepted toggle until its delivery; no caller-runs fallback on rejection. */
    public synchronized boolean toggle(String title) {
        if (closed || toggleBusy || !valid(url)) return false;
        generation++;
        pendingRead = null;
        pendingToggle = new Job(tabId, url, title == null ? "" : title, generation, true);
        toggleBusy = true;
        return pump();
    }

    private static boolean valid(String url) { return url != null && !url.isEmpty(); }

    private boolean pump() {
        if (closed || running) return !closed;
        Job job = pendingToggle != null ? pendingToggle : pendingRead;
        if (job == null) return true;
        if (job.mutation) pendingToggle = null; else pendingRead = null;
        running = true;
        try {
            worker.execute(() -> execute(job));
            return true;
        } catch (RejectedExecutionException e) {
            running = false;
            if (job.mutation) toggleBusy = false;
            pendingRead = null;
            if (listener != null && job.generation == generation && job.tabId == tabId
                    && java.util.Objects.equals(job.url, url)) {
                listener.result(job.tabId, job.url, false, job.mutation, e);
            }
            return false;
        }
    }

    private void execute(Job job) {
        synchronized (this) {
            if (closed) { running = false; return; }
        }
        boolean marked = false;
        RuntimeException error = null;
        try {
            marked = job.mutation ? store.toggle(job.url, job.title) : store.query(job.url);
        } catch (RuntimeException e) { error = e; }
        final boolean value = marked;
        final RuntimeException failure = error;
        synchronized (this) {
            if (closed) { running = false; return; }
            // A rejected/throwing main delivery closes the owner and releases its UI listener.
            try {
                if (!delivery.post(() -> finish(job, value, failure))) {
                    running = false;
                    dispose();
                }
            } catch (RejectedExecutionException rejected) {
                running = false;
                dispose();
            }
        }
    }

    private synchronized void finish(Job job, boolean marked, RuntimeException error) {
        running = false;
        if (job.mutation) toggleBusy = false;
        if (!closed && listener != null && job.generation == generation
                && job.tabId == tabId && java.util.Objects.equals(job.url, url)) {
            listener.result(job.tabId, job.url, marked, job.mutation, error);
        }
        pump();
    }

    /** Already-started SQL may commit; queued work is dropped and all UI references released. */
    public synchronized void dispose() {
        closed = true;
        generation++;
        listener = null;
        pendingRead = null;
        pendingToggle = null;
    }
}
