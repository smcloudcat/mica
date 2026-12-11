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

    private HttpURLConnection open(String method) throws IOException {
        HttpURLConnection connection = factory.open(endpoint);
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(TIMEOUT_MS);
        connection.setReadTimeout(TIMEOUT_MS);
        connection.setUseCaches(false);
        connection.setRequestMethod(method);
        connection.setRequestProperty("Authorization", authorization);
        connection.setRequestProperty("Accept-Encoding", "identity");
        return connection;
    }

    public Remote get() throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = open("GET");
            int status = connection.getResponseCode();
            if (status == 404) return new Remote(null, null);
            checkStatus(status);
            // Partial/no-content responses must not be interpreted as a complete sync document.
            if (status != 200) throw new IOException("Unexpected sync download response.");
            if (connection.getContentLengthLong() > MAX_BYTES) throw new IOException("Sync file exceeds size limit.");
            try (InputStream input = connection.getInputStream()) {
                return new Remote(readBounded(input), connection.getHeaderField("ETag"));
            }
        } catch (ConflictException e) {
            throw e;
        } catch (Exception failure) {
            // Do not expose platform exception messages: they may contain the private endpoint.
            throw new IOException("Sync download failed; check connection, credentials and file size.");
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    static byte[] readBounded(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (count > MAX_BYTES - output.size()) throw new IOException("Sync file exceeds size limit.");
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
        if (data == null || data.length > MAX_BYTES) throw new IOException("Invalid sync upload size.");
        String[] condition = condition(previous);
        HttpURLConnection connection = null;
        try {
            connection = open("PUT");
            connection.setRequestProperty(condition[0], condition[1]);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(data.length);
            try (OutputStream output = connection.getOutputStream()) { output.write(data); }
            checkStatus(connection.getResponseCode());
        } catch (ConflictException e) {
            throw e;
        } catch (Exception failure) {
            throw new IOException("Sync upload failed; check connection and credentials.");
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static void checkStatus(int status) throws IOException {
        if (status == 409 || status == 412) throw new ConflictException();
        if (status < 200 || status >= 300) throw new IOException("Sync server rejected request.");
    }
}
