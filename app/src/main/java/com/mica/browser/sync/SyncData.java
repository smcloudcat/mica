package com.mica.browser.sync;

import android.content.Context;
import android.content.SharedPreferences;
import com.mica.browser.data.Db;
import com.mica.browser.plugin.Plugin;
import com.mica.browser.plugin.PluginEngine;
import com.mica.browser.plugin.PluginStore;
import java.io.IOException;
import java.util.*;

/** Explicit manual snapshots only. Call off the UI thread; no background synchronization. */
public final class SyncData {
    private SyncData() {}
    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences("mica_prefs", Context.MODE_PRIVATE);
    }

    public static byte[] exportData(Context context) {
        List<SyncSnapshot.Bookmark> rows = new ArrayList<>();
        for (Db.Item item : Db.get(context).exportBookmarksForSync(SyncSnapshot.MAX_BOOKMARKS)) {
            rows.add(new SyncSnapshot.Bookmark(item.url, item.title, item.ts));
        }
        Map<String, ?> local = prefs(context).getAll();
        Map<String, Object> settings = defaultSettings();
        for (String key : SyncSnapshot.SETTING_KEYS) {
            if (local.containsKey(key)) settings.put(key, local.get(key));
        }
        if (!local.containsKey("night_mode") && Boolean.TRUE.equals(local.get("night_web"))) {
            settings.put("night_mode", 1);
        }
        Map<String, Boolean> plugins = new LinkedHashMap<>();
        for (Plugin p : PluginStore.list(context)) {
            if (!SyncSnapshot.validPluginId(p.id())) throw new IllegalStateException("Invalid installed plugin id");
            plugins.put(p.id(), p.enabled);
        }
        return new SyncSnapshot(rows, settings, plugins).toBytes();
    }

    static boolean importedPluginEnabled(boolean desired, boolean localEnabled) {
        return desired && localEnabled;
    }

    private static Map<String, Object> defaultSettings() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("theme", 0); out.put("search", "bing");
        out.put("font_scale", 100); out.put("no_image", false); out.put("hide_bars", true);
        out.put("night_mode", 0); out.put("night_start", 22); out.put("night_end", 7);
        out.put("night_invert", true); out.put("read_font", 110); out.put("read_theme", -1);
        out.put("update_auto", true);
        return out;
    }

    /** Validate everything before any write. Bookmarks commit before preferences; these stores
     * cannot share a transaction. On preference commit failure an exception reports partial
     * import (bookmarks may already be merged); safe to retry since merges are idempotent.
     * Missing settings/switches leave local values untouched. Consent is NEVER imported. */
    public static final class PartialImportException extends IOException {
        public PartialImportException() {
            super("Preferences could not be saved; bookmarks may already be merged");
        }
    }

    public static synchronized void importData(Context context, byte[] bytes) throws Exception {
        SyncSnapshot snapshot = SyncSnapshot.parse(bytes);
        List<Db.Item> rows = new ArrayList<>();
        for (SyncSnapshot.Bookmark b : snapshot.bookmarks) {
            Db.Item row = new Db.Item(); row.url = b.url; row.title = b.title; row.ts = b.ts; rows.add(row);
        }
        SharedPreferences sp = prefs(context);
        SharedPreferences.Editor edit = sp.edit();
        for (Map.Entry<String, Object> e : snapshot.settings.entrySet()) {
            Object v = e.getValue();
            if (v instanceof Boolean) edit.putBoolean(e.getKey(), (Boolean) v);
            else if (v instanceof Integer) edit.putInt(e.getKey(), (Integer) v);
            else edit.putString(e.getKey(), (String) v);
        }
        if (snapshot.settings.containsKey("night_mode")) {
            edit.putBoolean("night_web", Integer.valueOf(1).equals(snapshot.settings.get("night_mode")));
        }
        // Remote snapshots can disable installed plugins, but never activate a disabled
        // plugin. Enabling still requires a local operation; no consent state is imported.
        for (Plugin installed : PluginStore.list(context)) {
            Boolean desired = snapshot.plugins.get(installed.id());
            if (desired == null) continue;
            edit.putBoolean("plugin_on_" + installed.id(), importedPluginEnabled(desired, installed.enabled));
        }
        Db.get(context).mergeBookmarksForSync(rows);
        boolean committed = edit.commit();
        // commit(false) may still alter the in-memory preferences; always invalidate cache.
        PluginEngine.clearCache();
        if (!committed) throw new PartialImportException();
    }
}
