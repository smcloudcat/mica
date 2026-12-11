package com.mica.browser.update;

import com.mica.browser.net.Http;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** HTTPS-only transport. Redirects are explicit so no hop can downgrade to HTTP. */
final class UpdateTransport {
    private UpdateTransport() {}

    static HttpURLConnection open(String address, int timeout) throws Exception {
        URL url = new URL(address);
        for (int hop = 0; hop <= 5; hop++) {
            UpdatePolicy.requireHttps(url.toExternalForm());
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(timeout);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("User-Agent", "Mica-Updater");
            try {
                int code = conn.getResponseCode();
                if (code == 200) return conn;
                if (code != 301 && code != 302 && code != 303 && code != 307 && code != 308)
                    throw new java.io.IOException("Update HTTP " + code);
                String location = conn.getHeaderField("Location");
                if (location == null) throw new java.io.IOException("Missing update redirect location");
                url = new URL(url, location);
                UpdatePolicy.requireHttps(url.toExternalForm());
            } catch (Exception e) {
                conn.disconnect();
                throw e;
            }
            conn.disconnect();
        }
        throw new java.io.IOException("Too many update redirects");
    }

    static void download(String url, File dst, Http.Progress progress) throws Exception {
        File parent = dst.getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs()))
            throw new java.io.IOException("Cannot create update cache");
        File tmp = new File(parent, dst.getName() + ".part");
        HttpURLConnection conn = open(url, 8000);
        try {
            long total = conn.getContentLengthLong();
            long done = 0;
            try (InputStream in = conn.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    done += n;
                    if (done > 512L * 1024 * 1024) throw new java.io.IOException("Update exceeds 512 MiB limit");
                    if (progress != null && !progress.onProgress(done, total)) throw new Http.Cancelled();
                    out.write(buf, 0, n);
                }
                out.getFD().sync();
            }
            if (done <= 0 || (total > 0 && done != total)) throw new java.io.IOException("Incomplete update download");
            if (dst.exists() && !dst.delete()) throw new java.io.IOException("Cannot replace update cache");
            if (!tmp.renameTo(dst)) throw new java.io.IOException("Cannot commit update cache");
        } finally {
            conn.disconnect();
            if (tmp.exists()) tmp.delete();
        }
    }
}
