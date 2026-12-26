# Mica 架构说明

本文描述当前代码库（对应 `0.8.2` / `versionCode 14`）的实际模块划分、线程模型、数据存储与安全边界。用户可见功能与限制以 [README](../README.md) 为准，原生桥协议细节见 [bridge-protocol.md](bridge-protocol.md)。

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
│ Windows：desktop/（Electron 45 主进程）         │ │ Android：MainActivity 等 Java 类 │
│ WebContentsView 标签视图 + session 分区        │ │ 网页 WebView（无痕用独立 profile）│
│ mihomo.exe 子进程（仅本应用分区走 127.0.0.1）   │ │ libmihomo.so（PROXY_OVERRIDE）   │
│ worker_threads 处理备份重计算                  │ │ operations / sender 单线程执行器 │
└───────────────────────────────────────────────┘ └──────────────────────────────────┘
```

界面来源与隔离：

- **Windows**：主窗口生产环境 `loadFile(dist/index.html)`（`file://`），开发模式（`--dev`）加载 `http://127.0.0.1:<端口>`。网页标签使用独立的 `WebContentsView`，主窗口预加载 `desktop/preload.cjs` 只把 `window.mica` 暴露给浏览器界面；网页视图使用 `desktop/page-preload.cjs`，不向网页暴露原生桥。
- **Android**：界面 WebView（`ui`）通过 `WebViewAssetLoader` 从固定地址 `https://appassets.androidplatform.net/assets/web/index.html` 加载 `assets/web/index.html`，响应头附带严格 CSP：`default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'`，并加 `X-Content-Type-Options: nosniff`。`shouldInterceptRequest` 对非 `trustedAsset` 请求一律返回 `blocked()`，`shouldOverrideUrlLoading` 与 `onPageStarted` 阻止界面 WebView 导航离开 `UI_URL`。只有这个 `ui` 注册了 `addJavascriptInterface(new AndroidBridge(), "MicaAndroid")`；网页 WebView 不注册桥，并移除 `searchBoxJavaBridge_`、`accessibility`、`accessibilityTraversal`。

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
| `backup.cjs` | `mica-backup-v2` 文档结构、分类规范化、设置白名单、PBKDF2/AES-GCM 加解密与合并去重（Windows 主进程在工作线程调用）。 |
| `session.cjs` | 会话序列化/解析（`SESSION_SCHEMA_VERSION`、上限 40 标签）。 |
| `history.cjs` | 访问记录累计次数、日期分组、搜索词记录（上限 500）规范化与删除。 |
| `adblock.cjs` | 内置约 10.5 万条离线广告域名表编译、域名匹配与白名单判定。 |
| `auto-sleep.cjs` | 自动休眠时间档位、域名白名单与到期判定（页面可休眠条件由原生层检查）。 |
| `userscripts.cjs`、`userscript-runtime.js` | 用户脚本元数据解析、`@match`/`@exclude-match` 匹配、`@grant` 校验、`@require` 规则与 GM 运行时（由原生预加载/注入包装执行）。 |
| `credentials.cjs`、`credential-form.js` | 密码记录规范化、上限 500 与网页表单读取/填充脚本（原生确认来源后注入）。 |
| `bookmark-html.mjs`、`chrome-bookmarks.mjs` | Netscape 书签 HTML 解析与 Chrome/Edge `Bookmarks` JSON 解析（最多 2000 条）。 |
| `reader.js`、`video.js`、`selection.cjs` | 阅读模式纯文本提取、普通视频控制辅助与选中文本搜索规则。 |

> 注意：Android 原生端不执行 Node 版 `shared/*.cjs`，而是由 `BrowserLibrary.java`、`BackupStore.java`、`MicaProxy.java`、`UserScripts.java` 等实现同一套规则（上限、去重、过滤、错误文案）。修改上限或合并/安全规则时，必须同时检查 `shared/`、Java 实现与两端测试，不能假设改一处两端同时生效。

### 2.2 Windows 原生模块（`desktop/`）

