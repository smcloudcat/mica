# 测试与性能验收手册

本文汇总本地开发、提交前自检、Windows 打包验收、Android 真机仪器化测试与性能基线的标准跑法及踩坑记录。所有离线自动化测试都不应访问外网或触碰用户的真实浏览器配置目录。

## 1. 提交前静态与单元门禁

在仓库根目录执行（Node.js 22+）：

```bash
npm ci                 # 首次或 package-lock 变化后
npm run build          # tsc --noEmit 严格类型检查 + vite build
npm test               # node --test tests/*.test.cjs（含 tests/docs.test.cjs 文档与协议一致性）
npm run check:release  # 校验 package.json / Android versionName / versionCode / .dev 后缀 / tag 一致性
npm run check:contrast # 浅色与深色 23 对文字/底色组合对比度检查
npm run check:legal    # 核对依赖许可证文本与 THIRD_PARTY_NOTICES.md（会同步复制 electron LICENSE 到 resources/licenses/）
```

可选补充检查：

```bash
# 界面预览无障碍静态审计（脚本静态约束在 tests/a11y.test.cjs 已跑；此命令审计预览页面）
node scripts/a11y-audit.cjs
# 地址栏联想基准（0.8.1 P5 起支持 A/B 对比）
npm run bench:suggest
```

CI `Mica source checks`（`.github/workflows/check.yml`）在每次 push 到 `main` 或 PR 时运行：`npm ci --ignore-scripts`、`npm test`、`npm audit --omit=dev --registry=https://registry.npmjs.org`、`npm run check:release`、`npm run build`。因此 `tests/docs.test.cjs` 的失败会直接阻断 CI。其中 `tests/midnight.test.cjs` 用持久 Hook 宿主与 `vm` 假时钟覆盖历史跨午夜定时刷新、后台回前台校正与卸载清理、三种空态一次重置找回，以及紧凑头部 CSS 的作用域与触控高度守卫。

## 2. Windows 原生自动化

### 2.1 开发目录直接启动（推荐用 `launch-desktop.cjs`）

`npm run test:desktop` 等价于 `npm run build && node scripts/launch-desktop.cjs --smoke-test`。`scripts/launch-desktop.cjs` 会主动删除环境变量 `ELECTRON_RUN_AS_NODE` 和 `NODE_OPTIONS` 后再启动 `node_modules/electron/dist/electron.exe`。

四个离线/半离线测试模式：

| 命令 | 覆盖范围与隔离方式 | 关键通过标记 |
| --- | --- | --- |
| `npm run test:desktop`（`--smoke-test`） | 启动主窗口、创建/切换标签、检查 GitHub `/releases/latest` 更新元数据逻辑、验证重启恢复等。**注意：smoke 会真实请求 GitHub Releases API**（唯一非完全离线的模式）。 | `MICA_SMOKE_GITHUB_UPDATE_OK`、`MICA_SMOKE_OK`（含 `version=...`） |
| `npm run build && node scripts/launch-desktop.cjs --feature-test` | 拦截 `feature.mica.example` 本地响应（不访问 DNS/外网），验收开发者模式门禁、主题、用户脚本安装确认与 `@require`、预加载隔离世界等；使用独立临时配置目录。 | `MICA_FEATURES_OK`（以及子项 `MICA_..._OK`） |
| `npm run build && node scripts/launch-desktop.cjs --privacy-test` | 本地回环 HTTP 页面与独立临时配置，验收广告拦截、自定义域名/白名单、无痕会话隔离与关闭清理、无痕下禁止规则修改等。 | `MICA_PRIVACY_OK`（连同多个子项 `MICA_TAB_SEARCH_OK`、`MICA_WINDOWS_OVERLAY` 等，0.8.2 共 19 个 `MICA_*` OK 标记） |
| `npm run build && node scripts/launch-desktop.cjs --media-test` | 本地回环页面与临时下载目录、替换系统保存对话框：视频控制、下载、长截图/可见区域截图/PDF、自定义搜索模板与标签休眠。 | `MICA_MEDIA_OK` |

