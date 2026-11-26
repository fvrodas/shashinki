# Android port plan: Nikon PTP camera control & intervalometer

Status: **implemented** in this repository (milestones M1–M5; see `docs/TASKS.md`). Kept as the original plan and test checklist.
Source: `nikoncurve` v1.1.0 (Go). The feature was verified on a Nikon D70 (fw V2.00), see `docs/PROTOCOL.md` §7.
This document is self-contained, so a new Android project can start from it without reading the Go code.
The Go files are still listed as reference.

---

## 1. Goal and scope

Build an **Android library** that controls a USB-connected Nikon DSLR over PTP, and an **Android app** that uses it.
The phone/tablet is the USB host, connected to the camera with a USB OTG cable.

The library must provide:
1. Detection, USB permission and connection.
2. Reading and setting **aperture, shutter speed and ISO**, plus the mode dial and battery (read-only).
3. **Remote capture**. The photo stays on the camera's card; nothing is downloaded.
4. An **intervalometer**: N shots, one every T, after an optional start delay. It keeps a fixed schedule with no drift and stops cleanly.

Out of scope for v1:
- Tone-curve upload (0x90C5/0x90C6). The design leaves room to add it later as a separate module.
- Image download and live view (the D70 has no live view).
- Bulb exposures.
- Non-Nikon cameras. The protocol is standard PTP, so other brands may partly work, but they're untested.

---

## 2. Feasibility verdict: **feasible, low risk**

| Question | Answer |
|---|---|
| Can Android talk raw PTP? | Yes. `android.hardware.usb` (USB Host API, API 12+) gives `UsbDeviceConnection.claimInterface`, `bulkTransfer`, and `UsbRequest` for interrupt endpoints. No root and no native code needed. |
| Can we use Android's `android.mtp.MtpDevice`? | **No.** It only exposes object and storage operations, plus `readEvent` (API 24). It can't send `SetDevicePropValue` (0x1016), `InitiateCapture` (0x100E) or vendor ops. We need our own PTP layer over raw USB, which is small (see §6). |
| Does anything else grab the camera? | Unlike macOS's `ptpcamerad`, Android has no system daemon claiming PTP devices. Some OEM "import photos" apps may offer to open the device, but they only claim it if the user picks them. `claimInterface(intf, force = true)` detaches any kernel driver. |
| Can the intervalometer run with the screen off? | Yes. It needs a **foreground service** (type `connectedDevice`) and a partial wake lock. See §9. |
| Hardware | The phone needs USB host (OTG) support (`android.hardware.usb.host`). The D70 is USB 1.1 full speed (64-byte packets) with a mini-B socket, so an OTG adapter plus a mini-B cable works. The camera runs on its own battery; the phone only powers the bus. |
| How much code? | The Go code to port is about 1,500 lines of logic: PTP ≈ 600, Nikon exposure/capture/interval ≈ 880. The Kotlin library will be of similar size, plus Android glue. |

### 2.1 Porting strategy options

| Option | Description | Verdict |
|---|---|---|
| **A. Rewrite in Kotlin** (recommended) | Port the PTP core, Nikon logic and intervalometer to idiomatic Kotlin: coroutines, Flow, sealed results. | ✅ Best fit. The code is small, Android-native, easy to test on the JVM and debug, and needs no NDK. |
| B. gomobile bind, transport in Kotlin | Keep the Go core and generate an AAR with `gomobile bind`. Kotlin implements a Go `Transport` interface backed by `UsbDeviceConnection`. | ⚠️ Possible, but adds about 3–5 MB of native code per ABI, a JNI boundary on every USB packet, gomobile's type limits (no slices of structs, no generics, no channels), and harder debugging. Only worth it if the Go code must stay the single source of truth. |
| C. Go + libusb on Android | Use `libusb_wrap_sys_device` with the file descriptor from `UsbDeviceConnection`. | ❌ Needs cgo, the NDK and a custom libusb build. All cost, no benefit over A. |
| D. Kotlin Multiplatform | Protocol core in `commonMain`, Android transport in `androidMain`, and a JVM desktop transport (usb4java) later. | Optional future step. Structure option A so the core is a **pure Kotlin/JVM module** with no Android imports; then moving it to KMP later is mechanical. |

**Decision: Option A**, with the protocol core in a pure-Kotlin module.

---

## 3. Project layout (new repository)

