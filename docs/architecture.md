# Mica 架构说明

本文描述当前代码库（对应 `0.8.4` / `versionCode 16`）的实际模块划分、线程模型、数据存储与安全边界。用户可见功能与限制以 [README](../README.md) 为准，原生桥协议细节见 [bridge-protocol.md](bridge-protocol.md)。

## 1. 总体结构

Mica 使用同一套 React 19 + TypeScript + Vite 界面，分别嵌入两个原生外壳：

```text
┌──────────────────────────── src/（React 界面，双端共用）────────────────────────────┐
│  App.tsx（状态、normalizeSnapshot、面板路由）  Windows 外壳 / AndroidShell.tsx       │
│  bridge.ts：window.mica（原生）或 preview（纯界面预览，不模拟原生能力）               │
└───────────────┬───────────────────────────────────────────────┬───────────────────┘
                │ Electron IPC（mica:invoke / mica:event）        │ WebView JS 桥
                │ contextBridge 白名单（preload.cjs）             │ MicaAndroid.postMessage / micaReceive
┌───────────────▼───────────────────────────────┐ ┌──────────────▼───────────────────┐
│ Windows：desktop/（Electron 45.8.2 主进程）      │ │ Android：MainActivity 等 Java 类 │
│ WebContentsView 标签视图 + session 分区        │ │ 网页 WebView（无痕用独立 profile）│
│ mihomo.exe 子进程（仅本应用分区走 127.0.0.1）   │ │ libmihomo.so（PROXY_OVERRIDE）   │
│ worker_threads 处理备份导出/解析               │ │ operations / sender 单线程执行器 │
└───────────────────────────────────────────────┘ └──────────────────────────────────┘
```

界面来源与隔离：

- **Windows**：主窗口生产环境 `loadFile(dist/index.html)`（`file://`），开发模式（`--dev`）加载 `http://127.0.0.1:<端口>`。网页标签使用独立的 `WebContentsView`，主窗口预加载 `desktop/preload.cjs` 只把 `window.mica` 暴露给浏览器界面；网页视图使用 `desktop/page-preload.cjs`，不向网页暴露原生桥。
- **Android**：界面 WebView（`ui`）通过 `WebViewAssetLoader` 从固定地址 `https://appassets.androidplatform.net/assets/web/index.html` 加载 `assets/web/index.html`，响应头附带严格 CSP：`default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'`，并加 `X-Content-Type-Options: nosniff`。`shouldInterceptRequest` 对非 `trustedAsset` 请求一律返回 `blocked()`，`shouldOverrideUrlLoading` 与 `onPageStarted` 阻止界面 WebView 导航离开 `UI_URL`。只有这个 `ui` 注册了 `addJavascriptInterface(new AndroidBridge(), "MicaAndroid")`；网页 WebView 不注册通用 RPC 桥，并移除 `searchBoxJavaBridge_`、`accessibility`、`accessibilityTraversal`。普通页可有仅写入提交候选的 `__micaCredentialSubmit` WebMessage 监听器：不使用回复代理，不提供密码查询、密码本读取或任意原生操作，主框架／来源／前台校验、类型／大小／频率限制在原生执行；无痕不安装。

系统浏览器入口：Windows 安装器通过 `RegisteredApplications` 与 `StartMenuInternet` 声明 HTTP/HTTPS 能力，不改写 `UserChoice`，由系统设置决定默认程序。`desktop/external-links.cjs` 过滤启动参数，冷启动在会话恢复后消费链接，已运行时由单实例持有者接收；每批最多 16 个链接，只新增普通标签，不执行命令、不接收文件或内部协议。Android 声明 VIEW/DEFAULT/BROWSABLE 的 HTTP/HTTPS 过滤器，`BrowserIntent` 复用会话 URL 边界；`onCreate` 与 `onNewIntent` 各消费一次请求，带恢复状态的重建不重复打开，且不继承当前无痕标签。

## 2. 目录与模块职责

| 目录 | 职责 |
| --- | --- |
| `src/` | 双端共用 React 界面：`App.tsx`（主状态与事件订阅）、`AndroidShell.tsx`（Android 抽屉/底栏/平板侧栏外壳）、`TabWorkspace.tsx`（标签概览/整理）、`AddressBar.tsx`、`LibraryPanel.tsx`（收藏/足迹/搜索记录）、`SettingsPanel.tsx`、`BackupSettings.tsx`、`PrivacyPanel.tsx`、`CredentialsPanel.tsx`、`UserScriptsPanel.tsx`、`PageTools.tsx`、`Reading.tsx`、`WatchPanel.tsx`（继续观看）等。 |
| `src/ui/`、`src/tokens.css` | 0.8.0 起统一的按钮、图标按钮、分段控件、输入框、列表行/卡片、提示条共享组件与设计令牌；样式色值字面量受棘轮约束。 |
| `src/bridge.ts` | 浏览器侧统一入口 `bridge.invoke(action, payload)` 与 `bridge.onEvent(listener)`；无原生桥时降级为 `preview`（仅用于版式预览，`?platform=android` 可预览 Android 外壳）。 |
| `src/library.ts` | 收藏/足迹/搜索记录本地过滤、排序与联想索引：按条目对象缓存 NFKC/标题/网址派生字段，按修订号复用索引，高命中只维护前 7 条候选。 |
| `shared/` | 双端（或 Node 测试与原生端）共用的纯逻辑模块，见下表。 |
| `desktop/` | Windows Electron 主进程、预加载、备份工作线程与各子系统。 |
| `android/app/src/main/java/cn/czzu/mica/` | Android 原生实现（Java 17+，WebView + mihomo）。 |
| `scripts/` | 内核获取与校验、Android 构建/签名/验签、Windows 打包、发布版本核对、法律/对比度/无障碍检查。 |
| `tests/` | Node 内置测试运行器（`node:test`）用例，CI `Mica source checks` 直接执行。 |
| `.github/workflows/` | `check.yml`（源码检查）与 `release.yml`（Windows 安装包、Android `.dev`、可选签名包与草稿 Release）。 |

