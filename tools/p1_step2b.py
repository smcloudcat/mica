import io

p = 'app/src/main/java/com/mica/browser/MainActivity.java'
s = io.open(p, encoding='utf-8').read()

start = s.index("    public void closeTab(int index) {")
end = s.index("    private void updateChrome() {")
s = s[:start] + s[end:]

# createWindowWebView 里残留的旧写法
old = '''    public WebView createWindowWebView(BrowserTab from) {
        BrowserTab nt = new BrowserTab(System.nanoTime(), from != null && from.incognito);
        nt.web = BrowserFactory.create(this, nt, this);
        nt.isHome = false;
        tabs.add(nt);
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
assert old in s, "createWindowWebView still not matched"
s = s.replace(old, new)

io.open(p, 'w', encoding='utf-8').write(s)
print("ok")
