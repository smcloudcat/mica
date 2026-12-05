import io

p = 'app/src/main/java/com/mica/browser/MainActivity.java'
s = io.open(p, encoding='utf-8').read()

s = s.replace("import com.mica.browser.browser.BrowserTab;",
              "import com.mica.browser.app.IntentRouter;\n"
              "import com.mica.browser.browser.BrowserTab;\n"
              "import com.mica.browser.net.DnsCoordinator;\n"
              "import com.mica.browser.net.ProxyCoordinator;")

start = s.index("    public void startDnsService(String id, String mode, String ip, String doh, String label) {")
end = s.index("    // ---------------------------------------------------------------- BrowserFactory.Host")
s = s[:start] + (
    "    public void startDnsService(String id, String mode, String ip, String doh, String label) {\n"
    "        dns.start(id, mode, ip, doh, label);\n"
    "    }\n\n"
    "    public void stopDnsService() {\n"
    "        dns.stop();\n"
    "    }\n\n"
) + s[end:]

old_vpn = (
    "        if (requestCode == REQ_VPN) {\n"
    "            if (resultCode == RESULT_OK && pendingVpnAction != null) {\n"
    "                pendingVpnAction.run();\n"
    "                toast(\"\u6b63\u5728\u542f\u52a8 DNS \u4ee3\u7406\u2026\");\n"
    "            } else {\n"
    "                toast(\"\u672a\u6388\u6743 VPN\uff0cDNS \u5207\u6362\u9700\u8981\u8be5\u6743\u9650\");\n"
    "            }\n"
    "            pendingVpnAction = null;\n"
    "            return;\n"
    "        }"
)
new_vpn = "        if (dns.onActivityResult(requestCode, resultCode)) return;"
assert old_vpn in s, "vpn block not found"
s = s.replace(old_vpn, new_vpn)

old_handle = (
    "    private void handleIntent(Intent intent, boolean openInNewTab) {\n"
    "        if (intent == null || intent.getData() == null) return;\n"
    "        String url = intent.getData().toString();\n"
    "        new android.os.Handler(getMainLooper()).postDelayed(() -> {\n"
    "            // \u51b7\u542f\u52a8\u6062\u590d\u4e86\u65e7\u6807\u7b7e\u65f6\uff0c\u5916\u90e8\u94fe\u63a5\u53e6\u5f00\u4e00\u9875\uff0c\u4e0d\u8986\u76d6\u7528\u6237\u539f\u6765\u6b63\u5728\u770b\u7684\u9875\u9762\n"
    "            if (openInNewTab) loadUrlInNewTab(url);\n"
    "            else loadUrl(url);\n"
    "        }, 220);\n"
    "    }\n"
)
assert old_handle in s, "handleIntent not found"
s = s.replace(old_handle, "")

s = s.replace("        handleIntent(intent, false);", "        intentRouter.handle(intent, false);")

old_ext = (
    "    public void onExternalScheme(String url) {\n"
    "        try {\n"
    "            Intent i = url.startsWith(\"intent:\") ? Intent.parseUri(url, Intent.URI_INTENT_SCHEME)\n"
    "                    : new Intent(Intent.ACTION_VIEW, Uri.parse(url));\n"
    "            i.addCategory(Intent.CATEGORY_BROWSABLE);\n"
    "            startActivity(i);\n"
    "        } catch (Exception e) {\n"
    "            toast(\"\u65e0\u6cd5\u6253\u5f00\u8be5\u94fe\u63a5\");\n"
    "        }\n"
    "    }"
)
new_ext = (
    "    public void onExternalScheme(String url) {\n"
    "        intentRouter.openExternal(url);\n"
    "    }\n\n"
    "    // ---------------------------------------------------------------- \u534f\u8c03\u5668\u56de\u8c03\n\n"
    "    @Override\n"
    "    public void openUrl(String url) {\n"
    "        loadUrl(url);\n"
    "    }\n\n"
    "    @Override\n"
    "    public void openUrlInNewTab(String url) {\n"
    "        loadUrlInNewTab(url);\n"
    "    }\n\n"
    "    /** \u4ee3\u7406\u72b6\u6001/\u5206\u6d41\u53d8\u4e86\uff1a\u9996\u9875\u6458\u8981 + \u6240\u6709 WebView \u7684\u4ee3\u7406\u8bbe\u7f6e\u3002 */\n"
    "    @Override\n"
    "    public void onProxyChanged() {\n"
    "        updateHomeStatus();\n"
    "        applyWebSettings();\n"
    "    }\n\n"
    "    @Override\n"
    "    public void onDnsStateChanged() {\n"
    "        updateHomeStatus();\n"
    "    }"
)
assert old_ext in s, "onExternalScheme not found"
s = s.replace(old_ext, new_ext)

io.open(p, 'w', encoding='utf-8').write(s)
print("ok")
