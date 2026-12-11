# AGENTS.md

Guidance for AI coding agents (and humans) working in this repository.
Read this file first, then [`ARCHITECTURE.md`](ARCHITECTURE.md). The full plan is in [`ANDROID_PORT_PLAN.md`](ANDROID_PORT_PLAN.md).

## What this project is

**Shashinki** (写真機, "camera") is an Android library and app that control a USB-connected Nikon DSLR over **PTP**.
The phone is the USB host, connected with an OTG cable.

v1 scope:
- detection, USB permission and connection;
- reading and setting **aperture, shutter speed and ISO**, plus the mode dial and battery (read-only);
- **remote capture**. Photos stay on the camera's card; nothing is downloaded;
- an **intervalometer**: N shots, one every T, after an optional delay, with a fixed schedule and no drift.

Out of scope for v1: tone-curve upload, image download, live view, Bulb exposures, non-Nikon cameras.
Don't add these without being asked. Leave room for them (see `ARCHITECTURE.md` §9).

The reference camera is a **Nikon D70 (fw V2.00, PID 0x0406)**. Every protocol fact marked ✅ in the plan was verified on it.

## Status

All five milestones are implemented. Work followed the milestones in `ANDROID_PORT_PLAN.md` §11:
M1 `ptp-core` → M2 `ptp-android` → M3 app Connect/Shoot → M4 IntervalService → M5 polish.
Update this section when a milestone lands. The task list per milestone is in [`docs/TASKS.md`](docs/TASKS.md).

- **M1 `ptp-core`: done** (merged into `main`). Codecs, Session, Exposure, capture, intervalometer and FakeCamera; all 48 JVM tests from plan §10.1 are green.
- **M2 `ptp-android`: done** (merged into `main`). USB transport, interrupt events, discovery, permission and connector; 17 JVM tests. Hardware steps still pending.
- **M3 app Connect/Shoot: done** (merged into `main`). Repository, Connect and Shoot screens, demo mode, error copy; 28 app tests.
- **M4 intervalometer: done** (merged into `main`). Controller, foreground service, notification with Stop, interval card; 44 app tests.
- **M5 polish: done** (merged into `main`). Two-pane layout, settings, app icon, release signing, README.
- **Redesign** (branch `redesign`): dark instrument theme with Departure Mono, Control / Interval / Log tabs, session log. See `docs/TASKS.md`.
- **Presets** (branch `ft/presets`): save, apply and delete exposure/interval presets; built-ins shown only if the camera supports them; camera-style header LCD with frames left (GetStorageInfo). See `docs/TASKS.md`.
- Outstanding: the hardware checklist (plan §10.3) on a real D70.

## Sources of truth

| Topic | Where |
|---|---|
| Scope, API, behaviour spec, tests, milestones | `ANDROID_PORT_PLAN.md` |
| Module boundaries, threading, data flow, decisions | `ARCHITECTURE.md` |
| Protocol facts (codes, datasets, D70 quirks) | `docs/PROTOCOL.md` (copy of plan §6; update it, not the plan) |
| Working reference implementation (Go, `nikoncurve` v1.1.0) | `../NikonToneCurveTransferTool/` |

Reference Go files to read before porting a piece:

| Kotlin piece | Go reference (`../NikonToneCurveTransferTool/`) |
|---|---|
| Container codec | `internal/ptp/container.go` |
| DeviceInfo / PropDesc | `internal/ptp/datasets.go` |
| Session, busy retry | `internal/ptp/session.go` |
| USB transport (behaviour only; rewrite for Android) | `internal/ptp/transport.go` |
| Model table, constants | `internal/nikon/models.go` |
| Open / close | `internal/nikon/camera.go` (skip the curve functions) |
| Exposure, formatting, shutter snapping | `internal/nikon/exposure.go` |
| Capture and completion detection | `internal/nikon/capture.go` |
| Intervalometer | `internal/nikon/interval.go` |
| Fake D70 | `internal/nikon/fake.go` |
| Test vectors | `internal/ptp/ptp_test.go`, `internal/nikon/shoot_test.go`, `internal/nikon/nikon_test.go` |
| UI behaviour (row locks, stepping) | `internal/tui/shoot.go` |

The Go repo is **read-only** from here. Never edit it from this project.
If the Go code and the plan disagree, the plan's ✅ facts win, then the Go code. Point out the conflict instead of guessing.

## Hard rules

