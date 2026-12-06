package com.mica.browser.app;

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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 源码卫生检查：防止「裸线程」和「静默吞异常」在后续迭代里长回来。
 *
 * <p>这两笔债清过一次（P1 遗留），如果只靠 code review 守，几个月后必然重新散落 ——
 * 因为写 {@code new Thread} 比接执行器方便得多，写 {@code catch (Throwable ignored)}
 * 比想清楚怎么处理方便得多。所以把它做成会失败的测试。</p>
 *
 * <p>扫描前会先剥掉注释与字符串字面量，避免「注释里提到」被误判成违规。</p>
 */
public class SourceHygieneTest {

    private static final File ROOT = new File("src/main/java/com/mica/browser");

    /** 自身就是线程与日志的实现，天然允许写底层 API。 */
    private static final Map<String, String> ALLOW = new LinkedHashMap<>();

    static {
        ALLOW.put("app/AppExecutors.java", "线程工厂本身的实现");
        ALLOW.put("app/Logs.java", "日志口本身的实现");
    }

    @Test
    public void 不允许再出现裸线程() throws IOException {
        List<String> hits = scan(new Pattern[]{
                Pattern.compile("\\bnew\\s+Thread\\s*\\(")
        }, "app/AppExecutors.java");
        assertTrue("发现直接 new Thread，请改用 AppExecutors（短任务 run / 长任务 daemon）：\n"
                + join(hits), hits.isEmpty());
    }

    @Test
    public void 不允许静默吞掉异常() throws IOException {
        List<String> hits = scan(new Pattern[]{
                Pattern.compile("catch\\s*\\([\\w.]*\\s+ignored\\s*\\)")
        }, "app/Logs.java");
        assertTrue("发现 catch (... ignored)：请分级处理 —— 清理失败用 Logs.d，"
                + "功能降级用 Logs.w，数据/用户操作失败用 Logs.e：\n" + join(hits), hits.isEmpty());
    }

    @Test
    public void 空catch必须有注释说明理由() throws IOException {
        // 允许多行缩进与空白，匹配「catch 后紧跟只剩空白的体」
        Pattern emptyBody = Pattern.compile(
                "catch\\s*\\([^)]*\\)\\s*\\{\\s*\\}");
        List<String> hits = scan(new Pattern[]{emptyBody}, null);
        assertTrue("发现空 catch 体且没有说明理由（哪怕无害也要写一行 // 忽略：…）：\n"
                + join(hits), hits.isEmpty());
    }

    /**
     * 自绘开关必须挂读屏名字。
     *
     * <p>{@link com.mica.browser.ui.Widgets.Toggle} 是纯 Canvas 绘制的，没有文字节点；
     * 不调 {@code .label(...)} 时 TalkBack 只会念「开关」而不说是干什么的开关。
     * 图标按钮那边靠「不提供无 label 的重载」在编译期挡住，开关是链式调用，
     * 只能在源码层面查。</p>
     */
    @Test
    public void 自绘开关必须给读屏名字() throws IOException {
        List<File> files = new ArrayList<>();
        collect(ROOT, files);
        List<String> hits = new ArrayList<>();
        for (File f : files) {
            String rel = ROOT.toPath().relativize(f.toPath()).toString().replace('\\', '/');
            if (ALLOW.containsKey(rel)) continue;
            String[] lines = strip(f).split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (!lines[i].contains("new Widgets.Toggle(") && !lines[i].contains("new Toggle(")) {
                    continue;
                }
                boolean labeled = false;
                int end = Math.min(lines.length, i + 7);
                for (int j = i; j < end; j++) {
                    if (lines[j].contains(".label(")) {
                        labeled = true;
                        break;
                    }
                }
                if (!labeled) hits.add(rel + ":" + (i + 1) + "  " + lines[i].trim());
            }
        }
        assertTrue("发现没有 .label(...) 的自绘开关，读屏只会念「开关」：\n" + join(hits),
                hits.isEmpty());
    }

    // ---------------------------------------------------------------- 扫描
    private List<String> scan(Pattern[] patterns, String allowedSelf) throws IOException {
        List<String> hits = new ArrayList<>();
        if (!ROOT.isDirectory()) {
            // 目录结构变了就让测试显式失败，避免「扫描不到所以全绿」的假安全
            hits.add("找不到源码目录：" + ROOT.getAbsolutePath());
            return hits;
        }
        List<File> files = new ArrayList<>();
        collect(ROOT, files);
        for (File f : files) {
            String rel = ROOT.toPath().relativize(f.toPath()).toString().replace('\\', '/');
            if (allowedSelf != null && rel.equals(allowedSelf)) continue;
            if (ALLOW.containsKey(rel)) continue;
            String src = strip(f);
            String[] lines = src.split("\n", -1);
            for (Pattern p : patterns) {
                for (int i = 0; i < lines.length; i++) {
                    Matcher m = p.matcher(lines[i]);
                    if (m.find()) {
                        hits.add(rel + ":" + (i + 1) + "  " + lines[i].trim());
                    }
                }
            }
        }
        return hits;
    }

    private void collect(File dir, List<File> out) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isDirectory()) {
                collect(f, out);
            } else if (f.getName().endsWith(".java")) {
                out.add(f);
            }
        }
    }

    /**
     * 把注释与字符串/字符字面量替换成等长空白（保留换行），行号因此不变。
     * 这样「注释里写了 new Thread」不会误报，而真实代码不会漏。
     */
    private String strip(File f) throws IOException {
        String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            char d = i + 1 < n ? s.charAt(i + 1) : '\0';
            if (c == '/' && d == '/') {
                while (i < n && s.charAt(i) != '\n') {
                    out.append(' ');
                    i++;
                }
            } else if (c == '/' && d == '*') {
                out.append("  ");
                i += 2;
                while (i < n && !(s.charAt(i) == '*' && i + 1 < n && s.charAt(i + 1) == '/')) {
                    out.append(s.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < n) {
                    out.append("  ");
                    i += 2;
                }
            } else if (c == '"' || c == '\'') {
                char quote = c;
                out.append(c);
                i++;
                while (i < n) {
                    char x = s.charAt(i);
                    if (x == '\\' && i + 1 < n) {
                        out.append("  ");
                        i += 2;
                        continue;
                    }
                    out.append(x == '\n' ? '\n' : ' ');
                    i++;
                    if (x == quote) break;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private String join(List<String> hits) {
        if (hits.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < hits.size() && i < 30; i++) {
            sb.append("  · ").append(hits.get(i)).append('\n');
        }
        if (hits.size() > 30) sb.append("  … 共 ").append(hits.size()).append(" 处\n");
        return sb.toString();
    }
}
