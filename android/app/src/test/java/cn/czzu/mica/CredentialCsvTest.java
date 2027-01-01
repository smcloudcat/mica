package cn.czzu.mica;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class CredentialCsvTest {
    private static final String HEADER = "name,url,username,password,note\r\n";
    private static final String CSV = HEADER + "Example,https://example.com/,fixture@example.com,\" pw,with\"\"quote \",\"first line\r\nsecond line\"\r\n";
    private static CredentialCsv.Plan plan(String text, List<Map<String,Object>> current) {
        return CredentialCsv.plan(text.getBytes(StandardCharsets.UTF_8),current,1798113600000L);
    }
    @Test public void quotedCsvPreservesPasswordsUnicodeAndMultilineNotes() {
        CredentialCsv.Plan result = plan("\ufeff" + CSV,List.of());
        assertEquals(1,(int) result.counts.get("added"));
        assertEquals(" pw,with\"quote ",result.rows.get(0).get("password"));
        assertEquals("first line\nsecond line",result.rows.get(0).get("note"));
        assertFalse(CredentialVault.publicList(result.rows).get(0).containsKey("password"));
        CredentialCsv.Plan unicode = plan(HEADER + "中文站点,https://example.com/,账号,密码,备注\n",List.of());
        assertEquals("密码",unicode.rows.get(0).get("password"));
    }
    @Test public void emptyNotesOptionalNotesAndHeaderOrderingWork() {
        assertEquals("",plan(HEADER + "Example,https://example.com/,user,secret,\n",List.of()).rows.get(0).get("note"));
        assertEquals("",plan("name,url,username,password\nExample,https://example.com/,,secret\n",List.of()).rows.get(0).get("username"));
        assertEquals("Example",plan("password,url,NAME,username\nsecret,https://example.com/,Example,user\n",List.of()).rows.get(0).get("label"));
        assertEquals(" user ",plan(HEADER + "Example,https://example.com/,\" user \",secret,\n",List.of()).rows.get(0).get("username"));
    }
    @Test public void duplicatesAndConflictsNeverOverwriteCurrentOrFirstImportedAccount() {
        List<Map<String,Object>> current = plan(CSV,List.of()).rows;
        String before = SafeHttp.JSON.toJson(current);
        CredentialCsv.Plan result = plan(CSV + "Second,https://example.com/login,fixture@example.com,new-password,new-note\r\n"
            + "Third,https://example.com/,other-user,other-password,\r\n"
            + "Copy,https://example.com/path,other-user,other-password,\r\n",current);
        assertEquals(1,(int) result.counts.get("added"));
        assertEquals(2,(int) result.counts.get("duplicate"));
        assertEquals(1,(int) result.counts.get("conflict"));
        assertEquals(before,SafeHttp.JSON.toJson(current));
        assertEquals(current.get(0).get("id"),result.rows.get(0).get("id"));
        assertEquals(0,(int) plan(CSV,result.rows).counts.get("added"));
        assertEquals(1,(int) plan(HEADER + "Port,https://example.com:444/,fixture@example.com,other,\n",current).counts.get("added"));
    }
    @Test public void invalidRowsAreCountedWithoutPartiallyNormalizingPasswords() {
        String bad = "Bad,javascript:alert(1),user,secret,\nEmpty,https://example.com/,user,,\nShort,https://example.com/,user\n"
            + "Long,https://example.com/,user,secret,note,extra\n"
            + "Long name" + "a".repeat(80) + ",https://example.com/,user,secret,\n"
            + "Bad,https://example.com/,user,\"bad\nsecret\",\n";
        CredentialCsv.Plan result = plan(HEADER + bad + "Good,https://example.com/,good,secret,\n",List.of());
        assertEquals(6,(int) result.counts.get("invalid"));
        assertEquals(1,(int) result.counts.get("added"));
    }
    @Test public void capacityDoesNotDropExistingRecords() {
        Map<String,Object> template = plan(CSV,List.of()).rows.get(0);
        List<Map<String,Object>> full = new ArrayList<>();
        for (int i = 0; i < CredentialVault.MAX_CREDENTIALS; i++) {
            Map<String,Object> row = new java.util.LinkedHashMap<>(template);
            row.put("username","full-" + i); row.put("id","credential-" + i); full.add(row);
        }
        CredentialCsv.Plan result = plan(CSV,full);
        assertEquals(1,(int) result.counts.get("capacity"));
        assertEquals(CredentialVault.MAX_CREDENTIALS,result.rows.size());
    }
    @Test public void reimportRecoversThe53RowsSkippedAtTheOld500Limit() {
        StringBuilder csv = new StringBuilder(HEADER);
        List<Map<String,Object>> current = List.of();
        for (int i = 0; i < 553; i++) {
            csv.append("Site,https://example.com/,user-").append(i).append(",fixture-").append(i).append(",\n");
            if (i == 499) current = plan(csv.toString(),List.of()).rows;
        }
        String before = SafeHttp.JSON.toJson(current);
        csv.append("Invalid,https://example.com/,invalid,,\n");
        CredentialCsv.Plan result = plan(csv.toString(),current);
        assertEquals(554,(int) result.counts.get("total"));
        assertEquals(53,(int) result.counts.get("added"));
        assertEquals(500,(int) result.counts.get("duplicate"));
        assertEquals(0,(int) result.counts.get("conflict"));
        assertEquals(1,(int) result.counts.get("invalid"));
        assertEquals(0,(int) result.counts.get("capacity"));
        assertEquals(553,result.rows.size());
        assertEquals(before,SafeHttp.JSON.toJson(current));
        assertEquals(current,result.rows.subList(0,500));
        assertEquals(553,CredentialVault.parse(SafeHttp.JSON.toJsonTree(result.rows).getAsJsonArray()).size());
    }
    @Test public void malformedCsvAndHeadersNeverEchoCsvContents() {
        for (String text : List.of("", "Example,https://example.com/,user,TOP-SECRET,\n", "name,url,username,password,password\n",
                HEADER + "Example,https://example.com/,user,\"TOP-SECRET,\n",
                HEADER + "Example,https://example.com/,user,TOP-SECRET,\"note\"tail\n")) {
            try { plan(text,List.of()); fail("accepted malformed CSV"); }
            catch (IllegalArgumentException expected) {
                assertFalse(expected.getMessage().contains("TOP-SECRET"));
                assertFalse(expected.getMessage().contains("https://example.com"));
            }
        }
    }
    @Test public void byteRowAndUtf8LimitsFailClosed() {
        try { CredentialCsv.plan(new byte[CredentialCsv.MAX_BYTES + 1],List.of(),1); fail("size"); }
        catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("2 MiB")); }
        try { plan(HEADER + "E,https://example.com/,u,p,\n".repeat(CredentialCsv.MAX_ROWS + 1),List.of()); fail("rows"); }
        catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("10000")); }
        try { CredentialCsv.plan(new byte[]{(byte) 0xff,(byte) 0xfe,0x61,0},List.of(),1); fail("UTF-8"); }
        catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("UTF-8")); }
    }
    @Test public void importedMultilineNotesSurviveVaultRestoreWhileControlsRemainInvalid() {
        CredentialCsv.Plan imported = plan(CSV,List.of());
        List<Map<String,Object>> restored = CredentialVault.parse(SafeHttp.JSON.toJsonTree(imported.rows).getAsJsonArray());
        assertEquals(imported.rows,restored);
        assertEquals(1,(int) plan(HEADER + "Bad,https://example.com/,u,p,\"note\tcontrol\"\n",List.of()).counts.get("invalid"));
    }
    @Test public void csvFailuresCarryExplicitCodesWithoutExportingContents() {
        for (byte[] bytes : List.of(new byte[CredentialCsv.MAX_BYTES + 1],"wrong,header\nPRIVATE,secret".getBytes(StandardCharsets.UTF_8),
                new byte[]{(byte)0xff})) {
            try { CredentialCsv.plan(bytes,List.of(),1); fail("invalid file accepted"); }
            catch (IllegalArgumentException expected) {
                assertEquals(bytes.length > CredentialCsv.MAX_BYTES ? ActionErrors.Code.CAPACITY_EXCEEDED : ActionErrors.Code.INVALID_INPUT,
                    ActionErrors.classify(expected));
                assertFalse(SafeHttp.JSON.toJson(ActionErrors.encode(expected)).contains("PRIVATE"));
            }
        }
    }
}
