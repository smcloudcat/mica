package cn.czzu.mica;

/** External navigation shares the persisted session's unprivileged URL boundary. */
final class BrowserIntent {
    private BrowserIntent() { }

    static String webUrl(String action, String data) {
        return "android.intent.action.VIEW".equals(action) && SessionState.webUrl(data) ? data : null;
    }
}
