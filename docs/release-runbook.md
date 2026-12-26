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

### 已发布版本与 `versionCode` 对照

| 标签 | `versionCode` | 发布提交 | 说明 |
| --- | --- | --- | --- |
| `v0.7.0` | 9 | `6c68fae` | 首个正式 tag 版本（2026-12-24） |
| `v0.7.1` | 10 | `363c2ec` | 2026-12-24 |
| `v0.8.0` | 12 | `6cb5ce6` | `versionCode 11` 曾被开发期 `0.7.2`（提交 `94afdde`）占用但未单独打 tag；0.7.2 的功能（密码本、加密备份 v2、搜索记录、Chrome 导入等）最终随 0.8.0 一起发布，README 中保留「0.7.2」功能小节标题即源于此 |
| `v0.8.1` | 13 | `6dbb76c` | 性能与可靠性批次（2026-12-26 凌晨公开） |
| `v0.8.2` | 14 | `c015d22` | 侧栏修复与快照增量/后台序列化（2026-12-26 公开，`releaseId 498075936`） |

`versionCode` 必须单调递增，即使跳号（如 10 → 12）也不能复用旧值。

## 2. 切版本检查清单（提交到 `main` 并打 tag）

需要同步修改的位置（0.8.2 实操核对过）：

1. `package.json`：`"version": "X.Y.Z"`。
   - 现状说明：`package-lock.json` 顶层的 `"version"` 字段历史上未随每次发版同步（0.8.2 时仍为 `"0.7.1"`），`npm run check:release` 也不检查它；为避免 lockfile 其他字段意外变动，0.8.1／0.8.2 沿用了不改 lockfile 的做法。若后续决定同步 lockfile，需单独用 `npm install --package-lock-only` 生成并审查 diff。
2. `android/app/build.gradle`：`versionCode <递增整数>`、`versionName 'X.Y.Z'`。
3. `src/App.tsx` 与 `src/bridge.ts`：初始/预览快照中的 `version: "X.Y.Z"`（界面预览与初始占位显示用，运行时真值来自原生 `BuildConfig.VERSION_NAME` 或桌面 `package.json`）。
4. `android/app/src/androidTest/java/cn/czzu/mica/MicaInstrumentation.java`：更新检查相关断言字符串（当前版本串 `X.Y.Z-dev`、期望发布 tag URL `.../releases/tag/vX.Y.Z`、注释里的「no matching dev asset on vX.Y.Z yet」）。注意 smoke 的更新断言依赖「当前最新稳定版恰好是目标 tag 且目标 tag 暂无对应 `-dev` 包」这一状态——在 tag 公开后断言文案需与新发布现实一致。
5. `README.md`：
   - 「Android」一节开发版版本号 `X.Y.Z-dev`；
   - 「Android 发布签名」一节 `X.Y.Z` 对应 `versionCode=N`；
   - 「Windows 安装包与发行版」一节已发布正式版列表加入 `vX.Y.Z`；
   - 新增当版本功能/修复章节（放在上一版本章节之前，保持倒序或现有编排一致）。
6. 运行 `npm run check:release` 确认输出 `RELEASE_INPUTS_OK {"version":"X.Y.Z","versionCode":N,...}`，并跑 `npm run build`、`npm test`、Android JVM 测试。
7. 提交规范沿用：`chore(release): bump Mica to X.Y.Z (versionCode N) and document ...`。
   - 分支与标签：0.8.1／0.8.2 流程为从功能提交切 `release/X.Y.Z`（或直接功能提交在 `main`）→ 版本提交 → 创建附注标签 `git tag -a vX.Y.Z -m "Mica X.Y.Z stable release"` → 推送标签与 `main`（并确保 `main` 与标签提交一致：0.8.2 是将 `release/0.8.2` 的版本提交合回 `main` 后 `main` 与 `origin/main` 均指向 `c015d22`）。**已推送的公开 tag 不要改写**；若标签消息笔误尚未触发正式流程，先确认没有已依赖它的构建再处理（0.8.2 在推送前重写过一次附注消息使其与 `v0.8.1` 风格一致）。

## 3. CI 工作流行为

### 3.1 `Mica source checks`（`.github/workflows/check.yml`）

- 触发：push 到 `main`、pull request。
- 步骤：Ubuntu 22 + Node 22，`npm ci --ignore-scripts` → `npm test` → `npm audit --omit=dev` → `npm run check:release` → `npm run build`。
- 版本号 bump 后 `check:release` 校验非 tag ref 时只要求 `package.json` 与 `versionName` 相等。

### 3.2 `Mica release`（`.github/workflows/release.yml`）

触发：`push` tags `v*.*.*` 或 `workflow_dispatch`（可勾选 `signed_android`）。