```
nikon-ptp-android/
├─ settings.gradle.kts
├─ gradle/libs.versions.toml         version catalog
├─ ptp-core/            (Kotlin/JVM library, NO Android deps)
│   └─ src/main/kotlin/…/ptp/
│       ├─ Container.kt              12-byte container codec, op/resp/event codes
│       ├─ Datasets.kt               DeviceInfo, PropDesc parse/encode, int codecs, PTP strings
│       ├─ Transport.kt              interface Transport, interface EventSource
│       ├─ Session.kt                transactions, txid, busy retry, mutex
│       ├─ PtpException.kt           sealed errors (Response, Transport, Timeout…)
│       └─ nikon/
│           ├─ NikonCodes.kt         prop/op/response constants, model table
│           ├─ Exposure.kt           Setting, Exposure, formatting, nominal shutter, match/step
│           ├─ NikonCamera.kt        open, readExposure, setExposure, capture, events
│           ├─ Intervalometer.kt     plan, validate, run → Flow<IntervalEvent>
│           └─ fake/FakeCamera.kt    emulated D70 (test fixture, also used for the app's demo mode)
│   └─ src/test/kotlin/…             JVM unit tests (port of Go tests)
├─ ptp-android/         (Android library, AAR)
│   └─ src/main/kotlin/…/android/
│       ├─ UsbPtpTransport.kt        UsbDeviceConnection bulk + interrupt
│       ├─ CameraDiscovery.kt        list devices, filter VID 0x04B0, PTP interface
│       ├─ UsbPermission.kt          suspend fun requestPermission(device): Boolean
│       └─ CameraConnector.kt        attach/detach Flow, open → NikonCamera
│   └─ src/main/res/xml/nikon_device_filter.xml
├─ app/                 (Android app, Jetpack Compose)
│   └─ src/main/kotlin/…/app/
│       ├─ MainActivity.kt
│       ├─ di/                       Hilt modules
│       ├─ data/CameraRepository.kt  single owner of the NikonCamera; StateFlow<CameraState>
│       ├─ service/IntervalService.kt foreground service (connectedDevice)
│       ├─ ui/connect/…              ConnectScreen + ViewModel
│       ├─ ui/shoot/…                ExposureCard, CaptureButton, IntervalCard + ViewModel
│       └─ ui/theme/…
└─ docs/PROTOCOL.md                  copy §6 of this file
```

Package name suggestion: `dev.<you>.nikonptp` (library) and `dev.<you>.nikonremote` (app).

### 3.1 Toolchain
- Use the latest stable Android Studio, AGP, Kotlin and Gradle (version catalog).
- `compileSdk`/`targetSdk`: latest stable (36 at the time of writing).
- **`minSdk 26`**: `UsbDeviceConnection.requestWait(timeout)` is API 26, which the event reader needs. It also gives a clean foreground-service baseline.
- `ptp-core` dependencies: `kotlinx-coroutines-core`. Tests: JUnit 5 (or 4), `kotlinx-coroutines-test` (virtual time for the intervalometer), Turbine (Flow assertions).
- `ptp-android` dependencies: `ptp-core` and `androidx.core`.
- `app` dependencies: Compose BOM, Material 3, `lifecycle-viewmodel-compose`, `lifecycle-runtime-compose`, Hilt (+ `hilt-navigation-compose`), Navigation Compose, and `androidx.core` (NotificationCompat, ServiceCompat).

---

## 4. Library public API (proposed)

```kotlin
// ptp-core
interface Transport : Closeable {
    fun send(c: Container)                    // blocking; called on the session's IO thread
    fun receive(): Container
}
interface EventSource {                       // optional, implemented by transports with an interrupt EP
    val hasEvents: Boolean
    fun readEvent(timeoutMs: Int): Container? // null on timeout
}

class NikonCamera private constructor(…) : Closeable {
    val info: DeviceInfo
    val model: String
    val captureMethod: CaptureMethod          // INITIATE_CAPTURE, NIKON_CAPTURE, NONE
    val completionMethod: CompletionMethod    // INTERRUPT, CHECK_EVENT, DEVICE_READY, FIXED_WAIT
    val events: SharedFlow<PtpEvent>          // from the event pump

    suspend fun readExposure(): Exposure
    suspend fun setExposure(kind: Kind, raw: Long)        // throws ExposureException.Locked / NotOffered / Refused
    suspend fun capture(exposure: Duration): CaptureResult // throws CaptureException.StoreFull / NoCard / OutOfFocus …

    companion object {
        suspend fun open(transport: Transport, pid: Int): NikonCamera
    }
}

data class IntervalPlan(val every: Duration, val count: Int, val delay: Duration = Duration.ZERO) {
    fun validate(shutter: Duration, bulb: Boolean): String?   // null = OK, otherwise a reason
}
sealed interface IntervalEvent {
    data class Waiting(val n: Int, val count: Int, val nextAtMs: Long) : IntervalEvent
    data class Shot(val n: Int, val count: Int, val atMs: Long, val late: Boolean,
                    val result: CaptureResult?, val error: Throwable?, val nextAtMs: Long?) : IntervalEvent
    data class Finished(val summary: IntervalSummary) : IntervalEvent
}
fun runInterval(plan: IntervalPlan, clock: MonotonicClock,
                shoot: suspend () -> CaptureResult): Flow<IntervalEvent>   // cancel the collector to stop

// ptp-android
class CameraConnector(context: Context) {
    val devices: StateFlow<List<NikonUsbDevice>>      // attach/detach via BroadcastReceiver
    suspend fun requestPermission(d: NikonUsbDevice): Boolean
    suspend fun open(d: NikonUsbDevice): NikonCamera  // claims the interface, opens the session
}
```

