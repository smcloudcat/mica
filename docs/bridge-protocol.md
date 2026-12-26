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

- 原生环境中 `window.mica` 存在，`bridge = window.mica`；普通浏览器预览时退化为 `preview`（`isPreview === true`），只模拟少量本地状态变更，不执行脚本、不保存真实密码、不做无痕隔离，调用其他能力直接抛出说明性错误。
- 仅界面预览可用 URL 参数 `?platform=android` 让 `previewState.platform` 为 `android` 以渲染 Android 外壳；这不模拟任何原生行为。
- 预览快照的 `version` 在 `src/bridge.ts`（和 `src/App.tsx` 的初始 `version`）中维护，发版切版本时需一并更新（见 [release-runbook.md](release-runbook.md)）。

## 2. Windows 通道（Electron IPC）

- **预加载**（`desktop/preload.cjs`）：通过 `contextBridge.exposeInMainWorld('mica', ...)` 暴露：
  - `invoke(action, payload = {})`：先查本地 `actions` 白名单（当前 **77** 个，不在白名单直接 `reject(Error('Unknown action'))`），再 `ipcRenderer.invoke('mica:invoke', action, payload)`。
  - `onEvent(listener)`：订阅 `mica:event`，回调参数是主进程 `send(data)` 发来的 `data` 本体（即 `NativeEvent` 对象，不包 requestId）。
- **主进程接收**（`desktop/main.cjs`）：
  - `ipcMain.handle("mica:invoke", async (event, action, payload) => ...)` 校验：
    - `mainWindow` 存在且未销毁，且 `event.sender === mainWindow.webContents`、`event.senderFrame === mainWindow.webContents.mainFrame`（只接受浏览器主界面主框架，拒绝子框架或网页视图调用）；
    - 关闭阶段（`shutdownPhase !== "running"`）只放行 `snapshot`、`viewport`；
    - `action` 为字符串且 `length <= 40`；`payload` 若不是非数组对象则归一化为 `{}`。
  - 随后 `await dispatch(action, clean)`；`dispatch` 的 `switch (action)` 覆盖全部 77 个白名单 action，未知 action 抛 `"不支持的操作"`。
  - `dispatch` 开头的通用守卫：
    - `viewport` 迟到消息（非运行态、`tabId !== state.activeId` 或 `viewportRevision` 不一致）直接 `return null`；
    - `stopFind` 必须匹配当前 `tabId`/`viewportRevision`/`documentRevision`/`expectedUrl`/`token` 才执行停止，迟到清理永远不阻断新查询，且总是返回 `null`；
    - `payload` 若自有属性含 `tabId` 且 `payload.tabId !== state.activeId`，抛 `"标签页已切换，请重新操作"`；
    - 当前标签为无痕时拒绝修改收藏、历史、搜索记录、密码本、备份、下载与广告规则（含 Windows 特有的 `moveBookmarks`、`importChromeBookmarks`）的动作，抛 `"无痕页不能修改收藏、历史、下载或过滤规则，请切换到普通标签页"`。
  - `dispatch` 抛出的错误被包装为 `new Error(String(error?.message || "操作失败").slice(0, 300))` 重新抛出，由 IPC 传回渲染进程 Promise reject；**不额外弹全局 toast**（避免无痕/切页后迟到错误泄漏到别的标签界面）。
- **事件发送**：主进程 `send(data)` 在 `mainWindow` 存在且未销毁时调用 `mainWindow.webContents.send("mica:event", data)`。`toast` 类通知由 `notify(message, global)` 截断到 500 字符后发送 `{ type: "toast", message, global }`。

## 3. Android 通道（`@JavascriptInterface` + `evaluateJavascript`）

### 3.1 界面 → 原生（请求）

1. `src/bridge.ts` 生成自增 `requestId = "r" + (++seq)`，启动超时定时器：
   - 常规调用 **90,000 ms**：超时后从 `pending` 删除并 `reject(new Error('操作超时，请重试'))`；
   - 系统文件选择器/导出类 **300,000 ms**：`pickBookmarkFile`、`exportBookmarks`、`pickWallpaper`、`savePage`、`pickBackupFile`、`exportBackup`。
