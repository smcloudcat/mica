package cn.czzu.mica;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ProxyResumeTest {
    @Rule public final TemporaryFolder files = new TemporaryFolder();
    private final String id = "0f8292cb-ff6e-444d-99a8-13f103248f12";
    private File record() { return new File(files.getRoot(), "proxy-resume.json"); }
    private void write(String text) throws Exception { Files.write(record().toPath(), text.getBytes(StandardCharsets.UTF_8)); }
    private MicaProxy.Profile profile() {
        MicaProxy.Profile profile = new MicaProxy.Profile(); profile.id = id;
        profile.nodes.add(Map.of("name","First", "password","private-fixture"));
        profile.nodes.add(Map.of("name","Second")); profile.selected = "First";
        return profile;
    }
    @Test public void successfulTargetIsExactAcrossTwoColdReadsAndContainsNoCredentials() throws Exception {
        ProxyResume store = new ProxyResume(files.getRoot());
        assertFalse(store.read(null).requested);
        store.connected(id, "Second");
        MicaProxy.Profile profile = profile();
        for (int i = 0; i < 2; i++) {
            ProxyResume.Intent saved = new ProxyResume(files.getRoot()).read(null);
            assertTrue(saved.requested); assertFalse(saved.legacy);
            ProxyResume.Target target = saved.target(List.of(profile));
            assertSame(profile, target.profile); assertEquals("Second", target.node);
        }
        String text = new String(Files.readAllBytes(record().toPath()), StandardCharsets.UTF_8);
        assertFalse(text.contains("password") || text.contains("private-fixture") || text.contains("First"));
        assertEquals(4, SafeHttp.JSON.fromJson(text, com.google.gson.JsonObject.class).size());
    }
    @Test public void explicitOffWinsOverLegacyMarkerAndHasNoTarget() throws Exception {
        ProxyResume store = new ProxyResume(files.getRoot()); store.connected(id, "Second"); store.disconnected();
        ProxyResume.Intent saved = store.read(id);
        assertFalse(saved.requested || saved.legacy); assertNull(saved.target(List.of(profile())));
        assertNull(saved.profileId); assertNull(saved.node);
    }
    @Test public void invalidAndOversizedRecordsRequestProtectionWithoutAnyFallback() throws Exception {
        ProxyResume store = new ProxyResume(files.getRoot());
        for (String value : List.of("", "null", "{", "{}", "[]", "{\"version\":2,\"enabled\":true}",
                "{\"version\":\"1\",\"enabled\":true}", "{\"version\":1,\"enabled\":\"false\"}",
                "{\"version\":1,\"enabled\":true,\"profileId\":\""+id+"\",\"node\":\"\"}",
                "x".repeat(ProxyResume.MAX_BYTES + 1))) {
            write(value); ProxyResume.Intent saved = store.read(id);
            assertTrue(saved.requested); assertNull(saved.target(List.of(profile())));
        }
    }
    @Test public void missingProfileOrNodeNeverUsesCurrentSelection() throws Exception {
        ProxyResume store = new ProxyResume(files.getRoot()); store.connected(id, "Missing");
        assertNull(store.read(id).target(List.of(profile())));
        store.connected(id, "Second"); assertNull(store.read(id).target(List.of()));
        MicaProxy.Profile other = profile(); other.id = "a".repeat(36);
        assertNull(store.read(id).target(List.of(other)));
    }
    @Test public void onlyAbsentRecordCanMigrateAnExactValidLegacySelection() throws Exception {
        ProxyResume store = new ProxyResume(files.getRoot()); MicaProxy.Profile profile = profile(); profile.selected = "Second";
        assertEquals("Second", store.read(id).target(List.of(profile)).node);
        profile.selected = null; assertNull(store.read(id).target(List.of(profile)));
        profile.selected = "Missing"; assertNull(store.read(id).target(List.of(profile)));
        assertFalse(store.read(null).requested);
        write("broken"); profile.selected = "First";
        assertNull(store.read(id).target(List.of(profile)));
    }
    @Test public void failedWritesAndInvalidTargetsDoNotOverwriteLastSuccess() throws Exception {
        ProxyResume store = new ProxyResume(files.getRoot()); store.connected(id, "Second");
        byte[] before = Files.readAllBytes(record().toPath());
        assertThrows(java.io.IOException.class, () -> store.connected(id, "bad\nnode"));
        assertThrows(java.io.IOException.class, () -> store.connected("../private", "First"));
        assertArrayEquals(before, Files.readAllBytes(record().toPath()));
        assertThrows(java.io.IOException.class, () -> new ProxyResume(files.newFile("not-directory")).disconnected());
    }
    @Test public void directoryRecordFailsClosedAndResumeWithoutMarkerBlocksBeforePageRestore() throws Exception {
        assertTrue(record().mkdir()); ProxyResume.Intent saved = new ProxyResume(files.getRoot()).read(null);
        assertTrue(saved.requested); assertNull(saved.target(List.of(profile())));
        NetworkGuard guard = new NetworkGuard(files.getRoot(), Map.of("proxyKillSwitch",false), saved.requested);
        assertTrue(guard.blocked()); assertFalse(guard.armed() || guard.killSwitch());
    }
}