### 2.2 打包版（`win-unpacked/Mica.exe`）与安装版验收

`npm run dist:win`（内部执行 `scripts/build-windows.cjs`）每次在全新的 `release/windows-<随机后缀>/` 输出目录构建（从不清理或复用旧目录），并写出：

- `Mica-0.8.2-Windows-x64-Setup.exe`（及 `.sha256`）与 `win-unpacked/Mica.exe`；
- `build-manifest.json`（版本、`signed: false`、输出目录、SHA-256、对应 mihomo 源码哈希等）；
- `LICENSE-Mica.txt`、`LICENSE-mihomo.txt`、`NOTICE-mihomo.txt`、`THIRD_PARTY_NOTICES.md`、mihomo 对应源码 `mihomo-*-SOURCE.tar.gz` 与 `.sha256`。

对打包版与安装版测试时：

1. **环境变量陷阱（重要）**：在已设置 `ELECTRON_RUN_AS_NODE=1` 或带 `--require` 等注入参数的 `NODE_OPTIONS` 的终端（例如某些 IDE/MSYS 会话）里直接运行 `Mica.exe`，Electron 会把自己当成 Node 运行或以异常参数启动，表现为 `MICA_STARTUP_FAILED`。
   - 推荐在 PowerShell 中清理后再调用：
     ```powershell
     Remove-Item Env:ELECTRON_RUN_AS_NODE, Env:NODE_OPTIONS -ErrorAction SilentlyContinue
     & ".\release\windows-XXXX\win-unpacked\Mica.exe" --smoke-test
     ```
   - 或经 `scripts/launch-desktop.cjs` 的思路清理环境后启动。
2. **打包版四模式**：对 `win-unpacked/Mica.exe` 分别运行无参数（应正常启动，CI 验证后关闭）、`--smoke-test`、`--feature-test`、`--privacy-test`、`--media-test`，确认输出含对应 `version=0.8.2` 与全部 `OK` 标记且退出码为 0。
3. **安装版覆盖安装**：静默覆盖用 `Setup.exe /S`（非一键安装器但支持 NSIS `/S` 静默参数，退出码应为 0）；正常覆盖安装前先关闭正在运行的 Mica。覆盖安装器会预检目标目录文件占用（不强制按进程名杀进程），被占用时静默安装返回非零错误码。
   - 安装版默认配置目录不应出现测试残留；升级后核对注册表卸载项 DisplayName/DisplayVersion 与 `Mica.exe` FileVersion。
   - 安装版 `--smoke-test` 若报 `MICA_STARTUP_FAILED` 且堆栈指向更新请求：先看是否是 GitHub 未认证 API **60 次/小时/IP 限流（HTTP 403）**。读取 `x-ratelimit-reset` 响应头，用 `date -d @<epoch>`（或 PowerShell 时间转换）查看重置时刻，限流重置后重跑，不要靠改代码绕过。
4. **配置文件保留验证**：`package.json` 中 `nsis.deleteAppDataOnUninstall: false`，覆盖安装不删除 `userData`；验收时对比安装前后的 `browser.json`（`bookmarks` 条数）与 `session.json`（标签数）未丢失。
5. CI 工作流 `Mica release` 的 Windows job 还会运行 `scripts/test-windows-installer.ps1` 与无头/离屏模式下的 smoke、privacy、feature、media 测试（上传 `Mica-windows-x64` 与失败时 `Mica-windows-smoke-logs` artifacts）。

## 3. Android JVM 单元测试

不需要连接真机（测试源码在 `android/app/src/test/java/cn/czzu/mica/`，22 个测试类，覆盖 `BackupStore`/`BackupCommit`/`BrowserLibrary`/`CredentialVault`/`MicaDownloads`/`MicaProxy` 相关纯逻辑/`UserScripts`/`SafeHttp`/`SessionState` 等）：

