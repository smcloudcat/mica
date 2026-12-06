package com.mica.browser.update;

import java.util.List;
import java.util.Locale;

/**
 * Release 资产命名约定解析（纯逻辑，便于单测）。
 *
 * <p>约定（见 .github/workflows/release.yml）：</p>
 * <pre>
 * 完整版  Mica-1.2.0-android-arm64.apk
 * 精简版  Mica-Lite-1.2.0-android-arm64.apk
 * </pre>
 *
 * <p>两个包 applicationId 与签名完全一致，可互相当作升级包覆盖安装，
 * 所以「谁去匹配谁」必须严格区分：精简版绝不能自动拉走完整版（体积差 3 倍），
 * 完整版也不该被降级成精简版。</p>
 */
public final class ReleaseAsset {

    private ReleaseAsset() {}

    /** 名字里带 Lite 的就是精简版。大小写不敏感。 */
    public static boolean isLite(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).contains("lite");
    }

    /** 是否是为该 ABI 打的包：必须以 {@code -android-<abi>.apk} 结尾。 */
    public static boolean matchAbi(String name, String abi) {
        if (name == null || abi == null || abi.trim().isEmpty()) return false;
        return name.toLowerCase(Locale.ROOT)
                .endsWith("-android-" + abi.trim().toLowerCase(Locale.ROOT) + ".apk");
    }

    /**
     * 在资产名列表里挑一个。
     *
     * @param lite true 只认精简版，false 只认完整版（不做跨形态回退）
     * @return 命中的下标，没有返回 -1
     */
    public static int pick(List<String> names, String abi, boolean lite) {
        if (names == null || names.isEmpty()) return -1;
        for (int i = 0; i < names.size(); i++) {
            String n = names.get(i);
            if (!matchAbi(n, abi)) continue;
            if (isLite(n) == lite) return i;
        }
        return -1;
    }
}
