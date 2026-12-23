package cn.czzu.mica;

import cn.czzu.mica.MainActivity.Tab;
import java.util.ArrayDeque;
import java.util.List;
import java.util.function.Consumer;

/** Main-thread tab ordering and an activity-local undo stack. Never retain a closed WebView or its ID. */
final class TabWorkspace {
    private static final int CLOSED_LIMIT = 10;
    private final ArrayDeque<Closed> closed = new ArrayDeque<>();
    private final List<Tab> tabs;

    TabWorkspace(List<Tab> tabs) { this.tabs = tabs; }

    private int boundary() {
        int i = 0;
        while (i < tabs.size() && tabs.get(i).pinned) i++;
        return i;
    }
    void setPinned(Tab tab, boolean pinned) {
        if (tab.isPrivate) throw new IllegalArgumentException("无痕标签页不能固定");
        if (tab.pinned == pinned) return;
        tabs.remove(tab);
        tab.pinned = pinned;
        // The boundary after removal is both the last pinned and the first unpinned slot.
        tabs.add(boundary(),tab);
    }
    void move(Tab tab, Tab target) {
        if (tab == target || tab.pinned != target.pinned) throw new IllegalArgumentException("请在同一固定分组内移动标签页");
        int index = tabs.indexOf(target);
        tabs.remove(tab);
        tabs.add(index,tab);
    }

    private static final class Closed {
        final String url, title;
        final boolean pinned;
        final int index;
        Closed(Tab tab, int index) {
            this.url = tab.url; this.title = SessionState.cleanTitle(tab.title,tab.url);
            this.pinned = tab.pinned; this.index = index;
        }
    }
    void remember(Tab tab, int index) {
        if (tab.isPrivate || !SessionState.webUrl(tab.url) || !SafeHttp.webUrl(tab.url)) return;
        closed.push(new Closed(tab,index));
        if (closed.size() > CLOSED_LIMIT) closed.removeLast();
    }
    void forget(String url) { closed.removeIf(item -> item.url.equals(url)); }
    void clear() { closed.clear(); }
    boolean canReopen(Tab current) {
        return current != null && !current.isPrivate && tabs.size() < SessionState.TAB_LIMIT && !closed.isEmpty();
    }
    Tab reopen(Tab current, String expectedId, Consumer<Tab> prepare) {
        if (current == null || current.isPrivate || !current.id.equals(expectedId)) throw new IllegalStateException("请在当前普通标签页恢复");
        if (tabs.size() >= SessionState.TAB_LIMIT) throw new IllegalStateException("最多同时打开 40 个标签页");
        Closed item = closed.peek();
        if (item == null) throw new IllegalStateException("暂无可恢复的标签页");
        Tab restored = new Tab();
        restored.url = item.url; restored.title = item.title; restored.pinned = item.pinned;
        // Keep the old selection and undo record intact if WebView creation or loadUrl throws.
        prepare.accept(restored);
        int index = item.pinned ? Math.min(item.index,boundary()) : Math.max(item.index,boundary());
        tabs.add(Math.min(tabs.size(),index),restored);
        closed.pop();
        return restored;
    }
}
