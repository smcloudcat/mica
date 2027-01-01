package cn.czzu.mica;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Never hold this lock while waiting for a WebView callback on the UI thread. */
final class NetworkGuard {
    static final String BLOCKED = "代理保护已拦截请求，请重新连接或明确恢复直连";
    enum Mode { SYSTEM, SWITCHING, PROXY, BLOCKED }
    private final File marker;
    private volatile Mode mode;
    private volatile boolean killSwitch, dnsProtection;
    private volatile String profileId;

    NetworkGuard(File files, Map<String, Object> settings) {
        this(files, settings, false);
    }
    NetworkGuard(File files, Map<String, Object> settings, boolean resumeRequested) {
        marker = new File(files, "proxy-lock");
        boolean restore = marker.exists();
        mode = restore || resumeRequested ? Mode.BLOCKED : Mode.SYSTEM;
        killSwitch = restore || !Boolean.FALSE.equals(settings.get("proxyKillSwitch"));
        dnsProtection = !Boolean.FALSE.equals(settings.get("proxyDnsProtection"));
        if (restore) {
            // An unreadable marker must still prevent automatic session restoration.
            try (FileInputStream input = new FileInputStream(marker)) {
                String id = SafeHttp.text(SafeHttp.limited(input, 36));
                if (id.matches("[0-9a-f-]{36}")) profileId = id;
            } catch (IOException ignored) { }
        }
    }

    Mode mode() { return mode; }
    boolean blocked() { Mode current = mode; return current == Mode.BLOCKED || current == Mode.SWITCHING; }
    boolean armed() { return marker.exists(); }
    boolean killSwitch() { return killSwitch; }
    boolean dnsProtection() { return dnsProtection; }
    String profileId() { return profileId; }

    synchronized void configure(boolean lock, boolean dns) {
        if (mode != Mode.SYSTEM && (lock != killSwitch || dns != dnsProtection))
            throw new IllegalStateException("请先明确断开代理再更改保护设置");
        killSwitch = lock;
        dnsProtection = dns;
    }
    synchronized void begin(String id) throws IOException {
        mode = Mode.SWITCHING;
        profileId = id;
        if (killSwitch) {
            try (FileOutputStream out = new FileOutputStream(marker)) {
                out.write(id.getBytes(StandardCharsets.US_ASCII));
                out.getFD().sync();
            } catch (IOException failure) {
                mode = Mode.BLOCKED;
                throw new IOException("无法保存断线保护标记，已停止连接");
            }
        }
    }
    void connected() { mode = Mode.PROXY; }
    void block() { mode = Mode.BLOCKED; }
    synchronized void cancelAndProtect() throws IOException {
        mode = Mode.BLOCKED;
        try (FileOutputStream out = new FileOutputStream(marker)) {
            out.write((profileId == null ? "" : profileId).getBytes(StandardCharsets.US_ASCII));
            out.getFD().sync();
        }
    }
    void releasing() { mode = Mode.SWITCHING; }
    void release() throws IOException {
        if (marker.exists() && !marker.delete()) throw new IOException("无法解除断线保护，请重试");
        profileId = null;
        mode = Mode.SYSTEM;
    }
}