Design rules:
- **One session, one owner.** `NikonCamera` serializes every transaction behind a `Mutex`. Run the blocking USB calls on a single-thread dispatcher (`Dispatchers.IO.limitedParallelism(1)`), with the event pump on its own thread.
- **Errors are typed.** Use sealed exceptions or results, never bare strings, so the UI can map them to messages and the intervalometer can classify them as fatal or not (§7.4).
- **Time comes from a `MonotonicClock`.** It's an interface: `SystemClock.elapsedRealtime()` on Android and virtual time in tests. Never use wall-clock time for scheduling.

---

## 5. Go → Kotlin porting map

| Go file (v1.1.0) | Kotlin target | Notes |
|---|---|---|
| `internal/ptp/container.go` | `Container.kt` | Pure byte codec; use `ByteBuffer` with `LITTLE_ENDIAN`. |
| `internal/ptp/datasets.go` | `Datasets.kt` | DeviceInfo/PropDesc parse **and encode** (the fake needs encode). Integer types only. |
| `internal/ptp/session.go` | `Session.kt` | Mutex; busy retry (wait 1 s, retry once); `transactionOnce` for polling. |
| `internal/ptp/transport.go` | `UsbPtpTransport.kt` (ptp-android) | Rewrite for the Android USB API (§8). |
| `internal/nikon/models.go` | `NikonCodes.kt` | VID/PIDs and constants. |
| `internal/nikon/camera.go` (Open/Close only) | `NikonCamera.kt` | Curve and tone functions not ported in v1. |
| `internal/nikon/exposure.go` | `Exposure.kt` | Includes the nominal-shutter snapping (§6.5). |
| `internal/nikon/capture.go` | `NikonCamera.capture` + `EventPump` | Same completion strategy (§7.2). |
| `internal/nikon/interval.go` | `Intervalometer.kt` | A cold `Flow`; cancellation replaces `context.Context`. |
| `internal/nikon/fake.go` | `fake/FakeCamera.kt` | Implements `Transport` + `EventSource`. |
| `internal/nikon/shoot_test.go`, `internal/ptp/ptp_test.go` | `src/test/…` | Port every test case (§10.1). |
| `internal/tui/shoot.go` | `app/ui/shoot/*` | Behaviour reference only (row locks, step keys → +/- buttons). |

---

## 6. Protocol reference (everything needed, verified where marked ✅)

All multi-byte values are **little-endian**.

### 6.1 USB
- Nikon vendor ID **0x04B0**. PTP-mode product IDs:

  | Model | PID | Notes |
  |---|---|---|
  | D100 | 0x0402 | |
  | D2H | 0x0404 | |
  | **D70** | **0x0406** | ✅ verified |
  | D2X | 0x0408 | |
  | D50 | 0x040A | |
  | D2Hs | 0x040C | |
  | D70s | 0x040E | |
  | D2Xs | 0x0416 | |

  Other Nikon PIDs probably work for exposure and capture (standard PTP). Accept any 0x04B0 device that exposes a still-image interface, and show "untested model".
- Interface: class **6** (Still Image), subclass 1, protocol 1. It has a **bulk IN**, a **bulk OUT** and an **interrupt IN** endpoint. ✅ The D70 delivers events on the interrupt endpoint.
- If the device shows class **8** (Mass Storage), the camera is set to USB "Mass Storage". Tell the user: *Setup menu → USB → PTP*.
- The D70 is full speed, so bulk max packet size is 64. Always read `UsbEndpoint.maxPacketSize`; never hard-code it.

### 6.2 Container (12-byte header)
```
offset 0  u32  length (header + payload)
offset 4  u16  type: 1 Command, 2 Data, 3 Response, 4 Event
offset 6  u16  code (operation / response / event)
offset 8  u32  transaction ID
offset 12 …    payload: up to 5 × u32 params (command/response/event) or the data bytes
```
- Transaction flow: send the **Command**, then an optional **Data** (out) phase, then receive an optional **Data** (in) container, then the **Response**.
- OpenSession (0x1002, param sessionId=1) uses txid 0; after that, txid increments by 1 per transaction. If OpenSession returns `0x201E SessionAlreadyOpen`, treat it as success.
- **Zero-length packet:** if an outgoing container's total length is an exact multiple of maxPacketSize, send a ZLP after it.
- **Receiving:** read the first chunk, take the total length from the header, and keep reading until you have that many bytes. Ignore a stray zero-length read before the header (up to 3 times).
- Events on the bulk pipe are unusual; ignore them while waiting for a response.

