package cn.czzu.mica;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebView;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Self-contained on-device smoke checks; does not grant web permissions or expose a production test endpoint. */
public final class MicaInstrumentation extends Instrumentation {
    private MainActivity activity;
    private WebView chrome;
    private String liveSubscription;
    private boolean liveRequested;
    private String liveStep = "bootstrap";
    private final StringBuilder log = new StringBuilder();
    @Override public void onCreate(Bundle arguments) {
        liveRequested = arguments != null && arguments.containsKey("liveSubscription");
        liveSubscription = liveRequested ? arguments.getString("liveSubscription") : null;
        if (arguments != null) arguments.remove("liveSubscription");
        super.onCreate(arguments); start();
    }
    @Override public void onStart() { new Thread(this::runSmoke,"mica-device-smoke").start(); }
    private void runSmoke() {
        Bundle result = new Bundle();
        try {
            note("DEVICE_SMOKE_START");
            Intent intent = new Intent(getTargetContext(),MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            activity = (MainActivity) startActivitySync(intent); waitForIdleSync(); note("ACTIVITY_RESUMED");
            runOnMainSync(() -> { ViewGroup content = activity.findViewById(android.R.id.content); ViewGroup root = (ViewGroup) content.getChildAt(0); for (int i=0;i<root.getChildCount();i++) if (root.getChildAt(i) instanceof WebView) { WebView candidate = (WebView)root.getChildAt(i); if (candidate.getUrl()!=null&&candidate.getUrl().startsWith("https://appassets.androidplatform.net/")) chrome=candidate; } });
            if (android.os.Build.VERSION.SDK_INT>=33) getUiAutomation().grantRuntimePermission(getTargetContext().getPackageName(),android.Manifest.permission.POST_NOTIFICATIONS);
            await("trusted UI ready", "typeof window.mica==='object'&&document.querySelector('.app')!==null", 25000);
            JsonElement initial = invoke("snapshot","{}"); require(initial.isJsonObject(),"snapshot returns complete object");
            JsonObject state = initial.getAsJsonObject(); require(state.getAsJsonArray("tabs").size() >= 1 && state.get("platform").getAsString().equals("android"),"valid Android initial state");
            note("SNAPSHOT_OK tabs=" + state.getAsJsonArray("tabs").size() + " coreAvailable=" + state.getAsJsonObject("proxy").get("coreAvailable"));
            if (liveRequested) {
                runLiveProxy(state);
                note("MICA_DEVICE_LIVE_PROXY_OK"); result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            invoke("navigate","{\"input\":\"mica://newtab\"}");
            await("home UI","document.querySelector('.home-page')!==null",5000); screenshot("home");
            invoke("navigate","{\"input\":\"https://example.com/\"}");
            await("example.com native rendered page", "window.__lastNativeSnapshot&&window.__lastNativeSnapshot.tabs.some(t=>t.title==='Example Domain')",20000);
            // Snapshot is read through the real promise interface, not a fabricated preview.
            state = invoke("snapshot","{}").getAsJsonObject();
            String activeId = state.get("activeId").getAsString();
            WebView page = null;
            for (int attempt=0;attempt<30&&page==null;attempt++) { page=currentPage(); if(page==null) { CountDownLatch tick=new CountDownLatch(1);new Handler(Looper.getMainLooper()).postDelayed(tick::countDown,100);tick.await(1,TimeUnit.SECONDS); } }
            screenshot("website-before-check");
            if(page==null) { note("PAGE_STATE unavailable"); runOnMainSync(() -> { ViewGroup content=activity.findViewById(android.R.id.content);ViewGroup root=(ViewGroup)content.getChildAt(0);for(int i=0;i<root.getChildCount();i++){View child=root.getChildAt(i);note("VIEW "+i+" visibility="+child.getVisibility()+" size="+child.getWidth()+"x"+child.getHeight()+" position="+child.getX()+","+child.getY());} }); }
            require(page != null,"native website view attached");
            require(evaluate(page,"typeof window.MicaAndroid").equals("\"undefined\""),"untrusted website has no native bridge");
            require(evaluate(page,"document.body.innerText.length>50").equals("true"),"real website DOM rendered");
            require(onMainVisible(page),"native website visible over UI"); screenshot("website");
            invoke("viewport","{\"visible\":false,\"x\":0,\"y\":0,\"width\":300,\"height\":400,\"dpr\":1}"); require(!onMainVisible(page),"panel hides native website strictly");
            invoke("viewport","{\"visible\":\"true\",\"x\":0,\"y\":0,\"width\":300,\"height\":400,\"dpr\":1}"); require(!onMainVisible(page),"non-boolean visible does not reveal page");
            evaluate(chrome,"(()=>{const r=document.querySelector('#web-viewport').getBoundingClientRect();mica.invoke('viewport',{x:r.x,y:r.y,width:r.width,height:r.height,dpr:devicePixelRatio,visible:true})})()");
            awaitVisible(page);
            invoke("bookmark","{}"); state = invoke("snapshot","{}").getAsJsonObject(); require(state.getAsJsonArray("bookmarks").size()>0,"bookmarks persist in native snapshot");
            invoke("removeBookmark","{}");
            evaluate(page,"document.querySelector('a').click()");
            await("real hyperlink navigates", "window.__lastNativeSnapshot&&window.__lastNativeSnapshot.tabs.some(t=>t.url.includes('iana.org'))",18000);
            note("WEBVIEW_CLICK_OK");
            invoke("newTab","{}"); require(!onMainVisible(page),"home tab hides inactive page");
            invoke("switchTab","{\"id\":\"" + activeId + "\"}");
            reject("navigate","{\"input\":\"file:///sdcard/test.html\"}");
            reject("navigate","{\"input\":\"javascript:alert(1)\"}");
            reject("importProfile","{\"yaml\":\"proxies: &nodes []\\ncopy: *nodes\\n\"}");
            reject("importProfile","{\"url\":\"https://127.0.0.1/private\"}");
            reject("openRelease","{\"url\":\"https://example.com/untrusted.apk\"}");
            JsonElement profile = invoke("importProfile","{\"name\":\"On-device test\",\"yaml\":\"proxies:\\n  - name: Test node\\n    type: trojan\\n    server: example.com\\n    port: 443\\n    password: dummy-device-test\\n\"}");
            require(profile.isJsonObject(),"plain Clash nodes import");
            String profileId = profile.getAsJsonObject().get("id").getAsString();
            if (!state.getAsJsonObject("proxy").get("coreAvailable").getAsBoolean()) reject("connectProxy","{\"id\":\""+profileId+"\"}");
            else {
                invoke("connectProxy","{\"id\":\""+profileId+"\"}");
                JsonObject connected=invoke("snapshot","{}").getAsJsonObject(); require(connected.getAsJsonObject("proxy").get("enabled").getAsBoolean(),"real mihomo controller and WebView proxy startup");
                note("MIHOMO_PROCESS_AND_WEBVIEW_PROXY_OK (dummy node, outbound connectivity not asserted)");
                invoke("disconnectProxy","{}");
            }
            evaluate(chrome,"document.querySelector('[aria-label=\"连接与订阅\"]').click()");
            await("proxy panel","document.querySelector('.proxy-status')!==null",5000); screenshot("connection");
            evaluate(chrome,"document.querySelector('[aria-label=\"返回浏览\"]').click()");
            invoke("removeProfile","{\"id\":\""+profileId+"\"}"); note("SECURITY_BOUNDARIES_OK");
            String downloadId = invoke("download","{\"url\":\"https://example.com/\"}").getAsString();
            await("real HTTP file download", "window.__lastNativeSnapshot&&window.__lastNativeSnapshot.downloads.some(d=>d.id==='"+downloadId+"'&&d.status==='completed')",30000);
            note("DOWNLOAD_OK id="+downloadId);
            invoke("downloadAction","{\"id\":\""+downloadId+"\",\"command\":\"remove\"}");
            evaluate(chrome,"document.querySelector('[aria-label=\"偏好设置\"]').click()");
            await("settings update controls","document.querySelector('.update-row button')!==null",5000);
            // Click the real settings control and observe its native promise; do not fabricate update metadata.
            evaluate(chrome,"(()=>{window.__nativeUpdateCheck=null;const nativeInvoke=mica.invoke.bind(mica);mica.invoke=(action,payload)=>{const promise=nativeInvoke(action,payload);if(action==='checkUpdate')promise.then(value=>window.__nativeUpdateCheck={ok:true,value},error=>window.__nativeUpdateCheck={ok:false,error:error.message});return promise};const button=document.querySelector('.update-row button');button.scrollIntoView({block:'center'});button.click();return true})()");
            await("real stable channel update response","window.__nativeUpdateCheck!==null",60000);
            JsonObject updateReply = SafeHttp.JSON.fromJson(evaluate(chrome,"window.__nativeUpdateCheck"),JsonObject.class);
            require(updateReply.get("ok").getAsBoolean(),"real stable update request succeeds: "+updateReply);
            JsonObject update = updateReply.getAsJsonObject("value");
            require(!update.get("available").getAsBoolean(),"draft-only repository does not advertise an Android update");
            require("stable".equals(update.get("channel").getAsString()),"only stable latest channel is checked");
            require("https://github.com/smcloudcat/mica/releases".equals(update.get("url").getAsString()),"404 falls back to official release page");
            require(update.get("message").getAsString().contains("暂无公开正式版本"),"404 has explicit no-public-release status, not already-current status");
            require(update.get("notes").getAsString().isEmpty(),"status is separate from release notes");
            await("no release status rendered in settings","document.querySelector('.update-row p').textContent.includes('暂无公开正式版本')&&!document.querySelector('.update-banner')",5000);
            note("UPDATE_NO_PUBLIC_RELEASE_OK "+update); screenshot("settings-update-no-release");
            note("MICA_DEVICE_SMOKE_OK"); result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result);
        } catch (Throwable error) {
            note((liveRequested ? "MICA_DEVICE_LIVE_PROXY_FAILED stage=" + liveStep : "MICA_DEVICE_SMOKE_FAILED") + " errorType=" + errorKind(error));
            result.putString("stream",log.toString()); finish(Activity.RESULT_CANCELED,result);
        } finally { liveSubscription = null; }
    }

    /** Opt-in only. No subscription, node, controller response or trace body is ever sent to instrumentation output. */
    private void runLiveProxy(JsonObject initial) throws Exception {
        String originalTab = initial.get("activeId").getAsString(), testTab = null, profileId = null;
        JsonObject summary = null;
        List<String> testDownloads = new ArrayList<>();
        boolean attempted = false, passed = false;
        try {
            liveStep = "import";
            require(liveSubscription != null && !liveSubscription.isBlank(), "live subscription argument is required");
            require(!initial.getAsJsonObject("proxy").get("enabled").getAsBoolean(), "live test needs a disconnected application proxy");
            JsonObject payload = new JsonObject(); payload.addProperty("name", "Private subscription test"); payload.addProperty("url", liveSubscription);
            try { summary = liveInvoke("importProfile", payload.toString()).getAsJsonObject(); }
            catch (LiveBridgeFailure error) { liveStep = error.phase; throw error; }
            finally { payload.remove("url"); liveSubscription = null; }
            profileId = summary.get("id").getAsString(); require(testId(profileId), "live import returns a test profile id");
            JsonArray nodes = summary.getAsJsonArray("nodes"); int count = summary.get("count").getAsInt();
            require(nodes != null && count > 0 && nodes.size() == count, "live profile summary has nodes and count");
            note("LIVE_IMPORT_OK count=" + count + " excludedUnsafeTls=" + (summary.has("excludedUnsafeTls") ? summary.get("excludedUnsafeTls").getAsInt() : 0));
            liveStep = "start";
            require(initial.getAsJsonObject("proxy").get("coreAvailable").getAsBoolean(), "live proxy core is available");
            testTab = liveInvoke("newTab", "{}").getAsString(); require(testId(testTab), "live tab id is valid");
            liveInvoke("disconnectProxy", "{}");
            // Attach a fresh, disposable native page before disabling its cache. Never clear another tab's cache or history.
            JsonObject setup = new JsonObject(); setup.addProperty("input", "https://example.com/?mica_live_setup=" + UUID.randomUUID());
            liveInvoke("navigate", setup.toString());
            WebView fresh = awaitLivePage(); runOnMainSync(() -> fresh.getSettings().setCacheMode(WebSettings.LOAD_NO_CACHE));
            String baseline = null;
            liveStep = "baseline";
            try { baseline = liveTrace(null, null).ip; note("LIVE_BASELINE_OK"); }
            catch (Exception | AssertionError ignored) { note("LIVE_BASELINE_UNAVAILABLE"); }
            for (int index = 0; index < Math.min(3, count); index++) {
                String selected = nodes.get(index).getAsString(); LiveController controller = null;
                attempted = true;
                try {
                    liveStep = "start"; note("LIVE_ATTEMPT index=" + index + " stage=start");
                    JsonObject chosen = new JsonObject(); chosen.addProperty("profileId", profileId); chosen.addProperty("node", selected);
                    liveStep = "select"; liveInvoke("selectNode", chosen.toString());
                    liveStep = "connect"; chosen.addProperty("id", profileId); liveInvoke("connectProxy", chosen.toString()); chosen.remove("node");
                    liveStep = "connected-snapshot"; JsonObject connected = liveInvoke("snapshot", "{}").getAsJsonObject().getAsJsonObject("proxy");
                    require(connected.get("enabled").getAsBoolean() && profileId.equals(connected.get("profileId").getAsString()), "live application proxy is enabled for the test profile");
                    liveStep = "controller-init"; controller = new LiveController(activity);
                    liveStep = "controller-select"; controller.requireSelected(selected);
                    String type = controller.nodeType(selected); ControllerSample beforeWeb = controller.sample(selected);
                    liveStep = "https";
                    TraceReceipt page = liveTrace(controller, selected);
                    ControllerSample afterWeb = controller.awaitTraffic(beforeWeb, selected);
                    require(page.routed || afterWeb.routed, "live native WebView has a selected-node connection");
                    note("LIVE_WEBVIEW_OK index=" + index + " type=" + type + " selectorSelected=true trafficIncreased=true bridgeAbsent=true" + (baseline == null ? " baselineAvailable=false" : " baselineAvailable=true changed=" + !baseline.equals(page.ip)));
                    liveStep = "download";
                    ControllerSample beforeDownload = controller.sample(selected);
                    JsonObject download = new JsonObject(); download.addProperty("url", page.url);
                    String downloadId = liveInvoke("download", download.toString()).getAsString();
                    require(testId(downloadId), "live download id is valid"); testDownloads.add(downloadId);
                    JsonObject completed = awaitLiveDownload(downloadId, controller, selected);
                    File file = liveDownloadFile(completed.get("path").getAsString(), downloadId);
                    String downloadIp;
                    try (FileInputStream input = new FileInputStream(file)) { downloadIp = traceIp(SafeHttp.text(SafeHttp.limited(input, 65536))); }
                    require(page.ip.equals(downloadIp), "live file download and native WebView have the same outbound IP");
                    ControllerSample afterDownload = controller.awaitTraffic(beforeDownload, selected);
                    require(afterDownload.routed || controller.routeObserved, "live downloader has a selected-node connection");
                    controller.requireSelected(selected);
                    note("LIVE_DOWNLOAD_OK index=" + index + " type=" + type + " savedContentValid=true sameProxyIp=true selectorSelected=true trafficIncreased=true");
                    passed = true;
                } catch (Exception | AssertionError error) {
                    note("LIVE_ATTEMPT_FAILED index=" + index + " stage=" + liveStep + " errorType=" + errorKind(error));
                } finally {
                    if (controller != null) controller.close();
                    // A failed candidate is never left installed while the next candidate is tried.
                    liveInvoke("disconnectProxy", "{}");
                }
                if (passed) break;
            }
            require(attempted && passed, "no tested subscription node completed real WebView and download routing");
        } finally {
            liveSubscription = null; if (summary != null) summary.remove("nodes");
            boolean disconnected = false, profileRemoved = profileId == null, tabsRestored = testTab == null, downloadsRemoved = true, jsCleared = false;
            try { liveInvoke("disconnectProxy", "{}"); disconnected = !liveInvoke("snapshot", "{}").getAsJsonObject().getAsJsonObject("proxy").get("enabled").getAsBoolean(); }
            catch (Exception | AssertionError ignored) { }
            for (String id : testDownloads) {
                try { JsonObject remove = new JsonObject(); remove.addProperty("id", id); remove.addProperty("command", "remove"); liveInvoke("downloadAction", remove.toString()); }
                catch (Exception | AssertionError ignored) { downloadsRemoved = false; }
                try { if (!deleteLiveDownloadFiles(id)) downloadsRemoved = false; }
                catch (Exception | AssertionError ignored) { downloadsRemoved = false; }
            }
            if (profileId != null && testId(profileId)) {
                try { JsonObject remove = new JsonObject(); remove.addProperty("id", profileId); liveInvoke("removeProfile", remove.toString()); profileRemoved = true; }
                catch (Exception | AssertionError ignored) { }
            }
            if (testTab != null && testId(testTab)) {
                try {
                    JsonObject close = new JsonObject(); close.addProperty("id", testTab); liveInvoke("closeTab", close.toString());
                    JsonObject restore = new JsonObject(); restore.addProperty("id", originalTab); liveInvoke("switchTab", restore.toString()); tabsRestored = true;
                } catch (Exception | AssertionError ignored) { }
            }
            try { evaluate(chrome, "(()=>{delete window.__micaLiveReply;delete window.__nativeTest;delete window.__lastNativeSnapshot;return true})()"); jsCleared = true; }
            catch (Exception | AssertionError ignored) { }
            note("LIVE_CLEANUP disconnected=" + disconnected + " profileRemoved=" + profileRemoved + " testDownloadsRemoved=" + downloadsRemoved + " testTabClosed=" + tabsRestored + " temporaryJsCleared=" + jsCleared);
            if (!(disconnected && profileRemoved && downloadsRemoved && tabsRestored && jsCleared)) { liveStep = "cleanup"; throw new AssertionError("live cleanup did not finish"); }
        }
    }

    private static final class LiveBridgeFailure extends Exception {
        final String phase;
        LiveBridgeFailure(String phase) { super("live native operation failed"); this.phase = phase; }
    }
    private JsonElement liveInvoke(String action, String payload) throws Exception {
        try {
            // The URL exists only in this lexical payload long enough for the real bridge to serialize it.
            evaluate(chrome, "(()=>{window.__micaLiveReply=null;const action=" + SafeHttp.JSON.toJson(action) + ";const payload=" + payload + ";const request=mica.invoke(action,payload);if(action==='importProfile')payload.url='';request.then(value=>window.__micaLiveReply={ok:true,value},error=>{const message=error&&typeof error.message==='string'?error.message:'';const phase=action==='importProfile'?(/Clash|YAML|proxies|Base64|provider|节点|订阅需包含/.test(message)?'parse':'import'):'bridge';window.__micaLiveReply={ok:false,phase}});return true})()");
            await("live native operation", "window.__micaLiveReply!==null", 95000);
            JsonObject reply = SafeHttp.JSON.fromJson(evaluate(chrome, "window.__micaLiveReply"), JsonObject.class);
            if (!reply.get("ok").getAsBoolean()) throw new LiveBridgeFailure("parse".equals(reply.get("phase").getAsString()) ? "parse" : "import".equals(reply.get("phase").getAsString()) ? "import" : "bridge");
            JsonElement value = reply.get("value"); return value == null ? com.google.gson.JsonNull.INSTANCE : value;
        } finally { evaluate(chrome, "(()=>{window.__micaLiveReply=null;return true})()"); }
    }
    private WebView awaitLivePage() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < deadline) { WebView page = currentPage(); if (page != null) return page; liveTick(); }
        throw new AssertionError("live native page did not attach");
    }
    private TraceReceipt liveTrace(LiveController controller, String selected) throws Exception {
        String url = "https://www.cloudflare.com/cdn-cgi/trace?mica_live=" + UUID.randomUUID();
        JsonObject navigate = new JsonObject(); navigate.addProperty("input", url); liveInvoke("navigate", navigate.toString());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45); boolean routed = false;
        while (System.nanoTime() < deadline) {
            if (controller != null) routed |= controller.sample(selected).routed;
            JsonObject snapshot = liveInvoke("snapshot", "{}").getAsJsonObject(), tab = activeLiveTab(snapshot);
            WebView page = currentPage();
            if (page != null && url.equals(tab.get("url").getAsString()) && !tab.get("loading").getAsBoolean() && !tab.has("error") && !tab.get("title").getAsString().isBlank()) {
                AtomicBoolean nativeReady = new AtomicBoolean(); runOnMainSync(() -> nativeReady.set(url.equals(page.getUrl()) && page.getProgress() == 100));
                if (nativeReady.get()) {
                    String raw = evaluate(page, "(()=>{if(location.href!==" + SafeHttp.JSON.toJson(url) + "||document.readyState!=='complete'||!document.body)return null;return {url:location.href,title:document.title,body:document.body.innerText,bridge:typeof window.MicaAndroid}})()");
                    if (raw != null && !"null".equals(raw)) {
                        JsonObject document = SafeHttp.JSON.fromJson(raw, JsonObject.class);
                        require(url.equals(document.get("url").getAsString()), "live trace nonce and actual document URL agree");
                        require("undefined".equals(document.get("bridge").getAsString()), "live website cannot access the native bridge");
                        String title = document.get("title").getAsString();
                        require(title.isBlank() || tab.get("title").getAsString().equals(title.substring(0, Math.min(160, title.length()))), "live native and rendered page titles agree");
                        return new TraceReceipt(url, traceIp(document.get("body").getAsString()), routed);
                    }
                }
            }
            if (tab.has("error")) throw new AssertionError("live trace native navigation failed");
            liveTick();
        }
        throw new AssertionError("live trace did not complete");
    }
    private JsonObject activeLiveTab(JsonObject snapshot) {
        String active = snapshot.get("activeId").getAsString();
        for (JsonElement entry : snapshot.getAsJsonArray("tabs")) if (active.equals(entry.getAsJsonObject().get("id").getAsString())) return entry.getAsJsonObject();
        throw new AssertionError("live active tab is missing");
    }
    private JsonObject awaitLiveDownload(String id, LiveController controller, String selected) throws Exception {
        controller.routeObserved = false;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (System.nanoTime() < deadline) {
            controller.sample(selected);
            JsonObject snapshot = liveInvoke("snapshot", "{}").getAsJsonObject();
            for (JsonElement entry : snapshot.getAsJsonArray("downloads")) {
                JsonObject item = entry.getAsJsonObject(); if (!id.equals(item.get("id").getAsString())) continue;
                String status = item.get("status").getAsString();
                if ("completed".equals(status)) return item;
                if ("failed".equals(status) || "paused".equals(status)) throw new AssertionError("live trace download failed");
            }
            liveTick();
        }
        throw new AssertionError("live trace download timed out");
    }
    private static final class TraceReceipt {
        final String url, ip; final boolean routed;
        TraceReceipt(String url, String ip, boolean routed) { this.url = url; this.ip = ip; this.routed = routed; }
    }
    private String traceIp(String text) throws Exception {
        require(text != null && text.length() < 65536, "live trace is bounded");
        String ip = null, host = null;
        for (String line : text.split("\\r?\\n")) {
            if (line.startsWith("ip=")) { require(ip == null, "live trace has a single IP line"); ip = line.substring(3).trim(); }
            if (line.startsWith("h=")) { require(host == null, "live trace has a single host line"); host = line.substring(2).trim(); }
        }
        require("www.cloudflare.com".equals(host) && ip != null && (ip.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}") || ip.contains(":") && ip.matches("[0-9a-fA-F:]{2,45}")), "live trace contains valid host and numeric IP lines");
        InetAddress address = InetAddress.getByName(ip); require(SafeHttp.isPublic(address), "live trace IP is public"); return address.getHostAddress();
    }
    private File liveDownloadDirectory() { File external = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS); return external == null ? new File(activity.getFilesDir(), "downloads") : external; }
    private File liveDownloadFile(String path, String id) throws Exception {
        File file = new File(path).getCanonicalFile();
        require(testId(id) && file.getParentFile().equals(liveDownloadDirectory().getCanonicalFile()) && file.getName().startsWith(id + "-") && file.isFile(), "live download stays inside its own application file"); return file;
    }
    private boolean deleteLiveDownloadFiles(String id) throws Exception {
        require(testId(id), "live download cleanup id is valid"); File directory = liveDownloadDirectory().getCanonicalFile();
        File[] own = directory.listFiles(file -> file.getName().equals(id + ".part") || file.getName().startsWith(id + "-"));
        if (own == null) return !directory.exists(); boolean removed = true;
        for (File file : own) if (!file.getCanonicalFile().getParentFile().equals(directory) || !file.isFile() || !file.delete()) removed = false;
        return removed;
    }
    private static boolean testId(String value) { return value != null && value.matches("[a-f0-9-]{36}"); }
    private static String errorKind(Throwable error) {
        if (error == null) return "Unknown";
        StringBuilder label = new StringBuilder(error.getClass().getSimpleName());
        if (error instanceof ClassCastException || error instanceof AssertionError) {
            StackTraceElement[] frames = error.getStackTrace();
            for (int i = 0; i < Math.min(5, frames.length); i++) label.append(" at=").append(frames[i].getClassName()).append('.').append(frames[i].getMethodName()).append(':').append(frames[i].getLineNumber());
        }
        return label.toString();
    }
    private static void liveTick() throws InterruptedException { new CountDownLatch(1).await(100, TimeUnit.MILLISECONDS); }
    private static Object privateField(Object object, String name) throws Exception { Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(object); }
    private static final class ControllerSample {
        final long uploaded, downloaded; final boolean routed;
        ControllerSample(long uploaded, long downloaded, boolean routed) { this.uploaded = uploaded; this.downloaded = downloaded; this.routed = routed; }
    }
    /** Test APK only: authenticate against the production core's fixed loopback listener, never a supplied URL. */
    private final class LiveController implements AutoCloseable {
        private OkHttpClient client;
        private String secret;
        private final int port;
        boolean routeObserved;
        LiveController(MainActivity owner) throws Exception {
            Object proxy = privateField(owner, "proxy");
            client = new OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).followRedirects(false).connectTimeout(2, TimeUnit.SECONDS).readTimeout(3, TimeUnit.SECONDS).callTimeout(4, TimeUnit.SECONDS).build();
            port = (Integer) privateField(proxy, "controllerPort"); secret = (String) privateField(proxy, "secret");
            require(port > 0 && port <= 65535 && secret != null && !secret.isBlank(), "live controller is initialized");
        }
        private JsonObject read(String path) throws Exception {
            require("/proxies/Mica".equals(path) || "/proxies".equals(path) || "/connections".equals(path), "live controller path is fixed");
            Request request = new Request.Builder().url("http://127.0.0.1:" + port + path).header("Authorization", "Bearer " + secret).header("Cache-Control", "no-store").build();
            try (Response response = client.newCall(request).execute()) {
                require(response.isSuccessful() && response.body() != null, "live controller returned an authenticated response");
                return SafeHttp.JSON.fromJson(SafeHttp.text(SafeHttp.limited(response.body().byteStream(), 1024 * 1024)), JsonObject.class);
            }
        }
        void requireSelected(String selected) throws Exception { JsonObject group = read("/proxies/Mica"); require(group.has("now") && selected.equals(group.get("now").getAsString()) && group.has("all") && group.getAsJsonArray("all").size() == 1, "live selector contains and selects the candidate"); }
        String nodeType(String selected) {
            try {
                String value = read("/proxies").getAsJsonObject("proxies").getAsJsonObject(selected).get("type").getAsString().toLowerCase(Locale.ROOT);
                switch (value) { case "shadowsocks": return "ss"; case "vmess": case "vless": case "trojan": case "socks5": case "http": case "hysteria2": case "tuic": return value; default: return "unknown"; }
            } catch (Exception ignored) { return "unknown"; }
        }
        ControllerSample sample(String selected) throws Exception {
            JsonObject data = read("/connections"); long uploaded = data.get("uploadTotal").getAsLong(), downloaded = data.get("downloadTotal").getAsLong();
            require(uploaded >= 0 && downloaded >= 0, "live controller traffic totals are valid"); boolean routed = false;
            JsonElement rawConnections = data.get("connections");
            JsonArray connections = rawConnections != null && rawConnections.isJsonArray() ? rawConnections.getAsJsonArray() : null;
            if (connections != null) for (JsonElement entry : connections) {
                JsonObject connection = entry.getAsJsonObject(), metadata = connection.getAsJsonObject("metadata");
                if (metadata == null || !metadata.has("host") || !"www.cloudflare.com".equalsIgnoreCase(metadata.get("host").getAsString())) continue;
                JsonArray chains = connection.getAsJsonArray("chains"); if (chains != null) for (JsonElement chain : chains) if (selected.equals(chain.getAsString())) routed = true;
            }
            routeObserved |= routed; return new ControllerSample(uploaded, downloaded, routed);
        }
        ControllerSample awaitTraffic(ControllerSample before, String selected) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) { ControllerSample after = sample(selected); if (after.downloaded > before.downloaded && after.uploaded >= before.uploaded) return after; liveTick(); }
            throw new AssertionError("live controller traffic did not increase");
        }
        @Override public void close() { secret = null; client = null; }
    }

    private void note(String value) { log.append(value).append('\n'); Bundle progress = new Bundle(); progress.putString("stream",value+"\n"); sendStatus(0,progress); }
    private void require(boolean value,String label) { if (!value) throw new AssertionError(label); }
    private JsonElement invoke(String action,String payload) throws Exception {
        evaluate(chrome,"(()=>{window.__nativeTest=null;if(!window.__nativeListener){window.__nativeListener=true;mica.onEvent(e=>{if(e.type==='snapshot')window.__lastNativeSnapshot=e.data})}mica.invoke("+SafeHttp.JSON.toJson(action)+","+payload+").then(value=>window.__nativeTest={ok:true,value},error=>window.__nativeTest={ok:false,error:error.message});return true})()");
        await("bridge "+action,"window.__nativeTest!==null",60000);
        JsonObject reply = SafeHttp.JSON.fromJson(evaluate(chrome,"window.__nativeTest"),JsonObject.class);
        if (!reply.get("ok").getAsBoolean()) throw new IllegalStateException(action + ": " + reply.get("error").getAsString());
        JsonElement value = reply.get("value"); return value == null ? com.google.gson.JsonNull.INSTANCE : value;
    }
    private void reject(String action,String payload) throws Exception { try { invoke(action,payload); throw new AssertionError("unsafe action accepted: "+action); } catch (IllegalStateException expected) { note("REJECT_OK "+action); } }
    private String evaluate(WebView view,String script) throws Exception {
        CountDownLatch done = new CountDownLatch(1); AtomicReference<String> value = new AtomicReference<>();
        runOnMainSync(() -> view.evaluateJavascript(script,result -> { value.set(result); done.countDown(); }));
        if (!done.await(8,TimeUnit.SECONDS)) throw new AssertionError("JavaScript callback timed out"); return value.get();
    }
    private void await(String label,String expression,long timeout) throws Exception {
        long deadline = System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeout);
        while (System.nanoTime()<deadline) { if ("true".equals(evaluate(chrome,expression))) return; CountDownLatch tick = new CountDownLatch(1); new Handler(Looper.getMainLooper()).postDelayed(tick::countDown,100); tick.await(1,TimeUnit.SECONDS); }
        throw new AssertionError(label+" timed out");
    }
    private WebView currentPage() { AtomicReference<WebView> value = new AtomicReference<>(); runOnMainSync(() -> { ViewGroup content = activity.findViewById(android.R.id.content); ViewGroup root = (ViewGroup)content.getChildAt(0); for (int i=0;i<root.getChildCount();i++) { View child = root.getChildAt(i); if (child instanceof WebView && child != chrome && child.getVisibility()==View.VISIBLE) value.set((WebView)child); } }); return value.get(); }
    private boolean onMainVisible(WebView view) { java.util.concurrent.atomic.AtomicBoolean value = new java.util.concurrent.atomic.AtomicBoolean(); runOnMainSync(() -> value.set(view.getVisibility()==View.VISIBLE)); return value.get(); }
    private void awaitVisible(WebView view) throws Exception { for (int i=0;i<20;i++) { if (onMainVisible(view)) return; CountDownLatch tick = new CountDownLatch(1); new Handler(Looper.getMainLooper()).postDelayed(tick::countDown,100); tick.await(1,TimeUnit.SECONDS); } throw new AssertionError("native viewport not restored"); }
    private void screenshot(String name) throws Exception {
        evaluate(chrome,"(()=>{window.__captureReady=false;requestAnimationFrame(()=>requestAnimationFrame(()=>window.__captureReady=true));return true})()");
        await("paint before screenshot","window.__captureReady===true",5000);
        CountDownLatch drawn = new CountDownLatch(1); runOnMainSync(() -> chrome.postDelayed(drawn::countDown,250)); drawn.await(2,TimeUnit.SECONDS);
        waitForIdleSync(); Bitmap image = getUiAutomation().takeScreenshot(); if (image == null) return; File directory = new File(activity.getExternalFilesDir(null),"smoke"); directory.mkdirs(); try (FileOutputStream output = new FileOutputStream(new File(directory,name+".png"))) { image.compress(Bitmap.CompressFormat.PNG,100,output); } image.recycle();
    }
}
