package com.mica.browser.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import com.mica.browser.app.Logs;

import java.util.ArrayList;
import java.util.List;

/** 历史记录、书签与标签会话（SQLite）。 */
public class Db extends SQLiteOpenHelper {

    private static final String NAME = "mica.db";
    /** v3：标签快照与选中索引在同一 SQLite 事务中存储。 */
    private static final int VERSION = 3;
    /** 最多恢复的标签数，防止异常情况下列表无限增长。 */
    private static final int MAX_TABS = 30;
    private static Db instance;
    private final Object historyMutationLock = new Object();
    private final HistoryWriteQueue historyWrites =
            new HistoryWriteQueue(historyMutationLock, this::writeHistory);

    public static class Item {
        public long id;
        public String url = "";
        public String title = "";
        public long ts;
        public int visits;
    }

    /** 标签页的持久化快照（不含 WebView 内部状态）。 */
    public static class TabRow {
        public String url = "";
        public String title = "";

        public TabRow() {
        }

        public TabRow(String url, String title) {
            this.url = url == null ? "" : url;
            this.title = title == null ? "" : title;
        }
    }

    /** Rows and their selected index always describe the same committed snapshot. */
    public static final class TabSession {
        public final List<TabRow> rows;
        public final int selectedIndex;

        private TabSession(List<TabRow> rows, int selectedIndex) {
            this.rows = rows;
            this.selectedIndex = selectedIndex;
        }
    }

    public static synchronized Db get(Context c) {
        if (instance == null) instance = new Db(c.getApplicationContext());
        return instance;
    }

    private Db(Context c) {
        this(c, NAME);
    }

