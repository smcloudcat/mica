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
    public static String getStr(Context c, String k, String def) { return p(c).getString(k, def); }
    public static void setStr(Context c, String k, String v) { p(c).edit().putString(k, v).apply(); }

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
}
