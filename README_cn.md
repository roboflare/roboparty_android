<div align="center">
<a name="readme-top"></a>

# roboparty_android

**面向 RoboParty ROBOTO ORIGIN 机器人的 Kotlin Android 客户端。**

[English](./README.md) · [简体中文](./README_cn.md)

[![][release-shield]][release-link] [![][language-shield]][language-link] [![][license-shield]][license-link] [![][lastcommit-shield]][lastcommit-link]
<br/>
</div>

<details>
<summary><kbd>Table of contents</kbd></summary>

#### TOC

**Get started**

- [✨ 特性](#-特性)
- [🎬 交互演示](#-交互演示)
- [🏗️ 架构](#️-架构)
- [🧩 模块](#-模块)
- [🚀 快速开始](#-快速开始)

**App & build**

- [📱 配对流程](#-配对流程)
- [🕹 控制界面](#-控制界面)
- [🧰 构建与测试](#-构建与测试)
- [🧪 端到端测试](#-端到端测试)
- [🔨 开发](#-开发)

**Runtime & protocol**

- [🐋 会话运行时](#-会话运行时)
- [🌐 WebSocket 传输](#-websocket-传输)
- [🧠 遥测与 UI 状态](#-遥测与-ui-状态)
- [♻️ 所有权恢复](#️-所有权恢复)
- [🔌 JSON 契约](#-json-契约)

**Distribution & governance**

- [📦 AAR 客户端](#-aar-客户端)
- [🔏 信任存储安全](#-信任存储安全)
- [🛡️ 治理执行](#️-治理执行)
- [📚 文档](#-文档)
- [📝 许可证](#-许可证)
- [🤝 工程约定](#-工程约定)

</details>

## ✨ 特性

`roboparty_android` 为操作者提供与 `roboparty_cli` 一致的控制形状——配对、鉴权、获取租约、发送带帧输入、观察遥测、释放——并通过原生 Android 界面呈现：

- 📱 **原生 Kotlin 客户端** — 全新 Kotlin 实现，使用 Jetpack Compose、协程与 `StateFlow`；Android 模块使用 AGP 9 内置 Kotlin。
- 🔏 **Fail-closed 安全** — 配对 URI 签名验证、TLS SPKI pin、Keystore 中的 P-256 App 密钥、challenge-response 鉴权，且不允许明文控制。
- 🎮 **租约控制** — 租约 TTL 与输入新鲜度取自服务端 `lease` 帧（默认 `3000ms` / `500ms`）；心跳间隔由 TTL 推导，输入循环由新鲜度窗口推导。
- 🕹 **完整 JSON 控制面** — 虚拟摇杆、`move` 方向指令、LT/RT 偏航、方向键、A/B/X/Y/LB/RB、`X → A → B` 使能序列、软件停止与清除。
- 🧠 **实时遥测** — `RobotSession` 保留每类最新一帧，并维护每类 300 帧的有界历史；UI 以约 10Hz 渲染，且可把历史导出为 JSON Lines。
- 🧭 **本地租约状态** — 阶段、租约状态、TTL 与输入超时都会展示，对应 `roboparty_cli lease status`。
- 📦 **可复用 AAR** — `:roboparty-client` 封装配对、传输、协议与会话生命周期；每次发布都附带 AAR 与 SHA-256 清单。
- 🧪 **协议测试** — 单测覆盖 JSON 帧、轴/按钮映射、错误映射、配对 URI 解析、会话流程和遥测格式化。

> **兼容边界：** 仅支持 WiFi/WSS。Bluetooth Classic/BLE、旧 `AT+*`、UDP 与 CAN 手柄路径均不实现；rp_server v2 默认也禁用这些通道。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🎬 交互演示

一屏走完整个操作流程：粘贴配对 URI、通过 WSS 连接、获取租约、用摇杆与扳机操控、按下手柄按钮、观察实时遥测，最后确认软件停止并释放控制。

![roboparty_android 交互演示](./interactive.gif)

画面按真实 Compose 界面绘制——配对页、会话状态卡、摇杆、LT/RT 滑杆、方向键与按钮网格、遥测卡以及急停确认对话框，右侧同步显示 WSS 会话状态与帧日志。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🏗️ 架构

这是权威 `roboparty_rp_server` v2 契约之上的薄原生客户端：Compose 负责状态呈现，`RobotClient` 负责配对与凭据，`RobotSession` 负责租约生命周期，`protocol` + `OkHttpWssTransport` 负责分帧。

### 技术栈

![roboparty_android 架构](./arch_cn.png)

图中展示了客户端分层：Compose UI、`MainViewModel`、`RobotClient`、可复用 AAR 与纯 Kotlin 协议模块，再到 WSS 传输与 rp_server。Android 库是唯一与机器人通信的组件；UI 代码不构造原始帧，也不直接处理 TLS token。

### 数据流

![roboparty_android 数据流](./dataflow_cn.png)

控制帧依次经过 pin 校验、WSS 连接、challenge-response 或 Bearer 鉴权、租约获取、20Hz 控制刷新、遥测摄入与显式释放。`RobotSession` 是所有权、新鲜度与连接状态的唯一事实来源。

该流程是 fail-closed 的：身份 pin 校验先于 WSS 连接，每一帧控制都需要有效租约和新鲜输入；重连不会自动恢复控制。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🧩 模块

| 模块 | 职责 |
|---|---|
| **`:protocol`** | 纯 Kotlin JVM 模块：JSON 包构造器、轴/按钮映射、身份/鉴权/遥测模型、错误类型与配对载荷规范化。 |
| **`:roboparty-client`** | `client/` 下的 Android library/AAR：配对、Keystore P-256 密钥、TLS pinning、OkHttp WSS 传输与 `RobotSession` 状态机。 |
| **`:app`** | Jetpack Compose 应用：配对页、控制页、摇杆、遥测面板、Hilt 接线与生命周期释放。 |

> **所有权边界：** 租约 TTL 为 `3000ms`，输入新鲜度为 `500ms`。1s heartbeat 只续租约，不会让过期的摇杆输入继续生效。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🚀 快速开始

```bash
# 1. 在机器人上生成 v2 配对码与 URI
rp-server-pair code

# 2. 构建并安装应用（需要 Android SDK Platform 37.2）
./gradlew :app:assembleDebug
./gradlew :app:installDebug

# 3. 在应用中粘贴 roboparty://pair?data=...，填写主机与端口
#    默认端口为 9000

# 4. 连接、获取控制、使能、移动，然后释放
#    使用界面上的 Control / Acquire / Enable / Joystick / Release 按钮
```

> 远程机器人必须通过操作者生成的 URI 配对；应用不能自我批准配对。服务 token 只用于本地开发。
>
> Token 只通过 header 发送，绝不出现在 URL、日志或文档示例中。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 📱 配对流程

| 步骤 | 行为 |
|---|---|
| `rp-server-pair code` | 操作者在机器人上生成 6 位配对码和带签名的 `roboparty://pair?data=...` URI。 |
| 粘贴 URI | `PairingUriParser` 解码 base64url JSON，校验版本、有效期、TLS pin 与设备 SPKI pin。 |
| 校验身份 | `PairingRepository` 在 pinned TLS 连接上获取 `GET /identity`，用 Ed25519 设备公钥验证规范 JSON 配对载荷签名。 |
| 注册 App 密钥 | Android Keystore 生成 P-256 密钥，`POST /pair/register` 发送 `{code, appPublicKey, deviceName}`。 |
| 持久化 | TLS pin、App key id 和机器人身份写入 DataStore；鉴权 token 用 Keystore 支持的 AES 密钥加密。 |

> rp_server v2 默认启用 `pairing.single_owner`：新的配对成功会撤销旧的用户 App 密钥。应用会在 `PairedRobot.replaced` 中报告被替换的密钥。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🕹 控制界面

| 界面控件 | 线上行为 |
|---|---|
| **Connect** | 打开 `wss://<host>:9000/ws-json` 并完成鉴权；拒绝 `protocolVersion < 2`。 |
| **Acquire control** | 发送 `{"type":"lease.acquire"}`，且只接受 `acquired` 回执；`released`/`expired` 帧绝不会被当作授权。 |
| **Joystick** | 写 `left_stick_x/y` 并清零右摇杆；右摇杆居中时 rp_server 会镜像到 `AXIS_RX/RY`。 |
| **方向指令** | 对齐 CLI `move` 语义：写 `right_stick_x/y`（前进为 `-y`，右移为 `+x`）并清零摇杆轴，之后保持直到改变或停止。 |
| **LT / RT** | 发送 `[-1, 0]` 范围的模拟偏航轴，网关也接受按钮位。 |
| **方向键 / 按钮** | 发送 `dpad_*` 与 `btn_*` 布尔值；不暴露 JSON 不支持的按钮。 |
| **Enable X-A-B** | 依次按下 X、A、B 各 100ms，间隔 150ms，与 CLI 一致。 |
| **Emergency stop** | 发送带 `request_id` 的 `stop {status:"request"}` 并等待 `stopped/failed`。 |
| **Clear stop** | 发送 `stop {status:"clear"}`；之后需重新获取控制。 |
| **Release** | 先发中立帧与 `lease.release`，再最多等待 2s 回执，确保该回执不会被后续 acquire 误认。 |
| **导出遥测** | 把缓存历史序列化为 JSON Lines 并以文本方式分享。 |

> 急停弹窗明确说明回执只确认**软件停止**，不代表电机断电或物理急停。方向键与摇杆互斥：两者不会同时驱动机器人。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🧰 构建与测试

前置条件：JDK 17+（CI 使用 21，字节码目标为 17）、来自预览通道的 Android SDK Platform `platforms;android-37.2`、Build Tools `37.0.0`，并配置 `ANDROID_HOME` / `ANDROID_SDK_ROOT`。

```bash
sdkmanager --channel=3 "platform-tools" "platforms;android-37.2" "build-tools;37.0.0"
```

```bash
# 1. 协议层单测
./gradlew :protocol:test

# 2. 客户端与应用单测
./gradlew :roboparty-client:testDebugUnitTest :app:testDebugUnitTest

# 3. 针对进程内 mock rp_server 的端到端测试
./gradlew :roboparty-client:e2eTest

# 4. JaCoCo 报告与覆盖率校验（已并入 check）
./gradlew :protocol:jacocoTestReport :roboparty-client:jacocoTestReport :app:jacocoTestReport
./gradlew :protocol:jacocoTestCoverageVerification :roboparty-client:jacocoTestCoverageVerification :app:jacocoTestCoverageVerification

# 5. 可复用 AAR
./gradlew :roboparty-client:assembleRelease

# 6. Debug APK
./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

覆盖率校验会让构建失败。`:protocol` 强制 100% 指令覆盖（规则未显式指定 counter，JaCoCo 默认按指令统计）。`:roboparty-client` 对 `client/build.gradle.kts` 里 **`include` 白名单**内的类强制行/方法/类 100%，即所有 JVM 单测可达的类。`:app` 采取相反策略：先 `include("**/*.class")`，再减去 `app/build.gradle.kts` 里的 **`exclude` 排除名单**。

| 模块 | 门禁定义方式 | 排除（需真机/模拟器） |
|---|---|---|
| `:roboparty-client` | `include` 白名单：`PairingUriParser`、`ParsedPairing`、`ChallengeAuth`、`RobotConnectionConfig`、`PairedRobot`、`TlsPinTrust`、`PinnedTrustManager`、`PairingRepository`、`RobotClient`、`RobotSession`、`OkHttpWssTransport`、`TokenCipher`（另排除 `RobotSessionApi*` 与 `*DefaultImpls*`） | `SecureTokenStore`、`RobotPreferences`、`AndroidAppKeyProvider`，以及把它们接起来的 `RobotClient(context)` 工厂 |
| `:app` | `include("**/*.class")` 减去 `exclude` 名单：所有 Compose 界面与组件、`ui/theme`、`di`、`MainActivity`、Hilt 生成类均被剔除 | — |

类的准确清单与当前行/方法/类数量以构建脚本和 `build/reports/jacoco/` 为准，不要照抄本文。新增可 JVM 测试的客户端类必须加入 `include` 白名单，新增 Compose 文件必须加入 `exclude` 排除名单，否则门禁范围会悄悄变化。

被排除的适配层需要真机/模拟器：`SecureTokenStore` 与 `RobotPreferences` 有 instrumentation 测试，`AndroidAppKeyProvider` 目前没有自动化覆盖：

```bash
./gradlew :roboparty-client:connectedDebugAndroidTest :app:connectedDebugAndroidTest
```

Gradle Wrapper 固定为 Gradle 9.6.0，并带 `distributionSha256Sum`。Android 模块依赖 AGP 9 内置 Kotlin；不要重新添加旧版 `org.jetbrains.kotlin.android` 插件。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🧪 端到端测试

`:roboparty-client:e2eTest` 会在测试 JVM 内启动一个进程内 mock rp_server：使用自签证书并固定 SPKI pin 的 HTTPS 配对端点，以及 JSON `/ws-json` 通道。套件共 10 个 `@Test` 方法，驱动真实的客户端链路：

1. 通过固定 pin 的 TLS 完成配对：解析签名的 `roboparty://pair` URI、请求 `/identity`、验证 Ed25519 签名，并通过 `/pair/register` 注册 P-256 App 公钥；
2. 跑完一次完整会话：challenge-response 鉴权（服务端验证 ECDSA 签名）、获取租约、发送控制帧与心跳、接收遥测、在他人持有租约时收到 `CONTROL_BUSY` error 帧（会话必须保持可重试），并确认软件停止；
3. 释放回执永远不能当作获取租约的凭证（`released` 只应答释放）；
4. 使用 bearer token 连接时跳过 challenge 握手；
5. 重新获取控制前必须先 `clearStop()`，且线上确实出现 `stop{status:"clear"}` 帧；
6. 遥测历史按时间戳有序，`move(FORWARD)` 落到右摇杆并清空左摇杆轴；
7. 心跳与控制循环的节奏由服务端下发的 `ttl_ms` 和 `input_timeout_ms` 决定；
8. 服务端无关闭握手直接断链时，会话进入 `ERROR` 且 `leased = false`；
9. 未注册的 App key 会被以 `AUTH_FAILED` 拒绝；
10. 拒绝证书与 pin 不匹配、以及签发给其他机器人的配对载荷。

> 这些用例背后的服务端是 `MockRobotServer`——测试代码手写的 `MockWebServer` + 自签证书 + JSON 帧，并非 `roboparty_rp_server` 的录制。用例全绿只证明客户端行为符合断言，**不证明真实服务端契约**；契约（URI 载荷形状、被签字节、租约/错误帧）必须对照 rp_server 本身核对。

整个套件是纯 JVM 测试——不需要模拟器、真机，除回环外不访问网络。用例标记为 `e2e`，默认 `testDebugUnitTest` 会排除，并已接入 `check`。e2e 的执行数据**不进入** JaCoCo 门禁：门禁只读取 `testDebugUnitTest.exec`。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🔨 开发

- `gradle/libs.versions.toml` 是 AGP、Kotlin、Compose、OkHttp、协程与测试版本的唯一来源。
- `protocol` 不依赖 Android；保持帧构造器纯净且可单测。
- `robot-client` 负责全部网络、凭据与生命周期行为；Compose 代码只消费 `StateFlow`。
- 协议变更加测到 `protocol/src/test/`，会话变更加测到 `client/src/test/`。
- 不要重新引入蓝牙权限、旧 AT 帧或明文传输路径。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🐋 会话运行时

`RobotSession` 在整个控制会话中持有一个 WebSocket。它通过 `StateFlow` 暴露 `state`、`telemetry`、`telemetryHistory` 与 `lastError`，并运行三个协作任务：

| 任务 | 间隔 | 职责 |
|---|---|---|
| inbound | 事件驱动 | 解码服务端事件、更新状态/遥测并唤醒响应等待者。 |
| heartbeat | `ttl / 3`（默认 3000ms 时为 1s） | 续期服务端通告的租约 TTL。 |
| input refresh | `input_timeout / 10`（默认 500ms 时为 20Hz） | 发送最新 `ControlInput` 帧；释放时发送中立帧。 |

响应等待会把不匹配的消息重新入队，因此高频遥测不会破坏 `auth_result`、`challenge`、`lease` 或 `stop` 的关联。多个请求可同时挂起：急停不再与租约获取相互覆盖。`lease` 回执只有状态为 `acquired` 时才被当作授权。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🌐 WebSocket 传输

| 端点 | 帧 | 状态 | 说明 |
|---|---|---|---|
| `/ws-json` | 文本 JSON | 已实现 | 本版本默认且唯一的 Android 传输。 |
| `/ws` | 二进制 `Envelope` | 暂缓 | 需要共享 `.proto` IDL 与子协议 `roboparty.v2.proto`。 |

仅在提供 token 时，`OkHttpWssTransport` 才添加 `Authorization: Bearer ...`。未提供时，`RobotSession` 使用已注册的 App key 执行 `auth_request → challenge → challenge_response → auth_result`。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🧠 遥测与 UI 状态

`RobotSession` 在单个 `TelemetrySnapshot` 中保留最新的 `battery`、`imu` 与 `motors` 帧，并把每一帧追加到有界历史（每类 300 帧）。`MainViewModel` 用时间戳门控把渲染限制为每 100ms 最多一次，因此 50Hz 的 IMU/电池推送不会造成每秒 50 次重组。缓存的历史可从控制页导出为 JSON Lines。

| Flow | 消费者 |
|---|---|
| `state` | 状态卡片、租约按钮与错误提示。 |
| `telemetry` | `TelemetryPanel` 的电量/IMU/电机摘要。 |
| `telemetryHistory` | 导出动作与帧计数。 |
| `lastError` | 错误提示与停止诊断。 |

客户端不持久化任何服务端状态。rp_server 持有策略、状态与租约仲裁；应用只持有实时会话状态。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## ♻️ 所有权恢复

租约丢失或停止锁存不会被静默修复：

- `CONTROL_BUSY` → 其他控制器持有机器人；应用不会抢租约。
- `CONTROL_STOPPED` → 先清除软件停止锁存，再重新获取控制。
- 断连或切后台 → 输入循环与心跳停止，尽可能发送中立帧并释放租约。
- 重连 → 不会自动恢复控制；用户必须重新 acquire。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🔌 JSON 契约

Android 客户端逐字段对齐 `json_gateway.py` 与 `roboparty_cli/protocol.py`。

| Type | 方向 | 字段 |
|---|---|---|
| `auth_request` | client → server | `device_id` |
| `challenge` | server → client | `challenge_code`, `timestamp` |
| `challenge_response` | client → server | `device_id`, `signature` |
| `auth_result` | server → client | `ok`, `token`, `expires_at`, `protocol_version`, `features` |
| `lease.acquire` / `lease.release` | client → server | 可选 `token` |
| `heartbeat` | client → server | 可选 `token` |
| `control` | client → server | `timestamp`, `sequence`, 摇杆、扳机与按钮布尔值 |
| `stop` | client → server | `status`, `request_id` |
| `lease` / `stop` / `error` / 遥测 | server → client | 状态、回执或传感器载荷 |

> JSON 模式只暴露 `json_gateway.py` 支持的按钮：`btn_a/b/x/y/lb/rb/lt/rt` 与 `dpad_up/down/left/right` —— 与 `roboparty_cli` 在 `/ws-json` 上接受的 12 个按钮一致。
>
> CLI 的其余命令面只存在于 protobuf `/ws` 传输，本客户端未实现：`policy start/stop`、`reset`（admin 权限）、`skill_action`，以及额外的 `ls`/`rs`/`start`/`select`/`mode` 按钮（`roboparty_cli` 在 JSON 路径上同样会为它们抛出 `ProtoDependencyError`）。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 📦 AAR 客户端

`:roboparty-client` 是可复用的原生客户端产物。

```bash
./gradlew :roboparty-client:assembleRelease
# 输出：client/build/outputs/aar/roboparty-client-release.aar
```

AAR 暴露 `RobotClient`、`RobotSession`、`RobotConnectionConfig`、`PairedRobot`、`TelemetrySnapshot`、`TelemetryFrame` 以及协议模型。`RobotClient(context)` 提供 DataStore/Keystore/OkHttp 接线；也可用四参数构造函数自行注入 `PairingStore`、`TokenStore`、`AppKeyProvider` 与 transport 工厂。示例 `:app` 模块演示 Hilt 接线与 Compose 集成。

每次发布都会把 AAR 以 `roboparty-client-<version>.aar` 与 APK 一并发布，并附带 `SHA256SUMS.txt`，使用方无需自行构建即可下载。

### 破坏性变更

AAR 没有 Maven 坐标、没有 consumer ProGuard 规则，也不做混淆；使用方从 Release 资产取 `.aar`，升级时必须逐条核对下表：

| 版本 | 变更 |
|---|---|
| 0.2.0 | `RobotClient` 主构造改为四参数 `(PairingStore, TokenStore, AppKeyProvider, transportFactory)`，`RobotClient(context)` 变成顶层工厂函数——源码兼容、二进制不兼容。`RobotSessionApi` 新增 `telemetryHistory` 与 `move(direction, speed)`，第三方实现必须同步更新。 |
| 0.5.0 | `PairingPayload.expiresAt` 改为 `Double`（rp_server 签发的是 float 秒）。`PairingUriParser.parse` 返回 `ParsedPairing(payload, signedJson)`，不再是裸 payload。`PairingRepository.verifyPairingSignature` 增加第三个参数 `signedJson`，按该字节原文验签，绝不使用重新序列化的载荷。 |

`FakeAppKeyProvider` 位于 `src/main`，因此会随 AAR 一起发布。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🔏 信任存储安全

- **Android Keystore** — P-256 App 签名密钥与 AES-GCM session token 包装密钥不可导出。
- **TLS pin** — 配对 URI 中的 `tlsSpkiSha256` 是权威值，由 `X509TrustManager` 在 TLS 握手阶段校验；不匹配会直接中止连接，不会产生任何控制帧。
- **设备签名** — 配对载荷使用机器人 Ed25519 公钥和按 key 排序的规范 JSON 字节验证。
- **Token** — 只放 header；绝不进入 URL、日志或 DataStore 明文。
- **主机名校验** — 永不关闭；没有 trust-all 回退，也不保留可能与握手结果不一致的二次 pin 校验。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🛡️ 治理执行

每一帧控制都必须越过同一个所有权边界：`RobotSession` 必须持有租约且输入必须新鲜。

| 设置 | 默认值 | 含义 |
|---|---|---|
| transport | `/ws-json` | 二进制 `/ws` 有意暂缓。 |
| TLS | 必需 | 远程明文控制永不被接受。 |
| 租约 TTL | `3000ms`（服务端默认） | 取自 `lease` 帧；heartbeat 按 `ttl / 3` 续期。 |
| 输入新鲜度 | `500ms`（服务端默认） | 取自 `input_timeout_ms`；控制帧按 `input_timeout / 10` 发送。 |
| 停止 | 软件回执 | 报告 `stopped/failed/cleared`，不宣称物理状态。 |

### `lease/safety enforcement`

`CONTROL_BUSY`、`CONTROL_STOPPED`、鉴权失败与协议版本失败都会映射为类型化异常，并转为用户可读提示。应用不会绕过它们。可恢复的错误码——`CONTROL_BUSY`、`LEASE_BUSY`、`LEASE_REQUIRED`、`CONTROL_STOPPED`、`STOP_FAILED`——不会报废会话：抢占失败会把相位回滚到 `IDLE` 以便重试；`ERROR` 只保留给传输、鉴权与协议版本层面的故障。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 📚 文档

| 文档 | 用途 |
|---|---|
| [`README.md`](./README.md) | 英文版页面。 |
| [`README_cn.md`](./README_cn.md) | 简体中文镜像。 |
| [`gradle/libs.versions.toml`](./gradle/libs.versions.toml) | 固定的构建工具链与依赖。 |
| [`roboparty_cli`](https://github.com/roboflare/roboparty_cli) | CLI 行为与协议参考。 |
| [`roboparty_rp_server`](https://gitee.com/bangeek/roboparty_rp_server) | 权威协议与服务端契约。 |
| [`roboparty_example`](https://gitee.com/bangeek/roboparty_example) | 板端 SDK 脚本与旧版 UI 参考。 |

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 📝 许可证

MIT。参见 [LICENSE](./LICENSE)。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🤝 工程约定

- `protocol/` 是 Android 帧形状的唯一真源；不要把消息构造逻辑复制到 UI 代码。
- 协议字段必须遵循 `roboparty.v1` 与 `json_gateway.py`；不为旧 `AT+*` 添加兼容 shim。
- 新增消息、租约状态迁移或鉴权步骤必须有单测。
- 安全默认值是 fail-closed：不 trust-all、不在 URL 放 token、不隐式接管租约、不引入蓝牙传输。

<div align="right">

[![][back-to-top]](#readme-top)

</div>

---

<div align="center">

Copyright © 2026 [roboflare][org]. <br/>
本项目使用 [MIT](./LICENSE) 许可证。

</div>

<!-- LINK GROUP -->

[org]: https://github.com/roboflare
[release-shield]: https://img.shields.io/github/v/release/roboflare/roboparty_android?style=flat-square&labelColor=black&color=555
[release-link]: https://github.com/roboflare/roboparty_android/releases
[language-shield]: https://img.shields.io/badge/language-Kotlin-555?style=flat-square&labelColor=black
[language-link]: https://kotlinlang.org/
[license-shield]: https://img.shields.io/github/license/roboflare/roboparty_android?style=flat-square&labelColor=black&color=555
[license-link]: ./LICENSE
[lastcommit-shield]: https://img.shields.io/github/last-commit/roboflare/roboparty_android?style=flat-square&labelColor=black&color=555
[lastcommit-link]: https://github.com/roboflare/roboparty_android/commits/main
[back-to-top]: https://img.shields.io/badge/-BACK_TO_TOP-151515?style=flat-square