`build.gradle` 使用 `testBuildType` 只注册**一种**测试变体（默认 `debug`；当本次 Gradle 调用包含 `testReleaseUnitTest` 或设置了 `MICA_ANDROID_TEST_BUILD_TYPE=release` 时切换为 `release`）。因此 **Debug 与 Release JVM 测试必须分两次单独调用**，不能把 `testDebugUnitTest` 与 `testReleaseUnitTest` 合并进同一条 Gradle 命令（合并后 `testBuildType` 变为 `release`，`testDebugUnitTest` 任务根本未注册，会直接报 `Task ... not found`）：

```powershell
# 推荐经 scripts/android-build.cjs（Windows 下调用 gradlew.bat 并加 --no-daemon，规避 MSYS shell 的环境块上限）
node scripts/android-build.cjs testDebugUnitTest
# Release JVM 见下方签名说明（有签名环境变量时直接跑；只想验证测试可加临时密钥库）
node scripts/android-build.cjs testReleaseUnitTest
```

注意事项（均经实测核对）：

- **Release JVM 的签名门禁**：`testReleaseUnitTest` 的依赖图包含 release 资源打包／签名校验任务，而 `build.gradle` 禁止未提供密钥时回退 debug 密钥，会抛 `Release signing is required`。CI/发布流水线使用正式密钥；本机只想验证 JVM 单元测试而不动用正式签名身份时，可在临时目录用 JDK `keytool` 生成一次性 PKCS12 测试密钥库，仅在单条命令的进程环境中设置 `MICA_KEYSTORE_PATH`、`MICA_KEYSTORE_PASSWORD`、`MICA_KEY_ALIAS`、`MICA_KEY_PASSWORD` 四个变量，跑完后立即清除环境变量并删除临时目录。绝不要对已有正式签名目录运行 `scripts/android-release.ps1 -Initialize`。
- **确认测试真实执行**：若仅看到 `24 up-to-date` 且 `test-results/<task>/` 下 XML 时间戳未更新，说明命中了 Gradle 缓存；需要当次时间戳证据时给测试任务加 `--rerun`（如 `node scripts/android-build.cjs testReleaseUnitTest --rerun`）。
- **Windows / MSYS 环境块过大**：在环境变量很多的 Git Bash 会话里直接执行 `./gradlew`（shell 包装脚本用 `xargs` 拼装命令）可能出现 `xargs: environment is too large for exec` 并导致参数拼装或执行失败，**不是无害提示**。在 Windows 上请改用 `node scripts/android-build.cjs ...` 或在 PowerShell 中调用 `.\gradlew.bat ...`。

0.8.2 发布验收时 Debug 与 Release JVM 各 **143/143** 通过；随后的历史跨午夜与首屏紧凑修复批次中，两者均用 `--rerun` 重跑确认为 **143/143**（退出码 0、失败与错误均为 0）。CI 的 Android job 运行 `scripts/android-build.cjs testDebugUnitTest assembleDebug`。

## 4. Android 真机仪器化测试

测试入口：`cn.czzu.mica.test`（即被测包 `.test`）中的 `cn.czzu.mica.MicaInstrumentation`（`android/app/build.gradle` 的 `testInstrumentationRunner`）。被测调试包 applicationId 为 `cn.czzu.mica.dev`（版本 `0.8.2-dev`，`versionNameSuffix '-dev'`），instrumentation 包为 `cn.czzu.mica.dev.test`。

### 4.1 构建、安装与通用调用方式

