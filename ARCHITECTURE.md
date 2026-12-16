# Architecture

This document describes how Shashinki is structured and why.
The behaviour spec, protocol reference and test plan are in [`ANDROID_PORT_PLAN.md`](ANDROID_PORT_PLAN.md); this file doesn't repeat them.
Agent rules are in [`AGENTS.md`](AGENTS.md).

Status: **M1–M5 and the Develop tab (`docs/DEVELOP_PLAN.md` M1–M9) implemented.** The remaining work is the
real-camera checklist (plan §10.3, plus the Develop checks in `docs/TASKS.md`) on a D70. Keep this file in sync with
the code as modules land.

---

## 1. System context

```
┌──────────────────────── Android phone (USB host) ────────────────────────┐
│                                                                          │
│   app (Compose UI, ViewModels, IntervalService)                          │
│      │                                                                   │
│      ▼                                                                   │
│   ptp-android (UsbPtpTransport, CameraConnector)                         │
│      │                                                                   │
│      ▼                                                                   │
│   ptp-core (PTP session, Nikon logic, intervalometer)  ◄── pure Kotlin   │
│      │                                                                   │
│      ▼                                                                   │
│   android.hardware.usb  (UsbDeviceConnection: bulk + interrupt)          │
└──────┼───────────────────────────────────────────────────────────────────┘
       │ USB OTG (D70: USB 1.1 full speed, 64-byte packets)
       ▼
   Nikon DSLR in PTP mode  (still-image interface: bulk IN, bulk OUT, interrupt IN)
```

The camera runs on its own battery. The phone only powers the bus. Photos are written to the camera's card.

---

## 2. Modules

| Module | Type | Package | Depends on | Owns |
|---|---|---|---|---|
| `ptp-core` | Kotlin/JVM library | `dev.shashinki.ptp`, `dev.shashinki.ptp.nikon` | `kotlinx-coroutines-core` | Wire codecs, `Session`, Nikon camera logic, exposure model, capture, intervalometer, `FakeCamera` |
| `ptp-android` | Android library (AAR) | `dev.shashinki.ptp.android` | `ptp-core`, `androidx.core` | USB transport, device discovery, permission, connector |
| `develop-core` | Kotlin/JVM library | `dev.shashinki.develop` | stdlib only | `.cube` parsing, LUT application with strength, film looks, in-memory JPEG metadata (EXIF/XMP) splicing |
| `app` | Android application | `dev.shashinki.app` | `ptp-core`, `ptp-android`, Compose, Hilt | UI, `CameraRepository`, `IntervalService`, notifications |

Dependencies only point downward:

```
app ──► ptp-android ──► ptp-core
 ├──────────────────────►┘
 └──► develop-core
```

- `ptp-core` and `develop-core` must never import `android.*`.
- `develop-core` knows nothing about PTP; it works on `IntArray` ARGB pixels and JPEG bytes. That keeps it testable on the JVM and ready for Kotlin Multiplatform (`commonMain`) later.
- `ptp-android` contains no UI and no Hilt. It is a plain library that another app could use.
- `app` is the only place with DI, Compose and Android services.

### 2.1 Layers inside `ptp-core`

```
dev.shashinki.ptp.nikon
  Intervalometer ─► NikonCamera ─► Exposure (pure model: values, format, step, match)
                        │
                        ├─► EventPump (thread → SharedFlow<PtpEvent>)
                        ▼
dev.shashinki.ptp
  Session (txid, Mutex, busy retry) ─► Transport / EventSource (interfaces)
  Container, Datasets (pure codecs)       ▲
                                           │ implemented by
                     UsbPtpTransport (ptp-android)   FakeCamera (ptp-core, nikon.fake)
```

| Layer | Responsibility | Knows about |
|---|---|---|
| Codecs (`Container`, `Datasets`) | Bytes ↔ typed values. Pure functions, no I/O. | Nothing else |
| `Transport` / `EventSource` | Move whole containers. Blocking calls. | Codecs |
| `Session` | Transactions: txid, phases, busy retry, serialization. Generic PTP. | Transport |
| `NikonCamera` | Nikon semantics: prop selection, locks, capture strategy, completion detection. | Session, Exposure |
| `Exposure` | The value model: sorting, display, nominal shutter snapping, step, match. Pure. | Nothing but its data |
| `Intervalometer` | Scheduling, late re-anchoring, error classification, summary. | A `shoot` function and a `MonotonicClock`, **not** the camera |

`Intervalometer` takes `shoot: suspend () -> CaptureResult` instead of a `NikonCamera`.
That keeps it testable with virtual time, and it can be reused for other capture sources later.

### 2.2 `ptp-core` source files

| File | Contents |
|---|---|
| `ptp/PtpException.kt` | `PtpException` base, `PtpTransportException`, `PtpTimeoutException`, `PtpProtocolException`, `PtpResponseException` |
| `ptp/Container.kt` | `Ptp` codes object, `Container` codec (`encode`, `decode`, `declaredLength`, `command`) |
| `ptp/Datasets.kt` | `DeviceInfo`, `PropDesc` + `PropForm`, `StorageInfo`, `ObjectInfo`, `PtpDateTime`, `DataType`, `DataReader`/`DataWriter`, `encodeValue`/`decodeValue` |
| `ptp/Transport.kt` | `Transport`, `EventSource`, `MonotonicClock` |
| `ptp/Session.kt` | `Session` (txid, mutex, IO dispatcher, busy retry), `TransactionResult`; storage and object operations (GetObjectHandles/Info, GetThumb, GetObject, GetPartialObject) |
| `ptp/nikon/NikonCodes.kt` | `Nikon` vendor codes and exposure props, `ExposureMode`, `NikonModels` |
| `ptp/nikon/NikonErrors.kt` | `ExposureException.*`, `CaptureException.*`, `TooManyFailuresException` |
| `ptp/nikon/Exposure.kt` | `Kind`, `Lock`, `Setting` (values, step, match), `Exposure`, `ExposureFormat` |
| `ptp/nikon/NikonCamera.kt` | `NikonCamera` (open, readExposure, setExposure, capture, listObjects, thumbnail, download), `EventPump`, `CaptureResult`, capability enums |
| `ptp/nikon/Card.kt` | `DownloadMethod`, `ObjectKind`, `CardObject`, `DownloadChunk`, `CardException.*` |
| `ptp/nikon/Intervalometer.kt` | `IntervalPlan`, `PlanProblem`, `IntervalEvent`, `IntervalSummary`, `IntervalStopper`, `runInterval`, `Intervalometer.isFatal` |
| `ptp/nikon/fake/FakeCamera.kt` | Emulated D70 (`Transport` + `EventSource`), operation counts and log for tests |
| `ptp/nikon/fake/FakeCard.kt` | `FakeCard` / `FakeObject`: the fake's card (a folder of files; captures add files from an injectable factory) |

