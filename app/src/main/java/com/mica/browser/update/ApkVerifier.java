package com.mica.browser.update;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import java.io.File;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;

/** PackageManager parses APK signing data; no private key/keystore access and no install. */
public final class ApkVerifier {
    private ApkVerifier() {}

    public static void verify(Context context, File apk, long expectedSize, String expectedSha256)
            throws Exception {
        if (apk == null || !apk.isFile() || apk.length() <= 0)
            throw new SecurityException("APK is missing or empty");
        if (expectedSize > 0 && apk.length() != expectedSize)
            throw new SecurityException("APK size does not match release metadata");
        if (expectedSha256 != null && !expectedSha256.equals(hash(apk)))
            throw new SecurityException("APK SHA-256 does not match release metadata");
        PackageManager pm = context.getPackageManager();
        PackageInfo current = pm.getPackageInfo(context.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
        PackageInfo candidate = pm.getPackageArchiveInfo(apk.getAbsolutePath(), PackageManager.GET_SIGNING_CERTIFICATES);
        if (candidate == null) throw new SecurityException("APK cannot be parsed");
        UpdatePolicy.requireIdentity(current.packageName, current.getLongVersionCode(),
                currentSigners(current.signingInfo), candidate.packageName, candidate.getLongVersionCode(),
                currentSigners(candidate.signingInfo));
    }

    /** Use only current APK contents signers, never getSigningCertificateHistory(). */
    static Set<String> currentSigners(SigningInfo info) throws Exception {
        if (info == null) throw new SecurityException("APK signing information unavailable");
        Signature[] signatures = info.getApkContentsSigners();
        Set<String> result = new HashSet<>();
        if (signatures == null || signatures.length == 0)
            throw new SecurityException("APK has no current signer");
        for (Signature signature : signatures) {
            if (signature == null) throw new SecurityException("APK has invalid signer");
            result.add(hex(MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())));
        }
        if (result.size() != signatures.length) throw new SecurityException("Duplicate APK signer");
        return result;
    }

    public static String hash(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) digest.update(buf, 0, n);
        }
        return hex(digest.digest());
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return out.toString();
    }
}
