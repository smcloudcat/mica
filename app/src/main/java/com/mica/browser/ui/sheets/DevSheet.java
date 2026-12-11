package com.mica.browser.ui.sheets;

import com.mica.browser.app.Logs;
import com.mica.browser.app.AppExecutors;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.data.Prefs;
import com.mica.browser.devtools.DevLog;
import com.mica.browser.devtools.DevTools;
import com.mica.browser.devtools.NetRecord;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;

import org.json.JSONObject;

import java.util.List;

/** 开发者工具：控制台 / 网络 / 元素 / 环境。 */
public final class DevSheet {

    private static final String TAB_CONSOLE = "console";
    private static final String TAB_NET = "network";
    private static final String TAB_ELEMENT = "elements";
    private static final String TAB_ENV = "environment";
    private static final String TAB_TOOLS = "tools";

    private static String tab = TAB_CONSOLE;
    /** 环境信息的最近一次抓取结果（换面板不丢）。 */
    private static JSONObject info;
    private static boolean layoutBounds;
    /** 「查看源码」抓到的 HTML（换面板不丢）。 */
    private static String source;

    private final MainActivity a;
    private final Theme t;
    private final Sheet sheet;
    private final LinearLayout content;

    private DevSheet(MainActivity a, Theme t) {
        this.a = a;
        this.t = t;
        sheet = new Sheet(a, t);
        sheet.title(I18n.s(R.string.p34_dev_title));
        sheet.maxHeightRatio(0.92f);
        content = sheet.body();
        content.setPadding(0, 0, 0, Ui.dpi(a, 20));
        sheet.onDismiss(() -> {
            DevLog.setListener(null);
            DevTools.setPickListener(null);
            DevTools.setReportListener(null);
        });
    }

    public static void show(MainActivity a, Theme t) {
        DevSheet d = new DevSheet(a, t);
        d.build();
        d.sheet.show();
        DevLog.setListener(d::onLogChanged);
        DevTools.setPickListener(() -> a.post(d::build));
        DevTools.setReportListener(() -> a.post(d::build));
    }

    // ---------------------------------------------------------------- 骨架

    private void build() {
        content.removeAllViews();
        content.addView(tabBar());
        content.addView(hintRow());
        String cur = tab;
        if (TAB_CONSOLE.equals(cur)) consoleTab();
        else if (TAB_NET.equals(cur)) netTab();
        else if (TAB_ELEMENT.equals(cur)) elementTab();
        else if (TAB_TOOLS.equals(cur)) toolsTab();
        else envTab();
    }

