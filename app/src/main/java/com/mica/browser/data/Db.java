package com.mica.browser.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

/** 历史记录与书签（SQLite）。 */
public class Db extends SQLiteOpenHelper {

    private static final String NAME = "mica.db";
    private static final int VERSION = 1;
    private static Db instance;

    public static class Item {
        public long id;
        public String url = "";
        public String title = "";
        public long ts;
        public int visits;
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
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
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
        } catch (Exception ignored) {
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
        } catch (Exception ignored) {
        }
        return out;
    }

    public void deleteHistory(String url) {
        try {
            getWritableDatabase().delete("history", "url=?", new String[]{url});
        } catch (Exception ignored) {
        }
    }

    public void clearHistory() {
        try {
            getWritableDatabase().delete("history", null, null);
        } catch (Exception ignored) {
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
        } catch (Exception ignored) {
        }
    }

    public void removeBookmark(String url) {
        try {
            getWritableDatabase().delete("bookmarks", "url=?", new String[]{url});
        } catch (Exception ignored) {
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
        } catch (Exception ignored) {
        }
        return out;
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
