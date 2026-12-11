package com.mica.browser.plugin;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import com.mica.browser.app.Logs;
import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import com.mica.browser.data.Prefs;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 插件的安装 / 列表 / 启停。插件都放在 filesDir/plugins/&lt;id&gt;/ 下，
 * 一个目录就是一份插件（manifest.json + main.js + style.css）。
 */
public final class PluginStore {

    private static final String TAG = "PluginStore";
    private static final String ROOT = "plugins";

    private PluginStore() {}

    public static File root(Context c) {
        File d = new File(c.getFilesDir(), ROOT);
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static synchronized List<Plugin> list(Context c) {
        recover(c);
        List<Plugin> out = new ArrayList<>();
        File[] dirs = root(c).listFiles();
        if (dirs == null) return out;
        for (File d : dirs) {
            if (!d.isDirectory()) continue;
            Plugin p = load(c, d);
            if (p != null) out.add(p);
        }
        Collections.sort(out, (a, b) -> {
            if (a.builtin() != b.builtin()) return a.builtin() ? -1 : 1;
            return a.manifest.name.compareToIgnoreCase(b.manifest.name);
        });
        return out;
    }

    public static synchronized Plugin load(Context c, File dir) {
        File mf = new File(dir, "manifest.json");
        if (!mf.exists()) return null;
        try {
            String json = readText(mf);
            PluginManifest m = PluginManifest.parse(json);
            if (m.id.isEmpty()) m.id = dir.getName();
            if (m.name.isEmpty()) m.name = m.id;
            return new Plugin(dir, m, isEnabled(c, m.id, m.defaultEnabled));
        } catch (Throwable t) {
            Log.w(TAG, "读取插件失败 " + dir.getName() + ": " + t);
            return null;
        }
    }

    public static synchronized Plugin find(Context c, String id) {
        for (Plugin p : list(c)) {
            if (p.id().equals(id)) return p;
        }
        return null;
    }

    // ---------------------------------------------------------------- 启停

    private static String key(String id) {
        return "plugin_on_" + id;
    }

    public static boolean isEnabled(Context c, String id, boolean def) {
        return Prefs.getBool(c, key(id), def);
    }

    public static synchronized void setEnabled(Context c, String id, boolean on) {
        Prefs.setBool(c, key(id), on);
    }

    // ---------------------------------------------------------------- 安装

    public static class Result {
        public boolean ok;
        public String message;
        public String id;
        private File stage;
        private File payload;
        private Plugin preview;
        private boolean consumed;

        /** Metadata for consent only; never returned by list/find and always disabled. */
        public Plugin preview() { return preview; }

        static Result ok(String id, String name) {
            Result r = new Result();
            r.ok = true;
            r.id = id;
            r.message = I18n.s(R.string.p34_module_installed, name);
            return r;
        }

        static Result fail(String msg) {
            Result r = new Result();
            r.message = msg;
            return r;
        }
    }

    /** Stage a ZIP for consent. This does NOT install or enable it; call commit/cancel. */
    public static Result installZip(Context c, InputStream in) {
        File stage = null;
        boolean retained = false;
        try {
            stage = newStage(c);
            File payload = new File(stage, "payload");
            if (!payload.mkdir()) throw new java.io.IOException("Cannot create payload directory");
            unzip(in, payload);
            File mf = new File(payload, "manifest.json");
            if (!mf.exists()) {
                File[] kids = payload.listFiles();
                if (kids != null) for (File k : kids) {
                    if (k.isDirectory() && new File(k, "manifest.json").exists()) {
                        payload = k;
                        mf = new File(k, "manifest.json");
                        break;
                    }
                }
            }
            if (!mf.exists()) return Result.fail(I18n.s(R.string.p34_module_manifest_missing));
            PluginManifest m = PluginManifest.parse(readText(mf));
            if (m.id.isEmpty()) m.id = "plugin-" + java.util.UUID.randomUUID();
            if (m.name.isEmpty()) m.name = m.id;
            if (m.js.isEmpty() && m.css.isEmpty()) return Result.fail(I18n.s(R.string.p34_module_empty_manifest));
            if (!safeId(m.id)) return Result.fail(I18n.s(R.string.p34_module_invalid_plugin_id));
            PluginResource.validate(payload, m.js, m.css);
            // Persist generated id/name as well as the exact metadata shown for consent.
            writeText(mf, m.toJson());
            Result r = staged(stage, payload, m);
            retained = true;
            return r;
        } catch (Throwable t) {
            return Result.fail(I18n.s(R.string.p34_module_install_failed, t));
        } finally {
            try { in.close(); } catch (Throwable e) { Logs.d("plugin", "关闭插件包输入流失败", e); }
            if (!retained) deleteDir(stage);
        }
    }

    /** Stage a userscript; callers must explicitly commit after consent. */
    public static Result installUserscript(Context c, String fileName, String text) {
        File stage = null;
        boolean retained = false;
        try {
            if (text == null || text.trim().isEmpty()) return Result.fail(I18n.s(R.string.p34_module_empty_script));
            if (text.length() > 1024 * 1024) throw new java.io.IOException("Userscript exceeds limit");
            if (!text.contains("==UserScript==")) return Result.fail(I18n.s(R.string.p34_module_invalid_userscript));
            PluginManifest m = PluginManifest.parseUserscript(text, fileName);
            if (!safeId(m.id)) return Result.fail(I18n.s(R.string.p34_module_script_id_failed));
            stage = newStage(c);
            File payload = new File(stage, "payload");
            if (!payload.mkdir()) throw new java.io.IOException("Cannot create payload directory");
            writeText(new File(payload, "manifest.json"), m.toJson());
            writeText(new File(payload, "main.js"), text);
            PluginResource.validate(payload, m.js, m.css);
            Result r = staged(stage, payload, m);
            retained = true;
            return r;
        } catch (Throwable t) {
            return Result.fail(I18n.s(R.string.p34_module_script_install_failed, t));
        } finally {
            if (!retained) deleteDir(stage);
        }
    }

    private static File newStage(Context c) throws Exception {
        File parent = new File(c.getFilesDir(), "plugins-staging");
        if (!parent.isDirectory() && !parent.mkdirs()) throw new java.io.IOException("Cannot create staging root");
        return java.nio.file.Files.createTempDirectory(parent.toPath(), "install-").toFile();
    }

    private static Result staged(File stage, File payload, PluginManifest m) {
        Result r = Result.ok(m.id, m.name);
        r.stage = stage;
        r.payload = payload;
        r.preview = new Plugin(payload, m, false);
        return r;
    }

    /** Cancels only this stage; installed files and preferences are never touched. */
    public static synchronized void cancel(Result r) {
        if (r == null || r.consumed) return;
        r.consumed = true;
        deleteDir(r.stage);
    }

    /** Publishes complete directories under the same lock as list/load/delete. */
    public static synchronized Result commit(Context c, Result r) {
        if (r == null || !r.ok || r.consumed || r.stage == null || r.preview == null) {
            return Result.fail("Plugin stage is no longer available");
        }
        try {
            PluginManifest m = PluginManifest.parse(readText(new File(r.payload, "manifest.json")));
            if (!safeId(m.id) || !m.id.equals(r.id)) throw new java.io.IOException("Invalid staged plugin id");
            PluginResource.validate(r.payload, m.js, m.css);
            recover(c);
            File dest = new File(root(c), m.id);
            boolean update = dest.exists();
            Plugin old = update ? load(c, dest) : null;
            if (update && old == null) throw new java.io.IOException("Cannot read installed plugin");
            boolean enabled = !update || old.enabled;
            // Freeze the previous effective default, so changing default_enabled cannot enable an update.
            m.defaultEnabled = enabled;
            writeText(new File(r.payload, "manifest.json"), m.toJson());
            File backupRoot = new File(c.getFilesDir(), "plugins-backup");
            if (!backupRoot.isDirectory() && !backupRoot.mkdirs()) throw new java.io.IOException("Cannot create backup root");
            File backup = new File(backupRoot, m.id);
            if (backup.exists()) throw new java.io.IOException("Unrecovered plugin backup");
            // Snapshot presence as well as value without coupling to Prefs' storage name.
            boolean previous = isEnabled(c, m.id, false);
            boolean hadPreference = previous == isEnabled(c, m.id, true);
            try {
                // Write before publication: a preference failure must not publish new files.
                if (!update) setEnabled(c, m.id, true);
                PluginInstallTransaction.publish(r.payload, dest, backup);
            } catch (Throwable failure) {
                if (!update) {
                    if (hadPreference) setEnabled(c, m.id, previous);
                    else Prefs.remove(c, key(m.id));
                }
                throw failure;
            }
            deleteDir(backup);
            r.consumed = true;
            deleteDir(r.stage);
            PluginEngine.clearCache();
            return Result.ok(m.id, m.name);
        } catch (Throwable t) {
            cancel(r);
            return Result.fail(I18n.s(R.string.p34_module_install_failed, t));
        }
    }

    /** Recover a process death between the two directory renames. No partial copies are exposed. */
    private static void recover(Context c) {
        File[] backups = new File(c.getFilesDir(), "plugins-backup").listFiles();
        if (backups == null) return;
        for (File backup : backups) {
            if (!backup.isDirectory() || !safeId(backup.getName())) continue;
            File dest = new File(root(c), backup.getName());
            if (dest.exists()) deleteDir(backup);
            else if (!backup.renameTo(dest)) Log.w(TAG, "Cannot restore plugin " + backup.getName());
        }
    }

    public static synchronized Result delete(Context c, Plugin p) {
        if (p == null) return Result.fail(I18n.s(R.string.p34_module_plugin_missing));
        if (p.builtin()) {
            // 内置插件删了下次启动还会回来，直接提示停用
            setEnabled(c, p.id(), false);
            PluginEngine.clearCache();
            return Result.fail(I18n.s(R.string.p34_module_builtin_disabled));
        }
        boolean ok = deleteDir(p.dir);
        if (ok) {
            // 连同该插件的启停状态一起清掉，否则下次装同名插件会「继承」上次的开关
            Prefs.remove(c, key(p.id()));
        }
        PluginEngine.clearCache();
        return ok ? Result.ok(p.id(), p.displayName()) : Result.fail(I18n.s(R.string.p34_module_delete_failed));
    }

    // ---------------------------------------------------------------- 内置插件

    /** 首次启动把 assets/plugins 下的内置插件铺到 filesDir（不覆盖用户改动）。 */
    public static synchronized void seedBuiltins(Context c) {
        AssetManager am = c.getAssets();
        try {
            String[] ids = am.list(ROOT);
            if (ids == null || ids.length == 0) return;
            for (String id : ids) {
                File dest = new File(root(c), "builtin-" + id);
                String[] files = am.list(ROOT + "/" + id);
                if (files == null || files.length == 0) continue;
                if (!dest.exists()) {
                    if (!dest.mkdirs()) continue;
                    for (String f : files) {
                        copyAsset(am, ROOT + "/" + id + "/" + f, new File(dest, f));
                    }
                } else {
                    // 已经装过：只同步清单。内置插件的清单由 APK 提供，不归用户管；
                    // 权限声明改了（或新增 permissions 字段）必须跟着版本走，否则老用户
                    // 会一直停在「未声明权限」的旧状态。
                    copyAsset(am, ROOT + "/" + id + "/manifest.json",
                            new File(dest, "manifest.json"));
                }
                // 内置插件的 id 以 builtin- 开头，避免和用户装的撞车
                File mf = new File(dest, "manifest.json");
                if (mf.exists()) {
                    try {
                        PluginManifest m = PluginManifest.parse(readText(mf));
                        m.id = "builtin-" + id;
                        writeText(mf, m.toJson());
                    } catch (Throwable e) {
                        Logs.w("plugin", "重写内置插件清单失败", e);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "内置插件初始化失败：" + t);
        }
    }

    // ---------------------------------------------------------------- 工具

    static boolean safeId(String id) {
        if (id == null || id.isEmpty() || id.length() > 64
                || id.regionMatches(true, 0, "builtin-", 0, 8)) return false;
        for (int i = 0; i < id.length(); i++) {
            char ch = id.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9') || ch == '-' || ch == '_';
            if (!ok) return false;
        }
        return true;
    }

    static String readText(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (bo.size() + n > 1024 * 1024) throw new java.io.IOException("Plugin text exceeds limit");
                bo.write(buf, 0, n);
            }
            return bo.toString("UTF-8");
        }
    }

    static void writeText(File f, String s) throws Exception {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes("UTF-8"));
        }
    }

    private static void unzip(InputStream in, File dir) throws Exception {
        try (ZipInputStream zi = new ZipInputStream(in)) {
            ZipEntry e;
            byte[] buf = new byte[8192];
            long total = 0;
            int entries = 0;
            while ((e = zi.getNextEntry()) != null) {
                if (++entries > 256) throw new java.io.IOException("Too many ZIP entries");
                String name = e.getName();
                if (name.contains("..") || name.startsWith("/") || name.contains("\\")
                        || name.contains(":")) throw new java.io.IOException("Unsafe ZIP path");
                File out = new File(dir, name);
                if (!out.getCanonicalPath().startsWith(dir.getCanonicalPath() + File.separator)) {
                    throw new java.io.IOException("ZIP entry escapes staging directory");
                }
                if (e.isDirectory()) {
                    out.mkdirs();
                    continue;
                }
                File parent = out.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    long size = 0;
                    while ((n = zi.read(buf)) > 0) {
                        size += n;
                        total += n;
                        if (size > 1024 * 1024 || total > 8 * 1024 * 1024) {
                            throw new java.io.IOException("ZIP resource limit exceeded");
                        }
                        os.write(buf, 0, n);
                    }
                }
            }
        }
    }

    private static void copyAsset(AssetManager am, String path, File dest) {
        try (InputStream in = am.open(path); OutputStream os = new FileOutputStream(dest)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        } catch (Throwable t) {
            Log.w(TAG, "复制内置资源失败 " + path);
        }
    }

    public static boolean deleteDir(File f) {
        if (f == null || !f.exists()) return true;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteDir(k);
        }
        return f.delete();
    }
}
