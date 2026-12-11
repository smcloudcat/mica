package com.mica.browser.web;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import java.util.Locale;
import java.util.function.IntFunction;

/**
 * 阅读模式的纯逻辑部分：字数统计、阅读时长、字号与主题档位。
 *
 * <p>正文提取必须跑在 WebView 里（要 DOM），没法在 JVM 单测。所以把「能脱离 DOM
 * 想清楚的事」全切到这里：这些一旦算错，用户看到的就是「这篇文章 1 分钟读完」
 * 或者「字号调到最大还是很小」，而这类错误靠翻代码很难发现。
 */
public final class ReadMath {

    private ReadMath() {}

    // ---------------------------------------------------------------- 字号

    /** 正文字号百分比档位：100 对应正文 18px。 */
    public static final int FONT_MIN = 80;
    public static final int FONT_MAX = 200;
    public static final int FONT_STEP = 10;
    public static final int FONT_DEFAULT = 110;

    /** 基准字号（percent = 100 时的 px 值）。 */
    public static final int BASE_PX = 18;

    /**
     * 字号前进/后退一档，越界时夹回边界。
     *
     * @param cur 当前百分比
     * @param dir +1 增大，-1 减小
     */
    public static int stepFont(int cur, int dir) {
        int v = clampFont(cur) + (dir >= 0 ? FONT_STEP : -FONT_STEP);
        return clampFont(v);
    }

    /** 把任意值夹到合法档位（并对齐到档位网格，避免 105 这种半档）。 */
    public static int clampFont(int v) {
        int x = Math.max(FONT_MIN, Math.min(FONT_MAX, v));
        int snapped = Math.round((x - FONT_MIN) / (float) FONT_STEP) * FONT_STEP + FONT_MIN;
        return Math.max(FONT_MIN, Math.min(FONT_MAX, snapped));
    }

    /** 百分比换算成实际 px。 */
    public static int pxOf(int percent) {
        return Math.round(BASE_PX * clampFont(percent) / 100f);
    }

    // ---------------------------------------------------------------- 主题

    public static final int THEME_LIGHT = 0;
    public static final int THEME_SEPIA = 1;
    public static final int THEME_DARK = 2;

    public static String themeName(int theme) {
        switch (theme) {
            case THEME_SEPIA:
                return "sepia";
            case THEME_DARK:
                return "dark";
            case THEME_LIGHT:
            default:
                return "light";
        }
    }

    /** 覆盖层的底色。内联写在根节点上（CSS 被站点的 CSP 拦掉时也要能看），刷新样式时同步换。 */
    public static String bgColor(int theme) {
        switch (theme) {
            case THEME_SEPIA:
                return "#f6efe1";
            case THEME_DARK:
                return "#14171c";
            case THEME_LIGHT:
            default:
                return "#fbfbfd";
        }
    }

    /** 三档循环切换。 */
    public static int cycleTheme(int cur) {
        return (cur + 1) % 3;
    }

    /**
     * 反色配对：亮底反成暗底、暗底反成亮底。
     *
     * <p>护眼（浅黄底）反色后本来就是暗底，所以归到「注入深色」那一支。
     */
    public static int invertTheme(int theme) {
        return theme == THEME_DARK ? THEME_LIGHT : THEME_DARK;
    }

    // ---------------------------------------------------------------- 字数与时长

