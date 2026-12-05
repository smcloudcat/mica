package com.mica.browser.dns;

import java.util.ArrayList;
import java.util.List;

/** DNS 运行状态（进程内共享，供 UI 展示）。 */
public final class DnsState {

    public static volatile boolean running;
    public static volatile String serverId = "system";
    public static volatile String label = "";
    public static volatile String mode = "udp";
    public static volatile int queries;
    public static volatile int errors;
    public static volatile long lastLatencyMs;
    public static volatile String lastError = "";

    private static final List<String> log = new ArrayList<>();

    private DnsState() {}

    public static void addLog(String s) {
        synchronized (log) {
            log.add(0, s);
            while (log.size() > 40) log.remove(log.size() - 1);
        }
    }

    public static List<String> logs() {
        synchronized (log) {
            return new ArrayList<>(log);
        }
    }

    public static void clear() {
        queries = 0;
        errors = 0;
        lastError = "";
        synchronized (log) { log.clear(); }
    }
}
