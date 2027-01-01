# Mica 原生桥协议

本文规定浏览器界面（`src/`）与 Windows 主进程（`desktop/`）、Android 原生层（`MainActivity` 等）之间的调用协议、快照增量契约与 action 清单。表格中的 action 支持矩阵由 `tests/docs.test.cjs` 自动与 `desktop/preload.cjs`、`desktop/main.cjs`、`MainActivity.java` 核对，改桥必须同步改本文档。

## 1. 界面侧接口

类型定义见 `src/types.ts`，实现见 `src/bridge.ts`：

```ts
interface NativeBridge {
  invoke(action: string, payload?: Record<string, unknown>): Promise<unknown>;
  onEvent(listener: (event: NativeEvent) => void): () => void; // 返回取消订阅函数
}
```

- 原生环境中 `window.mica` 存在，`bridge` 包装其 `invoke` 与 `onEvent`；新原生失败使用版本化、只含错误码的回包，失败经 `src/action-errors.ts` 归一为固定用户文案与 `code/action/retryable`，不附带原始消息或堆栈。兼容旧版字符串错误；不代表每个原生抛错点或部分成功回执都已迁移。取消的 `null/false` 不转成失败；普通浏览器预览时退化为 `preview`（`isPreview === true`），只模拟少量本地状态变更，不执行脚本、不保存真实密码、不做无痕隔离，调用其他能力直接抛出说明性错误。
- 仅界面预览可用 URL 参数 `?platform=android` 让 `previewState.platform` 为 `android` 以渲染 Android 外壳；这不模拟任何原生行为。
- 预览快照的 `version` 在 `src/bridge.ts`（和 `src/App.tsx` 的初始 `version`）中维护，发版切版本时需一并更新（见 [release-runbook.md](release-runbook.md)）。

### 1.1 稳定错误码

原生错误体为 `{ version: 1, code }`，不发送 `message`、路径、URL、口令、响应正文、cause 或堆栈。白名单固定为 `OPERATION_FAILED`、`INVALID_INPUT`、`DECRYPT_FAILED`、`VAULT_LOCKED`、`CAPACITY_EXCEEDED`、`STALE_DOCUMENT`、`NETWORK_BLOCKED`、`NETWORK_FAILED`、`TIMEOUT`、`PERMISSION_DENIED`、`DISK_FULL`、`SAVE_FAILED`、`ROLLBACK_FAILED`、`BRIDGE_UNAVAILABLE`。界面只接受数值版本 `1` 与精确白名单；未知码、坏格式及不兼容版本统一退回 `OPERATION_FAILED`，不从附带的远程文本推导错误码。动作名取本地发起调用，不采用回包中的动作名。

Windows 的 `shared/action-errors.cjs` 与 Android 的 `ActionErrors.java` 优先使用本地类型化异常；旧抛错点在原生边界按兼容规则映射固定码，未知错误收敛为通用失败。备份错口令/短口令/选择过期、密码本锁定/容量/写入、列表修订、翻译连接测试和部分代理保护守卫已显式给码。备份部分成功回执的 `errors[类别]` 与非空 `settingsError` 同样仅含 `{ version: 1, code }`；成功的 `settingsError` 为 `null` 或省略，不返回诊断原文。翻译任务进入 `error` 时，其内嵌 `error` 也仅为同一版本化错误体；不扩充既有 14 码。前端兼容旧字符串但仅用固定文案，不直接显示字符串。其他未逐一迁移的抛错点仍另批推进；兼容映射不能作为所有业务原因已完全结构化的证明。

恢复仍保留原有边界：回滚失败时需核对本机资料，不自动重试或继续替换设置。Android 较早返回的 `settingsRestored` 不代表 DNS 已成功，因此回执仅确认设置已提交，不把异步 DNS 结果算作同步完成。

`retryable` 仅是提示属性，不授权自动重发。写入、恢复、账号保存及代理断开后恢复仍由用户明确操作；重试成功仅清除同一动作/上下文的错误，迟到响应不改变新页的错误归属。取消文件选择仍成功返回 `null` 或 `false`，不编码为失败。

## 2. Windows 通道（Electron IPC）

- **预加载**（`desktop/preload.cjs`）：通过 `contextBridge.exposeInMainWorld('mica', ...)` 暴露：
  - `invoke(action, payload = {})`：先查本地 `actions` 白名单（当前 **85** 个 Windows action；第 6 节表格的 89 个为双端并集，另 4 个仅 Android；不在白名单直接 `reject(Error('Unknown action'))`），再 `ipcRenderer.invoke('mica:invoke', action, payload)`。成功值保持原样；保留字段 `micaError` 表示失败，预加载将其转换为仅含 `MICA_ACTION_ERROR_V1:<CODE>` 的受限 Error，避免 `contextBridge` 丢失自定义 Error 字段。界面 `bridge.invoke` 将该编号转换为 `ActionError`，不展示传输编号本体。
  - `onEvent(listener)`：订阅 `mica:event`，回调参数是主进程 `send(data)` 发来的 `data` 本体（即 `NativeEvent` 对象，不包 requestId）。
- **主进程接收**（`desktop/main.cjs`）：
  - `ipcMain.handle("mica:invoke", async (event, action, payload) => ...)` 校验：
    - `mainWindow` 存在且未销毁，且 `event.sender === mainWindow.webContents`、`event.senderFrame === mainWindow.webContents.mainFrame`（只接受浏览器主界面主框架，拒绝子框架或网页视图调用）；
    - 关闭阶段（`shutdownPhase !== "running"`）只放行 `snapshot`、`viewport`；
    - `action` 为字符串且 `length <= 40`；`payload` 若不是非数组对象则归一化为 `{}`。
  - 随后 `await dispatch(action, clean)`；`dispatch` 拒绝重叠的网络修改，但允许 `cancelProxyConnection` 先使正在连接的请求失效再等待所属清理；共处理 85 个 Windows 白名单 action，未知 action 抛 `"不支持的操作"`。
  - `dispatch` 开头的通用守卫：
    - `viewport` 迟到消息（非运行态、`tabId !== state.activeId` 或 `viewportRevision` 不一致）直接 `return null`；
    - `stopFind` 必须匹配当前 `tabId`/`viewportRevision`/`documentRevision`/`expectedUrl`/`token` 才执行停止，迟到清理永远不阻断新查询，且总是返回 `null`；
    - `payload` 若自有属性含 `tabId` 且 `payload.tabId !== state.activeId`，抛 `"标签页已切换，请重新操作"`；
    - 当前标签为无痕时拒绝修改收藏、历史、搜索记录、密码本、备份、下载与广告规则（含双端的 `moveBookmarks`、Windows 特有的 `importChromeBookmarks`）的动作，抛 `"无痕页不能修改收藏、历史、下载或过滤规则，请切换到普通标签页"`。
  - 校验失败与 `dispatch` 抛错都返回 `{ micaError: { version: 1, code } }`，不再把底层异常消息作为 IPC 拒绝正文。来源校验仍先于分发；拒绝来源为 `PERMISSION_DENIED`，退出阶段为 `BRIDGE_UNAVAILABLE`，格式错误为 `INVALID_INPUT`。`credentialHint` 的被动竞态仍返回 `null`；**不额外弹全局 toast**（避免无痕/切页后迟到错误泄漏到别的标签界面）。备份工作线程也只传版本化错误体，主进程解码后保留稳定码。
- **事件发送**：主进程 `send(data)` 在 `mainWindow` 存在且未销毁时调用 `mainWindow.webContents.send("mica:event", data)`。`toast` 类通知由 `notify(message, global)` 截断到 500 字符后发送 `{ type: "toast", message, global }`。

## 3. Android 通道（`@JavascriptInterface` + `evaluateJavascript`）

### 3.1 界面 → 原生（请求）

1. `src/bridge.ts` 生成自增 `requestId = "r" + (++seq)`，启动超时定时器：
   - 常规调用 **90,000 ms**：超时后从 `pending` 删除并拒绝 `ActionError('TIMEOUT', action)`；
   - 系统文件选择器/导出类 **300,000 ms**：`pickBookmarkFile`、`exportBookmarks`、`pickWallpaper`、`savePage`、`pickBackupFile`、`exportBackup`、`importCredentialCsv`。
