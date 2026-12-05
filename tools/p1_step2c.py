import io

p = 'app/src/main/java/com/mica/browser/MainActivity.java'
s = io.open(p, encoding='utf-8').read()

anchor = '''    public void selectTab(int index) {
        tabManager.select(index);
    }
'''
block = '''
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

    /** 让错误占位页与当前标签页的错误状态保持一致。 */
    private void syncErrorView() {
        if (errorView == null) return;
        BrowserTab t = current();
        if (t == null || t.isHome || !t.error) {
            errorView.hide();
        } else {
            errorView.show(t.errorUrl, t.errorCode, t.errorDesc);
        }
    }

    /** 错误页上的「重新加载」。 */
    private void retryFailedPage() {
        BrowserTab t = current();
        if (t == null || t.web == null) return;
        String url = t.errorUrl != null && !t.errorUrl.isEmpty() ? t.errorUrl : t.url;
        t.error = false;
        if (errorView != null) errorView.hide();
        if (url == null || url.isEmpty()) {
            reload();
            return;
        }
        t.url = url;
        t.web.loadUrl(url);
        updateAddressDisplay();
    }
'''
assert anchor in s
s = s.replace(anchor, anchor + block, 1)

s = s.replace("        tabs.clear();", "        tabManager.all().clear();")

io.open(p, 'w', encoding='utf-8').write(s)
print("ok")