2. 调用 `window.MicaAndroid.postMessage(JSON.stringify({ requestId, action, payload }))`（`payload` 默认 `{}`）。若 `postMessage` 同步抛错，立即 `clearTimeout`、从 `pending` 删除并 `reject`，不留泄漏定时器（`tests/bridge.test.cjs` 覆盖）。
3. `AndroidBridge.postMessage(String raw)`（`@JavascriptInterface`）：
   - 在桥调用线程先做快速拒绝：`raw == null || raw.length > 3 * 1024 * 1024 || destroyed` 直接丢弃（注意：超过 3 MiB 的报文不会收到错误回包，界面侧最终走 90 s 超时）。
   - `main.post(...)` 回主线程后依次校验：
     - `ui != null && UI_URL.equals(ui.getUrl())`，否则抛 `"请求来源无效"`；
     - `requestId` 匹配正则 `r[0-9]{1,12}`，`action` 长度 `<= 40`，否则抛 `"请求格式无效"`；`payload` 不是 JSON 对象时按空对象处理；
     - 迟到视口与查找清理：`viewport` / `normalFrameReady` 不满足 `viewportState.matches(payload, activeId)`，或 `stopFind` 不匹配当前页与 token 时，直接 `reply(id, null, null)`（返回成功 `null`，不报错）；
     - `payload` 含 `tabId` 且不等于当前 `activeId`：抛 `"标签页已切换，请重新操作"`；
     - 当前标签为无痕时调用 `bookmark`、`removeBookmark`、`removeBookmarks`、`editBookmark`、`pickBookmarkFile`、`importBookmarks`、`exportBookmarks`、`removeHistory`、`clearHistory`、`removeSearchQuery`、`removeSearchQueries`、`clearSearchQueries`、`saveCredential`、`removeCredential`、`exportBackup`、`pickBackupFile`、`previewBackup`、`applyBackup`、`cancelBackup`、`download`、`setAdBlock`：抛 `"请切换到普通标签页后再管理收藏、历史、下载或过滤规则"`；
     - 无痕保护窗口（`protectedWindow`）尚未结束或仍有其他无痕页时拒绝开启 `webDebugging`；
     - 开启 `webDebugging: true`（开发者模式下的会话 WebView 调试）走二次确认 `confirmWebDebugging`。
   - 分发方式（三类，对外协议一致）：
     - **专用异步方法**（文件选择器、页面脚本异步提取/注入、备份、壁纸等）：如 `readArticle`、`clearSiteData`、`videoControl`、`savePage`、`sleepTab`、`searchSelection`、`fillCredential`、`captureCredential`、`exportBackup`、`pickBackupFile`、`previewBackup`、`applyBackup`、`runUserScriptCommand`、`pickWallpaper`、`pickBookmarkFile`/`exportBookmarks`、`installUserScript`，以及特殊组合的 `settings`（含 `dns` 时先剥离 `dns` 保存其余设置，再 `applyDnsAsync` 实测候选 DNS；`webDebugging: true` 走确认流程）。
     - **`operations` 后台线程 `asyncDispatch`**：`download`（先请求通知权限）、`importProfile`、`removeProfile`、`connectProxy`、`disconnectProxy`、`selectNode`、`checkUpdate`。
     - **主线程同步 `dispatch`**：其余同步动作（`switch` 共 51 个 `case`），在 `switch` 之前先执行上述参数守卫。

### 3.2 原生 → 界面（响应与事件）

统一入口是 `window.micaReceive`，原生通过 `ui.evaluateJavascript(...)` 调用：

```java
call = "window.micaReceive&&window.micaReceive(" + SafeHttp.JSON.toJson(SafeHttp.JSON.toJson(message)) + ")";
```

- **外层 `message` 是 Map**：
  - 响应：`reply(requestId, result, error)` 生成 `{ requestId, result }`（成功）或 `{ requestId, error }`（失败，`SafeHttp.error(error)` 提取可读信息）。
  - 事件：生成带 `type` 字段的 Map（见第 5 节）。
- **序列化格式（重要约束，勿改）**：
  - 双重 `SafeHttp.JSON.toJson(...)` 的结果是 **一个 JS 字符串字面量**：内层 `toJson(message)` 生成 JSON 文本，外层 `toJson(...)` 把这个 JSON 文本编码成带引号和转义的 JS 字符串字面量。
  - `window.micaReceive`（`src/bridge.ts`）收到参数后执行 `const msg = typeof raw === 'string' ? JSON.parse(raw) : raw;`（同时兼容字符串与对象两种入参，便于测试直接注入对象）。
  - **为什么不能用内联 JS 对象字面量代替字符串**：0.8.2 开发中曾改为把 `message` 直接序列化成内联对象字面量嵌入 `evaluateJavascript`（让 `msg` 不经 `JSON.parse`），真机实测反而出现 3–5 倍假回归：`PERF_SNAPSHOT_OK ms` 从约 345 ms 恶化到 632.8 ms，开/关 40 标签 `closeMs` 恶化到约 5,489 ms。原因是超大内联对象字面量需要在 WebView JS 引擎里作为代码解析/编译，而字符串参数 + V8/WebView 优化的 `JSON.parse` 快得多。**保持「JSON 字符串参数 + 前端 `JSON.parse`」不变。**

