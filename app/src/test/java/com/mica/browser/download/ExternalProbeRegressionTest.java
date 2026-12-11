package com.mica.browser.download;

import com.mica.browser.update.UpdateTask;
import org.junit.Test;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

/** Fork the global HTTP URL-handler fixture so other unit tests retain their normal transport. */
public final class ExternalProbeRegressionTest {
    @Test public void probeBehaviorRunsInIsolatedJvm() throws Exception {
        String executable = new File(new File(System.getProperty("java.home"), "bin"),
                System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win")
                        ? "java.exe" : "java").getPath();
        Set<String> locations = new LinkedHashSet<>();
        // Gradle's default-returning mockable Android jar must also reach the child JVM:
        // real AppExecutors initializes Handler, and ExternalDownloader references JSON/Context.
        for (Class<?> type : new Class<?>[]{ExternalProbeBehaviorFixture.class, UpdateTask.class,
                android.os.Handler.class, org.json.JSONObject.class}) {
            locations.add(new File(type.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath());
        }
        Process process = new ProcessBuilder(executable, "-cp", String.join(File.pathSeparator, locations),
                ExternalProbeBehaviorFixture.class.getName()).redirectErrorStream(true).start();
        try {
            assertTrue("Probe fixture did not terminate", process.waitFor(15, TimeUnit.SECONDS));
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(output, 0, process.exitValue());
            assertTrue(output, output.contains("PASS: probe header/body disconnect"));
            assertTrue(output, output.contains("stale queued callback, retry"));
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
