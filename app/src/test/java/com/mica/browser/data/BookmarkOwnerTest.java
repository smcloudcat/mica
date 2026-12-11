package com.mica.browser.data;

import org.junit.Test;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import static org.junit.Assert.*;

public class BookmarkOwnerTest {
    private static final class Queue implements Executor, BookmarkOwner.Delivery {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        boolean reject, throwOnPost;
        @Override public void execute(Runnable r) {
            if (reject) throw new RejectedExecutionException();
            tasks.add(r);
        }
        @Override public boolean post(Runnable r) {
            if (throwOnPost) throw new RejectedExecutionException();
            if (reject) return false;
            tasks.add(r); return true;
        }
        void next() { tasks.remove().run(); }
    }
    private static final class Fixture {
        final Queue worker = new Queue(), ui = new Queue();
        final List<String> reads = new ArrayList<>(), results = new ArrayList<>();
        boolean marked, fail;
        int toggles;
        final BookmarkOwner owner = new BookmarkOwner(worker, ui, new BookmarkOwner.Store() {
            public boolean query(String url) {
                reads.add(url);
                if (fail) throw new IllegalStateException("disk");
                return marked;
            }
            public boolean toggle(String url, String title) {
                toggles++;
                if (fail) throw new IllegalStateException("disk");
                return marked = !marked;
            }
        }, (id, url, value, mutation, error) -> results.add(id + ":" + url + ":"
                + value + ":" + mutation + ":" + (error != null)));
        void complete() { worker.next(); ui.next(); }
    }

    @Test public void latestReadIsBoundedAndLateIdentityCannotPaint() {
        Fixture f = new Fixture();
        f.owner.select(1, "a");
        for (int i = 0; i < 1000; i++) f.owner.select(2, "url" + i);
        assertEquals(1, f.worker.tasks.size());
        f.complete();
        assertTrue(f.results.isEmpty());
        assertEquals(1, f.worker.tasks.size());
        f.complete();
        assertEquals(java.util.Arrays.asList("a", "url999"), f.reads);
        assertEquals("2:url999:false:false:false", f.results.get(0));
    }

    @Test public void sameUrlDifferentTabAndAbaInvalidateOldResult() {
        Fixture f = new Fixture();
        f.owner.select(1, "a"); f.worker.next();
        f.owner.select(2, "a"); f.owner.select(1, "a");
        f.ui.next();
        assertTrue(f.results.isEmpty());
        f.complete();
        assertEquals(1, f.results.size());
    }

    @Test public void toggleInvalidatesReadAndRapidClicksAreRejected() {
        Fixture f = new Fixture();
        f.owner.select(1, "a");
        assertTrue(f.owner.toggle("title"));
        assertFalse(f.owner.toggle("second"));
        f.complete();
        assertTrue(f.results.isEmpty());
        f.complete();
        assertEquals(1, f.toggles);
        assertEquals("1:a:true:true:false", f.results.get(0));
        assertTrue(f.owner.toggle("again")); f.complete();
        assertFalse(f.marked);
    }

    @Test public void navigationDoesNotCancelAcceptedMutationOrPaintNewPage() {
        Fixture f = new Fixture();
        f.owner.select(1, "a"); f.owner.toggle("title"); f.owner.select(2, "b");
        f.complete(); f.complete();
        assertEquals(1, f.toggles);
        assertTrue(f.results.isEmpty());
        f.complete();
        assertEquals("2:b:true:false:false", f.results.get(0));
    }

    @Test public void failedToggleIsNotReportedAsSuccessAndCanRetry() {
        Fixture f = new Fixture();
        f.owner.select(1, "a"); f.complete(); f.results.clear();
        f.fail = true; f.owner.toggle("title"); f.complete();
        assertEquals("1:a:false:true:true", f.results.get(0));
        assertFalse(f.marked);
        f.fail = false; assertTrue(f.owner.toggle("retry")); f.complete();
        assertTrue(f.marked);
    }

    @Test public void disposeDropsQueuedSqlAndAlreadyPostedUi() {
        Fixture f = new Fixture();
        f.owner.select(1, "a"); f.owner.dispose(); f.worker.next();
        assertTrue(f.reads.isEmpty()); assertTrue(f.ui.tasks.isEmpty());
        Fixture g = new Fixture();
        g.owner.select(1, "a"); g.worker.next(); g.owner.dispose(); g.ui.next();
        assertTrue(g.results.isEmpty());
        assertFalse(g.owner.toggle("no"));
    }

    @Test public void rejectionNotifiesFailureWithoutRunningInline() {
        Fixture f = new Fixture();
        f.worker.reject = true; f.owner.select(1, "a");
        assertEquals("1:a:false:false:true", f.results.get(0));
        assertFalse(f.owner.toggle("x")); assertEquals(0, f.toggles);
        assertEquals("1:a:false:true:true", f.results.get(1));
        f.worker.reject = false;
        assertTrue(f.owner.toggle("retry")); f.complete();
        assertEquals(1, f.toggles);
    }

    @Test public void rejectedOrThrowingDeliveryClosesOwnerAndReleasesListener() {
        for (boolean throwsException : new boolean[]{false, true}) {
            Fixture f = new Fixture();
            f.owner.select(1, "a");
            f.ui.reject = !throwsException; f.ui.throwOnPost = throwsException;
            f.worker.next();
            assertFalse(f.owner.select(2, "b"));
            assertFalse(f.owner.toggle("retry"));
            assertTrue(f.results.isEmpty());
            assertTrue(f.worker.tasks.isEmpty());
            try {
                java.lang.reflect.Field listener = BookmarkOwner.class.getDeclaredField("listener");
                listener.setAccessible(true);
                assertNull(listener.get(f.owner));
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        }
    }

    @Test public void repeatedSamePageUpdatesDoNotSuppressMutationDelivery() {
        Fixture f = new Fixture();
        f.owner.select(1, "a"); f.owner.toggle("title");
        for (int i = 0; i < 100; i++) f.owner.select(1, "a");
        f.complete();
        for (int i = 0; i < 100; i++) f.owner.select(1, "a");
        f.worker.next();
        for (int i = 0; i < 100; i++) f.owner.select(1, "a");
        f.ui.next();
        assertEquals(java.util.Arrays.asList("1:a:true:true:false"), f.results);
        assertEquals(1, f.toggles);
        assertTrue(f.worker.tasks.isEmpty());
    }
}
