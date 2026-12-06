# Mica 项目体检与升级方案

> 生成时间：2026-12-05
> 适用范围：Mica 1.1.0（`versionCode 1001000`）
> 本文档同时作为**施工台账**：每完成一项就在「进度台账」与对应章节打勾，并记录验证方式。

---

## 进度台账

| 编号 | 项目 | 状态 | 完成时间 | 验证方式 |
| --- | --- | --- | --- | --- |
| P0-1 | 标签页持久化（冷启动恢复） | ✅ 已完成 | 2026-12-05 | 模拟器：单标签 / 多标签杀进程后冷启动均恢复；无痕标签不入库 |
| P0-2 | GitHub Actions CI | ✅ 已完成 | 2026-12-05 | 首跑成功：单测 + 双 ABI Debug 构建 + 产物上传（[run 47528795769](https://github.com/smcloudcat/mica/actions/runs/47528795769)） |
| P0-3 | 单元测试骨架（6 项） | ✅ 已完成 | 2026-12-05 | `testDebugUnitTest` 40 用例全绿 |
| P0-4 | R8 混淆与资源压缩 | ✅ 已完成 | 2026-12-05 | arm64 包 31.4MB → 23.4MB（-25%）；release 包实机走通首页/多站点/菜单/设置；JS 桥接自检 4 项全绿 |
| P0-5 | 崩溃日志落盘与导出 | ✅ 已完成 | 2026-12-05 | 手动触发崩溃后 `files/crash/crash-*.txt` 落盘，设置页「崩溃日志」面板正确渲染 |
| P1-1 | MainActivity 解耦 | ✅ 已完成 | 2026-12-06 | 1529 → 921 行；标签/导航/面板/工具栏/代理/DNS/Intent/内核回调全部迁出，`BrowserHost` 由 `web/PageCallbacks` 承接 |
| P1-2 | 统一调度 AppExecutors | ✅ 已完成 | 2026-12-06 | 裸线程清零；区分「池化短任务 / 独立长驻线程 / 长任务 bulk」三类，源码护栏测试守住 |
| P1-3 | 异常吞噬治理 | ✅ 已完成 | 2026-12-06 | 85 处 `catch (... ignored)` 全部按 d/w/e 分级；新增 app/Logs；护栏测试防回潮 |
| P2-1 | 地址栏输入建议 | ✅ 已完成 | 2026-12-06 | 输入即出下拉：搜索行 + 历史/书签命中；点击跳转并收起键盘 |
| P2-2 | 阅读模式 | ✅ 已完成 | 2026-12-06 | 覆盖层提取正文（不重写 DOM，退出即还原）；字号 80–200%、三档配色、退出保留滚动位置 |
| P2-3 | 广告拦截升级（ABP 语法 / 白名单） | ✅ 已完成 | 2026-12-06 | ABP 子集规则引擎 + 内置快照 + 第三方在线更新 + 站点白名单 + 元素隐藏 |
| P2-4 | 精简版内核按需下载 | ✅ 已完成 | 2026-12-06 | exec 验证不通过 → 改双包：`-Plite` 出 2.7MB 精简包，应用内按需下载完整版覆盖安装（真机走通） |
| P2-5 | 自动检查更新 | ✅ 已完成 | 2026-12-06 | 冷启动延迟 9s、24h 一次、新版本发通知，点击直达更新面板 |
| P2-6 | 网页夜间完善（API 33+） | ✅ 已完成 | 2026-12-06 | 四档模式（跟随/总是/定时/关闭）+ 反色兜底 + 深色站自动跳过 |
| P3-1 | 插件权限模型 | ✅ 已完成 | 2026-12-06 | 权限声明 + 安装确认 + token 隔离；页面冒充写入被拒、插件写入落 `plg_<id>_*`；147 用例全绿 |
| P3-2 | 传输安全收口 | ✅ 已完成 | 2026-12-06 | 混合内容默认 `NEVER_ALLOW`；m.baidu.com 实测拦下 1 项；network security config 收口自有通道；136 用例全绿 |
| P3-3 | 无障碍 | ✅ 已完成 | 2026-12-06 | 9 个纯图标按钮有读屏名、自绘开关报告 Switch+checked；护栏抓到 3 处漏标后补齐；148 用例全绿 |
| P3-4 | i18n 真做 | ⚠️ 有保留项 | 2026-12-06 | 基础设施 + 外壳/菜单/错误页/设置面板/崩溃日志已资源化（169 键 × 中英）；1098 → 913 处，余下按面板批次搬；护栏钉死只降不升；159 用例全绿 |
| P3-5 | WebDAV 同步（可选） | ⬜ 未开始 | — | — |
| P3-6 | TUN 全局代理（可选，高风险） | ⬜ 未开始 | — | — |

图例：⬜ 未开始 · 🟨 进行中 · ✅ 已完成 · ⚠️ 有保留项

> **P0 / P1 / P2 三个阶段已全部完成（2026-12-06）**。下一阶段为 Phase 3，六项均未开始，且本章尚未展开写方案（只有台账里的名字）。

---

## 一、现状体检

### 1.1 规模与结构

| 项 | 数值 |
| --- | --- |
| Java 文件 | 59 个 / 13,959 行 |
| 最大文件 | `MainActivity.java` 1,459 行（约 90 个方法） |
| 技术栈 | Java 17、minSdk 29 / targetSdk 36、AGP 9.3.1 |
| UI 方案 | 全 Canvas 自绘（`res/` 共 13KB，`strings.xml` 仅 1 条） |
| 原生体积 | `libmihomo.so` arm64 62MB / x86_64 66MB |
| 单元测试 | 0 个 |
| CI | 无 |

模块划分：

```
web/      WebView 装配、滚动、广告拦截、证书
proxy/    mihomo 内核、订阅、测速、断流切换、规则分流
dns/      VpnService + DoH/UDP 本地 DNS
plugin/   插件引擎、.user.js 油猴解析、GM_* 垫片
devtools/ 控制台、网络记录、元素选取、NetProbe
ui/       自绘控件、磨砂面板、13 个 Sheet
update/   多源检查更新
```

### 1.2 已经做得好的

- 性能优化扎实：`Backdrop` 用 PixelCopy 缩略图取样、`AuroraView` 静态渐变 + 纯变换动画、`FrostPanel` 零分配绘制。面板展开 99th 从 750ms 降到 19ms。
- 代理完整度高：内核看门狗、测速挑优、断流自动切、订阅自动更新、规则分流。
- 发布链路规范：签名材料走 `keystore.properties` / 环境变量，示例文件齐全且不入库。

### 1.3 问题清单

#### P0 · 结构性

**① MainActivity 是上帝类**
1,459 行同时承担窗口与 Insets、顶栏底栏构建、标签管理、导航、Sheet 编排、8 个外部子系统协调（代理/DNS/插件/开发工具/更新/证书/下载/文件选择）、`BrowserHost` 回调实现、Intent 路由、生命周期。后果：任何改动都要重编译整个 Activity，`BrowserHost` 20 多个回调糊在一起，完全无法单测。

**② 零测试 + 零 CI**
发布靠真机手点。上一版「发现新版本」分支即因此漏测。版本比较、ABI 选包、订阅解析、油猴元数据解析、URL 归一化都是低成本可测的纯逻辑。

**③ 标签页完全没有持久化**
`Db` 只有 `history` / `bookmarks` 两张表，`VERSION = 1`，源码中无 `onSaveInstanceState` / `saveState` / `saveTabs`。进程被系统回收后所有标签、URL、前进后退栈全丢，冷启动回首页。

#### P1 · 质量债

| 问题 | 证据 |
| --- | --- |
| 静默吞异常 | 69 处 `catch (... ignored)` |
| 线程管理零散 | 37 处 `new Thread` / `Executors`，无统一调度与取消 |
| 无障碍为零 | 0 个 `contentDescription`；`IconView` 为纯 `View` + Path，TalkBack 读出空白 |
| i18n 形式化 | `resConfigs "zh","en"` 但 `strings.xml` 仅 `app_name`，文案硬编码中文 |
| 颜色分散 | 80 处 `0xFFxxxxxx` 散落在 20 多个文件 |

#### P2 · 安全与隐私

**① 传输安全偏松**
`MIXED_CONTENT_COMPATIBILITY_MODE` 允许 HTTPS 页面加载 HTTP 子资源，叠加全局 `usesCleartextTraffic="true"`。

**② 插件无权限模型**
插件 JS 以 `document-start` 注入页面上下文，可读写任意站点 DOM 与 `localStorage`；安装时无权限确认、无来源标记。

**③ 广告拦截误杀风险**
`AdBlocker` 为 60 个硬编码域名 + 路径子串规则，`/ads/`、`/track?`、`/banner/` 对整条 URL 做 `contains`，会误杀 `/downloads/`、`/trackback/` 一类正常路径；且无按站点开关。

#### P3 · 体积与分发

- 内核占包体 94%，不代理的用户也需下载 30MB。
- `minifyEnabled false`，未启用 R8、资源压缩、baseline profile。
- 双 ABI APK 手工构建上传，无 AAB、无自动发布。

---

## 二、升级方案

### Phase 0 · 工程基线（1–2 天）

| 编号 | 动作 | 落点 |
| --- | --- | --- |
| P0-1 | 标签页持久化 | `Db` 升 `VERSION 2` 增 `tabs` 表；`onCreate` 恢复、`onPause` 落盘 |
| P0-2 | GitHub Actions CI | push/PR 跑构建与单测；tag 触发自动 Release 上传双 ABI |
| P0-3 | 单元测试骨架 | `VersionCompare` / `AbiSelect` / `ClashParser` / `UserscriptMeta` / `UrlNormalize` / `AdBlockRule` |
| P0-4 | R8 + 资源压缩 | release 开 `minifyEnabled` + `shrinkResources`，keep 覆盖 `@JavascriptInterface` 与反射点 |
| P0-5 | 崩溃日志 | `CrashLog` 落文件，设置页可导出，不引第三方 SDK |

验收：杀掉进程重进标签原样恢复；CI 绿；测试全过；release 包能装能跑。

### Phase 1 · 架构解耦（3–5 天）

只搬不改逻辑，每步可独立验证：

| 新类 | 承接内容 | 目标行数 |
| --- | --- | --- |
| `ui/ChromeController` | 顶栏/底栏构建、地址栏显示、进度条、`setBarsHidden`、Insets | ~450 |
| `browser/TabManager` | 标签集合、增删选、`onRenderGone`、持久化对接 | ~350 |
| `browser/Navigator` | `loadUrl`/`reload`/`goBack`/`goForward`/`showHome`/URL 归一化 | ~200 |
| `browser/WebCallbackDispatcher` | `BrowserHost` 回调分发 | ~200 |
| `ui/SheetHost` | `showSheet`/`dismissSheet` 与各 Sheet 入口 | ~150 |
| `net/ProxyCoordinator` | 代理监听、内核看门狗、订阅自动更新 | ~200 |
| `net/DnsCoordinator` | DNS 服务启停与 VPN 授权回调 | ~120 |
| `app/IntentRouter` | `handleIntent`/`onNewIntent`/`onExternalScheme` | ~80 |

同时：`app/AppExecutors` 统一 io/single/main 并可取消；69 处 catch 分「可忽略 / 需记录」两类，后者走日志与开发模式控制台。

### Phase 2 · 用户可感功能（约 1 周）

| 优先级 | 功能 | 说明 |
| --- | --- | --- |
| ★★★ | 地址栏输入建议 | 历史 + 书签 + 搜索引擎候选下拉 |
| ★★★ | 阅读模式 | JS 抽正文 + 自绘排版，字号/夜间/离线收藏 |
| ★★★ | 广告拦截升级 | ABP 语法子集 + EasyList China 快照 + 在线更新 + 按站点白名单 |
| ★★☆ | 精简版内核按需下载 | 已验证：裸内核不可行（见 P2-4），落成「精简版包 + 应用内下载完整版」 |
| ★★☆ | 自动检查更新 | 冷启动延迟 24h 静默查询，多源回退已有，可关 |
| ★★☆ | 网页夜间完善 | 补齐 API 33+ `algorithmicDarkening` 路径，加跟随系统/强制/定时 |

### Phase 3 · 进阶（1–2 周，按需）

| 功能 | 要点 |
| --- | --- |
| 插件权限模型 | `manifest.json` 增 `permissions`，安装页权限确认，JS 侧拦截未声明 API |
| 传输安全收口 | mixed content 默认 BLOCK、按站点允许；network security config 白名单；HTTP 页面显式标记 |
| 无障碍 | `IconView` 支持 `contentDescription`，Sheet 焦点转移，TalkBack 走主流程 |
| i18n 真做 | 抽 300+ 条到 `strings.xml`，建 `values-en` |
| WebDAV 同步 | 书签/设置/插件开关同步，可选端到端加密 |
| TUN 全局代理 | 现有 `DnsVpnService` 扩为 per-app VPN + mihomo，风险最高，单独评估 |

---

## 三、施工记录

### P0-1 标签页持久化 ✅ 2026-12-05

**问题**：`Db` 只有 history / bookmarks 两张表，进程被回收后标签、URL、前进后退栈全丢。

**改动**
- `data/Db.java`：`VERSION` 1 → 2；新增 `tabs` 表（url / title / idx / ts）与 `TabRow`；`onUpgrade` 对 `oldV < 2` 建表；新增 `saveTabs` / `loadTabs` / `clearTabs`。写入用事务整表替换，避免残留已关闭标签；上限 30 个；**无痕标签直接跳过，不落盘**；异常改为 `Log.w("MicaDb", …)` 而不是静默吞掉。
- `MainActivity`：`onCreate` 先 `restoreTabs()`，没有再 `newTab()`；`restoreTabs()` 只重建 `BrowserTab` 元数据，当前页由 `selectTab` 延迟创建 WebView 后再 `loadUrl`（不预建 30 个 WebView）；`onPause` 落盘；`closeTab` / `closeAllTabs` 立即落盘；`tab_cur` 记录当前索引。
- `handleIntent(intent, openInNewTab)`：冷启动恢复了旧标签时，外部链接另开一页，不覆盖用户原页面。
- 当前标签是无痕页时，恢复回落到**无痕页之前的那个普通标签**（而不是第 1 个）。

**验证（模拟器 Medium_Phone_API_36，x86_64 debug）**
1. 打开 example.com → HOME → `am force-stop` → 重新启动：仍停在 example.com ✅
2. 新开标签并加载 baidu.com → 同上杀进程：恢复出 2 个标签，当前为 baidu.com ✅
3. 以无痕方式打开当前页 → 杀进程：只恢复 2 个普通标签，无痕页未出现 ✅
4. `adb install -r` 覆盖升级后数据仍在，恢复继续有效 ✅

**说明**：只持久化 URL 与标题，不持久化前进后退栈和滚动位置（后续可用 `WebView.saveState` 补）。无痕标签不进数据库，因此重启后不会残留访问痕迹。

### P0-3 单元测试骨架 ✅ 2026-12-05

**改动**
- `app/build.gradle`：`testImplementation 'junit:junit:4.13.2'`，`testOptions.unitTests.returnDefaultValues = true`。
- 本地离线仓库补入 `junit 4.13.2`、`hamcrest-core 1.3`、`hamcrest-parent 1.3`（`m2repo/`），保证 `--offline` 也能跑 `testDebugUnitTest`。
- 新增 6 个测试类共 **40 个用例**：

| 测试类 | 用例 | 覆盖点 |
| --- | --- | --- |
| `SearchEnginesTest` | 9 | 裸域名补 https、协议原样、关键词编码、网址识别、`pretty`/`host`/`origin` |
| `UserscriptMetaTest` | 6 | `//` 与块注释两种元数据写法、`@match`/`@run-at`/缺省值、`@include` 正则 |
| `PluginMatchTest` | 6 | glob 通配、子域、空模式、非 http 不注入 |
| `VersionCompareTest` | 7 | 数字序比较（1.10 > 1.9）、`v` 前缀、段数补零、预发布、脏数据 |
| `AdBlockerTest` | 6 | 广告域名与子域、相似域名不误拦、非 http 放行、端口 |
| `ClashParserTest` | 6 | block / flow 两种 YAML、分组名、通用配置、非法节点丢弃、空输入 |

**顺带修的真实缺陷**：`PluginManifest.includeToGlob` 没有还原正则里的 `\/`，导致 `@include /^https:\/\/a\.example\/.*/` 转出的 glob 永远匹配不上。已补 `replace("\\/", "/")`，并由 `include_正则转通配后可匹配` 用例守护。

**验证**：`./gradlew :app:testDebugUnitTest --offline` → `BUILD SUCCESSFUL`，40 用例 0 失败（6 个测试类耗时均 < 10ms）。

**保留项**：`UpdateChecker.abiSuffix()` 依赖 `Build.SUPPORTED_ABIS`，属 Android 运行时行为，未纳入 JVM 单测（后续可上 Robolectric）；`ClashParser.tryBase64` 依赖 `android.util.Base64`，Base64 订阅路径未覆盖。

### P0-2 GitHub Actions CI ✅ 2026-12-05

**改动**
- `.github/workflows/build.yml`：push / PR / 手动触发。JDK 21 + `gradle/actions/setup-gradle`；先跑 `testDebugUnitTest`（几十毫秒，失败就及早退出），再 `assembleDebug`；上传测试报告与 Debug APK 产物。带 `concurrency` 取消同分支旧任务。
- `.github/workflows/release.yml`：推 `v*` tag 或手动触发。`assembleRelease` 后逐包 `aapt2 dump badging` + `apksigner verify --print-certs` 校验版本号、native-code、签名指纹，再从 `releases/vX.Y.Z.md` 取发布说明，自动创建 Release 并上传双 ABI 包。签名材料走 `MICA_KEYSTORE_*` Secrets（base64 还原 `.jks`），缺失时 workflow 明确失败而不是产出未签名包。
- 依赖声明里 `m2repo` 只是本地离线镜像（已 gitignore），后面跟着 `google()` / `mavenCentral()`，CI 上直接走公网仓库。

**验证**：YAML 结构用 PyYAML 解析通过；AGP 9.3.1 在 Google Maven 可达（`curl` 200）。推上 `main` 后首次运行全绿：`单元测试` → `构建 Debug APK（双 ABI）` → `上传测试报告` → `上传 Debug APK`，产物 `mica-debug` 57.0 MB（两个 ABI 合计），全程约 3 分钟。

### P0-4 R8 + 资源压缩 ✅ 2026-12-05

**问题**：`minifyEnabled false`，R8 与资源压缩全未启用；`proguard-rules.pro` 里一行 `-keep class com.mica.browser.** { *; }` 等于把整个 App 排除在裁剪之外。

**改动**
- `app/build.gradle`：release 开 `minifyEnabled true` + `shrinkResources true`。
- `app/proguard-rules.pro`：删掉“全保留”规则，改为精准保留——四大组件（manifest 按类名引用）、`@JavascriptInterface` 方法（JS 字符串直接调用）、`PluginBridge` 整体、WebViewClient / WebChromeClient / ValueCallback 的实现方法（框架反射回调）、`SourceFile` + `LineNumberTable`（崩溃日志要能定位到 `DevSheet.java:470`）。

**效果（arm64）**

| 项 | 前 | 后 |
| --- | --- | --- |
| APK | 31.4 MB | **23.4 MB（-25%）** |
| classes.dex | 未裁剪 | 1.98 MB（单 dex） |
| 代码混淆 | 无 | `com.mica.browser.data.Db -> ce` 等 147 个类被重命名 |

**验证（模拟器 Medium_Phone_API_36，x86_64 release 包，签名走本地 keystore）**
1. 首页、`example.com`、`baidu.com`、`m.bilibili.com`、`w3schools.com` 均正常渲染，无白屏与错页 ✅
2. 菜单浮层、设置面板打开正常，文案无缺失、布局无错乱 ✅
3. **JS 桥接自检**：本地起 `http://10.0.2.2:18080/` 自检页，逐项调用桥接并回显——`typeof Mica === 'object'`、`Mica.url()` 返回当前地址、`Mica.title()` 返回页面标题、`Mica.store/load` 往返 `hello-42`，四项全绿 ✅
4. `mapping.txt` 里 `PluginBridge` 类名与 8 个 `@JavascriptInterface` 方法名均未被改写 ✅

**顺带修的真实缺陷**：`PluginBridge.url()` / `title()` 原本直接调 `WebView.getUrl()` / `getTitle()`，但 `@JavascriptInterface` 方法运行在 WebView 的 JavaBridge 线程，不是主线程——实测一律返回空串，插件拿不到当前地址。改为由主线程在 `onPageStarted` / `onPageFinished` / `onReceivedTitle` / `selectTab` 时写入 `DevTools` 的 `curUrl` / `curTitle` 缓存，桥接方法只读缓存；并加了来源校验，后台标签页迟到的回调不会覆盖当前页。

### P0-5 崩溃日志 ✅ 2026-12-05

**改动**
- 新增 `app/CrashLog.java`：`Thread.setDefaultUncaughtExceptionHandler` 捕获未处理异常，写 `files/crash/crash-yyyyMMdd-HHmmss.txt`（时间、版本、机型、系统版本、ABI、线程、完整堆栈），只保留最近 5 份，不引第三方 SDK、不上传。
- 新增 `MicaApp.java` 并在 manifest 注册（`android:name`），在 `Application.onCreate` 里安装 handler；handler 装好后转回系统默认 handler，保证系统崩溃对话框与 `logcat` 行为不变。
- 新增 `ui/sheets/CrashSheet.java`：设置页「关于 → 崩溃日志」打开，显示最近一次崩溃的时间、设备信息与堆栈（等宽字体、可滚动），底部「复制全部」/「清空日志」。
- `SettingsSheet`：关于分区新增「崩溃日志」行，副标题显示最近一次崩溃时间或“暂无记录”。
- `DevSheet` 工具页新增「制造一次崩溃」调试按钮，用于自测落盘链路（仅开发者模式可见）。

**验证**：点调试按钮 → 进程退出 → `run-as` 看到 `files/crash/crash-20261205-194432.txt`，内容含完整堆栈（`java.lang.RuntimeException: Mica 自测崩溃` + `DevSheet$ToolsTab$12(DevSheet.java:470)`）✅；重开应用进设置，该行副标题显示 `最近一次 12-05 19:44`，打开面板后信息区与两个按钮均完整显示、无裁切 ✅

**保留项**：崩溃日志不带 `logcat` 前后文（部分 native 崩溃只有 tombstone，Java 层抓不到）；用户主动“分享/导出到文件”暂未做，只有复制到剪贴板。

### P1-1 MainActivity 解耦 ✅ 完成 2026-12-06

**做了什么**（只搬不改逻辑，每步都编译 + 单测）

| 新类 | 承接内容 | 行数 |
| --- | --- | --- |
| `browser/TabManager` | 标签集合、currentIndex、增删选、关全、持久化、渲染进程崩溃兜底、`window.open` 新标签 | 223 |
| `browser/Navigator` | 地址加载（含 `mica://` 伪地址）、新标签打开、前进后退、刷新、回首页 | 105 |
| `ui/ChromeController` | 顶栏/底栏构建、地址胶囊与安全图标、刷新按钮、标签数、菜单入口、进度条、滚动收展、Insets 计算 | 450 |
| `ui/SheetHost` | 面板单例编排、dismiss 收口、菜单/设置/证书/崩溃/更新/书签/历史/下载/插件/代理/DNS/开发者入口 | 139 |
| `net/ProxyCoordinator` | 内核看门狗、断流自动切换、订阅自动更新、冷启动恢复节点 | 152 |
| `net/DnsCoordinator` | VpnService 启停、授权回调状态的持有与释放 | 95 |
| `app/IntentRouter` | 冷启动/已有实例的外部链接、非 http scheme 转交系统 | 62 |
| `app/AppExecutors` | io / single / main 三种执行器，统一命名线程 | 72 |

**结果**：`MainActivity` **1529 → 1011 行**；`implements` 从 2 个接口增加到 8 个（每个都是显式契约，比原来 20 多个私有回调混在一起清楚）。

**验证（模拟器 Medium_Phone_API_36，x86_64 debug）**
1. 首页：顶栏（地址胶囊、标签数 1、菜单点）与底栏 5 个图标位置、样式与重构前一致 ✅
2. `example.com`：地址栏显示 `example.com` + 锁图标，页面正常渲染 ✅
3. 长页面滚动：顶栏/底栏按阈值收起，内容补到状态栏下方；反向滚动展开 ✅
4. 菜单：书签/历史/下载/分享/页内查找/证书/无痕/桌面版/夜间/DNS/代理/插件/设置/刷新 全部正常 ✅
5. 标签浮层：卡片标题与 URL 正确，「全部关闭」「+」在位 ✅
6. 单测 40 个用例仍全绿；`assembleDebug` 通过 ✅

**收尾（2026-12-06）**

- 新增 `web/PageCallbacks`（300 行）：`BrowserHost` 的 16 个回调全部搬出 Activity，只通过 `PageCallbacks.Host` 往回要 12 个视图动作（`theme/current/chrome/tabManager/overlayHost/toast/openUrl/openUrlInNewTab/openExternal/setHomeVisible/showErrorPage/hideErrorPage`）。
- 两处带 Activity 状态的活一并收进该类：**文件选择器**（`fileCallback` 挂起 + `onActivityResult` 回收，Activity 只剩一行转交）、**全屏视频覆盖层**（懒建的 `FrameLayout`，第一次全屏才创建，不用时连视图都不存在）。
- 顺手删掉 `BrowserHost.onNewWindow`（`BrowserFactory` 从未调用过的死接口）、`MainActivity` 里 35 个失效 import、`fullscreenHost` 字段。
- 长按菜单的类型映射抽成纯函数 `web/LongPressMenu`，补 `LongPressMenuTest` 6 例（文案与动作一一对应、动作标识不重复、非链接/图片返回 null）。
- `ListSheet.showActions` 的入参从 `MainActivity` 放宽到 `Activity`（只用到 `getWindow().getDecorView().postDelayed`），这样 web 层调它不必强转。

**结果**：`MainActivity` **1109 → 921 行**，`implements` 里不再有 `BrowserHost`；返回键的全屏判断改为 `page.isFullscreen()`。

**验证（模拟器 Medium_Phone_API_36，x86_64 debug）**

| 场景 | 结果 |
| --- | --- |
| 冷启动 / 首页 / 地址栏同步 / 进度条 | ✅ |
| 长按链接 → 「操作」面板三项（在新标签打开 / 复制链接 / 下载链接），面板盖在底栏之上 | ✅ |
| 点「在新标签打开」→ 新标签 +1，落地页正确 | ✅ |
| 长按普通文字 → 内核原生选择菜单（复制/分享/全选/朗读），不误弹我们的面板 | ✅ |
| `requestFullscreen` → 整屏覆盖，返回键退出全屏并回到原页面 | ✅ |
| `<input type=file>` → 系统文件选择器（DocumentsUI）弹出，取消后原页面完好、无崩溃 | ✅ |
| 滚动收起/展开顶栏底栏（`hide_bars` 打开时） | ✅ |

单元测试 **117 例 0 失败**；`assembleDebug` 通过。

**保留项**
- Activity 仍有 921 行，未到 350 行的目标。剩下的大头是 `buildUi` 装配（80）、插件安装（70）、`retryFailedPage`/`findInPage`/收藏分享等页面动作（约 120）、生命周期。要继续压行数，下一步应抽 `ui/UiBuilder`（装配）与 `plugin/PluginInstaller`（选择器 + 解析 + 安装）。
- 全屏覆盖层与顶栏底栏的层级沿用原顺序（覆盖层后加但仍被 `updateChrome` 里 bring 到前面的底栏压住），真机上视频全屏时底栏仍在——这是重构前就有的表现，未在本次一并处理。

### P2-1 地址栏输入建议 ✅ 2026-12-06

**做了什么**
- 新增 `search/Suggest.java`（纯逻辑，无 Android 依赖）：把「历史 + 书签」候选池按权重排序 —— 收藏 +200、URL 前缀 +60、域名前缀 +45、标题前缀 +30、访问次数（上限 25）；同 URL 去重；非网址输入时在最前面插一条「用 X 搜索「关键词」」。
- `ChromeController`：地址栏下挂一块建议面板（不透明圆角卡片 + 线性列表），焦点进入且输入非空时显示；120ms 防抖 + 序号校验（连打时只认最后一次结果）；失焦、提交、工具栏收起时自动隐藏；面板位置跟随 Insets。
- 点击「搜索」行 → 按当前搜索引擎跳转；点击历史/书签行 → 直接打开该 URL，并收起输入法。
- 顺带修两处地址栏老问题：① `EditText` 自己吃掉点击，原来只能点胶囊边缘才能聚焦；② 聚焦时改为**整段选中**，直接输入就是新地址（浏览器通用习惯），原来是光标落在末尾、越输越长。

**验证（模拟器 x86_64 debug）**
1. 输入 `exa` → 面板出现「用 必应 搜索「exa」」+「Example Domain / example.com」两行，图标分别为放大镜与时钟 ✅
2. 点第二行 → 跳到 example.com，地址栏同步、面板消失、键盘自动收起 ✅
3. 面板背景不透明后不再透出页面内容；行高固定 52dp，标题过长省略号截断 ✅
4. 单测：`SuggestTest` 9 个用例（空查询、搜索行位置、书签优先、域名前缀、访问次数、去重、limit、空标题回退）全绿；全量 **49 个用例 0 失败** ✅

**保留项**：搜索引擎的远程联想接口（`Engine.suggestUrl`）还没接，目前只做本地历史/书签；面板最多 6 行，未做「展开更多」。

### P2-3 广告拦截升级 ✅ 2026-12-06

**做了什么**

| 组件 | 内容 |
| --- | --- |
| `web/AdRules` | ABP 语法子集：`||host^` 主机锚定、`|` 首尾锚定、`*` 通配、`@@` 例外、`##` 元素隐藏；`!` 注释与 `[Adblock]` 头部忽略 |
| `assets/adblock/builtin.txt` | 内置快照 83 条（广告交易 / 统计 / 国内联盟 / 例外 / 隐藏），随包发布 |
| 第三方规则 | `AdBlocker.updateRules` 三源回退拉取 EasyList China → `files/adblock/extra.txt`；先试解析再落盘，坏文件不覆盖旧规则 |
| 站点白名单 | `adblock_allow`（换行分隔），按父域匹配；白名单站点连元素隐藏一起放行 |
| 元素隐藏 | document-start 脚本调 `Mica.hideCss()` 取样式并插入 `<style>`，首屏绘制前收掉广告位；单页应用补几次轮询 |
| `web/AdBlocker` | 规则合并、请求判定（按页面主机查白名单）、规则更新、规则统计 |
| `ui/sheets/AdBlockSheet` | 总开关、本站不过滤、规则构成、更新第三方规则、白名单增删与清空 |

**关键设计取舍**：带 `$` 修饰符的规则（`$third-party` / `$domain` / `$script`）一律跳过。
因为丢掉修饰符会把「仅第三方」变成「所有请求」——实测直接把新浪整站的样式表拦没了，页面只剩纯文字。

**验证（真机 TB371FC，arm64 release）**
1. 内置规则生效：设置页显示「已开启 · 83 条规则」✅
2. 拉取第三方规则：10686 条 / 465 KB 落盘，规则构成变为「拦截 10686 · 例外 959 · 隐藏 7202」✅
3. **误杀回归**：修复修饰符问题前，`sina.com.cn` 首页被拦成纯文字 + 「加载失败」；修复后首页排版、图片、导航全部正常 ✅
4. **白名单端到端**：拦截开启时新浪首页顶部无广告；把 `sina.cn` 加入白名单后刷新，出现「护膝关节灸」推广图；移除后广告消失 ✅
5. 单测：`AdRulesTest` 16 个 + `AdBlockerTest` 11 个，覆盖域锚定不误伤、路径规则不误杀 `/downloads/`、例外优先、隐藏规则父域命中、白名单放行等；全量 **76 个用例 0 失败** ✅

**过程中修掉的真机 bug**
- 进程重启后 `allowCache` 为空 → 白名单静默失效（请求线程只看内存缓存，而初始化没恢复）。已在 `AdBlocker.init` 里同步读取。

**保留项**：不支持正则规则、`$` 修饰符、排除型隐藏（`~example.com##`）；规则更新没有定时任务，需手动点。

### P2-5 自动检查更新 ✅ 2026-12-06

**做了什么**
- `update/UpdateScheduler`：`Application.onCreate` 触发，延迟 9 秒（等首页绘制与标签恢复）后查一次；24 小时内不重复；查未来时间（改过系统时钟）按未查处理。
- 发现新版本发系统通知（渠道「版本更新」），点击直接打开检查更新面板；用户点过「跳过此版本」则不打扰；查询失败完全静默。
- `Prefs` 增加 `auto_update` / `update_last` / `update_skip`；设置页「关于」区增加自动更新开关，开启时顺手申请通知权限。
- `IntentRouter` 支持 `open_update` extra；`MainActivity` 首次启动时请求一次通知权限（Android 13+ 不授权就永远发不出通知）。

**验证（真机）**
1. 临时把间隔改成 5 秒复测：日志 `自动检查更新开始` → `ok=true latest=v1.1.0 current=1.1.0 newer=false`，无新版不打扰 ✅
2. 临时放开「有新版本才通知」的判断，验证通知渲染：标题「发现新版本 v1.1.0」，正文「当前 v1.1.0，点击查看更新说明（约 31 MB）」，图标正常 ✅
3. 点击通知 → 直接打开「检查更新」面板（当前 v1.1.0 · 最新 v1.1.0，查询源 GitHub 直连）✅
4. 验证完已恢复 24 小时间隔与 `newer` 判断 ✅

**保留项**：通知里没有做「跳过此版本」按钮，只能进面板操作；自动更新只提示不自动下载。

### P2-6 网页夜间完善 ✅ 2026-12-06

**做了什么**
- `web/NightMode`：四档模式（0 跟随系统 / 1 总是开启 / 2 定时 / 3 关闭），老配置 `night_web=true` 自动迁移成「总是开启」。
- 两条实现路径：Android 13+ 且应用处于深色主题时用官方算法暗化；否则注入反色 CSS 兜底（`html` 设白底再整体 `invert(1) hue-rotate(180deg)`，图片视频二次反色抵消）。
- 反色前读页面背景亮度并沿 DOM 向上找不透明背景，本来就是深色的站点直接跳过，避免「深色站被反成浅色」。
- `ui/sheets/NightSheet`：模式 chips、定时区间双滑块（默认 22:00–07:00，支持跨零点）、强制反色开关、当前是否生效的实时提示。
- 菜单「网页夜间」与设置项都改成进入面板，不再是单按钮盲切；设置项副标题直接显示「总是开启 · 生效中」。

**验证（真机）**
1. 模式切「总是开启」→ `example.com` 由白底黑字变黑底白字，图标正常 ✅
2. 模式切「关闭」→ 新浪首页恢复原色（红橙 header、白底）✅
3. 定时模式 → 出现「开始时间 22:00 / 结束时间 07:00」双滑块，底部显示「当前区间 22:00 - 07:00 · 未生效」（当时 12:01，判断正确）✅
4. 单测：`NightModeTest` 6 个用例（普通区间、跨零点、起止相同、样式含两处 invert、JS 转义、深色站跳过逻辑）✅

**过程中修掉的两个真机 bug**
- 亮度判断把 `rgba(0,0,0,0)`（透明背景）当成纯黑 → 白底页面被判为深色站直接跳过，夜间完全不生效。改为沿 DOM 向上找 alpha>0.05 的背景。
- 反色最初给 `html` 设深色底，又被自己的 `invert` 翻回浅色，页面成了灰白底白字。改为先设 `#fff` 底再整体反色。

### 这一批顺带修掉的界面 bug（真机暴露，模拟器看不见）

**顶栏内容被状态栏盖住**：`ChromeController.setInsets` 只把顶栏容器高度加上状态栏高度，却没让内部内容行跟着下移。
模拟器上 `statusBarHeight` 为 0 所以看不出来，真机平板横屏下地址胶囊、标签数、菜单点全被状态栏遮住（截图里顶栏只剩一条空白）。
已改为同时设置内容行 `topMargin = statusBarHeight + 5dp`。

---

### P2-2 阅读模式 ✅ 2026-12-06

**做了什么**

- `web/ReadMode`：一次 `evaluateJavascript` 完成「已在阅读模式就关闭 / 没在就提取并打开」，所以宿主侧天然是幂等的 toggle，不存在两个状态源打架。
- **用覆盖层，不重写页面**：往页面里 append 一个 `position:fixed` 全屏节点，正文克隆进去。原 DOM 一点没动，退出只是 `removeChild` —— 滚动位置、表单内容、视频进度全都还在，不需要 reload。
- 正文判定（简化 readability）：候选 `article/main/section/div/td/pre/blockquote`，分数 = 文本长度 + 标点数量 + 段落数；class/id 命中 `article|content|post|entry|main|read` 加分，命中 `comment|related|nav|ad|banner|sidebar` 减分；链接密度超过 0.55 的整块直接丢弃。
- 净化：删掉 `script/style/iframe/form/nav/aside/footer` 等，按脏 class 剔除评论区与相关推荐，图片懒加载属性 `data-src|data-original|data-actualsrc` 回填到 `src`，去掉小图标与 1px 追踪像素，清空块、剔除纯链接段落，最后**把 class/id/style 全部剥掉**（否则站点样式表会继续给阅读版上色）。
- `web/ReadMath`：字数统计（汉字按字、西文按词）、阅读时长（中文 400 字/分、英文 200 词/分，向上取整至少 1 分钟）、字号档位与像素换算、配色档位与反色配对、样式表生成、JS 字面量转义 —— 全是能单测的纯逻辑。
- `ui/sheets/ReadSheet`：字号滑块（80–200%，带实时预览）、三档配色（浅色 / 护眼 / 深色）、直达开关；改动即时下发到已打开的阅读页，面板不用关。
- 菜单新增「阅读模式」（页内开启时高亮）与「阅读设置」；返回键在阅读模式下先退阅读再退页面。
- 反色补偿：网页夜间开了「强制反色」时整页会被 invert，覆盖层也在里面。这时把主题先取反注入（选深色就注入浅色），反完才是用户想要的颜色。

**验证（真机）**

1. 阮一峰博客长文 → 阅读模式：顶部「www.ruanyifeng.com · 1792字 · 约 6 分钟」，标题 / 正文 / 图片排版正常，图片等比缩放不撑破 ✅
2. 滚动：信息栏 sticky 固定在顶部，正文正常滚动 ✅
3. 返回键退出：回到原页面且**没有重新加载**（浅黄背景博客样式原样，滚动位置保留）✅
4. 字号滑到 200% → 示例文本与阅读页同时变大（36px）；拖回 110% 同步回 20px ✅
5. 配色实时切换：浅色 → 深色 → 护眼（米黄底 + 深褐字 + 棕金链接），均在面板不关闭时背景页面立即变化 ✅
6. 夜间「总是开启」+ 强制反色状态下进阅读模式 → 最终呈现深色底浅字（反色补偿方向正确）✅
7. 百度首页这类导航页 → toast「这个页面没提取到正文，试试菜单里的「桌面版」」，页面保持原样 ✅
8. 单测：`ReadMathTest` 27 个用例（字数 / 时长 / 标签 / 字号 / 配色 / 反色配对 / 样式 / 转义）；全量 **103 用例全绿** ✅

**过程中修掉的真机 bug**

- **深色主题下正文几乎看不见**：克隆出来的节点还带着原站 class，站点的 `.post p{color:#333}` 之类仍然命中，把浅色字压回深灰。修法两层：复制后剥掉全部 class/id/style；样式表对 `#__mica_read *` 用 `!important` 兜底重置，各组件再用更高特异性盖回来。
- **信息栏文字同样被站点规则染色**：`color` 走继承时打不过站点任何直接命中 span 的规则。改成 `#__mica_read *{color:inherit!important}` + 组件级覆盖，继承链才稳。
- **切换配色后底色不变**：底色当初是内联写死的 `background:#14171c`，只替换样式表改不动它，于是变成浅色主题的深灰字配旧深底。改为 `restyle` 时同步 `r.style.background`。

**保留项**

- 站点若开了严格 CSP 禁止内联样式，排版样式表会被拦（内联的全屏定位与底色仍生效，内容能读但排版简陋）。
- 正文区里点链接会正常导航离开阅读模式（新页面需重新开启），没做「站内链接保持阅读模式」。
- 极少数在 `body` 上加了 `transform` 的站点，`position:fixed` 会相对该祖先定位，覆盖层可能不铺满。

---

### P2-4 精简版内核按需下载 ✅ 2026-12-06

**先做技术验证，结论决定了实现形状**

目标本来是「APK 不带内核，用户要用代理时下载 `libmihomo.so` 直接跑」。真机上逐条验证（Android 14 / targetSdk 36 / SELinux Enforcing，探针跑在 App 自己的 `untrusted_app` 域 —— `run-as` 给的是有特权的 `runas_app` 域，拿它测会得到假结论）：

| 路径 | 结果 |
| --- | --- |
| ① 数据目录 exec（`ProcessBuilder` 跑 `files/exectest/probe.sh`） | ❌ `IOException: Cannot run program ...: error=13, Permission denied` |
| ② 写 `nativeLibraryDir`（唯一被允许 exec 的目录） | ❌ `AccessDeniedException: /data/app/~~…/lib/arm64/libprobe.so` |
| ③ 数据目录 `System.load`（NDK 现编 5KB `libtiny.so`） | ✅ 竟然放行（`dlopen-rw=OK`） |

① 说明 Android 10+ 的 W^X 是 SELinux 层硬拦，`chmod 755` 也救不回来；② 说明找不到「可写 + 可执行」的落点。③ 虽然放行，但 `dlopen` 只能加载**共享库**，而 mihomo 是 Go 编译的**可执行文件**，没有可调用的入口，也没有源码重编成 `c-shared`。

→ 结论：**「下载裸内核再执行」在本工程不可行**，按台账预案改双包。但「按需」的体验要保留，所以下载对象换成**完整版 APK**：同 applicationId、同签名，覆盖安装后内核自动回到 `nativeLibraryDir`，数据与设置全留。

**做了什么**

- `app/build.gradle`：`-Plite` 时 `packaging.jniLibs.excludes += '**/libmihomo.so'`，其余配置完全一致（同一 versionCode / versionName / 签名）。实测 **完整版 release 23.4 MB → 精简版 2.7 MB（-88%）**。
- `update/ReleaseAsset`：资产命名约定解析（`Mica-1.2.0-android-arm64.apk` = 完整版，`Mica-Lite-1.2.0-android-arm64.apk` = 精简版）。**严格不跨形态回退** —— 精简版绝不能自动拉走完整版（三倍流量），完整版也不该被降级。
- `update/UpdateChecker`：Result 增 `fullApkUrl / fullApkName / fullApkSize` 与 `lite`；资产挑选改走 `ReleaseAsset.pick`。
- `update/FullPack`：完整版下载与安装。直连失败自动换 gh-proxy 镜像重试；先写 `.part` 再校验长度改名，避免半截包被当成好包；进度按 140ms 节流回主线程；同尺寸缓存直接复用；`canRequestPackageInstalls()` 未授权时跳「安装未知应用」页；安装走 `FileProvider` + `ACTION_VIEW`。
- `ui/sheets/LiteSheet`：精简版面板 —— 体积对比、哪些协议受限、完整版版本与大小、下载进度条、失败重试、安装入口。
- `ProxySheet`：精简版插一条可点提示条；副标题改成「精简版 · 仅支持 HTTP / SOCKS5 节点直连」（HTTP/SOCKS5 由 WebView 原生代理直连，不需要内核，所以精简版并非完全没有代理）。
- `ui/sheets/UpdateSheet`：副标题标出「精简版」，已是最新时给「下载完整版」入口，更新说明里讲清「精简版只下精简版更新包」。
- `MihomoCore.bundled()`：以**文件真实存在且 > 40MB** 判定，精简版恒 false，内核被意外破坏时也不会误判成「有」；启动失败文案改为「精简版不含内核：SS / VMess / VLESS / Trojan 需要下载完整版」。
- `AndroidManifest`：`REQUEST_INSTALL_PACKAGES` + `androidx.core.content.FileProvider`（`res/xml/mica_paths.xml` 只暴露 `cache/full/`，其余 cache 不外露）。
- CI：`build.yml` 每个 PR 额外构建一次精简版；`release.yml` 出四个资产并**校验精简版里确实没有 `libmihomo.so`、且体积不到完整版的 60%**，否则直接失败（防止排除规则悄悄失效，用户白下 24MB）。

**验证（真机 HA1XXATJ，Android 14）**

1. 体积：完整版 release 23.4 MB / 精简版 release **2.7 MB**（debug 37.8 MB → 13.8 MB）；精简版 APK 内无 `lib/` ✅
2. 精简版代理面板：副标题「精简版 · 仅支持 HTTP / SOCKS5 节点直连」，顶部提示条「精简版不含内核 / SS · VMess · VLESS · Trojan 需要完整版，点此下载」✅
3. 点提示条 → 精简版面板：查到「完整版 v1.1.0 · 31.4 MB」+「下载并安装」；下载进度条 0% → 100%，显示「已下载 31.4 MB」→「下载完成，准备安装」✅
4. 点立即安装 → 系统安装器弹出「Mica(1.1.0) 将替换当前版本，会保存所有以前的用户数据」→ 安装完成，`primaryCpuAbi` 从 `null` 变成 `arm64-v8a`，`nativeLibraryDir/libmihomo.so` 64 MB 可执行 ✅
5. 再覆盖回精简版：历史记录里完整版期间访问的 `ruanyifeng.com/blog/…/curl-reference.html` 仍在 → **两形态互转数据全留** ✅
6. 完整版代理面板恢复「内置 Clash.Meta 接管浏览器流量」副标题、无提示条 ✅
7. 单测：`ReleaseAssetTest` 5 个用例（形态识别 / 架构匹配 / 按需挑选 / 不跨形态回退 / 空输入），全量 **108 用例全绿** ✅

**过程中修掉的真机 bug**

- **提示条底色被抹掉**：`Ui.addRipple(row, Ui.round(0x00000000, …))` 会把背景整体替换，传透明 mask 等于把底色清空，于是紫底白字变成「白底白字」几乎看不见。改为把同一个 `GradientDrawable` 既当背景又当 ripple mask。

**保留项**

- 精简版下载的完整版来自**最新 Release 资产**，所以两个包必须是同一次发布产出（CI 已保证）。若只补发完整版、精简版留在旧 tag，会出现「装完还是老内容」。
- 反向「完整版 → 精简版」没有做应用内入口，只能手动下精简包覆盖（省流量场景罕见）。
- 覆盖安装是系统安装器的行为，用户拒绝或中途返回就停在原来形态，下次进面板还能继续（缓存已复用，不会重复下载）。

---

### P1-2 / P1-3 两笔遗留清理 ✅ 2026-12-06

台账里原本记的是「37 处裸线程、69 处静默 catch」。实际全量扫描（`grep` 按变量名而不是按印象）：
**20 处 `new Thread`（其中 4 处是线程工厂本身）、85 处 `catch (... ignored)`** —— 数字偏差是因为原统计漏了 `Executors` 自建工厂与多行 catch。以下按实际数量处理。

#### 一、线程：不是「全部塞进池子」，而是按生命周期分三类

无脑把所有 `new Thread` 换成 `AppExecutors.run()` 会踩一个隐蔽的坑：**固定池只有 4 个位**，把看门狗（`Process.waitFor()`）、内核日志读取（阻塞在 `read()`）、DNS 收包循环这类「不会结束」的线程塞进去，会永久占住池位。占满 4 个之后，网页资源加载、图标下载全部排队 —— 用户感知是「用一会儿就变卡」，且极难定位。

所以按生命周期分三类：

| 类别 | 判据 | 去处 | 典型 |
| --- | --- | --- | --- |
| 短任务 | 会自己结束，秒级 | `AppExecutors.run()` / `runSerial()` | 模式切换、节点切换、证书探测、更新查询、插件安装 |
| 长驻线程 | 生命周期等于功能本身，阻塞等待 | `AppExecutors.daemon(name, body)` 独占 | 内核看门狗、内核日志读流、DNS 收包循环 |
| 长任务 | 几十秒到几分钟，独占资源 | `AppExecutors.runBulk()` 独立单线程 | 完整版 APK 下载（31MB） |

新增内容：

- `AppExecutors.daemon(name, body)` / `daemonThread(name, body)` / `factory(name)`：统一命名（`mica-<name>`）与 daemon 标记，长驻线程不进池。
- `AppExecutors.bulk()`：大文件下载专用。否则一次 31MB 下载会占住 1/4 的 IO 池好几分钟，期间所有网页请求变慢。
- `ProxySheet` / `DnsVpnService` / `MihomoCore` / `UpdateChecker` / `FullPack` / `CertSheet` / `DevSheet` / `NetProbe` / `MainActivity` / `ProxyBrain` 全部迁移完毕。

#### 二、异常：按「要不要留痕」分三级，而不是一刀切

85 处 `catch (Throwable ignored) {}` 的危害是**线上出问题日志里一个字都没有**，只能靠猜。但反过来全打成 ERROR 又会刷爆 —— 浏览器每个资源、每帧 JS 桥调用都可能失败。

新增 `app/Logs`，三级约定：

| 级别 | 语义 | 出口 |
| --- | --- | --- |
| `Logs.d` | 资源清理失败（close / disconnect / 取消）—— 调用方已不需要该资源，失败不改变状态 | 仅 logcat，debug 才输出 |
| `Logs.w` | 可降级的失败 —— 网络抖动、解析失败、可选功能不可用 | logcat + 开发者面板 |
| `Logs.e` | 真错误 —— 数据可能丢、用户操作没生效 | logcat + 开发者面板 |

配套细节：

- **开发者面板写入做了秒级节流**（同 scope 每秒 4 条）：一个坏页面能刷几百条请求失败，不节流会瞬间冲掉整块日志。
- **`CrashLog` 不走 `Logs`**：崩溃处理器自身失败会二次崩溃，直接用 `android.util.Log`。
- **分级不是套模板**，几处真正该报的被提升了：`Db.addBookmark` 失败 → `e`（用户看到「已收藏」但没落库）、`ProxyStore.save` 失败 → `e`（新加的订阅会丢）、`DevTools` 清 Cookie 失败 → `e`。
- `Logs.verbose()` 用 `ApplicationInfo.FLAG_DEBUGGABLE` 而不是 `BuildConfig.DEBUG` —— AGP 8 起默认不生成 BuildConfig，且运行时标志对 debuggable 的 release 包也成立。release 下可在开发者面板「详细日志」按钮临时打开。

#### 三、给这两笔债装护栏

只靠 code review 守不住：写 `new Thread` 比接执行器方便，写 `ignored` 比想清楚怎么处理方便。新增 `SourceHygieneTest`（3 个用例）扫描全部生产源码：

1. 不允许 `new Thread(`（白名单：执行器自身）
2. 不允许 `catch (... ignored)`
3. 空 catch 体必须带注释说明理由

扫描前会剥掉注释与字符串字面量（等长空白替换，行号不变），所以「注释里提到」不会误报、真实代码不会漏。

**护栏自证**：往源码里插一个含违规写法的探针文件 → 测试立刻失败并精确报出
`_hygiene_probe/Probe.java:5  new Thread(() -> {}).start();`；移除后恢复全绿。不做这步就是「扫不到所以全绿」的假安全。

#### 验证（模拟器 Medium_Phone_API_36 / Android 16）

| # | 场景 | 结果 |
| --- | --- | --- |
| 1 | 冷启动 → 首页 → 阮一峰长文 | 正常，无白屏无崩溃 |
| 2 | 阅读模式 | 顶部「www.ruanyifeng.com · 1792字 · 约 6 分钟」，排版正常 |
| 3 | 代理面板 | 「内置 Clash.Meta…」副标题、本机 Clash HTTP/SOCKS5 端口、无精简版提示条（完整版） |
| 4 | 网页夜间「总是开启」 | 页面转深色、状态变「当前已生效」，关闭后还原 |
| 5 | 新浪首页 | 正常渲染，无广告位残留 |
| 6 | 设置 → 广告拦截 | 「已开启 · 83 条规则」，规则库正常加载 |
| 7 | 检查更新 | 「当前 v1.1.0 · 最新 v1.1.0（已是最新）· 查询源 GitHub 直连」 |
| 8 | 开发者 → 工具 → 详细日志 | 点击变「详细日志：开」，toast 提示，`verbose_log=true` 落盘 |
| 9 | 日志通道实证 | `adb logcat` 出现 `D Mica/boot: Mica 启动 · 详细日志=true · SDK=36` |
| 10 | 单测 | `SourceHygieneTest` 3 例；全量 **111 用例全绿** |

真机（HA1XXATJ）本轮不可用，验证全部在模拟器完成；模拟器为 x86_64 ABI，与真机 arm64 走同一套 Java 逻辑。

**保留项**

- ~~`BrowserHost` 的 20 个回调仍在 `MainActivity`（约 280 行），属 P1-1 未完成部分，不在本轮范围。~~ 已在 P1-1 收尾（2026-12-06）搬进 `web/PageCallbacks`。
- 长驻线程（看门狗、读流、DNS loop）没有统一的生命周期管理对象，仍由各自模块的 `start/stop` 管；进一步可收敛成 `ManagedThread`，但收益有限。
- `Logs` 的面板节流按 scope 计数，同一 scope 突发大量不同错误仍会丢掉一些细节，完整栈始终在 logcat 里。

### P3-2 传输安全收口 ✅ 2026-12-06

**做了什么**

| 落点 | 变化 |
| --- | --- |
| `res/xml/network_security_config.xml` | 新增。`base-config` 保留明文（浏览器必须能打开用户输入的 http 站点），但把更新/下载/镜像域名（`github.com`、`api.github.com`、`objects.githubusercontent.com`、`raw.githubusercontent.com` 与 gh-proxy 系镜像）单独收进 `domain-config` 强制 HTTPS |
| `AndroidManifest.xml` | 删掉裸的 `usesCleartextTraffic="true"`，改为引用上面的配置 —— 明文从「全局默许」变成「只在浏览上下文里允许」 |
| `web/SiteSecurity.java` | 新增。策略判定全为纯函数：`mixedMode` / `shouldBlock` / `upgradeToHttps` / `warningFor` |
| `BrowserFactory` | 混合内容默认 `NEVER_ALLOW`；`shouldInterceptRequest` 里主动拦 https 页面中的 http 子资源并计数；`onConsoleMessage` 兜底识别 WebView 自己拦下的情况（渲染进程就拦掉时不会走到拦截器） |
| `data/Prefs` | 新增 `getSet/setSet` 与按主机的 `mixed_allow` 白名单（SharedPreferences 的 Set 不可直接改，已复制后写回） |
| `ui/sheets/CertSheet` | 「网站证书」升级为「站点信息」：明文档位给未加密说明 + 「升级到 HTTPS」；HTTPS 档位给拦截条数 + 「允许不安全内容」开关（按主机记，刷新生效） |
| `ui/ChromeController` | 地址栏安全图标分三态：锁（已加密）/ 地球·琥珀（明文）/ 三角警告·琥珀（有混合内容被拦）；同时补上 `contentDescription` |

**验证（模拟器 Medium_Phone_API_36 / Android 16）**

| # | 场景 | 结果 |
| --- | --- | --- |
| 1 | `http://10.0.2.2:8099/t.html` | 地址栏图标为琥珀色地球；站点信息显示「非 HTTPS」+ 未加密说明 + 升级按钮 |
| 2 | `https://m.baidu.com` | **实测拦下 1 项 http 子资源**，面板显示「本页有 1 项 http 子资源被拦截」，图标转三角警告 |
| 3 | 对 baidu 放行 | 开关打开后刷新，`mixed_allow` 写入 `m.baidu.com`，页面恢复完整、图标回到锁 |
| 4 | 关闭放行 | 名单里移除 `m.baidu.com`，恢复拦截 |
| 5 | 回归：163 首页 / wikipedia | 图片、样式、脚本全部正常，无因 `NEVER_ALLOW` 造成的破版 |
| 6 | 单测 | 新增 `SiteSecurityTest` **19 例**；全量 **136 用例全绿** |

**保留项**

- 只做了「混合内容」这一层。真正让明文流量归零需要 HSTS 预载表与 https-first 自动升级，现在只提供站点信息面板里的手动「升级到 HTTPS」，没有自动尝试。
- `network_security_config` 仍信任用户证书 —— 校园网/公司网/本地代理装 CA 的用户不少，关掉会让这批人整站打不开，且报错完全看不懂，暂不改。
- 混合内容计数是「本页累计」，不做按资源分类（脚本 / 样式 / 图片），也就没法只放行被动内容。要做需要解析 `Accept` 或在 JS 侧监听，成本明显更高。
- 生产构建的模拟器无法 `adb root`，不能装系统 CA，所以「自建 HTTPS 站点 + http 子资源」的纯实验室复现没做；改用真实站点（baidu）验证，结论一致。

### P3-1 插件权限模型 ✅ 2026-12-06

**做了什么**

| 落点 | 变化 |
| --- | --- |
| `plugin/PluginPermissions` | 新增。权限表（`store` / `toast` / `log`）+ `normalize`（小写去重丢未知）+ `effective`（未声明给默认值）+ 中文标签与摘要，全是纯函数 |
| `PluginManifest` | 增 `permissions` 字段；`permissionsDeclared()` 区分「没写这个字段」和「写了空数组」；`effectivePermissions()` / `has()` |
| `plugin/PluginBridge` | `store/load` 拆成 `storeFor/loadFor`，必须带插件专属 token；token 由 `tokenFor(pluginId)` 在主线程签发、只写进插件闭包。存储键从全局 `plg_<key>` 改成 `plg_<插件id>_<key>`，插件之间互不可见。旧版两参数 `store/load` 保留但只记一条 warning |
| `plugin/PluginEngine` | 注入时先造一个插件专属的 `Mica` 门面（只挂有权限的方法），插件源码写法不变；没声明的能力调用后只写 `console.warn`，不抛错 |
| `ui/sheets/PluginConsentSheet` | 新增。安装前展示名称 / 来源（内置 / 油猴脚本 / 导入包）/ 作者 / 逐条权限说明 + 「插件与网页同环境运行」提示 |
| `MainActivity.installPlugin` | 装完先置为停用，等用户在确认面板点「安装并启用」才生效；取消则连目录一起删掉 |
| `PluginsSheet` | 列表改成自定义行（`Widgets.row` 的副标题是单行省略，会把权限行截掉），显示权限摘要与「清单未声明」标记 |
| `PluginStore.seedBuiltins` | 已存在的内置插件也会同步 `manifest.json`（权限声明要跟着 APK 版本走）；卸载时清掉 `plugin_on_<id>` |
| `assets/plugins/video-speed` | 补 `permissions: [store, toast, log]` —— 它确实用到了配置存储 |

**验证（模拟器 Medium_Phone_API_36 / Android 16）**

| # | 场景 | 结果 |
| --- | --- | --- |
| 1 | 插件列表 | 视频倍速显示「权限：读写插件配置 · 弹原生提示 · 写开发者日志」；另两个内置显示「弹原生提示 · 写开发者日志（清单未声明）」 |
| 2 | 页面冒充写配置 `Mica.store(leak, 1)` | 被拒；`shared_prefs` 里没有任何 `plg_` 键；logcat 留下「忽略旧版 Mica.store(leak)：需要插件 token」 |
| 3 | 页面冒充读配置 `Mica.load(leak)` | 返回空串（页面里显示 `load(leak) = "" （应为空）`） |
| 4 | 插件带 token 写配置 | 视频倍速连点两次 → `plg_builtin-video-speed_video_speed = 1.5`，键名带插件 id |
| 5 | 安装油猴脚本 | 弹出「安装插件」面板：`权限测试脚本` / `v1.0 · 油猴脚本 · Mica Test` / 两条权限说明 / 「清单未声明权限，按默认授予…」 |
| 6 | 面板点「取消」 | `files/plugins/` 下没有新增目录 |
| 7 | 面板点「安装并启用」 | `us-af7517a9` 目录出现，`plugin_on_us-af7517a9 = true` |
| 8 | 单测 | 新增 `PluginPermissionsTest` **11 例**；全量 **147 用例全绿** |

**保留项**

- Android WebView 没有隔离世界，插件脚本和网页脚本仍在同一个 JS 上下文里：权限模型挡的是「原生桥」和「插件数据」，挡不住插件读写页面 DOM（那本来就是插件的用途）。所以安装确认里那句「只装信得过的来源」才是最后一道防线。
- 权限只有 `store / toast / log` 三项。`net` 想过但没做 —— 真要越过页面 CORS 得在原生侧代发请求，是另一摊工程，先不给空头权限。
- 插件卸载不会清理它的配置键（散在 `plg_<插件id>_*` 里，没有前缀索引）。要清得把预置项改成「一插件一文件」的 SharedPreferences，留作后续。
- 油猴脚本的 `@grant` 没有映射到权限：`GM_setValue` 走的是 `localStorage`，天然不需要原生权限；`GM_xmlhttpRequest` 仍是页面 fetch。
- 模拟器本轮极不稳定（`-gpu swiftshader_indirect` 下多次 SIGSEGV），最终用 `-no-window -gpu off` 跑通验证；同时每次重启都要重新确认一次通知权限，否则权限弹窗会吃掉点击。

### P3-3 无障碍 ✅ 2026-12-06

**做了什么**

| 落点 | 变化 |
| --- | --- |
| `ui/A11y` | 新增。`label(容器, 名字)` 顺手把容器里的装饰子视图标成「无障碍忽略」（否则读屏会先停一个无名节点再停容器）；`rename` 用于状态变化；`describe` 给自绘控件补角色 |
| `Widgets.iconButton` | 加 `label` 参数，并删掉不带 label 的重载 —— 新代码漏写会直接编译不过，比靠 review 可靠 |
| `Widgets.Toggle` | 构造时显式 `clickable + focusable`；新增 `label(...)`；覆盖 `onInitializeAccessibilityNodeInfo` 报告成 `android.widget.Switch` 且带 checkable/checked |
| `ChromeController` | 安全图标 / 刷新 / 标签数 / 更多菜单 / 后退 / 前进 / 主页 / 收藏 / 功能菜单 全部补名字；刷新与收藏的名字随状态变（停止加载 / 已收藏、点按取消收藏 / 标签页，共 N 个） |
| `Sheet` / `TabsOverlay` | 关闭按钮补「关闭面板」「关闭这个标签页」 |
| `HomeView` | 首页徽标、搜索框里的放大镜与闪电标为装饰，不再单独占焦点 |
| `SettingsSheet` / `AdBlockSheet` / `NightSheet` / `ProxySheet` / `PluginsSheet` / `CertSheet` | 所有自绘开关补 `.label(标题)` |
| `SourceHygieneTest` | 新增护栏：`new Widgets.Toggle(` 后 7 行内必须有 `.label(` |

**验证（模拟器 Medium_Phone_API_36 / Android 16）**

| # | 场景 | 结果 |
| --- | --- | --- |
| 1 | `uiautomator dump` 主界面 | 出现「连接未加密 / 刷新 / 标签页，共 3 个 / 更多菜单 / 后退 / 前进 / 主页 / 收藏本页 / 功能菜单」九个名字（改前只有「连接未加密」一个） |
| 2 | 设置面板开关 | `class="android.widget.Switch"` + `checkable="true"` + `checked`，名字分别为「启用 JavaScript / 桌面版网站 / 不加载图片 / 滑动隐藏工具栏」 |
| 3 | 护栏自证 | 第一次跑就抓到 `AdBlockSheet` / `NightSheet` / `ProxySheet` 三处漏标，补完后全绿 —— 不是「扫不到所以全绿」 |
| 4 | 单测 | 新增护栏 1 例；全量 **148 用例全绿** |

**保留项**

- 验证手段是 `uiautomator dump` 读无障碍树（TalkBack 读的就是这棵树），没有真的开 TalkBack 做全程滑动手势走查；手势层（双指滚动、焦点框绘制）没验。
- 自绘的 `IconView` 仍不是真正的 `ImageButton`，TalkBack 会念「按钮」而不是「图片按钮」；纯图标工具条没必要区分。
- 首页快捷卡片、书签/历史列表的每个条目已经是 TextView，读屏能读，但没有「第 N 项，共 M 项」这类列表语义。
- 界面里大量写死的 `dp` 高度不随系统字号放大，超大字号下可能挤压 —— 属字体缩放适配，未立项。

### P3-4 i18n 真做 ⚠️ 2026-12-06

原计划写的是「抽 300+ 条到 strings.xml，建 values-en」。先按同口径数了一遍：**1098 处**（CJK + 全角标点，剥掉注释；含日志文案）。差三倍多，按原估算排期必然翻车，所以这一项拆成「基础设施」+「按界面批次迁移」，先把地基和闸门做好，再一批一批搬。

**做了什么**

| 落点 | 变化 |
| --- | --- |
| `i18n/I18n` | 新增。全 Canvas 自绘没有 XML 可以挂 `@string`，所以做统一取词口 `I18n.s(id)` / `I18n.s(id, args)`：持有一份「已按当前语言包装过」的 `Resources`，换语言整体换掉，调用点不用传 Context（自绘视图大量处在静态表、工具方法里，往下传 Context 会污染一片签名） |
| `data/Prefs` | 增 `lang` 键（空串 = 跟随系统）与 `setLang` |
| `MicaApp` | 启动时 `I18n.init(this)` 先定语言 —— 任何界面取词之前 |
| `res/values/strings.xml` | 从 1 条扩到 **169 条**（默认语言 = 简体中文：不认识的语言也落中文，而不是英文空壳） |
| `res/values-en/strings.xml` | 新增，同 169 条全译 |
| `ui/ChromeController` | 地址栏提示、九个无障碍名、加密/明文/拦截提示、状态随动文案（停止加载 / 已收藏 / 标签页共 N 个）全部走资源 |
| `ui/sheets/MenuSheet` | 整个面板 17 个格子 + 桌面版 UA 两条提示 |
| `ui/ErrorView` | 11 组错误标题/说明 + 重新加载 / 回到首页 / 错误码 |
| `ui/HomeView` / `ui/Sheet` | 首页标语、提示、搜索占位、面板关闭按钮 |
| `MainActivity` | 复制链接 / 收藏 / 阅读模式 / 查找 / 插件安装 / 分享 / 代理状态条 等 20 条提示 |
| `ui/sheets/SettingsSheet` | 标题 + 新增「语言」齿行（跟随系统 / 简体中文 / English，切换后 `recreate()`，标签快照在 `onPause` 落盘所以不丢标签）；第二批把它剩下的全部条目（六个分区、八行开关、隐私确认框、关于区、夜间/广告/崩溃三条副标题）也搬完了 |
| `ui/sheets/CrashSheet` / `TabsOverlay` / `PromptSheet` | 崩溃日志面板整屏、标签页总览（全部关闭 / 关闭这个标签页 / 起始页）、输入框的确定取消 |
| `ui/Widgets.row` | 副标题从「单行省略」改成「最多两行」。英文比中文长 1.5–2 倍，单行会把句尾切掉（实测 `Adds developer tools to the menu and starts…`），改两行后完整显示 |
| `I18nStringsTest` | 新增 5 例：中英键名一一对应、占位符顺序一致、英文里不许残留中文、不许有没人引用的死键、不许重复键 |
| `I18nBurndownTest` | 新增 2 例：已资源化文件钉精确值（多一处就红），全项目总量上限只许往下调 —— 消债表本身就是进度条 |
| `I18nTest` | 新增 4 例：语言标签 ↔ Locale（空串/未知标签必须返回「不覆盖」，不能猜一个相近语言） |

**验证（模拟器 Medium_Phone_API_36 / Android 16，系统语言 en）**

| # | 场景 | 结果 |
| --- | --- | --- |
| 1 | 系统语言英文 + `lang` 为空 | 主界面无障碍名全英文（Connection is not encrypted / Refresh / Tabs, 2 open / More options / Back / Forward / Home / Bookmark this page / Menu）；菜单面板 17 格全英文（Bookmarks / History / Downloads / Share / Find in page / Reader mode / Reader settings / Site info / Incognito / Desktop site / Page night mode / DNS / Proxy / Plugins / Settings / Reload） |
| 2 | 设置面板语言行 | 显示 Language + 三齿「System default / 简体中文 / English」，当前项高亮；同屏其余仍是中文（批次未完，见保留项） |
| 3 | 点「简体中文」 | `mica_prefs.xml` 写入 `lang=zh`，Activity 重建；标签数仍为 2（快照恢复成功）、页面重新加载；无障碍名全部变回中文（连接未加密 / 标签页，共 2 个 / 功能菜单…） |
| 4 | 英文模式错误页 | `http://nxdomain-mica-invalid.invalid/x` → Site not found / The domain could not be resolved. Check the address for typos, or try another DNS or proxy. / Reload / Back to home / ERR_NAME_NOT_RESOLVED · -2，换行与按钮排版正常（英文比中文长，没被挤坏） |
| 5 | 设置面板整屏英文 | Appearance / Theme（System default · Light · Dark）/ Language（English 高亮）/ Page font size / Search / Browsing（Enable JavaScript、Desktop site、Page night mode → System default · Not active、Ad blocking → On · 83 rules、Do not load images、Hide bars on scroll）/ Network / Privacy and data（Clear browsing history → 1 record(s)）/ Advanced（Plugins → 4 installed、Developer mode）/ About（Mica Browser、Version 1.1.0 · Powered by Android WebView、Frosted UI · Encrypted DNS · …、Check for updates、Check for updates automatically、Open source licenses、Crash log） |
| 6 | 副标题换行 | 改前 `Adds developer tools to the menu and starts…` / `Falls back to a mirror if the direct…` 被截断；`Widgets.row` 改两行后完整显示，行高自适应 |
| 7 | 崩溃日志面板 | Crash log / Only uncaught Java exceptions are recorded. Logs stay on this device and are never uploaded. / No crashes recorded / The app is running fine. If it ever crashes, reopen this page to see the stack trace. |
| 8 | 护栏自证 | 全量用例首跑就红：`中文硬编码 1003 处，超过上限 969`，并列出余量最多的文件 —— 说明扫描口径真的在数，不是空转 |
| 6 | 单测 | 新增 11 例；全量 **159 用例全绿** |

**计数（同一口径，剥注释）**

| 范围 | 迁移前 | 第一批后 | 第二批后 |
| --- | --- | --- | --- |
| 全项目 | 1098 处 / 71 文件 | 1003 处 / 68 文件 | **913 处 / 65 文件** |
| `ui/sheets/MenuSheet` | 19 | 0 | 0 |
| `ui/ErrorView` | 26 | 0 | 0 |
| `ui/ChromeController` | 22 | 0 | 0 |
| `ui/Sheet` | 1 | 0 | 0 |
| `ui/HomeView` | 10 | 7（品牌名） | 7（品牌名） |
| `MainActivity` | 30 | 3（`Logs.*`） | 3（`Logs.*`） |
| `ui/sheets/SettingsSheet` | 74 | 74 | 2（语言自称 + 一条日志） |
| `ui/sheets/CrashSheet` | 11 | 11 | 0 |
| `ui/sheets/TabsOverlay` | 5 | 5 | 0 |
| `ui/sheets/PromptSheet` | 3 | 3 | 0 |

**保留项**

- 还剩 **913 处**，集中在 13 个面板与代理/DNS/插件模块（`DevSheet` 119 / `ProxySheet` 96 / `UpdateSheet` 44 / `CertSheet` 40 / `LiteSheet` 40 / `PluginsSheet` 35 …）。后续按面板一批一批搬，每批完成把 `DONE` 表加一行、把 `TOTAL_BUDGET` 往下压。
- 工具栏与面板的字号/行高是按中文定的：英文副标题现在会给两行，但**主标题仍是单行省略**（`Widgets.row` 的 title 没动），个别长条目标题在窄屏上还会被截；`icons + 齿` 的齿行宽度也按中文算的。
- 日志与错误码故意不翻：`Logs.*`、`DnsState.addLog(...)`、mihomo 内核日志全留中文英文混排——这是给开发者排障看的，翻了反而搜不到。
- 语言切换用 `recreate()`（自绘界面没有局部刷新文案的办法），代价是网页重新加载、滚动位置与未提交的表单状态丢失。可接受，但没有做「保持滚动位置」。
- 只做了 `values/`（中文）+ `values-en/`（英文）两层。没有 ICU 复数规则：中文没有单复数，英文只能靠 `record(s)`、`%1$d installed` 这类写法糊过去，没有 `<plurals>`；RTL 镜像布局也没做；per-app language（Android 13+ 的 `LocaleManager`）没接，设置里只有跟随系统/中文/英文三档。
- WebView 内部 UI（长按菜单、文件选择器、权限弹窗）跟系统语言走，不跟应用内语言 —— 属系统组件，需 `attachBaseContext` 包一层 Context 才能改，收益不抵风险。
- 字体：英文文案普遍比中文长 1.5–2 倍，自绘按钮多为固定宽度，长文案目前靠单行省略兜着（错误页已实测不破版），但侧边面板类标题在 320dp 小屏上未逐一验。
