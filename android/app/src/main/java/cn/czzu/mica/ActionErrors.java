package cn.czzu.mica;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Stable, code-only bridge failures. Native diagnostics never cross this boundary. */
final class ActionErrors {
    enum Code {
        OPERATION_FAILED, INVALID_INPUT, DECRYPT_FAILED, VAULT_LOCKED, CAPACITY_EXCEEDED,
        STALE_DOCUMENT, NETWORK_BLOCKED, NETWORK_FAILED, TIMEOUT, PERMISSION_DENIED,
        DISK_FULL, SAVE_FAILED, ROLLBACK_FAILED, BRIDGE_UNAVAILABLE
    }
    static final class Failure extends IllegalStateException {
        final Code code;
        Failure(Code code, String message) { super(message); this.code = code; }
        Failure(Code code, String message, Throwable cause) { super(message,cause); this.code = code; }
    }
    // Keep validators' existing IllegalArgumentException contract for native callers.
    static IllegalArgumentException invalid(Code code, String message) {
        return new IllegalArgumentException(message,new Failure(code,message));
    }
    static Code classify(Throwable error) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable next = error; next != null && seen.size() < 8 && seen.add(next); next = next.getCause())
            if (next instanceof Failure) return ((Failure) next).code;
        seen.clear();
        for (Throwable next = error; next != null && seen.size() < 8 && seen.add(next); next = next.getCause()) {
            Code legacy = classify(next.getMessage());
            // Native exception types outrank incidental words in a hostname or path.
            if (next instanceof java.net.SocketTimeoutException || next instanceof java.io.InterruptedIOException) return Code.TIMEOUT;
            if (next instanceof java.net.UnknownHostException || next instanceof java.net.ConnectException || next instanceof javax.net.ssl.SSLException)
                return legacy == Code.NETWORK_BLOCKED ? legacy : Code.NETWORK_FAILED;
            if (next instanceof SecurityException || next instanceof java.nio.file.AccessDeniedException) return Code.PERMISSION_DENIED;
            if (legacy != Code.OPERATION_FAILED) return legacy;
        }
        return Code.OPERATION_FAILED;
    }
    private static boolean has(String text, String pattern) {
        return Pattern.compile(pattern,Pattern.CASE_INSENSITIVE).matcher(text).find();
    }
    static Code classify(String raw) {
        String text = raw == null ? "" : raw.substring(0,Math.min(4096,raw.length()));
        if (has(text,"未能.*回滚|回滚.*失败")) return Code.ROLLBACK_FAILED;
        if (has(text,"ENOSPC|磁盘.*(不足|已满)|空间不足|disk full|no space")) return Code.DISK_FULL;
        if (has(text,"加密.*(不可用|锁定)|密码[本库].*锁定|无法解密.*密码[本库]")) return Code.VAULT_LOCKED;
        if (has(text,"解密|口令.*(错误|不正确)|密码.*(不正确|错误)|incorrect password|decrypt")) return Code.DECRYPT_FAILED;
        if (has(text,"代理保护|已阻止直连|代理.*拦截|保护.*仅.*粘贴|NETWORK_BLOCKED")) return Code.NETWORK_BLOCKED;
        if (has(text,"已切换|已关闭|已更新|过期|页面.*变化|网页.*变化|stale")) return Code.STALE_DOCUMENT;
        if (has(text,"上限|超出|超过|过大|小于.*(?:MiB|MB)|最多|too large|capacity")) return Code.CAPACITY_EXCEEDED;
        if (has(text,"超时|timed? ?out|timeout")) return Code.TIMEOUT;
        if (has(text,"EACCES|EPERM|权限|permission denied|access denied")) return Code.PERMISSION_DENIED;
        if (has(text,"bridge unavailable|postMessage|context.*destroyed|render.*gone")) return Code.BRIDGE_UNAVAILABLE;
        if (has(text,"ENOTFOUND|ECONN|ERR_(?:INTERNET|NAME|CONNECTION|NETWORK)|failed to fetch|fetch failed|HTTP [45]\\d\\d|网络|DNS|连接失败|无法连接|请求失败")) return Code.NETWORK_FAILED;
        if (has(text,"写入.*失败|无法保存|保存失败|未保存|rename|write failed")) return Code.SAVE_FAILED;
        if (has(text,"无效|格式|请选择|请填写|不支持|不能|invalid|unsupported")) return Code.INVALID_INPUT;
        return Code.OPERATION_FAILED;
    }
    static Map<String,Object> encode(Throwable error) { return Map.of("version",1,"code",classify(error).name()); }
    static Map<String,Object> encode(String error) { return Map.of("version",1,"code",classify(error).name()); }
    private ActionErrors() {}
}
