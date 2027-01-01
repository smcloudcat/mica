package cn.czzu.mica;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/** Pure policy. Neither a page-supplied MIME list nor a picker URI grants file access. */
final class WebUploadPolicy {
    static final int MAX_FILES = 32, MAX_TYPES = 24;
    static final long LIFETIME_MS = 5 * 60 * 1000L;
    private static final String MIME = "[a-z0-9][a-z0-9!#$&^_.+-]*/(?:[a-z0-9][a-z0-9!#$&^_.+-]*|\\*)";
    static List<String> types(String[] raw, Function<String,String> extensionType) {
        LinkedHashSet<String> types = new LinkedHashSet<>();
        if (raw == null || raw.length == 0) return List.of("*/*");
        if (raw.length > MAX_TYPES) throw new IllegalArgumentException("文件类型过多，请使用普通附件选择");
        for (String item : raw) {
            if (item == null || item.length() > 256) throw new IllegalArgumentException("网页文件类型无效");
            for (String part : item.toLowerCase(Locale.ROOT).split(",", -1)) {
                String type = part.trim();
                if (type.isEmpty()) continue;
                if (type.startsWith(".") && type.matches("\\.[a-z0-9]{1,16}")) type = extensionType.apply(type.substring(1));
                if (type == null || !(type.equals("*/*") || type.matches(MIME)))
                    throw new IllegalArgumentException("网页请求的文件类型暂不支持");
                types.add(type);
                if (types.size() > MAX_TYPES) throw new IllegalArgumentException("文件类型过多");
            }
        }
        return types.isEmpty() || types.contains("*/*") ? List.of("*/*") : new ArrayList<>(types);
    }
    static List<String> selection(List<String> raw, boolean multiple, String ownAuthority) {
        if (raw == null || raw.isEmpty() || raw.size() > MAX_FILES) throw new IllegalArgumentException("一次最多选择 32 个文件");
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String text : raw) {
            try {
                if (text == null || text.length() > 8192 || text.matches("(?s).*\\p{Cntrl}.*")) throw new Exception();
                URI uri = new URI(text);
                String authority = uri.getRawAuthority();
                if (!"content".equals(uri.getScheme()) || authority == null || authority.isBlank()
                        || !authority.matches("[A-Za-z0-9_.-]+") || authority.equalsIgnoreCase(ownAuthority)
                        || uri.getRawUserInfo() != null || uri.getPort() != -1 || uri.getRawFragment() != null)
                    throw new Exception();
                unique.add(text);
            } catch (Exception invalid) { throw new IllegalArgumentException("请通过系统文件选择器选择可读取的文档"); }
        }
        if (!multiple && unique.size() != 1) throw new IllegalArgumentException("此网页一次只接受一个文件");
        return new ArrayList<>(unique);
    }
    static boolean accepts(List<String> types, String actual) {
        if (actual == null) return false;
        actual = actual.toLowerCase(Locale.ROOT);
        if (!actual.matches(MIME) || actual.endsWith("/*") || "vnd.android.document/directory".equals(actual)) return false;
        for (String type : types) if (type.equals("*/*") || type.equals(actual)
                || type.endsWith("/*") && type.substring(0,type.length()-1).equals(actual.substring(0,actual.indexOf('/')+1))) return true;
        return false;
    }
    static boolean current(long started, long now) { return now >= started && now - started < LIFETIME_MS; }
    private WebUploadPolicy() { }
}