### 2.1 `shared/` 共享模块

| 文件 | 内容 |
| --- | --- |
| `core.cjs` | 公网 IP 判定 `publicAddress`（拒绝私网、回环、链路本地、文档保留段等）、URL/版本比较、Clash 订阅解析与安全节点过滤等纯函数。 |
| `backup.cjs` | `mica-backup-v2` 文档结构、分类规范化、设置白名单、PBKDF2/AES-GCM 加解密与合并去重；Windows 的导出/解析由工作线程调用，预览差异与恢复合并仍由主进程调用。 |
| `session.cjs` | 会话序列化/解析（`SESSION_SCHEMA_VERSION`、上限 40 标签）。 |
| `history.cjs` | 访问记录（上限 5000、单条累计访问次数上限 100000）、日期分组、搜索词记录（上限 500）规范化与删除。 |
| `adblock.cjs` | 内置约 10.5 万条离线广告域名表编译、域名匹配与白名单判定。 |
| `auto-sleep.cjs` | 自动休眠时间档位、域名白名单与到期判定（页面可休眠条件由原生层检查）。 |
| `userscripts.cjs`、`userscript-runtime.js` | 用户脚本元数据解析、`@match`/`@exclude-match` 匹配、`@grant` 校验、`@require` 规则与 GM 运行时（由原生预加载/注入包装执行）。 |
| `credentials.cjs`、`credential-form.js`、`credential-monitor.js` | 密码记录规范化、上限 10000，加密文件读写均限 8 MiB，备份合并复用同一条数上限；共享表单脚本按动作识别、读取或填入。提交监控只在可信用户提交时读取对应表单，输入时不读取；原生先核对普通 HTTPS 或 HTTP 本机回环页面，识别不访问输入值。 |
| `bookmark-html.mjs`、`chrome-bookmarks.mjs` | Netscape 书签 HTML 解析与 Chrome/Edge `Bookmarks` JSON 解析（最多 2000 条）。 |
| `reader.js`、`video.js`、`selection.cjs` | 阅读模式纯文本提取、普通视频控制辅助与选中文本搜索规则。 |

> 注意：Android 原生端不执行 Node 版 `shared/*.cjs`，而是由 `BrowserLibrary.java`、`BackupStore.java`、`MicaProxy.java`、`UserScripts.java` 等实现同一套规则（上限、去重、过滤、错误文案）。修改上限或合并/安全规则时，必须同时检查 `shared/`、Java 实现与两端测试，不能假设改一处两端同时生效。

> 用户脚本共同上限：最多 50 个；每个脚本源码不超过 256 KiB，元数据须在前 16 KiB 内结束；`userscripts.json` 与 `userscript-values.json` 文件上限分别为 16 MiB、8 MiB；`@match` 与 `@exclude-match` 各最多 64 条；`@require` 最多 6 条、单条 128 KiB、总计 256 KiB；每脚本 GM 值最多 256 个键、256 KiB，所有 GM 值合计 8 MiB。

### 2.2 Windows 原生模块（`desktop/`）

| 文件 | 职责 |
| --- | --- |
| `main.cjs` | 应用生命周期、主窗口与 `WebContentsView` 标签管理、普通/无痕 `session` 分区、`webRequest.onBeforeRequest` 广告拦截、分区级 `setProxy`、mihomo 子进程与 DNS 候选内核实测、`ipcMain.handle("mica:invoke")` 与 `dispatch(action, payload)`、右键菜单、快捷键、检查更新、各自动化测试入口（`--smoke-test`、`--feature-test`、`--privacy-test`、`--media-test`，以及需私有测试订阅的 `--live-proxy-test`；联网边界以 [testing.md](testing.md) 为准）。 |
| `proxy-resume.cjs` | 有界读取版本化代理恢复意图，匹配精确订阅与节点，兼容旧保护标记；损坏或目标缺失时保持拦截，不默认选用其他节点。 |
| `preload.cjs` | 通过 `contextBridge` 暴露 `invoke`（85 个 Windows action 白名单；协议表并集为 89 个，另 4 个仅 Android）与 `onEvent`（监听 `mica:event`）。 |
| `page-preload.cjs` | 标签页隔离世界预加载，负责在页面脚本前取回并派发已启用的 `@run-at document-start` 用户脚本到页面主世界，并安装剪贴板写入回退；不向网页暴露原生桥。 |
| `backup.cjs`、`backup-worker.cjs`、`fs-txn.cjs` | 主进程把工作交给 `worker_threads` 的 `backup-worker.cjs`（`export` 构建与加密、`parse` 解析/预览/解密）；`fs-txn.cjs` 实现跨文件事务（先写同目录临时文件并落盘，再逐个换入，失败逆序回滚；回滚失败通过 `rollbackFailed` 上报并提示核对资料）。 |
| `library.cjs`、`shared/history.cjs` | 收藏与文件夹、浏览足迹与搜索记录规范化；`main.cjs` 维护内存状态与修订号，写盘用 `atomicJson`。 |
| `downloads.cjs`、`rate.cjs` | 下载任务（最多 100 条记录）、多连接分段/单流、暂停恢复重试、16 KiB 分块限速与最近 40 个采样速度曲线；下载变化只发 `downloads` 增量事件。 |
| `comfort.cjs`、`playback.cjs`、`page-save.cjs`、`page-tools.cjs` | 壁纸、阅读模式、`favicon` 请求、视频画中画/控制、休眠执行、长截图/视口截图/PDF 导出。 |
| `translation.cjs`、`translation-settings.cjs`、`shared/translation-page.js`、Android `Translation.java`／`TranslationConfig.java` | 逐次确认或明确授权自动翻译后提取正文；Google 或自定义 AI 文本请求、系统加密配置、双语／译文安全渲染及恢复；文档绑定、并发限制、取消与网络路由保护。见[内置翻译](translation.md)。 |
| `more-menu.cjs`、`credential-submissions.cjs` | 网页上的非遮挡原生菜单；限时原生提交候选与不含密码的保存提示，确认后才交给加密密码本。 |
| `sites.cjs`、`context-menu.cjs`、`vault.cjs` | 站点缩放与摄像头/麦克风会话权限、清理站点数据，网页/标签右键菜单，`safeStorage`（DPAPI）密码本存储。 |
| `fullscreen.cjs` | 仅核对活动可见网页、原生会话及存活框架的临时全屏权限；Chromium 继续执行手势和 iframe Permissions Policy。主进程响应原生 HTML 全屏事件，将网页视图铺满客户区；退出、切页、导航、隐藏或崩溃时清理，保留进入前的窗口模式。不持久化权限，不新增桥动作。 |
| `page-source.cjs` | 仅由主进程为普通 HTTP(S) 网页构造 `view-source:` 地址。独立沙箱窗口使用同一网页分区，不装载 preload，禁用脚本和 DevTools，阻止导航、重定向与弹窗。只有核对原始文档和源码地址后才显示，标签关闭或主文档重载时销毁。 |

