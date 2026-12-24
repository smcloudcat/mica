package cn.czzu.mica;

import java.net.URI;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Pure rules shared with the desktop auto-sleep scheduler; no Android dependencies. */
final class AutoSleep {
    static final List<Integer> MINUTES = List.of(5, 15, 30, 60);
    static final int DEFAULT_MINUTES = 30;
    static final int MAX_ALLOW = 256;

    static String domain(String raw) {
        if (raw == null) return "";
        String host = raw.trim().toLowerCase(Locale.ROOT);
        if (host.length() > 254) return "";
        while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if (host.isEmpty() || host.length() > 253) return "";
        String[] labels = host.split("\\.", -1);
        if (labels.length < 2) return "";
        for (String label : labels) if (!label.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) return "";
        if (!labels[labels.length - 1].matches(".*[a-z].*")) return "";
        return host;
    }

    static List<String> allowList(Iterable<String> values) {
        if (values == null) return List.of();
        Set<String> result = new LinkedHashSet<>();
        int count = 0;
        for (String raw : values) {
            if (++count > MAX_ALLOW) throw new IllegalArgumentException("不休眠网站最多 256 条");
            String host = domain(raw);
            if (host.isEmpty()) throw new IllegalArgumentException("不休眠网站第 " + count + " 条无效，请填写纯域名");
            result.add(host);
        }
        return List.copyOf(result);
    }

    static boolean allows(String url, List<String> allow) {
        if (allow == null || allow.isEmpty()) return false;
        String host;
        try { host = domain(URI.create(url).getHost()); } catch (RuntimeException invalid) { return false; }
        if (host.isEmpty()) return false;
        String candidate = host;
        while (candidate.contains(".")) {
            if (allow.contains(candidate)) return true;
            candidate = candidate.substring(candidate.indexOf('.') + 1);
        }
        return allow.contains(candidate);
    }

    static boolean due(boolean enabled, boolean foreground, boolean active, boolean isPrivate, boolean pinned,
            boolean sleeping, boolean loaded, boolean loading, boolean titleReady, boolean scriptBlocked,
            String error, String url, boolean hasView, long lastActiveAt, long now, int minutes, List<String> allow) {
        if (!enabled || !foreground || active || isPrivate || pinned || sleeping) return false;
        if (!loaded || loading || !titleReady || scriptBlocked || !hasView) return false;
        if (error == null || !error.isEmpty()) return false;
        if (!SafeHttp.webUrl(url)) return false;
        if (!MINUTES.contains(minutes)) return false;
        if (lastActiveAt <= 0 || now - lastActiveAt < minutes * 60000L) return false;
        return !allows(url, allow);
    }
}
