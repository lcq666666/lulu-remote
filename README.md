# LULU Remote（强哥远程）

一款 **100% 免费、零公网中转、GPL-3.0-only 开源** 的高性能远程桌面控制与协作工具。

底层采用 **「被控端 Sunshine + 控制端 Moonlight 协议 + 私有直连组网（局域网 / Tailscale / ZeroTier / 皎月连）+ 本机私网伴侣服务（TCP 47995）」** 架构，在不向任何第三方公网服务器中转画面、不阉割画质与帧率的前提下，打磨出对标商业远程软件的全场景控制与办公体验。

---

## v0.4 核心特性

### 1. 真·单包开箱即用（Windows + Android）
- **Android 单 APK 内置串流引擎 + 内置组网内核**：内置 `moonlight-common-c` + `mbedTLS 3.6.2` + `libopus 1.5.2` + `MediaCodec` 零拷贝硬解 + `AudioTrack` 低延迟音频 + `libtailscale`（Tailscale / Headscale 私有组网内核与按应用分流 `VpnService`）+ 同进程配对；**全场景（局域网 + 跨网）仅需安装 1 个 APK，彻底不依赖 Google Play 或任何外部 App**。
- **Windows 统一同进程配对 + 悬浮协作胶囊条**：移除独立 `lulu_pairing_worker.exe`；串流时自动复用随包 Moonlight Qt 的桌面级低延迟性能，并在屏幕顶部居中弹出置顶不抢焦点的「悬浮协作胶囊条」，一键切换防窥、自适应分辨率、双栏文件、剪贴板、`Ctrl+Alt+Del` 与锁屏。
- **现代视觉与多网择优**：16:9 视觉设备卡片、分组筛选芯片、可选本地缩略图缓存（默认关闭）；单台设备可登记多条私网候选地址（LAN / Tailscale / ZeroTier / 皎月连），连接前自动探测最低 RTT 路径。

### 2. 全场景远程控制与办公能力
- **画质与编码热切**：4 档清晰度预设（极速 720p / 办公 1080p / 超清 1440p / 原画 4K）+ 自定义码率（2–150 Mbps）、帧率（30–144 fps）与编码器（自动 / HEVC / H.264 / AV1），支持会话内热切重连。
- **自适应分辨率与多显示器**：按控制端屏幕物理像素/安全区自动计算无黑边清晰分辨率，支持多显示器切换与无头虚拟显示器（VDD）识别，**断开连接自动还原原始分辨率**。
- **外设、手柄与组合键**：系统性修复移动端蓝牙键盘、5 键鼠标、触控板、滚轮、手写笔与悬浮球 13 项交互问题；内置蓝牙/USB Xbox/PS/Switch 手柄直通；支持 16 组跨端自定义组合键与远程 `Ctrl+Alt+Del`（SAS）。
- **观看模式（Watch-Only）**：一键屏蔽所有远端键鼠/触控/手柄包并保留本地缩放查看，防止误操作实验或演示主机。
- **安全解锁与防窥闭环**：按设备可选保存 Windows 锁屏密码/PIN（严格加密存放在 Android Keystore / Windows DPAPI），检测到锁屏后支持单次防锁号自动解锁；配合双向防窥隐私屏（Win32 `WDA_EXCLUDEFROMCAPTURE`）与断开自动锁屏形成完整安全闭环。
- **双栏双向文件传输与麦克风直连**：通过私网 TCP `47995` 提供双栏目录浏览/上传/下载/新建目录与任务队列；支持基于 `libopus` 48 kHz 的低延迟麦克风直连（被控端可选配合 VB-Cable 虚拟声卡）。
- **远程开机（WOL）与电源管理**：局域网直唤醒 + 跨网常开主机转发唤醒，首次连接自动采集有线网卡 MAC，开机上线后支持自动连入；支持远程注销/重启/关机与连接记录导出。

---

## 下载与安装（无需安装任何开发工具）

> **Flutter、Visual Studio、Android NDK、Inno Setup 仅在 GitHub Actions CI 中使用，普通用户无需安装任何开发工具。**

| 产物文件 | 适用端 | 说明 |
|---|---|---|
| `LULU-Remote-Setup-<version>.exe` | Windows 通用（控制端 + 被控端） | 一键安装 LULU 界面及随包 Moonlight / Sunshine 组件，首次使用对应功能时按需准备 |
| `LULU-Host-Setup-<version>.exe` | Windows 专用被控主机 | 自动部署被控端并配置登录后托盘自启 |
| `LULU-Remote-Portable-<version>-x64.zip` | Windows 便携版 | 解压整个文件夹后直接运行 `lulu_remote.exe` |
| `LULU-Remote-release.apk` / `debug.apk` | Android 手机 / 平板 | 真·单 APK（内置串流引擎与配对模块），装完即用 |
| `LULU-Remote-Source.zip` | 源码包（随 Release 附带） | 对应发布标签的完整 GPL-3.0-only 源码归档 |

