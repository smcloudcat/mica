package com.mica.browser.plugin;

import android.test.InstrumentationTestCase;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;

/** Synthetic File objects only: no user stage, installed files or preferences are touched. */
@SuppressWarnings("deprecation")
public final class PluginCancelDeviceTest extends InstrumentationTestCase {
    public void testFailedDeleteIsObservableAndConsumesWithoutRetry() throws Exception {
        FailingFile file = new FailingFile(false);
        PluginStore.Result result = result(file);
        try {
            PluginStore.cancelChecked(result);
            fail("Deletion failure must be observable");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("delete"));
        }
        assertEquals(1, file.deletes);
        assertTrue(consumed(result));
        PluginStore.cancelChecked(result);
        assertEquals(1, file.deletes); // no silent retry after ownership was consumed
        assertFalse(PluginStore.commit(getInstrumentation().getTargetContext(), result).ok);
    }

    public void testDeniedDeleteIsObservableAndCompatibilityCancelDoesNotThrow() throws Exception {
        FailingFile checkedFile = new FailingFile(true);
        PluginStore.Result checked = result(checkedFile);
        try {
            PluginStore.cancelChecked(checked);
            fail("Access denial must be observable");
        } catch (IOException expected) {
            assertTrue(expected.getCause() instanceof SecurityException);
        }
        assertTrue(consumed(checked));
        FailingFile compatibleFile = new FailingFile(false);
        PluginStore.Result compatible = result(compatibleFile);
        PluginStore.cancel(compatible); // compatibility path emits Logs.w
        assertEquals(1, compatibleFile.deletes);
        assertTrue(consumed(compatible));
    }

    public void testStageRetainedBeforeProviderCloseFailureCanStillBeCleaned() throws Exception {
        PluginStore.Result staged = null;
        File stage = null;
        String name = "cancel-close-test-" + java.util.UUID.randomUUID();
        try {
            try (java.io.InputStream ignored = new java.io.ByteArrayInputStream(new byte[0]) {
                @Override public void close() throws IOException {
                    throw new IOException("synthetic provider close failure");
                }
            }) {
                staged = PluginStore.installUserscript(getInstrumentation().getTargetContext(),
                        name + ".user.js", "// ==UserScript==\n// @name " + name
                                + "\n// ==/UserScript==\nvoid 0;");
                assertTrue(staged.message, staged.ok);
                stage = staged.preview().dir.getParentFile();
                assertTrue(stage.exists());
            }
            fail("Expected provider close failure after staging");
        } catch (IOException expected) {
            // MainActivity must clean the retained result before replacing it with a failure.
            assertNotNull(staged);
            PluginStore.cancelChecked(staged);
            assertFalse(stage.exists());
            assertFalse(PluginStore.commit(getInstrumentation().getTargetContext(), staged).ok);
        } finally {
            if (staged != null) PluginStore.cancel(staged);
            if (stage != null) PluginStore.deleteDir(stage);
        }
    }

    public void testNullAndAlreadyConsumedCleanupAreNoOps() throws Exception {
        PluginStore.cancelChecked(null);
        PluginStore.Result empty = new PluginStore.Result();
        PluginStore.cancelChecked(empty);
        assertTrue(consumed(empty));
        PluginStore.cancelChecked(empty);
    }

    private static PluginStore.Result result(File stage) throws Exception {
        PluginStore.Result result = new PluginStore.Result();
        result.ok = true;
        Field field = PluginStore.Result.class.getDeclaredField("stage");
        field.setAccessible(true);
        field.set(result, stage);
        return result;
    }

    private static boolean consumed(PluginStore.Result result) throws Exception {
        Field field = PluginStore.Result.class.getDeclaredField("consumed");
        field.setAccessible(true);
        return field.getBoolean(result);
    }

    private static final class FailingFile extends File {
        private final boolean denied;
        int deletes;
        FailingFile(boolean denied) {
            super("synthetic-never-created-stage");
            this.denied = denied;
        }
        @Override public boolean exists() { return true; }
        @Override public boolean isDirectory() { return false; }
        @Override public boolean delete() {
            deletes++;
            if (denied) throw new SecurityException("synthetic denial");
            return false;
        }
    }
}
