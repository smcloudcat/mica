package com.mica.browser.data;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.test.InstrumentationTestCase;

import com.mica.browser.browser.TabSnapshot;
import com.mica.browser.browser.TabSnapshotQueue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Real Android SQLite tests. Only unique named test databases are opened/deleted. */
@SuppressWarnings("deprecation")
public final class TabSessionDeviceTest extends InstrumentationTestCase {
    private Context context;
    private String databaseName;
    private Db helper;

    @Override protected void setUp() throws Exception {
        super.setUp();
        context = getInstrumentation().getTargetContext();
        databaseName = "tab-session-device-" + UUID.randomUUID() + ".db";
        assertFalse("A test must never use the production database", "mica.db".equals(databaseName));
        assertFalse(context.getDatabasePath(databaseName).exists());
        helper = new Db(context, databaseName);
    }

    @Override protected void tearDown() throws Exception {
        try {
            if (helper != null) helper.close();
            if (context != null && databaseName != null) context.deleteDatabase(databaseName);
        } finally {
            super.tearDown();
        }
    }

    public void testSuccessfulSnapshotReopensWithMatchingIndexAndIgnoresLegacyIndex() {
        helper.saveTabs(rows("first", "second", "third"), 2);
        helper.close();
        helper = new Db(context, databaseName);
        assertSession(helper.loadTabSession(0), 2, "first", "second", "third");
        helper.saveTabs(rows("replacement", "selected"), 1);
        assertSession(helper.loadTabSession(99), 1, "replacement", "selected");
    }

    public void testTabInsertFailureRollsBackDeletedRowsPartialInsertAndIndex() {
        helper.saveTabs(rows("old-first", "old-selected"), 1);
        String committedRows = storedRows();
        helper.getWritableDatabase().execSQL("CREATE TRIGGER reject_tab BEFORE INSERT ON tabs "
                + "WHEN NEW.url='reject' BEGIN SELECT RAISE(ABORT, 'injected tab failure'); END");
        assertSaveFails(rows("partial-insert", "reject", "never-inserted"), 0);
        assertEquals("Rollback must preserve IDs, order and timestamps too", committedRows, storedRows());
        assertSession(helper.loadTabSession(0), 1, "old-first", "old-selected");
        helper.close();
        helper = new Db(context, databaseName);
        assertSession(helper.loadTabSession(0), 1, "old-first", "old-selected");
    }

    public void testIndexInsertFailureRollsBackRowsAndOldIndex() {
        helper.saveTabs(rows("old-first", "old-selected"), 1);
        helper.getWritableDatabase().execSQL("CREATE TRIGGER reject_index BEFORE INSERT ON tab_session "
                + "BEGIN SELECT RAISE(ABORT, 'injected index failure'); END");
        assertSaveFails(rows("replacement"), 0);
        assertSession(helper.loadTabSession(0), 1, "old-first", "old-selected");
        helper.getWritableDatabase().execSQL("DROP TRIGGER reject_index");
        helper.saveTabs(rows("replacement"), 0);
        assertSession(helper.loadTabSession(1), 0, "replacement");
    }

    public void testVersionTwoMigrationKeepsRowsAndUsesLegacyPrefsIndexUntilSave() {
        createLegacyDatabase(2);
        assertSession(helper.loadTabSession(1), 1, "legacy-first", "legacy-second");
        assertSession(helper.loadTabSession(-9), 0, "legacy-first", "legacy-second");
        assertSession(helper.loadTabSession(99), 0, "legacy-first", "legacy-second");
        // Upgrading alone must not publish a default index over the old Prefs value.
        try (Cursor cursor = helper.getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM tab_session", null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals(0, cursor.getInt(0));
        }
        helper.saveTabs(rows("legacy-first", "legacy-second"), 0);
        helper.close();
        helper = new Db(context, databaseName);
        assertSession(helper.loadTabSession(1), 0, "legacy-first", "legacy-second");
        assertEquals(3, helper.getReadableDatabase().getVersion());
        try (Cursor cursor = helper.getReadableDatabase().rawQuery(
                "SELECT url FROM bookmarks", null)) {
            assertTrue("Migration must preserve unrelated user tables", cursor.moveToFirst());
            assertEquals("bookmark-keep", cursor.getString(0));
        }
    }

    public void testMigrationFailedFirstSaveStillUsesLegacyIndex() {
        createLegacyDatabase(2);
        SQLiteDatabase db = helper.getWritableDatabase();
        db.execSQL("CREATE TRIGGER reject_index BEFORE INSERT ON tab_session "
                + "BEGIN SELECT RAISE(ABORT, 'injected migration save failure'); END");
        assertSaveFails(rows("new"), 0);
        assertSession(helper.loadTabSession(1), 1, "legacy-first", "legacy-second");
    }

    public void testVersionOneMigrationCreatesCompleteEmptySession() {
        createLegacyDatabase(1);
        assertSession(helper.loadTabSession(4), -1);
        helper.saveTabs(rows("new-first", "new-second"), 1);
        assertSession(helper.loadTabSession(0), 1, "new-first", "new-second");
    }

    public void testEmptyClearAndInvalidIndexNeverKeepStaleSelection() {
        helper.saveTabs(rows("first", "second"), 1);
        helper.clearTabs();
        assertSession(helper.loadTabSession(1), -1);
        helper.saveTabs(rows("only"), 99);
        assertSession(helper.loadTabSession(1), 0, "only");
        helper.saveTabs(Collections.emptyList(), 0);
        assertSession(helper.loadTabSession(1), -1);
    }

