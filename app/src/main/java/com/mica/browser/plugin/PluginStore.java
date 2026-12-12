package com.mica.browser.plugin;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import com.mica.browser.app.Logs;
import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import com.mica.browser.data.Prefs;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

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
        try { return listForSnapshot(c, Integer.MAX_VALUE); }
        catch (java.io.IOException impossible) { throw new IllegalStateException(impossible); }
    }

    /** Snapshot-only bounded enumeration; reject before parsing more than the permitted count. */
    static synchronized List<Plugin> listForSnapshot(Context c, int limit) throws java.io.IOException {
        recover(c);
        List<Plugin> out = new ArrayList<>();
        File[] dirs = root(c).listFiles();
        if (dirs == null) return out;
        int count = 0;
        for (File d : dirs) {
            if (!d.isDirectory()) continue;
            if (++count > limit) throw new java.io.IOException("Plugin snapshot exceeds " + limit + " directories");
            Plugin p = load(c, d);
            if (p != null) out.add(p);
        }
        Collections.sort(out, (a, b) -> {
            if (a.builtin() != b.builtin()) return a.builtin() ? -1 : 1;
            return a.manifest.name.compareToIgnoreCase(b.manifest.name);
        });
        return out;
    }

    /** Read-only summary; does not recover installs or read enabled preferences. */
    public static synchronized int countChecked(Context c) throws java.io.IOException {
        try {
            File files = c.getFilesDir();
            if (files == null)
                throw new java.io.IOException("Plugin files directory unavailable");
            java.nio.file.attribute.BasicFileAttributes parent = java.nio.file.Files.readAttributes(
                    files.toPath(), java.nio.file.attribute.BasicFileAttributes.class);
            if (!parent.isDirectory()) throw new java.io.IOException("Plugin files root is not a directory");
            File directory = new File(files, ROOT);
            if (java.nio.file.Files.notExists(directory.toPath())) return 0;
            if (!java.nio.file.Files.readAttributes(directory.toPath(),
                    java.nio.file.attribute.BasicFileAttributes.class).isDirectory())
                throw new java.io.IOException("Plugin root is not a directory");
            File[] entries = directory.listFiles();
            if (entries == null) throw new java.io.IOException("Cannot enumerate plugin root");
            int count = 0;
            for (File entry : entries) {
                if (!java.nio.file.Files.readAttributes(entry.toPath(),
                        java.nio.file.attribute.BasicFileAttributes.class).isDirectory()) continue;
                File manifest = new File(entry, "manifest.json");
                if (java.nio.file.Files.notExists(manifest.toPath())) continue;
                String json;
                try {
                    json = readManifest(manifest);
                } catch (java.io.IOException failure) {
                    throw failure;
                } catch (SecurityException denied) {
                    throw denied;
                } catch (Exception failure) {
                    throw new java.io.IOException("Cannot read plugin manifest", failure);
                }
                try {
                    PluginManifest.parse(json);
                    count++;
                } catch (org.json.JSONException invalid) {
                    // Only malformed JSON is a damaged package; actual read failures abort.
                    Log.w(TAG, "Skipping malformed plugin " + entry.getName(), invalid);
                } catch (Exception failure) {
                    throw new java.io.IOException("Cannot parse plugin manifest", failure);
                }
            }
            return count;
        } catch (SecurityException denied) {
            throw new java.io.IOException("Cannot access plugin directory", denied);
        }
    }

    public static synchronized Plugin load(Context c, File dir) {
        File mf = new File(dir, "manifest.json");
        if (!mf.exists()) return null;
        try {
            String json = readManifest(mf);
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
        try { Prefs.setBool(c, key(id), on); }
        finally { PluginEngine.clearCache(); }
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

        public static Result fail(String msg) {
            Result r = new Result();
            r.message = msg;
            return r;
        }
    }

    /** Stage a ZIP for consent. This does NOT install or enable it; call commit/cancel. */
    public static Result installZip(Context c, InputStream in) {
        return installZip(c, in, PluginImportBudget.deadline());
    }

    /** Reuse the caller's deadline when input has already been read/sniffed. */
    public static Result installZip(Context c, InputStream in, PluginImportBudget.Deadline deadline) {
        File stage = null;
        boolean retained = false;
        try {
            deadline.check();
            stage = newStage(c);
            File payload = PluginImportBudget.stageZip(in, stage, deadline);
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
            PluginManifest m;
            try (InputStream manifest = new FileInputStream(mf)) {
                m = PluginManifest.parse(PluginImportBudget.readManifest(manifest, deadline));
            }
            deadline.check();
            if (m.id.isEmpty()) m.id = "plugin-" + java.util.UUID.randomUUID();
            if (m.name.isEmpty()) m.name = m.id;
            if (m.js.isEmpty() && m.css.isEmpty()) return Result.fail(I18n.s(R.string.p34_module_empty_manifest));
            if (!safeId(m.id)) return Result.fail(I18n.s(R.string.p34_module_invalid_plugin_id));
            PluginResource.validate(payload, m.js, m.css, deadline);
            // Persist generated id/name as well as the exact metadata shown for consent.
            writeText(mf, m.toJson());
            deadline.check();
            Result r = staged(stage, payload, m);
            deadline.check();
            retained = true;
            return r;
        } catch (Throwable t) {
            return Result.fail(I18n.s(R.string.p34_module_install_failed, t));
        } finally {
            // Cleanup must not be held hostage by a provider stream's blocking close().
            if (!retained) deleteDir(stage);
            try { in.close(); } catch (Throwable e) { Logs.d("plugin", "关闭插件包输入流失败", e); }
        }
    }

    /** Stage a userscript; callers must explicitly commit after consent. */
    public static Result installUserscript(Context c, String fileName, String text) {
        return installUserscript(c, fileName, text, PluginImportBudget.deadline());
    }

    public static Result installUserscript(Context c, String fileName, String text,
            PluginImportBudget.Deadline deadline) {
        File stage = null;
        boolean retained = false;
        try {
            deadline.check();
            if (text == null) return Result.fail(I18n.s(R.string.p34_module_empty_script));
            PluginImportBudget.validateText(text);
            if (text.trim().isEmpty()) return Result.fail(I18n.s(R.string.p34_module_empty_script));
            if (!text.contains("==UserScript==")) return Result.fail(I18n.s(R.string.p34_module_invalid_userscript));
            PluginManifest m = PluginManifest.parseUserscript(text, fileName);
            deadline.check();
            if (!safeId(m.id)) return Result.fail(I18n.s(R.string.p34_module_script_id_failed));
            stage = newStage(c);
            File payload = new File(stage, "payload");
            if (!payload.mkdir()) throw new java.io.IOException("Cannot create payload directory");
            writeText(new File(payload, "manifest.json"), m.toJson());
            deadline.check();
            writeText(new File(payload, "main.js"), text);
            PluginResource.validate(payload, m.js, m.css, deadline);
            Result r = staged(stage, payload, m);
            deadline.check();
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
        try {
            cancelChecked(r);
        } catch (java.io.IOException failure) {
            Logs.w("plugin", "Failed to clean cancelled plugin stage", failure);
        }
    }

    /**
     * Consumes before cleanup, so a failed deletion cannot later authorize commit.
     * Failure is observable, but does not automatically retry or recover orphaned stages.
     * Must be called off the UI thread: deletion recursively walks the staged package.
     */
    public static synchronized void cancelChecked(Result r) throws java.io.IOException {
        if (r == null || r.consumed) return;
        r.consumed = true;
        try {
            if (!deleteDir(r.stage)) throw new java.io.IOException("Cannot delete plugin stage");
        } catch (SecurityException denied) {
            throw new java.io.IOException("Cannot access plugin stage for cleanup", denied);
        }
    }

    /** Publishes complete directories under the same lock as list/load/delete. */
    public static synchronized Result commit(Context c, Result r) {
        if (r == null || !r.ok || r.consumed || r.stage == null || r.preview == null) {
            return Result.fail("Plugin stage is no longer available");
        }
        try {
            PluginManifest m = PluginManifest.parse(readManifest(new File(r.payload, "manifest.json")));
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

    /** Compatibility entry point; the snapshot pipeline uses the failure-propagating variant. */
    public static synchronized void seedBuiltins(Context c) {
        try { seedBuiltinsChecked(c); }
        catch (java.io.IOException failure) {
            Logs.w("plugin", "Builtin plugin initialization failed", failure);
        }
    }

    /** Failure leaves pipeline seeding incomplete so the next request can retry. */
    public static synchronized void seedBuiltinsChecked(Context c) throws java.io.IOException {
        File staging = new File(c.getFilesDir(), "plugins-builtin-staging");
        try {
            BuiltinSeedTransaction.prepare(staging);
            AssetManager am = c.getAssets();
            String[] ids = am.list(ROOT);
            if (ids == null) throw new java.io.IOException("Cannot enumerate builtin assets");
            for (String id : ids) {
                // IDs come exclusively from the APK asset allowlist, never caller input.
                if (!safeId(id)) throw new java.io.IOException("Invalid builtin asset id");
                String assetRoot = ROOT + "/" + id;
                String[] files = am.list(assetRoot);
                if (files == null || files.length == 0)
                    throw new java.io.IOException("Empty builtin asset package");
                BuiltinSeedTransaction.seed(staging, new File(root(c), "builtin-" + id), payload -> {
                    for (String name : files) {
                        if (name.isEmpty() || name.contains("/") || name.contains("\\")
                                || name.equals(".") || name.equals(".."))
                            throw new java.io.IOException("Invalid builtin asset filename");
                        String[] children = am.list(assetRoot + "/" + name);
                        if (children == null || children.length != 0)
                            throw new java.io.IOException("Nested builtin assets are not supported");
                        copyAsset(am, assetRoot + "/" + name, new File(payload, name));
                    }
                    File manifest = new File(payload, "manifest.json");
                    PluginManifest m = PluginManifest.parse(readManifest(manifest));
                    m.id = "builtin-" + id;
                    writeText(manifest, m.toJson());
                    PluginResource.validate(payload, m.js, m.css);
                });
            }
        } catch (java.io.IOException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new java.io.IOException("Cannot seed builtin plugins", failure);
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

    static String readManifest(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            return PluginImportBudget.readManifest(in);
        }
    }

    static String readText(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            return PluginImportBudget.readText(in);
        }
    }

    static void writeText(File f, String s) throws Exception {
        if ("manifest.json".equals(f.getName())) PluginImportBudget.validateManifest(s);
        else PluginImportBudget.validateText(s);
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes("UTF-8"));
        }
    }

    private static void copyAsset(AssetManager am, String path, File dest) throws java.io.IOException {
        try (InputStream in = am.open(path); OutputStream os = new FileOutputStream(dest)) {
            byte[] buf = new byte[8192];
            long total = 0;
            long limit = "manifest.json".equals(dest.getName()) ? 64L * 1024 : 1024L * 1024;
            int n;
            while ((n = in.read(buf)) != -1) {
                if (n == 0) continue;
                total += n;
                if (total > limit) throw new java.io.IOException("Builtin asset exceeds resource budget");
                os.write(buf, 0, n);
            }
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
