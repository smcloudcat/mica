package com.mica.browser.update;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import com.mica.browser.app.Logs;
import com.mica.browser.app.AppExecutors;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 应用内检查更新：查询 GitHub Releases，并按 ABI 选出要下载的 APK。
 *
 * 查询按「直连 API → 多个镜像」顺序进行，任何一个源超时、被限流（403/429）
 * 或返回内容不可解析都会自动换下一个源，全部失败才报错。
 */
public final class UpdateChecker {

    public static final String REPO = "smcloudcat/mica";
    public static final String RELEASE_PAGE = "https://github.com/" + REPO + "/releases/latest";

    private static final String API = "https://api.github.com/repos/" + REPO + "/releases/latest";

    /** 查询源：第 1 个直连，其余是反向代理镜像；{url} 会被替换成 API 地址。 */
    private static final String[] SOURCES = {
            API,
            "https://gh-proxy.com/" + API,
            "https://ghfast.top/" + API,
            "https://api.kkgithub.com/repos/" + REPO + "/releases/latest",
            "https://ghproxy.net/" + API,
    };

    /** Per-source connect cap; one 20-second task budget covers all sources and redirects. */
    private static final int TIMEOUT_MS = 6000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public interface Callback {
        void onResult(Result r);
    }

    public static final class Result {
        public boolean ok;
        public String error;
        /** 实际命中的查询源（用于判断是否走了镜像）。 */
        public String source;
        public String tag;          // v1.0.0
        public String version;      // 1.0.0
        public String name;
        public String notes;
        public String pageUrl;
        public String publishedAt;
        public String apkName;
        public String apkUrl;
        public long apkSize;
        /** Optional GitHub asset digest; mirror metadata is not an independent authenticity proof. */
        public String apkSha256;
        /** 完整版资产（精简版用来升级到含内核的包）。 */
        public String fullApkName;
        public String fullApkUrl;
        public long fullApkSize;
        public String fullApkSha256;
        /** 当前安装的是否为精简版（无内置内核）。 */
        public boolean lite;
        public boolean newer;
        public String currentVersion;
    }

    private UpdateChecker() {}

