# 测试与性能验收手册

本文汇总本地开发、提交前自检、Windows 打包验收、Android 真机仪器化测试与性能基线的标准跑法及踩坑记录。除下文明确标注为联网的模式外，自动化测试应使用独立临时配置且不访问外网。日用资料只可在用户明确授权、预先备份的覆盖验收中使用；常规测试不得触碰真实配置。

## 1. 提交前静态与单元门禁

在仓库根目录执行（Node.js 22+，Go 工具链见 `native/subscription/go.mod`）：

```bash
npm ci                 # 首次或 package-lock 变化后
go -C native/subscription test -mod=readonly ./...  # 含 Base64、AES、AGE、URI 与失败边界
npm run build          # 本机订阅解码器 + tsc --noEmit 严格类型检查 + vite build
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

四个常规桌面自动化模式（仅 `--smoke-test` 会访问外网；需私有测试订阅的在线代理模式另见 2.3）：

| 命令 | 覆盖范围与隔离方式 | 关键通过标记 |
| --- | --- | --- |
| `npm run test:desktop`（`--smoke-test`） | 启动主窗口、加载 `https://example.com`、检查页面桥隔离、启动/停止 dummy mihomo 核心、检查 GitHub `/releases/latest` 更新元数据逻辑、回到首页、新建标签并在结尾保存会话状态。**注意：`--smoke-test` 会真实访问 `https://example.com` 并请求 GitHub Releases API；其余三个桌面模式使用本地回环或内存夹具。** | `MICA_SMOKE_GITHUB_UPDATE_OK`、`MICA_SMOKE_OK`（含 `version=...`） |
| `npm run build && node scripts/launch-desktop.cjs --feature-test` | 拦截 `feature.mica.example` 本地响应（不访问 DNS/外网），验收开发者模式门禁、主题、用户脚本安装确认与 `@require`、预加载隔离世界等；使用独立临时配置目录。 | `MICA_FEATURES_OK`（以及子项 `MICA_..._OK`） |
| `npm run build && node scripts/launch-desktop.cjs --privacy-test` | 本地回环 HTTP 页面与独立临时配置，验收广告拦截、自定义域名/白名单、无痕会话隔离与关闭清理、无痕下禁止规则修改等。 | `MICA_PRIVACY_OK`（连同多个子项 `MICA_TAB_SEARCH_OK`、`MICA_SIDEBAR_RAIL_OK`、`MICA_SETTINGS_BACKUP_OK` 等共 19 个 `MICA_*` OK 标记；顶栏覆盖 632/636/640/760/800/820/821/1050/1280） |
| `npm run build && node scripts/launch-desktop.cjs --media-test` | 本地回环页面与临时下载目录、替换系统保存对话框：视频控制、下载、长截图/可见区域截图/PDF、自定义搜索模板与标签休眠。 | `MICA_MEDIA_OK` |

`--smoke-test` 不执行第二次启动来核对重启恢复，只会在结尾保存会话状态；若设置 `MICA_DNS_LIVE_TEST=1`，还会真实校验 DoH 成功、不可达上游回退与恢复后网页访问。

### 2.1.1 Windows 半屏贴靠（真实 OS 窗口与文件选择器）

`--privacy-test` 里小于窗口最小宽度的尺寸属于合成视口压力测试；要验证真实 Aero Snap（Win32 窗口外框、隐形边框、DWM 可见边界、客户区和系统文件选择器），先 `npm run build`，再运行：

```powershell
# 默认三档渲染 DPR（native 为系统 125%，1 与 1.5 为 --force-device-scale-factor），快捷键 Win+← / Win+→ 贴靠：共 6 组
npm run test:snap

# 指定档位并追加标题栏真实鼠标拖动贴靠（--drag）：例如 1.5 下快捷键 2 组 + 拖动 2 组
npm run test:snap -- --scales=1.5 --drag
```

- 脚本为每次用例创建独立的 `%TEMP%\mica-snap-audit-*` 配置目录（结束后删除），不触碰日用配置、不修改系统显示缩放。
- `scripts/windows-snap-audit.ps1` 在发送 `Win+←` / `Win+→` 或标题栏拖动前核对 `HWND` 所属 PID、前台窗口与物理按键是否被占用；无法确认前台时立即中止，不向其他应用发快捷键。读取 DWM 可见边界（`DwmGetWindowAttribute(DWMWA_EXTENDED_FRAME_BOUNDS)`）而非只看含隐形边框的 `GetWindowRect`。
- 系统打开文件对话框由 `scripts/native-dialog.ps1` 通过 UI Automation 定位 `FileNameControlHost` 后发送 `BM_CLICK`，不注入全局键鼠。
- 通过标记：`MICA_SNAP_GEOMETRY_OK`、`MICA_SNAP_UI_OK`、`MICA_SNAP_BACKUP_OK`、`MICA_SNAP_WINDOW_OK`，结尾输出 `MICA_WINDOWS_SNAP_AUDIT_OK cases=N`。
- 注意：测试期间不要移动鼠标或切换前台窗口，也不要并行运行其他会操作前台窗口的桌面测试。强制 DPR 1.0/1.5 只改变渲染器缩放（系统 `GetDpiForWindow` 仍为 120，即 125%）；真正的系统 100%/150% 全局缩放必须在独立登录会话中修改「设置 → 系统 → 缩放」后另测。

### 2.1.2 浏览器密码本提示

```powershell
npm run build
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/credential-ui-check.cjs -ArgumentsJson '["--out=.workbuddy/credential-loopback-source"]'
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/credential-ui-check.cjs -ArgumentsJson '["--exe=release/windows-XXXX/win-unpacked/Mica.exe","--out=.workbuddy/credential-loopback-unpacked"]'
```

脚本在独立后台 Win32 桌面启动临时资料的 Electron 窗口，不切换输入桌面、不发送全局键鼠，只加载内存协议响应，不连接真实 `localhost:3007` 或外网。覆盖输入时不弹保存、真实输入事件提交后询问、取消保存、两个账号分别保存、回访选择并填入、原记录更新、失败登录不保存、同来源导航后保存与跨站陈旧确认拒绝；只有完全匹配来源的已存账号才提示快捷填入。另预存合成记录后打开 `http://localhost:3007/login`，检查提示、确认填入、零自动提交；`127.0.0.1` 和 `[::1]` 各用独立记录验证；不同端口、协议、主机及伪装子域不能复用密码。HTTP 提交保存和新增密码草稿均保留原来源。检查 632 px 提示条布局、快照和加密存储不含测试密码明文；截图及 `acceptance.json` 写入 `--out`，成功输出 `MICA_WINDOWS_CREDENTIAL_UI_OK`，含 `fill-submit=0`、`save-after-submit=true`、`failed-login=excluded`、`loopback=true`。`node --test tests/credentials.test.cjs tests/credential-submissions.test.cjs tests/lifecycle.test.cjs` 另验证被动识别不读取输入值、非可信事件不读取密码、预加载允许范围、90 秒候选过期，以及无痕、锁定、非 HTTPS 且非本机回环、嵌入表单和验证码等拒绝路径。不要在真实站点或日用配置重放夹具。

