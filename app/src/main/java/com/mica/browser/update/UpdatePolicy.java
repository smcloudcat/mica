package com.mica.browser.update;

import java.net.URI;
import java.util.Set;

/** Fail-closed, Android-independent update policy. Release JSON is not a trust anchor. */
public final class UpdatePolicy {
    private UpdatePolicy() {}

    public static void requireHttps(String value) {
        try {
            URI u = new URI(value);
            if (!"https".equalsIgnoreCase(u.getScheme()) || u.getHost() == null
                    || u.getRawUserInfo() != null || u.getRawFragment() != null) {
                throw new IllegalArgumentException("Update URL must use HTTPS without credentials/fragment");
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid HTTPS update URL", e);
        }
    }

    public static void requireIdentity(String installedPackage, long installedVersion,
            Set<String> installedSigners, String candidatePackage, long candidateVersion,
            Set<String> candidateSigners) {
        if (installedPackage == null || !installedPackage.equals(candidatePackage))
            throw new SecurityException("APK package does not match installed application");
        if (candidateVersion <= installedVersion)
            throw new SecurityException("APK versionCode must be strictly newer (same-version Lite/Full replacement refused)");
        // Do NOT accept any historical signer: a retired key must not authorize rollback.
        // New signer/rotation is deliberately unsupported until verified lineage capabilities exist.
        if (installedSigners == null || installedSigners.isEmpty() || candidateSigners == null
                || !installedSigners.equals(candidateSigners))
            throw new SecurityException("APK signer differs; key rotation is not supported by this updater");
    }

    public static String sha256(String digest) {
        if (digest == null || digest.isEmpty()) return null;
        if (!digest.matches("sha256:[0-9a-fA-F]{64}"))
            throw new SecurityException("Unsupported or malformed release asset digest");
        return digest.substring(7).toLowerCase(java.util.Locale.ROOT);
    }
}