### 3.3 界面侧分发与结果归一化

`window.micaReceive` 逻辑：

- 若 `msg` 含 `requestId` 字段：在 `pending` 中查找对应请求；找不到（已超时或被取消）直接忽略。找到则 `clearTimeout` 并删除，随后：
  - `msg.error` 非空 → `reject(new Error(msg.error))`；
  - 否则 `resolve(msg.result ?? null)`。**原因：Gson 默认不序列化 `null` 值的 Map 条目**，所以原生 `result` 为 `null` 时 JSON 里会省略 `result` 键；`?? null` 保证调用方拿到 `null` 而不是 `undefined`（`undefined` 只保留给界面侧主动调用失败等语义）。
- 否则视为 `NativeEvent`，依次同步调用所有已注册的 `listeners`。

## 4. 快照契约与增量规则

### 4.1 `Snapshot` 字段

`src/types.ts` 中的 `Snapshot`：

| 字段 | 类型/含义 | 推送增量省略规则 |
| --- | --- | --- |
| `platform` | `"windows" \| "android" \| "preview"` | 每次携带 |
| `version` | 版本名（如 `0.8.2` 或 `0.8.2-dev`） | 每次携带 |
| `tabs` | `Tab[]`（`id`、`title`、`url`、`isPrivate`、`pinned`、`sleeping`、`loading`、`zoom`、`documentRevision`、`canGoBack`/`canGoForward`、`blockedCount`、`scriptCommands` 等；Android `sleeping` 不含无痕和起始页） | 每次携带（上限 40，体积小） |
| `activeId` | 当前选中标签 ID | 每次携带 |
| `privateAvailable`、`adBlock`、`siteClearAvailable`、`viewportRevision`、`canReopen`、`privateExitPending` | 无痕可用性、广告拦截配置快照、站点清理可用性、视口修订号、可恢复关闭页、无痕退出保护状态 | 每次携带 |
| `bookmarkRevision`、`historyRevision`、`searchQueryRevision` | 收藏、足迹、搜索记录修订号（每次数据变更递增） | **每次必带**（界面据此判断是否可复用旧数组） |
| `bookmarks`、`history`、`searchQueries` | 三大资料数组（上限分别 2000 / 历史条数 / 500） | **Android 推送快照仅在对应修订号变化时携带**；Windows 快照每次携带但界面按修订号复用引用 |
| `credentialRevision`、`credentialsLocked`、`credentials` | 密码本修订号、锁定状态与元数据列表 `CredentialMeta[]`（**绝不含密码明文**） | 每次携带元数据（不含密码） |
| `downloads` | `Download[]` 下载任务列表 | 快照内仍携带；下载进度等单独变更走 `downloads` 增量事件 |
| `scripts`、`profiles`、`proxy`、`settings` | 用户脚本摘要、订阅摘要（不含完整节点 YAML 细节之外的敏感内容，见 `Profile.summary`）、代理状态、设置对象 | 每次携带 |

### 4.2 Android 增量推送与全量边界

`MainActivity.java` 中维护 `sentBookmarkRevision` / `sentHistoryRevision` / `sentSearchQueryRevision`（初始均为 `-1`）：

- `buildSnapshot(full)`：
  - `full == true` 或对应 `sent*Revision != *Revision` 时，把该数组的浅拷贝（`new ArrayList<>(...)`）放入结果并更新 `sent*Revision`；否则**不放入该键**。
  - 标签字段 `values` 每次重新构建（因此 `history` 中某行对象若被替换，`values` 不受影响；而 `history` 只有在 `historyRevision++` 后才重新下发）。
- `snapshot()`（供推送用）= `buildSnapshot(false)`：`changed()` 等状态变更触发的快照事件只发增量。
- **强制全量的两条边界**（改动时不要破坏）：
  1. `invoke("snapshot")`（`dispatch` 的 `case "snapshot": return buildSnapshot(true);`）始终返回完整快照；
  2. 界面 WebView `onPageFinished` 命中 `UI_URL` 时把三个 `sent*Revision` 重置为 `-1`，保证页面（重新）加载后的下一次推送一定是完整快照（界面刚加载时内存里没有任何 `previous` 数组）。
