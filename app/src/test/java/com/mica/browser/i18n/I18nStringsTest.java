package com.mica.browser.i18n;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 字符串资源的体检：中英两份必须对得上。
 *
 * <p>这几条错在真机上看不出来，只有「切成英文才发现某处还是中文」：
 * 漏翻一条、占位符顺序写反（{@code %1$s} / {@code %2$d} 错位会把名字和数字对调）、
 * 代码里引用了不存在的键（编译期就红，这条其实防的是反向：没人引用的死键越堆越多）。</p>
 */
public class I18nStringsTest {

    private static final File ZH = new File("src/main/res/values/strings.xml");
    private static final File EN = new File("src/main/res/values-en/strings.xml");
    private static final File SRC = new File("src/main/java/com/mica/browser");
    private static final File MANIFEST = new File("src/main/AndroidManifest.xml");

    /** 只由 Manifest / 主题引用，Java 里搜不到。 */
    private static final Set<String> XML_ONLY = new LinkedHashSet<>();

    static {
        XML_ONLY.add("app_name");
    }

    /** 占位符按出现顺序收集：%1$s、%2$d、%s、%d 都算。 */
    private static final Pattern PLACEHOLDER = Pattern.compile("%(\\d+\\$)?[sd]");

    @Test
    public void 中英文键名必须一一对应() throws Exception {
        Map<String, String> zh = read(ZH);
        Map<String, String> en = read(EN);
        assertFalse("找不到中文资源：" + ZH.getAbsolutePath(), zh.isEmpty());

        Set<String> onlyZh = new TreeSet<>(zh.keySet());
        onlyZh.removeAll(en.keySet());
        Set<String> onlyEn = new TreeSet<>(en.keySet());
        onlyEn.removeAll(zh.keySet());

        assertTrue("这些键只有中文没有译文（values-en 里补上）：" + onlyZh, onlyZh.isEmpty());
        assertTrue("这些键只有英文没有中文（values 里补上）：" + onlyEn, onlyEn.isEmpty());
    }

    @Test
    public void 占位符数量与顺序必须一致() throws Exception {
        Map<String, String> zh = read(ZH);
        Map<String, String> en = read(EN);
        List<String> bad = new ArrayList<>();
        for (Map.Entry<String, String> e : zh.entrySet()) {
            String other = en.get(e.getKey());
            if (other == null) continue;
            // 两种语言的占位符位置必然不同，能对比的只有「用了哪些、按什么顺序」
            List<String> a = placeholders(e.getValue());
            List<String> b = placeholders(other);
            if (!a.equals(b)) {
                bad.add(e.getKey() + "  中文=" + a + "  英文=" + b);
            }
        }
        assertTrue("占位符对不上（数字/文字会被塞错位置，或 String.format 直接抛异常）：\n"
                + join(bad), bad.isEmpty());
    }

    @Test
    public void 英文资源里不能残留中文() throws Exception {
        List<String> bad = new ArrayList<>();
        for (Map.Entry<String, String> e : read(EN).entrySet()) {
            if (hasCjk(e.getValue())) bad.add(e.getKey() + " = " + e.getValue());
        }
        assertTrue("这些英文条目里还有中文（漏译）：\n" + join(bad), bad.isEmpty());
    }

