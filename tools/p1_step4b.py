import io

p = 'app/src/main/java/com/mica/browser/MainActivity.java'
s = io.open(p, encoding='utf-8').read()

# ---- buildUi：建 ChromeController，去掉旧 insets 逻辑
old = '''        buildTopBar();
        buildBottomBar();

        fullscreenHost = new FrameLayout(this);'''
new = '''        chrome = new ChromeController(this, this);
        chrome.build();

        fullscreenHost = new FrameLayout(this);'''
assert old in s
s = s.replace(old, new)

old = '''            statusBarHeight = top > 0 ? top : resDimen("status_bar_height", 24);
            navBarHeight = bottom > 0 ? bottom : resDimen("navigation_bar_height", 24);
            applyInsets();
            return insets;
        });
        applyInsets();
        root.requestApplyInsets();'''
new = '''            chrome.setInsets(top > 0 ? top : resDimen("status_bar_height", 24),
                    bottom > 0 ? bottom : resDimen("navigation_bar_height", 24));
            return insets;
        });
        chrome.setInsets(resDimen("status_bar_height", 24),
                resDimen("navigation_bar_height", 24));
        root.requestApplyInsets();'''
assert old in s
s = s.replace(old, new)

# ---- 删除 applyInsets / buildTopBar / buildBottomBar / navItem
start = s.index("    private void applyInsets() {")
end = s.index("    // ---------------------------------------------------------------- 标签管理")
s = s[:start] + s[end:]

io.open(p, 'w', encoding='utf-8').write(s)
print("ok")
