# Shashinki

**Shashinki** (写真機, "camera") is an Android app and library for controlling a USB-connected **Nikon DSLR** over PTP.
The phone is the USB host; plug the camera in with an OTG cable.

- Read and set **aperture, shutter speed and ISO**, with the camera's own value lists and mode-dial locks
- **Remote capture**: photos stay on the camera's card
- **Intervalometer**: N shots, one every T, after an optional delay. It keeps a fixed schedule, runs with the screen off
  (foreground service + wake lock) and stops cleanly from the app or the notification
- **Session log** of every shot, single or interval
- **Demo mode** with an emulated D70, so you can try everything without a camera

The UI is a dark, instrument-style design set in [Departure Mono](https://departuremono.com), with Control,
Interval and Log tabs (a side rail in landscape).

Reference body: **Nikon D70** (firmware V2.00). Other Nikon bodies in PTP mode are detected and marked "untested";
the code falls back to Nikon's vendor operations where the standard ones are missing.

> **Status:** all milestones are implemented and tested on the JVM, under Robolectric and on an emulator with the demo
> camera. The real-camera checklist (`ANDROID_PORT_PLAN.md` §10.3) still has to be run on a D70.

## Using it

1. On the camera, set **Setup menu → USB → PTP** (not Mass Storage), insert a card, and for aperture control lock the
   lens aperture ring at its minimum aperture.
2. Connect the camera with a USB OTG adapter and turn it on. Android offers to open Shashinki and grants USB access.
3. Use the mode dial as usual: aperture is editable in A/M, shutter in S/M, ISO in P/S/A/M. Locked rows say why.
4. For long timelapses, both batteries drain. The app warns when the camera battery is below 20%. A powered OTG
   Y-cable helps.

Requirements: Android 8.0 (API 26) or later with USB host (OTG) support.

## Building

```sh
./gradlew :ptp-core:test                 # protocol, exposure and intervalometer tests (JVM)
./gradlew :ptp-android:testDebugUnitTest # USB framing tests (JVM)
./gradlew :app:testDebugUnitTest         # repository, service and Compose UI tests (JVM + Robolectric)
./gradlew lint
./gradlew :app:installDebug              # then tap "Try the demo camera"
```

Toolchain: JDK 17, Gradle wrapper (9.9.2), AGP 9.5, Kotlin 2.4. Android SDK platform 37.2 is needed.

**Release builds** are minified with R8. To sign them, copy `keystore.properties.example` to `keystore.properties`
(untracked) and point it at your keystore. Without it, `./gradlew :app:assembleRelease` produces an unsigned APK.

## Project layout

| Module | What it is |
|---|---|
| `ptp-core` | Pure Kotlin/JVM: PTP codecs and session, Nikon exposure/capture logic, the intervalometer, and `FakeCamera` |
| `ptp-android` | Android library: USB transport (bulk + interrupt), device discovery, permission, `CameraConnector` |
| `app` | Jetpack Compose app: Connect and Shoot screens, `IntervalService`, settings |

## Documentation

- [`ARCHITECTURE.md`](ARCHITECTURE.md): modules, threading, data flow, error model and design decisions
- [`AGENTS.md`](AGENTS.md): working rules for contributors and coding agents
- [`docs/PROTOCOL.md`](docs/PROTOCOL.md): the PTP and Nikon facts this relies on, with what was verified on hardware
- [`docs/TASKS.md`](docs/TASKS.md): milestone task list
- [`ANDROID_PORT_PLAN.md`](ANDROID_PORT_PLAN.md): the original plan and test checklist

The protocol work comes from `nikoncurve`, a Go desktop tool for the same cameras.

## Legal

Shashinki uses only standard PTP and publicly documented Nikon vendor codes. It contains no Nikon software or
third-party code. Bundled assets: the Departure Mono font (SIL OFL 1.1) and pixel icons from the Pictogrammers Memory
set (Apache 2.0); see [`licenses/`](licenses/README.md). Nikon is a trademark of Nikon Corporation; this project is not affiliated with it.