- `invoke("snapshot")` 的响应与推送事件可能乱序到达界面：Android 响应与事件都经同一个 `sender` 单线程按入队顺序序列化、`main.post` 投递 `evaluateJavascript`，但渲染进程首次加载仍用 `receivedSnapshot` 忽略迟到的初始 `invoke("snapshot")` 回复（一旦收到任何 `snapshot` 推送就忽略迟到的初始响应）。

### 4.3 前端 `normalizeSnapshot`（`src/App.tsx`）合并语义

每次收到 `snapshot` 推送或初始 `invoke("snapshot")` 结果时执行 `normalizeSnapshot(snapshot, previous)`：

1. 先算 `sameBookmarks = previous !== undefined && previous.bookmarkRevision === snapshot.bookmarkRevision`（`history`、`searchQueries` 同理）。`initial` 占位状态的这三个修订号固定为 **`-1`**（哨兵值，表示「尚未收到真实快照」），因为双端原生资料修订号恒为 `>=0`、进程冷启动均从 `0` 起算——若占位值写成 `0`，冷启动首份全量快照（`revision=0` 但磁盘已有持久化收藏/足迹/搜索词）会被 `sameXxx` 误判为未变化，经第 3 步引用复用覆盖回占位空数组，导致面板误显示为空（0.8.2 增量推送曾引入此回归，`tests/snapshot-normalize.test.cjs` 与双端冷启动 E2E 已覆盖）。
2. 数组字段取值优先级：
   - `snapshot` 自带该数组（`Array.isArray(snapshot.xxx)`）→ 用新数组；
   - 缺省且 `previous` 存在且修订号相同 → 用 `previous.xxx`；
   - 其他情况（例如异常缺数组且修订号不同）→ 回退 `[]`（正常协议下不会发生，因为修订号变了原生必带数组，界面冷启动第一次又是全量）。
3. 若 `sameXxx` 为真，把 `next.xxx` 显式指回 `previous.xxx` 的**同一个数组引用**（即使快照里带了内容相同的数组副本），确保依赖引用相等/修订号的联想索引缓存（`src/library.ts`）命中。
4. 其余兜底：`adBlock`/`privateAvailable`/`searchQueryRevision`/`credentialRevision`/`credentials`/`credentialsLocked`/`scripts` 做缺省保护，`settings` 与 `initial.settings` 合并（避免老快照缺新设置键导致受控组件读到 `undefined`）。

### 4.4 下载增量事件

自 0.8.1 起，下载进度、暂停、恢复、移除等只改变下载列表的变更通过 `{ type: "downloads", data: Download[] }` 事件发送（Android 端有合并节流，避免高频进度刷屏；Windows 同样只发下载列表）。`App.tsx` 收到后执行 `setState(prev => ({ ...prev, downloads }))`，只替换 `downloads` 数组引用，其余快照字段与收藏/足迹数组引用保持不变，搜索联想不重算。

## 5. 原生事件（`NativeEvent`）

`src/types.ts` 定义的联合类型（Android 与 Windows 并集，个别事件只由一端发出）：

| `type` | 其他字段 | 说明 |
| --- | --- | --- |
| `snapshot` | `data: Snapshot` | 状态推送；Android 遵循第 4 节的增量省略规则。 |
| `downloads` | `data: Download[]` | 下载列表增量更新（只替换 `downloads`）。 |
| `toast` | `message: string`, `global?: boolean` | 短暂提示条；`global` 表示不归属于某个标签上下文。错误类提示在界面多走内联持久提示（`actionError`），不依赖 toast。 |
| `ui` | `command`: `find` / `focusAddress` / `downloads` / `scripts` / `history` / `bookmarks` / `backOverlay` / `escape` / `showTab` | 原生快捷键、菜单或返回手势要求界面打开某面板、聚焦地址栏或关闭覆盖层。 |
| `findResult` | `tabId`、`token`、`active`、`total` | 原生页内查找结果（只有 `token` 与当前查找会话一致才采用）。 |
| `siteIcon` | `tabId`、`documentRevision`、`url`、`icon` | 标签页 `favicon`（data URL）；无痕页不写入持久图标缓存。 |
| `bars` | `tabId`、`viewportRevision`、`documentRevision`、`hidden: boolean` | Android 页面交互导致的底栏/工具栏收起状态变化（带视口与文档修订号，迟到事件丢弃）。 |
| `immersive` | `tabId`、`viewportRevision`、`documentRevision`、`enabled: boolean` | 网页全屏浏览（隐藏浏览器栏）状态变化。 |

