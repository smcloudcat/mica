# 变更日志（Changelog）

本文件记录 Mica 已打标签并公开发布的版本变更，格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号遵循语义化版本（Android `versionCode` 同步递增）。日期为对应标签提交日期（GMT+8）。更详细的功能使用说明见 [README](README.md)，逐轮工程验收证据见各 Release 的 `verification.json`。

> 版本号说明：仓库最早的正式 tag 是 `v0.7.0`（`versionCode 9`），此前内部迭代（0.1.0–0.6.0）未单独打正式 tag；`0.7.2` 是开发期版本号（占用过 `versionCode 11`），未打 tag，其功能最终随 `v0.8.0`（`versionCode 12`）发布。因此本日志只列出实际存在 `v*` 标签的版本，并注明未单独发版的开发期版本归属。

## [0.8.2] - 2026-12-26

标签 `v0.8.2`，Android `versionCode 14`，发布提交 `c015d22`（含优化提交 `0806f2f`）。数据格式 `mica-backup-v2`、数据目录与权限模型不变，可与 0.8.1 直接互相覆盖安装。

### 修复
- **平板侧栏软键盘空态重叠**（`cf55803`）：平板宽屏常驻侧栏在弹出软键盘、标签搜索无匹配结果时，「没有匹配结果／清除搜索」空态不再被压缩到内容高度以下并压住下方「资料」分组；侧栏在键盘挤占高度时可整体滚动。

### 性能
- **Android 快照后台序列化**（`0806f2f`）：原生发往界面的消息在独立单线程执行器 `sender` 上按顺序完成 Gson 序列化，主线程只投递 `ui.evaluateJavascript`；桥接报文保持 `window.micaReceive(<JSON 字符串>)` 不变。历史标题更新改为整行复制替换（同步替换 `history` 列表与各标签 `lastVisit` 引用），避免后台序列化读到原地半更新对象。
- **Android 快照增量推送**（`0806f2f`）：推送快照只在 `bookmarkRevision`、`historyRevision`、`searchQueryRevision` 变化时携带对应大数组，其余状态变化只推标签等小字段；`invoke("snapshot")` 与界面页面（重新）载入后的首份推送始终全量。前端 `normalizeSnapshot` 按修订号沿用上一份数组引用。
- **性能实测断言与数据**：真机 `perfTest`（`1a16623` 起入库）新增对推送快照的订阅断言（开 40 标签期间 `fullPushes == 0 && deltaPushes > 0`）。满库（2000 收藏／5000 历史／500 搜索词）实测：导入主线程最大停顿 704 ms → 3–4 ms，重导 182 ms → 1–3 ms，连开 40 标签 210 ms → 9–18 ms（开标签总耗时 1650 ms → 1028–1453 ms），9 次推送全部增量（`deltaPushes=9 fullPushes=0`），输入 P50/P95 保持约 7／13 ms。

### 测试与发布
- 真机验收：0.8.1 → 0.8.2 直接覆盖安装保留 25 个标签与当前页面；`.dev` 包 `perfTest` 两轮、`shellTest`、`featureTest`、默认 smoke 通过。
- Windows：本机 `Setup.exe /S` 覆盖 0.8.1（76 条收藏、7 个会话标签保留）；打包版 smoke／feature／privacy（19 项）／media 四模式通过，安装版 smoke 通过。
- 版本门禁：Android JVM Debug/Release 各 143/143，Node 259/259，对比度 23/23，`npm run check:release` 通过；CI `Mica release`（run `51902491425`）与 `Mica source checks`（run `51902509450`）成功。

## [0.8.1] - 2026-12-26

标签 `v0.8.1`，Android `versionCode 13`，发布提交 `6dbb76c`（性能批次 `c329136`…`3cc6381`）。

