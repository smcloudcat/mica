package com.mica.browser.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.webkit.WebView;

import org.junit.Test;

/**
 * 长按菜单的映射规则：命中类型决定文案与动作，两者必须一一对应。
 *
 * <p>菜单本身要视图，测不了；但「点第 3 项结果执行了第 1 项的动作」这种错位
 * 是可以靠这层映射挡住的。
 */
public class LongPressMenuTest {

    private static String[] items(int type) {
        return LongPressMenu.items(type, com.mica.browser.i18n.TestStrings.ZH);
    }

    @Test
    public void english_labels_keep_link_and_image_actions_aligned() {
        String[] links = LongPressMenu.items(WebView.HitTestResult.SRC_ANCHOR_TYPE,
                com.mica.browser.i18n.TestStrings.EN);
        org.junit.Assert.assertArrayEquals(
                new String[]{"Open in new tab", "Copy link", "Download link"}, links);
        String[] images = LongPressMenu.items(WebView.HitTestResult.IMAGE_TYPE,
                com.mica.browser.i18n.TestStrings.EN);
        org.junit.Assert.assertArrayEquals(
                new String[]{"View image", "Copy image address", "Download image"}, images);
        assertEquals(links.length, LongPressMenu.actions(WebView.HitTestResult.SRC_ANCHOR_TYPE).length);
        assertEquals(images.length, LongPressMenu.actions(WebView.HitTestResult.IMAGE_TYPE).length);
    }

    @Test
    public void cleanCopyIsOfferedOnlyForCleanableLinks() {
        int link = WebView.HitTestResult.SRC_ANCHOR_TYPE;
        String[] labels = LongPressMenu.items(link, true, com.mica.browser.i18n.TestStrings.EN);
        org.junit.Assert.assertArrayEquals(new String[]{"Open in new tab", "Copy link", "Copy clean link", "Download link"}, labels);
        org.junit.Assert.assertArrayEquals(new String[]{LongPressMenu.ACT_NEW_TAB, LongPressMenu.ACT_COPY,
                LongPressMenu.ACT_COPY_CLEAN, LongPressMenu.ACT_DOWNLOAD}, LongPressMenu.actions(link, true));
        int image = WebView.HitTestResult.IMAGE_TYPE;
        org.junit.Assert.assertArrayEquals(LongPressMenu.actions(image), LongPressMenu.actions(image, true));
    }

    @Test
    public void 链接_三个动作() {
        int type = WebView.HitTestResult.SRC_ANCHOR_TYPE;
        String[] items = items(type);
        String[] actions = LongPressMenu.actions(type);
        assertNotNull(items);
        assertEquals("在新标签打开", items[0]);
        assertEquals(LongPressMenu.ACT_NEW_TAB, actions[0]);
        assertEquals(LongPressMenu.ACT_COPY, actions[1]);
        assertEquals(LongPressMenu.ACT_DOWNLOAD, actions[2]);
    }

    @Test
    public void 图片链接_按链接处理() {
        int type = WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE;
        String[] items = items(type);
        assertEquals(items(WebView.HitTestResult.SRC_ANCHOR_TYPE).length, items.length);
        assertEquals(1, LongPressMenu.kindOf(type));
    }

    @Test
    public void 图片_查看而不是新开标签() {
        int type = WebView.HitTestResult.IMAGE_TYPE;
        String[] items = items(type);
        String[] actions = LongPressMenu.actions(type);
        assertEquals("查看图片", items[0]);
        assertEquals(LongPressMenu.ACT_VIEW, actions[0]);
        assertEquals(2, LongPressMenu.kindOf(type));
    }

    @Test
    public void 其他命中_没有菜单() {
        assertNull(items(WebView.HitTestResult.UNKNOWN_TYPE));
        assertNull(items(WebView.HitTestResult.ANCHOR_TYPE));
        assertNull(items(WebView.HitTestResult.EDIT_TEXT_TYPE));
        assertNull(LongPressMenu.actions(WebView.HitTestResult.UNKNOWN_TYPE));
    }

    @Test
    public void 文案与动作数量一致() {
        int[] types = {
                WebView.HitTestResult.SRC_ANCHOR_TYPE,
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE,
                WebView.HitTestResult.IMAGE_TYPE,
        };
        for (int type : types) {
            String[] items = items(type);
            String[] actions = LongPressMenu.actions(type);
            assertNotNull(actions);
            assertEquals(items.length, actions.length);
            for (String a : actions) assertTrue(a != null && !a.isEmpty());
        }
    }

    @Test
    public void 动作标识各不相同() {
        String[] actions = LongPressMenu.actions(WebView.HitTestResult.SRC_ANCHOR_TYPE);
        for (int i = 0; i < actions.length; i++) {
            for (int j = i + 1; j < actions.length; j++) {
                assertTrue("动作标识重复会让 switch 走错分支", !actions[i].equals(actions[j]));
            }
        }
    }
}
