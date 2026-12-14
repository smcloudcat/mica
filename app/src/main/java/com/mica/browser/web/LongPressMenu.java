package com.mica.browser.web;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import android.webkit.WebView;

import java.util.function.IntFunction;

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
    static final String ACT_COPY_CLEAN = "copy_clean";
    static final String ACT_DOWNLOAD = "download";

    private static final int LINK = 1;
    private static final int IMAGE = 2;

    private LongPressMenu() {
    }

    /** 菜单文案；不支持的类型返回 null。 */
    static String[] items(int hitType, boolean canClean) {
        return items(hitType, canClean, I18n::s);
    }

    static String[] items(int hitType, IntFunction<String> text) {
        return items(hitType, false, text);
    }

    static String[] items(int hitType, boolean canClean, IntFunction<String> text) {
        switch (kindOf(hitType)) {
            case LINK:
                if (canClean) return new String[]{text.apply(R.string.p34_module_open_new_tab),
                        text.apply(R.string.p34_module_copy_link), text.apply(R.string.link_copy_clean),
                        text.apply(R.string.p34_module_download_link)};
                return new String[]{text.apply(R.string.p34_module_open_new_tab), text.apply(R.string.p34_module_copy_link), text.apply(R.string.p34_module_download_link)};
            case IMAGE:
                return new String[]{text.apply(R.string.p34_module_view_image), text.apply(R.string.p34_module_copy_image_url), text.apply(R.string.p34_module_download_image)};
            default:
                return null;
        }
    }

    /** 与 {@link #items} 一一对应的动作标识。 */
    static String[] actions(int hitType) {
        return actions(hitType, false);
    }

    static String[] actions(int hitType, boolean canClean) {
        switch (kindOf(hitType)) {
            case LINK:
                if (canClean) return new String[]{ACT_NEW_TAB, ACT_COPY, ACT_COPY_CLEAN, ACT_DOWNLOAD};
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
