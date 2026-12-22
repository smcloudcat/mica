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

成功后 APK 为 `android/app/build/outputs/apk/debug/app-debug.apk`，版本为 `0.1.0-dev`、应用 ID 为 `cn.czzu.mica.dev`。这是本机调试密钥签名的可安装开发预览版，不是正式签名生产包。CI 使用临时 debug key，不同 CI APK 之间可能无法直接覆盖安装；正式发布前需要仓库 Secrets 中持久化且妥善保护的 Android release 签名，不要把 keystore 或密码提交进 Git。连接 Android ARM64 测试机后：

```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb shell monkey -p cn.czzu.mica.dev 1
```

测试应明确确认：普通网页 HTTPS 导航、Android WebView `PROXY_OVERRIDE` 启停、Range 和不支持 Range 的下载、多标签页互切、退到后台后的状态及进程清理。当前预览版默认拒绝摄像头/麦克风/定位，Android 网页文件上传尚未开放；Android 下载限应用前台，退后台自动暂停，跨进程重启会安全重新开始，不能承诺后台常驻下载。

## Windows 安装包与发行版

```powershell
npm run dist:win
```

需本地能下载与运行 electron-builder 对应 Electron x64 二进制、完整构建 NSIS 依赖。每次构建写入全新的 `release/windows-<唯一后缀>/`，不会清理或复用旧的 `release/win-unpacked`；最新成功产物路径记录在 `release/windows-build.json`。独立目录包含安装器、SHA-256、构建 manifest、对应内核源码和许可；保留整个目录以便核验。安装包提供安装目录选项和标准 Windows 安装流程。当前生成物**未进行代码签名**，受信任的 Authenticode 证书及签名 CI 流程尚未配置；Windows SmartScreen 可能提示风险。

在 GitHub Actions 手动运行发行工作流只构建、验测并上传私有于任务的产物，不创建 Release。创建 `v*.*.*` tag 前必须使 tag 去掉 `v` 后与 `package.json` 和 Android `versionName` 一致，`npm run check:release` 会拒绝不一致；Android 开发 APK 名称随项目版本生成。tag 构建成功后仍只创建**预发布草稿**，不会自动公开或变成正式版。正式 Android 发行还需要持久 release 签名、递增的 `versionCode`、覆盖安装与数据保留验收；仅修改 tag 不满足这些条件。

应用内检查更新**只读取 GitHub `/releases/latest` 稳定通道**，不会发现草稿或预发布。因此在尚无公开正式版时，显示「暂无公开正式版本」是预期，不能算已验证真实版本升级。更新元数据必须属于本仓库精确 tag 发布页，并具有该版本、该平台的有效已上传安装包；缺包不会提示「可以升级」。Android `.dev` 开发包与生产包隔离，仅匹配 `-dev-Android-arm64.apk`，不会宣传生产 APK 可直接覆盖开发应用；即使存在新开发包，签名连续性仍须另外验证。

GitHub 托管的安装包不是签名自动更新器：用户从官方 Releases 页面核验 SHA-256 并决定安装。App 只提供已校验的官方发布页链接，不会静默下载、写入启动项或自行执行升级。发布说明与检查状态分开显示，避免把 Release 正文当成「已是最新」状态。

## 技术边界

Mica 目前是双端应用样机／beta。Android 与 Windows 的 Chromium/WebView 内核由系统或 Electron 更新节奏决定。暂不提供 WebExtensions、Google 账号同步、密码跨站自动填充、端到端加密云同步或隐私/安全匿名保证。Electron 发行包完整 Chromium 的体积远大于轻量 WebView 包；Android 不内置 Google/Play API。APK、自动更新与网站兼容性须在真实 Windows/Android 设备逐项实测。

## 开源许可

项目应用源码按 GPL-3.0-only 许可（完整文本见 `LICENSE`）；Mihomo 按各自精确上游版本的 GPL-3.0-or-later 条款再分发。运行时安装依赖及 WebView/Chromium 上游组件保持各自独立许可证，另见 `THIRD_PARTY_NOTICES.md`。