1. **`ptp-core` has no Android imports.** It is pure Kotlin/JVM (`kotlinx-coroutines-core` only), so it can be tested on the JVM and moved to KMP later. Anything touching `android.*` goes in `ptp-android` or `app`.
2. **Use `android.hardware.usb` directly.** Don't use `android.mtp.MtpDevice`; it can't send SetDevicePropValue, InitiateCapture or vendor ops.
3. **One session, one owner.** Every PTP transaction goes through `Session`, behind its `Mutex`, on its single-thread IO dispatcher. Only the event pump thread calls `requestWait`.
4. **Typed errors only.** Use sealed exceptions or results, never bare strings. The intervalometer classifies them as fatal or not (plan §7.4); the UI maps them to messages (plan §9.3).
5. **Time comes from `MonotonicClock`.** Never use wall-clock time (`System.currentTimeMillis`, `Instant.now`) for scheduling. Tests use virtual time.
6. **Allowed values come from the camera.** Never hard-code aperture, shutter or ISO lists; use the PropDesc enum or range.
7. **Little-endian everywhere** on the wire (`ByteBuffer.order(LITTLE_ENDIAN)`). Never hard-code the USB max packet size; read `UsbEndpoint.maxPacketSize`.
8. **Legal.** Use only standard PTP and publicly documented Nikon vendor codes. Don't copy GPL code (e.g. libgphoto2). Constants and protocol facts are fine. Don't add Nikon binaries, disassembly or third-party `.ntc` files to this repo.
9. **No secrets in git.** Keystores and signing properties stay out (see `.gitignore`).

## Workflow

- **Test-first for `ptp-core`.** Port the Go test vectors (plan §10.1) before the code they cover. Keep tests on the JVM with `kotlinx-coroutines-test` virtual time and Turbine.
- **Use `FakeCamera` by default.** It is the test fixture and the app's demo mode. Only use a real camera for the hardware checklist (plan §10.3).
- **Port faithfully, write idiomatic Kotlin.** Keep the behaviour (timeouts, retry counts, thresholds such as 500 ms late, 3 consecutive failures, +1 s interval margin, |ln ratio| ≤ 0.06). Replace Go idioms: `context.Context` → coroutine cancellation, channels → `Flow`, error returns → sealed types.
- **Keep changes small and scoped** to the milestone at hand. Don't refactor unrelated code or add dependencies without a reason.
- **Update docs with the code.** If you change a public API, a module boundary, the threading model or a decision, update `ARCHITECTURE.md` in the same change. If you verify a new protocol fact on hardware, mark it ✅ in the protocol doc with the model and firmware.

## Build and test

```sh
./gradlew :ptp-core:test            # JVM unit tests (fast; run after every core change)
```

```sh
./gradlew :ptp-android:testDebugUnitTest
./gradlew :ptp-android:lintDebug
```

```sh
./gradlew :app:testDebugUnitTest          # JVM + Robolectric (SDK 34) tests
./gradlew :app:lintDebug
./gradlew :app:installDebug               # then "Try the demo camera" on an emulator (AVD Pixel_6a)
```

Toolchain: Gradle 9.9.2 (wrapper), AGP 9.5.3 (built-in Kotlin, so no `kotlin-android` plugin), Kotlin 2.4.21, JDK 17 toolchain, coroutines 1.11.0, JUnit 6, Turbine.
Versions live in `gradle/libs.versions.toml`; use the latest stable releases when adding or upgrading.
`ptp-core` builds with `explicitApi()`: every public declaration needs an explicit visibility (and KDoc).
For the Android modules: `compileSdk` 37.2 (`release(37) { minorApiLevel = 2 }`), `targetSdk` 37; **`minSdk` = 26** (`UsbDeviceConnection.requestWait(timeout)`).

Before saying a task is done, run the tests for the modules you touched and report the result.
If you couldn't run them (e.g. no device for instrumented tests), say so.

## Code conventions

- Kotlin, official code style. Coroutines and `Flow` for async; no RxJava, no callbacks in public APIs.
- App: Jetpack Compose + Material 3 underneath the design's own components (`ui/components`, tokens in `Shashinki.colors` / `Shashinki.type`; use these, not raw Material styling), Hilt (KSP), `StateFlow`-backed ViewModels, stateless screens (`state` + callbacks). Screen choice follows `CameraState` (no Navigation library, D20).
- Package root: `dev.shashinki` (`dev.shashinki.ptp`, `dev.shashinki.ptp.nikon`, `dev.shashinki.ptp.android`, `dev.shashinki.app`). See `ARCHITECTURE.md` §2.
- Name PTP constants after the spec (`OC_INITIATE_CAPTURE = 0x100E`) and write codes in hex.
- Public APIs in `ptp-core` and `ptp-android` get KDoc. Comments explain *why* (quirks, verified behaviour), not *what*.
- User-facing strings go in `strings.xml`. Error copy follows plan §9.3.

## Hardware safety

When an agent has a real camera attached (e.g. through the android-agent MCP tools):
- Ask before taking photos or running intervals; each shot uses the shutter and the card.
- Record the exposure settings before changing them and restore them at the end (checklist step 9).
- Never format the card or delete objects. v1 doesn't need those operations.

## Commits

- Commit only when asked. Use imperative, sentence-case subjects (e.g. "Add PTP container codec"), as in the Go repo.
- One logical change per commit. Tests go in the same commit as the code they cover.
