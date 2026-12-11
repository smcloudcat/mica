package com.mica.browser.plugin;

import org.junit.Test;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

public final class PluginDocumentTokensTest {
    @Test public void navigationRevokesOldTokenAndNewDocumentCanUseStorage() {
        PluginDocumentTokens tokens = new PluginDocumentTokens();
        assertEquals("", tokens.issue("plugin"));
        tokens.begin("https://example.test/a");
        long first = tokens.document("https://example.test/a");
        String old = tokens.issue("plugin", first);
        assertEquals(64, old.length());
        assertEquals(old, tokens.issue("plugin", first)); // start and finish share one token
        assertEquals("plugin", tokens.use(old, "denied", id -> id));
        tokens.begin("https://example.test/a"); // same-URL reload is still a boundary
        assertEquals("denied", tokens.use(old, "denied", id -> id));
        assertEquals("", tokens.issue("plugin", first));
        String current = tokens.issue("plugin");
        assertNotEquals(old, current);
        assertEquals("plugin", tokens.use(current, "denied", id -> id));
    }

    @Test public void nonHttpNavigationAndRendererRevocationFailClosed() {
        PluginDocumentTokens tokens = new PluginDocumentTokens();
        tokens.begin("https://example.test/a");
        String token = tokens.issue("p");
        tokens.begin("about:blank");
        assertNull(tokens.use(token, null, id -> id));
        assertEquals(-1, tokens.document("https://example.test/a"));
        tokens.begin("data:text/html,new");
        token = tokens.issue("p");
        tokens.revoke();
        assertNull(tokens.use(token, null, id -> id));
        assertEquals("", tokens.issue("p"));
    }

    @Test public void pluginAndWebViewScopesAreIndependent() {
        PluginDocumentTokens first = new PluginDocumentTokens();
        PluginDocumentTokens second = new PluginDocumentTokens();
        first.begin("https://example.test/a");
        second.begin("https://example.test/a");
        String a = first.issue("a");
        String b = first.issue("b");
        assertNotEquals(a, b);
        assertNull(second.use(a, null, id -> id));
        first.revoke();
        assertEquals("b", second.use(second.issue("b"), "denied", id -> id));
        for (String invalid : new String[]{null, "", "forged", a, b}) {
            assertNull(first.use(invalid, null, id -> id));
        }
    }

    @Test public void authorizationAndSideEffectAreAtomicWithRevocation() throws Exception {
        PluginDocumentTokens tokens = new PluginDocumentTokens();
        tokens.begin("https://example.test/a");
        String old = tokens.issue("p");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        CountDownLatch attemptingNavigation = new CountDownLatch(1);
        AtomicInteger effects = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread operation = new Thread(() -> {
            try {
                tokens.use(old, null, id -> {
                    entered.countDown();
                    try {
                        if (!finish.await(5, TimeUnit.SECONDS)) throw new AssertionError("Timed out");
                    } catch (InterruptedException e) { throw new AssertionError(e); }
                    effects.incrementAndGet();
                    return null;
                });
            } catch (Throwable e) { failure.set(e); }
        });
        Thread navigation = new Thread(() -> {
            attemptingNavigation.countDown();
            tokens.begin("https://example.test/b");
        });
        operation.start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            navigation.start();
            assertTrue(attemptingNavigation.await(5, TimeUnit.SECONDS));
        } finally {
            finish.countDown();
            operation.join(5000);
            navigation.join(5000);
        }
        assertFalse(operation.isAlive());
        assertFalse(navigation.isAlive());
        assertNull(failure.get());
        assertEquals(1, effects.get()); // operation linearized before navigation
        tokens.use(old, null, id -> { effects.incrementAndGet(); return null; });
        assertEquals(1, effects.get()); // no operation may authorize after revocation
    }
}
