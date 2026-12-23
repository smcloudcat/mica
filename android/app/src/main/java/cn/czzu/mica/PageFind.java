package cn.czzu.mica;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayDeque;
import java.util.regex.Pattern;

/** One live document only. WebView returns counts but no request ID: never overlap native searches. */
abstract class PageFind {
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9-]{1,64}");
    private final ArrayDeque<Boolean> steps = new ArrayDeque<>();
    private String token, query;
    private boolean busy, restart;
    private int active, total;

    abstract void start(String query);
    abstract void advance(boolean forward);
    abstract void result(String token, int active, int total);

    private static String text(JsonObject request, String key) {
        JsonElement value = request.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }
    static String token(JsonObject request) {
        String token = text(request,"token");
        if (!TOKEN.matcher(token).matches()) throw new IllegalArgumentException("查找标记无效");
        return token;
    }
    boolean matches(String expected) { return expected.equals(token); }
    void submit(JsonObject request) {
        String id = token(request), value = text(request,"query"), direction = text(request,"direction");
        if (value.isEmpty() || value.length() > 200) throw new IllegalArgumentException("查找内容应为 1 至 200 个字符");
        if ("start".equals(direction)) {
            // If counting is in progress, keep only the latest query. Its predecessor's final
            // callback releases the slot, but must never be reported with the new token.
            token = id; query = value; restart = true; steps.clear();
        } else {
            if (!("next".equals(direction) || "previous".equals(direction))) throw new IllegalArgumentException("查找方向无效");
            if (!matches(id) || !value.equals(query)) throw new IllegalStateException("查找内容已变化，请重试");
            if (steps.size() >= 32) throw new IllegalStateException("请等待查找完成");
            steps.addLast("next".equals(direction));
        }
        dispatch();
    }
    private void dispatch() {
        if (busy) return;
        if (restart) {
            busy = true; restart = false;
            start(query);
        } else if (!steps.isEmpty()) {
            // Some providers do not fire a findNext callback if there is nowhere to advance.
            if (total <= 1) { steps.clear(); result(token,active,total); return; }
            busy = true;
            advance(steps.removeFirst());
        }
    }
    void received(int ordinal, int count, boolean done) {
        if (!busy || !done) return;
        busy = false;
        if (!restart) {
            total = Math.max(0,count);
            active = total == 0 ? 0 : 1 + Math.max(0,Math.min(total - 1,ordinal));
            if (total <= 1) steps.clear();
            result(token,active,total);
        }
        dispatch();
    }
    void cancel() {
        busy = restart = false; steps.clear(); token = query = null;
    }
}