### 2.3 Android 原生模块（`android/app/src/main/java/cn/czzu/mica/`）

| 类 | 职责 |
| --- | --- |
| `MainActivity` | 界面与标签 WebView 生命周期、`AndroidBridge`、`Tab` 模型、`snapshot()`/`buildSnapshot(full)`、`send()` 投递、各异步桥方法、设置/DNS/无痕会话/软键盘与视口状态协调。 |
| `BrowserLibrary` | 收藏（上限 2000、文件夹、修订号校验）、访问历史（上限 5000、单条累计访问次数上限 100000）与搜索词（上限 500）操作。 |
| `SessionState`、`TabWorkspace` | 会话恢复编码/解析与标签工作区辅助（固定顺序、恢复关闭栈等）。 |
| `MicaProxy` | `libmihomo.so` 进程与配置生成、本地 `127.0.0.1` mixed 端口、`WebViewFeature.PROXY_OVERRIDE` 代理应用/清除、外部控制器鉴权请求、`/dns/query` 实测、自定义 DNS 与代理切换/回退。 |
| `ProxyResume`、`NetworkGuard` | 有界恢复意图、最后成功的精确订阅/节点与明确断开；首次恢复前阻断、损坏不改选、正常重建与进程重启的内核归属。恢复记录不含节点凭据，不进入普通备份。 |
| `WebFileChooser`、`WebUploadPolicy` | 普通网页的系统文档选择，单/多选最多 32 个；MIME、可读临时授权、提供器 UID 与 `content:` URI 校验，文档/标签/代次绑定、取消和一次性回调。选择不保留永久授权，不开启网页 `content:` 或 `file:` 自由访问。 |
| `MicaDownloads`、`DownloadGate` | 下载任务与元数据（`downloads.json`，最多 200 条记录）、前台限制与退后台暂停、暂停/继续/重试/清除完成项状态机、128 KiB/s–16 MiB/s 限速（16 KiB 块令牌桶）。 |
| `CredentialVault` | AndroidKeyStore 密钥（别名 `mica-password-vault-v1`，AES-256-GCM）加解密与公开元数据输出（`publicList` 不含密码）。 |
| `UserScripts` | 脚本元数据校验、安装确认、`@require` 下载与 SHA-256 固定、`userscripts.json` 与 `userscript-values.json` 原子保存、GM 存储配额。 |
| `BackupStore`、`BackupCrypto`、`BackupCommit` | `mica-backup-v2` 解析/合并/构建、加密容器、恢复事务提交（先原子替换 `userscripts.json`，再提交 SharedPreferences；偏好失败则回滚脚本文件且不改内存资料，`BackupCommit.Result` 保留失败阶段与 `rollbackFailed`，回滚失败时需核对本机资料）。 |
| `AdBlock`、`PrivateSession` | 离线广告域名过滤（`shouldInterceptRequest` 子资源判定）与无痕临时 profile 清理（依赖系统 `MULTI_PROFILE`）。 |
| `SafeHttp` | 受限 HTTP 客户端（大小上限、超时、公网 IP 校验并固定解析结果、禁止跳转私网）、URL 与 DNS 参数校验、Gson 实例。 |
| `PageFind`、`PageImages`、`PageMotion`、`PageSave`、`PageTools`、`VideoRoom`、`AutoSleep` | 页内查找 token 校验、图标/图片处理、边缘滑动动画、长截图与打印 PDF、阅读/壁纸/分享参数检查、普通视频进度与控制、自动休眠判定。 |

双端 `Tab` 快照共享 `id`/`title`/`url`、`loading`、`isPrivate`/`pinned`/`sleeping`、`zoom`（50–200 的整十数，普通页按主机保留最近 200 个非默认项）、`documentRevision`、`canGoBack`/`canGoForward` 与 `scriptCommands`（`<脚本 UUID>:cN`，导航清空）。平台差异：Windows 额外输出 `mediaPermission`、`audible`、`muted`（仅活动普通 HTTPS 页可询问或允许媒体权限）；Android 额外输出 `desktopMode`，且始终携带 `pausedHost`/`blockedCount`，`sleeping` 排除无痕与起始页。Windows 的 `blockedCount`/`pausedHost` 在对应事件后出现。字段级语义与增量规则见 [bridge-protocol.md](bridge-protocol.md) 第 4.1 节。

