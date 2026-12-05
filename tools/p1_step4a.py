import io

p = 'app/src/main/java/com/mica/browser/MainActivity.java'
s = io.open(p, encoding='utf-8').read()

# ---- 接口与 import
s = s.replace("        TabManager.Host, Navigator.Host, SheetHost.Host {",
              "        TabManager.Host, Navigator.Host, SheetHost.Host, ChromeController.Host {")
s = s.replace("import com.mica.browser.ui.SheetHost;",
              "import com.mica.browser.ui.ChromeController;\nimport com.mica.browser.ui.SheetHost;")

# ---- 字段：去掉所有工具栏视图与相关状态
old_fields = '''    private FrameLayout topBar;
    private LinearLayout topRow;
    private FrameLayout bottomBar;
    private FrameLayout pill;
    private EditText address;
    private IconView securityIcon;
    private FrameLayout securityWrap;
    private IconView refreshIcon;
    private View progressLine;
    private FrameLayout tabBtn;
    private TextView tabCount;
    private IconView backIcon, forwardIcon, starIcon, tabBarIcon;

    private TabManager tabManager;
    private Navigator navigator;

    private int statusBarHeight;
    private int navBarHeight;

    private SheetHost sheets;
    private TabsOverlay tabsOverlay;

    private boolean barsHidden;
    private int scrollAcc;
'''
new_fields = '''    private TabManager tabManager;
    private Navigator navigator;
    private ChromeController chrome;

    private SheetHost sheets;
    private TabsOverlay tabsOverlay;

'''
assert old_fields in s, "fields block changed"
s = s.replace(old_fields, new_fields)

# ---- onCreate 里旧的 insets 预取
s = s.replace("        statusBarHeight = resDimen(\"status_bar_height\", 24);\n"
              "        navBarHeight = resDimen(\"navigation_bar_height\", 24);\n", "")

io.open(p, 'w', encoding='utf-8').write(s)
print("ok")
