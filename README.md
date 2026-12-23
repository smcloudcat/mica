# Mica

Mica 是一款从零开始构建的 Windows / Android 浏览器原型。它使用 React 19 与 Vite 实现统一界面，Windows 嵌入 Chromium，Android 嵌入 Android System WebView。

## 运行环境

- Node.js 22+
- Windows：Node 原生依赖、Electron Chromium；制作 NSIS 安装包需 Windows x64 发行目标。
- Android：Android SDK（API 36）、JDK 25、Gradle Wrapper 9.6.1 / AGP 9.3.1（本项目于 2026-12-22 实机编译验证）；当前只适配 arm64-v8a。最低 Android 9（API 28），target SDK 34，未承诺满足应用市场最新 target SDK 要求。
- GitHub Releases 发布需要 GitHub Actions 权限；本地检查版本不需要登录。

## 开发

```bash
npm install
npm run dev
npm run build
npm test
npm run test:desktop
# Windows：隐私与广告拦截离线测试，使用独立临时配置和本地回环 HTTP 页面
npm run build && node scripts/launch-desktop.cjs --privacy-test
```

`npm run dev` 预览统一 UI；Electron 应用是 Windows 桌面版入口，需要完整安装 Electron Windows Chromium 二进制。

## Mihomo 内核（发行构建必需，UI 预览可不包含）

```powershell
npm run cores
```

脚本固定 Mihomo `v1.19.35`，同时验证官方资产 SHA-256 与解压后的二进制 SHA-256；获取精确源码 commit `af0c8cd6fe314e01cad8bb6bfbe3df717262a1a0`，将源码归档、SHA-256 和 GPL 文本准备至 `release/`、`resources/licenses/`。`npm run cores -- --platform windows` 或 `--platform android` 可只取单端内核。内核、精确对应源码、APK、NSIS 为构建产物，不提交 Git；分发带内核安装包时必须一并保留对应源码及适用的完整 GPL/版权通知。

Windows 与 Android 启用 mihomo 后只在本应用浏览器分区设本地 127.0.0.1 代理，不修改系统代理、不启用 Android VPN/TUN、不共享连接至其他程序。订阅仅支持 HTTPS 获取或粘贴 Clash YAML 的 `proxies` 节点；不支持 Base64 URI 订阅和仅 `proxy-providers` 配置，不执行订阅 rules/DNS/TUN/scripts。请求订阅时双端使用一致的 Clash 兼容客户端标识以协商 YAML；对混合订阅仅排除要求 `skip-cert-verify: true` 的节点，并在导入提示及订阅卡中显示排除数量，绝不关闭证书校验；如果全部节点不安全则拒绝导入。订阅限 2 MB，节点及订阅地址阻止私网/保留网段；连接时解析校验并固定所选节点 IP。订阅内容保存在本机应用目录，目前未实现独立的订阅密钥加密存储，请按敏感凭据保护本机账户。代理规则不会绕过主网关、隐藏 WebRTC/UDP，不能视为匿名或绝对不泄漏工具。

## Android

```bash
npm run android:build
```

成功后开发 APK 为 `android/app/build/outputs/apk/debug/app-debug.apk`，版本为 `0.6.0-dev`、应用 ID 为 `cn.czzu.mica.dev`，与发布身份隔离。CI 的开发构建仍用临时 debug key，不同 CI APK 可能无法互相覆盖；它不是发布签名 APK。连接 Android ARM64 测试机后：

```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb shell monkey -p cn.czzu.mica.dev 1
```

测试应明确确认：普通网页 HTTPS 导航、Android WebView `PROXY_OVERRIDE` 启停、Range 和不支持 Range 的下载、多标签页互切、退到后台后的状态及进程清理。当前预览版默认拒绝摄像头/麦克风/定位，Android 网页文件上传尚未开放；Android 下载限应用前台，退后台自动暂停，跨进程重启会安全重新开始，不能承诺后台常驻下载。

## Android 发布签名（无需购买证书）

发布 APK 的身份为 `cn.czzu.mica`，`0.6.0` 对应 `versionCode=8`，并明确 `debuggable=false`。它可以和 `.dev` 版本共存，不会迁移或覆盖开发版的数据。`assembleRelease` 缺少签名输入时会失败，绝不降级为 debug-key 或无签名包。使用环境变量 `MICA_KEYSTORE_PATH`、`MICA_KEYSTORE_PASSWORD`、`MICA_KEY_ALIAS`、`MICA_KEY_PASSWORD`；不要通过命令行参数或仓库 Gradle 属性明文传密码。`npm run android:release` 构建，随后执行：

