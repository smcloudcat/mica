package com.mica.browser.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 订阅解析：block 与 flow 两种 YAML 写法。 */
public class ClashParserTest {

    private static ClashParser.Result parse(String text, String subName) {
        return ClashParser.parse(text, subName, com.mica.browser.i18n.TestStrings.ZH);
    }

    @Test
    public void english_errors_preserve_parse_result() {
        ClashParser.Result empty = ClashParser.parse(null, "s",
                com.mica.browser.i18n.TestStrings.EN);
        assertEquals("Content is empty", empty.error);
        assertEquals(0, empty.entries.size());

        ClashParser.Result invalid = ClashParser.parse("proxies:\n  - name: missing address\n", "s",
                com.mica.browser.i18n.TestStrings.EN);
        assertEquals("No proxy nodes found", invalid.error);
        assertEquals(0, invalid.entries.size());

        ClashParser.Result json = ClashParser.parse("{}", "s",
                com.mica.browser.i18n.TestStrings.EN);
        assertEquals("JSON subscriptions are not supported yet. Use a Clash YAML subscription", json.error);
        assertEquals(0, json.entries.size());

        ClashParser.Result valid = ClashParser.parse(YAML, "subscription",
                com.mica.browser.i18n.TestStrings.EN);
        assertEquals("", valid.error);
        assertEquals(2, valid.entries.size());
        assertEquals("节点甲", valid.entries.get(0).name);
        assertEquals("subscription", valid.entries.get(0).subName);
    }

    private static final String YAML = ""
            + "port: 7890\n"
            + "proxies:\n"
            + "  - name: \"节点甲\"\n"
            + "    type: ss\n"
            + "    server: 1.2.3.4\n"
            + "    port: 443\n"
            + "    cipher: aes-256-gcm\n"
            + "    password: \"pw1\"\n"
            + "  - {name: \"节点乙\", type: trojan, server: b.example.com, port: 8443, password: pw2}\n"
            + "proxy-groups:\n"
            + "  - name: \"PROXY\"\n"
            + "    type: select\n";

    @Test
    public void 解析_block_与_flow_写法() {
        ClashParser.Result r = parse(YAML, "测试订阅");
        assertEquals("不应有错误: " + r.error, "", r.error);
        assertEquals(2, r.entries.size());

        ProxyEntry a = r.entries.get(0);
        assertEquals("节点甲", a.name);
        assertEquals("ss", a.type);
        assertEquals("1.2.3.4", a.server);
        assertEquals(443, a.port);
        assertEquals("aes-256-gcm", a.cipher);
        assertEquals("pw1", a.password);
        assertEquals("测试订阅", a.subName);

        ProxyEntry b = r.entries.get(1);
        assertEquals("节点乙", b.name);
        assertEquals("trojan", b.type);
        assertEquals("b.example.com", b.server);
        assertEquals(8443, b.port);
    }

    @Test
    public void 解析分组名() {
        ClashParser.Result r = parse(YAML, "s");
        assertTrue(r.groups.contains("PROXY"));
    }

    @Test
    public void 保留通用配置() {
        ClashParser.Result r = parse(YAML, "s");
        assertEquals("7890", r.general.get("port"));
    }

    @Test
    public void 缺少_server_或_port_的节点被丢弃() {
        String bad = ""
                + "proxies:\n"
                + "  - name: \"无地址\"\n"
                + "    type: ss\n"
                + "    port: 443\n"
                + "  - name: \"无端口\"\n"
                + "    type: ss\n"
                + "    server: 1.1.1.1\n";
        ClashParser.Result r = parse(bad, "s");
        assertEquals(0, r.entries.size());
        assertFalse(r.error.isEmpty());
        assertEquals("未解析到代理节点", r.error);
    }

    @Test
    public void 空内容给出错误而不是崩溃() {
        ClashParser.Result r = parse(null, "s");
        assertFalse(r.error.isEmpty());
        assertEquals("内容为空", r.error);
        assertEquals(0, r.entries.size());

        ClashParser.Result r2 = parse("   ", "s");
        assertFalse(r2.error.isEmpty());
        assertEquals("未解析到代理节点", r2.error);
    }

    @Test
    public void 非订阅文本不会解析出节点() {
        ClashParser.Result r = parse("<html>不是订阅</html>", "s");
        assertEquals(0, r.entries.size());
    }
}
