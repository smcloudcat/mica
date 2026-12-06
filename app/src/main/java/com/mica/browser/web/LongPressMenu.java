package com.mica.browser.web;

import android.webkit.WebView;

/**
 * 长按命中类型 → 动作菜单项。
 *
 * <p>纯映射，不碰视图，方便单测：命中类型来自内核的
 * {@link WebView.HitTestResult}，只有链接/图片两类才有菜单，其余返回 null。
 */
final class LongPressMenu {

    static final String ACT_NEW_TAB = "newtab";
    static final String ACT_VIEW = "view";
    static final String ACT_COPY = "copy";
    static final String ACT_DOWNLOAD = "download";

    private static final int LINK = 1;
    private static final int IMAGE = 2;

    private LongPressMenu() {
    }

    /** 菜单文案；不支持的类型返回 null。 */
    static String[] items(int hitType) {
        switch (kindOf(hitType)) {
            case LINK:
                return new String[]{"在新标签打开", "复制链接", "下载链接"};
            case IMAGE:
                return new String[]{"查看图片", "复制图片地址", "下载图片"};
            default:
                return null;
        }
    }

    /** 与 {@link #items} 一一对应的动作标识。 */
    static String[] actions(int hitType) {
        switch (kindOf(hitType)) {
            case LINK:
                return new String[]{ACT_NEW_TAB, ACT_COPY, ACT_DOWNLOAD};
            case IMAGE:
                return new String[]{ACT_VIEW, ACT_COPY, ACT_DOWNLOAD};
            default:
                return null;
        }
    }

    /** 命中类型归并成「链接」/「图片」两类，其余一律视为不支持。 */
    static int kindOf(int hitType) {
        if (hitType == WebView.HitTestResult.SRC_ANCHOR_TYPE
                || hitType == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
            return LINK;
        }
        if (hitType == WebView.HitTestResult.IMAGE_TYPE) {
            return IMAGE;
        }
        return 0;
    }
}
