package cn.czzu.mica;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class UserScriptsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final String ID = "ba68e6b1-aa68-48c0-965c-8ab151b34d9c";
    private static String runtime() {
        try (InputStream input = UserScriptsTest.class.getClassLoader().getResourceAsStream("userscript-runtime.js")) {
            assertNotNull("userscript-runtime.js test resource missing", input);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception error) { throw new AssertionError(error); }
    }
    private static String source(String metadata, String body) {
        return "// ==UserScript==\n// @name Test\n// @match https://example.com/*\n" + metadata + "// ==/UserScript==\n" + body;
    }
    private static String valid() { return source("","document.documentElement.dataset.micaTest='yes';"); }
    private static void reject(String text) { assertThrows(IllegalArgumentException.class,() -> UserScripts.parse(text)); }
    private UserScripts store() { return new UserScripts(temporary.getRoot(), runtime()); }
    private File file() { return new File(temporary.getRoot(),"userscripts.json"); }
    private void rawStore(String text) throws Exception { Files.write(file().toPath(),text.getBytes(StandardCharsets.UTF_8)); }
    private String storedText() throws Exception { return new String(Files.readAllBytes(file().toPath()),StandardCharsets.UTF_8); }
    private static String stored(String id, boolean enabled, String text) {
        return SafeHttp.JSON.toJson(List.of(Map.of("id",id,"enabled",enabled,"source",text)));
    }

    @Test public void parsesOnlySupportedMetadataAndDoesNotExposeSource() {
        String text = "\ufeff\n \t// ==UserScript==\r\n// @name 示例\r// @version 2.0\n// @description description\n// @namespace https://example.org/\n// @match *://*.example.com/path*?q=*\n// @exclude-match https://example.com/private/*\n// @grant none\n// @run-at document-idle\n// @noframes\n//\n\n// ==/UserScript==\nreturn 1;";
        UserScripts.Parsed parsed = UserScripts.parse(text);
        assertEquals("示例",parsed.name); assertEquals("2.0",parsed.version); assertEquals(text,parsed.source);
        assertEquals("document-idle",parsed.runAt); assertEquals(1,parsed.excludeMatches.size());
        Map<String,Object> metadata = parsed.metadata(); assertEquals(7,metadata.size());
        assertFalse(metadata.containsKey("source")); assertFalse(metadata.containsKey("id")); assertFalse(metadata.containsKey("enabled"));
        assertTrue(((List<?>) metadata.get("grants")).isEmpty());
        UserScripts.Parsed defaults = UserScripts.parse(valid()); assertEquals("1.0",defaults.version); assertEquals("",defaults.description);
        assertEquals("document-end",defaults.runAt); assertTrue(defaults.grants.isEmpty());
    }
    @Test public void rejectsMissingMalformedOrLateMetadata() {
        for (String text : new String[]{"", "console.log(1);\n" + valid(), valid().replace("// ==UserScript==","/* ==UserScript== */"),
            valid().replace("// ==/UserScript==","// ==/UserScript== extra"), valid().replace("// @name Test\n",""),
            valid().replace("// @match https://example.com/*\n",""), valid().replace("// @name Test","// @name"),
            valid().replace("// @name Test","// random comment"), source("let executable=1;\n",""),
            source("// @1bad value\n",""), " \ufeff" + valid(), source("// @description \ufeffhidden\n","")}) reject(text);
        reject(null);
    }
    @Test public void rejectsUnsupportedPermissionsAndUnknownMetadata() {
        for (String directive : new String[]{"require https://example.com/library.js", "resource icon https://example.com/icon.png", "connect *",
            "updateURL https://example.com/update", "downloadURL https://example.com/script", "include *", "exclude *", "author A", "license MIT",
            "homepageURL https://example.com/", "grant GM_xmlhttpRequest", "grant GM_notification", "grant", "run-at", "run-at DOMContentLoaded", "noframes true", "Name Upper"})
            reject(source("// @" + directive + "\n",""));
        reject(source("// @grant none\n// @grant GM_addStyle\n",""));
        reject(source("// @grant GM_addStyle\n// @grant GM_addStyle\n",""));
        UserScripts.Parsed enhanced = UserScripts.parse(source("// @grant GM_addStyle\n// @grant GM_getValue\n// @run-at document-start\n",""));
        assertEquals("document-start",enhanced.runAt); assertEquals(List.of("GM_addStyle","GM_getValue"),enhanced.grants);
    }
    @Test public void rejectsDuplicateSingletonsAndTextSpoofing() {
        for (String directive : new String[]{"name Test", "version 1", "description", "namespace", "grant none", "run-at document-end", "noframes"}) {
            String line = "// @" + directive + "\n";
            reject(source(directive.startsWith("name ") ? line : line + line,""));
        }
        for (String bad : new String[]{"a\u0000b","a\tb","a\u007fb","a\u0085b","a\u202eb","a\u2066b"}) reject(source("// @description " + bad + "\n",""));
        reject(source("// @description \ud800\n","")); reject(valid() + "\udc00");
    }
    @Test public void metadataFieldLengthsUseBoundedUtf16Characters() {
        UserScripts.parse(valid().replace("@name Test","@name " + "名".repeat(120)));
        reject(valid().replace("@name Test","@name " + "n".repeat(121)));
        for (Object[] field : new Object[][]{{"version",64},{"description",500},{"namespace",200}}) {
            String key = (String) field[0]; int limit = (Integer) field[1];
            UserScripts.parse(source("// @" + key + " " + "x".repeat(limit) + "\n",""));
            reject(source("// @" + key + " " + "x".repeat(limit + 1) + "\n",""));
        }
        reject(source("// @version \n",""));
    }
    @Test public void sourceAndHeaderLimitsMeasureUtf8NotCharacterCount() {
        String prefix = source("",""); int room = UserScripts.SOURCE_LIMIT - UserScripts.utf8Size(prefix);
        UserScripts.parse(prefix + "x".repeat(room)); reject(prefix + "x".repeat(room + 1));
        reject(prefix + "名".repeat(room / 3 + 1));
        int headerEnd = prefix.indexOf("// ==/UserScript==") + "// ==/UserScript==".length();
        String exact = " ".repeat(UserScripts.METADATA_LIMIT - headerEnd) + prefix;
        UserScripts.parse(exact); reject(" " + exact); reject("\ufeff" + exact);
        assertEquals(4,UserScripts.utf8Size("\ud83d\ude00"));
    }
    @Test public void patternCountAndLengthAreBounded() {
        String line = "// @match https://example.com/*\n", exclude = "// @exclude-match http://example.com/*\n";
        UserScripts.parse(source(line.repeat(63) + exclude.repeat(64),""));
        reject(source(line.repeat(64),"")); reject(source(exclude.repeat(65),""));
        String base = "https://example.com/";
        UserScripts.parse(source("// @match " + base + "x".repeat(UserScripts.PATTERN_LENGTH - base.length()) + "\n",""));
        reject(source("// @match " + base + "x".repeat(UserScripts.PATTERN_LENGTH + 1 - base.length()) + "\n",""));
    }
    @Test public void rejectsMalformedSchemesHostsAndPaths() {
        for (String pattern : new String[]{"<all_urls>","file://*/*","ftp://example.com/*","HTTP://example.com/*","https://example.com",
            "https://localhost/*","https://*.localhost/*","https://*example.com/*","https://a..example.com/*","https://example.com./*",
            "https://-bad.example.com/*","https://bad-.example.com/*","https://a_b.example.com/*","https://例子.example/*",
            "https://example.com:443/*","https://user@example.com/*","https://[2001:4860::1]/*","https://example.com/#*",
            "https://example.com/a b","https://example.com/a\\b","https://example.com/a\u202eb","https://" + "a".repeat(64) + ".example/*"})
            reject(valid().replace("https://example.com/*",pattern));
    }
    @Test public void matcherIncludesSubdomainRootAndExcludesPrivatePath() {
        UserScripts.Parsed parsed = UserScripts.parse(valid().replace("https://example.com/*","*://*.Example.COM/*")
            .replace("// ==/UserScript==","// @exclude-match https://*.example.com/private*\n// ==/UserScript=="));
        for (String url : new String[]{"https://example.com/","http://a.b.example.com/x?q=1","https://EXAMPLE.COM:8443/a#ignored"}) assertTrue(url,parsed.matches(url));
        for (String url : new String[]{"https://evil-example.com/","https://example.com.evil.org/","https://a.example.com/private?q=1","https://example.com/private"}) assertFalse(url,parsed.matches(url));
    }
    @Test public void pathsMatchQueriesButNotFragmentsAndOnlyStarIsSpecial() {
        UserScripts.Parsed parsed = UserScripts.parse(valid().replace("https://example.com/*","https://example.com/path?x=[a](b){c}.$^|+*"));
        assertTrue(parsed.matches("https://example.com/path?x=[a](b){c}.$^|+last#fragment"));
        assertFalse(parsed.matches("https://example.com/path?x=abcc"));
        UserScripts.Parsed fragment = UserScripts.parse(valid().replace("https://example.com/*","https://example.com/path"));
        assertTrue(fragment.matches("https://example.com/path#ignored")); assertFalse(fragment.matches("https://example.com/path?q=1"));
    }
    @Test public void globIsBoundedWithoutRegexSpecialMeaning() {
        assertTrue(UserScripts.glob("/a*b*c","/axxbxxc")); assertTrue(UserScripts.glob("/**a**","/a"));
        assertTrue(UserScripts.glob("/[a](b)?+.$^|","/[a](b)?+.$^|")); assertFalse(UserScripts.glob("/[a]","/a"));
        assertFalse(UserScripts.glob("*a".repeat(240) + "z","a".repeat(8192))); assertFalse(UserScripts.glob("/a","/ab"));
    }
    @Test public void injectionTargetsExcludePrivilegedLocalAndReservedDestinations() {
        for (String url : new String[]{"https://example.com/","http://8.8.8.8/","https://[2606:4700:4700::1111]/"}) assertNotNull(url,UserScripts.safeTarget(url));
        for (String url : new String[]{"mica://newtab","file:///test","content://media/test","about:blank","javascript:alert(1)",
            "https://user:pass@example.com/","https://@example.com/","https://localhost/","https://a.localhost/","https://host.local/",
            "https://example.internal/","https://example.home/","https://example.lan/","https://example.localdomain/",
            "https://appassets.androidplatform.net/assets/web/index.html","https://a.appassets.androidplatform.net/",
            "http://127.0.0.1/","http://10.0.0.1/","http://172.16.0.1/","http://192.168.1.1/","http://100.64.0.1/",
            "http://169.254.169.254/","http://198.18.0.1/","http://192.0.2.1/","http://198.51.100.1/","http://203.0.113.1/",
            "http://0.0.0.0/","http://224.0.0.1/","http://[::1]/","http://[fc00::1]/","http://[::ffff:127.0.0.1]/","http://[2001:db8::1]/",
            "https://example.com/a b","https://example.com\\@evil.test/"," https://example.com/"}) assertNull(url,UserScripts.safeTarget(url));
    }
    @Test public void installedScriptsUseRandomIdsAndStayDisabledWithSourcePrivate() throws Exception {
        UserScripts scripts = store(); Map<String,Object> installed = scripts.install(UserScripts.parse(valid()));
        String id = (String) installed.get("id"); assertTrue(UserScripts.validId(id)); assertEquals(Boolean.FALSE,installed.get("enabled"));
        assertFalse(installed.containsKey("source")); assertEquals(9,installed.size()); assertEquals("",scripts.injection("https://example.com/", new java.util.LinkedHashMap<>()));
        assertTrue(file().isFile()); assertTrue(storedText().contains("source"));
        assertEquals(scripts.snapshot(),store().snapshot());
    }
    @Test public void toggleAndRemovalPersistAndNeverExposeCodeInSnapshot() throws Exception {
        UserScripts scripts = store(); String id = (String) scripts.install(UserScripts.parse(valid())).get("id");
        scripts.setEnabled(id,true); assertEquals(Boolean.TRUE,store().snapshot().get(0).get("enabled"));
        assertFalse(scripts.injection("https://example.com/", new java.util.LinkedHashMap<>()).isEmpty()); assertEquals("",scripts.injection("https://example.org/", new java.util.LinkedHashMap<>()));
        scripts.setEnabled(id,false); assertEquals(Boolean.FALSE,store().snapshot().get(0).get("enabled"));
        scripts.remove(id); assertTrue(store().snapshot().isEmpty());
        assertThrows(IllegalArgumentException.class,() -> scripts.remove(id)); assertThrows(IllegalArgumentException.class,() -> scripts.setEnabled("../other",true));
    }
    @Test public void runnerGuardsTopActualUrlCompleteDocumentAndOncePerId() throws Exception {
        UserScripts scripts = store(); String text = valid() + "\n});globalThis.escapeAttempt=1;//\n\u2028";
        String id = (String) scripts.install(UserScripts.parse(text)).get("id"); scripts.setEnabled(id,true);
        String program = scripts.injection("https://example.com/?x=1#current", new java.util.LinkedHashMap<>());
        assertTrue(program.contains("window.top!==window.self")); assertTrue(program.contains("https://example.com/?x=1#current"));
        assertTrue(program.contains("document.readyState!=='complete'")); assertTrue(program.contains("__mica_userscript_")); assertTrue(program.contains(id));
        assertTrue(program.contains("Object.defineProperty(document")); assertTrue(program.contains("new Function("));
        assertTrue(program.contains("\\n});globalThis.escapeAttempt")); assertTrue(program.contains("\\u2028"));
        assertFalse(program.contains("evaluateJavascript")); assertFalse(program.contains("MicaAndroid"));
        assertTrue(program.contains("\"grants\":[]"));
        for (String url : new String[]{"https://appassets.androidplatform.net/","http://127.0.0.1/","about:blank"}) assertEquals("",scripts.injection(url, new java.util.LinkedHashMap<>()));
    }
    @Test public void enforcesFiftyScriptsWithoutPartiallyChangingStore() throws Exception {
        UserScripts scripts = store(); for (int i = 0; i < UserScripts.SCRIPT_LIMIT; i++) scripts.install(UserScripts.parse(valid()));
        String before = storedText();
        assertThrows(IllegalStateException.class,() -> scripts.install(UserScripts.parse(valid())));
        assertEquals(50,scripts.snapshot().size()); assertEquals(before,storedText());
    }
    @Test public void failsClosedOnMalformedStoreWithoutDeletingOrOverwritingIt() throws Exception {
        for (String raw : new String[]{"{", "null", "{}", "[{}]", stored(ID,true,"bad"), stored("../invalid",false,valid()),
            stored(ID.toUpperCase(),false,valid()), stored(ID.replace("-4","-1"),false,valid()),
            "[{\"id\":\"" + ID + "\",\"enabled\":\"true\",\"source\":" + SafeHttp.JSON.toJson(valid()) + "}]",
            "[{\"id\":\"" + ID + "\",\"id\":\"" + ID + "\",\"enabled\":false,\"source\":" + SafeHttp.JSON.toJson(valid()) + "}]",
            stored(ID,false,valid()).replace("}]","},{\"id\":\"" + ID + "\",\"enabled\":false,\"source\":" + SafeHttp.JSON.toJson(valid()) + "}]")}) {
            rawStore(raw); UserScripts scripts = store(); assertTrue(raw,scripts.loadFailed()); assertTrue(scripts.snapshot().isEmpty());
            assertThrows(IllegalStateException.class,() -> scripts.install(UserScripts.parse(valid())));
            assertEquals(raw,storedText());
        }
    }
    @Test public void rejectsInvalidUtf8UnknownStoredKeysAndOversizedDiskFile() throws Exception {
        Files.write(file().toPath(),new byte[]{(byte)0xc3,0x28}); assertTrue(store().loadFailed());
        rawStore(stored(ID,false,valid()).replace("}]",",\"privilege\":true}]")); assertTrue(store().loadFailed());
        try (java.io.RandomAccessFile large = new java.io.RandomAccessFile(file(),"rw")) { large.setLength(UserScripts.STORAGE_LIMIT + 1L); }
        assertTrue(store().loadFailed()); assertEquals(UserScripts.STORAGE_LIMIT + 1L,file().length());
    }
    @Test public void jsonEscapingCannotBypassSerializedStorageLimit() throws Exception {
        UserScripts scripts = store(); String prefix = source("","");
        String large = prefix + "\u0001".repeat(UserScripts.SOURCE_LIMIT - UserScripts.utf8Size(prefix));
        UserScripts.Parsed parsed = UserScripts.parse(large); int accepted = 0;
        for (int i = 0; i < UserScripts.SCRIPT_LIMIT; i++) {
            try { scripts.install(parsed); accepted++; }
            catch (IllegalStateException expected) { break; }
        }
        assertTrue(accepted > 0 && accepted < UserScripts.SCRIPT_LIMIT); assertTrue(file().length() <= UserScripts.STORAGE_LIMIT);
        assertEquals(accepted,store().snapshot().size()); assertFalse(store().loadFailed());
    }
    @Test public void validatesEveryStoredEntryAndStrictJsonTokens() throws Exception {
        JsonArray entries = new JsonArray();
        for (int i = 0; i <= UserScripts.SCRIPT_LIMIT; i++) { JsonObject entry = new JsonObject(); entry.addProperty("id",java.util.UUID.randomUUID().toString()); entry.addProperty("enabled",false); entry.addProperty("source",valid()); entries.add(entry); }
        rawStore(entries.toString()); assertTrue(store().loadFailed());
        for (String raw : new String[]{stored(ID,false,valid()) + "[]", "[/*comment*/]", "[{id:1}]", "[1]"}) { rawStore(raw); assertTrue(store().loadFailed()); }
    }
}
