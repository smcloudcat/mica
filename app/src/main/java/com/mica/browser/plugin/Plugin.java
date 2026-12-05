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

    public String subtitle() {
        StringBuilder sb = new StringBuilder("v").append(manifest.version);
        if (manifest.author != null && !manifest.author.isEmpty()) {
            sb.append(" · ").append(manifest.author);
        }
        if (builtin()) sb.append(" · 内置");
        return sb.toString();
    }
}
