package cn.czzu.mica;

import cn.czzu.mica.MainActivity.Tab;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class TabWorkspaceTest {
    private final List<Tab> tabs = new ArrayList<>();
    private final TabWorkspace workspace = new TabWorkspace(tabs);

    private Tab add(String name) {
        Tab tab = new Tab(); tab.title = name; tab.url = "https://example.com/" + name;
        tabs.add(tab); return tab;
    }
    private void close(Tab tab) {
        workspace.remember(tab,tabs.indexOf(tab)); tabs.remove(tab);
    }
    private Tab reopen(Tab current) { return workspace.reopen(current,current.id,tab -> {}); }

    @Test public void pinUnpinAndMoveReorderOnlyTheRequestedObjects() {
        Tab a = add("A"), b = add("B"), c = add("C"), d = add("D"), secret = add("secret");
        secret.isPrivate = true;
        workspace.setPinned(c,true); workspace.setPinned(b,true); workspace.setPinned(c,true);
        assertEquals(List.of(c,b,a,d,secret),tabs);
        workspace.move(c,b); workspace.move(a,secret);
        assertEquals(List.of(b,c,d,secret,a),tabs);
        workspace.move(a,d); workspace.setPinned(b,false);
        assertEquals(List.of(c,b,a,d,secret),tabs);
        assertTrue(c.pinned); assertFalse(b.pinned);
        assertThrows(IllegalArgumentException.class,() -> workspace.setPinned(secret,true));
        assertThrows(IllegalArgumentException.class,() -> workspace.move(b,c));
        assertThrows(IllegalArgumentException.class,() -> workspace.move(c,c));
        assertEquals(List.of(c,b,a,d,secret),tabs);
        for (Tab tab : tabs) { assertNull(tab.view); assertFalse(tab.loaded); }
    }
    @Test public void noPrivateHomeInternalOrInvalidEntryIsRemembered() {
        Tab current = add("A"), secret = add("private"); secret.isPrivate = true; close(secret);
        for (String url : List.of(SessionState.HOME,"about:blank","file:///tmp/x","javascript:void(0)",
                "https://appassets.androidplatform.net/","https://user@host.example/","https://x.example/a b")) {
            Tab bad = add("B"); bad.url = url; close(bad);
        }
        assertFalse(workspace.canReopen(current));
        assertThrows(IllegalStateException.class,() -> reopen(current));
    }
    @Test public void reopeningKeepsOnlyMetadataCreatesAFreshIdentityAndClampsToGroup() {
        Tab a = add("A"), b = add("B"), c = add("C"), d = add("D");
        workspace.setPinned(a,true); workspace.setPinned(b,true);
        b.desktopMode = true; b.documentRevision = 17; b.zoom = 180;
        close(b); workspace.setPinned(a,false);
        Tab restored = reopen(c);
        assertEquals(List.of(restored,a,c,d),tabs);
        assertTrue(restored.pinned); assertEquals(b.url,restored.url); assertEquals("B",restored.title);
        assertFalse(restored.desktopMode); assertEquals(0,restored.documentRevision); assertEquals(100,restored.zoom);
        assertTrue(SessionState.validId(restored.id)); assertNotEquals(b.id,restored.id);
        close(a); workspace.setPinned(d,true);
        Tab reopened = reopen(c); assertFalse(reopened.pinned);
        assertEquals(List.of(restored,d,reopened,c),tabs);
        close(c); close(reopened); assertEquals("A",reopen(d).title); assertEquals("C",reopen(d).title);
        assertFalse(workspace.canReopen(c));
    }
    @Test public void privateStaleFailedAndFullAttemptsCannotConsumeTheRecord() {
        Tab a = add("A"), hidden = add("hidden"); hidden.isPrivate = true;
        close(add("B"));
        assertFalse(workspace.canReopen(hidden));
        assertThrows(IllegalStateException.class,() -> reopen(hidden));
        assertThrows(IllegalStateException.class,() -> workspace.reopen(a,"stale",next -> fail()));
        assertThrows(IllegalArgumentException.class,() -> workspace.reopen(a,a.id,next -> { throw new IllegalArgumentException(); }));
        assertEquals(List.of(a,hidden),tabs);
        while (tabs.size() < SessionState.TAB_LIMIT) add("more");
        assertFalse(workspace.canReopen(a));
        assertThrows(IllegalStateException.class,() -> workspace.reopen(a,a.id,next -> fail()));
        tabs.remove(tabs.size()-1);
        assertTrue(workspace.canReopen(a)); assertEquals("B",reopen(a).title);
        assertEquals(SessionState.TAB_LIMIT,tabs.size()); assertFalse(workspace.canReopen(a));
    }
    @Test public void tenRecentRecordsAreLifoAndHistoryDeletionForgetsEveryCopy() {
        Tab a = add("A");
        for (int i = 0; i < 12; i++) close(add(Integer.toString(i)));
        for (int i = 11; i >= 2; i--) assertEquals(Integer.toString(i),reopen(a).title);
        assertFalse(workspace.canReopen(a));
        close(add("A")); close(add("B")); close(add("A"));
        workspace.forget(a.url);
        assertEquals("B",reopen(a).title); assertFalse(workspace.canReopen(a));
        close(add("C")); workspace.clear(); assertFalse(workspace.canReopen(a));
    }
}
