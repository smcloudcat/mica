package com.mica.browser.data;

import android.content.Context;
import android.content.SharedPreferences;

/** 全局设置。 */
public final class Prefs {

    private static final String NAME = "mica_prefs";
    private static SharedPreferences sp;

    public static void init(Context c) {
        if (sp == null) sp = c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    private static SharedPreferences p(Context c) {
        init(c);
        return sp;
    }

    public static int getInt(Context c, String k, int def) { return p(c).getInt(k, def); }
    public static void setInt(Context c, String k, int v) { p(c).edit().putInt(k, v).apply(); }
    public static boolean getBool(Context c, String k, boolean def) { return p(c).getBoolean(k, def); }
    public static void setBool(Context c, String k, boolean v) { p(c).edit().putBoolean(k, v).apply(); }
    public static long getLong(Context c, String k, long def) { return p(c).getLong(k, def); }
    public static void setLong(Context c, String k, long v) { p(c).edit().putLong(k, v).apply(); }
    public static String getStr(Context c, String k, String def) { return p(c).getString(k, def); }
    public static void setStr(Context c, String k, String v) { p(c).edit().putString(k, v).apply(); }

    /**
     * 字符串集合读写。
     *
     * <p>注意：SharedPreferences 返回的 Set 不保证可变，直接改会抛
     * UnsupportedOperationException，所以这里一律复制一份再写回。</p>
     */
    public static java.util.Set<String> getSet(Context c, String k) {
        java.util.Set<String> v;
        try {
            v = p(c).getStringSet(k, null);
        } catch (ClassCastException e) {
            // 键被老版本写成过 String，忽略旧值当作空集
            return new java.util.HashSet<>();
        }
        return v == null ? new java.util.HashSet<>() : new java.util.HashSet<>(v);
    }

    public static void setSet(Context c, String k, java.util.Set<String> v) {
        p(c).edit().putStringSet(k, new java.util.HashSet<>(v)).apply();
    }

    /** 删掉一个键（插件卸载时清理它留下的启停状态）。 */
    public static void remove(Context c, String k) {
        p(c).edit().remove(k).apply();
    }

    /** 界面语言：空串跟随系统，其余是 i18n 的语言标签（zh / en）。 */
    public static String lang(Context c) { return getStr(c, "lang", ""); }

    public static void setLang(Context c, String v) { setStr(c, "lang", v == null ? "" : v); }

    // 主题：0 跟随系统 1 浅色 2 深色
    public static int theme(Context c) { return getInt(c, "theme", 0); }
    public static void setTheme(Context c, int v) { setInt(c, "theme", v); }

    public static String searchEngine(Context c) { return getStr(c, "search", "bing"); }
    public static void setSearchEngine(Context c, String v) { setStr(c, "search", v); }

    public static String homepage(Context c) { return getStr(c, "home", "mica://home"); }
    public static void setHomepage(Context c, String v) { setStr(c, "home", v); }

    public static boolean adblock(Context c) { return getBool(c, "adblock", true); }
    public static void setAdblock(Context c, boolean v) { setBool(c, "adblock", v); }

    public static boolean javascript(Context c) { return getBool(c, "js", true); }
    public static void setJavascript(Context c, boolean v) { setBool(c, "js", v); }

    public static boolean desktopMode(Context c) { return getBool(c, "desktop", false); }
    public static void setDesktopMode(Context c, boolean v) { setBool(c, "desktop", v); }

    // 网页夜间：0 跟随系统 1 总是开启 2 定时 3 关闭
    public static final int NIGHT_SYSTEM = 0;
    public static final int NIGHT_ALWAYS = 1;
    public static final int NIGHT_SCHEDULE = 2;
    public static final int NIGHT_OFF = 3;

    public static int nightMode(Context c) {
        int v = getInt(c, "night_mode", -1);
        if (v < 0) {
            // 老版本只有 night_web 布尔：true 的迁移成「总是开启」，否则跟随系统
            v = getBool(c, "night_web", false) ? NIGHT_ALWAYS : NIGHT_SYSTEM;
            setInt(c, "night_mode", v);
        }
        return v;
    }

    public static void setNightMode(Context c, int v) {
        setInt(c, "night_mode", v);
        // 保留旧键，防止降级后设置丢失
        setBool(c, "night_web", v == NIGHT_ALWAYS);
    }

    /** 定时区间的起止小时（默认 22 点到次日 7 点）。 */
    public static int nightStartHour(Context c) { return getInt(c, "night_start", 22); }
    public static void setNightStartHour(Context c, int v) { setInt(c, "night_start", v); }
    public static int nightEndHour(Context c) { return getInt(c, "night_end", 7); }
    public static void setNightEndHour(Context c, int v) { setInt(c, "night_end", v); }

    /** 强制反色：不依赖 WebView 的算法暗化（浅色主题下算法暗化本来就不生效）。 */
    public static boolean nightForceInvert(Context c) { return getBool(c, "night_invert", true); }
    public static void setNightForceInvert(Context c, boolean v) { setBool(c, "night_invert", v); }

    /** 自动检查更新。 */
    public static boolean autoUpdate(Context c) { return getBool(c, "update_auto", true); }
    public static void setAutoUpdate(Context c, boolean v) { setBool(c, "update_auto", v); }

    /** 上次自动检查更新的时间戳（毫秒）。 */
    public static long updateLastCheck(Context c) { return getLong(c, "update_last", 0L); }
    public static void setUpdateLastCheck(Context c, long v) { setLong(c, "update_last", v); }

    /** 用户选择「跳过此版本」的 tag。 */
    public static String updateSkipTag(Context c) { return getStr(c, "update_skip", ""); }
    public static void setUpdateSkipTag(Context c, String v) { setStr(c, "update_skip", v == null ? "" : v); }

    public static boolean nightWeb(Context c) { return getBool(c, "night_web", false); }
    public static void setNightWeb(Context c, boolean v) { setBool(c, "night_web", v); }

    public static int fontScale(Context c) { return getInt(c, "font_scale", 100); }
    public static void setFontScale(Context c, int v) { setInt(c, "font_scale", v); }

    public static boolean imageBlock(Context c) { return getBool(c, "no_image", false); }
    public static void setImageBlock(Context c, boolean v) { setBool(c, "no_image", v); }

    public static String dnsId(Context c) { return getStr(c, "dns_id", "system"); }
    public static void setDnsId(Context c, String v) { setStr(c, "dns_id", v); }

    public static String dnsMode(Context c) { return getStr(c, "dns_mode", "udp"); }
    public static void setDnsMode(Context c, String v) { setStr(c, "dns_mode", v); }

    public static String dnsCustomIp(Context c) { return getStr(c, "dns_ip", ""); }
    public static void setDnsCustomIp(Context c, String v) { setStr(c, "dns_ip", v); }

    public static String dnsCustomDoh(Context c) { return getStr(c, "dns_doh", ""); }
    public static void setDnsCustomDoh(Context c, String v) { setStr(c, "dns_doh", v); }

    public static boolean gestureHide(Context c) { return getBool(c, "hide_bars", true); }
    public static void setGestureHide(Context c, boolean v) { setBool(c, "hide_bars", v); }
    /** 阅读模式正文字号百分比（80-200，100 对应 18px）。 */
    public static int readFont(Context c) { return getInt(c, "read_font", 110); }
    public static void setReadFont(Context c, int v) { setInt(c, "read_font", v); }

    public static boolean readVolumeKeys(Context c) { return getBool(c, "read_volume_keys", false); }
    public static void setReadVolumeKeys(Context c, boolean v) { setBool(c, "read_volume_keys", v); }

    /** 阅读模式配色：0 浅色 1 护眼 2 深色；-1 表示没设过，跟随应用深浅。 */
    public static int readTheme(Context c) { return getInt(c, "read_theme", -1); }
    public static void setReadTheme(Context c, int v) { setInt(c, "read_theme", v); }

    /** 自动测速选最快节点（内核 url-test 分组）。 */
    public static boolean autoBest(Context c) { return getBool(c, "proxy_auto_best", true); }
    public static void setAutoBest(Context c, boolean v) { setBool(c, "proxy_auto_best", v); }

    /** 断流自动切换节点。 */
    public static boolean failover(Context c) { return getBool(c, "proxy_failover", true); }
    public static void setFailover(Context c, boolean v) { setBool(c, "proxy_failover", v); }

    /** 开发者模式（菜单里出现「开发者」入口，页面开始记录网络请求）。 */
    public static boolean devMode(Context c) { return getBool(c, "dev_mode", false); }
    public static void setDevMode(Context c, boolean v) { setBool(c, "dev_mode", v); }

    /** 分流模式：rule（国内直连）/ global（全局代理）。 */
    public static String routeMode(Context c) { return getStr(c, "proxy_route", "rule"); }
    public static void setRouteMode(Context c, String v) { setStr(c, "proxy_route", v); }

    /** 详细日志：debug 构建恒开，release 下由开发者面板手动打开（排查用，会多写 logcat）。 */
    public static boolean verboseLog(Context c) { return getBool(c, "verbose_log", false); }
    public static void setVerboseLog(Context c, boolean v) { setBool(c, "verbose_log", v); }

    /** 允许加载混合内容（http 子资源）的主机白名单。 */
    public static java.util.Set<String> mixedAllowHosts(Context c) {
        return getSet(c, "mixed_allow");
    }

    public static boolean mixedAllowed(Context c, String host) {
        if (host == null || host.isEmpty()) return false;
        return mixedAllowHosts(c).contains(host.toLowerCase(java.util.Locale.ROOT));
    }

    public static void setMixedAllowed(Context c, String host, boolean allow) {
        if (host == null || host.isEmpty()) return;
        String h = host.toLowerCase(java.util.Locale.ROOT);
        java.util.Set<String> all = mixedAllowHosts(c);
        if (allow) all.add(h);
        else all.remove(h);
        setSet(c, "mixed_allow", all);
    }
}
