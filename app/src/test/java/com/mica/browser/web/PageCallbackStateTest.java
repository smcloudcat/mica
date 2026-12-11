package com.mica.browser.web;

import org.junit.Test;
import static org.junit.Assert.*;

/** Executes the same Android-free ownership/guard used by PageCallbacks; no source matching. */
public final class PageCallbackStateTest {
    @Test public void disposeIsIdempotentAndMarksDeadBeforeCompletion() {
        PageCallbackState<Runnable, Runnable> state = new PageCallbackState<>();
        int[] calls = {0};
        state.file.set(() -> {
            assertTrue(state.isDisposed());
            assertFalse(state.dispose());
            calls[0]++;
        });
        assertTrue(state.dispose());
        state.file.take().run();
        assertNull(state.file.take());
        assertFalse(state.dispose());
        assertEquals(1, calls[0]);
    }

    @Test public void takeBeforeCompletionPreservesReentrantReplacement() {
        PageCallbackState.Pending<Runnable> pending = new PageCallbackState.Pending<>();
        int[] calls = {0};
        Runnable next = () -> calls[0] += 10;
        pending.set(() -> {
            calls[0]++;
            assertNull(pending.take());
            pending.set(next);
        });
        pending.take().run();
        assertTrue(pending.is(next));
        pending.take().run();
        assertNull(pending.take());
        assertEquals(11, calls[0]);
    }

    @Test public void replacementOwnershipSurvivesOldCallbackReentry() {
        PageCallbackState.Pending<Runnable> pending = new PageCallbackState.Pending<>();
        Runnable newer = () -> {};
        Runnable replacement = () -> {};
        pending.set(() -> pending.set(newer));
        Runnable old = pending.take();
        pending.set(replacement);
        old.run();
        assertFalse(pending.is(replacement));
        assertSame(newer, pending.take());
    }

    @Test public void queuedHostActionsBecomeInertAfterDispose() {
        PageCallbackState<Runnable, Runnable> state = new PageCallbackState<>();
        int[] accesses = {0};
        Runnable action = state.guard(() -> accesses[0]++);
        action.run();
        assertEquals(1, accesses[0]);
        state.dispose();
        action.run();
        state.guard(() -> { throw new AssertionError("late Host access"); }).run();
        assertEquals(1, accesses[0]);
    }

    @Test public void fileAndFullscreenOwnershipAreIndependentAndDrainOnce() {
        PageCallbackState<Runnable, Runnable> state = new PageCallbackState<>();
        int[] calls = {0, 0};
        state.file.set(() -> calls[0]++);
        state.fullscreen.set(() -> calls[1]++);
        state.dispose();
        state.file.take().run();
        state.fullscreen.take().run();
        assertNull(state.file.take());
        assertNull(state.fullscreen.take());
        assertArrayEquals(new int[]{1, 1}, calls);
    }

    @Test public void throwingCompletionCannotRemainOwned() {
        PageCallbackState.Pending<Runnable> pending = new PageCallbackState.Pending<>();
        pending.set(() -> { throw new IllegalStateException("synthetic"); });
        try {
            pending.take().run();
            fail("expected callback failure");
        } catch (IllegalStateException expected) {
            assertNull(pending.take());
        }
    }
}