### 6.3 Datasets
- **PTP string:** a u8 character count (including the terminating NUL, 0 = empty string), then UTF-16LE code units.
- **u16 array:** a u32 count, then the elements.
- **DeviceInfo** (op 0x1001), in order:
  - u16 StandardVersion
  - u32 VendorExtensionID
  - u16 VendorExtensionVersion
  - str VendorExtensionDesc
  - u16 FunctionalMode
  - u16[] Operations, u16[] Events, u16[] Properties, u16[] CaptureFormats, u16[] ImageFormats
  - str Manufacturer, str Model, str DeviceVersion, str SerialNumber
- **DevicePropDesc** (op 0x1014, param = prop code), in order:
  - u16 code
  - u16 dataType
  - u8 getSet (1 = writable)
  - default value, then current value, each sized by dataType
  - u8 formFlag:
    - 0: none
    - 1: range, followed by min, max, step
    - 2: enum, followed by a u16 count and then the values
- Data types: 0x0001 INT8, 0x0002 UINT8, 0x0003 INT16, 0x0004 UINT16, 0x0005 INT32, 0x0006 UINT32. Only integers are needed here.
- **Set a value:** op 0x1016 with param = prop code. The data phase is the raw value, sized by dataType.

### 6.4 Codes used

| Kind | Code | Name | Use |
|---|---|---|---|
| Op | 0x1001 | GetDeviceInfo | Supported ops and props |
| Op | 0x1002 / 0x1003 | Open/CloseSession | |
| Op | 0x1014 / 0x1015 / 0x1016 | Get PropDesc / Get Value / Set Value | |
| Op | **0x100E** | InitiateCapture (params 0, 0) | ✅ D70 capture |
| Op | 0x90C0 | Nikon Capture (param 0xFFFFFFFF) | Fallback if 0x100E is not supported |
| Op | 0x90C7 | Nikon CheckEvent | Data: u16 n, then n × {u16 code, u32 param}. Fallback event path |
| Op | 0x90C8 | Nikon DeviceReady | OK = idle; 0x2019 = busy. Poll after capture |
| Prop | 0x5001 | BatteryLevel | UINT8 %, read-only |
| Prop | **0x5007** | FNumber | UINT16, f × 100 (560 = f/5.6). ✅ |
| Prop | **0x500D** | ExposureTime | UINT32, **1/10000 s**, 0xFFFFFFFF = Bulb. ✅ |
| Prop | **0x500E** | ExposureProgramMode | UINT16, read-only (the dial). ✅ |
| Prop | **0x500F** | ExposureIndex | UINT16 ISO. ✅ |
| Prop | 0xD100 | Nikon shutter (alt.) | u32 numerator<<16 \| denominator, if 0x500D is absent |
| Event | 0x4002 | ObjectAdded (param handle) | ✅ capture done |
| Event | 0x400D | CaptureComplete | ✅ capture done |
| Event | 0x400A | StoreFull | Fatal |
| Event | 0x4006 | DevicePropChanged | Optional: refresh the UI |
| Resp | 0x2001 | OK | |
| Resp | 0x2019 | DeviceBusy | Retry once after 1 s |
| Resp | 0x200C | StoreFull | Fatal |
| Resp | 0x2013 | StoreNotAvailable | No card; fatal |
| Resp | 0x201C | InvalidDevicePropValue | |
| Resp | 0x201E | SessionAlreadyOpen | Treat as OK |
| Resp | 0xA002 | Nikon OutOfFocus | AF failed; **not** fatal |
| Resp | 0xA004 | Nikon InvalidStatus | Camera state forbids the change (e.g. the mode dial) |

Mode values (0x500E): 1 M, 2 P, 3 A, 4 S, then 0x8010 Auto, 0x8011 Portrait, 0x8012 Landscape, 0x8013 Close up, 0x8014 Sports, 0x8015 Night portrait, 0x8016 Auto (flash off), 0x8017 Child, 0x8018 Night landscape.

### 6.5 D70 behaviour (verified ✅)
- **Allowed values come from the camera.** Use the PropDesc **enum** lists; never hard-code them. Aperture follows the lens: the test lens gave f/3.8 … f/25. ISO is 200 … 1600 in 1/3 steps. Shutter has 54 values plus Bulb.
- **Shutter truncation.** Because 0x500D counts in 1/10000 s, fast speeds arrive truncated: 1/8000 → 1, 1/5000 → 2, 1/3200 → 3, 1/2500 → 4, 1/1600 → 6, 1/320 → 31, 1/160 → 62.
  - Snap every value to the nearest **nominal 1/3-stop speed** when it's within half a stop (log2 distance < 0.5).
  - Seconds side: 30, 25, 20, 15, 13, 10, 8, 6, 5, 4, 3, 2.5, 2, 1.6, 1.3, 1, 0.8, 0.6, 0.5, 0.4, 0.3.
  - Fractions side: 1/4, 1/5, 1/6, 1/8, 1/10, 1/13, 1/15, 1/20, 1/25, 1/30, 1/40, 1/50, 1/60, 1/80, 1/100, 1/125, 1/160, 1/200, 1/250, 1/320, 1/400, 1/500, 1/640, 1/800, 1/1000, 1/1250, 1/1600, 1/2000, 1/2500, 1/3200, 1/4000, 1/5000, 1/6400, 1/8000.
  - Display rule: below 0.3 s show `1/N`; otherwise show seconds with one decimal and `"` (e.g. `2.5"`).
  - The D70 list has no separate raw values for 1/6400 and 1/4000; that's expected.