Tests (JVM) are in `ptp-core/src/test/kotlin/dev/shashinki/ptp/{CodecTest,SessionTest,ObjectInfoTest}.kt` and `…/nikon/{ExposureFormatTest,NikonCameraTest,IntervalometerTest,CardTest}.kt`.

### 2.2a `develop-core` source files (`dev.shashinki.develop`)

| File | Contents |
|---|---|
| `Lut.kt` | `Lut` (sealed: `Lut3D`, `Lut1D`), `Lut3D.generate` / `identity` |
| `CubeParser.kt` | `.cube` reader (Adobe Cube LUT Specification 1.0), `CubeException.*` |
| `LutApplier.kt` | Applies a `Lut` to ARGB pixels at a strength: tetrahedral 3D, baked 1D; thread-safe for row bands |
| `FilmLooks.kt` | `FilmLook`: Golden 200, Emerald 400, Cine 800T, Silver 400 (evoking Kodak Gold 200, Fujifilm Superia 400, Kodak Vision3 500T/800T, Ilford HP5 Plus 400), generated as 33³ tables (D46) |
| `Tiff.kt` | `SparseBytes` (a file's loaded byte ranges), `Tiff` reader (both byte orders, relative base), `Ifd`, `TiffEntry`, `TiffException.Missing` naming the range to fetch |
| `NefExif.kt` | Rebuilds an EXIF APP1 segment from a NEF's IFD0 + EXIF IFD (values relocated, NEF image tags left out, Nikon MakerNote kept unless it overflows 64 KB) for exports of the embedded preview |
| `NikonRaw.kt` | `NikonDecoder` (linearization table, canonical Huffman trees, two-column predictors; 12-bit lossy/lossless), `NikonEncoder` (its lossless inverse, for tests and the demo), `RawImage`, `NikonCurve`, `RawException` |
| `RawDeveloper.kt` | `RawSettings` (exposure, warmth, highlights), `RawMeta`, `CameraColour` (D70 matrix → sRGB, daylight balance), `ColorBalance` (0100/0102/0103), `RawDeveloper` (half-size binning or bilinear full size → sRGB with a highlight shoulder), `RawSynth` (the reverse, for tests and the demo) |
| `NefRaw.kt` | `NefRaw.decode(nef)` → `DecodedNef` (raw data + colour meta); rejects decodes with over 1% out-of-curve samples |
| `TiffWriter.kt` | Writes TIFFs in either byte order (blobs and IFDs in call order); used by `NefExif` and the demo camera's NEFs |
| `NefLayout.kt` | `NefLayout.parse`: a NEF's thumbnail, embedded JPEG preview (size from its SOF), raw strip (compression, bits, CFA) and Nikon MakerNote fields; returns `NeedMore(offset, length)` until it has what it needs |
| `JpegMetadata.kt` | JPEG segments: read `ExifData`, read Orientation from a JPEG's or NEF's head (`orientation`), unlink the EXIF thumbnail, build EXIF and XMP APP1 segments, `splice` (D45) |

Tests (JVM): `develop-core/src/test/kotlin/dev/shashinki/develop/{CubeParserTest,LutApplierTest,FilmLooksTest,JpegMetadataTest,NefLayoutTest}.kt`.
Test fixtures (`src/testFixtures`, shared with the app's tests): `TiffWriter` and `TestNef`, a synthetic D70-shaped NEF.
`JpegMetadata` reads EXIF through the same `Tiff` reader.

### 2.3 `ptp-android` source files (`dev.shashinki.ptp.android`)

| File | Contents |
|---|---|
| `UsbIo.kt` | Internal `UsbIo` seam (bulk in/out, interrupt read, close) and `AndroidUsbIo` over `UsbDeviceConnection` + one `UsbRequest` |
| `UsbPtpTransport.kt` | `Transport` + `EventSource`: 16 KB chunked writes, ZLP, header-driven reassembly, stray-ZLP tolerance, fragmented interrupt events |
| `CameraDiscovery.kt` | `UsbMode`, `NikonUsbDevice`, `CameraDiscovery`; pure `classify` / `selectEndpoints` |
| `UsbPermission.kt` | Suspend `request(device)` with a dynamic `RECEIVER_NOT_EXPORTED` receiver and a mutable, package-explicit `PendingIntent` |
| `CameraConnector.kt` | `devices: StateFlow`, `detached: SharedFlow`, `requestPermission`, `open()` → `NikonCamera`; `ConnectException.*` |
| `AndroidClock.kt` | `MonotonicClock` over `SystemClock.elapsedRealtime()` |
| `res/xml/nikon_device_filter.xml` | `<usb-device vendor-id="1200" class="6" />` for the app's attach intent filter |

`UsbPtpTransport` only talks to `UsbIo`, so its framing is unit-tested on the JVM (17 tests) with a scripted pipe and a
packet-level bridge to `FakeCamera` (`src/test/…/SimulatedUsb.kt`) that also runs full `NikonCamera` sessions, including
capture confirmed through split interrupt packets. `AndroidUsbIo`, permission and the connector need a device.

### 2.4 `app` source files (`dev.shashinki.app`)

| Path | Contents |
|---|---|
| `ShashinkiApp.kt`, `MainActivity.kt` | Hilt application; single activity (`singleTop`, USB attach intent → `refreshDevices()`) |
| `di/AppModule.kt` | `@ApplicationScope` scope, `CameraConnector`, `MonotonicClock` (= `AndroidClock`), `NikonCamera.Config`; binds `CameraLink`, `SettingsStore`, `PresetStore` |
| `data/CameraLink.kt` | `AttachedCamera`, `CameraLink` seam, `UsbCameraLink` over `CameraConnector` (D19) |
| `data/CameraState.kt`, `data/CameraRepository.kt` | Connection state machine and the single owner of `NikonCamera` |
| `ui/AppRoot.kt` | State-driven screen choice, snackbar wiring |
| `ui/connect/*` | `ConnectScreen` + `ConnectViewModel` |
| `ui/shoot/*` | `ShootScreen` (header, Control / Interval / Log tabs, bottom bar or side rail), `ControlTab` (rows, picker sheet, locks, hint, shutter), `IntervalTab` (setup, countdown, stop confirmation, summary), `LogTab`, `ShootViewModel`, `IntervalViewModel`, `DurationText` (MM:SS field digits filled from the right, `m:ss` display, conversion of plans saved in the old free-text form) |
| `ui/components/*` | The design's building blocks: `AppBar`, `InstrumentButton`, `StepButton`, `BigField`, `ClockField` (digits shown through the `ClockMask` MM:SS transformation), `TextInput`, `CheckRow`, `Sheet`, `Toast`, `Meta`, `Rule`, `Summary` |
| `data/ShotJournal.kt` | In-memory list of this session's shots (single and interval), newest first, for the Log tab (D32) |
| `data/IntervalController.kt` | Runs plans, publishes `IntervalProgress`, stops on disconnect |
| `service/IntervalService.kt`, `service/IntervalNotifications.kt` | Foreground service, wake lock, notifications with Stop |
| `ui/UiText.kt`, `ui/ErrorMessages.kt` | Typed resource text; error and lock → message mapping |
| `ui/theme/Theme.kt` | Dark instrument palette, Departure Mono type scale, square shapes; exposed as `Shashinki.colors` / `Shashinki.type` and mapped onto Material 3 (D30) |
| `res/font/departure_mono.otf`, `res/font/dseg14_classic_regular.ttf`, `res/drawable/px_*.xml` | Departure Mono and DSEG14 Classic (both OFL), and pixel icons from the Memory set (Apache-2.0); notices in `licenses/` |
| `ui/shoot/SettingsDialog.kt`, `ui/shoot/SettingsViewModel.kt` | Settings sheet |
| `data/Settings.kt`, `data/ShotFeedback.kt` | `SettingsStore` (DataStore): keep screen on, vibrate, last plan, `DevelopMethod` (PREVIEW / RAW); vibration feedback |
| `data/Preset.kt`, `data/PresetResolver.kt`, `data/PresetStore.kt` | Preset model and built-ins; matching presets to the camera's offered values (D34); `PresetStore` (DataStore + JSON, D35) |
| `ui/shoot/Lcd.kt` | Camera-style header LCD and its `LcdReadout` formatting (D37) |
| `ui/shoot/PresetsSheet.kt`, `ui/shoot/PresetsViewModel.kt` | Presets sheet (save form, saved and built-in lists, in-place delete confirm) |
| `data/DemoCamera.kt` | Seam for the demo camera (`FakeCamera` factory); the app binds `RenderedDemoCamera` in `DemoModule` |
| `data/develop/CardPhoto.kt` | A Develop grid tile; NEF+JPEG pairing; lone NEFs developed from their embedded preview (`fromPreview`, D47); placeholders while details load (L1) |
| `data/develop/PhotoLibrary.kt`, `data/develop/ByteLru.kt` | Card listing, thumbnails and originals in memory only (D44), paused during interval runs (D41), trimmed on `onTrimMemory`, dropped on disconnect; each photo's EXIF Orientation from one 4 KB GetPartialObject of its head, so grid thumbnails show upright |
| `data/develop/RenderedDemoCamera.kt` | Demo card of rendered photos (Canvas → JPEG in memory) with D70-like EXIF and thumbnails; the portrait scene is a vertical shot (stored sideways, Orientation 6) |
| `data/develop/Developer.kt` | `ImageDecoder` seam and `AndroidImageDecoder` (subsampled, upright previews; thumbnails turned upright from the photo's Orientation) |
| `data/develop/LutStore.kt` | `LutStore` / `DataStoreLuts`: film looks first, then imported `.cube` files (validated, de-duplicated by SHA-256) in `filesDir/luts` with a JSON index in DataStore; parsed tables cached (~32 MB); `importSources(uris)` |
| `data/develop/PixelImage.kt` | `PixelImage` (ARGB pixels + size, box downscale, `oriented`), `RawRendering` (raw development in parallel row bands) and `LutRendering` (LUT in parallel row bands on `Dispatchers.Default`) |
| `ui/develop/DevelopTab.kt`, `ui/develop/DevelopViewModel.kt` | Develop tab (`DevelopActions` callbacks): card grid (badges, states, paused note, pull to refresh), download overlay, photo pane; steps Library → Picker → Editor with Back |
| `data/develop/GalleryExporter.kt` | `PhotoExporter` / `GalleryExporter`: full-size decode, LUT in 256-row bands, date stamp (if on) printed over the stored pixels as it shows upright, JPEG 95, EXIF spliced (thumbnail unlinked) + XMP look note, streamed into MediaStore `Pictures/Shashinki` (`IS_PENDING`, `DATE_TAKEN` from EXIF); "Original" without a stamp saved byte for byte; legacy file + insert on Android 8–9; `ExportException.*` |
| `data/develop/DateStamp.kt` | Date stamp setting (`DateStamp`: on/off, `StampPosition` corner, `StampFormat`), `Stamp` (text + corner + EXIF orientation) and `StampPainter`: DSEG14 in a date-back orange with a glow, sized from the image's short edge; on portrait photos (orientation 5–8) placed in the chosen corner of the camera's landscape frame and turned 90° with it, like a film date back; the editor preview and the export use the same painter, the export through the inverse of the EXIF Orientation |
| `ui/develop/Editor.kt` | Editor, fixed (no scrolling): compact header, the preview filling the free space (graded over the original at `alpha = strength`, D42; hold to compare, pinch zoom), a tab row choosing what the one slider adjusts (Strength; Exposure, Warmth, Highlights for raw sources; the tab is ViewModel state so it survives rotation), the slider with value and Reset, and a row with the look (tap to change) and Export; beside the photo on wide windows |
| `ui/develop/LutPicker.kt` | LUT picker: Original (no look: opens the editor without a LUT; a JPEG source exports its bytes unchanged, a raw source keeps its raw adjustments), film looks and imports rendered on the open photo (256 px, at most 2 renders at once), Import tile (system file picker), long-press delete with a confirm sheet |
| `res/mipmap-anydpi/ic_launcher*.xml`, `res/drawable/ic_launcher_*.xml` | Adaptive icon (lens aperture on amber) with a themed monochrome layer |

Tests (81): repository, controller, journal and ViewModel tests on the JVM with `FakeCameraLink` (real `NikonCamera` + `FakeCamera`,
real time), error-mapping and duration-parsing tests, Robolectric Compose tests of the stateless screens, and a Hilt +
Robolectric test of `IntervalService` (foreground start, wake lock held then released, Stop action, destroy),
plus settings persistence, the tab bar / side rail breakpoint and the stop and disconnect confirmations, and presets
(matching against the demo body's values, codec and store, ViewModel validation, the sheet), and the header LCD
(readout formatting, backlight toggle) with frames left read on connect and after each shot.

---

## 3. Key interfaces

These are the seams between modules. The full proposed API is in the plan §4.

```kotlin
interface Transport : AutoCloseable {      // ptp-core
    fun send(container: Container)         // blocking; sends a ZLP when needed
    fun receive(): Container               // blocking, reassembles multi-packet containers
    override fun close()                   // idempotent
}
interface EventSource {                    // optional; transports with an interrupt endpoint
    val hasEvents: Boolean
    fun readEvent(timeoutMs: Int): Container?   // null on timeout; one caller thread only
}
fun interface MonotonicClock {             // ptp-core
    fun nowMs(): Long                      // SystemClock::elapsedRealtime on Android; virtual in tests
}
```

`Transport` is deliberately blocking and container-level:
- the Android USB API (`bulkTransfer`) is blocking anyway;
- the session confines all calls to one thread, so suspend functions wouldn't add anything at this level;
- `FakeCamera` stays a simple request/response emulator.

Suspension begins at `Session`/`NikonCamera`, which move the blocking work onto their dispatcher.

---

## 4. Threading and concurrency

| Thread / dispatcher | Who runs there | Why |
|---|---|---|
| **PTP IO**: `Dispatchers.IO.limitedParallelism(1)` | Every `Session` transaction (`bulkTransfer` send/receive) | PTP allows one transaction at a time; one thread also makes txid ordering trivial |
| **Event pump**: a dedicated thread (`ptp-events`) | `EventSource.readEvent(500 ms)` loop → a `Channel(32, DROP_OLDEST)` that `capture()` drains, **and** a `MutableSharedFlow(extraBufferCapacity = 32, DROP_OLDEST)` exposed as `NikonCamera.events` | `requestWait` blocks and must only be called from one thread. Bulk and interrupt use separate kernel paths, so they don't interfere. The channel exists because a `SharedFlow` drops events when nobody is collecting (D12) |
| **Interval scope**: `IntervalService`'s `CoroutineScope` | Collecting `runInterval(...)` | Survives activity destruction; cancelled by Stop, detach or a fatal error |
| **Main** | Compose, ViewModels collecting `StateFlow` | Never blocks on USB |

Rules:
- `Session` holds a `Mutex` around each transaction, in addition to the single-thread dispatcher. Exposure changes during an interval are therefore safe: they queue behind the shot.
- Single shots are blocked in the UI while an interval runs (plan §7.4). The session would serialize them anyway, but they would disturb the schedule.
- Close order: stop the event pump (cancel the `UsbRequest`, join the thread for up to 2 s), then close the session, release the interface and close the connection.

---

## 5. Main flows

### 5.1 Connect

```
USB_DEVICE_ATTACHED intent / BroadcastReceiver
  → CameraConnector.devices: StateFlow<List<NikonUsbDevice>>   (VID 0x04B0; class 6 = PTP, class 8 = Mass Storage → hint)
  → requestPermission(device)            (implicit when launched from the attach intent)
  → open(device):                        (Mass Storage / no permission / no interface / claim failure → ConnectException)
      find Still Image interface + bulk IN/OUT + interrupt IN → openDevice → claimInterface(intf, force = true)
      → AndroidUsbIo → UsbPtpTransport → NikonCamera.open(transport, pid, Config(clock = AndroidClock)):
          OpenSession(1)   (0x201E SessionAlreadyOpen = OK)
          GetDeviceInfo    → capabilities: captureMethod, completionMethod, shutter prop
          start EventPump  (if interrupt endpoint)
  → CameraRepository: Connecting → Connected(info, exposure, busy=false)
```

Capabilities are decided **once at open**, from DeviceInfo, and stored as enums (`CaptureMethod`, `CompletionMethod`).
Later code switches on these enums and doesn't check op support again.

### 5.2 Transaction (inside `Session`)

```
lock mutex → send Command(txid) → [send Data] → [receive Data] → receive Response
  Response 0x2019 DeviceBusy → wait 1 s → retry once
  txid += 1 → unlock
```
`transactionOnce` skips the busy retry. It is used for polling (e.g. DeviceReady), where Busy is an expected answer.

### 5.3 Capture

```
drain stale events → InitiateCapture 0x100E (or Nikon 0x90C0)
  → map response (StoreFull / NoCard / OutOfFocus)
  → every 50 ms until shutter + 20 s:
       events: ObjectAdded / CaptureComplete → confirmed;  StoreFull → throw
       no event path → DeviceReady polling or fixed wait → unconfirmed
  → poll DeviceReady until not busy (card write done)
  → CaptureResult(confirmed, handle?, durationMs, note?)
```
"Unconfirmed" is a result with a warning, not an exception. Details: plan §7.2.

### 5.4 Intervalometer

`runInterval(plan, clock, stopper, shoot)` is a **cold `Flow<IntervalEvent>`**: collecting it starts the run.
There are two ways to end it early:
- **`IntervalStopper.stop()`** (the Stop button): a shot in flight finishes and counts, then the flow emits `Finished(cancelled = true)` and completes.
- **Cancelling the collector** (scope death, detach): stops at once, with no `Finished`. A cancelled flow can't emit (D11).

```
base = now + delay
for i in 0 until count:
    emit Waiting(i, nextAt = base + i·every); wait until then, or until stop → Finished(cancelled)
    start = now; if i > 0 && start − due > 500 ms → late, base = start − i·every   (re-anchor, no burst)
    result = shoot()  → classify error: fatal → stop;  non-fatal → count (3 in a row → stop)
    emit Shot(...);   stop requested → Finished(cancelled)
emit Finished(summary)
```

### 5.5 App state

```
UsbManager broadcasts ─► CameraConnector ─► UsbCameraLink (CameraLink) ─► CameraRepository (@Singleton)
                                                                            ├─ StateFlow<CameraState>
                                                                            │    NoCamera | NeedsPermission(camera, denied)
                                                                            │    | Available(camera) | MassStorage(camera)
                                                                            │    | Connecting(name) | Connected(info, exposure, busy)
                                                                            │    | Failed(error, camera) | Lost
                                                                            ▲
IntervalController (@Singleton) ── runInterval { repository.capture() } ──┘
   └─ StateFlow<IntervalProgress>  (running, current, taken/failed/late, nextAtMs, log, summary)
        ▲ run(plan) called from
IntervalService (foreground connectedDevice + partial wake lock; plain started service in demo mode)
ConnectViewModel / ShootViewModel / IntervalViewModel ◄── collect ── repository + controller
```

- `CameraRepository` is the **only** holder of the `NikonCamera`. ViewModels and the service go through it.
- It connects **automatically** when a PTP camera with permission appears; without permission it shows `NeedsPermission`;
  after a manual disconnect it shows `Available` instead of reconnecting. A `Failed` state for a device stays until `retry()`.
- `guard {}` wraps camera calls: a `PtpTransportException`/`PtpProtocolException` closes the camera and sets `Failed`;
  other errors (capture, exposure) are rethrown for the screen to show.
- The camera is **closed before** the next state is published, so `NoCamera` means the interface is released.
- `DevicePropChanged` events (e.g. the mode dial turned) trigger a debounced exposure re-read.
- **Demo mode** opens `FakeCamera` through the real `NikonCamera`, so the whole stack above the transport runs unchanged.
  Its card holds rendered photos (`RenderedDemoCamera`), and each demo shot renders a new one.
- **Card (Develop):** `CameraRepository.listObjects` / `objectInfo` / `thumbnail` / `download` go through `guard {}`, and
  `objectsAdded` forwards ObjectAdded handles; `bodyShots` carries those that arrive outside an app capture and its
  2 s grace (`APP_SHOT_GRACE_MS`), i.e. shots taken with the body's shutter button (D49). `PhotoLibrary` (`@Singleton`) lists on connect, progressively (L1):
  one GetObjectHandles shows placeholder tiles at once, then a loader reads each ObjectInfo (about 260 ms each on the
  D70 ✅) with the tiles on screen first; details are kept for the session, so a refresh reads only new handles.
  ObjectAdded puts a placeholder at the top at once, keeps thumbnails (~4 MB) and the last 3 originals in memory only, and clears on
  disconnect (D44). A lone NEF's "original" is its embedded JPEG preview: the library reads the NEF's 64 KB head,
  then only the ranges `NefLayout` and `NefExif` ask for, downloads the preview's bytes (about 0.9 s on the D70,
  against 6.3 s for the whole NEF) and splices in the rebuilt EXIF (D47). Without GetPartialObject it downloads the
  whole NEF and slices it. With **Settings → Develop NEFs from → Raw data** (D48), `downloadRaw` fetches the whole NEF
  of a lone NEF or a NEF+JPEG pair, `DevelopViewModel` decodes it (`NefRaw`), renders a half-size preview
  (`RawRendering`), re-renders it on raw slider changes (debounced 120 ms) and exports full size through
  `GalleryExporter.exportRaw`; undecodable raw data falls back to the preview with a message. While an interval runs it makes no card reads; cached data still serves, and added files are read
  when the run ends (D41). A download in progress stops after its chunk when a run starts.
- `IntervalService` owns the run's lifetime: it calls `IntervalController.run(plan)` in its own scope, holds a partial
  wake lock bounded to plan total + 5 min, shows an ongoing notification (system chronometer countdown, camera battery,
  **Stop** action) and posts a summary. The UI only observes `IntervalProgress`, so it can be destroyed and reattach later.
- `IntervalController.run` watches `CameraState`: if the camera leaves `Connected` during a wait, the run stops at once
  with "camera disconnected" instead of waiting for the next shot to fail. Every 10 shots it re-reads the exposure,
  which refreshes the camera battery and keeps the USB session active (plan §12 keep-alive).
- Single shots are blocked while a run is active; exposure changes are allowed (serialized by the session).
- On `ACTION_USB_DEVICE_DETACHED`: close the camera and set `Lost` ("Camera disconnected"); the run stops as above.
  Plugging the camera back in reconnects automatically. Any in-flight `bulkTransfer` returns −1, which becomes a fatal `PtpTransportException`.

### 5.6a Develop data flow

```
NikonCamera ─ listObjects / thumbnail / download (GetPartialObject chunks, D39)
   ▲ guard {}                                   ObjectAdded ─► CameraRepository.objectsAdded
CameraRepository ◄──────────── PhotoLibrary (@Singleton, memory only, D44; paused during runs, D41)
                                   │ LibraryState, thumbnails, originals (last 3)
                                   ▼
LutStore (film looks + filesDir/luts) ─► DevelopViewModel ◄─ ImageDecoder (BitmapFactory → PixelImage)
                                   │ picker previews (256 px) and graded preview (1280 px) via LutRendering
                                   ▼
                              PhotoExporter (GalleryExporter): full-size LUT, JPEG 95, EXIF + XMP splice (D45)
                                   ▼
                              MediaStore Pictures/Shashinki
```

Threading: card reads run on the PTP IO thread like every transaction; decoding and LUT work run on
`Dispatchers.Default` (LUTs in parallel row bands); exports run in the application scope.

### 5.6 App UI

- `AppRoot` picks the screen from `CameraState`: `ShootScreen` while `Connected`, `ConnectScreen` otherwise (D20).
- Screens are **stateless** composables (`state` + callbacks); `…Route`/`AppRoot` wire them to Hilt ViewModels.
- `ShootViewModel` keeps **pending** values for ± taps and applies them after 400 ms of quiet (picker selections apply at once);
  every change is followed by a full exposure re-read. A refused aperture change turns on the lens-ring hint.
- Errors and locks become `UiText` (`describeError`, `describeLock`) and are resolved from `strings.xml` (plan §9.3).
- **Design** (the `redesign` prototype): dark only, Departure Mono everywhere, hairline rules instead of cards,
  uppercase metadata labels, one accent colour for the shutter, recording and errors (D30).
- **Tabs:** the Shoot screen has Control, Interval, Log and Dark Room tabs held in `rememberSaveable` state (D31),
  hoisted to `ShootRoute` so a new shot can switch to the Dark Room (D49).
- **Open after shot** (D49, **Settings → Open each shot in the Dark Room**: Off / App / App + body): a confirmed
  single shot (`ShootViewModel.capture`) and, with App + body, each `CameraRepository.bodyShots` handle go out on
  `ShootViewModel.openInDarkRoom` (conflated: the latest shot wins). `ShootRoute` switches to the Dark Room tab and
  calls `DevelopViewModel.openCaptured`, which waits for the tile with `PhotoLibrary.awaitPhoto` (up to 10 s; a NEF
  waits up to 1.5 s for its JPEG, and so does a JPEG with the raw method) and opens it in the LUT picker. An open photo
  is replaced, except during an export, when the shot is only offered in a snackbar. Back from that picker returns to
  Control (`DevelopUiState.fromShot`). Interval shots never open.
  Dark Room is `ShootTab.DEVELOP` / `ui/develop` in the code; tab labels wrap to two lines in the rail if needed.
- **Dark Room tab:** a grid of the card's photos (thumbnails, `RAW` / `NEF+JPG` badges, newest first). Tapping a JPEG
  downloads it into memory with a progress overlay (Cancel), then opens the photo pane; a lone NEF explains why it
  can't be developed. Back steps editor → picker → grid (`BackHandler`). Wide windows show grid | photo side by side.
  `DevelopViewModel` is activity-scoped, so leaving the tab keeps the step; a disconnect returns to the grid.
  The picker renders each LUT on a 256 px copy of the photo as cells appear; imports go through the system file
  picker (`OpenMultipleDocuments`, any type, since `.cube` has no MIME type) and report a summary in the snackbar.
  Choosing a LUT renders the photo (≈1280 px) through it once at full strength; the editor draws that over the
  original with the slider as alpha (D42), so dragging is a redraw. The photo, LUT and strength survive process
  death through `SavedStateHandle` (the photo is downloaded again).
  **Export** runs in the application scope with its own copy of the original, shows progress in place of the button,
  and ends with a toast whose **Open** shows the photo in the gallery app. Android 8–9 ask for
  `WRITE_EXTERNAL_STORAGE` (manifest `maxSdkVersion="28"`) on the first export; from 10, MediaStore needs no permission.
- **Header LCD** (D37): a camera-style top display under the wordmark and model. It shows shutter, aperture and ISO in
  14-segment digits (DSEG14 Classic, OFL; `~` draws the unlit segments behind them) (pending ± values, blinking while written or exposing), and a status line with the mode,
  PTP, WR (writing) and `INT 003/010` flags, a four-bar battery (blinking below 20%) and frames left. Tapping it
  toggles an amber backlight (saveable UI state). In landscape it shares the one-line header: the wordmark and model
  are hidden; the flags give way first if space is still short. The header's only action is Settings: Disconnect
  moved into the Settings sheet (formerly Eject in the header), so a stray tap can't end a session.
  The Dark Room tab hides the LCD (it's about the card's photos, not the camera's settings); in landscape the wordmark
  and model take its place.
- **Adaptive layout:** below 600 dp, or in portrait, a bottom tab bar; from 600 dp in landscape a side rail, and each tab
  splits into two columns (exposure | shutter, setup | plan, countdown | progress, two-column log). Sheets slide in from
  the bottom in portrait and from the right in landscape.
- **Sheets** (`Sheet`) run in their own dialog window so any composable can open one; they draw their own scrim and
  animate out before dismissing. Used for the value picker, the stop confirmation and settings.
- **Confirmations:** stopping a run, or disconnecting (Settings → Camera → Disconnect) during one, asks first (the
  shot in flight still finishes); the disconnect confirmation is in place in the Settings sheet.
- **Settings** (a sheet from the header, stored with DataStore): how NEFs are developed (camera preview or raw data),
  keep the screen on while shooting (default on), Disconnect (in a Camera section, with the camera details),
  vibrate on each shot (`ShotFeedback`, used by single shots and interval runs), and the last started plan, which
  pre-fills the intervalometer fields.
- **Presets** (a sheet from the Exposure and Intervalometer section heads): save the current exposure and/or interval
  (every + count; the delay is not part of a preset) under a unique name, apply, or delete with an in-place confirm.
  Built-ins are listed only if the camera offers all their values; saved presets that don't fit stay listed with Apply
  disabled and the reason, as do presets whose values the mode dial locks (D34). Applying goes through
  `ShootViewModel.select` per changed value and `IntervalViewModel.applyPreset`; it is blocked during a run (D36).

---

## 6. Error model

```kotlin
abstract class PtpException : Exception
  ├─ PtpTransportException       // USB I/O failure, −1, detach        → fatal
  │    ├─ PtpTimeoutException    // read timeout                        → fatal
  │    └─ ConnectException       // ptp-android: NoPermission, MassStorageMode, NoPtpInterface, OpenFailed, ClaimFailed
  ├─ PtpProtocolException        // malformed container or dataset     → fatal
  ├─ PtpResponseException(op, code) // non-OK response not mapped below → non-fatal
  ├─ ExposureException(kind)     // all non-fatal
  │    ├─ NotSupported           // no property for this setting
  │    ├─ Locked(lock)           // read-only (checked before sending)
  │    ├─ NotOffered(value, offered) // not in the PropDesc list
  │    ├─ Refused(code)          // 0xA004 / 0x200F from the camera
  │    ├─ NoMatch(text, offered) // match(): nothing within 6%
  │    └─ Unparseable(text)
  ├─ CardException              // Develop tab; never part of an interval run
  │    ├─ NotSupported           // no object operations on this body
  │    ├─ ObjectGone(handle)     // 0x2009: deleted on the camera
  │    └─ NoCard                 // 0x2013, or no inserted storage
  └─ CaptureException
       ├─ StoreFull              // fatal
       ├─ NoCard                 // fatal
       ├─ NoCapture              // no capture op on this body; fatal
       └─ OutOfFocus             // 0xA002; non-fatal
TooManyFailuresException(failures)  // ends an interval run after 3 non-fatal failures in a row

// app (Develop): ExportException.{OutOfMemory, NoSpace, PermissionDenied, WriteFailed};
// develop-core: CubeException.{MissingSize, SizeOutOfRange, Both1DAnd3D, WrongEntryCount, BadNumber, BadDomain, TooLarge}
```

Non-error states are typed too: `Lock` (`ReadOnly`, `Unreadable`, `ModeDial(kind, mode)`), `PlanProblem`
(`Bulb`, `CountTooLow`, `IntervalNotPositive`, `NegativeDelay`, `IntervalTooShort(minimum)`) and `Unconfirmed`
(`ASSUMED_AFTER_WAIT`, `CAMERA_READY_AGAIN`, `TIMED_OUT`).

- The **library** decides what is fatal: `Intervalometer.isFatal(e)`, following plan §7.4. Anything that isn't a known non-fatal type (including unknown exceptions) is fatal.
- The **app** maps exceptions and these types to `strings.xml` messages (plan §9.3). Library messages and `Lock.describe()` are English, for logs and tests only.

---

## 7. Testing strategy

| Level | Where | Uses |
|---|---|---|
| Codecs, Exposure, Session | `ptp-core/src/test` | Plain JUnit |
| NikonCamera, capture paths | `ptp-core/src/test` | `FakeCamera` with configurable event path (interrupt / CheckEvent / none), capture op, DeviceReady, busy answers and failures. Real time with short `NikonCamera.Config` timings, because the event pump is a real thread |
| Intervalometer | `ptp-core/src/test` | `kotlinx-coroutines-test` virtual time + fake `MonotonicClock`, Turbine |
| Transport, permission, device filter | `ptp-android/src/test` (Robolectric) or `androidTest` | Mocked `UsbDeviceConnection` |
| UI | `app/src/androidTest` | Compose UI tests with `FakeCamera` through the repository |
| Service | `app/src/androidTest` | Start a plan, stop from the notification, check the wake lock is released |
| Hardware | Manual, plan §10.3 | A real D70 |

`FakeCamera` lives in **main** (not test) sources of `ptp-core`, because the app's demo mode uses it too.
It implements `Transport` + `EventSource` and emulates a D70 at the container level, so everything above the transport is tested exactly as it runs in production.

---

## 8. Decisions

| # | Decision | Reason | Alternatives rejected |
|---|---|---|---|
| D1 | Pure Kotlin (plan option A) | Small code base; native coroutines/Flow; easy JVM tests; no NDK | Native PTP core over libusb (NDK, JNI per packet, custom libusb build) |
| D2 | Pure-Kotlin `ptp-core` module | JVM tests; KMP later is mechanical | Single Android module |
| D3 | Raw USB host API, not `MtpDevice` | `MtpDevice` can't set props, capture or send vendor ops | — |
| D4 | Blocking `Transport`, suspending `Session` | Matches `bulkTransfer`; one IO thread keeps ordering simple | Suspend transport |
| D5 | Dedicated event-pump thread + `SharedFlow` | `requestWait` must have a single caller; events must not be lost during a transaction | Polling CheckEvent only (kept as a fallback) |
| D6 | Intervalometer as a cold `Flow`, taking a `shoot` lambda | Cancellation = stop; testable with virtual time; decoupled from the camera | Callback/state machine object |
| D7 | Foreground service (`connectedDevice`) + partial wake lock | Keeps running with the screen off; Doze doesn't throttle it | `AlarmManager` (exact-alarm permission, unnecessary) |
| D8 | `minSdk 26` | `requestWait(timeout)`; clean foreground-service baseline | Lower minSdk with a polling event path |
| D9 | Capabilities resolved once at open, as enums | Same code path for every body; easy to test each path | Checking op support at every call |
| D10 | Package root `dev.shashinki` | Neutral, matches the repo name | Plan placeholder `dev.<you>.nikonptp` — change before publishing if you want an owned domain |
| D11 | Graceful stop through `IntervalStopper`; collector cancellation is a hard stop | The plan wants a `Finished(cancelled)` summary, but a cancelled flow can't emit. The stopper also lets an in-flight shot finish and count | Cancellation only (no summary); `withContext(NonCancellable)` emit (violates flow invariants) |
| D12 | Event pump feeds a bounded `Channel` (for capture) and a `SharedFlow` (for observers) | A `SharedFlow` with no collector drops events, so capture couldn't drain them | `SharedFlow` alone (plan §7.3 wording) |
| D13 | Typed `Lock`, `PlanProblem`, `Unconfirmed` instead of strings | AGENTS rule 4; the app localizes them | Strings as in plan §4 |
| D14 | API differences from plan §4: `setExposure` returns the read-back value; `close()` is `suspend` (sends CloseSession), so `NikonCamera` isn't `Closeable`; `Transport` extends `AutoCloseable`; `runInterval` takes an `IntervalStopper` | Plan §7.1 asks for a re-read after set; closing needs a transaction | Blocking `close()` with `runBlocking` |
| D15 | `ptp-core` uses `explicitApi()` and JDK 17 toolchain | Public library: every public declaration is deliberate | — |
| D17 | `UsbIo` seam between `UsbPtpTransport` and the Android USB API | Framing (chunks, ZLPs, reassembly, split events) is the risky part and is now tested on the JVM, without Robolectric | Robolectric shadows for `UsbDeviceConnection` (incomplete); testing only on hardware |
| D18 | Timeouts and I/O errors are both `PtpTransportException` on Android | `bulkTransfer` returns −1 for both, so they can't be told apart | Guessing from elapsed time |
| D19 | `CameraLink` interface between `CameraRepository` and `CameraConnector` | `NikonUsbDevice` wraps `UsbDevice`, which can't be built on the JVM; the seam makes the repository fully testable with `FakeCamera` | Robolectric `ShadowUsbManager` |
| D20 | Screen choice driven by `CameraState`, no Navigation library | Two screens whose visibility *is* the connection state; a back stack would let users navigate to a Shoot screen without a camera | Navigation Compose (plan §3.1) — revisit if Settings (M5) needs a back stack |
| D21 | Robolectric runs on SDK 34 | Robolectric's SDK 35+ sandboxes need Java 21 and the toolchain is JDK 17 | Moving the whole build to JDK 21 |
| D22 | `compileSdk` 37.2 (`release(37) { minorApiLevel = 2 }`) | Compose 1.13 requires compiling against 37.1+ | — |
| D23 | Demo runs use a plain started service, real cameras a `connectedDevice` foreground service | Android 14+ only allows that type with a USB (or similar) permission, which the demo has no device for | `specialUse` type (needs Play justification); `shortService` (3 min limit) |
| D24 | Exposure re-read every 10 interval shots | Refreshes the battery warning and doubles as the plan's keep-alive without a separate timer | 30 s keep-alive timer |
| D25 | `CameraState.Lost` after an unplug, cleared by the next attach | "Camera disconnected" (plan §9.3) needs to be visible after the run stops; plain `NoCamera` would hide why | Reusing `Failed` (blocks auto-reconnect) |
| D26 | Two-pane breakpoint at 600 dp with `BoxWithConstraints` (two panes superseded by D31; the 600 dp breakpoint stays) | Matches Material's medium width class without the adaptive library; covers tablets and landscape phones | `material3-adaptive` window size classes |
| D27 | Settings as a dialog, not a screen (now a sheet, D33) | Two switches don't justify navigation (keeps D20) | A Settings destination with Navigation Compose |
| D28 | Lint ignores test sources | Lint intermittently crashes analysing the Kotlin tests (internal lint bug); production code stays covered with `abortOnError` | Disabling lint in parallel builds |
| D29 | Release signing from an untracked `keystore.properties`; unsigned otherwise | No secrets in git (AGENTS rule 9) | Environment variables only |
| D16 | `FakeCamera` emulates exposure and capture only (no tone-curve ops) and also refuses ISO changes in scene modes | Curves are out of scope for v1; matches the plan's lock table | Emulating the curve ops now |

| D30 | Dark-only "instrument" theme with Departure Mono, replacing Material dynamic colour | The redesign prototype; one consistent look in the field and at night; the pixel font suits the exposure readouts | Keeping dynamic colour with a custom font only |
| D31 | Control / Interval / Log tabs in local saveable state (supersedes D26's two panes; keeps D20) | The prototype's structure; tabs are views of one connected camera, so no back stack is needed | Navigation Compose destinations |
| D32 | `ShotJournal`: in-memory, process-lifetime log of every shot, recorded by `ShootViewModel` and `IntervalController` | The Log tab lists single and interval shots together; nothing is downloaded, so there are no file names | Persisting the log (DataStore/Room); reading object handles from the camera |
| D33 | `Sheet` in a `Dialog` window with its own scrim and slide animations | Opens from any composable, handles Back and IME, and becomes a side panel in landscape | `ModalBottomSheet` (no side variant); an overlay hoisted to the screen root |
| D34 | Presets store exposure as display text (`f/5.6`, `1/250`, `25"`, `ISO 400`) and resolve it with `Setting.match` (6% tolerance) when listed and applied | Raw values differ between bodies (0x500D in 1/10000 s vs 0xD100 num/den); one call both maps to the body's raw value and answers "does this camera offer it?", with no `ptp-core` change | Storing raw values; storing magnitudes behind a new `ptp-core` API |
| D35 | Saved presets as one JSON string (`org.json`) in their own Preferences DataStore; IDs from `UUID` | A short list that is always read whole; no new dependency or serialization plugin | Proto DataStore; Room; `kotlinx.serialization` |
| D36 | Presets can't be applied during an interval run; saving and deleting still work | As in the prototype: the interval fields are read-only during a run, and one tap shouldn't change the exposure mid-run (± stays allowed, as before) | Applying only the exposure part during a run |
| D37 | Header LCD replaces the status line (live dot, `REC`, battery); frames left come from standard GetStorageIDs/GetStorageInfo (FreeSpaceInImages), read on connect, after each shot and on re-read, and treated as a readout only (errors keep the last value) | The prototype's design; frames left is what a photographer checks on the body's own LCD, and the ops are standard PTP (rule 8) | Leaving card space out (the earlier redesign choice); counting shots this session instead |
| D38 | Shutter uses Nikon 0xD100 (num/den) when the body offers it, and 0x500D otherwise; a 0x500D reading two speeds share is shown as both (`1/8000\|6400`) | 0x500D counts in 1/10000 s, so the D70 reports 1 at 1/8000 and 1/6400 and writes resolve to the slower speed; the D70 also offers 0xD100 with all 55 speeds exact (✅ raw dump). This reverses the plan's order (0x500D first) | Keeping 0x500D first and labelling shared values as the slower speed |

| D39 | Card reads through `NikonCamera` with a `DownloadMethod` (PARTIAL: GetPartialObject 0x101B in 512 KB chunks; WHOLE: GetObject 0x1009) resolved at open | USB 1.1 transfers take seconds. Chunks let a capture interleave, allow cancellation between chunks, and give exact progress | Always GetObject (blocks the session for seconds); a streaming `Transport` API (a larger change to a blocking interface) |
| D40 (superseded by D47) | The Develop tab develops JPEG objects only. A NEF+JPEG pair uses the JPEG; a NEF on its own is listed but disabled. `ObjectKind` classifies by format code and extension | Android can't decode NEF, and a RAW decoder has licence and size costs. Bodies may report NEF as 0x3000 | Developing the NEF's embedded preview (small on the D70; to be confirmed) |
| D43 | New pure-Kotlin `develop-core` module for `.cube` parsing, LUT application, film looks and JPEG metadata splicing | JVM-testable, no Android, and it keeps image processing out of `ptp-core` (which is about PTP) | Putting it in `app` (Robolectric-only tests); in `ptp-core` (wrong responsibility) |
| D45 | Export metadata: the original EXIF APP1 segment is spliced verbatim into the new JPEG, with IFD1 (the old thumbnail) unlinked; the LUT and strength go in an XMP segment | Keeps every camera tag, including the MakerNote, with no temp file and no EXIF rewriter | `ExifInterface.saveAttributes` (needs a file or descriptor and writes a temp file; a tag whitelist drops the MakerNote) |
| D46 | Four built-in film looks generated in code under generic names that allude to the film they evoke (Golden 200, Emerald 400, Cine 800T, Silver 400; first set Portrait 400, Slide 50, Cine 500T, Mono 400, replaced at the user's request). Grain and halation aren't colour mappings, so they aren't part of a LUT | Rule 8 (no third-party LUT files). Generic names avoid implying a film maker's endorsement or a measured emulation | Shipping downloaded film LUTs; naming them after film stocks |
| D41 | Card reads pause during an interval run; photos already in memory stay editable | Keeps shots on schedule (the 500 ms late threshold); the session has no priorities | Allowing reads between shots (a GetObjectInfo burst or a chunk could still delay a shot) |
| D44 | Photo data lives only in memory: thumbnail LRU (~4 MB), the last 3 originals, previews; all cleared on disconnect and trimmed under memory pressure. Only imported LUTs and the gallery export touch storage | Photos are read live from the camera; nothing goes stale or is left behind on the phone. Peak about 55 MB during an export | A disk cache in `cacheDir` (avoids re-downloads, but leaves copies and needs a "clear" setting) |
| D42 | The strength slider's preview is the full-strength render drawn over the original at `alpha = strength`; the export applies the same blend per pixel (`LutApplier` strength) | The blend is linear in 8-bit sRGB, so the two agree within one level (tested); the slider never re-renders | Re-rendering on every slider change (janky at 1280 px); a GPU shader (API 33+ or GL plumbing) |
| D47 (supersedes D40) | A lone NEF is developed from its embedded JPEG preview (full size, 3008×2000, on the D70 ✅), read by byte range with GetPartialObject; the NEF's EXIF is rebuilt into the preview (`NefExif`), keeping the MakerNote | Reuses the whole JPEG pipeline; reads about 1/7 of the file over USB 1.1; no raw decoder needed for full-size exports | Downloading the whole NEF for its preview; a raw decoder first (stage B, after the decision gate) |
| D48 | Raw development (stage B) is an option next to the preview (D47), chosen in Settings; the decoder and colour pipeline are pure Kotlin in `develop-core`, D70 first (colour matrix from public data, white balance from ColorBalance 0103, centred crop to the preview's size, bilinear demosaicing for export and 2×2 binning for previews) | The user keeps the fast path and opts into latitude; JVM-testable, no NDK, no LGPL obligations (rules 1, 8); a failed decode falls back to the preview | LibRaw through the NDK; raw only; AHD demosaicing now (slower, can follow if bilinear shows artefacts) |
| D49 | A new single shot can open in the Dark Room's LUT picker (a Settings choice, off by default). App shots are known from `capture()`'s result; body shots are ObjectAdded events outside an app capture and a 2 s grace after it (the grace covers a NEF+JPEG shot's late second file). The tile is found through the library (`awaitPhoto`) rather than built from the handle, and the Shoot tab is hoisted to the route so it can switch tabs | Two taps from shot to export; reuses the progressive listing, pairing and `select` (download, raw method, saved state); interval runs are excluded (card reads are paused, D41) | Downloading the shot as part of the capture (couples capture to Develop, and blocks the session); a "last shot" button only; telling body shots apart by a missing CaptureComplete (not every body sends it for app shots either) |

Add new decisions at the end. Don't rewrite old ones; mark them "superseded by D*n*".

---

## 9. Extension points (not in v1)

- **Tone curves:** a new `ptp-curves` module on top of `ptp-core`'s `Session`: header codec, LUT generator, `.ntc` parser and the 0x90C5/0x90C6 transfer. Document the curve header, LUT and `.ntc` formats in `docs/PROTOCOL.md` first. Nothing in v1 should block it: `Session` must support data-out phases of 0x844 bytes and arbitrary vendor op codes.
- **Exposure ramping:** a policy between shots in the intervalometer. It can call `setExposure` because the session is shared.
- **RAW development:** decode NEF (or its embedded preview) for the Develop tab (D40). Needs a decoder with a compatible licence.
- **Desktop target:** move `ptp-core` to KMP `commonMain` and add a usb4java `Transport`.
- **Other bodies:** add PIDs to the model table. All behaviour is already capability-driven (0xD100 shutter, 0x90C0 capture, CheckEvent/DeviceReady completion).
