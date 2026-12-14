package com.mica.browser.web;

import android.view.KeyEvent;

/** Own a complete volume key gesture or none of it, even if a sheet opens mid-press. */
public final class ReaderKeys {
    public enum Action { SYSTEM, CONSUME, NEXT, PREVIOUS }
    private boolean downHeld;
    private boolean upHeld;

    public Action handle(int key, int action, int repeats, boolean enabled) {
        boolean down = key == KeyEvent.KEYCODE_VOLUME_DOWN;
        if (!down && key != KeyEvent.KEYCODE_VOLUME_UP) return Action.SYSTEM;
        boolean held = down ? downHeld : upHeld;
        if (action == KeyEvent.ACTION_UP) {
            if (down) downHeld = false; else upHeld = false;
            return held ? Action.CONSUME : Action.SYSTEM;
        }
        if (action != KeyEvent.ACTION_DOWN) return Action.SYSTEM;
        if (repeats != 0) return held ? Action.CONSUME : Action.SYSTEM;
        if (down) downHeld = enabled; else upHeld = enabled;
        if (!enabled) return Action.SYSTEM;
        return down ? Action.NEXT : Action.PREVIOUS;
    }

    public void reset() {
        downHeld = upHeld = false;
    }
}
