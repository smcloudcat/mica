# Mica v{{VERSION}}

[简体中文](#zh-cn) | [English](#en)

发布日期 / Published: {{PUBLISHED_DATE_YYYY_MM_DD}} (UTC) · [Release](https://github.com/smcloudcat/mica/releases/tag/v{{VERSION}})

<a id="zh-cn"></a>
## 简体中文

### 版本摘要

{{ZH_USER_FACING_SUMMARY}}

### 变更内容

- {{ZH_CHANGE_WITH_USER_IMPACT_AND_AFFECTED_DEVICES}}

### 下载与安装

从下方[下载文件](#assets)按设备架构选择 APK；两个包内容相同，只是内置内核架构不同。

- Android arm64：绝大多数手机与平板使用 `Mica-{{VERSION}}-android-arm64.apk`。
- Android x86_64：模拟器或 x86_64 平板使用 `Mica-{{VERSION}}-android-x86_64.apk`。
- 用系统安装器安装，按需允许「安装未知应用」；系统要求 Android {{MIN_SDK_ANDROID_VERSION}} 及以上。

### 升级与兼容性

- {{ZH_UPGRADE_STEPS_DATA_COMPATIBILITY_AND_BREAKING_CHANGES}}
- {{ZH_PLATFORM_REQUIREMENTS_AND_REPLACEMENT_INSTALL_POLICY}}

### 校验与已知限制

| 验证项 | 本版状态 | 证据 / 范围 |
| --- | --- | --- |
| {{ZH_VERIFICATION_ITEM}} | {{ZH_EVIDENCE_BASED_STATUS_OR_NOT_TESTED}} | {{ZH_ACTUAL_SCOPE_AND_EVIDENCE}} |

- 未验证范围：{{ZH_UNTESTED_DEVICES_OR_SCENARIOS}}
- 已知限制与规避方式：{{ZH_KNOWN_LIMITATIONS_AND_WORKAROUNDS}}
- 两个 APK 使用与上一版相同的签名证书，可覆盖安装；debug 包签名不同，不能与 release 包互相覆盖。

<a id="en"></a>
## English

### Summary

{{EN_USER_FACING_SUMMARY}}

### Changes

- {{EN_CHANGE_WITH_USER_IMPACT_AND_AFFECTED_DEVICES}}

### Downloads & installation

Pick the APK matching your device ABI from the shared [assets table](#assets) below; both builds are identical apart from the bundled core architecture.

- Android arm64: `Mica-{{VERSION}}-android-arm64.apk` for almost every phone and tablet.
- Android x86_64: `Mica-{{VERSION}}-android-x86_64.apk` for emulators and x86_64 tablets.
- Install with the system installer and allow "install unknown apps" when asked. Requires Android {{MIN_SDK_ANDROID_VERSION}} or newer.

### Upgrade & compatibility

- {{EN_UPGRADE_STEPS_DATA_COMPATIBILITY_AND_BREAKING_CHANGES}}
- {{EN_PLATFORM_REQUIREMENTS_AND_REPLACEMENT_INSTALL_POLICY}}

### Verification & known limitations

| Check | Release-specific status | Evidence / scope |
| --- | --- | --- |
| {{EN_VERIFICATION_ITEM}} | {{EN_EVIDENCE_BASED_STATUS_OR_NOT_TESTED}} | {{EN_ACTUAL_SCOPE_AND_EVIDENCE}} |

- Untested scope: {{EN_UNTESTED_DEVICES_OR_SCENARIOS}}
- Known limitations and workarounds: {{EN_KNOWN_LIMITATIONS_AND_WORKAROUNDS}}
- Both APKs use the same signing certificate as the previous release, so they upgrade in place; debug builds use a different signature and cannot replace a release build.

<a id="assets"></a>
## Assets / 下载文件

| Platform / 平台 | 文件 / File | 用途 / Purpose |
| --- | --- | --- |
| Android arm64 | [Mica-{{VERSION}}-android-arm64.apk](https://github.com/smcloudcat/mica/releases/download/v{{VERSION}}/Mica-{{VERSION}}-android-arm64.apk) | arm64-v8a 主程序 / App |
| Android x86_64 | [Mica-{{VERSION}}-android-x86_64.apk](https://github.com/smcloudcat/mica/releases/download/v{{VERSION}}/Mica-{{VERSION}}-android-x86_64.apk) | x86_64 主程序 / App |