```bash
node scripts/verify-android.cjs android/app/build/outputs/apk/release/app-release.apk
```

校验独立检查 applicationId、版本名/码、非调试属性、APK v2/v3 签名及持久证书 SHA-256（`resources/android-release-certificate.sha256` 是可公开指纹，不是私钥）。本机 Windows 可使用 `scripts/android-release.ps1 -Initialize` 创建**仓库外**持久 PKCS12 身份，`-Build` 仅在当前构建进程解封密码并构建/验签；已有目录绝不覆盖。默认目录为用户主目录 `.mica-signing/mica-release`。初始化由使用者明确执行，不会在 npm/CI 中自动生成发布身份。

**必须另行安全备份私钥及可恢复的密码。** 当前密码以 Windows DPAPI CurrentUser 保护，只能由当前 Windows 账户/机器解封；复制 `.clixml` 到新电脑不等于密码备份。重装系统、丢失账户或密钥都可能使已安装发布版无法继续更新。不要将整个签名目录放进安装包、Git 或日志。本仓库不自动上传密钥到 GitHub；云端签名 job 仅在 workflow_dispatch 显式选择 `signed_android=true` 时使用 `android-release` 环境，需要维护者设置环境审批保护与 `MICA_KEYSTORE_BASE64`、`MICA_KEYSTORE_PASSWORD`、`MICA_KEY_PASSWORD`、`MICA_KEY_ALIAS` Secrets；未设置会失败，不能自动生成临时发布密钥。默认云端构建仍是隔离 `.dev` 开发包，签名 job 不会公开 Release。签名仅标识同一发布者，不等于商店上架、独立安全审计或已完成跨版本升级验收。

## 首页与日常浏览（0.6.0 预览）

- 普通新标签页可自定义壁纸、标准／简洁布局以及最多 12 个快捷网站，支持从收藏挑选、排序、编辑、撤销和重置。保存前可取消，本机图片会缩小并重新编码为 JPEG；不保留文件路径，不与无痕首页共用。Windows 请选择小于等于 12 MiB、3200 万像素的 JPEG 或 PNG。自定义首页、阅读样式、侧栏宽度和网站图标保存在本机的浏览器界面存储，不随收藏导出。
- Windows 通过工具栏左端按钮收起或展开垂直侧栏。拖动分隔线调整宽度，双击复原。聚焦分隔线可用方向键微调，Enter 复原。窄窗口仍使用抽屉。Android 可在「偏好设置」切换滚动收起底栏和边缘滑动；从网页左缘向右滑后退，从右缘向左滑前进，需有对应历史记录。边缘手势默认关闭。普通网页「页面工具 → 全屏浏览」隐藏浏览器栏，不接管系统栏；按系统返回退出。
- 普通网页的图标按来源（协议、主机和端口）缓存，最多 64 个，显示在普通标签、概览和首页快捷网站上。Windows 只尝试网页自身的同源图标或内嵌图标，缺失时尝试同源 `/favicon.ico`；Android 使用 WebView 图标回调，不向第三方图标服务提交地址。无痕页不写入图标缓存。该来源的浏览足迹全部删除后会移除对应缓存。
- 「页面工具 → 阅读模式」仅在主动点击时从当前普通网页本机提取纯文本（最多 800 段、10 万字符）。可调整字体、字号、行距和纸色；不保存正文，不渲染源网页 HTML。提取是启发式的，复杂、动态或正文过短的网页可能无法完整显示。关闭面板回到原页面，不重新请求正文。
- 「翻译网页」是 **Google 翻译第三方入口**，不是本地翻译引擎。仅普通 HTTPS 网页可用，排除常见本机和内网主机名及 IP。确认后将预览的网址（已去掉查询串和片段）发给服务商，在新标签页打开。路径本身也可能含私密信息，请勿提交内部、登录后或带访问令牌的页面。服务可用性取决于网络与目标站点。
- 「本站权限与数据」：Windows 普通 HTTPS 来源的摄像头和麦克风需原生弹窗授权，可按来源阻止或恢复询问，仅在本次会话有效；撤销不终止既有采集，需关闭或刷新相应网页。Android 以及无痕网页保持拒绝。**清理前会二次确认**，Windows 仅清当前来源的本地存储、数据库、站点文件系统、Service Worker 与 Cache Storage，不删除 Cookie 或 HTTP 缓存；Android 仅在 WebView 支持按站点删除时可用，包含同一主域下的子域和 Cookie，可能退出登录。不支持时不回退为全库清理，两端都不会删除收藏、历史或下载文件。

