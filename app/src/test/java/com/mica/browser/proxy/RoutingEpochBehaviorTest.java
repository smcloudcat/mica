package com.mica.browser.proxy;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** JVM tests of the real epoch helper with simulated routing effects, not Manager integration. */
public final class RoutingEpochBehaviorTest {
    private static final class Fixture {
        final RoutingEpoch epoch = new RoutingEpoch();
        final ArrayDeque<Runnable> controllerCompletions = new ArrayDeque<>();
        final List<String> effects = new ArrayList<>();
        String active = "initial";
        String selected = "initial";
        boolean viaCore;
        int stopCount;
        int successCount;

        void submit(long token, String entry, boolean core) {
            epoch.commit(token, () -> {
                effects.add("submit:" + entry);
                controllerCompletions.add(() -> epoch.commit(token, () -> {
                    active = entry;
                    viaCore = core;
                    if (!core) stopCount++;
                    selected = entry;
                    successCount++;
                }));
            });
        }
        void completeLast() { controllerCompletions.removeLast().run(); }
        void completeFirst() { controllerCompletions.removeFirst().run(); }
    }

    @Test
    public void startupReadAfterUserClearCannotSubmit() {
        Fixture f = new Fixture();
        long startup = f.epoch.current();
        long clear = f.epoch.begin();
        f.submit(clear, "", false);
        f.submit(startup, "old-startup", true);
        f.completeFirst();
        assertEquals(Arrays.asList("submit:"), f.effects);
        assertEquals("", f.active); assertEquals("", f.selected); assertEquals(1, f.successCount);
    }

    @Test
    public void coreCompletionAfterNewDirectCannotSubmit() {
        Fixture f = new Fixture();
        long core = f.epoch.begin();
        long direct = f.epoch.begin();
        f.submit(direct, "new-direct", false);
        f.submit(core, "old-core", true);
        f.completeFirst();
        assertEquals(Arrays.asList("submit:new-direct"), f.effects);
        assertEquals("new-direct", f.active); assertEquals("new-direct", f.selected); assertTrue(!f.viaCore);
    }

    @Test
    public void oldControllerCompletionCannotMutateNewStateOrStopCore() {
        Fixture f = new Fixture();
        f.submit(f.epoch.begin(), "old-direct", false);
        f.submit(f.epoch.begin(), "new-core", true);
        f.completeLast(); f.completeFirst();
        assertEquals("new-core", f.active); assertEquals("new-core", f.selected); assertTrue(f.viaCore);
        assertEquals(0, f.stopCount); assertEquals(1, f.successCount);
        // Both controller submissions already happened; the guard cannot undo the first.
        assertEquals(Arrays.asList("submit:old-direct", "submit:new-core"), f.effects);
    }

    @Test
    public void currentClearAndCorePersistDifferentDisplayId() {
        Fixture f = new Fixture();
        long token = f.epoch.begin();
        f.submit(token, "auto-display", true);
        f.completeFirst();
        f.epoch.commit(token, () -> f.selected = "subscription-seed");
        assertEquals("auto-display", f.active); assertEquals("subscription-seed", f.selected);
        f.submit(f.epoch.begin(), "", false); f.completeFirst();
        assertEquals("", f.active); assertEquals("", f.selected); assertTrue(!f.viaCore); assertEquals(1, f.stopCount);
    }

    @Test
    public void failedNewIntentDoesNotReviveOlderWork() {
        Fixture f = new Fixture();
        long old = f.epoch.begin();
        f.epoch.begin(); // Unsupported/invalid new request: keep known state, no older fallback.
        f.submit(old, "obsolete", true);
        assertTrue(f.effects.isEmpty()); assertEquals("initial", f.active); assertEquals("initial", f.selected);
    }

    @Test
    public void checkAndEffectAreAtomicAgainstNewIntent() throws Exception {
        RoutingEpoch epoch = new RoutingEpoch();
        long token = epoch.begin();
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> effects = java.util.Collections.synchronizedList(new ArrayList<>());
        Thread commit = new Thread(() -> epoch.commit(token, () -> {
            inside.countDown();
            try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
            catch (InterruptedException e) { throw new AssertionError(e); }
            effects.add("commit");
        }));
        Thread begin = new Thread(() -> { epoch.begin(); effects.add("begin"); });
        commit.start(); assertTrue(inside.await(5, TimeUnit.SECONDS)); begin.start();
        release.countDown(); commit.join(5000); begin.join(5000);
        assertTrue(!commit.isAlive() && !begin.isAlive());
        assertEquals(Arrays.asList("commit", "begin"), effects); assertTrue(!epoch.isCurrent(token));
    }
}
