package com.mica.browser.sync;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteDatabase;
import android.test.InstrumentationTestCase;

import com.mica.browser.data.Db;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.security.cert.X509Certificate;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Offline device tests using unique test-only storage namespaces, never production data.
 * Run on a disposable emulator with the target app idle. The credentials test deliberately
 * FAILS (without deleting anything) when target credentials or the shared UID key exist.
 * A different Context/no-backup directory does not isolate AndroidKeyStore aliases.
 */
@SuppressWarnings("deprecation")
public final class SyncDeviceTest extends InstrumentationTestCase {
    private static final String KEY_ALIAS = "mica.webdav.credentials.v1";
    private static final String CREDENTIAL_FILE = "webdav-credentials.v1.enc";
    private TestContext context;

    @Override protected void setUp() throws Exception {
        super.setUp();
        Context testApk = getInstrumentation().getContext();
        Context target = getInstrumentation().getTargetContext();
        assertFalse("Tests require a separate test APK package",
                testApk.getPackageName().equals(target.getPackageName()));
        assertFalse("Refusing to use target app storage",
                testApk.getFilesDir().getCanonicalPath().equals(
                        target.getFilesDir().getCanonicalPath()));
        // Instrumentation runs with the target UID, which cannot write the test APK UID's
        // sandbox. Use unique target-owned test namespaces, never production paths/keys.
        context = new TestContext(target, "sync-device-" + System.nanoTime());
    }

    @Override protected void tearDown() throws Exception {
        try {
            if (context != null) {
                assertTrue(context.getSharedPreferences("mica_prefs", Context.MODE_PRIVATE)
                        .edit().clear().commit());
                context.deleteSharedPreferences("mica_prefs");
                context.deleteDatabase("mica.db");
                deleteTree(context.root);
            }
        } finally {
            super.tearDown();
        }
    }

    public void testAndroidKeyStoreSaveReloadOverwriteAndClear() throws Exception {
        // Both production calls and the safety check share this monitor. This does not
        // protect another process: do not run against an actively used app/device.
        synchronized (SyncCredentials.class) {
            Context targetContext = getInstrumentation().getTargetContext();
            File targetFile = new File(targetContext.getNoBackupFilesDir(), CREDENTIAL_FILE);
            // AtomicFile.openRead can restore a .bak file; refuse before load so even
            // a damaged existing credential file is never repaired/changed by the test.
            assertFalse("Refusing credential test: target credential file exists", targetFile.exists());
            assertFalse("Refusing credential test: target credential backup exists",
                    new File(targetFile.getPath() + ".bak").exists());
            assertFalse("Refusing credential test: target credential write is in progress",
                    new File(targetFile.getPath() + ".new").exists());
            String[] target = SyncCredentials.load(targetContext);
            assertTrue("Refusing credential test: target credentials exist",
                    Arrays.equals(new String[]{"", "", ""}, target));
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            assertFalse("Refusing credential test: existing UID key must not be removed",
                    store.containsAlias(KEY_ALIAS));
            // Only after BOTH guards pass may finally delete the key created by this test.
            try {
                assertTrue(Arrays.equals(new String[]{"", "", ""}, SyncCredentials.load(context)));
                String endpoint = "https://example.invalid/dav/snapshot.json";
                String password = "device-only-secret-8e435a-password";
                SyncCredentials.save(context, endpoint, "device-user", password);
                store.load(null);
                assertTrue("Production save must create an AndroidKeyStore key", store.containsAlias(KEY_ALIAS));
                assertNull("AndroidKeyStore key must not be exportable", store.getKey(KEY_ALIAS, null).getEncoded());
                assertTrue(Arrays.equals(new String[]{endpoint, "device-user", password},
                        SyncCredentials.load(new TestContext(context))));
                byte[] first = readBytes(new File(context.getNoBackupFilesDir(), CREDENTIAL_FILE));
                assertFalse("Encrypted file contains plaintext password",
                        contains(first, password.getBytes(StandardCharsets.UTF_8)));

                String replacement = "replacement-device-secret-5b61d9";
                SyncCredentials.save(context, endpoint, "replacement-user", replacement);
                assertTrue(Arrays.equals(new String[]{endpoint, "replacement-user", replacement},
                        SyncCredentials.load(new TestContext(context))));
                byte[] second = readBytes(new File(context.getNoBackupFilesDir(), CREDENTIAL_FILE));
                assertFalse(Arrays.equals(first, second));
                assertFalse(contains(second, replacement.getBytes(StandardCharsets.UTF_8)));
                assertFalse(contains(second, password.getBytes(StandardCharsets.UTF_8)));
                SyncCredentials.clear(context);
                assertTrue(Arrays.equals(new String[]{"", "", ""}, SyncCredentials.load(context)));
                assertFalse(new File(context.getNoBackupFilesDir(), CREDENTIAL_FILE).exists());
                store.load(null);
                assertFalse(store.containsAlias(KEY_ALIAS));
            } finally {
                // Never pass targetContext to save/clear. No existing alias passed the guards.
                SyncCredentials.clear(context);
            }
        }
    }

