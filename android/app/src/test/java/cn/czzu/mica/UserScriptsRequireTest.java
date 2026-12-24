package cn.czzu.mica;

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

public class UserScriptsRequireTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static String runtime() {
        try (InputStream input = UserScriptsRequireTest.class.getClassLoader().getResourceAsStream("userscript-runtime.js")) {
            assertNotNull("userscript-runtime.js test resource missing", input);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception error) { throw new AssertionError(error); }
    }
    private static String source(String requireLines, String body) {
        return "// ==UserScript==\n// @name Require Test\n// @match https://example.com/*\n"
            + requireLines + "// ==/UserScript==\n" + body;
    }
    private static UserScripts.Require dep(String url, String body) {
        return new UserScripts.Require(url, UserScripts.sha256(body), body);
    }
    private UserScripts store() { return new UserScripts(temporary.getRoot(), runtime()); }
    private File file() { return new File(temporary.getRoot(), "userscripts.json"); }
    private String storedText() throws Exception { return new String(Files.readAllBytes(file().toPath()), StandardCharsets.UTF_8); }

    @Test public void requireMetadataAllowsOnlyPublicHttpsUrlsWithBoundedCount() {
        String url = "https://cdn.example.org/lib.js";
        UserScripts.Parsed parsed = UserScripts.parse(source("// @require " + url + "\n", "window.ok=1;"));
        assertEquals(List.of(url), parsed.requires);
        assertEquals(List.of(url), parsed.metadata().get("requires"));

        StringBuilder many = new StringBuilder();
        for (int i = 0; i < UserScripts.REQUIRE_LIMIT; i++)
            many.append("// @require https://cdn.example.org/lib").append(i).append(".js\n");
        assertEquals(UserScripts.REQUIRE_LIMIT,
            UserScripts.parse(source(many.toString(), "")).requires.size());
        many.append("// @require https://cdn.example.org/extra.js\n");
        assertThrows(IllegalArgumentException.class, () -> UserScripts.parse(source(many.toString(), "")));

        for (String bad : new String[] {
            "http://cdn.example.org/lib.js", "https://user:pw@cdn.example.org/lib.js",
            "https://cdn.example.org/lib.js#frag", "https://localhost/lib.js",
            "https://10.0.0.1/lib.js", "https://appassets.androidplatform.net/lib.js",
            "https://cdn.example.org/" + "a".repeat(1100), "https://cdn.example.org/a b.js",
        }) assertThrows(IllegalArgumentException.class, () -> UserScripts.parse(source("// @require " + bad + "\n", "")));
        assertThrows(IllegalArgumentException.class,
            () -> UserScripts.parse(source("// @require https://cdn.example.org/lib.js\n// @require https://cdn.example.org/lib.js\n", "")));
    }

    @Test public void requireBodyDecodingChecksUtf8SizeAndBlankContent() {
        assertEquals("let a=1;", UserScripts.decodeRequire("\ufefflet a=1;".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> UserScripts.decodeRequire(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> UserScripts.decodeRequire("   \n".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> UserScripts.decodeRequire(new byte[] {(byte) 0xff, (byte) 0xfe}));
        byte[] big = new byte[UserScripts.REQUIRE_BYTES + 1];
        java.util.Arrays.fill(big, (byte) 'a');
        assertThrows(IllegalArgumentException.class, () -> UserScripts.decodeRequire(big));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            UserScripts.sha256("abc"));
    }

    @Test public void installedRequiresAreVerifiedPrependedAndPersisted() throws Exception {
        String url = "https://cdn.example.org/helper.js";
        String body = "window.helper=42;\n";
        String main = "window.main=window.helper+1;";
        UserScripts.Parsed parsed = UserScripts.parse(source("// @require " + url + "\n", main));
        UserScripts scripts = store();
        scripts.install(parsed, List.of(dep(url, body)));
        assertEquals(List.of(url), scripts.snapshot().get(0).get("requires"));
        assertTrue(storedText().contains("\"sha256\""));
        assertFalse(storedText().contains("\"helper\"")); // helper body lives in stored requires, not summary

        scripts.setEnabled((String) scripts.snapshot().get(0).get("id"), true);
        String program = scripts.injection("https://example.com/demo", new java.util.LinkedHashMap<>());
        assertTrue(program.contains("window.helper=42;"));
        assertTrue(program.contains("window.main=window.helper+1;"));
        assertTrue(program.indexOf("window.helper=42;") < program.indexOf("window.main=window.helper+1;"));
        assertTrue(program.contains("\\n;\\n"));
        assertEquals(scripts.snapshot(), store().snapshot());

        assertThrows(IllegalArgumentException.class, () -> scripts.install(parsed));
        assertThrows(IllegalArgumentException.class, () -> scripts.install(parsed, List.of(dep("https://cdn.example.org/other.js", body))));
        assertThrows(IllegalArgumentException.class,
            () -> scripts.install(parsed, List.of(new UserScripts.Require(url, "0".repeat(64), body))));
    }

    @Test public void corruptedStoredRequiresFailClosedWithoutOverwriting() throws Exception {
        String url = "https://cdn.example.org/helper.js";
        String body = "window.helper=1;";
        String main = "window.main=1;";
        UserScripts.Parsed parsed = UserScripts.parse(source("// @require " + url + "\n", main));
        UserScripts scripts = store();
        String id = (String) scripts.install(parsed, List.of(dep(url, body))).get("id");
        String original = storedText();

        // A tampered dependency body must not be accepted on reload.
        Files.write(file().toPath(), original.replace(body, "window.helper=evil;").getBytes(StandardCharsets.UTF_8));
        UserScripts tampered = store();
        assertTrue(tampered.snapshot().isEmpty());
        assertTrue(storedText().contains("window.helper=evil;"));
        assertThrows(IllegalStateException.class, () -> tampered.install(parsed, List.of(dep(url, body))));

        // Missing or extra dependency entries are also rejected.
        Files.write(file().toPath(), original.replace("\"requires\":[", "\"requires_extra\":[").getBytes(StandardCharsets.UTF_8));
        assertTrue(store().snapshot().isEmpty());
        Files.write(file().toPath(), SafeHttp.JSON.toJson(List.of(Map.of(
            "id", java.util.UUID.randomUUID().toString(), "enabled", false, "source", source("// @require " + url + "\n", main))))
            .getBytes(StandardCharsets.UTF_8));
        assertTrue(store().snapshot().isEmpty());
    }
}