| Job | Runner 与条件 | 做什么 | 上传的 artifact / 产物 |
| --- | --- | --- | --- |
| `windows`（Windows x64 installer） | `windows-latest`，tag 或手动均跑 | `npm run check:release`、`npm run cores`（校验下载 mihomo 与精确源码）、`npm run dist:win`；运行 `scripts/test-windows-installer.ps1`（首装、文件占用拒绝覆盖、解除占用重试、同版覆盖、配置保留）；验证打包版启动 smoke、privacy、feature、media 离线测试 | workflow artifact `Mica-windows-x64`（安装器、win-unpacked zip/目录、manifest、校验和、mihomo 源码与许可）；失败时另传 `Mica-windows-smoke-logs` |
| `android`（Android arm64 development preview） | `ubuntu-latest`，tag 或手动均跑 | `check:release`、拉取校验内核、`assembleDebug` + JVM 测试；用 CI 临时 debug key 生成 `.dev` APK，staging 为 `Mica-<version>-dev-Android-arm64.apk` 并写 SHA-256 与 `SHA256SUMS-android.txt` | workflow artifact `Mica-android-arm64-dev` |
| `android-signed`（Android arm64 signed release preview） | `ubuntu-latest`，**仅** `workflow_dispatch && inputs.signed_android` | 使用 `android-release` environment 的 Secrets（`MICA_KEYSTORE_BASE64`、`MICA_KEYSTORE_PASSWORD`、`MICA_KEY_PASSWORD`、`MICA_KEY_ALIAS`）恢复持久签名身份，构建 release 并跑 `scripts/verify-android.cjs` 验签与证书指纹；staging 正式命名 APK 与对应源码/许可 | workflow artifact `Mica-android-arm64-signed`（**不会自动公开到 Release**） |
| `draft`（Create draft preview release） | `ubuntu-latest`，仅 tag 触发（`startsWith(github.ref, 'refs/tags/v')`），`needs: [windows, android]` | 下载 `Mica-windows-x64` 与 `Mica-android-arm64-dev`，`sha256sum --check` 校验安装器/开发包/mihomo 源码并核对 `build-manifest.json` 中安装器与源码 SHA-256；用 `softprops/action-gh-release@v2`（`draft: true`、`prerelease: true`、`fail_on_unmatched_files: true`、`generate_release_notes: true`、`files: release/*`）创建草稿 | 一个 `draft=true`、`prerelease=true` 的 Release，含 CI 产出的约 12 项文件（含 `.dev` 调试 APK，不是正式签名 APK） |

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

`verify-android.cjs` 独立检查 `applicationId == cn.czzu.mica`、`versionName`/`versionCode` 与项目一致、`debuggable=false`、APK v2/v3 签名有效，以及签名证书 SHA-256 等于 `resources/android-release-certificate.sha256`（当前公开证书 SHA-256 前缀 `eef8a7ea…`）。

将 `app-release.apk` 复制并命名为 `Mica-<version>-Android-arm64.apk`。`.dev` 包不得改名充当正式包。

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
   - **Windows 本机**：正常退出旧版 Mica → 备份或记录 `userData` 收藏数与 `session.json` 标签数 → 运行 `Mica-<v>-Windows-x64-Setup.exe /S`（退出码 0）→ 检查注册表 DisplayVersion 为 `X.Y.Z`、`Mica.exe` FileVersion 为 `X.Y.Z`、收藏与标签数保留 → 在已安装目录运行 `Mica.exe --smoke-test` 通过。
   - **Android 真机**：记录覆盖安装前 `adb shell dumpsys package cn.czzu.mica | grep -E "versionCode|versionName"` 与前台标签数/页面截图 → `adb install -r Mica-<v>-Android-arm64.apk`（必须 `Success`，若签名不一致会报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`）→ 复查 `versionCode`/`versionName` 与标签数、页面保留并截图。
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

- 真机卸载测试包：`adb uninstall cn.czzu.mica.dev`、`adb uninstall cn.czzu.mica.dev.test`（正式包 `cn.czzu.mica` 不动）。
- 删除测试导出备份：`adb shell "rm -f /sdcard/Download/Mica-backup-*.json"`（确认 `PERF_CLEANUP_OK` 后再执行，避免误删用户自己导出的同名备份——正式用户备份文件也叫 `Mica-backup-*.json`，**只有在测试设备/测试期间刚生成的备份才可这样清理**，日常用户机器禁用此通配删除）。
- 恢复测试期间改过的系统设置：系统字体缩放调回用户原值（如 1.0）、切回用户原默认输入法、关闭系统分屏/开发者 WebView 调试开关。
- 断开调试：`adb kill-server`。设备留在正式版 Mica 前台。
- 本机：确认 `git status -sb` 干净，`main` 与 `origin/main` 一致，`git tag -l vX.Y.Z` 与远端标签存在。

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
