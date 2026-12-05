package com.mica.browser.ui;

import android.graphics.Color;

/** 主题调色板：浅色 / 深色。 */
public final class Theme {

    public boolean dark;

    // 文字
    public int textPrimary, textSecondary, textTertiary;
    // 玻璃
    public int glassFill, glassFillStrong, glassStroke, glassShadow;
    // 背景
    public int bg, scrim;
    public int accent, accent2, accent3;
    public int divider;
    public int danger;

    public static Theme light() {
        Theme t = new Theme();
        t.dark = false;
        t.textPrimary = 0xFF141821;
        t.textSecondary = 0xFF5A6273;
        t.textTertiary = 0xFF8B93A5;
        t.glassFill = 0xB8FFFFFF;
        t.glassFillStrong = 0xF2FFFFFF;
        t.glassStroke = 0x66FFFFFF;
        t.glassShadow = 0x1A1B2233;
        t.bg = 0xFFF2F4FA;
        t.scrim = 0x730B0F18;
        t.accent = 0xFF5B7CF7;
        t.accent2 = 0xFF9B7BFF;
        t.accent3 = 0xFF3FD2C0;
        t.divider = 0x14000000;
        t.danger = 0xFFE0575B;
        return t;
    }

    public static Theme dark() {
        Theme t = new Theme();
        t.dark = true;
        t.textPrimary = 0xFFF3F5FA;
        t.textSecondary = 0xFFA8B0C2;
        t.textTertiary = 0xFF6E7688;
        t.glassFill = 0xB8141821;
        t.glassFillStrong = 0xF21A1F29;
        t.glassStroke = 0x1FFFFFFF;
        t.glassShadow = 0x66000000;
        t.bg = 0xFF0A0C11;
        t.scrim = 0x99000000;
        t.accent = 0xFF7C95FF;
        t.accent2 = 0xFFB592FF;
        t.accent3 = 0xFF4FE0CD;
        t.divider = 0x1FFFFFFF;
        t.danger = 0xFFFF6B6F;
        return t;
    }

    public int accentGradientStart() { return accent; }
    public int accentGradientEnd() { return accent2; }

    /** 玻璃面板渐变色（顶部略亮）。 */
    public int[] glassGradient() {
        if (dark) return new int[]{0xC41B2029, 0xD2111419};
        return new int[]{0xC9FFFFFF, 0xE8FBFCFF};
    }

    public int onAccent() { return Color.WHITE; }
}
