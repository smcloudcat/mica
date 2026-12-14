<div align="center">

# Mica

**A native Android browser with a frosted-glass UI, a built-in proxy core, DNS switching, plugins and developer tools.**

[简体中文](README.md) · [English](README.en.md)

[![Release](https://img.shields.io/github/v/release/smcloudcat/mica)](https://github.com/smcloudcat/mica/releases/latest)
[![Android](https://img.shields.io/badge/Android-10%2B-3ddc84.svg)](#downloads-and-installation)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

[Latest release](https://github.com/smcloudcat/mica/releases/latest) · [Release notes](releases/README.md) · [Issues](https://github.com/smcloudcat/mica/issues) · [Releasing guide](.github/RELEASING.md)

</div>

## Overview

Mica is an Android browser written in plain Java. The entire interface is drawn on Canvas — no XML layouts, no third-party UI framework. The proxy is not a companion app: a mihomo core ships inside the APK and runs a Clash-compatible controller on the device. DNS is answered locally through a `VpnService`, combined with a China domain list to split direct and proxied traffic.

The goal is not to clone a desktop browser, but to build one that opens fast, does not look cheap, and keeps the network under your control.

## Features

| Area | Capability |
| --- | --- |
| Interface | Frosted-glass sheets and toolbar (custom blur with on-demand sampling and no redraw while idle), aurora gradient home, quick sites, tab switcher with tab search, tablet and landscape layout, light/dark themes |
| Browsing | Multiple tabs, recently closed tabs, bookmarks, history, downloads, find in page, incognito, desktop UA, night mode for web pages, scroll-to-hide toolbar, clean-link sharing, volume-key reader paging |
| Proxy | Bundled mihomo core with working SS / VMess / Trojan; Clash subscription import and auto-update, latency probing to pick the fastest node, automatic failover when a node stalls, rule-based split between direct and proxied traffic, core auto-restart with direct fallback |
| DNS | Built-in DoH client and local DNS server over `VpnService`, switchable between providers, with system DNS as fallback |
| Blocking | Ad and tracker blocking by domain and path rules, individually switchable; optional image blocking |
| Extensions | Manifest plugin packages (CSS/JS injection) and userscripts (`.user.js` with a `GM_*` shim), injected automatically per `@match` |
| Developer tools | Console with full document-start logs, network requests (tap any entry for request headers, response headers, body preview and initiator), element picker, environment info, page source, cookie/site-storage clearing, cache-less reload |
| Updates | In-app update check: falls back to mirrors when the GitHub API is unreachable or rate-limited, and picks the APK for the device ABI |
| Certificates | Tap the padlock to inspect the certificate chain: subject, issuer, validity, public key, signature algorithm, SHA-256 fingerprint |

Proxy and DNS features only change the network path of this device; they ship with no servers or accounts. Bring your own subscription and follow local laws and terms of service.

## Downloads and installation

Use the **Assets** of the [latest release](https://github.com/smcloudcat/mica/releases/latest) and replace `<version>` with the version number.

| Platform / ABI | File | Notes |
| --- | --- | --- |
| Android arm64 devices | `Mica-<version>-android-arm64.apk` | Phones and tablets, recommended |
| Android x86_64 | `Mica-<version>-android-x86_64.apk` | Emulators and x86_64 tablets |

- **Requirements**: Android 10 (API 29) or newer, `targetSdk=36`. There is no 32-bit build; armv7 devices cannot install it.
- **Size**: roughly 24–27 MB per APK depending on ABI, mostly the bundled mihomo core (one copy per ABI). The core is not downloaded on demand, so the browser never depends on a system proxy. A Lite build without the core is also published.
- **Installing**: use the system installer and allow "install unknown apps" when asked. Later releases are signed with the same certificate, so they upgrade in place and keep bookmarks, history, subscriptions and plugins.
- **Permissions**: DNS switching creates a local VPN service (device-local TUN, traffic is not routed through any server); subscriptions, core downloads and plugin installation need access to the file you pick.

## Building from source

Prerequisites: JDK 17+, Android SDK with `compileSdk 36`, and access to Google Maven.

```bash
# Debug build (both ABIs)
./gradlew :app:assembleDebug

# Release build (requires signing, see below)
./gradlew :app:assembleRelease
```

Outputs land in `app/build/outputs/apk/<variant>/`, split per ABI into `arm64-v8a` and `x86_64`.

- **Offline builds**: add `--offline` when the Gradle cache is already populated. The root `m2repo/` directory is a local offline mirror (not tracked, about 2.7 GB); provide it yourself if you need offline builds, otherwise build online.
- **Signing**: copy `keystore.properties.example` to `keystore.properties` and fill in the path and passwords, or set `MICA_KEYSTORE_FILE` / `MICA_KEYSTORE_PASSWORD` / `MICA_KEY_ALIAS` / `MICA_KEY_PASSWORD`. Without either source the release build is unsigned and only suitable for local checks.
- **Core**: `app/src/main/jniLibs/<abi>/libmihomo.so` is a prebuilt binary installed into an executable native directory of the APK; nothing is downloaded at runtime.

## Layout

```text
app/src/main/java/com/mica/browser/
├── MainActivity.java        Window, toolbar, tabs and sheet orchestration
├── browser/                 Tab model
├── web/                     WebView setup and callbacks, ad blocking, certificate fetching
├── proxy/                   mihomo core control, subscriptions, probing and routing
├── dns/                     DoH client and local DNS service
├── plugin/                  Plugin and userscript parsing, storage, injection
├── devtools/                Developer logs and page operations
├── data/                    Preferences and local database
└── ui/                      Theme, frosted panels, sheets and home screen
app/src/main/assets/
├── cn_domains.txt           China domain list (direct connections)
└── plugins/                 Built-in plugins
```

## Known limitations

- Only arm64-v8a and x86_64 are built; there is no 32-bit package.
- Proxy and subscription behaviour depends on mihomo itself; this project only integrates and schedules it and ships no nodes.
- The interface is tuned for phones in landscape and for tablets; very small screens (under 5 inches) and foldable inner displays are not systematically verified.
- Page appearance in dark mode is decided by the page itself; the browser's night mode is an approximation based on inversion.

## Links

- [Release notes](releases/README.md): changes, verification and known issues per version
- [Releasing guide](.github/RELEASING.md): versioning, builds, asset verification and publishing flow
- [MIT License](LICENSE): free to use, modify and redistribute with the copyright notice