## 6. Action 完整对照表

下表由 `tests/docs.test.cjs` 校验（81 个唯一 action：72 个双端共有、5 个仅 Windows、4 个仅 Android）。`✓` 表示原生端会实际处理，`—` 表示该端桥不处理（Windows 会被 `preload.cjs` 白名单或 `main.cjs` 的 `default:` 拒绝；Android 会抛「不支持的原生操作」或「不支持的异步操作」）。

### 6.1 标签、导航与页面工具

| Action | Windows | Android | 说明 |
| --- | --- | --- | --- |
| `snapshot` | ✓ | ✓ | 获取完整快照（Android 调用 `buildSnapshot(true)`，强制带全部资料数组）。 |
| `viewport` | ✓ | ✓ | 上报/同步界面视口布局参数；视口修订号或标签不匹配的迟到消息静默返回 `null`。 |
| `normalFrameReady` | — | ✓ | 界面普通布局完成绘制确认（配合无痕关闭后的保护窗口恢复截图与自动填充；迟到消息忽略）。 |
| `immersive` | — | ✓ | 切换网页全屏浏览（隐藏浏览器栏，不接管系统栏；按返回或 `back` 退出）。 |
| `newTab` | ✓ | ✓ | 新建标签页（可带 `url`、`isPrivate`、`background`）；普通与无痕合计最多 40 个。 |
| `switchTab` | ✓ | ✓ | 切换到 `id` 指定标签；可带 `expectedUrl` 防迟到切换。 |
| `closeTab` | ✓ | ✓ | 关闭指定标签（普通/无痕规则由原生判定；最后一页关闭后保证有起始页）。 |
| `closeTabs` | ✓ | ✓ | 按模式批量关闭普通标签（其他/右侧/已休眠等，不批量关无痕）。 |
| `closePrivateTabs` | ✓ | ✓ | 关闭全部无痕标签并触发无痕会话清理。 |
| `setTabPinned` | ✓ | ✓ | 固定或取消固定普通标签（无痕不可固定）。 |
| `moveTab` | ✓ | ✓ | 在同一固定状态分组内移动标签位置（不重新加载网页）。 |
| `reopenTab` | ✓ | ✓ | 恢复最近关闭的普通网页（栈上限 10，使用新标签 ID 重新访问，不恢复表单与页内历史栈）。 |
| `copyTabLink` | ✓ | ✓ | 复制指定标签链接到系统剪贴板。 |
| `navigate` | ✓ | ✓ | 导航到网址或按默认搜索引擎搜索；普通页主动搜索记录搜索词并支持 `@bing` 等临时引擎前缀。 |
| `back` | ✓ | ✓ | 后退；Android 若处于浏览器栏隐藏状态先退出隐藏状态再执行历史后退。 |
| `forward` | ✓ | ✓ | 前进到下一历史条目。 |
| `reload` | ✓ | ✓ | 重新加载当前页；`stop: true` 且标签/网址匹配时停止当前加载。 |
| `findInPage` | ✓ | ✓ | 原生引擎页内查找（不向网页注入查找脚本；切页/重载清除查找词）。 |
| `stopFind` | ✓ | ✓ | 停止页内查找并清除高亮；带 `token`/视口修订号校验，迟到清理为无操作。 |
| `setSiteZoom` | ✓ | ✓ | 设置缩放（50%–200%；Windows 整页缩放，Android 文字缩放），普通页按主机记忆最近 200 个非默认值，无痕仅当前会话。 |
| `setDesktopMode` | — | ✓ | 切换当前标签「请求桌面网站」并刷新当前标签（网站是否返回桌面布局由站点决定）。 |
| `setTabMuted` | ✓ | — | Windows 标签静音/取消静音（网页音频状态仅 Windows 展示与控制；Android 暂不显示音频状态）。 |
| `videoControl` | ✓ | ✓ | 控制当前普通网页已存在的 video 元素（画中画、全屏或视频跳转等；需用户手势与原生来源校验，不解析媒体地址、不绕过 DRM）。 |
| `copyLink` | ✓ | ✓ | 复制链接到系统剪贴板（原生执行，不依赖网页剪贴板权限）。 |
| `shareLink` | — | ✓ | 通过 Android 系统分享面板分享链接（分享完整网址，可能含参数；无痕不提供）。 |
| `searchSelection` | ✓ | ✓ | 用当前默认搜索引擎搜索网页选中文本并打开新标签（原生读取选区，限制长度）。 |
| `sleepTab` | ✓ | ✓ | 休眠普通后台标签释放内存（仅满足原生全部可休眠条件才执行；无痕不可休眠）。 |
| `window` | ✓ | ✓ | Windows 执行 `minimize`/`maximize`/`close` 主窗口命令；Android 无自绘窗口按钮，作为兼容 no-op 返回 `null`。 |

