package com.mica.browser.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 阅读模式的纯逻辑：字数、时长、字号档位、配色循环、样式与转义。
 *
 * <p>正文提取本身跑在 WebView 里（要 DOM），单测覆盖不到；但「算错会让用户
 * 直接看出问题」的部分全在这里。
 */
public class ReadMathTest {

    private static String wordLabel(int cjk, int latin) {
        return ReadMath.wordLabel(cjk, latin, false, com.mica.browser.i18n.TestStrings.ZH);
    }

    // ---------------------------------------------------------------- 字数

    @Test
    public void 字数_纯中文() {
        int[] c = ReadMath.count("你好世界");
        assertEquals(4, c[0]);
        assertEquals(0, c[1]);
    }

    @Test
    public void 字数_纯英文按词计() {
        int[] c = ReadMath.count("hello brave new world");
        assertEquals(0, c[0]);
        assertEquals(4, c[1]);
    }

    @Test
    public void 字数_中英混排分开计() {
        int[] c = ReadMath.count("我用 Android 手机刷网页");
        assertEquals(7, c[0]); // 我用 手机刷网页
        assertEquals(1, c[1]); // Android
    }

    @Test
    public void 字数_剥离标签与脚本() {
        int[] c = ReadMath.count("<div><script>var a=1;</script><p>正文三段</p></div>");
        assertEquals(4, c[0]);
        assertEquals(0, c[1]);
    }

    @Test
    public void 字数_HTML实体不参与计数() {
        int[] c = ReadMath.count("<p>a&nbsp;b</p>");
        assertEquals(0, c[0]);
        assertEquals(2, c[1]);
    }

    @Test
    public void 字数_空输入() {
        int[] c = ReadMath.count(null);
        assertEquals(0, c[0]);
        assertEquals(0, c[1]);
        assertEquals(0, ReadMath.count("")[0]);
    }

    // ---------------------------------------------------------------- 时长

    @Test
    public void 时长_至少一分钟() {
        assertEquals(1, ReadMath.readingMinutes(0, 0));
        assertEquals(1, ReadMath.readingMinutes(1, 0));
        assertEquals(1, ReadMath.readingMinutes(0, 1));
    }

    @Test
    public void 时长_中文按四百字每分钟() {
        assertEquals(1, ReadMath.readingMinutes(400, 0));
        assertEquals(2, ReadMath.readingMinutes(800, 0));
        assertEquals(3, ReadMath.readingMinutes(801, 0)); // 向上取整
    }

    @Test
    public void 时长_英文按两百词每分钟() {
        assertEquals(1, ReadMath.readingMinutes(0, 200));
        assertEquals(2, ReadMath.readingMinutes(0, 400));
    }

    @Test
    public void 时长_中英叠加() {
        // 200 汉字(0.5) + 100 英文词(0.5) = 1 分钟
        assertEquals(1, ReadMath.readingMinutes(200, 100));
        assertEquals(2, ReadMath.readingMinutes(300, 150));
    }

    // ---------------------------------------------------------------- 文案

    @Test
    public void 字数标签_未过万() {
        assertEquals("9999字 · 约 25 分钟", wordLabel(9999, 0));
        assertEquals("3200字 · 约 8 分钟", wordLabel(3200, 0));
    }

    @Test
    public void 字数标签_过万用万为单位() {
        assertEquals("1 万字 · 约 25 分钟", wordLabel(10000, 0));
        assertEquals("1.2 万字 · 约 30 分钟", wordLabel(12000, 0));
    }

    @Test
    public void 字数标签_空内容不显示() {
        assertEquals("", wordLabel(0, 0));
    }

    @Test
    public void english_reading_label_keeps_word_count_and_duration() {
        assertEquals("3200 words · about 8 min",
                ReadMath.wordLabel(3200, 0, true, com.mica.browser.i18n.TestStrings.EN));
        assertEquals("12000 words · about 30 min",
                ReadMath.wordLabel(12000, 0, true, com.mica.browser.i18n.TestStrings.EN));
        assertEquals("", ReadMath.wordLabel(0, 0, true, com.mica.browser.i18n.TestStrings.EN));
    }

    // ---------------------------------------------------------------- 字号