安装包可从 GitHub Actions 构建产物（Artifacts）或打 `v*` 标签自动发布的 **GitHub Releases** 获取。钉住的组件版本与 SHA-256 见 [installer/VERSIONS.md](installer/VERSIONS.md)。

### 快速上手
1. **被控 Windows 电脑**：安装 `LULU-Remote-Setup`（或 `LULU-Host-Setup`），进入「这台电脑」点击「允许远程控制」，设置本机 Sunshine 管理账号并复制显示的私网地址。
2. **控制端（Windows / Android）**：打开 LULU，点击「添加电脑」填入对方地址并完成 4 位 PIN 配对，点击设备卡片即可连接。
3. **局域网与跨网**：同一 Wi-Fi / 实验室局域网直接填 `192.168.x.x`；跨网连接两端接入同一私有组网（推荐 Tailscale，亦支持 ZeroTier / 皎月连）。

---

## 安全与隐私设计底线

- **零明文密钥存储**：Sunshine 密码、客户端 RSA 私钥、服务端固定证书、锁屏解锁凭据、文件/电源/唤醒鉴权码全部存入 `SecureStore`（Android Keystore / Windows DPAPI），绝不写入 `SharedPreferences`、设备 JSON、日志或命令行参数（由 `launcher/test/security_hygiene_test.dart` 自动守卫）。
- **私网边界与默认关闭**：TCP `47995` 伴侣服务仅绑定识别到的私网组网 IPv4 并拒绝公网来源，所有接口采用独立随机鉴权码 + HMAC-SHA256 签名；文件接收、远程电源、双向剪贴板、麦克风直连、本地缩略图缓存**默认全部关闭**，需机主显式开启。
- **Android 禁止云备份与设备迁移泄露**：`AndroidManifest.xml` 强制 `allowBackup="false"`、`fullBackupContent="false"` 并配置 `@xml/device_data_rules`，CI 使用 `aapt2` 在打包后的 APK 上双重校验（`test_android_backup_policy.py`）。

---

## 仓库目录与文档

- `launcher/` — Flutter 客户端与 Windows 主机托盘壳子（含 `launcher/android/app/src/main/cpp/` 原生串流引擎与 `launcher/windows/` 原生 Win32 桥接）
- `pairing_worker/` — 同进程配对 Dart 模块（GPL-3.0-only）
- `server/` — 可选的 F03 实验室离线/在线激活管理服务（Go + SQLite）
- `installer/` — Windows Inno Setup 安装脚本、便携包脚本与钉住版本清单
- `.github/workflows/build.yml` — GitHub Actions CI（测试、安全审计、Windows 安装包、Android 单 APK、Release 源码归档）
- [docs/v0.4-crossdesk-evolution-plan.md](docs/v0.4-crossdesk-evolution-plan.md) — v0.4 架构路线图与 M1–M6 里程碑清单
- [docs/v0.4.0-lab-acceptance.md](docs/v0.4.0-lab-acceptance.md) — 课题组真机验收清单
- [release/THIRD-PARTY.md](release/THIRD-PARTY.md) — 第三方开源组件清单与许可合规说明

---

## 许可证：GPL-3.0-only

整个 LULU Remote 仓库（Flutter 启动器、Android 原生串流桥接、`pairing_worker/`、Windows 被控端托盘助手、Go 激活服务端）统一采用 **GPL-3.0-only** 开源许可，全文见根目录 [LICENSE](LICENSE) 与 [installer/licenses/LULU-LICENSE.txt](installer/licenses/LULU-LICENSE.txt)。

### 关于 F03 可选激活开关的透明说明
- **在线激活不能防复制**：源码公开后，任何人都可以不传 `LULU_ACTIVATION_REQUIRED=true` 自行编译无激活检查的版本，这在 GPL-3.0 下完全合法。
- F03 仅作为作者发放官方构建时的课题组管理手段（发放额度、回收密钥），自编译版与官方版在远程控制功能上**没有任何刻意差别**。
- 分发二进制时严格履行 GPL 义务，Release 同步附带完整对应源码 `LULU-Remote-Source.zip` 与第三方组件许可说明。

### 开源合规红线
- 不抄袭任何无明确开源许可或 `private: true` 的项目代码（如 LL-Remote 仅作公开资料架构对照，零代码复制）。
- 参考 CrossDesk（`kunkundi/crossdesk`，GPL-3.0-only）的交互思路并系统性修复其公开缺陷，所有新增源码均保留 `SPDX-License-Identifier: GPL-3.0-only` 许可头。
- 皎月连、VB-Cable 等专有组件**绝不随包分发**，仅在用户按需使用时提供官方引导链接。
