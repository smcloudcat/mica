package cn.czzu.mica;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Self-contained on-device smoke checks; does not grant web permissions or expose a production test endpoint. */
public final class MicaInstrumentation extends Instrumentation {
    private MainActivity activity;
    private WebView chrome;
    private final StringBuilder log = new StringBuilder();
    @Override public void onCreate(Bundle arguments) { super.onCreate(arguments); start(); }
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
            if(page==null) { note("PAGE_STATE "+invoke("snapshot","{}")); runOnMainSync(() -> { ViewGroup content=activity.findViewById(android.R.id.content);ViewGroup root=(ViewGroup)content.getChildAt(0);for(int i=0;i<root.getChildCount();i++){View child=root.getChildAt(i);note("VIEW "+i+" visibility="+child.getVisibility()+" size="+child.getWidth()+"x"+child.getHeight()+" position="+child.getX()+","+child.getY());} }); }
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
        } catch (Throwable error) { note("MICA_DEVICE_SMOKE_FAILED " + error); result.putString("stream",log.toString()); finish(Activity.RESULT_CANCELED,result); }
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
