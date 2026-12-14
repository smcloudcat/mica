package com.mica.browser.web;

import static android.view.KeyEvent.*;
import static com.mica.browser.web.ReaderKeys.Action.*;
import static org.junit.Assert.assertEquals;
import org.junit.Test;

public class ReaderKeysTest {
    private final ReaderKeys keys = new ReaderKeys();

    @Test public void disabledOrOtherKeysPassThrough() {
        assertEquals(SYSTEM, keys.handle(KEYCODE_VOLUME_UP, ACTION_DOWN, 0, false));
        assertEquals(SYSTEM, keys.handle(KEYCODE_VOLUME_UP, ACTION_UP, 0, true));
        assertEquals(SYSTEM, keys.handle(KEYCODE_BACK, ACTION_DOWN, 0, true));
        assertEquals(SYSTEM, keys.handle(KEYCODE_VOLUME_MUTE, ACTION_DOWN, 0, true));
    }

    @Test public void oneTurnPerPressAndMatchedKeyUp() {
        assertEquals(NEXT, keys.handle(KEYCODE_VOLUME_DOWN, ACTION_DOWN, 0, true));
        assertEquals(CONSUME, keys.handle(KEYCODE_VOLUME_DOWN, ACTION_DOWN, 1, true));
        assertEquals(CONSUME, keys.handle(KEYCODE_VOLUME_DOWN, ACTION_UP, 0, false));
        assertEquals(PREVIOUS, keys.handle(KEYCODE_VOLUME_UP, ACTION_DOWN, 0, true));
        assertEquals(CONSUME, keys.handle(KEYCODE_VOLUME_UP, ACTION_UP, 0, true));
    }

    @Test public void doesNotStealHeldKeyOrReuseOldGesture() {
        assertEquals(SYSTEM, keys.handle(KEYCODE_VOLUME_DOWN, ACTION_DOWN, 0, false));
        assertEquals(SYSTEM, keys.handle(KEYCODE_VOLUME_DOWN, ACTION_DOWN, 2, true));
        assertEquals(NEXT, keys.handle(KEYCODE_VOLUME_DOWN, ACTION_DOWN, 0, true));
        keys.reset();
        assertEquals(SYSTEM, keys.handle(KEYCODE_VOLUME_DOWN, ACTION_UP, 0, true));
    }
}
