package com.mica.browser.browser;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.Assert.*;

/** Source guards for the deliberately limited no-history mode, not isolation tests. */
public class PrivacyDisclosureTest {
    private Path main() {
        Path p = Path.of("src/main");
        return Files.exists(p) ? p : Path.of("app/src/main");
    }
    private String read(String path) throws Exception {
        return new String(Files.readAllBytes(main().resolve(path)), StandardCharsets.UTF_8);
    }
    @Test public void bothLocalesDiscloseSharedStorage() throws Exception {
        String zh = read("res/values/strings.xml");
        String en = read("res/values-en/strings.xml");
        assertTrue(zh.contains("<string name=\"menu_incognito\">不记历史</string>"));
        assertTrue(zh.contains("Cookie、登录状态及网站存储仍与普通标签共享"));
        assertTrue(en.contains("Cookies, sign-ins and site storage are shared"));
    }
    @Test public void everyExplicitPrivateTabCreationDisclosesLimit() throws Exception {
        String tabs = read("java/com/mica/browser/browser/TabManager.java");
        assertTrue(tabs.contains("if (incognito) host.toast(I18n.s(R.string.incognito_boundary))"));
        String snapshot = read("java/com/mica/browser/browser/TabSnapshot.java");
        assertTrue(tabs.contains("tab.url, tab.title, tab.isHome, tab.incognito"));
        assertTrue(tabs.contains("sessions.save(sessionOwner, TabSnapshot.capture(values, currentIndex))"));
        assertTrue(snapshot.contains("tab == null || tab.incognito"));
        assertFalse(tabs.contains("removeAllCookies"));
    }
}