## 3. 线程与并发模型

### 3.1 Windows

- **主进程**：负责窗口、`WebContentsView`、会话分区、网络拦截与原生对话框。`mica:invoke` 必须是 `mainWindow.webContents` 的 `mainFrame` 发起；应用进入退出阶段（`shutdownPhase !== "running"`）后只放行 `snapshot` 与 `viewport`。
- **备份工作线程**：`runBackupWorker` 通过 `new Worker(backup-worker.cjs, { workerData })` 执行导出构建/加密与导入解析/解密，主线程不阻塞在大备份序列化或 PBKDF2 上。`backupDiff` 与 `applyBackup` 的 `mergeBackup` 仍在主进程执行，不随工作线程迁移。恢复落盘走 `fs-txn.cjs` 跨文件事务，回执中失败类别会退回计数，内存资料保持导入前状态。
- **渲染进程**：`App.tsx` 初始先 `invoke("snapshot")`，随后用 `onEvent` 接收推送；用 `receivedSnapshot` 标志防止迟到的初始快照覆盖更新后的推送。`normalizeSnapshot` 对修订号未变的 `bookmarks`/`history`/`searchQueries` 复用 `previous` 的数组引用，从而命中 `library.ts` 的索引缓存。密码摘要也按修订与锁定状态增量发送并复用引用，锁定立即清空；`credential-index.ts` 按数组索引并在来源变化时排序，不在每次按键重复规范化和解析全部网址。全文资料不进入该索引。

- **按需工作**：翻译仅在前台网页或翻译面板可见时查询，空闲/完成后不循环轮询；恢复可见时立即读取当前状态，不重新发送正文。收藏文件夹计数按资料数组一次统计。Windows 网页视图只在几何尺寸变化时调用 `setBounds`，不冻结媒体、关闭硬件加速或改变后台网页定时器策略。

- **Windows 资料增量**：`snapshot(false)` 只在首份、重载或资料修订变化时复制并发送收藏/足迹/搜索记录，清空发送 `[]`。原始资料数组与密码从状态展开中排除；主动查询完整且不推进推送基线，并重置下一份推送，防止新监听器错过加载期消息后误空。可信界面 `did-finish-load` 也重置四类基线，已销毁窗口不消耗基线。长页/多标签基准使用本地协议和临时资料，在私有 Win32 桌面记录真实网页像素、滚动、输入事件到双帧及进程工作集；结果是合成测量，不是所有站点、功耗或 Android 性能结论。

### 3.2 Android

`MainActivity` 使用三个明确的执行域（0.8.2 后定型）：

1. **主线程（`main` Handler / `Looper.getMainLooper()`）**：
   - 所有 WebView 操作（`loadUrl`、`evaluateJavascript` 投递、`positionPages`、布局）与 UI 状态修改。
   - `AndroidBridge.postMessage(raw)` 是 `@JavascriptInterface`，可能由 WebView 桥线程调用：先在桥调用线程拒绝 `raw == null || raw.length() > 3 * 1024 * 1024 || destroyed`（`String.length()` 统计 Java UTF-16 码元，不是 UTF-8 字节数），再第一时间 `main.post(...)` 回到主线程解析与校验；同步动作直接在当前主线程回调里 `dispatch(action, payload)`。
   - 校验顺序：`ui != null && UI_URL.equals(ui.getUrl())`（请求来源必须是当前界面页）→ `requestId` 匹配 `r[0-9]{1,12}` 且 `action.length <= 40` → `payload` 不是 JSON 对象时归一化为空对象 → 特定动作（`viewport`、`normalFrameReady`、`stopFind`）做迟到参数匹配后可直接返回 → 若 `payload` 含 `tabId` 且不等于当前 `activeId` 抛「标签页已切换，请重新操作」→ 无痕标签下禁止一组资料写入类动作（见协议文档）。
2. **`operations` 单线程执行器（`Executors.newSingleThreadExecutor()`）**：
   - 代理连接/断开/选节点、订阅导入/删除、下载创建、检查更新（`asyncDispatch`）。
   - 系统文件选择器返回后的备份导出构建/加密与写盘、备份预览解析、恢复解析与合并计算。主线程先 `captureBackupSnapshot()` 取资料快照，后台算完合并计划后回主线程提交，并核对 `bookmarkRevision`/`historyRevision`/`searchQueryRevision`/`credentialRevision` 未变化，否则拒绝并提示重新导入。
3. **`sender` 单线程执行器（0.8.2 新增）**：
   - `send(message)` 若被后台线程调用会先 `main.post` 切回主线程做 `destroyed/ui/ready` 快速判断，然后把 **Gson 序列化**（双重 `toJson`，见协议文档）放到 `sender` 执行，序列化完成后 `main.post` 执行 `ui.evaluateJavascript(call, null)`。
   - 单线程保证消息先后顺序与入队顺序一致；主线程只做入队与投递，不再同步序列化大快照。
   - 序列化读到的 `history` 行不能被原地修改：`onReceivedTitle` 改为新建 `LinkedHashMap` 复制行并替换 `history` 列表与所有引用同一对象的 `tab.lastVisit`，避免后台 Gson 读到半更新状态（`ConcurrentModificationException` 或脏读）。
   - Activity 销毁时 `destroyed = true` 并调用 `operations.shutdown()`、`sender.shutdown()`；`send` 外层捕获 `RejectedExecutionException` 等 `RuntimeException`，避免销毁期崩溃。