## 地址栏、收藏与足迹（0.6.0 预览）

- 地址栏输入后只在本机匹配普通标签、收藏与历史。支持多词、中文及网址片段，同一地址优先提供「切换标签」。按 ↑ / ↓ 选择，Enter 打开，Esc 取消；未选中时 Enter 仍提交原输入。无痕页不提供联想，普通页不会列出无痕标签。输入阶段不请求搜索引擎或网站图标。
- 「我的收藏」（Windows：Ctrl+Shift+O）支持改标题、单层文件夹、按标题或时间排序。编辑收藏时输入新文件夹名即可创建，留空回到未分类；文件夹随最后一条收藏移出而消失。旧收藏无需迁移。可通过系统文件选择器导出或导入 **Mica 收藏 JSON**（UTF-8，最多 2 MiB、合并后最多 2,000 条），不是 Chrome HTML 书签。导入需确认，只新增有效 HTTP(S) 地址，不覆盖重复项。备份仅包含收藏，未加密，网址可能含私人信息，请妥善保管。
- 「浏览足迹」（Windows：Ctrl+H）按本地日期分组，每个网址只保留最近一次访问。支持搜索、逐条或多选删除；「全选结果」包含未展开的匹配项。若列表顺序变化须重新选择。删除会同时移除最近关闭列表中匹配的网址，不删除收藏、已打开标签、Cookie 或站点数据。无痕下这两个管理面板只读，主动打开其中的网页仍在当前无痕页浏览。

## 标签管理和页面工具（0.6.0 预览）

- 点侧栏「概览」或小屏底部的标签数进入卡片视图。普通标签可固定到列表前部，取消固定后回到未固定区首位。Windows 可在侧栏拖动，或聚焦标签后按 Alt+↑/↓，触屏可用卡片上的「前移／后移」。仅在相同固定状态内移动，不会重新加载页面。固定不等于锁定，仍可关闭；是否跨重启保存取决于「恢复上次的标签页」。
- 「恢复关闭页」（Windows：Ctrl+Shift+T）按关闭顺序倒序打开本次运行最近 10 个普通网页，尽量恢复原来的位置和固定状态，使用新标签 ID 重新访问网址，不恢复表单和页面内的前进/后退栈。无痕页与起始页不计入；无痕模式不能打开恢复栈。删除足迹会移除栈中对应网址，清空足迹会清空栈；这些操作不关闭已打开的网页。普通模式下侧栏与卡片不展示无痕页标题和网址。
- 打开网页后点地址栏右侧的滑杆图标，进入「页面工具」。页内查找使用原生引擎，不向网页注入脚本；Windows 可按 Ctrl+F，Enter／Shift+Enter 切换匹配，Esc 关闭。切页或重新载入时清除查找词，不写入浏览器历史。
- Windows 整页缩放（Ctrl+加号、减号、0），Android 文字缩放。50%～200%，按完整主机名记住最近 200 个非默认设置；点击百分比恢复 100%。缩放偏好独立于浏览历史。无痕缩放不会读取普通设置，仅在当前无痕组内共享。Android 还可临时请求桌面网站，切换会刷新当前标签，网站是否返回桌面布局取决于站点。
- 普通页可复制链接或在本机生成二维码，Android 另提供系统分享。二维码仅在点击后生成，不请求外部二维码服务；超过 1,200 个 UTF-8 字节的链接请改用复制。分享使用完整网址，可能包含参数、令牌等私人信息。无痕页不提供这些分享按钮。

## 标签页与重启恢复

开启「恢复上次的标签页」后，两端都按原顺序保存普通标签，包括新标签页、重复网址和最后选中的普通标签。普通与无痕标签合计最多 40 个。达到上限时请先关闭不再需要的标签；不会静默丢掉第 41 页。重启只加载当前网页，其他网页在选中时加载。恢复的是地址和标题，不包括网页表单、滚动位置或未提交的内容。

