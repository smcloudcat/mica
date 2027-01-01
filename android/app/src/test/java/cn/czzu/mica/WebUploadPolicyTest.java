package cn.czzu.mica;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class WebUploadPolicyTest {
    private List<String> types(String... raw) { return WebUploadPolicy.types(raw, extension -> Map.of("pdf","application/pdf","jpg","image/jpeg").get(extension)); }
    @Test public void normalizesMimeExtensionsDuplicatesAndEmptyAccept() {
        assertEquals(List.of("*/*"), types()); assertEquals(List.of("*/*"), types(" "));
        assertEquals(List.of("application/pdf","image/jpeg","image/*"), types(".PDF, image/jpeg", ".jpg", "image/*"));
        assertEquals(List.of("*/*"), types("image/png", "*/*"));
    }
    @Test public void rejectsMalformedOrUnboundedTypesRatherThanBroadeningPermission() {
        for (String value : List.of("text/html;script=1","image", "../image", ".unknown", "image/png\nanything", "*/png", "x".repeat(257)))
            assertThrows(IllegalArgumentException.class, () -> types(value));
        assertThrows(IllegalArgumentException.class, () -> types(Collections.nCopies(25,"image/png").toArray(new String[0])));
    }
    @Test public void actualMimeMustMatchAndDirectoriesAreNeverFiles() {
        assertTrue(WebUploadPolicy.accepts(types("image/*"), "image/png"));
        assertTrue(WebUploadPolicy.accepts(types(".pdf"), "application/pdf"));
        assertTrue(WebUploadPolicy.accepts(types(), "application/octet-stream"));
        for (String value : List.of("application/pdf","text/plain","image/*","invalid"))
            assertFalse(WebUploadPolicy.accepts(types("image/*"), value));
        assertFalse(WebUploadPolicy.accepts(types(), "vnd.android.document/directory"));
        assertFalse(WebUploadPolicy.accepts(types(), null));
    }
    @Test public void acceptsOnlyBoundedContentUrisAndDeduplicatesInPickerOrder() {
        assertEquals(List.of("content://documents/one", "content://documents/two"),
            WebUploadPolicy.selection(List.of("content://documents/one","content://documents/two","content://documents/one"),true,"cn.czzu.mica.dev.files"));
        assertEquals(1, WebUploadPolicy.selection(List.of("content://documents/one","content://documents/one"),false,"ours").size());
        List<String> max = new ArrayList<>(); for (int i=0;i<32;i++) max.add("content://documents/"+i);
        assertEquals(32,WebUploadPolicy.selection(max,true,"ours").size()); max.add("content://documents/33");
        assertThrows(IllegalArgumentException.class, () -> WebUploadPolicy.selection(max,true,"ours"));
        assertThrows(IllegalArgumentException.class, () -> WebUploadPolicy.selection(List.of(),true,"ours"));
        assertThrows(IllegalArgumentException.class, () -> WebUploadPolicy.selection(List.of("content://documents/one","content://documents/two"),false,"ours"));
    }
    @Test public void rejectsLocalFilesOwnProviderCredentialsFragmentsAndMalformedAuthority() {
        for (String uri : List.of("file:///sdcard/data", "https://example.com/file", "content://ours/private", "content://user@documents/one",
                "content://0@documents/one", "content://documents:123/one", "content://documents/one#fragment", "content:///one", "content://documents/one\n", "content://documents/"+"x".repeat(8192)))
            assertThrows(IllegalArgumentException.class, () -> WebUploadPolicy.selection(List.of(uri),false,"ours"));
    }
    @Test public void expiryUsesMonotonicTimeWithStrictBoundary() {
        assertTrue(WebUploadPolicy.current(100,100)); assertTrue(WebUploadPolicy.current(100,300099));
        assertFalse(WebUploadPolicy.current(100,99)); assertFalse(WebUploadPolicy.current(100,300100));
    }
}
