package com.mica.browser.ui.sheets;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Source wiring only; real rendering/lifecycle contracts are exercised by the device test. */
public final class SettingsSummaryWiringTest {
    private String read(String file) throws Exception {
        return new String(Files.readAllBytes(Paths.get(
                "src/main/java/com/mica/browser/ui/sheets/" + file)), StandardCharsets.UTF_8);
    }

    @Test public void productionSummariesAreIndependentAndUseApplicationSources() throws Exception {
        String sheet = read("SettingsSheet.java");
        assertTrue(sheet.contains("SettingsSummaryBinding<Integer> pluginSummary"));
        assertTrue(sheet.contains("SettingsSummaryBinding<com.mica.browser.app.CrashLog.Snapshot> crashSummary"));
        assertTrue(sheet.contains("PluginStore.countChecked(app)"));
        assertTrue(sheet.contains("CrashLog.snapshot(app)"));
        assertFalse(sheet.contains("PluginStore.list(a)"));
        assertFalse(sheet.contains("CrashLog.count(a)"));
        assertFalse(sheet.contains("CrashLog.latestTime(a)"));
        assertTrue(sheet.contains("s.onDismissing(() -> {"));
        assertTrue(sheet.contains("pluginSummary.close();"));
        assertTrue(sheet.contains("crashSummary.close();"));
        assertTrue(sheet.indexOf("pluginSummary.refresh();") > sheet.indexOf("s.show();"));
        assertTrue(sheet.indexOf("crashSummary.refresh();") > sheet.indexOf("s.show();"));
        assertTrue(sheet.contains("if (!historyMain.post(job))"));
    }

    @Test public void viewBindingReusesOwnerAndNeverOwnsNavigationState() throws Exception {
        String binding = read("SettingsSummaryBinding.java");
        assertTrue(binding.contains("new ListQueryOwner<>"));
        assertTrue(binding.contains("loading, trailing, navigation"));
        assertTrue(binding.contains("onViewDetachedFromWindow(View view) { close(); }"));
        assertTrue(binding.contains("owner.close();"));
        assertTrue(binding.contains("removeOnAttachStateChangeListener(detach)"));
        assertFalse(binding.contains("setEnabled("));
        assertFalse(binding.contains("setOnClickListener("));
        assertFalse(binding.contains("setClickable("));
    }
}