- **Mode-dial locks** (enforce in the UI; the camera refuses anyway with 0xA004):
  - Aperture is editable in **A or M**.
  - Shutter is editable in **S or M**.
  - ISO is editable in **P/S/A/M**.
  - Scene modes: nothing is editable.
- **The lens aperture ring must be locked at its minimum aperture**, or the body can't set the f-number. Show this hint when an aperture change is refused.
- Capture takes **0.8–2.5 s** from command to event at 1/125 with AF. ✅ A 5 s × 5-shot interval kept exact spacing; cancelling mid-run left the session usable.

---

## 7. Behaviour specification (port faithfully)

### 7.1 Exposure
- `readExposure()`:
  1. Read the mode (if 0x500E is supported) and the battery.
  2. For each of Aperture, Shutter and ISO, pick the prop: aperture 0x5007; shutter 0x500D, else 0xD100; ISO 0x500F.
  3. Read its PropDesc.
  4. Compute `lock`:
     - `"read-only"` if getSet ≠ 1;
     - otherwise the mode-dial reason, e.g. `"set by camera in A mode — use S/M"`;
     - `"unreadable"` if the read fails.
- **Values:** the enum list, or for a range form the generated min..max by step (cap at 1000 values). Sort by magnitude: f-number, seconds (Bulb = +∞), ISO.
- **Step(±1):** the next value in the sorted list. If the current value isn't in the list, step to the nearest one in that direction.
- **Match(text):** parse `"5.6"`, `"f/8"`, `"1/250"`, `"2.5"`, `"30\""`, `"0.5s"`, `"bulb"`, `"iso 400"`, then choose the closest offered value with |ln(ratio)| ≤ 0.06. Otherwise fail and list the offered values.
- **setExposure:** re-read the PropDesc, check it's writable and the value is allowed, encode, then Set. Map 0xA004 or 0x200F to "camera refused (mode dial / aperture ring)". Always re-read the value afterwards (the camera may adjust it).

### 7.2 Capture
1. Drain stale events (both the event pump buffer and CheckEvent if supported).
2. Send 0x100E (params 0, 0), or 0x90C0 (0xFFFFFFFF) if 0x100E isn't supported. Otherwise throw `NoCapture`.
3. Map the response code: 0x200C → StoreFull, 0x2013 → NoCard, 0xA002 → OutOfFocus.
4. Wait until the deadline, which is shutter time + 20 s. Every 50 ms:
   - collect events. ObjectAdded or CaptureComplete → **confirmed** (record the ObjectAdded handle). StoreFull → throw.
   - If there's **no event path at all**: once shutter time has passed, poll DeviceReady and finish as "unconfirmed: camera ready again". Without DeviceReady either, finish as unconfirmed after shutter time + 2 s.
   - When the deadline passes, finish **unconfirmed** ("no completion event; check the card"). This is a warning, not an error.
5. If DeviceReady is supported, poll it with `transactionOnce` until it isn't Busy, so the card write finishes before the next command.

### 7.3 Event pump
- Start it at `open()` if the transport has an interrupt endpoint: a dedicated thread loops `readEvent(timeout = 500 ms)` and emits type-4 containers into a buffered `MutableSharedFlow`, keeping the last 32 and dropping the oldest.
- Stop it on `close()` *before* releasing the interface, and wait up to 2 s for the thread to finish.

### 7.4 Intervalometer
- **Validate:**
  - count ≥ 1, every > 0, delay ≥ 0;
  - not Bulb;
  - if count > 1: every ≥ shutter + **1 s**.
- **Schedule:** `base = now + delay`, and shot *i* is due at `base + i·every`. Wait for the due time with `delay()` (cancellable); emit `Waiting` before each wait.
- **Late shots:** if a shot starts more than 500 ms after its due time (i > 0), mark it `late` and **re-anchor** with `base = now − i·every`. This prevents a catch-up burst.
- **Fatal errors** stop the run: StoreFull, NoCard, NoCapture, and any transport-level failure (USB detached, I/O error).
- **Non-fatal errors** (OutOfFocus, Busy-after-retry, other PTP responses) are counted. **3 in a row** stops the run.
- **Cancellation:** cancelling the collector stops the run. If a shot was in flight and succeeded, count it. Finish with `Finished(summary{taken, failed, late, cancelled, error})`.
- **Concurrency:** exposure changes are allowed during a run (useful for sunsets). They're serialized by the session mutex. Single shots are blocked during a run.

