package com.mica.browser.update;

import org.junit.Test;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import static org.junit.Assert.*;

public class UpdatePolicyTest {
    private static Set<String> keys(String... keys) { return new HashSet<>(Arrays.asList(keys)); }
    private static void reject(Runnable action) {
        try { action.run(); fail("Must reject"); } catch (IllegalArgumentException | SecurityException expected) {}
    }
    @Test public void httpsRequiredOnEveryHop() {
        UpdatePolicy.requireHttps("https://github.com/release.apk");
        UpdatePolicy.requireHttps("https://release-assets.githubusercontent.com/package?token=abc");
        for (String url : Arrays.asList("http://github.com/a", "file:///a", "https://u:p@github.com/a", "https://github.com/a#x", "//host/a"))
            reject(() -> UpdatePolicy.requireHttps(url));
    }
    @Test public void strictVersionAndPackage() {
        UpdatePolicy.requireIdentity("app", 7, keys("a"), "app", 8, keys("a"));
        reject(() -> UpdatePolicy.requireIdentity("app", 7, keys("a"), "other", 8, keys("a")));
        reject(() -> UpdatePolicy.requireIdentity("app", 7, keys("a"), "app", 7, keys("a")));
        reject(() -> UpdatePolicy.requireIdentity("app", 7, keys("a"), "app", 6, keys("a")));
        UpdatePolicy.requireIdentity("app", Integer.MAX_VALUE, keys("a"), "app", 1L + Integer.MAX_VALUE, keys("a"));
    }
    @Test public void signerSetExactAndRotationFailsClosed() {
        UpdatePolicy.requireIdentity("app", 1, keys("b", "a"), "app", 2, keys("a", "b"));
        reject(() -> UpdatePolicy.requireIdentity("app", 1, keys("a", "b"), "app", 2, keys("a")));
        reject(() -> UpdatePolicy.requireIdentity("app", 1, keys("new"), "app", 2, keys("old")));
        reject(() -> UpdatePolicy.requireIdentity("app", 1, keys("old"), "app", 2, keys("new")));
        reject(() -> UpdatePolicy.requireIdentity("app", 1, keys(), "app", 2, keys()));
    }
    @Test public void digestOptionalButMalformedNotSilentlyIgnored() {
        assertNull(UpdatePolicy.sha256(""));
        assertNull(UpdatePolicy.sha256(null));
        String hex = new String(new char[64]).replace('\0', 'A');
        assertEquals(hex.toLowerCase(), UpdatePolicy.sha256("sha256:" + hex));
        reject(() -> UpdatePolicy.sha256("sha256:123"));
        reject(() -> UpdatePolicy.sha256("md5:abc"));
    }
}
