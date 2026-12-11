package com.mica.browser.web;

/** UI-thread confined ownership for one-shot callbacks; deliberately Android-free. */
final class PageCallbackState<F, V> {
    private volatile boolean disposed;
    final Pending<F> file = new Pending<>();
    final Pending<V> fullscreen = new Pending<>();

    boolean isDisposed() { return disposed; }

    /** Mark dead before invoking any client code (which may re-enter the owner). */
    boolean dispose() {
        if (disposed) return false;
        disposed = true;
        return true;
    }

    Runnable guard(Runnable action) {
        return () -> { if (!disposed) action.run(); };
    }

    static final class Pending<T> {
        private T value;
        T take() {
            T previous = value;
            value = null;
            return previous;
        }
        void set(T next) { value = next; }
        boolean is(T expected) { return value == expected; }
        boolean isPresent() { return value != null; }
    }
}