| 文件 | 职责 |
| --- | --- |
| `main.cjs` | 应用生命周期、主窗口与 `WebContentsView` 标签管理、普通/无痕 `session` 分区、`webRequest.onBeforeRequest` 广告拦截、分区级 `setProxy`、mihomo 子进程与 DNS 候选内核实测、`ipcMain.handle("mica:invoke")` 与 `dispatch(action, payload)`、右键菜单、快捷键、检查更新、各离线测试入口（`--smoke-test`、`--feature-test`、`--privacy-test`、`--media-test`）。 |
| `preload.cjs` | 通过 `contextBridge` 暴露 `invoke`（77 个 action 白名单）与 `onEvent`（监听 `mica:event`）。 |
| `page-preload.cjs` | 标签页隔离世界预加载，负责在页面脚本之前执行已启用的 `@run-at document-start` 用户脚本等受控逻辑。 |
| `backup.cjs`、`backup-worker.cjs`、`fs-txn.cjs` | 主进程把工作交给 `worker_threads` 的 `backup-worker.cjs`（`export` 构建与加密、`parse` 解析/预览/解密）；`fs-txn.cjs` 实现跨文件事务（先写同目录临时文件并落盘，再逐个换入，失败逆序回滚）。 |
| `library.cjs`、`history`（`shared/history.cjs`） | 收藏、文件夹、浏览足迹与搜索记录的内存模型与修订号维护，写盘用 `atomicJson`。 |
| `downloads.cjs`、`rate.cjs` | 下载任务（最多 100 条记录）、多连接分段/单流、暂停恢复重试、16 KiB 分块限速与最近 40 个采样速度曲线；下载变化只发 `downloads` 增量事件。 |
| `comfort.cjs`、`playback.cjs`、`page-save.cjs`、`page-tools.cjs` | 壁纸、阅读模式、Google 翻译入口、`favicon` 请求、视频画中画/控制、休眠执行、长截图/视口截图/PDF 导出。 |
| `sites.cjs`、`context-menu.cjs`、`vault.cjs` | 站点缩放与摄像头/麦克风会话权限、清理站点数据，网页/标签右键菜单，`safeStorage`（DPAPI）密码本存储。 |

### 2.3 Android 原生模块（`android/app/src/main/java/cn/czzu/mica/`）

| 类 | 职责 |
| --- | --- |
| `MainActivity` | 界面与标签 WebView 生命周期、`AndroidBridge`、`Tab` 模型、`snapshot()`/`buildSnapshot(full)`、`send()` 投递、各异步桥方法、设置/DNS/无痕会话/软键盘与视口状态协调。 |
| `BrowserLibrary` | 收藏（上限 2000、文件夹、修订号校验）、访问历史（上限与累计次数）与搜索词（上限 500）操作。 |
| `SessionState`、`TabWorkspace` | 会话恢复编码/解析与标签工作区辅助（固定顺序、恢复关闭栈等）。 |
| `MicaProxy` | `libmihomo.so` 进程与配置生成、本地 `127.0.0.1` mixed 端口、`WebViewFeature.PROXY_OVERRIDE` 代理应用/清除、外部控制器鉴权请求、`/dns/query` 实测、自定义 DNS 与代理切换/回退。 |
| `MicaDownloads`、`DownloadGate` | 下载任务与元数据（`downloads.json`）、前台限制与退后台暂停、暂停/继续/重试/清除完成项状态机、128 KiB/s–16 MiB/s 限速（16 KiB 块令牌桶）。 |
| `CredentialVault` | AndroidKeyStore 密钥（别名 `mica-password-vault-v1`，AES-256-GCM）加解密与公开元数据输出（`publicList` 不含密码）。 |
| `UserScripts` | 脚本元数据校验、安装确认、`@require` 下载与 SHA-256 固定、`userscripts.json` 与 `userscript-values.json` 原子保存、GM 存储配额。 |
| `BackupStore`、`BackupCrypto`、`BackupCommit` | `mica-backup-v2` 解析/合并/构建、加密容器、恢复事务提交（先原子替换 `userscripts.json`，再提交 SharedPreferences；偏好失败则回滚脚本文件且不改内存资料）。 |
| `AdBlock`、`PrivateSession` | 离线广告域名过滤（`shouldInterceptRequest` 子资源判定）与无痕临时 profile 清理（依赖系统 `MULTI_PROFILE`）。 |
| `SafeHttp` | 受限 HTTP 客户端（大小上限、超时、公网 IP 校验并固定解析结果、禁止跳转私网）、URL 与 DNS 参数校验、Gson 实例。 |
| `PageFind`、`PageImages`、`PageMotion`、`PageSave`、`PageTools`、`VideoRoom`、`AutoSleep` | 页内查找 token 校验、图标/图片处理、边缘滑动动画、长截图与打印 PDF、阅读/壁纸/分享参数检查、普通视频进度与控制、自动休眠判定。 |

