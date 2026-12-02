# 钉住的组件版本（LULU Remote 一键安装包）

> 启动器版本以 `launcher/pubspec.yaml` 为准。第三方组件版本记录在下表。CI 的取包脚本
> `installer/scripts/fetch-components.ps1` 按这里的版本去下载，
> 下载完算出 SHA-256 写进 `installer/vendor/MANIFEST.md`。
> 用户永远只下载 LULU 的成品安装包，不用自己去各家官网找版本。

| 组件 | 钉住版本 | 发布日期 | 许可 | 源码 / 发布页 | 怎么进安装包 |
|---|---|---|---|---|---|
| LULU 启动器（Flutter） | 读取 `launcher/pubspec.yaml` | — | GPL-3.0-only | 本仓库 | CI 编译 `flutter build windows`，exe + DLL + data 直接装进安装包 |
| LULU 配对组件 | 随启动器构建 | — | GPL-3.0-only | 本仓库 `pairing_worker/` | 以 Dart 包直接同进程编进 Windows 启动器与 Android 单 APK（已移除独立 `lulu_pairing_worker.exe` 与外部伴侣 APK） |
| Moonlight Qt（Windows 控制端） | **v6.2.0** | 2026-10-04 | GPL-3.0 | https://github.com/moonlight-stream/moonlight-qt/releases/tag/v6.2.0 | CI 下载后**随包分发**：`vendor/moonlight` 中的可直接运行版；无法启动时，LULU 会尝试运行随包的 `MoonlightSetup-6.2.0.exe` |
| Sunshine（Windows 被控端） | **v2026.914.233613** | 2026-09-14 | GPL-3.0 | https://github.com/LizardByte/Sunshine/releases/tag/v2026.914.233613（仓库已改名 SunshineStream/Sunshine，同一 release） | CI 下载后**随包分发**：`installer/vendor/Sunshine-Windows-AMD64-installer.msi`，在 LULU 开启远程控制时按需安装 |
| `moonlight-common-c`（Android 内置串流内核） | commit `ff760406` | — | GPL-3.0 | https://github.com/moonlight-stream/moonlight-common-c | CI 通过 CMake 从官方源码静态编入 Android 单 APK 的 `liblulu_stream.so`（含 `enet` / `nanors` 子模块） |
| `mbedTLS`（Android 内置加密库） | **3.6.2** | 2024-10 | Apache-2.0 OR GPL-2.0-or-later | https://github.com/Mbed-TLS/mbedtls/releases/tag/mbedtls-3.6.2 | CI 下载官方预生成源码包并静态编入 `liblulu_stream.so` |
| `libopus`（Android 内置编解码器） | **v1.5.2** | 2024-04 | BSD-3-Clause | https://github.com/xiph/opus/releases/tag/v1.5.2 | CI 从官方源码静态编入 `liblulu_stream.so`（同时用于串流音频解码与麦克风直连上行编码） |
| `tailscale/tailscale-android`（`libtailscale` Android 内置组网内核） | commit `fefc322c` | 2026-12 | BSD-3-Clause | https://github.com/tailscale/tailscale-android | CI 通过 `gomobile bind` 编译为 `libtailscale.aar` 并打入 Android 单 APK，支持免应用商店直连 Tailscale / Headscale |
| EasyTier（Windows + Android 内置极速直连组网） | **v2.6.4** | 2026-04 | LGPL-3.0 | https://github.com/EasyTier/EasyTier/releases/tag/v2.6.4 | Windows：CI 下载 `easytier-windows-x86_64-v2.6.4.zip` 校验 SHA-256 后随包放入 `vendor/easytier/`；Android：CI 通过 `cargo-ndk` 从 `v2.6.4` 源码编译 `libeasytier_android_jni.so` 打入单 APK |
| Tailscale（Windows 组网） | **1.104.7** | 2026-11-12 | BSD-3-Clause（开源客户端/守护进程）；官方 Windows 图形客户端是独立产品 | https://tailscale.com/download/windows；源码 https://github.com/tailscale/tailscale | **不随包分发，安装时从官网下载**：`https://pkgs.tailscale.com/stable/tailscale-setup-1.104.7-amd64.msi`，下载完校验 SHA-256 再装 |
| Tailscale Android（手机组网） | 最新稳定版（`com.tailscale.ipn`） | — | BSD-3-Clause（客户端） | https://tailscale.com/download/android | 不进 APK；需要跨网组网时由用户在商店或官网安装 |
| ZeroTier / 皎月连（备选组网） | 不钉版本，备选 | — | ZeroTier 客户端 BSL-1.1；皎月连为专有软件 | https://www.zerotier.com/download/ | 备选，不进安装包；需要时用户手动安装 |
| VB-Cable 虚拟声卡（可选麦克风直连） | 用户按需安装 | — | Donationware（VB-Audio 专有许可） | https://vb-audio.com/Cable/ | **不随包分发**；仅在启用「麦克风直连」时由被控端提示用户前往官网安装 |
| Inno Setup（只用于做安装包） | 6.x（CI 装最新 6.x） | — | Inno Setup License（免费） | https://jrsoftware.org/isinfo.php | 只在 CI 里用，不进安装包 |
| Flutter（只用于编译） | 3.22+ stable | — | BSD-3-Clause | https://flutter.dev | 只在 CI 里用，不进安装包 |

