package com.mica.browser.i18n;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Locale;

/** {@link I18n} 里纯计算的部分：语言标签 ↔ Locale。 */
public class I18nTest {

    @Test
    public void 语言标签映射到对应Locale() {
        assertEquals(Locale.SIMPLIFIED_CHINESE, I18n.localeOf("zh"));
        assertEquals(Locale.ENGLISH, I18n.localeOf("en"));
    }

    @Test
    public void 空串与未知标签表示不覆盖系统语言() {
        assertNull("空串 = 跟随系统，必须返回 null 让调用方直接用系统资源", I18n.localeOf(""));
        assertNull(I18n.localeOf(null));
        assertNull("没见过的标签按跟随系统处理，不能猜一个相近的语言", I18n.localeOf("ja"));
    }

    @Test
    public void 语言标签常量不能被写错() {
        // 这三个值会落进 SharedPreferences，改了就等于把用户的选择清空
        assertEquals("", I18n.FOLLOW);
        assertEquals("zh", I18n.ZH);
        assertEquals("en", I18n.EN);
    }

    @Test
    public void 英文判断使用实际资源Locale而非偏好标签() {
        assertTrue(I18n.isEnglish(Locale.ENGLISH));
        assertTrue(I18n.isEnglish(Locale.US));
        org.junit.Assert.assertFalse(I18n.isEnglish(Locale.SIMPLIFIED_CHINESE));
        org.junit.Assert.assertFalse(I18n.isEnglish(null));
    }
}