    /** Package-private named helper for isolated device tests; never replaces the singleton. */
    Db(Context c, String databaseName) {
        super(c, databaseName, null, VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE history(id INTEGER PRIMARY KEY AUTOINCREMENT, url TEXT UNIQUE, title TEXT, ts INTEGER, visits INTEGER DEFAULT 1)");
        db.execSQL("CREATE TABLE bookmarks(id INTEGER PRIMARY KEY AUTOINCREMENT, url TEXT UNIQUE, title TEXT, ts INTEGER)");
        db.execSQL("CREATE INDEX idx_history_ts ON history(ts DESC)");
        createTabs(db);
        createTabSession(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
        if (oldV < 2) createTabs(db);
        // No initial row: legacy tabs still use the old Prefs index until the first save.
        if (oldV < 3) createTabSession(db);
    }

    private void createTabSession(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS tab_session("
                + "id INTEGER PRIMARY KEY CHECK(id=1), selected_idx INTEGER NOT NULL)");
    }

    private void createTabs(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS tabs("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT, url TEXT, title TEXT,"
                + " idx INTEGER, ts INTEGER)");
    }

    // ---------------------------------------------------------------- 标签会话

    /**
     * Replace rows and selected index atomically. A failed insert must throw so the
     * delete and every earlier insert roll back; callers must not publish another index.
     * The caller filters incognito tabs before invoking this method.
     */
    public void saveTabs(List<TabRow> rows, int selectedIndex) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("tabs", null, null);
            ContentValues v = new ContentValues();
            int n = 0;
            long now = System.currentTimeMillis();
            if (rows != null) {
                for (TabRow r : rows) {
                    if (r == null) continue;
                    if (n >= MAX_TABS) break;
                    v.clear();
                    v.put("url", r.url == null ? "" : r.url);
                    v.put("title", r.title == null ? "" : r.title);
                    v.put("idx", n);
                    v.put("ts", now);
                    db.insertOrThrow("tabs", null, v);
                    n++;
                }
            }
            db.delete("tab_session", null, null);
            v.clear();
            v.put("id", 1);
            v.put("selected_idx", normalizeTabIndex(selectedIndex, n));
            db.insertOrThrow("tab_session", null, v);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /** A read transaction prevents mixing rows with an index from a later save. */
    public TabSession loadTabSession(int legacySelectedIndex) {
        SQLiteDatabase db = getReadableDatabase();
        db.beginTransaction();
        try {
            List<TabRow> rows = new ArrayList<>();
            try (Cursor c = db.rawQuery(
                    "SELECT url, title FROM tabs ORDER BY idx ASC LIMIT " + MAX_TABS, null)) {
                while (c.moveToNext()) rows.add(new TabRow(c.getString(0), c.getString(1)));
            }
            int selectedIndex = legacySelectedIndex;
            try (Cursor c = db.rawQuery("SELECT selected_idx FROM tab_session WHERE id=1", null)) {
                if (c.moveToFirst()) selectedIndex = c.getInt(0);
            }
            TabSession session = new TabSession(rows, normalizeTabIndex(selectedIndex, rows.size()));
            db.setTransactionSuccessful();
            return session;
        } finally {
            db.endTransaction();
        }
    }

    private static int normalizeTabIndex(int selectedIndex, int size) {
        if (size == 0) return -1;
        return selectedIndex >= 0 && selectedIndex < size ? selectedIndex : 0;
    }

    /** Clear the complete session rather than leaving stale selection metadata. */
    public void clearTabs() {
        try {
            saveTabs(null, -1);
        } catch (Exception e) {
            Logs.w("db", "清空标签快照失败", e);
        }
    }

    /**
     * Non-blocking navigation submission. False means invalid/internal URL or a full/closed
     * queue: drop this visit (no retry, no caller-runs fallback). Title must be read from
     * WebView on the UI thread before calling. The singleton owns only application context.
     */
    public boolean enqueueHistory(String url, String title) {
        if (!isHistoryUrl(url)) return false;
        boolean accepted = historyWrites.offer(url, title, System.currentTimeMillis());
        if (!accepted) Logs.w("db", "History queue full or closed; visit dropped", null);
        return accepted;
    }

    private static boolean isHistoryUrl(String url) {
        return url != null && !url.isEmpty() && !url.startsWith("mica://");
    }

    /** Synchronous compatibility entry point; navigation must use enqueueHistory. */
    public void addHistory(String url, String title) {
        if (!isHistoryUrl(url)) return;
        synchronized (historyMutationLock) {
            writeHistory(url, title, System.currentTimeMillis());
        }
    }

    private void writeHistory(String url, String title, long timestamp) {
        try {
            SQLiteDatabase db = getWritableDatabase();
            ContentValues v = new ContentValues();
            v.put("url", url);
            v.put("title", title == null ? "" : title);
            v.put("ts", timestamp);
            long id = db.insertWithOnConflict("history", null, v, SQLiteDatabase.CONFLICT_IGNORE);
            if (id == -1) {
                db.execSQL("UPDATE history SET ts=?, title=COALESCE(NULLIF(?,''),title), visits=visits+1 WHERE url=?",
                        new Object[]{timestamp, title == null ? "" : title, url});
            }
        } catch (Exception e) {
            // Best effort, same as the previous synchronous API. Do not retry stale visits.
            Logs.w("db", "记录访问历史失败：" + url, e);
        }
    }

    Object historyMutationLockForTest() { return historyMutationLock; }
    boolean awaitHistoryIdleForTest(long timeoutMillis) throws InterruptedException {
        return historyWrites.awaitIdle(timeoutMillis);
    }

    @Override public void close() {
        synchronized (historyMutationLock) {
            historyWrites.close();
            super.close();
        }
    }

    /** 历史记录总条数，不受分页或筛选上限影响。 */
    public int historyCount() {
        try {
            return historyCountChecked();
        } catch (Exception e) {
            Logs.w("db", "统计历史记录失败", e);
            return 0;
        }
    }

    /** Worker-only strict entry point: callers can distinguish SQL failure from zero rows. */
    public int historyCountChecked() {
        long count = android.database.DatabaseUtils.queryNumEntries(getReadableDatabase(), "history");
        return (int) Math.min(Integer.MAX_VALUE, count);
    }

    public List<Item> history(int limit, String filter) {
        List<Item> out = new ArrayList<>();
        try {
            SQLiteDatabase db = getReadableDatabase();
            Cursor c;
            String like = filter == null ? null : "%" + filter + "%";
            if (like == null) {
                c = db.rawQuery("SELECT id,url,title,ts,visits FROM history ORDER BY ts DESC LIMIT ?",
                        new String[]{String.valueOf(limit)});
            } else {
                c = db.rawQuery("SELECT id,url,title,ts,visits FROM history WHERE url LIKE ? OR title LIKE ? ORDER BY ts DESC LIMIT ?",
                        new String[]{like, like, String.valueOf(limit)});
            }
            while (c.moveToNext()) out.add(read(c));
            c.close();
        } catch (Exception e) {
            Logs.w("db", "查询历史失败", e);
        }
        return out;
    }

    public void deleteHistory(String url) {
        synchronized (historyMutationLock) {
            // null is not a valid stored URL; it must not accidentally invalidate all jobs.
            if (url == null) return;
            historyWrites.invalidate(url);
            try {
                getWritableDatabase().delete("history", "url=?", new String[]{url});
            } catch (Exception e) {
                Logs.w("db", "删除历史失败：" + url, e);
            }
        }
    }

    public void clearHistory() {
        try {
            clearHistoryChecked();
        } catch (Exception e) {
            Logs.w("db", "清空历史失败", e);
        }
    }

    /** Worker-only strict entry point; preserves the same pending-visit clear barrier. */
    public void clearHistoryChecked() {
        synchronized (historyMutationLock) {
            // In-flight SQL finishes before this gate; all older pending visits are dropped.
            // Submissions after invalidate() are new visits and may persist after the clear.
            historyWrites.invalidate(null);
            getWritableDatabase().delete("history", null, null);
        }
    }

    public void addBookmark(String url, String title) {
        if (url == null || url.isEmpty()) return;
        try {
            ContentValues v = new ContentValues();
            v.put("url", url);
            v.put("title", title == null ? "" : title);
            v.put("ts", System.currentTimeMillis());
            getWritableDatabase().insertWithOnConflict("bookmarks", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception e) {
            Logs.e("db", "添加书签失败（用户看到收藏成功但未落库）：" + url, e);
        }
    }

    public void removeBookmark(String url) {
        try {
            getWritableDatabase().delete("bookmarks", "url=?", new String[]{url});
        } catch (Exception e) {
            Logs.w("db", "取消书签失败：" + url, e);
        }
    }

    /** Strict worker entry point: SQL failure is not an unbookmarked page. */
    public boolean isBookmarkedChecked(String url) {
        if (url == null) return false;
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM bookmarks WHERE url=? LIMIT 1", new String[]{url})) {
            return c.moveToFirst();
        }
    }

    /** Read and mutate in one SQLite transaction; return only after successful commit. */
    public boolean toggleBookmarkChecked(String url, String title) {
        if (url == null || url.isEmpty()) throw new IllegalArgumentException("Empty bookmark URL");
        SQLiteDatabase db = getWritableDatabase();
        boolean marked;
        db.beginTransaction();
        try {
            try (Cursor c = db.rawQuery("SELECT 1 FROM bookmarks WHERE url=? LIMIT 1", new String[]{url})) {
                marked = !c.moveToFirst();
            }
            if (marked) {
                ContentValues v = new ContentValues();
                v.put("url", url);
                v.put("title", title == null ? "" : title);
                v.put("ts", System.currentTimeMillis());
                db.insertOrThrow("bookmarks", null, v);
            } else {
                if (db.delete("bookmarks", "url=?", new String[]{url}) != 1)
                    throw new IllegalStateException("Bookmark disappeared during toggle");
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return marked;
    }

    public boolean isBookmarked(String url) {
        try {
            return isBookmarkedChecked(url);
        } catch (Exception e) {
            return false;
        }
    }

    public List<Item> bookmarks(String filter) {
        List<Item> out = new ArrayList<>();
        try {
            Cursor c;
            if (filter == null || filter.isEmpty()) {
                c = getReadableDatabase().rawQuery("SELECT id,url,title,ts,0 FROM bookmarks ORDER BY ts DESC", null);
            } else {
                String like = "%" + filter + "%";
                c = getReadableDatabase().rawQuery("SELECT id,url,title,ts,0 FROM bookmarks WHERE url LIKE ? OR title LIKE ? ORDER BY ts DESC",
                        new String[]{like, like});
            }
            while (c.moveToNext()) out.add(read(c));
            c.close();
        } catch (Exception e) {
            Logs.w("db", "查询书签失败", e);
        }
        return out;
    }

    /** Sync-only strict read: unlike UI reads, storage errors must reach the caller. */
    public List<Item> exportBookmarksForSync(int maxRows) {
        if (maxRows < 0 || maxRows > 10000) throw new IllegalArgumentException("Invalid sync row limit");
        List<Item> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,url,title,ts,0 FROM bookmarks ORDER BY url LIMIT ?",
                new String[]{String.valueOf(maxRows + 1)})) {
            while (c.moveToNext()) {
                if (out.size() == maxRows) throw new IllegalStateException("Too many bookmarks to sync");
                out.add(read(c));
            }
        }
        return out;
    }

    /** Add missing URLs in one transaction. Never replace or delete a local bookmark.
     * All input rows must already have passed snapshot validation. */
    public void mergeBookmarksForSync(List<Item> rows) {
        if (rows == null || rows.size() > 10000) throw new IllegalArgumentException("Invalid sync rows");
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (Item row : rows) {
                // Query instead of CONFLICT_IGNORE: IGNORE can hide non-unique constraint errors.
                try (Cursor c = db.rawQuery("SELECT 1 FROM bookmarks WHERE url=? LIMIT 1", new String[]{row.url})) {
                    if (c.moveToFirst()) continue;
                }
                ContentValues v = new ContentValues();
                v.put("url", row.url); v.put("title", row.title); v.put("ts", row.ts);
                db.insertOrThrow("bookmarks", null, v);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private Item read(Cursor c) {
        Item i = new Item();
        i.id = c.getLong(0);
        i.url = c.getString(1);
        i.title = c.getString(2);
        i.ts = c.getLong(3);
        i.visits = c.getInt(4);
        return i;
    }
}