## 3. 线程与并发模型

### 3.1 Windows

- **主进程**：负责窗口、`WebContentsView`、会话分区、网络拦截与原生对话框。`mica:invoke` 必须是 `mainWindow.webContents` 的 `mainFrame` 发起；应用进入退出阶段（`shutdownPhase !== "running"`）后只放行 `snapshot` 与 `viewport`。
- **备份工作线程**：`runBackupWorker` 通过 `new Worker(backup-worker.cjs, { workerData })` 执行导出构建/加密与导入解析/解密，主线程不阻塞在大备份序列化或 PBKDF2 上。恢复落盘走 `fs-txn.cjs` 跨文件事务，回执中失败类别会退回计数，内存资料保持导入前状态。
- **渲染进程**：`App.tsx` 初始先 `invoke("snapshot")`，随后用 `onEvent` 接收推送；用 `receivedSnapshot` 标志防止迟到的初始快照覆盖更新后的推送。`normalizeSnapshot` 对修订号未变的 `bookmarks`/`history`/`searchQueries` 复用 `previous` 的数组引用，从而命中 `library.ts` 的索引缓存。

### 3.2 Android

`MainActivity` 使用三个明确的执行域（0.8.2 后定型）：

1. **主线程（`main` Handler / `Looper.getMainLooper()`）**：
   - 所有 WebView 操作（`loadUrl`、`evaluateJavascript` 投递、`positionPages`、布局）与 UI 状态修改。
   - `AndroidBridge.postMessage(raw)` 是 `@JavascriptInterface`，可能由 WebView 桥线程调用，因此第一时间 `main.post(...)` 回到主线程解析与校验；同步动作直接在当前主线程回调里 `dispatch(action, payload)`。
   - 校验顺序：`ui != null && UI_URL.equals(ui.getUrl())`（请求来源必须是当前界面页）→ `requestId` 匹配 `r[0-9]{1,12}` 且 `action.length <= 40` → `payload` 必须是 JSON 对象 → 特定动作（`viewport`、`normalFrameReady`、`stopFind`）做迟到参数匹配后可直接返回 → 若 `payload` 含 `tabId` 且不等于当前 `activeId` 抛「标签页已切换，请重新操作」→ 无痕标签下禁止一组资料写入类动作（见协议文档）。
2. **`operations` 单线程执行器（`Executors.newSingleThreadExecutor()`）**：
   - 代理连接/断开/选节点、订阅导入/删除、下载创建、检查更新（`asyncDispatch`）。
   - 系统文件选择器返回后的备份导出构建/加密与写盘、备份预览解析、恢复解析与合并计算。主线程先 `captureBackupSnapshot()` 取资料快照，后台算完合并计划后回主线程提交，并核对 `bookmarkRevision`/`historyRevision`/`searchQueryRevision`/`credentialRevision` 未变化，否则拒绝并提示重新导入。
3. **`sender` 单线程执行器（0.8.2 新增）**：
   - `send(message)` 若被后台线程调用会先 `main.post` 切回主线程做 `destroyed/ui/ready` 快速判断，然后把 **Gson 序列化**（双重 `toJson`，见协议文档）放到 `sender` 执行，序列化完成后 `main.post` 执行 `ui.evaluateJavascript(call, null)`。
   - 单线程保证消息先后顺序与入队顺序一致；主线程只做入队与投递，不再同步序列化大快照。
   - 序列化读到的 `history` 行不能被原地修改：`onReceivedTitle` 改为新建 `LinkedHashMap` 复制行并替换 `history` 列表与所有引用同一对象的 `tab.lastVisit`，避免后台 Gson 读到半更新状态（`ConcurrentModificationException` 或脏读）。
   - Activity 销毁时 `destroyed = true` 并调用 `operations.shutdown()`、`sender.shutdown()`；`send` 外层捕获 `RejectedExecutionException` 等 `RuntimeException`，避免销毁期崩溃。

