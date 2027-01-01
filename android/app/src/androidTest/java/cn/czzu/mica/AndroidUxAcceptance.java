package cn.czzu.mica;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Opt-in .dev fixtures only. Never reads or installs the daily-use package. */
final class AndroidUxAcceptance {
    private final Instrumentation test;
    private MainActivity activity;
    private WebView chrome;
    private static final String PROFILE = "4deec3f8-5728-4167-81b9-1448467ff004";
    private static final String HOST = "uploads.mica.example";
    AndroidUxAcceptance(Instrumentation test, MainActivity activity, WebView chrome) { this.test=test; this.activity=activity; this.chrome=chrome; }
    void run(String stage, CountDownLatch startupGate) throws Exception {
        require(BuildConfig.DEBUG && BuildConfig.APPLICATION_ID.endsWith(".dev"),"isolated debug package");
        JsonObject identity=snapshot().getAsJsonObject("build");
        require(identity!=null && BuildConfig.VERSION_NAME.equals(identity.get("version").getAsString()+"-dev")
            && identity.get("channel").getAsString().equals("dev") && identity.get("id").getAsString().matches("[0-9]{8}T[0-9]{6}Z-[a-f0-9]{12}-[a-f0-9]{12}"),"runtime build identity and debug channel");
        android.os.Bundle runtime=new android.os.Bundle();
        runtime.putString("stream","MICA_UX_RUNTIME id="+identity.get("id").getAsString()+" pid="+android.os.Process.myPid()+"\n");
        test.sendStatus(0,runtime);
        if (stage.startsWith("performance-")) { report("system"); new AndroidPerformanceAcceptance(test,activity,chrome).run(stage); return; }
        if (stage.startsWith("vault-")) { report("system"); new AndroidPerformanceAcceptance(test,activity,chrome).vault(stage); return; }
        if (stage.startsWith("launch-")) { report("system"); new AndroidPerformanceAcceptance(test,activity,chrome).launch(stage); return; }
        if (stage.startsWith("startup-")) { startupVisit(stage,startupGate); return; }
        if (stage.startsWith("readiness-")) { readiness(stage,startupGate); return; }
        // Queue after startup profile loading and the one-shot restore.
        if (stage.startsWith("resume-")) { proxy(stage); return; }
        if (stage.startsWith("proxy-")) { proxyActions(stage); return; }
        if (stage.startsWith("errors-")) { actionErrors(stage); return; }
        if (stage.startsWith("library-")) { libraryActions(stage); return; }
        if (stage.equals("download-batches")) { downloadBatches(); return; }
        if (stage.equals("upload")) {
            android.accessibilityservice.AccessibilityServiceInfo info=test.getUiAutomation().getServiceInfo();
            int flags=info.flags;
            try {
                info.flags|=android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    |android.accessibilityservice.AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                    |android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
                test.getUiAutomation().setServiceInfo(info);
                upload();
            } finally { info.flags=flags;test.getUiAutomation().setServiceInfo(info); }
        }
        else if (stage.equals("upload-ownership")) uploadOwnership();
        else throw new AssertionError("known UX stage");
    }
    private static void require(boolean ok, String label) { if (!ok) throw new AssertionError(label); }
    private void main(Runnable action) { test.runOnMainSync(action); }
    private static Object field(Object instance, String name) throws Exception { Field f=instance.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(instance); }
    private String evaluate(WebView view,String js) throws Exception {
        CountDownLatch done=new CountDownLatch(1); AtomicReference<String> out=new AtomicReference<>();
        main(()->view.evaluateJavascript(js,result->{out.set(result);done.countDown();}));
        require(done.await(8,TimeUnit.SECONDS),"JavaScript callback"); return out.get();
    }
    private void await(WebView view,String js) throws Exception {
        long end=SystemClock.elapsedRealtime()+18000;
        while(SystemClock.elapsedRealtime()<end){if("true".equals(evaluate(view,js)))return;SystemClock.sleep(100);}
        if(js.startsWith("results.")) {
            String counts=evaluate(view,"JSON.stringify(Object.fromEntries(Object.entries(results).map(([k,v])=>[k,{count:v.count,types:v.types,sizes:v.sizes}])))");
            Object pending=field(chooser(),"pending");
            AccessibilityNodeInfo root=test.getUiAutomation().getRootInActiveWindow();
            throw new AssertionError("upload result timed out; pickerVisible="+(pickerRoot()!=null)+" pending="+(pending!=null)
                +" received="+(pending!=null && (Boolean)field(pending,"received"))+" windowPackage="+(root==null?"none":root.getPackageName())+" counts="+counts);
        }
        throw new AssertionError("UX condition timed out: "+js);
    }
    private JsonElement invoke(String action,String payload) throws Exception {
        evaluate(chrome,"(()=>{window.__uxReply=null;if(!window.__uxListener){window.__uxListener=true;mica.onEvent(e=>{if(e.type==='snapshot')window.__lastNativeSnapshot=e.data})}mica.invoke("+SafeHttp.JSON.toJson(action)+","+payload+").then(value=>window.__uxReply={ok:true,value},()=>window.__uxReply={ok:false});return true})()");
        await(chrome,"window.__uxReply!==null");
        JsonObject reply=SafeHttp.JSON.fromJson(evaluate(chrome,"window.__uxReply"),JsonObject.class);
        require(reply.get("ok").getAsBoolean(),"native action "+action); return reply.has("value")?reply.get("value"):com.google.gson.JsonNull.INSTANCE;
    }
    private void reject(String action,String payload) throws Exception {
        evaluate(chrome,"(()=>{window.__uxReply=null;mica.invoke("+SafeHttp.JSON.toJson(action)+","+payload+").then(()=>window.__uxReply={ok:true},()=>window.__uxReply={ok:false});return true})()");
        await(chrome,"window.__uxReply!==null");
        require(!SafeHttp.JSON.fromJson(evaluate(chrome,"window.__uxReply"),JsonObject.class).get("ok").getAsBoolean(),"rejected "+action);
    }
    private JsonObject snapshot() throws Exception { return invoke("snapshot","{}").getAsJsonObject(); }
    private void libraryActions(String stage) throws Exception {
        report("system");
        if (stage.equals("library-cold")) {
            JsonObject state=snapshot();
            require(state.getAsJsonArray("bookmarks").size()==2,"two bookmarks retained on cold start");
            for (JsonElement value:state.getAsJsonArray("bookmarks")) require("Work".equals(value.getAsJsonObject().get("folder").getAsString()),"moved folder retained");
            require(state.getAsJsonArray("credentials").size()==1,"credential summary restored at revision zero");
            openPanel("bookmarks");await(chrome,"document.querySelectorAll('.collection-item').length===2"); return;
        }
        JsonObject initial=snapshot();require(initial.getAsJsonArray("bookmarks").isEmpty(),"fresh library fixture");
        String records="[{\"title\":\"Original A\",\"url\":\"https://a.example/\",\"time\":1},{\"title\":\"Original B\",\"url\":\"https://b.example/\",\"time\":2}]";
        invoke("importBookmarks","{\"revision\":"+initial.get("bookmarkRevision")+",\"records\":"+records+"}");
        android.content.SharedPreferences prefs=(android.content.SharedPreferences)field(activity,"preferences");
        AtomicInteger failures=new AtomicInteger(0);
        android.content.SharedPreferences proxy=(android.content.SharedPreferences)java.lang.reflect.Proxy.newProxyInstance(
            android.content.SharedPreferences.class.getClassLoader(),new Class<?>[]{android.content.SharedPreferences.class},(owner,called,args)->{
                if(!called.getName().equals("edit"))return called.invoke(prefs,args);
                android.content.SharedPreferences.Editor editor=prefs.edit();boolean[] bookmarks={false};
                return java.lang.reflect.Proxy.newProxyInstance(android.content.SharedPreferences.Editor.class.getClassLoader(),new Class<?>[]{android.content.SharedPreferences.Editor.class},(receiver,operation,arguments)->{
                    if(operation.getName().equals("putString") && "bookmarks".equals(arguments[0]))bookmarks[0]=true;
                    if(operation.getName().equals("commit") && bookmarks[0] && failures.getAndUpdate(n->Math.max(0,n-1))>0)return false;
                    Object result=operation.invoke(editor,arguments);return result==editor?receiver:result;
                });
            });
        List<Uri> files=new ArrayList<>();
        try {
            main(()->{try{setField(activity,"preferences",proxy);}catch(Exception e){throw new RuntimeException(e);}});
            Uri invalid=file("MicaLibrary-invalid.json","application/json","invalid".getBytes(StandardCharsets.UTF_8));files.add(invalid);
            Uri valid=file("MicaLibrary-valid.json","application/json",("{\"format\":\"mica-bookmarks-v1\",\"bookmarks\":[{\"title\":\"Imported\",\"url\":\"https://new.example/\",\"time\":3}]}").getBytes(StandardCharsets.UTF_8));files.add(valid);
            openPanel("bookmarks");pickLibrary(invalid);await(chrome,"document.querySelector('[data-testid=library-import-error-code]')?.textContent.includes('INVALID_INPUT')");
            evaluate(chrome,"document.querySelector('[data-testid=library-import-error]').scrollIntoView({block:'center'})");screenshot("bookmark-import-invalid");
            pickLibrary(valid);await(chrome,"!!document.querySelector('.library-prompt')");require(snapshot().getAsJsonArray("bookmarks").size()==2,"preview does not write");
            failures.set(1);String before=prefs.getString("bookmarks","");click("[data-testid=library-confirm]");
            await(chrome,"document.querySelector('[data-testid=library-import-error-code]')?.textContent.includes('SAVE_FAILED')");
            require(before.equals(prefs.getString("bookmarks","")) && snapshot().getAsJsonArray("bookmarks").size()==2,"failed import preserves disk and memory");
            pickLibrary(valid);click("[data-testid=library-confirm]");await(chrome,"document.querySelector('[data-testid=library-message]')?.textContent.includes('已新增 1 条')");
            click("[data-testid=bookmark-select]");input("[aria-label=移动到文件夹]","Work");failures.set(1);before=prefs.getString("bookmarks","");
            click(".library-move button");await(chrome,"document.querySelector('[data-testid=library-move-error-code]')?.textContent.includes('SAVE_FAILED')");
            require(before.equals(prefs.getString("bookmarks","")),"failed move preserves disk");
            await(chrome,"document.querySelectorAll('.library-check input:checked').length===3 && document.querySelector('[aria-label=移动到文件夹]').value==='Work'");
            evaluate(chrome,"document.querySelector('[data-testid=library-move-error]').scrollIntoView({block:'center'})");screenshot("bookmark-move-failed");
            click(".library-move button");await(chrome,"document.querySelector('[data-testid=library-message]')?.textContent.includes('已将 3 条')");
            click("[data-testid=bookmark-select]");click("[data-testid=bookmark-remove]");failures.set(1);before=prefs.getString("bookmarks","");
            click("[data-testid=library-confirm]");await(chrome,"document.querySelector('[data-testid=library-remove-error-code]')?.textContent.includes('SAVE_FAILED')");
            require(before.equals(prefs.getString("bookmarks","")),"failed delete preserves disk");
            evaluate(chrome,"document.querySelector('[data-testid=library-remove-error]').scrollIntoView({block:'center'})");screenshot("bookmark-delete-failed");
            JsonObject state=snapshot();invoke("editBookmark","{\"revision\":"+state.get("bookmarkRevision")+",\"url\":\"https://a.example/\",\"title\":\"Changed elsewhere\",\"folder\":\"Work\"}");
            await(chrome,"document.querySelector('.library-prompt')?.textContent.includes('列表已变化') && !document.querySelector('[data-testid=library-confirm]')");
            click(".library-prompt button");click(".library-check input");click("[data-testid=bookmark-remove]");
            require(snapshot().getAsJsonArray("bookmarks").size()==3,"delete retry must be confirmed again");click("[data-testid=library-confirm]");
            await(chrome,"document.querySelector('[data-testid=library-message]')?.textContent.includes('已移除 1 条')");screenshot("bookmark-final");
            invoke("saveCredential",credentialPayload(snapshot().get("credentialRevision").getAsLong()));
            evaluate(chrome,"window.__libraryDeltas=[];mica.onEvent(e=>{if(e.type==='snapshot')window.__libraryDeltas.push(e.data)})");
            invoke("settings","{\"theme\":\"light\"}");await(chrome,"window.__libraryDeltas.length>0");
            await(chrome,"window.__libraryDeltas.every(row=>!Object.hasOwn(row,'credentials'))");
            require(snapshot().getAsJsonArray("credentials").size()==1,"explicit snapshot always full");
        } finally {
            main(()->{try{setField(activity,"preferences",prefs);}catch(Exception e){throw new RuntimeException(e);}});
            for(Uri uri:files)test.getTargetContext().getContentResolver().delete(uri,null,null);
        }
    }
    private void pickLibrary(Uri uri) throws Exception {
        Instrumentation.ActivityMonitor monitor=picker(Intent.ACTION_OPEN_DOCUMENT,uri==null?Activity.RESULT_CANCELED:Activity.RESULT_OK,uri);
        try {
            boolean retry="true".equals(evaluate(chrome,"!!document.querySelector('[data-testid=library-import-retry]')"));
            click(retry?"[data-testid=library-import-retry]":"[data-testid=library-pick]");pickerStarted(monitor);
            await(chrome,"!document.querySelector('[data-testid=library-pending]')");
        }
        finally {test.removeMonitor(monitor);}
    }
    private void setField(Object owner,String name,Object value) throws Exception {
        Field target=owner.getClass().getDeclaredField(name);target.setAccessible(true);target.set(owner,value);
    }
    private void input(String selector,String value) throws Exception {
        evaluate(chrome,"(()=>{const e=document.querySelector("+SafeHttp.JSON.toJson(selector)+");Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(e,"
            +SafeHttp.JSON.toJson(value)+");e.dispatchEvent(new Event('input',{bubbles:true}));return true})()");
        await(chrome,"document.querySelector("+SafeHttp.JSON.toJson(selector)+").value==="+SafeHttp.JSON.toJson(value));
    }
    private void captureErrors() throws Exception {
        evaluate(chrome,"(()=>{if(window.__uxWire)return;window.__uxWire=[];const receive=window.micaReceive;window.micaReceive=raw=>{const m=typeof raw==='string'?JSON.parse(raw):raw;if(m.error)window.__uxWire.push(m);return receive(raw)}})()");
    }
    private void failNative(String request,ActionErrors.Code code) {
        main(()->method(activity,"replyFailure",new Class<?>[]{String.class,Throwable.class},request,
            new ActionErrors.Failure(code,"UX_PRIVATE https://private.invalid/token /private/path",new java.io.IOException("UX_PRIVATE"))));
    }
    private void expectFailure(String action,String payload,String code) throws Exception {
        evaluate(chrome,"(()=>{window.__uxFailure=null;mica.invoke("+SafeHttp.JSON.toJson(action)+","+payload+").then(()=>window.__uxFailure={ok:true},e=>window.__uxFailure={ok:false,code:e.code,action:e.action,safe:!String(e.message).includes('UX_PRIVATE')});return true})()");
        await(chrome,"window.__uxFailure!==null");
        JsonObject result=SafeHttp.JSON.fromJson(evaluate(chrome,"window.__uxFailure"),JsonObject.class);
        require(!result.get("ok").getAsBoolean() && code.equals(result.get("code").getAsString())
            && action.equals(result.get("action").getAsString()) && result.get("safe").getAsBoolean(),"typed native failure "+action+" "+code);
    }
    private void actionErrors(String stage) throws Exception {
        report("system");captureErrors();
        if(stage.equals("errors-protocol")) {
            JsonObject before=snapshot();
            require(before.getAsJsonArray("credentials").isEmpty() && before.getAsJsonArray("bookmarks").isEmpty(),"fresh error fixture");
            invoke("settings","{\"restoreSession\":false}");
            for(ActionErrors.Code code:ActionErrors.Code.values())failNative("ux-code-"+code.name(),code);
            await(chrome,"window.__uxWire.filter(e=>e.requestId.startsWith('ux-code-')).length===14");
            require("true".equals(evaluate(chrome,"window.__uxWire.every(m=>Object.keys(m.error).sort().join(',')==='code,version' && m.error.version===1 && !JSON.stringify(m).includes('UX_PRIVATE'))")),"native wire contains codes only");
            expectFailure("exportBackup","{\"encrypted\":true,\"passphrase\":\"short\"}","INVALID_INPUT");
            expectFailure("previewBackup","{\"token\":\"expired-fixture\"}","STALE_DOCUMENT");
            Object locked=field(activity,"credentialsLocked");
            try {
                setField(activity,"credentialsLocked",true);
                expectFailure("saveCredential",credentialPayload(snapshot().get("credentialRevision").getAsLong()),"VAULT_LOCKED");
            } finally { setField(activity,"credentialsLocked",locked); }
            require(snapshot().getAsJsonArray("credentials").isEmpty(),"rejected writes leave vault empty");
        } else if(stage.equals("errors-backup")) backupErrors();
        else if(stage.equals("errors-credentials")) credentialErrors();
        else if(stage.equals("errors-translation")) translationErrors();
        else if(stage.equals("errors-cold")) {
            JsonObject state=snapshot();
            require(state.getAsJsonArray("bookmarks").size()==1 && state.getAsJsonArray("credentials").size()==1
                && state.getAsJsonArray("scripts").size()==2 && !state.get("credentialsLocked").getAsBoolean()
                && state.getAsJsonArray("profiles").isEmpty(),"cold restart retains only accepted synthetic records");
            require("https://errors.mica.example/bookmark".equals(state.getAsJsonArray("bookmarks").get(0).getAsJsonObject().get("url").getAsString()),"cold bookmark identity");
            @SuppressWarnings("unchecked") List<Map<String,Object>> stored=(List<Map<String,Object>>)field(activity,"credentials");
            require("ux-error-password".equals(stored.get(0).get("password")),"Keystore decrypts accepted credential after cold start");
            openPanel("credentials");await(chrome,"document.querySelector('.credentials-panel .collection-list')?.textContent.includes('UX error account')");
        } else throw new AssertionError("known native error stage");
        require("true".equals(evaluate(chrome,"window.__uxWire.every(m=>Object.keys(m.error).sort().join(',')==='code,version' && m.error.version===1)")),"every observed native failure has the code-only schema");
    }
    private android.content.IntentFilter backupPickerFilter(String action) throws Exception {
        android.content.IntentFilter filter=new android.content.IntentFilter(action);
        filter.addCategory(Intent.CATEGORY_OPENABLE);filter.addDataType("application/json");return filter;
    }
    private Instrumentation.ActivityMonitor picker(String action,int result,Uri uri) throws Exception {
        return test.addMonitor(backupPickerFilter(action),
            new Instrumentation.ActivityResult(result,uri==null?null:new Intent().setData(uri)),true);
    }
    private void pickerStarted(Instrumentation.ActivityMonitor monitor) {
        long end=SystemClock.elapsedRealtime()+5000;while(monitor.getHits()==0 && SystemClock.elapsedRealtime()<end)SystemClock.sleep(50);
        require(monitor.getHits()==1,"one intercepted native picker");
    }
    private void pickBackup(Uri uri) throws Exception {
        Instrumentation.ActivityMonitor monitor=picker(Intent.ACTION_OPEN_DOCUMENT,uri==null?Activity.RESULT_CANCELED:Activity.RESULT_OK,uri);
        try {
            click("[data-testid=backup-import-pick]");
            pickerStarted(monitor);
            await(chrome,"!document.querySelector('[data-testid=backup-import-pick]')?.disabled");
            require(monitor.getHits()==1,"one intercepted native backup picker");
        } finally { test.removeMonitor(monitor); }
    }
    private void exportBackup(Uri uri) throws Exception {
        Instrumentation.ActivityMonitor monitor=picker(Intent.ACTION_CREATE_DOCUMENT,uri==null?Activity.RESULT_CANCELED:Activity.RESULT_OK,uri);
        try {
            click("[data-testid=backup-export-plain]");
            pickerStarted(monitor);
            await(chrome,"!document.querySelector('[data-testid=backup-export-plain]').disabled");
            require(monitor.getHits()==1,"one intercepted native export picker");
        } finally { test.removeMonitor(monitor); }
    }
    private void backupErrors() throws Exception {
        JsonObject initial=snapshot();require(initial.getAsJsonArray("bookmarks").isEmpty(),"empty backup fixture");
        String pass="ux-device-backup-passphrase", stem="MicaError-"+java.util.UUID.randomUUID().toString().substring(0,8);
        String plain="{\"format\":\"mica-backup-v2\",\"version\":\"0.8.4\",\"exported\":1798704000000,\"bookmarks\":[{\"title\":\"UX error bookmark\",\"url\":\"https://errors.mica.example/bookmark\",\"time\":1798704000000}]}";
        List<Uri> created=new ArrayList<>();
        try {
            Uri encrypted=file(stem+"-encrypted.json","application/json",BackupCrypto.encrypt(plain,pass).getBytes(StandardCharsets.UTF_8));created.add(encrypted);
            Uri oversized=file(stem+"-large.json","application/json",new byte[BackupStore.MAX_BACKUP_BYTES+1]);created.add(oversized);
            Uri exported=file(stem+"-export.json","application/json","{}".getBytes(StandardCharsets.UTF_8));created.add(exported);
            openPanel("settings");click("[data-testid=settings-group-migration]");
            pickBackup(null);require("true".equals(evaluate(chrome,"!document.querySelector('[data-testid=backup-error]')")),"cancel is not an error");
            pickBackup(oversized);await(chrome,"document.querySelector('.backup-restore [data-testid=backup-error-code]')?.textContent==='CAPACITY_EXCEEDED'");
            require(snapshot().getAsJsonArray("bookmarks").isEmpty(),"oversized input writes nothing");
            pickBackup(encrypted);await(chrome,"!!document.querySelector('[data-testid=restore-passphrase]')");
            input("[data-testid=restore-passphrase]","ux-wrong-passphrase");click("[data-testid=backup-preview]");
            await(chrome,"document.querySelector('.backup-restore [data-testid=backup-error-code]')?.textContent==='DECRYPT_FAILED'");
            require("true".equals(evaluate(chrome,"document.querySelector('[data-testid=restore-passphrase]').value==='ux-wrong-passphrase'"))
                && snapshot().getAsJsonArray("bookmarks").isEmpty(),"wrong password keeps input and writes nothing");
            evaluate(chrome,"document.querySelector('.backup-restore [data-testid=backup-error]').scrollIntoView({block:'center'})");screenshot("errors-backup-password");
            exportBackup(null);
            require("true".equals(evaluate(chrome,"document.querySelector('.backup-restore [data-testid=backup-error-code]')?.textContent==='DECRYPT_FAILED' && !document.querySelector('.backup-export [data-testid=backup-error]')")),"unrelated export cancel preserves restore error");
            Instrumentation.ActivityMonitor held=test.addMonitor(backupPickerFilter(Intent.ACTION_CREATE_DOCUMENT),null,true);
            try {
                click("[data-testid=backup-export-plain]");
                long end=SystemClock.elapsedRealtime()+5000;while(field(activity,"pickerRequest")==null && SystemClock.elapsedRealtime()<end)SystemClock.sleep(50);
                require(held.getHits()==1 && field(activity,"pickerRequest")!=null,"hold only the fixture export request");
                String request=(String)field(activity,"pickerRequest");setField(activity,"pickerRequest",null);
                failNative(request,ActionErrors.Code.DISK_FULL);
                await(chrome,"document.querySelector('.backup-export [data-testid=backup-error-code]')?.textContent==='DISK_FULL'");
            } finally { test.removeMonitor(held); }
            exportBackup(exported);await(chrome,"!!document.querySelector('.backup-export [data-testid=backup-message]') && !document.querySelector('.backup-export [data-testid=backup-error]')");
            require("true".equals(evaluate(chrome,"document.querySelector('.backup-restore [data-testid=backup-error-code]')?.textContent==='DECRYPT_FAILED'")),"successful export does not dismiss pending restore error");
            input("[data-testid=restore-passphrase]",pass);click("[data-testid=backup-preview]");
            await(chrome,"!!document.querySelector('[data-testid=backup-preview-result]')");click("[data-testid=backup-apply]");
            await(chrome,"!!document.querySelector('[data-testid=backup-receipt]')");require(snapshot().getAsJsonArray("bookmarks").size()==1,"correct retry imports once");
            screenshot("errors-backup-receipt");click("[data-testid=backup-done]");
            pickBackup(encrypted);input("[data-testid=restore-passphrase]",pass);click("[data-testid=backup-preview]");
            await(chrome,"!!document.querySelector('[data-testid=backup-preview-result]')");click("[data-testid=backup-apply]");await(chrome,"!!document.querySelector('[data-testid=backup-receipt]')");
            require(snapshot().getAsJsonArray("bookmarks").size()==1,"reimport does not duplicate");
            click("[data-testid=backup-done]");
            String source="// ==UserScript==\n// @name Receipt fixture\n// @match https://errors.mica.example/*\n// @grant none\n// ==/UserScript==\n";
            JsonObject mixed=SafeHttp.JSON.fromJson(plain,JsonObject.class);JsonArray scripts=new JsonArray();
            scripts.add(SafeHttp.JSON.toJsonTree(Map.of("id","11111111-1111-4111-8111-111111111111","source",source,"enabled",false)));
            scripts.add(SafeHttp.JSON.toJsonTree(Map.of("id","22222222-2222-4222-8222-222222222222","source","not a user script","enabled",false)));
            mixed.add("scripts",scripts);
            Uri partial=file(stem+"-partial.json","application/json",BackupCrypto.encrypt(mixed.toString(),pass).getBytes(StandardCharsets.UTF_8));created.add(partial);
            scripts.get(1).getAsJsonObject().addProperty("source",source);
            Uri corrected=file(stem+"-corrected.json","application/json",BackupCrypto.encrypt(mixed.toString(),pass).getBytes(StandardCharsets.UTF_8));created.add(corrected);
            pickBackup(partial);input("[data-testid=restore-passphrase]",pass);click("[data-testid=backup-preview]");
            await(chrome,"!!document.querySelector('[data-testid=backup-preview-result]')");click("[data-testid=backup-apply]");
            await(chrome,"document.querySelector('[data-testid=backup-receipt-title]')?.textContent==='导入部分完成'");
            require("true".equals(evaluate(chrome,"(()=>{const row=document.querySelector('[data-testid=backup-receipt-scripts]');return row.textContent.includes('新增 1') && row.textContent.includes('未写入 1') && row.querySelector('[data-testid=backup-receipt-code]').textContent==='INVALID_INPUT'})()")),"device partial receipt has actual counts and safe code");
            require(snapshot().getAsJsonArray("scripts").size()==1 && snapshot().getAsJsonArray("bookmarks").size()==1,"only valid script committed without duplicate bookmark");
            evaluate(chrome,"document.querySelector('[data-testid=backup-receipt]').scrollIntoView({block:'center'})");screenshot("errors-backup-partial");
            click("[data-testid=backup-done]");pickBackup(corrected);input("[data-testid=restore-passphrase]",pass);click("[data-testid=backup-preview]");
            await(chrome,"!!document.querySelector('[data-testid=backup-preview-result]')");require(snapshot().getAsJsonArray("scripts").size()==1,"reselection and preview do not automatically apply");
            click("[data-testid=backup-apply]");await(chrome,"document.querySelector('[data-testid=backup-receipt-title]')?.textContent==='导入完成'");
            require(snapshot().getAsJsonArray("scripts").size()==2 && snapshot().getAsJsonArray("bookmarks").size()==1,"explicit retry adds only missing script");
            evaluate(chrome,"document.querySelector('[data-testid=backup-receipt]').scrollIntoView({block:'center'})");screenshot("errors-backup-retried");
        } finally { for(Uri uri:created)require(activity.getContentResolver().delete(uri,null,null)==1,"remove only own synthetic document"); }
    }
    private String credentialPayload(long revision) {
        return SafeHttp.JSON.toJson(Map.of("revision",revision,"credential",Map.of("label","UX error account","url","https://errors.mica.example/login",
            "username","ux-error-user","password","ux-error-password","note","synthetic device acceptance")));
    }
    private void credentialErrors() throws Exception {
        JsonObject initial=snapshot();require(initial.getAsJsonArray("credentials").isEmpty(),"fresh credential fixture");
        android.content.SharedPreferences prefs=(android.content.SharedPreferences)field(activity,"preferences");
        String before=prefs.getString("credentialVault","");Object key=field(activity,"vaultKey");require(key!=null,"real Keystore key available");
        openPanel("credentials");click("[data-testid=credential-new]");
        input("[data-testid=credential-label]","UX error account");input("[data-testid=credential-url]","https://errors.mica.example/login");
        input("[data-testid=credential-username]","ux-error-user");input("[data-testid=credential-password]","ux-error-password");
        try {
            setField(activity,"vaultKey",new javax.crypto.spec.SecretKeySpec(new byte[5],"AES"));
            click("[data-testid=credential-save]");await(chrome,"document.querySelector('[data-testid=action-error-code]')?.textContent==='SAVE_FAILED'");
            require(snapshot().getAsJsonArray("credentials").isEmpty() && before.equals(prefs.getString("credentialVault","")),"encryption failure leaves memory and persistent vault untouched");
            require("true".equals(evaluate(chrome,"document.querySelector('[data-testid=credential-password]').value==='ux-error-password'")),"failed save keeps draft");
            screenshot("errors-credential-save");
        } finally { setField(activity,"vaultKey",key); }
        click("[data-testid=credential-save]");await(chrome,"!document.querySelector('[data-testid=credential-editor]') && !document.querySelector('[data-testid=action-error-code]')");
        require(snapshot().getAsJsonArray("credentials").size()==1 && !prefs.getString("credentialVault","").contains("ux-error-password"),"explicit retry uses real Keystore encryption");
        expectFailure("saveCredential",credentialPayload(initial.get("credentialRevision").getAsLong()),"STALE_DOCUMENT");
        require(snapshot().getAsJsonArray("credentials").size()==1,"stale revision never overwrites accepted record");
        credentialImportAndDelete(prefs,key);
    }
    private void pickCredential(Uri uri, String button) throws Exception {
        android.content.IntentFilter filter=new android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT);
        filter.addCategory(Intent.CATEGORY_OPENABLE);filter.addDataType("*/*");
        Instrumentation.ActivityMonitor monitor=test.addMonitor(filter,
            new Instrumentation.ActivityResult(uri==null?Activity.RESULT_CANCELED:Activity.RESULT_OK,uri==null?null:new Intent().setData(uri)),true);
        try { click("[data-testid="+button+"]");pickerStarted(monitor); }
        finally { test.removeMonitor(monitor); }
    }
    private android.app.AlertDialog credentialDialog() throws Exception {
        long end=SystemClock.elapsedRealtime()+8000;
        while(SystemClock.elapsedRealtime()<end) {
            android.app.AlertDialog dialog=(android.app.AlertDialog)field(activity,"credentialImportDialog");
            if(dialog!=null && dialog.isShowing())return dialog;
            SystemClock.sleep(80);
        }
        throw new AssertionError("credential confirmation not opened");
    }
    private void credentialImportAndDelete(android.content.SharedPreferences prefs,Object key) throws Exception {
        String stem="MicaCredential-"+java.util.UUID.randomUUID().toString().substring(0,8);
        String csv="name,url,username,password,note\r\nUX error account,https://errors.mica.example/login,ux-error-user,ux-error-password,\r\n"
            +"Conflict,https://errors.mica.example/login,ux-error-user,fixture-conflict,\r\n"
            +"Imported CSV,https://imported.mica.example/,imported,fixture-imported,\r\nInvalid,https://invalid.mica.example/,invalid,,\r\n";
        List<Uri> files=new ArrayList<>();String before=prefs.getString("credentialVault","");
        try {
            Uri invalid=file(stem+"-invalid.csv","text/csv","wrong,header\nUX_PRIVATE,secret".getBytes(StandardCharsets.UTF_8));files.add(invalid);
            Uri oversized=file(stem+"-large.csv","text/csv",new byte[CredentialCsv.MAX_BYTES+1]);files.add(oversized);
            Uri valid=file(stem+"-valid.csv","text/csv",csv.getBytes(StandardCharsets.UTF_8));files.add(valid);
            pickCredential(null,"credential-import");await(chrome,"!document.querySelector('[data-testid=credential-import]').disabled");
            require("true".equals(evaluate(chrome,"!document.querySelector('[data-testid=credential-import-receipt]') && !document.querySelector('[data-testid=credential-import-error]')")),"cancel is not success or error");
            pickCredential(invalid,"credential-import");await(chrome,"document.querySelector('[data-testid=credential-import-error-code]')?.textContent==='INVALID_INPUT'");
            require(before.equals(prefs.getString("credentialVault","")),"invalid CSV does not alter encrypted vault");
            evaluate(chrome,"document.querySelector('[data-testid=credential-import-error]').scrollIntoView({block:'center'})");screenshot("credential-import-invalid");
            invoke("settings","{\"theme\":\"light\"}");
            require("true".equals(evaluate(chrome,"!!document.querySelector('[data-testid=credential-import-error]')")),"unrelated successful action keeps import error");
            pickCredential(oversized,"credential-import-retry");await(chrome,"document.querySelector('[data-testid=credential-import-error-code]')?.textContent==='CAPACITY_EXCEEDED'");
            pickCredential(valid,"credential-import-retry");android.app.AlertDialog dialog=credentialDialog();
            try {
                setField(activity,"vaultKey",new javax.crypto.spec.SecretKeySpec(new byte[5],"AES"));
                main(()->dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick());
                await(chrome,"document.querySelector('[data-testid=credential-import-error-code]')?.textContent==='SAVE_FAILED'");
                require(before.equals(prefs.getString("credentialVault","")) && snapshot().getAsJsonArray("credentials").size()==1,"failed CSV save preserves real encrypted vault");
                evaluate(chrome,"document.querySelector('[data-testid=credential-import-error]').scrollIntoView({block:'center'})");screenshot("credential-import-save-failed");
            } finally { setField(activity,"vaultKey",key); }
            pickCredential(valid,"credential-import-retry");android.app.AlertDialog retry=credentialDialog();
            main(()->retry.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick());
            await(chrome,"document.querySelector('[data-testid=credential-import-receipt]')?.textContent.includes('已加密导入 1 条')");
            require("true".equals(evaluate(chrome,"document.querySelector('[data-testid=credential-import-receipt]').textContent.includes('重复 1 条、冲突 1 条、无效 1 条') && !document.querySelector('[data-testid=credential-import-error]')")),"partial counts are explicit and same-action success clears error");
            require(snapshot().getAsJsonArray("credentials").size()==2 && !prefs.getString("credentialVault","").contains("fixture-imported"),"real Keystore accepted only one addition");
            evaluate(chrome,"document.querySelector('[data-testid=credential-import-receipt]').scrollIntoView({block:'center'})");screenshot("credential-import-partial");
            String encrypted=prefs.getString("credentialVault","");
            pickCredential(valid,"credential-import");android.app.AlertDialog duplicate=credentialDialog();
            main(()->duplicate.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick());
            await(chrome,"document.querySelector('[data-testid=credential-import-receipt]')?.textContent.includes('已加密导入 0 条（没有新增记录）')");
            require(encrypted.equals(prefs.getString("credentialVault","")),"duplicate-only CSV does not re-encrypt");
            evaluate(chrome,"[...document.querySelectorAll('.collection-item')].find(e=>e.textContent.includes('Imported CSV')).querySelector('[aria-label=\"删除密码记录\"]').click()");
            try {
                setField(activity,"vaultKey",new javax.crypto.spec.SecretKeySpec(new byte[5],"AES"));
                click("[data-testid=credential-confirm-remove]");await(chrome,"document.querySelector('[data-testid=credential-remove-error-code]')?.textContent==='SAVE_FAILED'");
                require(encrypted.equals(prefs.getString("credentialVault","")) && snapshot().getAsJsonArray("credentials").size()==2,"failed delete preserves ciphertext and memory");
                evaluate(chrome,"document.querySelector('[data-testid=credential-remove-error]').scrollIntoView({block:'center'})");screenshot("credential-remove-failed");
            } finally { setField(activity,"vaultKey",key); }
            JsonObject changed=SafeHttp.JSON.fromJson(credentialPayload(snapshot().get("credentialRevision").getAsLong()),JsonObject.class);
            JsonObject first=snapshot().getAsJsonArray("credentials").get(0).getAsJsonObject();
            changed.getAsJsonObject("credential").addProperty("id",first.get("id").getAsString());
            invoke("saveCredential",changed.toString());
            click("[data-testid=credential-confirm-remove]");await(chrome,"document.querySelector('[data-testid=credential-remove-error-code]')?.textContent==='STALE_DOCUMENT'");
            click("[data-testid=credential-remove-retry]");require(snapshot().getAsJsonArray("credentials").size()==2,"delete retry only reopens confirmation");
            click("[data-testid=credential-confirm-remove]");await(chrome,"document.querySelector('[data-testid=credential-message]')?.textContent.includes('已删除')");
            require(snapshot().getAsJsonArray("credentials").size()==1,"only explicitly confirmed record removed");
            require("true".equals(evaluate(chrome,"!document.querySelector('[data-testid=action-error-code]') && !document.querySelector('[data-testid=credential-remove-error]') && !document.querySelector('[data-testid=credentials-panel]').textContent.includes('UX_PRIVATE')")),"scoped errors stay redacted without global duplicate");
        } finally {
            setField(activity,"vaultKey",key);
            for(Uri uri:files)require(activity.getContentResolver().delete(uri,null,null)==1,"remove only own synthetic CSV");
        }
    }
    private void translationErrors() throws Exception {
        Object route=SafeHttp.translationRoute();require(route!=null,"local translation route");
        Field dns=route.getClass().getDeclaredField("dns"), management=route.getClass().getDeclaredField("management");dns.setAccessible(true);management.setAccessible(true);
        Object originalDns=dns.get(route), originalClient=management.get(route);
        AtomicInteger requests=new AtomicInteger(), responseMode=new AtomicInteger();
        AtomicReference<CountDownLatch> delayed=new AtomicReference<>(new CountDownLatch(0));
        okhttp3.OkHttpClient client=new okhttp3.OkHttpClient.Builder().addInterceptor(chain->{
            require("translate.googleapis.com".equals(chain.request().url().host()),"synthetic translation host only");
            okhttp3.FormBody body=(okhttp3.FormBody)chain.request().body();String text="";
            for(int i=0;i<body.size();i++)if(body.name(i).equals("q"))text=body.value(i);
            require(List.of("Hello world.","First task segment.","Second task segment.","Third task segment.").contains(text)
                && chain.request().header("Cookie")==null && chain.request().header("Authorization")==null,"test sends only fixed samples");
            if(requests.incrementAndGet()==1)throw new java.net.SocketTimeoutException("UX_PRIVATE https://private.invalid/provider");
            int mode=responseMode.get();
            if(mode==408)throw new java.net.SocketTimeoutException("UX_PRIVATE https://private.invalid/provider");
            if(mode==202 || mode==206 && !text.equals("First task segment.")) {
                try { require(delayed.get().await(15,TimeUnit.SECONDS),"explicit fixture response release"); }
                catch(InterruptedException stopped) { throw new java.io.IOException(stopped); }
            }
            int status=mode==401 || mode==429 ? mode : mode==206 && !text.equals("First task segment.") ? 503 : 200;
            String raw=status!=200 ? "UX_PRIVATE provider response body" : mode==400 ? "{}" : "[[[\"Device fixture translation.\"]]]";
            return new okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(status).message("Fixture")
                .body(okhttp3.ResponseBody.create(raw,okhttp3.MediaType.get("application/json"))).build();
        }).build();
        String tabId=null;
        try {
            dns.set(route,(okhttp3.Dns)host->{require("translate.googleapis.com".equals(host),"fixture DNS only");return List.of(java.net.InetAddress.getByAddress(new byte[]{8,8,8,8}));});management.set(route,client);
            WebView page=fixture("errors.mica.example.org","<!doctype html><title>Native error fixture</title><p id=first>First task segment.</p><p>Second task segment.</p><p>Third task segment.</p>");
            tabId=snapshot().get("activeId").getAsString();openPanel("tools");click("[data-testid=open-translate]");click("[data-testid=translation-settings-toggle]");
            click("[data-testid=translation-settings-test]");
            try { await(chrome,"document.querySelector('.translation-error')?.textContent.includes('超时')"); }
            catch(AssertionError unexpected) {
                throw new AssertionError("translation timeout state requests="+requests.get()+" codes="
                    +evaluate(chrome,"JSON.stringify(window.__uxWire.map(m=>m.error.code))")+" visible="
                    +evaluate(chrome,"!!document.querySelector('.translation-error')"));
            }
            require("true".equals(evaluate(chrome,"!document.querySelector('.translation-error').textContent.includes('UX_PRIVATE') && window.__uxWire.some(m=>m.error.code==='TIMEOUT')")) && requests.get()==1,"native timeout gives safe fixed UI error");
            evaluate(chrome,"document.querySelector('.translation-error').scrollIntoView({block:'center'})");
            screenshot("errors-translation-timeout");
            click("[data-testid=translation-settings-test]");await(chrome,"document.querySelector('[data-testid=translation-settings-message]')?.textContent.includes('连接成功') && !document.querySelector('.translation-error')");
            require(requests.get()==2,"only explicit retry sends second synthetic request");
            evaluate(chrome,"document.querySelector('[data-testid=translation-settings-message]').scrollIntoView({block:'center'})");
            screenshot("errors-translation-retry");
            click("[data-testid=translation-settings-toggle]");click("[data-testid=translation-consent]");
            for(int mode:List.of(401,429,408,400)) {
                responseMode.set(mode);click("[data-testid=confirm-translate]");
                String code=mode==401?"PERMISSION_DENIED":mode==429?"CAPACITY_EXCEEDED":mode==408?"TIMEOUT":"INVALID_INPUT";
                await(chrome,"document.querySelector('[data-testid=translation-task-error] code')?.textContent==='"+code+"'");
                require("true".equals(evaluate(chrome,"!document.querySelector('[data-testid=translation-panel]').textContent.includes('UX_PRIVATE')")),"task error is redacted");
                int before=requests.get();invoke("translationSettings","{\"operation\":\"get\"}");SystemClock.sleep(300);
                require(requests.get()==before && "true".equals(evaluate(chrome,"!!document.querySelector('[data-testid=translation-task-error]')")),"unrelated success cannot replay or clear task error");
                click("[data-testid=restore-translate]");await(chrome,"document.querySelector('[data-testid=translation-status]')?.textContent.includes('尚未翻译')");
            }
            responseMode.set(206);delayed.set(new CountDownLatch(1));click("[data-testid=confirm-translate]");
            await(chrome,"document.querySelector('[data-testid=translation-status]')?.textContent.includes('已应用 1 段')");delayed.get().countDown();
            await(chrome,"document.querySelector('[data-testid=translation-task-error] code')?.textContent==='NETWORK_FAILED'");
            require("true".equals(evaluate(chrome,"document.querySelector('[data-testid=translation-status]').textContent.includes('1 / 3')")),"partial progress survives failure");
            evaluate(chrome,"document.querySelector('[data-testid=translation-task-error]').scrollIntoView({block:'center'})");screenshot("translation-task-partial");
            click("[data-testid=restore-translate]");await(page,"document.querySelectorAll('[data-mica-translation]').length===0");
            responseMode.set(200);click("[data-testid=confirm-translate]");await(chrome,"document.querySelector('[data-testid=translation-status]')?.textContent.includes('翻译完成')");
            require("true".equals(evaluate(chrome,"!document.querySelector('[data-testid=translation-task-error]')")),"explicit task retry succeeds");
            evaluate(chrome,"document.querySelector('[data-testid=translation-status]').scrollIntoView({block:'center'})");screenshot("translation-task-retried");
            click("[data-testid=restore-translate]");
            responseMode.set(202);delayed.set(new CountDownLatch(1));int count=requests.get();click("[data-testid=confirm-translate]");
            long end=SystemClock.elapsedRealtime()+5000;while(requests.get()<count+2 && SystemClock.elapsedRealtime()<end)SystemClock.sleep(50);
            require(requests.get()==count+2,"two concurrent requests before stop");click("[data-testid=cancel-translate]");delayed.get().countDown();
            await(chrome,"document.querySelector('[data-testid=translation-status]')?.textContent.includes('已停止翻译')");SystemClock.sleep(500);
            require(requests.get()==count+2 && "true".equals(evaluate(page,"document.querySelectorAll('[data-mica-translation]').length===0")),"late replies after stop do not write or start queued work");
            click("[data-testid=restore-translate]");
            Object translations=field(activity,"translations");String program=(String)field(translations,"program");
            try {
                responseMode.set(200);
                setField(translations,"program","function(command){const value=("+program+")(command);return command.operation==='apply'?null:value}");
                click("[data-testid=confirm-translate]");await(chrome,"document.querySelector('[data-testid=translation-task-error] code')?.textContent==='INVALID_INPUT'");
                require("true".equals(evaluate(chrome,"!document.querySelector('[data-testid=translation-status]').textContent.includes('翻译完成')")),"invalid apply acknowledgement cannot report success");
            } finally { setField(translations,"program",program); }
            click("[data-testid=restore-translate]");await(page,"document.querySelectorAll('[data-mica-translation]').length===0");
        } finally {
            delayed.get().countDown();
            dns.set(route,originalDns);management.set(route,originalClient);client.dispatcher().cancelAll();client.dispatcher().executorService().shutdownNow();client.connectionPool().evictAll();
            if(tabId!=null)invoke("closeTab",SafeHttp.JSON.toJson(Map.of("id",tabId)));
        }
    }
    private JsonObject report(String expected) throws Exception {
        JsonObject out=invoke("checkNetworkPrivacy","{}").getAsJsonObject();
        java.util.LinkedHashMap<String,Object> diagnostic=new java.util.LinkedHashMap<>();
        for(String key:List.of("webView","management","downloads")) {
            String route=out.get(key).getAsString();
            require(List.of("blocked","proxy","system","dnsOnly","failed").contains(route),"known route diagnostic");
            diagnostic.put(key,route);
        }
        MicaProxy proxy=(MicaProxy)field(activity,"proxy");
        Process process=(Process)field(proxy,"process");
        diagnostic.put("coreAlive",process!=null && process.isAlive());
        diagnostic.put("mode",((NetworkGuard)field(proxy,"guard")).mode().name());
        diagnostic.put("attempt",((ProxyDiagnostics)field(proxy,"diagnostics")).snapshot());
        android.os.Bundle message=new android.os.Bundle();
        message.putString("stream","MICA_PROXY_ROUTE "+SafeHttp.JSON.toJson(diagnostic)+"\n");test.sendStatus(0,message);
        for(String key:List.of("webView","management","downloads"))require(expected.equals(out.get(key).getAsString()),"route "+key+" is "+expected);
        return out;
    }
    private File resumeFile() { return new File(activity.getFilesDir(),"proxy-resume.json"); }
    private void readiness(String stage, CountDownLatch gate) throws Exception {
        require(gate!=null,"startup readiness queue gate");
        MicaProxy proxy=(MicaProxy)field(activity,"proxy");
        okhttp3.OkHttpClient original=(okhttp3.OkHttpClient)field(proxy,"controller");
        AtomicInteger requests=new AtomicInteger();
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        okhttp3.OkHttpClient fixture=original.newBuilder().addInterceptor(chain->{
            if(chain.request().url().encodedPath().equals("/proxies/Mica")) {
                int request=requests.incrementAndGet();
                if(stage.equals("readiness-cancel")) {
                    entered.countDown();
                    try { if(!release.await(10,TimeUnit.SECONDS))throw new java.io.IOException("fixture barrier"); }
                    catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new java.io.IOException();}
                }
                int status=stage.equals("readiness-unauthorized")?401:stage.equals("readiness-forbidden")?403
                    :stage.equals("readiness-timeout") || stage.equals("readiness-cancel")
                    || stage.equals("readiness-transient") && request<=2?404:0;
                if(status!=0 || stage.equals("readiness-malformed"))return new okhttp3.Response.Builder().request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1).code(status==0?200:status).message("Fixture only")
                    .body(okhttp3.ResponseBody.create("UX_PRIVATE invalid controller body",okhttp3.MediaType.get("application/json"))).build();
            }
            return chain.proceed(chain.request());
        }).build();
        try {
            require(snapshot().getAsJsonArray("history").isEmpty(),"home-only readiness fixture");
            byte[] before=Files.readAllBytes(resumeFile().toPath());
            setField(proxy,"controller",fixture);gate.countDown();
            if(stage.equals("readiness-cancel")) {
                require(entered.await(10,TimeUnit.SECONDS),"startup controller held before commit");
                long generation=proxy.connectionGeneration();
                evaluate(chrome,"(()=>{window.__uxDisconnect=null;mica.invoke('cancelProxyConnection',{}).then(()=>window.__uxDisconnect=true,()=>window.__uxDisconnect=false);return true})()");
                long end=SystemClock.elapsedRealtime()+5000;
                while(proxy.connectionGeneration()==generation && SystemClock.elapsedRealtime()<end)SystemClock.sleep(50);
                require(proxy.connectionGeneration()>generation,"startup cancel invalidates generation before acknowledgement");
                require(!new ProxyResume(activity.getFilesDir()).read(null).requested,"startup cancel records explicit off");
                release.countDown();await(chrome,"window.__uxDisconnect===true");report("blocked");
                require(field(proxy,"process")==null,"startup cancel leaves no candidate");
            } else if(stage.equals("readiness-off")) {
                report("blocked");require(requests.get()==0,"explicit off does not poll controller");
                invoke("disconnectProxy","{}");report("system");
            } else if(stage.equals("readiness-transient") || stage.equals("readiness-cold")) {
                require(report("proxy").get("core").getAsBoolean(),"exact startup route after readiness");
                require("Second".equals(snapshot().getAsJsonObject("proxy").get("node").getAsString()),"readiness does not select fallback node");
                if(stage.equals("readiness-transient"))require(requests.get()>=4,"two pending replies before real controller and final check");
            } else {
                report("blocked");
                Map<String,String> failure=((ProxyDiagnostics)field(proxy,"diagnostics")).snapshot();
                String phase=stage.equals("readiness-timeout")?"CONTROLLER_TIMEOUT":stage.equals("readiness-malformed")?"CONTROLLER_BODY_INVALID":"CONTROLLER_AUTH_REJECTED";
                String code=stage.equals("readiness-timeout")?"TIMEOUT":stage.equals("readiness-malformed")?"INVALID_INPUT":"NETWORK_FAILED";
                require(phase.equals(failure.get("phase")) && code.equals(failure.get("code")),"bounded startup readiness failure code");
                require(requests.get()>0 && (stage.equals("readiness-timeout") || requests.get()==1),"hard errors are not retried");
                require(java.util.Arrays.equals(before,Files.readAllBytes(resumeFile().toPath())),"readiness failure keeps exact previous success");
                require(field(proxy,"process")==null && !new File(activity.getFilesDir(),"core/runtime.yaml").exists(),"failed readiness cleans candidate");
            }
            require(snapshot().getAsJsonArray("history").isEmpty(),"no external readiness page");
        } finally {
            release.countDown();gate.countDown();setField(proxy,"controller",original);fixture.dispatcher().cancelAll();
        }
        Process process=(Process)field(proxy,"process");finishActivity();
        long end=SystemClock.elapsedRealtime()+10000;
        while(process!=null && process.isAlive() && SystemClock.elapsedRealtime()<end)SystemClock.sleep(50);
        require(process==null || !process.isAlive(),"readiness fixture core stopped after Activity teardown");
    }
    private void proxyActions(String stage) throws Exception {
        MicaProxy proxy=(MicaProxy)field(activity,"proxy");
        if(stage.equals("proxy-cold")) {
            report("blocked");
            require(!new ProxyResume(activity.getFilesDir()).read(null).requested,"cancelled connection never restarts");
            require(field(proxy,"process")==null && !new File(activity.getFilesDir(),"core/runtime.yaml").exists(),"cold start has no candidate core");
            require("Second".equals(snapshot().getAsJsonArray("profiles").get(0).getAsJsonObject().get("selected").getAsString()),"cancel does not replace saved selected node");
            return;
        }
        if(stage.equals("proxy-cleanup")) {
            report("blocked");JsonObject profile=snapshot().getAsJsonArray("profiles").get(0).getAsJsonObject();
            invoke("connectProxy",SafeHttp.JSON.toJson(Map.of("id",profile.get("id").getAsString(),"node","Second")));
            require(report("proxy").get("core").getAsBoolean(),"explicit reconnect after two cold starts");
            invoke("disconnectProxy","{}");report("system");
            invoke("removeProfile",SafeHttp.JSON.toJson(Map.of("id",profile.get("id").getAsString())));return;
        }
        require(stage.equals("proxy-actions"),"known proxy action stage");
        report("system");captureErrors();
        require(snapshot().getAsJsonArray("profiles").isEmpty(),"fresh proxy action fixture");
        invoke("settings","{\"restoreSession\":false}");
        String yaml="proxies:\n  - {name: First, type: http, server: 1.1.1.1, port: 443}\n  - {name: Second, type: http, server: 1.1.1.1, port: 443}\n";
        invoke("importProfile",SafeHttp.JSON.toJson(Map.of("name","Offline proxy actions","yaml",yaml)));
        okhttp3.OkHttpClient original=(okhttp3.OkHttpClient)field(proxy,"controller");
        AtomicReference<String> mode=new AtomicReference<>("timeout");
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        okhttp3.OkHttpClient fixture=original.newBuilder().addInterceptor(chain->{
            if(chain.request().url().encodedPath().equals("/proxies/Mica")) {
                if(mode.get().equals("timeout"))throw new java.net.SocketTimeoutException("UX_PRIVATE controller timeout");
                if(mode.get().equals("failure"))return new okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(503).message("Fixture only").body(okhttp3.ResponseBody.create("UX_PRIVATE error body",okhttp3.MediaType.get("text/plain"))).build();
                if(mode.get().equals("delay")) {
                    entered.countDown();try { if(!release.await(15,TimeUnit.SECONDS))throw new java.io.IOException("fixture barrier timed out"); }
                    catch(InterruptedException failure){Thread.currentThread().interrupt();throw new java.io.IOException();}
                }
            }
            return chain.proceed(chain.request());
        }).build();
        setField(proxy,"controller",fixture);
        try {
            openPanel("proxy");click("[data-testid=proxy-connect]");
            await(chrome,"document.querySelector('[data-testid=proxy-error-code]')?.textContent==='TIMEOUT'");report("blocked");screenshot("proxy-timeout");
            invoke("checkNetworkPrivacy","{}");
            require("true".equals(evaluate(chrome,"document.querySelector('[data-testid=proxy-error-code]')?.textContent==='TIMEOUT'")),"unrelated success keeps proxy error");
            mode.set("ok");click("[data-testid=proxy-retry]");
            await(chrome,"window.__lastNativeSnapshot?.proxy.enabled===true");report("proxy");
            mode.set("failure");
            evaluate(chrome,"(()=>{const e=document.querySelector('[aria-label=切换节点]');e.value='Second';e.dispatchEvent(new Event('change',{bubbles:true}));return true})()");
            await(chrome,"document.querySelector('[data-testid=proxy-error-code]')?.textContent==='NETWORK_FAILED'");report("blocked");
            require("First".equals(new ProxyResume(activity.getFilesDir()).read(null).node),"failed switch preserves exact last success");
            require("true".equals(evaluate(chrome,"document.querySelector('[data-testid=proxy-action-error]')?.textContent.includes('Second')")),"failed target retained");screenshot("proxy-switch-failed");
            mode.set("ok");click("[data-testid=proxy-retry]");
            await(chrome,"window.__lastNativeSnapshot?.proxy.enabled===true && window.__lastNativeSnapshot.proxy.node==='Second'");report("proxy");
            mode.set("delay");
            evaluate(chrome,"(()=>{const e=document.querySelector('[aria-label=切换节点]');e.value='First';e.dispatchEvent(new Event('change',{bubbles:true}));return true})()");
            require(entered.await(10,TimeUnit.SECONDS),"owned controller barrier");
            long generation=proxy.connectionGeneration();click("[data-testid=proxy-cancel]");
            long end=SystemClock.elapsedRealtime()+5000;
            while(proxy.connectionGeneration()==generation && SystemClock.elapsedRealtime()<end)SystemClock.sleep(50);
            require(proxy.connectionGeneration()>generation && !new ProxyResume(activity.getFilesDir()).read(null).requested,"cancel invalidates before late response");
            screenshot("proxy-cancelling");mode.set("ok");release.countDown();
            await(chrome,"!document.querySelector('[data-testid=proxy-cancel]') && window.__lastNativeSnapshot?.proxy.blocked===true");report("blocked");
            require(field(proxy,"process")==null && !new File(activity.getFilesDir(),"core/runtime.yaml").exists(),"cancel cleans owned core");
            require("true".equals(evaluate(chrome,"!document.querySelector('[data-testid=proxy-action-error]') && !document.querySelector('[data-testid=action-error-code]')")),"late failure does not replace cancel");
            screenshot("proxy-cancelled");
            require("true".equals(evaluate(chrome,"window.__uxWire.every(m=>Object.keys(m.error).sort().join(',')==='code,version' && !JSON.stringify(m).includes('UX_PRIVATE'))")),"proxy errors codes only");
        } finally { release.countDown();setField(proxy,"controller",original);fixture.dispatcher().cancelAll(); }
        require(snapshot().getAsJsonArray("history").isEmpty(),"no node or external page traffic");
    }
    private void proxy(String stage) throws Exception {
        MicaProxy proxy=(MicaProxy)field(activity,"proxy");
        invoke("checkNetworkPrivacy","{}");
        JsonObject state=snapshot();
        require(state.getAsJsonArray("tabs").size()==1 && state.getAsJsonArray("downloads").isEmpty(),"home-only proxy fixture");
        String id=SafeHttp.JSON.toJson(Map.of("id",PROFILE));
        if(stage.equals("resume-seed")) {
            require(state.getAsJsonArray("profiles").isEmpty() && !resumeFile().exists(),"fresh debug proxy profile");
            invoke("settings","{\"restoreSession\":false}");
            MicaProxy.Profile profile=MicaProxy.parse("proxies:\n  - {name: First, type: http, server: 1.1.1.1, port: 443}\n  - {name: Second, type: http, server: 1.1.1.1, port: 443}\n","UX local-controller fixture");
            profile.id=PROFILE;
            @SuppressWarnings("unchecked") List<MicaProxy.Profile> profiles=(List<MicaProxy.Profile>)field(activity,"profiles"); profiles.add(profile);
            invoke("connectProxy",SafeHttp.JSON.toJson(Map.of("id",PROFILE,"node","Second")));
            require(report("proxy").get("core").getAsBoolean(),"local controller ready; remote connectivity not asserted");
            require("Second".equals(new ProxyResume(activity.getFilesDir()).read(null).node),"last success saved");
        } else if(stage.equals("resume-verify") || stage.equals("resume-switch-failure") || stage.equals("resume-core-loss") || stage.equals("resume-remove-node") || stage.equals("resume-recreate")) {
            require(report("proxy").get("core").getAsBoolean(),"startup local core ready");
            require("Second".equals(snapshot().getAsJsonObject("proxy").get("node").getAsString()),"exact saved node, not first");
            Process process=(Process)field(proxy,"process");
            @SuppressWarnings("unchecked") List<MicaProxy.Profile> profiles=(List<MicaProxy.Profile>)field(activity,"profiles");
            proxy.restoreStartup(profiles); proxy.restoreStartup(profiles);
            require(process==field(proxy,"process") && process.isAlive(),"startup attempt is idempotent");
            if(stage.equals("resume-recreate")) {
                recreate();
                proxy=(MicaProxy)field(activity,"proxy");
                require(report("proxy").get("core").getAsBoolean(),"Activity recreation restores protected route");
                require(!process.isAlive() && ((Process)field(proxy,"process")).isAlive(),"predecessor core stopped before replacement");
                require(new File(activity.getFilesDir(),"core/runtime.yaml").isFile(),"predecessor shutdown does not delete successor configuration");
                require("Second".equals(snapshot().getAsJsonObject("proxy").get("node").getAsString()),"recreated exact target");
            } else if(stage.equals("resume-switch-failure")) {
                byte[] before=Files.readAllBytes(resumeFile().toPath());
                profiles.get(0).nodes.add(Map.of("name","Broken","type","http","server","127.0.0.1","port",443));
                reject("selectNode",SafeHttp.JSON.toJson(Map.of("profileId",PROFILE,"node","Broken")));
                report("blocked"); require(java.util.Arrays.equals(before,Files.readAllBytes(resumeFile().toPath())),"failed selection preserves success record");
            } else if(stage.equals("resume-core-loss")) {
                process.destroy(); await(chrome,"window.__lastNativeSnapshot?.proxy.blocked===true"); report("blocked");
            } else if(stage.equals("resume-remove-node")) {
                MicaProxy.Profile profile=profiles.get(0); profile.nodes.removeIf(row->"Second".equals(row.get("name"))); profile.selected="First";
                File file=new File(new File(activity.getFilesDir(),"profiles"),PROFILE+".json");
                BackupCommit.writeAtomic(file,SafeHttp.JSON.toJson(profile).getBytes(StandardCharsets.UTF_8));
            }
        } else if(stage.equals("resume-missing") || stage.equals("resume-corrupt")) {
            report("blocked"); require(!snapshot().getAsJsonObject("proxy").get("enabled").getAsBoolean(),"never select another node");
            reject("download","{\"url\":\"https://network.invalid/test\"}");
            reject("importProfile","{\"url\":\"https://network.invalid/sub\"}"); reject("checkUpdate","{}");
            require(!SafeHttp.routeMatches(java.net.Proxy.NO_PROXY,false),"native traffic cannot bypass block");
            invoke("disconnectProxy","{}"); report("system");
            require(!new ProxyResume(activity.getFilesDir()).read(PROFILE).requested,"explicit off persisted");
        } else if(stage.equals("resume-off")) {
            report("system"); require(!state.getAsJsonObject("proxy").get("enabled").getAsBoolean(),"explicit disconnect survives restart");
            Files.write(resumeFile().toPath(),"{corrupt fixture".getBytes(StandardCharsets.UTF_8));
        } else if(stage.equals("resume-cancel") || stage.equals("resume-exit")) {
            boolean exit=stage.equals("resume-exit");
            report(exit?"proxy":"system");
            require(state.getAsJsonArray("history").isEmpty(),"no external page loaded");
            if(!exit)cancelQueued(proxy);
            byte[] before=Files.readAllBytes(resumeFile().toPath());
            CountDownLatch entered=new CountDownLatch(1), release=new CountDownLatch(1);
            okhttp3.OkHttpClient original=(okhttp3.OkHttpClient)field(proxy,"controller");
            okhttp3.OkHttpClient delayed=original.newBuilder().addInterceptor(chain->{
                if(chain.request().url().encodedPath().equals("/proxies/Mica")){
                    entered.countDown();try{if(!release.await(10,TimeUnit.SECONDS))throw new java.io.IOException("fixture barrier timed out");}
                    catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new java.io.IOException();}
                }
                return chain.proceed(chain.request());
            }).build();
            Field controller=MicaProxy.class.getDeclaredField("controller");controller.setAccessible(true);controller.set(proxy,delayed);
            try {
                startFirstNode();
                require(entered.await(10,TimeUnit.SECONDS),"connection paused before route commit");
                if(exit) {
                    Process connecting=(Process)field(proxy,"process");
                    require(connecting!=null,"candidate core started");
                    finishActivity();release.countDown();
                    require(((ExecutorService)field(activity,"operations")).awaitTermination(12,TimeUnit.SECONDS),"shutdown queue drained");
                    require(!connecting.isAlive() && field(proxy,"process")==null,"no orphaned candidate on exit");
                    require(java.util.Arrays.equals(before,Files.readAllBytes(resumeFile().toPath())),"exit keeps previous success");
                    return;
                }
                disconnectBeforeCommit(proxy,release);
            } finally { release.countDown();controller.set(proxy,original);delayed.dispatcher().cancelAll(); }
        } else if(stage.equals("resume-cleanup")) {
            report("system"); invoke("disconnectProxy","{}");
            if(!state.getAsJsonArray("profiles").isEmpty())invoke("removeProfile",id);
        } else throw new AssertionError("unknown proxy UX stage");
        require(snapshot().getAsJsonArray("history").isEmpty(),"no external page loaded");
        if(!stage.equals("resume-cleanup")) {
            // A real Activity teardown is different from Android force-stop between stages.
            finishActivity();
            Process process=(Process)field(proxy,"process");
            long end=SystemClock.elapsedRealtime()+10000;
            while(process!=null && process.isAlive() && SystemClock.elapsedRealtime()<end)SystemClock.sleep(50);
            require(process==null || !process.isAlive(),"Activity-owned core stopped");
        }
    }
    private void finishActivity() {
        main(activity::finish);
        long end=SystemClock.elapsedRealtime()+10000;
        while(!activity.isDestroyed() && SystemClock.elapsedRealtime()<end)SystemClock.sleep(50);
        require(activity.isDestroyed(),"Activity finished normally");
    }
    private void startFirstNode() throws Exception {
        evaluate(chrome,"(()=>{window.__uxConnect=null;mica.invoke('connectProxy',"+SafeHttp.JSON.toJson(Map.of("id",PROFILE,"node","First"))+").then(()=>window.__uxConnect=true,()=>window.__uxConnect=false);return true})()");
    }
    private void disconnectBeforeCommit(MicaProxy proxy,CountDownLatch release) throws Exception {
        long generation=proxy.connectionGeneration();
        evaluate(chrome,"(()=>{window.__uxDisconnect=null;mica.invoke('disconnectProxy',{}).then(()=>window.__uxDisconnect=true,()=>window.__uxDisconnect=false);return true})()");
        long end=SystemClock.elapsedRealtime()+5000;
        while(proxy.connectionGeneration()==generation && SystemClock.elapsedRealtime()<end)SystemClock.sleep(50);
        require(proxy.connectionGeneration()>generation,"explicit disconnect invalidates existing work on UI thread");
        require(!new ProxyResume(activity.getFilesDir()).read(null).requested,"disconnect intent saved before connection finishes");
        release.countDown();
        await(chrome,"window.__uxConnect===false && window.__uxDisconnect===true");report("system");
        require(!new ProxyResume(activity.getFilesDir()).read(null).requested,"late connection cannot re-arm startup");
    }
    private void cancelQueued(MicaProxy proxy) throws Exception {
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        ((ExecutorService)field(activity,"operations")).execute(()->{
            entered.countDown();
            try { release.await(12,TimeUnit.SECONDS); } catch(InterruptedException stopped){Thread.currentThread().interrupt();}
        });
        try {
            require(entered.await(5,TimeUnit.SECONDS),"hold the real operations queue");
            startFirstNode();disconnectBeforeCommit(proxy,release);
            require(field(proxy,"process")==null,"queued connection cannot leave a core");
        } finally { release.countDown(); }
    }
    private static void method(Object owner,String name,Class<?>[] types,Object... args) {
        try { Method m=owner.getClass().getDeclaredMethod(name,types);m.setAccessible(true);m.invoke(owner,args); }
        catch(Exception failure){throw new IllegalStateException(failure);}
    }
    private void recreate() throws Exception {
        Instrumentation.ActivityMonitor monitor=test.addMonitor(MainActivity.class.getName(),null,false);
        MainActivity previous=activity;
        try {
            main(previous::recreate);
            Activity next=monitor.waitForActivityWithTimeout(20000);
            require(next instanceof MainActivity && next!=previous,"real Activity recreation");
            activity=(MainActivity)next; chrome=(WebView)field(activity,"ui");
            await(chrome,"typeof window.mica==='object' && !!document.querySelector('.app')");
        } finally { test.removeMonitor(monitor); }
    }
    private void click(String selector) throws Exception {
        String element="document.querySelector("+SafeHttp.JSON.toJson(selector)+")";
        await(chrome,element+"!==null && !"+element+".disabled");
        evaluate(chrome,element+".click()");
    }
    private void openPanel(String key) throws Exception {
        String direct=key.equals("bookmarks")?"[title='我的收藏']":"[data-testid=open-"+key+"]";
        if("true".equals(evaluate(chrome,"document.querySelector("+SafeHttp.JSON.toJson(direct)+")?.offsetParent!==null && !!document.querySelector("+SafeHttp.JSON.toJson(direct)+")"))) { click(direct);return; }
        evaluate(chrome,"[...document.querySelectorAll('[data-testid=mobile-more],[data-testid=more-menu-button]')].find(e=>e.offsetParent!==null)?.click()");
        String selector="[data-testid=drawer-"+key+"],[data-testid=more-"+key+"]"+(key.equals("tools")?",[data-testid=open-page-tools]":"");
        long end=SystemClock.elapsedRealtime()+5000;
        while(SystemClock.elapsedRealtime()<end) {
            Object popup=field(activity,"moreMenu");
            if(popup!=null) {
                String label=Map.of("tools","页面工具","settings","偏好设置","downloads","下载中心","proxy","连接与订阅").get(key);
                AtomicInteger selected=new AtomicInteger();
                main(()->{
                    android.view.Menu menu=((android.widget.PopupMenu)popup).getMenu();
                    for(int i=0;i<menu.size();i++)if(label!=null && label.contentEquals(menu.getItem(i).getTitle()))
                        if(menu.performIdentifierAction(menu.getItem(i).getItemId(),0))selected.incrementAndGet();
                    ((android.widget.PopupMenu)popup).dismiss();
                });
                require(selected.get()==1,"select exact native menu command");return;
            }
            if("true".equals(evaluate(chrome,"!!document.querySelector("+SafeHttp.JSON.toJson(selector)+")"))) { click(selector);return; }
            SystemClock.sleep(100);
        }
        throw new AssertionError("panel entry visible: "+key);
    }
    private void searchDownloads(String text) throws Exception {
        evaluate(chrome,"(()=>{const e=document.querySelector('.download-filters input');Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(e,"
            +SafeHttp.JSON.toJson(text)+");e.dispatchEvent(new Event('input',{bubbles:true}))})()");
    }
    private void downloadBatches() throws Exception {
        report("system");
        JsonObject initial=snapshot();
        require(initial.getAsJsonArray("downloads").isEmpty() && initial.getAsJsonArray("credentials").isEmpty(),"empty isolated download fixture");
        JsonObject limits=initial.getAsJsonObject("downloadCapabilities");
        require(limits.get("maxItems").getAsInt()==200 && limits.get("maxBatch").getAsInt()==100,"native limits");
        MicaDownloads downloads=(MicaDownloads)field(activity,"downloads");
        @SuppressWarnings("unchecked") List<MicaDownloads.Item> items=(List<MicaDownloads.Item>)field(downloads,"items");
        List<MicaDownloads.Item> seeded=new ArrayList<>();List<File> created=new ArrayList<>();
        byte[] bytes="MICA-UX-DOWNLOAD".getBytes(StandardCharsets.UTF_8);
        try {
            // Only seed metadata and app-scoped files. Real UI, bridge, batch and persistence code run unchanged.
            for(int i=0;i<200;i++) {
                MicaDownloads.Item item=new MicaDownloads.Item();
                item.name=(i<101?"group-a-":"group-b-")+i+".bin";
                item.url="https://downloads.mica.example/"+item.name;
                item.status=i<101?"completed":i==101?"failed":"paused";
                item.total=bytes.length;
                if(i<101){item.received=item.total;item.bytes.set(item.total);}
                seeded.add(item);
                File file=new File(downloads.directory(),item.id+"-"+item.name);
                Files.write(file.toPath(),bytes,java.nio.file.StandardOpenOption.CREATE_NEW);created.add(file);
            }
            synchronized(downloads){require(items.isEmpty(),"no concurrent downloads");items.addAll(seeded);}
            activity.downloadsChanged();
            List<String> ids=new ArrayList<>();for(MicaDownloads.Item item:seeded)ids.add(item.id);
            for(int count:List.of(0,101,200))reject("downloadBatch",SafeHttp.JSON.toJson(Map.of("ids",ids.subList(0,count),"command","removeCompleted")));
            JsonObject skipped=invoke("downloadBatch",SafeHttp.JSON.toJson(Map.of("ids",List.of(ids.get(101)),"command","removeCompleted"))).getAsJsonObject();
            require(skipped.get("changed").getAsInt()==0 && skipped.get("skipped").getAsInt()==1,"ineligible row counted not deleted");
            openPanel("downloads");
            await(chrome,"document.querySelectorAll('.download-item').length===200");
            evaluate(chrome,"(()=>{const e=document.querySelector('.download-filters select');e.value='paused';e.dispatchEvent(new Event('change',{bubbles:true}))})()");
            await(chrome,"document.querySelectorAll('.download-item').length===98");
            evaluate(chrome,"(()=>{const e=document.querySelector('.download-filters select');e.value='all';e.dispatchEvent(new Event('change',{bubbles:true}))})()");
            searchDownloads("group-a-");
            await(chrome,"document.querySelectorAll('.download-item').length===101");
            click(".download-select-all input");
            await(chrome,"document.querySelectorAll('.download-item.selected').length===101");
            screenshot("downloads-filtered");
            click("[data-testid=batch-remove-completed]");
            await(chrome,"document.querySelector('[data-testid=download-batch-progress]')?.textContent.includes('已处理 101，跳过 0') && !document.querySelector('.download-item')");
            synchronized(downloads){require(items.equals(seeded.subList(101,200)),"only the 101 filtered records cleared");}
            for(File file:created)require(java.util.Arrays.equals(bytes,Files.readAllBytes(file.toPath())),"filtered cleanup preserves files");
            searchDownloads("");
            await(chrome,"document.querySelectorAll('.download-item').length===99");
            synchronized(downloads){
                for(MicaDownloads.Item item:items){item.status="completed";item.received=item.total;item.bytes.set(item.total);}
                items.addAll(0,seeded.subList(0,101));
            }
            activity.downloadsChanged();
            await(chrome,"document.querySelectorAll('.download-list-finished .download-item').length===200");
            click(".download-select-all input");
            await(chrome,"document.querySelectorAll('.download-item.selected').length===200 && document.documentElement.scrollWidth<=innerWidth+1");
            screenshot("downloads-selected");
            click("[data-testid=batch-remove-completed]");
            await(chrome,"!!document.querySelector('[data-testid=downloads-empty]')");
            require(snapshot().getAsJsonArray("downloads").isEmpty(),"full 200 cleared by bounded batches");
            for(File file:created)require(java.util.Arrays.equals(bytes,Files.readAllBytes(file.toPath())),"full cleanup preserves files");
            recreate();
            require(snapshot().getAsJsonArray("downloads").isEmpty(),"cleared records stay cleared after recreation");
            openPanel("settings");click("[data-testid=settings-group-advanced]");click("[data-testid=settings-open-about]");
            await(chrome,"document.querySelector('[data-testid=about-channel]')?.textContent==='开发' && document.querySelector('[data-testid=about-build-id]')?.textContent==="+initial.getAsJsonObject("build").get("id"));
        } finally {
            synchronized(downloads){if(items.removeAll(seeded))method(downloads,"save",new Class<?>[0]);}
            for(File file:created)Files.deleteIfExists(file.toPath());
        }
    }
    private AtomicInteger bindFixture(MainActivity.Tab tab,String host,String html) {
        AtomicInteger requests=new AtomicInteger();
        main(()->{
            method(activity,"attach",new Class<?>[]{MainActivity.Tab.class},tab);
            WebViewClient original=tab.view.getWebViewClient();
            tab.view.setWebViewClient(new WebViewClient(){
                @Override public WebResourceResponse shouldInterceptRequest(WebView web,WebResourceRequest request){
                    if(request.isForMainFrame())requests.incrementAndGet();
                    String body=host.equals(request.getUrl().getHost())?html:"";
                    return new WebResourceResponse("text/html","UTF-8",new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
                }
                @Override public void onPageStarted(WebView web,String url,Bitmap icon){original.onPageStarted(web,url,icon);}
                @Override public void onPageFinished(WebView web,String url){original.onPageFinished(web,url);}
            });
        });
        return requests;
    }
    private void startupVisit(String stage,CountDownLatch gate) throws Exception {
        if(List.of("startup-cancel","startup-switch","startup-home").contains(stage)) { startupNavigation(stage,gate);return; }
        int previous=switch(stage) {
            case "startup-open" -> 0;
            case "startup-restore" -> 1;
            case "startup-refresh" -> 2;
            default -> throw new AssertionError("unknown startup stage");
        };
        String host="startup.mica.example", url="https://"+host+"/active";
        JsonObject initial=snapshot();
        require(gate!=null && initial.getAsJsonArray("tabs").size()==1 && initial.getAsJsonArray("profiles").isEmpty()
            && initial.getAsJsonObject("settings").get("restoreSession").getAsBoolean(),"isolated startup session");
        @SuppressWarnings("unchecked") List<MainActivity.Tab> tabs=(List<MainActivity.Tab>)field(activity,"tabs");
        MainActivity.Tab tab=tabs.get(0);
        require((previous==0?SessionState.HOME:url).equals(tab.url) && !tab.loaded,"only unstarted synthetic tab");
        checkVisits(initial,url,previous);
        AtomicInteger requests=bindFixture(tab,host,"<!doctype html><title>Startup fixture</title><p>Ready</p>");
        if(previous==0)invoke("navigate",SafeHttp.JSON.toJson(Map.of("input",url)));
        // Let an eager load finish so a second request cannot cancel it and mask the regression.
        if(tab.loaded)await(chrome,"window.__lastNativeSnapshot?.tabs[0]?.title==='Startup fixture' && !window.__lastNativeSnapshot.tabs[0].loading");
        int early=requests.get();
        gate.countDown();
        report("system");
        await(chrome,"window.__lastNativeSnapshot?.tabs[0]?.title==='Startup fixture' && !window.__lastNativeSnapshot.tabs[0].loading && window.__lastNativeSnapshot.tabs[0].documentRevision>0");
        JsonObject loaded=snapshot();
        int visits=loaded.getAsJsonArray("history").get(0).getAsJsonObject().get("visits").getAsInt();
        android.os.Bundle counts=new android.os.Bundle();
        counts.putString("stream","MICA_STARTUP_VISIT pid="+android.os.Process.myPid()+" early="+early+" requests="+requests.get()+" added="+(visits-previous)+"\n");
        test.sendStatus(0,counts);
        require(early==0 && requests.get()==1 && tab.documentRevision==1,"one request, only after startup route is ready");
        checkVisits(loaded,url,previous+1);
        if(previous==2) {
            invoke("reload","{}");
            await(chrome,"window.__lastNativeSnapshot?.tabs[0]?.documentRevision===2 && !window.__lastNativeSnapshot.tabs[0].loading");
            require(requests.get()==2,"explicit reload sends one more request");
            JsonObject refreshed=snapshot();
            checkVisits(refreshed,url,4);
            invoke("navigate","{\"input\":\"mica://newtab\"}");
            invoke("removeHistory",SafeHttp.JSON.toJson(Map.of("revision",refreshed.get("historyRevision"),"indices",List.of(0))));
            checkVisits(snapshot(),url,0);
        }
        finishActivity();
    }
    private void startupNavigation(String stage,CountDownLatch gate) throws Exception {
        String host="startup.mica.example", url="https://"+host+"/pending";
        JsonObject initial=snapshot();
        require(gate!=null && initial.getAsJsonArray("tabs").size()==1 && initial.getAsJsonArray("profiles").isEmpty(),"isolated startup navigation");
        checkVisits(initial,url,0);
        @SuppressWarnings("unchecked") List<MainActivity.Tab> tabs=(List<MainActivity.Tab>)field(activity,"tabs");
        MainActivity.Tab first=tabs.get(0);
        require(SessionState.HOME.equals(first.url),"fresh startup navigation");
        AtomicInteger requests=bindFixture(first,host,"<!doctype html><title>Startup fixture</title><p>Ready</p>");
        invoke("navigate",SafeHttp.JSON.toJson(Map.of("input",url)));
        require(first.loading && !first.loaded && requests.get()==0,"navigation deferred until route acknowledgement");
        MainActivity.Tab second=null;
        AtomicInteger otherRequests=null;
        if(stage.equals("startup-cancel")) {
            invoke("reload",SafeHttp.JSON.toJson(Map.of("stop",true,"tabId",first.id,"expectedUrl",url+"-stale")));
            require(first.loading,"stale stop does not cancel pending navigation");
            invoke("reload",SafeHttp.JSON.toJson(Map.of("stop",true,"tabId",first.id,"expectedUrl",url)));
            require(!first.loading,"stop cancels a page before its first load");
        } else if(stage.equals("startup-home"))invoke("navigate","{\"input\":\"mica://newtab\"}");
        else {
            String id=invoke("newTab","{}").getAsString();
            second=tabs.stream().filter(tab->id.equals(tab.id)).findFirst().orElseThrow();
            otherRequests=bindFixture(second,host,"<!doctype html><title>Startup fixture</title><p>Ready</p>");
            invoke("navigate",SafeHttp.JSON.toJson(Map.of("input",url+"-second")));
        }
        gate.countDown();report("system");
        if(second!=null) {
            await(chrome,"window.__lastNativeSnapshot?.tabs.some(t=>t.id==="+SafeHttp.JSON.toJson(second.id)+" && t.documentRevision===1 && !t.loading)");
            require(requests.get()==0 && otherRequests.get()==1 && !first.loading && !first.loaded,"only the selected pending tab loads");
            invoke("switchTab",SafeHttp.JSON.toJson(Map.of("id",first.id)));
            await(chrome,"window.__lastNativeSnapshot?.tabs[0]?.documentRevision===1 && !window.__lastNativeSnapshot.tabs[0].loading");
            require(requests.get()==1 && otherRequests.get()==1,"background tab remains lazy until selected");
            require(snapshot().getAsJsonArray("history").size()==2,"one history row per synthetic page");
            invoke("closeTab",SafeHttp.JSON.toJson(Map.of("id",second.id)));
        } else {
            require(requests.get()==0 && !first.loading && !first.loaded,"canceled page does not load when route becomes ready");
            checkVisits(snapshot(),url,0);
            if(stage.equals("startup-cancel")) {
                invoke("reload","{}");
                await(chrome,"window.__lastNativeSnapshot?.tabs[0]?.documentRevision===1 && !window.__lastNativeSnapshot.tabs[0].loading");
                require(requests.get()==1,"explicit retry loads after cancellation");
                checkVisits(snapshot(),url,1);
            }
        }
        invoke("navigate","{\"input\":\"mica://newtab\"}");
        JsonObject current=snapshot();
        com.google.gson.JsonArray rows=current.getAsJsonArray("history"), indices=new com.google.gson.JsonArray();
        for(int i=0;i<rows.size();i++) {
            require(rows.get(i).getAsJsonObject().get("url").getAsString().startsWith(url),"cleanup only synthetic startup records");
            indices.add(i);
        }
        if(!indices.isEmpty())invoke("removeHistory",SafeHttp.JSON.toJson(Map.of("revision",current.get("historyRevision"),"indices",indices)));
        checkVisits(snapshot(),url,0);
        finishActivity();
    }
    private static void checkVisits(JsonObject state,String url,int visits) {
        com.google.gson.JsonArray rows=state.getAsJsonArray("history");
        require(rows.size()==(visits==0?0:1),"only the synthetic history row");
        if(visits>0) {
            JsonObject row=rows.get(0).getAsJsonObject();
            require(url.equals(row.get("url").getAsString()) && row.get("visits").getAsInt()==visits,"one visit per navigation");
        }
    }
    private WebView fixture() throws Exception {
        WebView page=fixture(HOST,HTML);await(page,"document.querySelector('#avatar')!==null");return page;
    }
    private WebView fixture(String host,String html) throws Exception {
        String id=invoke("newTab","{}").getAsString();
        @SuppressWarnings("unchecked") List<MainActivity.Tab> tabs=(List<MainActivity.Tab>)field(activity,"tabs");
        MainActivity.Tab tab=tabs.stream().filter(row->row.id.equals(id)).findFirst().orElseThrow();
        bindFixture(tab,host,html);
        invoke("navigate",SafeHttp.JSON.toJson(Map.of("input","https://"+host+"/form")));
        await(tab.view,"!!document.body && document.readyState==='complete'");
        await(chrome,"window.__lastNativeSnapshot?.tabs.some(t=>t.id==="+SafeHttp.JSON.toJson(id)+" && !t.loading)");
        SystemClock.sleep(400);return tab.view;
    }
    private static final String HTML="<!doctype html><meta name='viewport' content='width=device-width,initial-scale=1'><title>Mica upload fixture</title>"
        +"<style>body{background:#e6f3f2;color:#18202a;font:18px sans-serif;padding:24px}label{display:block;margin:22px 0}input{display:block;padding:12px;background:white;max-width:90%}output{white-space:pre-wrap}</style>"
        +"<h1>Mica file upload</h1><label>Avatar<input id='avatar' type='file' accept='image/png'></label><label>Attachment<input id='single' type='file' accept='text/plain'></label>"
        +"<label>Attachments<input id='multi' type='file' accept='text/plain' multiple></label><output id='out'></output>"
        +"<script>window.results={};document.querySelectorAll('input').forEach(e=>e.onchange=async()=>{const r={count:e.files.length,types:[...e.files].map(f=>f.type),sizes:[...e.files].map(f=>f.size),text:e.id==='avatar'?'':await Promise.all([...e.files].map(f=>f.text()))};if(e.id==='avatar'&&e.files.length)window.avatarBytes=btoa(String.fromCharCode(...new Uint8Array(await e.files[0].arrayBuffer())));results[e.id]=r;document.querySelector('output').textContent=JSON.stringify(results)});</script>";
    private void tap(WebView page,String selector) throws Exception {
        JsonObject rect=SafeHttp.JSON.fromJson(evaluate(page,"(()=>{let r=document.querySelector("+SafeHttp.JSON.toJson(selector)+").getBoundingClientRect();return {x:r.x+r.width/2,y:r.y+r.height/2,dpr:devicePixelRatio}})()"),JsonObject.class);
        int[] location=new int[2];main(()->page.getLocationOnScreen(location));
        float x=location[0]+rect.get("x").getAsFloat()*rect.get("dpr").getAsFloat(),y=location[1]+rect.get("y").getAsFloat()*rect.get("dpr").getAsFloat();
        long now=SystemClock.uptimeMillis();
        MotionEvent down=MotionEvent.obtain(now,now,MotionEvent.ACTION_DOWN,x,y,0),up=MotionEvent.obtain(now,now+70,MotionEvent.ACTION_UP,x,y,0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN);up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try{require(test.getUiAutomation().injectInputEvent(down,true) && test.getUiAutomation().injectInputEvent(up,true),"device-local tap");}finally{down.recycle();up.recycle();}
    }
    private AccessibilityNodeInfo pickerRoot() {
        test.getUiAutomation().clearCache();
        AccessibilityNodeInfo root=test.getUiAutomation().getRootInActiveWindow();
        return root!=null && List.of("com.android.documentsui","com.google.android.documentsui")
            .contains(root.getPackageName()==null?"":root.getPackageName().toString())?root:null;
    }
    private static String pickerId(AccessibilityNodeInfo node,String id) {
        return node.getPackageName()+":id/"+id;
    }
    private void pickerVisible() {
        long end=SystemClock.elapsedRealtime()+12000;while(SystemClock.elapsedRealtime()<end){if(pickerRoot()!=null)return;SystemClock.sleep(100);}
        throw new AssertionError("system document picker visible");
    }
    private AccessibilityNodeInfo locate(String name,String other) {
        pickerVisible();long end=SystemClock.elapsedRealtime()+12000;boolean navigated=false;
        while(SystemClock.elapsedRealtime()<end){
            hidePickerKeyboard();
            try{test.getUiAutomation().waitForIdle(400,1500);}catch(java.util.concurrent.TimeoutException ignored){}
            AccessibilityNodeInfo root=pickerRoot();
            AccessibilityNodeInfo item=root==null?null:fixtureNode(root,name,0);
            if(item!=null && item.isVisibleToUser() && (other==null || fixtureNode(root,other,0)!=null))return item;
            if(!navigated){navigateDownloads();searchPickerFixture(name.substring(0,name.indexOf('-',7)));navigated=true;}
            SystemClock.sleep(100);
        }
        AccessibilityNodeInfo root=pickerRoot();
        List<String> ids=new ArrayList<>();if(root!=null)pickerIds(root,ids,0);
        int[] counts=new int[5];if(root!=null)pickerCounts(root,name,counts,0);
        throw new AssertionError("synthetic file visible in system picker; nodes/text/description/fixture/query="+java.util.Arrays.toString(counts)+" resourceIds="+ids);
    }
    private void openFixture(String name) {
        AccessibilityNodeInfo item=locate(name,null);
        if(item.isFocusable() && item.isEnabled() && item.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) {
            SystemClock.sleep(120);
            AccessibilityNodeInfo root=pickerRoot();
            AccessibilityNodeInfo focused=root==null?null:root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if(focused!=null && fixtureNode(focused,name,0)!=null && focused.equals(item)) {
                test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ENTER);
                SystemClock.sleep(400);return;
            }
        }
        require(clickNode(item) || touchFixtureNode(item,false),"open synthetic file");
        SystemClock.sleep(350);
    }
    private void chooseSingle(String name) {
        openFixture(name);
        long end=SystemClock.elapsedRealtime()+1800;
        while(pickerRoot()!=null && SystemClock.elapsedRealtime()<end)SystemClock.sleep(100);
        AccessibilityNodeInfo root=pickerRoot();
        if(root!=null && fixtureNode(root,name,0)!=null)openFixture(name);
        if(pickerRoot()!=null)confirmMultiple();
    }
    private void chooseMultiple(String first,String second) throws Exception {
        AccessibilityNodeInfo one=locate(first,second);
        require((Boolean)field(field(chooser(),"pending"),"multiple"),"WebView requested multiple selection");
        toggleFixture(one,true);
        AccessibilityNodeInfo root=pickerRoot(),two=root==null?null:fixtureNode(root,second,0);
        require(two!=null,"second file still visible in same folder");
        toggleFixture(two,false);
        if(pickerRoot()!=null)confirmMultiple();
    }
    private void toggleFixture(AccessibilityNodeInfo item,boolean hold) {
        AccessibilityNodeInfo row=item;
        while(row.getParent()!=null && !pickerId(item,"dir_list").equals(row.getParent().getViewIdResourceName()))row=row.getParent();
        require(row.getParent()!=null && row.isEnabled() && row.isVisibleToUser(),"selectable document row");
        List<AccessibilityNodeInfo> icons=row.findAccessibilityNodeInfosByViewId(pickerId(row,"icon"));
        require(touchFixtureNode(icons.size()==1?icons.get(0):row,hold),"select fixture by document icon");
        SystemClock.sleep(550);
    }
    private void hidePickerKeyboard() {
        for(android.view.accessibility.AccessibilityWindowInfo window:test.getUiAutomation().getWindows()) {
            if(window.getType()==android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                test.getUiAutomation().performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
                SystemClock.sleep(400);return;
            }
        }
    }
    private AccessibilityNodeInfo fixtureNode(AccessibilityNodeInfo node,String name,int depth) {
        if(depth>24)return null;
        String id=node.getViewIdResourceName();
        if(id!=null && id.endsWith("/preview_icon"))return null;
        for(int i=0;i<node.getChildCount();i++){
            AccessibilityNodeInfo child=node.getChild(i),match=child==null?null:fixtureNode(child,name,depth+1);
            if(match!=null)return match;
        }
        CharSequence text=node.getText(),description=node.getContentDescription();
        if((text!=null && text.toString().contains(name)) || (description!=null && description.toString().contains(name)))return node;
        return null;
    }
    private boolean touchFixtureNode(AccessibilityNodeInfo node,boolean hold) {
        android.graphics.Rect bounds=new android.graphics.Rect();node.getBoundsInScreen(bounds);
        if(bounds.isEmpty() || !node.isVisibleToUser())return false;
        // RecyclerView's selection handlers distinguish a finger from TOOL_TYPE_UNKNOWN.
        MotionEvent.PointerProperties pointer=new MotionEvent.PointerProperties();
        pointer.id=0;pointer.toolType=MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords coords=new MotionEvent.PointerCoords();
        coords.x=bounds.exactCenterX();coords.y=bounds.exactCenterY();coords.pressure=1;coords.size=1;
        long now=SystemClock.uptimeMillis();
        MotionEvent down=MotionEvent.obtain(now,now,MotionEvent.ACTION_DOWN,1,new MotionEvent.PointerProperties[]{pointer},new MotionEvent.PointerCoords[]{coords},0,0,1,1,0,0,InputDevice.SOURCE_TOUCHSCREEN,0);
        boolean injected;
        try{injected=test.getUiAutomation().injectInputEvent(down,true);}finally{down.recycle();}
        SystemClock.sleep(hold?700:90);
        coords.pressure=0;
        MotionEvent up=MotionEvent.obtain(now,SystemClock.uptimeMillis(),MotionEvent.ACTION_UP,1,new MotionEvent.PointerProperties[]{pointer},new MotionEvent.PointerCoords[]{coords},0,0,1,1,0,0,InputDevice.SOURCE_TOUCHSCREEN,0);
        try{return test.getUiAutomation().injectInputEvent(up,true) && injected;}finally{up.recycle();}
    }
    private void pickerCounts(AccessibilityNodeInfo node,String name,int[] counts,int depth) {
        if(depth>24)return;
        counts[0]++;CharSequence text=node.getText(),description=node.getContentDescription();
        if(text!=null && text.length()>0)counts[1]++;
        if(description!=null && description.length()>0)counts[2]++;
        if((text!=null && text.toString().contains(name)) || (description!=null && description.toString().contains(name)))counts[3]++;
        if(pickerId(node,"search_src_text").equals(node.getViewIdResourceName()) && text!=null && text.toString().startsWith("MicaUX-"))counts[4]++;
        for(int i=0;i<node.getChildCount();i++){AccessibilityNodeInfo child=node.getChild(i);if(child!=null)pickerCounts(child,name,counts,depth+1);}
    }
    private void pickerIds(AccessibilityNodeInfo node,List<String> ids,int depth) {
        if(depth>16 || ids.size()>70)return;
        String id=node.getViewIdResourceName();if(id!=null && !ids.contains(id))ids.add(id);
        for(int i=0;i<node.getChildCount();i++){AccessibilityNodeInfo child=node.getChild(i);if(child!=null)pickerIds(child,ids,depth+1);}
    }
    private boolean clickNode(AccessibilityNodeInfo node) {
        for(AccessibilityNodeInfo current=node;current!=null;current=current.getParent())
            if(current.isClickable() && current.isEnabled())return current.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        return false;
    }
    private boolean openRoots(AccessibilityNodeInfo node,int depth) {
        if(depth>12)return false;
        String desc=String.valueOf(node.getContentDescription());
        if((desc.contains("根目录")||desc.contains("导航抽屉")||desc.equalsIgnoreCase("Show roots")||desc.equalsIgnoreCase("Open navigation drawer")) && clickNode(node))return true;
        for(int i=0;i<node.getChildCount();i++){AccessibilityNodeInfo child=node.getChild(i);if(child!=null && openRoots(child,depth+1))return true;}
        return false;
    }
    private void navigateDownloads() {
        AccessibilityNodeInfo root=pickerRoot();if(root==null)return;
        if(openRoots(root,0))SystemClock.sleep(700);
        root=pickerRoot();if(root==null)return;
        for(String label:List.of("下载","下载内容","Downloads"))for(AccessibilityNodeInfo node:root.findAccessibilityNodeInfosByText(label))
            if(label.contentEquals(node.getText()==null?"":node.getText()) && clickNode(node)){SystemClock.sleep(900);return;}
    }
    private void searchPickerFixture(String stem) {
        require(stem.matches("MicaUX-[a-f0-9]{8}"),"only search the synthetic filename prefix");
        AccessibilityNodeInfo root=pickerRoot();if(root==null)return;
        for(AccessibilityNodeInfo button:root.findAccessibilityNodeInfosByViewId(pickerId(root,"option_menu_search")))
            if(clickNode(button)){SystemClock.sleep(250);break;}
        root=pickerRoot();if(root==null)return;
        List<AccessibilityNodeInfo> inputs=new ArrayList<>(root.findAccessibilityNodeInfosByViewId(pickerId(root,"search_src_text")));
        inputs.addAll(root.findAccessibilityNodeInfosByViewId("android:id/search_src_text"));
        for(AccessibilityNodeInfo input:inputs) {
            android.os.Bundle value=new android.os.Bundle();value.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,stem);
            if(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,value)){
                if(!input.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId()) && pickerRoot()!=null)
                    test.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ENTER);
                SystemClock.sleep(900);hidePickerKeyboard();return;
            }
        }
    }
    private void confirmMultiple() {
        long end=SystemClock.elapsedRealtime()+6000;
        while(SystemClock.elapsedRealtime()<end){
            AccessibilityNodeInfo root=pickerRoot();
            if(root!=null) {
                for(AccessibilityNodeInfo node:root.findAccessibilityNodeInfosByViewId(pickerId(root,"action_menu_select")))
                    if(clickNode(node))return;
                for(String label:List.of("打开","选择","OPEN","SELECT"))for(AccessibilityNodeInfo node:root.findAccessibilityNodeInfosByText(label))
                    if(label.equalsIgnoreCase(node.getText()==null?"":node.getText().toString()) && clickNode(node))return;
            }
            SystemClock.sleep(100);
        }
        List<String> ids=new ArrayList<>();AccessibilityNodeInfo root=pickerRoot();if(root!=null)pickerIds(root,ids,0);
        throw new AssertionError("confirm multi-file selection; resourceIds="+ids);
    }
    private void cancelPicker() throws Exception {
        WebFileChooser pending=chooser();
        AtomicInteger done=new AtomicInteger();
        for(int attempt=0;attempt<4;attempt++) {
            hidePickerKeyboard();
            require(pickerRoot()!=null,"cancel only the known system picker");
            require(test.getUiAutomation().performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK),"cancel system picker");
            long end=SystemClock.elapsedRealtime()+2500;
            while(SystemClock.elapsedRealtime()<end) {
                main(()->done.set(!pending.busy() && activity.hasWindowFocus()?1:0));
                if(done.get()==1)return;
                SystemClock.sleep(100);
            }
        }
        throw new AssertionError("picker cancellation returns focus and consumes callback");
    }
    private Uri file(String name,String mime,byte[] bytes) throws Exception {
        ContentValues values=new ContentValues();values.put(MediaStore.Downloads.DISPLAY_NAME,name);values.put(MediaStore.Downloads.MIME_TYPE,mime);values.put(MediaStore.Downloads.RELATIVE_PATH,"Download/");values.put(MediaStore.Downloads.IS_PENDING,1);
        Uri uri=activity.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);require(uri!=null,"synthetic download inserted");
        try {
            try(java.io.OutputStream out=activity.getContentResolver().openOutputStream(uri,"w")){out.write(bytes);}
            ContentValues published=new ContentValues();published.put(MediaStore.Downloads.IS_PENDING,0);
            require(activity.getContentResolver().update(uri,published,null,null)==1,"publish only the synthetic file");
            long end=SystemClock.elapsedRealtime()+5000;boolean named=false,sized=false,visible=false;
            do {
                try(android.database.Cursor cursor=activity.getContentResolver().query(uri,new String[]{MediaStore.Downloads.DISPLAY_NAME,MediaStore.Downloads.SIZE,MediaStore.Downloads.IS_PENDING},null,null,null)){
                    if(cursor!=null && cursor.moveToFirst()){named=name.equals(cursor.getString(0));sized=cursor.getLong(1)==bytes.length;visible=cursor.getInt(2)==0;}
                }
                if(named && sized && visible)return uri;
                SystemClock.sleep(100);
            }while(SystemClock.elapsedRealtime()<end);
            throw new AssertionError("synthetic file publication: nameMatches="+named+" sizeMatches="+sized+" visible="+visible);
        } catch(Exception|AssertionError failure) { activity.getContentResolver().delete(uri,null,null);throw failure; }
    }
    private WebFileChooser chooser() throws Exception { return (WebFileChooser)field(activity,"webUploads"); }
    private void screenshot(String name) throws Exception {
        // Copy only this isolated Activity's surface. Never capture a picker, notification or another app.
        SystemClock.sleep(350);
        CountDownLatch done=new CountDownLatch(1);
        AtomicReference<Bitmap> captured=new AtomicReference<>();
        main(()->{
            android.view.Window window=activity.getWindow();
            android.view.View view=window.getDecorView();
            if(!view.isShown() || !activity.hasWindowFocus()){done.countDown();return;}
            Bitmap dest=Bitmap.createBitmap(view.getWidth(),view.getHeight(),Bitmap.Config.ARGB_8888);
            android.view.PixelCopy.request(window,dest,result->{
                if(result==android.view.PixelCopy.SUCCESS)captured.set(dest);else dest.recycle();
                done.countDown();
            },new android.os.Handler(android.os.Looper.getMainLooper()));
        });
        require(done.await(5,TimeUnit.SECONDS) && captured.get()!=null,"read only isolated Mica window pixels");
        Bitmap bitmap=captured.get();
        int changed=0,baseline=bitmap.getPixel(bitmap.getWidth()/2,bitmap.getHeight()/2);
        for(int y=0;y<bitmap.getHeight();y+=24)for(int x=0;x<bitmap.getWidth();x+=24)if(bitmap.getPixel(x,y)!=baseline)changed++;
        require(changed>100,"nonblank screenshot");
        File dir=new File(activity.getExternalFilesDir(null),"ux-acceptance");require(dir.isDirectory()||dir.mkdirs(),"evidence directory");
        try(FileOutputStream out=new FileOutputStream(new File(dir,name+".png"))){bitmap.compress(Bitmap.CompressFormat.PNG,100,out);}finally{bitmap.recycle();}
    }
    private void upload() throws Exception {
        report("system");JsonObject initial=snapshot();
        require(initial.getAsJsonArray("credentials").isEmpty(),"empty isolated vault");
        for(JsonElement row:initial.getAsJsonArray("history"))require(HOST.equals(Uri.parse(row.getAsJsonObject().get("url").getAsString()).getHost()),"only own previous upload fixture history");
        String stem="MicaUX-"+java.util.UUID.randomUUID().toString().substring(0,8), first=stem+"-one.txt",second=stem+"-two.txt",image=stem+"-avatar.png";
        List<Uri> files=new ArrayList<>();
        int rotation=activity.getWindowManager().getDefaultDisplay().getRotation();
        int userRotation=android.provider.Settings.System.getInt(activity.getContentResolver(),android.provider.Settings.System.USER_ROTATION,rotation);
        boolean automatic=android.provider.Settings.System.getInt(activity.getContentResolver(),android.provider.Settings.System.ACCELEROMETER_ROTATION,1)==1;
        boolean rotated=false;
        try {
            invoke("settings","{\"restoreSession\":false}");
            files.add(file(first,"text/plain","MICA-UX-ONE".getBytes(StandardCharsets.UTF_8)));
            files.add(file(second,"text/plain","MICA-UX-TWO".getBytes(StandardCharsets.UTF_8)));
            byte[] png=java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jh1sAAAAASUVORK5CYII=");
            files.add(file(image,"image/png",png));
            WebView page=fixture();
            require("false".equals(evaluate(page,"typeof window.MicaAndroid!=='undefined'")),"no native bridge on upload page");
            tap(page,"#avatar");chooseSingle(image);
            await(page,"results.avatar?.count===1 && results.avatar.types[0]==='image/png' && avatarBytes==="+SafeHttp.JSON.toJson(java.util.Base64.getEncoder().encodeToString(png)));
            tap(page,"#single");chooseSingle(first);
            await(page,"results.single?.count===1 && results.single.text[0]==='MICA-UX-ONE'");
            tap(page,"#multi");chooseMultiple(first,second);
            await(page,"results.multi?.count===2 && [...results.multi.text].sort().join(',')==='MICA-UX-ONE,MICA-UX-TWO'");
            screenshot("upload-files");
            evaluate(page,"document.querySelector('#single').value='';delete results.single");tap(page,"#single");pickerVisible();
            cancelPicker();
            require("0".equals(evaluate(page,"document.querySelector('#single').files.length")),"cancel leaves input empty");
            require(!chooser().busy(),"cancel consumes callback");
            tap(page,"#single");pickerVisible();
            rotated=test.getUiAutomation().setRotation((rotation+1)%4);
            require(rotated,"rotate isolated test device with picker open");
            SystemClock.sleep(700);chooseSingle(first);
            await(page,"results.single?.text[0]==='MICA-UX-ONE'");
            require(test.getUiAutomation().setRotation(rotation),"restore test orientation");SystemClock.sleep(700);
            screenshot("upload-after-rotation");
            tap(page,"#single");pickerVisible();
            invoke("navigate","{\"input\":\"mica://newtab\"}");require(!chooser().busy(),"navigation cancels pending document");
            chooseSingle(first);SystemClock.sleep(500);
            require("mica://newtab".equals(snapshot().getAsJsonArray("tabs").get(snapshot().getAsJsonArray("tabs").size()-1).getAsJsonObject().get("url").getAsString()),"late picker cannot navigate or fill new document");
            require(!chooser().busy(),"late callback stays canceled");
            screenshot("upload-home-after-late-result");
            WebView nextPage=fixture();tap(nextPage,"#single");pickerVisible();
            String tabId=snapshot().get("activeId").getAsString();
            invoke("closeTab",SafeHttp.JSON.toJson(Map.of("id",tabId)));
            require(!chooser().busy(),"closing tab cancels callback");chooseSingle(first);SystemClock.sleep(400);
            recreate();require(!chooser().busy(),"Activity replacement does not inherit selected files");
        } finally {
            if (rotated) {
                test.getUiAutomation().setRotation(userRotation);
                if (automatic) test.getUiAutomation().setRotation(UiAutomation.ROTATION_UNFREEZE);
            }
            main(()->{try{chooser().cancel();}catch(Exception ignored){}});
            for(Uri uri:files)activity.getContentResolver().delete(uri,null,null);
            JsonObject state=snapshot();com.google.gson.JsonArray indices=new com.google.gson.JsonArray();
            for(int i=0;i<state.getAsJsonArray("history").size();i++)if(HOST.equals(Uri.parse(state.getAsJsonArray("history").get(i).getAsJsonObject().get("url").getAsString()).getHost()))indices.add(i);
            if(!indices.isEmpty()){
                JsonObject payload=new JsonObject();payload.add("indices",indices);payload.add("revision",state.get("historyRevision"));payload.add("tabId",state.get("activeId"));invoke("removeHistory",payload.toString());
            }
        }
    }
    private void uploadOwnership() throws Exception {
        report("system");
        Instrumentation.ActivityMonitor monitor=test.addMonitor(new android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT),null,true);
        WebFileChooser chooser=new WebFileChooser(activity,ignored->{},0);
        Object document=new Object();java.util.concurrent.atomic.AtomicInteger first=new java.util.concurrent.atomic.AtomicInteger(),second=new java.util.concurrent.atomic.AtomicInteger();
        android.webkit.WebChromeClient.FileChooserParams params=new android.webkit.WebChromeClient.FileChooserParams(){
            public int getMode(){return MODE_OPEN;}public String[] getAcceptTypes(){return new String[]{"text/plain"};}
            public boolean isCaptureEnabled(){return false;}public CharSequence getTitle(){return null;}
            public String getFilenameHint(){return null;}public Intent createIntent(){throw new AssertionError("never trust page-generated picker intent");}
        };
        try {
            main(()->{
                chooser.resume();chooser.start(document,value->{require(value==null,"canceled files are null");first.incrementAndGet();},params,()->true);
                require(chooser.busy(),"pending upload ownership");int old=chooser.nextCode()-1;
                chooser.cancelDocument(new Object());require(first.get()==0,"other document cannot consume request");
                chooser.cancelDocument(document);require(first.get()==1,"cancel completes exactly once");
                chooser.start(document,value->second.incrementAndGet(),params,()->true);
                chooser.complete(old,Activity.RESULT_CANCELED,null);require(chooser.busy() && second.get()==0,"old result cannot consume newer request");
                int current=chooser.nextCode()-1;
                chooser.complete(current,Activity.RESULT_OK,new Intent().setData(Uri.parse("file:///sdcard/private")));
                chooser.complete(current,Activity.RESULT_CANCELED,null);chooser.cancel();chooser.close();
                require(first.get()==1 && second.get()==1,"invalid URI and duplicate completion are consumed once");
            });
        } finally {main(chooser::close);test.removeMonitor(monitor);}
    }
}