    @Test
    public void 字号_越界夹回边界() {
        assertEquals(ReadMath.FONT_MIN, ReadMath.stepFont(ReadMath.FONT_MIN, -1));
        assertEquals(ReadMath.FONT_MAX, ReadMath.stepFont(ReadMath.FONT_MAX, 1));
    }

    @Test
    public void 字号_步进十个百分点() {
        assertEquals(90, ReadMath.stepFont(80, 1));
        assertEquals(100, ReadMath.stepFont(110, -1));
    }

    @Test
    public void 字号_非法值对到档位网格() {
        assertEquals(90, ReadMath.clampFont(85));
        assertEquals(80, ReadMath.clampFont(0));
        assertEquals(200, ReadMath.clampFont(9999));
        assertEquals(110, ReadMath.clampFont(110));
    }

    @Test
    public void 字号_百分比换算像素() {
        assertEquals(18, ReadMath.pxOf(100));
        assertEquals(20, ReadMath.pxOf(110));
        assertEquals(36, ReadMath.pxOf(200));
        assertEquals(14, ReadMath.pxOf(80));
    }

    // ---------------------------------------------------------------- 配色

    @Test
    public void 配色_三档循环() {
        assertEquals(ReadMath.THEME_SEPIA, ReadMath.cycleTheme(ReadMath.THEME_LIGHT));
        assertEquals(ReadMath.THEME_DARK, ReadMath.cycleTheme(ReadMath.THEME_SEPIA));
        assertEquals(ReadMath.THEME_LIGHT, ReadMath.cycleTheme(ReadMath.THEME_DARK));
    }

    @Test
    public void 配色_名称映射() {
        assertEquals("light", ReadMath.themeName(ReadMath.THEME_LIGHT));
        assertEquals("sepia", ReadMath.themeName(ReadMath.THEME_SEPIA));
        assertEquals("dark", ReadMath.themeName(ReadMath.THEME_DARK));
    }

    @Test
    public void 配色_反色补偿把深浅互换() {
        assertEquals(ReadMath.THEME_LIGHT, ReadMath.invertTheme(ReadMath.THEME_DARK));
        assertEquals(ReadMath.THEME_DARK, ReadMath.invertTheme(ReadMath.THEME_LIGHT));
        // 护眼是浅色底，反完变深底，所以也归到注入深色那一支
        assertEquals(ReadMath.THEME_DARK, ReadMath.invertTheme(ReadMath.THEME_SEPIA));
    }

    // ---------------------------------------------------------------- 样式

    @Test
    public void 样式_覆盖层必须全屏固定() {
        String css = ReadMath.css(ReadMath.THEME_LIGHT, 110);
        assertTrue(css.contains("#__mica_read{"));
        assertTrue(css.contains("position:fixed"));
        assertTrue(css.contains("inset:0"));
        // z-index 要足够高，压住站点的吸顶广告与浮层
        assertTrue(css.contains("z-index:2147483647"));
    }

    @Test
    public void 样式_字号与主题跟随参数() {
        String css = ReadMath.css(ReadMath.THEME_DARK, 200);
        assertTrue(css.contains("--mrfs:36px"));
        assertTrue(css.contains("--mrb:#14171c"));
        assertTrue(css.contains("mr-dark"));
    }

    @Test
    public void 样式_图片与代码块不被撑破() {
        String css = ReadMath.css(ReadMath.THEME_SEPIA, 100);
        assertTrue(css.contains("max-width:100%"));
        assertTrue(css.contains("overflow-x:auto"));
        assertTrue(css.contains("max-width:680px"));
        assertTrue(css.contains("--mrb:#f6efe1"));
    }

    // ---------------------------------------------------------------- 转义

    @Test
    public void 转义_引号与反斜杠() {
        String out = ReadMath.jsString("a\"b\\c");
        assertEquals("\"a\\\"b\\\\c\"", out);
    }

    @Test
    public void 转义_换行不破坏字面量() {
        String out = ReadMath.jsString("x\ny");
        assertEquals("\"x\\ny\"", out);
    }

    @Test
    public void 转义_尖括号转unicode防截断() {
        String out = ReadMath.jsString("</style>");
        assertTrue(out.contains("\\u003c"));
        assertTrue(!out.contains("<"));
    }

    @Test
    public void 转义_空值安全() {
        assertEquals("\"\"", ReadMath.jsString(null));
    }
}