    public void testBookmarkMergeIsIdempotentAndLocalUrlWins() throws Exception {
        withTestDatabase(db -> {
            db.addBookmark("https://local.invalid/keep", "local only");
            db.addBookmark("https://same.invalid/", "local wins");
            Db.Item original = find(db, "https://same.invalid/");
            Map<String, Object> settings = new LinkedHashMap<>();
            settings.put("theme", 2);
            settings.put("search", "ddg");
            settings.put("no_image", true);
            settings.put("night_mode", 1);
            SharedPreferences prefs = context.getSharedPreferences("mica_prefs", Context.MODE_PRIVATE);
            assertTrue(prefs.edit().putBoolean("plugin_consent_device", false)
                    .putString("private_setting", "keep-local").putInt("font_scale", 125).commit());
            byte[] snapshot = new SyncSnapshot(Arrays.asList(
                    new SyncSnapshot.Bookmark("https://same.invalid/", "remote loses", 9999999999999L),
                    new SyncSnapshot.Bookmark("https://remote.invalid/new", "remote new", 123L)),
                    settings, Collections.emptyMap()).toBytes();
            SyncData.importData(context, snapshot);
            assertEquals(3, db.exportBookmarksForSync(SyncSnapshot.MAX_BOOKMARKS).size());
            assertTrue(db.isBookmarked("https://local.invalid/keep"));
            Db.Item same = find(db, "https://same.invalid/");
            assertEquals(original.id, same.id);
            assertEquals(original.title, same.title);
            assertEquals(original.ts, same.ts);
            Db.Item imported = find(db, "https://remote.invalid/new");
            assertEquals("remote new", imported.title);
            assertEquals(123L, imported.ts);
            byte[] afterFirst = SyncData.exportData(context);
            SyncData.importData(context, snapshot);
            assertTrue("Repeated import changes exported state", Arrays.equals(afterFirst, SyncData.exportData(context)));
            assertEquals(imported.id, find(db, imported.url).id);
            assertEquals(2, prefs.getInt("theme", -1));
            assertEquals("ddg", prefs.getString("search", ""));
            assertTrue(prefs.getBoolean("no_image", false));
            assertEquals(1, prefs.getInt("night_mode", -1));
            assertTrue(prefs.getBoolean("night_web", false));
            assertEquals(125, prefs.getInt("font_scale", 0));
            assertEquals("keep-local", prefs.getString("private_setting", ""));
            assertFalse(prefs.getBoolean("plugin_consent_device", true));
            SyncSnapshot exported = SyncSnapshot.parse(afterFirst);
            assertFalse(exported.settings.containsKey("private_setting"));
            assertFalse(exported.settings.containsKey("plugin_consent_device"));
        });
    }

