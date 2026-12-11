package com.mica.browser.plugin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class PluginResourceTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void optionalResourcesAndNestedFilesAreAccepted() throws Exception {
        File root = temporary.newFolder("plugin");
        File nested = new File(root, "scripts");
        assertTrue(nested.mkdir());
        File script = new File(nested, "main.js");
        Files.write(script.toPath(), "hello 世界".getBytes(StandardCharsets.UTF_8));
        assertNull(PluginResource.resolve(root, ""));
        assertEquals(script.getCanonicalFile(), PluginResource.resolve(root, "scripts/main.js"));
        assertEquals("hello 世界", PluginResource.read(root, "scripts/main.js"));
        PluginResource.validate(root, "scripts/main.js", "");
    }

    @Test public void absoluteDriveBackslashAndTraversalReferencesAreRejected() throws Exception {
        File root = temporary.newFolder("plugin");
        String[] paths = {"/etc/passwd", "C:/secret.js", "C:secret.js", "\\\\host\\share",
                "scripts\\main.js", "../secret.js", "scripts/../../secret.js", "main.js" + '\0'};
        for (String path : paths) {
            rejected(() -> PluginResource.resolve(root, path));
        }
    }

    @Test public void nonEmptyMissingDirectoryAndNullReferencesAreRejected() throws Exception {
        File root = temporary.newFolder("plugin");
        assertTrue(new File(root, "scripts").mkdir());
        rejected(() -> PluginResource.resolve(root, "missing.js"));
        rejected(() -> PluginResource.resolve(root, "scripts"));
        rejected(() -> PluginResource.resolve(root, null));
        rejected(() -> PluginResource.validate(root, "", "missing.css"));
    }

    @Test public void invalidSecondReferenceFailsValidationBeforeReplacement() throws Exception {
        File root = temporary.newFolder("plugin");
        File script = new File(root, "main.js");
        Files.write(script.toPath(), new byte[] {1});
        rejected(() -> PluginResource.validate(root, "main.js", "../other/style.css"));
        assertTrue(script.isFile());
    }

    @Test public void symbolicLinkCannotEscapeToSiblingWithSamePrefix() throws Exception {
        File root = temporary.newFolder("plugin");
        File sibling = temporary.newFolder("plugin-other");
        File outside = new File(sibling, "secret.js");
        Files.write(outside.toPath(), new byte[] {1});
        File link = new File(root, "main.js");
        symlink(link, outside);
        rejected(() -> PluginResource.resolve(root, "main.js"));
        rejected(() -> PluginResource.read(root, "main.js"));
    }

    @Test public void previouslyValidReferenceIsRevalidatedAfterSymlinkReplacement() throws Exception {
        File root = temporary.newFolder("plugin");
        File script = new File(root, "main.js");
        Files.write(script.toPath(), "safe".getBytes(StandardCharsets.UTF_8));
        assertEquals("safe", PluginResource.read(root, "main.js"));
        File outside = temporary.newFile("outside.js");
        Files.write(outside.toPath(), "secret".getBytes(StandardCharsets.UTF_8));
        Files.delete(script.toPath());
        symlink(script, outside);
        rejected(() -> PluginResource.read(root, "main.js"));
    }

    @Test public void resourceLimitAllowsExactBoundaryAndRejectsLargerFiles() throws Exception {
        File root = temporary.newFolder("plugin");
        File script = new File(root, "main.js");
        Files.write(script.toPath(), new byte[PluginResource.MAX_BYTES]);
        assertNotNull(PluginResource.resolve(root, "main.js"));
        assertEquals(PluginResource.MAX_BYTES, PluginResource.read(root, "main.js").length());
        Files.write(script.toPath(), new byte[PluginResource.MAX_BYTES + 1]);
        rejected(() -> PluginResource.resolve(root, "main.js"));
        rejected(() -> PluginResource.read(root, "main.js"));
    }

    @Test public void streamLimitRejectsGrowthRegardlessOfFileMetadata() throws Exception {
        byte[] bytes = new byte[PluginResource.MAX_BYTES + 1];
        rejected(() -> PluginResource.readBounded(new ByteArrayInputStream(bytes)));
    }

    private static void symlink(File link, File target) throws Exception {
        try {
            Files.createSymbolicLink(link.toPath(), target.toPath());
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            Assume.assumeNoException("Symbolic links are unavailable on this host", e);
        }
    }

    private static void rejected(Operation operation) throws Exception {
        try {
            operation.run();
            fail("Unsafe resource must be rejected");
        } catch (IOException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    private interface Operation {
        void run() throws Exception;
    }
}