2. 调用 `window.MicaAndroid.postMessage(JSON.stringify({ requestId, action, payload }))`（`payload` 默认 `{}`）。若 `postMessage` 同步抛错，立即 `clearTimeout`、从 `pending` 删除并 `reject`，不留泄漏定时器（`tests/bridge.test.cjs` 覆盖）。
3. `AndroidBridge.postMessage(String raw)`（`@JavascriptInterface`）：
   - 在桥调用线程先做快速拒绝：`raw == null || raw.length() > 3 * 1024 * 1024 || destroyed` 直接丢弃。这里 `String.length()` 统计 Java UTF-16 码元，不是 UTF-8 字节数；超过上限的报文不会收到错误回包，界面侧按动作最终走 90 s 或 300 s 超时。
   - `main.post(...)` 回主线程后依次校验：
     - `ui != null && UI_URL.equals(ui.getUrl())`，否则抛 `"请求来源无效"`；
     - `requestId` 匹配正则 `r[0-9]{1,12}`，`action` 长度 `<= 40`，否则抛 `"请求格式无效"`；`payload` 不是 JSON 对象时按空对象处理；
     - 迟到视口与查找清理：`viewport` / `normalFrameReady` 不满足 `viewportState.matches(payload, activeId)`，或 `stopFind` 不匹配当前页与 token 时，直接 `reply(id, null, null)`（返回成功 `null`，不报错）；
     - `payload` 含 `tabId` 且不等于当前 `activeId`：抛 `"标签页已切换，请重新操作"`；
     - 当前标签为无痕时调用 `bookmark`、`removeBookmark`、`removeBookmarks`、`editBookmark`、`moveBookmarks`、`pickBookmarkFile`、`importBookmarks`、`exportBookmarks`、`removeHistory`、`clearHistory`、`removeSearchQuery`、`removeSearchQueries`、`clearSearchQueries`、`saveCredential`、`removeCredential`、`exportBackup`、`pickBackupFile`、`previewBackup`、`applyBackup`、`cancelBackup`、`download`、`setAdBlock`：抛 `"请切换到普通标签页后再管理收藏、历史、下载或过滤规则"`；
     - 无痕保护窗口（`protectedWindow`）尚未结束或仍有其他无痕页时拒绝开启 `webDebugging`；
     - 开启 `webDebugging: true`（开发者模式下的会话 WebView 调试）走二次确认 `confirmWebDebugging`。
   - 分发方式（三类，对外协议一致）：
     - **专用异步方法**（文件选择器、页面脚本异步提取/注入、备份、壁纸等）：如 `readArticle`、`clearSiteData`、`videoControl`、`savePage`、`sleepTab`、`searchSelection`、`credentialHint`、`fillCredential`、`captureCredential`、`exportBackup`、`pickBackupFile`、`previewBackup`、`applyBackup`、`runUserScriptCommand`、`pickWallpaper`、`pickBookmarkFile`/`exportBookmarks`、`installUserScript`，以及特殊组合的 `settings`（含 `dns` 且未请求 `webDebugging: true` 时先剥离 `dns` 保存其余设置，再 `applyDnsAsync` 实测候选 DNS；`webDebugging: true` 走 `updateSettings` 与 `confirmWebDebugging`，若同时含 `dns` 则由 `updateSettings` 异步发起 DNS 校验且不等待完成）。
     - **`operations` 后台线程 `asyncDispatch`**：`download`（先请求通知权限）、`importProfile`、`removeProfile`、`connectProxy`、`disconnectProxy`、`selectNode`、`checkUpdate`、`checkNetworkPrivacy`。`cancelProxyConnection` 先在 UI 线程使排队/执行中的连接代次失效并持久化保护，再在同一后台队列停止所属内核、确认阻断路由；它不恢复直连。
     - **主线程同步 `dispatch`**：其余同步动作（`switch` 共 51 个 `case`），在 `switch` 之前先执行上述参数守卫。

### 3.2 原生 → 界面（响应与事件）

统一入口是 `window.micaReceive`，原生通过 `ui.evaluateJavascript(...)` 调用：

```java
call = "window.micaReceive&&window.micaReceive(" + SafeHttp.JSON.toJson(SafeHttp.JSON.toJson(message)) + ")";
```

- **外层 `message` 是 Map**：
  - 响应：`reply(requestId, result, error)` 生成 `{ requestId, result }`（成功）或 `{ requestId, error: { version: 1, code } }`（失败）。`replyFailure` 保留 Throwable 的类型化错误码；旧字符串回调在 `reply` 边界归类，二者都不发送原始文本。
  - 事件：生成带 `type` 字段的 Map（见第 5 节）。
- **序列化格式（重要约束，勿改）**：
  - 双重 `SafeHttp.JSON.toJson(...)` 的结果是 **一个 JS 字符串字面量**：内层 `toJson(message)` 生成 JSON 文本，外层 `toJson(...)` 把这个 JSON 文本编码成带引号和转义的 JS 字符串字面量。
  - `window.micaReceive`（`src/bridge.ts`）收到参数后执行 `const msg = typeof raw === 'string' ? JSON.parse(raw) : raw;`（同时兼容字符串与对象两种入参，便于测试直接注入对象）。
  - **为什么不能用内联 JS 对象字面量代替字符串**：0.8.2 开发中曾改为把 `message` 直接序列化成内联对象字面量嵌入 `evaluateJavascript`（让 `msg` 不经 `JSON.parse`），真机实测反而出现 3–5 倍假回归：`PERF_SNAPSHOT_OK ms` 从约 345 ms 恶化到 632.8 ms，开/关 40 标签 `closeMs` 恶化到约 5,489 ms。原因是超大内联对象字面量需要在 WebView JS 引擎里作为代码解析/编译，而字符串参数 + V8/WebView 优化的 `JSON.parse` 快得多。**保持「JSON 字符串参数 + 前端 `JSON.parse`」不变。**

### 3.3 界面侧分发与结果归一化

`window.micaReceive` 逻辑：

- 若 `msg` 含 `requestId` 字段：在 `pending` 中查找对应请求；找不到（已超时或被取消）直接忽略。找到则 `clearTimeout` 并删除，随后：
  - `msg.error` 非空 → 新对象经 `nativeActionError` 白名单校验，旧字符串经 `actionError` 兼容映射后拒绝。`pending` 保存本地动作名，错误绑定该动作；删除后迟到/重复回包不再次处理；
  - 否则 `resolve(msg.result ?? null)`。**原因：Gson 默认不序列化 `null` 值的 Map 条目**，所以原生 `result` 为 `null` 时 JSON 里会省略 `result` 键；`?? null` 保证调用方拿到 `null` 而不是 `undefined`（`undefined` 只保留给界面侧主动调用失败等语义）。
- 否则视为 `NativeEvent`，依次同步调用所有已注册的 `listeners`。

## 4. 快照契约与增量规则

### 4.1 `Snapshot` 字段

`src/types.ts` 中的 `Snapshot`：

| 字段 | 类型/含义 | 推送增量省略规则 |
| --- | --- | --- |
| `platform` | `"windows" \| "android" \| "preview"` | 每次携带 |
| `version` | 版本名（如 `0.8.4` 或 `0.8.4-dev`） | 每次携带 |
| `build` | 可选的构建身份：`schemaVersion:1`、基础 `version`、`id`、`builtAt`、`sourceSha256`、`channel:local/dev/stable`；缺失或校验失败不伪称稳定 | 双端原生新构建携带；旧版允许省略 |
| `runtime` | 软件版本：`applicationId`、`engine`、`engineVersion`；Windows 另含 `electron` | 双端新构建携带，不含用户资料 |
| `downloadCapabilities` | `maxItems`（Windows 100 / Android 200）、`maxBatch:100`、`commands` | 新构建携带；UI 单批始终不超过 100 |
| `tabs` | `Tab[]`（`id`、`title`、`url`、`isPrivate`、`pinned`、`sleeping`、`loading`、`zoom`、`documentRevision`、`canGoBack`/`canGoForward`、`blockedCount`、`scriptCommands` 等；Android `sleeping` 不含无痕和起始页） | 每次携带（上限 40，体积小） |
| `activeId` | 当前选中标签 ID | 每次携带 |
| `privateAvailable`、`adBlock`、`siteClearAvailable`、`viewportRevision`、`canReopen` | 无痕可用性、广告拦截配置快照、站点清理可用性、视口修订号、可恢复关闭页 | 双端每次携带（Windows 的 `privateAvailable` 与 `siteClearAvailable` 恒为 `true`；Android 按能力与当前状态计算） |
| `privateExitPending` | Android 无痕退出保护窗口状态（保护窗口尚未结束且已无无痕标签） | 仅 Android 每次携带；Windows 不携带 |
| `bookmarkRevision`、`historyRevision`、`searchQueryRevision` | 收藏、足迹、搜索记录修订号（每次数据变更递增） | **每次必带**（界面据此判断是否可复用旧数组） |
| `bookmarks`、`history`、`searchQueries` | 三大资料数组（上限分别 2000 / 5000 / 500） | **双端推送快照仅在首份、重载或对应修订号变化时携带**；主动查询始终完整，界面按修订号复用引用 |
| `credentialRevision`、`credentialsLocked`、`credentials` | 密码本修订号、锁定状态与元数据列表 `CredentialMeta[]`（**绝不含密码明文**） | 双端每次带修订号和锁定状态；推送仅在二者变化时带摘要，主动获取快照始终完整；锁定清空摘要 |
| `downloads` | `Download[]` 下载任务列表 | 快照内仍携带；下载进度等单独变更走 `downloads` 增量事件 |
| `scripts`、`profiles`、`proxy`、`settings` | 用户脚本摘要、订阅摘要（不含完整节点 YAML 细节之外的敏感内容，见 `Profile.summary`）、代理状态、设置对象 | 每次携带 |

`profiles[].selected` 为可选节点名元数据；新双端快照携带，供界面保留精确连接目标。它不是连接成功证据，当前路由仍以 `proxy` 为准；不新增节点地址、认证口令或完整 YAML。代理动作错误由面板独立持有，仅明确重试成功或关闭清除，无关成功和网络状态推送不清除。面板/标签所有者和请求序号隔离迟到回包。

Windows 快照的 `proxy.webRtcPolicy` 为 `disable_non_proxied_udp`，只表示网页视图必须采用的原生策略，与 `proxy.enabled` 无关。Android、预览及旧版本没有此字段，界面不显示已启用保护。网页和界面不能通过桥修改策略。

双端的 `settings.proxyKillSwitch` 和 `settings.proxyDnsProtection` 为默认开启的布尔偏好，只能在代理未连接且未拦截、未切换时更改。`proxy.killSwitch` 和 `proxy.dnsProtection` 反映这两项偏好；`proxy.secureDns` 表示已设置严格加密解析策略。`proxy.connecting` 或 `proxy.blocked` 为真时均拦截网络，此时 `proxy.enabled` 为假不代表可直连。拦截时不能更改 DNS，连接且启用 DNS 保护时只允许 HTTPS DNS 或留空。拦截期间或启用任一保护的代理连接期间，`importProfile` 拒绝 `url`，仍允许粘贴 `yaml`。

Windows 保留代理退出后，启动阶段先隔离网络，再自动恢复最后成功的订阅和节点；成功后才恢复标签。恢复过程复用 `proxy.connecting` 状态及网络配置互斥，不新增桥动作。默认保护下失败变为 `proxy.blocked`，不循环重试；主动 `disconnectProxy` 会持久化取消下次自动连接。

Android 读取恢复意图后先阻断 `SafeHttp` 和网页流量，待订阅加载完成后只尝试一次原订阅 UUID 与原节点名。记录损坏或找不到原节点时保持 `proxy.blocked`，不默认选第一个节点。启动恢复属于第 0 代；手动连接、节点切换和 DNS 修改在进入后台队列前记录当前代次。`disconnectProxy` 先写入取消意图并推进代次，旧请求即使仍在排队、等待控制器或准备回退 DNS，也不能再提交代理连接。退出应用保留最后一次成功目标，不等于主动断开。`proxy.enabled` 只表示本机代理路由就绪，不代表远端可达。以上流程不新增桥动作。