从 0.2.0 升级时只能迁移旧版实际保存的网页记录。旧版未保存的空白标签、原始标签 ID 和选中位置无法还原。Windows 同一配置目录重复启动会唤回已有窗口，不会自动打开第二个进程参数中的网址；正常退出会暂停未完成下载。

## 隐私与广告拦截（0.6.0 预览）

点击地址栏盾牌或侧栏「隐私与广告拦截」。两端默认使用同一份离线广告域名表，匹配 HTTP(S) 网页子资源，不过滤主页面、浏览器更新和独立下载任务。自定义拦截支持域名及子域名，白名单仅按地址栏的精确主机名放行。每组最多 256 行，使用 ASCII 域名（国际化域名请用 Punycode），不支持通配符、路径、正则或完整 ABP 语法。更改后刷新网页。计数只表示本页被拦下的请求次数，不写入浏览历史。页面内嵌内容、部分重定向、Service Worker 等可能不经过过滤回调。

从侧栏新建无痕页（Windows 另可按 Ctrl+Shift+N）。同一批无痕页共享独立会话，弹窗继承来源模式，最后一页关闭时清理，切回普通标签本身不会结束无痕会话。无痕网址、标题和选中状态不写入 Mica 历史或恢复列表；无痕页禁用用户脚本、网页调试、添加收藏、新建下载和永久规则编辑。可在当前无痕标签临时放行网站。Windows 使用不持久化的 Chromium 分区；Android 要求系统 WebView 支持 MULTI_PROFILE，不能隔离就不打开，不能和 WebView 调试同时启用。Android 独立配置可能暂时写入磁盘，删除可能异步或延迟到下次冷启动，异常退出后启动时重试。只清理 Mica 自建的临时配置，不清空普通 Cookie。

关闭最后一个活动无痕页后，优先回到上次选中的普通标签。切换时，无痕页中的未提交订阅草稿、搜索词和标签提示不会带到普通页。Windows 正常退出会等待当前及之前无痕组清理，最多为此等待 5 秒。Android 在仍有无痕页时禁用窗口截图和界面自动填充，最后一页关闭后等普通界面完成绘制才恢复；切换到后台或再次打开无痕页会使旧的绘制确认失效。

Android 测试 APK 的 `privacyTest=true` 是独立选用的离线仪器化分支：只创建临时无痕标签，验证独立 Cookie/站点存储、关闭后重新隔离、历史与会话排除、拦截与临时放行。请在空白测试环境单独运行；`MICA_PRIVACY_UNAVAILABLE` 表示只验证了不支持时的拒绝行为，不代表隔离测试通过。

无痕不是匿名或安全擦除。网站、网络服务商、代理、系统及输入法仍可能保留信息。普通收藏、下载、浏览历史等可从管理面板查看，主动修改全局设置仍会保存。

## 开发者模式、脚本插件与主题

设置内可选「日间／夜间／跟随系统」，快捷按钮按实际生效的明暗状态切换。浏览器外观与原生窗口配色同步；网页是否提供深色样式仍由站点支持决定，不强制反转颜色。

开发者模式默认关闭。Windows 的 F12／Ctrl+Shift+I 与「检查当前网页」只检查当前 HTTP(S) 网页，不向网页提供原生桥。Android 可在开发者模式下单独开启本次会话的 WebView 调试；这会开放**所有 WebView（含浏览器 UI）**给已授权的调试电脑，应仅在信任的本机 USB 调试环境使用。退到后台、重启或关闭开发者模式后自动关闭，不会把发布 APK 标成 debuggable。

插件首版是双端 `.user.js` 用户脚本，**不是 Chrome 商店扩展，也不是完整 Tampermonkey/GM 运行环境**。支持粘贴源码、预览名称/匹配网站、原生安装确认、默认禁用、逐项启停和移除。Windows 另支持选取本地脚本文件，Android 可粘贴文本。每个脚本最多 256 KiB、最多 50 个。仅支持 `@match`／`@exclude-match`、`@grant none`、`@run-at document-end` 或 `document-idle`（均在文档加载后执行），不执行 `@require`、`@resource`、远程更新或 GM 特权接口。通配匹配使用路径和查询部分（不含片段），只执行顶层 HTTP(S) 网页，排除本地/保留 IP 和浏览器 UI；不进行 DNS 层的网络隔离承诺。

