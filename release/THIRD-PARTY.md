# 第三方组件清单与开源许可合规说明

> 事实来源：[installer/VERSIONS.md](../installer/VERSIONS.md)（钉住的版本）、
> `launcher/android/app/src/main/cpp/CMakeLists.txt`（Android 单 APK 内置源码依赖）和构建时生成的
> `installer/vendor/MANIFEST.md`（实际下载的文件名和 SHA-256）。
> 每次正式发布前请对照上述文件核对下表，版本号不一致不得发布。

## 1. Windows 安装包随包分发或按需下载的组件

| 组件 | 许可 | 钉住版本 | SHA-256 | 源码 / 发布页 | 分发方式 |
|---|---|---|---|---|---|
| Moonlight Qt | GPL-3.0 | v6.2.0 | 见构建产物 `vendor/MANIFEST.md` | https://github.com/moonlight-stream/moonlight-qt | CI 下载后**随客户端安装包/便携包分发**；LICENSE 全文 + 源码说明随包置于 `licenses\` |
| Sunshine | GPL-3.0 | v2026.914.233613 | 见构建产物 `vendor/MANIFEST.md` | https://github.com/LizardByte/Sunshine | CI 下载后**随安装包分发**；LICENSE 全文 + 源码说明随包置于 `licenses\` |
| EasyTier（Windows 极速直连组网） | LGPL-3.0 | v2.6.4 | `27af91e270e554709b048bd32327fefd2dfce5062ae1e8701af7550c6f525f84` | https://github.com/EasyTier/EasyTier/releases/tag/v2.6.4 | CI 校验 SHA-256 后**随安装包与便携包分发**至 `vendor\easytier\`；LICENSE 全文 + 源码说明随包置于 `licenses\` |
| Tailscale Windows 客户端 | BSD-3-Clause（开源守护进程/CLI；官方 GUI 为独立产品） | 1.104.7 | `676b5b32fdd1aeaee90d8e8f38e222635b216fbdfbf877bf01cb1d7cda330ec5`（安装时重新校验，不一致即中止） | https://github.com/tailscale/tailscale；https://tailscale.com/download/windows | **不随包分发**；安装脚本从 `pkgs.tailscale.com` 下载官方 MSI 并校验 SHA-256 |
| ZeroTier / 皎月连（可选组网） | ZeroTier 客户端 BSL-1.1；皎月连为专有软件 | 不钉版本 | — | https://www.zerotier.com/download/ | **不随包分发**；需要时由用户自行安装 |
| VB-Cable Virtual Audio Device（可选麦克风直连） | Donationware（VB-Audio 专有许可） | 用户按需安装 | — | https://vb-audio.com/Cable/ | **不随包分发**；仅在启用「麦克风直连」时由主机界面提示用户前往官网自行安装 |

## 2. Android 单 APK 内置编译的开源原生库（`liblulu_stream.so`）

自 **v0.4** 起，Android 客户端改为真·单 APK（不再依赖外部 Moonlight Android 或独立配对伴侣 APK），以下三个开源库由 CI 的 NDK 27 + CMake 3.22 从上游官方仓库/发布包直接源码静态编入 `liblulu_stream.so`：

| 组件 | 许可 | 钉住版本 / Commit | 源码 / 发布页 | 用途 |
|---|---|---|---|---|
| `moonlight-common-c`（含 `enet` / `nanors` 子模块） | GPL-3.0 | `ff760406382ab819c1d371e954ac6a3de4f9984a` | https://github.com/moonlight-stream/moonlight-common-c | RTSP / ENet / RTP 串流协议、视频帧重组与键鼠手柄输入封包 |
| `mbedTLS` | Apache-2.0 OR GPL-2.0-or-later | `3.6.2`（官方预生成发布 tarball） | https://github.com/Mbed-TLS/mbedtls/releases/tag/mbedtls-3.6.2 | `moonlight-common-c` 底层 AES-GCM / TLS 加密后端 |
| `libopus` | BSD-3-Clause | `v1.5.2` | https://github.com/xiph/opus/releases/tag/v1.5.2 | 串流音频解码 + M5.2 麦克风直连 48 kHz 语音上行编码 |
| `tailscale/tailscale-android`（`libtailscale`） | BSD-3-Clause | `fefc322cbc26d728dfa0b909115267b2721c5889` | https://github.com/tailscale/tailscale-android | Android 单 APK 内置 Tailscale / Headscale 私有组网内核（经 `gomobile bind` 编译为 `libtailscale.aar`，配合 `VpnService` 按应用分流） |
| `EasyTier/EasyTier`（`easytier-android-jni`） | LGPL-3.0 | `v2.6.4` | https://github.com/EasyTier/EasyTier/releases/tag/v2.6.4 | Android 单 APK 内置 EasyTier 极速直连/国内中继组网内核（经 `cargo-ndk` 编译为 `libeasytier_android_jni.so`，配合独立 `:easytier` 进程与子网分流 `VpnService`） |

## 3. 字体与构建期工具

- **内置字体**（`launcher/assets/fonts/`）：`Plus Jakarta Sans` 与 `JetBrains Mono`，均采用 **SIL Open Font License 1.1（OFL-1.1）**，完整许可文件已随 `assets/fonts/*-OFL.txt` 打包。
- **仅构建期工具（不随安装包分发）**：Flutter SDK 3.22+（BSD-3-Clause）、Go 1.26.x（BSD-3-Clause）、Inno Setup 6.7.1（Inno Setup License）、Visual Studio 2022 C++ 工具链、Android SDK / NDK 27.0.12077973 / CMake 3.22.1 / JDK 17。

## 4. 开源许可合规要点

1. **全仓库统一 GPL-3.0-only**：LULU 启动器、同进程配对模块 `pairing_worker/`、Android 原生桥接 `lulu_stream_jni.c` 与 Kotlin 串流层、Windows 原生桥接与 Go 激活服务端均采用 **GPL-3.0-only**，与 `moonlight-common-c`（GPL-3.0）、`mbedTLS`（GPL-2.0-or-later 兼容 GPL-3.0）、`libopus`（BSD-3-Clause 兼容 GPL-3.0）完全兼容。
2. **对应源码义务**：每次打 `v*` 标签触发 GitHub Release 时，CI 自动打包 `LULU-Remote-Source.zip` 随二进制产物一并发布，并附带 `licenses/` 中的完整 LICENSE 与 `*-SOURCE-OFFER.txt`。
3. **无改动的随包二进制**：Windows 随包分发的 Moonlight Qt 与 Sunshine 均来自官方 Release 原样二进制，经 SHA-256 校验并附完整 LICENSE 与官方源码链接。
4. **参考来源与红线**：
   - 借鉴 CrossDesk（`kunkundi/crossdesk`，GPL-3.0-only）的视觉体系与交互架构思路，独立实现 Flutter + Kotlin 交互层并系统性修复审计发现的 13 项输入与悬浮球缺陷；所有新增源码均标注 `SPDX-License-Identifier: GPL-3.0-only`。
   - 严禁抄袭任何无开源许可或 `"private": true` 的第三方项目代码（如 LL-Remote）。
   - Tailscale、皎月连、VB-Cable 等受专有条款限制的软件一律**不随包再分发**。
