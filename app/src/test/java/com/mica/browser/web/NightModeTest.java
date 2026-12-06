package com.mica.browser.web;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 夜间模式的纯逻辑部分：定时区间判断与脚本转义。 */
public class NightModeTest {

    @Test
    public void 定时区间_普通段() {
        assertTrue(NightMode.inSchedule(9, 8, 18));
        assertTrue(NightMode.inSchedule(8, 8, 18));
        assertFalse(NightMode.inSchedule(18, 8, 18));
        assertFalse(NightMode.inSchedule(7, 8, 18));
    }

    @Test
    public void 定时区间_跨零点() {
        assertTrue(NightMode.inSchedule(23, 22, 7));
        assertTrue(NightMode.inSchedule(0, 22, 7));
        assertTrue(NightMode.inSchedule(6, 22, 7));
        assertFalse(NightMode.inSchedule(7, 22, 7));
        assertFalse(NightMode.inSchedule(12, 22, 7));
    }

    @Test
    public void 定时区间_起止相同视为全天() {
        assertTrue(NightMode.inSchedule(0, 0, 0));
        assertTrue(NightMode.inSchedule(13, 0, 0));
    }

    @Test
    public void 反色样式覆盖图片抵消() {
        String css = NightMode.INVERT_CSS;
        assertTrue(css.contains("invert(1)"));
        assertTrue(css.contains("img,video"));
        // 根节点与媒体元素都反一次，媒体自身就抵消回正常色
        int n = css.split("invert\\(1\\)", -1).length - 1;
        assertTrue("应有两处 invert", n >= 2);
    }

    @Test
    public void JS_字符串转义() {
        String js = NightMode.jsString("a\"b\\c\nd");
        assertTrue(js.startsWith("\""));
        assertTrue(js.endsWith("\""));
        assertTrue(js.contains("\\\""));
        assertTrue(js.contains("\\\\"));
        assertTrue(js.contains("\\n"));
        assertFalse(js.contains("\n"));
    }

    @Test
    public void 注入脚本包含深色站点跳过逻辑() {
        String js = NightMode.CSS_JS;
        assertTrue(js.contains("__mica_night_css"));
        assertTrue(js.contains("lum()<0.45"));
        assertTrue(js.contains("DOMContentLoaded"));
    }
}