Android 的脚本点击、真机点按和停靠式软键盘是三种不同的证据，见[第 4.3 节](#43-密码提示与软键盘)。

### 2.1.3 Windows 源码与开发者工具

在已构建的源码目录运行 `node scripts/launch-desktop.cjs --feature-test`，或用打包版 `Mica.exe --feature-test`。`desktop/page-source-test.cjs` 通过本地响应加载有查询参数和锚点的网页，修改 DOM 后触发原生右键菜单项，在独立源码窗口查找响应里的原始文字；确认脚本与预加载禁用、历史和标签数量不变。另测 `Ctrl+U`、`Esc`、`Ctrl+W`、`F12`、`Ctrl+Shift+I` 及取消和允许两条路径。应同时看到 `MICA_PAGE_TOOLS_OK` 与 `MICA_FEATURES_OK`。该测试模拟菜单选择和原生确认答复，不向公网发请求。完整功能测试还会向系统剪贴板写入测试标记。

手工复核时用无个人信息的普通测试页，右键指定元素后确认开发者工具选中该元素；在设置中关闭开发者模式，检查工具随之关闭。确认无痕、首页和浏览器界面无法检查，旧菜单在重新加载后无效。单测：`node --test tests/context-menu.test.cjs tests/userscripts.test.cjs`。

### 2.1.4 内置翻译

```powershell
node --test tests/translation.test.cjs tests/translation-ai.test.cjs tests/translation-state.test.cjs
# 本机默认使用 §2.1.10 的后台窗口矩阵。
# 历史 scripts/translation-ui-check.cjs 未迁入后台白名单，需另行授权的独立环境，不在当前桌面自动执行。
```

通过标记 `MICA_TRANSLATION_UI_OK`。仅在新建临时资料目录运行，HTTPS 页面、Google 和自定义 AI 接口均为内存夹具，不访问外网、不使用私人代理。核对原生三点菜单打开时网页视图仍附着且尺寸非零、确认前零请求、不带 URL/Cookie/网页凭据、原页双语与仅译文、选区仅文本、表单／代码／隐藏／编辑区排除、去重和两路并发、取消后不追加请求、恢复不覆盖网页自身更新，以及 390/632 px 控件布局。另经实际配置界面保存 AI 地址、模型和合成密钥，核对密钥加密、不回传界面、只发往指定接口；自动翻译须确认授权，下一页自动启动，恢复不循环重译，关闭后下一页零请求。`--out` 另外保存合成页面与面板截图，原生页面截屏带非空像素检查。

单测还覆盖确认和类型边界、响应大小、陈旧文档／旧回调不影响新任务、恢复等待期间取消阻止后续启动、AI 请求和纯文本响应、自定义地址更换不得沿用旧密钥、损坏加密配置不得覆盖。Android `PageComfortTest`、`TranslationConfigTest` 检查同等语言／来源／响应和候选提交限制；APK 校验逐字节核对内置 `translation-page.js`、`credential-monitor.js` 和 `credential-form.js`。以上不代表真实服务可用性或 Android 真机触控验收，边界见[翻译说明](translation.md)。

### 2.1.5 收藏栏与后台桌面

日常静态、单元、构建检查在后台运行；收藏栏窗口验收默认放到不切换屏幕的独立 Win32 桌面：

```powershell
npm run build
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/bookmark-bar-ui-check.cjs
# 验收解包版或安装版时，参数使用 JSON 字符串数组；路径按当次产物调整。
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/bookmark-bar-ui-check.cjs -ArgumentsJson '["--exe=G:/github/browser/release/windows-XXXX/win-unpacked/Mica.exe","--out=.workbuddy/bookmark-bar-unpacked"]'
```

- 通过标记 `MICA_BOOKMARK_BAR_UI_OK`。用临时配置内的 77 条合成收藏核对地址栏下方布局、文件夹分组、长名称省略、宽度溢出、18 条一页的原生菜单路由、右键新标签、收藏修订变化后的旧菜单失效、管理入口和显示开关。菜单选择由夹具模拟，原生网页视图附着和非空像素为实际检查，不冒称手工点按系统菜单。
- Windows 宽／窄窗口及 Android 手机／竖屏／横屏外壳共 5 档截图保存在输出目录；Android 使用单独只读预加载夹具与当前产物的真实前端资源，不接入桌面原生快照。这只是布局验收，不代表 Android APK 已部署或真机触控验收。图标只使用本机缓存 PNG 或通用图标，不向收藏网站提前发请求。
- `run-isolated-desktop.ps1` 只接受 `scripts/` 内显式声明 `MICA_BACKGROUND_TEST` 的测试，使用 `CreateDesktopW` 与 `STARTUPINFO.lpDesktop` 启动 Node／Electron，不调用 `SwitchDesktop`，不使用全局键鼠。回执记录前后输入桌面及独立桌面观察到的窗口数；超时或失败只收尾本次 Job 内的子进程。不可见窗口用截图同步布局帧。
- 这不是安全沙箱或独立 Windows 账号：注册表、剪贴板和用户权限仍可能共享，不能因此读取日用资料、写剪贴板或运行任意脚本。普通虚拟桌面也不隔离系统按键。真实 `Win+方向键`、拖动、系统缩放和需要前台焦点的系统对话框测试，需在另行同意的空闲时段、独立登录会话或虚拟机中进行，不能在用户工作时自动运行。

### 2.1.6 独立密码 CSV 导入

入口为「密码本 → 导入 CSV」，支持 Chrome 的 `name,url,username,password,note`，`note` 可选。只处理用户主动选择的本机文件，不自动读取 Chrome 密码库。文件需为 UTF-8（可带 BOM）、≤2 MiB、≤10000 条；新增后密码本合计最多 10000 条，加密文件双端读写均限 8 MiB。完整备份仍独立受 6 MiB 内容与 8 MiB 容器限制。密码 ≤512、用户名 ≤200、名称 ≤80、备注 ≤500 字符。双引号按 CSV 标准转义，字段内逗号及多行备注可用；密码首尾空格不删除。已存记录按完整来源（含协议及端口）与用户名去重；相同密码记重复，不同密码记冲突，均保留本机或文件内第一条，不自动覆盖。

```powershell
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/credential-csv-ui-check.cjs -ArgumentsJson '["--out=.workbuddy/credential-csv-source"]'
# 将 --exe 改为当次解包版或安装版的绝对路径。
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/credential-csv-ui-check.cjs -ArgumentsJson '["--exe=G:/github/browser/release/windows-XXXX/win-unpacked/Mica.exe","--out=.workbuddy/credential-csv-unpacked"]'
```

- 成功标记 `MICA_CREDENTIAL_CSV_UI_OK`。临时资料包含 1 条原有及 5 条 CSV 合成记录，确认后新增 2、重复 1、冲突 1、无效 1；取消和重导不改密码库。另导入 500 条合成账号，再用含 553 条有效及 1 条无效记录的 CSV 重导，必须只新增 53、重复 500、无效 1、超容量 0；原 500 条元数据与全部密码不变。实际调用系统解密，仅返回原密码保留及导入密码精确相等的布尔结果；记录和密文不进入结果日志。连续两次冷启动恢复共 556 条且未锁定。列表首次只渲染 60 条，继续显示增至 120 条，搜索能找到原先未渲染的末条记录。
- 系统文件框及确认选择由夹具代答，不宣称实际人工操作对话框。Windows 宽窄窗口与 Android 三种尺寸核对按钮边界、重叠和触控高度。Android 此项只是共享界面布局验证；解析、容量、错误脱敏及密码库往返由 `CredentialCsvTest` 验证，未代替设备文件选择器验收。
- 原生读取、解析及确认期间不向界面返回 CSV、路径或密码，错误不带源行；确认只显示汇总数量。修订号或标签变化、无痕、密码库锁定、取消、过期均不写入；Android 确认期间退后台即取消。原 CSV 是明文，用户需要另行妥善删除或保管，应用不擅自删除来源文件。

### 2.1.7 Windows 网页视频全屏

```powershell
node --test tests/fullscreen.test.cjs tests/sites.test.cjs tests/lifecycle.test.cjs tests/playback.test.cjs
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/fullscreen-ui-check.cjs -ArgumentsJson '["--out=.workbuddy/fullscreen-source"]'
# 将 --exe 改为当次解包版或安装版的绝对路径。
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/fullscreen-ui-check.cjs -ArgumentsJson '["--exe=G:/github/browser/release/windows-XXXX/win-unpacked/Mica.exe","--out=.workbuddy/fullscreen-unpacked"]'
```

- 成功标记 `MICA_FULLSCREEN_UI_OK`。脚本使用全新临时资料、内存 HTTPS 页面和本地画布生成的静音视频；普通页、无痕页及获授权的跨站 iframe 均须实际进入 HTML 和原生窗口全屏，网页视图从 `(0,0)` 铺满原生客户区，截屏彩色像素超过半数，保存 `fullscreen-player.png` 与 `acceptance.json`。
- 验证 Esc、播放器退出、导航、切换／新建／关闭标签后恢复；进入前已最大化或处于窗口全屏时保留原模式。没有用户手势、未获 Permissions Policy 授权的 iframe 不能全屏。单测另覆盖陈旧框架／会话／视口、关闭和崩溃清理；其他权限仍按原规则，自动全屏、屏幕采集及未经确认的摄像头／麦克风保持拒绝。
- `--expect-denied` 可对修复前的已安装版使用临时资料复现「未完成全屏或未铺满」，不把它作为通过回执。安装前核对回执中的可执行路径、版本及 ASAR SHA-256 与本次构建完全对应。所有 GUI 检查经独立后台桌面执行；Esc 只发送给自有测试网页，不切换输入桌面、不发送全局键鼠、不访问外网或日用资料。此项不代表 B 站真实网络、登录、DRM 或特定视频可用性，也不代替 Android 真机测试。

### 2.1.8 可靠性基础子批次

```powershell
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/ux-foundation-ui-check.cjs -ArgumentsJson '["--out=.workbuddy/ux-foundation-source"]' -TimeoutSeconds 240
# 打包版/安装版在 ArgumentsJson 追加 --exe=<Mica.exe 绝对路径>，并分别指定新的 --out。
```

仅在私有后台 Win32 桌面运行，临时 profile 预存 200 条合成下载以验证共享 UI 的 Android 容量边界，不放宽 Windows 新建任务的 100 条上限。验证搜索/状态筛选、当前结果全选、100+100 分批、部分失败停止与显式重试、无关成功不清错误、清理记录保留文件、关于页身份和两次冷启动资料/翻译偏好。协议响应全部在内存拦截，不访问真实站点或服务；诊断复制替换为测试进程内捕获，避免修改跨桌面共享的系统剪贴板。截图含 1230 与 632 逻辑像素宽度，另验非空像素及横向溢出。成功写 `acceptance.json`，输出 `MICA_UX_FOUNDATION_OK`。后台桌面回执应显示 `inputBefore/inputAfter` 不变、`privateWindowsObserved>0`。

同一脚本另验 UX-02 原生错误子批次：取消导入/导出不报错、8 MiB 超限后重新选择、错误口令保留输入和文件后重试、导出磁盘失败后重试、无关导出不清恢复错误、离页后迟到失败不污染新页、密码保存失败不写库且保留草稿、旧修订拒绝，以及翻译连接测试超时后显式重试。系统选择框和服务响应在测试进程内替换，不调用当前桌面的选择器或真正的翻译服务。可指定独立 `--out=.workbuddy/native-errors-source`，另用 `--exe=<win-unpacked/Mica.exe>` 运行同一矩阵并核对 ASAR 与构建 ID。

本批次源码、打包与安装版结果及 Windows 完整备份覆盖见[发布手册 §8.28](release-runbook.md#828-ux-02-原生错误子批次)。Android 错误桥后续以独立套件完成当前构建的隔离真机 6/6 和正式签名候选核验，见[§8.29](release-runbook.md#829-android-原生错误隔离验收)及[§4.0.1](#401-原生错误隔离矩阵)；该正式候选尚未覆盖日用包，不能沿用先前启动修复的 25/25 或覆盖记录代替本批验收。

单元边界见 `tests/ux-foundation.test.cjs`：0/1/100/101/200 条、混合状态、删除/过期跳过、取消尚未发送批次、异常回执、代理阻断、错误脱敏和错误归属。`tests/native-action-errors.test.cjs`、`tests/bridge.test.cjs` 另核对 14 码双端目录、版本/未知码降级、消息与 cause 脱敏、IPC 来源守卫、工作线程错误码、磁盘/权限错误保留、Android 超时及重复/迟到回包。此脚本不是 Android 真机、真实磁盘写满、实际系统剪贴板或系统缩放验收，不得据此将这些项目标记为通过。

### 2.1.9 备份部分恢复回执

```powershell
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/backup-receipt-ui-check.cjs -ArgumentsJson '["--out=.workbuddy/backup-receipts-source-fresh"]' -TimeoutSeconds 300
# 打包版/安装版追加 --exe=<Mica.exe 绝对路径>，分别使用全新的 --out。
```

成功标记为 `MICA_BACKUP_RECEIPTS_OK partial=verified retry=explicit coldStarts=2 rollback=review-required`。全新临时 profile 中实际导入合成加密备份，检查收藏成功、脚本部分无效、密码保存失败的逐类新增/跳过/错误码；无关导出取消不得清除恢复回执。重新选取修正文件只预览，显式确认后只补缺失记录，再次导入全为重复。事务写入处注入磁盘满，确认完整回滚及显式重试；连续两次冷启动核对四类资料。最后在临时 profile 的真实文件提交/还原边界制造回滚不完整，界面必须显示“导入结果待核对”、不提供快捷重试，并停止界面设置和首页的后续写入。

每轮保留 8 张宽/窄窗口截图、像素非空与横向溢出检查，以及绑定构建 ID、源码摘要和打包 ASAR 摘要的 `acceptance.json`。错误不含原始 IPC、路径或测试秘密。文件选择在测试进程内代答，不使用当前桌面的系统选择器、全局输入、系统剪贴板、外网或日用资料；磁盘满和回滚失败为可控故障注入，不宣称实际填满磁盘。源码、解包及安装版必须使用同一构建，不复用旧版本回执。交付记录见[发布手册 §8.30](release-runbook.md#830-备份部分恢复回执)。

`tests/backup-receipt.test.cjs` 另核对四种状态、容量不足、14 个稳定码、旧字符串兼容脱敏，以及缺失/负数/小数/不守恒计数时禁止宣称完成和继续首页写入；`tests/lifecycle.test.cjs` 与 Android `BackupStoreTest` / `BackupCommitTest` 验证原生实际计数、只传编号、显式重试去重及回滚错误传播。

### 2.1.10 翻译任务恢复矩阵

```powershell
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/translation-task-ui-check.cjs -ArgumentsJson '["--out=.workbuddy/translation-tasks-source-fresh"]' -TimeoutSeconds 300
# 解包版/安装版追加 --exe=<Mica.exe 绝对路径>，分别使用全新的 --out。
```

通过标记 `MICA_TRANSLATION_TASKS_OK`。全新临时 profile、离线页面及 Google 响应，分别核对 401/403、429、无效响应、部分成功后 503、停止后迟到响应、异常写回回执、恢复回执失败后显式重试。进度查询故障在原生状态边界注入，必须保留上次 `3/3` 和显示独立编号；刷新仅同步状态，设置查询等无关成功不清任务错误或重发正文。保存目标语言偏好，连续两次冷启动核对偏好/合成收藏保留且无翻译重放。

每轮保留 8 张 1230/390 逻辑像素宽度截图，验证像素非空、提示可见和无横向溢出；回执绑定构建 ID、源码与 ASAR 摘要。所有 GUI 经私有 Win32 桌面，不使用日用 profile、外网、系统剪贴板或全局输入。HTTP 错误与写回/恢复异常为受控注入，不冒称真实接口、网络故障或真实 AI 额度测试。重试是恢复后整批重新翻译，可能再次产生费用，并非只补失败段。

`tests/translation-state.test.cjs` 使用独立计时器和可执行 effect 的 Hook 宿主，验证旧轮询与新命令、启动与停止、文档替换、停用后重启、配置成功与未解决错误及自动失败不重放。`tests/translation.test.cjs` 另核对 20 秒超时原因、部分已确认数量、失败响应体不读取、恢复回执无效保留任务；Android `PageComfortTest` 校验严格整数和布尔回执、权限/额度码。

### 2.1.11 代理动作恢复矩阵

```powershell
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/proxy-action-ui-check.cjs -ArgumentsJson '["--out=.workbuddy/proxy-actions-source-fresh"]' -TimeoutSeconds 360
# 解包版/安装版追加 --exe=<Mica.exe 绝对路径>，分别使用全新的 --out。
node scripts/android-ux-check.cjs --serial=<已授权空闲平板> --suite=proxy-actions --install-debug --cleanup-debug --out=.workbuddy/android-proxy-actions-fresh
```

Windows 通过标记 `MICA_PROXY_ACTIONS_OK`：真实本机 mihomo、合成公网 IP 节点、进程内控制器超时/503/等待屏障。检查连接错误只含编号、无关查询不清错误、不自动重发、失败切换保留上次成功节点，明确重试仍连接原失败节点而非默认节点。取消后候选内核退出、配置清理、普通/无痕路由保持阻断、迟到就绪不再提交；连续两次冷启动不连接，只有用户明确选择后恢复。每轮 8 张 1230/390 宽度截图，像素非空、无横向溢出并绑定构建/源码/ASAR；只用私有 Win32 桌面和临时 profile，不发全局输入或用系统剪贴板。

Android 独立 `proxy-actions` 套件包含 `proxy-actions → proxy-cold → proxy-cold → proxy-cleanup` 四阶段，受控本机控制器超时/503与屏障，验证就地编号、原目标重试、取消代次、候选清理、两次冷启动持续阻断和最终明确重连。保留 4 张自有应用窗口截图；拒绝覆盖已有 `.dev`，校验正式 APK/原测试包及系统偏好不变，结束仅卸载本次两个测试包。故障为本机边界注入，节点不发起外网连接；不据此宣称真实远端可用、切网/出口故障或系统回收已验。

`tests/proxy-actions.test.cjs` 的 effect 宿主检查重复提交、取消与迟到失败/成功、面板重开及目标移除。`tests/lifecycle.test.cjs` 执行真实生产分发：显式节点重试、保护开/关下取消仍阻断、取消后恢复记录为关闭、旧请求不得重启，以及过期取消不拆已提交连接。Android `NetworkGuardTest` 另验关闭自动断线保护时取消仍持久化阻断、尚未启动和标记写入失败时的保护状态。

### 2.1.12 密码本动作恢复矩阵

```powershell
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/credential-action-ui-check.cjs -ArgumentsJson '["--out=.workbuddy/credential-actions-source-fresh"]' -TimeoutSeconds 300
# 解包版/安装版追加 --exe=<Mica.exe 绝对路径>；每轮使用新 --out。
node scripts/android-ux-check.cjs --serial=<已授权空闲平板> --suite=errors --install-debug --cleanup-debug --out=.workbuddy/android-credential-actions-fresh
```

Windows 标记 `MICA_CREDENTIAL_ACTIONS_OK`：只用临时 profile 与合成 CSV，经原生导入器和 DPAPI 密码库检查格式/容量/锁定/权限/空间错误、取消不写入、冲突不覆盖、部分计数、重复导入不改密文、异常回执不冒称成功。删除写入失败保留原库，资料修订后旧确认不得提交；“重新确认删除”只打开确认，实际删除仍需确认一次。导入与删除各自的错误不被其他成功清除；重复点击仅一个原生请求，面板重开不显示旧超时。两次冷启动逐项核对合成记录且不重放导入。

每轮保留 8 张 1230/390 逻辑像素宽截图，检查非空像素、无横向溢出、错误正文有可读宽度且操作区位于正文下方，再人工查看截图。回执绑定构建、源码和 ASAR。仅私有 Win32 桌面，不读日用 profile、不使用全局输入/剪贴板或外网。选择器和确认选择由夹具返回，磁盘/权限/加密故障在原生密码库边界注入；不代表真实磁盘耗尽或实际文件选择器手感验收。

Android 复用完整 `errors` 六阶段，在 `errors-credentials` 新增合成 SAF CSV 取消、错表头、超限、加密失败、重新选择并确认、部分计数、重复导入不改密文、删除失败/修订过期/重新确认。连同备份和翻译回归共 13 张自有应用截图；只安装本次 `.dev`/`.dev.test`，保留日用 APK、原测试包及系统偏好，结束清理本次测试包和 CSV。系统文档选择器由仪器化拦截，不冒称真实 DocumentsUI 操作；Keystore 成功保存和冷启解密是真实执行。

`tests/credential-actions.test.cjs` 用可执行 effect 的宿主检查回执上下界/整数/合计及意外字段丢弃、取消、最新修订重选、同步互斥、过期删除确认、错误隔离、文档/面板归属和锁定拒绝。`tests/credential-csv.test.cjs` 检查原生分类保留与取消/失败不提交；`tests/lifecycle.test.cjs` 执行真实分发，确认同一标签发起导航即使尚未收到新文档事件也拒绝旧导入。Android JVM 增补 CSV 稳定码和删除编号/缺失记录无修改检查。

### 2.1.13 收藏恢复与性能矩阵

```powershell
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/library-performance-ui-check.cjs -ArgumentsJson '["--out=.workbuddy/library-performance-source-fresh"]' -TimeoutSeconds 300
# 解包版/安装版追加 --exe=<Mica.exe 绝对路径>，分别使用新的 --out。
node scripts/android-ux-check.cjs --serial=<已授权空闲平板> --suite=library-performance --install-debug --cleanup-debug --out=.workbuddy/android-library-performance-fresh
node scripts/credential-bench.cjs
```

Windows 成功标记 `MICA_LIBRARY_PERFORMANCE_OK`。真实收藏导入器及临时资料文件验证无效文件、取消、预览不写入、重新选择后显式确认、重复导入；写盘边界注入 `ENOSPC/EPERM`，核对导入/批量移动/编辑/删除失败后文件不变，选择、目标与草稿仍保留。修订变化使旧删除确认失效，重新勾选后仍须再次确认；无关成功不清导入错误。另验重复选择只发一次、关闭/重开面板忽略旧失败，以及连续两次冷启动恢复合成收藏和系统加密密码摘要。只在私有 Win32 桌面运行，拒绝日用 profile、全局输入、系统剪贴板和外网。

每轮保存 8 张 1230/390 宽度的错误截图，断言像素非空、正文可读、按钮不挤占正文和无横向溢出。网页显示另用本地协议提供带动画 Canvas 的响应式页面，在 1230/632/390 三种宽度检查原生视图仍挂载、动画帧增长、无溢出；直接从网页 `webContents.capturePage()` 统计夹具颜色像素并保存 3 图，不用只截浏览器外壳证明网页非空。安装版另跑 §2.1.7 全屏与 §2.1.12 密码本回归。此为受控合成页面验收，不冒称真实 Bilibili 或其他站点兼容性全部通过。

Android 独立套件为 `library-actions → library-cold → library-cold`，文件选择意图由夹具代答，实际读写自建 MediaStore 文档。通过 `SharedPreferences.Editor.commit` 一次受控失败验证恢复旧磁盘值、内存不先更新及显式重试；保留 4 张自有应用截图。两次冷启动核对移动后文件夹、收藏列表和真实 Keystore 密码摘要恢复，设置增量事件不再重复携带密码摘要，主动快照仍完整。正式 APK、原测试包与系统偏好必须不变，结束只清理本次 URI 和两个测试包。回滚失败分支另由 `BrowserLibraryTest` 验证，不宣称真机实际磁盘填满或回滚失败已验。

性能断言由单测固定：20 次相同视口不增加原生 `setBounds` 调用；无关快照省略密码数组、首份及锁定/解锁仍完整且冷启动修订 `0` 不误空。搜索索引按摘要数组建立规范化字段/来源，输入时不重复解析网址或排序，结果与旧实现逐项相同。翻译仅前台网页或翻译面板可见时查询，工作中 400 ms、空闲/完成/后台不周期查询，恢复可见只同步一次，不重新发送正文。`credential-bench.cjs` 用 1000/5000/10000 条合成摘要，预热 8 次、采样 60 次，对比旧流程与索引流程并先断言结果完全一致；不包含首次索引建立、IPC、React 绘制或设备功耗，不能将函数耗时当作网页加载速度或实机输入延迟。

### 2.1.14 长页与多标签性能矩阵

```powershell
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/page-performance-ui-check.cjs -ArgumentsJson '["--out=.workbuddy/page-performance-source-fresh"]' -TimeoutSeconds 420
# 解包版/安装版追加 --exe=<Mica.exe 绝对路径>，输出目录不可复用。
# 对保留的旧解包版另加 --expect=baseline；不修改旧版或日用配置。
```

成功标记 `MICA_PAGE_PERFORMANCE_OK`。两轮分别建立全新临时资料：2000 收藏、5000 足迹、500 搜索、12 个已保存标签（活动首页）。只激活其中 3 个本地协议网页，核对其余 8 个网址仍休眠、首页不建网页、最多 1 个原生网页挂载。每页 2400 篇合成条目，包含输入框和持续绘制 Canvas；不开启外部站点，不读取日用订阅或密码。

在集合未变时连续 20 次原生静音切换，拦截实际 `mica:event` 统计 JSON 字节和数组键，旧版必须每次带三份资料，新版必须每次省略；完整查询仍保留全部。调用耗时只作观测，不设易抖动的速度门槛。可信界面重载以及每轮退出后连续两次冷启动，均从真实面板核对 2000/5000/500 和首条记录，资料顺序/访问次数的内容摘要不变，保留 12 标签。

分别在 1230/632/390 宽度检查长页顶部/中间/底部能滚动且无横向溢出，切标签返回保留位置、动画帧增长。直接从网页 `webContents.capturePage()` 统计夹具颜色，按轮保存共 6 张原生截图及摘要，不能用外壳截图代替网页验收。每种宽度通过所属网页的 CDP `Input.insertText` 采样 10 次，记录 DOM `input` 事件到两次 `requestAnimationFrame` 的 30 份耗时；不发送全局键鼠，不称为物理输入到显示器的延迟。

记录网页 `Runtime.getHeapUsage`（字节）及 `app.getAppMetrics()` 每个进程工作集（KiB），不相加宣称私有内存、不从少量采样推断泄漏或功耗达标。仅测试启动参数关闭遮挡/后台节流以便私有桌面绘制，日用应用策略不变；串行两轮仍受当前机器负载影响。源码、最终解包和安装版各独立执行并绑定同一构建，另跑收藏恢复、密码本和全屏回归；基线旧构建单独标识，不能拼接为新版证据。Android 本批未修改或验收，不沿用旧 JVM/真机结果冒充本批。

`tests/lifecycle.test.cjs` 使用真实生产函数核对未变省略、单集合变更、空数组清空、完整读取不消耗初始推送、新监听器查询重置、缺失/销毁窗口不消耗基线；`tests/snapshot-normalize.test.cjs` 保留修订 `0` 冷启和引用复用回归。完整面板、真实复杂站点/视频、大库物理输入到绘制、长期内存及功耗预算继续单列。

### 2.1.15 平板大库与长页基线

```powershell
npm run build
npm run android:sync
node scripts/android-build.cjs testDebugUnitTest --rerun assembleDebug assembleDebugAndroidTest
node scripts/android-ux-check.cjs --serial=<已授权空闲平板> --suite=page-performance --install-debug --cleanup-debug --out=.workbuddy/android-page-performance-fresh
```

只在全新 `.dev` / `.dev.test` 中运行。独立套件为 `performance-round-1 → performance-cold → performance-cold → performance-round-2 → performance-cold → performance-cold`，六阶段各为新进程；成功标记 `MICA_ANDROID_UX_ACCEPTANCE_OK stages=6`。每轮重新建立 10000 条合成密码、2000 收藏、5000 足迹、500 搜索和 12 标签，使用真实 Android Keystore 保存，初始化造数耗时不计入输入样本。界面初次仅渲染 60 条，搜索必须能找到未渲染的末条、精确网站及空结果，宽查询保留前 60 条及原排序。

每轮向所属可信 WebView 的 `InputConnection.commitText` 提交 30 次输入，不发送全局键鼠或使用剪贴板。分别记录 DOM `input` 事件到双 `requestAnimationFrame`、原生提交到 `postVisualStateCallback` 的耗时；后者包含测试桥调度，不等同物理键盘、真实输入法组合词或屏幕出光延迟。不使用 JavaScript 直接修改字段替代原生输入。测试接口仅存在于测试 APK，并在测量后移除，不向不可信网页暴露。

仅激活 11 个保存网址中的 3 个，其余 8 个网址保持未分配 WebView；首页不创建网页。三个页面均为拦截提供的本地 2400 条目及持续 Canvas，无外网。调整测试 Activity 自身内容区至设备全宽、632、390 DIP，不修改系统分辨率、缩放、旋转或输入法；窄内容区不是 Android 系统分屏验收。等待原生视口实际更新后再断言仅当前页可见，逐档核对顶部/中部/底部滚动、切标签位置保持、动画帧增长和无横向溢出。`PixelCopy` 只截所属应用窗口内的目标 WebView 矩形，校验原生页面夹具颜色；每轮保留密码本 1 图和长页 3 图，不能用外壳非空替代网页显示。

每轮回首页并持久提交合成资料摘要后，连续两次冷启动检查 10000/2000/5000/500、12 标签均未加载、实际 Keystore 解密，以及三类资料与密码摘要的顺序/访问次数完整内容哈希。恢复首页避免自动导航产生新的历史写入。记录应用进程 PSS、RSS、高水位和 Java 堆占用，明确排除 WebView renderer；短时两轮不证明整棵进程内存、泄漏或功耗预算达成。

两轮测量 JSON、六份日志、八张截图及摘要绑定同一开发 APK、测试 APK 与构建 ID。运行前后核对日用 APK、原正式测试包及系统偏好不变，结束按安装归属和 APK 哈希只卸载本次两个测试包；不读取日用资料、不使用电脑 GUI。此为隔离开发包的合成基线，不代替正式签名包覆盖、真实复杂网站、物理输入或长期运行验收。回执校验由 `tests/android-ux-errors.test.cjs` 覆盖，拒绝缺样本、错误数量、非法耗时、溢出和未注明范围的性能结论。

### 2.1.16 大库主线程测量

```powershell
npm run build
npm run android:sync
node scripts/android-build.cjs testDebugUnitTest --rerun assembleDebug assembleDebugAndroidTest
node scripts/android-ux-check.cjs --serial=<已授权空闲平板> --suite=vault-performance --install-debug --cleanup-debug --out=.workbuddy/android-vault-performance-fresh
```

仅使用新建的 `.dev` / `.dev.test` 与合成资料，六阶段为 `vault-round-1 → vault-cold → vault-cold → vault-round-2 → vault-cold → vault-cold`。每轮 10000 密码、2000 收藏、5000 足迹、500 搜索及 12 个均未加载的标签；真实 Keystore 保存/解密，冷启动核对完整内容哈希、排序和访问次数。每阶段独立 PID，结束按归属及 APK 哈希清理，核对日用 APK、既有测试包、系统偏好不变。不使用电脑 GUI、全局输入、剪贴板或外网。

每阶段保留 30 次实际 `buildSnapshot(true)` 的主线程墙钟和线程 CPU，另记录 5 次未缓存 `publicList` 对照、3 次密码记录校验、3 次 `loadState` 重读。完整快照仍须有 10000 条公开摘要及正确末条主机，不含密码。重读使用实际加密库和已缓存的 SharedPreferences；不是物理冷盘 IO，不能把这部分计时称为冷启动。完整快照计时不含后台序列化、桥传输或绘制，未设容易受噪声影响的绝对速度门槛，不删尖峰。

在 `Instrumentation.callActivityOnCreate` 包围实际 Activity 初始化，分别记录主线程墙钟/线程 CPU；另从 `startActivitySync` 前至可信 `.app` 就绪计时，包含 WebView 等初始化与测试轮询。冷启比较只取四个 `vault-cold` 阶段，不混入首次空库启动或第二轮造数前的启动。两个造数阶段的启动值仅留作上下文，不能用来证明冷启改善。原始 `startupHasLargeVault` 标记仅由 `vault-cold` 阶段置位，不应用它反推第二轮启动前为空库。

首次打开在可信 chrome 重载、12 标签状态实际到达后开始：所属 WebView 执行真实入口点击，等待 60 行和“9940”分页提示、双帧，再等 `postVisualStateCallback`。该值包含测试桥调度、首次索引和绘制准备，不等同物理输入延迟，也不是整个应用冷启动。两轮首屏截图只截所属窗口。`InputProbe` 只在测试 APK 中注册于可信外壳，测后移除。

旧版与优化版必须分别绑定开发 APK、仪器化 APK、构建 ID、测量源码和原始 JSON。按每阶段全部样本用最近秩 `ceil(n*p)` 统计，不把 30 次调用当作 30 次独立冷启。`CredentialVaultTest` 覆盖修订 0 首份、同修订复用、变更/清空、锁定/解锁及只读投影，不改变密码校验和存储语义；另跑完整 `errors` 套件，覆盖导入/删除/备份后元数据与冷启恢复。正式签名包、日用覆盖、真实复杂网页及长期内存/功耗仍需另验。

### 2.1.17 启动读取分段测量

沿用第 2.1.16 节的 `vault-performance` 六阶段命令，但必须使用新的输出目录，并分别保留优化前后的完整轮次、开发 APK 和同一份仪器化 APK。每阶段的 `stateReadComponents` 有三组主线程墙钟/线程 CPU 读数：

- `bookmarks` / `history`：实际 `readRecords`，含已缓存偏好读取、JSON、网址校验、标题清理及记录构建，写入测试临时列表，不修改应用中的收藏/足迹。
- `searchQueries`：实际偏好 JSON 读取与 `BrowserLibrary.normalizeQueries`，含地址识别、前缀/字符清理、去重与排序。
- `vaultKey` / `vaultDecrypt` / `vaultJson` / `credentialValidation`：分别为获取已有 Keystore 密钥、真实库解密、UTF-8/JSON 解码、密码记录校验；后者同时作为既有 `credentialParseSamples`，不额外重复计数。

每组结束在计时外核对三类资料和密码公开摘要的完整内容哈希、顺序及访问次数。明文及记录只留在所属测试进程中，不写测量文件、日志或截图；证据仅有耗时、数量、合成资料摘要等。`validateStateReadComponents` 拒绝缺阶段、缺样本、多余步骤或非法耗时，旧 `validateVaultPerformance` 契约保持可复核此前无分段字段的历史回执。

这些是应用已就绪后的独立热读取重放，不是启动过程内的跟踪，不含冷盘 IO；各阶段之间有测试调度、哈希和分配，**不能相加或相减来推算实际冷启动的剩余耗时**。冷启动仍单独以四个新进程的 `callActivityOnCreate` 和可信界面就绪计时核对，不从热读取结果宣称启动达标。完整 `loadState` 重读、首次打开和 30 次热快照测量仍保留，不删尖峰、不以绝对速度阈值取代资料/加密/像素断言。

修改热点规则时以旧实现作为 JVM 对照，覆盖 URL 长度/控制字符/用户信息/HTTPS、地址识别、大小写搜索前缀、Unicode/空白及标题回退/截断；优化前后的回执必须使用完全相同的计时与校验源码。测试仍只安装/清理归属与摘要匹配的 `.dev` / `.dev.test`，保留日用 APK、原测试包和系统偏好，不使用电脑 GUI、外网、全局输入或剪贴板。实际输入法、真实站点、长期内存/功耗、正式签名包及日用覆盖另验。

### 2.1.18 实际启动采样与规则索引

在全新 `.dev` / `.dev.test` 上单独执行，不复用前批输出目录：

```powershell
node scripts/android-ux-check.cjs --serial=<serial> --suite=startup-performance --install-debug --cleanup-debug --out=.workbuddy/<fresh-directory>
```

每轮按 `launch-round-N → launch-cold → launch-cold → launch-profiled` 串行执行，两轮共八个独立进程。造数后保存 10000 密码、2000 收藏、5000 足迹、500 搜索、12 标签；每阶段核对完整公开内容哈希、顺序、访问次数、真实 Keystore 恢复及所有网页仍懒加载。内置规则数量、拦截主/子资源差异、自定义规则、精确白名单和新旧策略互不污染另核对，测量文件不含账号记录或明文。

只有 `launch-profiled` 在测试 APK 内每隔至少 20 ms 抓取主线程代码栈，从实际 `callActivityOnCreate` 开始至结束，记录代码位置、采样时点和抓栈耗时，不读取局部变量、参数或个人资料。抓栈本身可能扰动主线程，样本数量/比例只能定位热点，**不是精确阶段计时或可相加的耗时预算**。Kotlin 合法生成类名可含 `-`，校验仍拒绝代码位置以外的内容。业务 APK 不增加性能入口、探针或遥测。

冷启动对照只取每构建四个不采样的 `launch-cold`，排除两个造数启动及两个采样启动；不把采样数量乘 20 ms 当作精确耗时。分别保留开发 APK、字节一致的仪器化 APK、完整测量源码及八份原始 JSON/日志，不能拼接不同轮次。`validateStartupPerformance` 校验计数、归属、有限耗时、代码位置和采样/不采样边界，不改变旧 `vault-performance` 回执契约。

`PrivacyTest` 对全部内置规则、规范化去重、旧域名实现与边界/生成输入、不可修改的共享内置索引、自定义规则和白名单快照隔离进行回归；资料/网络保护及过滤规则必须仍在网页请求前就绪。随后另跑当前同一构建完整 `errors` 和 `page-performance`，检查错误恢复、宽窄长页/动画/滚动、输入及独立冷启。不用合成结果宣称真实站点、物理输入、冷盘 IO、长期内存或功耗达标；正式签名和日用覆盖另行授权与备份。

### 2.1.19 启动资料后台并行

`LocalState` 在专属短任务线程读取收藏、足迹、搜索、Keystore 密码库和翻译配置，不持有 Activity、不修改现存集合、不写偏好。主线程同时初始化 WebView 能力及完整过滤规则，之后通过 `FutureTask.get` 等待完整结果，统一发布到当前 Activity，再创建界面桥、代理及网页。后台任务没有投递 UI 的迟到回调，初始化退出时取消任务；发布还检查主线程与未销毁归属。

这不是完全异步首屏：主线程仍在就绪屏障等待。不得将主线程 CPU 减少直接称为卡顿消失、后台总 CPU 减少或物理可交互耗时达标。规则与路由的网页请求前保护顺序保持，不能提前开放空资料或写入默认值来换取启动读数。

- `LocalStateTest` 用真实 JCE 密文核对完整/有序恢复、字段与容量、损坏库及翻译独立锁定、密钥不可用、后台任务完整发布、失败/取消和中断恢复；读取中禁止 `edit`，不写任何明文。设备上的真实 Keystore 恢复由冷启套件另验，不把 JVM 密钥称为 Android Keystore。
- `android-startup-state.test.cjs` 检查启动读取与发布先后、读写就绪守卫、销毁/线程归属和无后台 UI 回调。`saveLocal` / `saveSession` 未就绪不落盘，桥/快照/收藏提交/密码提交拒绝未就绪或已销毁状态。
- 按第 2.1.18 节先完整运行并封存未改业务的 `startup-performance`，再用相同仪器化 APK、夹具和校验运行新构建；两者都只比较四个不采样冷启，核对 10000/2000/5000/500/12、完整公开内容哈希、顺序、访问次数及懒加载。
- 当前构建另全新安装运行完整 `errors`、`page-performance` 与 `foundation`；后者必须包含代理启动前零请求、取消/切页/回首页、恢复/重建、损坏恢复标记、下载和文件选择归属，不能仅跑计时放行。

各套件用全新输出目录及归属/哈希匹配的 `.dev` / `.dev.test`，按第 2.1.18 节命令替换 `--suite`。不操作电脑 GUI、当前输入桌面、全局输入或剪贴板，不读取日用配置、不覆盖正式 Android；`foundation` 的选择框场景会临时旋转平板并恢复，须另在前后核对正式 APK、原测试包和旋转/输入法/默认浏览器等系统偏好，其余测量只改变测试 Activity 的内容宽度。真实网站/输入法、系统分屏、长期内存/功耗与正式签名覆盖仍单列。

### 2.1.20 代理启动就绪与诊断

Android `MicaProxy.nodeReady` 只向自有内核的回环控制器查询，并携带本次运行的令牌。mihomo 的控制器可以先于代理组注册开始监听：`/proxies/Mica` 返回 404 仅表示尚未就绪，继续已有 12 秒轮询窗口；单次请求仍受原有超时约束。其他非成功状态、缺失/无效响应仍失败，不能将 401/403、坏 JSON 或任意 IO 异常统一当作可重试。只有存活内核返回精确保存节点，且 WebView 确认、连接代次和 Activity 归属仍有效，才提交恢复记录和网络路由。不切换到首节点或直连。

`ProxyDiagnostics` 只在内存保留不可修改的 `phase/code/kind/coreExit` 快照，进入下一阶段清理旧失败；内核退出码仅接受 0–255，其余为固定 `OTHER`。不保留异常、网址、节点/订阅名、配置、端口、令牌、响应正文或内核输出，不写入用户资料，不加入网页桥和普通快照。仪器化 `MICA_PROXY_ROUTE` 只追加白名单路由、保护模式、内核存活布尔及该诊断；失败断言前记录实际路由，不能只写“预期 proxy”而无实际值。

```powershell
node scripts/android-ux-check.cjs --serial=<测试设备> --suite=proxy-readiness --install-debug --cleanup-debug --out=.workbuddy/<新的就绪目录>
node scripts/android-ux-check.cjs --serial=<测试设备> --suite=proxy-recovery --install-debug --cleanup-debug --out=.workbuddy/<新的恢复目录>
```

- `proxy-readiness` 共 13 阶段：真实内核保存第二节点；冷启动前用所属操作队列屏障注入两次 404 后交回真实控制器；401、403、坏 JSON、持续 404 超时分别保持阻断、清理候选且不改上次成功记录，每次随后独立冷启动恢复；启动恢复中的取消先落明确断开意图，再放行迟到响应，候选退出且不重新武装；最后明确恢复系统网络并清理。受控状态不是公网节点可用性测试。
- `proxy-recovery` 共 20 阶段：四次失败切换，每次后接两个独立进程冷启；另验 Activity 重建、连接中退出、节点移除和显式清理。每次启动必须恢复精确节点，不放宽原基础矩阵断言。另运行当前同一构建完整 `foundation`、`proxy-actions` 与 `errors`。
- 先封存未改等待逻辑的 APK、仪器化 APK、源码及受控 404 失败日志，再只修改等待分支，用字节相同的仪器化 APK 验证。没有状态码的历史失败不能补写成已确认 404；自然复现的非成功响应与受控 404 需分开陈述。
- `validateStageLog` 要求完整成功标记、指定运行构建且无整行失败标记；预期错误码 `NETWORK_FAILED` 不是测试整项失败。单元回归覆盖真实失败标记、缺失/错误阶段、错误运行身份及 CRLF，不通过删错误日志或仅匹配成功子串放行。

沿用隔离归属、安装哈希和清理校验。`foundation` 前后另核对日用 APK/原测试包的路径及哈希、旋转/输入法/休眠/默认浏览器等偏好；所有套件不读取日用资料、使用私人订阅或电脑 GUI，不把本机控制器就绪称为远端出口可达。交付与历史风险见[升级方案 §6.20](ux-upgrade-plan.md#620-代理恢复就绪)及[发布手册 §8.41](release-runbook.md#841-代理恢复就绪)。

2027-01-01 最终隔离构建 `20270101T123210Z-dd4f300aa5ba-8e95948e514f`：上述五套件共 68/68，22 张截图复核，Node 490/490、Debug/Release JVM 各 232/232（33 类）。`release/android-proxy-recovery-20270101/audit.json` 校验构建/源码/APK/逐阶段日志/图片摘要、独立 PID 和环境保留；未改等待逻辑的最终基线与修复版使用字节相同的测试 APK。第一次修复轮的取消夹具误调用显式断开，修正为 `cancelProxyConnection` 后重建对照并从头重跑；保留失败，不将系统路由正确恢复误报为应用缺陷。此为开发包隔离验收，不是日用正式包交付记录。

### 2.1.21 双端覆盖交付核验

隔离测试与日用覆盖是两类证据，不能仅因版本相同而复用旧构建通过数。2027-01-01 双端交付构建 `20270101T131923Z-dd4f300aa5ba-a6a61d899114`，源码摘要 `dd4f300aa5baf862c9d5e496f16c69815e21194b0c2cc650bc83d54631d63ecb`，未发布 `0.8.4 / 16`；2027-01-02 复核并封存，详见[发布手册 §8.42](release-runbook.md#842-双端授权覆盖交付)。

- Windows 解包/安装版分别执行网页与多标签、收藏恢复、密码本动作、代理动作及全屏五套件。验证真实可执行文件/ASAR/构建身份、全部断言、66 张截图摘要和私有 Win32 桌面 `Default → Default`；使用临时 profile、合成网页及本机控制器，不碰日用资料或全局输入。全屏素材静音合成，不用真实站点代替受控归属测试。
- 完整 NSIS 覆盖前创建当前用户私有的封闭资料备份；先检查进程自然退出、路径无链接、安装器清单/大小/摘要。覆盖后首次启动前、隔离验收后及最终收口再次逐文件比较，5704 个资料文件不变、96 个程序文件匹配；不在日用机执行一次性安装器审计。
- Android 同一交付开发包/仪器化包完整就绪 13/13、重复恢复 20/20、基础 25/25、代理动作 4/4、错误 6/6，共 68 阶段及 22 图。核对每套构建/源码/双 APK/日志/图片摘要与独立 PID，未执行或被中断的套件不拼接。设备未经 USB 授权时停止，不绕过确认；只清理归属和哈希匹配的本次测试包，并检查日用包、原测试包和系统偏好不变。
- 另经用户授权，用日用应用真实系统保存框导出七类加密资料，本机私有目录内验证解密/结构/数量/摘要。备份口令随机生成、DPAPI 保存，不进入命令输出或仓库；备份只含可导出七类，不能冒称 Cookie、完整会话或私人代理配置全量备份。核验签名一致才 `adb install -r`，保留 UID/首次安装时间，不向日用包安装造数夹具。
- 覆盖后首次手动修改资料前连续两次独立冷启动，检查 `COLD`/不同 PID、26 标签及收藏/历史/搜索的完整可见行和顺序，活动页每次仅 +1 访问。再加密导出逐类比较，只有该历史行时间/访问正常前进；核对关于页构建及默认浏览器、旋转/输入法/休眠和原正式测试包不变。随后只清理本次两份设备暂存文件，保留本机加密备份和私有验收记录。
- Node 490/490，Debug/Release JVM 各 232/232、33 类。最终 `release/android-recovery-delivery-20270101/audit.json` 绑定本批产物/回执/逐阶段日志/截图/XML/文档与核验器摘要，另保留失败/中断证据，不收录私有备份或口令。受控本机代理恢复不等同真实远端连通；小资料量日用冷启也不等于万条密码性能预算完成。

### 2.2 打包版（`win-unpacked/Mica.exe`）与安装版验收

`npm run dist:win`（内部执行 `scripts/build-windows.cjs`）每次在全新的 `release/windows-<随机后缀>/` 输出目录构建（从不清理或复用旧目录），并写出：

- `Mica-0.8.3-Windows-x64-Setup.exe`（及 `.sha256`）与 `win-unpacked/Mica.exe`；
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
2. **打包版四模式**：对 `win-unpacked/Mica.exe` 分别运行无参数（人工确认正常启动后关闭）、`--smoke-test`、`--feature-test`、`--privacy-test`、`--media-test`，确认输出中的版本对应 `0.8.3`、各模式有相应 `OK` 标记且退出码为 0。CI 只自动运行后四个带模式参数的进程。
3. **安装版覆盖安装**：静默覆盖用 `Setup.exe /S`（非一键安装器但支持 NSIS `/S` 静默参数，退出码应为 0）；正常覆盖安装前先关闭正在运行的 Mica。覆盖安装器会预检目标目录文件占用（不强制按进程名杀进程），被占用时静默安装返回非零错误码。
   - 安装版默认配置目录不应出现测试残留；升级后核对注册表卸载项 DisplayName/DisplayVersion 与 `Mica.exe` FileVersion。
   - 安装版 `--smoke-test` 若报 `MICA_STARTUP_FAILED` 且堆栈指向更新请求：先看是否是 GitHub 未认证 API **60 次/小时/IP 限流（HTTP 403）**。读取 `x-ratelimit-reset` 响应头，用 `date -d @<epoch>`（或 PowerShell 时间转换）查看重置时刻，限流重置后重跑，不要靠改代码绕过。
4. **配置文件保留验证**：`package.json` 中 `nsis.deleteAppDataOnUninstall: false`，覆盖安装不删除 `userData`；验收时对比安装前后的 `browser.json`（`bookmarks` 条数）与 `session.json`（标签数）未丢失。
5. CI 工作流 `Mica release` 的 Windows job 还会运行 `scripts/test-windows-installer.ps1`，并在打包目录中实际启动 `win-unpacked/Mica.exe` 运行 smoke、privacy、feature、media 四项验收；上传 `Mica-windows-x64`，并通过 `if: always()` 尝试收集 `Mica-windows-smoke-logs`（含已有的 `windows-installer.log`，无文件时忽略）。

### 2.2.1 Windows 安装器分层核验

以下为本地 Windows x64 示例，按实际构建目录调整。前三项不执行安装器，不能作为跨版直升的通过凭据。

```powershell
# 1. 用 NSIS 编译并运行只包含实际预检函数的测试程序。可用 -Compiler 指定 makensis.exe。
pwsh -NoProfile -File scripts/test-windows-preflight.ps1

# 2. 核验可信的本地构建及旧版固定摘要，再从安装器提取程序、逐文件核对、运行冷启动对照。
$oldBuild = 'release/windows-UxUJ8y/build-manifest.json'
$candidate = 'release/windows-vMU2T1/build-manifest.json'
node scripts/test-windows-payload.cjs $oldBuild $candidate

# 3. 使用原发布安装器与同一候选制备离线目录。路径见 MICA_INSTALLER_AUDIT_BUNDLE 的 bundle 字段。
$oldSetup = 'release/Mica-0.8.2-preview/Mica-0.8.2-Windows-x64-Setup.exe'
node scripts/stage-windows-installer-audit.cjs $oldSetup $candidate
```

1. 预检通过标记为 `MICA_NSIS_PREFLIGHT_OK missing=2 blocked=7 released=7 shareDelete=allowed`，覆盖两个 ASAR、主程序、内核、`resources.pak`、`icudtl.dat` 和 `ffmpeg.dll`。只在全新临时目录打开测试文件，不注册产品。
2. 内容检查使用本地 `electron-winstaller` 随附的 7-Zip，仅处理已核验的自有构建。两次 `MICA_NSIS_PAYLOAD_OK` 必须分别对应旧、新安装器摘要。随后经系统对话框导入一次合成资料，检查旧版误空和新版两次冷启动。`MICA_PAYLOAD_COLD_OK rounds=2 installed=false` 表示仅启动了从安装器中提取的两个应用。
3. 在生成目录中运行 `pwsh -NoProfile -File ./scripts/test-windows-installer.ps1 -VerifyOnly`。将目录内容打成 ZIP，单独记录 SHA-256。仅向指定的测试虚拟机传递离线包；不要复制整个项目、用户目录或密钥。
4. **原地升级**必须按[一次性虚拟机操作说明](windows-installer-audit.md)或[发布手册 §8.2](release-runbook.md#82-windows-跨版安装)执行。虚拟机用同一份候选，CI 则使用运行时新构建的安装器。`-VerifyOnly` 和 `-DisposableVm` 不可同时使用。

### 2.3 私有在线代理验收（`--live-proxy-test`）

此模式不在 CI 或默认测试中运行，需要维护者提供的一次性 HTTPS 测试订阅，并会真实访问订阅地址、`https://www.cloudflare.com/cdn-cgi/trace` 与最多前 3 个代理节点。不要把个人订阅 URL 写入脚本、文档或日志；优先使用临时测试订阅，结束后撤销。

```powershell
npm run build
node scripts/private-proxy-check.cjs                  # Windows：交互输入，不回显
node scripts/private-proxy-check.cjs --android $serial # Android：已安装隔离 .dev 与对应测试包
```

- 分两次输入 HTTPS 地址、密码或 AGE 私钥（未加密时第二次直接回车）。不要通过命令行参数或命令历史传入凭据。Windows 脚本通过子进程环境临时传递 `MICA_TEST_SUBSCRIPTION`、`MICA_TEST_SUBSCRIPTION_PASSWORD`，`main.cjs` 读取后立即移除，在单实例锁之前分配独立临时 `userData`。Android 仅通过 `run-as cn.czzu.mica.dev` 在私有缓存创建权限 0600 的 FIFO，用 `adb shell -T` 和 `dd` 从标准输入传递，结束移除管道。双端解码器只从标准输入读取口令与正文。
- 测试先尝试取直连 Cloudflare trace 基线，再尝试最多前 3 个节点，核对页面与下载出口 IP 一致、控制器流量增加、网页拿不到 `window.mica`。多节点时还须在连接中切换成功，最后主动断开、删除测试订阅与下载 trace。通过不代表每个节点均成功，也不等于模拟了服务端意外断连。
- Windows 测试下载写入临时配置的 `userData/downloads`，正常结束删除。异常中止后只按本次临时配置的精确路径核对清理，不要按通配符删除其他文件。
- 成功时输出 `MICA_PRIVATE_LIVE_RESULT`，其 JSON 含 `"passed":true`；失败时输出 `MICA_PRIVATE_LIVE_FAILED` 与脱敏错误码，并以非零退出。输出不包含订阅 URL。

### 2.3.1 Windows 订阅地址离线对照

在构建过的工作区执行 `node scripts/subscription-ui-check.cjs`，或指定本地打包版。`--legacy` 可选，只用于支持独立 `--user-data-dir` 的早期 0.8.3 候选，不接受真实订阅地址或口令。

```powershell
node scripts/subscription-ui-check.cjs --legacy=release/windows-Xwpaot/win-unpacked/Mica.exe --exe=release/windows-T05sX3/win-unpacked/Mica.exe
```

两次启动分别使用空白临时目录。脚本在各自测试进程中用内存响应代替 HTTPS 请求，经「订阅地址」表单提交同一份合成 AES 样本，不走粘贴入口，不连接节点。旧包应输出 `MICA_LEGACY_SUBSCRIPTION_REPRODUCED`；新包应输出 `MICA_SUBSCRIPTION_URL_OK`，缺少密码和错误密码不写入，显式 AES 与自动识别均导入 3 个节点。该检查不证明远端订阅当前可用。

### 2.4 Windows 本地代理内核退出与恢复

```powershell
npm run build
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/proxy-recovery-check.cjs -ArgumentsJson '["--out=.workbuddy/proxy-reconnect-source","--screenshots"]'
pwsh -NoProfile -File scripts/run-isolated-desktop.ps1 -NodeScript scripts/proxy-recovery-check.cjs -ArgumentsJson '["--exe=G:/github/browser/release/windows-XXXX/win-unpacked/Mica.exe","--out=.workbuddy/proxy-reconnect-unpacked","--screenshots"]'
```

先构建 Windows 程序和内核。脚本只允许在独立后台桌面运行，使用临时配置、系统分配的回环端口和合成节点，只终止该测试实例启动的内核，不切换输入桌面、不发送全局键鼠。`--out` 保存带版本、可执行路径及打包版 ASAR 摘要的 `acceptance.json`，以及 1230×930／632×640 的自动恢复、失败拦截截图，并检查水平溢出与非空像素；`--screenshots` 另保存内核退出前后的详细面板。

1. 检查首次启动的两个默认开关，普通/无痕各打开一个内存页面。连接后检查四种协议的路由、内核节点选择、加密 DNS 上游、WebRTC 和 QUIC。确认不能切换保护开关或写入明文 DNS。
2. 内核退出后确认两分区均已拦截，下载、改 DNS 和删除当前订阅被拒绝。重新连接并切换节点，最后主动断开。`MICA_PROXY_CORE_RECOVERY_OK` 的 `loopback=2/0/2` 指回环 HTTP 接收端在连接、拦截、恢复三个阶段的请求数；回环是正常连接下的例外，此检查不证明公网出口已改变。
3. 带着第二个节点退出，连续两次冷启动均无需点击连接就恢复原订阅与节点，普通／无痕的 HTTP、HTTPS、WS、WSS 路由和控制器选择一致。随后把合成节点改为非法私网目的地，自动重连失败须保留拦截；取消「恢复直连」不改恢复意图，确认后清除标记并取消下次自动连接，再次启动仍未连接。最后仅保留旧版保护标记，核对有效 `selected` 迁移并自动恢复，输出 `MICA_PROXY_RECONNECT_OK coldStarts=2`。

不改系统代理，不使用私人订阅。`outbound=untested` 表示未测试远端节点断连或出口连通性，不将本机控制器就绪等同于真实节点联网。`node --test tests/proxy-resume.test.cjs tests/lifecycle.test.cjs tests/dns-settings.test.cjs` 还覆盖有界恢复记录、损坏／丢失目标不回落、明确断开优先、旧标记迁移、重连就绪前请求拦截及零网页视图、失败切换保留最后成功节点、恢复中退出清理内核、加密解析异常、混合私网结果、带直连后备的路由与开关持久化。下载队列测试使用内存请求，验证 3 个活动任务被取消、1 个排队任务未启动，解除保护后仍保持暂停，用户明确继续才能再发请求。自检不抓包、不向外部检测站查询 IP 或 DNS。

### 2.5 Windows WebRTC 与 UDP

```powershell
node scripts/webrtc-privacy-check.cjs
node scripts/webrtc-privacy-check.cjs --legacy=release/windows-T05sX3/win-unpacked/Mica.exe "--exe=$env:LOCALAPPDATA\Programs\Mica\Mica.exe"
```

`--legacy` 为可选的旧版阳性对照。每次使用独立临时配置；新版先检查「连接与订阅」的保护提示在默认和最小窗口均无横向溢出。普通页、无痕页及其子框架的第一个脚本使用本地 STUN 和 TURN/UDP 地址，通过数据通道触发 ICE，不申请摄像头或麦克风权限。旧版应出现 UDP 候选和数据包。新版必须读回 `disable_non_proxied_udp`，完成收集且无直连候选、无 UDP 候选、无回环 UDP 包；静默超时不算通过。

另用 `127.0.0.2` 的两个独立端口测试 WebTransport。直连端口必须收到数据，记录切换后的迟到包；切换为与应用相同的固定代理配置后，新请求须被拒绝，代理测试端口收包为 0。§2.4 另用实际内核核对两个会话在连接、内核退出、重连切换及断开后的路由和 WebRTC 策略。以上结果只针对本机构建与测试路径，不代表所有 UDP、既有连接或远端地址均被隐藏。

### 2.6 系统默认浏览器入口

```powershell
node scripts/external-links-check.cjs --exe="C:\path\to\win-unpacked\Mica.exe"
```

该检查只使用新建的隔离配置和回环 HTTP 服务：启动参数打开第一页，再由第二进程提交另一链接，核对普通标签数量、当前页面、原标签 ID 和进程身份；脚本与文件地址不得新增标签。通过标记为 `MICA_EXTERNAL_LINKS_OK`。不会修改默认应用或访问日用配置。

安装器只声明 HTTP/HTTPS 能力，不设置 `UserChoice`，不接管本地 HTML 文件。实际设置默认值需使用 Windows 系统设置；有效默认值以系统 `IApplicationAssociationRegistration::QueryCurrentDefault` 的 `AL_EFFECTIVE` 查询为准，不以旧注册表缓存单独判定。Android 在系统「默认应用 → 浏览器应用」选择正式包后，用 `cmd role get-role-holders --user 0 android.app.role.BROWSER` 和两种协议的 `cmd package resolve-activity` 只读复核；不使用角色资格绕过或根权限。

## 3. Android JVM 单元测试

不需要连接真机（测试源码在 `android/app/src/test/java/cn/czzu/mica/`，31 个测试类，覆盖 `ActionErrors`/`BackupStore`/`BackupCommit`/`BrowserLibrary`/`BrowserIntent`/`CredentialVault`/`CredentialCsv`/`TranslationConfig`/`MicaDownloads`/`MicaProxy` 相关纯逻辑/`ProxyResume`/`WebUploadPolicy`/`NetworkGuard`/`UserScripts`/`SafeHttp`/`SessionState` 等）：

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

当前 Debug 与 Release JVM 各 **232/232** 通过（33 个测试类）；两套 XML 报告的失败、错误与跳过均为 0。`ProxyDiagnosticsTest` 核对阶段及固定错误类别、不可修改快照、重新进入阶段清理旧错误、内核退出码边界和异常内容不外泄。`LocalStateTest` 覆盖完整恢复、只读解析、独立损坏锁定、密钥不可用、后台完整发布及失败/取消/中断屏障。`PrivacyTest` 新增四项完整内置规则、旧域名实现对照、不可修改共享索引及策略快照隔离回归。`SafeProfileTest` / `SearchHistoryTest` 覆盖 URL 长度/控制字符/用户信息/HTTPS、地址/搜索前缀、查询字符清理及标题回退/截断。`CredentialVaultTest` 覆盖修订 0 首份、同修订复用、增删/清空失效、锁定清空/解锁重建、只读且不含密码的摘要、控制/双向字符和空白校验行为。`BrowserLibraryTest` 覆盖整批移动、稳定错误码、持久提交失败还原与回滚失败；`CredentialCsvTest` 覆盖 CSV 格式/超限稳定码与脱敏。`NetworkGuardTest` 覆盖取消连接后的持久保护及标记失败分支。`PageComfortTest` 覆盖翻译写回的严格整数/范围、原文恢复布尔回执、HTTP 权限/额度码及脱敏。`BackupStoreTest` 覆盖部分恢复只传稳定码、实际新增/跳过、锁定不写入和显式重试后去重；`BackupCommitTest` 核对磁盘满、普通保存失败和回滚不完整的原因码。`ActionErrorsTest` 覆盖 14 个稳定码的只含编号回包、异常原因保留、旧错误与系统异常分类、错口令重试和循环 cause 有界处理。

`ProxyResumeTest` 覆盖精确节点、两次冷读、明确断开、坏记录/缺失节点不回落、写入失败和旧标记迁移；`WebUploadPolicyTest` 覆盖 MIME/扩展名、32 文件边界、去重、危险 URI、目录和超时。`BuildIdentityTest` 验证构建版本、时间、摘要、渠道与仅软件诊断白名单；不代表真机剪贴板或正式覆盖通过。`CredentialSubmissionsTest` 验证 HTTP 本机回环允许范围、协议／主机／端口精确匹配、同源更新及跨端口和无痕候选失效。`CredentialCsvTest` 覆盖 Chrome 表头、引号／逗号／多行备注、精确密码、重复与冲突、无效条目、字节与容量限制、UTF-8 及脱敏错误，并验证旧 500 条上限后重导只补齐 53 条。`CredentialVaultTest` 验证 10000 条记录恢复、满额仍可编辑、超过旧文件大小的加密往返与超限拒绝。`TranslationConfigTest` 增补自定义 AI 配置、密钥与地址绑定、请求和响应格式、提交候选的成功／失败／过期路径。`PageComfortTest` 覆盖内置翻译的同意、语言、公开 HTTPS 来源、正文长度、纯文本响应、路由切换与取消后零网络边界。`BrowserIntentTest` 核对外部 VIEW 只接受普通 HTTP/HTTPS，拒绝本地文件、脚本、受信任界面地址及含凭据的链接。`NetworkGuardTest` 覆盖标记缺损、写入失败、开关锁定、加密解析重试、混合私网应答和旧路由失效。`MicaDownloadsTest` 通过离线拦截器核对服务器忽略 Range 时不发第二次 GET，206 探测和回退路径则新取完整正文。`BackupStoreTest` 另核对收藏栏显示偏好只接受布尔值并可随备份迁移，以及 553 条密码完整加密备份和合并恢复。CI 的 Android job 在 `android/` 下运行 `./gradlew testDebugUnitTest assembleDebug compileDebugAndroidTestJavaWithJavac --no-daemon`。

## 4. Android 真机仪器化测试

测试入口：`cn.czzu.mica.MicaInstrumentation`（`android/app/build.gradle` 的 `testInstrumentationRunner`）。被测调试包 applicationId 为 `cn.czzu.mica.dev`（版本 `0.8.4-dev`，`versionNameSuffix '-dev'`），安装后的 instrumentation 包为 `cn.czzu.mica.dev.test`；实际组件名为 `cn.czzu.mica.dev.test/cn.czzu.mica.MicaInstrumentation`。

`AndroidUxAcceptance` 仅由独占参数 `uxStage` 在 `.dev` 调用，不新增正式包的测试桥。先按 §4.1 构建当前源码的 Debug 与 `assembleDebugAndroidTest`，不要预装 `.dev`。选择已授权、已解锁且空闲的测试设备；测试会占用该设备前台并临时旋转屏幕，不使用电脑桌面的全局键鼠。

```bash
node scripts/android-ux-check.cjs --serial=<测试平板> --install-debug --out=.workbuddy/android-ux-fresh
```

`--install-debug` 遇到既有 `.dev` 或 `.dev.test` 会拒绝安装。续跑时去掉该参数，可用 `--stage=upload` 或 `--stage=download-batches` 单测；代理阶段依赖前序状态，全量验收从全新夹具开始。脚本检查当前源码摘要、安装路径归属及两份 APK 的 SHA-256，只强停自建 `.dev`，每阶段核对正式包版本、更新时间、旋转设置及测试包运行时构建 ID。不以 `-r` 覆盖未知调试包。完成后核对归属与哈希，再移除本次测试的 `.dev.test` 和 `.dev`。

- 前六个 `startup-*` 阶段：仪器化测试在 Activity 创建前阻塞自身操作队列，为内存网页绑定请求计数器后才放行启动路由，不向正式包增加测试入口。`startup-open`、`startup-restore`、`startup-refresh` 跨进程核对首次访问及连续两次恢复，每轮仅一个主文档请求与一次访问，最后显式刷新再增加一次。`startup-cancel`、`startup-switch`、`startup-home` 核对迟到停止请求不生效、正确停止不被路由回调重启、后台标签按需加载和返回首页不再加载旧网址。各阶段仅删除自己的合成记录。
- 接续的 16 个 `resume-*` 阶段：使用合成 HTTP 节点和本机控制器，核对两次冷启、重建、切换失败、连接中退出、内核退出、节点移除、排队与连接中取消、明确断开、损坏记录及清理。正常结束 Activity 与外部强停进程分开记录。不访问私人订阅，不探测远端出口。
- `download-batches`：在应用专属目录构造 200 个文件与混合状态记录，通过实际下载面板检查筛选 101 条及全选 200 条分批清理、原文件字节不变、重建后记录不回流，并核对关于页开发渠道与构建 ID。
- `upload-ownership`、`upload`：一次性回调、旧结果隔离和非法 URI；在内存 HTTPS 页面通过真实 DocumentsUI 选择三个合成 MediaStore 文件，核对图片、单附件、多选内容以及取消、旋转、导航、关标签和重建。结束时只清理夹具创建的 URI 与测试足迹，恢复旋转设置。

选择器测试仅识别已知系统包 `com.android.documentsui` / `com.google.android.documentsui`，按实际包名查找资源 ID。多选确认优先使用系统控件 ID，不依赖单一语言或英文大小写。取消可能先退出搜索或键盘，测试须继续等待回到自身 Activity 且原回调已消费，不能把一次返回键视为已经取消；最多四轮后明确失败，不降低文件数量、内容、授权和一次性回调断言。

当前全量成功标记为 `MICA_ANDROID_UX_ACCEPTANCE_OK stages=25 dailyPackage=unchanged`；既有 19 阶段回执对应加入启动用例前的历史构建，不倒填为 25 阶段通过。证据目录下 `apk.json`、`acceptance.json` 包含构建身份、APK、逐阶段日志与 5 张应用窗口截图的摘要；单项输出 `receipt-<阶段>.json`。截图用 PixelCopy 限定在测试应用自身窗口，不抓取系统选择器或其他应用。验收边界见[升级台账](ux-upgrade-plan.md#6-执行台账)，不等同于系统直接回收、Wi-Fi 切换、真实远端或日用资料覆盖。测试不得占用用户当前桌面；没有空闲测试设备时，使用项目专用无窗口模拟器和只读副本，不启动或重置日常 AVD。

签名包活动页恢复另用本地合成 HTTP 服务器计数，并检查实际面板的原有顺序/次数；每次冷启动必须更换 PID，区分初次导航、恢复和显式刷新。测试只读模拟器访问宿主回环服务前须确认已连接自带虚拟网络；文件上传等内存夹具不需要网络，不据此推断 HTTP 链路就绪。面板入口具有开关语义，已打开时不能重复点击关闭；临时增大模拟器区域只为完整核对合成行，不以忽略不可见行通过。当前签名包两次冷启动及当时的失败记录见[发布手册 §8.25](release-runbook.md#825-android-084-启动单次加载候选)。同一修复构建已另在 ARM64 真机独立包完整通过 25/25，见[§8.26](release-runbook.md#826-android-arm64-启动修复完整回归)，不与模拟器分项回执混合。后续经授权，新建并核验七类资料加密备份后覆盖日用签名包，两次冷启动各只增一次活动页访问、前后可导出资料比较通过，见[§8.27](release-runbook.md#827-android-启动修复日用覆盖)；不将独立包代理/上传矩阵当成日用包已重跑，也不把正常恢复网页写历史称为零写入。

联网边界：默认 smoke 会访问 `example.com`（并点击其 IANA 链接）和 GitHub Releases API；`shellTest` 会加载 `example.com`；`featureTest` 会执行真实自定义 DNS 预检（`dns.alidns.com` 与不可达的 `223.5.5.5:1` 负向探测）并通过 `@google` 打开真实搜索页；`dnsWebOnly`、`livePipe` 与 `liveSubscription` 也访问真实网络。`privacyTest`、`perfTest`、`migrationStage`、`upgradeStage`、`sessionStage`、`subscriptionCheck`、`credentialCheck`、`credentialTouch`、`credentialIme` 使用本地或内存夹具，不主动请求外网。

### 4.0.1 原生错误隔离矩阵

错误处理使用独立的 `--suite=errors`，不改变默认 25 阶段矩阵，也不能跨套件混用 `--stage`。先构建并同步当前 Web 资源，再执行 `node scripts/android-build.cjs testDebugUnitTest assembleDebug assembleDebugAndroidTest`，在空闲且没有既有 `.dev` / `.dev.test` 的设备运行：

```bash
node scripts/android-ux-check.cjs --serial=<测试平板> --suite=errors --install-debug --cleanup-debug --out=.workbuddy/android-native-errors-fresh
```

六阶段为 `errors-protocol`、`errors-backup`、`errors-credentials`、`errors-translation` 和连续两次 `errors-cold`。检查 14 码的原生回包只含版本/编号、真实短口令/过期/锁定拒绝、取消和超限、错口令后保留文件/输入并重试、导入与导出提示互不覆盖、密码加密失败不写库且保留草稿、显式重试及旧修订拒绝、翻译连接测试超时后重试。备份阶段另用有效/无效脚本混合文件核对部分完成及逐类计数，重新选取修正文件不提前写入，确认后只补缺失记录；翻译阶段另验任务 401/429/超时/坏响应、部分成功后失败保留 `1/3`、恢复原文、显式整批重试至 `3/3`、停止后迟到结果和异常写回回执不宣称完成。冷启动日志包含构建 ID 与 PID，并核对已接受的收藏、两个脚本及 Keystore 密码解密。

测试通过 `Instrumentation.ActivityMonitor` 代答具有正确 MIME 和 `OPENABLE` 类别的系统文件选择意图，真实读取/写入五个自建 MediaStore 文档，最后仅删除自身 URI；不把它当成人工 DocumentsUI 验收。导出磁盘满在原生回包边界注入；密码失败在测试进程临时换成无效长度的合成 AES 密钥，之后恢复真正 Keystore 密钥；翻译 DNS 与 HTTP 响应在进程内替换，仅允许固定连接样本 `Hello world.` 和三个固定合成段落，不调用外部服务或真实密钥。当前套件保留九张截图，包括备份部分完成/补齐及翻译部分失败/重试完成；仅 PixelCopy 自有应用窗口，原生菜单通过精确命令选择，不宣称手指点按或真实磁盘写满。

脚本逐阶段核对正式 APK 身份和系统偏好，清理后再检查正式 APK 及既有正式测试包摘要、默认浏览器、输入法、旋转、常亮与休眠设置。`--cleanup-debug` 只能配合本次全新安装，移除前再次核对两份 APK 摘要，不删除既有调试包，也不覆盖日用正式包。错误套件拒绝覆盖已有成功回执；失败日志仍保留在原目录，不与下一次全量结果拼接。

2026-12-31 当前构建在 ARM64 实体平板完整 6/6 通过，回执 `.workbuddy/android-native-errors-20261231-v6/acceptance.json`；两次冷启动 PID `22274/22497` 不同。真机暴露并修复网址中 `invalid` 导致原生超时被误判为输入错误的问题，JVM 补充异常类型优先及保护阻断不变的回归。最终截图先滚动至超时/重试提示再截取，避免用内容相同且未显示提示的截图证明恢复。源码、APK、日志、截图和双变体 JVM XML 的聚合审计及正式签名候选状态见[发布手册 §8.29](release-runbook.md#829-android-原生错误隔离验收)；不将隔离包通过当作日用包已覆盖。

2027-01-01 的备份部分恢复回执构建另在同一 ARM64 平板完整 6/6 通过，回执 `.workbuddy/android-backup-receipts-20270101/acceptance.json`，两次冷启动 PID `32591/370`。新增两张部分完成/补齐截图，七图及两套 198/198 JVM XML 随正式候选单独归档；Windows 三轮隔离和本机覆盖均完成，Android 日用未覆盖，见[发布手册 §8.30](release-runbook.md#830-备份部分恢复回执)。不复用 2026-12-31 原生错误构建的结果作为本轮通过。

同日翻译任务恢复的最终构建另完整 6/6，回执 `.workbuddy/android-translation-tasks-20270101/acceptance.json`，冷启动 PID `11337/11552`，九图和两套 201/201 JVM XML 归档至 `release/android-translation-tasks-20270101`。当前正式候选未覆盖日用包，Windows 三轮后台矩阵与本机完整备份覆盖已完成，见[发布手册 §8.31](release-runbook.md#831-翻译任务恢复)。本轮全部 Node 444/444；源码中间回执不替代最终构建证据。

同日代理动作恢复使用独立 `--suite=proxy-actions`，4/4，回执 `.workbuddy/android-proxy-actions-20270101/acceptance.json`，冷启动 PID `18138/18355`；当前同一构建另完整基础 25/25，回执 `.workbuddy/android-proxy-actions-foundation-20270101/acceptance.json`。三份 APK、4+25 阶段证据/9 图及两套 203/203 JVM XML 归档 `release/android-proxy-actions-20270101`；Windows 三轮后台矩阵与备份覆盖完成，Android 日用未覆盖，见[发布手册 §8.32](release-runbook.md#832-代理动作恢复)。本批 Node 452/452；节点出口连通性仍未检测。

同日密码本动作恢复在当前构建完整 `errors` 6/6，回执 `.workbuddy/android-credential-actions-20270101/acceptance.json`，冷启动 PID `30642/30872`。扩展 CSV 及删除恢复，保留 13 图和两套 205/205 JVM XML，归档 `release/android-credential-actions-20270101`；Node 460/460，Windows 源码/解包/安装版各两次冷启和 8 图通过，完整备份覆盖完成。Android 日用未覆盖；不复用上一代理构建的基础 25/25，见[发布手册 §8.33](release-runbook.md#833-密码本动作恢复)及[密码本矩阵](#2112-密码本动作恢复矩阵)。

同日收藏恢复与首批性能构建另通过独立 `library-performance` 3/3 和完整 `errors` 6/6，回执 `.workbuddy/android-library-performance-20270101-v3/acceptance.json`、`.workbuddy/android-library-performance-errors-20270101/acceptance.json`，各自两次冷启动 PID `11346/11559`、`13451/13667`。3+6 阶段日志/17 图、两套 207/207 JVM XML 及三份 APK 归档 `release/android-library-performance-20270101`。Node 473/473，Windows 三轮后台收藏/网页显示、安装版全屏和密码本回归及完整备份覆盖通过。Android 正式候选未安装；测试驱动前两轮失败保留，不复用上一构建基础 25/25，详见[发布手册 §8.34](release-runbook.md#834-收藏恢复与性能)与[收藏/性能矩阵](#2113-收藏恢复与性能矩阵)。

### 4.1 构建、安装与通用调用方式

```bash
# 同步 Web 资源 + 构建调试包、测试包并跑 JVM 测试
npm run build && npm run android:sync
cd android && ./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest --no-daemon
# 指定测试设备；先检查是否已有调试包。若已有，停止并核对归属，不清数据或覆盖。
adb devices -l
adb -s "$serial" shell pm list packages -u --show-versioncode cn.czzu.mica
# 仅在 .dev 和 .dev.test 均不存在时执行以下两行
adb -s "$serial" install app/build/outputs/apk/debug/app-debug.apk
adb -s "$serial" install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

通用运行模板（上方安装及下方运行前均需将 `serial` 设为设备序列号；把 `<modeArg>` 换成下表参数）。请先手动解锁并收起通知栏，仪器化会自己启动测试 Activity：

```bash
adb -s "$serial" shell am instrument -w <modeArg> cn.czzu.mica.dev.test/cn.czzu.mica.MicaInstrumentation
```

### 4.2 测试分支与参数

主要测试模式受代码中的组合约束（如 `featureTest` 不能与 `liveSubscription` 同跑）；辅助参数并非完整两两互斥，误组合时按下表所述顺序先命中先返回：

| 参数（`adb shell am instrument -w -e ...`） | 内容与通过标记 | 注意事项 |
| --- | --- | --- |
| 不传特殊参数（默认 smoke） | 基本壳、普通页导航（`https://example.com/` 及其 IANA 链接）、视口显隐、多标签互切、下载、代理内核与 WebView 代理启停、安全边界及更新检查（GitHub Releases API）等；末尾输出 `MICA_DEVICE_SMOKE_OK`，失败输出 `MICA_DEVICE_SMOKE_FAILED`。 | **需要联网**；仅在可联网的专用 `.dev` 测试设备运行。`UPDATE_CURRENT_STABLE_OK` 表示稳定更新通道读取正常（`.dev` 包只匹配 `-dev-Android-arm64.apk` 资产，因此读到正式版 v0.8.2 时提示「正式版本…暂未提供…dev 开发安装包」属预期行为）。 |
| `-e shellTest true` | 0.8.0 外壳与面板交互（抽屉分组、底栏五键、平板侧栏/标签轨、标签筛选与整理、面板页头返回层级与吸顶等），通过标记 `MICA_ANDROID_SHELL_OK`。吸顶断言要求 `abs(stickyTop - toolbar.h) ≤ 2` 且在面板有溢出时滚动到接近底部（`maxScroll ≤ 4` 视为不可滚；`4 < maxScroll < 104` 时要求 `scrolled > maxScroll - 4`；`maxScroll ≥ 104` 时保持原 `scrolled > 100`），兼容设置首屏溢出仅 ~86 dp 的手机分辨率。 | 会加载 `https://example.com/`（需要联网）；要求设备可正常显示与触控模拟，屏幕保持唤醒。 |
| `-e featureTest true` | 网页功能链路（视频/下载/保存、脚本、阅读、密码本、备份格式等原生特性装置内验证），通过标记 `MICA_DEVICE_FEATURES_OK`，失败 `MICA_DEVICE_FEATURES_FAILED`（带失败步骤名）。 | 内存夹具覆盖 `feature.mica.example` 等测试主机；仍会真实请求自定义 DNS 预检（`https://dns.alidns.com/dns-query`、不可达的 `https://223.5.5.5:1/dns-query` 负向探测）并通过 `@google` 打开真实搜索页，需要联网。 |
| `-e privacyTest true` | 独立无痕隔离测试（临时无痕标签、独立 Cookie/站点存储、关闭后再开隔离、历史与会话排除、拦截与临时放行）。全部通过输出 `MICA_DEVICE_PRIVACY_OK`；若设备 WebView 不支持隔离输出 `MICA_PRIVACY_UNAVAILABLE`（只代表验证了「不支持时的拒绝」，**不算隔离测试通过**）。 | 使用内存夹具，不访问外网；请在可接受清空测试标签的测试环境运行，并与 `featureTest`/`liveSubscription`/`upgradeStage` 等互斥。 |
| `-e perfTest true` | 0.8.1 起入库、0.8.2 扩充增量断言的真机性能冒烟（见第 5 节），全部通过输出 `MICA_ANDROID_PERF_OK` 与 `PERF_OK`，失败输出 `MICA_ANDROID_PERF_FAILED` / `PERF_FAILED`。 | 会生成接近满库的测试资料，并通过 DocumentsUI 导出测试备份文件（通常保存到设备默认“下载”目录，实际位置以选择器为准）；必须确认 `PERF_CLEANUP_OK`，跑完建议卸载 `.dev` 包恢复正式环境。 |
| `-e upgradeStage prepare` / `verify` / `cleanup` | 正式包 `cn.czzu.mica`（非 debuggable、固定公开证书）的跨版本升级验收：`prepare` 要求设备实际运行旧版 `0.2.0` / `versionCode 2` 并写入自有夹具；`verify` 默认期望新版 `0.7.0` / `versionCode 9`（可用 `-e expectedVersion ... -e expectedVersionCode ...` 覆盖），核对旧资料、标签、设置、下载、订阅、脚本等保留；`cleanup` 只移除本轮夹具。 | 不是 `.dev` 包测试。`prepare` 还要求开启会话恢复、关闭网页调试、标签/收藏/历史/脚本未满且有足够空位、无排队或下载中任务。阶段间保留数据安装同签名新版（如 `adb install -r`）；公开升级验收也可直接用正式签名包覆盖安装并核对界面与 `dumpsys package`。 |
| `-e sessionStage prepare` / `verify` / `cleanup` | 要求正式包 `cn.czzu.mica` 的身份为 `0.7.0` / `versionCode 9`：`prepare` 新建 4 个自有标签（含 2 个夹具页）并记录会话摘要；`verify` 核对标签 ID/URL/标题/顺序、重复 URL、活动标签、惰性恢复与 `schemaVersion 2`；`cleanup` 只清理自有标签、足迹与记录文件。 | 不是 `.dev` 包测试；`prepare` 要求开启恢复会话、已有记录文件已清理且现有标签不超过 34 个。阶段间由外部脚本杀进程并重新启动 App，再运行下一阶段。 |
| `-e migrationStage prepare` / `verify` | 仅 `.dev` 包的旧数据迁移与 SAF 生命周期验收：`prepare` 要求空库，写入 61 条章节收藏、5000 条足迹、3 条搜索词，并验证设置、重复/容量、批删、DocumentsUI 取消、100 秒停留、导出重导与过期；重启后 `verify` 核对 59 条收藏、5000 条足迹、1 条搜索词及 `sleepAllow`，并清理自有夹具、执行停止加载检查。 | 只有 `prepare` 与 `verify` 两个阶段，没有 `cleanup` 阶段；阶段间由外部脚本杀进程重启，结束后核对 `MIGRATION_CLEANED`。 |
| `-e summaryOnly true` / `-e auditOnly true` / `-e stopOnly true` / `-e cleanTestHosts true` / `-e dnsWebOnly true` | 只输出摘要、只审计当前状态、只停止测试活动、清理测试 host、只跑 DNS 网页链路。 | 请一次只传一个。代码会拒绝部分混用，但并未对所有辅助参数做完整两两校验；误组合时按 `summaryOnly` → `cleanTestHosts` → `auditOnly` → `stopOnly` → `dnsWebOnly` 的代码顺序先命中先返回。其中 `dnsWebOnly` 会访问真实 DoH 与 `example.com`。 |
| `-e subscriptionCheck true` | 隔离包离线测试：通过原生桥导入合成的 Base64、AES 和 AGE 夹具，核对错误口令拒绝、正确口令导入、节点筛选和清理。 | 成功输出 `MICA_ANDROID_SUBSCRIPTION_OK`；不连接夹具节点。 |
| `-e networkStage failure` 或 `-e networkStage connect`，再单独运行 `-e networkStage verify` | 空白 `.dev`，不传其他参数。先用离线拦截器让两个 IP DoH 的 HTTPS POST 都超时；`failure` 在启动前拒绝模拟的内网地址，`connect` 用合成节点真实拉起 ARM64 内核、核对本地控制器并仅结束该子进程。两者都保留重启标记。`verify` 另启进程，在缺失或保留测试订阅时核对三条路由拦截、下载/订阅/更新拒绝、八项自检、取消不解锁与确认恢复，清理夹具。 | 必须分别出现 `MICA_ANDROID_NETWORK_OK stage=...`。只检查本机，不连接远端节点；在 x86_64 模拟器上通过 `failure`、`verify` 不替代 ARM64 的 `connect`。 |
| `-e credentialCheck true` | 离线打开虚构 HTTPS 注册及登录页，检查取消后不写入、确认保存、同账号更新、回访显式填入且不提交，以及跨来源拒绝。 | `.dev` 空密码本、前台唤醒，测试结束清理夹具。成功输出 `MICA_ANDROID_CREDENTIAL_OK`；可在独立模拟器运行，不代替实体设备输入和读屏验收。 |
| `-e credentialTouch true` | 在同一离线流程中用 Android 触摸事件点按输入框、提交、取消、保存、更新及填入，等待输入连接就绪，核对提示条不挡当前字段。 | Android 11+ 独立 `.dev`，成功输出 `MICA_ANDROID_CREDENTIAL_TOUCH_OK cleanup=true`。允许外接键盘，不能据此判定软键盘无遮挡。 |
| `-e credentialIme true` | 包含点按流程，要求系统报告稳定的停靠式软键盘，回访填入前记录 `CREDENTIAL_IME_LAYOUT`，核对输入框和提示条均不被遮挡。 | Android 11+ 独立 `.dev`，成功输出 `MICA_ANDROID_CREDENTIAL_IME_OK cleanup=true`。键盘未弹出或仅有候选条时不降级为点按通过。 |
| `-e translationCheck true` | 独立 `.dev` 的离线翻译验收：原生菜单点按、网页非空像素、Google／AI 原页双语、去重、表单排除、密钥加密、连接测试只发合成短句、自动翻译原生确认与关闭后零请求。 | 独占参数，要求空历史及空密码本。页面和提供方响应均为内存夹具；成功输出 `MICA_ANDROID_TRANSLATION_ACCEPTANCE_OK package=isolated-debug network=none`，不证明正式精简包的提供方链路或真实 API 可用。 |
| `-e installedAcceptance true` | 正式签名 `cn.czzu.mica` 的窄范围验收：新建自有合成标签，检查原生菜单保留网页、AI 配置加密、提交后保存／取消／更新／失败排除及回访填入，最后核对原有资料与标签数量。 | 仅在用户明确授权且完成备份后使用，独占参数，空且未锁定的密码本、代理未连接且未阻断，拒绝已存在夹具记录。须使用对应正式签名测试包；不替代 `translationCheck`，不创建精简包里已被优化移除的 OkHttp 测试客户端。成功输出 `MICA_INSTALLED_ACCEPTANCE_OK`。 |
| `-e livePipe true` | 推荐由上方 `private-proxy-check.cjs --android` 调用。要求应用代理预先断开且内核可用；最多尝试前 3 个节点，核对控制器选中、WebView 页面与下载文件出口 IP 一致、流量增长、网页拿不到桥、多节点连接中切换。 | 限隔离 `.dev`，不要单独启动等待读取管道。检查 `LIVE_CLEANUP` 的断开、订阅、下载、标签与临时脚本清理结果及 `MICA_DEVICE_LIVE_PROXY_OK`。 |
| `-e liveSubscription <订阅URL>` | 旧的明文测试入口；仅适合非敏感一次性测试数据。 | URL 会出现在 `adb` 命令参数中，勿使用个人订阅。在线测试异常中止后建议卸载 `.dev` 清理，前提是该包专为本轮安装且没有要保留的资料。 |

`adb` 小技巧：
- 查看完整 instrumentation 输出：`adb shell am instrument -w ...` 的标准输出（落到本地 `.log` 后 grep `OK`、`FAIL`、`INSTRUMENTATION`）。
- 抓取界面层级用 `adb exec-out uiautomator dump /dev/tty` 或先 `uiautomator dump` 再 `adb exec-out cat ...`（避免 Windows 换行污染 XML）。`adb shell` 内通配符要加引号防本地 shell 提前展开。
- 若测完界面停在通知栏或锁屏，请由设备持有人恢复前台并确认后再继续，勿向未知窗口发送按键。

### 4.3 密码提示与软键盘

使用全新 `.dev` 空密码本。每个模式单独运行；先测默认输入法，再用能显示完整停靠键盘的输入法测试。每次只验收当前方向，横屏和竖屏分别全屏运行。切换前记录输入法、实体键盘接入时是否显示软键盘、自动旋转及方向，结束或中断时恢复原值。测试 APK 不自行更改这些设置。

```powershell
$runner = 'cn.czzu.mica.dev.test/cn.czzu.mica.MicaInstrumentation'
adb -s $serial shell am instrument -w -e credentialCheck true $runner
adb -s $serial shell am instrument -w -e credentialTouch true $runner
adb -s $serial shell am instrument -w -e credentialIme true $runner
adb -s $serial shell am instrument -w -e summaryOnly true $runner
```

- `credentialCheck` 以 DOM 准备输入值，但提交按钮必须发送原生触摸事件；脚本合成的提交事件不触发捕获。另两种模式以实际 WebView 坐标点按输入框，文字由测试网页的 WebView 接收合成按键。它们不点击输入法键帽，不验证中文组词、浮动键盘或手指操作手感。注册／更新必须提交并移除表单后才询问保存；失败登录不弹保存，输入时不提示，回访填入不提交。只使用内存里的虚构站点和账号，不记录输入内容。
- `credentialIme` 要求 IME 可见，底部占位至少 100 dp，连续三次采样位置相同。在回访填入前记录 `promptGapPx`（输入框顶边减提示条底边）及 `fieldGapPx`（键盘顶边减输入框底边）。两者均须非负，单位为物理像素。提交测试会先收起键盘再点按，保存询问出现在表单移除之后，不沿用旧版提交前读取的四处间距判据。状态回调与最终汇总可能输出同一组记录两次。
- 既要有模式专属成功标记，也要有 `MICA_ANDROID_CREDENTIAL_OK`，不能只看 `adb` 退出码。遇到 `docked soft keyboard not visible`，核对实体键盘设置和实际停靠高度；应用被系统居中缩放时，改用全屏方向再测，勿放宽点按目标限制。最后核对 `summaryOnly` 与基线，仅移除本次新装的两个调试包。实测见[发布手册 §8.7](release-runbook.md#87-实体平板密码提示验收)。

### 4.4 授权覆盖与离线翻译

先记录包身份、默认浏览器、标签数、方向和输入法，私有目录保存旧 APK 与七类加密完整备份，确认可解密后才执行 `adb install -r`。不要卸载正式包、清数据或覆盖已有 `.dev`。安装后核对 APK 哈希、应用 UID、默认浏览器和备份内容；重新加载当前网页造成的访问时间／次数变化须单独记录，不能当成逐字节不变。备份不包含 Cookie、完整标签会话、私人订阅或 AI 密钥，不是应用私有目录全量快照。

```powershell
# 仅构建正式签名测试包，不安装或重建目标 APK
pwsh -NoProfile -File scripts/android-release.ps1 -Build -InstrumentationOnly
# 完成授权和备份后，再安装此测试包。若设备已有 .test，先留存其 APK，结束后恢复。
adb -s $serial shell am instrument -w -e installedAcceptance true cn.czzu.mica.test/cn.czzu.mica.MicaInstrumentation
# 同源码、全新隔离调试包；提供方请求不出设备
adb -s $serial shell am instrument -w -e translationCheck true cn.czzu.mica.dev.test/cn.czzu.mica.MicaInstrumentation
```

自动翻译测试分别操作原生确认框的取消和确认，恢复原文后检查不循环重译，再关闭开关并导航，核对零新增请求。测试临时替换的 DNS／HTTP 客户端仅存在于 `.dev` 进程内，最终恢复；正式包只做配置界面和密码链路，不注入提供方客户端。测试结束关闭自有标签、删除自有足迹和合成账号，恢复原 AI 配置、输入法、方向、键盘及亮屏偏好，移除本轮新装调试包并恢复原有测试 APK。真实服务探测必须另外授权，只发送合成文字，不把离线通过写成真实服务通过。

## 5. `perfTest` 与性能基线

### 5.1 `perfTest` 测量内容

在 `.dev` 包上、资料库为空且只有 1 个标签时依次执行（日志前缀均为 `PERF_`；任一前置不满足会直接失败）：

1. 用真实 `applyBackup` 桥导入满库（2000 收藏／5000 历史／500 搜索词），记录导入总耗时与**主线程最大停顿 `mainLagMaxMs`**（`PERF_BACKUP_IMPORT_OK`），随后记录 `PERF_MEM_AFTER_IMPORT`。
2. 在满库下向首页搜索框逐字触发受控 `input` 事件，测到建议菜单 DOM 更新（`PERF_TYPING_OK`，输出 P50/P95 等），再显式调用完整 `snapshot`（`PERF_SNAPSHOT_OK ms=...`）。
3. 在同一设备测量备份构建/序列化、PBKDF2 加密、解密解析的 CPU 基线（`PERF_DEVICE_CPU`）。
4. 经真实 DocumentsUI 执行加密导出（`PERF_EXPORT_OK`）；再次打开系统选择器选回同一文件，解密预览并核对全部记录为重复（`PERF_PICK_PREVIEW_OK`），随后执行幂等重导（`PERF_REIMPORT_OK`）并记录 `PERF_MEM_AFTER_BACKUP`。导出、预览和重导都包含真实后台 IO 与系统选择器耗时，受闪存和系统负载波动影响。
5. 从 1 个标签新建到 40 个上限；0.8.2 起 instrumentation 会先注入 `mica.onEvent` 监听统计推送中三大数组是否携带，并断言 `fullPushes == 0 && deltaPushes > 0`（输出形如 `deltaPushes=9 fullPushes=0`），记录打开耗时、主线程停顿与全量快照耗时，验证第 41 个标签被拒（`PERF_TABS_OPEN_OK`），再关闭新增标签回到原标签（`PERF_TABS_CLOSE_OK`）。
6. 结束时清理资料并同步落盘，必须确认 `PERF_CLEANUP_OK durable=true`；`PERF_START`、`PERF_END` 与 `PERF_MEM_AFTER_*` 同时记录 `VmRSS` 和峰值 `VmHWM`。

### 5.2 实测参考（联想平板 TB371FC / Android 14，设备号 `HA1XXATJ`，满库 2000/5000/500）

| 指标 | 0.8.1 基线 | 0.8.2 优化后（两轮） | 说明 |
| --- | --- | --- | --- |
| 满库导入 `mainLagMaxMs` | 704 ms | 4 ms / 3 ms | 导入总耗时约 7.2–8.0 s（后台加密/IO 为主，不要求压到 1 s 内） |
| 幂等重导 `mainLagMaxMs` | 182 ms | 3 ms / 1 ms | 同上 |
| 从 1 个新建到 40 标签上限 `mainLagMaxMs` | 210 ms | 18 ms / 9 ms | 开标签总耗时 `openMs` 1650 → 1453 / 1028 ms |
| 扩容至 40 标签期间快照推送 | 每次全量 | `deltaPushes=9 fullPushes=0` | 推送不再携带未变化的三大数组 |
| 显式 `invoke("snapshot")` | 346.5 ms | 340.8 / 344.8 ms | 必须保持全量，略慢/持平属正常 |
| 界面输入 P50 / P95 | 7.40 / 13.10 ms | 6.90–7.10 / 13.40 ms | 保持稳定 |
| 关闭标签 `closeMs` | 1183 ms | 639 / 1371 ms | 包含 WebView 销毁与系统调度，波动较大 |
| 导出 saveMs / 预览 | 秒级 | 约 8–10 s | 真实后台线程执行，受系统闪存/SAF 波动影响 |

### 5.3 复现与排错注意事项

- **先用正确报文格式测**：改桥时若误把 `send()` 改为内联 JS 对象字面量，会看到 `PERF_SNAPSHOT_OK` 飙到 600+ ms、开关标签 4–5 s 的**假回归**（0.8.2 开发期 perf5/perf6 日志即此情况），此时应恢复双重 `toJson` 字符串格式再对比，不要把假回归当成「增量快照无效」。详见 [bridge-protocol.md](bridge-protocol.md) 第 3.2 节。
- **增量推送改了 `history` 更新方式**：`onReceivedTitle` 更新历史行标题必须整行替换（新 Map 替换 `history` 中对应行与各 `Tab.lastVisit` 引用）并 `historyRevision++`，不要 `row.put(...)` 原地改，否则 `sender` 线程 Gson 序列化时会读到并发修改的数据。
- 跑分前关闭无关后台重负载应用，保持屏幕常亮与同一电源/电量状态；对比实验至少跑两轮取区间，不要拿单次 1 ms 与单次 9 ms 的差异下结论。
- 测后清理：确认日志有 `PERF_CLEANUP_OK durable=true`。下载目录由多个应用共用，只清理本轮确认创建的测试文件，不按 `Mica-backup-*` 通配删除。仅在 `.dev` 与 `.dev.test` 均为本轮新装且不含原有资料时卸载。

### 5.4 备份文件双向验收

`--privacy-test` 的保存框使用测试桩，格式向量单测也不经过系统选择器。改动导出、恢复或文件选择后，用独立 Windows `--user-data-dir` 和空白 Android `.dev` 测试环境补跑下列流程。只使用合成记录和一次性口令，截图、日志不保留明文密码。

1. Windows 准备同一网址不同章节锚点的两条中文目录收藏、两条足迹（访问次数不同）、两条搜索记录、一个测试账号，连接数设为 4。分别取消保存和打开，确认没有新文件、成功回执或资料变动。通过系统保存框导出普通、仅收藏、仅设置、加密全选四份 JSON，核对普通文件没有密码记录，设置不包含临时 `webDebugging`。
2. 将原文件传到 Android 下载目录，对照 `Get-FileHash` 和 `adb -s <设备号> shell sha256sum <文件>`。Android 预置一条不同的本地收藏和一个测试账号。通过 DocumentsUI 选择加密文件，先输错口令，确认未写入，再原地重试。预览后修改**导出**口令，再**恢复**：应新增 7 条；重导新增 0、重复 7。仅收藏和普通文件分别重复 2、6 条。仅设置文件默认不覆盖，主动勾选后核对连接数和首页快捷网站。
3. 强制停止测试包并重启，逐条核对收藏、足迹、搜索记录、账号摘要（3/2/2/2）、目录、锚点和顺序。再由 Android 导出普通和加密文件，检查重复保存时回执名称与系统实际文件名一致。原样传回 Windows 并核对摘要。
4. Windows 换用另一份临时配置，预置与其中一条收藏同网址、不同标题和目录的记录。加密预览应为新增 8、重复 1；取消勾选密码本后新增变 6，勾回变 8。合并后本地标题、目录不变，重导加密文件重复 9、普通文件重复 7，均新增 0。关闭再启动后对照四类资料与原有偏好。
5. Android 360×760、系统字号 130% 下弹出真实软键盘，确认口令框与“解密并预览”不被底栏遮挡，依次点击“合并导入”“完成”，检查各步没有横向溢出。模拟器可验证系统文件选择器和输入法链路，不能替代实体平板人工触控验收。

磁盘错误用 `node --test tests/fs-txn.test.cjs tests/lifecycle.test.cjs` 和 Android `BackupCommitTest` 注入验证，勿填满用户磁盘。Windows 暂存写入或同步失败后应可立即重试，不得清理本次未成功创建的同名文件；若回滚本身失败，应提示核对资料。界面设置与首页设置另行处理，不属于多文件资料事务。

### 5.5 冷启动资料验收

**只在空白隔离环境导入样本。** 日常使用遇到 0 条，按 [README 自查](../README.md#冷启动后资料显示为空)，不要导入测试数据。下列用例用于验证快照、资料面板、备份和覆盖升级；仅比较磁盘文件或只在本次会话写入后开面板都可能漏掉 `v0.8.2` 的显示回归。

Windows 用 `node scripts/cold-start-verify.cjs "--exe=$env:LOCALAPPDATA\Programs\Mica\Mica.exe"`。可选 `--seed-exe=<0.8.2 免安装版 Mica.exe>` 先导入样本并断言旧版三个面板误空；或用 `--backup-dir=<已获授权的离线备份目录>` 只取三类资料，不加载会话、设置、密码或脚本。两种模式互斥。只准备一次临时目录，两次完全退出后均核对磁盘资料，查看面板前后均要求三个修订号为 0。`MICA_COLD_START_BEFORE_FIRST_WRITE_OK rounds=2` 证明读取正确，不证明安装器成功替换旧版。后者须另见[发布手册](release-runbook.md#82-windows-跨版安装)。

排查系统文件框问题时可以额外用 `--seed-fixture`：仅在全新的临时目录预置同一份合成样本，不操作文件框。此时输出 `MICA_COLD_START_SYNTHETIC_SEED`，不算系统文件框验收，不能与 `--backup-dir` 或 `--ci-stage` 混用。常规验收仍走 Win32 文件框，按进程和控件类型定位文件名输入框并读回路径后再确认。

Android 正式签名包在**常驻侧栏、从首页启动、样本全部可见**的设备上，每次冷启动后执行 `node scripts/android-panel-check.cjs <serial> all <普通备份.json>`，先核对正式包名和版本，再读三类面板。验收脚本不停止或安装应用；只在内存解析 UI 层级，控制台不打印个人记录。空库只能作空态对照。`am kill` 在退出信息中记作 `USER REQUESTED / KILL BACKGROUND`，不代表系统低内存回收。

1. Windows 使用新的绝对路径 `--user-data-dir`，Android 使用全新模拟器 `.dev` 或专用验收设备。只留普通新标签页，避免重启时恢复网页产生新足迹。记下包身份、提交或文件摘要，不能只看应用内版本号。
2. 在空库通过「数据与迁移」导入[合成样本](../tests/fixtures/cold-start-library.json)，确认新增 2 条收藏、3 条足迹、1 条搜索记录。首次准备数据后完全退出进程。升级测试在此处换入同一签名和包名的候选版本，保留原配置，不卸载、不清数据。
3. 新进程中**先看列表，再做其他操作**。不浏览网页、不搜索、不收藏、不删除、不重新导入。依次检查「我的收藏」「浏览足迹 → 访问记录」「搜索记录」。确认「阅读清单」中两章的不同锚点、三条足迹的顺序与访问次数（1、2、3）、搜索词「跨设备阅读」。确认收藏页「导出全部」可用。连续两次冷启动都应通过。
4. 在「数据与迁移」选加密格式，只选这三类。依次记录估算、保存回执、重新选择刚导出的文件后的解密预览。**取消**预览并再次核对资料；在可观测的测试构建中，比对三组原生数组内容及三个修订号（本用例全程应为 `0`，初始造数的进程除外）。

| 判定 | 面板与估算（收藏 / 足迹 / 搜索） | 保存结果 | 同一配置重新预览 |
| --- | --- | --- | --- |
| `v0.8.2` 显示回归 | 0 / 0 / 0 | 2 / 3 / 1 | 新增 0，重复 6 |
| 包含修复的候选应达到 | 2 / 3 / 1 | 2 / 3 / 1 | 新增 0，重复 6 |
| 独立空库对照（不导入样本） | 0 / 0 / 0 | 无非空类别 | 新增 0，重复 0，提示无可导入数据，合并禁用 |

遇到列表与原生数据不一致、缺项或取消后资料变动，暂停发布并留存脱敏证据。不用「新增 0」单独判断。单元复测：`node --test tests/snapshot-normalize.test.cjs tests/backup.test.cjs`；[快照契约](bridge-protocol.md) §4.3。单测不覆盖新进程、真实选择器或正式签名包升级。

### 5.6 脚本与首页双向迁移

仅在**两个新建的 Windows 临时配置**（分别发送、接收）和空白 Android `.dev` 测试环境中执行。使用[合成样本](../tests/fixtures/backup-personalization.json)和两张颜色明显不同的测试 PNG。样本含 2 个只匹配 `.example` 的空操作脚本，一开一关，后者附一个离线 `@require`；不需要访问网站或从网络获取依赖。不要在日用配置里导入样本。普通格式只用于非敏感测试数据。

1. 在 Windows 发送端通过系统打开框导入样本，主动勾选首页。进入「自定义首页」，用系统图片选择器换图 A 并保存。保持简洁布局，顺序为「阅读手册 · 上」「阅读手册 · 下」「资料索引」。只选「用户脚本」和「首页快捷网站与壁纸」，分别导出普通和加密文件。两份均应包含脚本 2、首页 1，其他类别为空。核对普通文件不含原图片路径、脚本 GM 键值或密码本。
2. 每次传送原文件都比对两侧 SHA-256。Android 先设「星夜」和默认四站，通过 DocumentsUI 选加密文件。按下表执行整组用例，完全停止 `.dev` 后冷启动，先看首页与脚本，再开始反向传输。
3. Android 用图片选择器改为图 B，切回标准布局，把「资料索引」移至第一位。按步骤 1 的两类再导出普通、加密各一份。Windows 接收端在首次启动前仅预置样本首条脚本的同 ID 本机版本（改名「本机标记」、版本改为 1.1、开关关闭），首页设「星夜」和默认四站。用新文件重复下表，再退出整个进程并重新打开。

| 每个接收端的操作 | Android 接收 Windows 文件 | Windows 接收 Android 文件 |
| --- | --- | --- |
| 加密预览，默认只勾选脚本；合并导入 | 新增 2、重复 0，启用 1 个 | 新增 1、重复 1；本机 1.1 保留，两个都关闭 |
| 先退出设置看首页，再重选同一文件 | 星夜和四站不变 | 星夜和四站不变 |
| 取消脚本，尚未选首页 | 无选项时禁止提交 | 同左 |
| 只勾选首页，确认「替换首页」 | 图 A、简洁、上 / 下 / 索引 | 图 B、标准、索引 / 上 / 下 |
| 加密、普通各重导一次，两类都选 | 每次脚本新增 0、重复 2，首页仍为 3 站 | 同左；同 ID 本机开关、源码仍不变 |

检查预览选中类别、提交按钮和逐类回执，不以「新增 0」判断没有覆盖。核对两个章节锚点、查询参数、顺序、脚本 ID、源码、开关、依赖正文与摘要。图片以**应用转码后的 JPEG** 为准：看接收端实际解码和显示结果，再比对发送端和接收端存储的 JPEG 字节，不与原 PNG 比摘要。脚本与首页不属于同一事务，任一类别失败须单独核对。正式设备人工验收另记设备、构建和传输方式，不沿用模拟器结果。

- 单类对照：两端各导出「仅首页」「仅脚本」两份普通文件，检查实际 JSON。前者 `scripts` 为空，后者 `startSettings` 缺省或为 `null`，没有图片数据。系统图片选择器的「最近」为空时，到「下载」目录核对文件；网格视图的文件名可能在无障碍描述中。
- 窄屏取消：图 B 生效时，在 360×760、字号 130% 的隔离模拟器中预览图 A 的文件。仅脚本、混选、仅首页时，主按钮依次为「合并导入」「确认导入」「替换首页」。检查触控区、换行与溢出；在最后一步点「取消」，确认仍为图 B、索引居首、脚本不变。

单元复测：`node --test tests/backup.test.cjs tests/settings.test.cjs`。覆盖格式、离线依赖、同 ID 保留、取消勾选后预览与实际提交类别，不替代系统选择器和冷启动。

## 6. 人工补测清单（自动化覆盖不到的部分）

每次正式版发布或改动对应模块后，应在真机/真机系统上至少人工确认：

- 平板宽屏常驻侧栏在弹出软键盘、标签搜索无匹配结果时，空态与「资料」分组不重叠且可滚动（0.8.2 修复项）；字体放大（如系统字体 130%）、分屏多窗口、横竖屏旋转后底栏/侧栏不遮挡。
- 手势与输入法：第三方输入法候选栏、边缘滑动后退/前进、外接键盘鼠标（平板模式）焦点环与快捷键。
- 无障碍：Windows 已核对 UIA 命名与讲述人焦点跟随，仍需听取实际朗读。Android 先确认设备有可用的语音合成引擎；服务已绑定、存在焦点框均不能代替听音验收。测后按测试前记录恢复设置，在线读回；设备离线时记为未核实。
- Windows 贴边：Windows 最小窗宽已从 760 调整为 632（`minHeight` 仍为 560），使 1920 像素宽屏幕在强制 DPR 1.5 下半屏（可见宽 960 px，扣去 Win32 边框后客户区约 636 CSS px）能够完整贴靠；原生 125%、强制 DPR 1.0 与 1.5 的左右贴靠已用 `npm run test:snap` 通过。Windows 全局 100% / 150% 缩放仍需在专用登录会话中改档另测，不能用渲染层强制 DPR 替代。
- 真实网络切换：代理节点断开重连、Wi-Fi/移动网络切换下自定义 DoH 失败回退（自动化已验证离线 DNS 回退，真实运营商网络断连为补充项）。
