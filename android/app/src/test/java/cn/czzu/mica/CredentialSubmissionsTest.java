package cn.czzu.mica;

import com.google.gson.JsonObject;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class CredentialSubmissionsTest {
    @Test public void localOriginsAllowOnlyLiteralLoopbackAndKeepSchemeHostAndPort() {
        for (String base : List.of("https://accounts.example.org", "http://localhost:3007", "http://127.0.0.1:3007", "http://[::1]:3007"))
            assertEquals(base + "/", CredentialSubmissions.origin(base + "/login?next=home#form"));
        for (String url : List.of("http://accounts.example.org/", "http://192.168.0.1/", "http://127.0.0.2/",
                "http://sub.localhost/", "http://localhost.evil.example/", "http://u:p@localhost:3007/", "file:///login"))
            assertEquals(url, "", CredentialSubmissions.origin(url));
        assertNotEquals(CredentialSubmissions.origin("http://localhost:3007/"), CredentialSubmissions.origin("http://localhost:3008/"));
        assertNotEquals(CredentialSubmissions.origin("http://localhost:3007/"), CredentialSubmissions.origin("https://localhost:3007/"));
        assertNotEquals(CredentialSubmissions.origin("http://localhost:3007/"), CredentialSubmissions.origin("http://127.0.0.1:3007/"));
    }

    @Test public void localSubmissionNeverMatchesAnotherServiceAndExpiresOnPortChange() {
        long[] time = {1000}; CredentialSubmissions manager = new CredentialSubmissions(() -> time[0]);
        MainActivity.Tab tab = new MainActivity.Tab(); tab.url = "http://localhost:3007/login";
        JsonObject input = SafeHttp.JSON.toJsonTree(Map.of("url", tab.url, "kind", "login", "username", "fixture-user", "password", "fixture-local-only")).getAsJsonObject();
        assertTrue(manager.receive(tab, input)); time[0] += 1000;
        List<Map<String,Object>> other = List.of(
                Map.of("id", "other-port", "url", "http://localhost:3008/", "username", "fixture-user", "password", "fixture-local-only"),
                Map.of("id", "other-scheme", "url", "https://localhost:3007/", "username", "fixture-user", "password", "fixture-local-only"),
                Map.of("id", "other-host", "url", "http://127.0.0.1:3007/", "username", "fixture-user", "password", "fixture-local-only"));
        Map<String,Object> status = manager.status(tab, other, false, false);
        assertEquals("http://localhost:3007", status.get("origin")); assertFalse(status.containsKey("previousId"));
        assertFalse(status.toString().contains("fixture-local-only"));
        assertEquals("http://localhost:3007/", manager.confirm(tab, String.valueOf(status.get("id")), other).get("url").getAsString());
        tab.url = "http://localhost:3008/success"; assertFalse(manager.has(tab));
        assertThrows(IllegalStateException.class, () -> manager.confirm(tab, String.valueOf(status.get("id")), other));
    }

    @Test public void localCompletionUpdatesOnlyAnExactOriginAndNeverRunsInPrivateMode() {
        long[] time = {1000}; CredentialSubmissions manager = new CredentialSubmissions(() -> time[0]);
        MainActivity.Tab tab = new MainActivity.Tab(); tab.url = "http://localhost:3007/register";
        JsonObject input = SafeHttp.JSON.toJsonTree(Map.of("url", tab.url, "kind", "register", "username", "fixture-user", "password", "fixture-new-only")).getAsJsonObject();
        assertTrue(manager.receive(tab, input)); time[0] += 1000; tab.url = "http://localhost:3007/success";
        List<Map<String,Object>> rows = List.of(Map.of("id", "same-origin", "url", "http://localhost:3007/login", "username", "fixture-user", "password", "fixture-old-only"));
        Map<String,Object> status = manager.status(tab, rows, false, false);
        assertEquals("same-origin", status.get("previousId"));
        assertEquals("same-origin", manager.confirm(tab, String.valueOf(status.get("id")), rows).get("id").getAsString());
        tab.isPrivate = true; assertFalse(manager.has(tab)); tab.url = input.get("url").getAsString();
        assertFalse(manager.receive(tab, input));
    }
}
