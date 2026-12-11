package com.mica.browser.update;

import org.junit.Test;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

/** Runs the URL-handler fixture in a child JVM so its global factory cannot affect other tests. */
public final class UpdateNetworkRegressionTest {
    @Test public void updateNetworkBehaviorRunsInIsolatedJvm() throws Exception {
        String executable = new File(new File(System.getProperty("java.home"), "bin"),
                System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win") ? "java.exe" : "java").getPath();
        String tests = new File(UpdateNetworkBehaviorFixture.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath();
        String production = new File(UpdateTask.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath();
        Process process = new ProcessBuilder(executable, "-cp", tests + File.pathSeparator + production,
                UpdateNetworkBehaviorFixture.class.getName()).redirectErrorStream(true).start();
        try {
            assertTrue("Network fixture did not terminate", process.waitFor(15, TimeUnit.SECONDS));
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(output, 0, process.exitValue());
            assertTrue(output, output.contains("PASS: deadline headers/body"));
            assertTrue(output, output.contains("attachment races"));
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