    /** 当前安装版本（取 PackageManager，避免和 BuildConfig 脱节）。 */
    public static String currentVersion(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Throwable e) {
            return "1.0.0";
        }
    }

    /** 本机优先的 APK 架构后缀。 */
    public static String abiSuffix() {
        String[] abis = Build.SUPPORTED_ABIS;
        String first = abis != null && abis.length > 0 ? abis[0] : "";
        if (first.contains("arm64")) return "arm64";
        if (first.contains("x86_64")) return "x86_64";
        // 32 位设备没有对应安装包，按主力架构给 arm64
        return first.contains("x86") ? "x86_64" : "arm64";
    }

    public static UpdateTask check(Context context, Callback cb) {
        final UpdateTask task = new UpdateTask(20000);
        final Context app = context.getApplicationContext();
        final String current = currentVersion(app);
        AppExecutors.run(() -> {
            Result best = null;
            StringBuilder tried = new StringBuilder();
            for (String src : SOURCES) {
                if (task.isStopped()) break;
                try {
                    Result r = fetch(src, current, app, task);
                    if (r != null && r.ok) {
                        r.source = src;
                        best = r;
                        break;
                    }
                    tried.append(src).append("：")
                            .append(r == null ? I18n.s(R.string.p34_module_no_response) : r.error).append('\n');
                } catch (Throwable e) {
                    tried.append(src).append("：").append(brief(e)).append('\n');
                }
            }
            if (task.isStopped()) {
                best = null;
                tried.append(I18n.s(R.string.update_network_deadline));
            }
            if (best == null) {
                Result fail = new Result();
                fail.ok = false;
                fail.currentVersion = current;
                fail.error = I18n.s(R.string.p34_module_sources_failed_detail, tried.toString().trim());
                best = fail;
            }
            final Result out = best;
            task.finish();
            MAIN.post(() -> { if (!task.isCancelled()) cb.onResult(out); });
        });
        return task;
    }

    // ---------------------------------------------------------------- 单个源

    private static Result fetch(String source, String current, Context ctx, UpdateTask task) throws Exception {
        HttpURLConnection conn = UpdateTransport.open(source, TIMEOUT_MS, task);
        try {
            int code = conn.getResponseCode();
            String body = read(conn.getInputStream(), 512 * 1024, task);
            task.check();
            Result r = new Result();
            r.currentVersion = current;
            if (code == 403 || code == 429) {
                r.ok = false;
                r.error = I18n.s(R.string.p34_module_http_denied, code);
                return r;
            }
            if (code != 200 || body == null || !body.trim().startsWith("{")) {
                r.ok = false;
                r.error = I18n.s(R.string.p34_module_http_not_json, code);
                return r;
            }
            JSONObject o = new JSONObject(body);
            r.tag = o.optString("tag_name", "");
            if (r.tag.isEmpty()) {
                r.ok = false;
                r.error = I18n.s(R.string.p34_module_missing_tag);
                return r;
            }
            r.version = r.tag.startsWith("v") ? r.tag.substring(1) : r.tag;
            r.name = o.optString("name", r.tag);
            r.notes = o.optString("body", "");
            r.pageUrl = RELEASE_PAGE; // Untrusted release JSON must not supply arbitrary navigation.
            r.publishedAt = o.optString("published_at", "");
            r.newer = compare(r.version, current) > 0;
            r.lite = !com.mica.browser.proxy.MihomoCore.bundled(ctx);

            // 资产按约定命名区分形态与架构，严格匹配不跨形态回退：
            // 精简版不能自动拉走完整版（体积差 3 倍），完整版也不该被降级成精简版。
            String abi = abiSuffix();
            JSONArray assets = o.optJSONArray("assets");
            List<String> names = new ArrayList<>();
            List<JSONObject> rows = new ArrayList<>();
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String nm = a.optString("name", "");
                    if (nm.isEmpty() || a.optString("browser_download_url", "").isEmpty()) continue;
                    names.add(nm);
                    rows.add(a);
                }
            }
            int fi = ReleaseAsset.pick(names, abi, false);
            if (fi >= 0) {
                JSONObject a = rows.get(fi);
                r.fullApkName = names.get(fi);
                r.fullApkUrl = a.optString("browser_download_url", "");
                r.fullApkSize = a.optLong("size", 0);
                UpdatePolicy.requireHttps(r.fullApkUrl);
                r.fullApkSha256 = UpdatePolicy.sha256(a.isNull("digest") ? "" : a.optString("digest", ""));
            }
            int ci = ReleaseAsset.pick(names, abi, r.lite);
            if (ci >= 0) {
                JSONObject a = rows.get(ci);
                r.apkName = names.get(ci);
                r.apkUrl = a.optString("browser_download_url", "");
                r.apkSize = a.optLong("size", 0);
                UpdatePolicy.requireHttps(r.apkUrl);
                r.apkSha256 = UpdatePolicy.sha256(a.isNull("digest") ? "" : a.optString("digest", ""));
            }
            r.ok = true;
            return r;
        } finally {
            task.detach(conn);
            try {
                conn.disconnect();
            } catch (Throwable e) {
                Logs.d("update", "断开查询连接失败", e);
            }
        }
    }

    private static String read(InputStream in, int limit, UpdateTask task) {
        if (in == null) return null;
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                task.check();
                if (bos.size() + n > limit) throw new java.io.IOException("Update metadata exceeds limit");
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable e) {
            return null;
        } finally {
            try {
                in.close();
            } catch (Throwable e) {
                Logs.d("update", "关闭查询输入流失败", e);
            }
        }
    }

    private static String brief(Throwable e) {
        String m = e.getClass().getSimpleName();
        String s = e.getMessage();
        return s == null ? m : m + "（" + (s.length() > 60 ? s.substring(0, 60) : s) + "）";
    }

    // ---------------------------------------------------------------- 版本比较

    /** 语义化版本比较：数字段逐级比较，预发布后缀小于同号正式版。 */
    public static int compare(String a, String b) {
        String av = a == null ? "" : a.trim();
        String bv = b == null ? "" : b.trim();
        if (av.startsWith("v") || av.startsWith("V")) av = av.substring(1);
        if (bv.startsWith("v") || bv.startsWith("V")) bv = bv.substring(1);

        String aPre = "";
        String bPre = "";
        int ai = av.indexOf('-');
        if (ai >= 0) {
            aPre = av.substring(ai + 1);
            av = av.substring(0, ai);
        }
        int bi = bv.indexOf('-');
        if (bi >= 0) {
            bPre = bv.substring(bi + 1);
            bv = bv.substring(0, bi);
        }

        String[] ap = av.split("\\.");
        String[] bp = bv.split("\\.");
        int n = Math.max(ap.length, bp.length);
        for (int i = 0; i < n; i++) {
            int x = i < ap.length ? num(ap[i]) : 0;
            int y = i < bp.length ? num(bp[i]) : 0;
            if (x != y) return x > y ? 1 : -1;
        }
        if (aPre.isEmpty() && bPre.isEmpty()) return 0;
        if (aPre.isEmpty()) return 1;
        if (bPre.isEmpty()) return -1;
        return aPre.compareTo(bPre);
    }

    private static int num(String s) {
        try {
            return Integer.parseInt(s.replaceAll("[^0-9]", ""));
        } catch (Throwable e) {
            return 0;
        }
    }

    /** 供调试/日志用的源列表。 */
    public static List<String> sources() {
        return new ArrayList<>(java.util.Arrays.asList(SOURCES));
    }

    /** 下载链接也支持走镜像（直连失败时用户可自行替换域名）。 */
    public static String mirrorOf(String url, String mirrorPrefix) {
        if (url == null) return null;
        if (mirrorPrefix == null || mirrorPrefix.isEmpty()) return url;
        return mirrorPrefix + url;
    }
}