## 4. mihomo 内核与网络路径

- **Windows 网页直连限制**：在 `app.whenReady` 前传入 `disable-quic`，并在每个普通、无痕、恢复或重建的 `WebContentsView` 首次加载前，设置并读回 `disable_non_proxied_udp`。若失败则关闭空视图并停止导航，不使用网页 JavaScript 修改 ICE 结果。策略与代理启停、摄像头和麦克风授权独立。网页代理和 DNS-only 均使用单一 HTTP 固定代理指向本机 mixed 端口，沿用 `localhost` 与 `127.0.0.1` 例外，不加 `DIRECT` 后备。DNS-only 仍为直连出口。
- **范围**：限制 WebRTC 和设置 Chromium 的常规 QUIC 开关不代表系统封锁 UDP。独立 WebTransport 在直连模式仍能发包；固定代理下的新请求与切换前的旧连接分开验证。代理节点的底层传输、网站登录和指纹不由此策略保护。Android WebView 不使用 Electron 的策略，拒绝采集权限也不等于禁止 ICE。
- **进程与来源**：内核版本固定 `v1.19.35`（上游 commit `af0c8cd6fe314e01cad8bb6bfbe3df717262a1a0`），`npm run cores`（`scripts/fetch-cores.cjs`）同时校验官方压缩包 SHA-256 与解压二进制 SHA-256，并下载对应源码归档与 GPL 文本。Windows 通过 `extraResources` 打包 `mihomo/mihomo.exe`；Android 以 `libmihomo.so` 形式打包进原生库目录（`nativeLibraryDir/libmihomo.so`）执行。
- **流量范围**：Windows 通过 `session.setProxy`（普通分区与无痕内存会话分别设置）把浏览器分区指向 `127.0.0.1:<mixedPort>`，覆盖网页、分区下载（`partition.fetch`）和用户脚本 `@require`；Android 通过 `ProxyController.setProxyOverride`（需 `WebViewFeature.PROXY_OVERRIDE`，并 `removeImplicitRules`）覆盖 WebView，`SafeHttp` 管理请求通过 `SafeHttp.outgoingProxy` 指向本机代理；Android 下载仅在代理节点已连接时使用该代理，纯 DNS-only 时使用 `Proxy.NO_PROXY` 与系统解析。两端都不修改系统代理、不启用 Android VPN/TUN；Android 不支持 `PROXY_OVERRIDE` 时不可启用网页代理覆盖。
- **自定义 DNS 覆盖入口**：Windows 的网页分区、分区下载与用户脚本 `@require` 走分区代理，更新检查使用浏览器分区 `partition.fetch`，禁用凭据和跳转。订阅 `publicSubscriptionFetch` 使用 Node `https`，在受保护的代理连接或拦截期间禁止请求，仍可粘贴导入。允许请求时，只有 DNS 配置含字面 IP 才由 `dnsResolver` 直连解析并固定地址，纯 DoH 订阅请求仍走系统解析。Android 的 WebView、订阅、更新与用户脚本依赖（后三类经 `SafeHttp`）在 DNS-only／代理模式下都走本机代理，下载仅在已连接代理节点时走该代理，纯 DNS-only 模式使用 `Proxy.NO_PROXY` 和系统解析。
- **Windows 代理 DNS 保护**：启动参数关闭 DNS 预取。`proxyDnsProtection` 默认开启，连接时在应用内设置 Chromium `secure` 模式，节点域名通过 `session.resolveHost` 请求内置 IP DoH，绕开缓存，失败不调用系统解析；校验所有结果为公网地址后固定其中一个。mihomo 的上游仅保留 HTTPS，没有则使用内置 IP DoH，不配置明文后备。自举和浏览器自身解析可能直接访问内置 DoH 服务商。主动断开后恢复 Chromium `automatic`，用户保存的直连 DNS 偏好不因过滤明文而被改写。
- **控制器**：外部控制器只监听 `127.0.0.1:<随机端口>`，每次启动生成 24 字节随机 hex `secret`，请求带 `Authorization: Bearer <secret>`。
- **自定义 DNS 校验与回退**：候选 DNS 先拉起独立候选解析实例并实测 `/dns/query?name=...&type=A`（超时约 8 秒），通过后才切换流量；直连 DNS 失败时清理候选并保留系统 DNS，代理模式失败时恢复原代理配置。Windows 的 `settings` 动作先等待 `applyDnsSetting`，成功后才提交组合设置，失败时把其余设置连同回退 DNS 保存后报错；Android 的 `settings` 动作先保存其余设置，再由 `applyDnsAsync` 后台实测候选 DNS，失败时回写原可用 DNS 并回传错误（备份恢复场景只 toast）。启动时保存的 DNS 不可用会自动清理并恢复系统 DNS。`default-nameserver` 与 `proxy-server-nameserver` 固定为 IP 形式的 DoH（`https://223.5.5.5/dns-query`、`https://1.12.12.12/dns-query`），避免 53 端口受限环境自举失败。
- **内核退出恢复**：独立 DNS-only 内核意外退出时，两端都会清除 DNS 设置并恢复应用直连网络；Windows 代理内核意外退出时默认阻止直连，只有事先关闭 `proxyKillSwitch` 才自动恢复系统网络。Android 则标记代理失败、暂停下载并隐藏网页，需重新连接或明确断开；两种代理内核退出都保留已保存的 DNS 偏好，供重新连接时继续使用。
- **Windows 断线保护**：连接前先拦截请求，默认将订阅 ID 单独写入 `proxy-lock.json`。切换、连接失败或内核退出时，普通和无痕分区优先拒绝 HTTP(S) 和 WS(S)，同时设为无例外阻断路由，关闭连接、清 DNS 缓存、暂停下载并取消直连订阅请求。启动 DNS 校验与连接、切换、断开及设置修改互斥。只有新内核就绪且分区路由核验通过才允许加载；内核仍活着但远端失效时保持固定代理，不探测公网也不回落直连。退出不解锁；下次启动在恢复标签与自定义 DNS 之前检查标记，文件损坏或订阅丢失也先拦截。主动断开或确认恢复直连才移除标记。
- **Windows 启动自动重连**：每次连接并核验路由成功后，将 `{version:1,enabled:true,profileId,node}` 原子写入私有 `proxy-resume.json`，不重复保存节点凭据；正常退出、崩溃或后续连接失败都保留最后成功目标。下次启动先设置阻断路由，再通过同一连接流程恢复精确目标，每次启动只尝试一次；成功后才加载恢复标签与外部链接，且不再启动独立 DNS-only 内核。默认保护下失败仍拦截，目标丢失、损坏或不支持的记录也不静默切换节点。主动断开先持久化 `enabled:false`，即使解除路由失败也不再自动连接；旧版仅有保护标记时，仅迁移该订阅仍有效的 `selected`，显式断开的新记录优先于旧标记。事先关闭断线保护时仍隔离重连过程，失败沿用用户原有的系统网络回退偏好。
- **Android 断线保护**：默认连接前将订阅 UUID 同步写入应用私有 `filesDir/proxy-lock`，启动时先读标记再恢复标签或 DNS。损坏或缺失订阅不解锁。`NetworkGuard` 切换和拦截时停用 `SafeHttp`，取消旧请求、暂停下载、拦截普通和无痕 Service Worker，销毁活动网页保留标签，并将 WebView 指向无例外阻断路由。只有控制器确认选中节点、WebView 回调完成且内核仍存活才恢复代理。退出保留标记，用户明确断开或确认恢复直连才删除。事先关闭断线保护时，代理中断后可自动恢复直连。
- **Android 启动自动重连**：`filesDir/proxy-resume.json` 使用同一版本化意图格式，只在本机控制器确认节点且 WebView 路由生效后原子保存成功目标；后续连接失败不覆盖它。启动在恢复标签/DNS 前读取，订阅加载后只尝试一次精确目标；缺失、坏记录或节点消失继续拦截，不回落首节点。旧保护标记仅迁移有效的保存选择。明确断开先写 `enabled:false` 并取消未完成连接，再解除路由；退出不等于断开。Activity 重建经进程内所有权锁串行移交内核，前任退出不能再清除后任的进程级代理。状态只称本机路由就绪，不宣称远端在线；启动恢复失败即使此前关闭保护也保持拦截，须明确恢复网络。网络切换/后台常驻另验，不自动循环重试。
- **Android 首次网页加载**：先恢复有序标签元数据，但在启动路由回执前不调用网页 `loadUrl`，并阻止新网页 WebView 与 Service Worker 发起网络请求，避免沿用前一 Activity 的路由。首次路由就绪后只加载当前仍在等待的活动页，后台标签保持惰性；用户停止、回首页或关闭标签后，迟到的路由回调不会重启旧页面。启动路由失败则保留拦截。后续显式刷新、代理和 DNS 切换仍使用既有重新加载流程，不修改历史计数算法或回写旧足迹。
- **Android 代理 DNS 保护**：过滤 mihomo 的明文上游，缺省用内置 IP DoH。首个节点域名使用 OkHttp DoH 经直连自举，核对所有地址后固定公网 IP。连接期间原生请求和下载每次跳转的公网预检用相同内置 DoH 经本机代理发送，失败不重试系统 DNS。受保护时仅允许粘贴订阅。该限制不等于接管系统 WebView 和其他应用的全部 DNS 流量。
- **本机自检**：Windows 的 `checkNetworkPrivacy` 仅在固定代理下使用保留的 `.invalid` 名称检查四种协议的代理解析，不在系统模式主动执行 PAC，并核对现有网页的 WebRTC 原生策略及 QUIC 开关。Android 核对 WebView 最后确认的代理设置、`SafeHttp` 路由和下载策略，不对 WebRTC 或 QUIC 下结论。双端核对本机控制器的选择、保护标记和加密 DNS 配置，不返回目标地址、节点名和凭据。结果不代表 DNS 抓包、远端节点可用性或公网 IP 验证。
- **订阅解码**：HTTPS 订阅（带 `clash-verge/v2` 客户端标识）按字节获取，粘贴文本按 UTF-8 编码。`desktop/subscription.cjs` 与 Android `SubscriptionDecoder` 通过标准输入把一次性口令和正文交给同一份 Go 解码器 `native/subscription`；命令行只传格式。限时 30 秒，输入与输出各限 2 MiB，错误仅返回固定提示。支持 Base64、Karing AES-128-CBC 与 AGE v1（`filippo.io/age`，scrypt 工作因子上限 18 或 X25519）；AGE 校验完整密文后才输出。传统 CBC 格式不具备认证能力，只作兼容。URI 列表转换为 `proxies` 后，与 YAML 共用各端的安全校验。
- **订阅安全**：拒绝仅 `proxy-providers`；不执行订阅 `rules`/`dns`/`tun`/`scripts`；排除 `skip-cert-verify: true` 节点并显示排除数，若全部被排除则拒绝导入；`SafeHttp` / `core.cjs` 阻止私网/保留地址并在连接时固定已校验 IP。新导入不保存订阅 URL、解密密码或 AGE 私钥，不改写旧订阅已有的来源字段。订阅节点缓存以本机应用私有明文 JSON 保存（Windows `userData/profiles/<id>.json`、Android `filesDir/profiles/<uuid>.json`），其中可能含节点凭据；密码本不在此列：Windows 写入 `passwords.enc` 并由 Electron `safeStorage`（Windows DPAPI）加密，Android 写入 SharedPreferences `credentialVault` 并由 AndroidKeyStore AES-256-GCM 加密。订阅内容仍应视为敏感数据，需保护本机账户。

