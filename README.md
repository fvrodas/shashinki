# Shashinki

**Shashinki** (写真機, "camera") is an Android app and library for controlling a USB-connected **Nikon DSLR** over PTP.
The phone is the USB host; plug the camera in with an OTG cable.

- Read and set **aperture, shutter speed and ISO**, with the camera's own value lists and mode-dial locks
- **Remote capture**: photos stay on the camera's card
- **Intervalometer**: N shots, one every T, after an optional delay. It keeps a fixed schedule, runs with the screen off
  (foreground service + wake lock) and stops cleanly from the app or the notification
- **Session log** of every shot, single or interval
- **Dark Room**: browse the photos on the camera's card, apply a `.cube` LUT (four built-in film looks, Golden 200, Emerald 400, Cine 800T and Silver 400, or your own)
  with a strength slider, and export a full-size JPEG to the gallery with the camera's EXIF. NEFs are developed from
  the full-size preview the camera stores inside them (fast, reading only that part of the file) or, if you choose
  **Raw data** in Settings, from the sensor data itself, with exposure, warmth and highlight controls (experimental) Photos are read straight
  from the camera and kept in memory only; nothing but the export is written to the phone
- **Demo mode** with an emulated D70, so you can try everything without a camera

- **Presets** for exposure and interval setups; built-ins appear only when the camera offers their values
- A **camera-style LCD** in the header: shutter, aperture, ISO, mode, battery and frames left on the card

