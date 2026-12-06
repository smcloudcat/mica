package com.mica.browser.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

/**
 * 页面加载失败的占位视图：一体化的磨砂空状态页。
 *
 * <p>宿主把它铺在内容区之上（顶部/底部由宿主设置 padding 让开工具栏），
 * 所以错误内容不会再被地址栏挡住。背景只做一次性的径向渐变绘制，
 * 不跑动画、不逐帧分配对象。
 */
public class ErrorView extends FrameLayout {

    public interface Listener {
        /** 重试当前失败的地址。 */
        void onRetry();

        /** 回到首页。 */
        void onHome();

        /** 复制失败的链接。 */
        void onCopy(String url);
    }

    private final Theme theme;
    private final Listener listener;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaintA = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaintB = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final LinearLayout column;
    private final IconView icon;
    private final TextView title;
    private final TextView desc;
    private final TextView urlChip;
    private final TextView codeLabel;

    private String boundUrl = "";

    /** 宽度受限但可随屏幕收缩的纵向容器。 */
    private static final class Column extends LinearLayout {
        int maxWidthPx;

        Column(Context c) {
            super(c);
            setOrientation(VERTICAL);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int mode = MeasureSpec.getMode(widthSpec);
            if (mode != MeasureSpec.UNSPECIFIED && maxWidthPx > 0) {
                int avail = MeasureSpec.getSize(widthSpec);
                int w = Math.max(0, Math.min(avail, maxWidthPx));
                super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightSpec);
                return;
            }
            super.onMeasure(widthSpec, heightSpec);
        }
    }

    public ErrorView(Context c, Theme t, Listener l) {
        super(c);
        this.theme = t;
        this.listener = l;
        setClickable(true);
        setFocusable(true);
        bgPaint.setColor(t.bg);

        Column col = new Column(c);
        col.maxWidthPx = Ui.dpi(c, 520);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        this.column = col;
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER;
        addView(column, clp);

        // ---- 图标底座
        FrameLayout tile = new FrameLayout(c);
        GradientDrawable tbg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Ui.alpha(t.accent, t.dark ? 0x3A : 0x24),
                        Ui.alpha(t.accent2, t.dark ? 0x24 : 0x12)});
        tbg.setCornerRadius(Ui.dpi(c, 32));
        tbg.setStroke(Math.max(1, Ui.dpi(c, 1)), Ui.alpha(t.accent, t.dark ? 0x44 : 0x2E));
        tile.setBackground(tbg);
        int tileSize = Ui.dpi(c, 96);
        column.addView(tile, new LinearLayout.LayoutParams(tileSize, tileSize));

        icon = new IconView(c, Icons.CLOUD_OFF, t.accent);
        icon.padding(0.18f).stroke(0.06f);
        int iconSize = Ui.dpi(c, 46);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(iconSize, iconSize);
        ilp.gravity = Gravity.CENTER;
        tile.addView(icon, ilp);

        // ---- 标题
        title = Ui.boldText(c, I18n.s(R.string.err_head), 21, t.textPrimary);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = Ui.dpi(c, 26);
        column.addView(title, tlp);

        // ---- 说明
        desc = Ui.text(c, "", 13.5f, t.textSecondary);
        desc.setGravity(Gravity.CENTER);
        desc.setLineSpacing(Ui.dp(c, 5), 1f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = Ui.dpi(c, 10);
        column.addView(desc, dlp);

        // ---- 出错的地址（可点击复制）
        urlChip = Ui.text(c, "", 11.5f, t.textTertiary);
        urlChip.setGravity(Gravity.CENTER);
        urlChip.setSingleLine(true);
        urlChip.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        urlChip.setPadding(Ui.dpi(c, 14), Ui.dpi(c, 8), Ui.dpi(c, 14), Ui.dpi(c, 8));
        urlChip.setMaxWidth(Ui.dpi(c, 420));
        Drawable chipBg = Ui.roundStroke(t.dark ? 0x14FFFFFF : 0xCFFFFFFF, Ui.dpi(c, 12),
                t.divider, Math.max(1, Ui.dpi(c, 0.8f)));
        Ui.addRipple(urlChip, chipBg, t.dark ? 0x22FFFFFF : 0x22888888);
        urlChip.setOnClickListener(v -> {
            if (listener != null && boundUrl != null && !boundUrl.isEmpty()) {
                listener.onCopy(boundUrl);
            }
        });
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ulp.topMargin = Ui.dpi(c, 22);
        column.addView(urlChip, ulp);

        // ---- 按钮
        LinearLayout buttons = Ui.row(c);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(c, 48));
        blp.topMargin = Ui.dpi(c, 28);
        column.addView(buttons, blp);

        TextView retry = pill(c, I18n.s(R.string.err_retry), Color.WHITE);
        retry.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        Drawable primary = Ui.gradient(
                new int[]{t.accentGradientStart(), t.accentGradientEnd()}, Ui.dpi(c, 24));
        Ui.addRipple(retry, primary, t.dark ? 0x33FFFFFF : 0x40FFFFFF);
        retry.setOnClickListener(v -> {
            if (listener != null) listener.onRetry();
        });
        buttons.addView(retry, Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.25f));

        TextView homeBtn = pill(c, I18n.s(R.string.err_home), t.textPrimary);
        homeBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        Ui.addRipple(homeBtn,
                Ui.roundStroke(t.dark ? 0x14FFFFFF : 0xEBFFFFFF, Ui.dpi(c, 24),
                        t.divider, Math.max(1, Ui.dpi(c, 0.8f))),
                t.dark ? 0x22FFFFFF : 0x22888888);
        homeBtn.setOnClickListener(v -> {
            if (listener != null) listener.onHome();
        });
        LinearLayout.LayoutParams hlp = Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        hlp.leftMargin = Ui.dpi(c, 10);
        buttons.addView(homeBtn, hlp);

        // ---- 错误码
        codeLabel = Ui.text(c, "", 10.5f, Ui.alpha(t.textTertiary, 0xB0));
        codeLabel.setGravity(Gravity.CENTER);
        codeLabel.setSingleLine(true);
        codeLabel.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        klp.topMargin = Ui.dpi(c, 16);
        column.addView(codeLabel, klp);
    }

    private TextView pill(Context c, String text, int color) {
        TextView tv = Ui.text(c, text, 14.5f, color);
        tv.setGravity(Gravity.CENTER);
        tv.setClickable(true);
        return tv;
    }

    // ---------------------------------------------------------------- 背景绘制

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        glowPaintA.setShader(new RadialGradient(
                w * 0.14f, -h * 0.04f, Math.max(w, h) * 0.62f,
                new int[]{Ui.alpha(theme.accent, theme.dark ? 0x30 : 0x22), 0x00000000},
                null, Shader.TileMode.CLAMP));
        glowPaintB.setShader(new RadialGradient(
                w * 0.92f, h * 1.02f, Math.max(w, h) * 0.55f,
                new int[]{Ui.alpha(theme.accent2, theme.dark ? 0x26 : 0x18), 0x00000000},
                null, Shader.TileMode.CLAMP));
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        canvas.drawRect(0, 0, w, h, bgPaint);
        if (glowPaintA.getShader() != null) canvas.drawRect(0, 0, w, h, glowPaintA);
        if (glowPaintB.getShader() != null) canvas.drawRect(0, 0, w, h, glowPaintB);
        super.dispatchDraw(canvas);
    }

    // ---------------------------------------------------------------- 数据绑定

    /** 按 WebView 错误码填充文案。 */
    public void bind(String url, int code, String rawDesc) {
        boundUrl = url == null ? "" : url;
        String head;
        String detail;
        int glyph;
        switch (code) {
            case WebViewClient.ERROR_HOST_LOOKUP:
                head = I18n.s(R.string.err_dns_head);
                detail = I18n.s(R.string.err_dns_detail);
                glyph = Icons.CLOUD_OFF;
                break;
            case WebViewClient.ERROR_CONNECT:
                head = I18n.s(R.string.err_connect_head);
                detail = I18n.s(R.string.err_connect_detail);
                glyph = Icons.CLOUD_OFF;
                break;
            case WebViewClient.ERROR_TIMEOUT:
                head = I18n.s(R.string.err_timeout_head);
                detail = I18n.s(R.string.err_timeout_detail);
                glyph = Icons.CLOCK;
                break;
            case WebViewClient.ERROR_IO:
                head = I18n.s(R.string.err_io_head);
                detail = I18n.s(R.string.err_io_detail);
                glyph = Icons.CLOUD_OFF;
                break;
            case WebViewClient.ERROR_FAILED_SSL_HANDSHAKE:
                head = I18n.s(R.string.err_ssl_head);
                detail = I18n.s(R.string.err_ssl_detail);
                glyph = Icons.LOCK;
                break;
            case WebViewClient.ERROR_REDIRECT_LOOP:
                head = I18n.s(R.string.err_redirect_head);
                detail = I18n.s(R.string.err_redirect_detail);
                glyph = Icons.REFRESH;
                break;
            case WebViewClient.ERROR_BAD_URL:
            case WebViewClient.ERROR_UNSUPPORTED_SCHEME:
                head = I18n.s(R.string.err_url_head);
                detail = I18n.s(R.string.err_url_detail);
                glyph = Icons.LINK;
                break;
            case WebViewClient.ERROR_TOO_MANY_REQUESTS:
                head = I18n.s(R.string.err_busy_head);
                detail = I18n.s(R.string.err_busy_detail);
                glyph = Icons.CLOCK;
                break;
            case WebViewClient.ERROR_UNSAFE_RESOURCE:
                head = I18n.s(R.string.err_unsafe_head);
                detail = I18n.s(R.string.err_unsafe_detail);
                glyph = Icons.SHIELD;
                break;
            case WebViewClient.ERROR_AUTHENTICATION:
            case WebViewClient.ERROR_PROXY_AUTHENTICATION:
                head = I18n.s(R.string.err_auth_head);
                detail = I18n.s(R.string.err_auth_detail);
                glyph = Icons.KEY;
                break;
            default:
                head = I18n.s(R.string.err_head);
                detail = I18n.s(R.string.err_detail);
                glyph = Icons.GLOBE;
                break;
        }
        title.setText(head);
        desc.setText(detail);
        icon.setType(glyph);
        urlChip.setText(pretty(boundUrl));
        String name = codeName(code);
        codeLabel.setText(name == null ? I18n.s(R.string.err_code_only, code) : I18n.s(R.string.err_code_named, name, code));
        codeLabel.setVisibility(VISIBLE);
    }

    private static String pretty(String url) {
        if (url == null || url.isEmpty()) return "";
        String s = url;
        int i = s.indexOf("://");
        if (i > 0) s = s.substring(i + 3);
        if (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (s.length() > 72) s = s.substring(0, 69) + "…";
        return s;
    }

    private static String codeName(int code) {
        switch (code) {
            case WebViewClient.ERROR_HOST_LOOKUP: return "ERR_NAME_NOT_RESOLVED";
            case WebViewClient.ERROR_CONNECT: return "ERR_CONNECTION_REFUSED";
            case WebViewClient.ERROR_TIMEOUT: return "ERR_TIMED_OUT";
            case WebViewClient.ERROR_IO: return "ERR_CONNECTION_RESET";
            case WebViewClient.ERROR_FAILED_SSL_HANDSHAKE: return "ERR_SSL_PROTOCOL_ERROR";
            case WebViewClient.ERROR_REDIRECT_LOOP: return "ERR_TOO_MANY_REDIRECTS";
            case WebViewClient.ERROR_BAD_URL: return "ERR_INVALID_URL";
            case WebViewClient.ERROR_UNSUPPORTED_SCHEME: return "ERR_UNKNOWN_URL_SCHEME";
            case WebViewClient.ERROR_TOO_MANY_REQUESTS: return "ERR_TOO_MANY_REQUESTS";
            case WebViewClient.ERROR_UNSAFE_RESOURCE: return "ERR_UNSAFE_RESOURCE";
            case WebViewClient.ERROR_AUTHENTICATION: return "ERR_INVALID_AUTH_CREDENTIALS";
            case WebViewClient.ERROR_PROXY_AUTHENTICATION: return "ERR_PROXY_AUTH_REQUIRED";
            case WebViewClient.ERROR_FILE_NOT_FOUND: return "ERR_FILE_NOT_FOUND";
            default: return null;
        }
    }

    // ---------------------------------------------------------------- 显隐

    public void show(String url, int code, String rawDesc) {
        bind(url, code, rawDesc);
        if (getVisibility() != VISIBLE) {
            setVisibility(VISIBLE);
            setAlpha(0f);
            animate().alpha(1f).setDuration(180).start();
        } else {
            setAlpha(1f);
        }
    }

    public void hide() {
        if (getVisibility() == VISIBLE) setVisibility(GONE);
    }
}
