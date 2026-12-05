import io

p = 'app/src/main/java/com/mica/browser/MainActivity.java'
s = io.open(p, encoding='utf-8').read()

# ---- 接口与 import
s = s.replace(
    "        TabManager.Host {",
    "        TabManager.Host, Navigator.Host, SheetHost.Host {")
s = s.replace("import com.mica.browser.browser.TabManager;",
              "import com.mica.browser.browser.Navigator;\n"
              "import com.mica.browser.browser.TabManager;\n"
              "import com.mica.browser.ui.SheetHost;")

# ---- 字段
s = s.replace("    private Sheet currentSheet;\n", "    private SheetHost sheets;\n")

# ---- onCreate 初始化
s = s.replace("        tabManager = new TabManager(this, this, this);",
              "        tabManager = new TabManager(this, this, this);\n"
              "        navigator = new Navigator(this, this, this);\n"
              "        sheets = new SheetHost(this, this);")
s = s.replace("    private TabManager tabManager;",
              "    private TabManager tabManager;\n    private Navigator navigator;")

# ---- 导航委托：loadUrl / reload / goBack / goForward / goHome / showHome
start = s.index("    public void loadUrl(String url) {")
end = s.index("    // ---------------------------------------------------------------- 工具栏动画")
nav = '''    public void loadUrl(String url) {
        navigator.load(url);
    }

    public void loadUrlInNewTab(String url) {
        navigator.loadInNewTab(url);
    }

    public void reload() {
        navigator.reload();
    }

    public void goBack() {
        navigator.goBack();
    }

    public void goForward() {
        navigator.goForward();
    }

    public void goHome() {
        navigator.showHome();
    }

    /** 内部回首页入口，供错误页 / 返回键复用。 */
    private void showHome() {
        navigator.showHome();
    }

'''
s = s[:start] + nav + s[end:]

# ---- Sheet 编排：showSheet / dismissSheet 与所有 open* 入口
start = s.index("    // ---------------------------------------------------------------- 外部 Sheet")
end = s.index("    public void installPluginPackage() {")
sheet_block = '''    // ---------------------------------------------------------------- 面板

    public void showSheet(Sheet s) {
        sheets.show(s);
    }

    public void dismissSheet() {
        sheets.dismiss();
    }

    public void openMenu() {
        sheets.openMenu();
    }

    /** 保留签名：菜单按钮从锚点弹出，具体定位由 MenuSheet 自己算。 */
    public void openMenuFrom(View anchor) {
        sheets.openMenu();
    }

    public void openTabs() {
        sheets.openTabs();
    }

    public void openSettings() {
        sheets.openSettings();
    }

    public void openDns() {
        sheets.openDns();
    }

    public void openCert() {
        sheets.openCert();
    }

    /** 打开崩溃日志面板。 */
    public void openCrash() {
        sheets.openCrash();
    }

    /** 检查更新：多源查询（直连 + 多个镜像），结果用 UpdateSheet 展示。 */
    public void checkUpdate() {
        sheets.checkUpdate();
    }

    public void openProxy() {
        sheets.openProxy();
    }

    public void openPlugins() {
        sheets.openPlugins();
    }

    public void openDev() {
        sheets.openDev();
    }

'''
s = s[:start] + sheet_block + s[end:]

start = s.index("    public void openBookmarks() {")
end = s.index("    public void toast(String s) {")
s = s[:start] + '''    public void openBookmarks() {
        sheets.openBookmarks();
    }

    public void openHistory() {
        sheets.openHistory();
    }

    public void openDownloads() {
        sheets.openDownloads();
    }

    public void promptUrl(String title, String hint, String initial, PromptSheet.Callback cb) {
        sheets.promptUrl(title, hint, initial, cb);
    }

''' + s[end:]

# ---- 返回键与 onResume 里的面板判断
s = s.replace("        if (currentSheet != null && currentSheet.isShown()) {\n            dismissSheet();",
              "        if (sheets.isShowing()) {\n            sheets.dismiss();")
s = s.replace("        if (currentSheet != null) currentSheet.dismiss();\n        currentSheet = null;",
              "        sheets.dismiss();")

# ---- current() 需要满足接口的 public
s = s.replace("    private BrowserTab current() {", "    public BrowserTab current() {")

# ---- Host 实现（Navigator / SheetHost）
anchor = "    // ---------------------------------------------------------------- 协调器回调"
impl = '''    // ---------------------------------------------------------------- Navigator / SheetHost 回调

    @Override
    public void onDocumentOpened(BrowserTab tab) {
        home.setVisibility(View.GONE);
        if (errorView != null) errorView.hide();
        updateAddressDisplay();
    }

    @Override
    public void onHomeShown() {
        if (errorView != null) errorView.hide();
        home.setVisibility(View.VISIBLE);
        updateChrome();
        updateHomeStatus();
    }

    @Override
    public boolean alive() {
        return !isFinishing() && !isDestroyed();
    }

'''
s = s.replace(anchor, impl + anchor)

io.open(p, 'w', encoding='utf-8').write(s)
print("ok")