## 4. mihomo 内核与网络路径

- **进程与来源**：内核版本固定 `v1.19.35`（上游 commit `af0c8cd6fe314e01cad8bb6bfbe3df717262a1a0`），`npm run cores`（`scripts/fetch-cores.cjs`）同时校验官方压缩包 SHA-256 与解压二进制 SHA-256，并下载对应源码归档与 GPL 文本。Windows 通过 `extraResources` 打包 `mihomo/mihomo.exe`；Android 以 `libmihomo.so` 形式打包进原生库目录（`nativeLibraryDir/libmihomo.so`）执行。
- **流量范围**：两端都只对浏览器自身的流量设置本地 HTTP 代理 `127.0.0.1:<mixedPort>`：Windows 调 `partition.session.setProxy`（普通与无痕分区分别设置），**不修改系统代理**；Android 调 `ProxyController.setProxyOverride`（需 `WebViewFeature.PROXY_OVERRIDE`，并 `removeImplicitRules`），**不建立 VPN/TUN**。Android 不支持 `PROXY_OVERRIDE` 时不可启用网页代理覆盖。
- **控制器**：外部控制器只监听 `127.0.0.1:<随机端口>`，每次启动生成 24 字节随机 hex `secret`，请求带 `Authorization: Bearer <secret>`。
- **自定义 DNS 与回退**：两端共用同一策略——候选 DNS 先拉起独立候选解析实例并实测 `/dns/query?name=...&type=A`（超时约 8 秒），通过后才把网页代理/DNS 切过去并写入持久化设置。失败时：直连 DNS 模式清理候选并保留系统 DNS，代理模式恢复原代理配置；`default-nameserver` 与 `proxy-server-nameserver` 固定为 IP 形式的 DoH（`https://223.5.5.5/dns-query`、`https://1.12.12.12/dns-query`），避免 53 端口受限环境自举失败。
- **订阅安全**：只接受 HTTPS 订阅地址（带 `clash-verge/v2` 客户端标识协商 YAML）或粘贴的 Clash YAML `proxies`；拒绝 Base64 URI 与仅 `proxy-providers`；不执行订阅 `rules`/`dns`/`tun`/`scripts`；排除 `skip-cert-verify: true` 节点并显示排除数，若全部被排除则拒绝导入；`SafeHttp` / `core.cjs` 阻止私网/保留地址并在连接时固定已校验 IP。订阅与凭据目前以本机明文私有文件保存（`profiles/<id>.json`），未单独加密，需保护本机账户。

## 5. 持久化与数据布局

### 5.1 Windows（`app.getPath("userData")`）

可用启动参数显式指定独立配置目录（离线测试依赖此机制隔离真实资料）。JSON 写入均通过 `atomicJson` 临时文件替换：

| 文件/目录 | 内容 |
| --- | --- |
| `browser.json` | `{ bookmarks, settings }`（收藏与设置） |
| `history.json`、`search-queries.json` | 浏览足迹、搜索词记录 |
| `session.json` | 会话恢复（开启「恢复上次的标签页」时；普通标签顺序与最后选中项） |
| `adblock.json` | 广告拦截开关、自定义域名与白名单 |
| `site-zoom.json` | 各主机缩放比例（最近 200 个非默认项） |
| `downloads.json` | 下载任务元数据；下载文件默认写入 `userData/downloads` 或用户指定位置 |
| `passwords.enc` | `VaultStore` 用 Electron `safeStorage`（Windows DPAPI）加密的密码本；密钥不可用时锁定且不覆盖原文件 |
| `profiles/<id>.json` | 代理订阅节点缓存（最多 50 份） |
| `userscripts.json`、`userscript-values.json` | 用户脚本源码/元数据与 GM 存储值（损坏或超限时保留原文件并暂停写入） |

### 5.2 Android