### 6.2 收藏、足迹与搜索记录

| Action | Windows | Android | 说明 |
| --- | --- | --- | --- |
| `bookmark` | ✓ | ✓ | 收藏或取消收藏当前/指定 HTTP(S) 页面（无痕拒绝；带 `bookmarkRevision` 校验）。 |
| `removeBookmark` | ✓ | ✓ | 删除单条收藏（索引/标识与修订号校验，列表已变则拒绝并提示重试）。 |
| `removeBookmarks` | ✓ | ✓ | 批量删除所选收藏（修订号保护，只删匹配项）。 |
| `editBookmark` | ✓ | ✓ | 修改单条收藏标题、网址或所属单层文件夹（新文件夹名自动创建，留空回未分类）。 |
| `moveBookmarks` | ✓ | — | Windows 把多条所选收藏批量移动到目标文件夹。 |
| `pickBookmarkFile` | ✓ | ✓ | 打开系统文件选择器选取收藏 JSON 或 Chrome/Edge 书签 HTML（≤2 MiB，超时 300 s，绑定当前标签与修订号）。 |
| `importBookmarks` | ✓ | ✓ | 用户确认后合并导入解析出的收藏（只新增有效 HTTP(S)，不覆盖重复项，合并后上限 2000）。 |
| `importChromeBookmarks` | ✓ | — | Windows 只读读取本机 Chrome／Edge 的 `Bookmarks` 文件导入（不改原浏览器数据，忽略根目录，最多 2000 条）。 |
| `exportBookmarks` | ✓ | ✓ | 导出 Mica 收藏 JSON（备份仅含收藏、未加密，超时 300 s）。 |
| `removeHistory` | ✓ | ✓ | 删除指定访问记录，并同步移除「恢复关闭页」栈中匹配的网址（不动收藏与已开标签）。 |
| `clearHistory` | ✓ | ✓ | 清空访问历史，并清空恢复关闭栈（受修订号保护）。 |
| `removeSearchQuery` | ✓ | ✓ | 删除单条搜索词记录（`index` + `revision` 保护）。 |
| `removeSearchQueries` | ✓ | ✓ | 按 `indices` 数组批量删除搜索词记录（索引必须在界内且不重复，`revision` 保护）。 |
| `clearSearchQueries` | ✓ | ✓ | 清空全部搜索词记录（`revision` 保护）。 |

### 6.3 密码本、隐私与站点权限

| Action | Windows | Android | 说明 |
| --- | --- | --- | --- |
| `fillCredential` | ✓ | ✓ | 原生把指定密码记录注入当前普通网页登录表单（不经界面明文；切页或加载中拒绝；无痕拒绝）。 |
| `captureCredential` | ✓ | ✓ | 原生从当前普通网页已输入的登录表单读取账号密码回传界面确认（身份校验通过且页面未切换才执行）。 |
| `saveCredential` | ✓ | ✓ | 保存/更新密码条目（`credentialRevision` 校验；Windows DPAPI `safeStorage` 加密、Android Keystore AES-256-GCM 加密落盘成功才更新内存）。 |
| `removeCredential` | ✓ | ✓ | 删除密码条目（`revision` 校验；无痕拒绝修改）。 |
| `copyCredential` | ✓ | ✓ | 原生直接把该条密码写入系统剪贴板（不经界面 JS 明文；提示及时粘贴）。 |
| `setAdBlock` | ✓ | ✓ | 更新广告拦截启用状态、自定义拦截域名与白名单（每组最多 256 行 ASCII 域名；无痕下仅改界面临时态或拒绝永久规则）。 |
| `pausePrivateSite` | ✓ | ✓ | 在当前无痕标签对指定 `host` 临时放行广告拦截或恢复拦截（仅当前无痕标签有效）。 |
| `setSiteMedia` | ✓ | — | Windows 按 HTTPS 来源设置摄像头/麦克风会话权限（阻止/恢复询问；仅本次会话有效，撤销不终止既有采集）。Android 及无痕默认拒绝媒体权限。 |
| `clearSiteData` | ✓ | ✓ | 二次确认后清理当前来源站点数据（Windows 清本地存储/数据库/SW/Cache Storage 不含 Cookie；Android 在支持按站点删除时清理含主域子域与 Cookie，不支持时不回退全库清理；均不删收藏/历史/下载文件）。 |

