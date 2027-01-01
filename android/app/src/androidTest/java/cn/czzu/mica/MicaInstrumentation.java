package cn.czzu.mica;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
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
    private final java.util.concurrent.atomic.AtomicInteger fixtureBlockedAds = new java.util.concurrent.atomic.AtomicInteger();
    private String liveSubscription;
    private boolean livePipe, subscriptionCheck, credentialCheck, credentialTouch, credentialIme, installedAcceptance, translationCheck;
    private boolean liveRequested, featureRequested, upgradeRequested, privacyRequested, migrationRequested, perfRequested, summaryOnly, stopOnly, auditOnly, cleanTestHosts, dnsWebOnly, shellRequested;
    private String migrationStage, networkStage;
    private String uxStage;
    private long vaultCreateWallNanos, vaultCreateCpuNanos, vaultUiReadyNanos;
    private StartupSamples startupSamples;
    private CountDownLatch startupGate;
    private String upgradeStage, expectedUpgradeVersion = "0.7.1", expectedUpgradeVersionCode = "10";
    private String liveStep = "bootstrap", featureStep = "bootstrap", upgradeStep = "bootstrap";
    private String sessionStage, sessionStep = "bootstrap";
    private static final String SESSION_RECORD = "mica-session-restart-test.json";
    private static final String UPGRADE_RECORD = "mica-upgrade-test.json";
    // Public certificate fingerprint only; never read a keystore, signing password or runtime proxy secret.
    private static final String UPGRADE_SIGNER = "eef8a7ea" + "6e4d7f30" + "77bf54af" + "c5bc5607" + "2598fee3" + "40121ba0" + "f4609107" + "405182ff";
    private final StringBuilder log = new StringBuilder();
    @Override public void onCreate(Bundle arguments) {
        uxStage = arguments == null ? null : arguments.getString("uxStage");
        if (uxStage != null) require(arguments.size() == 1 && BuildConfig.DEBUG && BuildConfig.APPLICATION_ID.endsWith(".dev"),
            "uxStage requires an exclusive isolated debug invocation");
        installedAcceptance = arguments != null && "true".equals(arguments.getString("installedAcceptance"));
        if (installedAcceptance) require(arguments.size() == 1 && !BuildConfig.DEBUG && "cn.czzu.mica".equals(BuildConfig.APPLICATION_ID),
            "installedAcceptance requires the signed production target and an exclusive invocation");
        translationCheck = arguments != null && "true".equals(arguments.getString("translationCheck"));
        if (translationCheck) require(arguments.size()==1 && BuildConfig.DEBUG && BuildConfig.APPLICATION_ID.endsWith(".dev"),"translationCheck requires an isolated debug invocation");
        privacyRequested = arguments != null && "true".equalsIgnoreCase(arguments.getString("privacyTest","false"));
        livePipe = arguments != null && "true".equals(arguments.getString("livePipe"));
        subscriptionCheck = arguments != null && "true".equals(arguments.getString("subscriptionCheck"));
        networkStage = arguments == null ? null : arguments.getString("networkStage");
        if (networkStage != null) require(BuildConfig.DEBUG && BuildConfig.APPLICATION_ID.endsWith(".dev") && arguments.size() == 1
            && List.of("connect", "failure", "verify").contains(networkStage), "networkStage requires an isolated debug run");
        credentialIme = arguments != null && "true".equals(arguments.getString("credentialIme"));
        credentialTouch = credentialIme || arguments != null && "true".equals(arguments.getString("credentialTouch"));
        credentialCheck = credentialTouch || arguments != null && "true".equals(arguments.getString("credentialCheck"));
        liveRequested = livePipe || arguments != null && arguments.containsKey("liveSubscription");
        featureRequested = arguments != null && "true".equalsIgnoreCase(arguments.getString("featureTest","false"));
        upgradeRequested = arguments != null && arguments.containsKey("upgradeStage");
        upgradeStage = upgradeRequested ? arguments.getString("upgradeStage","") : null;
        if (upgradeRequested) {
            expectedUpgradeVersion = arguments.getString("expectedVersion","0.7.0");
            expectedUpgradeVersionCode = arguments.getString("expectedVersionCode","9");
        }
        sessionStage = arguments != null ? arguments.getString("sessionStage") : null;
        migrationStage = arguments != null ? arguments.getString("migrationStage") : null;
        migrationRequested = migrationStage != null;
        summaryOnly = arguments != null && "true".equalsIgnoreCase(arguments.getString("summaryOnly","false"));
        stopOnly = arguments != null && "true".equalsIgnoreCase(arguments.getString("stopOnly","false"));
        auditOnly = arguments != null && "true".equalsIgnoreCase(arguments.getString("auditOnly","false"));
        cleanTestHosts = arguments != null && "true".equalsIgnoreCase(arguments.getString("cleanTestHosts","false"));
        dnsWebOnly = arguments != null && "true".equalsIgnoreCase(arguments.getString("dnsWebOnly","false"));
        shellRequested = arguments != null && "true".equalsIgnoreCase(arguments.getString("shellTest","false"));
        perfRequested = arguments != null && "true".equalsIgnoreCase(arguments.getString("perfTest","false"));
        liveSubscription = liveRequested ? arguments.getString("liveSubscription") : null;
        if (arguments != null) { arguments.remove("liveSubscription"); arguments.remove("featureTest"); arguments.remove("credentialCheck"); arguments.remove("upgradeStage"); arguments.remove("expectedVersion"); arguments.remove("expectedVersionCode"); arguments.remove("migrationStage"); arguments.remove("summaryOnly"); arguments.remove("stopOnly"); arguments.remove("auditOnly"); arguments.remove("cleanTestHosts"); arguments.remove("dnsWebOnly"); arguments.remove("shellTest"); arguments.remove("perfTest"); }
        if (arguments != null) { arguments.remove("credentialIme"); arguments.remove("credentialTouch"); arguments.remove("installedAcceptance"); arguments.remove("translationCheck"); }
        super.onCreate(arguments); start();
    }
    @Override public void onStart() { new Thread(this::runSmoke,"mica-device-smoke").start(); }
    @Override public void callActivityOnCreate(Activity target, Bundle saved) {
        if (target instanceof MainActivity && uxStage != null && (uxStage.startsWith("startup-") || uxStage.startsWith("readiness-"))) {
            // Queue before MainActivity schedules route initialization, without blocking the UI thread.
            CountDownLatch gate = startupGate = new CountDownLatch(1);
            try {
                ((ExecutorService)privateField(target,"operations")).execute(() -> {
                    try { gate.await(45,TimeUnit.SECONDS); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                });
            } catch (Exception failure) { throw new IllegalStateException(failure); }
        }
        if (target instanceof MainActivity && uxStage != null && (uxStage.startsWith("vault-") || uxStage.startsWith("launch-"))) {
            if (uxStage.equals("launch-profiled")) startupSamples = new StartupSamples(Thread.currentThread());
            long wall = SystemClock.elapsedRealtimeNanos(), cpu = android.os.Debug.threadCpuTimeNanos();
            if (startupSamples != null) startupSamples.start(wall);
            try { super.callActivityOnCreate(target,saved); }
            finally {
                vaultCreateWallNanos = SystemClock.elapsedRealtimeNanos() - wall;
                vaultCreateCpuNanos = android.os.Debug.threadCpuTimeNanos() - cpu;
                if (startupSamples != null) startupSamples.stop();
            }
        } else super.callActivityOnCreate(target,saved);
    }
    Map<String,Object> vaultStartupTiming() {
        return Map.of("onCreateWallMs", vaultCreateWallNanos / 1000000.0, "onCreateCpuMs", vaultCreateCpuNanos / 1000000.0,
            "launchToTrustedUiMs", vaultUiReadyNanos / 1000000.0);
    }
    Map<String,Object> startupSamples() { return startupSamples == null ? Map.of() : startupSamples.result(); }
    private void runSmoke() {
        Bundle result = new Bundle();
        try {
            if (credentialTouch) {
                require(BuildConfig.DEBUG && BuildConfig.APPLICATION_ID.endsWith(".dev") && android.os.Build.VERSION.SDK_INT >= 30,
                    "credential touch tests require isolated debug package and Android 11+");
                require(!liveRequested && !subscriptionCheck && !privacyRequested && !featureRequested && !upgradeRequested && !migrationRequested
                    && sessionStage == null && !shellRequested && !perfRequested && !summaryOnly && !auditOnly && !stopOnly && !cleanTestHosts && !dnsWebOnly,
                    "credential touch tests run alone");
            }
            if (upgradeRequested) {
                require(!featureRequested && !liveRequested,"upgrade stages are mutually exclusive with other tests");
                require(List.of("prepare","verify","cleanup").contains(upgradeStage),"upgrade stage must be explicit");
                note("UPGRADE_START stage=" + upgradeStage);
            } else note("DEVICE_SMOKE_START");
            Intent intent = new Intent(getTargetContext(),MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            long launchStarted = SystemClock.elapsedRealtimeNanos();
            activity = (MainActivity) startActivitySync(intent); waitForIdleSync(); note("ACTIVITY_RESUMED");
            if ((livePipe || uxStage != null) && BuildConfig.DEBUG && BuildConfig.APPLICATION_ID.endsWith(".dev")) {
                runOnMainSync(() -> activity.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
            }
            runOnMainSync(() -> { ViewGroup content = activity.findViewById(android.R.id.content); ViewGroup root = (ViewGroup) content.getChildAt(0); for (int i=0;i<root.getChildCount();i++) if (root.getChildAt(i) instanceof WebView) { WebView candidate = (WebView)root.getChildAt(i); if (candidate.getUrl()!=null&&candidate.getUrl().startsWith("https://appassets.androidplatform.net/")) chrome=candidate; } });
            if (!privacyRequested && uxStage == null && android.os.Build.VERSION.SDK_INT>=33) getUiAutomation().grantRuntimePermission(getTargetContext().getPackageName(),android.Manifest.permission.POST_NOTIFICATIONS);
            await("trusted UI ready", "typeof window.mica==='object'&&document.querySelector('.app')!==null", 25000);
            vaultUiReadyNanos = SystemClock.elapsedRealtimeNanos() - launchStarted;
            if (uxStage != null) {
                new AndroidUxAcceptance(this,activity,chrome).run(uxStage,startupGate);
                note("MICA_ANDROID_UX_OK stage=" + uxStage + " package=isolated-debug externalNetwork=false");
                result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            if (summaryOnly) {
                require(!migrationRequested && !perfRequested && !upgradeRequested && !featureRequested && !liveRequested && !privacyRequested && sessionStage == null,"summaryOnly is exclusive");
                JsonObject s = invoke("snapshot","{}").getAsJsonObject();
                JsonObject counts = new JsonObject(); counts.addProperty("version",s.get("version").getAsString());
                for (String k : List.of("bookmarks","history","searchQueries","credentials","tabs")) counts.addProperty(k,s.getAsJsonArray(k).size());
                counts.addProperty("credentialsLocked",s.has("credentialsLocked") && s.get("credentialsLocked").getAsBoolean());
                note("SUMMARY_ONLY_OK " + counts.toString());
                result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            if (cleanTestHosts) {
                require(!auditOnly && !stopOnly && !migrationRequested && !perfRequested && !upgradeRequested && !featureRequested && !liveRequested && !privacyRequested && sessionStage == null,"cleanTestHosts is exclusive");
                cleanupFixtureData();
                JsonObject s = invoke("snapshot","{}").getAsJsonObject();
                JsonObject c = new JsonObject();
                for (String k : List.of("bookmarks","history","searchQueries","credentials","tabs")) c.addProperty(k,s.getAsJsonArray(k).size());
                note("CLEAN_TEST_HOSTS_OK remaining=" + c);
                result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            if (auditOnly) {
                require(!stopOnly && !migrationRequested && !perfRequested && !upgradeRequested && !featureRequested && !liveRequested && !privacyRequested && sessionStage == null,"auditOnly is exclusive");
                JsonObject s = invoke("snapshot","{}").getAsJsonObject();
                JsonArray creds = new JsonArray();
                for (JsonElement el : s.getAsJsonArray("credentials")) { JsonObject c = el.getAsJsonObject();
                    JsonObject row = new JsonObject(); row.addProperty("id",c.get("id").getAsString()); row.addProperty("label",c.get("label").getAsString());
                    try { row.addProperty("host",android.net.Uri.parse(c.get("url").getAsString()).getHost()); } catch (Exception e) { row.addProperty("host","?"); }
                    row.addProperty("testUser","feature-user".equals(c.get("username").getAsString())); creds.add(row); }
                note("AUDIT_CREDS " + creds.toString());
                JsonArray hist = new JsonArray();
                JsonArray allH = s.getAsJsonArray("history");
                for (int i=0;i<allH.size();i++) { JsonObject h = allH.get(i).getAsJsonObject(); String u = h.get("url").getAsString();
                    if (u.contains("feature.mica.example") || u.contains("mica") || i < 6) {
                        JsonObject row = new JsonObject(); row.addProperty("i",i);
                        try { row.addProperty("host",android.net.Uri.parse(u).getHost()); } catch (Exception e) { row.addProperty("host","?"); }
                        String t = h.get("title").getAsString(); row.addProperty("title",t.substring(0,Math.min(24,t.length())));
                        row.addProperty("q",u.contains("q=") || u.contains("search") || u.contains("bing") || u.contains("google")); hist.add(row); } }
                note("AUDIT_HISTORY sampleSize=" + hist.size() + " total=" + allH.size() + " rows=" + hist.toString());
                result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            if (stopOnly) {
                require(BuildConfig.APPLICATION_ID.endsWith(".dev"),"stopOnly only on isolated .dev");
                runStopLoadingCheck();
                result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            if (migrationRequested) {
                require(!upgradeRequested && !featureRequested && !liveRequested && !privacyRequested && sessionStage == null && !perfRequested,"migration test is exclusive");
                runMigration();
                result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            JsonElement initial = invoke("snapshot","{}"); require(initial.isJsonObject(),"snapshot returns complete object");
            JsonObject state = initial.getAsJsonObject(); require(state.getAsJsonArray("tabs").size() >= 1 && state.get("platform").getAsString().equals("android"),"valid Android initial state");
            if (installedAcceptance) {
                require(state.getAsJsonArray("credentials").isEmpty() && !state.get("credentialsLocked").getAsBoolean(),"acceptance requires an empty unlocked vault");
                require(!state.getAsJsonObject("proxy").get("enabled").getAsBoolean() && !state.getAsJsonObject("proxy").get("blocked").getAsBoolean(),"acceptance requires a disconnected, unblocked proxy");
                for (JsonElement row : state.getAsJsonArray("history")) {
                    android.net.Uri uri = android.net.Uri.parse(row.getAsJsonObject().get("url").getAsString());
                    require(!List.of("feature.mica.example","feature-other.mica.example","translation.mica.example.org").contains(uri.getHost())
                        && !"mica 浏览器".equals(uri.getQueryParameter("q")),"existing fixture records must not be removed");
                }
                runInstalledMenuAcceptance(state);
                runCredentialCheck(invoke("snapshot","{}").getAsJsonObject());
                JsonObject end = invoke("snapshot","{}").getAsJsonObject();
                for (String key : List.of("bookmarks","searchQueries","credentials","settings"))
                    require(state.get(key).equals(end.get(key)),"acceptance preserves " + key);
                require(state.getAsJsonArray("history").size()==end.getAsJsonArray("history").size(),"acceptance preserves history count");
                for(JsonElement row:state.getAsJsonArray("history")){
                    JsonObject old=row.getAsJsonObject(), found=null;
                    for(JsonElement candidate:end.getAsJsonArray("history"))if(old.get("url").equals(candidate.getAsJsonObject().get("url")))found=candidate.getAsJsonObject();
                    require(found!=null,"acceptance preserves each history record");
                    for(String field:old.keySet())if(!List.of("time","visits").contains(field))require(old.get(field).equals(found.get(field)),"acceptance preserves history metadata");
                }
                require(state.getAsJsonArray("tabs").size() == end.getAsJsonArray("tabs").size() && state.get("activeId").equals(end.get("activeId")),"acceptance preserves tabs and active tab");
                note("MICA_INSTALLED_ACCEPTANCE_OK menu=native-visible translation=config-only credentials=post-submit data=preserved");
                result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            if (translationCheck) {
                require(state.getAsJsonArray("credentials").isEmpty() && state.getAsJsonArray("history").isEmpty(),"translationCheck requires empty fixture data");
                runTranslationAcceptance(state);
                note("MICA_ANDROID_TRANSLATION_ACCEPTANCE_OK package=isolated-debug network=none");
                result.putString("stream",log.toString());finish(Activity.RESULT_OK,result);return;
            }
            if (networkStage != null) {
                runNetworkCheck();
                note("MICA_ANDROID_NETWORK_OK stage=" + networkStage);
                result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            if (credentialCheck) {
                require(BuildConfig.DEBUG && BuildConfig.APPLICATION_ID.endsWith(".dev") && !liveRequested, "isolated debug package required");
                runCredentialCheck(state);
                if (credentialTouch) {
                    require(invoke("snapshot","{}").getAsJsonObject().getAsJsonArray("credentials").isEmpty(),"fixture removed");
                    note((credentialIme ? "MICA_ANDROID_CREDENTIAL_IME_OK" : "MICA_ANDROID_CREDENTIAL_TOUCH_OK") + " cleanup=true");
                }
                note("MICA_ANDROID_CREDENTIAL_OK"); result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            if (subscriptionCheck) {
                require(BuildConfig.DEBUG && BuildConfig.APPLICATION_ID.endsWith(".dev") && !liveRequested, "isolated debug package required");
                runSubscriptionCheck(state);
                note("MICA_ANDROID_SUBSCRIPTION_OK"); result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            if (shellRequested) {
                require(!upgradeRequested && !featureRequested && !liveRequested && !privacyRequested && sessionStage == null && migrationStage == null && !dnsWebOnly && !perfRequested,"shell test is exclusive");
                require(BuildConfig.APPLICATION_ID.endsWith(".dev"),"shellTest runs only on isolated .dev package");
                runShellCheck();
                note("MICA_ANDROID_SHELL_OK"); result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            if (privacyRequested) {
                require(!upgradeRequested && !featureRequested && !liveRequested && sessionStage == null,"privacy test is exclusive");
                runPrivacy(state);
                result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            if (sessionStage != null) {
                require(!upgradeRequested && !featureRequested && !liveRequested,"session restart check is exclusive");
                runSessionRestart(state);
                result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            if (upgradeRequested) {
                runUpgrade(state);
                result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            note("SNAPSHOT_OK tabs=" + state.getAsJsonArray("tabs").size() + " coreAvailable=" + state.getAsJsonObject("proxy").get("coreAvailable"));
            if (dnsWebOnly) {
                require(!featureRequested && !liveRequested && !upgradeRequested && !privacyRequested && migrationStage == null && sessionStage == null,"dnsWebOnly is exclusive");
                require(BuildConfig.APPLICATION_ID.endsWith(".dev"),"dnsWebOnly runs only on isolated .dev package");
                runDnsWebCheck();
                note("CUSTOM_DNS_WEB_OK dohPageLoaded=true badDnsRejected=true fallbackBrowsing=true");
                result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            if (perfRequested) {
                require(!upgradeRequested && !featureRequested && !liveRequested && !privacyRequested && sessionStage == null && migrationStage == null && !shellRequested && !dnsWebOnly,"perf test is exclusive");
                runPerf();
                note("MICA_ANDROID_PERF_OK"); result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            if (featureRequested) {
                require(!liveRequested,"feature and private proxy tests must run separately");
                runFeatures(state);
                note("MICA_DEVICE_FEATURES_OK"); result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            if (liveRequested) {
                runLiveProxy(state);
                note("MICA_DEVICE_LIVE_PROXY_OK"); result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result); return;
            }
            // OkHttp on Android reads its public suffix list from the app's assets, not the JVM classpath.
            String psl = new String(getTargetContext().getAssets().open("PublicSuffixDatabase.list").readAllBytes(),StandardCharsets.UTF_8);
            require(psl.contains("\nco.uk\n") && psl.contains("\ngithub.io\n"),"site clearing public suffix list bundled");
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
            JsonObject bounds = SafeHttp.JSON.fromJson("{\"visible\":false,\"x\":0,\"y\":0,\"width\":300,\"height\":400,\"dpr\":1}", JsonObject.class);
            bounds.addProperty("tabId",activeId); bounds.add("viewportRevision",state.get("viewportRevision"));
            invoke("viewport",bounds.toString()); require(!onMainVisible(page),"panel hides native website strictly");
            bounds.addProperty("visible","true");
            invoke("viewport",bounds.toString()); require(!onMainVisible(page),"non-boolean visible does not reveal page");
            bounds.addProperty("visible",true); bounds.addProperty("viewportRevision",-1);
            invoke("viewport",bounds.toString()); require(!onMainVisible(page),"stale bounds cannot reveal page");
            evaluate(chrome,"(()=>{const r=document.querySelector('#web-viewport').getBoundingClientRect();mica.invoke('viewport',{tabId:'" + activeId + "',viewportRevision:" + state.get("viewportRevision").getAsLong() + ",x:r.x,y:r.y,width:r.width,height:r.height,dpr:devicePixelRatio,visible:true})})()");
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
            if (!state.getAsJsonObject("proxy").get("coreAvailable").getAsBoolean()) {
                reject("connectProxy","{\"id\":\""+profileId+"\"}");
                invoke("disconnectProxy","{}");
            }
            else {
                invoke("connectProxy","{\"id\":\""+profileId+"\"}");
                JsonObject connected=invoke("snapshot","{}").getAsJsonObject(); require(connected.getAsJsonObject("proxy").get("enabled").getAsBoolean(),"real mihomo controller and WebView proxy startup");
                note("MIHOMO_PROCESS_AND_WEBVIEW_PROXY_OK (dummy node, outbound connectivity not asserted)");
                invoke("disconnectProxy","{}");
            }
            evaluate(chrome,"(()=>{const more=document.querySelector('[data-testid=\"mobile-more\"]');if(more&&more.offsetParent!==null){more.click();return 'drawer';}const trigger=document.querySelector('[data-testid=\"more-menu-button\"]');if(trigger&&trigger.offsetParent!==null){trigger.click();return 'menu';}return '';})()");
            await("proxy entry visible","!!document.querySelector('[data-testid=\"drawer-proxy\"]')||!!document.querySelector('[data-testid=\"more-proxy\"]')",4000);
            evaluate(chrome,"(document.querySelector('[data-testid=\"drawer-proxy\"]')||document.querySelector('[data-testid=\"more-proxy\"]')).click()");
            await("proxy panel","document.querySelector('.proxy-status')!==null",5000); screenshot("connection");
            evaluate(chrome,"document.querySelector('[data-testid=\"panel-back\"]').click()");
            invoke("removeProfile","{\"id\":\""+profileId+"\"}"); note("SECURITY_BOUNDARIES_OK");
            String downloadId = invoke("download","{\"url\":\"https://example.com/\"}").getAsString();
            await("real HTTP file download", "window.__lastNativeSnapshot&&window.__lastNativeSnapshot.downloads.some(d=>d.id==='"+downloadId+"'&&d.status==='completed')",30000);
            note("DOWNLOAD_OK id="+downloadId);
            invoke("downloadAction","{\"id\":\""+downloadId+"\",\"command\":\"remove\"}");
            evaluate(chrome,"(()=>{const more=document.querySelector('[data-testid=\"mobile-more\"]');if(more&&more.offsetParent!==null){more.click();return 'drawer';}const trigger=document.querySelector('[data-testid=\"more-menu-button\"]');if(trigger&&trigger.offsetParent!==null){trigger.click();return 'menu';}return '';})()");
            await("settings entry visible","!!document.querySelector('[data-testid=\"drawer-settings\"]')||!!document.querySelector('[data-testid=\"more-settings\"]')",4000);
            evaluate(chrome,"(document.querySelector('[data-testid=\"drawer-settings\"]')||document.querySelector('[data-testid=\"more-settings\"]')).click()");
            await("settings home opens","document.querySelector('[data-testid=\"settings-home\"]')!==null",5000);
            evaluate(chrome,"document.querySelector('[data-testid=\"settings-group-advanced\"]').click()");
            await("advanced group opens","document.querySelector('[data-testid=\"settings-open-about\"]')!==null",5000);
            evaluate(chrome,"document.querySelector('[data-testid=\"settings-open-about\"]').click()");
            await("settings update controls","document.querySelector('.update-row button')!==null",5000);
            // Click the real settings control and observe its native promise; do not fabricate update metadata.
            evaluate(chrome,"(()=>{window.__nativeUpdateCheck=null;const nativeInvoke=mica.invoke.bind(mica);mica.invoke=(action,payload)=>{const promise=nativeInvoke(action,payload);if(action==='checkUpdate')promise.then(value=>window.__nativeUpdateCheck={ok:true,value},error=>window.__nativeUpdateCheck={ok:false,error:error.message});return promise};const button=document.querySelector('.update-row button');button.scrollIntoView({block:'center'});button.click();return true})()");
            await("real stable channel update response","window.__nativeUpdateCheck!==null",60000);
            JsonObject updateReply = SafeHttp.JSON.fromJson(evaluate(chrome,"window.__nativeUpdateCheck"),JsonObject.class);
            require(updateReply.get("ok").getAsBoolean(),"real stable update request succeeds: "+updateReply);
            JsonObject update = updateReply.getAsJsonObject("value");
            require(!update.get("available").getAsBoolean(),"release candidate does not advertise a newer Android update");
            require("stable".equals(update.get("channel").getAsString()),"only stable latest channel is checked");
            // Before publication /latest still points to the previous release.
            String stableTag = update.get("version").getAsString();
            require(stableTag.matches("v[0-9]+\\.[0-9]+\\.[0-9]+") && MainActivity.compareVersions(stableTag,BuildConfig.VERSION_NAME.replaceFirst("-dev$","")) <= 0,"stable version is not ahead of this candidate");
            require(("https://github.com/smcloudcat/mica/releases/tag/" + stableTag).equals(update.get("url").getAsString()),"latest stable release page is official");
            String updateStatus = update.get("message").getAsString();
            boolean devNoAsset = BuildConfig.DEBUG && updateStatus.contains("暂未提供有效的 Android arm64 .dev 开发安装包");
            require(updateStatus.contains("当前已是最新") || devNoAsset,"already-current or dev-channel status is reported: " + updateStatus);
            require(!update.get("notes").getAsString().isEmpty() && !update.get("notes").getAsString().equals(updateStatus),"status is separate from release notes");
            String expectedStatus = devNoAsset ? "暂未提供有效的 Android arm64 .dev 开发安装包" : "当前已是最新";
            await("current version status rendered in settings","document.querySelector('.update-row p').textContent.includes('" + expectedStatus + "')&&!document.querySelector('.update-banner')",5000);
            note("UPDATE_CURRENT_STABLE_OK "+update); screenshot("settings-update-current");
            note("MICA_DEVICE_SMOKE_OK"); result.putString("stream",log.toString()); finish(Activity.RESULT_OK,result);
        } catch (Throwable error) {
            if (!liveRequested) note("ERROR_MESSAGE " + String.valueOf(error));
            for (StackTraceElement frame : error.getStackTrace()) {
                if (frame.getClassName().startsWith("cn.czzu.mica")) note("ERROR_FRAME " + frame);
                if (frame.getClassName().equals("cn.czzu.mica.MicaInstrumentation")) break;
            }
            note(privacyRequested ? "MICA_DEVICE_PRIVACY_FAILED errorKind=" + errorKind(error) : sessionStage != null ? "SESSION_RESTART_FAILED stage=" + sessionStage + " step=" + sessionStep + " errorKind=" + errorKind(error) : upgradeRequested ? "UPGRADE_FAILED stage=" + (List.of("prepare","verify","cleanup").contains(upgradeStage) ? upgradeStage : "invalid") + " step=" + upgradeStep + " errorKind=" + errorKind(error) : (perfRequested ? "MICA_ANDROID_PERF_FAILED" : featureRequested ? "MICA_DEVICE_FEATURES_FAILED stage=" + featureStep : liveRequested ? "MICA_DEVICE_LIVE_PROXY_FAILED stage=" + liveStep : "MICA_DEVICE_SMOKE_FAILED") + " errorType=" + errorKind(error));
            result.putString("stream",log.toString()); finish(Activity.RESULT_CANCELED,result);
        } finally { if (startupGate != null) startupGate.countDown(); liveSubscription = null; }
    }

    private void requireCaptureProtection(boolean expected) {
        AtomicBoolean secure = new AtomicBoolean(), autofillExcluded = new AtomicBoolean();
        runOnMainSync(() -> {
            int flags = activity.getWindow().getAttributes().flags;
            secure.set((flags & android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0);
            autofillExcluded.set(chrome.getImportantForAutofill() == View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        });
        require(secure.get() == expected, "task capture protection");
        require(autofillExcluded.get() == expected, "chrome autofill protection");
    }

    /** Opt-in, offline. Only disposable private tabs are navigated; never overwrite saved rules. */
    private void runPrivacy(JsonObject initial) throws Exception {
        if (!initial.get("privateAvailable").getAsBoolean()) {
            reject("newTab","{\"isPrivate\":true}");
            note("MICA_PRIVACY_UNAVAILABLE refusedWithoutFallback=true"); return;
        }
        require(initial.getAsJsonArray("tabs").size() < 39,"two open slots required");
        for (JsonElement tab : initial.getAsJsonArray("tabs")) require(!tab.getAsJsonObject().get("isPrivate").getAsBoolean(),"start without private tabs");
        String previous = initial.get("activeId").getAsString();
        String marker = "mica_" + UUID.randomUUID().toString().replace("-", "");
        String input = "{\"input\":\"https://feature.mica.example/" + marker + "\"}";
        JsonObject rules = initial.getAsJsonObject("adBlock");
        require(rules.get("enabled").getAsBoolean() && !rules.getAsJsonArray("allow").toString().contains("feature.mica.example"),"enable filtering on the fixture host");
        require(!initial.getAsJsonObject("settings").get("webDebugging").getAsBoolean(),"web debugging must be off");
        try {
            for (int pass=0; pass<3; pass++) {
                String id = invoke("newTab",pass == 1 ? "{}" : "{\"isPrivate\":true}").getAsString();
                require(testId(id),"fixture private tab id");
                for (String action : List.of("removeHistory", "editBookmark")) {
                    try { invoke(action,"{\"revision\":-1}"); throw new AssertionError("private library mutation accepted"); }
                    catch (IllegalStateException rejected) { require(rejected.getMessage().contains("普通标签页"),"private check before payload validation"); }
                }
                requireCaptureProtection(true);
                JsonObject selected = upgradeFind(invoke("snapshot","{}").getAsJsonObject().getAsJsonArray("tabs"),"id",id);
                require(selected != null && selected.get("isPrivate").getAsBoolean(),"private mode inherited");
                fixtureBlockedAds.set(0);
                installFeatureFixture(id);
                invoke("navigate",input);
                WebView page = awaitFeaturePage("feature.mica.example");
                awaitPage(page,"document.readyState==='complete' && document.body?.innerText.includes('Mica in-memory')",10000);
                String hasData = "localStorage.getItem('" + marker + "')==='yes' && document.cookie.includes('" + marker + "=yes')";
                if (pass == 1) awaitPage(page,hasData,5000);
                else {
                    require("true".equals(evaluate(page,"localStorage.getItem('" + marker + "')===null && !document.cookie.includes('" + marker + "=yes')")),"fresh group without an earlier marker");
                    evaluate(page,"localStorage.setItem('" + marker + "','yes'); document.cookie='" + marker + "=yes; Secure; Path=/'; true");
                    awaitPage(page,hasData,5000);
                }
                require("false".equals(evaluate(page,"!!window.micaAdLoaded")),"ad script blocked");
                if (pass != 0) require(fixtureBlockedAds.get() > 0,"real WebView filter blocked ad subresource");
                JsonObject state = invoke("snapshot","{}").getAsJsonObject();
                require(!state.getAsJsonArray("history").toString().contains(marker),"private navigation excluded from history");
                android.content.SharedPreferences prefs = activity.getSharedPreferences("mica-local-v1",android.content.Context.MODE_PRIVATE);
                for (String key : List.of("session","history","bookmarks","adBlock")) require(!prefs.getString(key,"").contains(marker),"no private marker in " + key);
                if (pass == 0) {
                    reject("bookmark","{}"); reject("setAdBlock",rules.toString());
                    invoke("pausePrivateSite","{\"host\":\"feature.mica.example\",\"paused\":true}");
                    invoke("reload","{}"); awaitPage(page,"window.micaAdLoaded===true",10000);
                } else if (pass == 1) invoke("closePrivateTabs","{}");
                else invoke("closeTab","{\"id\":\"" + id + "\"}");
            }
            await("normal chrome drawn after private close", "window.__lastNativeSnapshot?.privateExitPending===false && !window.__lastNativeSnapshot.tabs.some(t=>t.isPrivate) && !document.querySelector('.private-tab,.private-badge') && !document.querySelector('.address-bar input').value.includes('" + marker + "')",10000);
            requireCaptureProtection(false);
            JsonObject after = invoke("snapshot","{}").getAsJsonObject();
            require(after.getAsJsonObject("adBlock").equals(rules),"no persistent changes from temporary allowance");
            require(after.get("activeId").getAsString().equals(previous),"previous normal tab preserved");
            note("MICA_DEVICE_PRIVACY_OK groupRotation=true sharedWithinGroup=true filtered=true network=fixture");
        } finally {
            invoke("closePrivateTabs","{}");
            invoke("switchTab","{\"id\":\"" + previous + "\"}");
        }
    }

    /** Opt-in process-restart verification. Production storage/network code is unchanged. */
    private void runSessionRestart(JsonObject initial) throws Exception {
        require(List.of("prepare","verify","cleanup").contains(sessionStage),"explicit session restart stage");
        PackageInfo identity = upgradeIdentity();
        require("0.7.0".equals(identity.versionName) && identity.getLongVersionCode() == 9,"current release identity");
        File file = new File(activity.getFilesDir(),SESSION_RECORD);
        sessionStep = "record";
        if ("prepare".equals(sessionStage)) {
            require(!file.exists(),"prior session fixture must be cleaned");
            require(initial.getAsJsonObject("settings").get("restoreSession").getAsBoolean(),"restore session enabled");
            require(initial.getAsJsonArray("tabs").size() <= 34,"session fixture capacity");
            JsonObject record = new JsonObject();
            record.addProperty("originalActiveId",initial.get("activeId").getAsString());
            record.addProperty("ownUrl","https://restart.mica.example/" + UUID.randomUUID());
            record.add("ownIds",new JsonArray());
            writeSessionRecord(file,record);
            sessionStep = "create";
            for (int index = 0; index < 4; index++) {
                String id = invoke("newTab","{}").getAsString();
                record.getAsJsonArray("ownIds").add(id); writeSessionRecord(file,record);
                if (index == 1 || index == 2) {
                    installUpgradeFixture(id,record.get("ownUrl").getAsString());
                    JsonObject navigation = new JsonObject(); navigation.addProperty("input",record.get("ownUrl").getAsString());
                    invoke("navigate",navigation.toString());
                    WebView page = awaitFeaturePage("restart.mica.example");
                    awaitPage(page,"document.readyState==='complete'&&document.title==='Mica upgrade fixture'",10000);
                }
            }
            upgradePersistAndSync();
            JsonObject state = invoke("snapshot","{}").getAsJsonObject();
            record.addProperty("expectedActiveId",state.get("activeId").getAsString());
            record.addProperty("tabsSha256",upgradeHash(sessionProjection(state)));
            record.addProperty("ready",true); writeSessionRecord(file,record);
            note("SESSION_RESTART_PREPARED version=0.7.0 schema=2 fixtureTabs=4 network=none cleanupPending=true");
            return;
        }
        require(file.isFile() && file.length() < 16384,"dedicated session fixture exists");
        JsonObject record;
        try (FileInputStream input = new FileInputStream(file)) { record = SafeHttp.JSON.fromJson(new String(SafeHttp.limited(input,16384),StandardCharsets.UTF_8),JsonObject.class); }
        require(record != null && record.has("ownIds") && record.getAsJsonArray("ownIds").size() <= 4,"bounded fixture record");
        String ownUrl = record.get("ownUrl").getAsString();
        require(ownUrl.matches("https://restart\\.mica\\.example/[0-9a-f-]{36}"),"exact fixture URL");
        if ("verify".equals(sessionStage)) {
            sessionStep = "compare";
            require(record.get("ready").getAsBoolean(),"preparation completed");
            require(upgradeHash(sessionProjection(initial)).equals(record.get("tabsSha256").getAsString()),"ordered ids home urls and titles survive restart");
            require(initial.get("activeId").getAsString().equals(record.get("expectedActiveId").getAsString()),"non-first active tab survives");
            int duplicates = 0, homes = 0;
            for (JsonElement tab : initial.getAsJsonArray("tabs")) {
                JsonObject row = tab.getAsJsonObject();
                if (ownUrl.equals(row.get("url").getAsString())) duplicates++;
                if ("mica://newtab".equals(row.get("url").getAsString())) homes++;
            }
            require(duplicates == 2 && homes >= 2,"duplicates and home tabs retained");
            AtomicBoolean lazy = new AtomicBoolean(true);
            runOnMainSync(() -> { try {
                for (Object tab : (List<?>)privateField(activity,"tabs")) if (ownUrl.equals(privateField(tab,"url")) && privateField(tab,"view") != null) lazy.set(false);
            } catch (Exception error) { throw new IllegalStateException("lazy inspection failed"); } });
            require(lazy.get(),"inactive restored web tabs remain lazy");
            SharedPreferences prefs = (SharedPreferences)privateField(activity,"preferences");
            JsonObject stored = SafeHttp.JSON.fromJson(prefs.getString("session","{}"),JsonObject.class);
            require(stored.get("schemaVersion").getAsInt() == 2,"native versioned session persisted");
            note("SESSION_RESTART_VERIFIED version=0.7.0 ids=true home=true order=true duplicateUrls=true active=true lazy=true");
            return;
        }
        sessionStep = "cleanup";
        for (JsonElement own : record.getAsJsonArray("ownIds")) {
            String id = own.getAsString(); require(testId(id),"own session tab id");
            JsonObject state = invoke("snapshot","{}").getAsJsonObject();
            if (upgradeFind(state.getAsJsonArray("tabs"),"id",id) != null) { JsonObject close = new JsonObject(); close.addProperty("id",id); invoke("closeTab",close.toString()); }
        }
        JsonObject state = invoke("snapshot","{}").getAsJsonObject();
        String original = record.get("originalActiveId").getAsString();
        if (upgradeFind(state.getAsJsonArray("tabs"),"id",original) != null) { JsonObject select = new JsonObject(); select.addProperty("id",original); invoke("switchTab",select.toString()); }
        runOnMainSync(() -> { try {
            @SuppressWarnings("unchecked") List<Map<String,Object>> history = (List<Map<String,Object>>)privateField(activity,"history");
            history.removeIf(row -> ownUrl.equals(row.get("url")));
            java.lang.reflect.Method save = MainActivity.class.getDeclaredMethod("saveLocal"); save.setAccessible(true); save.invoke(activity);
        } catch (Exception error) { throw new IllegalStateException("own history cleanup failed"); } });
        upgradePersistAndSync(); require(file.delete(),"dedicated session fixture removed");
        note("SESSION_RESTART_CLEANED ownTabsRemoved=true ownHistoryRemoved=true recordRemoved=true");
    }
    private JsonArray sessionProjection(JsonObject state) {
        JsonArray result = new JsonArray();
        for (JsonElement entry : state.getAsJsonArray("tabs")) { JsonObject tab = entry.getAsJsonObject(), row = new JsonObject(); for (String key : List.of("id","url","title")) row.add(key,tab.get(key)); result.add(row); }
        return result;
    }
    private void writeSessionRecord(File file, JsonObject record) throws Exception {
        byte[] bytes = SafeHttp.JSON.toJson(record).getBytes(StandardCharsets.UTF_8); require(bytes.length < 16384,"bounded session record");
        try (FileOutputStream output = new FileOutputStream(file)) { output.write(bytes); output.getFD().sync(); }
    }

    /** Cross-install checks are opt-in and never run feature/default/live checks or change user settings. */
    private void runUpgrade(JsonObject initial) throws Exception {
        upgradeStep = "identity";
        PackageInfo installed = upgradeIdentity();
        upgradeOperationsBarrier();
        // Establish the baseline only after the old app's ordinary active-tab
        // navigation settles; a title arriving during startup is not an upgrade.
        long stableUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        String previousTabs = null;
        int stableSamples = 0;
        while (System.nanoTime() < stableUntil) {
            JsonObject sample = invoke("snapshot","{}").getAsJsonObject();
            boolean loading = false;
            for (JsonElement tab : sample.getAsJsonArray("tabs"))
                if (tab.getAsJsonObject().has("loading") && tab.getAsJsonObject().get("loading").getAsBoolean()) loading = true;
            String projection = upgradeHash(upgradeHttpTabs(sample,""));
            stableSamples = !loading && projection.equals(previousTabs) ? stableSamples + 1 : 0;
            previousTabs = projection;
            if (stableSamples >= 5) break;
            liveTick();
        }
        require(stableSamples >= 5,"old application startup has a stable tab baseline");
        JsonObject state = invoke("snapshot","{}").getAsJsonObject();
        if ("prepare".equals(upgradeStage)) { upgradePrepare(installed,state); return; }
        upgradeStep = "record";
        JsonObject record = readUpgradeRecord();
        require(UPGRADE_SIGNER.equals(record.get("signerSha256").getAsString()),"record signer pin matches");
        if ("verify".equals(upgradeStage)) {
            upgradeStep = "version";
            require(expectedUpgradeVersion != null && expectedUpgradeVersion.matches("[0-9]+\\.[0-9]+\\.[0-9]+") && expectedUpgradeVersionCode != null && expectedUpgradeVersionCode.matches("[0-9]{1,9}"),"valid version assertions");
            require(expectedUpgradeVersion.equals(installed.versionName) && Long.parseLong(expectedUpgradeVersionCode) == installed.getLongVersionCode(),"installed upgraded version matches");
            require(expectedUpgradeVersion.equals(BuildConfig.VERSION_NAME) && Long.parseLong(expectedUpgradeVersionCode) == BuildConfig.VERSION_CODE,"BuildConfig upgraded version matches");
            require("0.2.0".equals(record.get("previousVersion").getAsString()) && record.get("previousVersionCode").getAsLong() == 2 && installed.getLongVersionCode() > 2,"real old-to-new upgrade");
            require("ready".equals(record.get("status").getAsString()),"prepare finished before upgrade");
            upgradeStep = "preservation";
            // The 0.2.0 digest covers every old setting. Check the new 0.7.0 defaults separately,
            // and compare the unchanged legacy projection without weakening cleanup verification.
            JsonObject legacy = state.deepCopy(), settings = legacy.getAsJsonObject("settings");
            if (installed.getLongVersionCode() >= 8) {
                require(new com.google.gson.JsonPrimitive(false).equals(settings.remove("edgeSwipe"))
                    && new com.google.gson.JsonPrimitive(true).equals(settings.remove("autoHide")),"new settings have safe upgrade defaults");
            }
            if (installed.getLongVersionCode() >= 9) {
                require(settings.has("downloadLimit") && settings.remove("downloadLimit").getAsInt()==0,"no initial download cap");
                require(settings.has("searchTemplate") && settings.remove("searchTemplate").getAsString().isEmpty(),"no initial custom search");
            }
            JsonObject current = upgradeDigests(legacy,record);
            boolean oldPreserved = upgradeCompare(record.getAsJsonObject("oldData"),current);
            String ownUrl = upgradeUrl(record), scriptId = record.get("scriptId").getAsString();
            JsonObject bookmark = upgradeFind(state.getAsJsonArray("bookmarks"),"url",ownUrl);
            JsonObject script = upgradeFind(state.getAsJsonArray("scripts"),"id",scriptId);
            JsonObject tab = upgradeFind(state.getAsJsonArray("tabs"),"url",ownUrl);
            boolean bookmarkOk = bookmark != null && upgradeHash(bookmark).equals(record.get("bookmarkSha256").getAsString());
            boolean scriptOk = script != null && !script.get("enabled").getAsBoolean() && upgradeHash(script).equals(record.get("scriptSha256").getAsString());
            boolean tabOk = tab != null && "Mica upgrade fixture".equals(tab.get("title").getAsString()) && upgradeHash(upgradeHttpTabs(state,"")).equals(record.get("preparedHttpTabsSha256").getAsString());
            note("UPGRADE_CHECK bookmark=" + bookmarkOk + " scripts=" + scriptOk + " tabs=" + tabOk + " oldData=" + oldPreserved);
            JsonObject files = upgradeFileDigests();
            note("UPGRADE_FILES sourceByteHashesEqual=" + files.equals(record.getAsJsonObject("preparedFiles")) + " sourceSemanticDigestsVerified=" + oldPreserved);
            require(oldPreserved && bookmarkOk && scriptOk && tabOk,"all upgrade preservation checks pass");
            upgradeStep = "complete";
            note("UPGRADE_VERIFIED previous=0.2.0 previousCode=2 current=" + installed.versionName + " currentCode=" + installed.getLongVersionCode() + " bookmark=true scripts=true settings=true tabs=true history=true downloads=true profiles=true signer=PASS legacyEmptyTabsAndActiveIdNotPersisted=true historyRecencyExcluded=true downloadRuntimeFieldsExcluded=true cleanupPending=true");
            return;
        }
        upgradeCleanup(state,record);
    }
    private PackageInfo upgradeIdentity() throws Exception {
        PackageManager manager = getTargetContext().getPackageManager();
        PackageInfo info = manager.getPackageInfo(getTargetContext().getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES);
        require("cn.czzu.mica".equals(info.packageName) && "cn.czzu.mica".equals(BuildConfig.APPLICATION_ID),"target package identity");
        require(!BuildConfig.DEBUG && (info.applicationInfo.flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0,"release is not debuggable");
        require(info.signingInfo != null && !info.signingInfo.hasMultipleSigners(),"single current signing certificate");
        Signature[] signatures = info.signingInfo.getApkContentsSigners();
        require(signatures != null && signatures.length == 1 && UPGRADE_SIGNER.equals(upgradeSha(signatures[0].toByteArray())),"pinned public signing certificate");
        note("UPGRADE_IDENTITY package=PASS release=PASS signer=PASS");
        return info;
    }
    private void upgradePrepare(PackageInfo installed, JsonObject state) throws Exception {
        upgradeStep = "preflight";
        require("0.2.0".equals(installed.versionName) && installed.getLongVersionCode() == 2 && "0.2.0".equals(BuildConfig.VERSION_NAME) && BuildConfig.VERSION_CODE == 2,"prepare runs on actual old release");
        require(!new File(activity.getFilesDir(),UPGRADE_RECORD).exists(),"cleanup existing test record before another prepare");
        require(state.getAsJsonObject("settings").get("restoreSession").getAsBoolean(),"session restore must already be enabled");
        require(!state.getAsJsonObject("settings").get("webDebugging").getAsBoolean(),"temporary remote inspection must already be off");
        require(state.getAsJsonArray("tabs").size() < 40 && upgradeHttpTabs(state,"").size() < 20,"legacy session has spare tab capacity");
        require(state.getAsJsonArray("bookmarks").size() < 2000 && state.getAsJsonArray("history").size() < 2000 && state.getAsJsonArray("scripts").size() < 50,"creation cannot evict old user data");
        for (JsonElement item : state.getAsJsonArray("downloads")) require(!List.of("queued","downloading").contains(item.getAsJsonObject().get("status").getAsString()),"wait for existing downloads before preparing");
        JsonObject record = new JsonObject();
        record.addProperty("schema",1); record.addProperty("runId",UUID.randomUUID().toString()); record.addProperty("status","preparing");
        record.addProperty("previousVersion","0.2.0"); record.addProperty("previousVersionCode",2); record.addProperty("signerSha256",UPGRADE_SIGNER);
        record.addProperty("originalActiveId",state.get("activeId").getAsString());
        JsonObject active = upgradeFind(state.getAsJsonArray("tabs"),"id",state.get("activeId").getAsString());
        require(active != null,"original active tab exists");
        record.addProperty("originalActiveUrlSha256",upgradeHash(active.get("url")));
        int occurrence = 0;
        for (JsonElement item : state.getAsJsonArray("tabs")) { JsonObject tab = item.getAsJsonObject(); if (tab.get("id").equals(active.get("id"))) break; if (tab.get("url").equals(active.get("url"))) occurrence++; }
        record.addProperty("originalActiveUrlOccurrence",occurrence);
        record.addProperty("bookmarkCreated",false); record.addProperty("tabId",""); record.addProperty("scriptId","");
        record.add("oldData",upgradeDigests(state,record)); record.add("originalFiles",upgradeFileDigests());
        writeUpgradeRecord(record);
        String ownUrl = upgradeUrl(record);
        require(upgradeFind(state.getAsJsonArray("bookmarks"),"url",ownUrl) == null && upgradeFind(state.getAsJsonArray("tabs"),"url",ownUrl) == null,"random test namespace unused");
        upgradeStep = "bookmark";
        JsonObject payload = new JsonObject(); payload.addProperty("url",ownUrl);
        require(invoke("bookmark",payload.toString()).getAsBoolean(),"normal bookmark path adds only own test URL");
        record.addProperty("bookmarkCreated",true); writeUpgradeRecord(record);
        upgradeStep = "script-confirmation";
        String source = "// ==UserScript==\n// @name Mica upgrade " + record.get("runId").getAsString() + "\n// @version 1.0\n// @description Disabled cross-version preservation fixture\n// @match https://upgrade.mica.example/*\n// @grant none\n// @run-at document-end\n// @noframes\n// ==/UserScript==\nvoid 0;\n";
        payload = new JsonObject(); payload.addProperty("source",source);
        JsonObject script = invokeDialog("installUserScript",payload.toString(),true).getAsJsonObject();
        require(testId(script.get("id").getAsString()) && !script.get("enabled").getAsBoolean(),"native confirmed script is initially disabled");
        record.addProperty("scriptId",script.get("id").getAsString()); record.addProperty("scriptSha256",upgradeHash(script)); writeUpgradeRecord(record);
        upgradeStep = "fixture-tab";
        String tabId = invoke("newTab","{}").getAsString(); require(testId(tabId),"own tab id valid");
        record.addProperty("tabId",tabId); writeUpgradeRecord(record);
        installUpgradeFixture(tabId,ownUrl);
        payload = new JsonObject(); payload.addProperty("input",ownUrl); invoke("navigate",payload.toString());
        await("upgrade fixture completes","window.__lastNativeSnapshot&&window.__lastNativeSnapshot.tabs.some(t=>t.id===" + SafeHttp.JSON.toJson(tabId) + "&&t.title==='Mica upgrade fixture'&&!t.loading)",12000);
        upgradeStep = "persist";
        upgradePersistAndSync();
        state = invoke("snapshot","{}").getAsJsonObject();
        JsonObject bookmark = upgradeFind(state.getAsJsonArray("bookmarks"),"url",ownUrl);
        require(bookmark != null,"own bookmark remains persisted");
        record.addProperty("bookmarkSha256",upgradeHash(bookmark));
        require(upgradeCompare(record.getAsJsonObject("oldData"),upgradeDigests(state,record)),"preparation preserved every old user category");
        record.addProperty("preparedHttpTabsSha256",upgradeHash(upgradeHttpTabs(state,"")));
        record.add("preparedFiles",upgradeFileDigests()); record.addProperty("status","ready"); writeUpgradeRecord(record);
        // A second synchronous barrier closes the apply()/onPause window without destroying the record or test data.
        upgradePersistAndSync();
        require(upgradeCompare(record.getAsJsonObject("oldData"),upgradeDigests(invoke("snapshot","{}").getAsJsonObject(),record)),"old data still unchanged before close");
        record.add("preparedFiles",upgradeFileDigests()); writeUpgradeRecord(record);
        require("ready".equals(readUpgradeRecord().get("status").getAsString()),"dedicated integrity record is durable");
        upgradeStep = "complete";
        note("UPGRADE_PREPARED previous=0.2.0 previousCode=2 bookmark=true scripts=true settings=true tabs=true history=true downloads=true profiles=true signer=PASS record=true network=none legacyEmptyTabsAndActiveIdNotPersisted=true historyRecencyExcluded=true downloadRuntimeFieldsExcluded=true cleanupPending=true");
    }
    private void upgradeCleanup(JsonObject state, JsonObject record) throws Exception {
        upgradeStep = "cleanup-preflight";
        String ownUrl = upgradeUrl(record), scriptId = record.get("scriptId").getAsString(), ownTabId = record.get("tabId").getAsString();
        JsonObject before = upgradeDigests(state,record);
        boolean oldHistory = before.get("history").equals(record.getAsJsonObject("oldData").get("history"));
        require(oldHistory,"old history must be preserved before cleanup");
        JsonObject payload = new JsonObject(); payload.addProperty("url",ownUrl);
        if (upgradeFind(state.getAsJsonArray("bookmarks"),"url",ownUrl) != null) invoke("removeBookmark",payload.toString());
        if (!scriptId.isEmpty() && upgradeFind(state.getAsJsonArray("scripts"),"id",scriptId) != null) { payload = new JsonObject(); payload.addProperty("id",scriptId); invoke("removeUserScript",payload.toString()); }
        List<String> ownTabs = new ArrayList<>();
        for (JsonElement item : state.getAsJsonArray("tabs")) { JsonObject tab = item.getAsJsonObject(); if (ownUrl.equals(tab.get("url").getAsString()) || (!ownTabId.isEmpty() && ownTabId.equals(tab.get("id").getAsString()) && "mica://newtab".equals(tab.get("url").getAsString()))) ownTabs.add(tab.get("id").getAsString()); }
        require(ownTabs.size() <= 1,"own UUID tab is unambiguous");
        for (String id : ownTabs) { payload = new JsonObject(); payload.addProperty("id",id); invoke("closeTab",payload.toString()); }
        // There is deliberately no clearHistory call. Remove only the UUID fixture's automatic history row.
        AtomicBoolean removedHistory = new AtomicBoolean();
        runOnMainSync(() -> { try {
            @SuppressWarnings("unchecked") List<Map<String,Object>> history = (List<Map<String,Object>>)privateField(activity,"history");
            removedHistory.set(history.removeIf(item -> ownUrl.equals(item.get("url"))));
            java.lang.reflect.Method save = MainActivity.class.getDeclaredMethod("saveLocal"); save.setAccessible(true); save.invoke(activity);
        } catch (Exception error) { throw new IllegalStateException("own history cleanup failed"); } });
        state = invoke("snapshot","{}").getAsJsonObject();
        String original = record.get("originalActiveId").getAsString(), restore = null; boolean fallback = false;
        if (upgradeFind(state.getAsJsonArray("tabs"),"id",original) != null) restore = original;
        else {
            int target = record.get("originalActiveUrlOccurrence").getAsInt(), seen = 0;
            for (JsonElement item : state.getAsJsonArray("tabs")) { JsonObject tab = item.getAsJsonObject(); if (upgradeHash(tab.get("url")).equals(record.get("originalActiveUrlSha256").getAsString())) { if (seen++ == target) { restore = tab.get("id").getAsString(); fallback = true; break; } } }
        }
        if (restore != null) { payload = new JsonObject(); payload.addProperty("id",restore); invoke("switchTab",payload.toString()); }
        upgradePersistAndSync();
        state = invoke("snapshot","{}").getAsJsonObject();
        JsonObject after = upgradeDigests(state,record);
        require(upgradeCompare(before,after),"cleanup preserves all unrelated current user data");
        require(upgradeFind(state.getAsJsonArray("bookmarks"),"url",ownUrl) == null && (scriptId.isEmpty() || upgradeFind(state.getAsJsonArray("scripts"),"id",scriptId) == null) && upgradeFind(state.getAsJsonArray("tabs"),"url",ownUrl) == null,"only own fixture entries removed");
        require(new File(activity.getFilesDir(),UPGRADE_RECORD).delete(),"only dedicated upgrade record deleted");
        upgradeStep = "complete";
        note("UPGRADE_CLEANED bookmark=true scripts=true tabs=true settings=true ownHistoryRemoved=" + removedHistory.get() + " oldHistoryPreserved=true oldUserDataPreserved=true recordRemoved=true legacyActiveFallback=" + fallback + " legacyActiveUnavailable=" + (restore == null) + " legacyEmptyTabsAndActiveIdNotPersisted=true");
    }
    private void upgradeOperationsBarrier() throws Exception {
        ((ExecutorService)privateField(activity,"operations")).submit(() -> {}).get(15,TimeUnit.SECONDS);
    }
    private void upgradePersistAndSync() throws Exception {
        runOnMainSync(() -> { callActivityOnPause(activity); callActivityOnResume(activity); });
        upgradeOperationsBarrier();
        SharedPreferences preferences = (SharedPreferences)privateField(activity,"preferences");
        require(preferences.edit().commit(),"native preferences apply is synchronously durable");
        waitForIdleSync();
    }
    private JsonObject upgradeDigests(JsonObject state, JsonObject record) throws Exception {
        JsonObject result = new JsonObject(); String ownUrl = upgradeUrl(record), ownScript = record.get("scriptId").getAsString();
        for (String category : List.of("settings","bookmarks","history","scripts","downloads","profiles")) {
            JsonElement value = state.get(category); require(value != null,"required snapshot category exists");
            if (value.isJsonArray()) {
                List<String> normalized = new ArrayList<>(); JsonArray ordered = new JsonArray();
                for (JsonElement item : value.getAsJsonArray()) {
                    JsonObject row = item.getAsJsonObject();
                    if ((category.equals("bookmarks") || category.equals("history")) && ownUrl.equals(row.get("url").getAsString())) continue;
                    if (category.equals("scripts") && row.get("id").getAsString().equals(ownScript)) continue;
                    JsonObject copy = row.deepCopy();
                    if (category.equals("history")) copy.remove("time");
                    if (category.equals("downloads")) {
                        boolean completed = "completed".equals(copy.get("status").getAsString());
                        for (String key : List.of("speed","error","path","connections")) copy.remove(key);
                        if (!completed) { copy.remove("received"); copy.remove("total"); }
                        copy.addProperty("status",completed ? "completed" : "unfinished");
                    }
                    ordered.add(copy); normalized.add(upgradeCanonical(copy));
                }
                if (category.equals("history") || category.equals("profiles")) { Collections.sort(normalized); result.addProperty(category,upgradeHash(SafeHttp.JSON.toJsonTree(normalized))); }
                else result.addProperty(category,upgradeHash(ordered));
            } else result.addProperty(category,upgradeHash(value));
        }
        result.addProperty("tabs",upgradeHash(upgradeHttpTabs(state,ownUrl)));
        File sourceFile = new File(activity.getFilesDir(),"userscripts.json"); JsonArray sourceRows = new JsonArray();
        if (sourceFile.isFile()) try (FileInputStream input = new FileInputStream(sourceFile)) {
            JsonArray stored = SafeHttp.JSON.fromJson(new String(SafeHttp.limited(input,UserScripts.STORAGE_LIMIT),StandardCharsets.UTF_8),JsonArray.class);
            require(stored != null,"private script source JSON valid");
            for (JsonElement row : stored) if (!ownScript.equals(row.getAsJsonObject().get("id").getAsString())) sourceRows.add(row);
        }
        result.addProperty("scriptSources",upgradeHash(sourceRows));
        result.addProperty("profileSources",upgradeProfileFiles());
        return result;
    }
    private boolean upgradeCompare(JsonObject expected, JsonObject actual) {
        boolean all = expected.keySet().equals(actual.keySet());
        for (String key : expected.keySet()) { boolean matches = expected.get(key).equals(actual.get(key)); note("UPGRADE_PRESERVED category=" + key + " value=" + matches); all &= matches; }
        return all;
    }
    private JsonArray upgradeHttpTabs(JsonObject state, String excludedUrl) {
        JsonArray result = new JsonArray();
        for (JsonElement item : state.getAsJsonArray("tabs")) {
            JsonObject tab = item.getAsJsonObject(); String url = tab.get("url").getAsString();
            if (url.equals(excludedUrl) || !SafeHttp.webUrl(url)) continue;
            JsonObject row = new JsonObject(); row.add("url",tab.get("url")); row.add("title",tab.get("title")); result.add(row);
        }
        return result;
    }
    private static JsonObject upgradeFind(JsonArray array, String key, String value) {
        JsonObject found = null;
        for (JsonElement item : array) { JsonObject row = item.getAsJsonObject(); if (row.has(key) && value.equals(row.get(key).getAsString())) { require(found == null,"own test identity must be unique"); found = row; } }
        return found;
    }
    private static String upgradeUrl(JsonObject record) { return "https://upgrade.mica.example/?mica_upgrade=" + record.get("runId").getAsString(); }
    private JsonObject upgradeFileDigests() throws Exception {
        JsonObject files = new JsonObject();
        files.addProperty("preferences",upgradeFileSha(new File(new File(activity.getApplicationInfo().dataDir,"shared_prefs"),"mica-local-v1.xml")));
        files.addProperty("scripts",upgradeFileSha(new File(activity.getFilesDir(),"userscripts.json")));
        files.addProperty("downloads",upgradeFileSha(new File(activity.getFilesDir(),"downloads.json")));
        files.addProperty("profiles",upgradeProfileFiles());
        return files;
    }
    private String upgradeProfileFiles() throws Exception {
        File directory = new File(activity.getFilesDir(),"profiles"); File[] files = directory.listFiles();
        List<String> hashes = new ArrayList<>();
        if (files != null) for (File file : files) if (file.getName().matches("[0-9a-f-]{36}\\.json")) { require(file.getCanonicalFile().getParentFile().equals(directory.getCanonicalFile()),"profile file remains private"); hashes.add(file.getName() + ":" + upgradeFileSha(file)); }
        Collections.sort(hashes); return upgradeHash(SafeHttp.JSON.toJsonTree(hashes));
    }
    private static String upgradeFileSha(File file) throws Exception {
        if (!file.exists()) return "absent";
        require(file.isFile() && file.length() <= 32L * 1024 * 1024,"bounded private state file");
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        try (FileInputStream input = new FileInputStream(file)) { byte[] buffer = new byte[16384]; int read; while ((read = input.read(buffer)) != -1) hash.update(buffer,0,read); }
        return upgradeHex(hash.digest());
    }
    private static String upgradeHash(JsonElement value) throws Exception { return upgradeSha(upgradeCanonical(value).getBytes(StandardCharsets.UTF_8)); }
    private static String upgradeSha(byte[] value) throws Exception { return upgradeHex(MessageDigest.getInstance("SHA-256").digest(value)); }
    private static String upgradeHex(byte[] bytes) { StringBuilder value = new StringBuilder(); for (byte item : bytes) value.append(String.format(Locale.ROOT,"%02x",item & 255)); return value.toString(); }
    private static String upgradeCanonical(JsonElement value) {
        if (value == null || value.isJsonNull()) return "null";
        if (value.isJsonObject()) { List<String> keys = new ArrayList<>(value.getAsJsonObject().keySet()); Collections.sort(keys); StringBuilder text = new StringBuilder("{"); for (String key : keys) { if (text.length() > 1) text.append(','); text.append(SafeHttp.JSON.toJson(key)).append(':').append(upgradeCanonical(value.getAsJsonObject().get(key))); } return text.append('}').toString(); }
        if (value.isJsonArray()) { StringBuilder text = new StringBuilder("["); for (JsonElement item : value.getAsJsonArray()) { if (text.length() > 1) text.append(','); text.append(upgradeCanonical(item)); } return text.append(']').toString(); }
        return value.toString();
    }
    private void writeUpgradeRecord(JsonObject record) throws Exception {
        record.remove("integritySha256"); record.addProperty("integritySha256",upgradeHash(record));
        File destination = new File(activity.getFilesDir(),UPGRADE_RECORD), temporary = new File(activity.getFilesDir(),UPGRADE_RECORD + ".tmp");
        byte[] bytes = upgradeCanonical(record).getBytes(StandardCharsets.UTF_8); require(bytes.length < 128 * 1024,"record contains only bounded test identities and digests");
        try (FileOutputStream output = new FileOutputStream(temporary)) { output.write(bytes); output.getFD().sync(); }
        java.nio.file.Files.move(temporary.toPath(),destination.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
    private JsonObject readUpgradeRecord() throws Exception {
        File file = new File(activity.getFilesDir(),UPGRADE_RECORD); require(file.isFile(),"prepared upgrade record exists");
        JsonObject record;
        try (FileInputStream input = new FileInputStream(file)) { record = SafeHttp.JSON.fromJson(new String(SafeHttp.limited(input,128 * 1024),StandardCharsets.UTF_8),JsonObject.class); }
        require(record != null && record.has("integritySha256"),"record structure exists");
        JsonObject body = record.deepCopy(); String expected = body.remove("integritySha256").getAsString();
        require(upgradeHash(body).equals(expected) && body.get("schema").getAsInt() == 1 && testId(body.get("runId").getAsString()),"canonical record integrity verified");
        require(body.get("scriptId").getAsString().isEmpty() || testId(body.get("scriptId").getAsString()),"record own script id valid");
        require(body.get("tabId").getAsString().isEmpty() || testId(body.get("tabId").getAsString()),"record own tab id valid");
        note("UPGRADE_RECORD integrity=PASS"); return record;
    }
    /** Test APK only: all requests on this freshly-created UUID tab are memory responses, never the network. */
    private void installUpgradeFixture(String tabId, String exactUrl) {
        runOnMainSync(() -> { try {
            Object selected = null;
            for (Object tab : (List<?>)privateField(activity,"tabs")) if (tabId.equals(privateField(tab,"id"))) selected = tab;
            require(selected != null,"own fixture tab exists");
            java.lang.reflect.Method attach = MainActivity.class.getDeclaredMethod("attach",selected.getClass()); attach.setAccessible(true); attach.invoke(activity,selected);
            WebView page = (WebView)privateField(selected,"view"); android.webkit.WebViewClient original = page.getWebViewClient();
            page.setWebViewClient(new android.webkit.WebViewClient() {
                @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view,android.webkit.WebResourceRequest request) {
                    boolean own = exactUrl.equals(request.getUrl().toString()); String html = own ? "<!doctype html><meta charset=utf-8><title>Mica upgrade fixture</title><body>Offline upgrade fixture</body>" : "Blocked";
                    return new android.webkit.WebResourceResponse("text/html","UTF-8",own ? 200 : 403,own ? "OK" : "Blocked",Map.of("Cache-Control","no-store"),new java.io.ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)));
                }
                @Override public boolean shouldOverrideUrlLoading(WebView view,android.webkit.WebResourceRequest request) { return !exactUrl.equals(request.getUrl().toString()) || original.shouldOverrideUrlLoading(view,request); }
                @Override public void onPageStarted(WebView view,String url,Bitmap icon) { original.onPageStarted(view,url,icon); }
                @Override public void onPageFinished(WebView view,String url) { original.onPageFinished(view,url); }
                @Override public void doUpdateVisitedHistory(WebView view,String url,boolean reload) { original.doUpdateVisitedHistory(view,url,reload); }
                @Override public void onReceivedError(WebView view,android.webkit.WebResourceRequest request,android.webkit.WebResourceError error) { original.onReceivedError(view,request,error); }
                @Override public void onReceivedHttpError(WebView view,android.webkit.WebResourceRequest request,android.webkit.WebResourceResponse response) { original.onReceivedHttpError(view,request,response); }
                @Override public void onReceivedSslError(WebView view,android.webkit.SslErrorHandler handler,android.net.http.SslError error) { original.onReceivedSslError(view,handler,error); }
                @Override public boolean onRenderProcessGone(WebView view,android.webkit.RenderProcessGoneDetail detail) { return original.onRenderProcessGone(view,detail); }
            });
        } catch (Exception error) { throw new IllegalStateException("upgrade fixture setup failed"); } });
    }

    /** Optional release-compatible feature checks; no private subscription or release endpoint is used. */
    private void runFeatures(JsonObject initial) throws Exception {
        JsonObject savedSettings = initial.getAsJsonObject("settings").deepCopy();
        String originalTab = initial.get("activeId").getAsString(), testTab = null, scriptId = null, credentialId = null;
        String attribute = "data-mica-feature-" + UUID.randomUUID().toString().replace("-","");
        String source = "// ==UserScript==\n// @name Mica on-device feature test\n// @version 1.0\n// @description Benign exact-host attribute counter\n// @match https://feature.mica.example/*\n// @grant none\n// @run-at document-end\n// @noframes\n// ==/UserScript==\n" +
            "document.documentElement.setAttribute(" + SafeHttp.JSON.toJson(attribute) + ",String(Number(document.documentElement.getAttribute(" + SafeHttp.JSON.toJson(attribute) + ")||0)+1));";
        boolean scriptRemoved = false, tabRemoved = false, settingsRestored = false, credentialRemoved = false;
        try {
            require(initial.has("scripts") && initial.get("scripts").isJsonArray(),"script summaries exist");
            require(!savedSettings.get("webDebugging").getAsBoolean(),"remote inspection is off on startup");
            require(!nativeDebugging(),"native remote inspection flag is off on startup");
            for (JsonElement item : initial.getAsJsonArray("scripts")) require(!item.getAsJsonObject().has("source"),"existing snapshot has no script source");
            invoke("settings","{\"developerMode\":false}");
            reject("openDevTools","{}"); reject("settings","{\"webDebugging\":true}"); reject("settings","{\"developerMode\":\"true\"}");
            invoke("settings","{\"developerMode\":true}");
            require(featureSettings().get("developerMode").getAsBoolean(),"developer mode is explicitly enabled");
            invokeDialog("settings","{\"webDebugging\":true}",false);
            require(!featureSettings().get("webDebugging").getAsBoolean() && !nativeDebugging(),"cancel does not enable debugging");
            invokeDialog("settings","{\"webDebugging\":true}",true);
            require(featureSettings().get("webDebugging").getAsBoolean() && nativeDebugging(),"native confirmed inspection is enabled only in developer mode");
            runOnMainSync(() -> callActivityOnPause(activity));
            require(!nativeDebugging(),"onPause immediately disables native debugging");
            runOnMainSync(() -> callActivityOnResume(activity));
            require(!featureSettings().get("webDebugging").getAsBoolean(),"debugging stays off on resume");
            invokeDialog("settings","{\"webDebugging\":true}",true);
            invoke("settings","{\"developerMode\":false}");
            require(!nativeDebugging() && !featureSettings().get("webDebugging").getAsBoolean(),"developer off immediately disables inspection");
            note("FEATURE_DEVELOPER_GUARDS_OK");

            JsonObject dns = new JsonObject(); dns.addProperty("dns","127.0.0.1"); reject("settings",dns.toString());
            // Unreachable upstream (public IP with closed DoH port 1) must be rejected by preflight without changing settings.
            dns.addProperty("dns","https://223.5.5.5:1/dns-query"); reject("settings",dns.toString());
            require("".equals(featureSettings().get("dns").getAsString()),"failed custom DNS does not persist");
            Object micaProxy = privateField(activity,"proxy");
            java.lang.reflect.Method availableMethod = micaProxy.getClass().getDeclaredMethod("available"); availableMethod.setAccessible(true);
            boolean coreAvailable = (boolean)availableMethod.invoke(micaProxy);
            if (coreAvailable) {
                // Verified DoH applies over HTTPS 443 and commits only after live resolution succeeds.
                dns.addProperty("dns","https://dns.alidns.com/dns-query"); invoke("settings",dns.toString());
                require("https://dns.alidns.com/dns-query".equals(featureSettings().get("dns").getAsString()),"verified DoH persisted");
                // Failing to switch away from a working DoH keeps the working setting and resolver.
                dns.addProperty("dns","https://223.5.5.5:1/dns-query"); reject("settings",dns.toString());
                require("https://dns.alidns.com/dns-query".equals(featureSettings().get("dns").getAsString()),"failed switch keeps previous DoH");
            } else {
                // Non-arm64 test environments without mihomo still must not persist unapplied DNS.
                dns.addProperty("dns","https://dns.alidns.com/dns-query"); reject("settings",dns.toString());
                require("".equals(featureSettings().get("dns").getAsString()),"missing core leaves system DNS active");
            }
            dns.addProperty("dns",""); invoke("settings",dns.toString());
            require("".equals(featureSettings().get("dns").getAsString()),"custom DNS cleared");
            note("FEATURE_CUSTOM_DNS_OK");

            JsonObject searchNav = new JsonObject(); searchNav.addProperty("input","@google mica 浏览器");
            invoke("navigate",searchNav.toString());
            JsonObject searchState = invoke("snapshot","{}").getAsJsonObject();
            JsonArray queries = searchState.getAsJsonArray("searchQueries");
            require(queries != null && queries.size() == 1 && "mica 浏览器".equals(queries.get(0).getAsJsonObject().get("text").getAsString()),
                "search query recorded without engine shortcut");
            long searchRevision = searchState.get("searchQueryRevision").getAsLong();
            JsonObject removeQuery = new JsonObject(); removeQuery.add("indices",SafeHttp.JSON.toJsonTree(List.of(0))); removeQuery.addProperty("revision",searchRevision - 1);
            reject("removeSearchQueries",removeQuery.toString());
            removeQuery.addProperty("revision",searchRevision); invoke("removeSearchQueries",removeQuery.toString());
            JsonObject afterSearchRemoval = invoke("snapshot","{}").getAsJsonObject();
            require(afterSearchRemoval.getAsJsonArray("searchQueries").size() == 0 && afterSearchRemoval.get("searchQueryRevision").getAsLong() == searchRevision + 1,"search query removed once");
            invoke("navigate","{\"input\":\"mica://newtab\"}");
            note("FEATURE_SEARCH_HISTORY_OK");

            require("magpie://import?name=Krill&key=demo".equals(SafeHttp.externalSchemeUrl("magpie://import?name=Krill&key=demo"))
                && SafeHttp.externalSchemeUrl("file:///sdcard/a.apk") == null
                && SafeHttp.externalSchemeUrl("javascript:alert(1)") == null, "external scheme boundary");
            JsonObject cred = new JsonObject(); cred.addProperty("label","Feature Vault"); cred.addProperty("url","https://feature.mica.example/login");
            cred.addProperty("username","feature-user"); cred.addProperty("password","Feature-Pass-9");
            JsonObject saveCred = new JsonObject(); saveCred.addProperty("revision",0); saveCred.add("credential",cred);
            credentialId = invoke("saveCredential",saveCred.toString()).getAsJsonObject().get("id").getAsString();
            JsonObject credSnap = invoke("snapshot","{}").getAsJsonObject();
            require(credSnap.getAsJsonArray("credentials").size() >= 1, "credential saved");
            require(!SafeHttp.JSON.toJson(credSnap).contains("Feature-Pass-9"),
                "credential metadata hides password");
            JsonObject badRev = new JsonObject(); badRev.addProperty("revision",0); badRev.addProperty("id",credentialId);
            reject("removeCredential",badRev.toString());
            note("FEATURE_CREDENTIAL_VAULT_OK");
            String backupPlain = "{\"format\":\"mica-backup-v2\",\"exported\":1798113600000,\"bookmarks\":[],\"history\":[],\"searchQueries\":[],\"credentials\":[],\"scripts\":[],\"settings\":{},\"startSettings\":null}";
            String backupContainer = BackupCrypto.encrypt(backupPlain,"backup-passphrase");
            require(BackupStore.parseBackup(backupContainer,"backup-passphrase").get("encrypted").getAsBoolean(),"encrypted backup readable on device");
            require(invoke("cancelBackup","{}").isJsonNull(),"backup staging cancel");
            note("FEATURE_BACKUP_OK");

            assertFeatureTheme("dark",true); assertFeatureTheme("light",false);
            boolean systemDark = (android.content.res.Resources.getSystem().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            assertFeatureTheme("system",systemDark); note("FEATURE_NATIVE_THEMES_OK");

            JsonObject payload = new JsonObject(); payload.addProperty("source",source);
            JsonObject preview = invoke("previewUserScript",payload.toString()).getAsJsonObject();
            require(preview.size() == 8 && !preview.has("source") && !preview.has("id") && !preview.has("enabled"),"preview returns only supported metadata");
            require(preview.getAsJsonArray("matches").size() == 1 && "https://feature.mica.example/*".equals(preview.getAsJsonArray("matches").get(0).getAsString()),"preview preserves exact host match pattern");
            JsonObject unsafe = new JsonObject(); unsafe.addProperty("source",source.replace("@grant none","@grant GM_xmlhttpRequest")); reject("previewUserScript",unsafe.toString());
            int before = invoke("snapshot","{}").getAsJsonObject().getAsJsonArray("scripts").size();
            require(invokeDialog("installUserScript",payload.toString(),false).isJsonNull(),"native cancel returns null");
            require(invoke("snapshot","{}").getAsJsonObject().getAsJsonArray("scripts").size() == before,"native cancel does not install");
            JsonObject installed = invokeDialog("installUserScript",payload.toString(),true).getAsJsonObject(); scriptId = installed.get("id").getAsString();
            require(UserScripts.validId(scriptId) && !installed.get("enabled").getAsBoolean() && !installed.has("source"),"confirmed install is disabled with random private id");
            require(new UserScripts(activity.getFilesDir(), scriptRuntime()).snapshot().size() == before + 1,"private store persists confirmed install");
            note("FEATURE_NATIVE_SCRIPT_CONFIRM_OK");

            testTab = invoke("newTab","{}").getAsString(); require(testId(testTab),"feature tab id is valid");
            installFeatureFixture(testTab);
            JsonObject navigation = new JsonObject(); navigation.addProperty("input","https://feature.mica.example/?mica_feature=" + UUID.randomUUID()); invoke("navigate",navigation.toString());
            featureStep = "first-page-load";
            WebView page = awaitFeaturePage("feature.mica.example");
            awaitPage(page,"location.hostname==='feature.mica.example'&&document.readyState==='complete'&&document.body&&document.body.innerText.includes('Mica in-memory feature fixture')",10000);
            note("FEATURE_NATIVE_FIXTURE_LOADED network=none");
            JsonObject credSnap2 = invoke("snapshot","{}").getAsJsonObject();
            JsonObject credTab = null;
            for (JsonElement item : credSnap2.getAsJsonArray("tabs")) if (testTab.equals(item.getAsJsonObject().get("id").getAsString())) credTab = item.getAsJsonObject();
            require(credTab != null, "credential test tab exists");
            JsonObject formArgs = new JsonObject(); formArgs.addProperty("tabId",testTab);
            formArgs.addProperty("expectedUrl",credTab.get("url").getAsString());
            formArgs.add("viewportRevision",credSnap2.get("viewportRevision"));
            formArgs.add("documentRevision",credTab.get("documentRevision"));
            evaluate(page,"document.body.insertAdjacentHTML('beforeend','<form><input name=login type=text><input name=pw type=password></form>')");
            formArgs.addProperty("id",credentialId);
            JsonObject fillOut = invoke("fillCredential",formArgs.toString()).getAsJsonObject();
            require(fillOut.get("filledPassword").getAsBoolean() && "\"Feature-Pass-9\"".equals(evaluate(page,"document.querySelector('[name=pw]').value")),
                "credential fill wrote password into page");
            formArgs.remove("id");
            JsonObject captured = invoke("captureCredential",formArgs.toString()).getAsJsonObject();
            require("feature-user".equals(captured.get("username").getAsString()) && "Feature-Pass-9".equals(captured.get("password").getAsString()),
                "credential capture read login form");
            note("FEATURE_CREDENTIAL_FORM_OK");
            require("null".equals(evaluate(page,"document.documentElement.getAttribute(" + SafeHttp.JSON.toJson(attribute) + ")")),"new install never runs until explicitly enabled");
            require("\"undefined\"".equals(evaluate(page,"typeof window.MicaAndroid")),"script page has no native bridge");
            JsonObject toggle = new JsonObject(); toggle.addProperty("id",scriptId); toggle.addProperty("enabled",true); invoke("setUserScriptEnabled",toggle.toString());
            require(ownStoredScript(scriptId).get("enabled").getAsBoolean(),"enable persists privately");
            featureStep = "enabled-script-reload";
            invoke("reload","{}"); awaitPage(page,"document.documentElement&&document.documentElement.getAttribute(" + SafeHttp.JSON.toJson(attribute) + ")==='1'",25000);
            note("FEATURE_SCRIPT_INJECTED_ON_RELOAD");
            String expected = pageUrl(page); AtomicReference<String> repeat = new AtomicReference<>();
            runOnMainSync(() -> { try { repeat.set(((UserScripts)privateField(activity,"userScripts")).injection(expected, new java.util.LinkedHashMap<>())); } catch (Exception error) { throw new IllegalStateException(error); } });
            evaluate(page,repeat.get());
            require("\"1\"".equals(evaluate(page,"document.documentElement.getAttribute(" + SafeHttp.JSON.toJson(attribute) + ")")),"script runs only once per document");
            require("\"undefined\"".equals(evaluate(page,"typeof window.GM_xmlhttpRequest")),"no privileged GM networking API is supplied");
            toggle.addProperty("enabled",false); invoke("setUserScriptEnabled",toggle.toString());
            require(!ownStoredScript(scriptId).get("enabled").getAsBoolean(),"disable persists privately");
            // Existing DOM effects are intentionally retained until an ordinary reload.
            require("\"1\"".equals(evaluate(page,"document.documentElement.getAttribute(" + SafeHttp.JSON.toJson(attribute) + ")")),"disable does not mutate the current page");
            featureStep = "disabled-script-reload";
            invoke("reload","{}");
            awaitPage(page,"document.readyState==='complete'&&document.documentElement&&!document.documentElement.hasAttribute(" + SafeHttp.JSON.toJson(attribute) + ")",25000);
            toggle.addProperty("enabled",true); invoke("setUserScriptEnabled",toggle.toString());
            featureStep = "wrong-host-navigation";
            navigation.addProperty("input","https://feature-other.mica.example/?mica_feature=" + UUID.randomUUID()); invoke("navigate",navigation.toString());
            page = awaitFeaturePage("feature-other.mica.example"); awaitPage(page,"location.hostname==='feature-other.mica.example'&&document.readyState==='complete'&&document.body&&document.body.innerText.includes('Mica in-memory feature fixture')",10000);
            require("null".equals(evaluate(page,"document.documentElement.getAttribute(" + SafeHttp.JSON.toJson(attribute) + ")")),"wrong host does not receive the script");
            require("\"undefined\"".equals(evaluate(page,"typeof window.MicaAndroid")),"wrong host also has no native bridge");
            require("".equals(new UserScripts(activity.getFilesDir(), scriptRuntime()).injection("https://appassets.androidplatform.net/assets/web/index.html", new java.util.LinkedHashMap<>())),"trusted UI is never an injection target");
            for (JsonElement item : invoke("snapshot","{}").getAsJsonObject().getAsJsonArray("scripts")) require(!item.getAsJsonObject().has("source"),"snapshot never exposes source after toggles");
            note("FEATURE_USER_SCRIPT_EXECUTION_OK"); featureStep = "complete";
        } finally {
            if (!featureStep.equals("complete")) {
                try {
                    JsonObject diagnostic = invoke("snapshot","{}").getAsJsonObject();
                    for (JsonElement value : diagnostic.getAsJsonArray("tabs")) {
                        JsonObject tab = value.getAsJsonObject();
                        if (diagnostic.get("activeId").getAsString().equals(tab.get("id").getAsString()))
                            note("FEATURE_PAGE_DIAGNOSTIC loading=" + tab.get("loading") + " errorPresent=" + (tab.has("error") && !tab.get("error").getAsString().isEmpty()));
                    }
                    runOnMainSync(() -> {
                        ViewGroup content = activity.findViewById(android.R.id.content), root = (ViewGroup)content.getChildAt(0);
                        for (int i=0;i<root.getChildCount();i++) if (root.getChildAt(i) instanceof WebView && root.getChildAt(i)!=chrome) {
                            WebView page = (WebView) root.getChildAt(i);
                            note("FEATURE_WEBVIEW_DIAGNOSTIC visible=" + (page.getVisibility()==View.VISIBLE) + " size=" + page.getWidth() + "x" + page.getHeight() + " testHost=" + (page.getUrl()!=null && page.getUrl().startsWith("https://feature.mica.example/")));
                        }
                    });
                    screenshot("feature-failure");
                } catch (Exception | AssertionError ignored) { }
            }
            try {
                runOnMainSync(() -> {
                    try { Object install = privateField(activity,"pendingInstall"), debug = privateField(activity,"pendingDebugging"); if (install instanceof android.app.AlertDialog) ((android.app.AlertDialog)install).cancel(); if (debug instanceof android.app.AlertDialog) ((android.app.AlertDialog)debug).cancel(); }
                    catch (Exception error) { throw new IllegalStateException(error); }
                });
                invoke("settings","{\"developerMode\":false,\"webDebugging\":false,\"dns\":\"\"}");
            } catch (Exception | AssertionError ignored) { }
            if (scriptId == null) scriptRemoved = true;
            else if (UserScripts.validId(scriptId)) {
                try { JsonObject remove = new JsonObject(); remove.addProperty("id",scriptId); invoke("removeUserScript",remove.toString()); scriptRemoved = true; }
                catch (Exception | AssertionError ignored) { }
            }
            if (testTab == null) tabRemoved = true;
            else if (testId(testTab)) {
                try { JsonObject close = new JsonObject(); close.addProperty("id",testTab); invoke("closeTab",close.toString()); JsonObject restore = new JsonObject(); restore.addProperty("id",originalTab); invoke("switchTab",restore.toString()); tabRemoved = true; }
                catch (Exception | AssertionError ignored) { }
            }
            try { if (credentialId != null) removeFeatureCredential(credentialId); credentialRemoved = true; }
            catch (Exception | AssertionError ignored) { }
            try { savedSettings.addProperty("webDebugging",false); invoke("settings",savedSettings.toString()); settingsRestored = !nativeDebugging(); }
            catch (Exception | AssertionError ignored) { }
            cleanupFixtureData();
            try { evaluate(chrome,"(()=>{delete window.__micaFeatureReply;delete window.__nativeTest;delete window.__lastNativeSnapshot;return true})()"); }
            catch (Exception | AssertionError ignored) { }
            note("FEATURE_CLEANUP ownScriptRemoved=" + scriptRemoved + " ownTabClosed=" + tabRemoved + " settingsRestored=" + settingsRestored);
            require(scriptRemoved && tabRemoved && settingsRestored && credentialRemoved,"feature cleanup completed");
        }
    }
    private void removeFeatureCredential(String id) throws Exception {
        JsonObject remove = new JsonObject(); remove.addProperty("id",id);
        remove.add("revision",invoke("snapshot","{}").getAsJsonObject().get("credentialRevision"));
        invoke("removeCredential",remove.toString());
    }
    private void runInstalledMenuAcceptance(JsonObject initial) throws Exception {
        SharedPreferences prefs=(SharedPreferences)privateField(activity,"preferences");
        boolean had=prefs.contains("translationConfig");String encoded=prefs.getString("translationConfig","");
        Object saved=privateField(activity,"translationConfig");
        String tabId=invoke("newTab","{\"isPrivate\":false}").getAsString();
        try {
            installFeatureFixture(tabId);invoke("navigate","{\"input\":\"https://translation.mica.example.org/installed\"}");
            WebView page=awaitFeaturePage("translation.mica.example.org");
            awaitPage(page,"document.body?.innerText.includes('Mica translation acceptance') && document.readyState==='complete'",10000);
            awaitVisible(page);acceptanceNativeMenu(page);
            clickShell("[data-testid=open-translate]");await("translation settings panel","!!document.querySelector('[data-testid=translation-panel]')",5000);
            clickShell("[data-testid=translation-settings-toggle]");setShellValue("select[aria-label=翻译服务]","ai");
            await("custom AI fields","!!document.querySelector('input[aria-label=\"AI 翻译接口\"]')",5000);
            setShellValue("input[aria-label='AI 翻译接口']","https://api.translation.example.org/v1/chat/completions");
            setShellValue("input[aria-label='AI 翻译模型']","fixture-model");setShellValue("input[aria-label='AI 翻译密钥']","fixture-device-key");
            clickShell("[data-testid=translation-settings-save]");
            await("encrypted settings","document.querySelector('[data-testid=translation-settings-message]')?.textContent.includes('加密保存')",5000);
            JsonObject config=invoke("translationSettings","{\"operation\":\"get\"}").getAsJsonObject();
            require(config.get("hasKey").getAsBoolean() && !config.has("apiKey") && !prefs.getString("translationConfig","").contains("fixture-device-key"),"production settings use encrypted key storage");
            require("true".equals(evaluate(chrome,"(()=>{const p=document.querySelector('[data-testid=translation-settings]');return p.scrollWidth<=p.clientWidth})()")),"AI settings fit the device");
            note("MICA_INSTALLED_TRANSLATION_CONFIG_OK encrypted=true keyReadback=false pageTraffic=none");
        } finally {
            runOnMainSync(()->{try{Field f=MainActivity.class.getDeclaredField("translationConfig");f.setAccessible(true);f.set(activity,saved);
                if(had)prefs.edit().putString("translationConfig",encoded).commit();else prefs.edit().remove("translationConfig").commit();
            }catch(Exception e){throw new IllegalStateException(e);}});
            invoke("closeTab",SafeHttp.JSON.toJson(Map.of("id",tabId)));invoke("switchTab",SafeHttp.JSON.toJson(Map.of("id",initial.get("activeId").getAsString())));
            cleanupTranslationFixture();
        }
    }
    private void acceptanceNativeMenu(WebView page) throws Exception {
        credentialTap(credentialBounds(chrome,"[data-testid=more-menu-button]"));
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(privateField(activity,"moreMenu")==null && System.nanoTime()<deadline)liveTick();
        require(privateField(activity,"moreMenu")!=null && onMainVisible(page),"native menu leaves website visible");verifyFixturePixels(page);
        runOnMainSync(()->{try{((android.widget.PopupMenu)privateField(activity,"moreMenu")).dismiss();}catch(Exception e){throw new IllegalStateException(e);}});
        awaitVisible(page);
        for(int i=0;i<20 && !activity.hasWindowFocus();i++)liveTick();
        for(int i=0;i<3;i++)liveTick();
        credentialTap(credentialBounds(chrome,"[data-testid=more-menu-button]"));
        boolean selected=false;deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(!selected && System.nanoTime()<deadline){AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();
            if(root!=null)for(AccessibilityNodeInfo node:root.findAccessibilityNodeInfosByText("页面工具")){
                if(!"页面工具".contentEquals(node.getText()==null?"":node.getText()))continue;
                Rect bounds=new Rect();node.getBoundsInScreen(bounds);if(!bounds.isEmpty()){credentialTap(bounds);selected=true;break;}}
            if(!selected)liveTick();}
        require(selected,"native menu item is touch accessible");await("tools from native menu","!!document.querySelector('[data-testid=open-translate]')",5000);
    }
    private void cleanupTranslationFixture() throws Exception {
        JsonObject snap=invoke("snapshot","{}").getAsJsonObject();JsonArray indices=new JsonArray();
        for(int i=0;i<snap.getAsJsonArray("history").size();i++)if("translation.mica.example.org".equals(android.net.Uri.parse(snap.getAsJsonArray("history").get(i).getAsJsonObject().get("url").getAsString()).getHost()))indices.add(i);
        if(!indices.isEmpty()){JsonObject rm=new JsonObject();rm.add("indices",indices);rm.add("revision",snap.get("historyRevision"));rm.add("tabId",snap.get("activeId"));invoke("removeHistory",rm.toString());}
        ((SharedPreferences)privateField(activity,"preferences")).edit().commit();
    }
    /** Opt-in signed-package acceptance. All page and provider traffic stays in memory. */
    private void runTranslationAcceptance(JsonObject initial) throws Exception {
        SharedPreferences prefs = (SharedPreferences)privateField(activity,"preferences");
        boolean hadConfig = prefs.contains("translationConfig");
        String storedConfig = prefs.getString("translationConfig","");
        Object savedConfig = privateField(activity,"translationConfig"), route = SafeHttp.translationRoute();
        require(route != null,"network route available");
        Field dnsField = route.getClass().getDeclaredField("dns"), clientField = route.getClass().getDeclaredField("management");
        dnsField.setAccessible(true); clientField.setAccessible(true);
        Object savedDns = dnsField.get(route), savedClient = clientField.get(route);
        java.util.concurrent.atomic.AtomicInteger google = new java.util.concurrent.atomic.AtomicInteger(), ai = new java.util.concurrent.atomic.AtomicInteger();
        AtomicBoolean unsafe = new AtomicBoolean();
        List<String> sent = Collections.synchronizedList(new ArrayList<>());
        OkHttpClient client = new OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).addInterceptor(chain -> {
            Request request = chain.request(); String host = request.url().host(), text;
            if (!List.of("translate.googleapis.com","api.translation.example.org").contains(host)) throw new java.io.IOException("fixture host rejected");
            if ("translate.googleapis.com".equals(host)) {
                okhttp3.FormBody form = (okhttp3.FormBody)request.body(); text = "";
                for (int i=0;i<form.size();i++) if (form.name(i).equals("q")) text=form.value(i);
                if (request.header("Authorization") != null) unsafe.set(true);
                google.incrementAndGet();
            } else {
                okio.Buffer body = new okio.Buffer(); request.body().writeTo(body);
                JsonObject json = SafeHttp.JSON.fromJson(body.readUtf8(),JsonObject.class);
                text = json.getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString();
                if (!"Bearer fixture-device-key".equals(request.header("Authorization")) || !"fixture-model".equals(json.get("model").getAsString())) unsafe.set(true);
                ai.incrementAndGet();
            }
            if (text.contains("PRIVATE_") || request.header("Cookie") != null || request.header("Referer") != null || text.contains("translation.mica")) unsafe.set(true);
            sent.add(text);
            String body = host.equals("translate.googleapis.com") ? "[[[\"Translated fixture.\"]]]" : "{\"choices\":[{\"message\":{\"content\":\"AI translated fixture.\"},\"finish_reason\":\"stop\"}]}";
            return new Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(okhttp3.ResponseBody.create(body,okhttp3.MediaType.get("application/json"))).build();
        }).build();
        String tabId = invoke("newTab","{\"isPrivate\":false}").getAsString();
        try {
            dnsField.set(route,(okhttp3.Dns)host -> {
                if (!List.of("translate.googleapis.com","api.translation.example.org").contains(host)) throw new java.net.UnknownHostException("fixture only");
                return List.of(InetAddress.getByAddress(new byte[]{8,8,8,8}));
            });
            clientField.set(route,client);
            invoke("translationSettings","{\"operation\":\"save\",\"settings\":{\"provider\":\"google\",\"endpoint\":\"\",\"model\":\"\",\"clearKey\":true,\"autoTranslate\":false}}");
            installFeatureFixture(tabId);
            invoke("navigate","{\"input\":\"https://translation.mica.example.org/article\"}");
            WebView page = awaitFeaturePage("translation.mica.example.org");
            awaitPage(page,"document.body?.innerText.includes('Mica translation acceptance') && document.readyState==='complete'",10000);
            awaitVisible(page);
            require("\"undefined\"".equals(evaluate(page,"typeof window.MicaAndroid")),"no translation bridge on website");
            require(sent.isEmpty(),"translation sends nothing before consent");
            acceptanceNativeMenu(page);
            clickShell("[data-testid=open-translate]");
            await("translation panel","!!document.querySelector('[data-testid=translation-panel]')",5000);
            clickShell("[data-testid=translation-consent]"); clickShell("[data-testid=confirm-translate]");
            await("Google translation","document.querySelector('[data-testid=translation-status]')?.textContent.includes('翻译完成')",12000);
            require("3".equals(evaluate(page,"document.querySelectorAll('[data-mica-translation]').length")),"bilingual paragraphs applied in same page");
            require(google.get()==2 && sent.size()==2 && !unsafe.get(),"deduplication and private-field exclusions");
            clickShell("[data-testid=restore-translate]");
            awaitPage(page,"document.querySelectorAll('[data-mica-translation]').length===0",5000);
            clickShell("[data-testid=translation-settings-toggle]");
            setShellValue("select[aria-label=翻译服务]","ai");
            await("custom AI fields","!!document.querySelector('input[aria-label=\"AI 翻译接口\"]')",5000);
            setShellValue("input[aria-label='AI 翻译接口']","https://api.translation.example.org/v1/chat/completions");
            setShellValue("input[aria-label='AI 翻译模型']","fixture-model");
            setShellValue("input[aria-label='AI 翻译密钥']","fixture-device-key");
            clickShell("[data-testid=translation-settings-save]");
            await("encrypted AI configuration","document.querySelector('[data-testid=translation-settings-message]')?.textContent.includes('加密保存')",5000);
            JsonObject config = invoke("translationSettings","{\"operation\":\"get\"}").getAsJsonObject();
            require(config.get("hasKey").getAsBoolean() && !config.has("apiKey") && !prefs.getString("translationConfig","").contains("fixture-device-key"),"key encrypted and never returned to UI");
            int beforeTest = sent.size(); clickShell("[data-testid=translation-settings-test]");
            await("AI synthetic connection test","document.querySelector('[data-testid=translation-settings-message]')?.textContent.includes('连接成功')",10000);
            require(sent.size()==beforeTest+1 && "Hello world.".equals(sent.get(sent.size()-1)),"connection test uses no page text");
            clickShell("[data-testid=translation-consent]"); clickShell("[data-testid=confirm-translate]");
            await("AI page translation","document.querySelector('[data-testid=translation-status]')?.textContent.includes('翻译完成')",12000);
            require("3".equals(evaluate(page,"document.querySelectorAll('[data-mica-translation]').length")),"AI applies to same page");
            clickShell("[data-testid=restore-translate]");
            await("restored AI page","document.querySelector('[data-testid=translation-status]')?.textContent.includes('尚未翻译') && !document.querySelector('[data-testid=translation-automatic]').disabled",5000);
            clickShell("[data-testid=translation-automatic]");
            await("automatic checkbox enabled","document.querySelector('[data-testid=translation-automatic]').checked",5000);
            confirmAutomaticSave(false);
            require(!invoke("translationSettings","{\"operation\":\"get\"}").getAsJsonObject().get("autoTranslate").getAsBoolean(),"cancelled opt-in stays disabled");
            confirmAutomaticSave(true);
            boolean enabled=false;
            for(int i=0;i<30 && !enabled;i++){enabled=invoke("translationSettings","{\"operation\":\"get\"}").getAsJsonObject().get("autoTranslate").getAsBoolean();if(!enabled)liveTick();}
            require(enabled,"automatic translation opt-in saved");
            require(invoke("translationSettings","{\"operation\":\"get\"}").getAsJsonObject().get("autoTranslate").getAsBoolean(),"automatic opt-in saved");
            clickShell("[data-testid=translation-return]");
            invoke("navigate","{\"input\":\"https://translation.mica.example.org/automatic\"}");
            page=awaitFeaturePage("translation.mica.example.org");
            awaitPage(page,"location.pathname==='/automatic' && document.querySelectorAll('[data-mica-translation]').length===3",15000);
            JsonObject binding=translationBinding(); binding.addProperty("operation","restore"); invoke("translatePage",binding.toString());
            int afterRestore=sent.size(); for(int i=0;i<25;i++) liveTick();
            require(afterRestore==sent.size(),"restore does not automatically retranslate same document");
            invoke("translationSettings","{\"operation\":\"save\",\"settings\":{\"autoTranslate\":false}}");
            invoke("navigate","{\"input\":\"https://translation.mica.example.org/disabled\"}");
            page=awaitFeaturePage("translation.mica.example.org");
            awaitPage(page,"location.pathname==='/disabled' && document.readyState==='complete'",10000);
            for(int i=0;i<25;i++) liveTick();
            require(afterRestore==sent.size() && !unsafe.get(),"disabled auto translation and private exclusions");
            note("MICA_ANDROID_TRANSLATION_OK menu=touch-visible google=3 ai=3 dedupe=true formExcluded=true encryptedKey=true auto=opt-in-off-verified requests="+sent.size());
        } finally {
            runOnMainSync(() -> { try {
                Object translations=privateField(activity,"translations"); if(translations!=null)((Translation)translations).cancelAll();
                Field field=MainActivity.class.getDeclaredField("translationConfig");field.setAccessible(true);field.set(activity,savedConfig);
                if(hadConfig)prefs.edit().putString("translationConfig",storedConfig).commit();else prefs.edit().remove("translationConfig").commit();
                dnsField.set(route,savedDns);clientField.set(route,savedClient);
            } catch(Exception e){throw new IllegalStateException(e);} });
            client.dispatcher().cancelAll();client.dispatcher().executorService().shutdownNow();client.connectionPool().evictAll();
            invoke("closeTab",SafeHttp.JSON.toJson(Map.of("id",tabId)));
            invoke("switchTab",SafeHttp.JSON.toJson(Map.of("id",initial.get("activeId").getAsString())));
            cleanupTranslationFixture();
        }
    }
    private JsonObject translationBinding() throws Exception {
        JsonObject snap=invoke("snapshot","{}").getAsJsonObject(), binding=new JsonObject();
        binding.add("tabId",snap.get("activeId"));binding.add("viewportRevision",snap.get("viewportRevision"));
        for(JsonElement row:snap.getAsJsonArray("tabs"))if(row.getAsJsonObject().get("id").equals(snap.get("activeId"))){binding.add("expectedUrl",row.getAsJsonObject().get("url"));binding.add("documentRevision",row.getAsJsonObject().get("documentRevision"));}
        return binding;
    }
    private void confirmAutomaticSave(boolean accept) throws Exception {
        runOnMainSync(()->chrome.evaluateJavascript("document.querySelector('[data-testid=translation-settings-save]').click()",null));
        boolean clicked=false;long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(!clicked && System.nanoTime()<deadline){
            AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();
            if(root!=null && !root.findAccessibilityNodeInfosByText("开启自动翻译后").isEmpty()){
                for(AccessibilityNodeInfo button:root.findAccessibilityNodeInfosByViewId(accept?"android:id/button1":"android:id/button2")){
                    if(button.isEnabled()){clicked=button.performAction(AccessibilityNodeInfo.ACTION_CLICK);if(clicked)break;}
                }
            }
            if(!clicked)liveTick();
        }
        require(clicked,"automatic translation exposes a native consent decision");
        await("native automatic decision settled","!document.querySelector('[data-testid=translation-settings-save]').disabled",5000);
    }
    private void setShellValue(String selector,String value) throws Exception {
        evaluate(chrome,"(()=>{const e=document.querySelector("+SafeHttp.JSON.toJson(selector)+");if(!e)throw Error('fixture field missing');Object.getOwnPropertyDescriptor(e.tagName==='SELECT'?HTMLSelectElement.prototype:HTMLInputElement.prototype,'value').set.call(e,"+SafeHttp.JSON.toJson(value)+");e.dispatchEvent(new Event(e.tagName==='SELECT'?'change':'input',{bubbles:true}));return true})()");
        liveTick();
    }
    private void verifyFixturePixels(WebView page) throws Exception {
        Bitmap image=getUiAutomation().takeScreenshot();require(image!=null,"device screenshot available");
        Rect rect=new Rect();runOnMainSync(()->{int[] xy=new int[2];page.getLocationOnScreen(xy);rect.set(xy[0],xy[1],xy[0]+page.getWidth(),xy[1]+page.getHeight());});
        require(rect.intersect(0,0,image.getWidth(),image.getHeight()) && rect.width()>100 && rect.height()>100,"fixture viewport framed");
        java.util.Set<Integer> colors=new java.util.HashSet<>();
        for(int y=rect.top;y<rect.bottom;y+=5)for(int x=rect.left;x<rect.right;x+=5)colors.add(image.getPixel(x,y));
        require(colors.size()>8,"native page screenshot is not blank");
        Bitmap crop=Bitmap.createBitmap(image,rect.left,rect.top,rect.width(),rect.height());
        File directory=new File(activity.getExternalFilesDir(null),"acceptance");require(directory.isDirectory()||directory.mkdirs(),"fixture screenshot directory");
        try(FileOutputStream out=new FileOutputStream(new File(directory,"installed-menu-page.png"))){crop.compress(Bitmap.CompressFormat.PNG,100,out);}finally{crop.recycle();image.recycle();}
        note("MICA_ANDROID_MENU_PIXELS_OK colors="+colors.size()+" pageVisible=true");
    }
    private void runCredentialCheck(JsonObject initial) throws Exception {
        require(initial.getAsJsonArray("credentials").size() == 0 && !initial.get("credentialsLocked").getAsBoolean(),"use a clean test vault");
        evaluate(chrome,"(()=>{(document.querySelector('[data-testid=translation-return]')||document.querySelector('[data-testid=panel-back]'))?.click();return true})()");
        for(int i=0;i<3;i++)liveTick();
        String tabId = invoke("newTab","{\"isPrivate\":false}").getAsString();
        String origin = "https://feature.mica.example";
        String confirm = "[data-testid=credential-confirm]", prompt = "[data-testid=credential-prompt]";
        String fill = "[data-testid=credential-quick-fill]";
        try {
            installFeatureFixture(tabId);
            WebView page = credentialFixture(origin + "/register", "new-password", "fixture-initial");
            require("true".equals(evaluate(chrome,"!document.querySelector('" + prompt + "')")),"typing must not prompt to save");
            credentialSubmit(page);
            await("save confirmation", "!!document.querySelector('" + confirm + "')",5000);
            credentialAction(page,"[data-testid=credential-dismiss]",false);
            await("dismissed", "!document.querySelector('" + prompt + "')",5000);
            require(invoke("snapshot","{}").getAsJsonObject().getAsJsonArray("credentials").isEmpty(),"cancel must leave the vault empty");

            page = credentialFixture(origin + "/register-confirm", "new-password", "fixture-initial");
            credentialSubmit(page);
            await("save confirmation again", "!!document.querySelector('" + confirm + "')",5000);
            require(invoke("snapshot","{}").getAsJsonObject().getAsJsonArray("credentials").isEmpty(),"submission is not a save");
            credentialAction(page,confirm,false);
            await("saved", "document.querySelector('" + prompt + "')?.textContent.includes('已加密保存到本机')",5000);
            JsonObject first = invoke("snapshot","{}").getAsJsonObject().getAsJsonArray("credentials").get(0).getAsJsonObject();
            require(!first.has("password") && (origin + "/").equals(first.get("url").getAsString()),"metadata has no password or deep link");
            note("MICA_ANDROID_CREDENTIAL_SAVE_OK cancel=true");

            page = credentialFixture(origin + "/login", "current-password", "fixture-updated");
            await("login hint", "!!document.querySelector('" + fill + "')",8000);
            credentialSubmit(page);
            await("update confirmation", "document.querySelector('" + confirm + "')?.textContent.includes('确认更新')",5000);
            credentialAction(page,confirm,false);
            await("updated", "document.querySelector('" + prompt + "')?.textContent.includes('密码已更新')",5000);
            JsonArray after = invoke("snapshot","{}").getAsJsonObject().getAsJsonArray("credentials");
            require(after.size()==1 && after.get(0).getAsJsonObject().get("id").equals(first.get("id")),"update keeps the original ID");

            page = credentialFixture(origin + "/failed-login", "current-password", "fixture-rejected");
            evaluate(page,"document.forms[0].onsubmit=e=>{e.preventDefault();window.submits++;document.body.insertAdjacentHTML('beforeend','<p role=alert>Login failed</p>')};true");
            credentialSubmit(page);
            awaitPage(page,"window.submits===1 && !!document.querySelector('[role=alert]')",5000);
            for (int i=0;i<12;i++) liveTick();
            require("true".equals(evaluate(chrome,"!document.querySelector('" + confirm + "')")),"failed login must not prompt to save");

            page = credentialFixture(origin + "/return", "current-password", "");
            await("fill on return", "!!document.querySelector('" + fill + "')",8000);
            require("true".equals(evaluate(page,"document.querySelector('[name=pw]').value===''")),"no unsolicited fill");
            credentialAction(page,fill,true);
            awaitPage(page,"document.querySelector('[name=pw]').value==='fixture-updated' && document.querySelector('[name=login]').value==='feature-user' && window.submits===0",5000);
            note("MICA_ANDROID_CREDENTIAL_RETURN_OK fillSubmit=false saveAfterSubmit=true failedLogin=excluded");

            page = credentialFixture(origin + "/cross-site", "current-password", "");
            evaluate(page,"document.forms[0].action='https://feature-other.mica.example/login'");
            JsonObject state = invoke("snapshot","{}").getAsJsonObject();
            JsonObject args = new JsonObject();
            args.addProperty("tabId",tabId); args.addProperty("expectedUrl",origin + "/cross-site");
            args.add("viewportRevision",state.get("viewportRevision")); args.add("id",first.get("id")); args.addProperty("focused",true);
            for (JsonElement item : state.getAsJsonArray("tabs")) if (tabId.equals(item.getAsJsonObject().get("id").getAsString()))
                args.add("documentRevision",item.getAsJsonObject().get("documentRevision"));
            require(invoke("credentialHint",args.toString()).isJsonNull(),"cross-origin form has no hint");
            reject("fillCredential",args.toString());
        } finally {
            try {
                for (JsonElement v : invoke("snapshot","{}").getAsJsonObject().getAsJsonArray("credentials")) {
                    JsonObject row = v.getAsJsonObject();
                    if ((origin + "/").equals(row.get("url").getAsString()) && "feature-user".equals(row.get("username").getAsString()))
                        removeFeatureCredential(row.get("id").getAsString());
                }
            } finally {
                invoke("closeTab",SafeHttp.JSON.toJson(Map.of("id",tabId)));
                invoke("switchTab",SafeHttp.JSON.toJson(Map.of("id",initial.get("activeId").getAsString())));
                cleanupFixtureData();
            }
        }
    }
    private WebView credentialFixture(String url, String autocomplete, String password) throws Exception {
        invoke("navigate",SafeHttp.JSON.toJson(Map.of("input",url)));
        WebView page = awaitFeaturePage("feature.mica.example");
        awaitPage(page,"location.href===" + SafeHttp.JSON.toJson(url) + " && document.readyState==='complete' && document.body?.innerText.includes('Mica in-memory feature fixture')",10000);
        runOnMainSync(page::requestFocus);
        String html = "<form><input name=login autocomplete=username><input name=pw type=password autocomplete=" + autocomplete + ">"
            + (autocomplete.equals("new-password") ? "<input name=confirm type=password autocomplete=new-password>" : "")
            + "<button type=submit style='min-width:100px;min-height:48px'>" + (autocomplete.equals("new-password") ? "Register" : "Log in") + "</button></form>";
        if (credentialTouch) html = "<style>input{display:block;box-sizing:border-box;width:min(360px,96%);height:48px;margin:8px auto;font-size:18px}</style>" + html;
        evaluate(page,"document.body.insertAdjacentHTML('beforeend'," + SafeHttp.JSON.toJson(html) + ");window.submits=0;document.forms[0].onsubmit=e=>{e.preventDefault();window.submits++;e.target.remove();document.body.insertAdjacentHTML('beforeend','<p>Signed in</p>')};true");
        if (credentialTouch) {
            awaitVisible(page);
            credentialField(page,"login",password.isEmpty() ? "" : "feature-user");
            if (!password.isEmpty()) {
                credentialField(page,"pw",password);
                if (autocomplete.equals("new-password")) credentialField(page,"confirm",password);
            }
        } else {
            evaluate(page,"for(const input of document.forms[0].querySelectorAll('input'))input.value=input.name==='login'?" + (password.isEmpty() ? "''" : "'feature-user'") + ":" + SafeHttp.JSON.toJson(password) + ";document.querySelector('[name=login]').focus()");
        }
        return page;
    }

    private void credentialSubmit(WebView page) throws Exception {
        runOnMainSync(() -> activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(page.getWindowToken(),0));
        evaluate(page,"document.activeElement.blur();document.querySelector('button[type=submit]').scrollIntoView({block:'center'});true");
        for (int i=0;i<5;i++) liveTick();
        credentialTap(credentialBounds(page,"button[type=submit]"));
    }

    private void credentialField(WebView page,String name,String text) throws Exception {
        String selector = "input[name=" + name + "]";
        liveTick();
        credentialTap(credentialBounds(page,selector));
        String focused = "location.origin==='https://feature.mica.example' && document.hasFocus() && document.activeElement.matches('" + selector + "')";
        awaitPage(page,focused,4000);
        if (credentialIme) {
            Rect keyboard = awaitCredentialKeyboard(page);
            require(credentialBounds(page,selector).bottom<=keyboard.top,"keyboard covers " + name);
        } else {
            // DOM focus can move before the soft keyboard has rebound to the new editor.
            InputMethodManager input = activity.getSystemService(InputMethodManager.class);
            int ready = 0;
            for (int i=0;i<40 && ready<3;i++) {
                liveTick();
                ready = input.isActive(page) && input.isAcceptingText() ? ready+1 : 0;
            }
            require(ready==3,"input connection unavailable: " + name);
        }
        if (!text.isEmpty()) {
            // Keep synthetic key events inside this WebView, independent of the user's IME composition mode.
            KeyEvent[] events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray());
            require(events != null,"fixture requires representable keys");
            AtomicBoolean sent = new AtomicBoolean();
            runOnMainSync(() -> {
                if (!page.hasWindowFocus() || !page.hasFocus() || page.getUrl()==null || !page.getUrl().startsWith("https://feature.mica.example/")) return;
                for (KeyEvent event : events) page.dispatchKeyEvent(event);
                sent.set(true);
            });
            require(sent.get(),"fixture lost native focus: " + name);
            try { awaitPage(page,focused + " && document.activeElement.value===" + SafeHttp.JSON.toJson(text),4000); }
            catch (AssertionError failure) {
                note("CREDENTIAL_INPUT_FAILED field=" + name + " focused=" + evaluate(page,focused) + " length=" + evaluate(page,"document.querySelector('" + selector + "').value.length"));
                throw failure;
            }
        }
    }

    // Ignore floating keyboards and hardware suggestion strips. Wait for insets to settle across the animation.
    private Rect awaitCredentialKeyboard(WebView page) throws InterruptedException {
        Rect last = new Rect();
        int stable = 0;
        for (int i=0;i<50;i++) {
            liveTick();
            Rect keyboard = new Rect();
            runOnMainSync(() -> {
                WindowInsets insets = page.getRootWindowInsets();
                if (insets == null || !insets.isVisible(WindowInsets.Type.ime())) return;
                int height = insets.getInsets(WindowInsets.Type.ime()).bottom;
                if (height < 100 * page.getResources().getDisplayMetrics().density) return;
                keyboard.set(activity.getWindowManager().getCurrentWindowMetrics().getBounds());
                keyboard.top = keyboard.bottom - height;
            });
            stable = !keyboard.isEmpty() && last.equals(keyboard) ? stable+1 : 0;
            if (stable==2) return keyboard;
            last.set(keyboard);
        }
        throw new AssertionError("docked soft keyboard not visible; check hardware keyboard setting");
    }

    private void credentialAction(WebView page,String selector,boolean checkKeyboard) throws Exception {
        if (!credentialTouch) { clickShell(selector); return; }
        if (checkKeyboard) {
            Rect keyboard = credentialIme ? awaitCredentialKeyboard(page) : null;
            Rect field = credentialBounds(page,"input:focus"), prompt = credentialBounds(chrome,"[data-testid=credential-prompt]");
            int gap = field.top - prompt.bottom;
            require(gap>=0,"credential prompt covers the focused field");
            if (keyboard!=null) {
                int clearance = keyboard.top - field.bottom;
                require(clearance>=0,"IME covers the focused field");
                note("CREDENTIAL_IME_LAYOUT widthPx=" + keyboard.width() + " heightPx=" + keyboard.bottom + " imePx=" + keyboard.height() + " promptGapPx=" + gap + " fieldGapPx=" + clearance);
            }
        }
        credentialTap(credentialBounds(chrome,selector));
    }

    // The page and the browser controls are separate WebViews with distinct origins on screen.
    private Rect credentialBounds(WebView view,String selector) throws Exception {
        String script = String.format(Locale.ROOT,"""
            (()=>{const e=document.querySelector(%s), v=visualViewport;
              if(!e || e.disabled) return null;
              const r=e.getBoundingClientRect();
              if(!e.contains(document.elementFromPoint(r.left+r.width/2,r.top+r.height/2))) return null;
              return [r.left-v.offsetLeft,r.top-v.offsetTop,r.right-v.offsetLeft,r.bottom-v.offsetTop,v.width];
            })()
            """,SafeHttp.JSON.toJson(selector));
        float[] rect = SafeHttp.JSON.fromJson(evaluate(view,script),float[].class);
        require(rect!=null && rect[4]>0,"missing or covered control: " + selector);
        Rect visible = new Rect(), result = new Rect();
        runOnMainSync(() -> {
            if (!activity.hasWindowFocus() || !view.isShown()) return;
            Rect window = activity.getWindowManager().getCurrentWindowMetrics().getBounds();
            if (window.left!=0 || window.top!=0 || activity.isInMultiWindowMode()) return;
            int[] xy = new int[2]; view.getLocationOnScreen(xy);
            float scale = view.getWidth()/rect[4];
            result.set(Math.round(rect[0]*scale),Math.round(rect[1]*scale),Math.round(rect[2]*scale),Math.round(rect[3]*scale));
            result.offset(xy[0],xy[1]);
            view.getWindowVisibleDisplayFrame(visible);
            if (!visible.intersect(xy[0],xy[1],xy[0]+view.getWidth(),xy[1]+view.getHeight())) visible.setEmpty();
        });
        require(!result.isEmpty() && visible.contains(result),"control outside visible WebView: " + selector + " " + result + " in " + visible);
        return result;
    }

    private void credentialTap(Rect target) {
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,target.exactCenterX(),target.exactCenterY(),0);
            try { sendPointerSync(event); } finally { event.recycle(); }
        }
    }
    /** Test APK only: intercept exact reserved fixture hosts, preserving production lifecycle callbacks. */
    private void installFeatureFixture(String tabId) {
        runOnMainSync(() -> {
            try {
                Object selected = null;
                for (Object tab : (List<?>)privateField(activity,"tabs")) if (tabId.equals(privateField(tab,"id"))) selected = tab;
                if (selected == null) throw new AssertionError("fixture tab missing");
                java.lang.reflect.Method attach = MainActivity.class.getDeclaredMethod("attach",selected.getClass());
                attach.setAccessible(true); attach.invoke(activity,selected);
                WebView view = (WebView)privateField(selected,"view");
                android.webkit.WebViewClient original = view.getWebViewClient();
                view.setWebViewClient(new android.webkit.WebViewClient() {
                    @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView web,android.webkit.WebResourceRequest request) {
                        android.net.Uri uri=request.getUrl(); String host=uri.getHost();
                        if (privacyRequested) {
                            android.webkit.WebResourceResponse decision = original.shouldInterceptRequest(web,request);
                            if (decision != null) {
                                if ("https://ads.doubleclick.net/fixture.js".equals(uri.toString())) fixtureBlockedAds.incrementAndGet();
                                return decision;
                            }
                            if ("https://ads.doubleclick.net/fixture.js".equals(uri.toString())) {
                                return new android.webkit.WebResourceResponse("application/javascript","UTF-8",200,"OK",Map.of("Cache-Control","no-store"),new java.io.ByteArrayInputStream("window.micaAdLoaded=true;".getBytes(StandardCharsets.UTF_8)));
                            }
                        }
                        boolean article=(installedAcceptance || translationCheck) && "translation.mica.example.org".equals(host);
                        boolean fixture="https".equals(uri.getScheme()) && ("feature.mica.example".equals(host)||"feature-other.mica.example".equals(host)||article);
                        String viewport = credentialTouch ? "<meta name=viewport content='width=device-width,initial-scale=1'>" : "";
                        String html=fixture ? "<!doctype html><meta charset=utf-8>" + viewport + "<title>Mica feature fixture</title><body>Mica in-memory feature fixture</body>" : "Blocked by isolated test fixture";
                        if (article) html = "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>Mica translation fixture</title>"
                            + "<style>body{font:24px sans-serif;color:#172a22;background:#fff;padding:32px}input{display:block}</style><body><main><h1>Mica translation acceptance</h1>"
                            + "<p>A synthetic article for translation.</p><p>A synthetic article for translation.</p></main>"
                            + "<form><input value=PRIVATE_FORM><input type=password value=PRIVATE_PASSWORD></form><pre>PRIVATE_CODE</pre><p translate=no>PRIVATE_NO_TRANSLATE</p><p hidden>PRIVATE_HIDDEN</p></body>";
                        if (privacyRequested && fixture) html += "<script src='https://ads.doubleclick.net/fixture.js'></script>";
                        return new android.webkit.WebResourceResponse("text/html","UTF-8",fixture?200:403,fixture?"OK":"Blocked",Map.of("Cache-Control","no-store"),new java.io.ByteArrayInputStream(html.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                    }
                    @Override public boolean shouldOverrideUrlLoading(WebView web,android.webkit.WebResourceRequest request) { return original.shouldOverrideUrlLoading(web,request); }
                    @Override public void onPageStarted(WebView web,String url,android.graphics.Bitmap icon) { original.onPageStarted(web,url,icon); }
                    @Override public void onPageFinished(WebView web,String url) { original.onPageFinished(web,url); }
                    @Override public void doUpdateVisitedHistory(WebView web,String url,boolean reload) { original.doUpdateVisitedHistory(web,url,reload); }
                    @Override public void onReceivedError(WebView web,android.webkit.WebResourceRequest request,android.webkit.WebResourceError error) { original.onReceivedError(web,request,error); }
                    @Override public void onReceivedHttpError(WebView web,android.webkit.WebResourceRequest request,android.webkit.WebResourceResponse response) { original.onReceivedHttpError(web,request,response); }
                    @Override public void onReceivedSslError(WebView web,android.webkit.SslErrorHandler handler,android.net.http.SslError error) { original.onReceivedSslError(web,handler,error); }
                    @Override public boolean onRenderProcessGone(WebView web,android.webkit.RenderProcessGoneDetail detail) { return original.onRenderProcessGone(web,detail); }
                });
            } catch (Exception error) { throw new IllegalStateException("fixture setup failed",error); }
        });
    }
    private JsonObject featureSettings() throws Exception { return invoke("snapshot","{}").getAsJsonObject().getAsJsonObject("settings"); }
    private boolean nativeDebugging() throws Exception { AtomicBoolean value = new AtomicBoolean(); runOnMainSync(() -> { try { value.set((Boolean) privateField(activity,"webDebuggingEnabled")); } catch (Exception error) { throw new IllegalStateException(error); } }); return value.get(); }
    private String scriptRuntime() {
        try (java.io.InputStream input = activity.getAssets().open("userscript-runtime.js")) {
            return SafeHttp.text(SafeHttp.limited(input, 65536));
        } catch (Exception error) { throw new AssertionError("userscript runtime asset missing", error); }
    }
    private JsonObject ownStoredScript(String id) {
        for (Map<String,Object> value : new UserScripts(activity.getFilesDir(), scriptRuntime()).snapshot()) if (id.equals(value.get("id"))) return SafeHttp.JSON.toJsonTree(value).getAsJsonObject();
        throw new AssertionError("feature script is absent from private storage");
    }
    private void assertFeatureTheme(String selected, boolean dark) throws Exception {
        JsonObject payload = new JsonObject(); payload.addProperty("theme",selected); invoke("settings",payload.toString());
        await("native theme media query","matchMedia('(prefers-color-scheme: dark)').matches===" + dark,6000);
        AtomicBoolean nativeMatch = new AtomicBoolean();
        runOnMainSync(() -> {
            int expected = dark ? android.graphics.Color.rgb(24,28,35) : android.graphics.Color.rgb(243,244,247);
            int flags = activity.getWindow().getDecorView().getSystemUiVisibility();
            boolean light = (flags & View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR) != 0 && (flags & View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR) != 0;
            nativeMatch.set(activity.getWindow().getStatusBarColor() == expected && activity.getWindow().getNavigationBarColor() == expected && light != dark);
        });
        require(nativeMatch.get(),"native bars and icon contrast match selected theme");
        require(selected.equals(featureSettings().get("theme").getAsString()),"selected theme remains persisted");
    }
    private JsonElement invokeDialog(String action, String payload, boolean accept) throws Exception {
        evaluate(chrome,"(()=>{window.__micaFeatureReply=null;mica.invoke(" + SafeHttp.JSON.toJson(action) + "," + payload + ").then(value=>window.__micaFeatureReply={ok:true,value},()=>window.__micaFeatureReply={ok:false});return true})()");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10); boolean clicked = false;
        while (System.nanoTime() < deadline && !clicked) {
            AccessibilityNodeInfo root = getUiAutomation().getRootInActiveWindow();
            if (root != null) {
                List<AccessibilityNodeInfo> buttons = root.findAccessibilityNodeInfosByViewId(accept ? "android:id/button1" : "android:id/button2");
                for (AccessibilityNodeInfo button : buttons) {
                    if (!button.isEnabled()) continue;
                    require("null".equals(evaluate(chrome,"window.__micaFeatureReply")),"bridge reply waits for the native confirmation decision");
                    clicked = button.performAction(AccessibilityNodeInfo.ACTION_CLICK); if (clicked) break;
                }
            }
            if (!clicked) liveTick();
        }
        require(clicked,"native dialog exposes an accessible decision button");
        await("native dialog result","window.__micaFeatureReply!==null",10000);
        JsonObject reply = SafeHttp.JSON.fromJson(evaluate(chrome,"window.__micaFeatureReply"),JsonObject.class);
        require(reply.get("ok").getAsBoolean(),"confirmed native operation completes");
        JsonElement value = reply.get("value"); return value == null ? com.google.gson.JsonNull.INSTANCE : value;
    }
    private WebView awaitFeaturePage(String host) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        while (System.nanoTime() < deadline) {
            WebView page = currentPage();
            if (page != null) { String url = pageUrl(page); if (url != null && url.startsWith("https://" + host + "/")) return page; }
            liveTick();
        }
        throw new AssertionError("feature native page did not attach");
    }
    private String pageUrl(WebView page) { AtomicReference<String> value = new AtomicReference<>(); runOnMainSync(() -> value.set(page.getUrl())); return value.get(); }
    private void awaitPage(WebView page, String expression, long timeout) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        while (System.nanoTime() < deadline) { if ("true".equals(evaluate(page,expression))) return; liveTick(); }
        throw new AssertionError("feature webpage assertion timed out");
    }

    private void checkDnsTimeout() throws Exception {
        java.util.Set<String> requests = java.util.concurrent.ConcurrentHashMap.newKeySet();
        OkHttpClient client = new OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).addInterceptor(chain -> {
            requests.add(chain.request().method() + " " + chain.request().url());
            throw new java.net.SocketTimeoutException("fixture");
        }).build();
        try {
            SafeHttp.encryptedDns(client).lookup("example.com");
            throw new AssertionError("encrypted resolver must fail closed");
        } catch (java.net.UnknownHostException expected) {
            require(SafeHttp.error(expected).contains("未回退") && requests.equals(java.util.Set.of(
                "POST https://223.5.5.5/dns-query", "POST https://1.12.12.12/dns-query")), "encrypted-only retries");
            note("NETWORK_DOH_TIMEOUT_OK endpoints=2 network=none");
        } finally { client.dispatcher().executorService().shutdownNow(); }
    }

    private JsonObject networkReport(String expected) throws Exception {
        JsonObject report = invoke("checkNetworkPrivacy", "{}").getAsJsonObject();
        for (String key : List.of("webView", "management", "downloads"))
            require(expected.equals(report.get(key).getAsString()), expected + " " + key);
        require(!report.has("rtc") && !report.has("quicOff") && !report.has("profileId") && !report.has("node"), "bounded report");
        return report;
    }

    private void runNetworkCheck() throws Exception {
        String fixture = "1afa2a31-8034-477f-954a-2299f8953be4";
        String id = "{\"id\":\"" + fixture + "\"}";
        boolean verify = "verify".equals(networkStage), connect = "connect".equals(networkStage);
        networkReport(verify ? "blocked" : "system"); // Wait behind startup profile loading and WebView restoration.
        JsonObject state = invoke("snapshot", "{}").getAsJsonObject();
        require(state.getAsJsonArray("tabs").size() == 1 && "mica://newtab".equals(state.getAsJsonArray("tabs").get(0).getAsJsonObject().get("url").getAsString())
            && state.getAsJsonArray("downloads").isEmpty() && state.getAsJsonObject("settings").get("dns").getAsString().isEmpty(), "empty test profile required");
        JsonArray profiles = state.getAsJsonArray("profiles");
        JsonObject status = state.getAsJsonObject("proxy");
        require(status.get("killSwitch").getAsBoolean() && status.get("dnsProtection").getAsBoolean(), "both protections on");
        if (!verify) {
            require(profiles.isEmpty(), "new test profile required");
            checkDnsTimeout();
            invoke("settings", "{\"proxyKillSwitch\":false,\"proxyDnsProtection\":false}");
            JsonObject off = invoke("snapshot", "{}").getAsJsonObject().getAsJsonObject("proxy");
            require(!off.get("killSwitch").getAsBoolean() && !off.get("dnsProtection").getAsBoolean(), "opt out while disconnected");
            invoke("settings", "{\"proxyKillSwitch\":true,\"proxyDnsProtection\":true}");
            String privateTab = state.get("privateAvailable").getAsBoolean() ? invoke("newTab", "{\"isPrivate\":true}").getAsString() : null;
            // Fixture is in memory; no subscription or external service is contacted.
            MicaProxy.Profile profile = MicaProxy.parse("proxies:\n  - name: Fixture\n    type: http\n    server: 1.1.1.1\n    port: 443\n", "Network fixture");
            profile.id = fixture;
            if (!connect) profile.nodes.get(0).put("server", "127.0.0.1");
            @SuppressWarnings("unchecked") List<MicaProxy.Profile> items = (List<MicaProxy.Profile>)privateField(activity, "profiles");
            items.add(profile);
            if (connect) {
                invoke("connectProxy", id);
                JsonObject report = networkReport("proxy");
                require(report.get("secureDns").getAsBoolean() && report.get("core").getAsBoolean() && report.get("armed").getAsBoolean(), "controller and guard active");
                reject("settings", "{\"dns\":\"8.8.8.8\"}");
                Process owned = (Process)privateField(privateField(activity, "proxy"), "process");
                require(owned != null && owned.isAlive(), "owned core running");
                owned.destroy();
                await("core exit blocks requests", "window.__lastNativeSnapshot?.proxy.blocked===true", 10000);
            } else reject("connectProxy", id);
            reject("removeProfile", id);
            if (privateTab != null) invoke("closeTab", "{\"id\":\"" + privateTab + "\"}");
            note("NETWORK_GUARD private=" + (privateTab != null) + " coreExit=" + connect);
        } else {
            require(profiles.size() <= 1 && (profiles.isEmpty() || fixture.equals(profiles.get(0).getAsJsonObject().get("id").getAsString()))
                && fixture.equals(status.get("profileId").getAsString()), "restart fixture only");
        }
        require(networkReport("blocked").get("armed").getAsBoolean(), "guard armed");
        reject("settings", "{\"proxyKillSwitch\":false}");
        reject("settings", "{\"dns\":\"8.8.8.8\"}");
        reject("download", "{\"url\":\"https://network.invalid/file\"}");
        reject("importProfile", "{\"url\":\"https://network.invalid/sub\"}");
        reject("checkUpdate", "{}");
        checkNetworkPanel();
        if (!verify) return;
        evaluate(chrome, "window.confirm=()=>false; document.querySelector('[data-testid=proxy-unlock]').click()");
        require(networkReport("blocked").get("armed").getAsBoolean(), "cancel keeps guard");
        evaluate(chrome, "window.confirm=()=>true; document.querySelector('[data-testid=proxy-unlock]').click()");
        await("confirmed unlock", "window.__lastNativeSnapshot?.proxy.blocked===false && !document.querySelector('[data-testid=proxy-unlock]')", 8000);
        require(!networkReport("system").get("armed").getAsBoolean(), "marker removed");
        if (!profiles.isEmpty()) invoke("removeProfile", id);
    }

    private void checkNetworkPanel() throws Exception {
        await("blocked home", "document.querySelector('[data-testid=start-proxy]')?.textContent.includes('已阻止直连')", 8000);
        evaluate(chrome, "document.querySelector('[data-testid=start-proxy]').click()");
        await("network panel", "!!document.querySelector('[data-testid=privacy-check]') && document.querySelector('[data-testid=proxyKillSwitch]').disabled", 5000);
        evaluate(chrome, "document.querySelector('[data-testid=privacy-check]').click()");
        await("eight checks", "document.querySelectorAll('.network-checks dt').length===8 && document.querySelectorAll('.network-checks [data-result=ok]').length===4", 8000);
        require("true".equals(evaluate(chrome, "[...document.querySelectorAll('.network-privacy,.network-item,.proxy-status,.network-checks>div')].every(e=>e.scrollWidth<=e.clientWidth+1)")), "no horizontal overflow");
        await("transient notices cleared", "!document.querySelector('[role=alert],.toast')", 10000);
        screenshot("network-" + networkStage);
        evaluate(chrome, "document.querySelector('.network-checked').scrollIntoView({block:'end'})");
        screenshot("network-results-" + networkStage);
    }

    private void runSubscriptionCheck(JsonObject initial) throws Exception {
        String encoded = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
            "trojan://fixture@node.example:443#Safe\ntrojan://fixture@unsafe.example:443?allowInsecure=1#Unsafe".getBytes(StandardCharsets.UTF_8));
        JsonObject input = new JsonObject(); input.addProperty("format", "base64"); input.addProperty("yaml", encoded);
        JsonObject result = invoke("importProfile", input.toString()).getAsJsonObject();
        try {
            require(result.get("count").getAsInt() == 1 && result.get("excludedUnsafeTls").getAsInt() == 1, "decoded URI filtering");
            require(!result.toString().contains("fixture") && !result.toString().contains("node.example"), "summary privacy");
        } finally { invoke("removeProfile", "{\"id\":\"" + result.get("id").getAsString() + "\"}"); }
        // Generated from synthetic .example nodes by Node crypto and filippo.io/age (scrypt logN=18).
        for (String mode : List.of("aes", "age")) {
            boolean aes = mode.equals("aes");
            input.addProperty("yaml", aes ?
                "AwMDAwMDAwMDAwMDAwMDA6YtixY6g/lTwNurPnpvdkyemBXr08fhaMSmErEkpw5E2xC7dd2WtcXBHIiv+hmhcCxnWDlaxPUlRo8rl8RXaFB6MytgKQRtAOWA6kLLKQUV" :
                "YWdlLWVuY3J5cHRpb24ub3JnL3YxCi0+IHNjcnlwdCB2MFZIN0NYTXNBYlRhT1RNWmtOL05RIDE4CnBTL2d1MHo3WHRmYWdXSElCeVRvbWRzc1pRYUxRdXNObzFUWmJxWmdsUlEKLS0tIGlpVDZUNjBKcmtYOGE3ZUh2WVMyd2Rkb2F1b3Q4T0JkTjc5VU9mR0JQRG8KfhPFh3Vm64t9vTmqkedoDa6lhNKKv/+BsC/7fuC12rQNSz/9neyjK+y7Nng17u7cZ4ouUurVpO15qJUbqY/oERXxdA==");
            input.addProperty("format", mode); input.addProperty("password", "invalid-test-secret");
            reject("importProfile", input.toString());
            input.addProperty("password", aes ? "local fixture only" : "synthetic-fixture");
            JsonObject imported = invoke("importProfile", input.toString()).getAsJsonObject();
            try {
                require(imported.get("count").getAsInt() == 1 && !imported.has("password"), "encrypted subscription import");
                note("SUBSCRIPTION_FORMAT_OK " + mode);
            } finally { invoke("removeProfile", "{\"id\":\"" + imported.get("id").getAsString() + "\"}"); }
        }
        require(invoke("snapshot", "{}").getAsJsonObject().getAsJsonArray("profiles").size() == initial.getAsJsonArray("profiles").size(), "failed import does not persist");
    }

    // The only live test input is a one-shot pipe inside the isolated debug
    // application's private cache. Neither argument nor log contains a secret.
    private JsonObject readLivePipe() throws Exception {
        require(BuildConfig.DEBUG && BuildConfig.APPLICATION_ID.endsWith(".dev"), "debug test package required");
        File pipe = new File(activity.getCacheDir(), "mica-live.fifo");
        require(android.system.OsConstants.S_ISFIFO(android.system.Os.lstat(pipe.getPath()).st_mode), "private FIFO required");
        java.io.FileDescriptor fd = android.system.Os.open(pipe.getPath(), android.system.OsConstants.O_RDONLY | android.system.OsConstants.O_NONBLOCK | android.system.OsConstants.O_NOFOLLOW, 0);
        try {
            require(android.system.OsConstants.S_ISFIFO(android.system.Os.fstat(fd).st_mode), "private FIFO required");
            byte[] data = new byte[16384]; int used = 0;
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (used < data.length && System.nanoTime() < end) {
                try { used += android.system.Os.read(fd, data, used, data.length - used); }
                catch (android.system.ErrnoException ex) { if (ex.errno != android.system.OsConstants.EAGAIN) throw ex; }
                if (used > 0 && data[used - 1] == '\n') {
                    String request = new String(data, 0, used, StandardCharsets.UTF_8);
                    java.util.Arrays.fill(data, (byte) 0);
                    return SafeHttp.JSON.fromJson(request, JsonObject.class);
                }
                liveTick();
            }
            throw new AssertionError("test input unavailable");
        } finally { android.system.Os.close(fd); pipe.delete(); }
    }

    /** Opt-in only. No subscription, node, controller response or trace body is ever sent to instrumentation output. */
    private void runLiveProxy(JsonObject initial) throws Exception {
        String originalTab = initial.get("activeId").getAsString(), testTab = null, profileId = null;
        JsonObject summary = null;
        List<String> testDownloads = new ArrayList<>();
        boolean attempted = false, passed = false, switched = false;
        try {
            liveStep = "import";
            require(!initial.getAsJsonObject("proxy").get("enabled").getAsBoolean(), "live test needs a disconnected application proxy");
            JsonObject payload = new JsonObject(); payload.addProperty("name", "Private subscription test");
            if (livePipe) {
                JsonObject request = readLivePipe();
                liveSubscription = request.get("url").getAsString();
                payload.addProperty("password", request.get("password").getAsString());
            }
            require(liveSubscription != null && liveSubscription.startsWith("https://"), "live subscription argument is required");
            payload.addProperty("url", liveSubscription);
            try { summary = liveInvoke("importProfile", payload.toString()).getAsJsonObject(); }
            catch (LiveBridgeFailure error) { liveStep = error.phase; throw error; }
            finally { payload.remove("url"); payload.remove("password"); liveSubscription = null; }
            profileId = summary.get("id").getAsString(); require(testId(profileId), "live import returns a test profile id");
            JsonArray nodes = summary.getAsJsonArray("nodes"); int count = summary.get("count").getAsInt();
            require(nodes != null && count > 0 && nodes.size() == count, "live profile summary has nodes and count");
            note("LIVE_IMPORT_OK count=" + count + " excludedUnsafeTls=" + (summary.has("excludedUnsafeTls") ? summary.get("excludedUnsafeTls").getAsInt() : 0));
            liveStep = "start";
            require(initial.getAsJsonObject("proxy").get("coreAvailable").getAsBoolean(), "live proxy core is available");
            liveStep = "new-tab";
            testTab = liveInvoke("newTab", "{}").getAsString(); require(testId(testTab), "live tab id is valid");
            liveInvoke("disconnectProxy", "{}");
            liveStep = "attach";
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
                    boolean switching = liveInvoke("snapshot", "{}").getAsJsonObject().getAsJsonObject("proxy").get("enabled").getAsBoolean();
                    liveStep = switching ? "switch" : "connect";
                    liveInvoke(switching ? "selectNode" : "connectProxy", chosen.toString());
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
                    if (switching) { switched = true; note("LIVE_SWITCH_OK"); }
                    passed = true;
                } catch (Exception | AssertionError error) {
                    note("LIVE_ATTEMPT_FAILED index=" + index + " stage=" + liveStep + " errorType=" + errorKind(error));
                } finally {
                    if (controller != null) controller.close();
                }
                if (switched || count == 1) break;
            }
            require(attempted && passed && (count == 1 || switched), "node routing or switch not verified");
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
            if (livePipe && BuildConfig.DEBUG) runOnMainSync(() -> activity.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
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
            evaluate(chrome, "(()=>{window.__micaLiveReply=null;const action=" + SafeHttp.JSON.toJson(action) + ";const payload=" + payload + ";const request=mica.invoke(action,payload);if(action==='importProfile'){payload.url='';payload.password=''}request.then(value=>window.__micaLiveReply={ok:true,value},error=>{const message=error&&typeof error.message==='string'?error.message:'';const phase=action==='importProfile'?(/Clash|YAML|proxies|Base64|provider|节点|订阅需包含/.test(message)?'parse':'import'):'bridge';window.__micaLiveReply={ok:false,phase}});return true})()");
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
                if ("failed".equals(status) || "paused".equals(status)) {
                    String detail = item.has("error") ? item.get("error").getAsString() : "";
                    java.util.regex.Matcher http = java.util.regex.Pattern.compile("HTTP (\\d{3})").matcher(detail);
                    String reason = "paused".equals(status) ? "paused" : http.find() ? "http-" + http.group(1) :
                        detail.contains("长度") ? "length" : detail.contains("TLS") ? "tls" : detail.contains("解析") ? "dns" :
                        detail.contains("Range") ? "range" : detail.contains("编码") ? "encoding" : detail.contains("超时") ? "timeout" : "other";
                    note("LIVE_DOWNLOAD_FAILURE reason=" + reason);
                    throw new AssertionError("live trace download failed");
                }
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

    /** Opt-in, offline, emulator-only migration and SAF lifecycle acceptance. Never touches non-empty profiles. */
    private void runMigration() throws Exception {
        // Isolated .dev package only. prepare refuses any non-empty library and verify cleans only its own fixtures.
        require(BuildConfig.APPLICATION_ID.endsWith(".dev"),
            "migration acceptance runs only on an isolated .dev package");
        require(List.of("prepare","verify").contains(migrationStage),"migrationStage must be prepare or verify");
        File record = new File(activity.getFilesDir(),"mica-migration-check.json");
        String prefix = "https://migration.mica.example/";
        long base = 1798113600000L;

        if ("prepare".equals(migrationStage)) {
            JsonObject before = migSummary();
            require(before.get("b").getAsInt()==0 && before.get("h").getAsInt()==0 && before.getAsJsonArray("q").size()==0, "migration requires an empty .dev library");
            require(!record.exists(),"prior migration record absent");

            // 1) Real applyBackup bridge with 61 chapter bookmarks, 5,000 shuffled history rows and unordered queries.
            JsonArray marks = new JsonArray(), history = new JsonArray(), queries = new JsonArray();
            for (int i=0;i<61;i++) {
                JsonObject row = new JsonObject(); row.addProperty("title","Chapter "+i); row.addProperty("url",prefix+"guide#ch-"+i); row.addProperty("time",base+i); row.addProperty("folder","章节");
                marks.add(row);
            }
            for (int i=0;i<5000;i++) {
                JsonObject row = new JsonObject(); row.addProperty("title","Visit "+i); row.addProperty("url",prefix+"h#h-"+i); row.addProperty("time",base+(i*37L)%5000L); row.addProperty("visits",2);
                history.add(row);
            }
            for (String[] q : new String[][]{{"old-term","10"},{"new-term","300"},{"mid-term","200"}}) {
                JsonObject row = new JsonObject(); row.addProperty("text",q[0]); row.addProperty("time",base+Long.parseLong(q[1])); queries.add(row);
            }
            JsonObject settings = new JsonObject(); settings.addProperty("theme","dark"); settings.add("sleepAllow",SafeHttp.JSON.toJsonTree(List.of("migration.mica.example")));
            JsonObject doc = new JsonObject(); doc.addProperty("format","mica-backup-v2"); doc.addProperty("version","0.7.2"); doc.addProperty("exported",base);
            doc.add("bookmarks",marks); doc.add("history",history); doc.add("searchQueries",queries); doc.add("settings",settings);
            String token = migStash(SafeHttp.JSON.toJson(BackupStore.buildBackup(doc,false)));
            JsonObject applyPayload = new JsonObject(); applyPayload.addProperty("token",token);
            applyPayload.add("categories",SafeHttp.JSON.toJsonTree(List.of("bookmarks","history","searchQueries","settings")));
            JsonObject receipt = invoke("applyBackup",applyPayload.toString()).getAsJsonObject();
            require(receipt.getAsJsonObject("added").get("bookmarks").getAsInt()==61,"61 chapter bookmarks added");
            require(receipt.getAsJsonObject("added").get("history").getAsInt()==5000,"5,000 history added");
            require(receipt.getAsJsonObject("added").get("searchQueries").getAsInt()==3,"3 queries added");
            require(receipt.getAsJsonObject("errors").size()==0,"no category errors on full import");

            JsonObject s = migSummary();
            require(s.get("b").getAsInt()==61 && s.get("hasCh0").getAsBoolean() && s.get("hasCh60").getAsBoolean(),"chapter anchors preserved in memory");
            require(s.get("h").getAsInt()==5000 && s.get("sortedH").getAsBoolean() && s.get("hasH4999").getAsBoolean(),"5,000 history sorted by time");
            require(s.getAsJsonArray("q").toString().equals("[\"new-term\",\"mid-term\",\"old-term\"]"),"queries sorted newest first");
            require(s.get("allow").isJsonArray() && s.get("allow").toString().contains("migration.mica.example"),"sleepAllow survived on device");
            note("MIGRATION_ANCHORS_AND_5000_OK");

            // 2) Selective settings-only restore leaves record revisions and arrays untouched.
            JsonObject onlySettings = new JsonObject(); onlySettings.addProperty("format","mica-backup-v2"); onlySettings.add("settings",SafeHttp.JSON.toJsonTree(Map.of("theme","light")));
            String t2 = migStash(SafeHttp.JSON.toJson(onlySettings));
            JsonObject p2 = new JsonObject(); p2.addProperty("token",t2); p2.add("categories",SafeHttp.JSON.toJsonTree(List.of("settings")));
            JsonObject r2 = invoke("applyBackup",p2.toString()).getAsJsonObject();
            require(r2.get("settingsRestored").getAsBoolean() && (!r2.has("settingsError") || r2.get("settingsError").isJsonNull()),"settings-only restore succeeded");
            JsonObject s2 = migSummary();
            require(s2.get("bRev").getAsLong()==s.get("bRev").getAsLong() && s2.get("hRev").getAsLong()==s.get("hRev").getAsLong()
                && s2.get("qRev").getAsLong()==s.get("qRev").getAsLong() && "light".equals(s2.get("theme").getAsString()),"selective settings did not rewrite lists");
            note("MIGRATION_SELECTIVE_REVISIONS_OK");

            // 3) Duplicate vs capacity accounting.
            JsonObject dupDoc = new JsonObject(); dupDoc.addProperty("format","mica-backup-v2");
            JsonArray twoMarks = new JsonArray(); twoMarks.add(marks.get(0).deepCopy()); twoMarks.add(marks.get(1).deepCopy());
            dupDoc.add("bookmarks",twoMarks);
            String t3 = migStash(SafeHttp.JSON.toJson(dupDoc));
            JsonObject p3 = new JsonObject(); p3.addProperty("token",t3); p3.add("categories",SafeHttp.JSON.toJsonTree(List.of("bookmarks")));
            JsonObject r3 = invoke("applyBackup",p3.toString()).getAsJsonObject();
            require(r3.getAsJsonObject("added").get("bookmarks").getAsInt()==0 && r3.getAsJsonObject("duplicates").get("bookmarks").getAsInt()==2
                && r3.getAsJsonObject("capacity").get("bookmarks").getAsInt()==0 && r3.getAsJsonObject("skipped").get("bookmarks").getAsInt()==2,"duplicate receipt classified");

            // 4) Batch bookmark and search removal through the real bridge.
            JsonObject rev = new JsonObject(); rev.addProperty("revision",s2.get("bRev").getAsLong());
            rev.add("urls",SafeHttp.JSON.toJsonTree(List.of(prefix+"guide#ch-0",prefix+"guide#ch-60")));
            rev.addProperty("tabId",s.get("activeId").getAsString());
            invoke("removeBookmarks",rev.toString());
            JsonObject stale = rev.deepCopy(); stale.addProperty("revision",s2.get("bRev").getAsLong());
            reject("removeBookmarks",stale.toString());
            JsonObject afterB = migSummary();
            require(afterB.get("b").getAsInt()==59 && !afterB.get("hasCh0").getAsBoolean() && !afterB.get("hasCh60").getAsBoolean() && afterB.get("hasCh1").getAsBoolean(),"batch delete removed exact pair");

            JsonObject qr = new JsonObject(); qr.add("indices",SafeHttp.JSON.toJsonTree(List.of(0,2))); qr.addProperty("revision",afterB.get("qRev").getAsLong()); qr.addProperty("tabId",afterB.get("activeId").getAsString());
            invoke("removeSearchQueries",qr.toString());
            require(migSummary().getAsJsonArray("q").toString().equals("[\"mid-term\"]"),"plural search removal left mid-term");
            note("MIGRATION_BATCH_DELETE_OK");

            // 5) Real SAF system picker: cancellation, 100-second dwell, export, re-import and idempotent merge.
            migStartAsync("pickBackupFile","{}");
            awaitDocumentsUi(20000);
            require(getUiAutomation().performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK),"back dismisses system picker");
            JsonObject cancelReply = migAwaitAsync(20000);
            require(cancelReply.get("ok").getAsBoolean() && (cancelReply.get("value") == null || cancelReply.get("value").isJsonNull()),"picker cancel resolves null without error");
            note("MIGRATION_PICKER_CANCEL_OK");

            JsonObject exportPayload = new JsonObject(); exportPayload.addProperty("encrypted",false);
            exportPayload.add("startSettings",SafeHttp.JSON.toJsonTree(Map.of("layout","standard","wallpaper",Map.of("kind","mountain"),"links",List.of())));
            migStartAsync("exportBackup",exportPayload.toString());
            awaitDocumentsUi(20000);
            long dwellStart = android.os.SystemClock.elapsedRealtime();
            while (android.os.SystemClock.elapsedRealtime() - dwellStart < 100000L) {
                require("true".equals(evaluate(chrome,"window.__migAsync===null")),"picker bridge still pending during 100s dwell");
                Thread.sleep(500L);
            }
            require(clickDocumentsSave(),"DocumentsUI Save control clicked after 100s");
            JsonObject exportReply = migAwaitAsync(30000);
            require(exportReply.get("ok").getAsBoolean() && exportReply.get("value").isJsonObject(),"export resolved after returning to foreground");
            JsonObject exported = exportReply.getAsJsonObject("value");
            require(exported.get("bytes").getAsInt() > 10000,"exported file non-empty");
            String exportedName = exported.get("file").getAsString();
            note("MIGRATION_PICKER_100S_EXPORT_OK bytes=" + exported.get("bytes").getAsInt());

            migStartAsync("pickBackupFile","{}");
            awaitDocumentsUi(20000);
            require(clickDocumentsFile(exportedName,25000),"exported file found in DocumentsUI by name");
            JsonObject pickReply = migAwaitAsync(30000);
            require(pickReply.get("ok").getAsBoolean() && pickReply.get("value").isJsonObject(),"pick returned after foreground resume");
            JsonObject picked = pickReply.getAsJsonObject("value");
            require(picked.getAsJsonObject("counts").get("bookmarks").getAsInt()==59 && picked.getAsJsonObject("counts").get("history").getAsInt()==5000,"re-imported file has 59 bookmarks and 5,000 history");
            JsonObject reapply = new JsonObject(); reapply.addProperty("token",picked.get("token").getAsString()); reapply.add("categories",SafeHttp.JSON.toJsonTree(List.of("bookmarks")));
            JsonObject reReceipt = invoke("applyBackup",reapply.toString()).getAsJsonObject();
            require(reReceipt.getAsJsonObject("added").get("bookmarks").getAsInt()==0 && reReceipt.getAsJsonObject("duplicates").get("bookmarks").getAsInt()==59,"re-import merged with zero duplicates written");
            note("MIGRATION_SAF_ROUNDTRIP_OK reapplyAdded=0");

            // Picker expiry: simulate a >5 minute selection by aging pickerStarted, then pick a real document.
            migStartAsync("pickBackupFile","{}");
            awaitDocumentsUi(20000);
            Field startedField = MainActivity.class.getDeclaredField("pickerStarted"); startedField.setAccessible(true);
            final long fiveMinutesAgo = android.os.SystemClock.elapsedRealtime() - 300001L;
            runOnMainSync(() -> { try { startedField.setLong(activity, fiveMinutesAgo); } catch (Exception e) { throw new IllegalStateException(e); } });
            require(clickDocumentsFile(exportedName,25000),"expired picker test clicks the exported file");
            JsonObject expiredReply = migAwaitAsync(30000);
            require(!expiredReply.get("ok").getAsBoolean() && expiredReply.has("code") && expiredReply.get("code").getAsString().equals("STALE_DOCUMENT"),"over-five-minute picker result rejected as expired");
            require(migSummary().get("b").getAsInt()==59,"expired selection wrote no records");
            note("MIGRATION_PICKER_EXPIRED_OK rejected=true unchanged=true");

            // 6) Durable SharedPreferences check before killing the process.
            android.content.SharedPreferences prefs = activity.getSharedPreferences("mica-local-v1",android.content.Context.MODE_PRIVATE);
            prefs.edit().commit();
            require(SafeHttp.JSON.fromJson(prefs.getString("history","[]"),JsonArray.class).size()==5000,"5000 history persisted to SharedPreferences");
            JsonObject saved = new JsonObject(); saved.addProperty("ready",true); saved.addProperty("runPrefix",prefix);
            try (FileOutputStream out = new FileOutputStream(record)) { out.write(SafeHttp.JSON.toJson(saved).getBytes(StandardCharsets.UTF_8)); }
            note("MIGRATION_PREPARE_OK pickerCancel=true dwellMs=100000 safRoundtrip=true history5000=true");
            return;
        }

        require(record.isFile(),"prepare stage record exists");
        JsonObject s = migSummary();
        require(s.get("b").getAsInt()==59 && s.get("h").getAsInt()==5000 && s.get("sortedH").getAsBoolean()
            && !s.get("hasCh0").getAsBoolean() && s.get("hasCh1").getAsBoolean() && s.get("hasCh60").getAsBoolean() == false,"cold restart preserved 59 bookmarks and 5,000 history");
        require(s.getAsJsonArray("q").toString().equals("[\"mid-term\"]"),"cold restart preserved remaining query");
        require(s.get("allow").toString().contains("migration.mica.example"),"sleepAllow survived cold restart");
        android.content.SharedPreferences prefs = activity.getSharedPreferences("mica-local-v1",android.content.Context.MODE_PRIVATE);
        require(SafeHttp.JSON.fromJson(prefs.getString("history","[]"),JsonArray.class).size()==5000,"SharedPreferences still holds 5,000 history");
        note("MIGRATION_VERIFY_OK coldRestart=true bookmarks=59 history=5000 anchors=true sleepAllow=true");

        // Clean only our own synthetic fixtures through the real bridge.
        JsonArray own = new JsonArray();
        for (int i=0;i<61;i++) if (i != 0 && i != 60) own.add(prefix+"guide#ch-"+i);
        JsonObject rm = new JsonObject(); rm.add("urls",own); rm.addProperty("revision",s.get("bRev").getAsLong()); rm.addProperty("tabId",s.get("activeId").getAsString());
        invoke("removeBookmarks",rm.toString());
        JsonObject ch = new JsonObject(); ch.addProperty("revision",migSummary().get("hRev").getAsLong());
        invoke("clearHistory",ch.toString());
        JsonObject qrm = new JsonObject(); qrm.add("indices",SafeHttp.JSON.toJsonTree(List.of(0))); qrm.addProperty("revision",migSummary().get("qRev").getAsLong());
        invoke("removeSearchQueries",qrm.toString());
        invoke("settings","{\"theme\":\"system\"}");
        require(record.delete(),"migration record removed");
        JsonObject clean = migSummary();
        require(clean.get("b").getAsInt()==0 && clean.get("h").getAsInt()==0 && clean.getAsJsonArray("q").size()==0,"profile clean after migration verify");

        runStopLoadingCheck();
        note("MIGRATION_CLEANED");
    }

    private void runStopLoadingCheck() throws Exception {
        String activeBefore = migSummary().get("activeId").getAsString();
        java.util.concurrent.atomic.AtomicInteger slowHits = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger slowClosed = new java.util.concurrent.atomic.AtomicInteger();
        String slowTabId = invoke("newTab","{}").getAsString();
        invoke("switchTab","{\"id\":\""+slowTabId+"\"}");
        runOnMainSync(() -> {
            try {
                for (Object tab : (List<?>)privateField(activity,"tabs")) if (slowTabId.equals(privateField(tab,"id"))) {
                    java.lang.reflect.Method attach = MainActivity.class.getDeclaredMethod("attach",tab.getClass());
                    attach.setAccessible(true); attach.invoke(activity,tab);
                    WebView view = (WebView)privateField(tab,"view");
                    android.webkit.WebViewClient original = view.getWebViewClient();
                    view.setWebViewClient(new android.webkit.WebViewClient() {
                        @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView web,android.webkit.WebResourceRequest request) {
                            if (!"slow.mica.example".equals(request.getUrl().getHost())) return original.shouldInterceptRequest(web,request);
                            if (!request.isForMainFrame()) return new android.webkit.WebResourceResponse("image/png","UTF-8",200,"OK",Map.of("Cache-Control","no-store"),new java.io.ByteArrayInputStream(new byte[0]));
                            slowHits.incrementAndGet();
                            byte[] head = "<!doctype html><meta charset=utf-8><title>Slow</title><p>partial".getBytes(StandardCharsets.UTF_8);
                            final java.io.PipedInputStream in = new java.io.PipedInputStream();
                            try {
                                final java.io.PipedOutputStream out = new java.io.PipedOutputStream(in);
                                out.write(head); out.flush();
                                new Thread(() -> { try { Thread.sleep(60000L); } catch (InterruptedException ignored) {} try { out.close(); } catch (Exception ignored) {} }, "mica-slow-writer").start();
                            } catch (Exception e) { throw new IllegalStateException(e); }
                            java.io.InputStream body = new java.io.FilterInputStream(in) {
                                boolean counted = false;
                                @Override public void close() throws java.io.IOException { if (!counted) { counted = true; slowClosed.incrementAndGet(); } super.close(); }
                            };
                            return new android.webkit.WebResourceResponse("text/html","UTF-8",200,"OK",Map.of("Cache-Control","no-store"),body);
                        }
                        @Override public boolean shouldOverrideUrlLoading(WebView web,android.webkit.WebResourceRequest request) { return original.shouldOverrideUrlLoading(web,request); }
                        @Override public void onPageStarted(WebView web,String url,android.graphics.Bitmap icon) { original.onPageStarted(web,url,icon); }
                        @Override public void onPageFinished(WebView web,String url) { original.onPageFinished(web,url); }
                        @Override public void doUpdateVisitedHistory(WebView web,String url,boolean reload) { original.doUpdateVisitedHistory(web,url,reload); }
                        @Override public void onReceivedError(WebView web,android.webkit.WebResourceRequest request,android.webkit.WebResourceError error) { original.onReceivedError(web,request,error); }
                        @Override public void onReceivedHttpError(WebView web,android.webkit.WebResourceRequest request,android.webkit.WebResourceResponse response) { original.onReceivedHttpError(web,request,response); }
                        @Override public void onReceivedSslError(WebView web,android.webkit.SslErrorHandler handler,android.net.http.SslError error) { original.onReceivedSslError(web,handler,error); }
                        @Override public boolean onRenderProcessGone(WebView web,android.webkit.RenderProcessGoneDetail detail) { return original.onRenderProcessGone(web,detail); }
                    });
                }
            } catch (Exception e) { throw new IllegalStateException(e); }
        });
        String expectedUrl = "https://slow.mica.example/stop-test";
        invoke("navigate","{\"input\":\""+expectedUrl+"\",\"tabId\":\""+slowTabId+"\"}");
        long javaDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        Boolean javaLoading = null;
        while (System.nanoTime() < javaDeadline) {
            for (Object tab : (List<?>)privateField(activity,"tabs")) if (slowTabId.equals(privateField(tab,"id"))) { javaLoading = (Boolean)privateField(tab,"loading"); break; }
            if (Boolean.TRUE.equals(javaLoading) && slowHits.get() >= 1) break;
            Thread.sleep(50L);
        }
        final int hitsAtStop = slowHits.get();
        JsonObject stopPayload = new JsonObject(); stopPayload.addProperty("tabId",slowTabId); stopPayload.addProperty("expectedUrl",expectedUrl); stopPayload.addProperty("stop",true);
        invoke("reload",stopPayload.toString());
        long stopEnd = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        Boolean afterLoading = true;
        while (System.nanoTime() < stopEnd) {
            for (Object tab : (List<?>)privateField(activity,"tabs")) if (slowTabId.equals(privateField(tab,"id"))) { afterLoading = (Boolean)privateField(tab,"loading"); break; }
            if (!afterLoading) break;
            Thread.sleep(50L);
        }
        Thread.sleep(300L);
        String finalLoading = String.valueOf(afterLoading) + " hitsAtStop=" + hitsAtStop;
        invoke("closeTab","{\"id\":\""+slowTabId+"\"}");
        invoke("switchTab","{\"id\":\""+activeBefore+"\"}");
        // Remove only slow.mica.example rows from history via the batch action, never touching other rows.
        JsonObject hSnap = invoke("snapshot","{}").getAsJsonObject();
        JsonArray hArr = hSnap.getAsJsonArray("history"), indices = new JsonArray();
        for (int i=0;i<hArr.size();i++) { String u = hArr.get(i).getAsJsonObject().get("url").getAsString(); if (u.startsWith("https://slow.mica.example/")) indices.add(i); }
        if (indices.size() > 0) { JsonObject rm = new JsonObject(); rm.add("indices",indices); rm.addProperty("revision",hSnap.get("historyRevision").getAsLong()); invoke("removeHistory",rm.toString()); }
        note("STOP_DIAGNOSTIC hitsAtStop=" + hitsAtStop + " hitsAfter=" + slowHits.get() + " closed=" + slowClosed.get() + " loadingBefore=" + javaLoading + " loadingAfter=" + finalLoading);
        require(Boolean.TRUE.equals(javaLoading) && hitsAtStop >= 1,"page was loading before stop");
        require(slowHits.get()==hitsAtStop,"stop must not start a new navigation: before=" + hitsAtStop + " after=" + slowHits.get());
        require(!Boolean.TRUE.equals(afterLoading),"loading state cleared after stop: " + finalLoading);
        note("MIGRATION_STOP_LOADING_OK mainRequestsBefore=" + hitsAtStop + " mainRequestsAfter=" + slowHits.get() + " loadingCleared=true");
    }

    /** Removes only exact test-domain records, re-reading snapshots after each batch. Never touches non-fixture rows. */
    private void cleanupFixtureData() throws Exception {
        for (int pass=0; pass<20; pass++) {
            JsonObject snap = invoke("snapshot","{}").getAsJsonObject();
            JsonArray creds = snap.getAsJsonArray("credentials"), ids = new JsonArray();
            for (JsonElement el : creds) { JsonObject c = el.getAsJsonObject();
                String host = android.net.Uri.parse(c.get("url").getAsString()).getHost();
                if ("feature.mica.example".equals(host) && "feature-user".equals(c.get("username").getAsString()))
                    ids.add(c.get("id").getAsString());
            }
            if (ids.size() == 0) break;
            for (JsonElement id : ids) {
                try {
                    JsonObject s2 = invoke("snapshot","{}").getAsJsonObject();
                    JsonObject rm = new JsonObject(); rm.addProperty("revision",s2.get("credentialRevision").getAsLong());
                    rm.addProperty("id",id.getAsString()); rm.addProperty("tabId",s2.get("activeId").getAsString());
                    invoke("removeCredential",rm.toString());
                } catch (Exception | AssertionError failure) { note("FIXTURE_CRED_REMOVE_RETRY reason=" + String.valueOf(failure.getMessage()).substring(0, Math.min(160, String.valueOf(failure.getMessage()).length()))); }
            }
        }
        for (int pass=0; pass<20; pass++) {
            JsonObject snap = invoke("snapshot","{}").getAsJsonObject();
            JsonArray hist = snap.getAsJsonArray("history"), indices = new JsonArray();
            for (int i=0;i<hist.size();i++) {
                String host = android.net.Uri.parse(hist.get(i).getAsJsonObject().get("url").getAsString()).getHost();
                android.net.Uri uri = android.net.Uri.parse(hist.get(i).getAsJsonObject().get("url").getAsString());
                if ("feature.mica.example".equals(host) || "feature-other.mica.example".equals(host) || "mica 浏览器".equals(uri.getQueryParameter("q"))) indices.add(i);
            }
            if (indices.size() == 0) break;
            JsonObject rm = new JsonObject(); rm.add("indices",indices); rm.addProperty("revision",snap.get("historyRevision").getAsLong()); rm.addProperty("tabId",snap.get("activeId").getAsString());
            invoke("removeHistory",rm.toString());
        }
        // History lives in async SharedPreferences; commit synchronously before am instrument may end the process.
        ((android.content.SharedPreferences)privateField(activity,"preferences")).edit().commit();
    }

    private void runDnsWebCheck() throws Exception {
        invoke("snapshot","{}");
        String t1 = invoke("newTab","{}").getAsString();
        try {
            invoke("settings","{\"dns\":\"https://dns.alidns.com/dns-query\"}");
            require("https://dns.alidns.com/dns-query".equals(featureSettings().get("dns").getAsString()),"DoH active before page load");
            invoke("navigate","{\"input\":\"https://example.com/\",\"tabId\":\""+t1+"\"}");
            awaitTabLoaded(t1,"https://example.com");
        } catch (Throwable failure) { noteTabState("DoH load failure", t1); throw failure; }
        reject("settings","{\"dns\":\"https://223.5.5.5:1/dns-query\"}");
        require("https://dns.alidns.com/dns-query".equals(featureSettings().get("dns").getAsString()),"working DoH kept after rejected switch");
        invoke("settings","{\"dns\":\"\"}");
        require("".equals(featureSettings().get("dns").getAsString()),"custom DNS cleared");
        invoke("closeTab","{\"id\":\""+t1+"\"}");

        reject("settings","{\"dns\":\"https://223.5.5.5:1/dns-query\"}");
        String t2 = invoke("newTab","{}").getAsString();
        try {
            invoke("navigate","{\"input\":\"https://example.com/\",\"tabId\":\""+t2+"\"}");
            awaitTabLoaded(t2,"https://example.com");
        } catch (Throwable failure) { noteTabState("fallback load failure", t2); throw failure; }
        invoke("closeTab","{\"id\":\""+t2+"\"}");
        // Remove only the example.com history entries produced by this check on the disposable .dev package.
        for (int pass = 0; pass < 10; pass++) {
            JsonObject snap = invoke("snapshot","{}").getAsJsonObject();
            JsonArray indices = new JsonArray();
            JsonArray hist = snap.getAsJsonArray("history");
            for (int i = 0; i < hist.size(); i++) {
                String host = android.net.Uri.parse(hist.get(i).getAsJsonObject().get("url").getAsString()).getHost();
                if ("example.com".equals(host)) indices.add(i);
            }
            if (indices.size() == 0) break;
            JsonObject rm = new JsonObject(); rm.add("indices",indices); rm.addProperty("revision",snap.get("historyRevision").getAsLong());
            invoke("removeHistory",rm.toString());
        }
    }
    private void awaitTabLoaded(String tabId, String urlPrefix) throws Exception {
        await("tab " + tabId + " loaded " + urlPrefix, "window.__lastNativeSnapshot && window.__lastNativeSnapshot.tabs.some(t=>t.id==='"+tabId+"' && t.url.startsWith('"+urlPrefix+"') && t.loading===false && !t.error && t.title)",25000);
        noteTabState("loaded", tabId);
    }
    private void noteTabState(String tag, String tabId) throws Exception {
        try {
            String desc = evaluate(chrome, "JSON.stringify((window.__lastNativeSnapshot?.tabs||[]).filter(t=>t.id==='"+tabId+"').map(t=>({url:t.url,title:t.title,loading:t.loading,error:t.error||null})))");
            note("TAB_STATE " + tag + " " + desc);
        } catch (Exception ignored) {}
    }
    private JsonObject migSummary() throws Exception {
        String script = "(()=>{window.__migSum=null;mica.invoke('snapshot',{}).then(s=>{window.__migSum={"
            + "activeId:s.activeId,b:s.bookmarks.length,h:s.history.length,q:s.searchQueries.map(x=>x.text),"
            + "bRev:s.bookmarkRevision,hRev:s.historyRevision,qRev:s.searchQueryRevision,theme:s.settings.theme,allow:s.settings.sleepAllow||[],"
            + "hasCh0:s.bookmarks.some(x=>x.url.endsWith('#ch-0')),hasCh1:s.bookmarks.some(x=>x.url.endsWith('#ch-1')),"
            + "hasCh60:s.bookmarks.some(x=>x.url.endsWith('#ch-60')),hasH4999:s.history.some(x=>x.url.endsWith('#h-4999')),"
            + "sortedH:s.history.every((x,i,a)=>i===0||a[i-1].time>=x.time)};});return true})()";
        evaluate(chrome,script);
        await("compact snapshot summary","window.__migSum!==null",15000);
        return SafeHttp.JSON.fromJson(evaluate(chrome,"window.__migSum"),JsonObject.class);
    }
    private String migStash(String raw) throws Exception {
        Object selection = privateField(activity,"backupSelection");
        java.lang.reflect.Method stash = selection.getClass().getDeclaredMethod("stash",String.class,long.class);
        stash.setAccessible(true);
        return (String) stash.invoke(selection,raw,System.currentTimeMillis());
    }
    private void migStartAsync(String action, String payload) throws Exception {
        evaluate(chrome,"(()=>{window.__migAsync=null;mica.invoke("+SafeHttp.JSON.toJson(action)+","+payload+").then(v=>{window.__migAsync={ok:true,value:v===undefined?null:v}},e=>{window.__migAsync={ok:false,error:String(e&&e.message||e),code:String(e&&e.code||'')}});return true})()");
    }
    private JsonObject migAwaitAsync(long timeoutMs) throws Exception {
        await("async picker bridge reply","window.__migAsync!==null",timeoutMs);
        return SafeHttp.JSON.fromJson(evaluate(chrome,"window.__migAsync"),JsonObject.class);
    }
    private boolean docsUiVisible() {
        AccessibilityNodeInfo root = getUiAutomation().getRootInActiveWindow();
        CharSequence pkg = root != null ? root.getPackageName() : null;
        return pkg != null && pkg.toString().contains("documentsui");
    }
    private void awaitDocumentsUi(long timeoutMs) throws Exception {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < end) { if (docsUiVisible()) return; Thread.sleep(200L); }
        throw new AssertionError("DocumentsUI did not appear");
    }
    private static boolean clickNode(AccessibilityNodeInfo node) {
        for (AccessibilityNodeInfo cur = node; cur != null; cur = cur.getParent()) {
            if (cur.isEnabled() && cur.isClickable() && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        }
        return false;
    }
    private boolean clickDocumentsSave() throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < end) {
            AccessibilityNodeInfo root = getUiAutomation().getRootInActiveWindow();
            if (root != null) {
                List<AccessibilityNodeInfo> byId = root.findAccessibilityNodeInfosByViewId("android:id/button1");
                for (AccessibilityNodeInfo node : byId) if (node.isEnabled() && clickNode(node)) return true;
                for (String label : List.of("Save","保存")) for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(label))
                    if (node.getText() != null && label.equals(node.getText().toString()) && clickNode(node)) return true;
            }
            Thread.sleep(250L);
        }
        return false;
    }
    private boolean clickDocumentsFile(String name, long timeoutMs) throws Exception {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < end) {
            AccessibilityNodeInfo root = getUiAutomation().getRootInActiveWindow();
            if (root != null) for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(name))
                if (node.getText() != null && name.equals(node.getText().toString()) && clickNode(node)) return true;
            Thread.sleep(300L);
        }
        return false;
    }

    // ===== 0.8.1 P1/P3 真机实测：满资料库备份端到端、主线程停顿、输入延迟、40 标签与内存。只在隔离 .dev 包运行并自清理。 =====
    private static final class MainLagProbe {
        private volatile boolean running;
        private Thread thread;
        private volatile long maxLagMs, samples;
        void start() {
            running = true; maxLagMs = 0; samples = 0;
            Thread worker = new Thread(() -> {
                while (running) {
                    long started = android.os.SystemClock.uptimeMillis();
                    CountDownLatch tick = new CountDownLatch(1);
                    new Handler(Looper.getMainLooper()).post(tick::countDown);
                    try {
                        if (!tick.await(5, TimeUnit.SECONDS)) { if (running) maxLagMs = Math.max(maxLagMs, 5000L); continue; }
                    } catch (InterruptedException stop) { return; }
                    long lag = android.os.SystemClock.uptimeMillis() - started;
                    if (lag > maxLagMs) maxLagMs = lag;
                    samples++;
                    try { Thread.sleep(10); } catch (InterruptedException stop) { return; }
                }
            }, "mica-perf-main-lag");
            worker.setDaemon(true);
            thread = worker;
            worker.start();
        }
        long[] stop() throws InterruptedException {
            running = false;
            Thread worker = thread;
            if (worker != null) worker.join(3000);
            return new long[]{maxLagMs, samples};
        }
    }
    private void awaitFast(String label, String expression, long timeoutMs, long pollMs) throws Exception {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < end) {
            if ("true".equals(evaluate(chrome, expression))) return;
            Thread.sleep(pollMs);
        }
        throw new AssertionError(label + " timed out");
    }
    private JsonObject perfInvoke(String action, String payloadJson, long timeoutMs) throws Exception {
        evaluate(chrome, "(()=>{window.__perfCall=null;const t0=performance.now();mica.invoke(" + SafeHttp.JSON.toJson(action) + "," + payloadJson + ").then(v=>{window.__perfCall={ok:true,ms:Math.round((performance.now()-t0)*10)/10,value:v===undefined?null:v}},e=>{window.__perfCall={ok:false,ms:Math.round((performance.now()-t0)*10)/10,error:String(e&&e.message||e)}});return true})()");
        awaitFast("perf bridge " + action, "window.__perfCall!==null", timeoutMs, 25);
        JsonObject reply = SafeHttp.JSON.fromJson(evaluate(chrome, "window.__perfCall"), JsonObject.class);
        if (!reply.get("ok").getAsBoolean()) throw new IllegalStateException(action + ": " + reply.get("error").getAsString());
        return reply;
    }
    private static long statusKb(String status, String key) {
        for (String line : status.split("\n")) if (line.startsWith(key + ":")) {
            String[] parts = line.trim().split("\\s+");
            if (parts.length >= 2) try { return Long.parseLong(parts[1]); } catch (NumberFormatException ignored) { }
        }
        return 0;
    }
    private String perfMemory() {
        try {
            String status = new String(java.nio.file.Files.readAllBytes(new File("/proc/self/status").toPath()), StandardCharsets.UTF_8);
            return "rssKb=" + statusKb(status, "VmRSS") + " hwmKb=" + statusKb(status, "VmHWM");
        } catch (Exception error) { return "rssKb=0 hwmKb=0"; }
    }
    private static double percentile(List<Double> sorted, double fraction) {
        if (sorted.isEmpty()) return 0;
        int index = (int) Math.ceil(fraction * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, index)));
    }
    private void runPerf() throws Exception {
        require(BuildConfig.APPLICATION_ID.endsWith(".dev"), "perf test runs only on an isolated .dev package");
        String prefix = "https://perf.mica.example/";
        long base = 1798113600000L;
        int nb = BrowserLibrary.MAX_BOOKMARKS, nh = BrowserLibrary.MAX_HISTORY, nq = BrowserLibrary.MAX_SEARCH_QUERIES;
        String passphrase = "Perf-pass-081!";
        String originalTab = null;
        String typingScript = """
            (() => {
              const out = { error: null, steps: [] };
              const input = document.querySelector('[data-testid="hero-search-input"]');
              if (!input) { out.error = 'no-input'; window.__perfTyping = out; return true; }
              input.focus();
              const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
              const app = document.querySelector('.app');
              const typeValue = (value) => new Promise((resolve) => {
                const t0 = performance.now();
                let mutated = 0, dispatchEnd = 0, finished = false;
                const settle = () => {
                  if (finished) return;
                  finished = true;
                  mo.disconnect();
                  const menu = document.querySelector('[data-testid="hero-menu"]');
                  const options = menu ? [...menu.querySelectorAll('[role="option"]')] : [];
                  resolve({
                    ms: Math.round(((mutated || dispatchEnd || performance.now()) - t0) * 100) / 100,
                    dispatchMs: Math.round((dispatchEnd - t0) * 100) / 100,
                    changed: !!mutated,
                    sync: !!mutated && mutated <= dispatchEnd + 0.25,
                    items: options.length,
                    hit: options.some(o => /Perf|perf|性能/.test(o.textContent || ''))
                  });
                };
                const mo = new MutationObserver(() => { if (!mutated) mutated = performance.now(); settle(); });
                mo.observe(app, { subtree: true, childList: true, characterData: true });
                setter.call(input, value);
                input.dispatchEvent(new Event('input', { bubbles: true }));
                dispatchEnd = performance.now();
                queueMicrotask(() => { if (mutated) settle(); });
                setTimeout(() => { if (!finished) settle(); }, 100);
              });
              const words = ['perf 历史 499', 'perf-query-499', '性能', 'perf 书签 1999', 'perf.mica.example/h#4999'];
              const steps = [];
              for (const word of words) { steps.push(''); for (let i = 1; i <= word.length; i++) steps.push(word.slice(0, i)); }
              (async () => {
                for (const value of steps) {
                  const step = await typeValue(value);
                  step.value = value;
                  out.steps.push(step);
                  await new Promise(r => setTimeout(r, 0));
                }
                setter.call(input, '');
                input.dispatchEvent(new Event('input', { bubbles: true }));
                input.blur();
                window.__perfTyping = out;
              })();
              return true;
            })()
            """;
        try {
            await("perf home ready", "!!document.querySelector('[data-testid=\"hero-search-input\"]')", 15000);
            JsonObject start = invoke("snapshot", "{}").getAsJsonObject();
            originalTab = start.get("activeId").getAsString();
            require(start.getAsJsonArray("bookmarks").size() == 0 && start.getAsJsonArray("history").size() == 0
                && start.getAsJsonArray("searchQueries").size() == 0 && start.getAsJsonArray("tabs").size() == 1,
                "perf test requires a clean isolated .dev library with one tab: b=" + start.getAsJsonArray("bookmarks").size()
                    + " h=" + start.getAsJsonArray("history").size() + " q=" + start.getAsJsonArray("searchQueries").size()
                    + " tabs=" + start.getAsJsonArray("tabs").size());
            note("PERF_START " + perfMemory() + " limitBookmarks=" + nb + " limitHistory=" + nh + " limitQueries=" + nq + " tabLimit=" + SessionState.TAB_LIMIT);

            // 1) 最大资料库经真实桥导入（全新行，而非重复行），同时采样主线程停顿。
            JsonArray marks = new JsonArray(), history = new JsonArray(), queries = new JsonArray();
            for (int i = 0; i < nb; i++) { JsonObject row = new JsonObject(); row.addProperty("title", "Perf 书签 " + i); row.addProperty("url", prefix + "b#" + i); row.addProperty("time", base + i); row.addProperty("folder", "性能"); marks.add(row); }
            for (int i = 0; i < nh; i++) { JsonObject row = new JsonObject(); row.addProperty("title", "Perf 历史 " + i); row.addProperty("url", prefix + "h#" + i); row.addProperty("time", base + ((i * 37L) % nh) * 1000L); row.addProperty("visits", 2); history.add(row); }
            for (int i = 0; i < nq; i++) { JsonObject row = new JsonObject(); row.addProperty("text", "perf-query-" + i); row.addProperty("time", base + i * 1000L); queries.add(row); }
            JsonObject doc = new JsonObject(); doc.addProperty("format", "mica-backup-v2"); doc.addProperty("version", "0.8.1"); doc.addProperty("exported", base);
            doc.add("bookmarks", marks); doc.add("history", history); doc.add("searchQueries", queries); doc.add("settings", new JsonObject());
            String plainRaw = SafeHttp.JSON.toJson(BackupStore.buildBackup(doc, false));
            int plainBytes = plainRaw.getBytes(StandardCharsets.UTF_8).length;
            require(plainBytes < BackupStore.MAX_PLAIN_BYTES, "perf fixture fits the plain backup limit");
            JsonObject applyPayload = new JsonObject(); applyPayload.addProperty("token", migStash(plainRaw));
            applyPayload.add("categories", SafeHttp.JSON.toJsonTree(List.of("bookmarks", "history", "searchQueries")));
            MainLagProbe probe = new MainLagProbe();
            probe.start();
            JsonObject applied = perfInvoke("applyBackup", applyPayload.toString(), 240000);
            Thread.sleep(250L);
            long[] lag = probe.stop();
            JsonObject receipt = applied.getAsJsonObject("value");
            require(receipt.getAsJsonObject("added").get("bookmarks").getAsInt() == nb
                && receipt.getAsJsonObject("added").get("history").getAsInt() == nh
                && receipt.getAsJsonObject("added").get("searchQueries").getAsInt() == nq
                && receipt.getAsJsonObject("errors").size() == 0, "all fixture rows imported from a fresh backup: " + receipt);
            note(String.format(Locale.ROOT, "PERF_BACKUP_IMPORT_OK ms=%.1f mainLagMaxMs=%d samples=%d plainBytes=%d added=%d/%d/%d", applied.get("ms").getAsDouble(), lag[0], lag[1], plainBytes, nb, nh, nq));
            note("PERF_MEM_AFTER_IMPORT " + perfMemory());

            // 2) 满资料库下的输入延迟：真实首页搜索框内逐字触发受控 input 事件，量到建议菜单 DOM 更新为止。
            evaluate(chrome, "(()=>{window.__perfTyping=null;return true})()");
            evaluate(chrome, typingScript);
            awaitFast("perf typing complete", "window.__perfTyping!==null", 120000, 50);
            JsonObject typing = SafeHttp.JSON.fromJson(evaluate(chrome, "window.__perfTyping"), JsonObject.class);
            require(typing.get("error") == null || typing.get("error").isJsonNull(), "home search input available: " + typing);
            List<Double> samples = new ArrayList<>();
            int hitSteps = 0, syncSteps = 0, asyncSteps = 0, unchangedSteps = 0, maxItems = 0;
            double slowestMs = 0; String slowestValue = "";
            for (JsonElement item : typing.getAsJsonArray("steps")) {
                JsonObject step = item.getAsJsonObject();
                double stepMs = step.get("ms").getAsDouble();
                samples.add(stepMs);
                if (step.get("changed").getAsBoolean()) { if (step.has("sync") && step.get("sync").getAsBoolean()) syncSteps++; else asyncSteps++; } else unchangedSteps++;
                if (step.get("hit").getAsBoolean()) hitSteps++;
                maxItems = Math.max(maxItems, step.get("items").getAsInt());
                if (stepMs > slowestMs) { slowestMs = stepMs; slowestValue = step.get("value").getAsString(); }
            }
            require(samples.size() >= 40, "typing benchmark produced enough measured updates: " + samples.size());
            require(hitSteps > 0 && maxItems > 0, "typing benchmark saw suggestion hits with the full library");
            Collections.sort(samples);
            note(String.format(Locale.ROOT, "PERF_TYPING_OK steps=%d p50=%.2fms p95=%.2fms max=%.2fms sync=%d async=%d unchanged=%d hitSteps=%d maxItems=%d slowest=%s",
                samples.size(), percentile(samples, 0.50), percentile(samples, 0.95), samples.get(samples.size() - 1), syncSteps, asyncSteps, unchangedSteps, hitSteps, maxItems, slowestValue));
            JsonObject snapshotReply = perfInvoke("snapshot", "{}", 60000);
            note(String.format(Locale.ROOT, "PERF_SNAPSHOT_OK ms=%.1f %s", snapshotReply.get("ms").getAsDouble(), perfMemory()));
            evaluate(chrome, "(()=>{window.__perfCall=null;return true})()");

            // 3a) 同机 CPU 代价基线：测试线程走与导出相同的整理/序列化与口令派生路径，用于解读 worker 线程耗时。
            long cpuBuildStart = android.os.SystemClock.uptimeMillis();
            String cpuPlain = SafeHttp.JSON.toJson(BackupStore.buildBackup(doc, true));
            long cpuBuildMs = android.os.SystemClock.uptimeMillis() - cpuBuildStart;
            long cpuEncryptStart = android.os.SystemClock.uptimeMillis();
            String cpuEncryptedSample = BackupCrypto.encrypt(cpuPlain, passphrase);
            long cpuEncryptMs = android.os.SystemClock.uptimeMillis() - cpuEncryptStart;
            long cpuParseStart = android.os.SystemClock.uptimeMillis();
            JsonObject cpuParsed = BackupStore.parseBackup(cpuEncryptedSample, passphrase);
            long cpuParseMs = android.os.SystemClock.uptimeMillis() - cpuParseStart;
            note("PERF_DEVICE_CPU buildSerializeMs=" + cpuBuildMs + " encryptMs=" + cpuEncryptMs + " decryptParseMs=" + cpuParseMs + " plainBytes=" + cpuPlain.getBytes(StandardCharsets.UTF_8).length + " encryptedBytes=" + cpuEncryptedSample.getBytes(StandardCharsets.UTF_8).length + " parsedHistory=" + cpuParsed.getAsJsonObject("counts").get("history").getAsInt());
            cpuPlain = null; cpuEncryptedSample = null; cpuParsed = null;

            // 3) 真实 SAF 加密导出（PBKDF2 120000 + JSON + 写文件均在 operations 线程）。
            String exportPayload = "{\"encrypted\":true,\"passphrase\":\"" + passphrase + "\",\"categories\":[\"bookmarks\",\"history\",\"searchQueries\"]}";
            migStartAsync("exportBackup", exportPayload);
            awaitDocumentsUi(20000);
            probe = new MainLagProbe();
            probe.start();
            long clickAt = android.os.SystemClock.uptimeMillis();
            require(clickDocumentsSave(), "DocumentsUI Save control clicked for perf export");
            long docsGoneAt = 0, replyAt = 0;
            while (true) {
                long now = android.os.SystemClock.uptimeMillis();
                if (docsGoneAt == 0 && !docsUiVisible()) docsGoneAt = now;
                if ("true".equals(evaluate(chrome, "window.__migAsync!==null"))) { replyAt = now; break; }
                if (now - clickAt > 180000) throw new AssertionError("perf export reply timed out");
                Thread.sleep(20);
            }
            long saveMs = replyAt - clickAt;
            long docsUiMs = docsGoneAt == 0 ? saveMs : docsGoneAt - clickAt;
            long appExportMs = docsGoneAt == 0 ? 0 : replyAt - docsGoneAt;
            Thread.sleep(150L);
            lag = probe.stop();
            JsonObject exportReply = SafeHttp.JSON.fromJson(evaluate(chrome, "window.__migAsync"), JsonObject.class);
            require(exportReply.get("ok").getAsBoolean(), "encrypted perf export resolved: " + exportReply);
            JsonObject exported = exportReply.getAsJsonObject("value");
            int exportBytes = exported.get("bytes").getAsInt();
            String exportName = exported.get("file").getAsString();
            require(exported.get("encrypted").getAsBoolean() && exported.getAsJsonObject("counts").get("bookmarks").getAsInt() == nb
                && exported.getAsJsonObject("counts").get("history").getAsInt() == nh && exported.getAsJsonObject("counts").get("searchQueries").getAsInt() == nq,
                "encrypted export contains the complete fixture: " + exported);
            note(String.format(Locale.ROOT, "PERF_EXPORT_OK saveMs=%d docsUiMs=%d appExportMs=%d mainLagMaxMs=%d samples=%d bytes=%d file=%s", saveMs, docsUiMs, appExportMs, lag[0], lag[1], exportBytes, exportName));

            // 4) 系统选择器选回刚导出的文件：读文件 -> 口令解密预览 -> 合并回执（全部为重复）。
            migStartAsync("pickBackupFile", "{}");
            awaitDocumentsUi(20000);
            probe = new MainLagProbe();
            probe.start();
            long pickAt = android.os.SystemClock.uptimeMillis();
            require(clickDocumentsFile(exportName, 30000), "perf export file found in DocumentsUI: " + exportName);
            awaitFast("perf pick reply", "window.__migAsync!==null", 90000, 20);
            long pickMs = android.os.SystemClock.uptimeMillis() - pickAt;
            Thread.sleep(150L);
            lag = probe.stop();
            JsonObject pickReply = SafeHttp.JSON.fromJson(evaluate(chrome, "window.__migAsync"), JsonObject.class);
            require(pickReply.get("ok").getAsBoolean(), "encrypted perf pick resolved: " + pickReply);
            JsonObject picked = pickReply.getAsJsonObject("value");
            require(picked.get("encrypted").getAsBoolean() && picked.get("needsPassphrase").getAsBoolean(), "picked encrypted file requires passphrase: " + picked);
            String token = picked.get("token").getAsString();
            JsonObject previewPayload = new JsonObject(); previewPayload.addProperty("token", token); previewPayload.addProperty("passphrase", passphrase);
            MainLagProbe previewProbe = new MainLagProbe();
            previewProbe.start();
            JsonObject previewReply = perfInvoke("previewBackup", previewPayload.toString(), 180000);
            Thread.sleep(100L);
            long[] previewLag = previewProbe.stop();
            JsonObject preview = previewReply.getAsJsonObject("value");
            require(preview.get("encrypted").getAsBoolean() && preview.getAsJsonObject("counts").get("bookmarks").getAsInt() == nb
                && preview.getAsJsonObject("counts").get("history").getAsInt() == nh && preview.getAsJsonObject("counts").get("searchQueries").getAsInt() == nq,
                "preview decrypts the exported file with full counts: " + preview);
            JsonObject diff = preview.getAsJsonObject("diff");
            require(diff.getAsJsonObject("added").get("bookmarks").getAsInt() == 0 && diff.getAsJsonObject("added").get("history").getAsInt() == 0
                && diff.getAsJsonObject("duplicates").get("bookmarks").getAsInt() == nb && diff.getAsJsonObject("duplicates").get("history").getAsInt() == nh
                && diff.getAsJsonObject("duplicates").get("searchQueries").getAsInt() == nq, "preview diff reports every fixture row as duplicate: " + diff);
            note(String.format(Locale.ROOT, "PERF_PICK_PREVIEW_OK pickMs=%d pickLagMaxMs=%d previewMs=%.1f previewLagMaxMs=%d samples=%d counts=%d/%d/%d",
                pickMs, lag[0], previewReply.get("ms").getAsDouble(), previewLag[0], previewLag[1], nb, nh, nq));
            JsonObject reapply = new JsonObject(); reapply.addProperty("token", token); reapply.addProperty("passphrase", passphrase);
            reapply.add("categories", SafeHttp.JSON.toJsonTree(List.of("bookmarks", "history", "searchQueries")));
            MainLagProbe reapplyProbe = new MainLagProbe();
            reapplyProbe.start();
            JsonObject reapplyReply = perfInvoke("applyBackup", reapply.toString(), 180000);
            Thread.sleep(200L);
            long[] reapplyLag = reapplyProbe.stop();
            JsonObject merged = reapplyReply.getAsJsonObject("value");
            require(merged.getAsJsonObject("added").get("bookmarks").getAsInt() == 0 && merged.getAsJsonObject("added").get("history").getAsInt() == 0
                && merged.getAsJsonObject("added").get("searchQueries").getAsInt() == 0
                && merged.getAsJsonObject("duplicates").get("bookmarks").getAsInt() == nb && merged.getAsJsonObject("duplicates").get("history").getAsInt() == nh
                && merged.getAsJsonObject("duplicates").get("searchQueries").getAsInt() == nq && merged.getAsJsonObject("errors").size() == 0,
                "re-import of the exported file is all duplicates without writes: " + merged);
            note(String.format(Locale.ROOT, "PERF_REIMPORT_OK ms=%.1f mainLagMaxMs=%d samples=%d added=0 duplicates=%d/%d/%d",
                reapplyReply.get("ms").getAsDouble(), reapplyLag[0], reapplyLag[1], nb, nh, nq));
            note("PERF_MEM_AFTER_BACKUP " + perfMemory());

            // 5) 40 标签上限：新建到上限、第 41 个被拒、满资料库快照耗时与关闭恢复。
            // 同时记录每次推送快照携带哪些大数组：资料修订号未变时只应发增量。
            evaluate(chrome, "(()=>{window.__perfPush=[];window.__perfPushOff=mica.onEvent(e=>{if(e.type==='snapshot'&&e.data){const d=e.data;window.__perfPush.push((Array.isArray(d.bookmarks)?'b':'-')+(Array.isArray(d.history)?'h':'-')+(Array.isArray(d.searchQueries)?'q':'-'));}});return true})()");
            JsonObject beforeTabs = invoke("snapshot", "{}").getAsJsonObject();
            int initialTabs = beforeTabs.getAsJsonArray("tabs").size();
            probe = new MainLagProbe();
            probe.start();
            long openAt = android.os.SystemClock.uptimeMillis();
            for (int i = initialTabs; i < SessionState.TAB_LIMIT; i++) invoke("newTab", "{}");
            long openMs = android.os.SystemClock.uptimeMillis() - openAt;
            Thread.sleep(300L);
            lag = probe.stop();
            JsonArray pushes = SafeHttp.JSON.fromJson(evaluate(chrome, "window.__perfPush"), JsonArray.class);
            int deltaPushes = 0, fullPushes = 0;
            for (JsonElement push : pushes) { if ("---".equals(push.getAsString())) deltaPushes++; else fullPushes++; }
            evaluate(chrome, "(()=>{if(window.__perfPushOff)window.__perfPushOff();return true})()");
            require(fullPushes == 0 && deltaPushes > 0, "tab churn pushes stay incremental (no bookmark/history/query arrays): delta=" + deltaPushes + " full=" + fullPushes);
            JsonObject tabsReply = perfInvoke("snapshot", "{}", 60000);
            int tabsNow = tabsReply.getAsJsonObject("value").getAsJsonArray("tabs").size();
            require(tabsNow == SessionState.TAB_LIMIT, "tab limit reached: " + tabsNow);
            String limitError = null;
            try { invoke("newTab", "{}"); } catch (IllegalStateException expected) { limitError = expected.getMessage(); }
            require(limitError != null && limitError.contains("40"), "41st tab refused at limit: " + limitError);
            note(String.format(Locale.ROOT, "PERF_TABS_OPEN_OK tabs=%d openMs=%d mainLagMaxMs=%d samples=%d snapshotMs=%.1f deltaPushes=%d fullPushes=%d %s",
                tabsNow, openMs, lag[0], lag[1], tabsReply.get("ms").getAsDouble(), deltaPushes, fullPushes, perfMemory()));
            JsonArray currentTabs = invoke("snapshot", "{}").getAsJsonObject().getAsJsonArray("tabs");
            long closeAt = android.os.SystemClock.uptimeMillis();
            for (JsonElement item : currentTabs) {
                String id = item.getAsJsonObject().get("id").getAsString();
                if (!id.equals(originalTab)) { JsonObject close = new JsonObject(); close.addProperty("id", id); invoke("closeTab", close.toString()); }
            }
            long closeMs = android.os.SystemClock.uptimeMillis() - closeAt;
            JsonObject restored = invoke("snapshot", "{}").getAsJsonObject();
            require(restored.getAsJsonArray("tabs").size() == 1 && originalTab.equals(restored.get("activeId").getAsString()), "extra tabs closed and original tab active");
            note("PERF_TABS_CLOSE_OK closeMs=" + closeMs + " tabs=1 active=original " + perfMemory());
            note("PERF_END " + perfMemory());
        } finally {
            try { if (docsUiVisible()) { getUiAutomation().performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK); Thread.sleep(800L); } } catch (Exception ignored) { }
            try {
                JsonObject s = invoke("snapshot", "{}").getAsJsonObject();
                if (s.getAsJsonArray("bookmarks").size() > 0) {
                    JsonArray urls = new JsonArray();
                    for (JsonElement item : s.getAsJsonArray("bookmarks")) urls.add(item.getAsJsonObject().get("url").getAsString());
                    JsonObject rm = new JsonObject(); rm.addProperty("revision", s.get("bookmarkRevision").getAsLong()); rm.add("urls", urls); rm.addProperty("tabId", s.get("activeId").getAsString());
                    invoke("removeBookmarks", rm.toString());
                }
                JsonObject afterMarks = invoke("snapshot", "{}").getAsJsonObject();
                if (afterMarks.getAsJsonArray("history").size() > 0) { JsonObject ch = new JsonObject(); ch.addProperty("revision", afterMarks.get("historyRevision").getAsLong()); invoke("clearHistory", ch.toString()); }
                JsonObject afterHistory = invoke("snapshot", "{}").getAsJsonObject();
                if (afterHistory.getAsJsonArray("searchQueries").size() > 0) { JsonObject cq = new JsonObject(); cq.addProperty("revision", afterHistory.get("searchQueryRevision").getAsLong()); invoke("clearSearchQueries", cq.toString()); }
                JsonObject afterQueries = invoke("snapshot", "{}").getAsJsonObject();
                for (JsonElement item : afterQueries.getAsJsonArray("tabs")) {
                    String id = item.getAsJsonObject().get("id").getAsString();
                    if (originalTab != null && !id.equals(originalTab)) { JsonObject close = new JsonObject(); close.addProperty("id", id); invoke("closeTab", close.toString()); }
                }
                if (originalTab != null) { JsonObject back = new JsonObject(); back.addProperty("id", originalTab); invoke("switchTab", back.toString()); }
                // saveLocal() 使用异步 apply()：进程在测试结束时立刻回收，清理结果必须同步落盘，下一轮才可重复。
                try { activity.getSharedPreferences("mica-local-v1", android.content.Context.MODE_PRIVATE).edit().commit(); } catch (Exception ignored) { }
                Thread.sleep(120L);
                JsonObject end = invoke("snapshot", "{}").getAsJsonObject();
                boolean clean = end.getAsJsonArray("bookmarks").size() == 0 && end.getAsJsonArray("history").size() == 0 && end.getAsJsonArray("searchQueries").size() == 0 && end.getAsJsonArray("tabs").size() == 1;
                // 重新从磁盘读一次，确认清理不只在内存里。
                android.content.SharedPreferences stored = activity.getSharedPreferences("mica-local-v1", android.content.Context.MODE_PRIVATE);
                boolean durable = stored.getString("bookmarks", "").equals("[]") && stored.getString("history", "").equals("[]") && stored.getString("searchQueries", "").equals("[]");
                if (clean && durable) {
                    note("PERF_CLEANUP_OK durable=true " + perfMemory());
                } else {
                    note("PERF_CLEANUP_PARTIAL clean=" + clean + " durable=" + durable + " b=" + end.getAsJsonArray("bookmarks").size() + " h=" + end.getAsJsonArray("history").size() + " q=" + end.getAsJsonArray("searchQueries").size() + " tabs=" + end.getAsJsonArray("tabs").size());
                }
            } catch (Exception cleanupError) { note("PERF_CLEANUP_FAILED " + cleanupError); }
        }
    }

    /** 0.8.0 B3 Android shell: width-driven drawer/rail, 48dp targets, back layering, sticky panel header, rotation retention. */
    private void runShellCheck() throws Exception {
        String originalTab = invoke("snapshot","{}").getAsJsonObject().get("activeId").getAsString();
        String testTab = null, privateTab = null;
        boolean rotated = false;
        int originalOrientation = activity.getRequestedOrientation();
        try {
            testTab = invoke("newTab","{}").getAsString(); require(testId(testTab),"shell test tab id");
            JsonObject nav = new JsonObject(); nav.addProperty("input","https://example.com/");
            invoke("navigate",nav.toString());
            await("shell page loaded","window.__lastNativeSnapshot&&window.__lastNativeSnapshot.tabs.some(t=>t.id===" + SafeHttp.JSON.toJson(testTab) + "&&t.title==='Example Domain')",25000);
            await("shell chrome ready","document.querySelector('.app.platform-android')&&document.querySelector('.address-bar input')?.value.includes('example.com')",8000);

            JsonObject home = shellLayout();
            boolean wide = home.get("wide").getAsBoolean();
            int homeWidth = home.get("vw").getAsInt();
            note("SHELL_MODE width=" + homeWidth + " height=" + home.get("vh").getAsInt() + " mode=" + (wide ? "wide" : "drawer"));
            require(!home.get("overflow").getAsBoolean(),"no horizontal overflow at shell width");
            JsonObject toolbar = home.getAsJsonObject("toolbar");
            require(toolbar.get("h").getAsInt() >= 52 && toolbar.get("h").getAsInt() <= 60,"toolbar height 52-60: " + toolbar);
            if (wide) {
                JsonObject sidebar = home.getAsJsonObject("sidebar");
                require(sidebar != null && sidebar.get("w").getAsInt() >= 220 && sidebar.get("w").getAsInt() <= 260,"tablet sidebar 220-260: " + sidebar);
                require(isNull(home,"dock"),"wide mode hides the five-key dock");
                require(isNull(home,"menu"),"wide toolbar hides the drawer menu button");
                JsonObject toggle = home.getAsJsonObject("toggle");
                require(toggle != null && toggle.get("w").getAsInt() >= 48 && toggle.get("h").getAsInt() >= 48,"sidebar toggle is 48dp: " + toggle);
                require(home.get("nav").getAsBoolean() && home.get("actions").getAsBoolean(),"wide toolbar keeps navigation and more menu");
                require(home.get("sidebarHit").getAsBoolean(),"sidebar rows are >= 48dp");
                screenshot("b3-tablet-wide");
                clickShell("[data-testid=\"sidebar-toggle\"]");
                await("rail collapsed","document.querySelector('.app').classList.contains('sidebar-off')",4000);
                JsonObject rail = shellLayout();
                require(rail.getAsJsonObject("sidebar").get("w").getAsInt() == 64,"rail is 64px: " + rail.getAsJsonObject("sidebar"));
                require(rail.get("railHit").getAsBoolean(),"rail icons are >= 48dp");
                require(rail.get("labelW").getAsInt() <= 1,"rail hides labels visually");
                await("rail preference stored","localStorage.getItem('mica.sidebar.v1')?.includes('\\\"collapsed\\\":true')",3000);
                screenshot("b3-tablet-rail");
                clickShell("[data-testid=\"sidebar-toggle\"]");
                await("rail expanded","!document.querySelector('.app').classList.contains('sidebar-off')&&Math.round(document.querySelector('.sidebar').getBoundingClientRect().width)>=220",4000);
                note("SHELL_TABLET_OK sidebar=" + sidebar.get("w").getAsInt() + " rail=64 toggle=48 hit=48 stored=true");
                clickShellExpr("[...document.querySelectorAll('.sidebar-bottom button')].find(b=>b.title==='设置')");
            } else {
                JsonObject dock = home.getAsJsonObject("dock");
                require(dock != null && dock.get("b").getAsInt() >= home.get("vh").getAsInt() - 1,"dock reaches the bottom and reserves safe area: " + dock);
                JsonArray keys = home.getAsJsonArray("keys");
                require(keys.size() == 5,"five dock keys");
                String[] order = {"mobile-back","mobile-forward","mobile-tabs","mobile-new","mobile-more"};
                String[] labels = {"后退","前进","标签页","新建","更多"};
                for (int i = 0; i < 5; i++) {
                    JsonObject k = keys.get(i).getAsJsonObject();
                    require(order[i].equals(k.get("id").getAsString()),"dock order " + i + ": " + k);
                    require(k.get("label").getAsString().contains(labels[i]),"dock label " + labels[i] + ": " + k);
                    require(k.get("w").getAsInt() >= 48 && k.get("h").getAsInt() >= 48,"dock hit >= 48dp: " + k);
                    require(k.get("l").getAsInt() >= 0 && k.get("r").getAsInt() <= homeWidth,"dock key inside viewport: " + k);
                }
                boolean phone = homeWidth <= 600;
                JsonObject menu = home.getAsJsonObject("menu");
                require(menu != null && menu.get("w").getAsInt() >= 48 && menu.get("h").getAsInt() >= 48,"drawer menu button >= 48dp: " + menu);
                if (phone) {
                    JsonObject reload = home.getAsJsonObject("reload");
                    require(reload != null && reload.get("w").getAsInt() >= 48 && reload.get("h").getAsInt() >= 48,"phone reload/stop >= 48dp: " + reload);
                    require(!home.get("nav").getAsBoolean(),"phone hides back/forward in the top bar");
                    require(!home.get("actions").getAsBoolean(),"phone hides the more menu (entries live in the drawer)");
                    require(!home.get("privacy").getAsBoolean() && !home.get("star").getAsBoolean(),"phone address bar keeps only site mark + address");
                    require(home.getAsJsonObject("address").get("h").getAsInt() >= 44,"address field >= 44dp");
                    require(reload.get("l").getAsInt() > home.getAsJsonObject("address").get("r").getAsInt(),"phone order is menu -> address -> reload");
                    screenshot("b3-phone-home");
                } else {
                    require(home.get("nav").getAsBoolean() && home.get("actions").getAsBoolean(),"tablet drawer mode keeps the full toolbar");
                    screenshot("b3-tablet-drawer");
                }
                note("SHELL_DOCK_OK keys=5 hit=48 order=fixed mode=" + (phone ? "phone" : "tablet-drawer"));

                clickShell("[data-testid=\"mobile-more\"]");
                await("drawer opens","!!document.querySelector('.sidebar.open')&&document.querySelector('.main-shell').inert",4000);
                JsonObject drawer = shellLayout();
                require(drawer.get("drawerRows").getAsInt() >= 13,"drawer rows rendered: " + drawer.get("drawerRows"));
                require(drawer.get("drawerRowMin").getAsInt() >= 48,"drawer rows >= 48dp: " + drawer.get("drawerRowMin"));
                require(drawer.get("labelFont").getAsDouble() == 12.0,"group label 12px: " + drawer.get("labelFont"));
                require(drawer.get("drawerClose").getAsInt() >= 48,"drawer close >= 48dp: " + drawer.get("drawerClose"));
                require(drawer.get("focusClose").getAsBoolean(),"focus enters the drawer close button");
                require("当前页面,导航,设置".equals(drawer.get("groups").getAsString()),"drawer group order: " + drawer.get("groups"));
                require(drawer.get("currentRows").getAsInt() == 3,"current page group has tools/privacy/bookmark: " + drawer.get("currentRows"));
                require(drawer.get("sameNames").getAsBoolean(),"drawer reuses the more-menu names");
                screenshot("b3-" + (homeWidth <= 600 ? "phone" : "tablet") + "-drawer");
                runOnMainSync(() -> activity.onBackPressed());
                await("back closes only the drawer","!document.querySelector('.sidebar.open')&&!!document.querySelector('[data-testid=\"mobile-dock\"]')",4000);
                require(!activity.isFinishing(),"back closes the drawer without leaving Mica");
                await("focus returns to the dock trigger","document.activeElement?.getAttribute('data-testid')==='mobile-more'",4000);
                note("SHELL_DRAWER_OK groups=3 rows=" + drawer.get("drawerRows").getAsInt() + " rowMin=" + drawer.get("drawerRowMin").getAsInt() + " label=12 close=48 focus=restored");
                clickShell("[data-testid=\"mobile-more\"]");
                await("drawer opens for panel","!!document.querySelector('.sidebar.open')",4000);
                clickShell("[data-testid=\"drawer-settings\"]");
            }
            await("settings panel opens","!!document.querySelector('.panel-page')&&document.querySelector('.panel-header-android h1')?.textContent.includes('偏好设置')",4000);
            await("drawer closed for panel","!document.querySelector('.sidebar.open')",4000);
            require(waitPageHidden(4000),"native page hidden while a panel is open");
            JsonObject panel = shellLayout();
            require(panel.get("panelBack").getAsInt() >= 48,"panel back button >= 48dp: " + panel.get("panelBack"));
            require(!panel.get("panelEyebrow").getAsBoolean(),"Android panel header has no decorative eyebrow");
            // 1080×2400 手机设置首屏溢出可能只有 ~86dp（亚像素 scrollTop 也略小于整数 scrollHeight-clientHeight），
            // 原先写死的 >100 在小溢出视口恒假；溢出 ≥104dp 时保持原 >100 阈值不变，小溢出时要求滚到接近底部且吸顶位置不变。
            int panelMaxScroll = panel.get("panelMaxScroll").getAsInt(), panelScrolled = panel.get("panelScrolled").getAsInt();
            require((panelMaxScroll <= 4 || panelScrolled > Math.min(100, panelMaxScroll - 4)) && Math.abs(panel.get("stickyTop").getAsInt() - toolbar.get("h").getAsInt()) <= 2,"panel header stays sticky under the toolbar: " + panel);
            screenshot("b3-" + (wide ? "tablet" : homeWidth <= 600 ? "phone" : "tablet") + "-panel");
            // B5: settings home → migration / about sub-pages; system back walks layers one at a time.
            clickShell("[data-testid=\"settings-group-migration\"]");
            await("migration section opens","!!document.querySelector('[data-testid=\"backup-settings\"]')&&document.querySelector('.panel-header-android h1')?.textContent.includes('数据与迁移')",4000);
            require("true".equals(evaluate(chrome,"document.querySelectorAll('[data-testid=\"backup-export\"] .backup-format button').length===2&&!!document.querySelector('[data-testid=\"backup-export-plain\"]')&&!!document.querySelector('[data-testid=\"restore-step-1\"]')")),"migration first screen has export and three-step restore cards");
            screenshot("b5-" + (wide ? "tablet" : homeWidth <= 600 ? "phone" : "tablet") + "-migration");
            runOnMainSync(() -> activity.onBackPressed());
            await("system back returns to settings home","!!document.querySelector('[data-testid=\"settings-home\"]')&&!!document.querySelector('.panel-page')",4000);
            clickShell("[data-testid=\"settings-group-advanced\"]");
            await("advanced section opens","!!document.querySelector('[data-testid=\"settings-open-about\"]')",4000);
            clickShell("[data-testid=\"settings-open-about\"]");
            await("about page opens","!!document.querySelector('[data-testid=\"settings-about\"]')&&document.querySelector('.panel-header-android h1')?.textContent.includes('关于与版本')",4000);
            require("true".equals(evaluate(chrome,"document.querySelector('[data-testid=\"about-channel\"]')?.textContent==='开发'&&!!document.querySelector('[data-testid=\"about-android-channel\"]')&&!document.querySelector('[data-testid=\"about-unsigned\"]')")),"about page shows dev channel and Android-only note");
            runOnMainSync(() -> activity.onBackPressed());
            await("back returns to advanced","!!document.querySelector('[data-testid=\"settings-open-about\"]')&&!!document.querySelector('.panel-page')",4000);
            runOnMainSync(() -> activity.onBackPressed());
            await("back returns to settings home","!!document.querySelector('[data-testid=\"settings-home\"]')",4000);
            note("SHELL_SETTINGS_B5_OK groups=6 migration=two-cards about=dev-channel back=layered");
            clickShell("[data-testid=\"panel-back\"]");
            await("panel closes","!document.querySelector('.panel-page')",4000);
            require(waitCurrentPage(4000) != null,"native page restored after closing the panel");
            if (wide) await("focus returns to sidebar trigger","document.activeElement?.title==='设置'",4000);
            else await("focus falls back to the menu trigger","document.activeElement?.getAttribute('data-testid')==='mobile-menu'",4000);
            if (!wide) { clickShell("[data-testid=\"mobile-more\"]"); await("drawer opens for back","!!document.querySelector('.sidebar.open')",4000); clickShell("[data-testid=\"drawer-settings\"]"); }
            else clickShellExpr("[...document.querySelectorAll('.sidebar-bottom button')].find(b=>b.title==='设置')");
            await("panel open for system back","!!document.querySelector('.panel-page')",4000);
            runOnMainSync(() -> activity.onBackPressed());
            await("system back closes only the panel","!document.querySelector('.panel-page')&&!document.querySelector('.sidebar.open')",4000);
            require(!activity.isFinishing(),"system back closes the panel without leaving Mica");
            require(waitCurrentPage(4000) != null,"native page visible after system back");
            note("SHELL_PANEL_OK back=48 sticky=under-toolbar scroll=single focus=restored back-key=layer");

            if (!wide) {
                JsonObject priv = new JsonObject(); priv.addProperty("isPrivate",true);
                privateTab = invoke("newTab",priv.toString()).getAsString();
                await("private tab active","!!document.querySelector('[data-testid=\"private-home\"]')",6000);
                clickShell("[data-testid=\"mobile-more\"]");
                await("private drawer open","!!document.querySelector('.sidebar.open')&&!!document.querySelector('[data-testid=\"drawer-safety\"]')",4000);
                JsonObject privateDrawer = shellLayout();
                require(privateDrawer.get("safetyFirst").getAsBoolean(),"private safety entry is the first row");
                require(privateDrawer.get("privateBadge").getAsBoolean(),"drawer shows the 无痕 mode badge");
                require(privateDrawer.get("privateBookmark").getAsInt() == 0,"private pages hide the bookmark row");
                screenshot("b3-" + (homeWidth <= 600 ? "phone" : "tablet") + "-drawer-private");
                runOnMainSync(() -> activity.onBackPressed());
                await("private drawer closes","!document.querySelector('.sidebar.open')",4000);
                JsonObject closePrivate = new JsonObject(); closePrivate.addProperty("id",privateTab);
                invoke("closeTab",closePrivate.toString()); privateTab = null;
                JsonObject backToTest = new JsonObject(); backToTest.addProperty("id",testTab);
                invoke("switchTab",backToTest.toString());
                await("back on normal page","document.querySelector('.address-bar input')?.value.includes('example.com')",6000);
                note("SHELL_PRIVATE_OK safety=pinned mode=badge bookmark=hidden");
            }

            String draft = "mica-shell-draft";
            require("true".equals(evaluate(chrome,"(()=>{const i=document.querySelector('.address-bar input');const set=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set;set.call(i," + SafeHttp.JSON.toJson(draft) + ");i.dispatchEvent(new Event('input',{bubbles:true}));i.focus();return true})()")),"draft input accepted");
            await("draft typed","document.querySelector('.address-bar input').value===" + SafeHttp.JSON.toJson(draft),3000);
            runOnMainSync(() -> activity.setRequestedOrientation(wide ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
            rotated = true;
            await("orientation width changed","innerWidth!==" + homeWidth,8000);
            CountDownLatch settle = new CountDownLatch(1); new Handler(Looper.getMainLooper()).postDelayed(settle::countDown,1800); settle.await(4,TimeUnit.SECONDS);
            JsonObject after = shellLayout();
            boolean afterWide = after.get("wide").getAsBoolean();
            boolean crossed = (homeWidth >= 900) != (after.get("vw").getAsInt() >= 900);
            require(!after.get("overflow").getAsBoolean(),"no horizontal overflow after rotation");
            require(afterWide == (after.get("vw").getAsInt() >= 900),"shell form follows the 900px content width: " + after.get("vw"));
            if (crossed) require(afterWide != wide,"crossing 900px switches drawer <-> persistent sidebar");
            require("true".equals(evaluate(chrome,"document.querySelector('.address-bar input')?.value===" + SafeHttp.JSON.toJson(draft))),"address draft survives rotation");
            require(testTab.equals(invoke("snapshot","{}").getAsJsonObject().get("activeId").getAsString()),"active tab survives rotation");
            require(!after.get("drawerOpen").getAsBoolean() && !after.get("panelOpen").getAsBoolean(),"rotation does not open overlays");
            require(afterWide ? isNull(after,"dock") : !isNull(after,"dock"),"dock visibility matches the rotated shell form");
            screenshot("b3-rotated-" + (afterWide ? "wide" : "drawer"));
            note("SHELL_ROTATE_OK from=" + (wide ? "wide" : "drawer") + " to=" + (afterWide ? "wide" : "drawer") + " crossed=" + crossed + " width=" + homeWidth + "->" + after.get("vw").getAsInt() + " tab=kept draft=kept overflow=none");
        } catch (Throwable error) {
            note("SHELL_FAILED " + error.getClass().getSimpleName() + ": " + String.valueOf(error.getMessage()));
            throw error;
        } finally {
            if (rotated) { try { runOnMainSync(() -> activity.setRequestedOrientation(originalOrientation)); Thread.sleep(800); } catch (Exception ignored) { } }
            try { evaluate(chrome,"(()=>{const i=document.querySelector('.address-bar input');if(i&&i.value==='mica-shell-draft'){const set=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set;set.call(i,'');i.dispatchEvent(new Event('input',{bubbles:true}));i.blur();}return true})()"); } catch (Exception ignored) { }
            for (String id : new String[]{privateTab, testTab}) {
                if (id == null) continue;
                try {
                    boolean exists = false;
                    for (JsonElement item : invoke("snapshot","{}").getAsJsonObject().getAsJsonArray("tabs")) if (id.equals(item.getAsJsonObject().get("id").getAsString())) exists = true;
                    if (exists) { JsonObject close = new JsonObject(); close.addProperty("id",id); invoke("closeTab",close.toString()); }
                } catch (Exception ignored) { }
            }
            try {
                if (!originalTab.equals(invoke("snapshot","{}").getAsJsonObject().get("activeId").getAsString())) { JsonObject select = new JsonObject(); select.addProperty("id",originalTab); invoke("switchTab",select.toString()); }
            } catch (Exception ignored) { }
        }
    }

    private JsonObject shellLayout() throws Exception {
        String js = """
            (() => {
              const R = e => { const b = e.getBoundingClientRect(); return { l: Math.round(b.left), t: Math.round(b.top), w: Math.round(b.width), h: Math.round(b.height), r: Math.round(b.right), b: Math.round(b.bottom) }; };
              const V = e => !!e && getComputedStyle(e).display !== 'none' && getComputedStyle(e).visibility !== 'hidden' && e.getBoundingClientRect().width > 0;
              const app = document.querySelector('.app');
              const dock = document.querySelector('[data-testid="mobile-dock"]');
              const keys = dock && V(dock) ? [...dock.querySelectorAll(':scope > button')].map(b => ({ id: b.dataset.testid, label: b.textContent.trim(), ...R(b) })) : [];
              const sidebar = document.querySelector('.sidebar');
              const sideItems = [...document.querySelectorAll('.sidebar .side-item, .sidebar .new-tab, .sidebar .tw-tool')].filter(V).map(e => Math.round(e.getBoundingClientRect().height));
              const rows = [...document.querySelectorAll('.drawer-row')];
              const labels = [...document.querySelectorAll('.android-drawer-panel .section-label')].map(e => e.textContent.trim());
              const panel = document.querySelector('.panel-page');
              const header = document.querySelector('.panel-header-android');
              if (panel) { panel.scrollTop = 240; panel.getBoundingClientRect(); }
              const panelMaxScroll = panel ? Math.max(0, panel.scrollHeight - panel.clientHeight) : 0;
              return {
                vw: innerWidth, vh: innerHeight,
                wide: app.classList.contains('android-wide'), drawer: app.classList.contains('android-drawer'),
                overflow: document.documentElement.scrollWidth > innerWidth + 1,
                toolbar: R(document.querySelector('.toolbar')),
                menu: V(document.querySelector('.mobile-menu')) ? R(document.querySelector('.mobile-menu')) : null,
                reload: V(document.querySelector('[data-testid="phone-reload"]')) ? R(document.querySelector('[data-testid="phone-reload"]')) : null,
                nav: V(document.querySelector('.nav-buttons')), actions: V(document.querySelector('.toolbar-actions')),
                address: R(document.querySelector('.address-bar')), privacy: V(document.querySelector('.privacy-button')), star: V(document.querySelector('.bookmark-button')),
                sidebar: V(sidebar) ? R(sidebar) : null,
                toggle: V(document.querySelector('.sidebar-toggle')) ? R(document.querySelector('.sidebar-toggle')) : null,
                dock: dock && V(dock) ? R(dock) : null,
                keys,
                sidebarHit: sideItems.length > 0 && sideItems.every(h => h >= 48),
                railHit: (() => { const els = [...document.querySelectorAll('.sidebar .side-item, .sidebar .new-tab, .sidebar .tw-tool, .sidebar .connection-line')].filter(V); return els.length > 0 && els.every(e => { const b = e.getBoundingClientRect(); return b.width >= 47 && b.height >= 47; }); })(),
                labelW: (() => { const l = document.querySelector('.sidebar .nav-label'); return l ? Math.round(l.getBoundingClientRect().width) : 0; })(),
                drawerOpen: !!document.querySelector('.sidebar.open'), panelOpen: !!panel,
                drawerRows: rows.length,
                drawerRowMin: rows.length ? Math.min(...rows.map(r => Math.round(r.getBoundingClientRect().height))) : 0,
                labelFont: labels.length ? parseFloat(getComputedStyle(document.querySelector('.android-drawer-panel .section-label')).fontSize) : 0,
                drawerClose: (() => { const c = document.querySelector('[data-testid="drawer-close"]'); return c && V(c) ? Math.round(c.getBoundingClientRect().width) : 0; })(),
                focusClose: document.activeElement?.getAttribute('data-testid') === 'drawer-close',
                groups: labels.join(','),
                currentRows: rows.filter(r => ['drawer-tools','drawer-privacy','drawer-bookmark'].includes(r.dataset.testid)).length,
                sameNames: rows.some(r => r.dataset.testid === 'drawer-downloads' && r.textContent.includes('下载中心')) && rows.some(r => r.dataset.testid === 'drawer-proxy' && r.textContent.includes('连接与订阅')) && rows.some(r => r.dataset.testid === 'drawer-settings' && r.textContent.includes('偏好设置')),
                safetyFirst: rows.length > 0 && rows[0].dataset.testid === 'drawer-safety',
                privateBadge: (() => { const m = document.querySelector('.android-drawer-panel .brand'); return !!m && m.textContent.includes('无痕'); })(),
                privateBookmark: document.querySelectorAll('[data-testid="drawer-bookmark"]').length,
                panelBack: (() => { const b = document.querySelector('[data-testid="panel-back"]'); return b && V(b) ? Math.round(b.getBoundingClientRect().width) : 0; })(),
                panelEyebrow: !!document.querySelector('.panel-header .eyebrow'),
                panelScrolled: panel ? Math.round(panel.scrollTop) : 0,
                panelMaxScroll,
                stickyTop: header ? Math.round(header.getBoundingClientRect().top) : -1
              };
            })()
            """;
        return SafeHttp.JSON.fromJson(evaluate(chrome,js),JsonObject.class);
    }
    private static boolean isNull(JsonObject object,String key) { JsonElement value = object.get(key); return value == null || value.isJsonNull(); }
    private void clickShell(String selector) throws Exception { clickShellExpr("document.querySelector(" + SafeHttp.JSON.toJson(selector) + ")"); }
    private void clickShellExpr(String expression) throws Exception {
        if (!"true".equals(evaluate(chrome,"(()=>{const e=" + expression + ";if(!e)return false;e.focus?.();e.click();return true})()"))) throw new AssertionError("shell control missing: " + expression);
    }
    private boolean waitPageHidden(long timeoutMs) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < deadline) { if (currentPage() == null) return true; CountDownLatch tick = new CountDownLatch(1); new Handler(Looper.getMainLooper()).postDelayed(tick::countDown,100); tick.await(1,TimeUnit.SECONDS); }
        return currentPage() == null;
    }
    private WebView waitCurrentPage(long timeoutMs) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < deadline) { WebView page = currentPage(); if (page != null) return page; CountDownLatch tick = new CountDownLatch(1); new Handler(Looper.getMainLooper()).postDelayed(tick::countDown,100); tick.await(1,TimeUnit.SECONDS); }
        return currentPage();
    }
    private void note(String value) { log.append(value).append('\n'); Bundle progress = new Bundle(); progress.putString("stream",value+"\n"); sendStatus(0,progress); }
    private static void require(boolean value,String label) { if (!value) throw new AssertionError(label); }
    private JsonElement invoke(String action,String payload) throws Exception {
        evaluate(chrome,"(()=>{window.__nativeTest=null;if(!window.__nativeListener){window.__nativeListener=true;mica.onEvent(e=>{if(e.type==='snapshot')window.__lastNativeSnapshot=e.data;else if(e.type==='downloads'&&window.__lastNativeSnapshot)window.__lastNativeSnapshot={...window.__lastNativeSnapshot,downloads:e.data}})}mica.invoke("+SafeHttp.JSON.toJson(action)+","+payload+").then(value=>window.__nativeTest={ok:true,value},error=>window.__nativeTest={ok:false,error:error.message});return true})()");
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
