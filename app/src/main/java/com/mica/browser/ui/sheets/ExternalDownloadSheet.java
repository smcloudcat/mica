package com.mica.browser.ui.sheets;

import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.app.AppExecutors;
import com.mica.browser.download.ExternalDownloader;
import com.mica.browser.download.ExternalProbeOwner;
import com.mica.browser.update.UpdateTask;
import com.mica.browser.i18n.I18n;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;

import java.util.ArrayList;
import java.util.List;

/**
 * 外部下载器（Felldl 等）接管设置。
 *
 * <p>Felldl 官方只发布了 Chrome MV3 扩展，扩展依赖 {@code chrome.downloads} 等宿主 API，
 * 本浏览器的插件体系没有这些 API、格式也不兼容，所以扩展装不进来。这个面板直接对接它的
 * 本地 HTTP 接口，效果一样但少一层依赖。</p>
 *
 * <p>所有字段都是「改完点保存才生效」：端口写错了不至于一边打字一边影响真实下载。</p>
 */
public final class ExternalDownloadSheet {

    private ExternalDownloadSheet() {}

    public static void show(MainActivity a, Theme t) {
        Sheet sheet = new Sheet(a, t);
        sheet.title(I18n.s(R.string.extdl_title));
        sheet.maxHeightRatio(0.92f);
        LinearLayout body = sheet.body();
        ExternalProbeOwner owner = new ExternalProbeOwner();
        sheet.onDismiss(owner::close);
        body.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { }
            @Override public void onViewDetachedFromWindow(View v) { owner.close(); }
        });
        body.setPadding(Ui.dpi(a, 20), 0, Ui.dpi(a, 20), Ui.dpi(a, 24));
        body.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);

        TextView desc = Ui.text(a, I18n.s(R.string.extdl_description), 13f, t.textSecondary);
        desc.setLineSpacing(Ui.dp(a, 3), 1f);
        body.addView(desc);
        TextView warning = Ui.text(a, I18n.s(R.string.extdl_local_service_warning),
                13f, t.textSecondary);
        warning.setPadding(0, Ui.dpi(a, 12), 0, 0);
        body.addView(warning);

        // ---- 启用开关
        Widgets.Toggle toggle = new Widgets.Toggle(a)
                .colors(t.accent, t.dark ? 0x33FFFFFF : 0x22000000, 0xFFFFFFFF)
                .checked(ExternalDownloader.enabled(a))
                .label(I18n.s(R.string.extdl_enable));
        LinearLayout toggleRow = Widgets.row(a, t, Icons.DOWNLOAD,
                I18n.s(R.string.extdl_enable), I18n.s(R.string.extdl_enable_sub), toggle, null);
        // Toggle 自己不可点击（只是可聚焦的自绘视图，SettingsSheet 也是在外面绑 listener），
        // 这里必须显式绑一份，否则点开关本体不会有任何反应。
        toggle.setOnClickListener(v -> toggle.set(!toggle.isChecked()));
        toggleRow.setOnClickListener(v -> toggle.set(!toggle.isChecked()));
        Ui.addRipple(toggleRow, Ui.round(0x00000000, Ui.dpi(a, 14)),
                t.dark ? 0x18FFFFFF : 0x0D000000);
        body.addView(toggleRow);

        Widgets.Toggle cookies = new Widgets.Toggle(a)
                .colors(t.accent, t.dark ? 0x33FFFFFF : 0x22000000, 0xFFFFFFFF)
                .checked(ExternalDownloader.shareCookies(a))
                .label(I18n.s(R.string.extdl_share_cookies));
        LinearLayout cookieRow = Widgets.row(a, t, Icons.DOWNLOAD,
                I18n.s(R.string.extdl_share_cookies),
                I18n.s(R.string.extdl_share_cookies_sub), cookies, null);
        cookies.setOnClickListener(v -> cookies.set(!cookies.isChecked()));
        cookieRow.setOnClickListener(v -> cookies.set(!cookies.isChecked()));
        Ui.addRipple(cookieRow, Ui.round(0x00000000, Ui.dpi(a, 14)),
                t.dark ? 0x18FFFFFF : 0x0D000000);
        body.addView(cookieRow);

        EditText port = field(a, t, body, R.string.extdl_port,
                InputType.TYPE_CLASS_NUMBER,
                String.valueOf(ExternalDownloader.port(a)), 0);
        EditText token = field(a, t, body, R.string.extdl_token,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                "", R.string.extdl_token_hint);
        token.setSaveEnabled(false);
        EditText skip = field(a, t, body, R.string.extdl_skip_exts,
                InputType.TYPE_CLASS_TEXT,
                ExternalDownloader.skipExts(a), R.string.extdl_skip_exts_hint);

        TextView status = Ui.text(a, "", 13f, t.textSecondary);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(0, Ui.dpi(a, 14), 0, 0);
        body.addView(status);

        List<View> controls = new ArrayList<>();
        controls.add(toggle);
        controls.add(toggleRow);
        controls.add(cookies);
        controls.add(cookieRow);
        controls.add(port);
        controls.add(token);
        controls.add(skip);
        TextView probe = action(a, t, body, R.string.extdl_probe);
        TextView save = action(a, t, body, R.string.extdl_save);
        controls.add(probe);
        controls.add(save);

        probe.setOnClickListener(v -> {
            int p = parsePort(port.getText().toString());
            if (p <= 0) {
                status.setText(I18n.s(R.string.extdl_invalid_port));
                return;
            }
            UpdateTask task = owner.begin();
            if (task == null) return;
            status.setText(I18n.s(R.string.extdl_probing));
            for (View c : controls) c.setEnabled(false);
            AppExecutors.io().execute(() -> {
                // 探测也要按界面上填的端口来，而不是已保存的那份
                ExternalDownloader.PingResult r;
                try {
                    r = ExternalDownloader.pingWithPort(p, task);
                } finally {
                    task.finish();
                }
                AppExecutors.main(() -> {
                    if (!owner.complete(task) || !sheet.isShown()
                            || a.isDestroyed() || a.isFinishing()) return;
                    for (View c : controls) c.setEnabled(true);
                    if (r.ok) {
                        status.setText(I18n.s(R.string.extdl_probe_ok,
                                r.version.isEmpty() ? "Felldl" : "Felldl " + r.version));
                    } else {
                        status.setText(I18n.s(R.string.extdl_probe_fail, p));
                    }
                });
            });
        });

        save.setOnClickListener(v -> {
            int p = parsePort(port.getText().toString());
            if (p <= 0) {
                status.setText(I18n.s(R.string.extdl_invalid_port));
                return;
            }
            UpdateTask task = owner.begin();
            if (task == null) return;
            final String tokenValue = token.getText().toString();
            final String skipValue = skip.getText().toString();
            final boolean enabled = toggle.isChecked();
            final boolean shareCookies = cookies.isChecked();
            for (View c : controls) c.setEnabled(false);
            AppExecutors.io().execute(() -> {
                boolean saved = false;
                try {
                    task.check();
                    ExternalDownloader.setToken(a.getApplicationContext(), tokenValue);
                    ExternalDownloader.setEnabled(a.getApplicationContext(), enabled);
                    ExternalDownloader.setShareCookies(a.getApplicationContext(), shareCookies);
                    ExternalDownloader.setPort(a.getApplicationContext(), p);
                    ExternalDownloader.setSkipExts(a.getApplicationContext(), skipValue);
                    saved = true;
                } catch (Exception failure) {
                    // Never log exceptions that could include credentials or an endpoint URL.
                } finally {
                    task.finish();
                }
                final boolean success = saved;
                AppExecutors.main(() -> {
                    if (!owner.complete(task) || !sheet.isShown()
                            || a.isDestroyed() || a.isFinishing()) return;
                    for (View c : controls) c.setEnabled(true);
                    status.setText(I18n.s(success ? R.string.extdl_saved : R.string.extdl_token_save_failed));
                    if (success) a.toast(I18n.s(R.string.extdl_saved));
                });
            });
        });

        sheet.show();
        // Keep save disabled until credentials are loaded: a failed load must not become
        // an empty-token overwrite. Closing the sheet invalidates this owner's callback.
        for (View c : controls) c.setEnabled(false);
        UpdateTask loading = owner.begin();
        if (loading != null) AppExecutors.io().execute(() -> {
            String loaded = null;
            try {
                loading.check();
                loaded = ExternalDownloader.token(a.getApplicationContext());
            } catch (Exception failure) {
                // Deliberately omit secret-bearing exception details.
            } finally {
                loading.finish();
            }
            final String value = loaded;
            AppExecutors.main(() -> {
                if (!owner.complete(loading) || !sheet.isShown()
                        || a.isDestroyed() || a.isFinishing()) return;
                if (value == null) {
                    status.setText(I18n.s(R.string.extdl_token_load_failed));
                    // Reopen to retry; never let an unreadable token be overwritten.
                    return;
                }
                token.setText(value);
                for (View c : controls) c.setEnabled(true);
            });
        });
    }

    private static int parsePort(String raw) {
        try {
            int p = Integer.parseInt(raw == null ? "" : raw.trim());
            return p >= 1 && p <= 65535 ? p : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static EditText field(MainActivity a, Theme t, LinearLayout body,
                                  int label, int type, String value, int hintRes) {
        TextView title = Ui.text(a, I18n.s(label), 13f, t.textSecondary);
        title.setPadding(0, Ui.dpi(a, 12), 0, 0);
        body.addView(title);
        EditText edit = new EditText(a);
        edit.setId(View.generateViewId());
        edit.setSingleLine(true);
        edit.setInputType(type);
        edit.setText(value == null ? "" : value);
        edit.setTextColor(t.textPrimary);
        edit.setTextSize(14f);
        edit.setContentDescription(I18n.s(label));
        edit.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        body.addView(edit, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(a, 52)));
        title.setLabelFor(edit.getId());
        if (hintRes != 0) {
            TextView hint = Ui.text(a, I18n.s(hintRes), 11.5f, t.textTertiary);
            hint.setPadding(0, Ui.dpi(a, 4), 0, 0);
            body.addView(hint);
        }
        return edit;
    }

    private static TextView action(MainActivity a, Theme t, LinearLayout body, int label) {
        TextView button = Ui.boldText(a, I18n.s(label), 14f, t.accent);
        button.setPadding(0, Ui.dpi(a, 14), 0, Ui.dpi(a, 14));
        button.setFocusable(true);
        body.addView(button);
        return button;
    }
}
