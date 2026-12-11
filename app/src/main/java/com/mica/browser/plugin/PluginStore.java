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

    public static List<Plugin> list(Context c) {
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

    public static Plugin load(Context c, File dir) {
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

    public static Plugin find(Context c, String id) {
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

    public static void setEnabled(Context c, String id, boolean on) {
        Prefs.setBool(c, key(id), on);
    }

    // ---------------------------------------------------------------- 安装

    public static class Result {
        public boolean ok;
        public String message;
        public String id;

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

    /** 从 zip 安装（zip 根目录或单层子目录里放 manifest.json 都可以）。 */
    public static Result installZip(Context c, InputStream in) {
        File tmp = new File(c.getCacheDir(), "plugin_tmp_" + System.currentTimeMillis());
        try {
            if (!tmp.mkdirs()) return Result.fail(I18n.s(R.string.p34_module_temp_dir_failed));
            unzip(in, tmp);
            File mf = new File(tmp, "manifest.json");
            if (!mf.exists()) {
                // 允许 zip 里多包一层目录
                File[] kids = tmp.listFiles();
                if (kids != null) {
                    for (File k : kids) {
                        if (k.isDirectory() && new File(k, "manifest.json").exists()) {
                            mf = new File(k, "manifest.json");
                            tmp = k;
                            break;
                        }
                    }
                }
            }
            if (!mf.exists()) return Result.fail(I18n.s(R.string.p34_module_manifest_missing));
            PluginManifest m = PluginManifest.parse(readText(mf));
            if (m.id.isEmpty()) m.id = "plugin-" + System.currentTimeMillis();
            if (m.name.isEmpty()) m.name = m.id;
            if (m.js.isEmpty() && m.css.isEmpty()) return Result.fail(I18n.s(R.string.p34_module_empty_manifest));
            if (!safeId(m.id)) return Result.fail(I18n.s(R.string.p34_module_invalid_plugin_id));
            PluginResource.validate(tmp, m.js, m.css);

            File dest = new File(root(c), m.id);
            if (dest.exists()) deleteDir(dest);
            if (!tmp.renameTo(dest)) {
                copyDir(tmp, dest);
            }
            // 新装的插件默认开启
            setEnabled(c, m.id, true);
            PluginEngine.clearCache();
            return Result.ok(m.id, m.name);
        } catch (Throwable t) {
            return Result.fail(I18n.s(R.string.p34_module_install_failed, t));
        } finally {
            try {
                in.close();
            } catch (Throwable e) {
                Logs.d("plugin", "关闭插件包输入流失败", e);
            }
            deleteDir(tmp);
        }
    }


    /** 直接安装油猴脚本（.user.js）。 */
    public static Result installUserscript(Context c, String fileName, String text) {
        try {
            if (text == null || text.trim().isEmpty()) return Result.fail(I18n.s(R.string.p34_module_empty_script));
            if (!text.contains("==UserScript==")) return Result.fail(I18n.s(R.string.p34_module_invalid_userscript));
            PluginManifest m = PluginManifest.parseUserscript(text, fileName);
            if (!safeId(m.id)) return Result.fail(I18n.s(R.string.p34_module_script_id_failed));
            File dest = new File(root(c), m.id);
            if (dest.exists()) deleteDir(dest);
            if (!dest.mkdirs()) return Result.fail(I18n.s(R.string.p34_module_plugin_dir_failed));
            writeText(new File(dest, "manifest.json"), m.toJson());
            writeText(new File(dest, "main.js"), text);
            setEnabled(c, m.id, true);
            PluginEngine.clearCache();
            return Result.ok(m.id, I18n.s(R.string.p34_module_userscript_name, m.name));
        } catch (Throwable t) {
            return Result.fail(I18n.s(R.string.p34_module_script_install_failed, t));
        }
    }

    public static Result delete(Context c, Plugin p) {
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
    public static void seedBuiltins(Context c) {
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

    private static boolean safeId(String id) {
        if (id.isEmpty() || id.length() > 64) return false;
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
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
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
            while ((e = zi.getNextEntry()) != null) {
                String name = e.getName();
                if (name.contains("..") || name.startsWith("/")) continue;   // 防目录穿越
                File out = new File(dir, name);
                if (e.isDirectory()) {
                    out.mkdirs();
                    continue;
                }
                File parent = out.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    while ((n = zi.read(buf)) > 0) os.write(buf, 0, n);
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

    private static void copyDir(File from, File to) throws Exception {
        to.mkdirs();
        File[] kids = from.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            File target = new File(to, k.getName());
            if (k.isDirectory()) copyDir(k, target);
            else {
                try (InputStream in = new FileInputStream(k); OutputStream os = new FileOutputStream(target)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                }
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
