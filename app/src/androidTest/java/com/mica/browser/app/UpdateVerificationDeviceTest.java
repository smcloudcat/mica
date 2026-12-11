package com.mica.browser.app;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.test.InstrumentationTestCase;
import com.mica.browser.update.ApkVerifier;
import java.io.File;
import java.io.FileOutputStream;

/** Framework APK parsing only: does not install, access a keystore, or perform network I/O. */
@SuppressWarnings("deprecation")
public final class UpdateVerificationDeviceTest extends InstrumentationTestCase {
    public void testInstalledApkHasCurrentSignersButSameVersionIsRefused() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        PackageInfo info = context.getPackageManager().getPackageArchiveInfo(
                context.getApplicationInfo().sourceDir, PackageManager.GET_SIGNING_CERTIFICATES);
        assertNotNull(info);
        assertNotNull(info.signingInfo);
        assertTrue(info.signingInfo.getApkContentsSigners().length > 0);
        try {
            ApkVerifier.verify(context, new File(context.getApplicationInfo().sourceDir), 0, null);
            fail("Same-version APK must not be accepted");
        } catch (SecurityException expected) {
            assertTrue(expected.getMessage().contains("strictly newer"));
        }
    }

    public void testGarbageApkAndSameSizeMutationAreRefused() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        File file = File.createTempFile("update-verifier-", ".apk", context.getCacheDir());
        try {
            try (FileOutputStream out = new FileOutputStream(file)) { out.write(new byte[] {1, 2, 3, 4}); }
            String before = ApkVerifier.hash(file);
            try (FileOutputStream out = new FileOutputStream(file)) { out.write(new byte[] {4, 3, 2, 1}); }
            try {
                ApkVerifier.verify(context, file, 4, before);
                fail("Same-size changed content must fail");
            } catch (SecurityException expected) { assertTrue(expected.getMessage().contains("SHA-256")); }
            try {
                ApkVerifier.verify(context, file, 0, null);
                fail("Malformed APK must fail");
            } catch (SecurityException expected) { assertTrue(expected.getMessage().contains("parsed")); }
        } finally { file.delete(); }
    }
}
