package com.mica.browser.app;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteDatabase;
import android.test.InstrumentationTestCase;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import com.mica.browser.browser.BrowserTab;
import com.mica.browser.browser.ClosedTabs;
import com.mica.browser.browser.TabManager;
import com.mica.browser.browser.TabSessionRepository;
import com.mica.browser.data.Db;
import com.mica.browser.data.Prefs;
import com.mica.browser.devtools.DevTools;
import com.mica.browser.web.BrowserHost;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Real WebViews, synthetic Activity/Host, and a private database/prefs/files namespace.
 * Run serially: Db/Prefs are process singletons, temporarily swapped and always restored.
 * No MainActivity, public network, VPN, user history, plugins, or user database is used.
 */
@SuppressWarnings("deprecation")
public final class TabManagerDeviceTest extends InstrumentationTestCase {
    private Fixture fixture;

    private static Field field(Class<?> owner, String name) throws Exception {
        Field result = owner.getDeclaredField(name);
        result.setAccessible(true);
        return result;
    }

    private static final class IsolatedContext extends ContextWrapper {
        final String prefix = "tab_device_" + System.nanoTime() + "_";
        final File files;
        final File database;
        IsolatedContext(Context base) {
            super(base);
            files = new File(base.getCacheDir(), prefix + "files");
            if (!files.mkdirs()) throw new AssertionError("Cannot create isolated files directory");
            database = base.getDatabasePath(prefix + "session.db");
        }
        @Override public Context getApplicationContext() { return this; }
        @Override public File getFilesDir() { return files; }
        @Override public File getCacheDir() { return files; }
        @Override public File getNoBackupFilesDir() { return files; }
        @Override public File getDatabasePath(String name) { return database; }
        @Override public SharedPreferences getSharedPreferences(String name, int mode) {
            return super.getSharedPreferences(prefix + name, mode);
        }
        @Override public SQLiteDatabase openOrCreateDatabase(String name, int mode,
                SQLiteDatabase.CursorFactory factory) {
            return super.openOrCreateDatabase(database.getName(), mode, factory);
        }
        @Override public SQLiteDatabase openOrCreateDatabase(String name, int mode,
                SQLiteDatabase.CursorFactory factory, DatabaseErrorHandler handler) {
            return super.openOrCreateDatabase(database.getName(), mode, factory, handler);
        }
    }

    private static final class TestActivity extends Activity {
        TestActivity(Context base) { attachBaseContext(base); }
        // An unattached Activity has no Window from which to obtain a layout inflater.
        @Override public Object getSystemService(String name) {
            return getBaseContext().getSystemService(name);
        }
    }

    private final class Fixture implements TabManager.Host {
        final IsolatedContext context;
        final FrameLayout root;
        final Db database;
        final Object oldDb;
        final Object oldPrefs;
        final Object oldRepository;
        TabSessionRepository repository;
        final Map<Field, Object> devState = new LinkedHashMap<>();
        final List<WebView> created = new ArrayList<>();
        final boolean acceptedCookies;
        final TabManager manager;
        final Map<Long, Integer> starts = new LinkedHashMap<>();
        final Map<Long, CountDownLatch> finishes = new LinkedHashMap<>();
        int selections;
        int countChanges;
        int toasts;
        /** Injects one host callback failure to exercise the reopen rollback path. */
        boolean throwOnceOnSelect;