    /**
     * 统计「有效字数」：汉字按字算，西文按词算。
     *
     * <p>把两种语言混在一个总数里是为了算时长，不是为了给用户看字数——
     * 中文 400 字/分钟、英文 200 词/分钟，直接相加会高估英文页的时长，
     * 所以这里分别返回，由 {@link #readingMinutes(int, int)} 加权。
     */
    public static int[] count(String html) {
        if (html == null || html.isEmpty()) return new int[]{0, 0};
        // 先去标签和脚本才能统计正文；这里只做粗剥（真正的净化在前端做过了）
        String text = html.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ")
                .replaceAll("(?s)<[^>]+>", " ")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"");
        int cjk = 0;
        int latin = 0;
        boolean inWord = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (isCjk(ch)) {
                cjk++;
                inWord = false;
            } else if (Character.isLetterOrDigit(ch)) {
                if (!inWord) {
                    latin++;
                    inWord = true;
                }
            } else {
                inWord = false;
            }
        }
        return new int[]{cjk, latin};
    }

    /** 汉字（含中日韩标点之外的汉字区）。 */
    public static boolean isCjk(char ch) {
        return (ch >= 0x4E00 && ch <= 0x9FFF)     // 基本汉字
                || (ch >= 0x3400 && ch <= 0x4DBF)  // 扩展 A
                || (ch >= 0xF900 && ch <= 0xFAFF)  // 兼容汉字
                || (ch >= 0x3040 && ch <= 0x30FF)  // 日文假名
                || (ch >= 0xAC00 && ch <= 0xD7AF); // 谚文
    }

    /** 阅读时长（分钟，向上取整，至少 1）。中文 400 字/分，西文 200 词/分。 */
    public static int readingMinutes(int cjk, int latin) {
        double m = cjk / 400.0 + latin / 200.0;
        int r = (int) Math.ceil(m);
        return Math.max(1, r);
    }

    public static int readingMinutes(String html) {
        int[] c = count(html);
        return readingMinutes(c[0], c[1]);
    }

    /** 总字数（给工具条显示）：汉字 + 西文词。 */
    public static int totalWords(int cjk, int latin) {
        return cjk + latin;
    }

    /** 「1.2 万字 · 约 6 分钟」，超过一万走「万」为单位（整万不带小数点）。 */
    public static String wordLabel(int cjk, int latin) {
        return wordLabel(cjk, latin, I18n.english(), I18n::s);
    }

    public static String wordLabel(int cjk, int latin, boolean english, IntFunction<String> text) {
        int total = totalWords(cjk, latin);
        if (total <= 0) return "";
        if (english) return String.format(Locale.ROOT, text.apply(R.string.p34_module_reading_label),
                String.valueOf(total), readingMinutes(cjk, latin));
        String w;
        if (total >= 10000) {
            double wan = Math.round(total / 1000.0) / 10.0; // 保留一位小数
            if (wan == Math.floor(wan)) {
                w = String.format(Locale.ROOT, text.apply(R.string.p34_module_ten_thousand), String.valueOf((long) wan));
            } else {
                w = String.format(Locale.ROOT, text.apply(R.string.p34_module_ten_thousand), String.format(Locale.CHINA, "%.1f", wan));
            }
        } else {
            w = String.valueOf(total);
        }
        return String.format(Locale.ROOT, text.apply(R.string.p34_module_reading_label), w, readingMinutes(cjk, latin));
    }

    // ---------------------------------------------------------------- 生成 JS 字面量

    /** 把任意字符串变成安全的 JS 字符串字面量（引号、反斜杠、换行都要转）。 */
    public static String jsString(String s) {
        if (s == null) return "\"\"";
        StringBuilder sb = new StringBuilder(s.length() + 8).append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                case '<':
                    // 避免出现 "</script>" 之类的序列，被某些注入路径截断
                    sb.append("\\u003c");
                    break;
                default:
                    sb.append(ch);
            }
        }
        return sb.append('"').toString();
    }

    // ---------------------------------------------------------------- 样式

    /**
     * 阅读版样式表。主题色用 CSS 变量挂在根节点上，切主题只改一个属性。
     *
     * <p>注意 {@code #__mica_read} 必须是 fixed 全屏覆盖层：只有这样才能在退出时
     * 直接删掉，原页面的 DOM 与滚动位置一点没动。
     */
    public static String css(int theme, int percent) {
        String name = themeName(theme);
        int px = pxOf(percent);
        String vars;
        switch (theme) {
            case THEME_SEPIA:
                vars = "--mrb:#f6efe1;--mrf:#33302a;--mrs:#8a7d68;--mrl:#e0d4bd;--mra:#8a6d3b;--mrc:#efe6d4";
                break;
            case THEME_DARK:
                vars = "--mrb:#14171c;--mrf:#d5dbe4;--mrs:#8b95a3;--mrl:#262c35;--mra:#74a9ff;--mrc:#1d232b";
                break;
            case THEME_LIGHT:
            default:
                vars = "--mrb:#fbfbfd;--mrf:#1c1f24;--mrs:#6b7280;--mrl:#e6e8ec;--mra:#2563eb;--mrc:#f1f3f7";
                break;
        }
        return "#__mica_read{" + vars + ";--mrfs:" + px + "px;position:fixed;inset:0;"
                + "z-index:2147483647;overflow-y:auto;overflow-x:hidden;"
                + "-webkit-overflow-scrolling:touch;background:var(--mrb);color:var(--mrf);"
                + "font-family:-apple-system,\"Noto Sans CJK SC\",\"PingFang SC\",\"Microsoft YaHei\",sans-serif;"
                + "text-align:left;line-height:1.85;word-break:break-word;}"
                // 克隆出来的正文节点还带着原站的 class，站点的样式表仍然活着并会命中它们；
                // 连信息栏里的 span 都会被站点的 `body span{color:#333}` 这种规则上色。
                // 所以这里给所有后代一条 !important 的「清空」兜底，每个组件再用更高
                // 特异性的规则把自己要的颜色盖回来（继承永远打不过直接命中）。
                + "#__mica_read *{box-sizing:border-box;max-width:100%!important;"
                + "color:inherit!important;background-color:transparent!important;"
                + "border-color:var(--mrl)!important;box-shadow:none!important;"
                + "text-shadow:none!important;float:none!important;}"
                + "#__mica_read .mr-bar{position:sticky;top:0;left:0;right:0;z-index:3;"
                + "display:flex;align-items:center;gap:10px;padding:10px 16px;"
                + "background:var(--mrb)!important;border-bottom:1px solid var(--mrl);"
                + "font-size:12.5px;color:var(--mrs)!important;}"
                + "#__mica_read .mr-bar .mr-sp{flex:1 1 auto;min-width:0;overflow:hidden;"
                + "text-overflow:ellipsis;white-space:nowrap;}"
                + "#__mica_read .mr-doc{max-width:680px;margin:0 auto;padding:22px 20px 140px;"
                + "font-size:var(--mrfs)!important;line-height:1.85!important;}"
                + "#__mica_read .mr-doc h1{font-size:1.52em;line-height:1.4;margin:.2em 0 .6em;"
                + "font-weight:700;}"
                + "#__mica_read .mr-doc h2{font-size:1.28em;line-height:1.45;margin:1.6em 0 .5em;"
                + "font-weight:700;}"
                + "#__mica_read .mr-doc h3,#__mica_read .mr-doc h4,#__mica_read .mr-doc h5,"
                + "#__mica_read .mr-doc h6{font-size:1.1em;margin:1.3em 0 .4em;font-weight:700;}"
                + "#__mica_read .mr-doc p{margin:0 0 1.1em;}"
                + "#__mica_read .mr-doc img{display:block;height:auto!important;width:auto;"
                + "max-width:100%!important;margin:1.2em auto;border-radius:10px;}"
                // 不用 color-mix：老 WebView 不认识，会整条声明失效
                + "#__mica_read .mr-doc a{color:var(--mra)!important;text-decoration:underline;"
                + "text-underline-offset:3px;text-decoration-thickness:1px;}"
                + "#__mica_read .mr-doc blockquote{margin:1.2em 0;padding:.2em 0 .2em 1em;"
                + "border-left:3px solid var(--mra);color:var(--mrs)!important;}"
                + "#__mica_read .mr-doc pre{margin:1.2em 0;padding:14px 16px;border-radius:10px;"
                + "background:var(--mrc)!important;overflow-x:auto;font-size:.84em;line-height:1.6;}"
                + "#__mica_read .mr-doc code{font-family:ui-monospace,Menlo,Consolas,monospace;"
                + "font-size:.88em;padding:.1em .35em;border-radius:5px;"
                + "background:var(--mrc)!important;}"
                + "#__mica_read .mr-doc pre code{padding:0;background:transparent!important;}"
                + "#__mica_read .mr-doc ul,#__mica_read .mr-doc ol{margin:0 0 1.1em;"
                + "padding-left:1.5em;}"
                + "#__mica_read .mr-doc li{margin:.35em 0;}"
                + "#__mica_read .mr-doc table{width:100%;border-collapse:collapse;margin:1.2em 0;"
                + "font-size:.92em;}"
                + "#__mica_read .mr-doc th,#__mica_read .mr-doc td{"
                + "border:1px solid var(--mrl)!important;padding:8px 10px;}"
                + "#__mica_read .mr-doc figure{margin:1.2em 0;}"
                + "#__mica_read .mr-doc figcaption{font-size:.82em;color:var(--mrs)!important;"
                + "text-align:center;margin-top:.4em;}"
                + "#__mica_read .mr-doc hr{border:0;border-top:1px solid var(--mrl);margin:2em 0;}"
                + "#__mica_read.mr-" + name + "{/* 主题钩子，供外部脚本识别 */}";
    }
}