`Tab` 对象按平台产生以下字段；`src/types.ts` 中可选布尔字段缺省按 `false` 处理，界面只依赖该类型声明的字段，Windows 快照可能额外携带内部运行字段，不作为桥契约：

| 范围 | 字段 | 契约 |
| --- | --- | --- |
| 双端公共 | `id`、`title`、`url`、`loading`、`isPrivate`、`pinned`、`sleeping`、`zoom`、`documentRevision`、`canGoBack`/`canGoForward`、`scriptCommands` | `id`/`title`/`url` 是标签标识、标题与当前地址（起始页为 `mica://newtab`）；`loading` 为主框架加载状态；`sleeping` 在 Windows 仅表示已从会话恢复的普通懒加载页，在 Android 排除无痕与起始页。`zoom` 为 50–200 的整十数、默认 100（Windows 整页缩放、Android 文字缩放；普通页按主机持久化最近 200 个非默认项，无痕仅当前会话）。`documentRevision` 从 0 起，每次主框架开始新文档加载时递增，页面动作与迟到事件用它拒绝旧文档。`canGoBack`/`canGoForward` 来自原生导航历史。`scriptCommands` 是当前文档已启用用户脚本注册的 `{ id, caption }[]`，`id` 形如 `<脚本 UUID>:cN`，导航或禁用脚本后清空/移除。 |
| 双端按状态 | `error`、`blockedCount`、`pausedHost` | `error` 非空表示当前文档加载失败或被安全策略阻止（Android 空串省略）；`blockedCount` 是当前文档已拦截子资源次数（Android 每次必带、默认 0；Windows 首次主框架导航后出现并只对活动页做 120 ms 合并推送）；`pausedHost` 是当前无痕标签临时放行的顶层主机（Android 每次带空串默认值；Windows 仅在 `pausePrivateSite` 设置后出现）。 |
| 仅 Windows | `mediaPermission`、`audible`、`muted` | `mediaPermission` 仅对当前活动普通 HTTPS 页面返回 `ask`/`allow`/`block`/`denied`，其他标签、无痕页、非 HTTPS 页面以及加载中/错误页一律 `denied`；`allow` 由原生权限弹窗写入，`setSiteMedia` 只能切换 `ask`/`block`。`audible`/`muted` 读取当前普通标签 `webContents` 的音频状态，无痕恒为 `false`；Android 快照不含这三个字段。 |
| 仅 Android | `desktopMode` | 当前标签运行时的桌面网站开关，默认 `false`，由 `setDesktopMode` 切换并重载页面，不随会话持久化；Windows 快照不含此字段。 |

### 4.2 Android 增量推送与全量边界

`MainActivity.java` 中维护 `sentBookmarkRevision` / `sentHistoryRevision` / `sentSearchQueryRevision` / `sentCredentialRevision`（初始均为 `-1`），密码摘要额外比较锁定状态：

- `buildSnapshot(full)`：
  - `full == true` 或对应 `sent*Revision != *Revision` 时，把该数组的浅拷贝（`new ArrayList<>(...)`）放入结果并更新 `sent*Revision`；否则**不放入该键**。
  - 标签字段 `values` 每次重新构建（因此 `history` 中某行对象若被替换，`values` 不受影响；而 `history` 只有在 `historyRevision++` 后才重新下发）。
- `snapshot()`（供推送用）= `buildSnapshot(false)`：`changed()` 等状态变更触发的快照事件只发增量。
- 密码摘要由 `CredentialVault.PublicCache` 按修订号和锁定状态生成，只投影固定公开字段；同修订的完整查询复用不可修改的摘要列表及行，不重新解析全部网址。锁定清空缓存，解锁或修订变化重建；缓存不持有原始记录/密码，也不改变完整查询或增量推送的字段边界。资料数组仍为浅拷贝，后台序列化期间已生成的摘要不会被后续原生修改。
- **强制全量的两条边界**（改动时不要破坏）：
  1. `invoke("snapshot")`（`dispatch` 的 `case "snapshot": return buildSnapshot(true);`）始终返回完整快照；
  2. 界面 WebView `onPageFinished` 命中 `UI_URL` 时把四个 `sent*Revision` 重置为 `-1`，保证页面（重新）加载后的下一次推送一定是完整快照（界面刚加载时内存里没有任何 `previous` 数组）。
- `invoke("snapshot")` 的响应与推送事件可能乱序到达界面：Android 响应与事件都经同一个 `sender` 单线程按入队顺序序列化、`main.post` 投递 `evaluateJavascript`，但渲染进程首次加载仍用 `receivedSnapshot` 忽略迟到的初始 `invoke("snapshot")` 回复（一旦收到任何 `snapshot` 推送就忽略迟到的初始响应）。

**Windows 增量推送**：`snapshot(false)` 对三份资料和密码摘要各自比较已推送修订号（初始 `-1`，密码另比较锁定状态）。未变化不复制数组，也不把原始资料或密码通过 `...state` 混入结果；改变及清空分别发送新数组或 `[]`。主动 `snapshot()` 始终完整，主动查询不推进推送基线。`invoke("snapshot")` 查询重置下一次推送，避免新挂载监听器错过加载期推送后，把后续增量误当首份。可信界面 `did-finish-load` 同样重置并推送，过期窗口和关闭阶段不执行；窗口或内容已销毁时丢弃发送，不消耗基线。显式查询可能多带下一份完整数组，这是正确性边界，不宣称所有快照都恒为增量。两次冷启动及界面重载见[测试手册](testing.md)。

### 4.3 前端 `normalizeSnapshot`（`src/App.tsx`）合并语义

每次收到 `snapshot` 推送或初始 `invoke("snapshot")` 结果时执行 `normalizeSnapshot(snapshot, previous)`：

1. 先算 `sameBookmarks = previous !== undefined && previous.bookmarkRevision === snapshot.bookmarkRevision`（`history`、`searchQueries` 同理）。`initial` 占位状态的这三个修订号固定为 **`-1`**（哨兵值，表示「尚未收到真实快照」），因为双端原生资料修订号恒为 `>=0`、进程冷启动均从 `0` 起算——若占位值写成 `0`，冷启动首份全量快照（`revision=0` 但磁盘已有持久化收藏/足迹/搜索词）会被 `sameXxx` 误判为未变化，经第 3 步引用复用覆盖回占位空数组，导致面板误显示为空（0.8.2 增量推送曾引入此回归，`tests/snapshot-normalize.test.cjs` 与双端冷启动 E2E 已覆盖）。
2. 数组字段取值优先级：
   - `snapshot` 自带该数组（`Array.isArray(snapshot.xxx)`）→ 用新数组；
   - 缺省且 `previous` 存在且修订号相同 → 用 `previous.xxx`；
   - 其他情况（例如异常缺数组且修订号不同）→ 回退 `[]`（正常协议下不会发生，因为修订号变了原生必带数组，界面冷启动第一次又是全量）。
3. 若 `sameXxx` 为真，把 `next.xxx` 显式指回 `previous.xxx` 的**同一个数组引用**（即使快照里带了内容相同的数组副本），确保依赖引用相等/修订号的联想索引缓存（`src/library.ts`）命中。
4. 其余兜底：`adBlock` 缺省回退 `initial.adBlock`；`privateAvailable` / `credentialsLocked` 仅显式 `true` 时为 `true`；`searchQueryRevision` / `credentialRevision` 缺省为 `0`；`scripts` 缺省回退空数组。`credentials` 在双端推送中按修订号和锁定状态增量携带，主动 `snapshot` 始终完整；修订未变且前后均未锁定时复用 `previous.credentials`，异常缺数组回退空，锁定立即清空，解锁须带完整摘要。占位 `credentialRevision: -1` 避免冷启动修订 0 误空。`settings` 与 `initial.settings` 合并（避免老快照缺新设置键导致受控组件读到 `undefined`）。

### 4.4 下载增量事件

自 0.8.1 起，下载进度、暂停、恢复、移除等只改变下载列表的变更通过 `{ type: "downloads", data: Download[] }` 事件发送（Android 端有合并节流，避免高频进度刷屏；Windows 同样只发下载列表）。`App.tsx` 收到后执行 `setState(prev => ({ ...prev, downloads }))`，只替换 `downloads` 数组引用，其余快照字段与收藏/足迹数组引用保持不变，搜索联想不重算。

## 5. 原生事件（`NativeEvent`）

`src/types.ts` 定义的联合类型（Android 与 Windows 并集，个别事件只由一端发出）：

| `type` | 其他字段 | 说明 |
| --- | --- | --- |
| `snapshot` | `data: Snapshot` | 状态推送；双端遵循第 4 节的增量省略规则。 |
| `downloads` | `data: Download[]` | 下载列表增量更新（只替换 `downloads`）。 |
| `toast` | `message: string`, `global?: boolean` | 短暂提示条；`global` 表示不归属于某个标签上下文。错误类提示在界面多走内联持久提示（`actionError`），不依赖 toast。 |
| `ui` | `command`: `find` / `focusAddress` / `downloads` / `scripts` / `history` / `bookmarks` / `translate` / `translateSelection` / `backOverlay` / `escape` / `showTab` | 原生快捷键、菜单、返回手势或新标签/恢复后的界面指令：`find` 打开页内查找；`focusAddress` 聚焦并全选地址栏；`downloads`/`scripts`/`history`/`bookmarks` 收起抽屉并打开对应面板；`translate`/`translateSelection` 打开翻译确认面板，不读取或发送正文；`backOverlay` 依次关闭地址栏、抽屉、更多菜单、面板子层或查找栏；`escape`/`showTab` 收起抽屉、面板与查找栏并回到当前标签页（起始页也会响应 `escape`/`backOverlay` 关闭自身覆盖层）。 |
| `findResult` | `tabId`、`token`、`active`、`total` | 原生页内查找结果（只有 `token` 与当前查找会话一致才采用）。 |
| `siteIcon` | `tabId`、`documentRevision`、`url`、`icon` | 标签页 `favicon`（data URL）；无痕页不写入持久图标缓存。 |
| `bars` | `tabId`、`viewportRevision`、`documentRevision`、`hidden: boolean` | Android 页面交互导致的底栏/工具栏收起状态变化（带视口与文档修订号，迟到事件丢弃）。 |
| `immersive` | `tabId`、`viewportRevision`、`documentRevision`、`enabled: boolean` | 网页全屏浏览（隐藏浏览器栏）状态变化。 |

