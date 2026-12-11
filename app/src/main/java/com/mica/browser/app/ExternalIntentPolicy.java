package com.mica.browser.app;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Pure Java policy for web-originated external navigation. Fail closed on unknown schemes. */
public final class ExternalIntentPolicy {
    private static final Set<String> EXTERNAL_SCHEMES = new HashSet<>(Arrays.asList(
            "tel", "mailto", "sms", "smsto", "market", "geo", "weixin",
            "alipay", "alipays", "alipayqr", "baiduboxapp"));

    private ExternalIntentPolicy() {}

    public static String scheme(String url) {
        if (url == null || url.isEmpty()) return null;
        int colon = url.indexOf(':');
        if (colon <= 0 || !Character.isLetter(url.charAt(0))) return null;
        for (int i = 0; i < colon; i++) {
            char c = url.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (i > 0 && ((c >= '0' && c <= '9') || c == '+' || c == '-' || c == '.')))) {
                return null;
            }
        }
        return url.substring(0, colon).toLowerCase(Locale.ROOT);
    }

    public static boolean isWebUrl(String url) {
        String scheme = scheme(url);
        return "http".equals(scheme) || "https".equals(scheme);
    }

    public static boolean isAllowedExternalData(String url) {
        return !containsControl(url) && EXTERNAL_SCHEMES.contains(scheme(url));
    }

    public static boolean mayDispatch(String url, boolean mainFrame, boolean userGesture) {
        return mainFrame && userGesture && !containsControl(url)
                && ("intent".equals(scheme(url)) || isAllowedExternalData(url));
    }

    /** Fallbacks are loaded inside the browser, never dispatched as another intent. */
    public static String safeFallback(String url) {
        if (!isWebUrl(url) || containsControl(url)) return null;
        try {
            URI uri = new URI(url);
            if (uri.getHost() == null || uri.getHost().isEmpty() || uri.getRawUserInfo() != null) {
                return null;
            }
            return url;
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static boolean containsControl(String value) {
        if (value == null) return true;
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) return true;
        }
        return false;
    }
}
