package com.mica.browser.proxy;

import com.mica.browser.app.Logs;
import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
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
        File f = file(c);
        if (!f.exists()) return new JSONObject();
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int read = in.read(buf);
            if (read <= 0) return new JSONObject();
            return new JSONObject(new String(buf, 0, read, "UTF-8"));
        } catch (Exception e) {
            Log.w("ProxyStore", "load fail", e);
            return new JSONObject();
        }
    }

    private static void save(Context c, JSONObject o) {
        try (FileOutputStream out = new FileOutputStream(file(c))) {
            out.write(o.toString().getBytes("UTF-8"));
        } catch (Exception e) {
            Log.w("ProxyStore", "save fail", e);
        }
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
            Logs.e("proxy", "保存节点配置失败，用户新增的订阅可能丢失", e);
        }
        save(c, root);
    }

    public static synchronized String selectedId(Context c) {
        return load(c).optString("selected", "");
    }

    public static synchronized void setSelected(Context c, String id) {
        JSONObject o = load(c);
        try {
            o.put("selected", id == null ? "" : id);
        } catch (Exception e) {
            Logs.w("proxy", "写入当前节点失败", e);
        }
        save(c, o);
    }

    /**
     * Reject stale fetches before either YAML or JSON is written. The class lock serializes
     * configuration RMW, but the two files are NOT a cross-file atomic transaction. Existing
     * save methods log disk failures; true means accepted, not guaranteed durable persistence.
     */
    public static synchronized boolean mergeSubIfCurrent(Context c, Sub expected,
            List<ProxyEntry> entries, String yaml) {
        Sub current = null;
        for (Sub candidate : subs(c)) {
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
        saveSubYaml(c, updated.name, yaml);
        mergeSub(c, updated, entries);
        return true;
    }

    /** 用新订阅结果替换该订阅的旧节点，返回合并后的全部节点。 */
    public static synchronized List<ProxyEntry> mergeSub(Context c, Sub sub, List<ProxyEntry> newOnes) {
        List<ProxyEntry> all = entries(c);
        List<ProxyEntry> kept = new ArrayList<>();
        for (ProxyEntry e : all) {
            if (!sub.name.equals(e.subName)) kept.add(e);
        }
        kept.addAll(newOnes);
        List<Sub> subs = subs(c);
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
        saveAll(c, subs, kept, selectedId(c));
        return kept;
    }

    public static synchronized void removeSub(Context c, String subName) {
        List<ProxyEntry> all = entries(c);
        List<ProxyEntry> kept = new ArrayList<>();
        for (ProxyEntry e : all) if (!subName.equals(e.subName)) kept.add(e);
        List<Sub> subs = subs(c);
        List<Sub> keptSubs = new ArrayList<>();
        for (Sub s : subs) if (!subName.equals(s.name)) keptSubs.add(s);
        saveAll(c, keptSubs, kept, selectedId(c));
        File yaml = yamlFile(c, subName);
        if (yaml.exists()) yaml.delete();
    }

    // ---------------------------------------------------------- 订阅原文

    /** 保存订阅原文（内核需要用完整的节点参数，如 ws-opts / plugin）。 */
    public static void saveSubYaml(Context c, String subName, String yaml) {
        if (subName == null || subName.isEmpty() || yaml == null || yaml.isEmpty()) return;
        try (FileOutputStream out = new FileOutputStream(yamlFile(c, subName))) {
            out.write(yaml.getBytes("UTF-8"));
        } catch (Exception e) {
            Log.w("ProxyStore", "save yaml fail", e);
        }
    }

    public static String subYaml(Context c, String subName) {
        if (subName == null || subName.isEmpty()) return "";
        File f = yamlFile(c, subName);
        if (!f.exists()) return "";
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int read = in.read(buf);
            return read <= 0 ? "" : new String(buf, 0, read, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private static File yamlFile(Context c, String subName) {
        return new File(c.getFilesDir(), "sub_" + Integer.toHexString(subName.hashCode()) + ".yaml");
    }
}
