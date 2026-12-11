package com.mica.browser.browser;

/**
 * Conservative memory-pressure policy, deliberately not an HTTP-page eviction policy.
 * URLs do not prove GET, clean forms, or replay safety. Only untouched native-home
 * WebViews with no document or history may be discarded; all uncertainty is protected.
 */
final class TabMemoryReclaimPolicy {
    private TabMemoryReclaimPolicy() {}

    static boolean shouldReclaim(int level) {
        // ComponentCallbacks2 values. UI_HIDDEN (20) is not memory pressure.
        // Keep this policy Android-free so its boundary can be tested on the JVM.
        return level == 10 /* RUNNING_LOW */ || level == 15 /* RUNNING_CRITICAL */
                || level >= 40 /* BACKGROUND, MODERATE, COMPLETE */;
    }

    static boolean isCandidate(boolean selected, boolean incognito, boolean home,
            String tabUrl, boolean error, boolean reading) {
        return !selected && !incognito && home && "".equals(tabUrl) && !error && !reading;
    }

    static boolean hasEmptyWebState(String url, String originalUrl, int historySize) {
        // In particular, about:blank is NOT accepted: returning home from a page
        // can leave form/POST entries in history, even though the native home is shown.
        return empty(url) && empty(originalUrl) && historySize == 0;
    }

    private static boolean empty(String value) {
        return value == null || value.isEmpty();
    }
}