    public void testMaliciousSnapshotsDoNotWriteDatabaseOrPreferences() throws Exception {
        withTestDatabase(db -> {
            db.addBookmark("https://local.invalid/safe", "untouched");
            SharedPreferences prefs = context.getSharedPreferences("mica_prefs", Context.MODE_PRIVATE);
            assertTrue(prefs.edit().putInt("theme", 1).putBoolean("plugin_consent_device", false).commit());
            byte[] before = SyncData.exportData(context);
            Map<String, ?> beforePrefs = new LinkedHashMap<>(prefs.getAll());
            String bookmark = "{\"url\":\"https://attacker.invalid/new\",\"title\":\"must not insert\",\"ts\":1}";
            String prefix = "{\"schema\":1,\"version\":1,\"bookmarks\":[" + bookmark + "],\"settings\":";
            String[] malicious = {
                    prefix + "{\"theme\":2,\"plugin_consent_device\":true},\"plugins\":{}}",
                    prefix + "{\"theme\":2,\"font_scale\":999},\"plugins\":{}}",
                    prefix + "{\"theme\":2},\"plugins\":{\"../escape\":true}}",
                    prefix + "{\"theme\":2},\"plugins\":{},\"credentials\":{}}",
                    prefix + "{\"theme\":2,\"theme\":1},\"plugins\":{}}",
                    "{\"schema\":1,\"version\":1,\"bookmarks\":[" + bookmark
                            + ",{\"url\":\"javascript:alert(1)\",\"title\":\"unsafe\",\"ts\":1}],\"settings\":{\"theme\":2},\"plugins\":{}}"
            };
            for (String input : malicious) {
                try {
                    SyncData.importData(context, input.getBytes(StandardCharsets.UTF_8));
                    fail("Malicious snapshot accepted");
                } catch (IllegalArgumentException expected) {
                    // Validation must finish before either persistent store is changed.
                }
                assertTrue(Arrays.equals(before, SyncData.exportData(context)));
                assertEquals(beforePrefs, prefs.getAll());
                assertFalse(db.isBookmarked("https://attacker.invalid/new"));
            }
        });
    }

    public void testRealAndroidTlsExportUploadDownloadImport() throws Exception {
        withTestDatabase(db -> {
            db.addBookmark("https://device.invalid/tls", "TLS round trip 测试");
            SharedPreferences prefs = context.getSharedPreferences("mica_prefs", Context.MODE_PRIVATE);
            assertTrue(prefs.edit().putInt("theme", 2).putString("search", "ddg").commit());
            byte[] exported = SyncData.exportData(context);
            try (LoopbackDav server = new LoopbackDav(getInstrumentation().getContext())) {
                WebDavClient client = new WebDavClient(server.endpoint(), "device-user", "device-password", url -> {
                    HttpsURLConnection connection = (HttpsURLConnection) url.openConnection(Proxy.NO_PROXY);
                    // Trust only our fixture CA/certificate. Keep Android's hostname verifier;
                    // do not alter global defaults or production app/network-security config.
                    connection.setSSLSocketFactory(server.clientSockets);
                    return connection;
                });
                WebDavClient.Remote missing = client.get();
                assertNull(missing.body);
                client.put(exported, missing);
                WebDavClient.Remote downloaded = client.get();
                assertEquals("\"device-v1\"", downloaded.etag);
                assertTrue(Arrays.equals(exported, downloaded.body));
                // Empty only the injected TEST database and namespaced TEST preferences.
                db.removeBookmark("https://device.invalid/tls");
                assertTrue(prefs.edit().clear().commit());
                assertEquals(0, db.exportBookmarksForSync(SyncSnapshot.MAX_BOOKMARKS).size());
                SyncData.importData(context, downloaded.body);
                assertEquals("TLS round trip 测试", find(db, "https://device.invalid/tls").title);
                assertEquals(2, prefs.getInt("theme", -1));
                assertEquals("ddg", prefs.getString("search", ""));
                assertTrue(Arrays.equals(exported, SyncData.exportData(context)));
                SyncData.importData(context, downloaded.body);
                assertEquals(1, db.exportBookmarksForSync(SyncSnapshot.MAX_BOOKMARKS).size());
                assertEquals(3, server.requests);
            }
        });
    }

    /** Minimal bounded HTTP/1.1 WebDAV fixture over REAL Android TLS; loopback only. */
    private static final class LoopbackDav implements AutoCloseable {
        final SSLServerSocket listener;
        final SSLSocketFactory clientSockets;
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread worker;
        volatile SSLSocket active;
        volatile boolean stopping;
        volatile int requests;
        byte[] stored;