        Fixture() throws Exception {
            context = new IsolatedContext(getInstrumentation().getTargetContext());
            root = new FrameLayout(context);
            oldDb = field(Db.class, "instance").get(null);
            oldPrefs = field(Prefs.class, "sp").get(null);
            oldRepository = field(TabSessionRepository.class, "instance").get(null);
            for (String name : new String[]{"current", "curUrl", "curTitle", "pickedJson",
                    "lastReport", "lastReportTag", "pickListener", "reportListener"}) {
                Field f = field(DevTools.class, name);
                devState.put(f, f.get(null));
            }
            acceptedCookies = CookieManager.getInstance().acceptCookie();
            Constructor<Db> constructor = Db.class.getDeclaredConstructor(Context.class);
            constructor.setAccessible(true);
            database = constructor.newInstance(context);
            try {
            field(Db.class, "instance").set(null, database);
            field(TabSessionRepository.class, "instance").set(null, null);
            repository = TabSessionRepository.get(context);
            SharedPreferences prefs = context.getSharedPreferences("fixture", Context.MODE_PRIVATE);
            prefs.edit().putBoolean("adblock", false).putBoolean("dev_mode", false)
                    .putInt("night_mode", Prefs.NIGHT_OFF).commit();
            field(Prefs.class, "sp").set(null, prefs);
            BrowserHost browserHost = (BrowserHost) Proxy.newProxyInstance(
                    BrowserHost.class.getClassLoader(), new Class<?>[]{BrowserHost.class},
                    (proxy, method, args) -> {
                        if ("onPageStarted".equals(method.getName())) {
                            BrowserTab tab = (BrowserTab) args[0];
                            starts.put(tab.id, starts.containsKey(tab.id) ? starts.get(tab.id) + 1 : 1);
                        } else if ("onPageFinished".equals(method.getName())) {
                            CountDownLatch latch = finishes.get(((BrowserTab) args[0]).id);
                            if (latch != null) latch.countDown();
                        } else if ("onRenderGone".equals(method.getName())) {
                            managerRenderGone((BrowserTab) args[0]);
                        }
                        return null;
                    });
            manager = new TabManager(new TestActivity(context), browserHost, this);
            // The undo stack is process-wide; keep each test in an isolated state.
            manager.clearRecentlyClosed();
            } catch (Exception | AssertionError error) {
                if (repository != null) repository.shutdownForTests();
                database.close();
                field(TabSessionRepository.class, "instance").set(null, oldRepository);
                field(Db.class, "instance").set(null, oldDb);
                field(Prefs.class, "sp").set(null, oldPrefs);
                CookieManager.getInstance().setAcceptCookie(acceptedCookies);
                for (Map.Entry<Field, Object> state : devState.entrySet()) {
                    state.getKey().set(null, state.getValue());
                }
                throw error;
            }
        }

        private void managerRenderGone(BrowserTab tab) { manager.onRenderGone(tab); }
        @Override public ViewGroup contentHost() { return root; }
        @Override public void toast(String message) { toasts++; }
        @Override public void onTabSelected(BrowserTab tab) {
            selections++;
            if (!created.contains(tab.web)) created.add(tab.web);
            if (throwOnceOnSelect) {
                throwOnceOnSelect = false;
                throw new IllegalStateException("injected host callback failure");
            }
        }
        @Override public void onTabCountChanged() { countChanges++; }

        void threeHomeTabs() {
            for (int i = 0; i < 3; i++) manager.newTab(false);
            assertMounted(manager.current());
        }

        void assertMounted(BrowserTab expected) {
            assertSame(expected, manager.current());
            assertEquals(1, root.getChildCount());
            assertSame(expected.web, root.getChildAt(0));
            assertSame(root, expected.web.getParent());
            assertSame(expected.web, DevTools.currentWeb());
            for (BrowserTab tab : manager.all()) {
                if (tab != expected && tab.web != null) assertNull(tab.web.getParent());
            }
        }

        void dispose() throws Exception {
            try {
                // Do not call closeAll(): it deliberately creates another WebView and saves.
                for (BrowserTab tab : new ArrayList<>(manager.all())) {
                    WebView web = tab.web;
                    if (web == null) continue; // Closed tabs were already destroyed by TabManager.
                    web.setWebViewClient(new WebViewClient());
                    web.setWebChromeClient(new WebChromeClient());
                    web.removeJavascriptInterface("Mica");
                    if (web.getParent() != null) ((ViewGroup) web.getParent()).removeView(web);
                    DevTools.release(web);
                    web.stopLoading();
                    web.destroy();
                    tab.web = null;
                }
                @SuppressWarnings("unchecked")
                Map<WebView, ?> scripts = (Map<WebView, ?>) field(DevTools.class, "START_SCRIPTS").get(null);
                for (WebView web : created) scripts.remove(web);
                manager.all().clear();
                database.close();
                context.getBaseContext().deleteDatabase(context.database.getName());
                context.getSharedPreferences("fixture", Context.MODE_PRIVATE).edit().clear().commit();
                context.getBaseContext().deleteSharedPreferences(context.prefix + "fixture");
                deleteTree(context.files);
            } finally {
                // Restore process state only after tearDown's off-main drain has completed.
                field(TabSessionRepository.class, "instance").set(null, oldRepository);
                field(Db.class, "instance").set(null, oldDb);
                field(Prefs.class, "sp").set(null, oldPrefs);
                CookieManager.getInstance().setAcceptCookie(acceptedCookies);
                for (Map.Entry<Field, Object> state : devState.entrySet()) {
                    state.getKey().set(null, state.getValue());
                }
            }
        }
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        if (file.exists() && !file.delete()) throw new AssertionError("Cannot remove fixture file " + file);
    }

