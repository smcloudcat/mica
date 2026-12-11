package com.mica.browser.data;

import android.content.Context;
import android.database.sqlite.SQLiteException;
import android.test.InstrumentationTestCase;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/** Never launches an Activity, calls Db.get, or reads preferences/production databases. */
@SuppressWarnings("deprecation")
public final class BookmarkDeviceTest extends InstrumentationTestCase {
    private Context context;
    private String name;
    private Db db;
    @Override protected void setUp() throws Exception {
        super.setUp();
        context = getInstrumentation().getTargetContext().getApplicationContext();
        name = "bookmark-device-" + UUID.randomUUID() + ".db";
        assertFalse("mica.db".equals(name));
        assertFalse(context.getDatabasePath(name).exists());
        db = new Db(context, name);
    }
    @Override protected void tearDown() throws Exception {
        try {
            if (db != null) db.close();
            if (context != null && name != null) context.deleteDatabase(name);
        } finally { super.tearDown(); }
    }
    public void testRandomTogglesPersistAndMatchModel() {
        Random random = new Random(42002);
        Set<String> expected = new HashSet<>();
        for (int i = 0; i < 250; i++) {
            String url = "https://isolated.invalid/" + random.nextInt(13);
            boolean marked = !expected.contains(url);
            assertEquals(marked, db.toggleBookmarkChecked(url, "title " + i));
            if (marked) expected.add(url); else expected.remove(url);
            assertEquals(marked, db.isBookmarkedChecked(url));
        }
        db.close(); db = new Db(context, name);
        for (int i = 0; i < 13; i++) {
            String url = "https://isolated.invalid/" + i;
            assertEquals(expected.contains(url), db.isBookmarkedChecked(url));
        }
    }
    public void testInsertAndDeleteFailuresThrowAndRollBack() {
        String url = "https://isolated.invalid/failure";
        db.getWritableDatabase().execSQL("CREATE TRIGGER reject_bookmark_insert BEFORE INSERT ON bookmarks "
                + "BEGIN SELECT RAISE(ABORT, 'test failure'); END");
        try { db.toggleBookmarkChecked(url, "title"); fail("Must throw"); }
        catch (SQLiteException expected) { }
        assertFalse(db.isBookmarkedChecked(url));
        db.getWritableDatabase().execSQL("DROP TRIGGER reject_bookmark_insert");
        assertTrue(db.toggleBookmarkChecked(url, null));
        db.getWritableDatabase().execSQL("CREATE TRIGGER reject_bookmark_delete BEFORE DELETE ON bookmarks "
                + "BEGIN SELECT RAISE(ABORT, 'test failure'); END");
        try { db.toggleBookmarkChecked(url, "title"); fail("Must throw"); }
        catch (SQLiteException expected) { }
        assertTrue(db.isBookmarkedChecked(url));
        db.getWritableDatabase().execSQL("DROP TRIGGER reject_bookmark_delete");
        assertFalse(db.toggleBookmarkChecked(url, "title"));
    }
    public void testStrictQueryDoesNotHideSqlFailure() {
        db.getWritableDatabase().execSQL("DROP TABLE bookmarks");
        try { db.isBookmarkedChecked("https://isolated.invalid/"); fail("Must throw"); }
        catch (SQLiteException expected) { }
    }
}
