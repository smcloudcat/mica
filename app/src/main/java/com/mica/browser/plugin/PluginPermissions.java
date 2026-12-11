package com.mica.browser.plugin;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.IntFunction;

/**
 * 插件权限表。
 *
 * <p>Android WebView 没有 Chrome 扩展那种隔离世界（isolated world），插件脚本和页面
 * 脚本跑在同一个 JS 上下文里。所以这里的「权限」不是沙箱，而是三件事：</p>
 * <ol>
 *   <li><b>声明</b>：清单里写清楚要用哪些能力，安装时让用户看一眼；</li>
 *   <li><b>接口按需给</b>：注入时只把有权限的方法挂进插件的局部 {@code Mica} 对象，
 *       没声明的叫了会得到明确报错，而不是悄悄生效；</li>
 *   <li><b>数据隔离</b>：{@code store/load} 必须带插件专属 token，存进按插件 id
 *       分命名空间的键，插件之间读不到彼此的数据，页面脚本也拿不到 token。</li>
 * </ol>
 *
 * <p>兼容性：清单不写 {@code permissions} 时按「旧版默认」给 {@link #LOG} + {@link #TOAST}，
 * 不给 {@link #STORE} —— 存配置是唯一有数据后果的能力，必须显式声明。</p>
 */
public final class PluginPermissions {

    /** 读写本插件私有的配置存储（按插件 id 隔离）。 */
    public static final String STORE = "store";
    /** 在页面里弹原生提示。 */
    public static final String TOAST = "toast";
    /** 写入开发者日志面板。 */
    public static final String LOG = "log";

    /** 全部合法权限，顺序即 UI 展示顺序。 */
    public static final List<String> ALL = Arrays.asList(STORE, TOAST, LOG);

    /** 未声明时给的默认权限：都不会碰用户数据。 */
    public static final Set<String> DEFAULT = new LinkedHashSet<>(Arrays.asList(LOG, TOAST));

    private PluginPermissions() {}

    /**
     * 规范化清单里的权限数组：小写、去掉首尾空白、丢弃未知项、去重并保持声明顺序。
     *
     * @param raw 原始数组；{@code null} 表示清单里没写
     * @return 规范化后的集合；{@code null} 入参返回 {@code null}（由调用方决定用默认值）
     */
    public static Set<String> normalize(Collection<String> raw) {
        if (raw == null) return null;
        Set<String> out = new LinkedHashSet<>();
        for (String s : raw) {
            if (s == null) continue;
            String v = s.trim().toLowerCase(Locale.ROOT);
            if (ALL.contains(v)) out.add(v);
        }
        return out;
    }

    /**
     * 某个插件实际生效的权限。
     *
     * @param declared 清单里声明的（已规范化，可能为 null 表示没写）
     */
    public static Set<String> effective(Set<String> declared) {
        if (declared != null) return declared;
        // 油猴脚本天然只用 GM_* 那几个，其中 GM_setValue 走 localStorage，不碰原生存储，
        // 所以「没声明」对插件包和油猴脚本是同一套默认值
        return new LinkedHashSet<>(DEFAULT);
    }

    public static boolean granted(Set<String> perms, String perm) {
        return perms != null && perm != null && perms.contains(perm);
    }

    /** UI 上一行短说明。 */
    public static String label(String perm) {
        return label(perm, I18n::s);
    }

    public static String label(String perm, IntFunction<String> text) {
        switch (perm == null ? "" : perm) {
            case STORE:
                return text.apply(R.string.p34_module_permission_store);
            case TOAST:
                return text.apply(R.string.p34_module_permission_toast);
            case LOG:
                return text.apply(R.string.p34_module_permission_log);
            default:
                return perm == null ? "" : perm;
        }
    }

    /** UI 上长一点的解释。 */
    public static String detail(String perm) {
        return detail(perm, I18n::s);
    }

    public static String detail(String perm, IntFunction<String> text) {
        switch (perm == null ? "" : perm) {
            case STORE:
                return text.apply(R.string.p34_module_permission_store_detail);
            case TOAST:
                return text.apply(R.string.p34_module_permission_toast_detail);
            case LOG:
                return text.apply(R.string.p34_module_permission_log_detail);
            default:
                return "";
        }
    }

    /** 一组权限的中文摘要，例如「读写插件配置 · 弹原生提示」。 */
    public static String summary(Set<String> perms) {
        return summary(perms, I18n::s);
    }

    public static String summary(Set<String> perms, IntFunction<String> text) {
        if (perms == null || perms.isEmpty()) return text.apply(R.string.p34_module_no_extra_permissions);
        List<String> parts = new ArrayList<>();
        for (String p : ALL) {
            if (perms.contains(p)) parts.add(label(p, text));
        }
        // 兜底：normalize 已经过滤了未知项，理论上不会走到这里
        if (parts.isEmpty()) return text.apply(R.string.p34_module_no_extra_permissions);
        return join(parts);
    }

    /** 未声明权限的插件在列表里要明说，避免用户以为它「没有权限」。 */
    public static String declarationNote(boolean declared) {
        return declarationNote(declared, I18n::s);
    }

    public static String declarationNote(boolean declared, IntFunction<String> text) {
        return declared ? text.apply(R.string.p34_module_permissions_declared) : text.apply(R.string.p34_module_permissions_default);
    }

    static String join(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(" · ");
            sb.append(parts.get(i));
        }
        return sb.toString();
    }
}
