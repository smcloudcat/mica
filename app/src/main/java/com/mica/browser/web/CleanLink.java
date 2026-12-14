package com.mica.browser.web;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.io.UnsupportedEncodingException;
import java.util.Locale;
import java.util.StringJoiner;

/** For explicit copy/share only. Do not use for navigation or downloads. */
public final class CleanLink {
    private CleanLink() {}

    public static String clean(String url) {
        if (url == null || url.indexOf('?') < 0 || url.length() > 16384) return url;
        try {
            URI uri = new URI(url);
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getRawUserInfo() != null) return url;
            String query = uri.getRawQuery();
            if (query == null || query.isEmpty() || query.indexOf(';') >= 0) return url;
            StringJoiner keep = new StringJoiner("&");
            boolean changed = false;
            for (String part : query.split("&", -1)) {
                int eq = part.indexOf('=');
                String key = URLDecoder.decode(eq < 0 ? part : part.substring(0, eq), "UTF-8")
                        .toLowerCase(Locale.ROOT);
                switch (key) {
                    // Changing any part of a signed URL can invalidate the entire link.
                    case "signature": case "sig": case "sign": case "token": case "hmac":
                    case "x-amz-signature": case "x-goog-signature": case "x-oss-signature":
                    case "oauth_signature": case "auth_key": case "access_token":
                        return url;
                    case "utm_source": case "utm_medium": case "utm_campaign": case "utm_content":
                    case "utm_term": case "utm_id": case "fbclid": case "gclid": case "msclkid":
                    case "dclid": case "ttclid": case "twclid":
                        changed = true;
                        break;
                    default:
                        keep.add(part); // Preserve encoding, order, duplicates and empty values.
                }
            }
            if (!changed) return url;
            int hash = url.indexOf('#');
            return url.substring(0, url.indexOf('?')) + (keep.length() == 0 ? "" : "?" + keep)
                    + (hash < 0 ? "" : url.substring(hash));
        } catch (URISyntaxException | IllegalArgumentException | UnsupportedEncodingException invalid) {
            return url;
        }
    }
}
