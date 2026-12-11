package com.mica.browser.app;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 返回入口的源码契约回归；不模拟系统手势，不替代 API 29/33/36 设备验证。
 * 主机单测不具备 android.window 运行时，因此只锁定 API 隔离、生命周期及优先链。
 */
public class BackNavigationContractTest {
    private String source() throws IOException {
        return new String(Files.readAllBytes(Paths.get(
                "src/main/java/com/mica/browser/MainActivity.java")), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    @Test
    public void fontStylesUseDeclaredTypefaceConstants() throws IOException {
        for (String file : new String[]{"HomeView.java", "Widgets.java"}) {
            String source = new String(Files.readAllBytes(Paths.get(
                    "src/main/java/com/mica/browser/ui/" + file)), StandardCharsets.UTF_8);
            assertFalse(file + " must not pass an untyped numeric font style",
                    java.util.regex.Pattern.compile("Typeface\\.create\\([^\\n]*,\\s*0\\s*\\)")
                            .matcher(source).find());
            assertTrue(file + " keeps the same normal font style",
                    source.contains("android.graphics.Typeface.NORMAL"));
        }
    }

    @Test
    public void modernCallbackIsApiGuardedAndUnregistered() throws IOException {
        String source = source();
        assertTrue(source.contains("if (Build.VERSION.SDK_INT >= 33) {\n"
                + "            unregisterBackCallback = Api33Back.register(this);"));
        assertTrue(source.contains("private static final class Api33Back"));
        String modern = source.substring(source.indexOf("private static final class Api33Back"),
                source.indexOf("protected void onActivityResult"));
        assertTrue(modern.contains("PRIORITY_DEFAULT, callback"));
        assertTrue(modern.contains("dispatcher.unregisterOnBackInvokedCallback(callback)"));
        assertTrue(modern.contains("if (!activity.handleBack())"));
        assertTrue(modern.contains("activity.moveTaskToBack(false)"));
        assertTrue(modern.contains("else activity.finish()"));
        assertFalse(modern.contains("super.onBackPressed()"));
        String destroy = source.substring(source.indexOf("protected void onDestroy()"));
        assertTrue(destroy.contains("unregisterBackCallback.run()"));
        assertTrue(destroy.contains("unregisterBackCallback = null"));
    }

    @Test
    public void legacyEntryAndModernEntryShareOrderedSingleConsumptionChain() throws IOException {
        String source = source();
        assertTrue(source.contains("if (!handleBack()) super.onBackPressed()"));
        String chain = source.substring(source.indexOf("private boolean handleBack()"),
                source.indexOf("private static final class Api33Back"));
        assertTrue(chain.contains("return BackNavigation.dispatch(new BackNavigation.Actions()"));
        String[][] bindings = {
                {"FULLSCREEN", "page.isFullscreen()", "page.hideFullscreen();"},
                {"SHEET", "sheets.isShowing()", "sheets.dismiss();"},
                {"TABS", "TabsOverlay.isShowing()", "TabsOverlay.hide();"},
                {"READING", "tab.reading", "toggleRead();"},
                {"WEB_HISTORY", "tab.web.canGoBack()", "tab.web.goBack();"},
                {"HOME", "tab.isHome", "showHome();"}
        };
        for (String[] binding : bindings) {
            int start = chain.indexOf("case " + binding[0] + ":");
            assertTrue("Missing production stage binding: " + binding[0], start >= 0);
            int end = chain.indexOf("case ", start + 5);
            if (end < 0) end = chain.indexOf("default:", start);
            String branch = chain.substring(start, end);
            assertTrue(branch.contains(binding[1]));
            assertTrue(branch.contains(binding[2]));
            assertTrue(branch.contains("return false;"));
            assertTrue(branch.contains("return true;"));
        }
        assertTrue(chain.indexOf("tab = current();") > chain.indexOf("case READING:"));
        assertTrue(chain.indexOf("tab = current();") < chain.indexOf("case WEB_HISTORY:"));
        assertTrue(chain.contains("tab == null || tab.web == null"));
    }
}
