package cn.czzu.mica;

import android.content.SharedPreferences;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.crypto.SecretKey;

/** Detached startup data. No Activity, callbacks, live collections or preference writes. */
final class LocalState {
    private static final Pattern TITLE_CONTROLS = Pattern.compile("[\\p{Cntrl}]");
    final List<Map<String,Object>> bookmarks = new ArrayList<>(), history = new ArrayList<>(), searchQueries = new ArrayList<>(), credentials = new ArrayList<>();
    SecretKey vaultKey;
    boolean credentialsLocked, translationConfigLocked;
    TranslationConfig translationConfig = new TranslationConfig();
    private LocalState() {}

    static FutureTask<LocalState> start(SharedPreferences preferences) {
        FutureTask<LocalState> task = new FutureTask<>(() -> read(preferences, CredentialVault::openKey));
        new Thread(task, "mica-startup-read").start();
        return task;
    }
    static LocalState await(FutureTask<LocalState> task) {
        try { return task.get(); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ActionErrors.Failure(ActionErrors.Code.BRIDGE_UNAVAILABLE, "启动资料读取中断，未开放资料操作", interrupted);
        } catch (ExecutionException | CancellationException failure) {
            throw new ActionErrors.Failure(ActionErrors.Code.BRIDGE_UNAVAILABLE, "启动资料未就绪，未开放资料操作", failure);
        }
    }
    static LocalState read(SharedPreferences preferences, Supplier<SecretKey> key) {
        LocalState state = new LocalState();
        try { readRecords("bookmarks", preferences.getString("bookmarks", "[]"), state.bookmarks, 2000); } catch (ClassCastException ignored) { }
        try { readRecords("history", preferences.getString("history", "[]"), state.history, BrowserLibrary.MAX_HISTORY); } catch (ClassCastException ignored) { }
        try {
            JsonArray savedQueries = SafeHttp.JSON.fromJson(preferences.getString("searchQueries", "[]"), JsonArray.class);
            state.searchQueries.addAll(BrowserLibrary.normalizeQueries(savedQueries));
        } catch (Exception ignored) { }
        state.vaultKey = key.get();
        if (state.vaultKey == null) state.credentialsLocked = true;
        String storedVault = preferences.getString("credentialVault", "");
        if (!storedVault.isEmpty()) {
            try {
                JsonArray parsed = state.vaultKey == null ? null : SafeHttp.JSON.fromJson(new String(CredentialVault.decrypt(storedVault, state.vaultKey), StandardCharsets.UTF_8), JsonArray.class);
                if (parsed == null) state.credentialsLocked = true;
                else state.credentials.addAll(CredentialVault.parse(parsed));
            } catch (Exception failure) { state.credentials.clear(); state.credentialsLocked = true; }
        }
        String storedTranslation = preferences.getString("translationConfig", "");
        if (!storedTranslation.isEmpty()) {
            try {
                JsonObject data = SafeHttp.JSON.fromJson(new String(CredentialVault.decrypt(storedTranslation, state.vaultKey), StandardCharsets.UTF_8), JsonObject.class);
                state.translationConfig = TranslationConfig.update(data, new TranslationConfig());
            } catch (Exception unavailable) { state.translationConfigLocked = true; }
        }
        return state;
    }
    static void readRecords(String key, String raw, List<Map<String,Object>> target, int limit) {
        try {
            JsonArray array = SafeHttp.JSON.fromJson(raw, JsonArray.class);
            if (array == null) return;
            for (JsonElement element : array) {
                if (target.size() >= limit) break;
                if (!element.isJsonObject()) continue;
                JsonObject record = element.getAsJsonObject();
                String url = string(record, "url", ""); long time = (long)number(record, "time", 0);
                if (!SafeHttp.webUrl(url) || time <= 0) continue;
                if ("bookmarks".equals(key)) target.add(BrowserLibrary.record(url, cleanTitle(string(record, "title", ""), url), time, BrowserLibrary.restoredFolder(record)));
                else {
                    Map<String,Object> row = BrowserLibrary.record(url, cleanTitle(string(record, "title", ""), url), time, "");
                    row.put("visits", BrowserLibrary.restoredVisits(record)); target.add(row);
                }
            }
        } catch (Exception ignored) { }
    }
    static String cleanTitle(String title, String url) {
        String value = title;
        if (value == null || value.isBlank()) {
            try { value = SafeHttp.url(url, false).host(); } catch (Exception e) { value = "新标签页"; }
        }
        value = TITLE_CONTROLS.matcher(value).replaceAll(" ");
        return value.substring(0, Math.min(160, value.length()));
    }
    private static String string(JsonObject object, String key, String fallback) {
        try { if (object != null && object.has(key) && object.get(key).isJsonPrimitive() && object.get(key).getAsJsonPrimitive().isString()) return object.get(key).getAsString(); }
        catch (Exception ignored) { }
        return fallback;
    }
    private static double number(JsonObject object, String key, double fallback) {
        try {
            if (object.has(key) && object.get(key).isJsonPrimitive() && object.get(key).getAsJsonPrimitive().isNumber()) {
                double value = object.get(key).getAsDouble(); return Double.isFinite(value) ? value : fallback;
            }
        } catch (Exception ignored) { }
        return fallback;
    }
}
