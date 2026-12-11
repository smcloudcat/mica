package com.mica.browser.i18n;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * i18n 消债表：把「代码里写死中文」的数量钉死，只准降不准升。
 *
 * <p>全量资源化有一千来处，一次改完不现实，但如果只做「这一批」而不设数量闸门，
 * 下次再加面板、改文案时又会顺手写回字面量，前面的工作白做。所以这里：
 * 已经资源化完的文件钉到精确值（多一处就红），整体总量设一个上限。
 * 每完成一批就把这里的数字往下调 —— 这张表本身就是进度。</p>
 *
 * <p>注意本表只统计 <b>Java 字符串字面量里的中文</b>：注释不算（写中文注释很好），
 * 日志文案算（它是给开发者看的，故意不翻，但随文件一起迁移时会被带走）。</p>
 */
public class I18nBurndownTest {

    private static final File ROOT = new File("src/main/java/com/mica/browser");

    /** 已经「一条不剩（或只剩不该翻的）」的文件，值必须精确命中。 */
    private static final Map<String, Integer> DONE = new LinkedHashMap<>();

    static {
        DONE.put("ui/ErrorView.java", 0);
        DONE.put("ui/ChromeController.java", 0);
        DONE.put("ui/Sheet.java", 0);
        DONE.put("ui/sheets/MenuSheet.java", 0);
        // 首页快捷方式的站点名是品牌（百度 / 知乎 / 哔哩哔哩…），翻成英文反而认不出
        DONE.put("ui/HomeView.java", 7);
        // MainActivity 只剩 Logs.* 里的诊断文案（给开发者看，不进资源）
        DONE.put("MainActivity.java", 3);
        DONE.put("ui/sheets/TabsOverlay.java", 0);
        DONE.put("ui/sheets/PromptSheet.java", 0);
        DONE.put("ui/sheets/CrashSheet.java", 0);
        // 设置面板：只剩「简体中文」这个语言自称与一条日志
        DONE.put("ui/sheets/SettingsSheet.java", 2);
        DONE.put("ui/sheets/AdBlockSheet.java", 0);
        DONE.put("ui/sheets/NightSheet.java", 0);
        DONE.put("ui/sheets/ReadSheet.java", 0);
        DONE.put("ui/sheets/DnsSheet.java", 0);
        // 列表还剩一条 Logs.d 诊断文案（关游标失败，给开发者看）
        DONE.put("ui/sheets/ListSheet.java", 1);
        // 站点信息只保留 URL 解析失败的诊断日志。
        DONE.put("ui/sheets/CertSheet.java", 1);
    }

    /**
     * 全项目上限。
     *
     * <p>P3-4 第一批（浏览器外壳：顶栏 / 底部导航 / 菜单 / 错误页 / 首页 / 提示条）
     * 第一批前 1098、第一批后 1003，第二批（设置面板 + 标签页/输入框/崩溃日志）后 913，
     * 第三批（广告拦截 / 网页夜间 / 阅读 / 历史书签下载 / DNS）后 792，
     * 站点信息面板迁移后 753；后续代理、开发者、更新、插件与底层用户提示已完成迁移。
     * 2026-12-07 静态盘点剩余主要为日志、品牌及协议常量，收紧预算至 180。
     * 该预算不表示存在 180 条待翻译 UI 文案。</p>
     */
    private static final int TOTAL_BUDGET = 180;

    @Test
    public void 已资源化的文件不许长出新的中文硬编码() throws IOException {
        List<File> files = new ArrayList<>();
        collect(ROOT, files);
        List<String> hits = new ArrayList<>();
        for (File f : files) {
            String rel = rel(f);
            Integer allowed = DONE.get(rel);
            if (allowed == null) continue;
            int n = count(f);
            if (n != allowed) {
                hits.add(rel + "  实际 " + n + " 处，基线 " + allowed
                        + (n > allowed ? "（新写了字面量？改用 I18n.s(R.string.xxx)）"
                        : "（变少了，把基线调低到 " + n + "）"));
            }
        }
        assertTrue("已资源化文件的中文硬编码与基线不符：\n" + join(hits), hits.isEmpty());
    }