| 位置 | 键/文件与内容 |
| --- | --- |
| SharedPreferences `mica-local-v1` | `bookmarks`（JSON 数组）、`history`、`searchQueries`、`settings`、`session`、`siteZoom`、`adBlock`、`credentialVault`（加密后的密码本文本，用 `.commit()` 同步落盘成功后才更新内存列表）。 |
| `filesDir/` | `userscripts.json`、`userscript-values.json`、`downloads.json`（下载任务元数据）、`profiles/<uuid>.json`（订阅，UUID 文件名白名单校验）、`core/`（mihomo 运行配置/缓存目录）。 |
| 外部应用私有下载目录 | 优先 `getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)`，不可用时退回 `filesDir/downloads`；下载退后台自动暂停，跨进程重启安全重新开始。 |

### 5.3 跨端备份格式（`mica-backup-v2`）

- 单文件上限 **8 MiB**；两端互导，与 0.8.0/0.8.1 格式兼容（0.8.2 未改格式）。
- 加密容器：口令 8–128 位；PBKDF2-HMAC-SHA256（120,000 次迭代）派生密钥，salt 16 字节、IV 12 字节、AES-256-GCM 认证标签 16 字节附于密文末尾；口令遗忘无法找回。
- 分类：收藏、足迹、搜索记录、密码本（仅加密完整备份且密码本未锁定时导出）、用户脚本、设置、首页快捷网站。普通备份不含密码本且为明文 JSON。
- 合并语义：**只新增去重、不覆盖已有记录**（同网址/同搜索词/同记录 ID 跳过）；设置与首页快捷网站默认不勾选。导入前必须先在内存中暂存选中文件（5 分钟有效、token 一次性使用、绑定当时修订号与标签）并预览条数；密码本锁定或系统加密不可用时禁止导出完整备份；无痕下禁止导入与导出。

## 6. 安全与隐私边界

- **桥的来源与权限收敛**：网页标签永远拿不到 `window.mica`。Windows 在 `ipcMain.handle` 校验 `event.sender === mainWindow.webContents && event.senderFrame === mainWindow.webContents.mainFrame`；Android 校验 `UI_URL.equals(ui.getUrl())`、`raw.length <= 3 MiB`、`requestId` 与 `action` 格式、`tabId` 与当前激活标签一致，并在无痕标签下拒绝收藏/历史/搜索词写入、密码本保存/删除、备份导入导出、下载、广告规则修改等动作。`openExternal` 双端都只允许打开 `https://github.com/smcloudcat/mica` 及其子路径（应用内跳转官方页面）。
- **无痕会话**：同一批无痕标签共享独立会话，最后一页关闭时清理并优先回到上次普通标签；普通标签切走本身不结束无痕会话。Windows 使用不持久化分区并在退出时最多等待 5 秒清理；Android 必须支持 `WebViewFeature.MULTI_PROFILE` 才允许开启，不能隔离就拒绝（不降级共用普通 profile）；Android 有无痕页期间禁用窗口截图与界面自动填充，最后一页关闭且普通界面绘制完成后恢复。无痕页禁用用户脚本、网页调试、收藏、下载与永久规则编辑。无痕不等于匿名或安全擦除。
- **广告拦截**：Windows 在分区 `ses.webRequest.onBeforeRequest`（仅 `http://*/*`、`https://*/*`）按顶层站点与目标主机判定，不过滤主页面与更新/独立下载请求；Android 在网页 WebView `shouldInterceptRequest` 判定子资源并阻断访问本地回环/`appassets.androidplatform.net` 的请求。Service Worker、部分重定向或页面内嵌请求可能不经过回调。
- **用户脚本**：共享页面主世界运行（能读取/修改所在网站数据），不是隔离扩展沙箱；只给声明并确认的有限 GM 子集，不支持 `GM_xmlhttpRequest`、远程更新或 `@resource`；依赖脚本只在安装确认时从公网 HTTPS 下载并按 SHA-256 固定保存。
- **签名与更新**：发布 APK 使用固定持久 PKCS12 身份（指纹见 `resources/android-release-certificate.sha256`），`.dev` 包用独立 applicationId `cn.czzu.mica.dev` 与临时 debug key，二者互不覆盖。Windows 安装包**未做 Authenticode 代码签名**（用户已明确接受 SmartScreen 提示，项目不关闭系统保护或安装自签根证书）。应用内更新只读 GitHub `/releases/latest` 稳定通道，只提供官方发布页链接，从不静默下载或执行安装。
