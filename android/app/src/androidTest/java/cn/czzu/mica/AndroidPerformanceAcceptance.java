package cn.czzu.mica;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Test APK only. Synthetic data and direct, owned WebView input, never global input. */
final class AndroidPerformanceAcceptance {
    private static final String HOST = "longpage.mica.example";
    private final Instrumentation test;
    private final MainActivity activity;
    private final WebView chrome;
    private final File directory;
    AndroidPerformanceAcceptance(Instrumentation test, MainActivity activity, WebView chrome) {
        this.test = test; this.activity = activity; this.chrome = chrome;
        directory = new File(activity.getExternalFilesDir(null), "ux-acceptance");
    }
    private static void require(boolean ok, String label) { if (!ok) throw new AssertionError(label); }
    private void main(Runnable action) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        test.runOnMainSync(() -> { try { action.run(); } catch (Throwable error) { failure.set(error); } });
        if (failure.get() instanceof Error) throw (Error)failure.get();
        if (failure.get() != null) throw new IllegalStateException("Owned UI test action", failure.get());
    }
    private static Object field(Object owner, String name) {
        try { Field f = owner.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(owner); }
        catch (Exception e) { throw new IllegalStateException(name, e); }
    }
    private static void set(Object owner, String name, Object value) {
        try { Field f = owner.getClass().getDeclaredField(name); f.setAccessible(true); f.set(owner, value); }
        catch (Exception e) { throw new IllegalStateException(name, e); }
    }
    private Object call(String name, Class<?>[] types, Object... args) {
        try { Method m = MainActivity.class.getDeclaredMethod(name, types); m.setAccessible(true); return m.invoke(activity, args); }
        catch (Exception e) { throw new IllegalStateException(name, e); }
    }
    private String evaluate(WebView view, String code) throws Exception {
        CountDownLatch done = new CountDownLatch(1); AtomicReference<String> value = new AtomicReference<>();
        main(() -> view.evaluateJavascript(code, result -> { value.set(result); done.countDown(); }));
        require(done.await(12, TimeUnit.SECONDS), "owned JavaScript callback"); return value.get();
    }
    private void await(WebView view, String code) throws Exception {
        long end = SystemClock.elapsedRealtime() + 20000;
        do { if ("true".equals(evaluate(view, code))) return; SystemClock.sleep(60); } while (SystemClock.elapsedRealtime() < end);
        throw new AssertionError("Performance condition: " + code);
    }
    private JsonElement invoke(String action, String payload) throws Exception {
        evaluate(chrome, "(()=>{window.__pReply=null;mica.invoke(" + SafeHttp.JSON.toJson(action) + "," + payload + ").then(value=>window.__pReply={ok:true,value},()=>window.__pReply={ok:false});return true})()");
        await(chrome, "window.__pReply!==null");
        JsonObject reply = SafeHttp.JSON.fromJson(evaluate(chrome, "window.__pReply"), JsonObject.class);
        require(reply.get("ok").getAsBoolean(), "native action " + action); return reply.get("value");
    }
    private void click(String selector) throws Exception {
        String query = "document.querySelector(" + SafeHttp.JSON.toJson(selector) + ")";
        await(chrome, "!!" + query); evaluate(chrome, query + ".click();true");
    }
    @SuppressWarnings("unchecked") private List<Map<String,Object>> rows(String name) { return (List<Map<String,Object>>)field(activity, name); }
    @SuppressWarnings("unchecked") private List<MainActivity.Tab> tabs() { return (List<MainActivity.Tab>)field(activity, "tabs"); }
    private File file(String name) { require(directory.isDirectory() || directory.mkdirs(), "owned evidence directory"); return new File(directory, name); }
    private void json(String name, Object value) throws Exception { Files.write(file(name).toPath(), SafeHttp.JSON.toJson(value).getBytes(StandardCharsets.UTF_8)); }
    private static String hash(Object value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(SafeHttp.JSON.toJson(canonical(SafeHttp.JSON.toJsonTree(value))).getBytes(StandardCharsets.UTF_8));
        StringBuilder text = new StringBuilder(); for (byte b : digest) text.append(String.format(Locale.ROOT, "%02x", b & 255)); return text.toString();
    }
    private static JsonElement canonical(JsonElement value) {
        if (value.isJsonArray()) { JsonArray result = new JsonArray(); for (JsonElement row : value.getAsJsonArray()) result.add(canonical(row)); return result; }
        if (!value.isJsonObject()) return value;
        JsonObject result = new JsonObject(); value.getAsJsonObject().keySet().stream().sorted().forEach(key -> result.add(key, canonical(value.getAsJsonObject().get(key)))); return result;
    }
    private Map<String,Object> memory() throws Exception {
        android.os.Debug.MemoryInfo info = new android.os.Debug.MemoryInfo(); android.os.Debug.getMemoryInfo(info);
        String status = new String(Files.readAllBytes(new File("/proc/self/status").toPath()), StandardCharsets.UTF_8);
        Map<String,Object> result = new LinkedHashMap<>(); result.put("appPssKiB", info.getTotalPss());
        for (String name : List.of("VmRSS", "VmHWM")) for (String line : status.split("\n"))
            if (line.startsWith(name + ":")) result.put(name + "KiB", Long.parseLong(line.trim().split("\\s+")[1]));
        result.put("javaUsedBytes", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
        result.put("rendererIncluded", false); return result;
    }
    private void visible(MainActivity.Tab expected, int loaded) {
        AtomicReference<String> state = new AtomicReference<>();
        long end = SystemClock.elapsedRealtime() + 20000;
        do {
            AtomicReference<Boolean> ready = new AtomicReference<>(false);
            main(() -> {
                long shown = tabs().stream().filter(t -> t.view != null && t.view.getVisibility() == View.VISIBLE).count();
                long pages = tabs().stream().filter(t -> t.loaded).count(), views = tabs().stream().filter(t -> t.view != null).count();
                boolean current = expected.id.equals(field(activity, "activeId"));
                boolean pixels = expected.view != null && expected.view.getVisibility() == View.VISIBLE && expected.view.getWidth() > 100 && expected.view.getHeight() > 100;
                state.set("visible=" + shown + " loaded=" + pages + " views=" + views + " current=" + current + " pixels=" + pixels
                    + " viewport=" + field(activity, "viewportVisible") + " overlay=" + field(activity, "chromeOverlay"));
                ready.set(shown == 1 && pages == loaded && views == loaded && current && pixels);
            });
            if (ready.get()) return;
            SystemClock.sleep(60);
        } while (SystemClock.elapsedRealtime() < end);
        throw new AssertionError("Owned native page did not settle: " + state.get());
    }
    void run(String stage) throws Exception {
        require(BuildConfig.DEBUG && BuildConfig.APPLICATION_ID.equals("cn.czzu.mica.dev"), "isolated debug package only");
        if (stage.equals("performance-cold")) { cold(); return; }
        require(List.of("performance-round-1", "performance-round-2").contains(stage), "known performance stage");
        int round = stage.endsWith("1") ? 1 : 2;
        require(round == 1 ? rows("credentials").isEmpty() : rows("credentials").size() == 10000, "fresh or owned second-round vault");
        if (round == 2) for (Map<String,Object> row : rows("credentials")) require(String.valueOf(row.get("id")).startsWith("perf-"), "only own synthetic accounts");
        List<MainActivity.Tab> seeded = seed(round);
        Map<String,Object> result = new LinkedHashMap<>(); result.put("round", round); result.put("pid", android.os.Process.myPid());
        result.put("counts", Map.of("credentials", 10000, "bookmarks", 2000, "history", 5000, "searchQueries", 500, "tabs", 12));
        result.put("memoryAfterSeed", memory());
        click("[data-testid=open-credentials]");
        await(chrome, "document.querySelectorAll('.credentials-panel .collection-item').length===60 && document.querySelector('[data-testid=credential-more]')?.textContent.includes('9940')");
        List<Map<String,Object>> samples = credentialInputs(); result.put("inputSamples", samples);
        screenshot("performance-r" + round + "-credentials", chrome, false);
        click("[data-testid=panel-back]");
        for (int i = 1; i <= 3; i++) {
            MainActivity.Tab tab = seeded.get(i); bind(tab);
            invoke("switchTab", SafeHttp.JSON.toJson(Map.of("id", tab.id)));
            await(tab.view, "document.querySelectorAll('article').length===2400 && document.readyState==='complete'");
            visible(tab, i);
        }
        MainActivity.Tab current = seeded.get(3);
        ViewGroup root = (ViewGroup)field(activity, "root"); int originalWidth = root.getLayoutParams().width;
        float density = activity.getResources().getDisplayMetrics().density;
        int fullWidth = Math.round(root.getWidth() / density);
        List<Map<String,Object>> layouts = new ArrayList<>();
        try {
            for (int width : new int[]{fullWidth, 632, 390}) {
                require(width <= fullWidth, "fixture width fits real display");
                main(() -> { ViewGroup.LayoutParams params = root.getLayoutParams(); params.width = Math.round(width * density); root.setLayoutParams(params); });
                SystemClock.sleep(300);
                visible(current, 3);
                await(current.view, "document.documentElement.scrollWidth<=innerWidth+1 && innerWidth>250");
                int frame = SafeHttp.JSON.fromJson(evaluate(current.view, "framesDrawn"), Integer.class);
                for (double ratio : new double[]{0, .5, 1}) {
                    evaluate(current.view, "scrollTo(0,(document.documentElement.scrollHeight-innerHeight)*" + ratio + ");true");
                    await(current.view, "Math.abs(scrollY-(document.documentElement.scrollHeight-innerHeight)*" + ratio + ")<3");
                }
                double y = SafeHttp.JSON.fromJson(evaluate(current.view, "scrollY"), Double.class);
                invoke("switchTab", SafeHttp.JSON.toJson(Map.of("id", seeded.get(2).id)));
                visible(seeded.get(2), 3);
                invoke("switchTab", SafeHttp.JSON.toJson(Map.of("id", current.id)));
                visible(current, 3);
                await(current.view, "Math.abs(scrollY-" + y + ")<3 && framesDrawn>" + frame);
                screenshot("performance-r" + round + "-page-" + (width == fullWidth ? "wide" : width), current.view, true);
                JsonObject layout = SafeHttp.JSON.fromJson(evaluate(current.view, "({width:innerWidth,height:innerHeight,scrollY,frames:framesDrawn,overflow:document.documentElement.scrollWidth>innerWidth})"), JsonObject.class);
                layout.addProperty("requestedWidthDip", width); layout.addProperty("scrollRetained", true); layouts.add(SafeHttp.JSON.fromJson(layout, Map.class));
            }
        } finally {
            main(() -> { ViewGroup.LayoutParams params = root.getLayoutParams(); params.width = originalWidth; root.setLayoutParams(params); });
        }
        result.put("layouts", layouts); result.put("memoryAfterPages", memory());
        invoke("switchTab", SafeHttp.JSON.toJson(Map.of("id", seeded.get(0).id)));
        String stored = hash(List.of(rows("bookmarks"), rows("history"), rows("searchQueries"), CredentialVault.publicList(rows("credentials"))));
        android.content.SharedPreferences prefs = (android.content.SharedPreferences)field(activity, "preferences");
        require(prefs.edit().putString("performanceExpectedHash", stored).putInt("performanceRound", round).commit(), "persist own cold-start marker");
        require(!prefs.getString("credentialVault", "").contains("synthetic-secret"), "real Keystore ciphertext");
        result.put("inputBoundary", "Owned InputConnection commit to WebView visual-state callback; includes test bridge scheduling, not physical key-to-photon latency. DOM event to two animation frames also recorded.");
        result.put("memoryBoundary", "App process only; renderer excluded. Short samples do not establish leak, power or long-term budgets.");
        result.put("lazyTabs", true); result.put("pagePixels", true); result.put("coldExpectedHash", stored);
        json(stage + ".json", result);
    }
    private List<MainActivity.Tab> seed(int round) throws Exception {
        List<Map<String,Object>> accounts = new ArrayList<>(); long now = 1800000000000L;
        for (int i = 0; i < 10000; i++) {
            String n = String.format(Locale.ROOT, "%05d", i);
            accounts.add(new LinkedHashMap<>(Map.of("id", "perf-" + n, "url", "https://site" + i + ".example/login", "label", "Account " + n,
                "username", "user" + n, "password", "synthetic-secret", "note", "Performance fixture", "updated", now - i)));
        }
        List<MainActivity.Tab> seeded = new ArrayList<>();
        main(() -> {
            call("persistCredentials", new Class<?>[]{List.class}, accounts); rows("credentials").clear(); rows("credentials").addAll(accounts);
            set(activity, "credentialRevision", ((Long)field(activity, "credentialRevision")) + 1);
            for (String key : List.of("bookmarks", "history", "searchQueries")) rows(key).clear();
            for (int i = 0; i < 5000; i++) {
                Map<String,Object> row = BrowserLibrary.record("https://history" + i + ".example/", "History " + i, now - i, ""); row.put("visits", i % 9 + 1); rows("history").add(row);
                if (i < 2000) rows("bookmarks").add(BrowserLibrary.record("https://bookmark" + i + ".example/", "Bookmark " + i, now - i, ""));
                if (i < 500) rows("searchQueries").add(new LinkedHashMap<>(Map.of("text", "synthetic query " + i, "time", now - i)));
            }
            for (String key : List.of("bookmarkRevision", "historyRevision", "searchQueryRevision")) set(activity, key, ((Long)field(activity, key)) + 1);
            for (MainActivity.Tab tab : new ArrayList<>(tabs())) call("disposePage", new Class<?>[]{MainActivity.Tab.class}, tab);
            tabs().clear();
            for (int i = 0; i < 12; i++) {
                MainActivity.Tab tab = new MainActivity.Tab(); if (i > 0) { tab.url = "https://" + HOST + "/r" + round + "/page-" + i; tab.title = "Saved " + i; }
                tabs().add(tab); seeded.add(tab);
            }
            set(activity, "activeId", seeded.get(0).id); call("saveLocal", new Class<?>[0]); call("saveSession", new Class<?>[0]); activity.changed();
        });
        await(chrome, "!!document.querySelector('[data-testid=start-page]')"); return seeded;
    }
    void launch(String stage) throws Exception {
        require(BuildConfig.DEBUG && BuildConfig.APPLICATION_ID.equals("cn.czzu.mica.dev"), "isolated startup performance only");
        require(List.of("launch-round-1", "launch-round-2", "launch-cold", "launch-profiled").contains(stage), "known launch stage");
        android.content.SharedPreferences prefs = (android.content.SharedPreferences)field(activity, "preferences");
        boolean seed = stage.startsWith("launch-round-");
        int round = seed ? Integer.parseInt(stage.substring(stage.length() - 1)) : prefs.getInt("performanceRound", 0);
        require(round == 1 || round == 2, "known launch round");
        if (seed) {
            require(round == 1 ? rows("credentials").isEmpty() : rows("credentials").size() == 10000, "fresh or owned launch fixture");
            if (round == 2) require(hash(List.of(rows("bookmarks"), rows("history"), rows("searchQueries"), CredentialVault.publicList(rows("credentials"))))
                .equals(prefs.getString("performanceExpectedHash", "")), "own prior launch fixture unchanged");
            seed(round);
            String expected = hash(List.of(rows("bookmarks"), rows("history"), rows("searchQueries"), CredentialVault.publicList(rows("credentials"))));
            require(prefs.edit().putString("performanceExpectedHash", expected).putInt("performanceRound", round).commit(), "persist own launch marker");
        }
        require(rows("credentials").size() == 10000 && rows("bookmarks").size() == 2000 && rows("history").size() == 5000 && rows("searchQueries").size() == 500, "launch fixture fully restored");
        require(tabs().size() == 12 && tabs().stream().allMatch(t -> t.view == null && !t.loaded), "launch pages remain lazy");
        require(!((Boolean)field(activity, "credentialsLocked")) && "synthetic-secret".equals(rows("credentials").get(9999).get("password")), "launch uses actual Keystore decrypt");
        String expected = prefs.getString("performanceExpectedHash", "");
        require(expected.equals(hash(List.of(rows("bookmarks"), rows("history"), rows("searchQueries"), CredentialVault.publicList(rows("credentials"))))), "launch retains complete content, order and visits");
        require(!prefs.getString("credentialVault", "").contains("synthetic-secret"), "launch fixture encrypted on disk");
        AdBlock filter = (AdBlock)field(activity, "adFilter");
        require((Integer)filter.snapshot().get("builtIn") > 10000 && filter.blocks("site.example", "cdn.doubleclick.net", false, "")
            && !filter.blocks("site.example", "doubleclick.net", true, ""), "launch built-in filtering available before browsing");
        AdBlock allowed = filter.updated(SafeHttp.JSON.fromJson("{\"enabled\":true,\"custom\":[\"custom.example\"],\"allow\":[\"site.example\"]}", JsonObject.class));
        require(!allowed.blocks("site.example", "doubleclick.net", false, "") && allowed.blocks("other.example", "custom.example", false, "")
            && filter.blocks("site.example", "doubleclick.net", false, "") && !filter.blocks("other.example", "custom.example", false, ""), "launch filtering snapshots isolated");
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("stage", stage); result.put("round", round); result.put("pid", android.os.Process.myPid());
        result.put("counts", Map.of("credentials", 10000, "bookmarks", 2000, "history", 5000, "searchQueries", 500, "tabs", 12));
        result.put("startup", ((MicaInstrumentation)test).vaultStartupTiming());
        result.put("startupHasLargeVault", !seed); result.put("profiled", stage.equals("launch-profiled"));
        result.put("stackProfile", ((MicaInstrumentation)test).startupSamples());
        result.put("coldExpectedHash", expected); result.put("lazyTabs", true);
        result.put("adBlockValidated", true); result.put("builtInRules", filter.snapshot().get("builtIn"));
        result.put("boundary", "Actual Activity onCreate wall and thread CPU; launch-to-trusted-UI includes test polling, not physical input or screen photons. Profiled and unprofiled launches are separate; samples are not exact phase timings.");
        json(stage + ".json", result);
        Bundle status = new Bundle(); status.putString("stream", "MICA_ANDROID_LAUNCH_OK round=" + round + " pid=" + android.os.Process.myPid() + " profiled=" + stage.equals("launch-profiled") + "\n"); test.sendStatus(0, status);
    }
    void vault(String stage) throws Exception {
        require(BuildConfig.DEBUG && BuildConfig.APPLICATION_ID.equals("cn.czzu.mica.dev"), "isolated vault performance only");
        require(List.of("vault-round-1", "vault-round-2", "vault-cold").contains(stage), "known vault stage");
        android.content.SharedPreferences prefs = (android.content.SharedPreferences)field(activity, "preferences");
        boolean cold = stage.equals("vault-cold");
        int round = cold ? prefs.getInt("performanceRound", 0) : stage.endsWith("1") ? 1 : 2;
        if (!cold) {
            require(round == 1 ? rows("credentials").isEmpty() : rows("credentials").size() == 10000, "fresh or owned vault round");
            if (round == 2) require(hash(List.of(rows("bookmarks"), rows("history"), rows("searchQueries"), CredentialVault.publicList(rows("credentials")))).equals(prefs.getString("performanceExpectedHash", "")), "owned prior round unchanged");
            seed(round);
            String expected = hash(List.of(rows("bookmarks"), rows("history"), rows("searchQueries"), CredentialVault.publicList(rows("credentials"))));
            require(prefs.edit().putString("performanceExpectedHash", expected).putInt("performanceRound", round).commit(), "own round marker");
        }
        require(round == 1 || round == 2, "known persisted round");
        require(rows("credentials").size() == 10000 && rows("bookmarks").size() == 2000 && rows("history").size() == 5000 && rows("searchQueries").size() == 500, "large fixture restored");
        require(tabs().size() == 12 && tabs().stream().allMatch(t -> t.view == null && !t.loaded), "all saved pages remain lazy");
        require("synthetic-secret".equals(rows("credentials").get(9999).get("password")), "actual Keystore decrypt");
        String expected = prefs.getString("performanceExpectedHash", "");
        require(expected.equals(hash(List.of(rows("bookmarks"), rows("history"), rows("searchQueries"), CredentialVault.publicList(rows("credentials"))))), "all data and ordering preserved before measurements");
        Map<String,Object> result = new LinkedHashMap<>(); result.put("stage", stage); result.put("round", round); result.put("pid", android.os.Process.myPid());
        result.put("counts", Map.of("credentials", 10000, "bookmarks", 2000, "history", 5000, "searchQueries", 500, "tabs", 12));
        result.put("startup", ((MicaInstrumentation)test).vaultStartupTiming()); result.put("startupHasLargeVault", cold);
        result.put("firstOpen", firstVaultOpen());
        screenshot("vault-r" + round + (cold ? "-cold" : "-first") + "-credentials", chrome, false);
        click("[data-testid=panel-back]");
        List<Map<String,Object>> snapshots = new ArrayList<>(), projections = new ArrayList<>(), reloads = new ArrayList<>(), parses = new ArrayList<>();
        for (int i = 0; i < 30; i++) snapshots.add(timed(() -> {
            @SuppressWarnings("unchecked") Map<String,Object> snapshot = (Map<String,Object>)call("buildSnapshot", new Class<?>[]{boolean.class}, true);
            @SuppressWarnings("unchecked") List<Map<String,Object>> summaries = (List<Map<String,Object>>)snapshot.get("credentials");
            require(summaries.size() == 10000 && summaries.get(9999).get("host").equals("site9999.example") && !summaries.get(0).containsKey("password"), "complete safe snapshot");
        }));
        for (int i = 0; i < 5; i++) projections.add(timed(() -> require(CredentialVault.publicList(rows("credentials")).size() == 10000, "raw projection control")));
        result.put("stateReadComponents", stateReadComponents(prefs, parses));
        result.put("stateReadBoundary", "Isolated warm main-thread replays of loadState read steps; not cold disk IO. Phases do not add up to Activity startup. No decrypted bytes or rows are written to evidence.");
        for (int i = 0; i < 3; i++) reloads.add(timed(() -> {
            for (String name : List.of("credentials", "bookmarks", "history", "searchQueries")) rows(name).clear();
            call("loadState", new Class<?>[0]);
            require(rows("credentials").size() == 10000 && !((Boolean)field(activity, "credentialsLocked")), "complete real vault reload");
        }));
        require(expected.equals(hash(List.of(rows("bookmarks"), rows("history"), rows("searchQueries"), CredentialVault.publicList(rows("credentials"))))), "timed reads preserve exact fixture");
        require(!prefs.getString("credentialVault", "").contains("synthetic-secret"), "only encrypted vault persisted");
        result.put("snapshotSamples", snapshots); result.put("rawProjectionSamples", projections); result.put("stateReloadSamples", reloads); result.put("credentialParseSamples", parses);
        result.put("coldExpectedHash", expected); result.put("memory", memory()); result.put("lazyTabs", true);
        result.put("boundary", "Main-thread wall and thread CPU only; snapshot excludes serialization/IPC/paint. Reload replays loadState with cached preferences, not cold disk IO. Startup includes Activity/WebView initialization. First-open follows trusted chrome reload and includes test bridge scheduling, not physical input latency.");
        json(stage + ".json", result);
        Bundle status = new Bundle(); status.putString("stream", "MICA_ANDROID_VAULT_OK round=" + round + " pid=" + android.os.Process.myPid() + " cold=" + cold + "\n"); test.sendStatus(0, status);
    }
    private List<Map<String,Object>> stateReadComponents(android.content.SharedPreferences prefs, List<Map<String,Object>> parses) throws Exception {
        List<Map<String,Object>> samples = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Map<String,Object> phases = new LinkedHashMap<>();
            List<Map<String,Object>> savedBookmarks = new ArrayList<>(), savedHistory = new ArrayList<>();
            phases.put("bookmarks", timed(() -> call("readRecords", new Class<?>[]{String.class, List.class, int.class}, "bookmarks", savedBookmarks, 2000)));
            phases.put("history", timed(() -> call("readRecords", new Class<?>[]{String.class, List.class, int.class}, "history", savedHistory, 5000)));
            AtomicReference<List<Map<String,Object>>> queries = new AtomicReference<>();
            phases.put("searchQueries", timed(() -> queries.set(BrowserLibrary.normalizeQueries(SafeHttp.JSON.fromJson(prefs.getString("searchQueries", "[]"), JsonArray.class)))));
            AtomicReference<javax.crypto.SecretKey> key = new AtomicReference<>();
            phases.put("vaultKey", timed(() -> { key.set(CredentialVault.openKey()); require(key.get() != null, "real existing Keystore key"); }));
            AtomicReference<byte[]> plain = new AtomicReference<>();
            phases.put("vaultDecrypt", timed(() -> {
                try { plain.set(CredentialVault.decrypt(prefs.getString("credentialVault", ""), key.get())); }
                catch (Exception error) { throw new IllegalStateException("synthetic vault decrypt", error); }
            }));
            AtomicReference<JsonArray> parsed = new AtomicReference<>();
            phases.put("vaultJson", timed(() -> parsed.set(SafeHttp.JSON.fromJson(new String(plain.get(), StandardCharsets.UTF_8), JsonArray.class))));
            AtomicReference<List<Map<String,Object>>> accounts = new AtomicReference<>();
            Map<String,Object> validation = timed(() -> { accounts.set(CredentialVault.parse(parsed.get())); require(accounts.get().size() == 10000, "raw credential validation control"); });
            phases.put("credentialValidation", validation); parses.add(validation);
            require(hash(List.of(savedBookmarks, savedHistory, queries.get(), CredentialVault.publicList(accounts.get())))
                .equals(prefs.getString("performanceExpectedHash", "")), "component reads preserve exact fixture");
            samples.add(phases);
        }
        return samples;
    }
    private Map<String,Object> timed(Runnable action) {
        AtomicReference<Map<String,Object>> sample = new AtomicReference<>();
        main(() -> {
            long wall = SystemClock.elapsedRealtimeNanos(), cpu = android.os.Debug.threadCpuTimeNanos();
            action.run();
            sample.set(Map.of("wallMs", (SystemClock.elapsedRealtimeNanos() - wall) / 1000000.0, "cpuMs", (android.os.Debug.threadCpuTimeNanos() - cpu) / 1000000.0));
        });
        return sample.get();
    }
    private JsonObject firstVaultOpen() throws Exception {
        InputProbe probe = new InputProbe(); probe.token = "first-open"; probe.done = new CountDownLatch(1);
        main(() -> { chrome.addJavascriptInterface(probe, "MicaPerformance"); chrome.reload(); });
        await(chrome, "typeof MicaPerformance==='object' && !!document.querySelector('[data-testid=open-credentials]')");
        await(chrome, "document.querySelector('[data-testid=tab-count]')?.textContent==='12'");
        String script = "(()=>{const start=performance.now();document.querySelector('[data-testid=open-credentials]').click();function check(){const rows=document.querySelectorAll('.credentials-panel .collection-item');if(rows.length!==60||!document.querySelector('[data-testid=credential-more]')?.textContent.includes('9940')){requestAnimationFrame(check);return}requestAnimationFrame(()=>requestAnimationFrame(()=>MicaPerformance.complete('first-open',JSON.stringify({domClickToTwoFramesMs:performance.now()-start,rows:rows.length}))))}requestAnimationFrame(check);return true})()";
        try {
            main(() -> { probe.started = SystemClock.elapsedRealtimeNanos(); chrome.evaluateJavascript(script, null); });
            boolean finished = probe.done.await(15, TimeUnit.SECONDS) && probe.result != null;
            require(finished, "first open correct rows and visual callback; counts=" + evaluate(chrome, "JSON.stringify({rows:document.querySelectorAll('.credentials-panel .collection-item').length,panel:!!document.querySelector('.credentials-panel'),more:!!document.querySelector('[data-testid=credential-more]')})"));
            return probe.result;
        } finally { main(() -> chrome.removeJavascriptInterface("MicaPerformance")); }
    }
    private void bind(MainActivity.Tab tab) {
        StringBuilder body = new StringBuilder("<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'><title>Long page</title><style>*{box-sizing:border-box}body{margin:0;font:16px sans-serif;background:#eef3f0;color:#26372f}header{position:sticky;top:0;background:#17624d;color:white;padding:12px}canvas{display:block;width:100%;height:100px}main{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(250px,100%),1fr));gap:12px;padding:16px}article{border:1px solid #84998c;padding:16px;min-width:0}p{overflow-wrap:anywhere}</style><header>Long page fixture<canvas width=800 height=100></canvas></header><main>");
        for (int i = 0; i < 2400; i++) body.append("<article><h2>Record ").append(i).append("</h2><p>Responsive content for scrolling.</p><ul><li>Alpha</li><li>Beta</li></ul></article>");
        body.append("</main><script>window.framesDrawn=0;function draw(){const c=document.querySelector('canvas').getContext('2d');c.fillStyle='#dc6173';c.fillRect(0,0,800,100);c.fillStyle='#17624d';c.fillRect((framesDrawn++*5)%760,10,40,80);requestAnimationFrame(draw)}draw()</script>");
        byte[] html = body.toString().getBytes(StandardCharsets.UTF_8);
        main(() -> {
            call("attach", new Class<?>[]{MainActivity.Tab.class}, tab); WebViewClient original = tab.view.getWebViewClient();
            tab.view.setWebViewClient(new WebViewClient() {
                @Override public WebResourceResponse shouldInterceptRequest(WebView web, WebResourceRequest request) {
                    return new WebResourceResponse("text/html", "UTF-8", new ByteArrayInputStream(HOST.equals(request.getUrl().getHost()) ? html : new byte[0]));
                }
                @Override public void onPageStarted(WebView web, String url, Bitmap icon) { original.onPageStarted(web, url, icon); }
                @Override public void onPageFinished(WebView web, String url) { original.onPageFinished(web, url); }
            });
        });
    }
    public final class InputProbe {
        volatile String token; volatile long started; volatile CountDownLatch done;
        volatile JsonObject result;
        @JavascriptInterface public void complete(String id, String json) {
            if (!id.equals(token) || done == null || done.getCount() == 0) return;
            JsonObject row = SafeHttp.JSON.fromJson(json, JsonObject.class);
            activity.runOnUiThread(() -> chrome.postVisualStateCallback(1, new WebView.VisualStateCallback() {
                @Override public void onComplete(long requestId) {
                    if (!id.equals(token)) return;
                    row.addProperty("nativeCommitToVisualMs", (SystemClock.elapsedRealtimeNanos() - started) / 1000000.0); result = row; done.countDown();
                }
            }));
        }
    }
    private List<Map<String,Object>> credentialInputs() throws Exception {
        InputProbe probe = new InputProbe(); main(() -> chrome.addJavascriptInterface(probe, "MicaPerformance"));
        // Javascript interfaces become available on the next load. Install only on this trusted test UI.
        main(chrome::reload); await(chrome, "typeof MicaPerformance==='object' && !!document.querySelector('[data-testid=start-page]')");
        click("[data-testid=open-credentials]");
        await(chrome, "document.querySelectorAll('.credentials-panel .collection-item').length===60");
        List<Map<String,Object>> samples = new ArrayList<>();
        String[] queries = {"user09999", "site99.example", "missing-value", "user00001", "Account", "user05000"};
        try {
            for (int i = 0; i < 30; i++) {
                String query = queries[i % queries.length], token = Integer.toString(i);
                int count = query.equals("missing-value") ? 0 : query.equals("Account") ? 60 : 1;
                String first = query.equals("user09999") ? "Account 09999" : query.equals("site99.example") ? "Account 00099"
                    : query.equals("user00001") ? "Account 00001" : query.equals("Account") ? "Account 00000" : "Account 05000";
                probe.token = token; probe.done = new CountDownLatch(1); probe.result = null;
                main(() -> { require(activity.hasWindowFocus(), "owned Activity must retain focus for input"); chrome.requestFocus(); });
                String program = "(()=>{const input=document.querySelector('[data-testid=credential-search]');input.focus();input.select();input.addEventListener('input',()=>{const start=performance.now();function check(){const rows=[...document.querySelectorAll('.credentials-panel .collection-item')];if(input.value!==" + SafeHttp.JSON.toJson(query) + "||rows.length!==" + count
                    + (count > 0 ? "||rows[0]?.querySelector('strong')?.textContent!==" + SafeHttp.JSON.toJson(first) : "")
                    + "){requestAnimationFrame(check);return}requestAnimationFrame(()=>requestAnimationFrame(()=>MicaPerformance.complete(" + SafeHttp.JSON.toJson(token) + ",JSON.stringify({domEventToTwoFramesMs:performance.now()-start,rows:rows.length,query:" + SafeHttp.JSON.toJson(query) + "}))))}requestAnimationFrame(check)},{once:true});return true})()";
                evaluate(chrome, program);
                AtomicReference<InputConnection> connection = new AtomicReference<>();
                long inputDeadline = SystemClock.elapsedRealtime() + 5000;
                do {
                    main(() -> {
                        require(activity.hasWindowFocus() && chrome.hasFocus(), "only owned focused input may receive text");
                        connection.set(chrome.onCreateInputConnection(new EditorInfo()));
                    });
                    if (connection.get() != null) break;
                    SystemClock.sleep(20);
                } while (SystemClock.elapsedRealtime() < inputDeadline);
                require(connection.get() != null, "owned WebView input connection became ready");
                int previousLength = i == 0 ? 0 : queries[(i - 1) % queries.length].length();
                main(() -> require(connection.get().setSelection(0, previousLength), "owned input selection"));
                await(chrome, "document.querySelector('[data-testid=credential-search]')===document.activeElement && document.activeElement.selectionStart===0 && document.activeElement.selectionEnd===" + previousLength);
                main(() -> {
                    require(activity.hasWindowFocus() && chrome.hasFocus(), "owned input still focused");
                    probe.started = SystemClock.elapsedRealtimeNanos(); require(connection.get().commitText(query, 1), "native text commit");
                });
                require(probe.done.await(12, TimeUnit.SECONDS) && probe.result != null, "matching search result and visual callback");
                require(probe.result.get("rows").getAsInt() == count, "correct native-input search result");
                samples.add(SafeHttp.JSON.fromJson(probe.result, Map.class));
            }
        } finally { main(() -> chrome.removeJavascriptInterface("MicaPerformance")); }
        return samples;
    }
    private void screenshot(String name, View target, boolean page) throws Exception {
        CountDownLatch done = new CountDownLatch(1); AtomicReference<Bitmap> captured = new AtomicReference<>();
        main(() -> {
            require(activity.hasWindowFocus() && target.isShown(), "only owned visible surface may be captured");
            int[] location = new int[2]; target.getLocationInWindow(location);
            android.graphics.Rect bounds = new android.graphics.Rect(location[0], location[1], location[0] + target.getWidth(), location[1] + target.getHeight());
            Bitmap bitmap = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888);
            android.view.PixelCopy.request(activity.getWindow(), bounds, bitmap, status -> { if (status == android.view.PixelCopy.SUCCESS) captured.set(bitmap); else bitmap.recycle(); done.countDown(); }, new android.os.Handler(android.os.Looper.getMainLooper()));
        });
        require(done.await(6, TimeUnit.SECONDS) && captured.get() != null, "owned surface capture"); Bitmap image = captured.get();
        try {
            int pink = 0, green = 0, changed = 0, base = image.getPixel(0, 0);
            for (int y = 0; y < image.getHeight(); y += 4) for (int x = 0; x < image.getWidth(); x += 4) {
                int color = image.getPixel(x, y); if (color != base) changed++;
                if ((color & 0xffffff) == 0xdc6173) pink++; if ((color & 0xffffff) == 0x17624d) green++;
            }
            require(changed > 100 && (!page || pink > 200 && green > 200), "nonblank pixels and native page fixture colors");
            try (FileOutputStream out = new FileOutputStream(file(name + ".png"))) { image.compress(Bitmap.CompressFormat.PNG, 100, out); }
        } finally { image.recycle(); }
    }
    private void cold() throws Exception {
        require(rows("credentials").size() == 10000 && rows("bookmarks").size() == 2000 && rows("history").size() == 5000 && rows("searchQueries").size() == 500, "large libraries restored");
        require(tabs().size() == 12 && tabs().stream().allMatch(t -> t.view == null && !t.loaded), "cold home preserves lazy pages");
        require("synthetic-secret".equals(rows("credentials").get(9999).get("password")), "real Keystore decrypts full synthetic vault");
        String actual = hash(List.of(rows("bookmarks"), rows("history"), rows("searchQueries"), CredentialVault.publicList(rows("credentials"))));
        android.content.SharedPreferences prefs = (android.content.SharedPreferences)field(activity, "preferences");
        require(actual.equals(prefs.getString("performanceExpectedHash", "")), "cold collection order and visit counts unchanged");
        click("[data-testid=open-credentials]");
        await(chrome, "document.querySelectorAll('.credentials-panel .collection-item').length===60 && document.querySelector('[data-testid=credential-more]')?.textContent.includes('9940')");
        Bundle status = new Bundle(); status.putString("stream", "MICA_ANDROID_PERFORMANCE_COLD_OK round=" + prefs.getInt("performanceRound", 0) + " pid=" + android.os.Process.myPid() + " credentials=10000 tabs=12\n"); test.sendStatus(0, status);
    }
}