    @Test
    public void 不允许有没人引用的死键() throws Exception {
        Set<String> used = new LinkedHashSet<>();
        List<File> files = new ArrayList<>();
        collect(SRC, files);
        Pattern ref = Pattern.compile("R\\.string\\.(\\w+)");
        for (File f : files) {
            Matcher m = ref.matcher(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            while (m.find()) used.add(m.group(1));
        }
        if (MANIFEST.isFile()) {
            Matcher m = ref.matcher(new String(Files.readAllBytes(MANIFEST.toPath()),
                    StandardCharsets.UTF_8));
            while (m.find()) used.add(m.group(1));
        }

        List<String> dead = new ArrayList<>();
        for (String key : read(ZH).keySet()) {
            if (XML_ONLY.contains(key)) continue;
            if (!used.contains(key)) dead.add(key);
        }
        assertTrue("这些键没有任何代码引用（要么用起来，要么删掉，别囤）：\n" + join(dead),
                dead.isEmpty());
    }

    @Test
    public void 同一份资源里不允许重复键() throws Exception {
        assertEquals("重复键会被后一个覆盖，前一个静默失效", keys(ZH), new ArrayList<>(read(ZH).keySet()));
        assertEquals(keys(EN), new ArrayList<>(read(EN).keySet()));
    }

    @Test
    public void 证书多行文案必须使用安卓换行转义() throws Exception {
        String[] names = { "cert_read_fail", "cert_conn_block", "cert_plain",
                "cert_mixed_blocked", "cert_mixed_clean" };
        for (File file : new File[] { ZH, EN }) {
            Map<String, String> values = read(file);
            for (String name : names) {
                String value = values.get(name);
                assertTrue(file + ": " + name + " 缺少显式换行", value != null
                        && value.contains("\\n"));
                assertFalse(file + ": " + name + " 原始换行会被 Android 折叠",
                        value.contains("\n"));
            }
        }
    }

    @Test
    public void 历史计数必须提供中英复数且占位符一致() throws Exception {
        for (File file : new File[] { ZH, EN }) {
            NodeList all = parse(file).getElementsByTagName("plurals");
            boolean found = false;
            for (int i = 0; i < all.getLength(); i++) {
                Node plural = all.item(i);
                if (!"settings_history_count".equals(
                        plural.getAttributes().getNamedItem("name").getNodeValue())) continue;
                found = true;
                Set<String> quantities = new LinkedHashSet<>();
                NodeList items = plural.getChildNodes();
                for (int j = 0; j < items.getLength(); j++) {
                    Node item = items.item(j);
                    if (!"item".equals(item.getNodeName())) continue;
                    quantities.add(item.getAttributes().getNamedItem("quantity").getNodeValue());
                    assertEquals(java.util.Collections.singletonList("%1$d"),
                            placeholders(item.getTextContent()));
                }
                assertTrue(quantities.contains("other"));
                if (file.equals(EN)) assertTrue(quantities.contains("one"));
            }
            assertTrue("缺少历史计数复数资源：" + file, found);
        }
    }

    // ---------------------------------------------------------------- 读取

    private static List<String> keys(File f) throws Exception {
        Document d = parse(f);
        NodeList list = d.getElementsByTagName("string");
        List<String> out = new ArrayList<>();
        for (int i = 0; i < list.getLength(); i++) {
            Node n = list.item(i);
            out.add(n.getAttributes().getNamedItem("name").getNodeValue());
        }
        return out;
    }

    private static Map<String, String> read(File f) throws Exception {
        Document d = parse(f);
        NodeList list = d.getElementsByTagName("string");
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < list.getLength(); i++) {
            Node n = list.item(i);
            // 用 list 顺序去重，重复键会被 overridden（另有专门用例查）
            out.put(n.getAttributes().getNamedItem("name").getNodeValue(), n.getTextContent().trim());
        }
        return out;
    }

    private static Document parse(File f) throws Exception {
        assertTrue("找不到资源文件：" + f.getAbsolutePath(), f.isFile());
        Document d = javax.xml.parsers.DocumentBuilderFactory.newInstance()
                .newDocumentBuilder().parse(f);
        d.getDocumentElement().normalize();
        return d;
    }

    private static List<String> placeholders(String s) {
        List<String> out = new ArrayList<>();
        Matcher m = PLACEHOLDER.matcher(s);
        while (m.find()) out.add(m.group(0));
        return out;
    }

    private static boolean hasCjk(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }

    private static void collect(File dir, List<File> out) throws IOException {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isDirectory()) collect(f, out);
            else if (f.getName().endsWith(".java")) out.add(f);
        }
    }

    private static String join(List<String> lines) {
        if (lines.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("\n");
        for (int i = 0; i < lines.size() && i < 30; i++) sb.append("  · ").append(lines.get(i)).append('\n');
        if (lines.size() > 30) sb.append("  … 共 ").append(lines.size()).append(" 条\n");
        return sb.toString();
    }
}
