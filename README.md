<div align="center">

# Mica

**安卓原生浏览器：磨砂玻璃界面、内置代理内核、DNS 切换、插件与开发者工具。**

[简体中文](README.md) · [English](README.en.md)

[![Release](https://img.shields.io/github/v/release/smcloudcat/mica)](https://github.com/smcloudcat/mica/releases/latest)
[![Android](https://img.shields.io/badge/Android-10%2B-3ddc84.svg)](#下载与安装)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

[下载最新版本](https://github.com/smcloudcat/mica/releases/latest) · [版本记录](releases/README.md) · [报告问题](https://github.com/smcloudcat/mica/issues) · [发布规范](.github/RELEASING.md)

</div>

## 项目简介

Mica 是一个纯 Java 编写的安卓浏览器。界面全部由 Canvas 自绘，没有 XML 布局和第三方 UI 框架；代理不是外挂应用，而是把 mihomo 内核打进 APK 里，本机起 Clash 兼容的控制器；DNS 走 VpnService 在本地应答，与中国域名表配合做直连/代理分流。

目标不是复刻桌面浏览器，而是在手机上做一个「打开就能用、界面不廉价、网络自己说了算」的浏览器。

## 主要功能

| 类别 | 能力 |
| --- | --- |
| 界面 | 磨砂玻璃弹层与工具栏（自绘模糊，按需取样，静止时不重绘）、极光渐变首页、快捷站点、多标签浮层与标签搜索、平板与横屏适配、浅色/深色主题 |
| 浏览 | 多标签、最近关闭的标签、书签、历史、下载、页内查找、无痕模式、桌面版 UA、网页夜间模式、滑动手势隐藏工具栏、分享前净化跟踪参数、阅读模式音量键翻页 |
| 代理 | 内置 mihomo 内核，SS / VMess / Trojan 可用；Clash 订阅导入与自动更新、节点测速挑最快、断流自动切换、国内直连与国外代理的规则分流、内核崩溃自动重启并回退直连 |
| DNS | 内置 DoH 客户端与本地 DNS 服务器（VpnService），可在多个服务之间切换，也可回落到系统 DNS |
| 拦截 | 常见广告与统计域名/路径拦截，可单独关闭；可选择不加载图片 |
| 插件 | 自带 manifest 插件包（CSS/JS 注入）与油猴脚本（`.user.js`，含 `GM_*` 兼容层），按 `@match` 自动注入 |
| 开发者 | 控制台（首屏日志齐全）、网络请求（每条可点开看请求头、响应头、响应预览与发起者）、元素选取、环境信息、页面源码、清 Cookie/站点存储、忽略缓存刷新 |
| 更新 | 应用内检查更新：GitHub API 直连失败或被限流时自动换镜像，按设备 ABI 选安装包 |
| 证书 | 点地址栏小锁查看当前站点证书链：主体、颁发者、有效期、公钥、签名算法、SHA-256 指纹 |

代理与 DNS 功能只改变本机的网络路径，不提供任何线路或账号；请自行准备订阅，并遵守所在地法律法规与服务条款。

## 下载与安装

以 [最新 Release](https://github.com/smcloudcat/mica/releases/latest) 的 **Assets** 为准，文件名中的 `<version>` 替换为对应版本号。

| 平台 / 架构 | 文件名 | 使用方式 |
| --- | --- | --- |
| Android arm64 设备 | `Mica-<version>-android-arm64.apk` | 绝大多数手机、平板，推荐 |
| Android x86_64 | `Mica-<version>-android-x86_64.apk` | 模拟器或 x86_64 平板 |

- **系统要求**：Android 10（API 29）及以上，`targetSdk=36`。没有 32 位包；armv7 设备无法安装。
- **体积**：APK 约 24–27 MB（按 ABI 不同），其中大部分是内置的 mihomo 内核（每个 ABI 一份）。没有内核就只能在系统代理下工作，所以没有做按需下载；另有不含内核的精简版。
- **安装**：用系统安装器安装，需要时允许「安装未知应用」。后续版本使用同一张签名证书，可直接覆盖升级并保留书签、历史、订阅与插件。
- **权限**：DNS 切换需要创建 VPN 服务（本机 TUN，不经过任何服务器）；订阅、内核下载与插件安装需要读写你选择的文件。

## 从源码构建

前置：JDK 17 及以上、Android SDK（`compileSdk 36`）、可访问 Google Maven 的依赖源。

```bash
# debug 包（双 ABI）
./gradlew :app:assembleDebug

# release 包（需先配置签名，见下）
./gradlew :app:assembleRelease
```

产物在 `app/build/outputs/apk/<variant>/`，按 ABI 拆成 `arm64-v8a` 与 `x86_64` 两个包。

- **离线构建**：如果本机已有 Gradle 依赖缓存，可加 `--offline`。仓库根的 `m2repo/` 是本地离线镜像目录（未入库，约 2.7 GB），需要时自行准备；没有它时按正常联网构建即可。
- **签名**：把 `keystore.properties.example` 复制为 `keystore.properties` 并填好路径与口令，或用环境变量 `MICA_KEYSTORE_FILE` / `MICA_KEYSTORE_PASSWORD` / `MICA_KEY_ALIAS` / `MICA_KEY_PASSWORD`。两者都缺时 release 包会构建成未签名状态，只适合本地验证。
- **内核**：`app/src/main/jniLibs/<abi>/libmihomo.so` 是预编译内核，随 APK 安装到可执行的 native 目录，不需要额外下载。

## 目录结构

```text
app/src/main/java/com/mica/browser/
├── MainActivity.java        窗口、工具栏、标签与各面板的编排
├── browser/                 标签页模型
├── web/                     WebView 创建与回调、广告拦截、证书抓取
├── proxy/                   mihomo 内核管理、订阅、测速与分流
├── dns/                     DoH 客户端与本地 DNS 服务
├── plugin/                  插件与油猴脚本的解析、存储、注入
├── devtools/                开发者日志与页面操作
├── data/                    偏好与本地数据库
└── ui/                      自绘主题、磨砂面板、弹层与首页
app/src/main/assets/
├── cn_domains.txt           国内域名表（命中直连）
└── plugins/                 内置插件
```

## 已知限制

- 只支持 arm64-v8a 与 x86_64，没有 32 位包。
- 代理内核与订阅能力取决于 mihomo 本身；本项目只负责集成与调度，不附带任何节点。
- 界面按平板与手机横屏重点调过，超小屏（< 5 英寸）与折叠屏内屏尚未系统验证。
- 深色主题下的第三方网页由网页自身决定，浏览器的「网页夜间模式」只是反色近似。

## 相关链接

- [版本记录](releases/README.md)：每个版本的变更、验证与已知问题
- [发布规范](.github/RELEASING.md)：版本号、构建、资产核验与发布流程
- [MIT License](LICENSE)：可自由使用、修改与分发，保留版权声明即可
