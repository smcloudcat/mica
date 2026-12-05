package com.mica.browser.web;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** 轻量广告/追踪拦截：基于常见广告域名后缀 + 路径规则。 */
public final class AdBlocker {

    private static final Set<String> BLOCK_HOSTS = new HashSet<>(Arrays.asList(
            "doubleclick.net", "googleadservices.com", "googlesyndication.com",
            "googletagmanager.com", "google-analytics.com", "analytics.google.com",
            "adservice.google.com", "pagead2.googlesyndication.com",
            "scorecardresearch.com", "quantserve.com", "adnxs.com", "rubiconproject.com",
            "pubmatic.com", "openx.net", "criteo.com", "criteo.net", "taboola.com",
            "outbrain.com", "moatads.com", "adcolony.com", "applovin.com", "unityads.unity3d.com",
            "umeng.com", "umeng.co", "cnzz.com", "talkingdata.com", "growingio.com",
            "hm.baidu.com", "pos.baidu.com", "cpro.baidu.com", "mobads.baidu.com",
            "tanx.com", "alimama.com", "simba.taobao.com", "irs01.com",
            "adsrvr.org", "adform.net", "smartadserver.com", "yieldmo.com",
            "chartbeat.com", "hotjar.com", "mouseflow.com", "fullstory.com",
            "amplitude.com", "mixpanel.com", "segment.io", "branch.io",
            "app-measurement.com", "firebase-settings.com", "crashlytics.com",
            "facebook.net", "connect.facebook.net", "ads-twitter.com",
            "ads.linkedin.com", "analytics.tiktok.com", "business-api.tiktok.com",
            "adswizz.com", "innovid.com", "spotxchange.com", "teads.tv"
    ));

    private static final String[] PATH_RULES = {
            "/ads/", "/adserver/", "/banner/", "/popunder", "/pagead/", "/adframe",
            "/analytics.js", "/gtag/js", "/track?", "/tracking?", "/pixel?", "/beacon?"
    };

    private AdBlocker() {}

    public static boolean shouldBlock(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase();
        if (!lower.startsWith("http")) return false;
        String host;
        int schemeEnd = lower.indexOf("://");
        int slash = lower.indexOf('/', schemeEnd + 3);
        host = slash > 0 ? lower.substring(schemeEnd + 3, slash) : lower.substring(schemeEnd + 3);
        int colon = host.indexOf(':');
        if (colon > 0) host = host.substring(0, colon);
        for (String b : BLOCK_HOSTS) {
            if (host.equals(b) || host.endsWith("." + b)) return true;
        }
        for (String p : PATH_RULES) {
            if (lower.contains(p)) return true;
        }
        return false;
    }
}