## SHA-256（安装包里的文件以 `installer/vendor/MANIFEST.md` 为准）

| 文件 | SHA-256 | 来源 |
|---|---|---|
| `tailscale-setup-1.104.7-amd64.msi` | `676b5b32fdd1aeaee90d8e8f38e222635b216fbdfbf877bf01cb1d7cda330ec5` | winget 清单里的官方 MSI 校验值（二次来源）。**安装脚本和 CI 取包脚本都会重新算一遍，不一致就停下不装**，以官网文件为准 |
| `easytier-windows-x86_64-v2.6.4.zip` | `27af91e270e554709b048bd32327fefd2dfce5062ae1e8701af7550c6f525f84` | GitHub Official Release `EasyTier/EasyTier` `v2.6.4`（CI 与 `scripts/start-windows-easytier.ps1` 强制校验） |
| `MoonlightSetup-6.2.0.exe` | 待构建时填 | CI 下载后算出，写进 `installer/vendor/MANIFEST.md` |
| `Sunshine-Windows-AMD64-installer.msi` | 由构建记录 | CI 对照官方 release 校验后写进 `installer/vendor/MANIFEST.md` |

## 为什么 Tailscale 不随包分发

查到的情况（2026-11-26）：

- Tailscale 主仓库（`tailscaled` 守护进程和命令行客户端）是 BSD-3-Clause，
  二进制再分发要附版权说明，这一点没问题。
- 但官方 Windows 安装包是带图形界面的完整产品，仓库说明里明确写了
  “非开源平台上的图形界面不在开源范围内”，托管的控制面也是另外的产品。
  也就是说，**直接把官方 MSI 塞进自己的安装包再分发，并没有明确的许可**。
- 所以 Tailscale 走最稳妥的路：安装包里只放一个下载脚本，安装时从
  `pkgs.tailscale.com`（Tailscale 自己的服务器）下载官方 MSI，校验
  SHA-256 通过才装。用户还是“一键安装”，只是 Tailscale 那一步要联网。
  离线安装时这一步会报错并提示用户联网后重试，不会悄悄跳过。

## 为什么 Moonlight / Sunshine 可以随包分发

两者都是 GPL-3.0，允许再分发二进制，条件是：

1. 随包附上它们的 LICENSE 全文（CI 取包脚本从官方仓库下载，
   放进安装包的 `licenses\` 目录）；
2. 附上源码获取方式（`installer/licenses/*-SOURCE-OFFER.txt`，
   写明版本和 GitHub 发布页地址）；
3. 不改它们的二进制，原样分发。

满足这三点就可以。改动了它们的代码才需要另外公开改动源码，
LULU 没有改，只调用，所以只做上面三点。