    @Test
    public void 全项目中文字面量不许超过上限() throws IOException {
        List<File> files = new ArrayList<>();
        collect(ROOT, files);
        int total = 0;
        Map<String, Integer> per = new TreeMap<>();
        for (File f : files) {
            int n = count(f);
            if (n <= 0) continue;
            total += n;
            per.put(rel(f), n);
        }
        // 上限只许往下调：改完一批就更新 TOTAL_BUDGET
        assertTrue("中文硬编码 " + total + " 处，超过上限 " + TOTAL_BUDGET
                + "。新增文案请走 values/strings.xml + I18n.s()。余量最多的文件：\n"
                + top(per, 10), total <= TOTAL_BUDGET);
    }

    // ---------------------------------------------------------------- 扫描

    private String rel(File f) {
        return ROOT.toPath().relativize(f.toPath()).toString().replace('\\', '/');
    }

    /**
     * 数字符串字面量里的中文；注释与字符字面量跳过。
     *
     * <p>用扫描器而不是正则：正则处理转义引号、字符字面量里的引号都会出错。</p>
     */
    private int count(File f) throws IOException {
        String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        int n = 0;
        int i = 0;
        int len = s.length();
        while (i < len) {
            char c = s.charAt(i);
            char d = i + 1 < len ? s.charAt(i + 1) : '\0';
            if (c == '/' && d == '/') {
                while (i < len && s.charAt(i) != '\n') i++;
            } else if (c == '/' && d == '*') {
                i += 2;
                while (i < len && !(s.charAt(i) == '*' && i + 1 < len && s.charAt(i + 1) == '/')) i++;
                if (i < len) i += 2;
            } else if (c == '\'') {
                i++;
                while (i < len) {
                    char x = s.charAt(i);
                    if (x == '\\' && i + 1 < len) {
                        i += 2;
                        continue;
                    }
                    i++;
                    if (x == '\'') break;
                }
            } else if (c == '"') {
                i++;
                StringBuilder lit = new StringBuilder();
                while (i < len) {
                    char x = s.charAt(i);
                    if (x == '\\' && i + 1 < len) {
                        lit.append(x).append(s.charAt(i + 1));
                        i += 2;
                        continue;
                    }
                    i++;
                    if (x == '"') break;
                    lit.append(x);
                }
                if (hasCjk(lit)) n++;
            } else {
                i++;
            }
        }
        return n;
    }

    private static boolean hasCjk(CharSequence s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            // 中文字 + 全角标点（，。：「」）都算：都是要进 strings.xml 的东西
            if ((c >= 0x4E00 && c <= 0x9FFF) || (c >= 0x3000 && c <= 0x303F)
                    || (c >= 0xFF01 && c <= 0xFF60)) {
                return true;
            }
        }
        return false;
    }

    private void collect(File dir, List<File> out) {
        File[] kids = dir.listFiles();
        if (kids == null) {
            assertTrue("找不到源码目录：" + dir.getAbsolutePath(), false);
            return;
        }
        for (File f : kids) {
            if (f.isDirectory()) collect(f, out);
            else if (f.getName().endsWith(".java")) out.add(f);
        }
    }

    private static String top(Map<String, Integer> per, int n) {
        List<Map.Entry<String, Integer>> list = new ArrayList<>(per.entrySet());
        list.sort((a, b) -> b.getValue() - a.getValue());
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size() && i < n; i++) {
            sb.append("  · ").append(list.get(i).getValue()).append("  ")
                    .append(list.get(i).getKey()).append('\n');
        }
        return sb.toString();
    }

    private static String join(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String l : lines) sb.append("  · ").append(l).append('\n');
        return sb.toString();
    }
}
