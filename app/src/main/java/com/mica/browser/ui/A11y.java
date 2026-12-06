package com.mica.browser.ui;

import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * 无障碍小工具。
 *
 * <p>Mica 的图标全是 Canvas 自绘的 {@link IconView}：没有文字节点、没有系统控件语义。
 * 对 TalkBack 来说这些按钮等于「空白」—— 焦点进不去，读出来也只有「按钮」。
 * 所以每个纯图标按钮都要在外层容器上挂一句中文名，并把容器里的装饰性子视图
 * 标成「无障碍忽略」，否则读屏会先停在一个无名节点上再停一次容器。</p>
 */
public final class A11y {

    private A11y() {}

    /** 给容器起名，并把它的子节点全部从无障碍树里摘掉。 */
    public static void label(ViewGroup group, String desc) {
        if (group == null) return;
        group.setContentDescription(desc);
        group.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        for (int i = 0; i < group.getChildCount(); i++) {
            group.getChildAt(i).setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
    }

    /** 只更新名字（状态变化时用，例如「已收藏 / 未收藏」）。 */
    public static void rename(View v, String desc) {
        if (v == null) return;
        v.setContentDescription(desc);
    }

    /** 纯装饰节点：对读屏完全隐藏，但照常绘制。 */
    public static void decorative(View v) {
        if (v == null) return;
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    /** {@code AccessibilityNodeInfo} 里用的角色常量。 */
    public static final String ROLE_BUTTON = "android.widget.Button";
    public static final String ROLE_SWITCH = "android.widget.Switch";
    public static final String ROLE_IMAGE = "android.widget.ImageView";

    /** 子类在 {@code onInitializeAccessibilityNodeInfo} 里调用，补上角色与状态。 */
    public static void describe(AccessibilityNodeInfo info, String className,
                                boolean checkable, boolean checked) {
        if (info == null) return;
        info.setClassName(className);
        info.setCheckable(checkable);
        info.setChecked(checked);
    }
}
