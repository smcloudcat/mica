package cn.czzu.mica;

import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class BuildIdentityTest {
    private static final String ID = "20261230T091011Z-aaaaaaaaaaaa-bbbbbbbbbbbb";
    private static Map<String,Object> identity() {
        return Map.of("schemaVersion",1,"version","0.8.4","builtAt","2026-12-30T09:10:11.123Z",
            "id",ID,"sourceSha256","a".repeat(64),"channel","local");
    }
    @Test public void exactIdentityAndDevelopmentPackageCannotBeConfused() {
        String json = SafeHttp.JSON.toJson(identity());
        assertEquals(ID,BuildIdentity.parse(json,"0.8.4").get("id"));
        assertEquals("dev",BuildIdentity.parse(json,"0.8.4-dev").get("channel"));
        assertNull(BuildIdentity.parse(json,"0.8.3")); assertNull(BuildIdentity.parse(json,null));
        assertNull(BuildIdentity.parse(json.replace("\"schemaVersion\":1","\"schemaVersion\":\"1\""),"0.8.4"));
        assertNull(BuildIdentity.parse(json.replace("2026-12-30T09:10:11.123Z","2026-02-31T09:10:11.123Z"),"0.8.4"));
        assertNull(BuildIdentity.parse(json.replace("local","beta"),"0.8.4"));
    }
    @Test public void diagnosticsOmitAllUserDataAndValidateRuntimeValues() {
        String text = BuildIdentity.diagnostics("0.8.4",identity(),Map.of("applicationId","cn.czzu.mica",
            "engine","WebView","engineVersion","145.0.1","password","SECRET","url","https://secret.example.org"));
        assertTrue(text.contains(ID)); assertTrue(text.contains("channel: local"));
        assertFalse(text.contains("SECRET")); assertFalse(text.contains("secret.example"));
        assertTrue(BuildIdentity.diagnostics("0.8.4-dev",null,Map.of()).contains("channel: dev"));
    }
}