- **密码提示**：`CredentialPrompt.tsx` 只在可信浏览器界面显示。Windows 在隔离世界、Android 在当前受校验 WebView 安装本地提交监控；仅可信提交事件读取对应表单，原生候选最多存活 90 秒，不进入界面或快照。表单消失且未见错误后仅提供候选 ID、来源与账号；确认保存／更新时再校验当前标签、文档、视口和密码本修订号。同来源导航可承接候选，跨来源、切标签、取消、退后台或超时即清除。快捷填入只对完全匹配 HTTPS 或 HTTP 本机回环来源的已存账号展示，不提交页面。HTTP 仅允许 URL 解析后的精确主机 `localhost`、`127.0.0.1`、`[::1]`，UI、预加载、表单及原生判断保持一致；协议、主机、端口分别匹配，不把不同本机服务或 HTTP／HTTPS 合并。普通 HTTP、局域网及 `*.localhost` 不开放。此为页面变化启发式，不保证识别所有站点的服务器登录结果。Android 的写入监听器不能读取已存记录或确认保存。

## 5. 持久化与数据布局

### 5.1 Windows（`app.getPath("userData")`）

可用启动参数显式指定独立配置目录（自动化测试依赖此机制隔离真实资料）。JSON 写入均通过 `atomicJson` 临时文件替换：