## 6. Action 完整对照表

下表由 `tests/docs.test.cjs` 校验（89 个唯一 action：81 个双端共有、4 个仅 Windows、4 个仅 Android）。`✓` 表示原生端会实际处理，`—` 表示该端桥不处理（Windows 会被 `preload.cjs` 白名单或 `main.cjs` 的 `default:` 拒绝；Android 会抛「不支持的原生操作」或「不支持的异步操作」）。

### 6.1 标签、导航与页面工具

| Action | Windows | Android | 说明 |
| --- | --- | --- | --- |
| `snapshot` | ✓ | ✓ | 获取完整快照（Android 调用 `buildSnapshot(true)`，强制带全部资料数组）。 |
| `viewport` | ✓ | ✓ | 上报/同步界面视口布局参数；视口修订号或标签不匹配的迟到消息静默返回 `null`。 |
| `showMoreMenu` | ✓ | ✓ | 普通网页上的非遮挡原生菜单，保留网页视图；收藏栏文件夹、溢出和右键菜单复用此入口。携带当前 `tabId`/`viewportRevision`、锚点 `x`/`y` 和最多 24 个 `{id,label}`，验证 ID 与文字；可携带 `bookmarkRevision` 绑定收藏修订，拒绝过期列表，打开后收藏改变则返回 `null`。原标签仍有效时返回选中 ID，取消或过期返回 `null`，不执行任意代码。 |
| `normalFrameReady` | — | ✓ | 界面普通布局完成绘制确认（配合无痕关闭后的保护窗口恢复截图与自动填充；迟到消息忽略）。 |
| `immersive` | — | ✓ | 切换网页全屏浏览（隐藏浏览器栏，不接管系统栏；按返回或 `back` 退出）。 |
| `newTab` | ✓ | ✓ | 新建并激活标签页，仅识别 `isPrivate`（若提供必须为布尔值，未传时继承当前标签的无痕状态）；Windows 与 Android 都忽略 `url`、`background`；普通与无痕合计最多 40 个，成功返回新标签 ID；Android 在 WebView 调试已开启或待确认时拒绝新建无痕标签。 |
| `switchTab` | ✓ | ✓ | 必带 `id`，不存在则拒绝；带 `expectedUrl` 时当前与目标标签都必须为普通页且目标网址完全匹配，否则拒绝迟到切换；成功返回 `null`。 |
| `closeTab` | ✓ | ✓ | 必带 `id`；关闭普通网页会进入恢复关闭栈，最后一个标签关闭后自动补普通起始页，关闭活动无痕末页时优先回到上次普通标签；Windows 对未知 `id` 为 no-op，Android 拒绝，成功返回 `null`。 |
| `closeTabs` | ✓ | ✓ | `mode` 为 `others`/`right` 时必须带目标 `id`，`sleeping` 不需要；按 `mode`（其余普通页/目标右侧普通页/已休眠普通页）批量关闭，不批量关无痕；活动页或目标为无痕时拒绝，返回实际关闭数量。 |
| `closePrivateTabs` | ✓ | ✓ | 无参数；关闭全部无痕标签并触发无痕会话清理，没有无痕标签时为 no-op；关闭活动末页后回到上次普通标签（没有普通页则补起始页），成功返回 `null`。 |
| `setTabPinned` | ✓ | ✓ | 必带 `id` 与布尔 `pinned`；仅普通标签可固定，无痕拒绝；状态不变为 no-op，成功返回 `null`，固定后进入固定区、取消后回到未固定区首位。 |
| `moveTab` | ✓ | ✓ | 必带 `id` 与 `targetId`；目标须存在、不是自身且与源标签处于同一固定状态分组，否则拒绝；只调整顺序、不重新加载网页，成功返回 `null`。 |
| `reopenTab` | ✓ | ✓ | 需带当前 `tabId`；恢复最近关闭的普通网页（栈上限 10），返回新标签 ID，保留固定状态与相对位置，但不恢复表单与页内历史栈。 |
| `copyTabLink` | ✓ | ✓ | 必带 `id`；指定标签不存在或无痕时拒绝；把标签保存的 URL 原样写入系统剪贴板（Android 另 toast），成功返回 `null`。 |
| `navigate` | ✓ | ✓ | 必带非空 `input`（trim 后 ≤8192）；裸主机补 `https://`，非地址文本按当前默认引擎/模板搜索，支持 `@bing`/`@ddg`/`@duckduckgo`/`@google` 临时前缀；仅接受 HTTP(S) 或 `mica://newtab`，拒绝凭据、空值和其他协议；普通页只记录实际搜索词、不记录网址。Windows 成功无业务返回值（`undefined`），Android 返回 `null`。 |
| `back` | ✓ | ✓ | 无参数；后退一级，已到历史起点或页面未加载时为 no-op；Android 处于浏览器栏隐藏状态时只退出隐藏状态，本次不执行历史后退；成功返回 `null`。 |
| `forward` | ✓ | ✓ | 无参数；前进一级，已到历史终点或页面未加载时为 no-op；成功返回 `null`。 |
| `reload` | ✓ | ✓ | 无参数时重载当前普通网页（起始页为 no-op；Windows 对未加载的恢复标签为 no-op，Android 会重新加载其 URL），成功返回 `null`。Windows 如因 WebRTC 策略初始化失败没有创建视图，重试必须重新应用策略，通过后才能加载。`stop: true` 时仅当 `tabId` 为当前活动页、正在加载且可选 `expectedUrl` 匹配（Windows 还排除起始页）才停止；Android 也可取消等待启动路由的首次加载，尚未创建 WebView 不影响取消；迟到或不匹配为 no-op，始终返回 `null`。 |
| `findInPage` | ✓ | ✓ | 原生引擎页内查找（不向网页注入查找脚本；`query` 1–200 字符、`token` 1–64 位字母数字/连字符、`direction` 为 `start`/`next`/`previous`；`next`/`previous` 必须匹配当前查找会话；切页/重载清除查找词）。 |
| `stopFind` | ✓ | ✓ | 停止页内查找并清除高亮；需带 `token` 并匹配当前 `tabId`/`viewportRevision`/`documentRevision`/`expectedUrl`，迟到清理为无操作并返回 `null`。 |
| `setSiteZoom` | ✓ | ✓ | 设置缩放（50%–200% 的整十数；Windows 整页缩放，Android 文字缩放），普通页按主机记忆最近 200 个非默认值，无痕仅当前会话。 |
| `setDesktopMode` | — | ✓ | Android 专用；需当前页完整绑定与布尔 `enabled`，状态相同为 no-op；变化时清除查找、切换桌面 UA/视口设置并重载，返回 `null`（网站是否返回桌面布局由站点决定）。 |
| `setTabMuted` | ✓ | — | Windows 专用；必带 `id` 与布尔 `muted`，标签须存在、为普通页且已有 WebView（未加载或恢复页拒绝）；设置静音并推送快照，返回 `null`。 |
| `videoControl` | ✓ | ✓ | 需当前普通网页绑定 `tabId`/`viewportRevision`/`documentRevision`/`expectedUrl`，且无痕页拒绝；Windows 支持 `sample`、`seek`、`pip`、`fullscreen`，Android 桥仅支持 `sample`/`seek`（全屏与画中画由播放器手势和 `VideoRoom` 处理）。`seek` 需有限 `seconds`/`duration` 且 `1≤duration≤604800`、`0≤seconds<duration`；`sample`/`seek` 返回 `{ position, duration, playing }` 或 `null`，`pip`/`fullscreen` 成功返回 `true`，不可用时拒绝；Android `videoControl` 4.5 s 未回包按 `null` 处理。不解析媒体地址、不绕过 DRM。 |
| `copyLink` | ✓ | ✓ | 需当前普通网页完整绑定且无痕页拒绝；把当前 URL 写入系统剪贴板（原生执行，不依赖网页剪贴板权限；Android 剪贴板不可用时拒绝），成功返回 `null`。 |
| `shareLink` | — | ✓ | Android 专用；需当前普通网页完整绑定且无痕页拒绝；通过系统 `ACTION_SEND` 选择器分享完整 URL（可能含参数），面板不可用时拒绝，成功返回 `null`。 |
| `searchSelection` | ✓ | ✓ | 需当前普通网页绑定；原生读取选区，清洗控制字符并压缩空白后最多 200 字符，按当前默认搜索引擎记录查询并打开新普通标签，空选区或无痕页拒绝。Windows 返回新标签 ID，Android 返回 `true`；Android 读取超过 4 s 或已有读取请求时拒绝/超时。 |
| `sleepTab` | ✓ | ✓ | 需 `id`（待休眠后台标签）及当前页绑定 `tabId`/`viewportRevision`/`documentRevision`/`expectedUrl`；仅普通、非固定、非起始页、已加载、无输入控件（`type="hidden"` 除外）/可编辑区域/iframe/object/embed、无全屏或画中画、音视频均暂停或结束且未发声的后台页可休眠。Windows 成功返回 `true`，不满足直接拒绝；Android 初始不满足拒绝，异步检查期间变化返回 `false`，成功返回 `true`，4 s 超时或处理失败返回错误。 |
| `window` | ✓ | ✓ | Windows 必带 `command` 为 `minimize`/`maximize`/`close`（`maximize` 在已最大化时还原），无效命令拒绝、成功返回 `null`；Android 无自绘窗口按钮，作为兼容 no-op 忽略命令并返回 `null`。 |