---

## 8. Android USB transport details

```kotlin
class UsbPtpTransport(
    private val conn: UsbDeviceConnection,
    private val intf: UsbInterface,
    private val bulkIn: UsbEndpoint, private val bulkOut: UsbEndpoint,
    private val intrIn: UsbEndpoint?,               // null → no interrupt events
) : Transport, EventSource
```
- **Endpoint discovery:** find the interface with `interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE` (6), then pick its endpoints by `type`: `USB_ENDPOINT_XFER_BULK` / `USB_ENDPOINT_XFER_INT`, and by `direction`.
- **Claim:** call `conn.claimInterface(intf, true)`. On failure, show a "another app is using the camera" message.
- **send:**
  - `bulkTransfer(bulkOut, bytes, len, 5000)`. Loop if fewer bytes went out.
  - Chunk writes to ≤ 16 384 bytes: Android before P limits one `bulkTransfer` to 16 KB, and tone-curve blobs (2 116 bytes) are fine either way.
  - Send a ZLP when `len % maxPacketSize == 0`: `bulkTransfer(bulkOut, ByteArray(0), 0, 1000)`.
- **receive:**
  - Use a read buffer of a multiple of maxPacketSize, e.g. 16 384, and `bulkTransfer(bulkIn, buf, buf.size, timeout)`.
  - Parse the header length and keep reading until complete.
  - A return value of −1 means timeout or error. Throw `PtpTransportException`.
  - Timeouts: 10 s per read. Capture and long exposures use the capture deadline logic in §7.2, not one long bulk read.
- **Interrupt events:**
  - Keep one `UsbRequest` initialized on `intrIn`; `queue(ByteBuffer(64))`, then `conn.requestWait(timeoutMs)` (API 26).
  - On `TimeoutException` return null. If the returned request is ours, decode the container and re-queue.
  - Only the event thread calls `requestWait`. Bulk I/O uses the synchronous `bulkTransfer`, a separate kernel path, so the two don't interfere.
  - On close: `request.cancel()`, `request.close()`, then `releaseInterface` and `conn.close()`.
- **Detach:** listen for `UsbManager.ACTION_USB_DEVICE_DETACHED`. Then cancel the interval, close the camera and update the state. Any in-flight `bulkTransfer` returns −1, which maps to a fatal transport error.

### 8.1 Manifest and permission
```xml
<uses-feature android:name="android.hardware.usb.host" android:required="true" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<uses-permission android:name="android.permission.WAKE_LOCK" />

<activity android:name=".MainActivity" android:exported="true" android:launchMode="singleTop">
  <intent-filter>
    <action android:name="android.hardware.usb.action.USB_DEVICE_ATTACHED" />
  </intent-filter>
  <meta-data android:name="android.hardware.usb.action.USB_DEVICE_ATTACHED"
             android:resource="@xml/nikon_device_filter" />
</activity>

<service android:name=".service.IntervalService"
         android:foregroundServiceType="connectedDevice" android:exported="false" />
```
`res/xml/nikon_device_filter.xml` (decimal IDs; 1200 = 0x04B0):
```xml
<resources>
  <usb-device vendor-id="1200" class="6" />   <!-- any Nikon in PTP mode -->
</resources>
```
- **Permission flow:**
  - Launching from the attach intent with the device filter grants permission implicitly. The user can tick "always open" to make it the default.
  - Otherwise call `UsbManager.requestPermission(device, PendingIntent)`. The PendingIntent must use `FLAG_MUTABLE` with an explicit package on API 31+, so the system can add `EXTRA_PERMISSION_GRANTED`.
  - Wrap it as `suspendCancellableCoroutine` with a dynamically registered receiver (`RECEIVER_NOT_EXPORTED` on API 33+).
- Android 14+ requires a USB permission grant before starting a `connectedDevice` foreground service; we always have it by then.

---

## 9. App design

### 9.1 Screens (Compose, Material 3)
1. **Connect**
   - States: "Plug in the camera (USB mode: PTP)", "Permission needed", "Connecting…", "Mass Storage mode detected", "Error + retry".
   - Includes a **demo mode** button that uses `FakeCamera`. This is useful for UI work and store screenshots.
