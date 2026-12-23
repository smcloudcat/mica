package cn.czzu.mica;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Versioned session persistence without Android, networking, or WebView dependencies. */
final class SessionState {
    static final String HOME = "mica://newtab";
    static final int SCHEMA_VERSION = 2, TAB_LIMIT = 40, URL_LIMIT = 8192, TITLE_LIMIT = 160;
    private static final int JSON_LIMIT = 3 * 1024 * 1024;
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().setStrictness(Strictness.STRICT).create();

    static final class Entry {
        final String id, url, title;
        final boolean isPrivate, pinned;
        Entry(String id, String url, String title) { this(id, url, title, false); }
        Entry(String id, String url, String title, boolean isPrivate) { this(id, url, title, isPrivate, false); }
        Entry(String id, String url, String title, boolean isPrivate, boolean pinned) {
            this.id = id; this.url = url; this.title = title; this.isPrivate = isPrivate; this.pinned = pinned && !isPrivate;
        }
    }
    static final class State {
        final List<Entry> tabs;
        final String activeId;
        State(List<Entry> tabs, String activeId) { this.tabs = List.copyOf(tabs); this.activeId = activeId; }
    }

    private SessionState() {}

    static State decode(String raw) {
        if (raw == null || raw.length() > JSON_LIMIT) return empty();
        try (JsonReader reader = new JsonReader(new StringReader(raw))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement root = JSON.fromJson(reader, JsonElement.class);
            if (reader.peek() != JsonToken.END_DOCUMENT || root == null) return empty();
            JsonArray values;
            String activeId = "";
            boolean legacy = root.isJsonArray();
            if (legacy) values = root.getAsJsonArray();
            else {
                if (!root.isJsonObject()) return empty();
                JsonObject object = root.getAsJsonObject();
                JsonElement version = object.get("schemaVersion");
                if (version == null || !version.isJsonPrimitive() || !version.getAsJsonPrimitive().isNumber()
                    || !"2".equals(version.getAsString()) || !object.has("tabs") || !object.get("tabs").isJsonArray()) return empty();
                values = object.getAsJsonArray("tabs");
                activeId = string(object, "activeId");
            }
            List<Entry> tabs = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            for (JsonElement item : values) {
                if (tabs.size() >= TAB_LIMIT) break;
                if (!item.isJsonObject()) continue;
                JsonObject object = item.getAsJsonObject();
                if (object.has("isPrivate") && object.get("isPrivate").isJsonPrimitive()
                    && object.get("isPrivate").getAsBoolean()) continue;
                String url = string(object, "url");
                if (!(legacy ? webUrl(url) : validUrl(url))) continue;
                String id = legacy ? UUID.randomUUID().toString() : string(object, "id");
                if (!validId(id) || !ids.add(id)) continue;
                JsonElement pin = object.get("pinned");
                boolean pinned = !legacy && pin != null && pin.isJsonPrimitive() && pin.getAsJsonPrimitive().isBoolean() && pin.getAsBoolean();
                tabs.add(new Entry(id, url, cleanTitle(string(object, "title"), url), false, pinned));
            }
            return state(tabs, activeId);
        } catch (IOException | RuntimeException ignored) { return empty(); }
    }

    static String encode(List<Entry> source, String activeId) {
        List<Entry> tabs = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        if (source != null) for (Entry tab : source) {
            if (tabs.size() >= TAB_LIMIT) break;
            if (tab == null || tab.isPrivate || !validId(tab.id) || !validUrl(tab.url) || !ids.add(tab.id)) continue;
            tabs.add(new Entry(tab.id, tab.url, cleanTitle(tab.title, tab.url), false, tab.pinned));
        }
        State saved = state(tabs, activeId);
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", SCHEMA_VERSION);
        root.addProperty("activeId", saved.activeId);
        JsonArray values = new JsonArray();
        for (Entry tab : saved.tabs) {
            JsonObject value = new JsonObject();
            value.addProperty("id", tab.id); value.addProperty("url", tab.url); value.addProperty("title", tab.title);
            if (tab.pinned) value.addProperty("pinned",true);
            values.add(value);
        }
        root.add("tabs", values);
        return JSON.toJson(root);
    }

    static boolean validId(String value) { return value != null && ID.matcher(value).matches(); }
    static boolean validUrl(String value) { return HOME.equals(value) || webUrl(value); }
    static boolean webUrl(String value) {
        if (value == null || value.isEmpty() || value.length() > URL_LIMIT || !value.equals(value.trim())) return false;
        for (int i = 0; i < value.length(); i++) if (Character.isISOControl(value.charAt(i)) || value.charAt(i) == '\\') return false;
        try {
            URI uri = new URI(value);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.isOpaque() || uri.getHost() == null || uri.getHost().isEmpty() || uri.getRawUserInfo() != null
                || uri.getPort() < -1 || uri.getPort() > 65535) return false;
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
            return !host.equals("appassets.androidplatform.net") && !host.endsWith(".appassets.androidplatform.net");
        } catch (URISyntaxException ignored) { return false; }
    }

    static String cleanTitle(String title, String url) {
        if (HOME.equals(url)) return "新标签页";
        String value = title;
        if (value == null || value.isBlank()) {
            try { value = new URI(url).getHost(); } catch (URISyntaxException | NullPointerException ignored) { value = null; }
            if (value == null || value.isBlank()) value = "新标签页";
        }
        StringBuilder clean = new StringBuilder(Math.min(TITLE_LIMIT, value.length()));
        for (int i = 0; i < value.length() && clean.length() < TITLE_LIMIT; i++) {
            char ch = value.charAt(i); clean.append(Character.isISOControl(ch) ? ' ' : ch);
        }
        if (clean.length() > 0 && Character.isHighSurrogate(clean.charAt(clean.length() - 1))) clean.setLength(clean.length() - 1);
        return clean.toString();
    }

    private static State empty() { return new State(List.of(), ""); }
    private static State state(List<Entry> tabs, String activeId) {
        // Stable on both read and write, without changing the selected identity.
        tabs.sort((a,b) -> Boolean.compare(b.pinned,a.pinned));
        for (Entry tab : tabs) if (tab.id.equals(activeId)) return new State(tabs, activeId);
        return new State(tabs, tabs.isEmpty() ? "" : tabs.get(0).id);
    }
    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }
}
