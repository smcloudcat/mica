package cn.czzu.mica;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class AutoSleepTest {
    private static final long MIN = 60000L;
    private static final String URL = "https://news.example.com/article";

    @Test public void allowListNormalizesAndRejectsInvalidEntries() {
        assertEquals(List.of("mail.example.com", "example.org"),
            AutoSleep.allowList(List.of("Mail.Example.COM.", "mail.example.com", "example.org")));
        assertThrows(IllegalArgumentException.class, () -> AutoSleep.allowList(List.of("*.example.com")));
        assertThrows(IllegalArgumentException.class, () -> AutoSleep.allowList(List.of("https://example.com")));
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 257; i++) many.add("a" + i + ".example");
        assertThrows(IllegalArgumentException.class, () -> AutoSleep.allowList(many));
        assertTrue(AutoSleep.allowList(null).isEmpty());
    }

    @Test public void allowsMatchesHostAndSubdomainsOnly() {
        List<String> allow = List.of("example.com");
        assertTrue(AutoSleep.allows("https://example.com/", allow));
        assertTrue(AutoSleep.allows("https://news.example.com/a", allow));
        assertFalse(AutoSleep.allows("https://notexample.com/", allow));
        assertFalse(AutoSleep.allows("https://example.com.evil.test/", allow));
        assertFalse(AutoSleep.allows("https://news.example.com/", List.of("other.example")));
        assertFalse(AutoSleep.allows("not a url", allow));
    }

    @Test public void dueRequiresEnabledIdleEligibleOrdinaryPage() {
        long now = 10_000_000L;
        long idle = now - 30 * MIN;
        assertTrue(AutoSleep.due(true, true, false, false, false, false, true, false, true, false, "", URL, true, idle, now, 30, List.of()));
        assertFalse(AutoSleep.due(false, true, false, false, false, false, true, false, true, false, "", URL, true, idle, now, 30, List.of()));
        assertFalse(AutoSleep.due(true, false, false, false, false, false, true, false, true, false, "", URL, true, idle, now, 30, List.of()));
        assertFalse(AutoSleep.due(true, true, true, false, false, false, true, false, true, false, "", URL, true, idle, now, 30, List.of()));
        assertFalse(AutoSleep.due(true, true, false, true, false, false, true, false, true, false, "", URL, true, idle, now, 30, List.of()));
        assertFalse(AutoSleep.due(true, true, false, false, true, false, true, false, true, false, "", URL, true, idle, now, 30, List.of()));
        assertFalse(AutoSleep.due(true, true, false, false, false, true, true, false, true, false, "", URL, true, idle, now, 30, List.of()));
        assertFalse(AutoSleep.due(true, true, false, false, false, false, false, false, true, false, "", URL, true, idle, now, 30, List.of()));
        assertFalse(AutoSleep.due(true, true, false, false, false, false, true, true, true, false, "", URL, true, idle, now, 30, List.of()));
        assertFalse(AutoSleep.due(true, true, false, false, false, false, true, false, false, false, "", URL, true, idle, now, 30, List.of()));
        assertFalse(AutoSleep.due(true, true, false, false, false, false, true, false, true, true, "", URL, true, idle, now, 30, List.of()));
        assertFalse(AutoSleep.due(true, true, false, false, false, false, true, false, true, false, "错误", URL, true, idle, now, 30, List.of()));
        assertFalse(AutoSleep.due(true, true, false, false, false, false, true, false, true, false, "", "mica://newtab", true, idle, now, 30, List.of()));
        assertFalse(AutoSleep.due(true, true, false, false, false, false, true, false, true, false, "", URL, false, idle, now, 30, List.of()));
        assertFalse(AutoSleep.due(true, true, false, false, false, false, true, false, true, false, "", URL, true, now - 29 * MIN, now, 30, List.of()));
        assertFalse(AutoSleep.due(true, true, false, false, false, false, true, false, true, false, "", URL, true, 0, now, 30, List.of()));
        assertFalse(AutoSleep.due(true, true, false, false, false, false, true, false, true, false, "", URL, true, idle, now, 31, List.of()));
        assertFalse(AutoSleep.due(true, true, false, false, false, false, true, false, true, false, "", URL, true, idle, now, 30, List.of("example.com")));
        assertTrue(AutoSleep.due(true, true, false, false, false, false, true, false, true, false, "", URL, true, idle, now, 15, List.of("other.example")));
    }
}
