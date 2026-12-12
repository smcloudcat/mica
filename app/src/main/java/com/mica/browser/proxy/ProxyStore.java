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

    private static final String CONFIG_FILE = "mica_proxies.json";

    private static File file(Context c) {
        return new File(c.getFilesDir(), CONFIG_FILE);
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
        File root = c.getFilesDir();
        ProxyStoreTransaction.recover(root);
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
        ProxyStoreTransaction.recover(c.getFilesDir());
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
        JSONObject root = serializeRoot(subs, entries, selectedId);
        saveChecked(c, root);
    }

    private static JSONObject serializeRoot(List<Sub> subs, List<ProxyEntry> entries,
            String selectedId) throws IOException {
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
        return root;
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
     * False means stale; one journaled transaction publishes YAML and JSON together.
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
        JSONObject next = mergedRoot(root, updated, entries, true);
        commitSubscription(c, next, updated.name, yaml);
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
     * Import under one Store lock, with checked RMW validation before the recoverable commit.
     */
    public static synchronized List<ProxyEntry> importSubChecked(Context c, Sub sub,
            List<ProxyEntry> newOnes, String yaml) throws IOException {
        JSONObject root = loadChecked(c);
        JSONObject next = mergedRoot(root, sub, newOnes, false);
        commitSubscription(c, next, sub.name, yaml);
        return parseEntries(next);
    }

    public static synchronized List<ProxyEntry> mergeSubChecked(Context c, Sub sub,
            List<ProxyEntry> newOnes) throws IOException {
        return mergeSubChecked(c, sub, newOnes, false);
    }

    /** Caller holds the Store class lock throughout RMW and selection invalidation. */
    private static List<ProxyEntry> mergeSubChecked(Context c, Sub sub,
            List<ProxyEntry> newOnes, boolean clearRemovedSelection) throws IOException {
        JSONObject root = loadChecked(c);
        JSONObject next = mergedRoot(root, sub, newOnes, clearRemovedSelection);
        saveChecked(c, next);
        return parseEntries(next);
    }

    private static JSONObject mergedRoot(JSONObject root, Sub sub, List<ProxyEntry> newOnes,
            boolean clearRemovedSelection) throws IOException {
        List<ProxyEntry> all = parseEntries(root);
        List<ProxyEntry> kept = new ArrayList<>();
        for (ProxyEntry e : all) {
            if (!sub.name.equals(e.subName)) kept.add(e);
        }
        kept.addAll(newOnes);
        List<Sub> subs = parseSubs(root);
        boolean found = false;
        for (Sub existing : subs) {
            if (existing.name.equals(sub.name)) {
                existing.count = newOnes.size();
                existing.ts = System.currentTimeMillis();
                existing.url = sub.url;
                existing.id = sub.id;
                found = true;
            }
        }
        if (!found) {
            Sub added = new Sub();
            added.id = sub.id; added.name = sub.name; added.url = sub.url;
            added.ts = sub.ts; added.count = sub.count;
            subs.add(added);
        }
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
        return serializeRoot(subs, kept, selected);
    }

    private static void commitSubscription(Context c, JSONObject next, String subName, String yaml)
            throws IOException {
        if (subName == null || subName.isEmpty() || yaml == null || yaml.isEmpty()) {
            throw new IOException("Subscription name and YAML must not be empty");
        }
        ProxyStoreTransaction.commit(c.getFilesDir(), CONFIG_FILE,
                next.toString().getBytes(StandardCharsets.UTF_8),
                yamlFile(c, subName).getName(), yaml.getBytes(StandardCharsets.UTF_8), null);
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
        JSONObject next = serializeRoot(keptSubs, kept, root.optString("selected", ""));
        ProxyStoreTransaction.commit(c.getFilesDir(), CONFIG_FILE,
                next.toString().getBytes(StandardCharsets.UTF_8),
                yamlFile(c, subName).getName(), null, null);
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
        ProxyStoreTransaction.recover(c.getFilesDir());
        AtomicConfigFile.write(yamlFile(c, subName), yaml.getBytes(StandardCharsets.UTF_8));
    }

    public static synchronized String subYaml(Context c, String subName) {
        try {
            return subYamlChecked(c, subName);
        } catch (IOException e) {
            Log.w("ProxyStore", "load yaml fail", e);
            return "";
        }
    }

    public static synchronized String subYamlChecked(Context c, String subName) throws IOException {
        if (subName == null || subName.isEmpty()) return "";
        ProxyStoreTransaction.recover(c.getFilesDir());
        File f = yamlFile(c, subName);
        if (!f.exists()) return "";
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static File yamlFile(Context c, String subName) {
        return new File(c.getFilesDir(), "sub_" + Integer.toHexString(subName.hashCode()) + ".yaml");
    }
}
