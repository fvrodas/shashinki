# Milestone tasks

Derived from `ANDROID_PORT_PLAN.md` §11. Each task is one commit; each milestone has its own branch,
which is merged into `main` when the milestone is done. Tick tasks as they land.

Hardware steps (plan §10.3) need a real D70 and can't be done by an agent alone. They are listed
per milestone as **manual** checks.

## M1 — `ptp-core` (branch `m1-ptp-core`) ✅

- [x] Gradle wrapper, version catalog, `ptp-core` module
- [x] Container and dataset codecs
- [x] Session: txid, mutex, single IO dispatcher, busy retry
- [x] Exposure model: formatting, nominal shutter, step, match, mode-dial locks
- [x] NikonCamera: open, readExposure, setExposure, capture, event pump
- [x] Intervalometer: fixed schedule, late re-anchor, fatal/consecutive stops, graceful stop
- [x] FakeCamera (emulated D70)
- [x] All plan §10.1 tests green on the JVM

## M2 — `ptp-android` (branch `m2-ptp-android`) ✅

- [x] M2.1 Add the Android Gradle Plugin and the `ptp-android` library module (manifest, `nikon_device_filter.xml`)
- [x] M2.2 `UsbPtpTransport` bulk path: chunked send, ZLP, header-driven receive, stray-ZLP tolerance, timeouts → typed errors (unit-tested through a `UsbIo` seam)
- [x] M2.3 Interrupt event reader: one `UsbRequest`, `requestWait(timeout)`, re-queue, clean close (unit-tested)
- [x] M2.4 `CameraDiscovery`: find VID 0x04B0 devices, classify PTP / Mass Storage / other, pick endpoints
- [x] M2.5 `UsbPermission`: suspend `requestPermission` with a dynamic receiver (`FLAG_MUTABLE`, `RECEIVER_NOT_EXPORTED`)
- [x] M2.6 `CameraConnector`: attach/detach `StateFlow`, `open()` → claim interface → `NikonCamera`
- [x] M2.7 Docs: architecture and agent guide updated for M2
- [ ] Manual: hardware steps 1–4 from a debug build (pending: needs the D70; covered via the M3 UI)
- Note: `AndroidUsbIo`, permission and connector are not unit-tested (they need real USB); the hardware steps cover them

## M3 — App: Connect and Shoot (branch `m3-app`) ✅

- [x] M3.1 `app` module: Compose + Material 3 theme, Hilt, `MainActivity`, USB attach intent filter
- [x] M3.2 `CameraRepository` + `CameraState`, demo mode with `FakeCamera` (unit-tested)
- [x] M3.3 Connect screen + ViewModel: plug-in hint, permission, connecting, Mass Storage, error + retry, demo button
- [x] M3.4 Shoot screen exposure card: mode chip, battery, ± rows, value picker, locks, aperture-ring hint
- [x] M3.5 Capture button with busy state, result snackbar, "saved on the card" note
- [x] M3.6 Error → message mapping in `strings.xml` (plan §9.3)
- [x] M3.7 Compose UI tests with the fake camera (Robolectric)
- [x] M3.8 Docs update for M3
- [ ] Manual: hardware steps 1–4 through the real UI (pending: needs the D70)
- Verified on the Pixel 6a emulator with the demo camera: connect, ISO ± coalescing, capture snackbar

## M4 — Intervalometer service (branch `m4-interval`) ✅

- [x] M4.1 Interval controller in the repository: `StateFlow<IntervalProgress>`, start/stop, single shots blocked during a run
- [x] M4.2 `IntervalService`: foreground (`connectedDevice`), partial wake lock, ongoing notification with Stop, summary notification
- [x] M4.3 Intervalometer card: interval / count / delay fields, total duration, validation, Start/Stop, progress, countdown, shot log
- [x] M4.4 Detach handling: stop the run, close the camera, show "Camera disconnected"; battery warning below 20%
- [x] M4.5 Tests: controller, service lifecycle and wake-lock release (Robolectric), interval UI
- [x] M4.6 Docs update for M4
- [ ] Manual: hardware steps 5–8 (pending: needs the D70)
- Verified on the Pixel 6a emulator with the demo camera: 3 s × 10 run, countdown, ongoing notification, summary notification, wake lock released