**脚本与网页共享页面环境，可以读取、修改及通过网页能力发送所匹配网站的数据；请只安装信任的源码。** 脚本不会获得 Node、文件系统、原生桥或证书豁免能力。禁用或移除仅影响后续加载，已执行的脚本无法自动撤回，需要重新加载网页。

## Windows 安装包与发行版

```powershell
npm run dist:win
```

需本地能下载与运行 electron-builder 对应 Electron x64 二进制、完整构建 NSIS 依赖。每次构建写入全新的 `release/windows-<唯一后缀>/`，不会清理或复用旧的 `release/win-unpacked`；最新成功产物路径记录在 `release/windows-build.json`。独立目录包含安装器、SHA-256、构建 manifest、对应内核源码和许可；保留整个目录以便核验。安装包提供安装目录选项和标准 Windows 安装流程。当前生成物**未进行代码签名**，不要求购买证书即可构建；请从本仓库来源获取并核验 SHA-256。Windows SmartScreen／智能应用控制可能阻止未签名程序，项目不会关闭这些保护、安装自签根证书或保证不出现未知发布者。自签名不等于公开可信签名；可另行评估符合 Microsoft Store 要求的 MSIX 发行（不是让现有 EXE 自动获得免费签名），本轮未上架。

覆盖安装前请先正常退出 Mica。安装器会在调用旧版卸载程序前检查目标目录和已登记的旧安装目录，尝试打开主程序、两份 ASAR、内核及部分关键运行库，不会为此写文件或按进程名强制退出程序。如果出现「文件正被占用」，请按提示关闭正在使用该文件的应用，再点「重试」；不确定时可点「取消」。Win32 错误 `32` 表示共享冲突，即使文件还能读取，也可能不允许重命名。`5` 可能是权限或只读属性问题。静默安装预检失败时返回对应的非零错误码。预检不保证其他文件或后续步骤一定成功，不要手动删除安装目录或配置目录。Windows 构建工作流会在全新的托管运行器上实测首次安装、文件被占用时的安全退出、解除占用后的同版覆盖，以及测试配置文件是否保留。

在 GitHub Actions 手动运行发行工作流只构建、验测并上传私有于任务的产物，不创建 Release。创建 `v*.*.*` tag 前必须使 tag 去掉 `v` 后与 `package.json` 和 Android `versionName` 一致，`npm run check:release` 会拒绝不一致；Android 开发 APK 名称随项目版本生成。tag 构建成功后仍只创建**预发布草稿**，不会自动公开或变成正式版。正式 Android 发行还需要持久 release 签名、递增的 `versionCode`、覆盖安装与数据保留验收；仅修改 tag 不满足这些条件。

应用内检查更新**只读取 GitHub `/releases/latest` 稳定通道**，不会发现草稿或预发布。因此在尚无公开正式版时，显示「暂无公开正式版本」是预期，不能算已验证真实版本升级。更新元数据必须属于本仓库精确 tag 发布页，并具有该版本、该平台的有效已上传安装包；缺包不会提示「可以升级」。Android `.dev` 开发包与生产包隔离，仅匹配 `-dev-Android-arm64.apk`，不会宣传生产 APK 可直接覆盖开发应用；即使存在新开发包，签名连续性仍须另外验证。

GitHub 托管的安装包不是签名自动更新器：用户从官方 Releases 页面核验 SHA-256 并决定安装。App 只提供已校验的官方发布页链接，不会静默下载、写入启动项或自行执行升级。发布说明与检查状态分开显示，避免把 Release 正文当成「已是最新」状态。

## 技术边界

Mica 目前是双端应用样机／beta。Android 与 Windows 的 Chromium/WebView 内核由系统或 Electron 更新节奏决定。暂不提供 WebExtensions、Google 账号同步、密码跨站自动填充、端到端加密云同步或隐私/安全匿名保证。Electron 发行包完整 Chromium 的体积远大于轻量 WebView 包；Android 不内置 Google/Play API。APK、自动更新与网站兼容性须在真实 Windows/Android 设备逐项实测。

## 开源许可

项目应用源码按 GPL-3.0-only 许可（完整文本见 `LICENSE`）；Mihomo 按各自精确上游版本的 GPL-3.0-or-later 条款再分发。运行时安装依赖及 WebView/Chromium 上游组件保持各自独立许可证，另见 `THIRD_PARTY_NOTICES.md`。
