package com.mica.browser.plugin;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import java.io.File;
import java.io.IOException;

/** 一个已安装的插件（磁盘上是 filesDir/plugins/&lt;id&gt;/）。 */
public final class Plugin {

    public final File dir;
    public final PluginManifest manifest;
    public boolean enabled;

    public Plugin(File dir, PluginManifest manifest, boolean enabled) {
        this.dir = dir;
        this.manifest = manifest;
        this.enabled = enabled;
    }

    public String id() {
        return manifest.id;
    }

    public File jsFile() {
        return resourceFile(manifest.js);
    }

    public File cssFile() {
        return resourceFile(manifest.css);
    }

    private File resourceFile(String reference) {
        try {
            return PluginResource.resolve(dir, reference);
        } catch (IOException e) {
            return null;
        }
    }

    /** 内置插件（随 APK 发布，可停用但删除后下次启动会恢复）。 */
    public boolean builtin() {
        return dir.getName().startsWith("builtin-");
    }

    /**
     * 来源：内置 / 油猴脚本 / 导入包。
     *
     * <p>权限确认时要让用户看清「这是谁给的脚本」—— 内置的是随包发布的，
     * 从网上下载的包和脚本则是第三方代码。</p>
     */
    public String sourceLabel() {
        if (builtin()) return I18n.s(R.string.p34_module_builtin);
        if (manifest.userscript) return I18n.s(R.string.p34_module_userscript);
        return I18n.s(R.string.p34_module_imported_plugin);
    }

    /** 只翻译随应用发布的元数据；第三方插件保留作者原文，切语言时即时取资源。 */
    public String displayName() {
        if (builtin()) {
            switch (id()) {
                case "builtin-copy-unlock": return I18n.s(R.string.p34_module_copy_unlock_name);
                case "builtin-no-autoplay": return I18n.s(R.string.p34_module_no_autoplay_name);
                case "builtin-video-speed": return I18n.s(R.string.p34_module_video_speed_name);
            }
        }
        return manifest.name;
    }

    public String displayDescription() {
        if (builtin()) {
            switch (id()) {
                case "builtin-copy-unlock": return I18n.s(R.string.p34_module_copy_unlock_desc);
                case "builtin-no-autoplay": return I18n.s(R.string.p34_module_no_autoplay_desc);
                case "builtin-video-speed": return I18n.s(R.string.p34_module_video_speed_desc);
            }
        }
        return manifest.description;
    }

    public String displayAuthor() {
        if (builtin() && ("builtin-copy-unlock".equals(id()) || "builtin-no-autoplay".equals(id())
                || "builtin-video-speed".equals(id()))) return I18n.s(R.string.p34_module_builtin_author);
        return manifest.author;
    }

    /** 列表里用的权限摘要。 */
    public String permissionSummary() {
        return PluginPermissions.summary(manifest.effectivePermissions());
    }

    public String subtitle() {
        StringBuilder sb = new StringBuilder("v").append(manifest.version);
        String author = displayAuthor();
        if (author != null && !author.isEmpty()) {
            sb.append(" · ").append(author);
        }
        if (builtin()) sb.append(" · ").append(I18n.s(R.string.p34_module_builtin));
        return sb.toString();
    }
}
