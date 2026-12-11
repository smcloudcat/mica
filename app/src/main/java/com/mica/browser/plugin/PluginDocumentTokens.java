package com.mica.browser.plugin;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;

/** Navigation-scoped bearer capabilities, not an assertion of JavaScript frame identity. */
final class PluginDocumentTokens {
    interface Operation<T> { T run(String pluginId); }

    private final SecureRandom random = new SecureRandom();
    private final Map<String, String> tokens = new HashMap<>();
    private long generation;
    private String url;

    synchronized void begin(String nextUrl) {
        tokens.clear();
        generation++;
        url = nextUrl;
    }

    synchronized void revoke() {
        begin(null);
    }

    /** URL equality rejects stale callbacks for other URLs; it cannot identify same-URL loads. */
    synchronized long document(String expectedUrl) {
        return url != null && url.equals(expectedUrl) ? generation : -1;
    }

    synchronized String issue(String pluginId, long expectedGeneration) {
        if (url == null || expectedGeneration != generation || pluginId == null
                || pluginId.isEmpty()) return "";
        for (Map.Entry<String, String> entry : tokens.entrySet()) {
            if (pluginId.equals(entry.getValue())) return entry.getKey();
        }
        String token;
        do {
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            StringBuilder value = new StringBuilder(64);
            for (byte b : bytes) {
                value.append(Character.forDigit((b & 0xff) >>> 4, 16));
                value.append(Character.forDigit(b & 15, 16));
            }
            token = value.toString();
        } while (tokens.containsKey(token));
        tokens.put(token, pluginId);
        return token;
    }

    synchronized String issue(String pluginId) {
        return issue(pluginId, generation);
    }

    /** Keep validation and its side effect atomic relative to navigation/revocation. */
    synchronized <T> T use(String token, T denied, Operation<T> operation) {
        String pluginId = token == null ? null : tokens.get(token);
        return pluginId == null ? denied : operation.run(pluginId);
    }
}