### 6.4 备份、下载与页面保存

| Action | Windows | Android | 说明 |
| --- | --- | --- | --- |
| `exportBackup` | ✓ | ✓ | 打开系统保存位置/对话框并导出 `mica-backup-v2`（加密需 8–128 位口令；普通备份不含密码本；文件 ≤8 MiB；超时 300 s）。 |
| `pickBackupFile` | ✓ | ✓ | 选择备份文件读入原生内存暂存（≤8 MiB，5 分钟有效且仅允许一次导入；超时 300 s）。 |
| `previewBackup` | ✓ | ✓ | 用暂存 token（加密文件需正确口令）解析并返回各分类条数预览（解析/解密在后台线程执行）。 |
| `applyBackup` | ✓ | ✓ | 按勾选分类合并去重导入（一次性消费 token；恢复前校验资料修订号，落盘走事务/可回滚提交，失败不改内存资料）。 |
| `cancelBackup` | ✓ | ✓ | 主动取消并清空原生内存中暂存的备份内容与口令。 |
| `download` | ✓ | ✓ | 新建下载任务（仅公网 HTTP(S)、不接受自定义请求头；Android 限应用前台且会请求通知权限）。 |
| `downloadAction` | ✓ | ✓ | 对单个下载任务执行暂停/继续/重试/移除等命令（状态机校验当前状态是否允许）。 |
| `downloadBatch` | ✓ | ✓ | 批量暂停、继续、重试或清除已完成记录（1–100 个不同任务 ID；清除记录不删除已下载文件）。 |
| `openDownload` | ✓ | ✓ | 打开已完成的下载文件（系统关联应用；仅允许已完成且存在的任务文件）。 |
| `openFolder` | ✓ | ✓ | 打开文件位置：Windows 在资源管理器中定位/打开目录；Android 打开系统外部存储文件管理入口。 |
| `savePage` | ✓ | ✓ | 保存网页长截图 PNG 或可见区域截图，Windows 另支持保存 PDF（Android 走系统打印「另存为 PDF」；超时 300 s）。 |
| `copyScreenshot` | ✓ | — | Windows 把当前可见区域截图复制到系统剪贴板。 |
| `pickWallpaper` | ✓ | ✓ | 通过系统文件选择器选取普通首页壁纸（校验尺寸/像素上限、缩放重编码 JPEG、不落文件路径；超时 300 s）。 |
| `readArticle` | ✓ | ✓ | 从当前普通网页本机提取正文用于阅读模式（最多 800 段、10 万字符；不保存正文，无痕不支持持久化）。 |
| `translatePage` | ✓ | ✓ | 校验普通 HTTPS 公网页面并去掉查询串/片段生成 Google 翻译链接，用户确认后在新标签打开。 |

### 6.5 代理订阅、设置与更新

| Action | Windows | Android | 说明 |
| --- | --- | --- | --- |
| `importProfile` | ✓ | ✓ | 导入订阅（HTTPS 地址或粘贴 Clash YAML；≤2 MiB；排除 `skip-cert-verify` 节点并提示排除数；订阅最多 50 份；后台执行）。 |
| `removeProfile` | ✓ | ✓ | 删除指定订阅；若当前代理正使用该订阅先断开代理并删除私有缓存文件。 |
| `connectProxy` | ✓ | ✓ | 启动/配置 mihomo 内核并对浏览器分区应用本地 `127.0.0.1` 代理，连接指定订阅节点（后台执行，失败恢复/提示）。 |
| `disconnectProxy` | ✓ | ✓ | 断开代理并清除浏览器分区的代理指向，恢复直连（后台执行）。 |
| `selectNode` | ✓ | ✓ | 选择节点：代理已连接时立即切换重连，未连接时仅保存为所选节点（后台执行）。 |
| `settings` | ✓ | ✓ | 更新设置（主题、搜索与模板、连接数/下载限速、恢复会话、自动休眠、开发者模式等）。Android 含 `dns` 时先后台启动候选内核实测 `/dns/query` 通过后才切换并落盘；`webDebugging: true` 需无痕清空后二次确认。 |
| `checkUpdate` | ✓ | ✓ | 只读查询 GitHub `smcloudcat/mica` 的 `/releases/latest` 稳定通道元数据并校验发布页与对应平台安装包资产（后台执行，不下载安装包）。 |
| `openRelease` | ✓ | ✓ | 用系统默认浏览器打开官方发布页（仅允许本仓库 GitHub Releases 页面 URL）。 |
| `openExternal` | ✓ | ✓ | 用系统浏览器打开外部链接，但协议层限制只能是 `https://github.com/smcloudcat/mica` 或其子路径。 |

