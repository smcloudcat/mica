package com.mica.browser.sync;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Bounded, HTTPS-only single-file WebDAV transport. Call from a worker thread. */
public final class WebDavClient {
    static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int TIMEOUT_MS = 15000;
    private final URL endpoint;
    private final String authorization;
    private final ConnectionFactory factory;

    interface ConnectionFactory {
        HttpURLConnection open(URL url) throws IOException;
    }

    public static final class Remote {
        /** Null only when GET returned 404. */
        public final byte[] body;
        public final String etag;

        public Remote(byte[] body, String etag) {
            this.body = body;
            this.etag = etag;
        }
    }

    public static final class ConflictException extends IOException {
        public ConflictException() { super("Remote file conflict; download again before uploading."); }
    }

    public WebDavClient(String endpoint, String user, String password) {
        this(endpoint, user, password, url -> (HttpURLConnection) url.openConnection());
    }

    WebDavClient(String endpoint, String user, String password, ConnectionFactory factory) {
        this.endpoint = validateEndpoint(endpoint);
        validateCredentials(user, password);
        this.authorization = "Basic " + Base64.getEncoder().encodeToString(
                (user + ":" + password).getBytes(StandardCharsets.UTF_8));
        this.factory = factory;
    }

    static URL validateEndpoint(String value) {
        try {
            if (value == null || value.length() > 8192) throw new IllegalArgumentException();
            URI uri = new URI(value);
            String path = uri.getPath();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getHost().isEmpty() || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getPort() < -1 || uri.getPort() == 0 || uri.getPort() > 65535
                    || path == null || path.isEmpty() || path.endsWith("/")
                    || path.endsWith("/.") || path.endsWith("/..")) {
                throw new IllegalArgumentException();
            }
            return uri.toURL();
        } catch (Exception failure) {
            throw new IllegalArgumentException("A complete HTTPS file URL without credentials, query or fragment is required.");
        }
    }

    static void validateCredentials(String user, String password) {
        if (user == null || password == null || user.length() > 4096 || password.length() > 4096
                || user.indexOf(':') >= 0 || hasControl(user) || hasControl(password)) {
            throw new IllegalArgumentException("Invalid sync credentials.");
        }
    }

    private static boolean hasControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) return true;
        }
        return false;
    }

    private HttpURLConnection open(String method, SyncTask task) throws IOException {
        task.check();
        HttpURLConnection connection = factory.open(endpoint);
        task.attach(connection);
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(task.timeout(TIMEOUT_MS));
            connection.setReadTimeout(task.timeout(TIMEOUT_MS));
            connection.setUseCaches(false);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Authorization", authorization);
            connection.setRequestProperty("Accept-Encoding", "identity");
            return connection;
        } catch (IOException | RuntimeException failure) {
            task.detach(connection);
            connection.disconnect();
            throw failure;
        }
    }

    public Remote get() throws Exception {
        SyncTask task = new SyncTask();
        try { return get(task); } finally { task.finish(); }
    }

    public Remote get(SyncTask task) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = open("GET", task);
            int status = connection.getResponseCode();
            task.check();
            if (status == 404) return new Remote(null, null);
            checkStatus(status);
            // Partial/no-content responses must not be interpreted as a complete sync document.
            if (status != 200) throw new IOException("Unexpected sync download response.");
            if (connection.getContentLengthLong() > MAX_BYTES) throw new IOException("Sync file exceeds size limit.");
            try (InputStream input = connection.getInputStream()) {
                byte[] body = readBounded(input, task, connection);
                task.check();
                return new Remote(body, connection.getHeaderField("ETag"));
            }
        } catch (ConflictException e) {
            throw e;
        } catch (Exception failure) {
            // Do not expose platform exception messages: they may contain the private endpoint.
            throw new IOException("Sync download failed; check connection, credentials and file size.");
        } finally {
            if (connection != null) {
                task.detach(connection);
                connection.disconnect();
            }
        }
    }

    static byte[] readBounded(InputStream input) throws IOException {
        return readBounded(input, null, null);
    }

    private static byte[] readBounded(InputStream input, SyncTask task,
                                      HttpURLConnection connection) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (true) {
            if (task != null) {
                task.check();
                connection.setReadTimeout(task.timeout(TIMEOUT_MS));
            }
            int remaining = MAX_BYTES - output.size();
            int count = input.read(buffer, 0, Math.min(buffer.length, remaining + 1));
            if (task != null) task.check();
            if (count == -1) break;
            if (count == 0) {
                int single = input.read();
                if (task != null) task.check();
                if (single == -1) break;
                if (remaining == 0) throw new IOException("Sync file exceeds size limit.");
                output.write(single);
                continue;
            }
            if (count > remaining) throw new IOException("Sync file exceeds size limit.");
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    static String[] condition(Remote previous) throws IOException {
        if (previous == null) throw new IOException("Download remote state before uploading.");
        if (previous.body == null) return new String[]{"If-None-Match", "*"};
        String etag = previous.etag;
        // If-Match requires one strong entity-tag; wildcard and lists would weaken the guard.
        if (etag == null || etag.length() < 2 || etag.length() > 4096
                || etag.charAt(0) != '"' || etag.charAt(etag.length() - 1) != '"') {
            throw new IOException("Remote file has no usable strong ETag; refusing overwrite.");
        }
        for (int i = 1; i < etag.length() - 1; i++) {
            char c = etag.charAt(i);
            if (c == '"' || c <= 0x20 || c == 0x7f || c > 0xff) {
                throw new IOException("Remote file has no usable strong ETag; refusing overwrite.");
            }
        }
        return new String[]{"If-Match", etag};
    }

    public void put(byte[] data, Remote previous) throws Exception {
        SyncTask task = new SyncTask();
        try { put(data, previous, task); } finally { task.finish(); }
    }

    public void put(byte[] data, Remote previous, SyncTask task) throws Exception {
        task.check();
        if (data == null || data.length > MAX_BYTES) throw new IOException("Invalid sync upload size.");
        String[] condition = condition(previous);
        HttpURLConnection connection = null;
        try {
            connection = open("PUT", task);
            connection.setRequestProperty(condition[0], condition[1]);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(data.length);
            try (OutputStream output = connection.getOutputStream()) {
                for (int offset = 0; offset < data.length; offset += 8192) {
                    task.check();
                    output.write(data, offset, Math.min(8192, data.length - offset));
                }
            }
            task.check();
            connection.setReadTimeout(task.timeout(TIMEOUT_MS));
            int status = connection.getResponseCode();
            task.check();
            checkStatus(status);
        } catch (ConflictException e) {
            throw e;
        } catch (Exception failure) {
            throw new IOException("Sync upload failed; check connection and credentials.");
        } finally {
            if (connection != null) {
                task.detach(connection);
                connection.disconnect();
            }
        }
    }

    private static void checkStatus(int status) throws IOException {
        if (status == 409 || status == 412) throw new ConflictException();
        if (status < 200 || status >= 300) throw new IOException("Sync server rejected request.");
    }
}
