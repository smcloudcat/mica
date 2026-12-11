package com.mica.browser.plugin;

import java.util.Objects;

/** Collision-free keys for plugin configuration, independent of Android storage. */
final class PluginStorageKey {
    // Deliberately disjoint from legacy "plg_" keys, even for unusual plugin IDs.
    private static final String PREFIX = "plg:v2:";
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private PluginStorageKey() {}

    /**
     * Encode each UTF-16 code unit as four hex digits, with a non-hex field separator.
     * This is injective even for empty strings or unpaired surrogates, and produces only
     * ASCII suitable for SharedPreferences XML (including when inputs contain controls).
     *
     * <p>Never fall back to or migrate legacy plg_<id>_<key> entries: their owner cannot
     * be determined unambiguously. Existing plugins must recreate their configuration;
     * legacy values are left untouched but are no longer readable through the bridge.</p>
     */
    static String encode(String pluginId, String key) {
        Objects.requireNonNull(pluginId, "pluginId");
        Objects.requireNonNull(key, "key");
        StringBuilder out = new StringBuilder(PREFIX);
        appendHex(out, pluginId);
        out.append(':');
        appendHex(out, key);
        return out.toString();
    }

    private static void appendHex(StringBuilder out, String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            out.append(HEX[(c >>> 12) & 15]);
            out.append(HEX[(c >>> 8) & 15]);
            out.append(HEX[(c >>> 4) & 15]);
            out.append(HEX[c & 15]);
        }
    }
}
