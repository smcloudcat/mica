import io

p = 'app/src/main/java/com/mica/browser/MainActivity.java'
s = io.open(p, encoding='utf-8').read()

# ---- 删除 contentTopInset
start = s.index("    private int contentTopInset() {")
end = s.index("    private int resDimen(String name, int fallbackDp) {")
s = s[:start] + s[end:]

# ---- 删除 updateChrome / updateAddressDisplay / focusAddress / submitAddress（保留 updateHomeStatus）
start = s.index("    private void updateChrome() {")
end = s.index("    public void updateHomeStatus() {")
s = s[:start] + s[end:]

# ---- 删除 setBarsHidden 整段
start = s.index("    public void setBarsHidden(boolean hide) {")
end = s.index("    // ---------------------------------------------------------------- 面板")
s = s[:start] + '''    public void setBarsHidden(boolean hide) {
        chrome.setBarsHidden(hide);
    }

    private void updateChrome() {
        chrome.updateChrome();
    }

    private void updateAddressDisplay() {
        chrome.updateAddressDisplay();
    }

    public void focusAddress() {
        chrome.focusAddress();
    }

''' + s[end:]

# ---- 回调里的 refreshIcon / progressLine / topBar
s = s.replace("        if (refreshIcon != null) refreshIcon.setType(Icons.CLOSE);",
              "        chrome.setRefreshIcon(Icons.CLOSE);")
s = s.replace("        if (refreshIcon != null) refreshIcon.setType(Icons.REFRESH);",
              "        chrome.setRefreshIcon(Icons.REFRESH);")
s = s.replace("        if (progress >= 100 && refreshIcon != null) refreshIcon.setType(Icons.REFRESH);",
              "        if (progress >= 100) chrome.setRefreshIcon(Icons.REFRESH);")

old_progress = '''        int w = topBar.getWidth();
        int px = (int) (w * progress / 100f);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px, Ui.dpi(this, 2));
        lp.gravity = Gravity.BOTTOM;
        progressLine.setLayoutParams(lp);
        progressLine.setAlpha(progress >= 100 ? 0f : 1f);
'''
new_progress = '''        chrome.onProgress(progress);
'''
assert old_progress in s, "progress block changed"
s = s.replace(old_progress, new_progress)

# ---- onScroll 委托
old_scroll = '''        scrollAcc += dy;
        if (scrollAcc > Ui.dpi(this, 24) && !barsHidden) {
            setBarsHidden(true);
            scrollAcc = 0;
        } else if (scrollAcc < -Ui.dpi(this, 12) && barsHidden) {
            setBarsHidden(false);
            scrollAcc = 0;
        }
'''
new_scroll = '''        chrome.onScroll(dy);
'''
assert old_scroll in s, "scroll block changed"
s = s.replace(old_scroll, new_scroll)

io.open(p, 'w', encoding='utf-8').write(s)
print("ok")