    private View tabBar() {
        LinearLayout row = Ui.row(a);
        row.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 2), Ui.dpi(a, 16), Ui.dpi(a, 6));
        String[] tabs = {TAB_CONSOLE, TAB_NET, TAB_ELEMENT, TAB_ENV, TAB_TOOLS};
        int[] labels = {R.string.p34_dev_console, R.string.p34_dev_network,
                R.string.p34_dev_elements, R.string.p34_dev_environment, R.string.p34_dev_tools};
        for (int i = 0; i < tabs.length; i++) {
            final String name = tabs[i];
            boolean on = name.equals(tab);
            TextView tv = Ui.boldText(a, I18n.s(labels[i]), 11.5f, on ? 0xFFFFFFFF : t.textSecondary);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, Ui.dpi(a, 9), 0, Ui.dpi(a, 9));
            tv.setSingleLine(true);
            GradientDrawable bg = on
                    ? Ui.gradient(new int[]{t.accent, t.accent2}, Ui.dpi(a, 15))
                    : Ui.round(0x00000000, Ui.dpi(a, 15));
            tv.setBackground(bg);
            tv.setOnClickListener(v -> {
                tab = name;
                build();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) lp.leftMargin = Ui.dpi(a, 6);
            row.addView(tv, lp);
        }
        return row;
    }

    private View hintRow() {
        WebView w = DevTools.currentWeb();
        String url = w == null || w.getUrl() == null ? I18n.s(R.string.p34_dev_no_page) : shortUrl(w.getUrl());
        LinearLayout col = Ui.column(a);
        col.setPadding(Ui.dpi(a, 22), 0, Ui.dpi(a, 22), Ui.dpi(a, 6));
        col.addView(Ui.ellipsize(Ui.text(a, url, 11f, t.textTertiary)));
        return col;
    }

    // ---------------------------------------------------------------- 控制台

    private void consoleTab() {
        content.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_dev_page_logs), I18n.s(R.string.p34_dev_clear), v -> {
            DevLog.clear();
            build();
        }));

        List<DevLog.Entry> logs = DevLog.console();
        LinearLayout card = card();
        TextView tv = monoCard(card);
        content.addView(card);
        if (logs.isEmpty()) {
            tv.setText(I18n.s(R.string.p34_dev_no_logs));
            tv.setTextColor(t.textTertiary);
        } else {
            StringBuilder sb = new StringBuilder();
            int from = Math.max(0, logs.size() - 120);
            for (int i = from; i < logs.size(); i++) {
                DevLog.Entry e = logs.get(i);
                sb.append(e.timeText()).append(' ').append(prefix(e.level)).append(' ')
                        .append(oneLine(e.text)).append('\n');
            }
            tv.setText(sb.toString().trim());
        }

        content.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_dev_execute_js), null, null));
        LinearLayout execCard = Widgets.card(a, t);
        margin(execCard, 16, 0, 16, 0);
        execCard.setPadding(Ui.dpi(a, 14), Ui.dpi(a, 12), Ui.dpi(a, 14), Ui.dpi(a, 12));

        final EditText input = new EditText(a);
        input.setHint("document.title");
        input.setHintTextColor(t.textTertiary);
        input.setTextColor(t.textPrimary);
        input.setTextSize(12.5f);
        input.setTypeface(android.graphics.Typeface.MONOSPACE);
        input.setBackground(Ui.roundStroke(t.dark ? 0x14FFFFFF : 0x0A000000, Ui.dpi(a, 12),
                t.dark ? 0x24FFFFFF : 0x14000000, Ui.dp(a, 0.7f)));
        input.setPadding(Ui.dpi(a, 12), Ui.dpi(a, 10), Ui.dpi(a, 12), Ui.dpi(a, 10));
        input.setMinLines(2);
        input.setMaxLines(6);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        execCard.addView(input);

        LinearLayout actions = Ui.row(a);
        actions.setPadding(0, Ui.dpi(a, 10), 0, 0);
        actions.addView(pill(I18n.s(R.string.p34_dev_run), 0xFFFFFFFF, t.accent, v -> {
            String code = input.getText().toString().trim();
            if (code.isEmpty()) return;
            input.setText("");
            runJs(code);
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        gap.leftMargin = Ui.dpi(a, 8);
        actions.addView(pill(I18n.s(R.string.p34_dev_clear_console), t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary, v -> {
            DevLog.clear();
            build();
        }), gap);
        execCard.addView(actions);
        content.addView(execCard);
    }

    private void runJs(String code) {
        WebView w = DevTools.currentWeb();
        if (w == null) {
            a.toast(I18n.s(R.string.p34_dev_no_execution_page));
            return;
        }
        DevLog.addRaw(DevLog.CMD, "› " + oneLine(code), null);
        String wrapped = "(function(){try{var __r=eval(" + JSONObject.quote(code) + ");"
                + "if(__r===undefined)return 'undefined';"
                + "if(__r===null)return 'null';"
                + "var __t=typeof __r;"
                + "if(__t==='string'||__t==='number'||__t==='boolean')return String(__r);"
                + "try{return JSON.stringify(__r);}catch(e){return String(__r);}"
                + "}catch(e){return 'Uncaught '+(e&&e.message?e.message:e);}})()";
        DevTools.eval(w, wrapped, result -> {
            String text = result == null ? "null" : result;
            // evaluateJavascript 回传的是 JSON 字面量，去掉外层引号与转义
            if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
                try {
                    text = new org.json.JSONArray("[" + text + "]").getString(0);
                } catch (Throwable e) {
                    Logs.d("dev", "反转义 JS 返回值失败", e);
                }
            }
            DevLog.addRaw("result", "‹ " + oneLine(text), null);
            if (TAB_CONSOLE.equals(tab)) build();
        });
    }

    private void onLogChanged() {
        if (!TAB_CONSOLE.equals(tab)) return;
        build();
    }

    // ---------------------------------------------------------------- 网络

    private static final int NET_ROWS = 80;

    private void netTab() {
        List<NetRecord> list = DevLog.net();
        content.addView(Widgets.sectionTitle(a, t,
                I18n.s(R.string.p34_dev_requests_summary, list.size()), I18n.s(R.string.p34_dev_clear), v -> {
                    DevLog.clearNet();
                    build();
                }));

        if (list.isEmpty()) {
            LinearLayout empty = card();
            TextView tv = monoCard(empty);
            tv.setText(I18n.s(R.string.p34_dev_no_requests));
            tv.setTextColor(t.textTertiary);
            content.addView(empty);
            return;
        }

        LinearLayout card = card();
        card.setPadding(Ui.dpi(a, 6), Ui.dpi(a, 4), Ui.dpi(a, 6), Ui.dpi(a, 4));
        content.addView(card);

        int shown = Math.min(list.size(), NET_ROWS);
        for (int i = list.size() - 1; i >= list.size() - shown; i--) {
            NetRecord r = list.get(i);
            card.addView(netRow(r));
            if (i > list.size() - shown) {
                card.addView(Ui.divider(a, t.divider, Ui.dpi(a, 12)));
            }
        }

        if (list.size() > shown) {
            TextView more = Ui.text(a, I18n.s(R.string.p34_dev_recent_requests, shown, list.size()),
                    10.5f, t.textTertiary);
            more.setGravity(Gravity.CENTER);
            more.setPadding(0, Ui.dpi(a, 10), 0, 0);
            content.addView(more);
        }
    }

    /** 单条请求：方法 + 地址 + 状态/类型/耗时/大小，点开进入详情。 */
    private View netRow(NetRecord r) {
        LinearLayout col = Ui.column(a);
        col.setPadding(Ui.dpi(a, 10), Ui.dpi(a, 9), Ui.dpi(a, 10), Ui.dpi(a, 9));

        TextView top = Ui.text(a, r.method + "  " + r.shortUrl(), 11f, t.textPrimary);
        top.setTypeface(android.graphics.Typeface.MONOSPACE);
        top.setSingleLine(true);
        top.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(top);

        int statusColor = t.textTertiary;
        if (r.status >= 400 || r.respStatus >= 400) statusColor = 0xFFFF5B5B;
        else if (r.status >= 200 && r.status < 300) statusColor = t.accent3;

        TextView sub = Ui.text(a,
                r.statusText() + " · " + r.typeText() + " · " + r.durationText()
                        + " · " + r.sizeText(), 10f, statusColor);
        sub.setPadding(0, Ui.dpi(a, 3), 0, 0);
        col.addView(sub);

        Ui.addRipple(col, Ui.round(0x00000000, Ui.dpi(a, 10)),
                t.dark ? 0x18FFFFFF : 0x0D000000);
        col.setOnClickListener(v -> NetDetailSheet.show(a, t, r));
        return col;
    }

    // ---------------------------------------------------------------- 元素

    private void elementTab() {
        content.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_dev_element_picker), null, null));
        LinearLayout card = Widgets.card(a, t);
        margin(card, 16, 0, 16, 0);
        card.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 14), Ui.dpi(a, 16), Ui.dpi(a, 12));

        TextView desc = Ui.text(a, I18n.s(R.string.p34_dev_picker_desc), 12f, t.textSecondary);
        desc.setLineSpacing(Ui.dp(a, 3), 1f);
        card.addView(desc);

        LinearLayout actions = Ui.row(a);
        actions.setPadding(0, Ui.dpi(a, 12), 0, 0);
        actions.addView(pill(I18n.s(R.string.p34_dev_pick_element), 0xFFFFFFFF, t.accent, v -> {
            WebView w = DevTools.currentWeb();
            if (w == null) {
                a.toast(I18n.s(R.string.p34_dev_open_page_first));
                return;
            }
            sheet.dismiss();
            a.postDelayed(() -> {
                // 面板已经关掉，选中后要重新开一个（dismiss 时清过监听器）
                DevTools.setPickListener(() -> a.post(() -> DevSheet.show(a, t)));
                DevTools.startPicker(w);
                a.toast(I18n.s(R.string.p34_dev_tap_to_pick));
            }, 240);
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        gap.leftMargin = Ui.dpi(a, 8);
        actions.addView(pill(layoutBounds ? I18n.s(R.string.p34_dev_hide_bounds_short) : I18n.s(R.string.p34_dev_layout_bounds),
                t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary, v -> {
                    layoutBounds = !layoutBounds;
                    DevTools.setLayoutBounds(DevTools.currentWeb(), layoutBounds);
                    build();
                }), gap);
        card.addView(actions);
        content.addView(card);

        String picked = DevTools.pickedJson();
        if (picked == null) return;
        final JSONObject o;
        try {
            o = new JSONObject(picked);
        } catch (Throwable e) {
            return;
        }
        content.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_dev_selected_element), I18n.s(R.string.p34_dev_clear_selection), v -> {
            DevTools.clearPicked();
            build();
        }));
        LinearLayout infoCard = card();
        TextView tv = monoCard(infoCard);
        content.addView(infoCard);
        final String selector = o.optString("selector", "");
        tv.setText(I18n.s(R.string.p34_dev_element_details, selector,
                o.optString("tag", ""), o.optInt("w"), o.optInt("h"), o.optInt("x"), o.optInt("y"),
                o.optString("color", ""), o.optString("fontSize", ""), o.optString("zIndex", ""),
                o.optString("text", ""), o.optString("html", "")));
        tv.setTextColor(t.textSecondary);

        if (selector.isEmpty()) return;
        LinearLayout ops = Ui.row(a);
        ops.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 10), Ui.dpi(a, 16), 0);
        ops.addView(pill(I18n.s(R.string.p34_dev_hide), t.dark ? 0x1AFFFFFF : 0x0F000000, 0xFFFF5B5B, v -> {
            DevTools.eval(DevTools.currentWeb(),
                    "(function(){var e=document.querySelector(" + JSONObject.quote(selector)
                            + ");if(e)e.style.setProperty('display','none','important');})();", null);
            a.toast(I18n.s(R.string.p34_dev_element_hidden));
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams g2 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        g2.leftMargin = Ui.dpi(a, 8);
        ops.addView(pill(I18n.s(R.string.p34_dev_copy_selector), 0xFFFFFFFF, t.accent, v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    a.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("selector", selector));
            a.toast(I18n.s(R.string.p34_dev_selector_copied));
        }), g2);
        content.addView(ops);
    }

    // ---------------------------------------------------------------- 工具

    private void toolsTab() {
        WebView w = DevTools.currentWeb();
        boolean hasWeb = w != null;
        boolean https = hasWeb && w.getUrl() != null && w.getUrl().startsWith("https://");

        content.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_dev_page), null, null));
        LinearLayout pageRow = btnRow();
        pageRow.addView(pill(I18n.s(R.string.p34_dev_view_source), 0xFFFFFFFF, t.accent, v -> dumpSource()),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        pageRow.addView(gapPill(pill(I18n.s(R.string.p34_dev_copy_url), t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary,
                v -> copy(hasWeb ? w.getUrl() : "", I18n.s(R.string.p34_dev_url_copied)))));
        content.addView(pageRow);

        LinearLayout pageRow2 = btnRow();
        pageRow2.addView(pill(I18n.s(R.string.p34_dev_copy_title), t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary,
                        v -> copy(hasWeb ? w.getTitle() : "", I18n.s(R.string.p34_dev_title_copied))),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        pageRow2.addView(gapPill(pill(I18n.s(R.string.p34_dev_reload_no_cache), 0xFFFFFFFF, t.accent, v -> {
            if (!hasWeb) {
                a.toast(I18n.s(R.string.p34_dev_open_page_first));
                return;
            }
            DevTools.reloadNoCache(w);
            a.toast(I18n.s(R.string.p34_dev_reloading_no_cache));
            sheet.dismiss();
        })));
        content.addView(pageRow2);

        content.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_dev_data), null, null));
        LinearLayout dataRow = btnRow();
        dataRow.addView(pill(I18n.s(R.string.p34_dev_clear_cookies), t.dark ? 0x1AFFFFFF : 0x0F000000, 0xFFFF5B5B, v -> {
            try {
                android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
                cm.removeAllCookies(null);
                cm.flush();
            } catch (Throwable e) {
                Logs.w("dev", "清除 Cookie 失败", e);
            }
            a.toast(I18n.s(R.string.p34_dev_cookies_cleared));
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        dataRow.addView(gapPill(pill(I18n.s(R.string.p34_dev_clear_site_storage), t.dark ? 0x1AFFFFFF : 0x0F000000, 0xFFFF5B5B,
                v -> {
                    DevTools.clearSiteData(w);
                    a.toast(I18n.s(R.string.p34_dev_site_storage_cleared));
                })));
        content.addView(dataRow);

        LinearLayout dataRow2 = btnRow();
        dataRow2.addView(pill(I18n.s(R.string.p34_dev_clear_http_cache), t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary, v -> {
            DevTools.clearHttpCache(w);
            a.toast(I18n.s(R.string.p34_dev_http_cache_cleared));
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        dataRow2.addView(gapPill(pill(Prefs.desktopMode(a) ? I18n.s(R.string.p34_dev_use_mobile_ua) : I18n.s(R.string.p34_dev_use_desktop_ua),
                t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary, v -> {
                    Prefs.setDesktopMode(a, !Prefs.desktopMode(a));
                    a.applyWebSettings();
                    a.reload();
                    a.toast(Prefs.desktopMode(a) ? I18n.s(R.string.p34_dev_desktop_ua_set) : I18n.s(R.string.p34_dev_mobile_ua_set));
                    build();
                })));
        content.addView(dataRow2);

        content.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_dev_debug), null, null));
        LinearLayout dbgRow = btnRow();
        dbgRow.addView(pill(layoutBounds ? I18n.s(R.string.p34_dev_hide_bounds) : I18n.s(R.string.p34_dev_show_bounds),
                t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary, v -> {
                    layoutBounds = !layoutBounds;
                    DevTools.setLayoutBounds(DevTools.currentWeb(), layoutBounds);
                    build();
                }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        dbgRow.addView(gapPill(pill(https ? I18n.s(R.string.p34_dev_site_certificate) : I18n.s(R.string.p34_dev_non_https_certificate),
                0xFFFFFFFF, t.accent, v -> {
                    sheet.dismiss();
                    a.postDelayed(a::openCert, 220);
                })));
        content.addView(dbgRow);

        LinearLayout dbgRow2 = btnRow();
        dbgRow2.addView(pill(I18n.s(R.string.p34_dev_crash_logs), t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary, v -> {
            sheet.dismiss();
            a.postDelayed(a::openCrash, 220);
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        dbgRow2.addView(gapPill(pill(I18n.s(R.string.p34_dev_trigger_crash), 0xFFFFFFFF, t.accent, v -> {
            a.toast(I18n.s(R.string.p34_dev_crash_warning));
            // 故意崩溃的自测：独立线程，避免污染 IO 池的未捕获异常处理
            AppExecutors.daemon("crash-test", () -> {
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException e) {
                    // 忽略：自测线程被中断说明有意取消，直接返回即可
                    Thread.currentThread().interrupt();
                    return;
                }
                throw new RuntimeException("Mica 自测崩溃：验证崩溃日志落盘");
            });
        })));
        content.addView(dbgRow2);

        // release 版默认只记 WARN 以上；出问题要复现时临时打开详细日志
        boolean verbose = Prefs.verboseLog(a);
        LinearLayout dbgRow3 = btnRow();
        dbgRow3.addView(pill(verbose ? I18n.s(R.string.p34_dev_verbose_on) : I18n.s(R.string.p34_dev_verbose_off),
                verbose ? 0xFFFFFFFF : (t.dark ? 0x1AFFFFFF : 0x0F000000),
                verbose ? t.accent : t.textPrimary, v -> {
                    Prefs.setVerboseLog(a, !verbose);
                    a.toast(!verbose ? I18n.s(R.string.p34_dev_verbose_enabled) : I18n.s(R.string.p34_dev_verbose_disabled));
                    build();
                }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        content.addView(dbgRow3);

        if (source != null) sourceCard();
    }

    private void dumpSource() {
        WebView w = DevTools.currentWeb();
        if (w == null) {
            a.toast(I18n.s(R.string.p34_dev_open_page_first));
            return;
        }
        source = null;
        build();
        DevTools.eval(w, DevTools.HTML_JS, result -> {
            String text = decode(result);
            source = text == null ? "" : text;
            if (TAB_TOOLS.equals(tab)) build();
        });
    }

    private void sourceCard() {
        content.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_dev_source_title, source.length()),
                I18n.s(R.string.p34_dev_collapse), v -> {
                    source = null;
                    build();
                }));
        LinearLayout card = card();
        TextView tv = monoCard(card);
        tv.setText(source.isEmpty() ? I18n.s(R.string.p34_dev_no_source)
                : source.length() > 40000
                ? I18n.s(R.string.p34_dev_source_truncated, source.substring(0, 40000)) : source);
        content.addView(card);

        LinearLayout ops = btnRow();
        ops.addView(pill(I18n.s(R.string.p34_dev_copy_all), 0xFFFFFFFF, t.accent, v -> copy(source, I18n.s(R.string.p34_dev_source_copied))),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ops.addView(gapPill(pill(I18n.s(R.string.p34_dev_find_in_page), t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary, v -> {
            sheet.dismiss();
            a.postDelayed(a::findInPage, 220);
        })));
        content.addView(ops);
    }

    private LinearLayout btnRow() {
        LinearLayout row = Ui.row(a);
        row.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 8), Ui.dpi(a, 16), 0);
        return row;
    }

    private View gapPill(View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.leftMargin = Ui.dpi(a, 8);
        v.setLayoutParams(lp);
        return v;
    }

    private void copy(String text, String toast) {
        if (text == null || text.isEmpty()) {
            a.toast(I18n.s(R.string.p34_dev_nothing_to_copy));
            return;
        }
        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                a.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(android.content.ClipData.newPlainText("mica", text));
        a.toast(toast);
    }

    /** evaluateJavascript 回传的是 JSON 字面量，这里还原成真实字符串。 */
    private static String decode(String result) {
        if (result == null) return "";
        if (result.length() >= 2 && result.startsWith("\"") && result.endsWith("\"")) {
            try {
                return new org.json.JSONArray("[" + result + "]").getString(0);
            } catch (Throwable e) {
                Logs.d("dev", "decode 反转义失败", e);
            }
        }
        return result;
    }

    // ---------------------------------------------------------------- 环境

    private void envTab() {
        if (info == null) fetchInfo();
        content.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_dev_page), I18n.s(R.string.p34_dev_refetch), v -> {
            info = null;
            fetchInfo();
        }));

        if (info == null) {
            LinearLayout loading = card();
            monoCard(loading).setText(I18n.s(R.string.p34_dev_reading_page));
            content.addView(loading);
            return;
        }

        LinearLayout card = card();
        TextView tv = monoCard(card);
        content.addView(card);
        tv.setTextColor(t.textSecondary);
        tv.setText(I18n.s(R.string.p34_dev_page_info,
                info.optString("url"), info.optString("title"), info.optInt("vw"), info.optInt("vh"),
                info.optDouble("dpr"), info.optInt("docW"), info.optInt("docH"), info.optInt("nodes"),
                info.optInt("imgs"), info.optInt("scripts"), info.optInt("styles"), info.optInt("links"),
                info.optInt("forms"), info.optInt("cookies"), info.optString("charset"), info.optString("lang"),
                I18n.s(info.optBoolean("online") ? R.string.p34_dev_online : R.string.p34_dev_offline),
                info.optString("ready"), info.optString("ua")));

        content.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_dev_runtime), null, null));
        LinearLayout envCard = card();
        TextView env = monoCard(envCard);
        content.addView(envCard);
        env.setTextColor(t.textSecondary);
        String pkg = "";
        try {
            WebView w0 = DevTools.currentWeb();
            if (w0 != null) {
                android.content.pm.PackageInfo pi =
                        androidx.webkit.WebViewCompat.getCurrentWebViewPackage(w0.getContext());
                if (pi != null) pkg = pi.packageName + " " + pi.versionName;
            }
        } catch (Throwable e) {
            Logs.d("dev", "读取 WebView 内核版本失败", e);
        }
        android.util.DisplayMetrics dm = a.getResources().getDisplayMetrics();
        env.setText(I18n.s(R.string.p34_dev_runtime_info,
                dm.widthPixels, dm.heightPixels, dm.density, dm.densityDpi, pkg,
                android.os.Build.VERSION.RELEASE, android.os.Build.VERSION.SDK_INT, android.os.Build.MODEL,
                I18n.s(Prefs.devMode(a) ? R.string.p34_dev_enabled : R.string.p34_dev_disabled)));

        LinearLayout ops = Ui.row(a);
        ops.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 10), Ui.dpi(a, 16), 0);
        ops.addView(pill(I18n.s(R.string.p34_dev_copy_ua), t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary, v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    a.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("ua", info.optString("ua")));
            a.toast(I18n.s(R.string.p34_dev_ua_copied));
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams g2 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        g2.leftMargin = Ui.dpi(a, 8);
        ops.addView(pill(I18n.s(R.string.p34_dev_clear_storage), t.dark ? 0x1AFFFFFF : 0x0F000000, 0xFFFF5B5B, v -> {
            DevTools.eval(DevTools.currentWeb(),
                    "(function(){try{localStorage.clear();sessionStorage.clear();"
                            + "return 'cleared';}catch(e){return 'blocked';}})()", null);
            a.toast(I18n.s(R.string.p34_dev_storage_clear_requested));
        }), g2);
        content.addView(ops);
    }

    private void fetchInfo() {
        WebView w = DevTools.currentWeb();
        if (w == null) return;
        DevTools.eval(w, DevTools.INFO_JS, result -> {
            String text = result == null ? "" : result;
            if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
                try {
                    text = new org.json.JSONArray("[" + text + "]").getString(0);
                } catch (Throwable e) {
                    Logs.d("dev", "反转义 JS 返回值失败", e);
                }
            }
            try {
                info = new JSONObject(text);
            } catch (Throwable e) {
                Logs.d("dev", "解析页面信息 JSON 失败", e);
                info = new JSONObject();
            }
            if (TAB_ENV.equals(tab)) build();
        });
    }

    // ---------------------------------------------------------------- 小工具

    private LinearLayout card() {
        LinearLayout c = Widgets.card(a, t);
        margin(c, 16, 0, 16, 0);
        return c;
    }

    private TextView monoCard(LinearLayout card) {
        card.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 12), Ui.dpi(a, 16), Ui.dpi(a, 12));
        TextView tv = Ui.text(a, "", 10.5f, t.textSecondary);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setLineSpacing(Ui.dp(a, 2.5f), 1f);
        tv.setTextIsSelectable(true);
        card.addView(tv);
        return tv;
    }

    private TextView pill(String text, int bg, int fg, View.OnClickListener l) {
        TextView tv = Ui.boldText(a, text, 12.5f, fg);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dpi(a, 14), Ui.dpi(a, 9), Ui.dpi(a, 14), Ui.dpi(a, 9));
        tv.setBackground(Ui.round(bg, Ui.dpi(a, 16)));
        tv.setOnClickListener(l);
        return tv;
    }

    private void margin(View v, int l, int tp, int r, int b) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) lp).setMargins(Ui.dpi(a, l), Ui.dpi(a, tp),
                    Ui.dpi(a, r), Ui.dpi(a, b));
            v.setLayoutParams(lp);
        }
    }

    private static String prefix(String level) {
        if ("error".equals(level)) return "✕";
        if ("warn".equals(level)) return "!";
        if (DevLog.CMD.equals(level)) return "›";
        if ("result".equals(level)) return "‹";
        return "·";
    }

    private static String oneLine(String s) {
        if (s == null) return "";
        String out = s.replace(String.valueOf((char) 13), "");
        return out.length() > 600 ? out.substring(0, 600) + "…" : out;
    }

    private static String shortUrl(String url) {
        if (url == null) return "";
        String s = url.replace("https://", "").replace("http://", "");
        return s.length() > 64 ? s.substring(0, 64) + "…" : s;
    }
}