### 6.6 开发者模式与用户脚本

| Action | Windows | Android | 说明 |
| --- | --- | --- | --- |
| `openDevTools` | ✓ | ✓ | 开发者模式开启时打开当前普通 HTTP(S) 网页调试（无痕、起始页或开发者模式关闭时拒绝；Android 网页调试开关另受会话确认约束）。 |
| `previewUserScript` | ✓ | ✓ | 解析并返回脚本名称、匹配/排除规则、`@grant` 子集、`@require` 列表与执行时机（仅元数据校验，不执行代码）。 |
| `installUserScript` | ✓ | ✓ | 原生弹窗逐项展示并确认权限后才安装（默认禁用）；`@require` 在此时下载（公网 HTTPS、数量/体积限制）并按 SHA-256 固定保存。 |
| `setUserScriptEnabled` | ✓ | ✓ | 启用或禁用已安装脚本（只影响后续页面加载，不撤回已执行脚本）。 |
| `removeUserScript` | ✓ | ✓ | 删除脚本并同时清除它的 `GM_*` 本机存储数据。 |
| `runUserScriptCommand` | ✓ | ✓ | 执行当前页面已注册的 `GM_registerMenuCommand` 命令（需在匹配文档会话中有效）。 |

## 7. 网页自定义协议与右键跳转（不经 `invoke`）

网页内的自定义应用协议链接（如 `magpie://...`）由原生导航拦截处理，不走 `mica:invoke`：原生弹窗显示来源、协议与完整参数，用户确认后才交给系统关联应用；`file:`、`javascript:`、`data:`、`intent:` 与浏览器内部协议始终拦截，连续请求去重防刷窗。应用内地址栏与 `navigate` 仍只接受 HTTP(S)（或 `mica://newtab` 内部起始页）。网页内 `target=_blank`/`window.open` 弹窗继承来源的普通或无痕模式。

## 8. 新增或修改 Action 的检查清单

1. **Windows**：在 `desktop/preload.cjs` 的 `actions` 集合加名称，并在 `desktop/main.cjs` `async function dispatch` 的 `switch (action)` 中实现分支（必须显式 `case`，不要只靠外部函数而不进 switch 分支）。需要原生快捷键/菜单触发时发 `ui` 或对应 `NativeEvent`。
2. **Android**：在 `MainActivity.java` 的 `dispatch`、`asyncDispatch` 或 `postMessage` 异步分支中实现（`asyncDispatch` 只放 IO/内核/网络等可后台执行的逻辑，WebView 与 `Activity` 结果回调必须回主线程）。若无痕下应禁止，加入 `postMessage` 的无痕禁用列表（Windows 同步加 `dispatch` 顶部列表）。
3. **类型与界面**：在 `src/types.ts` 补充 `payload`/`NativeEvent` 相关类型（如新增事件类型），确认 `normalizeSnapshot` 与 `Snapshot` 修订号规则不会被新字段破坏；界面调用统一走 `bridge.invoke` / `bridge.onEvent`，不要直接访问 `window.MicaAndroid`。
4. **文档**：更新本文第 6 节对应表格行（保持 `| \`action\` | ✓/— | ✓/— | 说明 |` 格式，每个 action 恰好一行）。`tests/docs.test.cjs` 会在 `npm test` 中自动比对本文表格与三处代码（preload 白名单、main.cjs switch、Android 处理分支），不一致直接失败。
5. **测试**：在 `tests/` 补充 Node 测试（桥超时/清理/状态逻辑），原生行为改动补 Android JVM 测试或仪器化分支；Android 桥改动后务必在真机确认 `micaReceive` 报文仍是字符串参数格式。