2. **Shoot**: a single screen, adaptive. One column on phones, two panes (Exposure | Intervalometer) on tablets and landscape.
   - **Exposure card:**
     - mode chip and battery indicator;
     - three rows (Aperture, Shutter, ISO), each with `−`/`+` buttons and the value. Tapping the value opens a picker listing the camera's offered values.
     - Locked rows are disabled and show the reason. Show the aperture-ring hint when a change is refused.
     - Use a debounced apply plus a re-read after each change.
   - **Capture:**
     - a large shutter button with a busy state;
     - the last result as a snackbar ("Photo taken · confirmed" / error);
     - a note: "Photos are saved on the camera's card".
   - **Intervalometer card:**
     - fields: Interval (s or m:ss), Count, Start delay;
     - computed total duration;
     - inline validation message (the `validate()` reason);
     - Start/Stop button;
     - while running: progress (n/N, `LinearProgressIndicator`), a "next in Xs" countdown, and a log of recent shots with ok / unconfirmed / failed / late.
3. **Settings** (later): keep screen on, vibrate on each shot, default plan.

### 9.2 State and architecture
- `CameraRepository` (Hilt `@Singleton`) owns the `NikonCamera` and exposes `StateFlow<CameraState>`:
  - `Disconnected`
  - `NeedsPermission(device)`
  - `Connecting`
  - `Connected(info, exposure, busy)`
  - `Error(kind, message)`
- `ShootViewModel` maps the repository state and the interval state to a UI state, and handles user intents.
- **`IntervalService`** (foreground service):
  - The ViewModel starts it with the plan; the service collects `runInterval(...)` in its own `CoroutineScope`.
  - It **survives activity destruction and screen off**.
  - It holds a `PARTIAL_WAKE_LOCK` for the run duration, with timeout = plan total + 5 min.
  - Its ongoing notification shows "Shot 12/120 · next in 8 s" with a **Stop** action, updated at most once per second.
  - It publishes progress through the repository (`StateFlow<IntervalProgress>`) so the UI reattaches when reopened.
  - When finished it stops itself and posts a summary notification.
- **Timing:** use `SystemClock.elapsedRealtime()`-based scheduling with `delay()`. A foreground service plus a partial wake lock keeps the CPU awake. Doze doesn't throttle foreground services. Avoid `AlarmManager`, which is unnecessary and has exact-alarm permission issues.
- **Battery:** both devices drain during long timelapses. Show the camera battery in the notification and warn below 20%. Suggest a powered OTG Y-cable for long runs.
- **Process death:** if the app is killed mid-run, the run is lost, because the service owns the session. v1 accepts this. v2 could persist the plan and the shots taken, and offer "resume".

### 9.3 Error → message map
| Error | Message |
|---|---|
| StoreFull | "Memory card is full" (stops the interval) |
| NoCard | "No memory card in the camera" |
| OutOfFocus | "Couldn't focus — switch the lens to M or aim at a contrasty subject" |
| Locked (mode) | "Set by the camera in A mode — turn the dial to S or M" |
| Refused 0xA004 | "Camera refused the change (mode dial / lock the aperture ring at minimum)" |
| Transport/detached | "Camera disconnected" (stops the interval) |
| Mass Storage | "Set the camera's USB option to PTP (Setup menu → USB)" |

---

## 10. Testing plan

### 10.1 JVM unit tests (`ptp-core`, port of the Go tests)
- **Codecs:**
  - Container encode/decode round-trip;
  - DeviceInfo/PropDesc encode → parse round-trip;
  - PTP strings including the empty string.
- **`FormatValue` table:**
  - `f/5.6`, `f/8`, `1/250`, `1/60`, `0.5"`, `2.5"`, `30"`, `Bulb`, `ISO 400`;
  - D70 raw values 1 → `1/8000`, 3 → `1/3200`, 6 → `1/1600`, 31 → `1/320`, 62 → `1/160`, 3333 → `0.3"`;
  - 0xD100 ratio values.
- **ReadExposure locks:**
  - in M everything is editable;
  - in A, aperture and ISO are editable and shutter is locked;
  - in Auto nothing is editable, and the fake camera refuses an aperture set.
- **Step and Match:**
  - 1/250 → +1 = 1/125, −1 = 1/500;
  - `"1/60"`, `"2"`, `"30\""`, `"bulb"`, `"0.5s"`, `"5.6"`, `"f/11"`, `"F8"` all match;
  - ISO 3200 gives no match.
- **Capture** with each event path (interrupt, CheckEvent, none → unconfirmed), and with error mapping (StoreFull is fatal; OutOfFocus is not fatal).
- **Intervalometer** with `kotlinx-coroutines-test` virtual time:
  - **No drift:** delay 5 s, every 10 s, 0.3 s shots → shots at 5, 15, 25, 35 s.
  - **Late re-anchor:** a 25 s shot → shots at 0, 10, 35, 45 s, late = 1.
  - **Fatal stop**, 3-consecutive stop, and cancellation (taken = 2).
  - **End-to-end** with the fake camera and real capture.