## M5 — Polish (branch `m5-polish`) ✅

- [x] M5.1 Adaptive layout: two panes (Exposure | Intervalometer) on wide windows
- [x] M5.2 Settings: keep screen on, vibrate on each shot, default plan (DataStore)
- [x] M5.3 App icon (adaptive, monochrome)
- [x] M5.4 Release build: R8, signing from an untracked `keystore.properties`, lint clean
- [x] M5.5 README and final docs
- [ ] Manual: hardware step 9, Samsung + Pixel run (pending: needs the D70)
- Verified on the emulator: two-pane landscape layout, adaptive icon, R8-minified release build (demo connect + capture)

## Redesign (branch `redesign`)

Applies the UX prototype (dark instrument look, Departure Mono, Control / Interval / Log tabs).

- [x] R1 Departure Mono font and the dark theme tokens
- [x] R2 Pixel icons (Memory set) as vector drawables, with license notices
- [x] R3 UI components: buttons, steppers, big fields, sheet, toast, app bar
- [x] R4 Connect screen
- [x] R5 Session shot journal (data for the Log tab)
- [x] R6 Shoot screen as tabs: header with live status, Control tab, Log tab, bottom bar / side rail
- [x] R7 Interval tab: setup, countdown and progress, stop confirmation, finished summary
- [x] R8 Settings as a sheet
- [x] R9 Fixes from the emulator check; docs
- Verified on the Pixel 6a emulator with the demo camera: portrait and landscape, picker sheet (bottom and side), capture, 2 s × 5 run, summary, log
- Not adopted from the prototype: Pause/Resume (the intervalometer has no pause), locking exposure during a run (changes
  stay allowed, as before), file names and card space (nothing is read from the card)

## Presets (branch `ft/presets`)

Applies the presets part of the UX prototype.

