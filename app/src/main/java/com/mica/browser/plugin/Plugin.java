package com.mica.browser.plugin;

import java.io.File;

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
        return manifest.js.isEmpty() ? null : new File(dir, manifest.js);
    }

    public File cssFile() {
        return manifest.css.isEmpty() ? null : new File(dir, manifest.css);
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
        if (builtin()) return "内置";
        if (manifest.userscript) return "油猴脚本";
        return "导入的插件包";
    }

    /** 列表里用的权限摘要。 */
    public String permissionSummary() {
        return PluginPermissions.summary(manifest.effectivePermissions());
    }

    public String subtitle() {
        StringBuilder sb = new StringBuilder("v").append(manifest.version);
        if (manifest.author != null && !manifest.author.isEmpty()) {
            sb.append(" · ").append(manifest.author);
        }
        if (builtin()) sb.append(" · 内置");
        return sb.toString();
    }
}