```bash
# 同步 Web 资源 + 构建调试包、测试包并跑 JVM 测试
npm run build && npm run android:sync
cd android && ./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest --no-daemon
# 安装（或先 adb uninstall cn.czzu.mica.dev 清理旧状态后全新安装）
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

通用运行模板（在仓库根目录执行，把 `<modeArg>` 换成下表参数）：

```bash
# 若设备锁屏，先唤醒并收起键盘/通知栏，确保 Activity 在前台
adb shell input keyevent 224
adb shell wm dismiss-keyguard
adb shell cmd statusbar collapse
adb shell am force-stop cn.czzu.mica.dev
adb shell monkey -p cn.czzu.mica.dev -c android.intent.category.LAUNCHER 1
# 等待界面就绪后运行（-w 同步等待结果）
adb shell am instrument -w <modeArg> cn.czzu.mica.dev.test/cn.czzu.mica.MicaInstrumentation
```

### 4.2 测试分支与参数

各特殊分支**互斥**（`onCreate` 会 `require` 校验，不能同时传 `privacyTest=true` 和 `featureTest=true` 等）：

| 参数（`adb shell am instrument -w -e ...`） | 内容与通过标记 | 注意事项 |
| --- | --- | --- |
| 不传特殊参数（默认 smoke） | 基本壳、普通页导航、多标签互切、后台/进程与更新检查等；末尾输出 `MICA_DEVICE_SMOKE_OK`，失败输出 `MICA_DEVICE_SMOKE_FAILED`。 | `UPDATE_CURRENT_STABLE_OK` 表示稳定更新通道读取正常（`.dev` 包只匹配 `-dev-Android-arm64.apk` 资产，因此读到正式版 v0.8.2 时提示「正式版本…暂未提供…dev 开发安装包」属预期行为）。 |
| `-e shellTest true` | 0.8.0 外壳与面板交互（抽屉分组、底栏五键、平板侧栏/标签轨、标签筛选与整理、面板页头返回层级与吸顶等），通过标记 `MICA_ANDROID_SHELL_OK`。吸顶断言要求 `|stickyTop - toolbar.h| ≤ 2` 且在面板有溢出时滚动到接近底部（`maxScroll ≤ 4` 视为不可滚；`4 < maxScroll < 104` 时要求 `scrolled > maxScroll - 4`；`maxScroll ≥ 104` 时保持原 `scrolled > 100`），兼容设置首屏溢出仅 ~86 dp 的手机分辨率。 | 要求设备可正常显示与触控模拟，屏幕保持唤醒。 |
| `-e featureTest true` | 网页功能链路（视频/下载/保存、脚本、阅读等原生特性装置内验证），通过标记 `MICA_DEVICE_FEATURES_OK`，失败 `MICA_DEVICE_FEATURES_FAILED`（带失败步骤名）。 | 特征装置自带本地数据，结束后自清理测试站点数据；若中途失败可按其输出的测试 host 用 `cleanTestHosts` 清理。 |
| `-e privacyTest true` | 独立无痕隔离测试（临时无痕标签、独立 Cookie/站点存储、关闭后再开隔离、历史与会话排除、拦截与临时放行）。全部通过输出 `MICA_DEVICE_PRIVACY_OK`；若设备 WebView 不支持隔离输出 `MICA_PRIVACY_UNAVAILABLE`（只代表验证了「不支持时的拒绝」，**不算隔离测试通过**）。 | 请在可接受清空测试标签的测试环境运行；与 `featureTest`/`liveSubscription`/`upgradeStage` 等互斥。 |
| `-e perfTest true` | 0.8.1 起入库、0.8.2 扩充增量断言的真机性能冒烟（见第 5 节），全部通过输出 `MICA_ANDROID_PERF_OK` 与 `PERF_OK`，失败输出 `MICA_ANDROID_PERF_FAILED` / `PERF_FAILED`。 | 会生成接近满库的测试资料并在 `/sdcard/Download/` 导出测试备份文件，必须确认 `PERF_CLEANUP_OK`；跑完建议卸载 `.dev` 包恢复正式环境。 |
| `-e upgradeStage prepare` / `verify` / `cleanup` | 覆盖安装升级三段式验证（默认期望版本 `0.7.0`/`versionCode 9`，可用 `-e expectedVersion ... -e expectedVersionCode ...` 指定）。 | 用于验证「旧版写入数据 → 安装新版 → verify 数据保留 → cleanup」。签名连续性要求安装包与设备原包签名一致；公开升级验收也可直接用正式签名包覆盖安装并核对界面与 `dumpsys package`。 |
| `-e sessionStage <阶段>` / `-e migrationStage <阶段>` | 跨进程重启会话恢复、旧版本数据迁移的多阶段测试（具体阶段字符串与顺序以 `MicaInstrumentation.java` 中 `sessionStage`/`migrationStage` 分支为准）。 | 每个阶段之间由外部脚本杀进程/重启 App 后再次 `am instrument`。 |
| `-e summaryOnly true` / `-e auditOnly true` / `-e stopOnly true` / `-e cleanTestHosts true` / `-e dnsWebOnly true` | 只输出摘要、只审计当前状态、只停止测试活动、清理测试 host、只跑 DNS 网页链路。 | 均为独立互斥模式。 |
| `-e liveSubscription <订阅URL>` | 连接真实订阅的在线代理测试（输出 `MICA_DEVICE_LIVE_PROXY_OK` / `FAILED`）。 | 只有获得维护者明确提供的测试订阅时才运行；订阅内容会写入 `.dev` 包私有目录，测完卸载 `.dev` 清理。 |

`adb` 小技巧：
- 查看完整 instrumentation 输出：`adb shell am instrument -w ...` 的标准输出（落到本地 `.log` 后 grep `OK`、`FAIL`、`INSTRUMENTATION`）。
- 抓取界面层级用 `adb exec-out uiautomator dump /dev/tty` 或先 `uiautomator dump` 再 `adb exec-out cat ...`（避免 Windows 换行污染 XML）。`adb shell` 内通配符要加引号防本地 shell 提前展开。
- 若测完界面停在通知栏（`mCurrentFocus=NotificationShade`）：依次执行 `adb shell input keyevent 4`、`adb shell cmd statusbar collapse`，必要时 `adb shell input keyevent 224 && adb shell wm dismiss-keyguard && adb shell input swipe 540 1700 540 400 200` 恢复前台应用。

## 5. `perfTest` 与性能基线

### 5.1 `perfTest` 测量内容

在 `.dev` 包上依次执行（日志前缀均为 `PERF_`）：

1. 构造满库测试数据并导入（2000 收藏／5000 历史／500 搜索词量级），记录导入总耗时与**主线程最大停顿 `mainLagMaxMs`**（`PERF_BACKUP_IMPORT_OK`）。
2. 幂等重导同一数据，验证去重与停顿（`PERF_REIMPORT_OK`）。
3. 大备份导出、系统文件选择器/预览链路（`PERF_EXPORT_OK`、`PERF_PICK_PREVIEW_OK`，含 `saveMs`、预览耗时；这些走真实系统后台 IO，受闪存与系统负载波动影响）。
4. 显式完整快照耗时（`PERF_SNAPSHOT_OK ms=...`）。
5. 界面模拟输入延迟（`PERF_TYPING_OK`，输出 P50/P95 等）。
6. 连续打开 40 个标签再关闭（`PERF_TABS_OPEN_OK` / `PERF_TABS_CLOSE_OK`）。0.8.2 起 instrumentation 会先注入 `mica.onEvent` 监听统计推送中三大数组是否携带，并断言 `fullPushes == 0 && deltaPushes > 0`（输出形如 `deltaPushes=9 fullPushes=0`），再执行清理断言 `PERF_CLEANUP_OK durable=true`，并记录内存峰值（`PERF_MEM_AFTER_*`）与 CPU 信息（`PERF_DEVICE_CPU`）。

### 5.2 实测参考（联想平板 TB371FC / Android 14，设备号 `HA1XXATJ`，满库 2000/5000/500）

| 指标 | 0.8.1 基线 | 0.8.2 优化后（两轮） | 说明 |
| --- | --- | --- | --- |
| 满库导入 `mainLagMaxMs` | 704 ms | 4 ms / 3 ms | 导入总耗时约 7.2–8.0 s（后台加密/IO 为主，不要求压到 1 s 内） |
| 幂等重导 `mainLagMaxMs` | 182 ms | 3 ms / 1 ms | 同上 |
| 连开 40 标签 `mainLagMaxMs` | 210 ms | 18 ms / 9 ms | 开标签总耗时 `openMs` 1650 → 1453 / 1028 ms |
| 开 40 标签期间快照推送 | 每次全量 | `deltaPushes=9 fullPushes=0` | 推送不再携带未变化的三大数组 |
| 显式 `invoke("snapshot")` | 346.5 ms | 340.8 / 344.8 ms | 必须保持全量，略慢/持平属正常 |
| 界面输入 P50 / P95 | 7.40 / 13.10 ms | 6.90–7.10 / 13.40 ms | 保持稳定 |
| 关闭标签 `closeMs` | 1183 ms | 639 / 1371 ms | 包含 WebView 销毁与系统调度，波动较大 |
| 导出 saveMs / 预览 | 秒级 | 约 8–10 s | 真实后台线程执行，受系统闪存/SAF 波动影响 |

### 5.3 复现与排错注意事项

- **先用正确报文格式测**：改桥时若误把 `send()` 改为内联 JS 对象字面量，会看到 `PERF_SNAPSHOT_OK` 飙到 600+ ms、开关标签 4–5 s 的**假回归**（0.8.2 开发期 perf5/perf6 日志即此情况），此时应恢复双重 `toJson` 字符串格式再对比，不要把假回归当成「增量快照无效」。详见 [bridge-protocol.md](bridge-protocol.md) 第 3.2 节。
- **增量推送改了 `history` 更新方式**：`onReceivedTitle` 更新历史行标题必须整行替换（新 Map 替换 `history` 中对应行与各 `Tab.lastVisit` 引用）并 `historyRevision++`，不要 `row.put(...)` 原地改，否则 `sender` 线程 Gson 序列化时会读到并发修改的数据。
- 跑分前关闭无关后台重负载应用，保持屏幕常亮与同一电源/电量状态；对比实验至少跑两轮取区间，不要拿单次 1 ms 与单次 9 ms 的差异下结论。
- 测后清理：确认日志有 `PERF_CLEANUP_OK durable=true`；若中断导致残留，手动执行 `adb shell "rm -f /sdcard/Download/Mica-backup-*.json"`，并在交付前卸载 `.dev` 与 `.dev.test`（正式包 `cn.czzu.mica` 的数据不会被测试包触碰，因为 applicationId 隔离）。

## 6. 人工补测清单（自动化覆盖不到的部分）

每次正式版发布或改动对应模块后，应在真机/真机系统上至少人工确认：

- 平板宽屏常驻侧栏在弹出软键盘、标签搜索无匹配结果时，空态与「资料」分组不重叠且可滚动（0.8.2 修复项）；字体放大（如系统字体 130%）、分屏多窗口、横竖屏旋转后底栏/侧栏不遮挡。
- 手势与输入法：第三方输入法候选栏、边缘滑动后退/前进、外接键盘鼠标（平板模式）焦点环与快捷键。
- 无障碍：系统读屏（TalkBack / Windows Narrator）开启后的焦点顺序与朗读——**目前自动化只覆盖静态未命名控件与命中区审计，读屏实测仍是遗留项**。
- Windows 系统缩放非 100% 时的鼠标实点、标题栏拖动与贴边布局——自动化缩放已做，实点/贴边仍列为人工补测项。
- 真实网络切换：代理节点断开重连、Wi-Fi/移动网络切换下自定义 DoH 失败回退（自动化已验证离线 DNS 回退，真实运营商网络断连为补充项）。