        LoopbackDav(Context testApk) throws Exception {
            char[] password = "test-only-password".toCharArray();
            KeyStore keys = KeyStore.getInstance("PKCS12");
            try (InputStream input = testApk.getAssets().open("sync/localhost-test.p12")) {
                keys.load(input, password);
            }
            X509Certificate certificate = (X509Certificate) keys.getCertificate("localhost-test");
            certificate.checkValidity();
            KeyManagerFactory km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            km.init(keys, password);
            SSLContext serverTls = SSLContext.getInstance("TLS");
            serverTls.init(km.getKeyManagers(), null, null);
            KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
            trustStore.load(null, null);
            trustStore.setCertificateEntry("localhost-test", certificate);
            TrustManagerFactory tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tm.init(trustStore);
            SSLContext clientTls = SSLContext.getInstance("TLS");
            clientTls.init(null, tm.getTrustManagers(), null);
            clientSockets = clientTls.getSocketFactory();
            listener = (SSLServerSocket) serverTls.getServerSocketFactory().createServerSocket();
            listener.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), 0));
            listener.setSoTimeout(20000);
            worker = new Thread(() -> {
                try {
                    for (int i = 0; i < 3 && !stopping; i++) {
                        try (SSLSocket socket = (SSLSocket) listener.accept()) {
                            active = socket;
                            socket.setSoTimeout(10000);
                            socket.startHandshake();
                            exchange(socket);
                        } finally {
                            active = null;
                        }
                    }
                } catch (Throwable error) {
                    if (!stopping) failure.compareAndSet(null, error);
                }
            }, "android-sync-test-tls");
            worker.start();
        }

        String endpoint() { return "https://127.0.0.1:" + listener.getLocalPort() + "/sync.json"; }

        private void exchange(SSLSocket socket) throws Exception {
            InputStream input = socket.getInputStream();
            String request = line(input);
            String[] parts = request.split(" ");
            assertEquals(3, parts.length);
            assertEquals("/sync.json", parts[1]);
            Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            int headerBytes = request.length();
            while (true) {
                String header = line(input);
                if (header.isEmpty()) break;
                headerBytes += header.length();
                if (headerBytes > 32768) throw new IOException("Oversized test request headers");
                int colon = header.indexOf(':');
                if (colon <= 0) throw new IOException("Malformed test request header");
                headers.put(header.substring(0, colon), header.substring(colon + 1).trim());
            }
            String auth = "Basic " + java.util.Base64.getEncoder().encodeToString(
                    "device-user:device-password".getBytes(StandardCharsets.UTF_8));
            assertEquals(auth, headers.get("Authorization"));
            assertFalse("Fixture requires fixed-length bodies", headers.containsKey("Transfer-Encoding"));
            int length = headers.containsKey("Content-Length") ? Integer.parseInt(headers.get("Content-Length")) : 0;
            if (length < 0 || length > SyncSnapshot.MAX_BYTES) throw new IOException("Oversized test request body");
            byte[] body = new byte[length];
            int offset = 0;
            while (offset < length) {
                int read = input.read(body, offset, length - offset);
                if (read < 0) throw new EOFException("Truncated test request body");
                offset += read;
            }
            int status;
            byte[] response = new byte[0];
            if ("PUT".equals(parts[0])) {
                assertNull(stored);
                assertEquals("*", headers.get("If-None-Match"));
                SyncSnapshot.parse(body);
                stored = body;
                status = 201;
            } else {
                assertEquals("GET", parts[0]);
                status = stored == null ? 404 : 200;
                if (stored != null) response = stored;
            }
            requests++;
            OutputStream output = socket.getOutputStream();
            String head = "HTTP/1.1 " + status + " Test\r\nConnection: close\r\nContent-Length: "
                    + response.length + "\r\n" + (stored == null ? "" : "ETag: \"device-v1\"\r\n") + "\r\n";
            output.write(head.getBytes(StandardCharsets.US_ASCII));
            output.write(response);
            output.flush();
        }

        private static String line(InputStream input) throws IOException {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            while (bytes.size() <= 8192) {
                int next = input.read();
                if (next < 0) throw new EOFException("Truncated test request header");
                if (next == '\n') {
                    byte[] line = bytes.toByteArray();
                    if (line.length == 0 || line[line.length - 1] != '\r') throw new IOException("Expected CRLF");
                    return new String(line, 0, line.length - 1, StandardCharsets.US_ASCII);
                }
                bytes.write(next);
            }
            throw new IOException("Oversized test header line");
        }

        @Override public void close() throws Exception {
            stopping = true;
            listener.close();
            SSLSocket socket = active;
            if (socket != null) socket.close();
            worker.join(10000);
            assertFalse("TLS fixture thread did not stop", worker.isAlive());
            if (failure.get() != null) throw new AssertionError("Android TLS fixture failed", failure.get());
        }
    }

    private interface DatabaseTest { void run(Db db) throws Exception; }

    private void withTestDatabase(DatabaseTest test) throws Exception {
        // Db caches one process-wide instance, potentially created by target Application.
        // Preserve it unopened/untouched; inject only a helper constructed with TEST context.
        synchronized (Db.class) {
            Field singleton = Db.class.getDeclaredField("instance");
            singleton.setAccessible(true);
            Object previous = singleton.get(null);
            Constructor<Db> constructor = Db.class.getDeclaredConstructor(Context.class);
            constructor.setAccessible(true);
            Db isolated = constructor.newInstance(context);
            singleton.set(null, isolated);
            try {
                assertSame(isolated, Db.get(context));
                assertEquals(context.getDatabasePath("mica.db").getCanonicalPath(),
                        new File(isolated.getWritableDatabase().getPath()).getCanonicalPath());
                test.run(isolated);
            } finally {
                singleton.set(null, previous);
                isolated.close();
            }
        }
    }

    private static Db.Item find(Db db, String url) {
        List<Db.Item> items = db.exportBookmarksForSync(SyncSnapshot.MAX_BOOKMARKS);
        for (Db.Item item : items) if (url.equals(item.url)) return item;
        throw new AssertionError("Missing bookmark: " + url);
    }

    private static byte[] readBytes(File file) throws Exception {
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toByteArray();
        }
    }

    private static boolean contains(byte[] bytes, byte[] needle) {
        outer: for (int i = 0; i <= bytes.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) if (bytes[i + j] != needle[j]) continue outer;
            return true;
        }
        return false;
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        if (file.exists() && !file.delete()) throw new AssertionError("Cannot remove test file: " + file);
    }

    /** All persistence uses unique test-only names under the instrumentation process UID. */
    private static final class TestContext extends ContextWrapper {
        final String prefix;
        final File root;
        TestContext(Context testApk, String prefix) {
            super(testApk);
            this.prefix = prefix + "-";
            root = directory(new File(testApk.getCacheDir(), prefix));
        }
        // A fresh wrapper reloads the same credential file through production load().
        TestContext(TestContext original) {
            super(original.getBaseContext());
            prefix = original.prefix;
            root = original.root;
        }
        @Override public Context getApplicationContext() { return this; }
        @Override public File getFilesDir() { return directory(new File(root, "files")); }
        @Override public File getNoBackupFilesDir() { return directory(new File(root, "no-backup")); }
        @Override public SharedPreferences getSharedPreferences(String name, int mode) {
            return getBaseContext().getSharedPreferences(prefix + name, mode);
        }
        @Override public boolean deleteSharedPreferences(String name) {
            return getBaseContext().deleteSharedPreferences(prefix + name);
        }
        @Override public File getDatabasePath(String name) {
            return getBaseContext().getDatabasePath(prefix + name);
        }
        @Override public SQLiteDatabase openOrCreateDatabase(String name, int mode, SQLiteDatabase.CursorFactory factory) {
            return getBaseContext().openOrCreateDatabase(prefix + name, mode, factory);
        }
        @Override public SQLiteDatabase openOrCreateDatabase(String name, int mode,
                SQLiteDatabase.CursorFactory factory, DatabaseErrorHandler handler) {
            return getBaseContext().openOrCreateDatabase(prefix + name, mode, factory, handler);
        }
        @Override public boolean deleteDatabase(String name) {
            return getBaseContext().deleteDatabase(prefix + name);
        }
        private static File directory(File dir) {
            if (!dir.isDirectory() && !dir.mkdirs()) throw new AssertionError("Cannot create test directory: " + dir);
            return dir;
        }
    }
}
