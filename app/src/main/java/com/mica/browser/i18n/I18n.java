package com.mica.browser.i18n;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.LocaleList;

import com.mica.browser.app.App;
import com.mica.browser.app.Logs;
import com.mica.browser.data.Prefs;

import java.util.Locale;

/**
 * 文案出口（i18n）。
 *
 * <p>这个 App 的界面是全 Canvas 自绘的，没有 XML 布局可以挂 {@code @string/xxx}，
 * 所有文字都在代码里现拼。所以要有一个统一的取词口：{@link #s(int)} /
 * {@link #s(int, Object...)}，配 {@code res/values/strings.xml} 与
 * {@code res/values-en/strings.xml}。</p>
 *
 * <p>为什么是静态的：自绘视图在 {@code onDraw} 里取文案，很多地方手里没有
 * Context（静态表、工具方法、lambda 深处的常量）；把 Context 一路传下去会把
 * 签名污染一整片。这里持有一份「已按当前语言包装过」的 {@link Resources}，
 * 换语言时整体换掉，调用点不需要改。</p>
 *
 * <p>语言不走 {@code AppCompatDelegate}（项目没用 AppCompat），自己维护一个偏好：
 * 空串表示跟随系统，交给 Android 按 locale 挑 {@code values-*}；选了中文/英文则
 * 用 {@link Context#createConfigurationContext} 造一份覆盖 locale 的资源。</p>
 */
public final class I18n {

    /** 跟随系统：不覆盖 Configuration。 */
    public static final String FOLLOW = "";
    public static final String ZH = "zh";
    public static final String EN = "en";

    private static volatile Resources res;
    private static volatile String lang = FOLLOW;

    private I18n() {}

    /** 进程启动与 Activity 重建时都要调（Application 不会因为 recreate 重跑）。 */
    public static void init(Context base) {
        Context app = base == null ? App.get() : base.getApplicationContext();
        if (app == null) return;
        String tag = Prefs.lang(app);
        lang = tag == null ? FOLLOW : tag;
        res = resourcesFor(app, lang);
    }

    /** 当前语言标签（{@link #FOLLOW} / {@link #ZH} / {@link #EN}）。 */
    public static String lang() {
        return lang;
    }

    public static boolean english() {
        Resources r = res;
        if (r == null) r = fallback();
        return r != null && isEnglish(r.getConfiguration().getLocales().get(0));
    }

    public static String localeTag() {
        Resources r = res;
        if (r == null) r = fallback();
        return r == null ? Locale.getDefault().toLanguageTag()
                : r.getConfiguration().getLocales().get(0).toLanguageTag();
    }

    static boolean isEnglish(Locale locale) {
        return locale != null && "en".equals(locale.getLanguage());
    }

    /** 使用 Android 的语言相关复数规则，而不是拼接 record(s)。 */
    public static String quantity(int id, int count, Object... args) {
        Resources r = res;
        if (r == null) r = fallback();
        return r == null ? "" : r.getQuantityString(id, count, args);
    }

    /** 换语言并立刻重算资源；界面重建由调用方负责（这里不碰 Activity）。 */
    public static void setLang(Context c, String tag) {
        if (c == null) return;
        String v = tag == null ? FOLLOW : tag.trim();
        Prefs.setLang(c, v);
        init(c.getApplicationContext());
    }

    public static String s(int id) {
        Resources r = res;
        if (r == null) r = fallback();
        if (r == null) return "";
        try {
            return r.getString(id);
        } catch (Resources.NotFoundException e) {
            // 资源缺了不该让界面崩：留个显眼但不致命的痕迹
            Logs.w("i18n", "缺少字符串资源 #" + id);
            return "";
        }
    }

    public static String s(int id, Object... args) {
        Resources r = res;
        if (r == null) r = fallback();
        if (r == null) return "";
        try {
            return r.getString(id, args);
        } catch (Resources.NotFoundException e) {
            Logs.w("i18n", "缺少字符串资源 #" + id);
            return "";
        }
    }

    /**
     * 语言名要不要翻？
     *
     * <p>语言列表里习惯用「自己的语言」自称（简体中文 / English），
     * 这样切错了也还能找回来，所以这几个名字单独放，不随当前语言变。</p>
     */
    public static String languageName(String tag) {
        if (EN.equals(tag)) return "English";
        if (ZH.equals(tag)) return "简体中文";
        return s(com.mica.browser.R.string.common_follow_system);
    }

    /** 按偏好造一份资源；空串 = 跟随系统，直接用 Application 自己的。 */
    static Resources resourcesFor(Context app, String tag) {
        if (tag == null || tag.isEmpty()) return app.getResources();
        Locale l = localeOf(tag);
        if (l == null) return app.getResources();
        Configuration cfg = new Configuration(app.getResources().getConfiguration());
        cfg.setLocale(l);
        cfg.setLocales(new LocaleList(l));
        return app.createConfigurationContext(cfg).getResources();
    }

    /** 纯函数，方便单测：语言标签 → Locale。未知标签返回 null 表示「不覆盖」。 */
    static Locale localeOf(String tag) {
        if (ZH.equals(tag)) return Locale.SIMPLIFIED_CHINESE;
        if (EN.equals(tag)) return Locale.ENGLISH;
        return null;
    }

    /** 还没 init（极早期 / 单测）时的兜底：用系统资源总比空白强。 */
    private static Resources fallback() {
        Context c = App.get();
        return c == null ? null : c.getResources();
    }
}