    public void testQueuedPrivateOnlySnapshotClearsPreviouslyCommittedNormalSession() {
        helper.saveTabs(rows("old-first", "old-selected"), 1);
        List<Runnable> work = new ArrayList<>();
        TabSnapshotQueue queue = databaseQueue(work, new ArrayList<>());
        long owner = queue.newOwner();
        queue.save(owner, TabSnapshot.capture(Collections.singletonList(
                new TabSnapshot.Entry("secret", "secret", false, true)), 0));
        assertSession(helper.loadTabSession(0), 1, "old-first", "old-selected");
        work.remove(0).run();
        assertSession(helper.loadTabSession(1), -1);
    }

    public void testQueuedFailureKeepsCommittedRowsAndSelectionThenRecovers() {
        helper.saveTabs(rows("old-first", "old-selected"), 1);
        String before = storedRows();
        helper.getWritableDatabase().execSQL("CREATE TRIGGER reject_index BEFORE INSERT ON tab_session "
                + "BEGIN SELECT RAISE(ABORT, 'injected queued failure'); END");
        List<Runnable> work = new ArrayList<>();
        List<Exception> failures = new ArrayList<>();
        TabSnapshotQueue queue = databaseQueue(work, failures);
        long owner = queue.newOwner();
        // An empty replacement still deletes rows before inserting metadata: failure must undo it.
        queue.save(owner, TabSnapshot.capture(Collections.emptyList(), -1));
        work.remove(0).run();
        assertEquals(1, failures.size());
        assertEquals(before, storedRows());
        assertSession(helper.loadTabSession(0), 1, "old-first", "old-selected");
        helper.getWritableDatabase().execSQL("DROP TRIGGER reject_index");
        queue.save(owner, TabSnapshot.capture(Collections.emptyList(), -1));
        work.remove(0).run();
        assertSession(helper.loadTabSession(1), -1);
    }

    private TabSnapshotQueue databaseQueue(List<Runnable> work, List<Exception> failures) {
        return new TabSnapshotQueue(work::add, snapshot -> {
            List<Db.TabRow> values = new ArrayList<>();
            for (TabSnapshot.Entry row : snapshot.rows) values.add(new Db.TabRow(row.url, row.title));
            helper.saveTabs(values, snapshot.selectedIndex);
        }, failures::add);
    }

    public void testSnapshotLimitNullRowsAndNullFields() {
        List<Db.TabRow> input = new ArrayList<>();
        input.add(null);
        input.add(new Db.TabRow(null, null));
        for (int i = 1; i < 35; i++) input.add(new Db.TabRow("url-" + i, "title-" + i));
        helper.saveTabs(input, 34);
        Db.TabSession session = helper.loadTabSession(22);
        assertEquals(30, session.rows.size());
        assertEquals(0, session.selectedIndex);
        assertEquals("", session.rows.get(0).url);
        assertEquals("", session.rows.get(0).title);
        assertEquals("url-29", session.rows.get(29).url);
    }

    private void createLegacyDatabase(int version) {
        helper.close();
        try (SQLiteDatabase db = context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null)) {
            db.execSQL("CREATE TABLE history(id INTEGER PRIMARY KEY, url TEXT, title TEXT, ts INTEGER, visits INTEGER)");
            db.execSQL("CREATE TABLE bookmarks(id INTEGER PRIMARY KEY, url TEXT, title TEXT, ts INTEGER)");
            db.execSQL("INSERT INTO bookmarks(url,title,ts) VALUES('bookmark-keep','keep',1)");
            if (version >= 2) {
                db.execSQL("CREATE TABLE tabs(id INTEGER PRIMARY KEY AUTOINCREMENT, url TEXT, title TEXT, idx INTEGER, ts INTEGER)");
                db.execSQL("INSERT INTO tabs(url,title,idx,ts) VALUES('legacy-first','title:legacy-first',0,1)");
                db.execSQL("INSERT INTO tabs(url,title,idx,ts) VALUES('legacy-second','title:legacy-second',1,1)");
            }
            db.setVersion(version);
        }
        helper = new Db(context, databaseName);
    }

    private String storedRows() {
        StringBuilder out = new StringBuilder();
        try (Cursor cursor = helper.getReadableDatabase().rawQuery(
                "SELECT id,url,title,idx,ts FROM tabs ORDER BY idx", null)) {
            while (cursor.moveToNext()) {
                for (int i = 0; i < cursor.getColumnCount(); i++) {
                    out.append(cursor.getString(i)).append('|');
                }
                out.append('\n');
            }
        }
        return out.toString();
    }

    private void assertSaveFails(List<Db.TabRow> rows, int selectedIndex) {
        try {
            helper.saveTabs(rows, selectedIndex);
            fail("insertOrThrow must surface the injected SQLite failure");
        } catch (SQLiteException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    private static List<Db.TabRow> rows(String... urls) {
        List<Db.TabRow> rows = new ArrayList<>();
        for (String url : urls) rows.add(new Db.TabRow(url, "title:" + url));
        return rows;
    }

    private static void assertSession(Db.TabSession session, int selectedIndex, String... urls) {
        assertEquals(selectedIndex, session.selectedIndex);
        List<String> actual = new ArrayList<>();
        for (Db.TabRow row : session.rows) {
            actual.add(row.url);
            assertEquals("title:" + row.url, row.title);
        }
        assertEquals(Arrays.asList(urls), actual);
    }
}
