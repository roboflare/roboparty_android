<div align="center">
<a name="readme-top"></a>

# roboparty_android

**A Kotlin Android client for RoboParty ROBOTO ORIGIN robots.**

[English](./README.md) · [简体中文](./README_cn.md)

[![][release-shield]][release-link] [![][language-shield]][language-link] [![][license-shield]][license-link] [![][lastcommit-shield]][lastcommit-link]
<br/>
</div>

<details>
<summary><kbd>Table of contents</kbd></summary>

#### TOC

**Get started**

- [✨ Features](#-features)
- [🎬 Interactive demo](#-interactive-demo)
- [🏗️ Architecture](#️-architecture)
- [🧩 Modules](#-modules)
- [🚀 Quick start](#-quick-start)

**App & build**

- [📱 Pairing flow](#-pairing-flow)
- [🕹 Control surface](#-control-surface)
- [🧰 Build and test](#-build-and-test)
- [🧪 End-to-end tests](#-end-to-end-tests)
- [🔨 Development](#-development)

**Runtime & protocol**

- [🐋 Session runtime](#-session-runtime)
- [🌐 WebSocket transport](#-websocket-transport)
- [🧠 Telemetry & UI state](#-telemetry--ui-state)
- [♻️ Ownership recovery](#️-ownership-recovery)
- [🔌 JSON contract](#-json-contract)

**Distribution & governance**

- [📦 AAR client](#-aar-client)
- [🔏 Trust store security](#-trust-store-security)
- [🛡️ Governed execution](#️-governed-execution)
- [📚 Documentation](#-documentation)
- [📝 License](#-license)
- [🤝 Engineering conventions](#-engineering-conventions)

</details>

## ✨ Features

`roboparty_android` gives every operator the same control shape as `roboparty_cli` — pair, authenticate, acquire a lease, send framed input, observe telemetry, then release — through a native Android UI:

- 📱 **Native Kotlin client** — greenfield Kotlin implementation with Jetpack Compose, coroutines and `StateFlow`; AGP 9 built-in Kotlin is used for Android modules.
- 🔏 **Fail-closed security** — pairing URI signature verification, TLS SPKI pinning, Keystore-backed P-256 app keys, challenge-response auth, and no plaintext control.
- 🎮 **Leased control** — the lease TTL and input freshness come from the server's `lease` frame (`3000ms` / `500ms` by default); the heartbeat interval is derived from the TTL and the input loop from the freshness window.
- 🕹 **Complete control surface** — virtual joystick, `move` direction commands, LT/RT yaw, D-pad, A/B/X/Y/LB/RB, `X → A → B` enable sequence, software stop and clear; protobuf mode adds `LS/RS/START/SELECT/MODE`, policy start/stop, reset and `skill_action`.
- 🔀 **JSON + protobuf transports** — choose `/ws-json` (text JSON, default) or `/ws` (binary `roboparty.v1.Envelope`, subprotocol `roboparty.v2.proto`) on the pairing screen.
- 🧠 **Live telemetry** — `RobotSession` keeps the latest battery/IMU/motor frame plus a bounded 300-frame history per type; the UI renders at ~10Hz and can export the history as JSON Lines.
- 🧭 **Local lease status** — phase, lease status, TTL and input timeout are surfaced in the UI, matching `roboparty_cli lease status`.
- 📦 **Reusable Maven library** — `io.github.roboflare:roboparty-client:<version>` publishes an AAR with POM and consumer ProGuard rules; `:protocol` is published as its versioned transitive jar.
- 🧪 **Protocol tests** — unit tests cover JSON framing, vendored `roboparty.v1` protobuf codecs, axis/button mapping, error mapping, pairing URI parsing, session flows and telemetry formatting.

> **Compatibility boundary:** WiFi/WSS only. Bluetooth Classic/BLE, legacy `AT+*`, UDP and CAN gamepad paths are intentionally not implemented, and rp_server v2 disables them by default.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🎬 Interactive demo

One screen runs the whole operator flow: paste the pairing URI, connect over WSS, acquire the lease, drive with the joystick and triggers, press the pad buttons, watch live telemetry, then confirm a software stop and release.

![roboparty_android interactive mode demo](./interactive.gif)

The frames follow the real Compose screens — the pair screen, the session status card, the joystick, the LT/RT sliders, the D-pad and button grid, the telemetry card and the emergency-stop dialog — next to the WSS session state and frame log.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🏗️ Architecture

A thin native client over the authoritative `roboparty_rp_server` v2 contract. Compose renders state, `RobotClient` owns pairing and credentials, `RobotSession` owns lease lifecycle, and `protocol` + `OkHttpWssTransport` own framing.

### Tech stack

![roboparty_android architecture](./arch.png)

The diagram shows the layered client: Compose UI, `MainViewModel`, `RobotClient`, the reusable AAR and pure-Kotlin protocol module, then the WSS transport and rp_server. The Android library is the only component that talks to the robot; UI code never constructs raw frames or handles TLS tokens directly.

### Data flow

![roboparty_android data flow](./dataflow.png)

A control frame flows through pin verification, WSS connection, challenge-response or Bearer auth, lease acquisition, 20Hz control refresh, telemetry ingestion and explicit release. `RobotSession` is the single source of truth for ownership, freshness and connection state.

The flow is fail-closed: identity pin verification precedes WSS connection, every control frame requires an active lease plus fresh input, and reconnecting never resumes control automatically.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🧩 Modules

| Module | What it is |
|---|---|
| **`:protocol`** | Pure Kotlin JVM module: JSON packet builders, vendored `roboparty.v1` protobuf schemas and Wire-generated codecs, axis/button mapping, identity/auth/telemetry models, error types and pairing payload canonicalization. |
| **`:roboparty-client`** | Android library/AAR in `client/`: pairing, Keystore P-256 keys, TLS pinning, OkHttp JSON/protobuf WSS transports and the `RobotSession` state machine. |
| **`:app`** | Jetpack Compose application: pairing screen, control screen, joystick, telemetry panel, Hilt wiring and lifecycle release. |

> **Ownership boundary:** lease TTL is `3000ms` and input freshness is `500ms`. The 1s heartbeat renews ownership only; it never keeps stale joystick input alive.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🚀 Quick start

```bash
# 1. on the robot: create a v2 pairing code and URI
rp-server-pair code

# 2. build and install the app (requires Android SDK Platform 37.2)
./gradlew :app:assembleDebug
./gradlew :app:installDebug

# 3. in the app: paste roboparty://pair?data=..., enter host and port
#    default port is 9000; choose JSON (/ws-json) or Protobuf (/ws), default JSON

# 4. connect, acquire control, enable, drive, then release
#    use the on-screen Control / Acquire / Enable / Joystick / Release buttons
```

> A remote robot must be paired through the operator-generated URI. The app cannot self-approve pairing, and service tokens are for local development only.
>
> Tokens are sent in headers only. They are never placed in URLs, logs or documentation examples.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 📱 Pairing flow

| Step | What happens |
|---|---|
| `rp-server-pair code` | The operator generates a 6-digit code and a signed `roboparty://pair?data=...` URI on the robot. |
| Paste URI | `PairingUriParser` decodes base64url JSON, checks version, TTL, TLS pin and device SPKI pin. |
| Verify identity | `PairingRepository` fetches `GET /identity` over the pinned TLS connection and verifies the Ed25519 signature over the canonical pairing payload. |
| Register app key | Android Keystore generates a P-256 key; `POST /pair/register` sends `{code, appPublicKey, deviceName}`. |
| Persist | TLS pin, app key id and robot identity go to DataStore; auth tokens are encrypted with a Keystore-backed AES key. |

> `pairing.single_owner` is enabled by default on rp_server v2: a successful new pairing revokes previous user app keys. The app reports replaced keys in `PairedRobot.replaced`.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🕹 Control surface

| UI control | Wire behavior |
|---|---|
| **Transport** | JSON `/ws-json` (default) sends text frames; Protobuf `/ws` sends binary `roboparty.v1.Envelope` frames with `Sec-WebSocket-Protocol: roboparty.v2.proto`. |
| **Connect** | Opens the selected WSS endpoint and completes auth; rejects `protocolVersion < 2`. JSON uses challenge-response when no token is available; protobuf waits for the binary `conn` event. |
| **Acquire control** | Sends `{"type":"lease.acquire"}` as a text frame in both transports and only accepts an `acquired` receipt; a `released`/`expired` frame is never treated as a grant. |
| **Joystick** | Writes `left_stick_x/y` and clears the right stick; rp_server mirrors them to `AXIS_RX/RY` while the right stick is centered. |
| **Direction** | CLI `move` semantics: writes `right_stick_x/y` (forward = `-y`, right = `+x`) and clears the joystick axes, then holds until changed or stopped. |
| **LT / RT** | Sends analog yaw axes in `[-1, 0]`, with button bits accepted by the gateway. |
| **D-pad / buttons** | Sends `dpad_*` and `btn_*` booleans; unsupported JSON buttons are not exposed. |
| **LS / RS / START / SELECT / MODE** | PROTO-only `ProtoButton`s; hidden in JSON mode because the JSON gateway has no fields for them. |
| **Enable X-A-B** | Presses X, A and B for 100ms each with 150ms gaps, matching the CLI sequence. |
| **Policy start / stop** | PROTO-only `policy` commands; start requires an acquired lease, stop uses the server's lease-free stop path. |
| **Reset** | PROTO-only; requires a service token with `admin` scope and a second confirmation dialog. |
| **Skill action** | PROTO-only `skill_action` envelope with a generated `request_id`. The server does not reply, so the UI says **sent**, never completed. |
| **Emergency stop** | Sends `stop {status:"request"}` with a `request_id` and waits for `stopped/failed`. |
| **Clear stop** | Sends `stop {status:"clear"}`; control must be acquired again afterwards. |
| **Release** | Sends a neutral frame, `lease.release`, and waits up to 2s for the receipt so it cannot be reused by a later acquire. |
| **Export telemetry** | Serialises the buffered history as JSON Lines and shares it as text. |

> The stop dialog explicitly states that the receipt confirms **software** stop only. It is not proof of motor power-off or a physical E-stop. The direction pad and the joystick are mutually exclusive: both cannot drive the robot at the same time. Likewise, `skill_action` confirms only that the envelope was sent; it is not evidence that a physical action ran.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🧰 Build and test

Prerequisites: JDK 17+ (CI builds with 21; the bytecode target is 17), Android SDK Platform `platforms;android-37.2` from the preview channel, Build Tools `37.0.0`, and `ANDROID_HOME` / `ANDROID_SDK_ROOT` configured.

```bash
sdkmanager --channel=3 "platform-tools" "platforms;android-37.2" "build-tools;37.0.0"
```

```bash
# 1. protocol unit tests
./gradlew :protocol:test

# 2. client and app unit tests
./gradlew :roboparty-client:testDebugUnitTest :app:testDebugUnitTest

# 3. end-to-end tests against an in-process mock rp_server
./gradlew :roboparty-client:e2eTest

# 4. JaCoCo reports and coverage gates (part of check)
./gradlew :protocol:jacocoTestReport :roboparty-client:jacocoTestReport :app:jacocoTestReport
./gradlew :protocol:jacocoTestCoverageVerification :roboparty-client:jacocoTestCoverageVerification :app:jacocoTestCoverageVerification

# 5. publish the protocol jar and client AAR/POM to mavenLocal() and build/repo
./gradlew :protocol:publishReleasePublicationToMavenLocal \
  :roboparty-client:publishReleasePublicationToMavenLocal

# 6. debug APK
./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

A real rp_server contract test is conditional: it is skipped unless a pairing URI is supplied. The PROTO path additionally needs a service token for `admin` scope:

```bash
ROBOPARTY_PAIRING_URI='roboparty://pair?data=...' \
ROBOPARTY_RP_HOST=127.0.0.1 ROBOPARTY_RP_PORT=9000 \
./gradlew :roboparty-client:realServerContractTest

ROBOPARTY_TRANSPORT=proto ROBOPARTY_SERVICE_TOKEN='<admin-or-service-token>' \
ROBOPARTY_PAIRING_URI='roboparty://pair?data=...' \
ROBOPARTY_RP_HOST=127.0.0.1 ROBOPARTY_RP_PORT=9000 \
./gradlew :roboparty-client:realServerContractTest
```

Coverage gates fail the build. `:protocol` enforces 100% instruction coverage over its own Kotlin sources, with Wire-generated `roboparty.v1.*` adapters excluded from both report and verification. `:roboparty-client` enforces 100% line, method and class coverage over the **`include` allow-list** in `client/build.gradle.kts`, i.e. the classes a plain JVM test can reach. `:app` is the opposite: it takes `include("**/*.class")` and subtracts the **`exclude` list** in `app/build.gradle.kts`.

| Module | Gated by | Excluded (needs a device) |
|---|---|---|
| `:roboparty-client` | `include` allow-list: `PairingUriParser`, `ParsedPairing`, `ChallengeAuth`, `RobotConnectionConfig`, `PairedRobot`, `TlsPinTrust`, `PinnedTrustManager`, `PairingRepository`, `RobotClient`, `RobotSession`, `OkHttpWssTransport`, `TokenCipher` (with `RobotSessionApi*` and `*DefaultImpls*` excluded) | `SecureTokenStore`, `RobotPreferences`, `AndroidAppKeyProvider`, and the `RobotClient(context)` factory that wires them |
| `:app` | `include("**/*.class")` minus the `exclude` list, which drops every Compose screen/component, `ui/theme`, `di`, `MainActivity` and generated Hilt classes | — |

The exact class lists and the current line/method/class counts live in the build scripts and in `build/reports/jacoco/`; read them there instead of trusting a copy here. A new JVM-testable client class must be added to the `include` list and a new Compose file to the `exclude` list, otherwise the gate silently changes scope.

The excluded adapters need a device. `SecureTokenStore`, `RobotPreferences` and `AndroidAppKeyProvider` have instrumentation tests:

```bash
./gradlew :roboparty-client:connectedDebugAndroidTest :app:connectedDebugAndroidTest
```

The Gradle wrapper is pinned to Gradle 9.6.0 with a `distributionSha256Sum`. Android modules rely on AGP 9 built-in Kotlin; do not add the legacy `org.jetbrains.kotlin.android` plugin.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🧪 End-to-end tests

`:roboparty-client:e2eTest` boots an in-process mock rp_server inside the test JVM: HTTPS pairing endpoints behind a pinned self-signed certificate, plus both the JSON `/ws-json` and binary `/ws` channels. The suite has 17 `@Test` methods that drive the production client:

1. pair over pinned TLS: decode the signed `roboparty://pair` URI, fetch `/identity`, verify the Ed25519 signature, and register the P-256 app key through `/pair/register`;
2. run a full session: challenge-response auth (server-verified ECDSA), lease, control frames, heartbeats, telemetry, a `CONTROL_BUSY` error frame while another operator holds the lease (the session must stay retryable), and a software stop;
3. never reuse a release receipt as an acquire grant (`released` only ever answers a release);
4. skip the challenge handshake when connecting with a bearer token;
5. require `clearStop()` — plus the `stop{status:"clear"}` frame on the wire — before control can be re-acquired;
6. keep a timestamp-ordered telemetry history and put `move(FORWARD)` on the right stick while clearing the left axes;
7. drive the heartbeat and input loops from the `ttl_ms` and `input_timeout_ms` the server advertises;
8. move to `ERROR` with `leased = false` when the server drops the socket without a close handshake;
9. refuse an unregistered app key with `AUTH_FAILED`;
10. reject a certificate that does not match the pin and payloads signed for another robot;
11. complete the protobuf `/ws` handshake, decode the binary `conn` event, send binary control/envelopes, exercise policy, reset and fire-and-forget `skill_action`, and map all five extra buttons on the wire;
12. reject an expired pairing URI before making any network call;
13. surface `/identity` and `/pair/register` HTTP failures from the pinned HTTPS endpoints;
14. reject an expired bearer token and a JSON `auth_result` below protocol v2;
15. surface a failed software stop as `StopFailedException` while keeping the lease;
16. reject a `/ws` upgrade that does not echo `roboparty.v2.proto` and a binary `conn` below protocol v2;
17. map PROTO `policy`/`reset` rejection envelopes to typed errors without breaking the leased session.

> The server behind these cases is `MockRobotServer` — hand-written test code (`MockWebServer` + a self-signed certificate + JSON and protobuf frames built in the test). It is not a recording of `roboparty_rp_server`. A green run proves the client behaves as the assertions say; it does **not** prove the real server contract, so contract changes must be checked with `realServerContractTest` against rp_server itself (URI payload shape, signature bytes, subprotocol negotiation, lease/error frames).

The suite is pure JVM — no emulator, robot, or network access beyond loopback. Tests are tagged `e2e`, excluded from `testDebugUnitTest`, and wired into `check`. e2e execution data is **not** part of the JaCoCo gates: those read only `testDebugUnitTest.exec`.

`:roboparty-client:realServerContractTest` is a separate task tagged `real-server`. It runs only when `ROBOPARTY_PAIRING_URI` is set and is skipped cleanly otherwise. CI supplies it from repository variables when a test server is available; PROTO coverage additionally requires `ROBOPARTY_SERVICE_TOKEN` with admin scope.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🔨 Development

- `gradle/libs.versions.toml` is the single source of truth for AGP, Kotlin, Compose, OkHttp, coroutines and test versions.
- `protocol` has no Android dependencies; keep frame builders pure and unit-testable.
- `robot-client` owns all network, credential and lifecycle behavior; Compose code consumes `StateFlow` only.
- Add protocol changes to `protocol/src/test/` and session changes to `client/src/test/`.
- Do not reintroduce Bluetooth permissions, legacy AT frames or plaintext transport paths.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🐋 Session runtime

`RobotSession` owns one WebSocket for the whole control session. It exposes `state`, `telemetry`, `telemetryHistory` and `lastError` as `StateFlow`s and runs three cooperative jobs:

| Job | Interval | Responsibility |
|---|---|---|
| inbound | event-driven | Decode server events, update state/telemetry and wake response waiters. |
| heartbeat | `ttl / 3` (1s at the 3000ms default) | Renew the lease TTL advertised by the server. |
| input refresh | `input_timeout / 10` (20Hz at the 500ms default) | Send the latest `ControlInput` frame; release sends a neutral frame. |

Response waiting re-queues unmatched frames, so high-rate telemetry does not break `auth_result`, `challenge`, `lease` or `stop` correlation. Multiple requests can be outstanding at once: an emergency stop no longer collides with a lease acquire. A `lease` receipt is only accepted as a grant when its status is `acquired`.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🌐 WebSocket transport

| Endpoint | Frames | Status | Notes |
|---|---|---|---|
| `/ws-json` | text JSON | implemented, default | Pairs through `auth_request → challenge → challenge_response → auth_result` when no bearer token is available. |
| `/ws` | binary `roboparty.v1.Envelope` | implemented | Requires `Authorization: Bearer ...` and `Sec-WebSocket-Protocol: roboparty.v2.proto`; the response must echo the subprotocol or the transport closes. |

`roboparty.v2.proto` is the WebSocket subprotocol string, **not** an IDL filename. The authoritative schemas are vendored in `protocol/src/main/proto/roboparty/v1/` from `rp_server@55b827f` (package `roboparty.v1`) and generated with Wire. In both transports, lease acquisition and heartbeats remain JSON text frames; protobuf carries authentication `conn`, control, policy, reset and skill envelopes. The transport is chosen explicitly on the pairing screen and defaults to JSON.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🧠 Telemetry & UI state

`RobotSession` keeps the latest `battery`, `imu` and `motors` frame in a single `TelemetrySnapshot` and appends every frame to a bounded history (300 frames per type). `MainViewModel` renders at most once every 100ms using a timestamp gate, so 50Hz IMU/battery pushes do not cause 50 recompositions per second. The buffered history can be exported as JSON Lines from the control screen.

| Flow | Consumer |
|---|---|
| `state` | Status card, lease buttons and error banner. |
| `telemetry` | `TelemetryPanel` battery/IMU/motor summary. |
| `telemetryHistory` | Export action and frame counter. |
| `lastError` | Error banner and stop diagnostics. |

Nothing is persisted server-side by the client. rp_server owns policy, state and lease arbitration; the app holds only live session state.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## ♻️ Ownership recovery

Loss of lease or a stop latch is never silently repaired:

- `CONTROL_BUSY` → another controller owns the robot; the app does not steal the lease.
- `CONTROL_STOPPED` → clear the software latch first, then acquire again.
- Disconnect → input loop and heartbeat stop, a neutral frame is sent when possible, and the lease is released. App background waits a short grace period before releasing, so opening the share sheet or briefly leaving the app does not interrupt control; returning to the foreground cancels the pending release.
- Reconnect → never resumes control automatically; the user must acquire again.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🔌 JSON contract

The Android client follows `json_gateway.py` and `roboparty_cli/protocol.py` field-for-field.

| Type | Direction | Fields |
|---|---|---|
| `auth_request` | client → server | `device_id` |
| `challenge` | server → client | `challenge_code`, `timestamp` |
| `challenge_response` | client → server | `device_id`, `signature` |
| `auth_result` | server → client | `ok`, `token`, `expires_at`, `protocol_version`, `features` |
| `lease.acquire` / `lease.release` | client → server | optional `token` |
| `heartbeat` | client → server | optional `token` |
| `control` | client → server | `timestamp`, `sequence`, sticks, triggers, button booleans |
| `stop` | client → server | `status`, `request_id` |
| `lease` / `stop` / `error` / telemetry | server → client | status, receipt or sensor payload |

> JSON mode intentionally exposes only buttons supported by `json_gateway.py`: `btn_a/b/x/y/lb/rb/lt/rt` and `dpad_up/down/left/right` — the same 12 that `roboparty_cli` accepts on `/ws-json`.
>
> `/ws-json` does accept `skill_action` and replies with `skill_action_ack_received` plus `unsupported`, but the app does not expose that command on the JSON path. `policy start/stop`, `reset` (admin scope) and the extra `LS/RS/START/SELECT/MODE` buttons are exposed only on the protobuf `/ws` transport, where `skill_action` is a fire-and-forget envelope with no server receipt.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 📦 AAR client

`:roboparty-client` is the reusable native client artifact, published as `io.github.roboflare:roboparty-client:<version>` with generated POM/Gradle metadata, a `consumer-rules.pro` entry inside the AAR, and `roboparty-protocol:<version>` as its versioned transitive jar. To publish locally:

```bash
./gradlew :protocol:publishReleasePublicationToMavenLocal \
  :roboparty-client:publishReleasePublicationToMavenLocal
# also writes POM/AAR/jar to build/repo/ for CI artifact upload
```

Consumers add the published artifact:

```kotlin
repositories {
    mavenLocal()
    // or the AAR/POM assets downloaded from the GitHub release
}

dependencies {
    implementation("io.github.roboflare:roboparty-client:0.6.0")
}
```

The AAR exposes `RobotClient`, `RobotSession`, `RobotConnectionConfig`, `PairedRobot`, `TelemetrySnapshot`, `TelemetryFrame`, `TransportKind`, `ProtoButton` and the protocol models. Call `RobotClient(context)` for the DataStore/Keystore/OkHttp wiring, or the four-argument constructor with your own `PairingStore`, `TokenStore`, `AppKeyProvider` and transport factory. `RobotClient.connect` accepts `transport: TransportKind = TransportKind.JSON`; `RobotSessionApi` adds protobuf-only `policyStart`, `policyStop`, `reset` and `skillAction`, each defaulting to a clear unsupported-transport error.

Every GitHub release publishes a signed APK, the client AAR/POM, consumer rules, the protocol jar/POM and `SHA256SUMS.txt`. Release publishing is fail-closed: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD` and `ROBOFLARE_TOKEN` (PAT with release/package write scope) must all be configured; missing signing secrets abort the job rather than publishing an unsigned APK. The app reads `update-manifest.json` from `main` only to show a “new version available” banner that opens the GitHub Release page — it never auto-installs an APK.

### Breaking changes

Upgrade consumers must re-read this list; 0.6.0 changes binary signatures and transport behavior:

| Version | Change |
|---|---|
| 0.2.0 | `RobotClient`'s constructor became the four-argument `(PairingStore, TokenStore, AppKeyProvider, transportFactory)` form, and `RobotClient(context)` became a top-level factory function — source-compatible, binary-incompatible. `RobotSessionApi` gained `telemetryHistory` and `move(direction, speed)`, so any third-party implementation must be updated. |
| 0.5.0 | `PairingPayload.expiresAt` is a `Double` (rp_server signs float seconds). `PairingUriParser.parse` returns `ParsedPairing(payload, signedJson)` instead of a bare payload. `PairingRepository.verifyPairingSignature` takes the canonical `signedJson` as a third argument and verifies those bytes verbatim, never a re-encoded payload. |
| 0.6.0 | `RobotTransport.send` now takes a `TransportFrame` (text or binary), `RobotSessionApi` adds four methods, and `RobotGateway.connect`/`RobotClient.connect` take `TransportKind` with a JSON default. Source defaults preserve JSON calls, but these are binary-incompatible. JSON still ignores `ProtoButton`s; `skill_action` on `/ws` is send-only with no completion receipt. |

`FakeAppKeyProvider` was moved to `client/src/test`; it no longer ships inside the AAR.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🔏 Trust store security

- **Android Keystore** — P-256 app signing key and AES-GCM session-token wrapping key are non-exportable.
- **TLS pin** — `tlsSpkiSha256` from the pairing URI is authoritative and is enforced by the `X509TrustManager` during the TLS handshake, so a mismatch aborts the connection before any control frame.
- **Device signature** — the pairing payload is verified with the robot Ed25519 public key and the canonical sorted-key JSON bytes.
- **Tokens** — headers only; never in URLs, logs or DataStore plaintext.
- **Hostname verification** — never disabled; no trust-all fallback, and no separate post-handshake pin check that could disagree with the handshake.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🛡️ Governed execution

Every control frame crosses one ownership boundary: `RobotSession` must hold a lease and input must be fresh.

| Setting | Default | Meaning |
|---|---|---|
| transport | `/ws-json` (default) | Protobuf `/ws` is selectable; JSON ignores proto-only buttons and commands. |
| TLS | required | Remote plaintext control is never accepted. |
| lease TTL | `3000ms` (server default) | Taken from the `lease` frame; the heartbeat renews it at `ttl / 3`. |
| input freshness | `500ms` (server default) | Taken from `input_timeout_ms`; control frames are sent every `input_timeout / 10`. |
| stop | software receipt | `stopped/failed/cleared` is reported; physical state is not claimed. |

### `lease/safety enforcement`

`CONTROL_BUSY`, `CONTROL_STOPPED`, auth failures and protocol-version failures are surfaced as typed exceptions and mapped to user-readable messages. The app never bypasses them. Recoverable codes — `CONTROL_BUSY`, `LEASE_BUSY`, `LEASE_REQUIRED`, `CONTROL_STOPPED`, `STOP_FAILED` — leave the session usable: a contended acquire rolls the phase back to `IDLE` so it can be retried, while `ERROR` is reserved for transport, authentication and protocol-version failures.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 📚 Documentation

| Document | Purpose |
|---|---|
| [`README.md`](./README.md) | This page, English. |
| [`README_cn.md`](./README_cn.md) | Simplified Chinese mirror. |
| [`gradle/libs.versions.toml`](./gradle/libs.versions.toml) | Pinned build toolchain and dependencies. |
| [`roboparty_cli`](https://github.com/roboflare/roboparty_cli) | CLI behavior and protocol reference. |
| [`roboparty_rp_server`](https://gitee.com/bangeek/roboparty_rp_server) | Authoritative protocol and server contract. |
| [`roboparty_example`](https://gitee.com/bangeek/roboparty_example) | Board-side SDK scripts and legacy UI reference. |

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 📝 License

MIT. See [LICENSE](./LICENSE).

<div align="right">

[![][back-to-top]](#readme-top)

</div>

## 🤝 Engineering conventions

- `protocol/` is the single source of truth for Android frame shapes; do not fork message construction into UI code.
- Protocol fields must follow `roboparty.v1` and `json_gateway.py`; no compatibility shims for legacy `AT+*`. Vendored `.proto` files keep upstream SPDX headers; see [THIRD_PARTY_NOTICES.md](./THIRD_PARTY_NOTICES.md).
- Any new message, lease transition or auth step needs a unit test.
- Security defaults are fail-closed: no trust-all, no token in URL, no implicit lease takeover, no Bluetooth transport.

<div align="right">

[![][back-to-top]](#readme-top)

</div>

---

<div align="center">

Copyright © 2026 [roboflare][org]. <br/>
This project is [MIT](./LICENSE) licensed.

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