- [x] P1 Preset model, built-ins and matching against the camera's offered values (D34)
- [x] P2 `PresetStore` on DataStore with a JSON codec (D35)
- [x] P3 `PresetsViewModel`: lists (built-ins filtered by camera support), save validation, delete, apply
- [x] P4 Presets sheet, `TextInput` and `CheckRow` components, bookmark and trash icons, Presets buttons in the section heads
- [x] P5 Tests and docs
- [ ] Manual: check that presets resolve on a real D70 (0x500D shutter values)
- Verified on the Pixel 6a emulator with the demo camera: Milky Way hidden (no 25" on the demo body), apply Star trails
  (exposure and interval), save with CURRENT, persists across restart, delete with confirm
- Not adopted from the prototype: the exposure line in the Intervalometer head (it's in the plan summary)

### Header LCD

- [x] L1 `ptp-core`: GetStorageIDs / GetStorageInfo (`StorageInfo` dataset, `NikonCamera.freeImages()`), fake card in `FakeCamera`
- [x] L2 Repository: `framesLeft` read on connect, after each shot and on re-read
- [x] L3 Camera-style LCD in the header (digits, flags, battery, frames left, backlight); model moves beside the wordmark
- [x] L4 The capture button, the Intervalometer's Exposure row and the Exposure head (mode) no longer repeat what the LCD shows
- [x] L5 LCD digits in DSEG14 Classic (14-segment, OFL; license in `licenses/`)
- [ ] Manual: check GetStorageInfo's FreeSpaceInImages on a real D70, then mark it ✅ in `docs/PROTOCOL.md`
- Verified on the Pixel 6a emulator with the demo camera: portrait and landscape, backlight, 412 → 411 after a shot, `INT 001/010` during a run

## Interval time fields

- [x] T1 Interval and start delay take digits only, shown as `MM:SS` and filled from the right (`30` → 00:30, `1500` → 15:00, at most 99:59)
- [x] T3 Seconds past 59 carry into minutes: `1580` counts as 16:20 at once and the field shows 16:20 when it loses focus or on Done/Start (not while typing, so the next digit isn't shifted)
- [x] T2 Plans saved in the old free-text form (`130` = 130 s, `2.5`, `1:30`) are converted once, under new settings keys
- Verified on the Pixel 6a emulator: typing `1500` and `30`, a fifth digit ignored, total time updates

## Hardware fixes

- [x] H1 D70 shutter labels: raw 1 and 2 are labelled 1/6400 and 1/4000, the speeds the D70 actually sets (it can't be set to 1/8000 or 1/5000 through 0x500D). Found on a real D70; recorded in `docs/PROTOCOL.md` §5
- [x] H2 Settings → Camera details: model, firmware, advertised shutter properties and every raw shutter value with its label, with Copy (to check where the D70 puts 1/8000)
- [x] H3 Show an ambiguous shutter reading as both speeds (`1/8000|6400`; the LCD alternates); lists and presets keep the speed a write sets
- [x] Manual: Camera details read on the D70: 0x500D has 53 speeds + Bulb, 0xD100 all 55 + Bulb (recorded in `docs/PROTOCOL.md` §5)
- [x] H4 Prefer 0xD100 for shutter when offered (D38); FakeCamera `nikonShutter` covers it
- [ ] Manual: on the D70, set 1/8000, 1/6400, 1/5000 and 1/4000 from the app and check the body shows each

## Develop (branch `ft/develop`)

Implements `docs/DEVELOP_PLAN.md`; one commit per milestone. The task lists live in the plan.

- [x] M1 `ptp-core` card objects: ObjectInfo, object operations, `listObjects` / `thumbnail` / `download`, `FakeCard`
- [x] M2 Transport check and Camera details card probe
  - [x] Manual: Camera details → Card on a D70 fw V2.00 (a NEF-only card, 133 files): object ops, PARTIAL, NEF = 0x3000, thumbs, 836 KB/s recorded in `docs/PROTOCOL.md`
  - [x] Manual: listing time on the D70: 34 434 ms for 133 files (about 260 ms per GetObjectInfo), which led to L1
  - [ ] Manual: the same with JPEG and NEF+JPEG shots
- [x] M3 `PhotoLibrary` (in-memory), rendered demo card
- [x] M4 Develop tab and photo grid
  - Verified on the Pixel 6a emulator with the demo camera: grid with badges, open a photo, Back, a shot adds a tile, landscape grid | photo
- [x] M5a `develop-core`: `.cube` parser, LUT engine, film looks, JPEG metadata
- [x] M5b LUT library and import (store; the Import tile and delete confirm are in M6)
- [x] M6 LUT picker
  - Verified on the Pixel 6a emulator: looks rendered on the colour chart, import of `Teal Orange.cube` + `broken.cube` through the file picker (1 imported, 1 skipped), persisted across restart; only `files/luts` and DataStore on disk
- [x] M7 Editor with the strength slider
  - Verified on the Pixel 6a emulator: Slide 50 on the colour chart at 100% and 52%, hold to compare
- [x] M8 Export to the gallery
  - Verified on the Pixel 6a emulator (API 36): export at 74%, file in Pictures/Shashinki with the camera's EXIF first, XMP note, capture date in Photos; Open shows it in Google Photos
  - [ ] Manual: an export on an Android 8–9 device or emulator (legacy path and permission)
- [x] M9 Polish and docs: Export pinned under the editor's scrolling content, strength slider first (stays in view in landscape), README and screenshots
  - Not adopted: Log entries for exports. The Log counts frames and Control's LAST line shows the newest entry; an export there would read as a shot
- [ ] Manual (D70): the full Develop flow on a card with 50+ shots (grid, thumbnails, JPEG Fine download progress, export with D70 EXIF), an interval run with Develop open (no late shots), and Camera details → Card; record results in `docs/PROTOCOL.md`
- [ ] Manual: export time of a 6 MP D70 JPEG on a mid-range phone (JVM: ~120 ms single-threaded for the LUT pass; a GPU path only if the whole export exceeds ~2 s)

## Develop part 2: RAW (NEF)

Plan: `docs/DEVELOP_PLAN.md` §7. Stage A first; stage B only after the decision gate.

- [x] R1 NEF probe: `Tiff` reader, `NefLayout`, NEF section in Camera details → Card
  - [x] Manual: probed a D70 NEF (fw V2.00): full-size 3008×2000 preview, BGGR 12-bit raw, no WB_RBLevels; recorded in `docs/PROTOCOL.md`
- [x] L1 Progressive card listing: 133 files took 34 s on the D70; now handles first (placeholders at once), ObjectInfo in the background, visible first
  - [ ] Manual (D70): time to first tiles and to a complete listing on the 133-file card
- [x] R2 Develop lone NEFs from the embedded preview (byte-range reads, rebuilt EXIF)
  - Verified on the Pixel 6a emulator: the demo's NEF opens from its preview, exports with D70 EXIF and the MakerNote
  - [ ] Manual (D70): open and export a NEF from the 133-file card; time the preview download
- [x] Decision gate: stage A is good; stage B added as an option (Settings → Develop NEFs from)
- [x] B1 Nikon compressed NEF decoding (`NikonDecoder`, `NikonEncoder` for tests)
- [x] B2 Raw → sRGB (`RawDeveloper`: white balance, D70 matrix, binning/bilinear, exposure, warmth, highlights)
- [x] B3 Setting, raw path in library/ViewModel/exporter, raw sliders in the editor, demo NEFs with real raw data, fallback to the preview
  - Verified on the Pixel 6a emulator: Raw data setting, demo NEF opened from its sensor data, +1.2 EV re-render, export with EXIF and raw note
- [x] B4 Docs
- [ ] Manual (D70): open a NEF with **Raw data**; check it decodes (no fallback message), colours and white balance against the preview, and the timings

## Film looks, second set

- [x] Replace the built-in looks with Golden 200, Emerald 400, Cine 800T and Silver 400 (evoking Kodak Gold 200, Fujifilm Superia 400, Kodak Vision3 500T/800T, Ilford HP5 Plus 400); tests check each look's colour direction
  - Verified on the Pixel 6a emulator: the four looks on the colour chart
  - Not possible in a LUT: grain and halation (a spatial effect could be added to the editor later)

## Original in the picker

- [x] The picker's Original tile opens the editor with no look: the photo as it is, no Strength tab and no hold-to-compare. Export saves a JPEG source's bytes unchanged (`<name>_original.jpg`); a raw source keeps Exposure, Warmth and Highlights and is developed without a LUT
  - Verified on the Pixel 6a emulator: a JPEG, a NEF from its preview and a NEF from raw data, each exported to the gallery

## Portrait thumbnails

- [x] Grid thumbnails of vertical shots show upright: each photo's EXIF Orientation is read from its file head (one 4 KB GetPartialObject, cached for the session) and the camera thumbnail is rotated to match. Without GetPartialObject, thumbnails stay as the camera sends them. The demo's portrait scene is now a vertical shot (Orientation 6)
- [ ] Manual (D70): with auto image rotation on, shoot a vertical JPEG and a vertical NEF; check both tiles are upright, and the extra read doesn't slow the grid noticeably

## Date stamp

- [x] Settings: a date stamp on developed photos (off by default), its corner (top/bottom, left/right) and its format (`DD MON YYYY HH:MM`, `MON DD YYYY HH:MM`, `YYYY MON DD HH:MM`; MON is the month's short name in the phone's language, upper case, without a period; formats saved by earlier builds map to the one with the same order), each format shown as a DSEG14 sample
- [x] The editor previews the stamp over the photo; the export prints it at full size, upright through the EXIF Orientation. The date is EXIF DateTimeOriginal, else DateTime, else the card's capture date; undated photos get no stamp. "Original" with a stamp is re-encoded
- [ ] Manual: check the stamp on the emulator and on a vertical D70 shot exported to the gallery

## Outstanding

- Run the full hardware checklist (plan §10.3) on a D70, then mark the verified facts in `docs/PROTOCOL.md`.
- Test on a Samsung device (aggressive battery management) and a Pixel.
