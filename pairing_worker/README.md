# LULU 配对组件 · GPL-3.0-only

`pairing_worker/` 包含原 GameStream 握手、加密和 Sunshine PIN API。整个 LULU 仓库现在统一 GPL-3.0-only，本模块完整许可见 `lib/COPYING`、根目录 `LICENSE`。

- **Android：编进主 APK，同进程运行。** 本模块是普通 Dart 包（`lulu_pairing_worker`），启动器用 path 依赖引用，经 `launcher/lib/services/pairing_in_process.dart` 直接调用。不再有独立配对 APK、Binder 通道、同签名校验，也不再需要装第二个应用。
- Windows 的配对组件仍是与 `lulu_remote.exe` 同目录的 `lulu_pairing_worker.exe`。两个安装器随包安装该文件，并由 Inno Setup 的卸载记录清理。便携版随 ZIP 一起分发。这只是进程边界，不再是许可边界。
- Windows 使用匿名管道，Android 直接函数调用。消息涵盖发起配对、账号验证、查看待处理请求和手动批准。主应用负责显示 PIN、更新设备状态和访问系统安全存储。账号密码、配对私钥和证书不进入命令行、日志或磁盘上的交换文件。
- 对应源码随 Release 整包提供（`LULU-Remote-Source.zip`），Windows 安装目录另有 `licenses/PAIRING-WORKER-SOURCE.zip` 收录组件源码、依赖锁文件和构建脚本。

## 本地构建与测试

用 Flutter 3.22.x 配套的 Dart 3.4 运行 `dart pub get`、`dart analyze lib bin test` 和 `dart test`。
Windows 先构建启动器，再运行仓库根目录下的 `installer/scripts/build-pairing-worker.ps1`。将 `LULU_PAIRING_TEST_EXE` 指向编译好的 EXE 后，测试会额外通过子进程重放一次配对握手。
Android 不需要额外构建步骤：`flutter build apk` 会把本包一起编进唯一的主 APK。

## Protocol origins

- What it does: the GameStream 4-phase `/pair` handshake against Sunshine,
  so LULU can show the 4-digit PIN **inside LULU** and submit it to
  Sunshine itself, instead of asking the user to open Moonlight's GUI.
- Sources (read, not copied — the implementation below is original Dart,
  written against these specifications):
  - `schlarpc/castaway` `docs/gamestream-protocol-notes.md` §3 + Appendix A
    (derived from moonlight-common-c `e41355e`, Sunshine `965c91a`,
    moonlight-qt) — https://github.com/schlarpc/castaway/blob/HEAD/docs/gamestream-protocol-notes.md
  - moonlight-common-c / moonlight-chrome pairing logic
    (`nvpairingmanager.cpp`, `identitymanager.cpp`) via the castaway notes.
  - Sunshine API docs — `POST /api/pin`
    https://docs.lizardbyte.dev/projects/sunshine/latest/md_docs_2api.html
  - Sunshine `src/nvhttp.cpp` / `src/crypto.cpp` (server side, via DeepWiki
    summaries and the castaway notes).

## Protocol summary (gen 7+, the Sunshine path)

All five calls are `GET /pair?uniqueid=<id>&uuid=<32hex>&devicename=LULU
&updateState=1&phrase=...` on plaintext HTTP, port 47989 (base port).
`uniqueid` is lowercase hex of a random u64, sent on every call; `uuid`
is 32 hex chars. Sunshine keys the in-flight session on `uniqueid`.

Key derivation: `aesKey = SHA-256(salt || PIN-as-ASCII)[..16]`,
AES-128-ECB, no padding. PIN is ASCII digits — leading zeros matter.

1. `phrase=getservercert` — send `salt` (16 random bytes, lowercase hex)
   and `clientcert` (hex of the client PEM text, lowercase). Sunshine
   **parks this response until a PIN is submitted** (via `/api/pin`),
   so phase 1 must have **no timeout**. Response: `<plaincert>` =
   uppercase hex of the server PEM text.
2. `clientchallenge` — send `ECB(randomChallenge[16])` (32 hex chars).
   Response: `ECB(SHA-256(ourChallenge || serverCertSig || serverSecret)
   || serverChallenge)` — 48 bytes, 96 hex chars.
3. `serverchallengeresp` — send
   `ECB(SHA-256(serverChallenge || clientCertSig || clientSecret))`.
   Response: `pairingsecret` = `serverSecret[16] || RSA-sign(serverSecret)`
   (272 bytes). Client checks here, in order: the RSA signature over the
   server secret (MITM check, against the phase-1 server cert), then the
   PIN hash (wrong PIN if it mismatches).
4. `clientpairingsecret` — send
   `clientSecret[16] || RSA-sign(clientSecret)` (272 bytes). Success is
   `<paired>1</paired>` — note phase 4 returns HTTP 200 with
   `<paired>0</paired>` on refusal, so the status code alone lies.
5. `phrase=pairchallenge` — over **mutual TLS** (port from
   `/serverinfo`'s `HttpsPort`, 47984 by default), first request with the
   new client cert against the pinned server cert. If this fails for any
   reason, the pairing must be discarded.

"Certificate signature" = the raw 256-byte X.509 `signatureValue`
BIT STRING contents (the last element of the DER), not a digest of the
certificate. Getting this wrong completes every phase and fails only
at the end.

## Flow in LULU (why the order matters)

Phase 1 is started **first**, in the background, because Sunshine holds
it open until the PIN arrives. Only then does LULU submit the PIN via
`POST https://<host>:47990/api/pin` (Basic auth, Sunshine admin
credentials entered once, stored only in the OS secure store). Submitting
the PIN before starting phase 1 finds no pending session — `pin()` acts
on the first session in Sunshine's map, not on a lookup by uniqueid.

## What is NOT verified

- This module has never run against a real Sunshine binary. Run
  `flutter test` first (golden vectors from Sunshine's own
  `tests/unit/test_http_pairing.cpp`: salt
  `ff5dc6eda99339a8a0793e216c4257c4`, pin `5338`), then pair on a LAN.
- The hand-written DER builder/parser in `client_identity.dart` /
  `gamestream_crypto.dart` is the #1 risk. Fallback: swap only
  `client_identity.dart` for the `basic_utils` package
  (`X509Utils.generateSelfSignedCertificate`).
- The Android Game Intent with LULU's own cert is a separate,
  unverified prototype (see `MainActivity.kt` and `BUILD.md`).
