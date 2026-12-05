# Mica 发布规范 / Releasing

[简体中文](#zh-cn) | [English](#en)

<a id="zh-cn"></a>
## 简体中文

### 1. 发布约定

- 发布标题固定为 `Mica vX.Y.Z`，预发布保留实际后缀，例如 `Mica vX.Y.Z-rc.1`；不添加营销副标题。
- 每个版本只有一份中英双语正文：中文在前、英文随后，使用显式 `zh-cn`、`en`、`assets` 锚点；资产表由两种语言共享。
- 从 [RELEASE_TEMPLATE.md](RELEASE_TEMPLATE.md) 复制为 `releases/vX.Y.Z.md`，替换全部 `{{...}}`，删除编写提示与无关项目；正式正文不得留占位符。
- 固定章节为版本摘要、变更内容、下载与安装、升级与兼容性、校验与已知限制；英文保持对应结构和同等信息。
- 摘要解释本版给用户带来的变化；变更写影响与必要操作，不写开发日记、不直接复制提交日志。仅在需要时增加新增、修复、改进、安全分类。
- 发布日期写实际 UTC 日期 `YYYY-MM-DD`，提供真实 Release 链接；资产表只链接该版本已上传、核实过的文件，不猜测不存在的产物。
- 验证状态必须有本版证据；未测、失败、受限分别注明。构建成功不等于运行或安装验证通过，没有收到反馈不等于「无已知问题」。
- 仅调整文档或已发布 Release 正文，不增加应用版本、不重新打包、不移动或重建已有 tag；更正事实时保留原有下载资产。

### 2. 版本与发布前门禁

1. 稳定版使用递增 `X.Y.Z`；预发布使用合法 SemVer 后缀，tag 一律带 `v`。确认 tag 尚不存在且目标提交正确。
2. `app/build.gradle` 是唯一版本来源：`versionName` 与 `versionCode` 必须同时修改。约束为 `minor`、`patch` 小于 1000，`versionCode = major * 1000000 + minor * 1000 + patch`（`1.0.0` → `1000000`），并且必须高于上一版，否则无法覆盖安装升级。
3. `README.md` / `README.en.md` 里的体积、系统要求与功能描述若与本版不符，随本版一起更正；不要把版本号硬编码进 README。
4. 确认工作区改动归属：`keystore.properties`、`*.jks`、`local.properties`、`m2repo/`、`build/` 不得进入提交；提交前 `git status` 逐项复核。
5. 构建环境需 JDK 17+、Android SDK（`compileSdk 36`）。有缓存时可离线构建，否则需要能访问 Google Maven。
6. 记录本版实际执行的验证范围与结果：`aapt2` 元信息、`apksigner` 签名、安装冒烟，以及代理/DNS/插件等受影响功能的手工路径。未执行的项如实标注为未测。
7. 同一份源码必须先以 debug 包在真机或模拟器上跑过受影响功能，再出 release 包；release 与 debug 签名不同，两者不能互相覆盖安装。

```bash
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

### 3. 签名与构建资产

1. 签名材料不入库。发布机需要仓库根 `keystore.properties`（参考 `keystore.properties.example`，已被 `.gitignore` 忽略），或环境变量 `MICA_KEYSTORE_FILE` / `MICA_KEYSTORE_PASSWORD` / `MICA_KEY_ALIAS` / `MICA_KEY_PASSWORD`。
2. 始终使用同一张既有 release 证书；轮换证书等于让所有用户卸载重装，必须有明确过渡方案。私钥丢失即无法再发布可覆盖升级的版本，keystore 与口令须离线备份。
3. 缺少签名配置时 Gradle 会打印警告并产出未签名 release 包。未签名包只能本地验证，不得上传为发布资产。
4. 产物为 `app/build/outputs/apk/release/app-arm64-v8a-release.apk` 与 `app-x86_64-release.apk`，按模板重命名为 `Mica-X.Y.Z-android-arm64.apk`、`Mica-X.Y.Z-android-x86_64.apk`，只在 `dist/`（已忽略）暂存。
5. 内置内核 `app/src/main/jniLibs/<abi>/libmihomo.so` 已入库，release 构建不再下载内核；不要为了减小仓库体积在发布流程中临时替换内核来源。

### 4. 先提交说明，再打 tag

1. 在 `releases/vX.Y.Z.md` 写完本版正式双语说明，并同步更新 `releases/README.md` 的版本索引。
2. 版本修改、代码、文档一起 commit、push，再创建并推送指向该提交的 `vX.Y.Z` tag。共享远端操作按维护者授权执行。
3. 推送前确认远端默认分支为 `main`，且 `git ls-remote` 里不存在同名 tag。
4. 只推 tag 不等于发布完成：Release 未上传资产、未公开、未回验之前都不能宣布完成。

### 5. 资产核验与发布

1. 用 Android build-tools 核对两个 APK：`aapt2 dump badging <APK>` 检查包名 `com.mica.browser`、`versionName`、`versionCode`、`native-code`（分别只有 `arm64-v8a` 或 `x86_64`），`apksigner verify --verbose --print-certs <APK>` 检查签名有效且证书 SHA-256 与上一版一致。
2. 记录两个文件的真实字节数与 SHA-256，正文和发布说明里引用的数据必须与实际上传的文件一致。
3. 用 `releases/vX.Y.Z.md` 作为正文创建 Release；稳定版不勾选 prerelease，只让目标稳定版本成为 latest。
4. 上传两个 APK 后，从真实 Release 下载地址回读一遍，核对可下载、文件名、大小与 SHA-256；不得使用草稿地址、latest 跳转或本机路径。
5. 公开后读取 GitHub 实际 `published_at`（UTC ISO 8601）；若跨日，修正正文与索引里的日期，不移动 tag。

### 6. 发布后验收

1. 检查 Release `draft=false`、标题、正文双语文案、latest 标志与两个资产齐全。
2. 在能覆盖旧版的设备上做一次覆盖安装，确认包名、签名一致且书签、历史、订阅、插件数据保留；模拟器可补 x86_64 包的安装冒烟。
3. 逐条确认受本版影响的路径（例如代理连通、DNS 切换、插件注入、证书面板）在 release 包上可用；未实测的平台与场景写进正文的「未验证范围」。
4. 从公开链接重新下载安装一次，确认真实用户在最新版本上能正常启动。
5. 若公开后发现缺陷，停止继续推广，按授权发布新补丁版本；不偷偷替换同名资产、不重用旧 tag、不用 `reset --hard` 处理远端分歧。

维护时同步检查 `README.md`、`README.en.md`、`releases/README.md`、`.github` 模板是否与本版实际能力一致，不把本机绝对路径、口令或日记式测试记录写进文档。

<a id="en"></a>
## English

### 1. Release contract

- Use exactly `Mica vX.Y.Z`, keeping any real prerelease suffix such as `-rc.1`; do not append a marketing subtitle.
- Maintain one bilingual body per version: Chinese first, English second, with explicit `zh-cn`, `en` and `assets` anchors and one shared assets table.
- Copy [RELEASE_TEMPLATE.md](RELEASE_TEMPLATE.md) to `releases/vX.Y.Z.md`, replace every `{{...}}`, remove editing instructions and irrelevant entries. A published body must contain no placeholders.
- Keep the five sections: summary, changes, downloads & installation, upgrade & compatibility, verification & known limitations. English mirrors the structure and information.
- Explain user impact and required actions. Do not publish a development diary or paste a commit log; add Added/Fixed/Improved/Security categories only when useful.
- Use the real UTC date (`YYYY-MM-DD`) and the real Release link. Link only files actually uploaded and verified for this version.
- Verification claims need evidence from this release. Mark untested, failed and limited coverage explicitly; a successful build is not an install or runtime test.
- Documentation-only or Release-body corrections do not bump versions, rebuild packages or move existing tags; keep released assets intact.

### 2. Version and preflight gates

1. Use an increasing `X.Y.Z` for stable releases and valid SemVer suffixes for prereleases; prefix tags with `v`, confirm the tag does not exist and points at the intended commit.
2. `app/build.gradle` is the single source of version truth: change `versionName` and `versionCode` together. Require `minor, patch < 1000` and `versionCode = major * 1000000 + minor * 1000 + patch` (`1.0.0` → `1000000`), strictly greater than the previous release so in-place upgrades work.
3. Update `README.md` / `README.en.md` when size, requirements or features changed; never hardcode the version in the READMEs.
4. Review the working tree: `keystore.properties`, `*.jks`, `local.properties`, `m2repo/` and `build/` must never be committed. Check `git status` item by item before committing.
5. Building requires JDK 17+ and Android SDK with `compileSdk 36`. Use `--offline` only when the Gradle cache is populated; otherwise Google Maven must be reachable.
6. Record the verification actually performed: `aapt2` metadata, `apksigner` signature, install smoke test, and the manual paths for whatever this release touches (proxy, DNS, plugins). State anything not executed as untested.
7. Exercise the affected features with a debug build on a device or emulator before producing the release build. Debug and release signatures differ, so they cannot replace each other.

### 3. Signing and build assets

1. Signing material is never committed. The release machine needs a root `keystore.properties` (see `keystore.properties.example`, already gitignored) or the environment variables `MICA_KEYSTORE_FILE` / `MICA_KEYSTORE_PASSWORD` / `MICA_KEY_ALIAS` / `MICA_KEY_PASSWORD`.
2. Always sign with the existing release certificate. Rotating it forces every user to uninstall and reinstall; a planned migration is mandatory if it ever happens. Back up the keystore and passwords offline — without them no further upgradable release is possible.
3. Without signing configuration Gradle warns and produces an unsigned release APK. Unsigned APKs are for local checks only and must never be published.
4. Outputs are `app-arm64-v8a-release.apk` and `app-x86_64-release.apk` under `app/build/outputs/apk/release/`. Rename them to `Mica-X.Y.Z-android-arm64.apk` and `Mica-X.Y.Z-android-x86_64.apk` and stage them only in the ignored `dist/`.
5. The bundled core (`app/src/main/jniLibs/<abi>/libmihomo.so`) is tracked; release builds never download it. Do not swap its source ad hoc during a release.

### 4. Commit notes before tagging

1. Finish `releases/vX.Y.Z.md` and update the index in `releases/README.md`.
2. Commit version, code and documentation together, push them, then create and push `vX.Y.Z` at that commit. Remote operations require the maintainer's authorization.
3. Confirm the default branch is `main` and that `git ls-remote` shows no tag with the same name.
4. A pushed tag is not a finished release: it counts only after assets are uploaded, the release is public and everything has been re-verified.

### 5. Verify assets and publish

1. Inspect both APKs with Android build-tools: `aapt2 dump badging <APK>` for package `com.mica.browser`, `versionName`, `versionCode` and `native-code` (exactly `arm64-v8a` or `x86_64` per file); `apksigner verify --verbose --print-certs <APK>` for a valid signature whose certificate SHA-256 matches the previous release.
2. Record the real byte size and SHA-256 of both files; numbers quoted in the notes must match the uploaded bytes.
3. Create the Release with `releases/vX.Y.Z.md` as the body. Stable releases are not marked prerelease, and only the intended stable version becomes latest.
4. Download both assets back from the real Release URLs and confirm availability, filename, size and SHA-256. Never use draft URLs, `latest` redirects or local paths.
5. After publishing, read GitHub's actual UTC ISO 8601 `published_at`; if publication crossed midnight, correct the date in the notes and index without moving the tag.

### 6. Accept the release

1. Confirm `draft=false`, the title, both language sections, the latest flag and both assets.
2. Perform an in-place upgrade on a device that has the previous version installed; confirm package and signature match and that bookmarks, history, subscriptions and plugins survive. Install the x86_64 build on an emulator as a smoke test.
3. Re-check every path this release touched (proxy connectivity, DNS switching, plugin injection, certificate sheet) on the release build; list untested platforms and scenarios under "untested scope".
4. Install once more from the public download link to prove a real user can start this version.
5. If a defect appears after publication, stop promoting the release and ship a patch version under authorization. Never silently replace same-name assets, reuse tags, or use `reset --hard` to hide divergence.

Keep `README.md`, `README.en.md`, `releases/README.md` and the `.github` templates aligned with actual capabilities; never write local absolute paths, passwords or diary-style test logs into the repository.
