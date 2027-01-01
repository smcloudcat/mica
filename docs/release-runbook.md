# 发布与验收操作手册（Runbook）

本文记录 Mica 正式版（stable channel）从切版本到公开 Release、覆盖安装验收与事后复核的完整流程，以 0.8.1／0.8.2 的实际执行为依据。CI 标签构建只产出**预发布草稿**，不能直接当作正式版公开。

## 1. 版本号与产物命名规则

`npm run check:release`（`scripts/verify-release.cjs`）强制检查：

- `package.json.version` 必须是严格三段稳定语义版本 `X.Y.Z`（不含 `-dev` 等后缀），并通过 `compareVersions` 自检；
- `android/app/build.gradle` 的 `versionName` 必须等于 `package.json.version`；`versionCode` 必须是 `1..2,100,000,000` 之间的安全整数；
- debug 构建类型必须保留 `applicationIdSuffix '.dev'` 和 `versionNameSuffix '-dev'`（即 `.dev` 包身份与发布包永久隔离）；
- 若环境变量 `GITHUB_REF` 以 `refs/tags/` 开头（CI tag 构建），tag 必须精确等于 `refs/tags/v<version>`；
- 输出两个产物命名：
  - CI 开发包：`Mica-<version>-dev-Android-arm64.apk`（`.dev` 包，debug key 临时签名）
  - 正式发布包：`Mica-<version>-Android-arm64.apk`（`cn.czzu.mica`，持久 PKCS12 签名）

### 已发布版本及本地候选与 `versionCode` 对照

| 标签 | `versionCode` | 发布提交 | 说明 |
| --- | --- | --- | --- |
| `v0.7.0` | 9 | `6c68fae` | 首个正式 tag 版本（2026-12-24） |
| `v0.7.1` | 10 | `363c2ec` | 2026-12-24 |
| `v0.8.0` | 12 | `6cb5ce6` | `versionCode 11` 曾被开发期 `0.7.2`（提交 `94afdde`）占用但未单独打 tag；0.7.2 的功能（密码本、加密备份 v2、搜索记录、Chrome 导入等）最终随 0.8.0 一起发布，README 中保留「0.7.2」功能小节标题即源于此 |
| `v0.8.1` | 13 | `6dbb76c` | 性能与可靠性批次（2026-12-26 凌晨公开） |
| `v0.8.2` | 14 | `c015d22` | 侧栏修复与快照增量/后台序列化（2026-12-26 公开，`releaseId 498075936`） |
| `v0.8.3` | 15 | 待提交 | 本地候选，未打 tag／未发布。旧候选见 §8.3、§8.4，密码本与网页工具候选见 §8.5，实体平板调试包见 §8.7；Windows 安装器跨版直升待独立环境实测。 |
| `v0.8.4` | 16 | `1dfab16` | 未公开候选标签，发布前生产依赖审计发现 CSV 解析库告警，保留标签和本地验收，不发布该候选。 |
| `v0.8.5` | 17 | `5c9720c` | 未公开候选，依赖审计通过，但打包自测发现旧界面断言，停止公开并保留标签。 |
| `v0.8.6` | 18 | `f7179da` | 2027-01-02 02:09（UTC+8）公开，`releaseId 506724912`，15 项资产已核验并确认 latest；旧版资产保留。整合前述候选，不代表全部升级项完成。 |

`versionCode` 必须单调递增，即使跳号（如 10 → 12）也不能复用旧值。

### 构建身份与本地渠道

`npm run build` 在 `dist/build-info.json` 生成独立身份（时间、源码输入 SHA-256、随机后缀），与业务版本分开。同版重构建也有不同 ID；源码输入集见 `scripts/build-identity.cjs`，不含 `.workbuddy`、个人配置、签名材料、文档或生成二进制。源码摘要不替代安装器/运行时文件哈希，也不是代码签名。

未设置 `MICA_BUILD_CHANNEL` 时为 `local`；`dev` 为开发，`stable` 仅由受控发布构建显式选择，不能由无后缀版本号推断。Windows tag 工作流显式指定 stable，分支手动构建仍为 local；Android debug 包以实际 `-dev` 身份强制显示 dev。`--dev` 在线源码运行不借用旧 dist 身份。`build-windows.cjs` 在打包前拒绝源码摘要与 dist 不符的旧构建，并将身份写入安装器 manifest；安装后需与关于页核对。诊断只复制软件白名单，不包含用户资料或自动上传。

## 2. 切版本检查清单（提交到 `main` 并打 tag）

需要同步修改的位置（0.8.2 实操核对过）：

1. `package.json`：`"version": "X.Y.Z"`。
   - 现状说明：`package-lock.json` 顶层的 `"version"` 字段历史上未随每次发版同步（0.8.2 时仍为 `"0.7.1"`），`npm run check:release` 也不检查它；为避免 lockfile 其他字段意外变动，0.8.1／0.8.2 沿用了不改 lockfile 的做法。若后续决定同步 lockfile，需单独用 `npm install --package-lock-only` 生成并审查 diff。
2. `android/app/build.gradle`：`versionCode <递增整数>`、`versionName 'X.Y.Z'`。
3. `src/App.tsx` 与 `src/bridge.ts`：初始/预览快照中的 `version: "X.Y.Z"`（界面预览与初始占位显示用，运行时真值来自原生 `BuildConfig.VERSION_NAME` 或桌面 `package.json`）。
4. `MicaInstrumentation.java` 的 smoke 使用稳定通道真实返回的 tag，校验官方地址与版本对应、稳定版不高于当前候选基础版本。候选公开前可以读到上一版，不要把尚未发布的 tag 写死在断言中。正式公开后仍须按 §6 核对线上 tag 和全部资产。
5. `README.md`：
   - 「Android」一节开发版版本号 `X.Y.Z-dev`；
   - 「Android 发布签名」一节 `X.Y.Z` 对应 `versionCode=N`；
   - 「Windows 安装包与发行版」一节已发布正式版列表加入 `vX.Y.Z`；
   - 新增当版本功能/修复章节（放在上一版本章节之前，保持倒序或现有编排一致）。
6. `CHANGELOG.md`：顶部新增 `## [X.Y.Z] - YYYY-MM-DD` 条目，并在文件末尾补充 `[X.Y.Z]: https://github.com/smcloudcat/mica/releases/tag/vX.Y.Z` 链接引用；`tests/docs.test.cjs` 会断言顶部版本与 `package.json` 一致且包含对应 tag URL。
7. 运行 `npm run check:release` 确认输出 `RELEASE_INPUTS_OK {"version":"X.Y.Z","versionCode":N,...}`，并跑 `npm run build`、`npm test`、Android JVM 测试。
8. 提交规范沿用：`chore(release): bump Mica to X.Y.Z (versionCode N) and document ...`。
   - 分支与标签：0.8.1／0.8.2 流程为从功能提交切 `release/X.Y.Z`（或直接功能提交在 `main`）→ 版本提交 → 创建附注标签 `git tag -a vX.Y.Z -m "Mica X.Y.Z stable release"` → 推送标签与 `main`（并确保 `main` 与标签提交一致：0.8.2 是将 `release/0.8.2` 的版本提交合回 `main` 后 `main` 与 `origin/main` 均指向 `c015d22`）。**已推送的公开 tag 不要改写**；若标签消息笔误尚未触发正式流程，先确认没有已依赖它的构建再处理（0.8.2 在推送前重写过一次附注消息使其与 `v0.8.1` 风格一致）。

## 3. CI 工作流行为

### 3.1 `Mica source checks`（`.github/workflows/check.yml`）

- 触发：push 到 `main`、pull request。
- 步骤：`ubuntu-latest` + Node 22，`npm ci --ignore-scripts` → `node scripts/build-subscription.cjs host` → `npm test` → `npm audit --omit=dev --registry=https://registry.npmjs.org` → `npm run check:release` → `npm run build`。宿主解码器须在并行测试前准备；单测的内核存在性由夹具提供，不依赖工作区残留二进制。
- 非 tag ref 上 `check:release` 仍校验 `package.json`/`versionName` 相等、`versionCode` 范围及 debug `.dev`/`-dev` 身份；tag ref 还要求 tag 精确匹配 `v<version>`。

### 3.2 `Mica release`（`.github/workflows/release.yml`）

触发：`push` tags `v*.*.*` 或 `workflow_dispatch`（可勾选 `signed_android`）。若在 `workflow_dispatch` 中手动选择 `v*.*.*` tag ref，`publish` 条件仍满足并会创建草稿 Release；选择分支 ref 的手动运行只构建、验测并上传 artifact，不创建 Release。

Android 的 `android` 与 `android-signed` job 使用 Temurin 25、Android SDK platform 36 与 build-tools 36.0.0；Windows job 在 `npm ci` 后显式执行 `node node_modules/electron/install.js` 安装锁定的 Electron runtime，并在并行 Node 测试前构建宿主订阅解码器。

| Job | Runner 与条件 | 做什么 | 上传的 artifact / 产物 |
| --- | --- | --- | --- |
| `windows`（Windows x64 installer） | `windows-latest`，tag 或手动均跑 | `npm ci`、显式安装锁定 Electron runtime、`npm test`、`npm run check:release`、`npm run cores -- --platform windows`（校验下载 mihomo 与精确源码）、`npm run dist:win`；运行 `scripts/test-windows-installer.ps1`（首装、文件占用拒绝覆盖、解除占用重试、同版覆盖、配置保留）；依次验证打包版 smoke（联网）、privacy、feature、media | workflow artifact `Mica-windows-x64`（安装器、`.blockmap`、安装器 `.sha256`、mihomo 源码归档与 `.sha256`、许可/通知、`build-manifest.json`；**不上传 `win-unpacked/` 或免安装 zip**，后者在本地正式发布阶段制作）；`Mica-windows-smoke-logs` 通过 `if: always()` 收集已有诊断日志，无日志时跳过上传。 |
| `android`（Android arm64 development preview） | `ubuntu-latest`，tag 或手动均跑 | `npm ci`、构建共享 UI、拉取校验内核并同步 Android 资源，再运行 `testDebugUnitTest assembleDebug compileDebugAndroidTestJavaWithJavac`；Gradle debug 构建使用 runner 上的临时 debug keystore 自动签名，生成 `.dev` APK，staging 为 `Mica-<version>-dev-Android-arm64.apk`，并附带 SHA-256、`SHA256SUMS-android.txt`、mihomo 源码/校验和及 Mica/mihomo 许可 | workflow artifact `Mica-android-arm64-dev` |
| `android-signed`（Android arm64 signed release preview） | `ubuntu-latest`，**仅** `workflow_dispatch && inputs.signed_android` | `npm ci`、构建共享 UI、拉取校验内核并同步资源；使用 `android-release` environment 的 Secrets（`MICA_KEYSTORE_BASE64`、`MICA_KEYSTORE_PASSWORD`、`MICA_KEY_PASSWORD`、`MICA_KEY_ALIAS`）恢复持久签名身份，运行 `testReleaseUnitTest assembleRelease` 并跑 `scripts/verify-android.cjs` 验签与证书指纹；staging 正式命名 APK、对应源码/许可与 `SHA256SUMS-android-signed.txt` | workflow artifact `Mica-android-arm64-signed`（**不会自动公开到 Release**） |
| `publish`（Create draft preview release） | `ubuntu-latest`，仅 tag ref（`startsWith(github.ref, 'refs/tags/v')`；tag push 或手动选择 tag ref），`needs: [windows, android]` | 下载 `Mica-windows-x64` 与 `Mica-android-arm64-dev`，`sha256sum --check` 校验安装器/开发包/mihomo 源码并核对 `build-manifest.json` 中安装器与源码 SHA-256；用 `softprops/action-gh-release@v2`（`draft: true`、`prerelease: true`、`fail_on_unmatched_files: true`、`generate_release_notes: true`、`files: release/*`）创建草稿 | 一个 `draft=true`、`prerelease=true` 的 Release，含合并后的 12 项文件（含 `.dev` 调试 APK，不是正式签名 APK） |

`publish` 合并后的 12 项文件精确为：`Mica-<v>-Windows-x64-Setup.exe`、`Mica-<v>-Windows-x64-Setup.exe.blockmap`、`Mica-<v>-Windows-x64-Setup.exe.sha256`、`mihomo-v1.19.35-SOURCE.tar.gz`、`mihomo-v1.19.35-SOURCE.tar.gz.sha256`、`LICENSE-Mica.txt`、`LICENSE-mihomo.txt`、`NOTICE-mihomo.txt`、`THIRD_PARTY_NOTICES.md`、`build-manifest.json`、`Mica-<v>-dev-Android-arm64.apk`、`SHA256SUMS-android.txt`。前 10 项来自 `Mica-windows-x64` artifact；后 2 项仅由 `Mica-android-arm64-dev` artifact 提供。两个 artifact 都上传的 mihomo 源码/校验和与许可文件同名，下载到同一 `release/` 目录后只保留一份。

**重要**：应用内「检查更新」只读 GitHub `/releases/latest`（只返回 `draft=false`、`prerelease=false` 的最新发布），所以草稿与预发布不会被用户看到，也不会触发更新提示。tag 推送后应立即在 GitHub Actions 页面确认 `Mica release` 与 `Mica source checks` 两个 run 均为 `completed / success`（`android-signed` 在 tag push 时 skipped 属预期）。

## 4. 本地构建正式版资产

### 4.1 前置条件

- Windows x64 本机，Node 22+，完整安装依赖（含 Electron 45.8.2 Windows 二进制）与 NSIS 构建能力；本机代理若异常导致下载失败，先排查网络再重跑，不要跳过 `verify-build-inputs.cjs` 的哈希校验。
- Android 签名身份已初始化：默认在用户主目录 `.mica-signing/mica-release`（**仓库外**），由 `powershell scripts/android-release.ps1 -Initialize` 创建（密码用 Windows DPAPI `CurrentUser` 保护存为 `.clixml`）。DPAPI 加密只绑定当前 Windows 账户与机器，**必须另行离线备份 keystore 文件与明文可恢复密码**。脚本绝不覆盖已有目录。
- 本地构建的提交必须与 tag 提交完全一致（`git rev-parse HEAD` == `git rev-parse vX.Y.Z^{commit}`，工作树干净）。

### 4.2 Windows 安装包

```powershell
npm run dist:win
```

- 输出目录记录在 `release/windows-build.json`，同时命令行打印 `WINDOWS_BUILD_DIRECTORY release/windows-<后缀>`。
- 该脚本设置 `CSC_IDENTITY_AUTO_DISCOVERY=false`（不签名），调用 electron-builder 的 `publish: "never"`，要求安装器大于 30 MB 且 `win-unpacked/Mica.exe` 存在，然后计算 SHA-256 与 MD5，复制 `LICENSE-Mica.txt`、`LICENSE-mihomo.txt`、`NOTICE-mihomo.txt`、`THIRD_PARTY_NOTICES.md`、mihomo 源码归档与 `.sha256`，写 `build-manifest.json`。
- 保留整个输出目录不清理（失败构建也不复用目录），方便事后审计与重传。
- 额外制作免安装包：把 `win-unpacked` 完整内容压缩为 `Mica-<version>-Windows-x64-unpacked.zip`（解压后整个文件夹一起运行，不要只拷贝单个 exe）。

### 4.3 Android 持久签名包

PowerShell 中（不要从 Bash 调 `powershell.exe`；若当前会话 `$ErrorActionPreference='Stop'` 导致 Gradle 原生 stderr 输出中断脚本，可在该脚本调用内设为 `'Continue'` 并以 `$LASTEXITCODE` 判断成败）：

```powershell
scripts/android-release.ps1 -Build
node scripts/verify-android.cjs android/app/build/outputs/apk/release/app-release.apk
```

`scripts/android-release.ps1` 的常用参数与行为：

| 参数 | 行为 |
| --- | --- |
| `-Initialize` | 在仓库外默认目录 `~/.mica-signing/mica-release`（或 `-SigningDirectory`）创建 RSA 3072 / PKCS12 身份、10000 天有效期的发布密钥、公钥 DER 与 DPAPI `CurrentUser` 保护的密码文件；目录已存在或位于仓库内时拒绝执行，绝不覆盖。 |
| `-Build` | 先检查版本，重新构建并同步共享 UI；仅构建测试 APK 时跳过 UI 构建。要求签名身份文件完整且公钥摘要与 `identity.json` 一致；仅在当前进程临时设置签名环境变量，执行 `testReleaseUnitTest assembleRelease --offline`，再用 `verify-android.cjs` 校验包名、版本、非 debuggable、v2/v3 签名、固定证书及前端资源，退出时恢复环境变量。 |
| `-WithInstrumentation` | 在 `-Build` 基础上额外构建 release `androidTest` APK。 |
| `-InstrumentationOnly` | 只构建 release `androidTest` APK，不构建/安装正式 APK；必须与 `-Build` 同用且不能同时 `-FeatureTest`。 |
| `-FeatureTest` | 在 `-Build` 基础上构建并安装正式 APK 与 release 测试 APK，在 `-DeviceSerial`（默认 `HA1XXATJ`，其他设备必须显式传入）运行 `-e featureTest true cn.czzu.mica.test/cn.czzu.mica.MicaInstrumentation` 并核对通过标记。 |

`verify-android.cjs` 独立检查 `applicationId == cn.czzu.mica`、`versionName`/`versionCode` 与项目一致、`debuggable=false`、APK v2/v3 签名有效，以及签名证书 SHA-256 等于 `resources/android-release-certificate.sha256`（当前公开证书 SHA-256 前缀 `eef8a7ea…`）。

验签需要保留本次构建的 `dist/`。`webAssetsVerified` 表示 APK 的 `assets/web/` 已与该目录和 `THIRD_PARTY_NOTICES.md` 按文件名和内容比对，缺失、多余、重复、字节不符均失败。把通过校验的 `app-release.apk` 复制并命名为 `Mica-<version>-Android-arm64.apk`。`.dev` 包不得改名充当正式包。

### 4.4 预览包与两份 SHA256SUMS 的精确关系

以下关系已对照 `release/Mica-0.8.2-preview-bundle.zip`、线上资产 digest 与 `release/` 文件核实（0.8.2 实测）：

1. **内层预览目录** `Mica-<v>-preview/`：放 **12 个载荷文件**，即第 5 节 15 项资产中除 `Mica-<v>-preview-bundle.zip`、`SHA256SUMS-preview.txt`、`Mica-<v>-SHA256SUMS.txt` 之外的其余 12 项（`Setup.exe`、`unpacked.zip`、正式 `APK`、源码 tar.gz、mihomo 源码 tar.gz 与 `.sha256`、四份许可/通知、`android-release-certificate.sha256`、`verification.json`）。注意：预览目录里放的是 `win-unpacked` 打好的 zip，不是散开的 `win-unpacked/` 目录。
2. **内层清单 `SHA256SUMS.txt`**：在预览目录内为其余 12 个文件生成，共 12 行，格式为 sha256sum 二进制标记格式 `<小写hex> *<纯文件名>`（不含目录前缀，顺序固定）。0.8.2 的 `SHA256SUMS.txt` 为 1,112 字节。
3. **`Mica-<v>-preview-bundle.zip`**：以 `Mica-<v>-preview/` 为压缩包内路径前缀打包上述 12 个文件 + `SHA256SUMS.txt`，共 **13 个 zip 条目**（例如 `Mica-0.8.2-preview/Mica-0.8.2-Windows-x64-Setup.exe`），0.8.2 大小约 355.5 MB。解压后用户在 `Mica-<v>-preview/` 内运行 `sha256sum -c SHA256SUMS.txt` 可一次校验全部 12 个文件。
4. **外层 `SHA256SUMS-preview.txt`**：就是内层 `SHA256SUMS.txt` 的逐字节副本（线上 0.8.2 资产 digest `sha256:be01b552…` 与 `release/Mica-0.8.2-preview/SHA256SUMS.txt` 完全相同），方便用户不解压 bundle 也能在线核对包内单个文件的 SHA-256。
5. **外层 `Mica-<v>-SHA256SUMS.txt`**（`release/Mica-<v>-SHA256SUMS.txt`，0.8.2 为 636 字节）：6 行主产物摘要，格式同样为 `<hex> *<路径>`：
   - `*Mica-<v>-SOURCE.tar.gz`
   - `*Mica-<v>-Windows-x64-unpacked.zip`
   - `*Mica-<v>-preview-bundle.zip`
   - `*Mica-<v>-preview/Mica-<v>-Android-arm64.apk`
   - `*Mica-<v>-preview/Mica-<v>-Windows-x64-Setup.exe`
   - `*Mica-<v>-preview/mihomo-v1.19.35-SOURCE.tar.gz`

   注意其中 APK、Setup、mihomo 源码三行沿用 `Mica-<v>-preview/` 前缀（对应 `release/` 下的相对位置）：哈希值与 Release 根目录的同名单独文件一致，但若用户把 6 个文件平铺下载到同一目录后直接 `sha256sum -c Mica-<v>-SHA256SUMS.txt`，这 3 行会提示找不到带前缀路径的文件，需手工对比哈希值或解包预览目录。**后续版本可考虑把外层清单统一改为纯文件名**，届时同步修改本节描述。

## 5. 正式版 15 项 Release 资产清单

以 `v0.8.2` 为例，公开 Release 必须恰好包含以下 **15 个**资产（无缺失、无 CI 残留 `.dev` 或旧命名多余文件）：

| # | 资产名（`<v>` 替换为 `X.Y.Z`） | 来源 / 说明 |
| --- | --- | --- |
| 1 | `Mica-<v>-Windows-x64-Setup.exe` | 本地 `npm run dist:win` 产出的未签名 NSIS 安装器 |
| 2 | `Mica-<v>-Windows-x64-unpacked.zip` | 本地 `win-unpacked` 目录打包的免安装版 |
| 3 | `Mica-<v>-Android-arm64.apk` | 本地 `android-release.ps1 -Build` 构建、持久证书签名的正式包（`versionCode` 对应） |
| 4 | `Mica-<v>-SOURCE.tar.gz` | 本仓库该 tag 精确源码归档（不含未提交改动） |
| 5 | `mihomo-v1.19.35-SOURCE.tar.gz` | `fetch-cores.cjs` 获取并校验的对应 mihomo 精确 commit 源码 |
| 6 | `mihomo-v1.19.35-SOURCE.tar.gz.sha256` | 上述 mihomo 源码归档 SHA-256 |
| 7 | `LICENSE-Mica.txt` | 项目 `LICENSE`（GPL-3.0-only）副本 |
| 8 | `LICENSE-mihomo.txt` | mihomo GPL-3.0 许可文本 |
| 9 | `NOTICE-mihomo.txt` | mihomo 版权/NOTICE 文本 |
| 10 | `THIRD_PARTY_NOTICES.md` | 第三方组件声明（含二维码生成 Nayuki 许可原文） |
| 11 | `android-release-certificate.sha256` | 公开签名证书指纹（`resources/android-release-certificate.sha256`，不是私钥） |
| 12 | `Mica-<v>-preview-bundle.zip` | 完整预览包（内含全部安装包、APK、校验和、许可、源码与 `verification.json`） |
| 13 | `SHA256SUMS-preview.txt` | 预览目录内 `SHA256SUMS.txt` 的逐字节副本（12 行 `*纯文件名`，便于在线核对包内文件；**不是** `release/` 根目录下的同名历史残留文件） |
| 14 | `Mica-<v>-SHA256SUMS.txt` | 6 行主要产物 SHA-256 摘要（`<hex> *<路径>` 格式，详见 4.4 节路径前缀说明） |
| 15 | `verification.json` | 机器可读验收报告（结构见第 7 节） |

0.8.2 关键文件实测参考（后续版本仅用于比对格式与量级，不要照抄哈希）：

- `Mica-0.8.2-Android-arm64.apk`：23,735,583 字节，SHA-256 `707520001648fda51a9b17bbfadcd13eb46b5e7b191283ab287f0dbce03b3990`；
- `Mica-0.8.2-Windows-x64-Setup.exe`：141,867,736 字节，SHA-256 `82274c99c67b1802e453f1bf03186e911f830aecb5097929405b461546ed1415`；
- `Mica-0.8.2-Windows-x64-unpacked.zip`：187,213,680 字节；`Mica-0.8.2-preview-bundle.zip`：355,539,425 字节。

## 6. 上传到 CI 草稿与公开顺序

0.8.1／0.8.2 采用的稳妥顺序（避免用户下载到未验收资产）：

