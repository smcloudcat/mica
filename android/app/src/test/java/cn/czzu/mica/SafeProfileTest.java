package cn.czzu.mica;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.Test;
import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.util.Map;
import static org.junit.Assert.*;

public class SafeProfileTest {
    private static final String VALID = "proxies:\n  - name: demo\n    type: trojan\n    server: example.com\n    port: 443\n    password: dummy-test-only\n    sni: example.com\n";
    private void reject(String yaml) throws Exception { try { MicaProxy.parse(yaml,"test"); fail("Unsafe YAML was accepted"); } catch (IllegalArgumentException expected) {} }
    @Test public void acceptsNodesAndDropsExternalConfiguration() throws Exception {
        MicaProxy.Profile parsed = MicaProxy.parse(VALID + "tun: {enable: true}\nexternal-controller: 0.0.0.0:9090\nproxy-providers: {remote: {url: 'http://127.0.0.1/x'}}\n", "test");
        assertEquals(1,parsed.nodes.size()); assertEquals(Boolean.FALSE,parsed.nodes.get(0).get("skip-cert-verify"));
        assertFalse(parsed.nodes.get(0).containsKey("tun"));
    }
    @Test public void rejectsAliasesAnchorsAndDuplicateKeys() throws Exception {
        reject("proxies: &nodes []\ncopy: *nodes\n");
        reject(VALID.replace("password: dummy-test-only","password: x\n    password: y"));
    }
    @Test public void rejectsPrivateNodesAndCertificateBypass() throws Exception {
        reject(VALID.replace("example.com","127.0.0.1")); reject(VALID.replace("example.com","192.168.1.1"));
        reject(VALID + "    skip-cert-verify: true\n");
    }
    @Test public void rejectsOversizedAndUnsupportedNodes() throws Exception {
        reject("x".repeat(SafeHttp.PROFILE_LIMIT + 1)); reject(VALID.replace("trojan","direct"));
        reject("proxies: !!java.net.URL ['https://example.com']");
    }
    @Test public void mixedImportsExcludeInsecureTlsNodesWithoutEnablingThem() throws Exception {
        String mixed = VALID + "  - name: unsafe\n    type: trojan\n    server: other.example.com\n    port: 443\n    skip-cert-verify: true\n";
        MicaProxy.Profile imported = MicaProxy.parseImport(mixed,"test");
        assertEquals(1,imported.nodes.size()); assertEquals(1,imported.excludedUnsafeTls);
        assertEquals(Boolean.FALSE,imported.nodes.get(0).get("skip-cert-verify"));
        assertEquals(1,MicaProxy.parseImport(mixed.replace("skip-cert-verify: true","skip-cert-verify: 'true'"),"test").excludedUnsafeTls);
        assertThrows(IllegalArgumentException.class,() -> MicaProxy.parseImport(VALID + "    skip-cert-verify: true\n","test"));
        assertThrows(IllegalArgumentException.class,() -> MicaProxy.parseImport(VALID + "    skip-cert-verify: 'false'\n","test"));
        assertThrows(Exception.class,() -> MicaProxy.parseImport(mixed.replace("server: example.com","server: 127.0.0.1"),"test"));
    }
    @Test public void localNetworkPolicyCoversMappedAndReservedAddresses() throws Exception {
        for (String host : new String[]{"127.0.0.1","10.0.0.1","172.31.1.1","192.168.1.1","100.64.0.1","169.254.169.254","::1","fc00::1","::ffff:127.0.0.1","198.18.0.1","2001:db8::1"}) assertFalse(host,SafeHttp.isPublic(InetAddress.getByName(host)));
        assertTrue(SafeHttp.isPublic(InetAddress.getByName("8.8.8.8")));
    }
    @Test public void rejectsDangerousUrlsAndSanitizesFilenames() {
        for (String url : new String[]{"file:///sdcard/a","javascript:alert(1)","content://media/a","https://user:pass@example.com/"}) { try { SafeHttp.url(url,false); fail(url); } catch (IllegalArgumentException expected) {} }
        assertEquals("secret.txt",SafeHttp.filename("../../secret.txt"));
        assertEquals("some_name",SafeHttp.filename("some:name"));
    }
    private static String legacyUrl(String raw, boolean httpsOnly) {
        if (raw == null || raw.length() > 8192 || raw.matches("(?s).*\\p{Cntrl}.*")) throw new IllegalArgumentException();
        okhttp3.HttpUrl value = okhttp3.HttpUrl.parse(raw.trim());
        if (value == null || !(httpsOnly ? value.isHttps() : value.scheme().equals("http") || value.isHttps())
            || !value.username().isEmpty() || !value.password().isEmpty() || value.host().isEmpty()) throw new IllegalArgumentException();
        return value.toString();
    }
    @Test public void repeatedUrlValidationKeepsOriginalCharacterAndAuthorityRules() {
        java.util.List<String> corpus = new java.util.ArrayList<>(java.util.Arrays.asList(null, "", " ",
            " https://EXAMPLE.com/path?q=1#fragment ", "http://localhost:3007/login", "https://[::1]/", "https://example.com./",
            "https://user:password@example.com/", "https://user@example.com/", "https://example.com:65536/", "javascript:alert(1)",
            "file:///sdcard/path", "https://example.com/" + "x".repeat(8172), "https://example.com/" + "x".repeat(8173)));
        for (int c = 0; c <= 0x9f; c++) {
            corpus.add("https://example.com/a" + (char)c + "b"); corpus.add((char)c + "https://example.com/");
        }
        for (String special : new String[]{"\u00a0", "\u202e", "\u2067", "\ud83d\ude42", "\u4e2d\u6587"}) corpus.add("https://example.com/" + special);
        for (boolean httpsOnly : new boolean[]{false, true}) for (String raw : corpus) {
            String expected;
            try { expected = legacyUrl(raw, httpsOnly); }
            catch (IllegalArgumentException invalid) { assertThrows(String.valueOf(raw), IllegalArgumentException.class, () -> SafeHttp.url(raw, httpsOnly)); continue; }
            assertEquals(expected, SafeHttp.url(raw, httpsOnly).toString()); assertTrue(SafeHttp.webUrl(raw));
        }
    }
    @Test public void restoredTitleCleaningKeepsControlReplacementFallbackAndLimit() throws Exception {
        java.lang.reflect.Method clean = MainActivity.class.getDeclaredMethod("cleanTitle", String.class, String.class); clean.setAccessible(true);
        java.util.List<String> titles = new java.util.ArrayList<>(java.util.Arrays.asList(null, "", "  ", " Title ", "x".repeat(170), "\u4e2d\u6587\u202e\ud83d\ude42"));
        for (int c = 0; c <= 0x9f; c++) titles.add("a" + (char)c + "b");
        for (String url : new String[]{"https://example.com/path", "mica://newtab"}) for (String title : titles) {
            String expected = title;
            if (expected == null || expected.isBlank()) {
                try { expected = SafeHttp.url(url, false).host(); } catch (IllegalArgumentException invalid) { expected = "新标签页"; }
            }
            expected = expected.replaceAll("[\\p{Cntrl}]", " "); expected = expected.substring(0, Math.min(160, expected.length()));
            assertEquals(expected, clean.invoke(null, title, url));
        }
    }
    @Test public void comparesSemanticVersions() {
        String[] ordered = {"1.0.0-alpha","1.0.0-alpha.1","1.0.0-alpha.beta","1.0.0-beta","1.0.0-beta.2","1.0.0-beta.11","1.0.0-rc.1","1.0.0"};
        for (int i = 1; i < ordered.length; i++) { assertTrue(MainActivity.compareVersions(ordered[i-1],ordered[i]) < 0); assertTrue(MainActivity.compareVersions(ordered[i],ordered[i-1]) > 0); }
        assertEquals(0,MainActivity.compareVersions("v1.2.3","1.2.3")); assertTrue(MainActivity.compareVersions("v1.2.3","1.2.2") > 0);
        assertTrue(MainActivity.compareVersions("1.2.3-rc.10","1.2.3-rc.2") > 0);
        assertTrue(MainActivity.compareVersions("9007199254740993.0.0","9007199254740992.0.0") > 0);
        assertTrue(MainActivity.compareVersions("1.0.0-9007199254740993","1.0.0-9007199254740992") > 0);
        String max = "1".repeat(124) + ".0.0"; assertEquals(0,MainActivity.compareVersions(max,max));
    }
    @Test public void rejectsInvalidAndOversizedVersionsConsistently() {
        String[] invalid = {"","1.2","1.2.3.4","V1.2.3","01.2.3","1.02.3","1.2.03","1.2.3-","1.2.3-rc.","1.2.3-.rc","1.2.3-rc..1","1.2.3-01","1.2.3-rc.01","1.2.3+build.1","1.2.3-rc_1"," 1.2.3","1.2.3\n","1".repeat(125)+".0.0"};
        for (String value : invalid) {
            assertThrows(value,IllegalArgumentException.class,() -> MainActivity.compareVersions(value,"1.0.0"));
            assertThrows(value,IllegalArgumentException.class,() -> MainActivity.compareVersions("1.0.0",value));
            assertThrows(value,IllegalArgumentException.class,() -> MainActivity.parseReleaseUpdate(release(value,false),"1.0.0",false));
        }
        assertThrows(IllegalArgumentException.class,() -> MainActivity.compareVersions(null,"1.0.0"));
        assertThrows(IllegalArgumentException.class,() -> MainActivity.parseReleaseUpdate(release("v1.2.3",false),"1.0.0+build",false));
    }
    private static final String RELEASES = "https://github.com/smcloudcat/mica/releases";
    private static JsonObject release(String tag,boolean development) {
        JsonObject release = new JsonObject(); release.addProperty("tag_name",tag); release.addProperty("draft",false); release.addProperty("prerelease",false); release.addProperty("html_url",RELEASES+"/tag/"+tag); release.addProperty("body","Release notes are not an update status.");
        String base = tag.startsWith("v") ? tag.substring(1) : tag, name = "Mica-"+base+(development ? "-dev" : "")+"-Android-arm64.apk";
        JsonObject asset = new JsonObject(); asset.addProperty("name",name); asset.addProperty("size",123456); asset.addProperty("state","uploaded"); asset.addProperty("browser_download_url",RELEASES+"/download/"+tag+"/"+name);
        JsonArray assets = new JsonArray(); assets.add(asset); release.add("assets",assets); return release;
    }
    private static JsonObject firstAsset(JsonObject release) { return release.getAsJsonArray("assets").get(0).getAsJsonObject(); }
    private static void unavailable(JsonObject release,boolean development) {
        Map<String,Object> result = MainActivity.parseReleaseUpdate(release,"1.0.0"+(development ? "-dev" : ""),development);
        assertEquals(Boolean.FALSE,result.get("available")); assertNull(result.get("asset")); assertEquals("stable",result.get("channel")); assertEquals(RELEASES+"/tag/v1.2.3",result.get("url")); assertTrue(result.get("message").toString().contains("暂未提供有效"));
    }
    @Test public void acceptsOnlyCompleteOfficialAndroidRelease() {
        Map<String,Object> update = MainActivity.parseReleaseUpdate(release("v1.2.3",false),"1.2.2",false);
        assertEquals(Boolean.TRUE,update.get("available")); assertEquals("v1.2.3",update.get("version")); assertEquals("stable",update.get("channel")); assertEquals(RELEASES+"/tag/v1.2.3",update.get("url"));
        assertEquals("Release notes are not an update status.",update.get("notes")); assertFalse(update.get("message").equals(update.get("notes")));
        Map<?,?> asset = (Map<?,?>)update.get("asset"); assertEquals("Mica-1.2.3-Android-arm64.apk",asset.get("name")); assertEquals(123456L,asset.get("size")); assertEquals(RELEASES+"/download/v1.2.3/Mica-1.2.3-Android-arm64.apk",asset.get("url"));
        assertEquals(Boolean.TRUE,MainActivity.parseReleaseUpdate(release("1.2.3",false),"1.0.0",false).get("available"));
    }
    @Test public void requiresCorrespondingPlatformAndExactAssetNameAndVersion() {
        JsonObject missing = release("v1.2.3",false); missing.remove("assets"); unavailable(missing,false);
        missing.addProperty("assets","not-an-array"); unavailable(missing,false);
        missing.add("assets",new JsonArray()); unavailable(missing,false);
        String[] badNames = {"Mica-1.2.3-Windows-x64-Setup.exe","Mica-1.2.3-Android-x64.apk","Mica-1.2.2-Android-arm64.apk","Mica-v1.2.3-Android-arm64.apk","mica-1.2.3-Android-arm64.apk","prefix-Mica-1.2.3-Android-arm64.apk","Mica-1.2.3-Android-arm64.apk.exe"};
        for (String name : badNames) { JsonObject wrong = release("v1.2.3",false); firstAsset(wrong).addProperty("name",name); firstAsset(wrong).addProperty("browser_download_url",RELEASES+"/download/v1.2.3/"+name); unavailable(wrong,false); }
    }
    @Test public void keepsProductionAndDevelopmentPackagesIsolated() {
        unavailable(release("v1.2.3",false),true); unavailable(release("v1.2.3",true),false);
        Map<String,Object> dev = MainActivity.parseReleaseUpdate(release("v1.2.3",true),"1.2.2-dev",true);
        assertEquals(Boolean.TRUE,dev.get("available")); assertEquals("Mica-1.2.3-dev-Android-arm64.apk",((Map<?,?>)dev.get("asset")).get("name"));
        String message = dev.get("message").toString(); assertTrue(message.contains(".dev")); assertTrue(message.contains("同一调试签名无法保证")); assertTrue(message.contains("手动")); assertTrue(message.contains("生产包不会覆盖 .dev"));
        assertEquals(Boolean.FALSE,MainActivity.parseReleaseUpdate(release("v1.2.3",true),"1.2.3-dev",true).get("available"));
        assertEquals(Boolean.FALSE,MainActivity.parseReleaseUpdate(release("v1.2.3",true),"1.3.0-dev",true).get("available"));
        JsonObject both = release("v1.2.3",false); both.getAsJsonArray("assets").add(firstAsset(release("v1.2.3",true)));
        assertEquals(Boolean.TRUE,MainActivity.parseReleaseUpdate(both,"1.2.2-dev",true).get("available"));
        assertEquals(Boolean.TRUE,MainActivity.parseReleaseUpdate(both,"1.2.2",false).get("available"));
    }
    @Test public void olderOrEqualValidAssetsDoNotBecomeUpdates() {
        for (String current : new String[]{"1.2.3","v1.2.3","2.0.0"}) {
            Map<String,Object> update = MainActivity.parseReleaseUpdate(release("v1.2.3",false),current,false);
            assertEquals(Boolean.FALSE,update.get("available")); assertNotNull(update.get("asset")); assertTrue(update.get("message").toString().contains("当前已是最新"));
        }
        assertEquals(Boolean.TRUE,MainActivity.parseReleaseUpdate(release("v9007199254740993.0.0",false),"9007199254740992.0.0",false).get("available"));
    }
    @Test public void rejectsDraftPrereleaseAndMissingOrMistypedChannelFlags() {
        for (String flag : new String[]{"draft","prerelease"}) {
            JsonObject draft = release("v1.2.3",false); draft.addProperty(flag,true); assertThrows(IllegalArgumentException.class,() -> MainActivity.parseReleaseUpdate(draft,"1.0.0",false));
            draft.addProperty(flag,"false"); assertThrows(IllegalArgumentException.class,() -> MainActivity.parseReleaseUpdate(draft,"1.0.0",false));
            draft.remove(flag); assertThrows(IllegalArgumentException.class,() -> MainActivity.parseReleaseUpdate(draft,"1.0.0",false));
        }
        for (String tag : new String[]{"v1.2.3-rc.1","v1.2.3-dev","1.2.3-alpha"}) assertThrows(IllegalArgumentException.class,() -> MainActivity.parseReleaseUpdate(release(tag,false),"1.0.0",false));
        assertThrows(IllegalArgumentException.class,() -> MainActivity.parseReleaseUpdate(null,"1.0.0",false));
    }
    @Test public void rejectsNonofficialReleasePagesAndPseudoPrefixes() {
        String[] pages = {"https://example.com/smcloudcat/mica/releases/tag/v1.2.3","https://github.com.evil.test/smcloudcat/mica/releases/tag/v1.2.3","https://github.com@evil.test/smcloudcat/mica/releases/tag/v1.2.3","https://user@github.com/smcloudcat/mica/releases/tag/v1.2.3",RELEASES+"/tag/v1.2.4",RELEASES+"/tag/v1.2.3?from=api",RELEASES+"/tag/v1.2.3#notes",RELEASES+"/tag/v1.2.3/extra",RELEASES+"/tag/%761.2.3",RELEASES+"-fake/tag/v1.2.3","http://github.com/smcloudcat/mica/releases/tag/v1.2.3","https://github.com:443/smcloudcat/mica/releases/tag/v1.2.3"};
        for (String page : pages) { JsonObject wrong = release("v1.2.3",false); wrong.addProperty("html_url",page); assertThrows(page,IllegalArgumentException.class,() -> MainActivity.parseReleaseUpdate(wrong,"1.0.0",false)); }
    }
    @Test public void rejectsNonofficialDownloadUrlsOrDifferentTagAndFilename() {
        String path = "/smcloudcat/mica/releases/download/v1.2.3/Mica-1.2.3-Android-arm64.apk";
        String[] urls = {"https://example.com"+path,"https://github.com.evil.test"+path,"https://github.com@evil.test"+path,"https://user@github.com"+path,"https://github.com"+path+"?download=1","https://github.com"+path+"#fragment","https://github.com"+path+".fake",RELEASES+"/download/v1.2.4/Mica-1.2.3-Android-arm64.apk",RELEASES+"/download/v1.2.3/Mica-1.2.4-Android-arm64.apk",RELEASES+"-fake/download/v1.2.3/Mica-1.2.3-Android-arm64.apk","https://github.com:443"+path};
        for (String url : urls) { JsonObject wrong = release("v1.2.3",false); firstAsset(wrong).addProperty("browser_download_url",url); unavailable(wrong,false); }
    }
    @Test public void requiresUploadedPositiveIntegerSafeAssetSize() {
        for (String state : new String[]{"new","uploading","UPLOADED",""}) { JsonObject wrong = release("v1.2.3",false); firstAsset(wrong).addProperty("state",state); unavailable(wrong,false); }
        JsonObject missing = release("v1.2.3",false); firstAsset(missing).remove("state"); unavailable(missing,false);
        for (Number size : new Number[]{0,-1,0.5,Double.NaN,Double.POSITIVE_INFINITY,9007199254740992L,Long.MAX_VALUE}) { JsonObject wrong = release("v1.2.3",false); firstAsset(wrong).addProperty("size",size); unavailable(wrong,false); }
        missing = release("v1.2.3",false); firstAsset(missing).remove("size"); unavailable(missing,false);
        firstAsset(missing).addProperty("size","123456"); unavailable(missing,false);
    }
    @Test public void keepsNotesSeparateAndBounded() {
        JsonObject release = release("v1.2.3",false); release.addProperty("body","n".repeat(9000)); release.remove("assets");
        Map<String,Object> result = MainActivity.parseReleaseUpdate(release,"1.0.0",false); assertEquals(8000,result.get("notes").toString().length()); assertTrue(result.get("message").toString().contains("暂未提供有效")); assertFalse(result.get("message").equals(result.get("notes")));
    }
    @Test public void treatsOnlyTypedHttp404AsNoPublicRelease() throws Exception {
        SafeHttp.HttpStatusException missing = new SafeHttp.HttpStatusException(404); assertTrue(missing instanceof IOException); assertEquals(404,missing.status);
        Map<String,Object> result = MainActivity.updateFailure(missing,false); assertEquals(Boolean.FALSE,result.get("available")); assertEquals("stable",result.get("channel")); assertEquals(RELEASES,result.get("url")); assertEquals("",result.get("notes")); assertTrue(result.get("message").toString().contains("暂无公开正式版本"));
        assertTrue(MainActivity.updateFailure(missing,true).get("message").toString().contains("同一调试签名无法保证"));
        for (IOException error : new IOException[]{new IOException("contains 404 but not an HTTP response"),new SafeHttp.HttpStatusException(403),new SafeHttp.HttpStatusException(429),new SafeHttp.HttpStatusException(500),new SocketTimeoutException("timeout 404")}) {
            IOException thrown = assertThrows(IOException.class,() -> MainActivity.updateFailure(error,false)); assertSame(error,thrown);
        }
    }
}