| 文件/目录 | 内容 |
| --- | --- |
| `browser.json` | `{ bookmarks, settings }`（收藏与设置） |
| `history.json`、`search-queries.json` | 浏览足迹、搜索词记录 |
| `session.json` | 会话恢复（开启「恢复上次的标签页」时；普通标签顺序与最后选中项） |
| `adblock.json` | 广告拦截开关、自定义域名与白名单 |
| `site-zoom.json` | 各主机缩放比例（最近 200 个非默认项） |
| `downloads.json` | 下载任务元数据；正常启动时下载文件默认写入 `app.getPath("downloads")`（系统下载目录）或用户指定位置；`--media-test` 和 `--live-proxy-test` 重定向到临时配置的 `userData/downloads` |
| `passwords.enc` | `VaultStore` 用 Electron `safeStorage`（Windows DPAPI）加密的密码本；密钥不可用时锁定且不覆盖原文件 |
| `translation.enc` | 同系统加密保护的翻译服务、接口、模型、可选密钥与自动翻译偏好；损坏时锁定且不覆盖，不进入普通／完整资料备份 |
| `profiles/<id>.json` | 代理订阅节点缓存（最多 80 份） |
| `proxy-lock.json`、`proxy-resume.json` | 断线保护订阅 ID，以及最后成功目标／明确断开的版本化恢复意图；启动先隔离再恢复，恢复记录限 16 KiB，不进入资料备份 |
| `userscripts.json`、`userscript-values.json` | 用户脚本源码/元数据与 GM 存储值（损坏或超限时保留原文件并暂停写入） |

### 5.2 Android

| 位置 | 键/文件与内容 |
| --- | --- |
| SharedPreferences `mica-local-v1` | `bookmarks`（JSON 数组）、`history`、`searchQueries`、`settings`、`session`、`siteZoom`、`adBlock`、`credentialVault`（加密后的密码本文本，用 `.commit()` 同步落盘成功后才更新内存列表）、`translationConfig`（AndroidKeyStore 加密翻译配置，不随资料备份导出）。 |
| 界面 WebView DOM Storage | 受信任界面 WebView 启用 `setDomStorageEnabled(true)`，界面侧 `localStorage` 数据见 5.3，而不是写入 `mica-local-v1` SharedPreferences。 |
| `filesDir/` | `userscripts.json`、`userscript-values.json`、`downloads.json`（下载任务元数据）、`profiles/<uuid>.json`（订阅，最多 50 份，UUID 文件名白名单校验）、`proxy-lock`（保护标记）、`proxy-resume.json`（最多 16 KiB 的恢复意图）、`core/`（mihomo 运行配置/缓存目录）。 |
| 外部应用私有下载目录 | 优先 `getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)`，不可用时退回 `filesDir/downloads`；下载退后台自动暂停，跨进程重启会保留任务记录并把未完成任务置为 `paused`、删除未完成片段并重置进度，用户继续时重新校验服务器后从头下载。 |

### 5.3 可信界面本地存储

双端共用 React 界面把非敏感偏好保存在受信任界面的 `localStorage`（Windows 位于 Chromium 用户配置，Android 位于启用 DOM Storage 的界面 WebView），这些键本身不写入原生快照；其中 `mica.start.v1` 可在备份界面主动勾选后作为 `startSettings` 导出/恢复，其余键不随资料备份导出：

| 键 | 内容与边界 |
| --- | --- |
| `mica.start.v1` | 普通首页布局、预设或自定义壁纸、最多 12 个快捷网站；读取原值上限 820000 字符，自定义壁纸为应用重编码的 JPEG data URL 且不超过 700000 字符。 |
| `mica.site-icons.v1` | 普通来源图标缓存，按 origin 保存 PNG data URL；最多 64 个、单个图标不超过 12000 字符、原值不超过 900000 字符，只保留仍出现在普通浏览足迹中的 origin。 |
| `mica.watch.v1`、`mica.rememberVideo` | 继续观看进度最多 80 条、原值不超过 750000 字符，只保留仍位于普通浏览足迹中的 URL；后者保存记录开关。 |
| `mica.reader-style.v1` | 阅读模式字号 14–32 px、三档行距、字体开关与 `auto`/`sand`/`slate` 纸色。 |
| `mica.sidebar.v1` | Windows 侧栏宽度 214–368 px 与收起状态。 |