Windows 网页播放器自身的 HTML 全屏通过原生 `enter-html-full-screen` / `leave-html-full-screen` 处理，不经过 `videoControl`，因此当前无痕页也可使用播放器按钮。仅活动、可见、存活的 HTTP(S) 网页及其真实框架可请求；Chromium 仍要求用户手势和 iframe 授权，`automatic-fullscreen` 保持拒绝。退出或标签生命周期变化时恢复布局和进入前的窗口模式；不新增 action、快照字段或持久化权限。离线验收见[测试手册 §2.1.7](testing.md#217-windows-网页视频全屏)。

### 6.2 收藏、足迹与搜索记录

| Action | Windows | Android | 说明 |
| --- | --- | --- | --- |
| `bookmark` | ✓ | ✓ | 收藏或取消收藏当前/指定 HTTP(S) 页面；可选 `url`（缺省当前页）、Windows 可选 `title` ≤160，无痕拒绝、非 HTTP(S) 或内部页面拒绝；收藏达到 2000 条时拒绝新增。新增插入列表首位，已有网址再次调用即取消；返回 `true` 表示新增、`false` 表示取消收藏。 |
| `removeBookmark` | ✓ | ✓ | 按 `url`（缺省当前页）删除单条收藏；可带 `revision` 校验，列表已变则拒绝并提示重试；返回 `true` 表示已删除、`false` 表示不存在，成功后推送快照。 |
| `removeBookmarks` | ✓ | ✓ | 必带 `revision` 与 `urls`（非空、不重复、每条 ≤8192、均须存在，单次 ≤2000）；无痕拒绝；整批校验后一次删除并递增修订号，返回删除后的收藏总数。 |
| `editBookmark` | ✓ | ✓ | 必带 `revision` 与已存在的 `url`，修改标题或所属单层文件夹，网址与时间保持不变（`title` ≤160、`folder` ≤40 字符，禁止控制字符，去首尾空白，留空回未分类）；单条记录替换并递增修订号，成功返回 `null`。 |
| `moveBookmarks` | ✓ | ✓ | 双端支持；必带 `revision` 与 `urls`，整批校验后把多条所选收藏移动到目标文件夹（`folder` ≤40 字符，留空清除文件夹，不新增收藏）；返回移动后的收藏总数。安卓保存先持久提交，失败回滚旧值再回复；回滚失败停止后续收藏写入及备份恢复，需先核对资料。 |
| `pickBookmarkFile` | ✓ | ✓ | 打开系统文件选择器选取收藏 JSON 或 Chrome/Edge 书签 HTML（≤2 MiB、UTF-8，超时 300 s，绑定当前标签与收藏修订号）；成功返回 UTF-8 文本，取消返回 `null`，选择期间标签或修订号变化则拒绝。 |
| `importBookmarks` | ✓ | ✓ | 界面预览先解析导入文件，跳过无效项、本机已有项与文件内重复项，并预检合计不超过 2000；用户确认后原生合并校验要求 `revision` 与非空 `records`，原始合计不超过 2000，记录须为有效 HTTP(S)（≤8192、无凭据/内部地址）、标题 1–160、文件夹 ≤40、`time` 为 1–8640000000000000 的整数且与现有/文件内 URL 不重复。原生拒绝重复记录或超限，任一失败不写入；成功返回 `null`，只新增有效 HTTP(S) 且不覆盖已有收藏。 |
| `importChromeBookmarks` | ✓ | — | Windows 只读读取本机 Chrome／Edge 的 `Bookmarks` 文件导入（不改原浏览器数据，忽略根目录，最多 2000 条）。 |
| `exportBookmarks` | ✓ | ✓ | 导出 Mica 收藏 JSON（`format: "mica-bookmarks-v1"`，仅含收藏、未加密、输出文件 ≤2 MiB；要求收藏修订号匹配并绑定发起时的普通标签，超时 300 s）；Windows 以 `wx`/`0o600` 独占写入并要求 `.json` 后缀，成功返回导出条数，取消返回 `null`。 |
| `removeHistory` | ✓ | ✓ | 必带 `revision` 与 `indices`（非空、不重复整数且在界内；索引指向原生快照原序号，不是筛选后的行号）；校验通过后删除指定访问记录，并同步移除「恢复关闭页」栈中匹配的网址（不动收藏与已开标签），成功返回 `null`。 |
| `clearHistory` | ✓ | ✓ | 必带 `revision`；校验通过后清空访问历史并清空恢复关闭栈，成功返回 `null`。 |
| `removeSearchQuery` | ✓ | ✓ | 必带 `revision` 与 `index`（界内整数）；按原生快照原序号删除单条搜索词记录，成功返回 `null`。 |
| `removeSearchQueries` | ✓ | ✓ | 必带 `revision` 与 `indices`（非空、不重复整数且在界内）；按原生快照原序号批量删除搜索词记录，一次校验、一次递增修订号，成功返回 `null`。 |
| `clearSearchQueries` | ✓ | ✓ | 必带 `revision`；清空全部搜索词记录并推送快照，成功返回 `null`。 |

收藏面板的导入、导出、编辑、移动与删除分别保留错误，原生原因仍使用 §1.1 的稳定编号；无关成功或取消选择器不清除旧错误。失败保留尚有效的选择、文件夹目标及编辑草稿，导入重试须重新选择来源并预览，删除重试须按当前修订重新勾选和确认。单条编辑/移动的“重新核对”只更新确认修订，不会保存。选择器及 Chrome 导入确认绑定标签、网址、文档与收藏修订，开始导航即拒绝旧请求；前端另按面板/文档所有者忽略迟到回包，同步互斥避免重复提交。忽略回包不等同撤销已开始的原生写入。回执类型/计数不符时提示结果待核对，不宣称成功或一定未写入；Android `ROLLBACK_FAILED` 阻止后续收藏写入和备份恢复，重启前应先核对资料。

### 6.3 密码本、隐私与站点权限

密码本共同边界：最多 10000 条；手动保存的 `url` 必须是 HTTP(S) 地址（去 fragment、≤2048 字符），`label` ≤80、`username` ≤200、`note` ≤500、`password` ≤512 且不含控制字符。加密密码库的读写大小上限双端均为 8 MiB，超过时拒绝保存而不修改原记录；完整备份仍独立受 6 MiB 内容与 8 MiB 容器限制。更新已有 `id` 时省略或传空 `password` 会保留原密码，新建必须提供非空密码。`saveCredential` 需 `revision` 与 `credential` 对象并返回 `{ id }`；`fillCredential` 返回 `{ filledUser, filledPassword, hasPasswordField, label }`；`captureCredential` 返回 `{ url, label, username, password }`（超长拒绝，不截断）；`copyCredential` 返回 `{ label }`。密码库锁定或解密失败时拒绝所有密码读写。

备注可含换行，CRLF/CR 规范化为 LF，其他控制字符与双向覆盖字符仍拒绝；多行备注随密码库加密及完整备份往返保留。用户名与密码保留首尾空格，不把两个实际不同的账号合并。CSV 导入在原生层使用成熟 CSV 解析器，不按逗号简单切分，不把文件原文、记录内容或路径放入错误消息。

CSV 校验显式区分 `INVALID_INPUT` 与 `CAPACITY_EXCEEDED`；确认过期或发起标签开始导航后返回 `STALE_DOCUMENT`，绑定包含发起时的网址与文档修订号，不只比较标签 ID。Windows 导入提交不再覆盖密码库的 `VAULT_LOCKED`、`DISK_FULL`、`PERMISSION_DENIED` 等原因；Android 文件读取与确认提交保留类型化原因。取消仍只返回 `null`，不写入或伪造成功回执。界面只接收非负整数、各项合计等于 `total` 且不超过 10000 的计数；缺失/异常回执要求先核对密码本，不声称写入一定未发生。

删除的 `id` 为 8–64 位字母、数字或连字符，无效编号为 `INVALID_INPUT`，记录已删除为 `STALE_DOCUMENT`。密码本面板的导入/删除错误分别保存，不因无关成功清除；重新导入重新选文件，删除重试先重新确认当前记录和修订号，不直接重放删除。关闭面板、换标签或文档更换后丢弃旧界面回包，不把这一归属保护当作原生操作已撤销。

密码页面操作仅允许顶层 HTTPS 或 HTTP 本机回环页；HTTP 的 URL 主机必须精确为 `localhost`、`127.0.0.1` 或 `[::1]`，例如 `http://localhost:3007/login`。局域网、普通 HTTP、`*.localhost`、伪装子域均拒绝。来源匹配保留协议、主机、端口，不在不同本机服务、别名或 HTTP／HTTPS 之间复用密码；新增草稿和提交保存保留原协议与端口。

| Action | Windows | Android | 说明 |
| --- | --- | --- | --- |
| `credentialHint` | ✓ | ✓ | 需要前台可见普通 HTTPS 或 HTTP 本机回环网页完整绑定（`tabId`/`viewportRevision`/`documentRevision`/`expectedUrl`）。只检查顶层页面当前聚焦的表单元数据，不读取字段内容；返回 `"login"`、`"register"` 或 `null`。密码库锁定、来源不符或没有合格表单时不提示。 |
| `credentialSubmission` | ✓ | ✓ | 当前普通 HTTPS 或 HTTP 本机回环页完整绑定，`operation:status/confirm/dismiss`。真实提交时原生内存暂存账号密码最多 90 秒；表单消失且未见错误时返回 `{id,origin,username,kind,previousId?}`，绝不返回密码。失败、重复密码、跨来源和过期不提示。`confirm` 需候选 `id` 与密码本 `revision`，确认后才加密新增／更新，返回 `{saved:true}`；关闭／切标签／退后台清理。 |
| `fillCredential` | ✓ | ✓ | 需当前普通网页完整绑定与记录 `id`，记录 URL 与顶层 HTTPS 或 HTTP 本机回环网页的来源必须一致（协议、主机、端口）；提示条带 `focused: true` 校验可见页面的当前聚焦表单。原生直接填入登录表单，不经界面明文、不自动提交。无痕页、锁定密码库、记录不存在或表单注入期间已有并发请求均拒绝；返回 `{ filledUser, filledPassword, hasPasswordField, label }`，页面切换、加载中或 Android 表单脚本 15 秒超时按错误拒绝。 |
| `captureCredential` | ✓ | ✓ | 只在界面主动请求后读取已输入的 HTTPS 或 HTTP 本机回环登录或注册表单，提示条带 `focused: true`。使用与 `fillCredential` 相同的页面绑定及并发限制，注册双密码不一致时拒绝。返回 `{ url, label, username, password }`，其中 `url` 仅为通过校验的完整来源加 `/`。超长拒绝，不截断；仅在确认流程暂存，不直接保存。 |
| `saveCredential` | ✓ | ✓ | 必带 `revision` 与 `credential` 对象并校验修订号（无痕页拒绝修改；版本过期整批拒绝）。提示条带 `focused: true` 再核对当前页面绑定、可见性、HTTPS 或 HTTP 本机回环来源及原账号。按 `id` 新增或更新，密码加密落盘成功才更新内存、递增修订号并推送快照；Windows DPAPI `safeStorage` 加密、Android Keystore AES-256-GCM 加密。返回 `{ id }`（新建新 ID，更新原 ID）。 |
| `removeCredential` | ✓ | ✓ | 必带 `revision` 与 `id`（无痕页拒绝修改；版本过期拒绝）。加密持久化成功后递增修订号并推送快照，成功返回 `null`。 |
| `copyCredential` | ✓ | ✓ | 必带 `id`；无痕、密码库锁定或记录不存在时拒绝。原生直接把密码写入系统剪贴板，不经界面 JS，提示及时粘贴；返回 `{ label }`。 |
| `copyDiagnostics` | ✓ | ✓ | 无需用户资料参数；原生复制白名单软件构建/运行时摘要，返回 `{copied:true}`。不含当前网址、账号、密码、路径或订阅；不自动上传。 |
| `importCredentialCsv` | ✓ | ✓ | 必带 `revision`；仅普通标签且密码库可用时打开系统文件选择器。读取 ≤2 MiB 的 UTF-8/BOM CSV，要求 `name,url,username,password` 表头，可选 `note`，允许调整列顺序；最多 10000 条。支持双引号转义、字段内逗号与多行备注，保留密码首尾空格。原生仅显示新增／重复／冲突／无效／超容量数量，经确认一次性加密保存；同一 HTTP(S) 来源及用户名保留已有或文件内首条，不覆盖冲突。绑定发起标签、密码修订号及 300 s 有效期，单次独占；取消不写入，Android 退后台取消确认。成功仅返回 `{ total, added, duplicate, conflict, invalid, capacity }`，取消返回 `null`，CSV 原文与密码不回传界面、网页或日志。 |
| `setAdBlock` | ✓ | ✓ | `enabled` 为布尔值，`custom`/`allow` 为数组，每组最多 256 条纯 ASCII 域名（不含协议、路径、端口或通配符，重复自动去重）；无痕页拒绝修改，临时按站点放行改用 `pausePrivateSite`。持久化后推送快照并返回含 `enabled`/`custom`/`allow`/`builtIn` 的配置对象（`builtIn` 为内置规则条数）。 |
| `pausePrivateSite` | ✓ | ✓ | 必带与当前活动无痕标签主机完全一致的 `host` 与布尔 `paused`；当前不是无痕页或页面已变化则拒绝。仅对当前无痕标签生效，不修改全局拦截设置，成功推送快照并返回 `null`。 |
| `setSiteMedia` | ✓ | — | Windows 专用，需当前普通 HTTPS 网页完整绑定；`mode` 仅允许 `ask`（恢复询问）或 `block`（阻止并撤销待确认提示，不终止既有采集），其他值拒绝。Android 及无痕默认拒绝媒体权限；成功推送快照并返回 `null`。 |
| `clearSiteData` | ✓ | ✓ | 需当前普通网页完整绑定与原生二次确认；Windows 清本地存储/数据库/Service Worker/Cache Storage，不含 Cookie、HTTP 缓存、历史或权限，且删除前再次核对页面与会话；Android 在 WebView 支持按站点删除时清理主域及子域的 Cookie、登录信息、缓存与本地站点数据，不支持时不回退全库清理且需核对页面与确认框 60 秒有效期；无痕页拒绝，均不删收藏/历史/下载文件。用户确认且清理成功返回 `true`，取消或过期返回 `false`，页面变化或原生不支持时返回错误。 |

### 6.4 备份、下载与页面保存

下载与页面保存约定：`download` 成功返回新任务 ID；`downloadBatch` 的每个任务 ID 为 1–64 字符。`savePage` 的 `format` 为 `png`/`pdf`，`viewport: true` 仅允许 PNG：Windows 长截图限 8192×30000 且不超过 2400 万像素、输出不超过 64 MiB、采集超时 20 秒，保存成功返回 `true`、取消返回 `false`；Android 长截图限 8192×30000 且不超过 1200 万像素并检查可用内存，PNG 保存成功/取消同样返回布尔值，PDF 只拉起系统打印并立即返回 `true`（不代表用户已完成保存）。`pickWallpaper` 成功返回 JPEG data URL（≤700000 字符），取消返回 `null`。

界面按 `downloadCapabilities.maxBatch` 串行分批（硬上限仍为 100），回执的 `changed+skipped` 必须等于当批数量。失败即停后续批次，不自动重放可能已执行但未收到回执的写入，保留未确认/未执行 ID 供用户显式重试；离开页面停止尚未发送的批次。搜索只匹配文件名，状态筛选后全选仅针对当前结果，改变筛选清除选择。清理完成项只删记录，原生文件删除边界不变。

| Action | Windows | Android | 说明 |
| --- | --- | --- | --- |
| `exportBackup` | ✓ | ✓ | 通过系统保存框导出 `mica-backup-v2` 或 `mica-encrypted-backup-v1`（加密需 8–128 位口令；密码库锁定时加密导出拒绝，但普通备份不含密码本且 payload ≤6 MiB，此时可导出且 `credentials` 为空数组；加密容器 ≤8 MiB；选择超时 300 s）。前端只在 `categories` 选中 `startSettings` 时传入首页对象，至少选中一个已知分类。Windows 以 `wx`/`0o600` 独占写入 `.json`，取消返回 `null`，成功返回 `{ file, bytes, encrypted, counts }`；`file` 为实际文件名而非路径，`counts.startSettings` 计整组（0 或 1），不是快捷网站数。Android 需前台且无未完成文件选择，绑定当前普通标签与收藏修订号；保存后读取文档提供方的显示名，无法取得可用名称时返回空字符串，界面只确认导出成功。 |
| `pickBackupFile` | ✓ | ✓ | 选择备份文件读入原生内存暂存（文件 ≤8 MiB、UTF-8，5 分钟有效；超时 300 s，取消返回 `null`）。Windows 仅暂存内存、校验 JSON 头；加密头返回 `{ token, encrypted: true, needsPassphrase: true }`，普通文件在后台解析并返回 `{ token, encrypted: false, needsPassphrase: false, exported, version, counts, diff }`，无效 JSON 立即清空暂存。Android 需前台，绑定当前普通标签与收藏修订号，结果先暂存到 `BackupStore.Selection` 并在 `onResume` 恢复前台后只消费一次；返回字段同 Windows。 |
| `previewBackup` | ✓ | ✓ | 必带暂存 `token`；加密文件需正确 `passphrase`（错误口令或文件损坏返回错误）。不消费 token，可在 5 分钟内重复预览（解析/解密在后台线程执行）；返回 `{ token, encrypted, exported, version, counts, diff }`。 |
| `applyBackup` | ✓ | ✓ | 在解析前一次性消费 token；解析失败、取消或提交失败后都不能复用同一 token，需重新选择文件。按所选类别导入；资料去重并走原生事务提交。返回 `{ added, skipped, duplicates, capacity, errors, settingsRestored, settingsError, startSettings? }`；各数据类别计数均为非负整数，`added + skipped` 等于预览有效数量，`duplicates + capacity ≤ skipped`，差额为未写入记录，脚本校验和存储过滤也计入跳过。`errors[类别]` 与非空 `settingsError` 仅含 `{ version: 1, code }`，不含原生文案；成功 `settingsError` 为 `null` 或省略。脚本同 ID 保留本机版本，新脚本保留备份的开关。界面设置另行处理：Windows 在回执前等待 DNS 校验；Android 先保存其余设置并异步校验 DNS，`settingsRestored` 不代表 DNS 已成功，界面只提示已提交。勾选首页时 `startSettings` 由前端校验后整组写入 `mica.start.v1`，不在原生资料事务内，须另报本地保存结果。回滚不完整时以 `ROLLBACK_FAILED` 标记并停止后续设置/首页写入；界面显示结果待核对、不提供立即重试。缺失或矛盾计数也不当作成功，不自动重放。 |
| `cancelBackup` | ✓ | ✓ | 主动取消并清空原生内存中暂存的备份内容与口令。 |
| `download` | ✓ | ✓ | 新建下载任务并返回任务 ID（仅 HTTP(S)、不接受自定义请求头；Android 在入口及每次重定向都校验公网主机并禁止 HTTPS→HTTP 降级，Windows 只做 HTTP(S) 语法校验并交给浏览器分区网络栈；任务记录上限 Windows 100 条、Android 200 条；Android 限应用前台且会请求通知权限）。Android 重启后会把未完成任务载入为 `paused` 并清空片段，继续时重新校验服务器并从头下载。 |
| `downloadAction` | ✓ | ✓ | 对单个下载任务执行 `pause`/`resume`/`retry`/`remove`（Android 还兼容 `action` 字段与 `cancel` 别名）；Windows 的 `resume` 可继续 `paused`/`failed`、`retry` 只重试 `failed`；Android 的 `resume`/`retry` 都会重新排队未完成且未运行的任务；移除只删除未完成片段并保留已完成文件；成功返回 `null`。 |
| `downloadBatch` | ✓ | ✓ | 批量执行 `pause`/`resume`/`retry`/`removeCompleted`（1–100 个不同任务 ID，每个 1–64 字符；分别只匹配 `queued`/`downloading`、`paused`、`failed`、`completed`；返回 `{ changed, skipped }`，清除记录不删除已完成文件）。 |
| `openDownload` | ✓ | ✓ | 必带 `id`，仅允许已完成且存在的任务文件；Windows 调用系统打开，文件不存在或打开失败抛错；Android 通过 `FileProvider` 调起系统选择器，无可用应用时 toast。成功均返回 `null`。 |
| `openFolder` | ✓ | ✓ | Windows 打开系统下载目录；Android 打开系统外部存储根目录。Windows 调用 `shell.openPath` 并返回 `null`；Android 无可用文件管理器时 toast 并返回 `null`。 |
| `savePage` | ✓ | ✓ | 必带当前普通网页绑定与 `format`（`png`/`pdf`）；可选布尔 `viewport` 为 `true` 时仅允许 `png` 可见区域截图，否则为长截图；无痕页拒绝。Android 桥请求超时 300 s、选择结果 270 s 过期，Windows 截图采集超时 20 s。Windows 保存对话框要求匹配扩展名，`png` 限 8192×30000、≤2400 万像素、输出 ≤64 MiB，临时文件以 `wx`/`0o600` 写入后原子改名，取消返回 `false`、保存成功返回 `true`；PDF 由浏览器打印为 A4 并校验 `%PDF-`。Android `png`/`png-viewport` 限 8192×30000、≤1200 万像素并检查 Bitmap 内存（每像素 4 字节加 16 MiB 余量），后台写 PNG，取消或过期返回 `false`；`pdf` 只拉起系统打印并立即返回 `true`，不代表用户已完成保存。 |
| `copyScreenshot` | ✓ | — | Windows 专用；必带当前普通网页绑定与 `viewport: true`，无痕页拒绝。把可见区域 PNG 截图写入系统剪贴板，成功返回 `true`。 |
| `pickWallpaper` | ✓ | ✓ | 通过系统文件选择器选取普通首页壁纸，绑定当前普通首页 `tabId`/`documentRevision`；成功返回 JPEG data URL（≤700000 字符），取消返回 `null`（Windows：≤12 MiB、单边 ≤16384、≤3200 万像素，仅 JPEG/PNG，按 1600/1200/900/640 逐级缩放重编码；Android：≤12 MiB、单边 ≤16384、≤6400 万像素，支持 JPEG/PNG/WebP/HEIF/HEIC/AVIF 且拒绝动画，具体解码取决于系统；缩放重编码 JPEG、不落文件路径；Android 选择器 300 s 过期且界面桥请求同为 300 s）。 |
| `readArticle` | ✓ | ✓ | 从当前普通网页本机提取正文用于阅读模式（共享提取脚本最多遍历 30000 个节点、深度 80，最多 800 段、10 万字符；Android 原始提取结果另限 620000 字符并设 15 s 超时；不保存正文，无痕页拒绝；返回 `{ title, paragraphs, truncated }` 或 `null`）。 |
| `translatePage` | ✓ | ✓ | 绑定当前普通网页的 `tabId`/`expectedUrl`/`viewportRevision`/`documentRevision`。`operation`: `status`/`start`/`cancel`/`restore`；`start` 必须 `confirmed:true`，`automatic:true` 还须原生已保存自动翻译授权；仅公开 HTTPS 主机，校验 `scope:page/selection`、`mode:bilingual/translated` 和 11 种目标语言（含 `zh-CN`/`zh-TW`/`en`/`ja`）。返回内存状态 `{status,total,completed,applied,truncated,scope,target,mode,error,text}`，空闲仅 `{status:idle}`。手动逐次或自动授权确认前不读取正文或联网；确认后仅发送文本，不发送 URL、Cookie、表单值。最多 160 段、40000 字符，每段／选区 ≤1200 字符，译文 ≤6000 字符，响应 ≤128 KiB，最多 2 并发、Google 单请求 20 s／AI 60 s、页面脚本 15 s 超时。在原页显示双语／译文，可停止与恢复；导航、切标签、路由变化中止任务，不回退直连。详见[内置翻译](translation.md)。 |
| `translationSettings` | ✓ | ✓ | `operation:get/save/test`。返回 `{provider,endpoint,model,hasKey,locked,autoTranslate,target,mode}`，不返回密钥。`save` 的 `settings` 配置 Google 或公开 HTTPS Chat Completions 接口、模型及可选 `apiKey`；留空保留同接口密钥，换地址需重新输入或 `clearKey:true`。系统加密单独保存，不进入快照／备份。自动翻译默认关闭，启用需 `confirmed:true`；后续 `translatePage` 的 `automatic:true` 仍由原生检查开关。AI 单请求上限 60 s。`test` 只发合成文本，返回 `{ok,elapsedMs}`，错误不含密钥或服务响应体。 |

翻译任务失败不会回退成 `idle` 或清零已确认进度。HTTP 401/403 为 `PERMISSION_DENIED`，429 为 `CAPACITY_EXCEEDED`，其他失败状态为 `NETWORK_FAILED`，不读取失败响应正文；超时保持 `TIMEOUT`。页面写回必须返回 `0..本批段数` 的整数；无效回执不增加 `completed/applied`，也不宣称完成。恢复必须返回布尔值；已有译文或未确认写回时，`false` 不能当作恢复成功，保留内存任务供显式重试。选区模式没有页面状态，允许恢复返回 `false`。

共享界面校验状态、计数与完成条件，只采纳当前文档和最新命令序号的结果；停止可取代尚在准备的启动，迟到的旧启动/轮询不能清除停止结果或把旧错误带到新页面。查询失败保留上次状态并单列“刷新状态”，它只查询、不重发正文；设置保存或其他成功操作不清除未解决的任务/操作错误。重新翻译仍先恢复再发送整批正文，不承诺仅重试失败段，可能再次消耗 AI 额度；不自动重放失败任务。

### 6.5 代理订阅、设置与更新

`settings` 常用字段边界：`theme` 取 `light`/`dark`/`system`；`connections` 取 `2`/`4`/`8`/`16`；`downloadLimit`（KiB/s）取 `0`/`128`/`256`/`512`/`1024`/`2048`/`4096`/`8192`/`16384`；`autoSleepMinutes` 取 `5`/`15`/`30`/`60`；`sleepAllow` 为最多 256 条纯域名；`searchEngine` 取 `bing`/`duckduckgo`/`custom`，自定义模板 ≤2048 字符、仅 HTTP(S)、不含账号密码且必须且只能有一个 `%s`；`dns` 最多 3 个不重复的公网 IPv4/IPv6、`tcp://公网 IP[:端口]` 或 HTTPS DoH 地址，总文本 ≤500 字符。`restoreSession`/`developerMode`/`webDebugging`/`autoSleep`/`edgeSwipe`/`autoHide` 为布尔值，关闭开发者模式会强制关闭 `webDebugging`。`bookmarkBar` 是双端默认开启的布尔显示偏好，非布尔输入忽略，持久化并可随普通或加密备份迁移。

| Action | Windows | Android | 说明 |
| --- | --- | --- | --- |
| `importProfile` | ✓ | ✓ | 导入订阅：HTTPS `url` 或粘贴文本 `yaml` 二选一，可选 `name`（Windows 去空白后 ≤60 字符，缺省「我的订阅」）、`format`（默认 `auto`，也可 `base64`、`aes`、`age`）和 `password`（UTF-8 ≤1024 B，无 CR/LF/NUL，解密密码或 AGE 私钥，不持久化）。支持 Clash YAML、URI 列表、Base64、Karing AES-128-CBC、AGE v1（scrypt 或 X25519）。解密失败不按明文重试。输入与转换结果各 ≤2 MiB、1–3000 个 `proxies`，拒绝仅 `proxy-providers`，排除 `skip-cert-verify` 节点并计入 `excludedUnsafeTls`；订阅上限 Windows 80 份、Android 50 份（后台执行）。Windows 返回 `{ id, count, excludedUnsafeTls }`，Android 返回含 `id`/`name`/`updated`/`count`/`excludedUnsafeTls`/`nodes` 的订阅摘要，均持久化后推送快照。 |
| `removeProfile` | ✓ | ✓ | 必带 `id`（Android 兼容 `profileId`）；两端在拦截或开启断线保护时拒绝删除当前订阅，需先明确断开。其余情况下若当前代理正使用该订阅先断开代理并删除私有缓存文件，推送快照后成功返回 `null`。 |
| `connectProxy` | ✓ | ✓ | 必带订阅 `id`（Android 兼容 `profileId`）；启动/配置 mihomo 内核，Windows 对普通/无痕浏览器分区、Android 对 WebView 与 `SafeHttp` 管理请求应用本地 `127.0.0.1` 代理；双端可用可选 `node` 指定当前订阅内的精确节点，缺省使用保存的 `selected`，无效节点拒绝且不回退第一个节点。成功后保存 `selected` 并返回 `null`；失败不覆盖上次成功恢复目标，节点切换失败后的显式重试用本动作重新连接原失败节点。 |
| `disconnectProxy` | ✓ | ✓ | 断开代理并清除 Windows 浏览器分区 / Android WebView 与 `SafeHttp` 的本地代理指向；两端先持久化取消下次自动连接，Android 同时使旧连接请求失效。若已保存自定义 DNS，随后启动并实测 DNS-only 本机解析内核（Windows 失败时清除已保存 DNS），Android 启动失败时也清除无效 DNS，未配置 DNS 才恢复纯直连（后台执行），成功返回 `null`。 |
| `cancelProxyConnection` | ✓ | ✓ | 取消尚未提交的代理连接/节点切换，不等同于断开或恢复直连。立即使本次请求失效，清除启动重连意图并保存阻断标记；停止所属候选内核、保持普通/无痕网页及管理/下载请求阻断，等待用户明确重新连接或确认恢复直连。无进行中的连接则返回 `null`，不能断开已成功提交的代理。重复取消不重复提交；成功返回 `null`，持久化/隔离失败只报稳定错误码。 |
| `selectNode` | ✓ | ✓ | 选择节点（后台执行）：Windows 必带 `node`，Windows 仅在代理已连接时校验当前订阅节点并立即切换重连，未连接时拒绝；Android 可用 `profileId`/`id` 与 `node`/`name`，Android 已连接时立即切换重连，未连接时仅把节点保存为所选节点。节点不存在时双端拒绝，成功后推送快照并返回 `null`。 |
| `settings` | ✓ | ✓ | 更新设置（主题、搜索与模板、连接数/下载限速、恢复会话、自动休眠、开发者模式等）。含 `dns` 时：Windows 先等待 `applyDnsSetting` 实测候选解析，再提交组合设置，失败时保存其余设置与回退 DNS 后报错；Android 在未同时请求 `webDebugging: true` 时先保存其余设置，再由 `applyDnsAsync` 后台实测 `/dns/query`，通过后才写入 DNS，失败回写原可用 DNS 并回传错误或提示。Android 的 `webDebugging: true` 需开发者模式开启且无痕清空后二次确认；若同时带 `dns`，走调试确认分支，`updateSettings` 会异步发起 DNS 校验且不等待其完成。 |
| `checkNetworkPrivacy` | ✓ | ✓ | 无参数。仅检查本机，不访问外部检测站。双端返回 `secureDns`、`armed`（存在重启保护标记）、`checkedAt` 毫秒时间戳和 `core`（本地节点选择是否一致，未连接时 Windows 返回 `null`，Android 省略）。路由值为 `proxy`、`blocked`、`system`、`dnsOnly`、`idle` 或 `failed`。Windows 返回 `normal` 和 `private` 路由、`rtc`（`restricted`、`idle` 或 `failed`）和 `quicOff`。Android 返回 `webView`（设置回调确认，不是分区读回）、`management`（应用内请求）、`downloads`（下载策略），不报告 WebRTC 或 QUIC。切换中拒绝，不返回 IP、节点名称或密钥。 |
| `checkUpdate` | ✓ | ✓ | 只读查询 GitHub `smcloudcat/mica` 的 `/releases/latest` 稳定通道元数据并校验发布页与对应平台安装包资产（后台执行，不下载安装包；响应体上限 1 MiB、Windows 请求超时 15 s；404 返回 `available: false` 与官方发布页、不报错；Windows 使用浏览器分区 `partition.fetch`，不带凭据、拒绝跳转，保护拦截时不发送请求；Android 使用 `SafeHttp`，在 DNS-only／代理模式下走本机代理）。 |
| `openRelease` | ✓ | ✓ | 用系统默认浏览器打开官方发布页：Windows 仅允许 `https://github.com/smcloudcat/mica/releases/` 子路径并直接打开；Android 缺省打开发布首页，仅允许首页或 `releases/tag/...` 且先弹窗确认。成功均返回 `null`。 |
| `openExternal` | ✓ | ✓ | 用系统浏览器打开外部链接，双端协议层都只允许 `https://github.com/smcloudcat/mica` 或其子路径；Windows 直接打开，Android 先弹窗确认。 |

### 6.6 开发者模式与用户脚本

用户脚本共同上限：最多 50 个；每个脚本源码不超过 256 KiB，元数据须在前 16 KiB 内结束；`userscripts.json` 与 `userscript-values.json` 文件上限分别为 16 MiB、8 MiB；`@match` 与 `@exclude-match` 各最多 64 条；`@require` 最多 6 条、单条 128 KiB、总计 256 KiB；每脚本 GM 值最多 256 个键、256 KiB，所有 GM 值合计 8 MiB。

| Action | Windows | Android | 说明 |
| --- | --- | --- | --- |
| `openDevTools` | ✓ | ✓ | Windows 在开发者模式开启时打开当前普通 HTTP(S) 网页的独立 DevTools（无痕、起始页或开发者模式关闭时拒绝）；Android 不提供内嵌 DevTools，无论开发者模式关闭还是开启都以错误拒绝，开启后的错误信息给出 USB 调试与 `chrome://inspect` 引导；临时 WebView 调试由 Android 通过 `settings` 的 `webDebugging: true` 二次确认开启。 |
| `previewUserScript` | ✓ | ✓ | 必带 `source` 字符串（非空且 ≤256 KiB UTF-8；首个非空白行 `// ==UserScript==`，元数据块在前 16 KiB 内以 `// ==/UserScript==` 结束，BOM 仅可在文件开头）。仅解析元数据、不执行代码，返回脚本名称、版本、说明、匹配/排除规则、`@grant` 子集、`@require` 列表与执行时机 `{ name, version, description, matches, excludeMatches, grants, requires, runAt }`。要求 `@name` 非空 ≤120 字符、1–64 条 `@match`（`@match` 与 `@exclude-match` 各 ≤64 条、每条 ≤512 字符），可选 `@version` ≤64（默认 `1.0`）、`@description` ≤500、`@namespace` ≤200、`@run-at` 为 `document-start`/`document-end`（默认）/`document-idle`、`@noframes` 无值、`@grant` 为 `none` 或 `GM_getValue`/`GM_setValue`/`GM_deleteValue`/`GM_addStyle`/`GM_addElement`/`GM_registerMenuCommand` 子集且 `none` 不可与 `GM_*` 混用、`@require` ≤6 条不重复公网 HTTPS（无凭据/片段、≤1024 字符，默认在确认安装时下载）。未知或重复单值元数据、控制字符与双向控制符均拒绝。 |
| `installUserScript` | ✓ | ✓ | 必带 `source` 字符串并按 `previewUserScript` 同规则解析；无痕页拒绝。原生弹窗逐项展示脚本名称、版本、说明、匹配/排除规则、GM 能力、执行时机、风险提示及 `@require` 列表并确认后才安装（默认禁用）；安装时校验存储未损坏且脚本数 <50；`@require` 在确认后下载（公网 HTTPS、最多 6 条、单条 128 KiB、总计 256 KiB、单条超时 20 s；校验 UTF-8、非 HTML 与最终重定向仍为 HTTPS）并按 SHA-256 固定保存，之后运行不再联网下载；Windows 原生安装期间互斥，Android 前台失焦或页面变化则拒绝确认。成功持久化后推送快照并返回脚本摘要 `{ id, enabled: false, ...metadata }`（`id` 为随机 UUID，成功返回脚本摘要，取消返回 `null`）。 |
| `setUserScriptEnabled` | ✓ | ✓ | 必带已安装脚本的 `id` 与布尔 `enabled`（无痕页拒绝）；不存在或状态字段非法时拒绝。持久化后推送快照并 toast 提示刷新网页，成功返回 `null`；只影响后续页面加载，关闭时清除该脚本的页面运行时 nonce，不撤回已执行脚本。 |
| `removeUserScript` | ✓ | ✓ | 必带已安装脚本的 `id`（无痕页拒绝，不存在则拒绝）；删除脚本并同时清除它的 `GM_*` 本机存储数据，清理页面运行时 nonce、推送快照并 toast 提示刷新网页，成功返回 `null`；不撤回已执行脚本。 |
| `runUserScriptCommand` | ✓ | ✓ | 无痕页拒绝；需当前普通网页完整绑定 `tabId`/`viewportRevision`/`documentRevision`/`expectedUrl`，`commandId` 为脚本 UUID 加 `:cN`（`c1`–`c199`）。命令须来自当前页面已注册且已启用、持有有效会话 nonce 的脚本；匹配文档会话有效时返回 `true`，否则返回 `false`。切页/重载、页面会话变化、命令执行异常或 Android 3 秒未返回按 `false` 处理。 |

## 7. 网页自定义协议与右键跳转（不经 `invoke`）

Windows 右键「查看网页源代码」与 `Ctrl+U` 仅由主进程从当前普通网页 URL 构造 Chromium 源码窗口，不接收网页传入的目标地址。右键检查、`F12` 和 `Ctrl+Shift+I` 首次可经原生确认开启 `developerMode` 并打开网页工具；默认取消，等待期间校验原标签、网址、文档和视口版本。无痕页、浏览器界面、加载中和错误页不提供目标。没有新增网页可调用的桥；上表 `openDevTools` 仍在模式关闭时拒绝，不代为开启。

网页内的自定义应用协议链接（如 `magpie://...`）由原生导航拦截处理，不走 `mica:invoke`：原生弹窗显示来源、协议与链接（Windows 最多 320 字符、Android 最多 240 字符，超长截断），用户确认后才交给系统关联应用；`file:`、`javascript:`、`data:`、`intent:` 与浏览器内部协议始终拦截，连续请求去重防刷窗。应用内地址栏与 `navigate` 仍只接受 HTTP(S)（或 `mica://newtab` 内部起始页）。网页内 `target=_blank`/`window.open` 弹窗继承来源的普通或无痕模式。

## 8. 新增或修改 Action 的检查清单

1. **Windows**：在 `desktop/preload.cjs` 的 `actions` 集合加名称，并在 `desktop/main.cjs` `async function dispatch` 的 `switch (action)` 中实现分支（必须显式 `case`，不要只靠外部函数而不进 switch 分支）。需要原生快捷键/菜单触发时发 `ui` 或对应 `NativeEvent`。
2. **Android**：在 `MainActivity.java` 的 `dispatch`、`asyncDispatch` 或 `postMessage` 异步分支中实现（`asyncDispatch` 只放 IO/内核/网络等可后台执行的逻辑，WebView 与 `Activity` 结果回调必须回主线程）。若无痕下应禁止，加入 `postMessage` 的无痕禁用列表（Windows 同步加 `dispatch` 顶部列表）。
3. **类型与界面**：在 `src/types.ts` 补充 `payload`/`NativeEvent` 相关类型（如新增事件类型），确认 `normalizeSnapshot` 与 `Snapshot` 修订号规则不会被新字段破坏；界面调用统一走 `bridge.invoke` / `bridge.onEvent`，不要直接访问 `window.MicaAndroid`。
4. **文档**：更新本文第 6 节对应表格行（保持 `| \`action\` | ✓/— | ✓/— | 说明 |` 格式，每个 action 恰好一行）。`tests/docs.test.cjs` 会在 `npm test` 中自动比对本文表格与三处代码（preload 白名单、main.cjs switch、Android 处理分支），不一致直接失败。
5. **测试**：在 `tests/` 补充 Node 测试（桥超时/清理/状态逻辑），原生行为改动补 Android JVM 测试或仪器化分支；Android 桥改动后务必在真机确认 `micaReceive` 报文仍是字符串参数格式。
