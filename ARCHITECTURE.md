# Architecture

This document describes how Shashinki is structured and why.
The behaviour spec, protocol reference and test plan are in [`ANDROID_PORT_PLAN.md`](ANDROID_PORT_PLAN.md); this file doesn't repeat them.
Agent rules are in [`AGENTS.md`](AGENTS.md).

Status: **design, nothing implemented yet.** Keep this file in sync with the code as modules land.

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
| `app` | Android application | `dev.shashinki.app` | `ptp-core`, `ptp-android`, Compose, Hilt | UI, `CameraRepository`, `IntervalService`, notifications |

Dependencies only point downward:

```
app ──► ptp-android ──► ptp-core
 └──────────────────────►┘
```

- `ptp-core` must never import `android.*`. That keeps it testable on the JVM and ready for Kotlin Multiplatform (`commonMain`) later.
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

---

## 3. Key interfaces

These are the seams between modules. The full proposed API is in the plan §4.

```kotlin
interface Transport : Closeable {          // ptp-core
    fun send(c: Container)                 // blocking
    fun receive(): Container               // blocking, reassembles multi-packet containers
}
interface EventSource {                    // optional; transports with an interrupt endpoint
    val hasEvents: Boolean
    fun readEvent(timeoutMs: Int): Container?   // null on timeout
}
interface MonotonicClock {                 // ptp-core
    fun nowMs(): Long                      // SystemClock.elapsedRealtime() on Android; virtual in tests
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
| **Event pump**: a dedicated thread | `EventSource.readEvent(500 ms)` loop → `MutableSharedFlow(replay = 0, extraBufferCapacity = 32, DROP_OLDEST)` | `requestWait` blocks and must only be called from one thread. Bulk and interrupt use separate kernel paths, so they don't interfere |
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
  → open(device):
      openDevice → claimInterface(intf, force = true) → find bulk IN/OUT + interrupt IN
      → UsbPtpTransport → NikonCamera.open(transport, pid):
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

`runInterval(plan, clock, shoot)` is a **cold `Flow<IntervalEvent>`**: collecting it starts the run, and cancelling the collector stops it.

```
base = now + delay
for i in 0 until count:
    emit Waiting(i, nextAt = base + i·every); delay until then
    start = now; if i > 0 && start − due > 500 ms → late, base = start − i·every   (re-anchor, no burst)
    result = shoot()  → classify error: fatal → stop;  non-fatal → count (3 in a row → stop)
    emit Shot(...)
emit Finished(summary)            (also on cancellation; a successful in-flight shot is counted)
```

### 5.5 App state

```
UsbManager broadcasts ─► CameraConnector ─► CameraRepository (@Singleton)
                                              ├─ StateFlow<CameraState>
                                              │    Disconnected | NeedsPermission | Connecting
                                              │    | Connected(info, exposure, busy) | Error(kind, message)
                                              └─ StateFlow<IntervalProgress>
                                                       ▲ published by IntervalService
ShootViewModel / ConnectViewModel ◄── collect ── CameraRepository
IntervalService (foreground, connectedDevice, partial wake lock) ── collects runInterval()
```

- `CameraRepository` is the **only** holder of the `NikonCamera`. ViewModels and the service go through it.
- `IntervalService` owns the run's lifetime. The UI only observes `IntervalProgress`, so it can be destroyed and reattach later.
- On `ACTION_USB_DEVICE_DETACHED`: cancel the run, close the camera, set `Disconnected`. Any in-flight `bulkTransfer` returns −1, which becomes a fatal `PtpTransportException`.

---

## 6. Error model

```kotlin
sealed class PtpException : Exception()
  ├─ PtpTransportException     // USB I/O failure, −1, detach        → fatal
  ├─ PtpTimeoutException       // read timeout                        → fatal
  ├─ PtpResponseException(code)// non-OK response not mapped below   → non-fatal
  ├─ ExposureException
  │    ├─ Locked(reason)       // mode dial / read-only (checked before sending)
  │    ├─ NotOffered(offered)  // value not in the PropDesc list
  │    └─ Refused(code)        // 0xA004 / 0x200F from the camera
  └─ CaptureException
       ├─ StoreFull            // fatal
       ├─ NoCard               // fatal
       ├─ NoCapture            // no capture op on this body; fatal
       └─ OutOfFocus           // 0xA002; non-fatal
```

- The **library** decides what is fatal (`val fatal: Boolean` or a classifier in `Intervalometer`), following plan §7.4.
- The **app** maps exceptions to `strings.xml` messages (plan §9.3). The library contains no user-facing copy.

---

## 7. Testing strategy

| Level | Where | Uses |
|---|---|---|
| Codecs, Exposure, Session | `ptp-core/src/test` | Plain JUnit |
| NikonCamera, capture paths | `ptp-core/src/test` | `FakeCamera` with configurable event path (interrupt / CheckEvent / none) and failures |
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
| D1 | Rewrite in Kotlin (plan option A) | Small code base; native coroutines/Flow; easy JVM tests; no NDK | gomobile bind (native size, JNI per packet, type limits); Go + libusb (cgo, NDK) |
| D2 | Pure-Kotlin `ptp-core` module | JVM tests; KMP later is mechanical | Single Android module |
| D3 | Raw USB host API, not `MtpDevice` | `MtpDevice` can't set props, capture or send vendor ops | — |
| D4 | Blocking `Transport`, suspending `Session` | Matches `bulkTransfer`; one IO thread keeps ordering simple | Suspend transport |
| D5 | Dedicated event-pump thread + `SharedFlow` | `requestWait` must have a single caller; events must not be lost during a transaction | Polling CheckEvent only (kept as a fallback) |
| D6 | Intervalometer as a cold `Flow`, taking a `shoot` lambda | Cancellation = stop; testable with virtual time; decoupled from the camera | Callback/state machine object |
| D7 | Foreground service (`connectedDevice`) + partial wake lock | Keeps running with the screen off; Doze doesn't throttle it | `AlarmManager` (exact-alarm permission, unnecessary) |
| D8 | `minSdk 26` | `requestWait(timeout)`; clean foreground-service baseline | Lower minSdk with a polling event path |
| D9 | Capabilities resolved once at open, as enums | Same code path for every body; easy to test each path | Checking op support at every call |
| D10 | Package root `dev.shashinki` | Neutral, matches the repo name | Plan placeholder `dev.<you>.nikonptp` — change before publishing if you want an owned domain |

Add new decisions at the end. Don't rewrite old ones; mark them "superseded by D*n*".

---

## 9. Extension points (not in v1)

- **Tone curves:** a new `ptp-curves` module on top of `ptp-core`'s `Session`: header codec, LUT generator, `.ntc` parser and the 0x90C5/0x90C6 transfer. Reference: `../NikonToneCurveTransferTool/docs/PROTOCOL.md`, `LUT_MATH.md`, `NTC_FORMAT.md` and `internal/curve/`. Nothing in v1 should block it: `Session` must support data-out phases of 0x844 bytes and arbitrary vendor op codes.
- **Preview download:** GetObject 0x1009 / GetThumb 0x100A using the `ObjectAdded` handle already recorded in `CaptureResult`.
- **Exposure ramping:** a policy between shots in the intervalometer. It can call `setExposure` because the session is shared.
- **Desktop target:** move `ptp-core` to KMP `commonMain` and add a usb4java `Transport`.
- **Other bodies:** add PIDs to the model table. All behaviour is already capability-driven (0xD100 shutter, 0x90C0 capture, CheckEvent/DeviceReady completion).
