package com.mica.browser.plugin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** 插件权限：规范化、默认值、授予判定、摘要文案。 */
public class PluginPermissionsTest {

    @Test
    public void 未声明权限时给默认的日志与提示() {
        Set<String> p = PluginPermissions.effective(null);
        assertTrue(p.contains(PluginPermissions.LOG));
        assertTrue(p.contains(PluginPermissions.TOAST));
        // store 是唯一会落盘的能力，不声明不能给
        assertFalse(p.contains(PluginPermissions.STORE));
    }

    @Test
    public void 声明了空数组就是真的不要权限() {
        Set<String> p = PluginPermissions.effective(PluginPermissions.normalize(Collections.emptyList()));
        assertTrue(p.isEmpty());
    }

    @Test
    public void 未声明与空数组必须区分开() {
        // effective(null) 有默认值，effective(空集合) 没有 —— 这是「兼容旧插件」与
        // 「作者明确说了不要」的分界
        assertNull(PluginPermissions.normalize(null));
        assertEquals(0, PluginPermissions.normalize(Collections.emptyList()).size());
    }

    @Test
    public void 规范化会去空白转小写去重并保持顺序() {
        Set<String> p = PluginPermissions.normalize(
                Arrays.asList(" STORE", "toast", "STORE", " store"));
        assertEquals(Arrays.asList(PluginPermissions.STORE, PluginPermissions.TOAST),
                new java.util.ArrayList<>(p));
    }

    @Test
    public void 未知权限被丢弃() {
        Set<String> p = PluginPermissions.normalize(
                Arrays.asList("store", "filesystem", "camera", "net"));
        assertEquals(1, p.size());
        assertTrue(p.contains(PluginPermissions.STORE));
    }

    @Test
    public void null项不会抛异常() {
        Set<String> p = PluginPermissions.normalize(Arrays.asList(null, "log", null));
        assertEquals(1, p.size());
        assertTrue(p.contains(PluginPermissions.LOG));
    }

    @Test
    public void 授予判定只认集合里的() {
        Set<String> p = new LinkedHashSet<>(Arrays.asList(PluginPermissions.LOG));
        assertTrue(PluginPermissions.granted(p, PluginPermissions.LOG));
        assertFalse(PluginPermissions.granted(p, PluginPermissions.STORE));
        assertFalse(PluginPermissions.granted(null, PluginPermissions.LOG));
        assertFalse(PluginPermissions.granted(p, null));
    }

    @Test
    public void 摘要按固定顺序拼接() {
        Set<String> p = new LinkedHashSet<>(
                Arrays.asList(PluginPermissions.LOG, PluginPermissions.STORE, PluginPermissions.TOAST));
        assertEquals("读写插件配置 · 弹原生提示 · 写开发者日志",
                PluginPermissions.summary(p));
    }

    @Test
    public void 空权限摘要给明确说法() {
        assertEquals("无需额外权限", PluginPermissions.summary(Collections.emptySet()));
        assertEquals("无需额外权限", PluginPermissions.summary(null));
    }

    @Test
    public void 权限都有中文标签与解释() {
        for (String perm : PluginPermissions.ALL) {
            assertFalse(PluginPermissions.label(perm).isEmpty());
            assertFalse(PluginPermissions.detail(perm).isEmpty());
            // 标签不能直接暴露英文 id，读起来才知道是什么
            assertFalse(PluginPermissions.label(perm).equals(perm));
        }
    }

    @Test
    public void 未声明时要有醒目提示() {
        assertTrue(PluginPermissions.declarationNote(false).contains("未声明"));
        assertTrue(PluginPermissions.declarationNote(true).contains("声明"));
    }
}