- **Plan validation:** a 2 s interval with a 1.5 s exposure is refused; Bulb is refused.

### 10.2 Android tests
- Robolectric or instrumented tests for the permission flow wrapper and the device filter matching.
- Compose UI tests on `ShootScreen` with the fake camera: change a value, shoot, start/stop an interval, locked-row rendering.
- Service test: start the plan, then stop from the notification action; check the wake lock is released.

### 10.3 Hardware checklist (same sequence that passed on the D70 desktop build)
1. Connect the D70 (PTP mode, card inserted, lens ring locked) with an OTG cable. The app opens from the attach intent.
2. Read-only: mode, battery and value lists appear, with shutter speeds shown nominally.
3. Set ISO 400, then (dial on M) f/8 and 1/125, and read them back.
4. Take one shot: confirmed via the interrupt event, about 1–2.5 s.
5. Interval 5 × 5 s: exact spacing, none late.
6. Interval 10 × 5 s, turn the screen off after shot 1, stop from the notification after shot 3. Then: 3 taken, cancelled, the session is still usable.
7. Pull the cable mid-run: the run stops as fatal ("Camera disconnected") with no crash.
8. Card full / no card: clear messages, and the interval stops.
9. Restore the original exposure settings.

Also test on at least one Samsung device, because aggressive battery management affects foreground services, and one Pixel.

---

## 11. Milestones

| # | Deliverable | Exit criteria |
|---|---|---|
| M1 | `ptp-core`: codecs, Session, FakeCamera, Exposure, Capture, Intervalometer | All §10.1 tests are green on the JVM |
| M2 | `ptp-android`: UsbPtpTransport, discovery, permission, connector | Hardware steps 1–4 pass from a minimal debug screen |
| M3 | App: Connect and Shoot screens (exposure + single capture), demo mode | Steps 1–4 pass via the real UI; Compose tests are green |
| M4 | IntervalService + intervalometer UI + notification | Steps 5–8 pass |
| M5 | Polish: tablet layout, error copy, settings, icon, README; optional `maven-publish` of the AARs | Release build is signed; lint is clean |

Effort estimate for one developer familiar with Android: M1 about 2–3 days, M2 about 2 days, M3 about 3 days, M4 about 2–3 days, M5 about 2 days. **Roughly 2–3 weeks in total.**

---

## 12. Risks and mitigations

| Risk | Mitigation |
|---|---|
| Phone lacks OTG or has flaky full-speed (USB 1.1) support | Check `FEATURE_USB_HOST` at startup. Document the tested devices. Recommend a known-good adapter. |
| `requestWait` concurrency quirks on some OEM kernels | Event reading is isolated in one thread; bulk uses synchronous `bulkTransfer`. Fall back to CheckEvent (0x90C7) or DeviceReady polling if the interrupt endpoint misbehaves (a runtime flag). |
| OEM battery killers stop the service | Use a foreground service with `connectedDevice` type and a partial wake lock. Show an in-app hint to exclude the app from battery optimization (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` only if store policy allows; otherwise link to settings). |
| Camera auto-off or sleep during long intervals | Activity on the PTP session keeps the D70 awake during the test. For very long intervals, add an optional keep-alive `GetDevicePropValue(0x5001)` every 30 s between shots. |
| Phone battery drain | Show both batteries; suggest a powered Y-cable; warn at 20%. |
| Other Nikon bodies behave differently (e.g. ExposureTime units, missing 0x100E) | Everything is capability-driven from DeviceInfo. The 0xD100 and 0x90C0 fallbacks are already specified. Label unverified models in the UI. |
| Legal / IP | This feature uses only standard PTP and publicly documented Nikon vendor codes. No Nikon binaries or disassembly are needed or included. Don't copy GPL code (e.g. libgphoto2); constants and protocol facts are fine. |

---

## 13. Future extensions
- **Tone-curve upload:** port `internal/curve` (header codec, LUT generator, `.ntc` parser) and the 0x90C5/0x90C6 transfer as a `ptp-curves` module. This adds the editor UI in Compose (Canvas).
- Download the latest shot preview (GetObject 0x1009 / GetThumb 0x100A) and show it after each capture.
- Bulb timer, using Nikon-specific bulb control on bodies that support it.
- Exposure ramping ("holy grail" timelapse): automatic shutter/ISO adjustments between shots.
- A KMP desktop target that reuses `ptp-core` with a usb4java transport.

---

## 14. Quick start for the new project
1. Create an Android Studio project with an "Empty Activity (Compose)" app module. Add `ptp-core` (Kotlin/JVM library) and `ptp-android` (Android library) modules as in §3.
2. Copy §6 of this file into `docs/PROTOCOL.md` of the new repo.
3. Implement M1 test-first: port the test vectors in §10.1 before the code.
4. Use `FakeCamera` everywhere until M2. Plug in the real camera only for the hardware checklist in §10.3.
