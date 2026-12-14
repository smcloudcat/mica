package com.mica.browser.ui;

import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;

/** UI-thread-only ownership of decor siblings while Sheets overlap, including exit animations. */
final class SheetAccessibility {
    private static final Map<ViewGroup, State> STATES = new IdentityHashMap<>();

    private SheetAccessibility() {}

    static boolean hasOverlay(View root) {
        return STATES.containsKey(root);
    }

    static Lease acquire(ViewGroup root, View overlay, View focusTarget) {
        State state = STATES.get(root);
        if (state == null) {
            state = new State(root);
            STATES.put(root, state);
        }
        Lease lease = new Lease(state, overlay, focusTarget);
        state.stack.add(lease);
        state.apply();
        lease.focus();
        return lease;
    }

    static final class Lease {
        final State state;
        final View overlay;
        final View target;
        final View previousFocus;
        final View previousAccessibilityFocus;
        boolean released;

        Lease(State state, View overlay, View target) {
            this.state = state;
            this.overlay = overlay;
            this.target = target;
            previousFocus = state.root.findFocus();
            previousAccessibilityFocus = accessibilityFocus(state.root);
        }

        boolean isTop() {
            return !released && state.stack.get(state.stack.size() - 1) == this;
        }

        void focus() {
            if (!isTop()) return;
            target.requestFocus();
            target.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
        }

        void release() {
            if (released) return;
            boolean wasTop = isTop();
            View currentFocus = state.root.findFocus();
            boolean mayRestoreFocus = currentFocus == null || within(currentFocus, overlay);
            released = true;
            state.stack.remove(this);
            state.apply();
            if (wasTop && mayRestoreFocus) {
                View keyboard = eligible(previousFocus) ? previousFocus : state.originalFocus;
                View spoken = eligible(previousAccessibilityFocus)
                        ? previousAccessibilityFocus : state.originalAccessibilityFocus;
                if (eligible(keyboard)) keyboard.requestFocus();
                if (eligible(spoken)) spoken.performAccessibilityAction(
                        AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
                if (!state.stack.isEmpty() && !eligible(keyboard)) {
                    state.stack.get(state.stack.size() - 1).focus();
                }
            }
            if (state.stack.isEmpty()) STATES.remove(state.root);
        }
    }

    private static final class Saved {
        final int original;
        int written;
        Saved(View view) {
            original = view.getImportantForAccessibility();
            written = original;
        }
    }

    private static final class State {
        final ViewGroup root;
        final View originalFocus;
        final View originalAccessibilityFocus;
        final ArrayList<Lease> stack = new ArrayList<>();
        final Map<View, Saved> saved = new IdentityHashMap<>();

        State(ViewGroup root) {
            this.root = root;
            originalFocus = root.findFocus();
            originalAccessibilityFocus = accessibilityFocus(root);
        }

        void apply() {
            if (!stack.isEmpty()) {
                for (int i = 0; i < root.getChildCount(); i++) {
                    View child = root.getChildAt(i);
                    if (!saved.containsKey(child)) saved.put(child, new Saved(child));
                }
            }
            View top = stack.isEmpty() ? null : stack.get(stack.size() - 1).overlay;
            for (Map.Entry<View, Saved> entry : saved.entrySet()) {
                View view = entry.getKey();
                Saved value = entry.getValue();
                // Another owner changed this property: never overwrite its decision on release.
                if (view.getImportantForAccessibility() != value.written) continue;
                int desired = top == null || view == top || view.getParent() != root
                        ? value.original : View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS;
                view.setImportantForAccessibility(desired);
                value.written = desired;
            }
        }
    }

    private static boolean within(View view, View ancestor) {
        while (view != null) {
            if (view == ancestor) return true;
            view = view.getParent() instanceof View ? (View) view.getParent() : null;
        }
        return false;
    }

    private static boolean eligible(View view) {
        if (view == null || !view.isAttachedToWindow() || !view.isShown()) return false;
        for (View current = view; current != null;) {
            if (current.getImportantForAccessibility()
                    == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) return false;
            current = current.getParent() instanceof View ? (View) current.getParent() : null;
        }
        return true;
    }

    private static View accessibilityFocus(View view) {
        if (view.isAccessibilityFocused()) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = accessibilityFocus(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }
}
