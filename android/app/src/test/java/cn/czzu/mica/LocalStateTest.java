package cn.czzu.mica;

import android.content.SharedPreferences;
import com.google.gson.JsonArray;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.Test;
import static org.junit.Assert.*;

public class LocalStateTest {
    private static final SecretKey KEY = new SecretKeySpec(new byte[32], "AES");
    private static final String ACCOUNT = "[{\"id\":\"local-test-account\",\"url\":\"https://example.com/login\",\"label\":\"Example\",\"username\":\"user\",\"password\":\"synthetic-secret\",\"updated\":42}]";
    private static String encrypted(String plain) throws Exception {
        return CredentialVault.encrypt(plain.getBytes(StandardCharsets.UTF_8), KEY);
    }
    private static SharedPreferences prefs(Map<String,String> values, AtomicInteger writes) {
        return (SharedPreferences)Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(), new Class<?>[]{SharedPreferences.class}, (owner, method, args) -> {
            if (method.getName().equals("getString")) return values.getOrDefault((String)args[0], (String)args[1]);
            if (method.getName().equals("edit")) { writes.incrementAndGet(); throw new AssertionError("Startup reads must not write"); }
            throw new AssertionError("Unexpected preference access: " + method.getName());
        });
    }
    @Test public void restoresCompleteOrderedDataAndEncryptedSecretsWithoutWriting() throws Exception {
        Map<String,String> values = new LinkedHashMap<>();
        values.put("bookmarks", "[{\"url\":\"https://b.example/\",\"title\":\"B\",\"time\":2,\"folder\":\"Work\"},{\"url\":\"https://a.example/\",\"title\":\"A\",\"time\":1}]");
        values.put("history", "[{\"url\":\"https://example.com/\",\"title\":\"Visit\",\"time\":3,\"visits\":7}]");
        values.put("searchQueries", "[{\"text\":\"query\",\"time\":4}]");
        values.put("credentialVault", encrypted(ACCOUNT));
        values.put("translationConfig", encrypted("{\"provider\":\"ai\",\"endpoint\":\"https://api.example.com/v1/chat/completions\",\"model\":\"test\",\"apiKey\":\"synthetic-key\",\"autoTranslate\":true}"));
        Map<String,String> before = new LinkedHashMap<>(values); AtomicInteger writes = new AtomicInteger();
        LocalState state = LocalState.read(prefs(values, writes), () -> KEY);
        assertEquals(List.of("https://b.example/", "https://a.example/"), state.bookmarks.stream().map(row -> row.get("url")).toList());
        assertEquals("Work", state.bookmarks.get(0).get("folder"));
        assertEquals(7L, ((Number)state.history.get(0).get("visits")).longValue());
        assertEquals("query", state.searchQueries.get(0).get("text"));
        assertEquals("synthetic-secret", state.credentials.get(0).get("password"));
        assertSame(KEY, state.vaultKey); assertFalse(state.credentialsLocked);
        assertEquals("synthetic-key", state.translationConfig.apiKey); assertTrue(state.translationConfig.autoTranslate);
        assertFalse(state.translationConfigLocked); assertEquals(before, values); assertEquals(0, writes.get());
    }
    @Test public void publicRecordParsingPreservesLegacyLimitsValidationAndPartialRecovery() {
        String raw = "[null,{},7,{\"url\":\"file:///invalid\",\"time\":1},{\"url\":\"https://a.example/\",\"time\":3,\"title\":\"A\\u0000B\",\"visits\":9},{\"url\":\"https://b.example/\",\"time\":2},{\"url\":\"https://c.example/\",\"time\":1}]";
        List<Map<String,Object>> rows = new ArrayList<>();
        LocalState.readRecords("history", raw, rows, 2);
        assertEquals(2, rows.size()); assertEquals("A B", rows.get(0).get("title"));
        assertEquals(9L, ((Number)rows.get(0).get("visits")).longValue());
        assertEquals("https://b.example/", rows.get(1).get("url"));
        for (String bad : new String[]{"invalid", "{}", "null"}) {
            List<Map<String,Object>> empty = new ArrayList<>(); LocalState.readRecords("bookmarks", bad, empty, 2); assertTrue(empty.isEmpty());
        }
    }
    @Test public void corruptVaultStaysLockedAndDoesNotSuppressOtherRestoredData() throws Exception {
        for (String bad : new String[]{"invalid", encrypted("null"), encrypted("{}")}) {
            AtomicInteger writes = new AtomicInteger();
            LocalState state = LocalState.read(prefs(Map.of("credentialVault", bad, "translationConfig", encrypted("{\"target\":\"en\"}"),
                "searchQueries", "[{\"text\":\"retained\",\"time\":1}]"), writes), () -> KEY);
            assertTrue(state.credentialsLocked); assertTrue(state.credentials.isEmpty());
            assertEquals("retained", state.searchQueries.get(0).get("text"));
            assertEquals("en", state.translationConfig.target); assertFalse(state.translationConfigLocked); assertEquals(0, writes.get());
        }
    }
    @Test public void invalidTranslationLocksOnlyItsConfigurationAndNeverWritesDefaults() throws Exception {
        AtomicInteger writes = new AtomicInteger();
        LocalState state = LocalState.read(prefs(Map.of("credentialVault", encrypted(ACCOUNT), "translationConfig", "invalid"), writes), () -> KEY);
        assertFalse(state.credentialsLocked); assertEquals(1, state.credentials.size());
        assertTrue(state.translationConfigLocked); assertEquals("google", state.translationConfig.provider); assertEquals(0, writes.get());
    }
    @Test public void unavailableKeyLocksEvenAnEmptyVaultWithoutCreatingPlaintextStorage() {
        AtomicInteger writes = new AtomicInteger();
        LocalState state = LocalState.read(prefs(Map.of(), writes), () -> null);
        assertNull(state.vaultKey); assertTrue(state.credentialsLocked); assertTrue(state.credentials.isEmpty()); assertEquals(0, writes.get());
    }
    @Test public void pendingReadPublishesOnlyCompleteResultsFromItsWorker() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicReference<Thread> worker = new AtomicReference<>(); AtomicInteger writes = new AtomicInteger();
        SharedPreferences preferences = prefs(Map.of("credentialVault", encrypted(ACCOUNT)), writes);
        FutureTask<LocalState> pending = new FutureTask<>(() -> {
            worker.set(Thread.currentThread()); entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("Test barrier");
            return LocalState.read(preferences, () -> KEY);
        });
        Thread thread = new Thread(pending, "local-state-test"); thread.start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS)); assertFalse(pending.isDone()); assertNotSame(Thread.currentThread(), worker.get());
            release.countDown(); LocalState state = LocalState.await(pending);
            assertEquals("synthetic-secret", state.credentials.get(0).get("password")); assertFalse(state.credentialsLocked); assertEquals(0, writes.get());
        } finally { release.countDown(); thread.join(5000); }
        assertFalse(thread.isAlive());
    }
    @Test public void failedOrCancelledReadCannotBeMistakenForAnEmptyUsableLibrary() {
        FutureTask<LocalState> failed = new FutureTask<>(() -> { throw new IllegalStateException("fixture storage failure"); }); failed.run();
        ActionErrors.Failure failure = assertThrows(ActionErrors.Failure.class, () -> LocalState.await(failed));
        assertEquals(ActionErrors.Code.BRIDGE_UNAVAILABLE, failure.code); assertNotNull(failure.getCause());
        FutureTask<LocalState> cancelled = new FutureTask<>(() -> LocalState.read(prefs(Map.of(), new AtomicInteger()), () -> KEY));
        assertTrue(cancelled.cancel(true));
        assertEquals(ActionErrors.Code.BRIDGE_UNAVAILABLE, assertThrows(ActionErrors.Failure.class, () -> LocalState.await(cancelled)).code);
    }
    @Test public void interruptedWaitRestoresInterruptFlagAndNeverReturnsPartialData() {
        FutureTask<LocalState> pending = new FutureTask<>(() -> LocalState.read(prefs(Map.of(), new AtomicInteger()), () -> KEY));
        Thread.currentThread().interrupt();
        try {
            assertEquals(ActionErrors.Code.BRIDGE_UNAVAILABLE, assertThrows(ActionErrors.Failure.class, () -> LocalState.await(pending)).code);
            assertTrue(Thread.currentThread().isInterrupted()); assertFalse(pending.isDone());
        } finally { Thread.interrupted(); pending.cancel(true); }
    }
}
