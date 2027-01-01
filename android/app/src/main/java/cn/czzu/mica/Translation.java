package cn.czzu.mica;

import android.os.Handler;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Explicit, document-bound translation. No page bridge, remote code or disk cache. */
final class Translation {
    static final String ENDPOINT = "https://translate.googleapis.com/translate_a/single?client=gtx&dt=t";
    static final List<String> LANGUAGES = List.of("zh-CN","zh-TW","en","ja","ko","fr","de","es","ru","pt","ar");
    static final int SEGMENTS = 160, CHARACTERS = 40000, SEGMENT = 1200, RESPONSE = 131072, TRANSLATED = 6000;
    interface Page { void evaluate(String script, Consumer<String> callback); }
    private final Handler main;
    private final String program;
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private final Map<String,Job> jobs = new HashMap<>();
    private final Set<String> pending = new HashSet<>();
    private final Map<String,Long> epochs = new HashMap<>();
    private final java.util.function.Supplier<TranslationConfig> configuration;

    Translation(Handler main, String program, java.util.function.Supplier<TranslationConfig> configuration) { this.main = main; this.program = program; this.configuration = configuration; }
    static Map<String,String> options(String raw, JsonObject payload) {
        okhttp3.HttpUrl url = SafeHttp.url(raw,true);
        String host = url.host(), suffix = host.substring(host.lastIndexOf('.') + 1);
        if (!host.contains(".") || host.contains(":") || host.endsWith(".") || suffix.matches("[0-9]+|0x[0-9a-f]*") ||
                Set.of("localhost","local","internal","home","lan","test","invalid","example","localdomain","onion","arpa","corp","private","intranet","alt").contains(suffix) ||
                host.equals("appassets.androidplatform.net") || host.endsWith(".appassets.androidplatform.net")) throw new IllegalArgumentException("只能翻译公开的 HTTPS 网页");
        JsonElement consent = payload.get("confirmed");
        if (consent == null || !consent.isJsonPrimitive() || !consent.getAsJsonPrimitive().isBoolean() || !consent.getAsBoolean())
            throw new IllegalArgumentException("请先确认将网页文本发送至所选翻译服务");
        String target = string(payload,"target"), scope = string(payload,"scope"), mode = string(payload,"mode");
        if (!LANGUAGES.contains(target) || !List.of("page","selection").contains(scope) || !List.of("bilingual","translated").contains(mode))
            throw new IllegalArgumentException("翻译语言或模式无效");
        return Map.of("target",target,"scope",scope,"mode",mode);
    }
    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }
    static List<String> texts(JsonObject data) {
        if (data == null || data.size() != 2 || !data.has("texts") || !data.get("texts").isJsonArray() || !data.has("truncated") ||
                !data.get("truncated").isJsonPrimitive() || !data.get("truncated").getAsJsonPrimitive().isBoolean())
            throw new IllegalArgumentException("网页返回的翻译内容无效");
        JsonArray rows = data.getAsJsonArray("texts");
        if (rows.size() > SEGMENTS) throw new IllegalArgumentException("正文分段过多");
        List<String> values = new ArrayList<>(); int count = 0;
        for (JsonElement row : rows) {
            if (!row.isJsonPrimitive() || !row.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("正文格式无效");
            String value = row.getAsString(); count += value.length();
            if (value.isBlank() || value.length() > SEGMENT || count > CHARACTERS) throw new IllegalArgumentException("正文为空或过长");
            values.add(value);
        }
        return values;
    }
    static String result(String raw) {
        if (raw == null || raw.length() > RESPONSE) throw new IllegalArgumentException("翻译服务响应过长");
        try {
            JsonArray value = SafeHttp.JSON.fromJson(raw,JsonArray.class);
            if (value == null || value.isEmpty() || !value.get(0).isJsonArray()) throw new IllegalArgumentException();
            JsonArray parts = value.get(0).getAsJsonArray();
            if (parts.isEmpty() || parts.size() > 300) throw new IllegalArgumentException();
            StringBuilder text = new StringBuilder();
            for (JsonElement part : parts) {
                if (!part.isJsonArray() || part.getAsJsonArray().isEmpty()) throw new IllegalArgumentException();
                JsonElement first = part.getAsJsonArray().get(0);
                if (!first.isJsonPrimitive() || !first.getAsJsonPrimitive().isString()) throw new IllegalArgumentException();
                text.append(first.getAsString());
                if (text.length() > TRANSLATED) throw new IllegalArgumentException();
            }
            if (text.toString().isBlank()) throw new IllegalArgumentException();
            return text.toString();
        } catch (RuntimeException invalid) { throw new IllegalArgumentException("翻译服务返回了无效内容"); }
    }
    static ActionErrors.Code responseFailure(int status) {
        if (status == 401 || status == 403) return ActionErrors.Code.PERMISSION_DENIED;
        return status == 429 ? ActionErrors.Code.CAPACITY_EXCEEDED : ActionErrors.Code.NETWORK_FAILED;
    }
    static int applicationCount(String raw, int maximum) {
        if (raw == null || !raw.matches("0|[1-9][0-9]{0,2}"))
            throw new ActionErrors.Failure(ActionErrors.Code.INVALID_INPUT,"网页写回回执无效");
        int count = Integer.parseInt(raw);
        if (count > maximum) throw new ActionErrors.Failure(ActionErrors.Code.INVALID_INPUT,"网页写回数量无效");
        return count;
    }
    static void restoreAcknowledged(String raw, boolean mayHaveApplied) {
        if (!"true".equals(raw) && !("false".equals(raw) && !mayHaveApplied))
            throw new ActionErrors.Failure(ActionErrors.Code.INVALID_INPUT,"原文恢复回执无效");
    }
    private static final class Item {
        final String text;
        final List<Integer> indexes = new ArrayList<>();
        Item(String text) { this.text = text; }
    }
    private static final class Job {
        final String id = UUID.randomUUID().toString(), tab, url, target, scope, mode;
        final long document;
        final Page page;
        final BooleanSupplier current;
        final Object route;
        final TranslationConfig service;
        final ArrayDeque<Item> queue = new ArrayDeque<>();
        final Set<SafeHttp.TranslationRequest> calls = new HashSet<>();
        String status = "collecting", text = "";
        Map<String,Object> error = Map.of();
        int total, completed, applied, running, unconfirmedApplies;
        boolean truncated;
        Job(String tab, String url, long document, Map<String,String> options, Page page, BooleanSupplier current, Object route, TranslationConfig service) {
            this.tab = tab; this.url = url; this.document = document; this.page = page; this.current = current;
            this.route = route;
            this.service = service;
            target = options.get("target"); scope = options.get("scope"); mode = options.get("mode");
        }
        boolean working() { return status.equals("collecting") || status.equals("translating"); }
        Map<String,Object> snapshot() {
            return Map.of("status",status,"total",total,"completed",completed,"applied",applied,"truncated",truncated,
                "target",target,"scope",scope,"mode",mode,"error",error,"text",text);
        }
    }
    Map<String,Object> status(String tab, String url, long document) {
        Job job = jobs.get(tab);
        return job != null && job.document == document && job.url.equals(url) ? job.snapshot() : Map.of("status","idle");
    }
    void cancel(String tab, boolean forget) {
        epochs.put(tab,epochs.getOrDefault(tab,0L) + 1);
        if (forget) epochs.remove(tab);
        Job job = jobs.get(tab);
        if (job == null) return;
        if (job.working() || pending.contains(tab)) job.status = "cancelled";
        for (SafeHttp.TranslationRequest call : job.calls) call.cancel();
        job.calls.clear(); job.queue.clear();
        if (forget) jobs.remove(tab);
    }
    void close() {
        for (String tab : new ArrayList<>(jobs.keySet())) cancel(tab,true);
        workers.shutdownNow();
    }
    void cancelAll() { for (String tab : new ArrayList<>(jobs.keySet())) cancel(tab,false); for (String tab : new ArrayList<>(pending)) if (!jobs.containsKey(tab)) cancel(tab,false); }
    void command(String tab, String url, long document, JsonObject payload, Page page, BooleanSupplier current,
            Consumer<Map<String,Object>> done, Consumer<Throwable> failed) {
        String operation = string(payload,"operation");
        if (operation.equals("status")) { done.accept(status(tab,url,document)); return; }
        if (operation.equals("cancel")) { cancel(tab,false); done.accept(status(tab,url,document)); return; }
        if (!List.of("start","restore").contains(operation)) throw new IllegalArgumentException("翻译操作无效");
        Map<String,String> settings = operation.equals("start") ? options(url,payload) : Map.of();
        final TranslationConfig service = configuration.get();
        if (operation.equals("start") && payload.has("automatic") && payload.get("automatic").isJsonPrimitive() && payload.get("automatic").getAsJsonPrimitive().isBoolean() && payload.get("automatic").getAsBoolean() && !service.autoTranslate)
            throw new IllegalStateException("自动翻译已关闭");
        if (operation.equals("start")) SafeHttp.requireNetwork();
        if (!pending.add(tab)) throw new IllegalStateException("翻译操作正在处理，请稍后重试");
        Job previous = jobs.get(tab); cancel(tab,false);
        final Long epoch = epochs.get(tab);
        final Object route = SafeHttp.translationRoute();
        final boolean[] handled = {false};
        Runnable restored = () -> {
            if (handled[0]) return;
            handled[0] = true; pending.remove(tab);
            if (!current.getAsBoolean() || !epoch.equals(epochs.get(tab)) ||
                    operation.equals("start") && (route == null || route != SafeHttp.translationRoute() || service != configuration.get())) {
                failed.accept(new ActionErrors.Failure(ActionErrors.Code.STALE_DOCUMENT,"网页或网络已变化，或翻译已取消，请重新确认")); return;
            }
            jobs.remove(tab);
            if (operation.equals("restore")) { done.accept(Map.of("status","idle")); return; }
            Job job = new Job(tab,url,document,settings,page,current,route,service); jobs.put(tab,job);
            done.accept(job.snapshot()); collect(job);
        };
        if (previous == null || previous.document != document || !previous.url.equals(url)) restored.run();
        else {
            try { page.evaluate(script(Map.of("operation","restore","id",previous.id)),raw -> {
                if (handled[0]) return;
                try { restoreAcknowledged(raw,previous.applied > 0 || previous.unconfirmedApplies > 0); }
                catch (RuntimeException invalid) { pending.remove(tab); handled[0] = true; failed.accept(invalid); return; }
                restored.run();
            }); }
            catch (RuntimeException unavailable) { pending.remove(tab); handled[0] = true; failed.accept(new ActionErrors.Failure(ActionErrors.Code.BRIDGE_UNAVAILABLE,"无法恢复原文，请重试",unavailable)); return; }
            main.postDelayed(() -> {
                if (!handled[0]) { handled[0] = true; pending.remove(tab); failed.accept(new ActionErrors.Failure(ActionErrors.Code.TIMEOUT,"恢复原文超时，请重试")); }
            },15000);
        }
    }
    private String script(Map<String,?> command) { return "(" + program + ")(" + SafeHttp.JSON.toJson(command) + ")"; }
    private boolean valid(Job job) {
        return jobs.get(job.tab) == job && job.working() && job.route != null && job.route == SafeHttp.translationRoute() && job.service == configuration.get() && job.current.getAsBoolean();
    }
    private void fail(Job job, Throwable error) {
        if (jobs.get(job.tab) != job || !job.working()) return;
        if (!valid(job)) { cancel(job.tab,false); return; }
        cancel(job.tab,false); job.status = "error"; job.error = ActionErrors.encode(error);
    }
    private void evaluate(Job job, Map<String,?> command, Consumer<String> done) {
        if (!valid(job)) { if (jobs.get(job.tab) == job) cancel(job.tab,false); return; }
        final boolean[] handled = {false};
        try {
            job.page.evaluate(script(command),raw -> {
                if (handled[0]) return;
                handled[0] = true;
                if (!valid(job)) { if (jobs.get(job.tab) == job) cancel(job.tab,false); return; }
                done.accept(raw);
            });
        } catch (RuntimeException unavailable) { handled[0] = true; fail(job,new ActionErrors.Failure(ActionErrors.Code.BRIDGE_UNAVAILABLE,"无法访问当前正文，请重试",unavailable)); }
        main.postDelayed(() -> {
            if (!handled[0]) { handled[0] = true; fail(job,new ActionErrors.Failure(ActionErrors.Code.TIMEOUT,"网页处理超时，请重试")); }
        },15000);
    }
    private void collect(Job job) {
        evaluate(job,Map.of("operation","collect","id",job.id,"scope",job.scope,"mode",job.mode,"target",job.target),raw -> {
            try {
                if (raw == null || raw.length() > 250000) throw new IllegalArgumentException();
                JsonObject data = SafeHttp.JSON.fromJson(raw,JsonObject.class);
                List<String> values = texts(data);
                if (values.isEmpty()) {
                    fail(job,new ActionErrors.Failure(ActionErrors.Code.INVALID_INPUT,"没有可翻译的有效文本")); return;
                }
                job.truncated = data.get("truncated").getAsBoolean(); job.total = values.size();
                Map<String,Item> groups = new LinkedHashMap<>();
                for (int index = 0; index < values.size(); index++)
                    groups.computeIfAbsent(values.get(index),Item::new).indexes.add(index);
                job.queue.addAll(groups.values()); job.status = "translating"; pump(job);
            } catch (RuntimeException malformed) { fail(job,new ActionErrors.Failure(ActionErrors.Code.INVALID_INPUT,"网页返回的翻译内容无效或过长",malformed)); }
        });
    }
    private void pump(Job job) {
        if (!valid(job)) { if (jobs.get(job.tab) == job) cancel(job.tab,false); return; }
        while (job.running < 2 && !job.queue.isEmpty()) {
            Item item = job.queue.removeFirst();
            SafeHttp.TranslationRequest request = new SafeHttp.TranslationRequest(item.text,job.target,job.route,job.service);
            job.calls.add(request); job.running++;
            workers.execute(() -> {
                String text = null;
                Throwable failure = null;
                try { text = request.execute(); } catch (Exception unavailable) { failure = unavailable; }
                final String translated = text;
                final Throwable error = failure;
                main.post(() -> {
                    job.calls.remove(request);
                    if (!valid(job)) { if (jobs.get(job.tab) == job) cancel(job.tab,false); return; }
                    if (translated == null) { fail(job,error == null ? new ActionErrors.Failure(ActionErrors.Code.NETWORK_FAILED,"翻译请求未完成") : error); return; }
                    if (job.scope.equals("selection")) { job.text = translated; complete(job,item,0); return; }
                    List<Map<String,Object>> entries = new ArrayList<>();
                    for (int index : item.indexes) entries.add(Map.of("index",index,"text",translated));
                    job.unconfirmedApplies++;
                    evaluate(job,Map.of("operation","apply","id",job.id,"entries",entries),raw -> {
                        try {
                            int applied = applicationCount(raw,item.indexes.size());
                            job.unconfirmedApplies--; complete(job,item,applied);
                        } catch (RuntimeException malformed) { fail(job,malformed); }
                    });
                });
            });
        }
        if (job.running == 0 && job.queue.isEmpty()) job.status = "done";
    }
    private void complete(Job job, Item item, int applied) {
        job.running--; job.completed += item.indexes.size(); job.applied += applied; pump(job);
    }
}
