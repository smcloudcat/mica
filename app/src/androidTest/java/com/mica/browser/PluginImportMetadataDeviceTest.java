package com.mica.browser;

import android.content.ContentResolver;
import android.content.Context;
import android.content.ContextWrapper;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.test.AndroidTestCase;
import android.test.mock.MockContentProvider;
import android.test.mock.MockContentResolver;

/** Isolated metadata checks: no Activity, user provider, preferences, or plugin storage. */
@SuppressWarnings("deprecation")
public final class PluginImportMetadataDeviceTest extends AndroidTestCase {
    private static final Uri URI = Uri.parse("content://import-metadata/script.user.js");

    private static final class Provider extends MockContentProvider {
        String[] projection;
        Cursor cursor;
        RuntimeException failure;

        @Override public Cursor query(Uri uri, String[] projection, String selection,
                String[] selectionArgs, String sortOrder) {
            this.projection = projection;
            if (failure != null) throw failure;
            return cursor;
        }
    }

    private static Context context(Provider provider) {
        MockContentResolver resolver = new MockContentResolver();
        resolver.addProvider("import-metadata", provider);
        return new ContextWrapper(null) {
            @Override public ContentResolver getContentResolver() { return resolver; }
        };
    }

    public void testDisplayNameOnlyProjectionAndCursorClosed() {
        Provider provider = new Provider();
        MatrixCursor cursor = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME});
        cursor.addRow(new Object[]{"picked.user.js"});
        provider.cursor = cursor;
        assertEquals("picked.user.js", MainActivity.displayNameOf(context(provider), URI));
        assertEquals(1, provider.projection.length);
        assertEquals(OpenableColumns.DISPLAY_NAME, provider.projection[0]);
        assertTrue(cursor.isClosed());
    }

    public void testProviderExceptionFallsBackWithoutUserProvider() {
        Provider provider = new Provider();
        provider.failure = new SecurityException("fake denied provider");
        assertEquals("script.user.js", MainActivity.displayNameOf(context(provider), URI));
    }

    public void testMissingNameClosesCursorAndFallsBack() {
        Provider provider = new Provider();
        MatrixCursor cursor = new MatrixCursor(new String[]{"other"});
        cursor.addRow(new Object[]{"ignored"});
        provider.cursor = cursor;
        assertEquals("script.user.js", MainActivity.displayNameOf(context(provider), URI));
        assertTrue(cursor.isClosed());
    }

    public void testCursorExceptionStillClosesAndFallsBack() {
        Provider provider = new Provider();
        MatrixCursor cursor = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME}) {
            @Override public String getString(int column) {
                throw new IllegalStateException("fake cursor read failure");
            }
        };
        cursor.addRow(new Object[]{"unread"});
        provider.cursor = cursor;
        assertEquals("script.user.js", MainActivity.displayNameOf(context(provider), URI));
        assertTrue(cursor.isClosed());
    }

    public void testNullCursorAndNoPathUseDefaultName() {
        assertEquals("script.user.js", MainActivity.displayNameOf(context(new Provider()),
                Uri.parse("content://import-metadata")));
    }
}
