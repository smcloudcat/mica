package cn.czzu.mica;

import org.junit.Test;
import static org.junit.Assert.*;

public class SelectionTest {
    @Test public void selectionQueryNormalizesAndBounds() {
        assertEquals("hello world", SafeHttp.selectionQuery("  hello\n\tworld  "));
        assertEquals("a b", SafeHttp.selectionQuery("a\u0000b"));
        assertEquals("", SafeHttp.selectionQuery(null));
        assertEquals("", SafeHttp.selectionQuery(" \n\t "));
        assertEquals(200, SafeHttp.selectionQuery("a".repeat(250)).length());
        String emoji = "a".repeat(199) + "\ud83d\ude00" + "b";
        assertEquals(199, SafeHttp.selectionQuery(emoji).length());
    }
}
