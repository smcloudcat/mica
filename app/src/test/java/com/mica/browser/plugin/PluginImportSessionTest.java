package com.mica.browser.plugin;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public final class PluginImportSessionTest {
    @Test public void confirmationOwnsStageAndDismissCannotCancelIt() {
        PluginImportSession<Object> session = new PluginImportSession<>();
        Object stage = new Object();
        assertTrue(session.register(stage));
        assertTrue(session.contains(stage));
        assertTrue(session.take(stage));
        assertFalse(session.take(stage));
        assertFalse(session.contains(stage));
        assertTrue(session.close().isEmpty());
    }

    @Test public void destructionBeforeUiDeliveryOwnsCleanupAndRejectsLateConfirmation() {
        PluginImportSession<Object> session = new PluginImportSession<>();
        Object stage = new Object();
        assertTrue(session.register(stage));
        List<Object> cleanup = session.close();
        assertEquals(1, cleanup.size());
        assertSame(stage, cleanup.get(0));
        assertFalse(session.contains(stage));
        assertFalse(session.take(stage));
        assertTrue(session.close().isEmpty());
        assertFalse(session.register(new Object())); // late worker cleans its own result
    }

    @Test public void dismissalBeforeDestructionIsConsumedOnlyOnce() {
        PluginImportSession<Object> session = new PluginImportSession<>();
        Object stage = new Object();
        assertTrue(session.register(stage));
        assertTrue(session.take(stage));
        assertFalse(session.take(stage));
        assertTrue(session.close().isEmpty());
    }

    @Test public void separateImportsRemainSeparateEvenWithEqualMetadata() {
        PluginImportSession<String> session = new PluginImportSession<>();
        String first = new String("same-plugin-id");
        String second = new String("same-plugin-id");
        assertTrue(session.register(first));
        assertFalse(session.register(first));
        assertTrue(session.register(second));
        assertTrue(session.take(first));
        List<String> cleanup = session.close();
        assertEquals(1, cleanup.size());
        assertSame(second, cleanup.get(0));
        assertFalse(session.register(null));
    }
}
