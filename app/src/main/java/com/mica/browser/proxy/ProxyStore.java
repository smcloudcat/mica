package com.mica.browser.proxy;

import com.mica.browser.app.Logs;
import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** 代理节点与订阅持久化。 */
public final class ProxyStore {

    public static class Sub {
        public String id = "";
        public String name = "";
        public String url = "";
        public long ts;
        public int count;
    }

    private ProxyStore() {}

    private static File file(Context c) {
        return new File(c.getFilesDir(), "mica_proxies.json");
    }

    private static JSONObject load(Context c) {
        try {
            return loadChecked(c);
        } catch (IOException e) {
            Log.w("ProxyStore", "load fail", e);
            return new JSONObject();
        }
    }

    private static JSONObject loadChecked(Context c) throws IOException {
        File f = file(c);
        try {
            return new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        } catch (java.nio.file.NoSuchFileException missing) {
            return new JSONObject();
        } catch (org.json.JSONException e) {
            throw new IOException("Invalid proxy configuration", e);
        }
    }

    private static void saveChecked(Context c, JSONObject root) throws IOException {
        AtomicConfigFile.write(file(c), root.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** One immutable JSON generation; getters return fresh mutable model copies, off-main. */
    public static final class StartupSnapshot {
        private final String json;

        private StartupSnapshot(JSONObject root) { json = root.toString(); }

        private JSONObject root() {
            try { return new JSONObject(json); }
            catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
        }

        public String selectedId() { return root().optString("selected", ""); }
        public List<ProxyEntry> entries() { return parseEntries(root()); }
        public List<Sub> subs() { return parseSubs(root()); }
    }

    public static synchronized StartupSnapshot startupSnapshot(Context c) {
        return new StartupSnapshot(load(c));
    }

    /** A single generation without disguising malformed or unreadable files as empty. */
    public static synchronized StartupSnapshot startupSnapshotChecked(Context c) throws IOException {
        return new StartupSnapshot(loadChecked(c));
    }

    public static synchronized List<Sub> subs(Context c) {
        return parseSubs(load(c));
    }

    private static List<Sub> parseSubs(JSONObject root) {
        List<Sub> list = new ArrayList<>();
        JSONArray arr = root.optJSONArray("subs");
        if (arr == null) return list;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Sub s = new Sub();
            s.id = o.optString("id");
            s.name = o.optString("name");
            s.url = o.optString("url");
            s.ts = o.optLong("ts");
            s.count = o.optInt("count");
            list.add(s);
        }
        return list;
    }

    public static synchronized List<ProxyEntry> entries(Context c) {
        return parseEntries(load(c));
    }

    private static List<ProxyEntry> parseEntries(JSONObject root) {
        List<ProxyEntry> list = new ArrayList<>();
        JSONArray arr = root.optJSONArray("entries");
        if (arr == null) return list;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) list.add(ProxyEntry.fromJson(o));
        }
        return list;
    }

    public static synchronized void saveAll(Context c, List<Sub> subs, List<ProxyEntry> entries, String selectedId) {
        try {
            saveAllChecked(c, subs, entries, selectedId);
        } catch (IOException e) {
            Logs.e("proxy", "Cannot save proxy configuration; previous file retained", e);
        }
    }

    public static synchronized void saveAllChecked(Context c, List<Sub> subs,
            List<ProxyEntry> entries, String selectedId) throws IOException {
        JSONObject root = new JSONObject();
        try {
            JSONArray sa = new JSONArray();
            for (Sub s : subs) {
                JSONObject o = new JSONObject();
                o.put("id", s.id);
                o.put("name", s.name);
                o.put("url", s.url);
                o.put("ts", s.ts);
                o.put("count", s.count);
                sa.put(o);
            }
            JSONArray ea = new JSONArray();
            for (ProxyEntry e : entries) ea.put(e.toJson());
            root.put("subs", sa);
            root.put("entries", ea);
            root.put("selected", selectedId == null ? "" : selectedId);
        } catch (Exception e) {
            throw new IOException("Cannot serialize proxy configuration", e);
        }
        saveChecked(c, root);
    }

    public static synchronized String selectedId(Context c) {
        return load(c).optString("selected", "");
    }

    public static synchronized void setSelected(Context c, String id) {
        try {
            setSelectedChecked(c, id);
        } catch (IOException e) {
            Logs.w("proxy", "Cannot persist selected proxy; previous file retained", e);
        }
    }

    public static synchronized void setSelectedChecked(Context c, String id) throws IOException {
        JSONObject o = loadChecked(c);
        try {
            o.put("selected", id == null ? "" : id);
        } catch (org.json.JSONException e) {
            throw new IOException("Cannot serialize selected proxy", e);
        }
        saveChecked(c, o);
    }

    /** Compatibility wrapper: false means stale OR failed; use checked API to distinguish. */
    public static synchronized boolean mergeSubIfCurrent(Context c, Sub expected,
            List<ProxyEntry> entries, String yaml) {
        try {
            return mergeSubIfCurrentChecked(c, expected, entries, yaml);
        } catch (IOException e) {
            Logs.e("proxy", "Cannot persist subscription update", e);
            return false;
        }
    }

    /**
     * False means stale, IOException means persistence failed. Both files are individually
     * atomic, NOT a cross-file transaction: a JSON failure may follow a successful YAML save.
     * The class lock covers the freshness check and both writes.
     */
    public static synchronized boolean mergeSubIfCurrentChecked(Context c, Sub expected,
            List<ProxyEntry> entries, String yaml) throws IOException {
        JSONObject root = loadChecked(c);
        Sub current = null;
        for (Sub candidate : parseSubs(root)) {
            if (java.util.Objects.equals(candidate.id, expected.id)
                    && java.util.Objects.equals(candidate.name, expected.name)) {
                current = candidate;
                break;
            }
        }
        if (current == null || !java.util.Objects.equals(current.url, expected.url)
                || current.ts != expected.ts) return false;
        Sub updated = new Sub();
        updated.id = current.id;
        updated.name = current.name;
        updated.url = current.url;
        updated.ts = System.currentTimeMillis();
        updated.count = entries.size();
        saveSubYamlChecked(c, updated.name, yaml);
        mergeSubChecked(c, updated, entries, true);
        return true;
    }

    /** 用新订阅结果替换该订阅的旧节点，返回合并后的全部节点。 */
    public static synchronized List<ProxyEntry> mergeSub(Context c, Sub sub, List<ProxyEntry> newOnes) {
        try {
            return mergeSubChecked(c, sub, newOnes);
        } catch (IOException e) {
            Logs.e("proxy", "Cannot merge subscription; previous JSON retained", e);
            return entries(c);
        }
    }

    /**
     * Import under one Store lock, with checked RMW validation before touching YAML.
     * Each replacement is atomic, not a cross-file transaction: JSON failure may leave new YAML.
     */
    public static synchronized List<ProxyEntry> importSubChecked(Context c, Sub sub,
            List<ProxyEntry> newOnes, String yaml) throws IOException {
        loadChecked(c);
        saveSubYamlChecked(c, sub.name, yaml);
        return mergeSubChecked(c, sub, newOnes);
    }

    public static synchronized List<ProxyEntry> mergeSubChecked(Context c, Sub sub,
            List<ProxyEntry> newOnes) throws IOException {
        return mergeSubChecked(c, sub, newOnes, false);
    }

    /** Caller holds the Store class lock throughout RMW and selection invalidation. */
    private static List<ProxyEntry> mergeSubChecked(Context c, Sub sub,
            List<ProxyEntry> newOnes, boolean clearRemovedSelection) throws IOException {
        JSONObject root = loadChecked(c);
        List<ProxyEntry> all = parseEntries(root);
        List<ProxyEntry> kept = new ArrayList<>();
        for (ProxyEntry e : all) {
            if (!sub.name.equals(e.subName)) kept.add(e);
        }
        kept.addAll(newOnes);
        List<Sub> subs = parseSubs(root);
        boolean found = false;
        for (Sub s : subs) {
            if (s.name.equals(sub.name)) {
                s.count = newOnes.size();
                s.ts = System.currentTimeMillis();
                s.url = sub.url;
                s.id = sub.id;
                found = true;
            }
        }
        if (!found) subs.add(sub);
        String selected = root.optString("selected", "");
        if (clearRemovedSelection && !selected.isEmpty()) {
            boolean selectedBefore = false;
            boolean selectedAfter = false;
            for (ProxyEntry entry : all) {
                if (sub.name.equals(entry.subName) && selected.equals(entry.id())) selectedBefore = true;
            }
            for (ProxyEntry entry : kept) {
                if (selected.equals(entry.id())) selectedAfter = true;
            }
            if (selectedBefore && !selectedAfter) selected = "";
        }
        saveAllChecked(c, subs, kept, selected);
        return kept;
    }

    public static synchronized void removeSub(Context c, String subName) {
        try {
            removeSubChecked(c, subName);
        } catch (IOException e) {
            Logs.e("proxy", "Cannot remove subscription", e);
        }
    }

    public static synchronized void removeSubChecked(Context c, String subName) throws IOException {
        JSONObject root = loadChecked(c);
        List<ProxyEntry> all = parseEntries(root);
        List<ProxyEntry> kept = new ArrayList<>();
        for (ProxyEntry e : all) if (!subName.equals(e.subName)) kept.add(e);
        List<Sub> subs = parseSubs(root);
        List<Sub> keptSubs = new ArrayList<>();
        for (Sub s : subs) if (!subName.equals(s.name)) keptSubs.add(s);
        saveAllChecked(c, keptSubs, kept, root.optString("selected", ""));
        Files.deleteIfExists(yamlFile(c, subName).toPath());
    }

    // ---------------------------------------------------------- 订阅原文

    /** 保存订阅原文（内核需要用完整的节点参数，如 ws-opts / plugin）。 */
    public static synchronized void saveSubYaml(Context c, String subName, String yaml) {
        try {
            saveSubYamlChecked(c, subName, yaml);
        } catch (IOException e) {
            Log.w("ProxyStore", "save yaml fail", e);
        }
    }

    public static synchronized void saveSubYamlChecked(Context c, String subName, String yaml)
            throws IOException {
        if (subName == null || subName.isEmpty() || yaml == null || yaml.isEmpty()) {
            throw new IOException("Subscription name and YAML must not be empty");
        }
        AtomicConfigFile.write(yamlFile(c, subName), yaml.getBytes(StandardCharsets.UTF_8));
    }

    public static synchronized String subYaml(Context c, String subName) {
        if (subName == null || subName.isEmpty()) return "";
        File f = yamlFile(c, subName);
        if (!f.exists()) return "";
        try {
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            Log.w("ProxyStore", "load yaml fail", e);
            return "";
        }
    }

    private static File yamlFile(Context c, String subName) {
        return new File(c.getFilesDir(), "sub_" + Integer.toHexString(subName.hashCode()) + ".yaml");
    }
}
