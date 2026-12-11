package com.mica.browser.ui;

import android.app.Activity;
import android.os.Build;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

/** 磨砂底部弹层。 */
public class Sheet {

    private final Activity activity;
    public final Theme theme;
    private final FrameLayout overlay;
    private final FrostPanel panel;
    private FrameLayout.LayoutParams panelLp;
    private LinearLayout contentLayout;
    private int navBarHeight;
    /** 平板居中卡片距屏幕底部的留白（手机为 0）。 */
    private int panelBottomInset;
    private final LinearLayout header;
    private final LinearLayout bodyWrap;
    private final ScrollView scroller;
    private final View scrim;
    private View blurTarget;
    private boolean blur = true;
    private boolean shown;
    private Runnable onDismiss;
    private final java.util.ArrayList<Runnable> onDismissing = new java.util.ArrayList<>();
    private View initialFocus;
    private SheetAccessibility.Lease accessibilityLease;
    private int visibilityGeneration;
    private boolean removalPending;

    public Sheet(Activity a, Theme t) {
        this.activity = a;
        this.theme = t;
        overlay = new FrameLayout(a);
        overlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay.setClickable(true);
        overlay.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) {
                // Also release if the Activity/decor is torn down outside dismiss().
                if (accessibilityLease != null) {
                    accessibilityLease.release();
                    accessibilityLease = null;
                }
            }
        });

        scrim = new View(a);
        scrim.setBackgroundColor(t.scrim);
        scrim.setAlpha(1f);
        scrim.setOnClickListener(v -> dismiss());
        overlay.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        panel = new FrostPanel(a);
        panel.setFocusableInTouchMode(true);
        scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        overlay.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        final boolean wide = Ui.isWide(a);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.gravity = wide ? (Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL) : Gravity.BOTTOM;
        if (wide) {
            plp.width = Ui.maxContentWidth(a, 640);
            panelBottomInset = Ui.dpi(a, 20);
            plp.bottomMargin = panelBottomInset;
        }
        panelLp = plp;
        panel.setLayoutParams(plp);
        // 圆角交给 FrostPanel 自己画：
        // 用 clipToOutline 会强制整块面板走离屏图层（每帧一次全尺寸 saveLayer），
        // 实测在 1360x967 上要 8~10ms，滚动时直接掉帧。
        final float r = Ui.dpi(a, wide ? 24 : 26);
        panel.corners(r, r, wide ? r : 0, wide ? r : 0);
        panel.edge(t.dark ? 0x22FFFFFF : 0x14000000);
        overlay.addView(panel);

        // 磨砂底可以透过背景的模糊色，但面板上要放文字，所以不透明度比纯装饰层略高
        panel.tint(t.dark ? 0xAE12161E : 0x9CFFFFFF, t.dark ? 0xCC10141B : 0xBAFAFBFE);

        LinearLayout content = new LinearLayout(a);
        content.setOrientation(LinearLayout.VERTICAL);
        contentLayout = content;
        panel.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 拖拽指示条
        FrameLayout handleWrap = new FrameLayout(a);
        View handle = new View(a);
        android.graphics.drawable.GradientDrawable hb = Ui.round(
                t.dark ? 0x44FFFFFF : 0x33000000, Ui.dpi(a, 2));
        handle.setBackground(hb);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(Ui.dpi(a, 38), Ui.dpi(a, 4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.topMargin = Ui.dpi(a, 9);
        handleWrap.addView(handle, hlp);
        content.addView(handleWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(a, 20)));

        header = new LinearLayout(a);
        header.setOrientation(LinearLayout.VERTICAL);
        content.addView(header);

        scroller = new ScrollView(a);
        scroller.setVerticalScrollBarEnabled(false);
        scroller.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        content.addView(scroller, slp);

        int navH = 0;
        int rId = a.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        if (rId > 0) navH = a.getResources().getDimensionPixelSize(rId);
        navBarHeight = navH;
        content.setPadding(0, 0, 0, wide ? Ui.dpi(a, 24) : Math.max(navH, Ui.dpi(a, 12)));

        bodyWrap = new LinearLayout(a);
        bodyWrap.setOrientation(LinearLayout.VERTICAL);
        scroller.addView(bodyWrap, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setupDrag(handleWrap);
        setupImeInsets();
    }

    /** 键盘弹出时把面板顶到键盘上方，而不是被遮住。 */
    private void setupImeInsets() {
        overlay.setOnApplyWindowInsetsListener((v, insets) -> {
            int ime = 0;
            if (Build.VERSION.SDK_INT >= 30) {
                ime = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom;
            } else {
                int sysBottom = insets.getSystemWindowInsetBottom();
                ime = Math.max(0, sysBottom - navBarHeight);
            }
            if (panelLp != null && panelLp.bottomMargin != ime + panelBottomInset) {
                panelLp.bottomMargin = ime + panelBottomInset;
                panel.setLayoutParams(panelLp);
            }
            if (contentLayout != null) {
                int bottom = ime > 0 || panelBottomInset > 0
                        ? Ui.dpi(activity, 12)
                        : Math.max(navBarHeight, Ui.dpi(activity, 12));
                if (contentLayout.getPaddingBottom() != bottom) {
                    contentLayout.setPadding(0, 0, 0, bottom);
                }
            }
            return insets;
        });
        overlay.requestApplyInsets();
    }

    public Sheet maxHeightRatio(float ratio) {
        int h = (int) (activity.getResources().getDisplayMetrics().heightPixels * ratio);
        bodyWrap.setMinimumHeight(0);
        this.maxHeight = h;
        return this;
    }

    private int maxHeight = 0;

    public Sheet title(String title) {
        header.removeAllViews();
        LinearLayout row = Ui.row(activity);
        row.setPadding(Ui.dpi(activity, 22), Ui.dpi(activity, 4), Ui.dpi(activity, 10), Ui.dpi(activity, 10));
        TextView tv = Ui.boldText(activity, title, 19f, theme.textPrimary);
        row.addView(tv, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        panel.setAccessibilityPaneTitle(title);
        tv.setAccessibilityHeading(true);
        FrameLayout close = Widgets.iconButton(activity, Icons.CLOSE, theme.textSecondary, 48,
                I18n.s(R.string.common_close_panel), v -> dismiss());
        // Keep the glyph at its previous visual size inside the larger touch target.
        View glyph = close.getChildAt(0);
        FrameLayout.LayoutParams glyphLp = new FrameLayout.LayoutParams(
                Ui.dpi(activity, 36), Ui.dpi(activity, 36), Gravity.CENTER);
        glyph.setLayoutParams(glyphLp);
        close.setFocusableInTouchMode(true);
        initialFocus = close;
        row.addView(close);
        header.addView(row);
        return this;
    }

    public Sheet subtitle(String s) {
        TextView tv = Ui.text(activity, s, 12.5f, theme.textSecondary);
        tv.setPadding(Ui.dpi(activity, 22), 0, Ui.dpi(activity, 22), Ui.dpi(activity, 8));
        header.addView(tv);
        return this;
    }

    public Sheet content(View v) {
        bodyWrap.removeAllViews();
        hasContent = true;
        bodyWrap.addView(v, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return this;
    }

    private boolean hasContent;

    /** 返回内容容器。只在之前用 content() 设过内容时才清空，避免多次调用丢失视图。 */
    public LinearLayout body() {
        if (hasContent) {
            bodyWrap.removeAllViews();
            hasContent = false;
        }
        return bodyWrap;
    }

    public Sheet blurBehind(boolean b) {
        this.blur = b;
        return this;
    }

    public Sheet onDismiss(Runnable r) {
        this.onDismiss = r;
        return this;
    }

    /** Additive one-shot ownership release, before dismissal animation starts. */
    public Sheet onDismissing(Runnable callback) {
        onDismissing.add(callback);
        return this;
    }

    private void notifyDismissing() {
        java.util.ArrayList<Runnable> callbacks = new java.util.ArrayList<>(onDismissing);
        onDismissing.clear();
        for (Runnable callback : callbacks) callback.run();
    }

    public boolean isShown() {
        return shown;
    }

    public ViewGroup overlayView() {
        return overlay;
    }

    public void show() {
        if (shown) return;
        // Finish the old ownership before reusing this View; stale exit callbacks are generation-bound.
        if (removalPending) removeNow(visibilityGeneration);
        if (shown) return; // onDismiss may itself reopen this Sheet.
        shown = true;
        final int generation = ++visibilityGeneration;
        panel.animate().cancel();
        scrim.animate().cancel();
        // 首帧必须是"隐藏 + 在屏幕外"的状态再加入视图树，
        // 否则会先完整闪一帧再播放上滑动画（表现为内容闪两次）。
        int screenH = activity.getResources().getDisplayMetrics().heightPixels;
        scrim.setAlpha(0f);
        panel.setTranslationY(screenH);
        // 先抓帧再挂视图：PixelCopy 拿的是上一帧已提交画面，此时还没有弹层
        if (blur) Backdrop.capture(activity);
        // 弹层盖住首页时极光没必要继续画
        AuroraView.pauseAll();
        ViewGroup parent = (ViewGroup) activity.getWindow().getDecorView();
        accessibilityLease = SheetAccessibility.acquire(parent, overlay,
                initialFocus != null ? initialFocus : panel);
        parent.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        panel.post(() -> {
            if (!shown || generation != visibilityGeneration || overlay.getParent() != parent) return;
            if (accessibilityLease != null) accessibilityLease.focus();
            int maxH = maxHeight > 0 ? maxHeight : (int) (activity.getResources()
                    .getDisplayMetrics().heightPixels * 0.86f);
            int target = Math.min(panel.getHeight(), maxH);
            if (panel.getHeight() > maxH) {
                panel.getLayoutParams().height = maxH;
                panel.requestLayout();
            }
            // 高度可能被压缩，重新对齐到屏幕外再上滑
            panel.setTranslationY(target + Ui.dpi(activity, 40));
            // 只动遮罩的 alpha（一个纯色 View，代价极低）；
            // 面板本身保持不透明、只做位移，避免整块面板每块都要离屏合成
            scrim.animate().alpha(1f).setDuration(150).start();
            panel.animate().translationY(0f).setDuration(240)
                    .setInterpolator(new DecelerateInterpolator(1.6f)).start();
        });
    }

    public void dismiss() {
        if (!shown) return;
        shown = false;
        removalPending = true;
        final int generation = visibilityGeneration;
        notifyDismissing();
        if (shown || generation != visibilityGeneration) return; // A release callback may reopen.
        panel.animate().cancel();
        panel.animate().translationY(panel.getHeight() + Ui.dpi(activity, 40))
                .setDuration(120).start();
        // 同样只淡出遮罩，面板只做位移
        scrim.animate().cancel();
        scrim.animate().alpha(0f).setDuration(110)
                .withEndAction(() -> removeNow(generation)).start();
        // 兜底：动画被打断时也要把视图摘掉，避免旧弹层盖在新弹层上
        overlay.postDelayed(() -> removeNow(generation), 220);
    }

    private void removeNow(int generation) {
        if (!removalPending || shown || generation != visibilityGeneration) return;
        removalPending = false;
        notifyDismissing();
        panel.animate().cancel();
        scrim.animate().cancel();
        ViewGroup parent = (ViewGroup) overlay.getParent();
        if (accessibilityLease != null) {
            accessibilityLease.release();
            accessibilityLease = null;
        }
        if (parent != null) parent.removeView(overlay);
        AuroraView.resumeAll();
        if (onDismiss != null) {
            Runnable r = onDismiss;
            onDismiss = null;
            r.run();
        }
    }

    private void setupDrag(View handle) {
        final float[] startY = new float[1];
        final float[] startTrans = new float[1];
        handle.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startY[0] = e.getRawY();
                    startTrans[0] = panel.getTranslationY();
                    panel.animate().cancel();
                    scrim.animate().cancel();
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dy = e.getRawY() - startY[0];
                    panel.setTranslationY(Math.max(0, startTrans[0] + dy));
                    float f = Math.min(1f, panel.getTranslationY() / Math.max(1, panel.getHeight()));
                    scrim.setAlpha(1f - f * 0.8f);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    float dy = panel.getTranslationY();
                    if (dy > panel.getHeight() * 0.22f) {
                        dismiss();
                    } else {
                        panel.animate().translationY(0f).setDuration(180).start();
                        scrim.animate().cancel();
                        scrim.setAlpha(1f);
                    }
                    return true;
                }
            }
            return false;
        });
    }
}
