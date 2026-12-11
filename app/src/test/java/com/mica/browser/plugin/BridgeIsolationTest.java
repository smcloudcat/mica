package com.mica.browser.plugin;

import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;

/** Guards the all-frame bridge: it must never return top-level/global metadata. */
public class BridgeIsolationTest {
    private String source(String relative) throws Exception {
        Path base = Path.of("src/main/java/com/mica/browser");
        if (!Files.exists(base)) base = Path.of("app/src/main/java/com/mica/browser");
        return new String(Files.readAllBytes(base.resolve(relative)), java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test public void nativeMetadataIsInertForEveryFrame() throws Exception {
        String bridge = source("plugin/PluginBridge.java");
        assertFalse(bridge.contains("DevTools.currentUrl()"));
        assertFalse(bridge.contains("DevTools.currentTitle()"));
        assertTrue(bridge.contains("public String url()"));
        assertTrue(bridge.contains("public String title()"));
        assertFalse(bridge.contains("DevTools.currentWeb()"));
    }

    @Test public void pluginMetadataUsesItsOwnDocument() throws Exception {
        String engine = source("plugin/PluginEngine.java");
        assertTrue(engine.contains("String(location.href)"));
        assertTrue(engine.contains("String(document.title)"));
        assertFalse(engine.contains("return n.url()"));
        assertFalse(engine.contains("return n.title()"));
    }

    @Test public void navigationCannotStealCurrentWebView() throws Exception {
        assertFalse(source("web/BrowserFactory.java").contains("DevTools.setCurrent("));
        assertTrue(source("web/BrowserFactory.java").contains("PluginBridge.navigated(view, url)"));
        assertTrue(source("devtools/DevTools.java").contains("src == null || src != current"));
    }
}