    @Override protected void setUp() throws Exception {
        super.setUp();
        TabSessionRepository previous = (TabSessionRepository)
                field(TabSessionRepository.class, "instance").get(null);
        if (previous != null) assertTrue("Previous session writer must be idle before Db swap",
                previous.awaitIdleForTests(10, TimeUnit.SECONDS));
        final Exception[] failure = new Exception[1];
        getInstrumentation().runOnMainSync(() -> {
            try { fixture = new Fixture(); } catch (Exception error) { failure[0] = error; }
        });
        if (failure[0] != null) throw failure[0];
    }

    @Override protected void tearDown() throws Exception {
        final Exception[] failure = new Exception[1];
        try {
            if (fixture != null) {
                getInstrumentation().runOnMainSync(() -> fixture.manager.invalidatePendingRestore());
                assertTrue("Drain isolated saves before closing DB or restoring singletons",
                        fixture.repository.awaitIdleForTests(10, TimeUnit.SECONDS));
                fixture.repository.shutdownForTests();
            }
            getInstrumentation().runOnMainSync(() -> {
                try { if (fixture != null) fixture.dispose(); } catch (Exception error) { failure[0] = error; }
            });
            if (failure[0] != null) throw failure[0];
        } finally { super.tearDown(); }
    }

    private CountDownLatch blockSessionWorker() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ((java.util.concurrent.ExecutorService) field(TabSessionRepository.class, "writer")
                .get(fixture.repository)).execute(() -> {
            entered.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("Worker release timed out");
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new AssertionError(error);
            }
        });
        assertTrue("Worker did not enter barrier", entered.await(10, TimeUnit.SECONDS));
        return release;
    }

    public void testAsyncRestoreNewTabCancelsOldSessionAndNeverCallsCompletion() throws Throwable {
        fixture.database.saveTabs(Arrays.asList(new Db.TabRow("https://isolated.invalid/old", "old")), 0);
        CountDownLatch release = blockSessionWorker();
        final BrowserTab[] userTab = new BrowserTab[1];
        final boolean[] callback = {false};
        try {
            runTestOnUiThread(() -> {
                fixture.manager.restoreAsync(value -> callback[0] = true);
                fixture.manager.newTab(false);
                userTab[0] = fixture.manager.current();
                userTab[0].isHome = false;
                userTab[0].url = "https://isolated.invalid/user-navigation";
            });
        } finally { release.countDown(); }
        assertTrue(fixture.repository.awaitIdleForTests(10, TimeUnit.SECONDS));
        runTestOnUiThread(() -> {
            assertFalse(callback[0]);
            assertEquals(1, fixture.manager.all().size());
            assertSame(userTab[0], fixture.manager.current());
            assertEquals("https://isolated.invalid/user-navigation", fixture.manager.current().url);
        });
    }

    public void testAsyncRestorePauseWithEmptyTabsPreservesStoredRowsAndSelection() throws Throwable {
        fixture.database.saveTabs(Arrays.asList(new Db.TabRow("", "first"), new Db.TabRow("", "selected")), 1);
        CountDownLatch release = blockSessionWorker();
        CountDownLatch complete = new CountDownLatch(1);
        try {
            runTestOnUiThread(() -> {
                fixture.manager.restoreAsync(value -> complete.countDown());
                fixture.manager.onHostPause();
                fixture.manager.save();
            });
            Db.TabSession stored = fixture.database.loadTabSession(0);
            assertEquals(2, stored.rows.size());
            assertEquals(1, stored.selectedIndex);
        } finally { release.countDown(); }
        assertTrue(complete.await(10, TimeUnit.SECONDS));
        assertTrue(fixture.repository.awaitIdleForTests(10, TimeUnit.SECONDS));
        assertEquals(2, fixture.database.loadTabSession(0).rows.size());
        runTestOnUiThread(() -> assertEquals(1, fixture.manager.currentIndex()));
    }

    public void testAsyncRestoreDisposeDropsCallbackAndWriterBarrierIncludesRestore() throws Throwable {
        fixture.database.saveTabs(Arrays.asList(new Db.TabRow("", "saved")), 0);
        CountDownLatch release = blockSessionWorker();
        final boolean[] callback = {false};
        try {
            runTestOnUiThread(() -> {
                fixture.manager.restoreAsync(value -> callback[0] = true);
                fixture.manager.dispose();
            });
            assertFalse("Writer barrier must include blocked restore tasks",
                    fixture.repository.awaitIdleForTests(1, TimeUnit.MILLISECONDS));
        } finally { release.countDown(); }
        assertTrue(fixture.repository.awaitIdleForTests(10, TimeUnit.SECONDS));
        runTestOnUiThread(() -> {
            assertFalse(callback[0]);
            assertTrue(fixture.manager.all().isEmpty());
            assertEquals(0, fixture.root.getChildCount());
        });
    }

    public void testAsyncSaveDrainsIntoOnlyTheIsolatedDatabase() throws Throwable {
        runTestOnUiThread(() -> {
            fixture.manager.newTab(false);
            BrowserTab normal = fixture.manager.current();
            normal.isHome = false;
            normal.url = "https://isolated.invalid/session";
            normal.title = "isolated-title";
            fixture.manager.save();
        });
        assertTrue(fixture.repository.awaitIdleForTests(10, TimeUnit.SECONDS));
        Db.TabSession saved = fixture.database.loadTabSession(99);
        assertEquals(1, saved.rows.size());
        assertEquals("https://isolated.invalid/session", saved.rows.get(0).url);
        assertEquals(0, saved.selectedIndex);
        assertSame(fixture.database, field(Db.class, "instance").get(null));
        assertSame(fixture.repository, field(TabSessionRepository.class, "instance").get(null));
        runTestOnUiThread(() -> {
            fixture.manager.all().get(0).incognito = true;
            fixture.manager.save();
        });
        assertTrue(fixture.repository.awaitIdleForTests(10, TimeUnit.SECONDS));
        assertTrue(fixture.database.loadTabSession(0).rows.isEmpty());
    }

    public void testCloseFirstBackgroundKeepsLastTabIdentityAndAttachment() throws Throwable {
        runTestOnUiThread(() -> assertBackgroundRemoval(0));
    }

    public void testCloseMiddleBackgroundKeepsLastTabIdentityAndAttachment() throws Throwable {
        runTestOnUiThread(() -> assertBackgroundRemoval(1));
    }

    private void assertBackgroundRemoval(int removedIndex) {
        Fixture f = fixture;
        f.threeHomeTabs();
        BrowserTab current = f.manager.current();
        WebView currentWeb = current.web;
        BrowserTab removed = f.manager.at(removedIndex);
        int selections = f.selections;
        f.manager.close(removedIndex);
        assertEquals(2, f.manager.all().size());
        assertEquals(1, f.manager.currentIndex());
        assertSame(currentWeb, current.web);
        assertNull(removed.web);
        assertEquals(selections, f.selections);
        assertEquals(1, f.countChanges);
        f.assertMounted(current);
    }

    public void testCloseLastBackgroundKeepsFirstTabIdentityAndAttachment() throws Throwable {
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            f.threeHomeTabs();
            f.manager.select(0);
            BrowserTab current = f.manager.current();
            BrowserTab removed = f.manager.at(2);
            int selections = f.selections;
            f.manager.close(2);
            assertNull(removed.web);
            assertEquals(0, f.manager.currentIndex());
            assertEquals(selections, f.selections);
            assertEquals(1, f.countChanges);
            f.assertMounted(current);
        });
    }

    public void testCloseCurrentLastMountsPreviousExistingWebView() throws Throwable {
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            f.threeHomeTabs();
            BrowserTab previous = f.manager.at(1);
            WebView existing = previous.web;
            BrowserTab removed = f.manager.current();
            f.manager.close(2);
            assertNull(removed.web);
            assertSame(existing, previous.web);
            assertEquals(1, f.manager.currentIndex());
            f.assertMounted(previous);
        });
    }

    public void testCloseCurrentFirstAndMiddleMountSuccessor() throws Throwable {
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            f.threeHomeTabs();
            f.manager.select(1);
            BrowserTab last = f.manager.at(2);
            f.manager.close(1);
            f.assertMounted(last);
            f.manager.select(0);
            f.manager.close(0);
            assertEquals(1, f.manager.all().size());
            f.assertMounted(last);
        });
    }

    public void testCloseOnlyTabCreatesAndMountsFreshHome() throws Throwable {
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            f.manager.newTab(false);
            BrowserTab removed = f.manager.current();
            f.manager.close(0);
            assertNull(removed.web);
            assertEquals(1, f.manager.all().size());
            assertNotSame(removed, f.manager.current());
            assertFalse(f.manager.current().incognito);
            assertTrue(f.manager.current().isHome);
            f.assertMounted(f.manager.current());
        });
    }

    public void testRenderGoneBackgroundCurrentAndOnlyTabStayMounted() throws Throwable {
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            f.threeHomeTabs();
            BrowserTab current = f.manager.current();
            BrowserTab first = f.manager.at(0);
            assertTrue(first.web.getWebViewClient().onRenderProcessGone(first.web, null));
            assertNull(first.web);
            f.assertMounted(current);
            BrowserTab replacement = f.manager.at(0);
            f.manager.onRenderGone(current);
            assertNull(current.web);
            f.assertMounted(replacement);
            f.manager.onRenderGone(replacement);
            assertNull(replacement.web);
            assertEquals(1, f.manager.all().size());
            f.assertMounted(f.manager.current());
            assertEquals(3, f.toasts);
            f.manager.onRenderGone(current); // Duplicate callback for an already removed renderer.
            assertEquals(3, f.toasts);
            f.assertMounted(f.manager.current());
        });
    }

    private static final class LifecycleWebView extends WebView {
        int pauses;
        int resumes;
        boolean paused;
        LifecycleWebView(Context context) { super(context); }
        @Override public void onPause() { super.onPause(); pauses++; paused = true; }
        @Override public void onResume() { super.onResume(); resumes++; paused = false; }
    }

    private BrowserTab addLifecycleTab() {
        BrowserTab tab = new BrowserTab(System.nanoTime(), false);
        tab.web = new LifecycleWebView(fixture.context);
        fixture.manager.all().add(tab);
        return tab;
    }

    public void testLifecycleSwitchSameSelectionAndCloseRestoreExistingPage() throws Throwable {
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            BrowserTab first = addLifecycleTab();
            BrowserTab second = addLifecycleTab();
            LifecycleWebView one = (LifecycleWebView) first.web;
            LifecycleWebView two = (LifecycleWebView) second.web;
            f.manager.select(0);
            assertEquals(1, one.resumes);
            f.manager.select(1);
            assertTrue(one.paused);
            assertFalse(two.paused);
            assertEquals(1, one.pauses);
            assertEquals(1, two.resumes);
            f.manager.select(1);
            assertEquals(0, two.pauses);
            assertEquals(1, two.resumes);
            f.assertMounted(second);
            f.manager.close(1);
            assertNull(second.web);
            assertSame(one, first.web);
            assertFalse(one.paused);
            assertEquals(2, one.resumes);
            f.assertMounted(first);
            f.manager.onHostPause();
            f.manager.onHostResume();
            assertEquals("Destroyed current must not receive later callbacks", 1, two.resumes);
        });
    }

    public void testHostPauseSelectionAndResumeKeepPagesWithoutLifecycleChurn() throws Throwable {
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            BrowserTab first = addLifecycleTab();
            BrowserTab second = addLifecycleTab();
            LifecycleWebView one = (LifecycleWebView) first.web;
            LifecycleWebView two = (LifecycleWebView) second.web;
            f.manager.select(0);
            f.manager.onHostPause();
            f.manager.onHostPause();
            assertEquals(1, one.pauses);
            f.manager.select(1);
            assertEquals(0, two.resumes);
            assertEquals(1, two.pauses);
            assertSame(one, first.web);
            assertSame(two, second.web);
            assertEquals(1, one.pauses);
            assertEquals(1, two.pauses);
            f.manager.onHostResume();
            f.manager.onHostResume();
            assertEquals(1, one.resumes);
            assertEquals(1, two.resumes);
            assertTrue(one.paused);
            assertFalse(two.paused);
            f.assertMounted(second);
        });
    }

    public void testWindowPageCanBeSelectedWhilePausedWithoutBeingDiscarded() throws Throwable {
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            f.manager.newTab(false);
            BrowserTab opener = f.manager.current();
            f.manager.onHostPause();
            BrowserTab popup = f.manager.createWindowTab(opener);
            WebView existing = popup.web;
            f.created.add(existing);
            assertSame(existing, popup.web);
            assertNull(existing.getParent());
            f.manager.select(f.manager.all().indexOf(popup));
            f.manager.onHostResume();
            assertSame(existing, popup.web);
            assertNotNull(opener.web);
            f.assertMounted(popup);
        });
    }

    public void testTrimPressureReclaimsOnlyUntouchedBackgroundHomesAndSelectRecreates() throws Throwable {
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            f.threeHomeTabs();
            BrowserTab first = f.manager.at(0);
            BrowserTab second = f.manager.at(1);
            BrowserTab selected = f.manager.current();
            WebView firstWeb = first.web;
            WebView selectedWeb = selected.web;
            int selections = f.selections;
            assertEquals(0, f.manager.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN));
            assertEquals(0, f.manager.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE));
            assertSame(firstWeb, first.web);
            assertEquals(2, f.manager.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW));
            assertNull(first.web);
            assertNull(second.web);
            assertSame(selectedWeb, selected.web);
            assertEquals(3, f.manager.all().size());
            assertEquals(2, f.manager.currentIndex());
            assertEquals(selections, f.selections);
            assertEquals(0, f.countChanges);
            f.assertMounted(selected);
            assertEquals(0, f.manager.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE));
            f.manager.onHostPause();
            f.manager.onHostResume(); // Removed lifecycle entries must not receive callbacks.
            f.manager.select(0);
            assertNotNull(first.web);
            assertNotSame(firstWeb, first.web);
            assertTrue(first.isHome);
            f.assertMounted(first);
        });
    }

    public void testTrimProtectsPrivateDocumentsPopupsAndUnknownHomeState() throws Throwable {
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            f.manager.newTab(true);
            BrowserTab privateHome = f.manager.current();
            WebView privateWeb = privateHome.web;
            f.manager.newTab(false);
            BrowserTab document = f.manager.current();
            // Method and form state are unknown: even a plausible HTTPS GET URL is protected.
            document.isHome = false;
            document.url = "https://isolated.invalid/form-or-post";
            WebView documentWeb = document.web;
            f.manager.newTab(false);
            BrowserTab unknownHome = f.manager.current();
            unknownHome.url = null;
            WebView unknownWeb = unknownHome.web;
            BrowserTab popup = f.manager.createWindowTab(document);
            WebView popupWeb = popup.web;
            f.created.add(popupWeb);
            f.manager.newTab(false);
            assertEquals(0, f.manager.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE));
            assertSame(privateWeb, privateHome.web);
            assertSame(documentWeb, document.web);
            assertSame(unknownWeb, unknownHome.web);
            assertSame(popupWeb, popup.web);
            f.assertMounted(f.manager.current());
        });
    }

    public void testTrimPreservesRealFormDocumentAndPriorHistoryWhenHomeFlagIsTrue() throws Throwable {
        final BrowserTab[] page = new BrowserTab[1];
        final WebView[] existing = new WebView[1];
        final CountDownLatch finished = new CountDownLatch(1);
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            f.manager.newTab(false);
            page[0] = f.manager.current();
            existing[0] = page[0].web;
            f.finishes.put(page[0].id, finished);
            page[0].isHome = false;
            page[0].web.loadUrl("data:text/html,<form><input value='unsaved'></form>");
        });
        assertTrue("Local form did not finish", finished.await(10, TimeUnit.SECONDS));
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            // Native-home flags must not authorize losing the WebView document/history.
            page[0].isHome = true;
            page[0].url = "";
            f.manager.newTab(false);
            assertEquals(0, f.manager.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE));
            assertSame(existing[0], page[0].web);
            assertTrue(page[0].web.copyBackForwardList().getSize() > 0);
            f.manager.select(0);
            assertSame(existing[0], page[0].web);
            f.assertMounted(page[0]);
        });
    }

    public void testDisposePausesDestroysAndClearsWithoutCreatingReplacement() throws Throwable {
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            BrowserTab first = addLifecycleTab();
            BrowserTab second = addLifecycleTab();
            LifecycleWebView one = (LifecycleWebView) first.web;
            LifecycleWebView two = (LifecycleWebView) second.web;
            f.manager.select(0);
            f.manager.select(1);
            int selections = f.selections;
            f.manager.dispose();
            assertNull(first.web);
            assertNull(second.web);
            assertEquals(0, f.manager.all().size());
            assertEquals(-1, f.manager.currentIndex());
            assertNull(f.manager.current());
            assertEquals(0, f.root.getChildCount());
            assertEquals(1, one.pauses);
            assertEquals(1, two.pauses);
            f.manager.dispose();
            f.manager.onHostResume();
            f.manager.onHostPause();
            assertEquals(1, one.resumes);
            assertEquals(1, two.resumes);
            assertEquals(selections, f.selections);
        });
    }

    public void testExplicitCloseRecordsOnlyNormalWebTabAndCloseAllClears() throws Throwable {
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            f.threeHomeTabs();
            BrowserTab page = f.manager.at(1);
            page.isHome = false;
            page.url = "https://isolated.invalid/closed";
            page.title = "closed-title";
            f.manager.select(1);
            f.manager.close(1);
            List<ClosedTabs.Entry> entries = f.manager.recentlyClosed(false);
            assertEquals(1, entries.size());
            assertEquals("https://isolated.invalid/closed", entries.get(0).url);
            assertEquals("closed-title", entries.get(0).title);
            assertEquals("private UI must never receive the stack", 0,
                    f.manager.recentlyClosed(true).size());

            BrowserTab crashed = f.manager.current();
            crashed.isHome = false;
            crashed.url = "https://isolated.invalid/crashed";
            f.manager.onRenderGone(crashed);
            assertEquals("renderer crashes are not user closes", 1,
                    f.manager.recentlyClosed(false).size());

            f.manager.newTab(true);
            BrowserTab privatePage = f.manager.current();
            privatePage.isHome = false;
            privatePage.url = "https://isolated.invalid/private";
            f.manager.close(f.manager.all().indexOf(privatePage));
            assertEquals("incognito tabs never enter the stack", 1,
                    f.manager.recentlyClosed(false).size());

            f.manager.closeAll();
            assertEquals(0, f.manager.recentlyClosed(false).size());
        });
    }

    public void testReopenCreatesNormalTabAndConsumesEntryOnce() throws Throwable {
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            f.threeHomeTabs();
            BrowserTab page = f.manager.at(1);
            page.isHome = false;
            page.url = "https://isolated.invalid/reopen";
            page.title = "reopen-title";
            f.manager.select(1);
            f.manager.close(1);
            int before = f.manager.all().size();
            ClosedTabs.Entry entry = f.manager.recentlyClosed(false).get(0);

            assertTrue(f.manager.reopenRecentlyClosed(entry));
            assertEquals(before + 1, f.manager.all().size());
            BrowserTab reopened = f.manager.current();
            assertEquals("https://isolated.invalid/reopen", reopened.url);
            assertEquals("reopen-title", reopened.title);
            assertFalse(reopened.isHome);
            assertFalse(reopened.incognito);
            assertNotNull(reopened.web);
            f.assertMounted(reopened);
            assertEquals(0, f.manager.recentlyClosed(false).size());

            assertFalse("a consumed entry cannot be reopened again",
                    f.manager.reopenRecentlyClosed(entry));
            assertEquals(before + 1, f.manager.all().size());
        });
    }

    public void testReopenFailureRollsBackOnlyAttemptAndKeepsEntry() throws Throwable {
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            f.threeHomeTabs();
            BrowserTab page = f.manager.at(1);
            page.isHome = false;
            page.url = "https://isolated.invalid/rollback";
            page.title = "rollback-title";
            f.manager.select(1);
            f.manager.close(1);
            ClosedTabs.Entry entry = f.manager.recentlyClosed(false).get(0);
            BrowserTab active = f.manager.current();
            WebView activeWeb = active.web;
            int count = f.manager.all().size();
            int index = f.manager.currentIndex();

            f.throwOnceOnSelect = true;
            try {
                assertFalse("host failure must fail the reopen", f.manager.reopenRecentlyClosed(entry));
            } finally {
                f.throwOnceOnSelect = false;
            }
            assertEquals("failed reopen must not leave a partial tab", count,
                    f.manager.all().size());
            assertEquals(index, f.manager.currentIndex());
            assertSame(active, f.manager.current());
            assertSame(activeWeb, active.web);
            f.assertMounted(active);
            assertEquals("failed reopen must keep the undo entry", 1,
                    f.manager.recentlyClosed(false).size());
            assertSame(entry, f.manager.recentlyClosed(false).get(0));
        });
    }

    private static String localPage(String title) {
        return "data:text/html;charset=utf-8,<html><head><title>" + title
                + "</title></head><body>" + title + "</body></html>";
    }

    public void testRestoreThreeUrlsCreatesOnlySelectedWebAndNavigatesOncePerFirstSelect() throws Throwable {
        final BrowserTab[] tabs = new BrowserTab[3];
        final WebView[] webs = new WebView[3];
        final CountDownLatch[] finished = {
                new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1)};
        final CountDownLatch restored = new CountDownLatch(1);
        final boolean[] restoreResult = {false};
        // Fixture DB writes are also kept off the main thread.
        fixture.database.saveTabs(Arrays.asList(new Db.TabRow(localPage("one"), "one"),
                new Db.TabRow(localPage("two"), "two"),
                new Db.TabRow(localPage("three"), "three")), 1);
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            // The committed DB index wins over a stale legacy preference.
            Prefs.setInt(f.context, "tab_cur", 0);
            f.manager.restoreAsync(result -> {
                restoreResult[0] = result;
                for (int i = 0; i < 3; i++) {
                    tabs[i] = f.manager.at(i);
                    if (tabs[i] != null) f.finishes.put(tabs[i].id, finished[i]);
                }
                restored.countDown();
            });
            assertTrue("Restore must not synchronously apply SQLite rows", f.manager.all().isEmpty());
        });
        assertTrue("Async restore did not complete", restored.await(10, TimeUnit.SECONDS));
        assertTrue(restoreResult[0]);
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            assertEquals(3, f.manager.all().size());
            assertEquals(1, f.manager.currentIndex());
            assertNull(tabs[0].web);
            assertNotNull(tabs[1].web);
            assertNull(tabs[2].web);
            webs[1] = tabs[1].web;
            f.assertMounted(tabs[1]);
        });
        assertTrue("Restored selected data URL did not finish", finished[1].await(10, TimeUnit.SECONDS));
        for (int index : new int[]{0, 2}) {
            final int selected = index;
            runTestOnUiThread(() -> {
                fixture.manager.select(selected);
                webs[selected] = tabs[selected].web;
                fixture.assertMounted(tabs[selected]);
            });
            assertTrue("Lazy data URL did not finish: " + index, finished[index].await(10, TimeUnit.SECONDS));
        }
        runTestOnUiThread(() -> {
            Fixture f = fixture;
            for (int index : new int[]{1, 0, 2, 1}) {
                f.manager.select(index);
                assertSame(webs[index], tabs[index].web);
                f.assertMounted(tabs[index]);
            }
            for (BrowserTab tab : tabs) assertEquals(Integer.valueOf(1), f.starts.get(tab.id));
        });
    }
}
