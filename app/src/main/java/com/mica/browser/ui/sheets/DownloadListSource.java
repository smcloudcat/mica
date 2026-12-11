package com.mica.browser.ui.sheets;

import android.app.DownloadManager;
import android.content.Context;
import android.database.Cursor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/** Application-context-only source. All provider and cursor work belongs on the worker. */
final class DownloadListSource implements ListQueryOwner.Source<List<DownloadListSource.Item>> {
    static final int LIMIT = 30;

    static final class Item {
        final String title;
        final long done;
        final long total;
        final int status;

        Item(String title, long done, long total, int status) {
            this.title = title;
            this.done = done;
            this.total = total;
            this.status = status;
        }
    }

    interface Poster { boolean post(Runnable job); }

    /** Handler.post(false) must not silently strand an active owner. */
    static Executor checkedMain(Poster poster) {
        return job -> {
            if (!poster.post(job)) {
                throw new RejectedExecutionException("Download result Handler rejected delivery");
            }
        };
    }

    private final Context app;

    DownloadListSource(Context context) {
        app = context.getApplicationContext();
    }

    @Override public List<Item> query(String ignored) {
        DownloadManager manager = (DownloadManager) app.getSystemService(Context.DOWNLOAD_SERVICE);
        if (manager == null) throw new IllegalStateException("DownloadManager unavailable");
        DownloadManager.Query query = new DownloadManager.Query();
        query.setFilterByStatus(DownloadManager.STATUS_SUCCESSFUL | DownloadManager.STATUS_RUNNING
                | DownloadManager.STATUS_PENDING | DownloadManager.STATUS_PAUSED
                | DownloadManager.STATUS_FAILED);
        return read(manager.query(query));
    }

    /** Takes ownership even when parsing fails. A missing cursor is a failure, not an empty list. */
    static List<Item> read(Cursor cursor) {
        if (cursor == null) throw new IllegalStateException("DownloadManager returned no cursor");
        try (Cursor c = cursor) {
            int title = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE);
            int done = c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR);
            int total = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES);
            int status = c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS);
            ArrayList<Item> items = new ArrayList<>();
            while (items.size() < LIMIT && c.moveToNext()) {
                items.add(new Item(c.getString(title), c.getLong(done), c.getLong(total),
                        c.getInt(status)));
            }
            return Collections.unmodifiableList(items);
        }
    }
}
