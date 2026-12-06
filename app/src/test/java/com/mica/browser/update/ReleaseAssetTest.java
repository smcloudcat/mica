package com.mica.browser.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 资产命名约定解析：精简版与完整版绝不能互相串包。 */
public class ReleaseAssetTest {

    private static List<String> names(String... n) {
        return new ArrayList<>(Arrays.asList(n));
    }

    @Test
    public void 识别精简版_大小写不敏感() {
        assertTrue(ReleaseAsset.isLite("Mica-Lite-1.2.0-android-arm64.apk"));
        assertTrue(ReleaseAsset.isLite("MICA-LITE-1.2.0-android-arm64.apk"));
        assertTrue(ReleaseAsset.isLite("mica-lite-1.2.0-android-x86_64.apk"));
        assertFalse(ReleaseAsset.isLite("Mica-1.2.0-android-arm64.apk"));
        assertFalse(ReleaseAsset.isLite("SHA256SUMS.txt"));
        assertFalse(ReleaseAsset.isLite(null));
    }

    @Test
    public void 匹配架构_必须以约定后缀结尾() {
        assertTrue(ReleaseAsset.matchAbi("Mica-1.2.0-android-arm64.apk", "arm64"));
        assertTrue(ReleaseAsset.matchAbi("Mica-Lite-1.2.0-android-x86_64.apk", "x86_64"));
        assertFalse(ReleaseAsset.matchAbi("Mica-1.2.0-android-x86_64.apk", "arm64"));
        assertFalse(ReleaseAsset.matchAbi("Mica-1.2.0-android-arm64.apk.bak", "arm64"));
        assertFalse(ReleaseAsset.matchAbi("SHA256SUMS.txt", "arm64"));
        assertFalse(ReleaseAsset.matchAbi("Mica-1.2.0-android-arm64.apk", ""));
        assertFalse(ReleaseAsset.matchAbi(null, "arm64"));
    }

    @Test
    public void 挑选_按形态与架构各取所需() {
        List<String> all = names(
                "Mica-1.2.0-android-arm64.apk",
                "Mica-Lite-1.2.0-android-arm64.apk",
                "Mica-1.2.0-android-x86_64.apk",
                "Mica-Lite-1.2.0-android-x86_64.apk",
                "SHA256SUMS.txt");
        assertEquals(0, ReleaseAsset.pick(all, "arm64", false));
        assertEquals(1, ReleaseAsset.pick(all, "arm64", true));
        assertEquals(2, ReleaseAsset.pick(all, "x86_64", false));
        assertEquals(3, ReleaseAsset.pick(all, "x86_64", true));
    }

    @Test
    public void 挑选_不跨形态回退() {
        List<String> onlyFull = names("Mica-1.2.0-android-arm64.apk", "SHA256SUMS.txt");
        assertEquals(-1, ReleaseAsset.pick(onlyFull, "arm64", true));
        List<String> onlyLite = names("Mica-Lite-1.2.0-android-arm64.apk");
        assertEquals(-1, ReleaseAsset.pick(onlyLite, "arm64", false));
    }

    @Test
    public void 挑选_顺序无关且空输入安全() {
        List<String> reversed = names(
                "Mica-Lite-1.2.0-android-arm64.apk",
                "Mica-1.2.0-android-arm64.apk");
        assertEquals(1, ReleaseAsset.pick(reversed, "arm64", false));
        assertEquals(0, ReleaseAsset.pick(reversed, "arm64", true));
        assertEquals(-1, ReleaseAsset.pick(names(), "arm64", false));
        assertEquals(-1, ReleaseAsset.pick(null, "arm64", true));
        // 别的架构一个都没有
        assertEquals(-1, ReleaseAsset.pick(reversed, "armeabi-v7a", false));
    }
}