### 5.4 跨端备份格式（`mica-backup-v2`）

- 普通备份 payload 上限 **6 MiB**；加密容器上限 **8 MiB**，导入选择/读取文件也以 **8 MiB** 为硬上限；两端互导，与 0.8.0/0.8.1 格式兼容（0.8.2 未改格式）。
- 加密容器：口令 8–128 位；PBKDF2-HMAC-SHA256（120,000 次迭代）派生密钥，salt 16 字节、IV 12 字节、AES-256-GCM 认证标签 16 字节附于密文末尾；口令遗忘无法找回。
- 分类：收藏、足迹、搜索记录、密码本（仅加密完整备份且密码本未锁定时导出）、用户脚本、界面设置、首页。除密码本外，勾选的类别也能写入普通明文 JSON。
- 资料按网址、搜索词或记录 ID 去重，保留本机版本。`scripts` 保存 ID、源码、开关和已缓存的依赖（`requires` 中的 URL、正文与 SHA-256），不含独立的 GM 键值库。新增脚本沿用备份的开关；正式写入时还需校验脚本和依赖，以实际回执为准。
- `settings` 与 `startSettings` 为覆盖项，恢复时默认不勾选。后者把普通首页的布局、快捷网站和壁纸作为一组，自定义图片为应用重编码后的 JPEG 数据 URL。原生回传后由界面验证并写入 `mica.start.v1`，与原生资料事务分开，保存失败单独报告。详见[测试手册 §5.6](testing.md#56-脚本与首页双向迁移)。
- 设置恢复的 DNS 时序：Windows 在 `applyBackup` 内等待 `dispatch("settings")`，DNS 校验失败会在回执的 `settingsError` 中体现；Android 的 `updateSettings` 先保存其余设置并异步调用 `applyDnsAsync`，DNS 结果不阻塞 `applyBackup` 回执，失败后回退并以 toast 提示。因此较早返回的 `settingsRestored=true` 不代表 DNS 已校验成功。
- 导入前在原生内存暂存选中文件（5 分钟有效；`previewBackup` 不消费 token，`applyBackup` 在解析前消费，失败后不能复用同一 token）并预览条数；密码本锁定或系统加密不可用时禁止导出完整备份；无痕下禁止导入与导出。

## 6. 安全与隐私边界

- **桥的来源与权限收敛**：网页标签永远拿不到 `window.mica`。Windows 在 `ipcMain.handle` 校验 `event.sender === mainWindow.webContents && event.senderFrame === mainWindow.webContents.mainFrame`；Android 校验 `UI_URL.equals(ui.getUrl())`、`raw.length() <= 3 * 1024 * 1024`（UTF-16 码元）、`requestId` 与 `action` 格式、`tabId` 与当前激活标签一致，并在无痕标签下拒绝收藏/历史/搜索词写入、密码本保存/删除、备份导入导出、下载、广告规则修改等动作。`openExternal` 双端都只允许打开 `https://github.com/smcloudcat/mica` 及其子路径（应用内跳转官方页面）。普通网页的自定义应用协议链接需原生弹窗确认，Windows 最多显示 320 字符、Android 最多显示 240 字符，超长截断；`file:`、`javascript:`、`data:`、`intent:` 与浏览器内部协议始终拦截。
- **无痕会话**：同一批无痕标签共享独立会话，最后一页关闭时清理并优先回到上次普通标签；普通标签切走本身不结束无痕会话。Windows 使用不持久化分区并在退出时最多等待 5 秒清理；Android 必须支持 `WebViewFeature.MULTI_PROFILE` 才允许开启，不能隔离就拒绝（不降级共用普通 profile）；Android 有无痕页期间禁用窗口截图与界面自动填充，最后一页关闭且普通界面绘制完成后恢复。无痕页禁用用户脚本、网页调试、收藏、下载与永久规则编辑。无痕不等于匿名或安全擦除。
- **广告拦截**：Windows 在分区 `ses.webRequest.onBeforeRequest`（仅 `http://*/*`、`https://*/*`）按顶层站点与目标主机判定，不过滤主页面与更新/独立下载请求；Android 在网页 WebView `shouldInterceptRequest` 判定子资源并阻断访问本地回环/`appassets.androidplatform.net` 的请求。Service Worker、部分重定向或页面内嵌请求可能不经过回调。
- **用户脚本**：共享页面主世界运行（能读取/修改所在网站数据），不是隔离扩展沙箱；Windows 的 `@run-at document-start` 由隔离 preload 在页面脚本前取回代码，再经 `webFrame.executeJavaScript` 注入页面主世界，隔离的只是取回链路。只给声明并确认的有限 GM 子集，不支持 `GM_xmlhttpRequest`、远程更新或 `@resource`；依赖脚本只在安装确认时从公网 HTTPS 下载并按 SHA-256 固定保存。
- **签名与更新**：发布 APK 使用固定持久 PKCS12 身份（指纹见 `resources/android-release-certificate.sha256`），`.dev` 包用独立 applicationId `cn.czzu.mica.dev` 与临时 debug key，二者互不覆盖。Windows 安装包**未做 Authenticode 代码签名**（用户已明确接受 SmartScreen 提示，项目不关闭系统保护或安装自签根证书）。应用内更新只读 GitHub `/releases/latest` 稳定通道，只提供官方发布页链接，从不静默下载或执行安装。
