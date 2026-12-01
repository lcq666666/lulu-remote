# 更新日志

日期按北京时间记录。`v0.1.0` 使用 Git 标签日期，其余使用 GitHub Release 发布日期。

- **v0.4.0-rc.2（2026-12-01）** — **Android 真·零外部依赖单 APK（内嵌 Tailscale / Headscale 组网内核）**：
  - 修复真机实测发现的「连接设置」v0.3 遗留检测误报，改为直接检测内置 Moonlight 串流引擎与内置组网内核，彻底移除 Google Play 商店强依赖；
  - CI 内直接将 BSD-3-Clause 开源 `tailscale/tailscale-android`（`libtailscale`）通过 `gomobile bind` 编译打入唯一 APK，新增按应用分流 `LuluMeshVpnService`（仅接管强哥远程自身跨网连接，不影响手机其他软件）、Android Keystore AES-256-GCM 加密状态存储、`BuiltInMeshCard`（支持 Tailscale 浏览器登录、课题组 AuthKey 一键免登录入网、自建 Headscale 服务器地址及同组网电脑一键导入）。
- **v0.4.0-rc.1（2026-12-01）** — 架构与全场景体验大升级（GPL-3.0-only）：
  - **Android 真·单 APK 内置串流引擎**：内置 `moonlight-common-c` + `mbedTLS 3.6.2` + `libopus 1.5.2` + `MediaCodec` 零拷贝硬解 + `AudioTrack` 低延迟音频，移除外部 Moonlight 与独立配对伴侣依赖；系统性修复 CrossDesk 13 项移动端输入/滚轮/蓝牙键盘/触控/悬浮球缺陷。
  - **Windows / Android 统一同进程配对 + 视觉重构**：移除独立 `lulu_pairing_worker.exe`；16:9 视觉设备卡片、分组筛选芯片、可选本地预览缩略图、浅蓝灰通透与平衡深色主题。
  - **UU 级串流与外设体验**：4 档清晰度预设（720p/1080p/1440p/4K）+ 自定义码率/帧率/编码器会话内热切；四网（局域网/Tailscale/ZeroTier/皎月连）多候选地址最低 RTT 自动择优；观看模式（Watch-Only）；16 组跨端自定义组合键；蓝牙/USB Xbox/PS/Switch 手柄直通。
  - **TCP 47995 私网伴侣控制面升级**：自适应分辨率与多显示器切换（断开自动还原 + VDD 识别）、防窥隐私屏双向联动、受控双向剪贴板（默认关闭、128 KiB 上限）、主机 CPU/RAM/GPU 硬件遥测、远程 `Ctrl+Alt+Del`（SAS）、WOL 有线 MAC 自动采集与开机自动连入、按设备硬件加密保存锁屏密码单次防锁号自动解锁 + 断开立即锁屏闭环。
  - **双向文件浏览、麦克风直连与 Windows 悬浮协作胶囊条**：升级 `RemoteFsServer` 双栏目录浏览/下载/上传/新建目录与任务队列；Android `AudioRecord` + 内置 `libopus` 编码的麦克风直连（配主机 VB-Cable 检测引导）；Windows 串流顶部居中不抢焦点悬浮协作胶囊条。
  - **安全与合规审计**：新增 `security_hygiene_test.dart` 自动校验零明文密钥、默认关闭开关、私网 IPv4 边界与 Android 禁止备份策略，补齐第三方源码许可声明与课题组真机验收清单。
- **v0.3.0-beta.1（2026-11-28）** — Windows 从设备卡直接连接、准备 Moonlight 和首次配对，补充不可达原因。包含 F01 本机隐私屏预览和 F02 断开锁屏测试功能。
- **v0.2.1（2026-11-27）** — 重做 Windows 和 Android 界面，加入深浅主题、四格 PIN 和连接诊断。
- **v0.2.0（2026-11-27）** — 自动刷新主机状态，Windows 串流复用当前用户的 Moonlight 配对记录。
- **v0.1.6（2026-11-27）** — 修复配对签名的 SHA-256 校验。
- **v0.1.5（2026-11-27）** — 修复 Sunshine 连接，刷新 Windows 主机就绪状态。
- **v0.1.4（2026-11-27）** — 新增 Windows 托盘配对提醒。
- **v0.1.3（2026-11-27）** — 新增逐步连接诊断。
- **v0.1.2（2026-11-27）** — 修复局域网地址和 PIN 配对。
- **v0.1.1（2026-11-26）** — 发布 Windows 通用安装器和便携包。
- **v0.1.0（2026-11-26）** — 统一 Windows 安装流程并简化远程桌面界面。
