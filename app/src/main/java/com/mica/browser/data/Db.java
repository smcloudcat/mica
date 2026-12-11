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
    /** v2：新增 tabs 表，用于冷启动恢复标签页。 */
    private static final int VERSION = 2;
    /** 最多恢复的标签数，防止异常情况下列表无限增长。 */
    private static final int MAX_TABS = 30;
    private static Db instance;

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

    public static synchronized Db get(Context c) {
        if (instance == null) instance = new Db(c.getApplicationContext());
        return instance;
    }

    private Db(Context c) {
        super(c, NAME, null, VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE history(id INTEGER PRIMARY KEY AUTOINCREMENT, url TEXT UNIQUE, title TEXT, ts INTEGER, visits INTEGER DEFAULT 1)");
        db.execSQL("CREATE TABLE bookmarks(id INTEGER PRIMARY KEY AUTOINCREMENT, url TEXT UNIQUE, title TEXT, ts INTEGER)");
        db.execSQL("CREATE INDEX idx_history_ts ON history(ts DESC)");
        createTabs(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
        if (oldV < 2) createTabs(db);
    }

    private void createTabs(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS tabs("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT, url TEXT, title TEXT,"
                + " idx INTEGER, ts INTEGER)");
    }

    // ---------------------------------------------------------------- 标签会话

    /**
     * 覆盖写入当前标签快照。无痕标签不落盘（隐私），最多保留 {@link #MAX_TABS} 个。
     * 整表替换而不是增量更新，避免残留已关闭的标签。
     */
    public void saveTabs(List<TabRow> rows) {
        SQLiteDatabase db = null;
        try {
            db = getWritableDatabase();
            db.beginTransaction();
            db.delete("tabs", null, null);
            if (rows != null) {
                ContentValues v = new ContentValues();
                int n = 0;
                long now = System.currentTimeMillis();
                for (TabRow r : rows) {
                    if (r == null) continue;
                    if (n >= MAX_TABS) break;
                    v.clear();
                    v.put("url", r.url == null ? "" : r.url);
                    v.put("title", r.title == null ? "" : r.title);
                    v.put("idx", n);
                    v.put("ts", now);
                    db.insert("tabs", null, v);
                    n++;
                }
            }
            db.setTransactionSuccessful();
        } catch (Exception e) {
            android.util.Log.w("MicaDb", "saveTabs 失败: " + e);
        } finally {
            if (db != null) {
                try {
                    db.endTransaction();
                } catch (Exception e) {
                    // 忽略：事务已在 finally 里回滚，endTransaction 失败不改变数据结果
                }
            }
        }
    }

    /** 按原始顺序读出标签快照；没有记录时返回空表。 */
    public List<TabRow> loadTabs() {
        List<TabRow> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT url, title FROM tabs ORDER BY idx ASC", null)) {
            while (c.moveToNext()) {
                out.add(new TabRow(c.getString(0), c.getString(1)));
            }
        } catch (Exception e) {
            android.util.Log.w("MicaDb", "loadTabs 失败: " + e);
        }
        return out;
    }

    public void clearTabs() {
        try {
            getWritableDatabase().delete("tabs", null, null);
        } catch (Exception e) {
            android.util.Log.w("MicaDb", "clearTabs 失败: " + e);
        }
    }

    public void addHistory(String url, String title) {
        if (url == null || url.isEmpty()) return;
        if (url.startsWith("mica://")) return;
        try {
            SQLiteDatabase db = getWritableDatabase();
            ContentValues v = new ContentValues();
            v.put("url", url);
            v.put("title", title == null ? "" : title);
            v.put("ts", System.currentTimeMillis());
            long id = db.insertWithOnConflict("history", null, v, SQLiteDatabase.CONFLICT_IGNORE);
            if (id == -1) {
                ContentValues u = new ContentValues();
                u.put("ts", System.currentTimeMillis());
                if (title != null && !title.isEmpty()) u.put("title", title);
                db.execSQL("UPDATE history SET ts=?, title=COALESCE(NULLIF(?,''),title), visits=visits+1 WHERE url=?",
                        new Object[]{System.currentTimeMillis(), title == null ? "" : title, url});
            }
        } catch (Exception e) {
            Logs.w("db", "记录访问历史失败：" + url, e);
        }
    }

    /** 历史记录总条数，不受分页或筛选上限影响。 */
    public int historyCount() {
        try {
            long count = android.database.DatabaseUtils.queryNumEntries(getReadableDatabase(), "history");
            return (int) Math.min(Integer.MAX_VALUE, count);
        } catch (Exception e) {
            Logs.w("db", "统计历史记录失败", e);
            return 0;
        }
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
        try {
            getWritableDatabase().delete("history", "url=?", new String[]{url});
        } catch (Exception e) {
            Logs.w("db", "删除历史失败：" + url, e);
        }
    }

    public void clearHistory() {
        try {
            getWritableDatabase().delete("history", null, null);
        } catch (Exception e) {
            Logs.w("db", "清空历史失败", e);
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

    public boolean isBookmarked(String url) {
        if (url == null) return false;
        try (Cursor c = getReadableDatabase().rawQuery("SELECT 1 FROM bookmarks WHERE url=? LIMIT 1", new String[]{url})) {
            return c.moveToFirst();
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
