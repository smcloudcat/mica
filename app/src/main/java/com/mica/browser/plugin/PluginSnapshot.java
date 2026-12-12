package com.mica.browser.plugin;

import android.content.Context;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Fully pre-read resources. No mutable Plugin/manifest/file objects escape the IO worker. */
final class PluginSnapshot {
    static final int MAX_PLUGINS = 128;
    static final long MAX_TEXT_BYTES = 8L * 1024 * 1024;
    static final String TOKEN = "__MICA_SNAPSHOT_TOKEN__";
    final List<Entry> entries;

    private PluginSnapshot(List<Entry> entries) {
        this.entries = Collections.unmodifiableList(new ArrayList<>(entries));
    }

    static PluginSnapshot load(Context app) throws Exception {
        // Keep list + resource reads consistent with commits/deletes/enable changes.
        synchronized (PluginStore.class) {
            List<Plugin> plugins = PluginStore.listForSnapshot(app, MAX_PLUGINS);
            List<Entry> entries = new ArrayList<>();
            long bytes = 0;
            for (Plugin plugin : plugins) {
                if (!plugin.enabled) continue;
                String css, code;
                try {
                    css = PluginResource.read(plugin.dir, plugin.manifest.css);
                    code = PluginResource.read(plugin.dir, plugin.manifest.js);
                } catch (IOException invalidResource) {
                    com.mica.browser.app.Logs.w("plugin", "Rejected plugin resources: " + plugin.id(), invalidResource);
                    continue;
                }
                if (plugin.builtin() && "builtin-video-speed".equals(plugin.id())) {
                    String speed = org.json.JSONObject.quote(com.mica.browser.i18n.I18n.s(
                            com.mica.browser.R.string.p34_module_speed_prefix));
                    code = code.replace("'倍速 '", speed).replace("'Speed '", speed);
                }
                Entry entry = new Entry(plugin.manifest, css, code);
                // Conservative retained UTF-16 budget, including prepared API/GM shim and metadata.
                // Charge each string separately: summing int lengths first can overflow.
                bytes = chargeText(bytes, entry.css);
                bytes = chargeText(bytes, entry.code);
                bytes = chargeText(bytes, entry.shim);
                bytes = chargeText(bytes, entry.id);
                bytes = chargeText(bytes, entry.name);
                for (String pattern : entry.matches) bytes = chargeText(bytes, pattern);
                entries.add(entry);
            }
            return new PluginSnapshot(entries);
        }
    }

    private static long chargeText(long used, String text) throws IOException {
        long added = 2L * text.length();
        // Validate the accumulator before subtracting, and compare before adding.
        if (used < 0 || used > MAX_TEXT_BYTES || added > MAX_TEXT_BYTES - used) {
            throw new IOException("Plugin snapshot exceeds 8 MiB retained text budget");
        }
        return used + added;
    }

    static final class Entry {
        final String id, name, css, code, shim;
        final boolean atStart;
        private final List<String> matches;
        Entry(PluginManifest manifest, String css, String code) {
            id = manifest.id;
            name = manifest.name;
            atStart = manifest.runsAtStart();
            matches = Collections.unmodifiableList(new ArrayList<>(manifest.matches));
            this.css = css;
            this.code = code;
            shim = PluginEngine.apiShim(manifest, TOKEN)
                    + (manifest.userscript ? PluginEngine.gmShim(manifest) : "");
        }
        boolean matches(String url) {
            if (url == null || (!url.startsWith("http://") && !url.startsWith("https://"))) return false;
            for (String pattern : matches) if (PluginManifest.glob(pattern, url)) return true;
            return false;
        }
    }
}
