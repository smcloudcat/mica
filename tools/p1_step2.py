import io

p = 'app/src/main/java/com/mica/browser/MainActivity.java'
s = io.open(p, encoding='utf-8').read()

# 类声明加 TabManager.Host
s = s.replace(
    "        IntentRouter.Host, DnsCoordinator.Host, ProxyCoordinator.Host {",
    "        IntentRouter.Host, DnsCoordinator.Host, ProxyCoordinator.Host,\n"
    "        TabManager.Host {")

# import
s = s.replace("import com.mica.browser.browser.BrowserTab;",
              "import com.mica.browser.browser.BrowserTab;\nimport com.mica.browser.browser.TabManager;")

# 字段
s = s.replace(
    "    private final List<BrowserTab> tabs = new ArrayList<>();\n"
    "    private int currentIndex = -1;",
    "    private TabManager tabManager;")

# onCreate 初始化
s = s.replace(
    "        intentRouter = new IntentRouter(this, this);",
    "        tabManager = new TabManager(this, this, this);\n"
    "        intentRouter = new IntentRouter(this, this);")

# 用薄壳替换「标签管理」到 syncErrorView 之前的整段
start = s.index("    // ---------------------------------------------------------------- 标签管理")
end = s.index("    /** 让错误占位页与当前标签页的错误状态保持一致。 */")
shell = '''    // ---------------------------------------------------------------- 标签管理（薄壳）

    private BrowserTab current() {
        return tabManager.current();
    }

    /** 给面板读当前页状态用。 */
    public BrowserTab currentTab() {
        return tabManager.current();
    }

    public List<BrowserTab> tabs() {
        return tabManager.all();
    }

    public int currentIndex() {
        return tabManager.currentIndex();
    }

    public Theme theme() {
        return theme;
    }

    public boolean isDark() {
        return dark;
    }

    public void newTab(boolean incognito) {
        tabManager.newTab(incognito);
    }

    public void selectTab(int index) {
        tabManager.select(index);
    }

    public void closeTab(int index) {
        tabManager.close(index);
    }

    public void closeAllTabs() {
        tabManager.closeAll();
    }

    public void reopenAsIncognito() {
        tabManager.reopenAsIncognito();
    }

    /** 从数据库恢复上次的标签；false 表示需要新建一个。 */
    private boolean restoreTabs() {
        return tabManager.restore();
    }

    /** 进程随时可能被回收，退到后台前先把标签快照落盘。 */
    private void saveTabs() {
        tabManager.save();
    }

'''
s = s[:start] + shell + s[end:]

# 其余裸引用
s = s.replace(": tabs)", ": tabManager.all())")
s = s.replace("tabs.size()", "tabManager.all().size()")
s = s.replace("tabs.indexOf(tab)", "tabManager.all().indexOf(tab)")

# onRenderGone 整体委托
start = s.index("    public void onRenderGone(BrowserTab tab) {")
end = s.index("    // ---------------------------------------------------------------- HomeView.Listener")
s = s[:start] + (
    "    public void onRenderGone(BrowserTab tab) {\n"
    "        tabManager.onRenderGone(tab);\n"
    "    }\n\n") + s[end:]

# createWindowWebView 用 TabManager
old = '''    public WebView createWindowWebView(BrowserTab from) {
        BrowserTab nt = new BrowserTab(System.nanoTime(), from != null && from.incognito);
        nt.web = BrowserFactory.create(this, nt, this);
        nt.isHome = false;
        tabManager.all().add(nt);
        int idx = tabManager.all().size() - 1;
        new android.os.Handler(getMainLooper()).post(() -> selectTab(idx));
        return nt.web;
    }'''
new = '''    public WebView createWindowWebView(BrowserTab from) {
        BrowserTab nt = tabManager.createWindowTab(from);
        int idx = tabManager.all().size() - 1;
        new android.os.Handler(getMainLooper()).post(() -> tabManager.select(idx));
        return nt.web;
    }'''
if old in s:
    s = s.replace(old, new)
else:
    print("WARN createWindowWebView pattern not found")

# TabManager.Host 实现，插在协调器回调之前
anchor = "    // ---------------------------------------------------------------- 协调器回调"
host_impl = '''    // ---------------------------------------------------------------- TabManager 回调

    @Override
    public ViewGroup contentHost() {
        return contentHost;
    }

    @Override
    public void onTabSelected(BrowserTab tab) {
        home.setVisibility(tab != null && tab.isHome ? View.VISIBLE : View.GONE);
        syncErrorView();
        updateChrome();
        Backdrop.requestRefresh();
    }

    @Override
    public void onTabCountChanged() {
        if (tabCount != null) tabCount.setText(String.valueOf(tabManager.all().size()));
    }

'''
s = s.replace(anchor, host_impl + anchor)

io.open(p, 'w', encoding='utf-8').write(s)
print("ok")
