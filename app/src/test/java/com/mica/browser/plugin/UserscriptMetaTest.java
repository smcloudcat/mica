package com.mica.browser.plugin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 油猴脚本（.user.js）元数据解析。 */
public class UserscriptMetaTest {

    private static PluginManifest parseUserscript(String text, String fallbackName) {
        return PluginManifest.parseUserscript(text, fallbackName,
                com.mica.browser.i18n.TestStrings.ZH);
    }

    @Test
    public void english_defaults_preserve_explicit_name_and_metadata() {
        PluginManifest empty = PluginManifest.parseUserscript(null, null,
                com.mica.browser.i18n.TestStrings.EN);
        assertEquals("Userscript", empty.name);
        assertEquals("Userscript", empty.description);
        assertEquals("user", empty.author);
        assertTrue(empty.userscript);
        assertEquals("*://*/*", empty.matches.get(0));

        PluginManifest named = PluginManifest.parseUserscript("", "script.user.js",
                com.mica.browser.i18n.TestStrings.EN);
        assertEquals("script.user.js", named.name);
        assertEquals("Userscript", named.description);

        PluginManifest explicit = PluginManifest.parseUserscript(SAMPLE, "fallback",
                com.mica.browser.i18n.TestStrings.EN);
        assertEquals("测试脚本", explicit.name);
        assertEquals("只做测试", explicit.description);
        assertEquals("2.1.0", explicit.version);
        assertTrue(explicit.runsAtStart());
    }

    private static final String SAMPLE = ""
            + "// ==UserScript==\n"
            + "// @name         测试脚本\n"
            + "// @namespace    https://example.com\n"
            + "// @version      2.1.0\n"
            + "// @description  只做测试\n"
            + "// @author       mica\n"
            + "// @match        *://*/*\n"
            + "// @run-at       document-start\n"
            + "// ==/UserScript==\n"
            + "\n"
            + "(function(){ console.log('hi'); })();\n";

    @Test
    public void 解析基础元数据() {
        PluginManifest m = parseUserscript(SAMPLE, "fallback");
        assertEquals("测试脚本", m.name);
        assertEquals("2.1.0", m.version);
        assertEquals("只做测试", m.description);
        assertEquals("mica", m.author);
        assertTrue(m.userscript);
        assertEquals("main.js", m.js);
        assertTrue("run-at 应识别为 start", m.runsAtStart());
        assertEquals(1, m.matches.size());
        assertEquals("*://*/*", m.matches.get(0));
        assertTrue("id 应以 us- 开头", m.id.startsWith("us-"));
    }

    @Test
    public void 块注释写法同样可解析() {
        String text = ""
                + "/* ==UserScript==\n"
                + " * @name 块注释脚本\n"
                + " * @match https://a.example/*\n"
                + " ==/UserScript== */\n"
                + "console.log(1);\n";
        PluginManifest m = parseUserscript(text, "fallback");
        assertEquals("块注释脚本", m.name);
        assertEquals(1, m.matches.size());
        assertEquals("https://a.example/*", m.matches.get(0));
        assertEquals("没有 @run-at 时默认 end", false, m.runsAtStart());
    }

    @Test
    public void 缺省值() {
        PluginManifest m = parseUserscript("", "文件名");
        // 没有名字时用文件名兜底
        assertEquals("文件名", m.name);
        assertEquals("1.0", m.version);
        assertEquals("end", m.runAt);
        assertEquals("油猴脚本", m.description);
        assertEquals("user", m.author);
        assertEquals(1, m.matches.size());
        assertEquals("*://*/*", m.matches.get(0));
    }

    @Test
    public void 多处_match_全部保留() {
        String text = ""
                + "// ==UserScript==\n"
                + "// @name 多站点\n"
                + "// @match https://a.example/*\n"
                + "// @match https://b.example/*\n"
                + "// ==/UserScript==\n";
        PluginManifest m = parseUserscript(text, "x");
        assertEquals(2, m.matches.size());
        assertTrue(m.matches("https://a.example/p"));
        assertTrue(m.matches("https://b.example/p"));
        assertFalse(m.matches("https://c.example/p"));
    }

    @Test
    public void include_正则转通配后可匹配() {
        String text = ""
                + "// ==UserScript==\n"
                + "// @name 正则包含\n"
                + "// @include /^https:\\/\\/a\\.example\\/.*/\n"
                + "// ==/UserScript==\n";
        PluginManifest m = parseUserscript(text, "x");
        assertTrue(m.matches("https://a.example/x"));
        assertFalse(m.matches("https://b.example/x"));
    }

    @Test
    public void 空文本也不会崩() {
        PluginManifest m = parseUserscript(null, null);
        assertEquals("油猴脚本", m.name);
        assertTrue(m.userscript);
    }
}
