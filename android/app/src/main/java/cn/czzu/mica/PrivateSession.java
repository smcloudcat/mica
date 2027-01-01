package cn.czzu.mica;

import android.view.View;
import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.webkit.Profile;
import androidx.webkit.ProfileStore;
import androidx.webkit.WebStorageCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import java.util.ArrayList;
import java.util.UUID;

/** UI thread only. Never select or clear the default WebView profile. */
final class PrivateSession {
    private static final String PREFIX = "mica_private_";
    private ProfileStore store;
    private String name;
    private boolean workersBlocked;

    void initialize() {
        try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return;
            store = ProfileStore.getInstance();
            // Crash recovery: enumerate names only. Loading a Profile can prevent its deletion.
            for (String stale : new ArrayList<>(store.getAllProfileNames())) {
                if (owned(stale)) remove(stale);
            }
        } catch (RuntimeException unavailable) { store = null; }
    }
    static boolean owned(String value) {
        return value != null && value.matches(PREFIX + "[0-9a-f]{32}");
    }
    boolean available() { return store != null; }
    void begin() {
        if (!available()) throw new IllegalStateException("系统 WebView 不支持独立配置，请更新后再试");
        if (name == null) name = PREFIX + UUID.randomUUID().toString().replace("-", "");
    }
    void bind(WebView view) {
        if (!available() || !owned(name)) throw new IllegalStateException("无痕会话已结束");
        // First call on the new WebView, before settings, navigation or attachment.
        WebViewCompat.setProfile(view, name);
        if (workersBlocked) blockWorkers(true);
        view.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        view.setSaveEnabled(false);
        view.getSettings().setCacheMode(WebSettings.LOAD_NO_CACHE);
    }
    void blockWorkers(boolean block) {
        workersBlocked = block;
        if (store == null || name == null) return;
        Profile profile = store.getProfile(name);
        if (profile != null) profile.getServiceWorkerController().getServiceWorkerWebSettings().setBlockNetworkLoads(block);
    }
    boolean end() {
        String retired = name;
        name = null; // A later group always gets a fresh ID even during async cleanup.
        return retired == null || remove(retired);
    }
    private boolean remove(String retired) {
        if (!owned(retired) || store == null) return false;
        try {
            store.deleteProfile(retired); // false means no such profile.
            return true;
        } catch (RuntimeException stillLoaded) {
            // Some providers retain the Profile until process exit. Target only the
            // retired profile, then retry deleting the container on the next launch.
            try {
                Profile old = store.getProfile(retired);
                if (old == null) return true;
                if (!retired.equals(old.getName())) return false;
                if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
                    WebStorageCompat.deleteBrowsingData(old.getWebStorage(), () -> {});
                } else {
                    old.getCookieManager().removeAllCookies(null);
                    old.getWebStorage().deleteAllData();
                }
            } catch (RuntimeException unavailable) { /* Never fall back to global deletion. */ }
            return false;
        }
    }
}