1. **确认 CI 全绿、草稿存在**：拿到 tag 对应的 draft Release（记录 `releaseId`、tag `vX.Y.Z`、目标 commit）。
2. **清空 CI 草稿自带资产**：CI 草稿含 `.dev` APK 与 CI 命名文件，正式版不能混入。先删除草稿内全部旧资产，再上传本地 15 项（首次公开前 `verification.json` 中 `deviceChecks`/`installedUpgrade` 等可先写已完成的本机与真机结果）。
3. **上传前完成构建级与本地自动化验收**（正式公开前尽量完成大部分，减少公开后替换资产）：
   - 打包版 `win-unpacked/Mica.exe` 的 smoke / feature / privacy / media 全部通过，且输出 `version=X.Y.Z`；
   - Android 签名 APK 的 JVM 测试、真机 `.dev` 包的 `perfTest`（若涉及性能改动）/`shellTest`/`featureTest`/默认 smoke 通过；
   - Node `npm test`、对比度 `check:contrast`、法律 `check:legal` 通过。
4. **保持草稿状态下做覆盖安装验收**（草稿资产可以直接按 asset URL 下载，带 `Accept: application/octet-stream` 的 GitHub API 请求可下载私有/draft 资产）：
   - **双端必查：先看资料面板**。按[测试手册 §5.5](testing.md#55-冷启动资料验收)在隔离环境提前准备非空资料，记录三类数量和顺序。覆盖后先查收藏、访问记录和搜索记录，再浏览网页或执行其他测试。完全退出并重新启动复核。文件或标签数量正常不能证明界面已正确读入资料；出现误空、缺项或取消预览后资料变化，暂停公开。
   - **Windows 本机**：正常退出旧版 Mica → 备份或记录 `userData` 收藏数与 `session.json` 标签数 → 运行 `Mica-<v>-Windows-x64-Setup.exe /S`（退出码 0）→ 检查注册表 DisplayVersion 为 `X.Y.Z`、`Mica.exe` FileVersion 为 `X.Y.Z`、收藏与标签数保留 → 在已安装目录运行 `Mica.exe --smoke-test` 通过。
   - **Android 真机**：用 `adb devices -l` 确认专用验收设备，将 `<serial>` 换成对应序列号。记录覆盖前 `adb -s <serial> shell dumpsys package cn.czzu.mica` 的版本字段与标签数 → `adb -s <serial> install -r Mica-<v>-Android-arm64.apk`（必须 `Success`，签名冲突时停止，不卸载重试）→ 复查 `versionCode`/`versionName` 与标签、资料面板并留存脱敏截图。模拟器 `.dev` 同包覆盖不能替代正式签名包验收。
5. **填齐 `verification.json` 并更新受影响资产**：
   - 只要修改了 `verification.json`（例如补入覆盖安装与真机证据），它同时是 bundle 内 12 个载荷之一，因此必须按顺序重算整条链：更新预览目录内 `verification.json` → 重新生成目录内 `SHA256SUMS.txt`（12 行）→ 重新打 `preview-bundle.zip`（13 个条目）→ 把新的 `SHA256SUMS.txt` 复制为待上传的 `SHA256SUMS-preview.txt` → 重新生成 `release/Mica-<v>-SHA256SUMS.txt`（因为 bundle 哈希变了）。
   - 对**已上传**的 GitHub 资产，不能靠同名重复 upload 覆盖（会 422 `already_exists`）：先用 API 删除对应 asset id 的旧资产，再重新上传新文件。因此 `verification.json` 变更时受影响的 4 个上传资产是 **`Mica-<v>-preview-bundle.zip`、`verification.json`、`SHA256SUMS-preview.txt`、`Mica-<v>-SHA256SUMS.txt`**（`Setup.exe`、APK、`unpacked.zip`、源码与许可本身没变，不用重传，它们在 `SHA256SUMS.txt` 里的哈希也不变）。这 4 个要么一起换，要么都不换，换完必须跑第 6 节第 7 步的全量 digest 复核。
6. **公开为最新稳定版**：更新 Release `draft=false`、`prerelease=false`，核对 `name`（如 `Mica X.Y.Z`）、`tag_name`、发布说明正文（人工撰写发布说明覆盖 CI 默认英文草稿正文，说明未签名 SmartScreen 提示、校验方式与本次修复/优化）。保存后 GitHub 记录 `published_at`（UTC），`/releases/latest` 应立即指向该版本。
7. **公开后逐资产 digest 复核**：通过 GitHub API 读取 Release 资产列表，断言：
   - `draft == false` 且 `prerelease == false`；
   - 资产数 == 15，集合与第 5 节 15 个名字完全一致（`missing=[]`、`extra=[]`）；
   - 每个资产的 `digest` 字段（GitHub 返回形如 `sha256:<hex>`，统一转小写）等于本地上传源文件重新计算的 SHA-256。任何一项不一致都必须重传修正。

> 0.8.2 实操中，`verification.json` 真机/安装证据是在 `publishedAt`（`2026-12-26T05:45:18Z`）之后补齐并重传了 4 个受影响资产（bundle、`verification.json`、`SHA256SUMS-preview.txt`、`Mica-0.8.2-SHA256SUMS.txt`）再全量复核的。后续版本建议在**公开前**第 4 步就完成真机与本机覆盖安装并把证据写进 `verification.json`，可省去公开后替换资产的窗口期。

## 7. `verification.json` 结构（0.8.2 实例）

顶层字段：

```text
version                "0.8.2"
channel                "stable release"
sourceCommit           完整 40 位提交 SHA（如 c015d226…）
android                { package, version, versionCode, debuggable, certificateSha256, v2Verified,
                         v3Verified, channel: "release-signed", bytes, sha256, md5, file, abi,
                         deviceChecks }   // deviceChecks 写真实设备型号、覆盖来源版本与保留的标签/数据结论
windows                { portable: { file, bytes, sha256, md5 },
                         installer: { file, bytes, sha256, md5 },
                         authenticodeSigned: false, usage, packagedChecks, limits, installedUpgrade }
tests                  { nodePassed, contrastPairs, androidJUnit: { testDebugUnitTest, testReleaseUnitTest },
                         instrumentation }   // 写清 .dev 包仪器化跑过哪些分支与真机型号
performance            { note, before081/基线对象, after…对象 }   // 涉及性能批次时记录，字段名按当次批次命名（0.8.2 用 before082/after082）
github                 { mainPushed, tag, tagCreated, publicReleaseCreated, releaseUrl,
                         releaseId, publishedAt, actions }
```

要求：文件内不允许残留 `PENDING_*` 占位符再公开；所有 SHA-256/字节数必须与最终上传资产一致；`performance` 里区分「优化前基线」与「优化后多轮数组」，不要只填最好的一轮。

## 8. 发布后清理与真机恢复

- 对照测试前的包列表和设备号，只在确认由本轮新装且无原有资料时卸载对应的 `.dev` 或 `.dev.test`。不动正式包、已有测试包或其他设备。
- 下载目录可能混有用户备份。对照测试前后的文件清单和实际保存的文件名（包括系统追加的重名后缀），只清理本轮创建且核对过的具体文件。禁止按通配符删除。`PERF_CLEANUP_OK` 不代表目录中的文件都属于测试。
- 恢复本轮改过的字体、输入法、读屏、分屏及临时调试状态。用 `adb -s <serial> shell pm list packages --show-versioncode cn.czzu.mica` 和相应 `settings get` 在线读回，检查退出码。设备离线或命令失败时标为「待复核」，不要把空输出当作已卸载或已关闭。
- 只移除本轮创建的端口转发、关闭本轮启动的临时模拟器，不停止共享的 ADB 服务。
- 本机：确认 `git status -sb` 干净，`main` 与 `origin/main` 一致，`git tag -l vX.Y.Z` 与远端标签存在。

### 8.1 冷启动修复的隔离对照

已发布 `v0.8.2` 的冷启动误空回归由 `b908c69` 修复。用未经修改的旧版免安装程序和完整新版安装程序做对照，不要替换安装目录里的 `app.asar`。PowerShell 示例：

```powershell
$old = (Resolve-Path 'release/windows-UxUJ8y/win-unpacked/Mica.exe').Path # 换成已核验的 0.8.2 免安装版
$installed = Join-Path $env:LOCALAPPDATA 'Programs\Mica\Mica.exe'
node scripts/cold-start-verify.cjs "--seed-exe=$old" "--exe=$installed"
```

通过 Win32 文件框只导入一次[合成样本](../tests/fixtures/cold-start-library.json)。旧版冷启动原生资料为 2／3／1，三个面板全为 0；新版复用同一临时目录连续两次启动，面板、原生数据和退出后磁盘资料均应相符。若原生修订号不是 0，结果不能证明首次写入前的表现。完整步骤见[测试手册 §5.5](testing.md#55-冷启动资料验收)。

### 8.2 Windows 跨版安装

**两条路径，按待验安装器选择。** 在已获准丢弃的独立 Windows 虚拟机内，使用[离线验收包](windows-installer-audit.md)测试本地已有安装器，无须提交或联网。另一条路径是获准推送测试分支后手动运行 `Mica release`，选择分支而不是标签。GitHub 托管 Windows runner 重新构建候选，再下载旧版安装器；此结果只对应日志里的那一份候选摘要。CI 默认入口只接受托管运行器，保留日志 `release/windows-installer.log`。**不要在日用系统或日用虚拟机执行安装步骤。**

两条路径共用 `scripts/test-windows-installer.ps1`。验收 0.8.3 时按[固定 SHA-256](../tests/fixtures/windows-upgrade-baseline.json)核对 0.8.2 原包，首装到含空格的自定义目录，只写入一次样本，复现旧版误空。锁住旧 ASAR 后改选目标目录，预期返回 32，旧安装和三份资料摘要不变。解锁后不传 `/D`、不先卸载，必须由新版安装器找回原路径；检查注册表、主程序版本、运行文件、资料标记和首次启动前的三份资料。连续两次冷启动应输出 `MICA_INSTALLED_UPGRADE_COLD_OK rounds=2`，再检查同版占用、释放及修复重装，直到 `MICA_UPGRADE_OK`。详细判据见[离线手册](windows-installer-audit.md#在一次性虚拟机中直升)。

静默安装返回 `32` 时停止，解除占用后再试；卸载后重装和手动替换 ASAR 均不能记作直接覆盖通过。此前 ASAR 替换与进程启动的先后证据不充分，不能据此断定启动失败原因。不要清理日用配置目录解决锁冲突，也不要在日用机器伪造 CI 环境。

### 8.3 0.8.3 候选验收记录

2026-12-27，本地工作区 `0.8.3 / versionCode 15`，未提交、未打标签、未上传。下列摘要只对应**加入加密订阅前**的本地候选，不可用于后续同版本包或将来从标签重构建的产物。`v0.8.2` 标签与发布资产保持不变。

| 产物 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `Mica-0.8.3-Windows-x64-Setup.exe`（未签名） | 141,869,171 | `3b4e3d2957794d3d84538f90b1c923b729be8a7a3f11ee2d7a2eb6fdc8655eaa` |
| `Mica-0.8.3-Android-arm64.apk`（持久证书、v2/v3、非调试） | 23,736,903 | `b3d74dff12bcb50d9f1e0a8712401e40f0be3b2b5e427d6ac9ec8d56f69771d8` |

- **Windows**：旧版安装器目录被占用，首次升级返回 `32`。保留配置卸载后安装成功，注册表和文件版本为 0.8.3。安装版 `app.asar` 与免安装目录一致；共享 UI 与当前 `dist/` 一致。§8.1 旧版复现和新版两次冷启动通过。另以升级前资料副本只初始化一次，逐行、分页、顺序、访问次数、三项修订号及退出后磁盘内容均通过。日用配置恢复网页会自动写足迹，故不能替代隔离对照。原四个核心 JSON 与备份逐字节一致，不能据此证明网站登录和网络状态完整。**§8.2 真实跨版直升待 CI 执行。**
- **Android 包勘误**：首次签名包 `6fafad41…cbb95` 的原生版本正确，但携带旧前端，已被新验签流程拒绝。重新构建后 `assets/web/` 的四个文件均通过逐字节核对。不得分发旧候选。
- **Android 直接升级**：全新 API 36 模拟器先安装原正式包 0.8.2/14，经 DocumentsUI 导入样本，冷启动复现 0／0／0；用上表签名包 `adb install -r` 直接升级至 0.8.3/15，首次安装时间不变。两轮 `LaunchState: COLD` 均读到 2／3／1，另一次后台 `am kill` 后也通过，非低内存回收。
- **实体平板**：首次由 0.8.2 升至首份 0.8.3。重新同步前另存普通备份并与原备份核对，随后同版本 `install -r` 到上表签名包。设备 APK 摘要一致，25 个标签保留，连续两轮冷启动的收藏、足迹和搜索记录均与备份一致。平板只有足迹非空，非空三类的直接跨版证据来自独立模拟器。普通备份不包含密码与整个标签会话。

### 8.4 加密订阅候选（同版本，独立构建）

2026-12-27，目录 `release/windows-UOgOXJ/`。版本仍为 `0.8.3 / 15`，须按摘要辨别，不以文件名区分。没有替换日用安装版或旧候选，没有推送、打标签或发布。

| 产物 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `Mica-0.8.3-Windows-x64-Setup.exe`（NSIS，未签名） | 142,971,431 | `d6b3df41c14d7c1bf86ec8b4cdacc0adf0baba8fff67f9bc7f8e7eba59716dfa` |
| `Mica-0.8.3-Android-arm64.apk`（持久证书、v2/v3、非调试） | 25,044,889 | `bbe6582d960746ce55e3deb1a6d6beaf66c126c3db059c9b137d00a746bf3a8e` |
| `Mica-0.8.3-dev-Android-arm64.apk`（仅隔离测试） | 32,547,045 | `6788fbb2db9c8ca595b9027cb7b0538bab2e12c52b4fc556c3593ec3870cc014` |

- Windows：`win-unpacked/Mica.exe` 经原生文件框导入与两次冷启动验证。用原 0.8.2 导入旧资料复现误空后，复用同一临时目录，新版两轮读回 2／3／1、修订号均为 0。安装器跨版覆盖仍须按 §8.2 在托管环境执行。
- Android：全新 API 36 模拟器先安装与原发布摘要一致的 0.8.2/14，经 DocumentsUI 导入六条样本，重启复现三个面板 0／0／0。用上表新签名包 `adb install -r` 直接升级，首次安装时间不变。两轮 `LaunchState: COLD` 分别为 PID 6256、6738，`android-panel-check.cjs` 逐项核对均读回 2／3／1，章节锚点、记录顺序和访问次数一致。仅使用合成样本，未替换平板的日用正式包。
- 订阅：打包 Windows 隔离表单实测 AES；平板 `.dev` 离线实测 Base64、AES、AGE、口令拒绝与导入清理。Windows 源码和 Android `.dev` 的在线验收在最后一次 HTTP 响应处理改动前完成，另见[测试入口](testing.md#23-私有在线代理验收--live-proxy-test)，不是日用安装版的联网结果。
- 双端均导入 20 个 VLESS 节点，完成连接中切换和主动断开。Android 首轮前两个节点网页通过、下载未通过，第三个节点网页与下载出口一致；后续一次运行停在启动检查。新包已对完整 200 响应去重并验证分段回退，不把该改动视为既有节点失败的已证实原因。服务端意外断连另测。

### 8.5 密码本与网页工具候选

2026-12-28，本地 `0.8.3 / 15`，目录 `release/windows-T05sX3/`。Windows 新增网页源码和开发者模式快捷入口；Android 沿用已通过密码本升级验收的 `windows-NpsnQX` 签名包，打包后重新比对四项前端资源、订阅解码器和证书。两个文件均已复核摘要。构建时未替换日用安装版，后续 Windows 同版覆盖见 §8.8。未提交、打标签或发布。

| 产物 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `Mica-0.8.3-Windows-x64-Setup.exe`（NSIS，未签名） | 142,976,884 | `66acaec70b8a53dd9c13b66437d538a41b401eb68d84749b55dbeff9fe36d9f4` |
| `Mica-0.8.3-Android-arm64.apk`（持久证书、v2/v3、非调试） | 25,049,093 | `8aca586302c2abc24da84647af45460066061993af5e0cebb6bb1e89f90e09d4` |

- **Windows**：核对 `win-unpacked` 的 ASAR 内桌面入口、菜单、源码窗口、共享表单脚本和前端资源与工作区一致。旧版 0.8.2 通过系统文件框导入六条合成资料，重启复现误空。新版复用同一临时配置，PID 14604、17640 连续两轮显示 2／3／1，修订号保持 0／0／0，退出后磁盘记录未变。不是 §8.2 安装器直接覆盖。
- **网页工具**：源码目录与打包版 `--feature-test` 都输出 `MICA_PAGE_TOOLS_OK` 和 `MICA_FEATURES_OK`。另在打包版用 Electron 输入事件触发右键、`Ctrl+U` 和 `F12`，自动选择原生菜单项或答复确认框，验证实际源码和网页开发者工具窗口。打包版 `--privacy-test` 通过。没有对日用浏览器或个人网页开启调试。
- **Android 签名包**：API 36 隔离模拟器在原 0.8.2/14 上用 DocumentsUI 导入样本，重启三个面板显示 0。`adb install -r` 直接升级，首次安装时间不变，设备 `base.apk` 与上表逐字节摘要一致。两轮 `LaunchState: COLD`（PID 4155、4383）均读回 2／3／1，顺序、锚点和访问次数一致。第二轮首次获取界面树不完整，在同一 PID 重新获取后完成核验。测试模拟器已移除。
- **密码本**：Windows 打包版和源码版覆盖取消、双账号、同账号更新、主动填入、跨站拒绝与零提交。Android 密码本交互使用独立 `.dev` 包、模拟器和离线表单，不等于签名 APK 的实体设备触控验收。详见[测试手册 §2.1.2](testing.md#212-浏览器密码本提示)。
- **代理与检查**：Windows 打包版通过[本地内核退出和恢复测试](testing.md#24-windows-本地代理内核退出与恢复)，仅测本地进程故障，不代表远端节点断连。Node 316/316、对比度 23/23、版本与许可检查通过。

### 8.6 安装器内容与离线包核验

2026-12-28，沿用 §8.5 的原始候选，未改程序或重打安装器。旧版 SHA-256 为 `82274c99c67b1802e453f1bf03186e911f830aecb5097929405b461546ed1415`。本轮**没有执行两份安装器**，§8.2 原地升级仍未通过验收。

| 项目 | 实测结果 | 不能据此推断 |
| --- | --- | --- |
| 安装器内部程序 | 从两个 NSIS 包提取 `app-64.7z`。旧版 88 个、新版 89 个文件的路径和 SHA-256 与各自 `win-unpacked` 完全相符。 | 注册表迁移、旧卸载器运行或原路径替换成功。 |
| 同一临时资料目录 | 旧版经 Win32 文件框导入一次，重启面板均为 0。新进程 34832、28936 均显示 2／3／1，检查前后三项修订号均为 0，退出后记录一致。 | 日用配置中的网站登录、扩展或会话全部保留。 |
| NSIS 文件占用预检 | 在独立测试程序编译实际 `micaCheckFiles` 函数。缺目录、缺文件通过；七个文件各自被禁止共享删除时均返回 32，释放后均返回 0。允许共享删除的读句柄未拦截。 | 真实安装器已走完升级路径，或已定位上一次返回 32 的具体占用程序。 |
| 离线包 | `-VerifyOnly` 确认两份安装器、89 项清单和测试输入。宿主机拒绝进入安装分支。ZIP 内 197 个文件逐一与源目录比对一致。Node 319/319、版本和许可检查通过。 | 已执行虚拟机直升。 |

内部验收 ZIP：`release/Mica-0.8.2-to-0.8.3-Windows-audit-66acaec70b8a.zip`，306,750,038 字节，SHA-256 `1c21ddd3ef41dce295e5519b2e31f1bc5abe8c3e0a302f6a380717dc5d75e460`。**仅供内部测试，不属于公开发布的 15 项资产。** 重新压缩后须重新记录 ZIP 摘要。复测及制包命令见[测试手册 §2.2.1](testing.md#221-windows-安装器分层核验)。

### 8.7 实体平板密码提示验收

2026-12-28，联想 TB371FC，Android 14，340 dpi。使用独立的 `0.8.3-dev / 15` 调试包和测试包，SHA-256 前缀分别为 `805c6d858fc8`、`2f0cb8201cf2`。调试包的四项 Web 资源、共享表单脚本及两个 arm64 原生库与 §8.5 的签名包逐项相同。**本次没有将该签名包覆盖到日用平板。**

| 全屏尺寸 | 微信输入法，外接键盘 | 系统 LatinIME，停靠键盘 | 焦点框与提示条／键盘的最小间距 |
| --- | --- | --- | --- |
| 横屏 2944×1840 | `credentialTouch` 通过 | `credentialIme` 通过，键盘高 810 或 904 px | 73／285 px |
| 竖屏 1840×2944 | `credentialTouch` 通过 | `credentialIme` 通过，键盘高 678 或 772 px | 73／1,521 px |

- 四轮均用 Android 触摸事件和 WebView 合成按键。注册读取后取消不写入，确认保存后同账号更新保留原 ID，回访点击前密码为空，主动填入后未提交，跨来源表单拒绝填入。间距分别取每个方向四处测量的最小值，不要求出现在同一次点按。微信输入法在外接键盘横屏下报告可见但仅占 1 px，未算作完整软键盘。未验证真实键帽输入和长期手感。操作见[测试手册 §4.3](testing.md#43-密码提示与软键盘)。
- 同机独立复跑 `credentialCheck`、`subscriptionCheck` 和 `privacyTest` 通过。合成 Base64、AES、AGE 只核对导入、筛选、错误口令拒绝与清理，未访问私有订阅或节点。无痕组内共享、换组隔离、过滤和临时放行通过。
- `summaryOnly` 复核收藏、足迹、搜索词、密码记录均为 0，剩 1 个起始标签。卸载本次新装的 `.dev`、`.dev.test`，保留原有正式包和 `cn.czzu.mica.test`。日用 APK 摘要仍为 §8.3 的 `b3d74dff12bc…`，首次安装与最后更新时间未变。微信输入法、实体键盘时不显示软键盘、横屏锁定及桌面前台均已恢复。设备仍无可用 TTS 服务。

### 8.8 Windows 0.8.3 同版覆盖

2026-12-28，旧安装与 §8.3 的早期构建一致，没有订阅解码器。正常退出并完整备份本机配置后，用 §8.5 的安装器（SHA-256 前缀 `66acaec70b8a`）执行 `/S /currentuser`，未先卸载，未指定 `/D`。退出码为 0，注册路径不变，注册表与主程序版本均为 0.8.3。安装目录中 89 个程序文件的 SHA-256 均与 `win-unpacked` 一致，含 `resources/mihomo/subscription.exe`。启动前逐文件核对日用资料，文件数和摘要均与备份一致。

直接运行安装目录的 `Mica.exe`，仅使用临时配置和合成样本。按[订阅地址离线对照](testing.md#231-windows-订阅地址离线对照)复现旧包报错，新安装版用 AES 和自动识别分别导入 3 个节点，缺少或错误口令均未写入。密码本提示通过；首次写入前连续两次冷启动均读回 2 条收藏、3 条足迹、1 条搜索记录，三项修订号均为 0。未访问私人订阅。**同版覆盖不替代 §8.2 的 0.8.2 到 0.8.3 跨版直升验收。**

### 8.9 Windows WebRTC 直连保护

2026-12-28，Windows 0.8.3 同版覆盖，旧包为 §8.8 的安装结果。新包 `release/windows-vMU2T1/Mica-0.8.3-Windows-x64-Setup.exe`（未签名，142,977,440 字节），SHA-256 `1b80b44e24015857206e33192906706f55df352bb260f82fd111d965953c37e6`。两份构建清单、安装器和包内前端资源、桌面入口及网络策略已核对。程序正常退出后全量备份，用 `/S /currentuser` 原路径安装，返回 0。注册路径及版本不变，89 个程序文件与 `win-unpacked` 一致，首次启动前逐文件核对日用资料与备份一致。

- **网页实测**：按[测试手册 §2.5](testing.md#25-windows-webrtc-与-udp)用本机回环地址分别测普通、无痕两组，每组包括主文档和子框架。旧包每组在 1.6 秒内收到 12 个 STUN／TURN UDP 包、观察到 2 个 UDP 候选；新包免安装版和安装版各组均完成 ICE 收集，直连候选、UDP 候选和收包数都为 0。「连接与订阅」在 1230×820 和 632×560 窗口均显示保护状态。
- **连接边界**：WebTransport 直连对照每组收到 5 个包，切换后原端口另有 1 个迟到包；固定代理下新请求被拒绝，新端口收包为 0。另用实际本地内核和合成节点验证连接、内核退出、重连切换、主动断开后两个分区的策略与路由。内核退出仍恢复系统网络，不是全局断网保护。未访问私人订阅或验证远端出口。
- **回归与交付**：安装版在临时配置中用 AES 和自动识别各导入 3 个合成节点；首次写入前连续两次冷启动均读回 2／3／1，修订号为 0／0／0。Node 321 项、对比度 23 项、版本和许可检查通过。未改 Android 安装版、未公开发布。§8.6 的离线 ZIP 对应旧候选 `66acaec70b8a`，不能用于本包的跨版验收。须用本节安装器按[测试手册 §2.2.1](testing.md#221-windows-安装器分层核验)重新制包，在独立系统验证 §8.2。

### 8.10 Windows 代理断线保护、DNS 防泄漏与匿名性自检

2026-12-28，Windows 0.8.3 本地安装器 `release/windows-bnwaBk/Mica-0.8.3-Windows-x64-Setup.exe`（未签名，142,982,976 字节），SHA-256 `7c1e12457aaec40a86dc712f3b0ba18aff2afd7576978a936a000ffb516d24d5`。已核对两份构建清单、安装器大小和摘要、89 个运行文件清单及 ASAR 中的桌面入口、桥、网络策略、共享配置与前端资源。日用程序正常退出后已完成私有备份及当前用户同版本覆盖（NSIS 返回 0）。首次启动前复核 89 个安装文件与解包目录一致、2,487 个资料文件与备份逐一同哈希。以下验证使用隔离配置，覆盖后已在安装版复跑断线恢复、WebRTC、订阅与冷启动检查。

- **断线与恢复**：按[测试手册 §2.4](testing.md#24-windows-本地代理内核退出与恢复)，使用真实本机内核、合成节点和内存网页。普通/无痕回环 HTTP 请求在连接、内核退出、重连切换三个阶段分别收到 2／0／2 次。确认拒绝直连订阅、拦截期间拒绝更新和下载。带代理退出再次启动仍拦截；取消恢复直连不解锁，确认才解锁。此行为取代 §8.9 的默认自动直连。
- **自检与 DNS**：在 1230×930 和 632×560 窗口核对面板。两分区路由、控制器选择、保护标记、加密 DNS 配置、WebRTC、QUIC 状态与预期一致。实际生成的内核配置只含 HTTPS DNS、无明文后备；加密解析失败、异常路由、下载队列暂停另用本地测试验证。自检不对外发探测，不证明公网出口、远端 DNS 或服务端断连恢复，未访问私人订阅。
- **回归**：普通和无痕主页面及子框架均完成 ICE 收集，回环 UDP 包与直连候选均为 0。WebTransport 直连两组各 5 包、切换后原端口各有 1 个迟到包，代理模式新端口 0 包。AES 和自动识别分别导入 3 个合成节点，错误或缺少口令不写入。连续两次冷启动均在首次写入前核对 2 条收藏、3 条足迹、1 条搜索，修订号均为 0。未发布，未部署 Android；不替代 §8.2 跨版验收。

### 8.11 Android 网络保护与签名包

2026-12-29，`release/Mica-0.8.3-Android-arm64.apk`，25,071,185 字节，SHA-256 `b3ea40d36d1a6418b89ec6f8937d62d48aa736addda589d04461b1b39aff11bf`。包名 `cn.czzu.mica`，版本 `0.8.3 / 15`，非调试，v2/v3 与既有正式证书指纹校验通过。本段为首次隔离验收记录，当时未部署到日用设备；后续覆盖安装、最新构建及资料复核见 §8.12。未公开发布。此前的直接升级证据对应较早构建。

- **签名包**：在空白 API 36 只读模拟器安装、冷启动并点按「连接与订阅 → 开始检查」。未连接时两个保护开关默认开启，八项结果完整；系统 WebView 的 WebRTC、QUIC 均未声称已限制。与隔离调试包逐项比对四项 Web 资源、两个原生库及 OkHttp 域名后缀数据均相同。
- **模拟器 `.dev`**：按[测试手册 §4](testing.md#4-android-真机仪器化测试)执行 `networkStage failure`（1200×800 dp）和 `verify`（360×800 dp）。两个内置 DoH 的 POST 均由离线拦截器模拟超时；无痕页已打开时触发无效地址拒绝。拦截时拒绝更改保护与 DNS、删除当前订阅、下载、更新和地址导入。另启进程后即使测试订阅缺失仍拦截，取消恢复不解除，确认后恢复系统路径并删除标记。自检与状态栏未横向溢出。另一次 `connect` 在 x86_64 模拟器转译 ARM64 `libmihomo.so` 时子进程收到 SIGSEGV；后续 `verify` 通过，但这不算连接后退出测试。
- **ARM64 平板 `.dev`**：2026-12-29，TB371FC，Android 14，横屏 2944×1840，调试包与测试包 SHA-256 前缀分别为 `8c27f983ac4f`、`eb7ac6713b7b`。`networkStage connect` 以合成节点启动真实内核，核对本地控制器已选中该节点、三条代理路径、加密 DNS 配置和保护标记。无痕页打开时仅结束测试内核，得到 `NETWORK_GUARD private=true coreExit=true`。另测 `failure`，在内核启动前拒绝无效地址。两次均收到 `NETWORK_DOH_TIMEOUT_OK endpoints=2 network=none`，均无明文 DNS 回退。
- **进程重启与恢复**：`connect → verify` 和 `failure → verify` 四次独立运行均输出相应的 `MICA_ANDROID_NETWORK_OK`。前序进程退出后核对 36 字节保护标记；两次重启后 WebView、应用内请求和下载仍为拦截状态，修改保护或 DNS、下载、地址导入与检查更新均被拒绝。八项自检无横向溢出。取消恢复仍拦截，确认后才恢复系统路径，复核标记消失、测试订阅目录为空。离线 `privacyTest` 另通过无痕组内共享、关闭后隔离与过滤检查（`MICA_DEVICE_PRIVACY_OK`）。
- **验收边界**：卸载本轮新增的 `.dev.test` 和 `.dev` 后，日用 APK 路径、SHA-256 与更新时间均未变。真机验证的是独立调试包的本地路由和拦截逻辑，不是正式签名包覆盖验收。未使用私人订阅，未测远端节点中断、公网出口或实际 DNS 流量；系统 WebView 的 WebRTC 和 QUIC 仍不可核验。
- **回归**：Debug、Release JVM 各 153 项，Node 327 项、对比度 23 项以及许可和版本检查通过。截图见本地报告 `artifacts/Mica-0.7.2-review.html` 的「Android 网络保护」小节。

### 8.12 默认浏览器与本机覆盖安装

2026-12-29，经用户授权补齐双端 HTTP/HTTPS 外部链接入口并设置系统默认浏览器，版本保持 `0.8.3 / 15`，未提交、推送、打 tag 或发布。只声明网页协议，不接管本地 HTML 文件。

- **Windows 构建及安装**：`release/windows-eNMWgI/Mica-0.8.3-Windows-x64-Setup.exe`，142,984,134 字节，SHA-256 `acd27d88f147b43b7f46e88c00add61b4155609e82cfe318866995bf4c66e4a3`。先正常退出日用程序，完整备份 2642 个配置文件至用户私有的 `%LOCALAPPDATA%\Mica-Backups\Windows-default-browser-20261229-*\profile` 并逐文件核对哈希。通过 `/S /currentuser` 覆盖 HKCU 安装，89 个运行时文件与新包一致，首次启动前配置文件数量和哈希全部不变。未运行一次性安装器审计。
- **Windows 入口及默认值**：解包版和安装版均通过 `scripts/external-links-check.cjs` 的隔离冷启动、第二进程热启动、标签保留及非法协议拒绝。通过系统「将 Mica 设置为默认浏览器 → 设置默认值」确认，系统有效关联查询结果 HTTP/HTTPS 均为 `Mica.Url`；没有直接改写受保护关联。
- **Android 正式包覆盖**：`release/android-default-browser-20261229/Mica-0.8.3-Android-arm64.apk`，25,071,857 字节，SHA-256 `07bb9cbcbe0696093760c249736b089edfcb64f197d9d667fb6d107dc3b78d6c`。正式证书 v2/v3、版本及四项 Web 资源校验通过，实体 TB371FC 经 `adb install -r` 成功覆盖。设备 APK 摘要一致，`appId=10309` 和首次安装时间 `2026-12-24 14:29:54` 不变，没有卸载或清除资料。
- **平板资料与系统选择**：安装前后分别导出 1884 字节加密完整备份，传回本机后验证可解密并在内存对比七类资料。条数保持 `0/5/0/0/0/13/1`，仅冷启动恢复当前页使一条足迹的时间与访问次数增加一次，其余值不变；26 个标签仍保留。导出不含全部标签、Cookie 或订阅，不能冒称完整私有目录备份。原输入法与旋转值 `0/1` 已恢复。经系统「默认应用 → 浏览器应用」选择 Mica，角色持有者及 HTTP/HTTPS 解析结果均为 `cn.czzu.mica/.MainActivity`。
- **回归**：Node 333/333、Debug 与 Release JVM 各 155/155（24 类）及版本检查通过。既有 `.test` 包未改动。此次未使用私人订阅或检测公网匿名性，不扩大 §8.11 的网络验收结论。

### 8.13 内置翻译候选

2026-12-29，双端由翻译站点跳转改为应用内翻译。版本保持 `0.8.3 / 15`，不安装扩展，不下载执行远程脚本；未提交、推送、打 tag 或发布。设计和隐私边界见[内置翻译](translation.md)。

- **功能**：整页双语、仅译文、选区面板、11 种目标语言、进度、停止和恢复原文。每次同意后只发送文本；不传网页 URL、Cookie、表单或密码值。导航、切标签、取消及路由变化后中止，恢复等待期间的取消也阻止新任务启动。
- **Windows 包与覆盖**：`release/windows-NMP7zI/Mica-0.8.3-Windows-x64-Setup.exe`，142,990,359 字节，SHA-256 `6f85b0b0021bbe6ed951460f08adc65bf6604ecb279c89dcf2cc0e67e0ca711b`。正常退出日用程序后完整复制 2856 个资料文件，用户私有备份为 `%LOCALAPPDATA%\Mica-Backups\Windows-translation-20261229-81a13aef85594e5ca7a3242f9d3f7c0f\profile`，逐文件哈希校验。使用核验后的 NSIS `/S /currentuser`，退出码 0，89 个运行时文件与解包目录一致，首次启动前个人资料哈希和文件数量全部不变，HTTP/HTTPS 能力注册保留。没有强杀、手改安装 ASAR 或清理用户资料。
- **Windows 验收**：源码、最终解包版及已安装版均通过 `scripts/translation-ui-check.cjs`；确认前零请求、固定 POST 只含文本、不携带 Cookie/Referer、原标签数量及 URL 不变、双语／仅译文／恢复／选区、去重、两路并发、停止、异常以及 30000 节点遍历上限通过。390/632 px 布局和原生页面非空像素检查通过；合成截图保存在 `.workbuddy/translation-check-installed/`。打包版 `--privacy-test` 完整通过；已安装版密码本回归 `MICA_WINDOWS_CREDENTIAL_UI_OK` 通过。
- **Android 产物**：`release/android-translation-20261229/Mica-0.8.3-Android-arm64.apk`，25,091,389 字节，SHA-256 `24c94ae7e06194f6fe6c388315a86d87b88707dcd804ea9da63ed07bc42d3b89`。正式证书保持不变，v2/v3、非调试标记、四项 Web 资源和内置翻译脚本逐字节校验通过。本次只构建未部署，不声称平板已经获得翻译功能或完成真机翻译验收。
- **真实服务**：独立 PowerShell 请求曾超时，随后使用已安装版、全新临时资料和浏览器普通分区的 `session.fetch`，以与内置翻译相同的固定 HTTPS POST、禁用凭据／缓存／重定向参数发送合成文本 `Hello world.`，1702 ms 返回非空且不同于原文的目标中文结果。通过标记 `MICA_TRANSLATION_PROVIDER_CHECK`，不读取日用配置、个人网页、订阅或服务响应到日志。仅证明本机该时点、该网络路由和该合成文本成功，不保证所有节点／地区／时间可用。
- **回归与边界**：Node 343/343；Android Debug 与 Release JVM 各 158/158（24 类），失败／错误／跳过均为 0；版本校验通过。完整 UI 验收使用本机合成页面与服务响应，另有上述单次真实服务探测，没有使用私人订阅。未扩大此前网络匿名性、Android 真实设备及升级验收结论。

### 8.14 原生菜单、AI 翻译与提交后密码提示

2026-12-29，版本仍为 `0.8.3 / 15`。沿用本机覆盖安装授权，不提交、推送、打 tag 或公开发布，不改动 `v0.8.2` 和既有 Release。

| 产物 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `release/windows-oGJfZ9/Mica-0.8.3-Windows-x64-Setup.exe`（NSIS，未签名） | 142,996,711 | `a436d86b63c8e8c6bc4903c6f953577eb386abd90d33770fb0b5a530c0ea5fb4` |
| `release/android-ai-translation-final-20261229/Mica-0.8.3-Android-arm64.apk`（正式证书，v2/v3，非调试） | 25,114,647 | `cecf87a6df44a17f75ae7023b6e5f3db8be834aa8d4b0d51132fa656b471cad4` |

- **菜单与翻译**：真实网页改用原生三点弹出菜单，菜单打开时原生网页视图保持附着，不再触发遮挡层隐藏网页。支持 Google 或公开 HTTPS Chat Completions AI 地址、模型及可选密钥；系统加密独立保存，不回传密钥、不导出到资料备份。自动翻译默认关闭，另行确认授权，关闭／更换配置会取消任务，恢复原文不会循环自动重译。说明见[内置翻译](translation.md)。
- **密码**：仅可信用户提交读取对应表单，输入时不读取、不弹保存。表单消失且未见错误后，只向浏览器界面提供候选元数据；确认后才加密保存／更新。候选在原生内存最多保留 90 秒，安卓用单调时钟，切标签、退后台或过期即清除。失败登录和相同已存密码不弹保存；快捷填入只在完全匹配 HTTPS 来源的已存账号存在且登录表单聚焦时出现，不自动提交。仅为页面变化启发式，不保证识别每个网站的服务端登录结果。
- **Windows 安装**：两份构建清单、安装器大小与哈希，以及 ASAR 中 54 个桌面／共享／前端文件均核对一致。正常退出后，完整备份 2963 个资料文件至 `%LOCALAPPDATA%\Mica-Backups\Windows-translation-20261229-d3530f93b7254d7bb94c0e55f1797396\profile` 并逐项验证哈希；NSIS `/S /currentuser` 返回 0。89 个安装文件与 `win-unpacked` 一致，首次启动前个人资料数量和哈希全部不变，浏览器能力注册保留。未强杀、卸载、手改已安装 ASAR、清理资料或运行一次性安装器审计。
- **隔离界面验收**：源码、解包版、已安装版均通过翻译和密码交互脚本。覆盖原生菜单保留网页、确认前零翻译请求、指定 AI 接口与加密密钥、自动翻译授权／关闭、恢复不重复、390/632 px 布局及网页非空像素检查。密码验收覆盖提交后保存、取消、双账号、更新、失败登录排除、未保存来源安静、同来源导航后确认及填入零提交。已安装版另通过真实本机内核退出／重启保护和两次首次写入前冷启动（2 收藏／3 足迹／1 搜索，修订号均为 0）。未使用私人订阅或真实网页正文。
- **真实 AI 接口**：隔离源码程序以用户提供的 Chat Completions 服务和 `glm-5.3-flash` 模型执行一次原生测试连接，只发送合成短句 `Hello world.`，5350 ms 返回成功。临时加密配置随隔离资料目录清理，密钥不写入仓库、日志或日用配置。仅证明该时点、该模型和该合成请求成功，不保证后续额度、路由或可用性。
- **Android 与回归**：最终签名包的版本、证书、v2/v3、非调试标记、四项 Web 资源以及翻译／表单／提交监控脚本均逐字节校验。Debug、Release JVM 各 161/161（25 类），失败／错误／跳过均为 0，调试仪器化脚本编译通过。Node 350/350、Go 订阅测试、对比度 23/23、版本及许可校验通过。本次没有部署安卓、没有运行修改后的真机密码／翻译测试，不把编译和 JVM 测试当作设备验收，也不扩大此前匿名性或跨版升级结论。

### 8.15 AI 翻译签名包平板覆盖与验收

2026-12-29，经用户授权，将 §8.14 的最终签名 APK 覆盖到 TB371FC（Android 14、ARM64）。设备安装包 SHA-256 为 `cecf87a6df44a17f75ae7023b6e5f3db8be834aa8d4b0d51132fa656b471cad4`，与候选一致；版本仍为 `0.8.3 / 15`，应用 UID 10309、首次安装时间 `2026-12-24 14:29:54` 和 26 个标签保留。没有卸载正式包或清除日用资料。

- **备份与资料**：覆盖前后分别导出加密备份，保存在用户私有的 `%LOCALAPPDATA%\Mica-Backups\Android-ai-translation-20261229-3e4a3cb3682d42a7b2bc6b26fbbf4e88`，最终验收后另保留 1884 字节加密导出。内存解密对比七类资料，条数保持 `0/5/0/0/0/13/1`；仅当前页面足迹的时间和访问次数变化，其余值保留。导出不含完整标签会话、Cookie、私人订阅或 AI 密钥，不能当作完整私有目录备份。
- **正式包**：原生三点菜单打开时网页保持附着且非空；AI 配置加密保存；提交后取消、确认保存、同账号更新、回访主动填入及失败登录排除通过。测试使用自有合成标签，完成后删除夹具并复核原有资料和标签数。没有向正式精简包注入调试 OkHttp 客户端，也不以此宣称正式包真实提供方网络链路已验证。
- **隔离调试包**：横竖屏分别通过 Google／AI 原页双语、恢复、自动翻译原生授权取消及允许。7 次合成服务请求、3 个正文文本节点，未访问外部提供方。竖屏 1840×2944 时软键盘高 772 px，提示条／输入框与键盘间距为 73／1665 px；横屏 2944×1840 时高 904 px，间距为 73／429 px。详见[测试手册 §4.4](testing.md#44-授权覆盖与离线翻译)。
- **清理**：已恢复原有 `cn.czzu.mica.test` 的 APK 并核对摘要；仅卸载本轮拥有且摘要匹配的 `.dev` 与 `.dev.test`。原输入法、外接键盘软键盘偏好、旋转与保持唤醒值均已恢复，正式 APK 摘要未变，清理回执为完成。本段补齐 §8.14 当时尚未执行的设备交付，不扩大公网匿名性、真实 AI 服务可用性或跨版升级结论。

### 8.16 收藏栏与后台桌面调试

2026-12-29，版本保持 `0.8.3 / 15`。地址栏下新增使用现有收藏资料的快捷栏，支持文件夹、长名称省略、溢出菜单、当前页／新标签打开及管理入口。`Ctrl+Shift+B` 或外观设置可切换显示，偏好以布尔值持久化并支持备份迁移。菜单使用既有原生接口，携带收藏修订号，收藏改变后旧菜单选择失效，不为显示菜单隐藏网页。没有修改首页快捷网站或自动发起站点图标网络请求。

- **后台调试**：新增 `scripts/run-isolated-desktop.ps1`，仅允许显式加入后台验收的脚本，在不切换输入桌面的独立 Win32 桌面运行。测试使用临时资料及自有进程 Job，不发送全局键鼠、不移动或关闭用户的其他应用。它不是安全沙箱；系统按键、真实文件对话框、显示设置等仍需另行授权或使用独立登录／虚拟机。命令和边界见[测试手册 §2.1.5](testing.md#215-收藏栏与后台桌面)。
- **安装器**：`release/windows-SiYHTd/Mica-0.8.3-Windows-x64-Setup.exe`（NSIS，未签名），142,999,931 字节，SHA-256 `c3a341fe38bc598ecaed695a6d42e7014b64b161ad2f1845c6c25f8b8ae12882`。两份构建清单、安装器大小和摘要核对一致；解包版与安装版 ASAR 的 SHA-256 均为 `db99cab105067986be8b50ffdc9e88506925d703df5c66c8f8f03ab8dc6d3f46`。
- **覆盖与资料**：日用程序已关闭，完整复制并逐文件验证 2969 个资料文件，私有备份为 `%LOCALAPPDATA%\Mica-Backups\Windows-bookmark-bar-20261229-905d3d83111c4c51a79244f66305c82f\profile`。核验后的完整安装器以 `/S /currentuser` 覆盖现有 HKCU 安装，返回 0；89 个程序文件与解包目录一致，首次启动前个人资料的数量和哈希全部未变。未强杀、清理资料、手改已安装 ASAR 或运行一次性安装器审计；日用窗口保持关闭，没有自动重开。
- **界面验收**：源码、解包版和已安装版均通过 `MICA_BOOKMARK_BAR_UI_OK`。每轮使用 77 条合成收藏，覆盖文件夹分页、溢出、长名称、右键新标签、旧菜单失效、管理及显示开关；Windows 两种宽度和 Android 三种尺寸共 5 种布局均无横向溢出或控件重叠。菜单选择由夹具模拟，原生网页附着与非空像素实际核验。独立桌面验收前后输入桌面均为 `Default`，没有访问外网。Android 此次只完成共享界面适配和布局检查，未制作或覆盖新的收藏栏 APK，不把桌面夹具当作真机验收。
- **回归与范围**：Node 358/358；Android Debug、Release JVM 各 162/162（25 类），失败、错误及跳过均为 0；对比度 23/23、版本检查和构建通过。保留既有 `v0.8.2` 标签与 Release，不提交、推送、打 tag 或公开发布。

### 8.17 独立密码 CSV 导入与覆盖验收

2026-12-29，版本仍为 `0.8.3 / 15`，新增「密码本 → 导入 CSV」。支持 Chrome 的 `name,url,username,password,note` 表头（备注可选）、UTF-8/BOM、双引号转义、字段内逗号及多行备注；用户名与密码保留首尾空格。原生预检后只显示数量，经确认一次加密保存。同来源与用户名的重复或冲突保留本机／文件内首条，取消、过期、标签或密码修订号变化不写入；不自动扫描 Chrome 密码库，也不删除来源明文。边界与命令见[测试手册 §2.1.6](testing.md#216-独立密码-csv-导入)。

- **Windows 安装器**：`release/windows-I96URl/Mica-0.8.3-Windows-x64-Setup.exe`（NSIS，未签名），143,030,977 字节，SHA-256 `0239f30fda62facb79966a2bd8a3f6c4fea6ba9f5beede43c43ad47992621bdc`。两份构建清单及安装器核对一致；解包版与安装版 ASAR SHA-256 均为 `eecfb609de7b829c935f1de95fec3d7532f93eb49d7307fc18e7cbe4b281170e`。
- **覆盖与资料**：用户确认正常退出后，完整复制并逐文件核验 3503 个个人资料文件，私有备份为 `%LOCALAPPDATA%\Mica-Backups\Windows-credential-csv-20261229-a4e302dec7644aea8b1df4bc14063957\profile`。核验后的完整 NSIS 安装器以 `/S /currentuser` 覆盖现有 HKCU 安装并返回 0；96 个程序文件与解包目录逐一一致，首次启动前个人资料的数量和哈希全部未变。未强杀、卸载、清理资料、手改已安装 ASAR 或运行一次性安装器审计；日用程序保持关闭，没有自动重开。
- **隔离验收**：源码、解包版和已安装版均输出 `MICA_CREDENTIAL_CSV_UI_OK`。临时密码库原有 1 条，CSV 合成 5 条；确认后新增 2、重复 1、冲突 1、无效 1，取消和重导未改密码库，原密码未被覆盖。实际使用系统加密解封后只返回精确密码相等的布尔值，不输出记录。连续两次冷启动恢复 3 条且未锁定。Windows 两种宽度、Android 三种尺寸共 5 档截图及按钮边界通过，Android 按钮至少 48 dp；文件框和确认选择由夹具代答，不冒称人工点按系统对话框。安装版验收前后输入桌面均为 `Default`，只在独立后台桌面观察到测试窗口。
- **Android**：已实现原生文件选择、后台解析、只显示数量的确认、Keystore 保存及退后台取消。Debug、Release JVM 各 170/170（26 类），失败／错误／跳过均为 0；共享前端与原始依赖许可已同步，`assembleDebug` 通过。本轮未生成正式签名候选、未覆盖平板、未运行设备 CSV 文件选择器验收；现有正式 APK 不变。
- **回归与范围**：Node 368/368、对比度 23/23、版本、许可与 Windows 构建通过。测试均使用合成资料，不读真实密码 CSV、日用密码库内容或私人订阅，界面验收在独立后台桌面运行，输入桌面保持 `Default`。未提交、推送、打 tag 或发布，既有 `v0.8.2` 与 Release 不变。

### 8.18 密码本容量扩展与补齐验收

2026-12-29，版本保持 `0.8.3 / 15`。针对旧版导入「新增 500、无效 1、超出容量 53」的情况，将 Windows、Android 密码本上限统一提高为 10000 条，加密文件读写上限统一为 8 MiB；备份规范化与合并复用同一条数上限。CSV 仍限 2 MiB／10000 行，完整备份仍独立受 6 MiB 内容与 8 MiB 容器限制。旧密码库无需迁移或清空，重导原 CSV 只补齐未存记录，不覆盖重复或冲突。无效记录仍按原有规则拒绝，不推测或改写账号密码。列表每批显示 60 条，搜索覆盖全部记录。

- **Windows 安装器**：`release/windows-8vo2fB/Mica-0.8.3-Windows-x64-Setup.exe`（NSIS，未签名），143,030,443 字节，SHA-256 `f649a6dade4d97645d5c94f32ee981a79b1fa0ac6f71e53433cd7fdc838ba81a`。两份构建清单、大小及摘要一致；解包版与安装版 ASAR SHA-256 均为 `8079e9b73faddedd73848dfab084f7ada892903c6822b61c729c5f9eb0fe550e`。
- **覆盖与资料**：检测到日用程序正常退出后，完整复制并逐文件核验 3503 个个人资料文件，私有备份为 `%LOCALAPPDATA%\Mica-Backups\Windows-credential-capacity-20261229-bbdaae6e1e1c46bfbc3f88f24c0f0c75\profile`。完整安装器以 `/S /currentuser` 覆盖现有 HKCU 安装并返回 0；96 个程序文件与解包目录逐一一致，首次启动前个人资料的数量与哈希全部未变。未强杀、卸载、清理资料、手改已安装 ASAR 或运行一次性安装器审计；日用程序保持关闭。
- **补齐与冷启动**：源码、解包版、已安装版均通过独立后台桌面验收。合成 CSV 包含 553 条有效记录与 1 条无效记录，先保存其中 500 条再重导，结果为新增 53、重复 500、冲突 0、无效 1、超容量 0；原 500 条元数据及密码不变，重导后密文文件不变。连同原有 3 条其他用例，共 556 条记录连续两次冷启动完整恢复且未锁定。系统解密只返回精确匹配的布尔值，不将密码或 CSV 内容写入回执。
- **界面与边界**：首批渲染 60 条，继续显示后 120 条；搜索能找到尚未渲染的末条。Windows 两种宽度与 Android 三种尺寸共 5 档截图及控件边界通过。验收前后输入桌面均为 `Default`，没有切换桌面、发送全局键鼠或访问外网。文件框与确认选择由夹具代答，不冒称人工操作或 Android 真机 CSV 验收。
- **回归与范围**：Node 372/372；Android Debug、Release JVM 各 174/174（26 类），失败、错误及跳过均为 0；`assembleDebug`、Windows 构建、版本、许可及对比度 23/23 通过。补充 10000 条保存与恢复、满额编辑、超过旧文件大小的读取、超限拒绝以及 553 条加密备份往返回归。本轮未生成正式签名 APK、未覆盖平板，未解析用户真实 CSV 或解密日用密码库；未提交、推送、打 tag 或发布，既有 `v0.8.2` 与 Release 不变。

### 8.19 Windows 网页视频全屏修复与覆盖验收

2026-12-30，版本保持 `0.8.3 / 15`。针对 B 站视频无法全屏的报告，修复 Windows 网页全屏权限被统一拒绝，以及 HTML 全屏仍沿用浏览器栏下方视口的两处问题。普通与无痕页均可由当前可见网页的真实框架请求；Chromium 继续要求手势和 iframe 授权。不持久化全屏权限，不扩大摄像头、麦克风、屏幕采集或自动全屏权限。命令与范围见[测试手册 §2.1.7](testing.md#217-windows-网页视频全屏)。

- **修复前对照**：覆盖前的旧安装版通过独立临时资料加载本地静音播放器，点击后 HTML 和原生窗口均未进入全屏，网页仍为 `(244,90,836,730)`，复现未完成全屏的问题。没有访问日用标签、B 站登录或真实视频。
- **Windows 安装器**：`release/windows-pv1Uel/Mica-0.8.3-Windows-x64-Setup.exe`（NSIS，未签名），143,031,724 字节，SHA-256 `c770a15bb8845334fe11e8cca42414f3464ae4a4294037169e13972750991aee`。两份构建清单、大小和摘要一致；解包版与安装版 ASAR SHA-256 均为 `538845e75a939287483c4c067f6fcc19b819ec4fe1a2b3eb14bbc10482ecf250`。
- **源码、解包与安装版验收**：均输出 `MICA_FULLSCREEN_UI_OK`，普通页、授权 iframe、无痕页实际进入原生及 HTML 全屏，网页铺满客户区且截图非空。Esc、播放器退出、导航、新建／切换／关闭标签后恢复；原有最大化和窗口全屏模式保留。无手势及未授权 iframe 的请求被拒绝。独立桌面回执前后输入桌面均为 `Default`，没有全局键鼠或外网访问。回执分别为 `.workbuddy/fullscreen-source/acceptance.json`、`.workbuddy/fullscreen-unpacked/acceptance.json` 和 `.workbuddy/fullscreen-installed/acceptance.json`；已核对安装版路径、版本与实际 ASAR 摘要。
- **覆盖与资料**：用户确认正常退出后，完整复制并逐文件核验 4349 个个人资料文件，私有备份为 `%LOCALAPPDATA%\Mica-Backups\Windows-fullscreen-20261230-abff4debfe23432b81493ce28a2f7031\profile`。本机 `icacls` 未能运行，旧版 PowerShell 权限模块也不可用；辅助脚本改用 PowerShell 7 的结构化权限接口，核对备份目录仅当前用户拥有可继承的完全控制权限后才复制资料。经核验的完整安装器以 `/S /currentuser` 覆盖现有 HKCU 安装，返回 0；96 个程序文件与解包目录逐一一致，首次启动前及隔离复测后个人资料的数量与全部哈希均未变。两次失败尝试仅创建了空目录，已核对路径和空态后删除；未运行安装器或复制资料。没有强杀、卸载、清理个人资料、手改已安装 ASAR 或运行一次性安装器审计；日用程序保持关闭，未自动重开。
- **回归与范围**：Node 379/379、版本检查、许可、对比度 23/23 与 Windows 构建通过。本轮没有 Android 代码或 APK 部署，也未验证 B 站实际网络、登录、特定视频或 DRM；未提交、推送、打 tag 或发布，既有 `v0.8.2` 标签与 Release 不变。

### 8.20 HTTP 本机登录密码提示修复

2026-12-30，版本保持 `0.8.3 / 15`。针对 `http://localhost:3007/login` 已有密码记录却不显示快捷提示的问题，统一主界面挂载、密码本来源判断、Windows 原生校验与隔离预加载、共享表单和提交监控，以及 Android 原生路径。HTTPS 行为不变；HTTP 仅允许精确主机 `localhost`、`127.0.0.1`、`[::1]`，普通 HTTP、局域网及伪装子域仍拒绝。协议、主机、端口必须完全匹配，不跨本机服务复用密码。新增密码草稿和提交保存保留 HTTP 协议与端口，不自动改为 HTTPS，填入后不提交页面。复测命令见[测试手册 §2.1.2](testing.md#212-浏览器密码本提示)。

- **Windows 安装器**：`release/windows-uPT3bn/Mica-0.8.3-Windows-x64-Setup.exe`（NSIS，未签名），143,031,989 字节，SHA-256 `63825c22ee25faef524a2b503e2652e343d34308d8657b0c0d5a5d10ee2e3dfc`。两份构建清单、版本、大小和摘要一致；解包版 ASAR SHA-256 为 `43162bf92efcc0ff1436835cf8502b7f58704013d915171c1ca28eb3a32f02db`。
- **源码与解包版**：均输出 `MICA_WINDOWS_CREDENTIAL_UI_OK`，回执为 `.workbuddy/credential-loopback-source/acceptance.json` 和 `.workbuddy/credential-loopback-unpacked/acceptance.json`。内存协议响应模拟 `http://localhost:3007/login`，预存合成密码后聚焦表单出现提示，确认填入且提交计数为 0；三个回环主机各用独立记录验证。不同端口、HTTP／HTTPS、主机别名及伪装子域均不提示且原生拒绝填入；HTTP 提交保存、手动新增草稿和原有 HTTPS 保存／取消／更新／失败排除流程通过。632 px 提示条布局、网页视图附着与截屏非空通过，快照与加密文件无测试密码明文。没有访问真实本机服务、个人密码库或外网；前后输入桌面均为 `Default`，没有发送全局键鼠。
- **回归与 Android**：Node 385/385；Debug、Release JVM 各 177/177（27 类），失败、错误及跳过均为 0。版本、许可、对比度 23/23、前端构建与 Android 共享资源同步通过；未生成或部署新的正式 APK，不把 JVM 测试当作设备验收。
- **覆盖与资料**：用户确认正常退出后，重新核验新包与解包回执，创建仅当前用户可访问的完整备份 `%LOCALAPPDATA%\Mica-Backups\Windows-credential-loopback-20261230-5838657aeb874407ba3c1d352835c05d\profile`，4394 个资料文件逐一核对一致。经核验的完整 NSIS 安装器以 `/S /currentuser` 覆盖既有 HKCU 安装，返回 0；96 个程序文件与解包目录一致，安装版 ASAR 摘要与上述解包版相同。首次启动前及隔离验收后，个人资料的数量与全部哈希均未变。没有强杀、卸载、清理个人资料、手改已安装 ASAR 或运行一次性安装器审计；日用程序保持关闭，没有自动重开。本机辅助命令为 `node .workbuddy/install-fullscreen.cjs --task=credential-loopback`，拒绝任何运行中的 Mica，不关闭日用窗口。
- **安装版复测**：使用全新临时资料及合成页面，通过 `MICA_WINDOWS_CREDENTIAL_UI_OK`；回执为 `.workbuddy/credential-loopback-installed/acceptance.json`，已核对安装路径、版本和实际 ASAR 摘要。覆盖上述本机提示、确认填入且零自动提交、三种回环主机、来源隔离、HTTP 保存与新增草稿，以及 HTTPS 原有保存／取消／更新／失败排除流程。首轮合成页面未收到测试点击，表单提交数与提交监控报告均为 0，未完成保存流程；未修改程序或测试代码的整轮重跑通过，不将首轮计为成功。两轮均在独立后台桌面运行，前后输入桌面保持 `Default`，未操作日用标签、读取个人密码或连接真实本机服务。未提交、推送、打 tag 或发布，既有 `v0.8.2` 标签和 Release 保持原样。

### 8.21 Windows 保留代理退出后的自动重连

2026-12-30，版本保持 `0.8.3 / 15`。针对保留代理退出后重新打开只显示保护拦截的问题，Windows 在连接并确认路由成功后保存精确订阅与节点，下次启动先隔离网络、恢复最后成功目标，成功后才恢复标签和外部链接。每次启动仅尝试一次，默认保护下失败继续拦截；主动断开或确认恢复直连会持久化取消下次自动连接。兼容旧版仅有保护标记且仍有有效所选节点的状态，不默认改连其他节点，不自动继续暂停的下载。本轮不修改 Android 原生代理流程，不部署 APK。

- **安装器**：`release/windows-srkify/Mica-0.8.3-Windows-x64-Setup.exe`（NSIS，未签名），143,033,368 字节，SHA-256 `039b436c59ded46c1de8d2f7359aac84d19bb3ead7ba1a20de1980bda95b36d8`。两份构建清单、版本、大小和摘要核对一致；解包版 ASAR SHA-256 为 `ab59e2d90c74217def889654dfbfb5a96ce051b6231f0c340e603b82e5a22519`。另逐字节核对主进程、恢复模块及三项前端产物与当前源码构建一致。
- **源码及解包版**：均通过 `MICA_PROXY_CORE_RECOVERY_OK` 和 `MICA_PROXY_RECONNECT_OK coldStarts=2`，回执为 `.workbuddy/proxy-reconnect-source/acceptance.json` 和 `.workbuddy/proxy-reconnect-unpacked/acceptance.json`。真实本机内核退出后普通／无痕均拦截，回环请求计数为 `2/0/2`；恢复并切换到第二节点后，连续两次冷启动无需点击连接即可恢复精确目标，两会话四种协议路由和控制器选择一致。另用非法私网合成目的地验证自动重连失败保留拦截，取消解锁不改意图、确认解锁后再次启动不连接；仅保留旧保护标记时自动迁移有效选择。两种窗口宽度的恢复面板／失败提示无横向溢出、截图非空。命令见[测试手册 §2.4](testing.md#24-windows-本地代理内核退出与恢复)。
- **隔离与边界**：全程使用临时资料、内存 HTTPS 页面与回环 HTTP 接收端，不使用私人订阅、不连接合成远端节点。GUI 在独立后台 Win32 桌面运行，前后输入桌面均为 `Default`，没有全局键鼠；只结束测试拥有的内核，不操作日用窗口。此验收不证明实际节点可用、出口 IP、远端断线或 DNS 抓包结果。
- **回归**：Node 394/394、版本、许可、前端构建、对比度 23/23 与 Windows 打包通过。新增生命周期测试覆盖恢复就绪前无网页视图且请求被拒绝、恢复与网络设置互斥、失败不循环重试、明确断开优先、失败切换保留最后成功节点，以及恢复中退出停止自有内核而保留意图；恢复记录测试覆盖精确目标、旧标记、损坏／超限／非普通文件和不支持的版本。
- **覆盖与资料**：用户确认正常退出后，执行本机辅助命令 `node .workbuddy/install-fullscreen.cjs --task=proxy-reconnect`，重新核验构建清单、安装器摘要及解包回执，并确认不存在运行中的 Mica。完整复制并逐文件核验 5047 个资料文件，私有备份为 `%LOCALAPPDATA%\Mica-Backups\Windows-proxy-reconnect-20261230-459840cfb3504e2ebe56b12bcee1aadb\profile`。核验后的完整 NSIS 安装器以 `/S /currentuser` 覆盖既有 HKCU 安装并返回 0；注册版本为 `0.8.3`，96 个程序文件与解包目录一致，已安装 ASAR 摘要与上述解包版相同。首次启动前及隔离复测后，个人资料的数量与全部哈希均未变。没有强杀、卸载、清理资料、手改已安装 ASAR 或运行一次性安装器审计；日用程序保持关闭，没有自动重开。
- **安装版复测**：以已安装的 `%LOCALAPPDATA%\Programs\Mica\Mica.exe` 和全新临时资料通过 `MICA_PROXY_CORE_RECOVERY_OK` 与 `MICA_PROXY_RECONNECT_OK coldStarts=2`，回执为 `.workbuddy/proxy-reconnect-installed/acceptance.json`，已核对可执行路径、版本及实际 ASAR 摘要。普通／无痕四种协议路由、内核退出拦截、连续两次冷启动恢复原节点、失败保持拦截、明确断开后不再自动连接及旧标记迁移均通过；宽窄面板截图非空。全程独立后台桌面，前后输入桌面均为 `Default`，没有全局键鼠、真实节点连接或日用资料访问。复测后再次逐文件核验 96 个程序文件与 5047 个个人资料文件，确认没有残留 Mica 进程。未提交、推送、打 tag 或发布，既有 `v0.8.2` 标签和 Release 保持原样。

### 8.22 0.8.4 可靠性第一子批次

2026-12-30，已切 `0.8.4 / versionCode 16`，未提交、推送、打标签或发布。完成范围为 UX-01 软件构建身份、UX-02 共享错误归一的第一阶段、UX-04 下载筛选/分批、UX-07 语言/显示偏好子项；安卓上传、启动重连等剩余项目不提前放行。详细台账及未完成项见[升级方案 §6](ux-upgrade-plan.md#6-执行台账)，复现方法见[测试手册 §2.1.8](testing.md#218-可靠性基础子批次)。

- 最终构建 ID `20261230T112408Z-7eec73769222-1a6e9c8ec48c`，渠道 `local`。安装器 `release/windows-E2w1CM/Mica-0.8.4-Windows-x64-Setup.exe`，143037867 B，SHA-256 `8e0ca38a8a872179e7c5f5908eb7b37ef64faca32295828a0cb28c6a6332204e`；ASAR SHA-256 `bb95ae0dc1e56c9fcaebe4493c08b7b9fa74d5e98659ad9a4c4819df2ef15b00`。两份清单、安装器大小/哈希、ASAR 内身份和关于页一致。
- 源码/解包/安装版均以私有后台桌面及临时资料通过 `MICA_UX_FOUNDATION_OK`：200 条合成下载分两批、失败停止与显式重试、不删完成文件、无关成功不清错误、偏好保存不发送正文或丢服务草稿、两次冷启动保持资料与偏好，宽窄截图非空且无横向溢出。输入桌面始终 `Default → Default`；诊断复制截留在测试进程，不触碰用户剪贴板。
- 正常关闭后完整备份 5047 个资料文件，最终备份为 `%LOCALAPPDATA%\Mica-Backups\Windows-ux-foundation-20261230-c5af60df35424ca58b0727c20f0c316f\profile`。核验后的 NSIS `/S /currentuser` 返回 0，96 个程序文件与解包目录一致，首次启动前资料哈希不变；隔离验收后以 `.workbuddy/verify-ux-delivery.cjs` 再核，回执为 `.workbuddy/ux-foundation-delivery.json`。程序不自动重开，不强杀、不卸载、不清资料，不运行日用机一次性安装器审计。
- 原第一候选 `windows-s5wifL` 已完成同样覆盖和隔离测试；随后发现 Android 资产核验漏列同步器已有的六份许可证，修复校验器并重新生成身份，最终以 `windows-E2w1CM` 覆盖。旧候选、备份和证据保留，不将旧 ID 当作最终交付。
- Node 最终串行 409/409；Debug/Release JVM 各 179/179；Go、版本、许可、23 组对比度通过；安装版视频全屏回归通过。一次并行打包期间原有 120 ms 下载流测试失败，未放宽断言，完整串行复跑通过。Android `0.8.4-dev / 16` 已构建并核对身份、签名及资源，未部署；正式签名包与真机覆盖仍待执行。既有 `v0.8.2` 等标签和 Release 不动。

### 8.23 Android 0.8.4 可靠性与隔离覆盖

2026-12-31（UTC+8），`cn.czzu.mica`，`0.8.4 / 16`。本地候选使用正式持久签名，未发布。与 §8.22 的 Windows 交付分开记录；本隔离阶段未重装 Windows，未覆盖日用平板。

- **身份**：`release/android-ux-20261231/build-info.json`，ID `20261230T164257Z-48f8c8d2de40-a24e1f2d4803`，源码输入 SHA-256 `48f8c8d2de403101522aecc1c220a87ac4ad090b16628d7ba355656b5ac937c1`。开发包显示「开发」，签名包显示「本地构建」，均不称稳定发布。
- **正式签名候选**：`release/android-ux-20261231/Mica-0.8.4-Android-arm64.apk`，25300194 B，SHA-256 `d961659376fa345c062cfb30b8587b73a8e4d24cec6402ab24b7fcdd4c1d161a`。`node scripts/verify-android.cjs release/android-ux-20261231/Mica-0.8.4-Android-arm64.apk` 通过：非调试包、v2/v3 同一签名，证书 SHA-256 `eef8a7ea6e4d7f3077bf54afc5bc56072598fee340121ba0f4609107405182ff`；11 份 Web 资源、3 份内置脚本和 arm64 订阅解码器逐字节一致。
- **隔离真机**：`0.8.4-dev / 16` 的 APK SHA-256 `ba18366a8d4d626e59a3a88b859b5f56789e0f3ce72045f5cf135db1e57ac323`；仪器化 APK SHA-256 `b8bda41a0005c1a39ecaacf652875756239b30076271ead77c71095e5d1c4560`。全新安装后输出 `MICA_ANDROID_UX_ACCEPTANCE_OK stages=19 dailyPackage=unchanged`，回执 `.workbuddy/android-ux-final-19/acceptance.json`。代理恢复与取消、101/200 下载清理、系统文档选择及回调归属的实际验证范围见[升级台账](ux-upgrade-plan.md#62-android-可靠性子批次)。仅移除本轮自建的 `.dev` 和 `.dev.test`，保留日用包与既有 `.test`。
- **跨版覆盖**：新建无窗口 API 36 模拟器 `MicaUX084_20261231`（x86_64，支持 arm64-v8a），切换飞行模式。安装 `release/android-ai-translation-final-20261229/Mica-0.8.3-Android-arm64.apk`，SHA-256 `cecf87a6df44a17f75ae7023b6e5f3db8be834aa8d4b0d51132fa656b471cad4`，与日用平板 APK 相同。通过「数据与迁移」和系统选择器导入 `tests/fixtures/cold-start-library.json`，新增 6、跳过 0。仅在该模拟器上停止应用并 `install -r` 新签名包，UID `10217`、首次安装时间 `2026-12-31 12:23:04` 不变，版本码 `15 → 16`，已安装 APK 摘要匹配。
- **首次资料写入前**：三次 `LaunchState: COLD`，PID 依次为 `5532`、`5850`、`6103`。首次控件树不完整，在同一 PID 重新读取。三轮 `node scripts/android-panel-check.cjs emulator-5586 all tests/fixtures/cold-start-library.json` 均返回 `MICA_ANDROID_PANEL_OK`，核对 2 收藏、3 足迹、1 搜索的标题与顺序、章节锚点、访问次数。随后核对关于页的应用标识、渠道、版本、构建 ID 与完整摘要；回执 `.workbuddy/android-ux-cover-084/acceptance.json`、`about.json`，已关闭模拟器。
- **边界**：模拟器仅覆盖上述合成资料，不代表日用账号、密码、订阅、Cookie 或所有标签迁移。隔离阶段结束时实体平板为 `0.8.3 / 15`，后续授权覆盖见 §8.24。未进行真实出口、Wi-Fi 切换、系统直接回收或读屏听音；不更改历史标签或 Release。

### 8.24 Android 0.8.4 日用平板覆盖

2026-12-31（UTC+8），经用户确认，在 TB371FC（Android 14）原地覆盖 `cn.czzu.mica`。**安装成功，冷启动访问次数检查未通过**。本次未重装 Windows、变更标签或发布 Release。

- **升级前**：原 `0.8.3 / 15` 与 §8.23 所列旧 APK 的 SHA-256 相同，新旧包的签名证书相同。在应用「数据与迁移」选择加密完整备份的全部七类，通过系统保存框导出。复制至电脑后，先核对两端摘要并在内存验证可解密，再执行覆盖。备份不含完整标签会话、Cookie、私人订阅或 AI 密钥，不等于应用私有目录副本。
- **安装**：返回系统主页保存会话，使用 `adb -s HA1XXATJ install -r release/android-ux-20261231/Mica-0.8.4-Android-arm64.apk`，未卸载或清数据。`13:22:56` 更新至 `0.8.4 / 16`，UID `10309`、首次安装时间 `2026-12-24 14:29:54` 不变。设备 APK 摘要与 §8.23 候选一致。关于页核对应用标识、本地构建、ID `20261230T164257Z-48f8c8d2de40-a24e1f2d4803` 和完整源码摘要，WebView `145.0.7632.120`。
- **两轮冷启动**：均为 `LaunchState: COLD`，PID `26151`、`29244`，中间回到系统主页后仅对后台 Mica 执行 `am kill`，不等同于系统内存回收。首次手动修改资料前，两轮均显示 26 个标签、0 收藏、5 足迹、0 搜索。首轮最近一条足迹增加 2 次，超出预期上限 1；在同一 PID 复核后记录实际值，第二轮再增加 2 次。保留失败记录，不将两次启动记作零写入，未手动修正日用记录。
- **前后对比**：以相同方式导出升级后备份。收藏/足迹/搜索/密码/脚本/设置/首页从 `0/5/0/0/0/13/1` 变为 `0/5/0/0/0/14/1`。原设置逐项保留，只新增默认 `bookmarkBar: true`。5 条足迹网址、标题、顺序不变，最近一条仅时间更新且访问次数累计 `+4`，其余资料逐项一致。未在日用包重复隔离包的网页上传和代理矩阵。
- **本机留存**：`%LOCALAPPDATA%\Mica-Backups\Android-ux084-20261231-1ff3fa513c3e4162b9857c1f92712caa` 内留存 `Mica-ux084-before-1ff3fa51-encrypted.json`（1884 B）、`Mica-ux084-after-1ff3fa51-encrypted.json`（1908 B）、当前 Windows 账户 DPAPI 保护的 `backup-passphrase.dpapi.clixml` 和 `acceptance.json` 等回执。两份加密文件分别复核摘要后，仅移除平板下载目录中本次创建的对应副本。HTTP/HTTPS 默认处理程序仍为 Mica；输入法、旋转、常亮、外接键盘软键盘偏好及休眠时间与操作前一致。

### 8.25 Android 0.8.4 启动单次加载候选

2026-12-31（UTC+8），修复 §8.24 暴露的恢复活动网页重复加载。仍为未发布的 `0.8.4 / 16`，仅 Android 原生、测试与文档改变；不重装 Windows，不再次覆盖日用平板，不变更既有标签和 Release。本节不撤销前节失败记录。

- **身份与签名**：构建 ID `20261231T093646Z-75eade2d5fff-598601843201`，源码输入 SHA-256 `75eade2d5fff11d4a45e04434f99f5b911aed8d3458ca46278ae15370a05510d`，渠道 `local`。签名 APK `release/android-startup-20261231/Mica-0.8.4-Android-arm64.apk`，25300470 B，SHA-256 `c77c235b32ee75592221eef5f8d3373e221ab34b2d04205dab6932e3082b1467`；证书仍为 `eef8a7ea6e4d7f3077bf54afc5bc56072598fee340121ba0f4609107405182ff`。正式验证器检查 v2/v3、非调试、版本、构建身份，以及 11 份 Web 资源、3 份脚本和原生解码器。
- **复现与修复**：旧开发包在启动路由就绪前加载，随后路由回执再刷新，一轮 2 个主文档请求、访问次数增加 2。新包等待路由后才启动活动页，后台标签保持惰性，停止/回首页不会被迟到回执重新加载；启动路由失败保留拦截。历史记账算法、已有足迹和后续显式刷新不改。
- **六项启动**：项目专用无窗口只读模拟器 `emulator-5590` / `MicaUX084_20261231`，API 36。`startup-open/restore/refresh/cancel/switch/home` 均通过；前三轮 PID `3528/3699/3835`，各为 `early=0, requests=1, added=1`，显式刷新另增一次。当前开发 APK SHA-256 `f6ed57daa36987eb2c5c4b2784c76326b94bc1d75d092f21e5d5fd5f316aa9ca`，六项回执使用的测试 APK 为 `af04ef48bc25dd7717f179cd38d6ed122bc67f09a4cbb2003caf03f2b072d319`；每份日志核对同一运行时构建 ID。
- **配套四项**：`resume-missing`、`download-batches`、`upload-ownership`、`upload` 分别通过。最终上传使用测试 APK `de0a3ab4291f1913723a80207eacf177a2a83cee63cced81f6dd446315b3e2a7`，新增兼容 Google 系统选择器包名/资源 ID、确认按钮及退出搜索后取消，未改变正式 APK。五张应用窗口截图非空并逐一核对摘要；最终上传回执 `.workbuddy/android-ux-startup-upload-cancel/receipt-upload.json`。不抓取系统选择器、其他应用或日用资料。
- **未通过与边界**：全量 25 阶段停在 `resume-seed`，该 x86_64 模拟器转译 ARM64 本机内核发生段错误；先前失败留下的拦截状态曾使下载分项正确拒绝，明确断开后再跑通过。保留四次上传选择器测试兼容失败，随后完整上传通过；不把旧构建真机 19/19 或本轮十个分项合称当前全量通过。当前 ARM64 代理成功/重建/切换/中止完整矩阵和新候选日用覆盖仍待执行。
- **签名包补测失败留存**：另在同一个只读模拟器保留合成资料核对签名包。最初因飞行模式下没有路由、Wi-Fi 已启用但未连接而两次未收到本地页请求；连接模拟器自带 `AndroidWifi` 后，本地页请求门槛通过，但辅助脚本重复点击已打开的足迹面板将其关闭。三次失败分别留存 `.workbuddy/android-signed-startup{,-wifi,-connected}/failure.json`，不计为冷启动通过。初次 UI 树未就绪也不计为成功，后续只在原进程有界等待完整控件，不放宽行核对。
- **签名包连续两次冷启动通过**：修正辅助脚本后，回执 `.workbuddy/android-signed-startup-final/acceptance.json`，标记 `MICA_SIGNED_STARTUP_OK coldStarts=2 dailyTablet=unchanged`。正式包 PID `9056 → 9298 → 9505`，一次导航后加连续两次 `LaunchState: COLD`，本机合成页主文档请求总数及足迹次数均为 `1 → 2 → 3`，每轮等待后无迟到重复加载；原三条足迹标题、顺序及访问次数不变。每轮仍使用 SHA-256 为 `c77c235b32ee75592221eef5f8d3373e221ab34b2d04205dab6932e3082b1467` 的非调试签名包，无开发包拦截器。该回执的 `installedInThisRun: false` 表示沿用本模拟器首次补测时已经覆盖的同一候选，不将最终重跑冒称又一次跨版安装；UID、首次安装时间与签名包摘要再次核对。
- **签名包补测隔离**：测试 HTTP 仅访问电脑 `127.0.0.1` 服务经模拟器宿主别名提供的合成页，未访问私人站点或订阅；这不是代理出口/真实 DNS 测试。临时将模拟器显示调至 `2560×2200`，保证四条合成足迹完整可核对，不改电脑显示设置。冷启动使用仅针对该一次性模拟器的 `force-stop`，不冒称系统直接回收。只读副本结束即丢弃，日用平板未操作。
- **自动化与交付**：Node 409/409，Debug/Release JVM 各 192/192（30 类），发布输入、许可、对比度检查通过。候选归档同目录保留 `build-info.json` 与 `apk-verification.json`；聚合回执为 `.workbuddy/android-startup-acceptance.json`，明确 `full25Passed: false`、未操作日用平板。本轮不使用私人订阅、不探测远端出口，不证明真实系统回收、Wi-Fi 切换、读屏或 Windows 全局缩放。

### 8.26 Android ARM64 启动修复完整回归

2026-12-31（UTC+8），TB371FC / Android 14 / `arm64-v8a`，设备 `HA1XXATJ`。补齐 §8.25 因 x86_64 转译内核失败而缺失的完整真机矩阵；本轮仅运行隔离测试、保存证据与更新文档，未覆盖日用正式包、改生产代码/版本、重新安装 Windows 或操作标签/Release。

- **构建绑定**：ID `20261231T093646Z-75eade2d5fff-598601843201`，源码 SHA-256 `75eade2d5fff11d4a45e04434f99f5b911aed8d3458ca46278ae15370a05510d`。开发 APK `f6ed57daa36987eb2c5c4b2784c76326b94bc1d75d092f21e5d5fd5f316aa9ca`，仪器化 APK `de0a3ab4291f1913723a80207eacf177a2a83cee63cced81f6dd446315b3e2a7`，与 §8.25 当前候选源码一致。正式候选仍为该节列出的 `c77c235b32ee75592221eef5f8d3373e221ab34b2d04205dab6932e3082b1467`，本轮不把开发包测试冒称正式包安装。
- **执行**：先确认 `.dev` 及 `.dev.test` 均不存在，记录两个保留包身份和系统偏好，再运行 `node scripts/android-ux-check.cjs --serial=HA1XXATJ --install-debug --out=.workbuddy/android-ux-startup-arm64-20261231`。完整输出 `MICA_ANDROID_UX_ACCEPTANCE_OK stages=25 dailyPackage=unchanged`，本轮无失败重跑。包含六个启动阶段、十六个代理阶段、下载分批、上传回调归属及 DocumentsUI 完整选择流程。
- **计数与保护**：前三轮 PID `8804 → 9110 → 9387`，均 `early=0, requests=1, added=1`；显式刷新另加一次。ARM64 实际内核的精确节点恢复、Activity 重建、失败切换、连接中退出、内核退出、缺失节点/损坏记录及排队/连接中取消全部通过。只检查本机内核控制器及网页/管理/下载三条路由，不连接合成远端、不测私人订阅或出口。
- **证据**：上述目录的 `acceptance.json` 含 25 阶段、构建和 APK 摘要；`evidence-audit.json` 重新核对每份日志及 5 张截图摘要，并记录前三轮计数。应用窗口截图均为 `2944×1840`，抽样不同颜色数为 `181/195/185/188/1646`，非空；复核旋转后的实际文件上传结果。只截自建测试包窗口，不保存系统文件选择器、通知或其他应用画面。
- **日用保留与清理**：日用 APK 仍为 §8.24 的 `d961659376fa345c062cfb30b8587b73a8e4d24cec6402ab24b7fcdd4c1d161a`；前后正式包、既有 `cn.czzu.mica.test` 的摘要、版本、UID、初装及更新时间一致。旋转、常亮、外接键盘软键盘、休眠时间和输入法六项偏好不变。测试结束按安装路径归属及两份 APK 摘要核验后，仅移除本轮 `.dev.test`、`.dev`，保留 `device-before.json`、`device-after.json`、`cleanup.json`。未访问或修改日用资料，未操作电脑前台。
- **交付边界**：当前全量 25/25 是独立开发包的 ARM64 真机结果。日用正式包尚未升级到启动修复候选，需授权后先创建并验证新加密备份，再原地覆盖、连续两次冷启动并比对资料。§8.24 的失败记录、§8.25 的模拟器失败与历史聚合回执保持不变；真实切网、系统直接回收、读屏听音与全局缩放仍待专用环境，A 批不整体放行。
- **本轮自动化**：文档、调试隔离、升级验收测试 35/35 通过；正式候选重新通过签名与资源验证，当前源码摘要与归档身份一致。`git diff --check` 无空白错误，仅既有 LF/CRLF 提示；上轮 409 项 Node 与 JVM 结果不算成本轮重跑。

### 8.27 Android 启动修复日用覆盖

2026-12-31（UTC+8），用户在明确提出「新建加密备份、覆盖平板正式包并验收两次冷启动」后回复继续，授权本轮操作。日用 TB371FC / Android 14 / `HA1XXATJ` 已覆盖 §8.25 的正式持久签名候选，保留资料与冷启动验收通过。不重新安装 Windows，不改生产代码、版本、既有标签或 Release。

- **本轮身份**：仍为未发布的 `0.8.4 / 16` 同版本本地候选更新，不冒称已发布新版本。新构建 ID `20261231T093646Z-75eade2d5fff-598601843201`，正式 APK `release/android-startup-20261231/Mica-0.8.4-Android-arm64.apk`，25300470 B，SHA-256 `c77c235b32ee75592221eef5f8d3373e221ab34b2d04205dab6932e3082b1467`。原安装包与存档摘要一致，新旧包均核对正式持久证书 `eef8a7ea6e4d7f3077bf54afc5bc56072598fee340121ba0f4609107405182ff` 和 v2/v3；候选非调试、资源及当前源码身份一致。
- **私有备份**：全新目录 `%LOCALAPPDATA%\Mica-Backups\Android-startup-patch-20261231-3c9dc9f472b54c11a1f242aacdaec741`。结构化 ACL 验证只有当前 Windows 用户完全控制，随机口令保存为当前账户 DPAPI 保护的 `backup-passphrase.dpapi.clixml`，未写日志或电脑剪贴板。通过应用「加密完整备份 → 全部」和实际系统保存框导出七类资料，复制到电脑后在内存成功解密、核对两端 SHA-256、格式、时戳及类别，再执行安装。备份不包含完整 Cookie/标签会话、私人订阅或 AI 密钥，不冒充私有目录副本。
- **前后文件**：`Mica-startup-before-3c9dc9f4-encrypted.json`（1908 B，SHA-256 `c1313b43662152a2ed06d4794ba681770fb95da346dc94e6435b3d28b6df544f`）；`Mica-startup-after-3c9dc9f4-encrypted.json`（1908 B，SHA-256 `237df8e5e6bbd5a70e492701d9748dba6eda96328944ce63ad16b59f2c543047`）。与口令凭据、安装/冷启动/关于页/比较回执及最终 `acceptance.json` 一并本地留存。二次验证前后文件可解密、平板副本摘要一致后，只移除本次下载目录中的对应临时文件；旧备份不动。
- **安装**：前置备份完成且敏感输入已清空后返回系统主页保存会话，执行 `adb -s HA1XXATJ install -r release/android-startup-20261231/Mica-0.8.4-Android-arm64.apk`，返回成功。`21:56:50` 更新，UID `10309`、首次安装 `2026-12-24 14:29:54` 保留，设备 APK 摘要匹配候选；没有卸载、清数据、强停日用前台、手改应用目录或替换既有 `cn.czzu.mica.test`。
- **首次手动资料写入前**：连续两轮 `LaunchState: COLD`，PID `21801 → 22528`。第一轮核对完资料后回系统主页，再只对后台 Mica 执行 `am kill`，不当作系统直接回收。每轮 26 标签、0 收藏、5 足迹、0 搜索及原有标题/顺序保持；活动页每轮只增 1 次访问，累计 `+2`，严格核对本轮差值而非只检查不下降。未添加、删除或手工修正日用资料；恢复网页本身正常写历史，不能称为首次零写入。
- **前后比较**：七类数量均 `0/5/0/0/0/14/1`。收藏、搜索、密码本、脚本、14 项设置、首页完全一致；5 足迹网址、标题和顺序一致，最近一条仅有时间前进与预期访问次数变化，其余四条逐项一致。本次密码本/脚本为空，不等同于已验证非空私人库。与 §8.24 的旧失败分开记录，不回改旧次数，也不覆盖旧回执。
- **设备复核与隔离**：关于页确认应用标识、本地构建、上述 ID、完整源码摘要与 WebView `145.0.7632.120`，未点击复制诊断。HTTP/HTTPS 默认处理仍为 Mica；原输入法及旋转、常亮、外接键盘软键盘和休眠偏好与本轮前一致。既有测试包摘要和安装身份不变；未使用电脑前台 GUI、全局键鼠、系统剪贴板或其他应用控制。
- **辅助失败记录**：第一次前置导出因已打开设置再次点击后收起而未找到分组；第二次口令填入后软键盘仍裁切导出按钮。两次均在安装前安全停止，未新增/删除资料；第二次 `finally` 恢复输入法。对已归属同进程的口令输入有界续跑、确认键盘消失与按钮实际可见后保存成功；界面设置项数与规范化导出项数分别校验，不将界面估算的 17 项当成实际持久化的 14 项。没有放宽七类备份、解密、签名、访问次数或逐行比较断言。
- **验收边界**：最终标记 `MICA_TABLET_STARTUP_PATCH_ACCEPTED coldStarts=2 visits=1+1 data=preserved defaults=retained`。ARM64 完整 25/25 仍是 §8.26 独立开发包的结果，本轮日用包仅验覆盖保留、启动、资料与身份，不重复访问私人代理或上传个人文件。真实切网、远端故障、系统直接回收、实际读屏与 Windows 独立会话全局缩放继续待验；A 批剩余 UX-02 原生错误码与面板矩阵另批推进。
- **最终复核**：同目录 `audit-final.json` 再次绑定已安装 APK、两份可解密备份、两个不同 PID 的冷启动、保留测试包/偏好及已移除的临时副本，并记录两次安装前辅助停止。输出 `MICA_TABLET_STARTUP_PATCH_FINAL_OK installed=verified backups=decryptable coldStarts=2`；文档、调试隔离和升级验收测试 35/35 通过，`git diff --check` 仅既有 LF/CRLF 提示。本轮未改生产代码，不重跑或重记上轮业务全量 Node/JVM 结果。

### 8.28 UX-02 原生错误子批次

2026-12-31（UTC+8），继续未发布 `0.8.4 / 16`，本轮 Windows 已完整覆盖交付，Android 仅完成源码、JVM 与独立开发 APK 验证，未操作平板。保留旧版标签/Release，不改资料格式、网络保护或存储位置。

- **实现**：双端失败回包只携带 `{ version: 1, code }`。Windows 预加载将其映射为受限编号再经共享桥生成固定提示，Android 本地 pending 绑定动作名并校验版本/码；旧错误兼容归类、坏版本/未知码降级。工作线程不再传备份错误原文，明确的错口令、过期、密码锁定/容量/保存、列表修订、翻译测试及部分代理守卫使用类型化异常。备份写入保留 `ENOSPC/EACCES/EPERM`，导入/导出的提示独立，恢复错口令保留输入，不自动重放写入。
- **构建**：ID `20261231T144456Z-08fc0e73023c-631233cfc3be`，源码摘要 `08fc0e73023cdd4203f878934606d2518b35122a791d85a4a8bbd5e84782021b`。全量安装器 `release/windows-jbIfEW/Mica-0.8.4-Windows-x64-Setup.exe`，143038585 B，SHA-256 `310641332c76c0f6be43c1012ac55b2e266a6eeab926d9058981aa07871a77a2`，未配置 Windows 代码签名。ASAR SHA-256 `9891f52cb4b49c3545e234b3714b0099c4b69c8411adbef12235b107af693856`。`windows-build.json`、对应目录清单、安装器字节/摘要、当前源码身份及打包回执一致；早先两份中间构建未安装，保留原目录。
- **自动化**：Node 最终 417/417；Android Debug 与 Release JVM 各 196/196（31 类），失败/错误/跳过均为 0；开发 APK 构建和仪器化源码编译通过。发布输入、许可与 23 组对比度通过。首次直接运行 Release JVM 因未加载签名环境被既有守卫拒绝，随后仅在当前进程加载已有 DPAPI 凭据完成单测，未改签名保护或生成新密钥。
- **隔离界面**：源码、解包和安装版使用同一扩展 `ux-foundation-ui-check.cjs`，分别保存 `.workbuddy/native-errors-{source-v3,unpacked,installed}/acceptance.json`，全部通过。覆盖 200 条下载分批失败重试、取消文件选择、文件超限、错口令不写数据并重试、导出写入失败重试、密码保存失败保留草稿及加密入库、旧修订拒绝、翻译连接测试超时重试、不同动作/页面的错误归属，另连续两次冷启动核对原合成资料和翻译偏好。选择器和服务响应仅在测试进程替换，不在当前桌面打开系统对话框；诊断复制在进程内捕获，不改系统剪贴板。
- **回归**：同一解包 ASAR 的密码回归 `.workbuddy/native-errors-credentials/acceptance.json` 通过，含登录提交后保存、失败登录排除、HTTP 回环精确来源、三主机隔离和填充后零自动提交。代理回归 `.workbuddy/native-errors-proxy/acceptance.json` 通过，含内核退出后双路由阻断、明确断开取消恢复、精确节点两次冷启动、失败不改直连与旧标记迁移；仅自建内核/回环响应，不测合成远端出口。所有运行的输入桌面 `Default → Default`，不发送全局输入。
- **安装备份**：工作开始时日用程序仍运行，未关闭；后续确认已正常退出，依据本机覆盖偏好才执行。全新 `%LOCALAPPDATA%\Mica-Backups\Windows-native-errors-20261231-8aba37930744412ca87f4ea3ea4bb07a` 结构化 ACL 核验仅当前用户完全控制，完整复制关闭状态下的 5704 个资料文件并逐一比对摘要；确认注册路径为当前用户 `%LOCALAPPDATA%\Programs\Mica`，运行已验 hash 的完整 NSIS `/S /currentuser`。退出码 0，96 个运行文件与解包目录一致，首次启动前资料与备份逐项一致。不强杀、不手改安装 ASAR、不清数据、不运行日用机一次性安装器审计。
- **交付复核**：安装版只用全新临时 profile 在后台私有 Win32 桌面验收；之后 5704 个日用文件仍与全新备份一致，浏览器留在关闭状态。`.workbuddy/native-errors-delivery.json` 绑定安装器、ASAR、构建 ID、备份、安装版回执和资料比较，输出 `MICA_NATIVE_ERRORS_DELIVERED version=0.8.4 runtimeFiles=96 profileFiles=5704 unchanged=true appLeftClosed=true`。安装前聚合 `.workbuddy/native-errors-audit-20261231/acceptance.json` 的 `windowsInstalledInThisBatch:false` 是其当时状态，后续交付另存，不回改历史。
- **Android 与未完成项**：当前独立开发 APK `0.8.4-dev / 16`，34180617 B，SHA-256 `0d92d8d5c3f48d2ef8932562a7279ea609037b34bc0d80fb3038203e17afeef8`。11 份 Web 资源、原生订阅解码器及内置脚本逐字节核验通过，但未制作当前错误子批次正式签名 APK、未安装设备；§8.27 日用启动修复不等同于本轮错误桥验收。下一步补 Android 错误桥隔离矩阵及部分成功回执，全部原生抛错点和所有面板尚未迁移；真实系统回收、切网/远端故障、读屏与独立会话缩放仍单列。
- **失败留存**：两次源码 GUI 流程分别因备份内联错误误查成全局错误、直接桥新建标签未关闭设置面板而停止，保留 `.workbuddy/native-errors-source`、`native-errors-source-v2` 及隔离桌面日志；修正测试驱动后最新源码/解包/安装版通过，不将中间构建或旧回执冒充最终交付。单测的旧文案和新依赖加载夹具也已同步契约，不恢复原始消息断言。

### 8.29 Android 原生错误隔离验收

2026-12-31（UTC+8），继续 UX-02，版本仍为未发布 `0.8.4 / 16`。本轮 Android 原生与测试改动不触发 Windows 自动覆盖；Windows 日用安装仍为 §8.28 构建，Android 日用仍为 §8.27 启动修复构建。未提交、推送、打 tag 或改动历史 Release。

- **实际修复**：离线真机翻译测试发现 `SocketTimeoutException` 的诊断网址含 `invalid`，旧文本规则先返回 `INVALID_INPUT`。新增回归先失败后修复：原生超时/网络/权限异常优先于偶然命中的文本；显式 `Failure` 和 `NETWORK_BLOCKED` 保留，cause 深度/循环边界及只传版本/编号不变。修复前报告留存 `.workbuddy/android-native-errors-20261231-v4/ActionErrorsTest-before-fix.xml`。
- **构建身份**：ID `20261231T153251Z-e35874c92bd1-d70adace44e1`，源码摘要 `e35874c92bd1b06294dd7716922224f4799590e652a5480674fabc9f51986bcd`，Web 构建渠道 `local`。实际被测开发包 SHA-256 `3d83c612109a329869a9774e8edfba91c686cb5949a2a12c5c8613236ba70480`，34180585 B，运行时为开发渠道；仪器化包 SHA-256 `5fdfe039db523c5f778ed7a9bd4437f22b9b3d8659cb09c81c5bfbf7dc91ce0e`。
- **真机矩阵**：空闲 TB371FC / Android 14 ARM64 `HA1XXATJ`，全新 `.dev` / `.dev.test` 执行 `--suite=errors --install-debug --cleanup-debug`，最终 `MICA_ANDROID_UX_ACCEPTANCE_OK stages=6 dailyPackage=unchanged`。回执 `.workbuddy/android-native-errors-20261231-v6/acceptance.json`，包括 14 码协议、备份取消/超限/错口令/重试、密码保存失败不写库且保留草稿、过期修订拒绝、翻译超时和显式重试；两次冷启动 PID `22274/22497` 不同，已接受的合成收藏和 Keystore 密码均恢复。
- **测试边界**：文件选择由 `Instrumentation.ActivityMonitor` 代答正确的 MIME/`OPENABLE` 意图，实际读写三个自建 MediaStore URI，结束只删除自身文档；不是本轮真实 DocumentsUI 点击验收。`DISK_FULL` 在原生回包边界注入；密码失败来自测试进程的无效长度合成 AES 密钥，恢复真正 Keystore 密钥后显式重试成功。翻译 DNS/HTTP 在内存替换，只允许固定 `Hello world.` 样本，不访问外部提供方、私人订阅或用户密钥；不宣称真实磁盘写满或远端可用。
- **证据与清理**：六份日志、五张 PixelCopy 应用窗口截图摘要和 `2944×1840` 尺寸核对通过，超时与连接成功提示均可见并复核。两份测试包按本轮安装归属和哈希移除；只读复查设备仅保留正式包及原有正式测试包。日用正式 APK 和原测试包摘要、默认浏览器、输入法、旋转、常亮与休眠偏好均保持不变；不读取个人资料或操作电脑输入桌面、全局键鼠及系统剪贴板。
- **正式签名候选，仅归档**：`release/android-native-errors-20261231/Mica-0.8.4-Android-arm64.apk`，25305570 B，SHA-256 `88b905966120d58b611d87eef5c1c7e984f283ab04976cfdfe67a9bbf27b5b71`。正式证书仍为 `eef8a7ea6e4d7f3077bf54afc5bc56072598fee340121ba0f4609107405182ff`，v2/v3、非调试、版本、11 份 Web 资源、内置脚本及原生解码器逐字节核验通过。未安装该正式候选；不可将 `.dev` 真机结果当作正式包覆盖通过。
- **审计与自动化**：全量 Node 420/420，Debug/Release JVM 各 196/196（31 类），失败/错误/跳过均为 0；前端构建、Android 资源同步、开发/正式构建、发布输入和许可检查通过。Release 仅当前进程使用已有 DPAPI 签名身份，未生成新密钥。归档目录包含开发包、仪器化包、`build-info.json`、`device-acceptance.json`、`apk-verification.json`、`audit.json`；最终 `.workbuddy/android-native-errors-20261231-v6/evidence-audit.json` 再核对当前源码、全部日志/截图、两套 JVM XML 摘要和候选文件，输出 `MICA_ANDROID_NATIVE_ERRORS_AUDIT_OK`，明确 `formalCandidateInstalled: false`。
- **失败与未完成**：前四轮的菜单入口、保留测试域名和异常误判停止记录不删除。`v5` 已 6/6，但翻译截图提示不在可视区，`v6` 修正滚动后重新全量通过；不拼接轮次。正式日用覆盖还需新备份与确认，备份部分成功回执、翻译任务态和其他原生抛错点仍待迁移；真实系统回收、切网/远端故障、听音读屏及独立会话全局缩放仍单列，A 批未整体放行。

### 8.30 备份部分恢复回执

2026-12-31 开始，2027-01-01（UTC+8）完成。版本仍为未发布 `0.8.4 / 16`；Windows 本地覆盖已交付，Android 仅独立开发包真机及正式签名候选核验，不覆盖日用包。未提交、推送、打 tag 或改历史 Release。执行台账见[升级方案 §6.9](ux-upgrade-plan.md#69-备份部分恢复回执)。

- **实现与安全边界**：双端 `applyBackup` 的逐类错误和 `settingsError` 只含 `{ version: 1, code }`，成功设置错误为 null/缺省。原生保留真实写入原因，Windows 无效/超大脚本补计跳过；共享回执核对计数守恒，区分完成/部分完成/未完成/待核对。显式重选、预览、确认后才补缺失记录，不自动重放写入。回滚不完整停止后续设置和首页写入，移除快捷重试；异常计数不继续首页写入。设置已提交不等同 Android 异步 DNS 已成功。
- **最终构建**：ID `20261231T161945Z-62e02553553f-63caafc2803e`，渠道 `local`，源码摘要 `62e02553553f6b2fe401046cab0d6402bb8354d98c26d977ff0d6bad7232efa6`。安装器 `release/windows-C5uPY3/Mica-0.8.4-Windows-x64-Setup.exe`，143039949 B，SHA-256 `2d00c9ebc3404d7cce1599e8d4476a6340566fadf03eeaa21b5dd530108fe14c`；ASAR `47a158a1a588a3dc20a9c6d245eecac6fa9d735d6955503077ea53c090acd6d9`，未配置 Windows 代码签名。安装器、目录清单、源码及三轮验收身份一致。
- **Windows 隔离矩阵**：`scripts/backup-receipt-ui-check.cjs` 在私有 Win32 桌面用合成加密备份及临时 profile，源码/解包/安装版分别完整通过部分成功、逐类编号、明确补齐、重复去重、磁盘满重试、两次冷启动及回滚不完整停止后续写入。各 8 张 1230/632 宽窗口截图，像素非空/无横向溢出，输入桌面始终 `Default → Default`。不调用前台选择框、系统剪贴板、全局输入、外网或日用配置。命令见[测试手册 §2.1.9](testing.md#219-备份部分恢复回执)。
- **Windows 完整备份覆盖**：确认自然退出，新建仅当前用户可访问的 `%LOCALAPPDATA%\Mica-Backups\Windows-backup-receipts-20270101-6ece60db13c24a07ac45ec0f1456eefe`，拒绝链接并逐一核对 5704 个资料文件。只运行已验摘要完整 NSIS `/S /currentuser`，返回 0，96 个运行文件与 `win-unpacked` 一致；安装前后及安装版隔离验收后日用资料完全相同，应用保持关闭。回执 `.workbuddy/backup-receipts-delivery.json` 绑定三份界面回执和所有图片摘要；不强杀、清资料、编辑安装 ASAR 或运行日用机一次性审计。
- **Android 真机**：TB371FC / Android 14 ARM64 `HA1XXATJ`，全新 `.dev` / `.dev.test` 执行 `--suite=errors --install-debug --cleanup-debug`，6/6 通过。补充无效/有效脚本混合的真实部分恢复、预览不写入及修正文件确认后只补一条；连续两次冷启动 PID `32591/370`，收藏、两个脚本及真实 Keystore 密码保留。回执 `.workbuddy/android-backup-receipts-20270101/acceptance.json`，六份日志和七张 `2944×1840` 应用窗口截图摘要核对通过。正式包及原测试包 APK/系统偏好保持不变，结束移除自身五个 MediaStore 文档和本次两个测试包。
- **Android 正式候选，仅归档**：`release/android-backup-receipts-20270101/Mica-0.8.4-Android-arm64.apk`，25306326 B，SHA-256 `d9a0807652dfa740b4b56632d9948e98489096e0702557c686b134534260be58`。证书 `eef8a7ea6e4d7f3077bf54afc5bc56072598fee340121ba0f4609107405182ff` 未变，v2/v3、非调试、11 份 Web 资源及内置脚本/原生解码器核验通过。开发 APK SHA-256 `c8039282470471858f8edf4ceb8cbb8b81197ef9c2cad21d4129c876bba20f6f`，仪器化包 `d2530dc05816fdcdcf6fb8e34a3da9b1a628cc57937e8eb59f0d3c16f7ce9384`。归档含三份 APK、构建身份、六阶段日志、七图和双变体 JVM XML，`audit.json` 及 `.workbuddy/android-backup-receipts-20270101/evidence-audit.json` 明确 `formalCandidateInstalled: false`。
- **自动化与失败记录**：全量 Node 431/431；Debug/Release JVM 各 198/198（31 类），失败/错误/跳过均为 0，Debug 最后使用 `--rerun` 避免把缓存视为新执行。构建、资源同步、发布输入、许可和 23 组对比度通过。首次 Node 因两项文档契约失败为 429/431，补齐回滚与异步 DNS 说明后完整复跑通过；新增 Android 夹具漏导入 `JsonArray` 的编译失败也保留，修复测试导入后重新构建和真机全量通过。不把中间源码回执当作最终打包证据。
- **未完成与测试边界**：Android 正式包未安装，日用仍为 §8.27 启动修复构建，覆盖需新备份和授权。系统选择器由测试进程代答，实际读写测试 URI；磁盘满为注入，Android 回滚故障仅 JVM 覆盖，不宣称真机真实磁盘填满或回滚故障。其他原生抛错点、翻译任务态和完整面板矩阵继续迁移；真实系统回收、切网/远端故障、读屏听音和独立 Windows 会话全局缩放未计为通过，A 批未整体放行。

### 8.31 翻译任务恢复

2027-01-01（UTC+8），未发布 `0.8.4 / 16` 的 UX-02 子批次。Windows 已按本机偏好完整备份并覆盖；Android 为独立开发包真机通过及正式签名候选归档，未覆盖日用平板。不提交、推送、打 tag 或改动历史 Release。台账见[升级方案 §6.10](ux-upgrade-plan.md#610-翻译任务恢复)。

- **实现**：双端任务错误统一版本化编号，沿用 14 码。HTTP 401/403、429、超时、网络/保护原因不再全部折叠；失败正文不读取。查询失败保留上次进度，单独刷新只同步状态；任务/操作/查询/配置错误互不误清。文档与请求序号隔离迟到结果，重复启动只发送一次。严格整数写回及布尔恢复回执，无效不得假报完成；恢复失败保留任务。重译仍恢复后整批发送，可能再次产生费用。
- **构建身份**：ID `20261231T165153Z-52f6b852fdff-c70589917bbe`，源码摘要 `52f6b852fdff08e590ad9a05b848061995f87fabe451748ac174cd77cb722e0e`，渠道 `local`。完整安装器 `release/windows-XseWw8/Mica-0.8.4-Windows-x64-Setup.exe`，143040518 B，SHA-256 `49b78824c72ebd9eae1797b5241e27f668f371f650af497aa12cac3b61c021cf`；ASAR `4c11b48a6cf37cab6782d506c8738de3db1e9cdd3b45132bcb6be3fda3b48db6`，Windows 无代码签名。源码、目录清单、安装器与三轮界面回执一致。
- **Windows 验收**：`scripts/translation-task-ui-check.cjs` 的最终源码、解包和安装版均通过权限/限流/坏响应、`1/3` 部分失败保留、明确重试、查询故障保留 `3/3`、停止后迟到响应、异常写回/恢复回执，以及偏好和合成收藏连续两次冷启动。各 8 张宽窄截图、非空像素与溢出检查，回执 `.workbuddy/translation-tasks-{source-final-20270101,unpacked,installed}/acceptance.json`。私有 Win32 桌面均 `Default → Default`，只用临时 profile 和离线合成响应，不调用当前桌面系统选择框、全局键鼠、剪贴板、个人站点或密钥。
- **Windows 覆盖交付**：自然关闭状态下创建仅当前用户完全控制的 `%LOCALAPPDATA%\Mica-Backups\Windows-translation-tasks-20270101-8e8fba8371b142b588a88ca9558b5d70`，拒绝链接，完整复制并逐一核对 5704 个资料文件。已核验完整 NSIS `/S /currentuser` 返回 0，96 个程序文件与解包目录一致。安装前后及临时配置验收后日用资料均与备份一致，应用保持关闭；交付 `.workbuddy/translation-tasks-delivery.json`。不强杀、卸载、清数据、编辑安装 ASAR 或执行日用机一次性审计。
- **Android 当前构建真机**：空闲 TB371FC / Android 14 ARM64 `HA1XXATJ`，全新 `.dev` / `.dev.test` 执行错误套件 6/6，通过原有协议/备份/密码及扩展翻译任务错误、部分进度、显式恢复/重试、停止与坏写回回执。两次冷启动 PID `11337/11552` 不同，收藏、两个脚本及实际 Keystore 密码保留。开发 APK SHA-256 `5a3b717f6cdee442bc743fb42fe9a6335400efe1e7abbf50877e07a8e60bc726`，仪器化 APK `da1506720b7c700d18192c3d238211aea2bbf32de1f65b5ca1c819e5429730e1`。回执 `.workbuddy/android-translation-tasks-20270101/acceptance.json`，六份日志和九张 `2944×1840` 自有应用窗口截图摘要一致，`1/3` 错误编号与 `3/3` 完成均可见。测试结束只清理本次五个 MediaStore 文档及两个测试包；正式 APK、原测试包和系统偏好不变，不读取日用资料。
- **Android 正式候选，未安装**：`release/android-translation-tasks-20270101/Mica-0.8.4-Android-arm64.apk`，25309086 B，SHA-256 `6c3decb4a62c12873a87b5ad1cb28a52ab0b4580314c1d779539f0667d72e6e4`。既有正式持久证书 `eef8a7ea6e4d7f3077bf54afc5bc56072598fee340121ba0f4609107405182ff`、v2/v3、非调试、版本、11 份 Web 资源、内置脚本及原生解码器验证通过。归档包含三份 APK、构建身份、全部日志/截图与双变体 JVM XML，`audit.json` 及设备目录 `evidence-audit.json` 绑定源码和 Windows 交付，明确 `formalCandidateInstalled: false`。
- **自动化与失败记录**：全量 Node 444/444，翻译定向 29/29；Debug/Release JVM 各 201/201（31 类），失败/错误/跳过均为 0；构建、同步、发布输入、许可、23 组对比度通过。原生新增回归先 11/15 复现失败再修复；Hook 宿主初次 25/27 的两项夹具错误修正后通过，未放宽旧轮询/迟到错误断言。中间源码回执保留，最终交付只绑定最终构建。签名仅当前进程读取既有 DPAPI 凭据，不新增密钥。
- **边界与未完成**：网页/HTTP/额度故障均为离线注入，不代表真实提供方、AI 费用、切网或远端出口测试。文件选择由测试进程代答，磁盘满为注入；Android 日用仍为 §8.27 启动修复构建，新候选覆盖需新备份与授权。其他原生抛错点和完整面板矩阵、后台轮询节流、站点规则、系统直接回收、读屏听音及独立 Windows 全局缩放仍单列，A 批未整体放行。

### 8.32 代理动作恢复

2027-01-01（UTC+8），未发布 `0.8.4 / 16`。Windows 完整备份覆盖已完成；Android 当前构建新增 4/4 和基础回归 25/25 为独立开发包，正式签名候选未覆盖日用包。不提交、推送、打 tag 或改历史 Release。台账见[升级方案 §6.11](ux-upgrade-plan.md#611-代理动作恢复)。

- **实现**：连接面板独立错误所有者和请求序号，无关成功不清错误，重复提交受限。双端支持精确节点重试，失败不替换上次成功恢复记录；取消使候选失效、停止内核、保存取消重连意图与阻断标记，保持网页/下载拦截，不自动直连或换节点。控制器失败不读正文，只返回既有 14 码中的稳定原因；`profiles[].selected` 仅新增节点名元数据。
- **构建身份**：ID `20261231T172221Z-ec56f145c2f8-6e757f4cd6ba`，源码 `ec56f145c2f8281a1dde94423ecf1f07df72343f69cb159b2fc556082e7fc93d`。完整安装器 `release/windows-sSc0J5/Mica-0.8.4-Windows-x64-Setup.exe`，143041108 B，SHA-256 `bf1a2c284a4e181c018a8b8e08382bdf2a05cb502ddf5fd060b91303c6eba570`；ASAR `89ae80eb85d73d9487539f914c12632ef9505acf1d36b2c29909a0d1a6d8018b`。Windows 仍无代码签名。
- **Windows 三轮与覆盖**：`.workbuddy/proxy-actions-{source-final-20270101,unpacked,installed}/acceptance.json` 均绑定同一构建，超时/503、明确原节点重试、取消后迟到就绪、普通/无痕路由、两次冷启保持阻断和恢复选择均通过；每轮 8 张宽窄截图及非空/溢出检查。输入桌面 `Default → Default`，无全局输入/剪贴板/日用 profile/真实节点访问。新私有备份 `%LOCALAPPDATA%\Mica-Backups\Windows-proxy-actions-20270101-c71d371539654f2e87158c0425979173`，5704 个资料文件核对不变；完整 NSIS 返回 0，96 个程序文件与解包候选一致，应用保持关闭。交付 `.workbuddy/proxy-actions-delivery.json`。
- **Android 当前构建真机**：TB371FC / Android 14 ARM64 `HA1XXATJ`，新套件 `proxy-actions → proxy-cold → proxy-cold → proxy-cleanup` 4/4，冷启动 PID `18138/18355`，4 张错误/取消截图；再完整基础矩阵 25/25 和 5 张下载/上传截图。开发包 SHA-256 `c88ca896262564e43041a424b497fe8800788f7b7598bd485d7bd7d671da474e`，仪器化 APK `8db143494092f54a83ddc01345d12107a642b00a1ba3b50780edf22b99ef217b`。回执 `.workbuddy/android-proxy-actions-20270101/acceptance.json` 与 `.workbuddy/android-proxy-actions-foundation-20270101/acceptance.json`。本轮只创建并清理两个测试包，新套件核对正式 APK/既有测试包/系统偏好不变，不读取日用资料。
- **正式候选，未安装**：`release/android-proxy-actions-20270101/Mica-0.8.4-Android-arm64.apk`，25312102 B，SHA-256 `6f267d8c4b4a5b4bbf8ce31fb3544c0fcfb65a92269e95147f1c677c40c7f47b`。既有证书 `eef8a7ea6e4d7f3077bf54afc5bc56072598fee340121ba0f4609107405182ff`、v2/v3、非调试、11 份 Web 资源、内置脚本与原生解码器验证通过。归档含三份 APK、构建身份、全部 4+25 阶段日志/9 图和双变体 JVM XML，`audit.json` 与设备目录 `evidence-audit.json` 绑定源码和 Windows 交付，明确 `formalCandidateInstalled: false`。
- **自动化与记录**：Node 452/452；Debug/Release JVM 各 203/203，31 类，失败/错误/跳过均为 0；构建、同步、发布输入、许可、23 组对比度通过。首轮 Node 三项文档契约因新增动作/节点参数/JVM 数量失败，同步契约后通过；第一次 GUI 退出断言遗漏信号退出，修正为核对退出码或退出信号及真实路由/配置清理，不放宽取消与冷启断言，原失败日志保留。签名凭据只在当前进程内解密，不写入或打印。
- **边界**：合成节点未访问远端，控制器故障为进程内注入，不代表真实网络切换/出口可用。Android 新正式候选未安装，日用仍为 §8.27 启动修复构建，覆盖需新备份及单独授权。其他原生错误/完整面板、后台节流、站点规则、系统回收、读屏听音与独立 Windows 全局缩放继续待验，A 批未整体完成。

### 8.33 密码本动作恢复

2027-01-01（UTC+8），未发布 `0.8.4 / 16`。Windows 完整备份覆盖已交付；Android 当前构建错误套件 6/6 与签名候选归档完成，不覆盖日用平板。不提交、推送、打 tag 或改历史 Release。台账见[升级方案 §6.12](ux-upgrade-plan.md#612-密码本动作恢复)。

- **实现**：CSV 读取/解析/保存保留稳定错误码，确认绑定原标签、网址、文档及密码修订。导入与删除各自就地提示、显式重选/重新确认；取消不假报成功，计数必须为非负整数、总数不超 10000 且合计守恒。异常回执提示先核对资料，不宣称一定没写入。删除旧确认拒绝，重试只重新打开确认；重复提交同步互斥，面板/文档归属隔离迟到结果。无关成功不清另一动作错误，不把账号、密码、CSV 原文或路径放入错误桥。
- **构建身份**：ID `20261231T174841Z-7153a618fecd-98fc229f1424`，源码 `7153a618fecd3b656a6af64b67dde5a0c8c5b16d867b5e65efca1c4ffc1a387d`。安装器 `release/windows-pzRAPD/Mica-0.8.4-Windows-x64-Setup.exe`，143042280 B，SHA-256 `c465076833f230c912ffa892c11139460e3d72a7d16ac65db443535f9b1cb38e`；ASAR `2c41a139197c1ce5423efcb7365d9a3b3b11a18be259eb845e68829485a26e58`。Windows 无代码签名；目录清单、安装器及三轮回执核对一致。
- **Windows 隔离矩阵**：`.workbuddy/credential-actions-{source-final-20270101,unpacked,installed}/acceptance.json` 同一构建，各 8 图及两次冷启。真实 CSV 导入器和 DPAPI 保存验证原记录/冲突不覆盖、失败密文不变、部分计数、重复不写、异常回执、旧确认、显式重确认、错误互不清除与面板重开不显示旧超时。宽窄窗口检查正文可读、操作区不挤压和非空像素。独立 `.workbuddy/credential-actions-csv-regression-20270101/acceptance.json` 再验证保留 500 条、补齐 53 条、总计 556、分页 60 和五种布局。所有 GUI 在私有 Win32 桌面，`Default → Default`，无全局输入/剪贴板/外网/日用 profile。
- **Windows 交付**：应用自然关闭后，新建仅当前用户完全控制的 `%LOCALAPPDATA%\Mica-Backups\Windows-credential-actions-20270101-fcd3fb5352d440889f8d5ab29e198454`，拒绝链接并完整复制/校验 5704 个资料文件。只运行已验 hash 的完整 NSIS `/S /currentuser`，返回 0，96 个程序文件匹配解包目录。安装前后及安装版临时配置验收后日用文件仍全部相同，应用保持关闭；聚合 `.workbuddy/credential-actions-delivery.json`。未强杀、卸载、清数据、手改安装 ASAR 或运行日用机一次性安装器审计。
- **Android 真机**：TB371FC / Android 14 ARM64 `HA1XXATJ`，全新 `.dev`/`.dev.test` 错误套件 6/6，冷启动 PID `30642/30872`。扩展密码阶段包含 CSV 取消/错表头/超限/加密失败不改库、重选并确认新增 1/重复 1/冲突 1/无效 1、重导无新增不改密文、删除失败/过期确认/重新确认；原备份与翻译完整回归也通过。回执 `.workbuddy/android-credential-actions-20270101/acceptance.json`，6 份日志/13 张 `2944×1840` 应用窗口截图。开发 APK SHA-256 `47df521d460d87e6f092170912b16ed283b13cd87fed1446ba31d787e2429850`，仪器化 APK `c301204e999d3f71e041df0afa5437e9d3b463e037acf1ab67b177da0e029db7`。结束清理自建 CSV、备份 URI 和本次两个测试包；正式 APK、原测试包及系统偏好不变，不读取个人资料。
- **正式签名候选，未安装**：`release/android-credential-actions-20270101/Mica-0.8.4-Android-arm64.apk`，25313890 B，SHA-256 `263086a9f3f4a4eb1711e275718168f093e3472efe475363e376843de6c27b9a`。既有证书 `eef8a7ea6e4d7f3077bf54afc5bc56072598fee340121ba0f4609107405182ff`、v2/v3、非调试、11 份 Web 资源、内置脚本及原生解码器核验通过。归档含三份 APK、构建身份、全部日志/截图和双变体 JVM XML；`audit.json` 及设备目录 `evidence-audit.json` 绑定源码和 Windows 交付，明确 `formalCandidateInstalled: false`。
- **自动化与失败留存**：Node 460/460；Debug/Release JVM 各 205/205（31 类），失败/错误/跳过均为 0；构建、资源同步、发布输入、许可、23 组对比度通过。首次 Node 458/459 仅 JVM 文档计数过期，更新契约后全量复跑；新增同标签导航回归先失败，补齐网址守卫后通过。首轮源码 GUI 的收藏按钮 test ID 不存在，修正测试定位；截图复核发现窄窗正文被按钮挤压，限定密码本错误区布局并增加宽度断言后最终三轮通过。旧日志和中间构建保留，未安装中间候选。
- **边界**：文件选择/确认由测试夹具代答；Windows 存储故障在原生密码库边界注入，Android 加密失败用测试进程无效合成密钥，恢复实际 Keystore 密钥后成功保存及冷启解密。不代表真实磁盘写满、权限变更或 DocumentsUI 手感。日用 Android 仍为 §8.27 启动修复构建，新候选覆盖需新备份和单独授权；其余原生错误/完整面板及专用环境项目继续待验，不复用上一构建基础 25/25，A 批未整体完成。

### 8.34 收藏恢复与性能

2027-01-01（UTC+8），未发布 `0.8.4 / 16`。本批完成 UX-02 收藏导入/批量修改恢复，按用户要求先行实施 UX-06 的局部性能优化；Windows 已完整备份覆盖，Android 为独立开发包真机及正式签名候选归档，未覆盖日用包。不提交、推送、打 tag 或改历史 Release。台账见[升级方案 §6.13](ux-upgrade-plan.md#613-收藏恢复与性能)。

- **收藏恢复**：导入、导出、编辑、移动、删除分别保存稳定编号，无关成功/取消不清错误。导入重试重新选择、预览、确认；失败保留选择、草稿及目标；列表变化拒绝旧删除确认，必须重新勾选/确认。编辑/单条移动的重新核对不直接保存。回执类型和数量严格校验，未知结果要求先核对，不假报未写入；面板/文档归属与同步互斥防迟到污染和重复提交。Windows 文件选择及 Chrome 确认绑定文档/网址/修订，导航立即使旧请求失效；原生写入保留空间/权限等原因。
- **Android 持久化**：补齐共享批量移动动作。`BrowserLibrary.persist` 成功提交才更新列表/修订，失败恢复旧值；回滚失败标记只读，后续收藏写入及备份恢复拒绝，通用保存不再覆盖待核对磁盘。整批参数先校验，无痕与容量边界保持不变。
- **性能范围**：双端密码摘要按修订和锁定增量，主动快照完整；前端 `-1` 初值避免修订 `0` 冷启动误空。按摘要数组缓存规范化字段/来源排序，收藏文件夹计数单遍；翻译前台可见工作时查询，空闲/完成/后台不循环，恢复只读状态不重发。Windows 网页矩形未变不调用 `setBounds`，不关闭硬件加速、不冻结媒体、不修改网页后台定时器或网络保护。
- **最终身份与 Windows 安装器**：构建 ID `20261231T182219Z-7467b8c291fd-eb783df440c3`，源码摘要 `7467b8c291fd9fa991c475c8764965cae8b332ac1a691c3f20278806d923bca7`，渠道 `local`。完整安装器 `release/windows-yoIbqp/Mica-0.8.4-Windows-x64-Setup.exe`，143043565 B，SHA-256 `610078e57868aec181787468c425e947dcc1634b264ea7a3cb20a96d5ae446af`；ASAR `5782e30c0654efbde7b27b4845b1f281ba73df50018553986c1189da56a69980`。Windows 无代码签名；目录清单、最新清单、源码与三轮回执一致。
- **Windows 后台矩阵**：`.workbuddy/library-performance-{source-final-v2-20270101,unpacked,installed}/acceptance.json` 各完整通过收藏格式/取消/预览/重选、写盘失败保留、批量/编辑/删除重试、过期确认、独立错误、重复点击、迟到回包和两次冷启。各 8 张 1230/390 错误截图及 3 张 1230/632/390 原生网页截图，核对正文/按钮布局、无溢出、动画帧增长与夹具颜色像素。直接捕获实际网页原生面，不用外壳截图替代网页显示。安装版全屏 `.workbuddy/library-performance-fullscreen-20270101/acceptance.json` 与密码本 `.workbuddy/library-performance-credentials-regression-20270101/acceptance.json` 另通过。所有 GUI 私有 Win32 桌面 `Default → Default`，无全局输入、剪贴板、外网或日用 profile。
- **Windows 覆盖与资料**：自然关闭后新建仅当前用户可访问的 `%LOCALAPPDATA%\Mica-Backups\Windows-library-performance-20270101-ebb2573265d644c18a39baebbc9c8e72`，拒绝链接，复制并核对 5704 个资料文件。已验摘要的完整 NSIS `/S /currentuser` 返回 0，96 个程序文件与解包版一致，首次启动前资料不变。主矩阵后交付 `library-performance-delivery.json`；补充密码本和全屏后再次逐一核对资料/运行文件并绑定回执/截图，另存 `.workbuddy/library-performance-delivery-final.json`，浏览器保持关闭。不强杀、卸载、清数据、编辑安装 ASAR 或运行日用机一次性审计。
- **Android 当前构建真机**：ARM64 TB371FC / Android 14 `HA1XXATJ`，新 `.dev` / `.dev.test` 的 `library-performance` 3/3，冷启 PID `11346/11559`，4 图；再全新安装完整 `errors` 6/6，冷启 PID `13451/13667`，13 图。验证收藏提交失败与显式重试、选择/目标保留、旧确认、移动后目录、密码摘要增量和冷启恢复，另回归备份部分恢复、密码 CSV/删除与翻译错误/任务。回执分别 `.workbuddy/android-library-performance-20270101-v3/acceptance.json` 和 `.workbuddy/android-library-performance-errors-20270101/acceptance.json`。开发 APK SHA-256 `5aabe9090a0adec89bb2ab18ec2ce29f7789ebe80c6fb29123f0f52d7e252ebb`，仪器化 APK `13da3614e895bbce1b30b934ee452866d131dbdc432073155dea0a4a92ed2699`。结束只清理自建文档和本次测试包，正式 APK、原测试包及系统偏好不变，不读取日用资料。
- **Android 正式候选，未安装**：`release/android-library-performance-20270101/Mica-0.8.4-Android-arm64.apk`，25317498 B，SHA-256 `230c80f62e7cea1448b22e3d018b89d9b177daa8e101ba0f57ac5ed64f9386cb`。既有证书 `eef8a7ea6e4d7f3077bf54afc5bc56072598fee340121ba0f4609107405182ff`，v2/v3、非调试、11 份 Web 资源及内置脚本/解码器逐字节验证。归档含三份 APK、3+6 阶段日志/17 图、构建身份、双变体 JVM XML、`audit.json`；设备证据目录另存 `evidence-audit.json`。明确 `formalCandidateInstalled: false`，日用仍为 §8.27 启动修复构建，不复用前一构建的基础 25/25。
- **自动化与基准**：Node 全量 473/473、定向 100/100；Debug/Release JVM 各 207/207，31 类，失败/错误/跳过均为 0；发布输入、许可和 23 组对比度通过。`scripts/credential-bench.cjs` 先断言索引/旧实现结果完全相同，再以合成 1000/5000/10000 条、预热 8 次/采样 60 次测量，回执 `.workbuddy/library-performance-bench-20270101.json`。10000 条重复空查询 P50 `18.377 → 0.502 ms`、P95 `34.429 → 0.873 ms`；`site1` 查询 P95 `22.083 → 2.107 ms`。仅 Node 热查询，不含首次索引、IPC、绘制/功耗，不宣称网页加载提速或平板端到端预算已达成。
- **失败与边界**：首次 Node 464/472 因旧测试宿主/文档契约失败，修正后最终 473/473；初次网页像素误截外壳，改为实际网页原生捕获，完整重跑最终三轮。Android 前两次停在测试入口和预览后主导入按钮禁用的驱动假设，改用真实入口、请求结束条件和重新选择来源后全新 3/3，不放宽数据/确认断言。保留失败日志/中间构建，不拼接结果。系统选择器由夹具代答，Windows 写盘错误及 Android `commit` 失败为受控注入，Android 回滚失败仅 JVM 覆盖；不冒称真实磁盘耗尽、DocumentsUI 手感、真实站点/远端、系统回收、读屏听音或独立 Windows 全局缩放。Android 日用覆盖需新备份与单独授权，其他原生面板和大页/多标签实机性能预算仍待验，UX-02/06 与 A/B 不整体放行。

### 8.35 长页与多标签性能

2027-01-01（UTC+8），Windows UX-06 第二批，未发布 `0.8.4 / 16`。源码/解包/安装版同构建通过，已完整备份并覆盖交付。Android 本批未改动或部署，不操作既有标签/Release。台账见[升级方案 §6.14](ux-upgrade-plan.md#614-长页与多标签性能)。

- **最终身份**：构建 `20270101T043226Z-fdbac0a0700e-ac443b3665ac`，源码摘要 `fdbac0a0700e029f026905c7215b25427bd331972863630790738ad4563835e1`，本地渠道。完整安装器 `release/windows-J9q9xw/Mica-0.8.4-Windows-x64-Setup.exe`，143043758 B，SHA-256 `e6141a768be30c7aa22ddde818e5614926b91c36ad1b2e48ee2b768e9cd86725`；ASAR `06aa95a69a1c6b0e9cd8f8f8af2a43d866d9dd9bac2ab5cb0b81409d89113a93`。最新清单/目录清单/源码摘要与真实产物已核对；Windows 仍无代码签名。
- **生产变更**：Windows 三类资料按修订增量，未变化不复制数组；密码明文和原始资料不经状态展开。主动查询完整且不推进推送基线，查询和界面重载使下一份推送完整，清空明确发送 `[]`，销毁窗口不消耗基线。保持原有 `-1` 冷启哨兵、权限、代理阻断、硬件加速与网页后台策略。
- **旧版对照**：前一构建 `20261231T182219Z-7467b8c291fd-eb783df440c3`，只跑隔离临时资料，不修改旧包/日用资料。`.workbuddy/page-performance-baseline-final-20270101/acceptance.json` 两轮各 20 次原生静音更新，2000 收藏/5000 足迹/500 搜索/12 标签，每轮 JSON `13341510 B`；最终源码/解包轮次各 `111270 B`，约少 `99.17%`。JSON 是实际发送数据的序列化观测，不是 Electron IPC 编码或网络流量字节数。
- **离线 GUI**：`.workbuddy/page-performance-{source-final-20270101,unpacked,installed}/acceptance.json` 同一最终构建，各独立两轮。每轮三张长页截图，原生像素非空、1230/632/390 三宽滚动/无溢出、切页滚动位置保持、动画帧增长、仅 3 个已激活网页和 1 个挂载页；每轮两次退出冷启动和界面重载从实际面板核对三类资料。安装版另跑收藏恢复、密码本及全屏回归，回执 `.workbuddy/page-performance-{library-regression,credentials-regression,fullscreen}-20270101/acceptance.json`，不沿用旧构建结果。所有界面测试私有 Win32 桌面 `Default → Default`，不使用外网、日用资料、系统剪贴板或全局输入。
- **性能口径**：每轮 30 次 CDP 局部输入，统计 DOM 输入事件到双帧回调、网页堆字节及每进程工作集 KiB；源码最终两轮输入 P95 `14.0/13.6 ms`，旧版 `13.9/13.7 ms`。当前证据支持减少快照传输，不支持输入显著提速、真实网页加载更快或内存/功耗达标。工作集不能直接相加称私有内存。测试仅在隔离启动参数关闭遮挡节流，不修改日用策略。
- **自动化**：Node 最终全量 `477/477`，定向 `106/106`，构建/发布输入/许可/23 组对比度通过。首次全量 `475/477` 为旧窗口夹具缺真实销毁 API，补齐夹具后完整重跑，不削弱生产检查；失败及中间构建证据保留。Android 未构建或执行 JVM/设备矩阵。
- **已备份覆盖交付**：日用应用自然关闭后，新建仅当前用户完全控制的 `%LOCALAPPDATA%\Mica-Backups\Windows-page-performance-20270101-94193e79309640caa2ed8c9bc4783bff`，拒绝链接，完整复制并逐一核对 5704 个资料文件。已验摘要的完整 NSIS `/S /currentuser` 返回 0，96 个程序文件与解包版一致，首次启动前资料不变。安装版双轮和三类回归后，再次逐文件核对资料/程序，仍全部相同，应用保持关闭。`.workbuddy/page-performance-delivery-final.json` 绑定同构建三轮、三类回归及截图摘要、旧版对照和备份路径。不强杀、不清数据、不手改安装 ASAR、不执行日用机一次性审计。
- **范围边界**：只测本地协议的合成长页和静音/输入操作，不声称 Bilibili 或其他真实站点、Android 新包、长期内存/功耗、实际切网/远端节点、系统回收、读屏听音或独立全局缩放通过。其余原生面板与 UX-06 整项仍未完成。

### 8.36 平板性能基线

2027-01-01（UTC+8），未发布版本仍为 `0.8.4 / 16`。本轮只有隔离测试与文档，没有业务代码变更，按本机偏好跳过 Windows 重装；不构建/覆盖 Android 正式签名包、不提交/推送/打 tag 或改 Release。台账见[升级方案 §6.15](ux-upgrade-plan.md#615-平板性能基线)，复现见[测试手册 §2.1.15](testing.md#2115-平板大库与长页基线)。

- **当前测试身份**：构建 `20270101T045524Z-3c7105d2d04c-5179b164c6c1`，源码摘要 `3c7105d2d04cd1eff88750eae7266e345064c9de0c1037e7678bf87b83012792`。开发 APK `34189393 B`，SHA-256 `de0e20904326a5cee1999a12b5330ab5847c837d0cf77c526b9fce0d6624b378`；最终仪器化 APK `64f584cb9e1fbe2bddc6232461fb4252b6ad9338a636f7d35b798d54100333e8`。`.dev` 身份、版本、11 份 Web 资源、内置脚本及原生解码器核验通过；测试 Java 不纳入业务源码摘要，因此额外绑定最终测试 APK 和测试源码摘要，不将中间仪器化包混用。
- **实体平板 6/6**：TB371FC / Android 14 ARM64 `HA1XXATJ`，WebView `145.0.7632.120`。每轮重新生成 10000 密码、2000 收藏、5000 足迹、500 搜索及 12 标签，实际 Keystore 保存；每轮 30 次所属 WebView 原生 `InputConnection.commitText`，末条/网站/空结果/宽查询排序正确。六阶段为六个新进程，每轮后两次冷启动 PID 分别 `21705/21981`、`22648/22940`，恢复完整内容哈希、顺序、访问次数及加密密码，首页保留 12 个未加载标签。回执 `.workbuddy/android-page-performance-20270101-v4/acceptance.json`，测量与八图摘要匹配。
- **显示与数值**：2400 条目本地长页，3 页激活、8 个网址未分配 WebView，最多 1 页可见；测试内容区 1385/632/390 DIP，实际网页 1148/632/389 CSS px，顶部/中部/底部滚动、切页位置和动画/原生像素通过。原生提交到绘制回调 P50 `24.233/24.304 ms`、P95 `52.830/65.362 ms`、最大 `161.940/137.263 ms`；DOM 事件到双帧 P95 `46.400/52.000 ms`。最近秩统计，保留全部样本，不删尖峰；无旧版同口径对照，不声称输入提速。
- **测量边界**：原生计时含测试桥调度，不等于物理输入或屏幕出光，首次开面板、造数及连接准备不在计时中。仅缩放测试 Activity 自身内容区，不代表真实 Android 分屏。应用 PSS 造数后/页面后为 `192912/214692 KiB`、`213571/215532 KiB`，另存 RSS/高水位/Java 堆，排除 WebView renderer；不是整棵进程内存、泄漏或功耗预算。页面离线拦截，不代表真实站点兼容性/网络加载。
- **收藏恢复回归 3/3**：同一开发 APK 及最终测试 APK，另行全新安装，导入失败与显式重选、批量移动失败保留、删除失败/旧确认拒绝及两次冷启动通过，四图人工复核。回执 `.workbuddy/android-page-performance-library-20270101/acceptance.json`；没有沿用前一构建基础 25/25、错误套件 6/6 或 Release JVM 结果。
- **自动化及归档**：Node 全量 `479/479`，测试/文档/隔离定向 `37/37`；Debug JVM `--rerun` 实际执行 `207/207`、31 类，失败/错误/跳过为 0。两份 APK、构建身份、测试源码、6+3 日志、12 图、两轮原始测量及 Debug XML 已核验归档 `release/android-page-performance-20270101`，其中 `audit.json` 与原设备证据目录 `evidence-audit.json` 绑定全部摘要、百分位方法和测试范围。没有新的 Release JVM 或正式签名候选。
- **保留日用环境**：只安装/卸载本次空白 `.dev` / `.dev.test`，逐阶段和清理后核对正式 APK、既有 `cn.czzu.mica.test` 及旋转/输入法/休眠/默认浏览器偏好不变，不读取日用资料。未使用电脑 GUI、全局输入、剪贴板或外网；Windows 保持 §8.35 已交付构建，Android 日用保持 §8.27 启动修复构建，不把测试构建 ID 当作日用升级。日用安卓覆盖仍需新备份和单独授权。
- **失败及下一步**：保留初次 Java API 不兼容、整数滚动坐标、过早检查可见状态及原生输入连接就绪时序的失败日志；只修测试读取/等待/异常回报，最后 `v4` 全新安装后完整通过，不拼接结果或放宽数据/像素断言。下一步先补首次打开大密码库、全量快照和冷启动资料解析的主线程测量，再按热点优化。真实输入法/物理输入、复杂站点、长期内存/功耗及专用环境项目仍未完成，UX-06 不整体放行。

### 8.37 大库主线程优化

2027-01-01（UTC+8），UX-06 Android-only 局部性能改进，仍为未发布 `0.8.4 / 16`。仅隔离开发包实机验收，不构建新正式签名包、不覆盖日用平板；按本机偏好跳过 Windows 重装，不提交/推送/打 tag 或改 Release。台账见[升级方案 §6.16](ux-upgrade-plan.md#616-大库主线程优化)，复现见[测试手册 §2.1.16](testing.md#2116-大库主线程测量)。

- **最终身份**：构建 `20270101T053817Z-6e5278740fa3-3ac51135cff6`，源码摘要 `6e5278740fa3513b67d37cf3ca9d3dd69ffe66466e2acb6967af0aff03181334`。开发 APK `34190297 B`，SHA-256 `4a5f0d0e93a4236dc67cb8c56e8c39ffef7eb425c0b77b42b94d4af187947a71`；仪器化 APK `f8886fba5f99860dd97e0ad112018cbdecc79862db7eafc8e5b02434a7a7f483`。实际开发包/版本、11 份 Web 资源、内置脚本及原生解码器核验通过。
- **变更**：Android `CredentialVault.PublicCache` 只缓存固定公开字段，列表/行不可修改；修订变化重建，锁定清空，解锁即便修订相同也重建。冷启修订 0 初次必须完整，不缓存密码或原始行引用；完整查询和增量字段契约不变。字段验证只复用预编译的原正则，不放宽控制/双向字符、长度、空白、网址或密码限制，不改密文格式、Keystore、网络保护和媒体策略。
- **旧版独立对照**：构建 `20270101T052745Z-170e5dc6e550-5a98a7e90414`，源码 `170e5dc6e550c77203fe877a03694225b7b62ee74103223cb6dfccb4b3dd833f`，开发 APK `e818118b9a744acbab03ca14cc61f3209b92b05ab259505513c06dc2312fdd92`。改业务代码前封存 APK、源码和构建身份；与优化版使用字节相同的仪器化 APK。旧/新各完整 6/6（两轮造数，各接两次新进程冷启），回执 `.workbuddy/android-vault-{baseline-final,optimized}-20270101/acceptance.json`。每阶段 10000 密码、2000 收藏、5000 足迹、500 搜索、12 标签全懒加载，真实 Keystore、顺序/访问次数/完整内容哈希保持；不拼接首轮失败数据。
- **性能证据**：六阶段完整快照主线程 P95 范围 `393.187–427.005 → 0.954–2.028 ms`，每阶段 30 次、最近秩、保留全部样本。两造数轮首开到绘制回调 `746.633/609.564 → 216.097/234.374 ms`。四个 `vault-cold` 阶段的 Activity 初始化墙钟 `12448.012–12630.223 → 10990.999–11063.431 ms`，至可信界面就绪 `14291.537–14763.140 → 12064.397–12172.291 ms`。记录校验和全资料重读另列原始 JSON；快照不含序列化/IPC/绘制，重读不是冷盘 IO，首开/启动含测试调度且不是物理出光延迟，不能相加或冒称所有网站加载提速。
- **更新后回归**：最终同一对 APK 另跑完整错误套件 6/6，密码新增/CSV/删除、备份部分恢复、翻译失败/重试及两次冷启动通过；`.workbuddy/android-vault-errors-20270101/acceptance.json`。旧/新两轮首屏 4 图与错误套件 13 图合计 17 张所属应用截图复核。此前长页输入 6/6、收藏恢复 3/3 和基础 25/25 是历史构建，不计为本轮新结果。
- **自动化与归档**：Node 最终 480/480，文档/测试/隔离定向 38/38；Debug/Release JVM 各用 `--rerun` 实际执行 211/211（31 类，失败/错误/跳过为 0），新增四项缓存/校验回归。构建、同步、发布输入、许可、23 组对比度通过。`release/android-vault-performance-20270101/audit.json` 绑定 136 个文件，包括旧/新开发包和同一仪器化包、18 阶段日志、12 份测量 JSON、17 图、业务/测试源码、双变体 XML；设备目录 `evidence-audit.json` 同步绑定。首次 Node 479/480 为旧文档计数 207，更新后完整重跑；旧版夹具首次过早打开面板失败，补齐真实标签状态就绪条件后完整重跑旧/新两组。
- **日用与剩余**：运行前后及清理逐一核对正式 APK、既有正式测试包、旋转/输入法/休眠/默认浏览器偏好不变；仅安装/卸载本次空白 `.dev` / `.dev.test`，无电脑 GUI、全局输入、剪贴板、外网或日用数据访问。Windows 安装 ASAR 仍 `06aa95a69a1c6b0e9cd8f8f8af2a43d866d9dd9bac2ab5cb0b81409d89113a93`（§8.35），Android 日用仍 §8.27 启动修复，不把本地构建 ID 当作已交付。冷启仍约 12 秒，下一批优先继续拆解启动解析及主线程阻塞；实际输入法/复杂站点、长期内存/功耗、正式签名和备份覆盖仍待验，UX-06 不整体放行。

### 8.38 启动读取优化

2027-01-01（UTC+8），UX-06 Android-only 热点优化，仍为未发布 `0.8.4 / 16`。仅在全新开发包实机验收；无新正式签名候选、日用平板覆盖、Windows 覆盖、提交/推送/标签或 Release 操作。台账见[升级方案 §6.17](ux-upgrade-plan.md#617-启动读取优化)，复现见[测试手册 §2.1.17](testing.md#2117-启动读取分段测量)。

- **身份**：构建 `20270101T100317Z-56e50d857d7e-5bd2ad26432d`，源码 SHA-256 `56e50d857d7e50d44a81762d1ae0a46003e19c41727240319175193bd7a023a3`，Web 渠道 `local`、运行时 `.dev` 为开发渠道。开发 APK 34190729 B，SHA-256 `3672d84eda3ef48c2c967667cbd2423c54f04d33ebc0570563ee2ae110e96ed5`；仪器化 APK 552662 B，SHA-256 `997ab3724e76cba77c170dad3314d82f57868b5a00e7e5e9c9204bee5fc01aa0`。11 份 Web 资源和内置脚本核验通过。
- **范围**：只复用原样七项网址/地址识别/前缀/查询清理/标题清理正则；matcher 为调用局部，不缓存网址或输入，不改变保存格式、加密算法、网络校验、主线程读写顺序及错误处理。四项 JVM 旧实现对照在优化前 Debug 已通过，优化后两变体重跑通过。没有以异步读取未完成的空列表替代资料。
- **先留基线**：旧构建 `20270101T095259Z-545926ca627e-911f2890f4ed`，源码 `545926ca627ea409319d5dbaa04a47bba24a143238181afc12be44539374d071`。完整 6/6 后封存 APK、构建和源码到 `.workbuddy/android-startup-reads-baseline-20270101/build`，之后才改业务。旧/新仪器化 APK 字节相同，测量源码和阶段序列相同；不拼接先前 §8.37 的基线或新包结果。
- **同口径大库**：TB371FC / Android 14 ARM64 `HA1XXATJ`，旧/新各两轮 6/6、各四次冷启；10000 密码、2000 收藏、5000 足迹、500 搜索、12 标签、真实 Keystore 和全部公开内容哈希/顺序/访问次数一致。旧 PID `25649/26083/26453/26874/27328/27764`，新 PID `29689/30065/30394/30720/31046/31423`。回执 `.workbuddy/android-startup-reads-{baseline,optimized}-20270101/acceptance.json`。
- **分段及结果**：每阶段三组实际热读取步骤，记录主线程墙钟与线程 CPU，明文不写证据。六阶段搜索恢复 P50 `2069.484–2104.628 → 73.371–84.217 ms`，全资料热重读 P50 `5246.041–5480.369 → 2302.694–2446.066 ms`；真实冷启可信界面就绪四次范围 `11882.787–12048.373 → 8683.514–8769.289 ms`。各阶段完整原始样本保留，最近秩 `ceil(n*p)`，不删尖峰；热步骤不是启动内跟踪，不能相加/相减解释冷启阶段，也不等于冷盘 IO 或物理出光。
- **新构建回归**：完整 `errors` 6/6，冷启 PID `2622/2931`、13 图；完整 `page-performance` 6/6，两轮共 60 次所属 WebView 原生输入，P95 `58.404/54.403 ms`、最大 `129.303/61.998 ms`，宽/632/390 DIP 的长页像素/动画、懒加载/滚动保持及四次冷启均通过，8 图。各自回执 `.workbuddy/android-startup-reads-{errors,pages}-20270101/acceptance.json`。加上旧/新首屏 4 图，共 25 张自有应用图已复核，不使用电脑 GUI、全局输入或剪贴板。
- **自动化及归档**：Node 481/481；Debug/Release JVM 用 `--rerun` 各 215/215，31 类，失败/错误/跳过均为 0；构建、同步、发布输入、许可与 23 组对比度通过。`release/android-startup-reads-20270101/audit.json` 绑定 159 个文件：两版开发包、同一仪器化包、24 阶段日志、14 份原始测量 JSON、25 图、业务/测试源码及双变体 JVM XML；摘要逐项核对，设备目录另存 `evidence-audit.json`。
- **隔离与待办**：四套流程均只安装/清理归属及哈希匹配的 `.dev` / `.dev.test`，核对正式 APK、原正式测试包和系统偏好不变；无日用资料读取或外网。Windows 已安装 ASAR 仍 `06aa95a69a1c6b0e9cd8f8f8af2a43d866d9dd9bac2ab5cb0b81409d89113a93`，Android 日用仍 §8.27。大库冷启约 8.7–8.8 秒，后台迁移尚未实施；真实站点/输入法、长期内存/功耗、专用会话验收及正式签名/备份覆盖仍待完成，UX-06 不整体放行。

### 8.39 启动规则索引优化

2027-01-01（UTC+8），UX-06 Android-only，仍为未发布 `0.8.4 / 16`；没有正式签名候选、日用覆盖、Windows 安装、提交/推送/标签或 Release 操作。台账见[升级方案 §6.18](ux-upgrade-plan.md#618-启动规则索引)，复现见[测试手册 §2.1.18](testing.md#2118-实际启动采样与规则索引)。

- **最终身份**：构建 `20270101T104504Z-2364b5a62198-4151f44bc7a2`，源码 SHA-256 `2364b5a621980045053c88a98bb403f5cd15b70aae3678c3d5d0b4f19a38c2f3`。开发 APK 34190657 B，SHA-256 `ef820ea436f187076576b7f8fa72e8a8072682233932ac306444a44c101be3e5`；仪器化 APK 558658 B，SHA-256 `63ed17c3d78fa84e42efff579fcc8e19f34cb35cc1a0cbcad2445b6d1104cc7f`。Web 渠道 `local`，隔离运行时 `.dev` 为开发渠道，11 份 Web 资源及内置脚本/解码器核验通过。
- **范围**：唯一业务变更为 `AdBlock` 共享私有、不可修改的完整内置域名索引，策略更新只创建自定义/白名单小集合；已规范域名不分配临时字符串。仍完整解析/校验 105341 条规则，匹配、主文档豁免、精确白名单和站点暂停语义不变，首次请求前已就绪。无异步资料读取、加密/保存格式、代理/DNS、硬件加速或媒体策略变更。
- **同口径对照**：旧构建 `20270101T104030Z-b94bfe98bef8-bbcedab9f4fd` 先完整 8/8 并封存，再改业务；新构建另全新安装 8/8。同一平板/仪器化 APK/测试源码，各两轮，每轮造数后两次不采样冷启和一次采样冷启。10000/2000/5000/500/12 完整公开摘要、顺序/访问次数、真实 Keystore 及懒加载均保持。回执 `.workbuddy/android-startup-profile-{baseline-20270101-v2,optimized-20270101}/acceptance.json`。
- **实际启动而非热重放**：测试 APK 每隔至少 20 ms 采集实际 `onCreate` 主线程代码位置、采样时点及抓栈开销，不采局部值/参数、不在业务加探针。`AdBlock.defaults` 样本出现次数旧 `147/370`、`150/374`，新 `91/344`、`88/342`；不能乘间隔换算精确阶段耗时。四次不采样大库冷启 Activity 墙钟 `7572.048–7744.342 → 6980.635–7160.865 ms`，线程 CPU `6695.265–6839.927 → 5437.709–5673.262 ms`，可信界面就绪 `8647.929–8816.957 → 8085.458–8224.414 ms`。不混入两个造数或两个采样启动，不等同物理出光、冷盘 IO 或网站加载速度。
- **当前构建回归**：`errors` 6/6，冷启 PID `21163/21385`，13 图；`page-performance` 6/6，两轮各 30 次原生局部输入，绘制回调 P95 `57.487/55.856 ms`，最大 `148.944/56.620 ms`。2400 条长页、宽/632/390 DIP、像素/动画/滚动及四次冷启 PID `22486/22809/23362/23623` 通过，8 图。两套独立回执 `.workbuddy/android-startup-profile-{errors,pages}-20270101/acceptance.json`，21 图已按原比例复核；不把回归读数当作输入提速或长期预算证据。
- **自动化与归档**：Node 482/482；Debug/Release JVM `--rerun` 各 219/219（31 类，无失败/错误/跳过），新增四项全规则/旧实现对照/索引与快照隔离回归，旧实现另先通过 Debug 219/219。构建、同步、发布输入、许可、23 组对比度通过。`release/android-startup-profile-20270101/audit.json` 逐项核验 193 文件，含两版开发包、同一测试包、28 阶段日志、18 份原始测量、21 图及三套 JVM XML；设备目录另存 `evidence-audit.json`。首轮基线末次栈格式校验未接纳 Kotlin 的 `-` 类名，修正夹具后从头完整 `v2`；原失败证据保留，不拼接。
- **隔离与剩余**：核对正式 APK、原正式测试包及旋转/输入法/休眠/默认浏览器不变，按归属/哈希只清理本次两个空白测试包；无日用资料读取、电脑 GUI、全局输入、剪贴板或外网。Windows ASAR 仍 `06aa95a69a1c6b0e9cd8f8f8af2a43d866d9dd9bac2ab5cb0b81409d89113a93`（§8.35），Android 日用仍 §8.27。大库冷启约 8.1–8.2 秒，主线程读取仍同步；下一步先落实就绪拒写/损坏锁定/代理启动保护及销毁归属，再评估后台迁移。UX-06、真实网站/输入法、长期内存/功耗、专用环境和正式签名/备份覆盖仍待完成。

### 8.40 启动读取隔离

2027-01-01（UTC+8），Android-only，仍为未发布 `0.8.4 / 16`。本阶段不制作正式签名候选、不安装日用 Android，按本机偏好不重装 Windows，不提交/推送/打标签或改 Release。执行台账见[升级方案 §6.19](ux-upgrade-plan.md#619-启动读取隔离)，复现见[测试手册 §2.1.19](testing.md#2119-启动资料后台并行)。

- **当前身份**：构建 `20270101T111354Z-e223e1efc64b-58e9b410484e`，源码 SHA-256 `e223e1efc64b86b12c765f6eb54e01571ea463b7912d6fdd6275470f9660ec0c`。开发 APK 34194373 B，SHA-256 `e92e5724b7b867a79ebf3bcbdbf8333170b95ec84f8b8123f0ed10f445616e50`；测试 APK 558658 B，SHA-256 `63ed17c3d78fa84e42efff579fcc8e19f34cb35cc1a0cbcad2445b6d1104cc7f`，与未改业务基线字节一致。11 份 Web 资源及内置脚本/解码器核验通过，版本不代表已发布。
- **读取和发布**：`LocalState` 读取独立集合及真实 Keystore 库，不持有 Activity、不写偏好、无后台 UI 回调；主线程与 WebView 能力/过滤规则初始化并行，仍等待全部完成再发布、创建桥/代理/网页。未就绪拒写、生命周期不落空资料，失败/中断/取消拒绝空成功，密码/翻译独立损坏锁定；原网页请求前路由保护不变。
- **旧/新对照完成**：先封存原构建 `20270101T104504Z-2364b5a62198-4151f44bc7a2` 的新跑 8/8，再改业务；新构建另新装 8/8。同一平板、相同仪器化 APK 和夹具；10000/2000/5000/500/12 完整哈希/顺序/访问次数、真实 Keystore 及懒加载保持。四个不采样冷启：主线程 CPU `5431.018–5733.215 → 1948.607–2194.826 ms`，初始化墙钟 `6972.474–7195.121 → 6944.961–7177.477 ms`，可信 UI `8034.390–8261.502 → 8018.301–8244.375 ms`；墙钟区间重叠，不能声称明显提速，采样显示 `loadState` 转为 `LocalState.await` 等待，不是等待消失。
- **自动化完成**：Node 484/484，Debug/Release JVM `--rerun` 各 227/227、32 类，失败/错误/跳过为 0；构建/同步/发布输入/许可/23 组对比度通过。
- **错误与网页回归**：同一开发 APK/测试 APK，`errors` 6/6，密码新增/CSV/删除、备份部分恢复、翻译失败重试及两次冷启通过，13 图；`page-performance` 6/6，两轮各 30 次所属 WebView 原生输入，到绘制回调 P50 `24.765/25.772 ms`、P95 `54.759/53.883 ms`、最大 `153.994/65.606 ms`。2400 条长页、宽/632/390 DIP、像素/动画/滚动及四次冷启通过，8 图。仅合成回归，不宣称物理输入、真实站点或长期提速。
- **基础矩阵与失败留存**：首轮第 12 项 `resume-verify` 没有确认到预期代理路由，原目录 `.workbuddy/android-startup-parallel-foundation-20270101` 保留；相同 APK/夹具/断言、无代码变更，全新 `v2` 从头完整 25/25，包含路由前零请求、精确恢复/重建/取消/故障、下载及系统选择框，5 图复核。首次失败原因仍未确定，重跑不等于修复，不据此批准日用覆盖。回执 `.workbuddy/android-startup-parallel-{errors,pages}-20270101/acceptance.json` 及 `.workbuddy/android-startup-parallel-foundation-20270101-v2/acceptance.json`。
- **归档与隔离**：`release/android-startup-parallel-20270101/audit.json` 逐项核验 210 文件，含旧/新开发包、同一测试包、53 个成功阶段与首轮 12 阶段日志、18 份测量、26 图、业务/测试源码和双变体 64 份 JVM XML。外层另比对正式 APK/原测试包的路径/摘要与旋转/输入法/默认浏览器等偏好，选择框临时旋转后恢复，开发包均按归属/哈希清理。Windows ASAR 仍为 §8.35 的 `06aa95a69a1c6b0e9cd8f8f8af2a43d866d9dd9bac2ab5cb0b81409d89113a93`；Android 日用保持 §8.27，无日用资料读取或覆盖，不将开发包验收当成已交付。完全异步首屏、偶发代理恢复诊断、物理输入、真实站点和长期预算未放行。

### 8.41 代理恢复就绪

2027-01-01（UTC+8），Android-only，版本仍为未发布 `0.8.4 / 16`。仅修复自有回环控制器在代理组尚未注册时返回 404 导致恢复过早失败，并增加固定码内存诊断；不放宽认证/坏响应、精确节点、取消、WebView 确认、DNS 或断线阻断，不改共用界面和资料格式。执行进度见[升级方案 §6.20](ux-upgrade-plan.md#620-代理恢复就绪)，复现见[测试手册 §2.1.20](testing.md#2120-代理启动就绪与诊断)。

- **最终隔离身份**：构建 `20270101T123210Z-dd4f300aa5ba-8e95948e514f`，源码摘要 `dd4f300aa5baf862c9d5e496f16c69815e21194b0c2cc650bc83d54631d63ecb`。开发 APK 34198105 B，SHA-256 `2be05732f29aa3c2eb96becc56ae23f5b559edd625e41c36bbbd03746a65dc74`；测试 APK 563746 B，SHA-256 `3a21ce2efd23f69d889fa21fd459f935da4d5810bc30a702f7eff010e4f76b72`。
- **确定对照与边界**：基线 `20270101T122714Z-d97f2fd1db32-ae2368382b6a` 和最终修复版使用相同测试 APK/源码，仅业务等待增加限定的 404 未就绪分支与注释。旧版受控短暂 404 在第二阶段失败，新版恢复；自然复现曾记录等待和非成功 HTTP 阶段，但没有具体状态码，不能反推第 6.19 节或所有历史失败均为 404。
- **当前构建验证**：就绪 13/13、重复恢复 20/20、基础 25/25、代理动作 4/4、错误 6/6，共 68 个新进程阶段；22 张截图复核。Node 490/490，Debug/Release JVM 各 232/232（33 类），失败/错误/跳过为 0；构建、同步、发布输入、许可及 23 组对比度通过。`release/android-proxy-recovery-20270101/audit.json` 绑定 APK、同包新旧对照、全部日志/截图/源码及双变体 JVM XML。
- **失败保留**：诊断版首轮驱动把预期 `NETWORK_FAILED` 子串误报整项失败，改为完整标记与运行身份并补回归；首次修复轮取消夹具误调用显式断开，系统网络恢复正确。修正为真正取消后，用同一最终测试 APK 重建旧/新对照并全新跑完五套件，不拼接结果或放宽路由断言；各失败目录保留。
- **阶段环境与交付**：只清理本次归属/哈希匹配的 `.dev` / `.dev.test`，正式 APK、既有正式测试包和系统偏好不变；Windows 安装 ASAR 保持 §8.35。隔离阶段没有日用资料访问、电脑 GUI、外网、正式签名候选或日用覆盖。用户随后授权的双端正式打包/备份覆盖须另记，不能将本节开发包验收等同安装完成。不推送、打 tag、改 Release 或版本号，完全异步首屏/长期预算/真实出口仍未放行。

### 8.42 双端授权覆盖交付

2027-01-01 完成双端覆盖，2027-01-02 收口复核与归档（UTC+8）。用户明确授权完成后覆盖本机和 Android。交付构建 `20270101T131923Z-dd4f300aa5ba-a6a61d899114`，源码摘要 `dd4f300aa5baf862c9d5e496f16c69815e21194b0c2cc650bc83d54631d63ecb`，仍为未发布 `0.8.4 / 16`，不改历史标签/Release。进度见[升级方案 §6.21](ux-upgrade-plan.md#621-双端覆盖交付)，验收边界见[测试手册 §2.1.21](testing.md#2121-双端覆盖交付核验)。

- **Windows 产物**：完整安装器 `release/windows-RLOe4v/Mica-0.8.4-Windows-x64-Setup.exe`，143043794 B，SHA-256 `42cf19e775bf9e62a04593118088d5b5a371a8d025e9885e6202f1e061fe8a3e`；ASAR `cf0f5564e56712b3694ffd0f69877053bf3ea08f9ec6cd8c2aa31c0cc7bed95d`。当前/目录清单、构建身份与真实文件核对通过；Windows 仍无代码签名。
- **Windows 已覆盖**：先完整复制并校验 5704 个资料文件到 `%LOCALAPPDATA%\Mica-Backups\Windows-page-performance-20270101-7b2e225d8e8a4b41a67b2d788b4970e9`，拒绝链接且仅当前用户有访问权。已验完整 NSIS `/S /currentuser` 返回 0，96 个程序文件逐一匹配，首次启动前资料不变。解包/安装版分别五套离线回归：网页与多标签、收藏恢复、密码本动作、代理动作和全屏；66 张合成截图复核。全部 GUI 在私有 Win32 桌面 `Default → Default`，不发送全局输入或使用剪贴板/日用 profile/外网。安装版回归后再次核对资料不变，回执 `.workbuddy/recovery-delivery-windows-installed-20270101.json`，应用保持关闭；未强杀、卸载、清数据、手改 ASAR 或执行日用机一次性审计。
- **Android 正式签名产物**：`release/android-recovery-delivery-20270101/Mica-0.8.4-Android-arm64.apk`，25324746 B，SHA-256 `3939fc92cbee17e3d178235435e5d6111438ae82abc784df457ae533d3fe60c4`；既有证书 `eef8a7ea6e4d7f3077bf54afc5bc56072598fee340121ba0f4609107405182ff`，v2/v3、非调试、11 份 Web 资源及内置脚本/解码器核验通过。Debug APK `ffa31b1bc44f5ae89875bc4aaa3399491dd52be86f2ec8e0199451ca04c2dbb6`，测试 APK `3a21ce2efd23f69d889fa21fd459f935da4d5810bc30a702f7eff010e4f76b72`。日用安装包摘要已与该签名产物一致，不只检查版本号。
- **当前构建独立验证**：Node 490/490，Debug/Release JVM 各实际执行 232/232（33 类），发布输入/许可/23 组对比度通过。平板交付构建就绪 13/13、重复恢复 20/20、基础 25/25、代理动作 4/4、错误 6/6，共 68/68，22 图复核。前两套在 `.workbuddy/android-proxy-recovery-delivery-v2-20270101-*`，后三套在 `.workbuddy/android-proxy-recovery-delivery-v3-20270101-*`；各自有完整同构建/源码/APK/阶段日志摘要和独立进程回执，不复用 §8.41 的旧构建通过数。
- **中断和恢复**：首次交付尝试在显式断开成功后设备命令中止；第二轮基础只到第 20 阶段即用户中断，无完整回执，两者原目录保留，不拼为通过或补写应用根因。2027-01-01 23:27 检查 USB `unauthorized`，23:31 检查恢复授权，未绕过确认；逐一核对安装归属/哈希并清理本次测试包，在新目录完整重跑后三套。隔离阶段日用包、原测试包及系统偏好不变。备份导航首次等待设置分组失败，尚未输入口令或安装，限定白名单 UI 检查后从关闭的设置页重试成功；失败元数据保留。
- **Android 已备份覆盖**：先在 `%LOCALAPPDATA%\Mica-Backups\Android-recovery-patch-20270101-b001168152c14567b57919ab88da710b` 建当前用户私有目录及 DPAPI 保护的随机口令；真实系统保存框导出覆盖前七类加密备份 1908 B，本机解密/结构/数量/摘要核验后才 `adb install -r`。原证书覆盖成功，UID `10309`、首次安装 `2026-12-24 14:29:54` 保留；不卸载、清资料或向日用包部署造数夹具。首次手动改资料前冷启 PID `8662/9414`，均为 `COLD`、26 标签，收藏/足迹/搜索标题顺序核对通过，每次仅活动网页正常新增一次访问。
- **Android 覆盖后比较**：再导出七类加密备份 1908 B；收藏、搜索、密码、脚本、界面及首页设置精确相等，历史数量/标题/网址/顺序和其他行不变，仅最新行时间前进、访问累计 +2。关于页构建/源码/包名/本地渠道一致；默认浏览器、旋转/输入法/休眠等偏好和原正式测试包不变。只移除两份本次设备暂存文件，本机前后备份、DPAPI 文件和私有验收记录保留；这不是 Cookie、完整会话或私人代理配置的全量备份，不输出备份正文或口令。
- **最终封存与边界**：2027-01-02 再核对 Windows 5704 个资料文件和 96 个程序文件，均匹配备份/候选，应用保持关闭；回执 `.workbuddy/recovery-delivery-windows-installed-final-20270102.json`。`release/android-recovery-delivery-20270101/audit.json` 封存同构建双端产物、68 阶段及 Windows 回执、22/66 图、两套 JVM XML、文档/核验器及失败中断记录的逐文件摘要；目录按构建日命名，不收录私有备份/口令。没有私人订阅访问或真实远端出口测试，未动当前电脑输入桌面；完全异步首屏、长期内存/功耗及其余专用环境验收仍待办，不将 UX-06 或整批方案标记完成。

### 8.43 公开前依赖门禁与候选保留

2027-01-02（UTC+8）。用户要求提交 GitHub 并发布新版本。已推送 `main` 与候选附注标签 `v0.8.4`（`1dfab16`），尚未公开该候选 Release，也未变更 `v0.8.2` 的标签或资产。

- 干净 CI 首先发现并行 Node 测试缺少宿主订阅解码器，以及代理生命周期夹具依赖本机残留内核文件；在主线补齐解码器前置构建，单测模拟内核存在性并补测缺少内核时保持阻断。未改写已经推送的候选标签。
- CI 单测通过后，生产依赖审计报告 `csv-parse <7.0.2` 的 `GHSA-8cw4-87c7-c6xx` 中危告警，本机 `npm audit --omit=dev --registry=https://registry.npmjs.org` 复核一致。没有忽略公告、降低审计等级或关闭门禁。
- 原 `0.8.4 / 16` stable 候选构建 `20270101T162437Z-dd4f300aa5ba-d42aab07770b` 的 Windows 解包/安装各六套后台验收、平板独立 `.dev` 68 阶段及签名包覆盖/两次冷启动分别留存，只证明该候选，不替代后续包的独立验收。电脑 GUI 均在私有 Win32 桌面，日用资料先备份后覆盖。
- 随后制作 `0.8.5 / 17` 候选并保留标签；依赖审计通过，打包自测因旧界面断言停止公开。后续不移动标签，转入 `0.8.6 / 18`。正式公开状态及精确资产以最终 Release 和 `verification.json` 为准。

### 8.44 最终候选自测修复

2027-01-02（UTC+8）。`0.8.6 / 18` 发布批次保留两个未公开候选标签，不降低 CI 门禁。隐私/媒体内置自测改为核对固定错误码、逐类恢复回执与当前下载筛选/确认后取消选择行为；稳定渠道和原生超时夹具同步更新。源代码窗口确实加载但原生窗口隐藏的受控复现单列保留，增加常规显示未生效时的非激活显示兜底，并补三项单测核对正常显示、兜底及过期归属拒绝显示。

- [x] 源码隐私、功能与媒体自测分别通过，保留此前失败目录，不把它们拼成打包验收。
- [x] 最终稳定双端重建、完整打包自测、后台桌面六套回归与真机 68 阶段。
- [x] 新备份后的 Windows 完整覆盖、平板持久签名覆盖和两次冷启动资料核对。
- [x] 最终标签 CI、15 项公开资产及摘要核验、公开后 latest 和旧版资产核对。

最终构建 `20270101T172708Z-e3da3defe575-1478107d3887`，源码输入摘要 `e3da3defe5752de0a1007a477d22913b017151cc7b2dda11d84cc14d26caf4cc`，附注标签指向 `f7179da39375225fe5e4ea7ee04ae31ba969c493`。Node 495/495、Debug/Release JVM 各 232/232（33 类、无失败/错误/跳过），生产依赖审计 0 告警，许可与 23 组对比度通过。解包隐私/功能/媒体三项内置自测同次运行通过；解包和安装版各六套后台桌面回归通过，输入桌面均为 `Default → Default`。源码 CI、主线完整发布演练及最终标签 CI 均通过；一次性安装器审计只在云端执行。

Windows 完整 NSIS 覆盖返回 0，96 个运行时文件匹配候选；首次启动前及六套安装后隔离回归后，5705 个个人资料文件均匹配新建私有备份，应用留在关闭状态。Android 五套隔离测试 13+20+25+4+6=68 阶段通过；基础套件另补一轮完整 25 阶段，外层增加 APK/原测试包及全部系统偏好前后校验，不用旧回执的缺失字段冒充通过。正式原证书包从 0.8.4/16 覆盖至 0.8.6/18，v2/v3、非调试；安装前后七类加密导出各 1908 B、均可解密，26 标签及资料顺序保留，两次冷启只各新增一次恢复网页访问。备份不包含 Cookie、完整会话或私人代理设置；本地私有备份保留，设备临时副本已清理。

2027-01-02 02:09:39（UTC+8）[正式公开 v0.8.6](https://github.com/smcloudcat/mica/releases/tag/v0.8.6)，15 项资产名称、大小和远端 SHA-256 全部匹配，公开后再次确认 latest，旧 `v0.8.2` 发布时刻及 15 项资产身份/摘要未变。公开核验为 Release 的 `verification.json`；本地回执 `.workbuddy/release-086-{windows-delivery-20270102,published,assets,ci}.json`，原失败日志保留。上传曾因 HTTP/2 流错误停止，改用仅上传端点的 HTTP/1.1 后续传，未关闭摘要或 CI 门禁；未公开候选标签不移动。

后续新增需求单列：下载点击即时反馈、进度与完成/失败提醒；完全异步安全首屏；真实复杂站点；长期内存和功耗观测。不将短时回归记为长期测试，也不提前标记完成。

## 9. 常见环境故障与排查（0.8.2 实操踩坑）

1. **Git 代理握手失败（`schannel: failed to receive handshake`）**：
   - 现象：本机 Clash 进程仍在监听 `127.0.0.1:7897`，但通过 `curl -x http://127.0.0.1:7897 https://github.com` 返回 `000`，`git push` 走代理报 schannel 握手失败。
   - 处理：先用 `curl -sS -o /dev/null -w "%{http_code}" https://github.com` 测试**直连**是否可达（0.8.2 发布时直连 github.com 与 api.github.com 均正常）。git 临时直连推送（不修改全局配置）：
     `git -c http.proxy= -c https.proxy= push origin main vX.Y.Z`。脚本里的 API 调用也应「先直连、失败后按白名单回退代理」，并设置显式超时。
2. **GitHub 未认证 REST API 限流（HTTP 403，60 次/小时/IP）**：
   - 发布脚本、安装版 `--smoke-test` 的 `getUpdate()` 都可能触发。
   - 读取 403 响应头 `x-ratelimit-remaining` 与 `x-ratelimit-reset`（epoch 秒），**用命令查询当前时间与剩余秒数**（如 `date +%s` 后计算差值，不要心算 epoch 对应时刻），到重置后再重试。
3. **大文件上传慢或超时（preview-bundle 300+ MB）**：
   - 直连 GitHub 上传 355 MB bundle 在 0.8.2 实操耗时约 10 分钟。上传脚本必须为 `requests`/HTTP 客户端设置长 `read` 超时（≥ 1200 s），单次失败不要新建多个同名资产；若中途失败，先列资产确认是否已部分创建同名资产并清理后再传。大 bundle 放到最后上传，避免阻塞前面小资产核对。
4. **PowerShell 与 Bash 环境隔离**：
   - 运行 Electron 前清理 `ELECTRON_RUN_AS_NODE` 与 `NODE_OPTIONS`（见 [testing.md](testing.md) 第 2.2 节）。
   - 不要从 Bash 里嵌套调用 `powershell.exe`（本机安全策略可能拦截）；直接用 PowerShell 工具执行 PowerShell 脚本。
   - Bash 多行 heredoc 内含单引号或复杂正则时容易报 `unexpected EOF while looking for matching '`；把 Python 脚本写到临时 `.py` 文件再用 `python <file>` 执行。
5. **NSIS 覆盖安装报「文件被占用」**：
   - 错误码 `32` 为共享冲突、`5` 为权限或只读属性。先正常退出 Mica 并检查是否有资源管理器窗口或终端 cwd 停在安装目录/`win-unpacked` 内（资源管理器预览窗格也会锁文件），再重试；不要用脚本强杀所有同名进程后手动删目录。
6. **`release/` 根目录堆积历史同名文件**：
   - `release/` 被 `.gitignore` 忽略且从不自动清理，里面同时存在 0.1.0 到当前版本的各种残留。实测 `release/SHA256SUMS-preview.txt` 就是 0.1.0 留下的 294 字节旧文件，而 0.8.2 真正上传的是 1,112 字节的 `release/Mica-0.8.2-preview/SHA256SUMS.txt`。
   - 规则：**上传与核对脚本一律按显式路径映射读取文件**（例如 `SHA256SUMS-preview.txt` 映射到 `release/Mica-<v>-preview/SHA256SUMS.txt`），或在干净的独立 staging 目录生成全部待上传文件后只从该 staging 目录上传，绝不凭文件名去 `release/` 根目录 glob 查找。