### 性能
- **下载进度增量事件**（`c329136`）：Windows 与 Android 下载进度/状态变化只发送 `{ type: "downloads", data }`，不再重发整份浏览快照；界面只替换 `downloads` 引用，保持资料数组引用不变。
- **联想索引复用与热路径**（`c329136`、`3cc6381`）：收藏与足迹检索索引按资料修订号缓存并缓存条目派生文本字段；高命中查询只维护前 7 条候选（结果与全量稳定排序一致），新增 `npm run bench:suggest` 基准脚本。
- **Windows 备份移出主线程与事务落盘**（`814f1c5`、`42a07f0`）：导出构建/加密、导入解析/预览/PBKDF2 解密放到 `worker_threads`（`desktop/backup-worker.cjs`）；恢复写入采用跨文件事务 `desktop/fs-txn.cjs`（临时文件落盘后逐个换入，失败逆序回滚，内存资料保持导入前状态）。
- **Android 备份后台计算与事务提交**（`418ad50`）：导出、预览与恢复合并计算放到 `operations` 单线程执行器，提交前回主线程校验四个资料修订号；用户脚本文件与 SharedPreferences 作为同一事务提交（`BackupCommit`），失败回滚脚本文件且不污染内存。

### 测试与发布
- 真机覆盖安装（0.8.0 → 0.8.1）与 Windows 安装包覆盖验证通过；发布 15 项资产并逐资产核对服务端 SHA-256 digest。

## [0.8.0] - 2026-12-26

标签 `v0.8.0`，Android `versionCode 12`，发布提交 `6cb5ce6`。包含原开发期 `0.7.2` 的全部功能（未单独打 `v0.7.2` 标签）。

### 新增（含原 0.7.2 开发期功能）
- **搜索记录与地址栏增强**：历史累计访问次数、本地日期分组、搜索词记录（上限 500，`@bing`/`@ddg`/`@google` 临时引擎前缀，Tab 补全排名第一搜索词），分「访问记录／搜索记录」两栏管理并受修订号保护（`94afdde`）。
- **本地加密密码本**：最多 500 条，Windows DPAPI（`safeStorage`）／Android Keystore AES-256-GCM 加密落盘，界面只下发不含密码的元数据，原生直写剪贴板与表单注入；密码生成器（`a7ad49f`）。
- **网页自定义协议确认跳转与安全剪贴板回退**：自定义 scheme 经原生弹窗展示来源与参数确认后交给系统；Windows 网页写剪贴板安全回退原生复制命令且不授予读权限（`a7ad49f`）。
- **跨平台加密备份 v2**（`2cd9a42`）：`mica-backup-v2` 支持加密完整备份（PBKDF2-HMAC-SHA256 120000 + AES-256-GCM）与普通备份，双端互导、合并去重不覆盖、8 MiB 上限、5 分钟一次性预览 token。
- **Chrome/Edge 书签导入与网页右键菜单**（开发期 `900ce45` 后并入 0.8.0）：Windows 只读导入本机 Chrome/Edge `Bookmarks`，双端支持 Mica JSON 与书签 HTML 导入导出，完整网页右键菜单。

### 界面与体验（0.8.0 B1–B6）
- **设计令牌与共享组件**（`ca8f451`，B1）：`src/tokens.css` 与 `src/ui/` 统一按钮、分段、输入、列表/卡片、提示条；样式色值棘轮约束；`npm run check:contrast` 23 对对比度全达标。
- **Windows 外壳重构**（`fea2863`，B2）：三段固定可收起侧栏、窄轨、标签快速筛选、标签概览整理模式（多选/批量关闭/移动）、窄窗折叠顶栏。
- **Android 外壳重构**（`006bfc5`，B3）：抽屉分组、底部五键常用操作、平板/横屏侧栏加标签轨、统一面板页头与返回层级、吸顶工具条。
- **资料/设置面板重构**（`eb860ef`、`c9633dc`，B4/B5）：收藏、足迹、下载、连接与订阅、站点隐私、脚本、密码本统一卡片列表；设置拆为主页加网络、隐私与拦截、浏览、外观、数据、关于六组；备份重整为导出卡片与三步恢复。
- **统一页面状态与无障碍**（`ab281c2`，B6）：空态、慢加载细进度条与等待/停止提示、错误态（附原因/重载/连接设置直达）、三类连接中断横幅（只手动重试）；操作失败改内联持久提示；焦点环、最小命中区（36/48 px）、减少动态效果与 `tests/a11y.test.cjs`、`scripts/a11y-audit.cjs`。