The UI is a dark, instrument-style design set in [Departure Mono](https://departuremono.com), with Control,
Interval, Log and Dark Room tabs (a side rail in landscape).

Reference body: **Nikon D70** (firmware V2.00). Other Nikon bodies in PTP mode are detected and marked "untested";
the code falls back to Nikon's vendor operations where the standard ones are missing.

> **Status:** all milestones, including the Dark Room tab, are implemented and tested on the JVM, under Robolectric and on
> an emulator with the demo camera. The real-camera checklist (`ANDROID_PORT_PLAN.md` §10.3) still has to be run on a D70.

## Screenshots

Taken on a Pixel 6a emulator with the demo camera.

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/01-connect.png" width="220" alt="Connect screen with setup steps and the demo button"><br>Connect</td>
    <td align="center"><img src="docs/screenshots/02-control.png" width="220" alt="Control tab with the LCD, aperture, shutter and ISO rows and the capture button"><br>Control</td>
    <td align="center"><img src="docs/screenshots/03-shutter-picker.png" width="220" alt="Shutter speed picker listing the camera's values"><br>Shutter picker</td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/04-presets.png" width="220" alt="Presets sheet with the built-in presets"><br>Presets</td>
    <td align="center"><img src="docs/screenshots/05-interval.png" width="220" alt="Intervalometer plan: interval, number of photos, start delay and total time"><br>Interval plan</td>
    <td align="center"><img src="docs/screenshots/06-interval-running.png" width="220" alt="Interval run in progress with countdown, progress and recent frames"><br>Interval running</td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/07-log.png" width="220" alt="Session log of single and interval frames"><br>Session log</td>
    <td align="center"><img src="docs/screenshots/08-settings.png" width="220" alt="Settings sheet"><br>Settings</td>
    <td align="center"><img src="docs/screenshots/10-develop.png" width="220" alt="Dark Room tab: the card's photos as a grid with RAW and NEF+JPG badges"><br>Dark Room</td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/11-looks.png" width="220" alt="LUT picker: the photo rendered through each film look, with an Import tile"><br>Looks</td>
    <td align="center"><img src="docs/screenshots/12-editor.png" width="220" alt="Editor on a NEF developed from raw: the preview, tabs for Strength, Exposure, Warmth and Highlights, the look and Export"><br>Editor</td>
    <td></td>
  </tr>
</table>

<p align="center"><img src="docs/screenshots/09-landscape.png" width="680" alt="Landscape layout with a side rail, the LCD in the header and the capture button beside the controls"><br>Landscape</p>

<p align="center"><img src="docs/screenshots/13-develop-landscape.png" width="680" alt="Landscape editor: the photo on the left, the adjustment tabs, slider and Export on the right"><br>Develop in landscape</p>

## Using it

1. On the camera, set **Setup menu → USB → PTP** (not Mass Storage), insert a card, and for aperture control lock the
   lens aperture ring at its minimum aperture.
2. Connect the camera with a USB OTG adapter and turn it on. Android offers to open Shashinki and grants USB access.
3. Use the mode dial as usual: aperture is editable in A/M, shutter in S/M, ISO in P/S/A/M. Locked rows say why.
4. To develop a photo, open **Dark Room**, pick a JPEG (shoot RAW+JPEG if you also want NEFs), choose a look or tap
   **Import .cube**, set the strength and tap **Export to gallery**. A NEF on its own is developed from the camera's
   preview inside it. The file lands in `Pictures/Shashinki`.
5. For long timelapses, both batteries drain. The app warns when the camera battery is below 20%. A powered OTG
   Y-cable helps.

Requirements: Android 8.0 (API 26) or later with USB host (OTG) support.

## Building

```sh
./gradlew :ptp-core:test                 # protocol, exposure and intervalometer tests (JVM)
./gradlew :ptp-android:testDebugUnitTest # USB framing tests (JVM)
./gradlew :develop-core:test             # .cube, LUTs, film looks, JPEG/NEF metadata, raw decoding (JVM)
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
| `develop-core` | Pure Kotlin/JVM: `.cube` parser, LUT application with strength, film looks, JPEG EXIF/XMP splicing, NEF parsing and raw development |
| `app` | Jetpack Compose app: Connect and Shoot screens (Control, Interval, Log, Dark Room), `IntervalService`, settings |

## Documentation

- [`ARCHITECTURE.md`](ARCHITECTURE.md): modules, threading, data flow, error model and design decisions
- [`AGENTS.md`](AGENTS.md): working rules for contributors and coding agents
- [`docs/PROTOCOL.md`](docs/PROTOCOL.md): the PTP and Nikon facts this relies on, with what was verified on hardware
- [`docs/TASKS.md`](docs/TASKS.md): milestone task list
- [`docs/DEVELOP_PLAN.md`](docs/DEVELOP_PLAN.md): the Dark Room tab's plan and milestones (called Develop in the code)
- [`ANDROID_PORT_PLAN.md`](ANDROID_PORT_PLAN.md): the original plan and test checklist

## AI notice

AI tools were used to build this project:

- **Reverse engineering.** The camera protocol knowledge behind Shashinki came from reverse engineering an old Nikon
  desktop application (Nikon Capture v4.4.0 for PowerPC MacOS) with the help of AI. Only the resulting protocol facts (operation and property codes, data
  layouts, camera behaviour) are used here. No Nikon code, binaries or disassembly are part of this repository.
- **Development.** The app and libraries were written with an AI coding assistant (Claude Code), working from the plan
  and rules in [`ANDROID_PORT_PLAN.md`](ANDROID_PORT_PLAN.md) and [`AGENTS.md`](AGENTS.md).

The code is covered by JVM and Robolectric tests and was checked on an emulator. Protocol facts confirmed on a real D70
are marked ✅ in [`docs/PROTOCOL.md`](docs/PROTOCOL.md); anything not marked has not been tested on hardware yet.

## License

Shashinki is released under the [MIT License](LICENSE): you are free to use, fork, modify and redistribute it,
including in your own projects, as long as the copyright and license notice are kept. Contributions and forks that
add support for other Nikon bodies are welcome.

Bundled third-party assets keep their own licenses (see below).

## Legal

Shashinki uses only standard PTP and publicly documented Nikon vendor codes. It contains no Nikon software or
third-party code. Bundled assets: the Departure Mono and DSEG14 fonts (SIL OFL 1.1) and pixel icons from the Pictogrammers Memory
set (Apache 2.0); see [`licenses/`](licenses/README.md). Nikon is a trademark of Nikon Corporation; this project is not affiliated with it.