### 修复
- **自定义 DNS / DoH**（`f9a5d29`、`f3d462a`）：支持加密 DoH 与 IP 自举（`default-nameserver`/`proxy-server-nameserver` 固定 IP DoH），所有入口先启动候选解析内核并实测 `/dns/query` 通过后才切流量与落盘；启动 DNS 在恢复会话标签之前应用，失败自动回退。
- 密码本提交持久化与设备测试夹具自清理（`5f3f971`）；关闭 0.7.2 开发期的桥接、备份与窄布局发布阻断项（`30f078e`）；代理状态副文本对比度（`9134e52`）。

## [0.7.1] - 2026-12-24

标签 `v0.7.1`，Android `versionCode 10`，发布提交 `363c2ec`。

### 新增与改进
- **Chrome／Edge 书签导入、网页右键菜单与自定义 DNS**（`900ce45`）：只读导入本机 Chrome/Edge 收藏夹；Windows 丰富右键菜单（文本搜索/翻译/复制、链接与图片操作、截图/PDF 等）；自定义 DNS 支持 1–3 个公网 IPv4/IPv6、`tcp://IP` 或 DoH 地址与快捷项（DoH 回退与实测校验在 0.8.0 进一步强化）。
- **稳定通道更新与发布说明**（`84efc29`）：应用内更新只读取 GitHub `/releases/latest` 稳定通道，严格匹配官方仓库 tag 页与该版本平台资产；把发布说明与「是否最新」状态分开显示。

## [0.7.0] - 2026-12-24

标签 `v0.7.0`，Android `versionCode 9`，提交 `6c68fae`。这是仓库第一个正式 tag，汇聚了此前内部 0.1.0–0.7.0 里程碑的全部基础能力：

- **双端壳与签名发布链**：React 19 统一界面；Windows Electron（NSIS 非一键安装向导、文件占用预检不强制杀进程、配置保留）与 Android WebView（arm64、`.dev` 包与 `cn.czzu.mica` 正式包隔离、持久证书签名 `verify-android.cjs` 验签）；CI 构建草稿 Release，正式版手动验收发布。
- **内置 mihomo 代理内核**：`v1.19.35` 校验哈希与对应 GPL 源码随包分发；仅浏览器应用分区/PROXY_OVERRIDE 走 `127.0.0.1` 本地代理，不改系统代理、不开 VPN；订阅公网地址与 `skip-cert-verify` 安全过滤、连接 IP 固定。
- **标签、隐私与拦截**：最多 40 标签、固定标签与重启会话恢复（0.2.1）、恢复关闭页、离线广告域名拦截（0.3.0，内置约 10.5 万条开源规则域名）与隔离无痕会话（Windows 内存分区、Android `MULTI_PROFILE` 独立 profile）。
- **日常浏览与本地资料**：本地地址栏联想与书签备份/历史搜索（0.4.0）、固定标签与原生页面工具/页内查找/缩放/二维码（0.5.0）、自定义新标签壁纸与快捷网站、阅读模式与站点权限/数据清理（0.6.0）。
- **媒体、下载与页面保存**（0.7.0）：视频全屏/画中画与「继续观看」、下载中心批量控制与整体限速、长截图/可见区域截图/PDF、自定义搜索引擎模板与标签休眠。
- **开发者模式与用户脚本**：轻量 `.user.js`（非 Chrome 扩展）安装确认、`@match`/`@grant` 受限 GM 子集与隔离存储、菜单命令、`document-start` 与受控 `@require`（SHA-256 固定）；修正在真机上 SnakeYAML 解析崩溃问题（`6c68fae`）。

[0.8.2]: https://github.com/smcloudcat/mica/releases/tag/v0.8.2
[0.8.1]: https://github.com/smcloudcat/mica/releases/tag/v0.8.1
[0.8.0]: https://github.com/smcloudcat/mica/releases/tag/v0.8.0
[0.7.1]: https://github.com/smcloudcat/mica/releases/tag/v0.7.1
[0.7.0]: https://github.com/smcloudcat/mica/releases/tag/v0.7.0
