# Develop tab: implementation plan

A fourth Shoot-screen tab, **Develop**. It reads the photos on the camera's card and shows them as a grid. The user
picks a photo, then picks a `.cube` LUT (or imports new ones) from a grid of LUT previews rendered on that photo. Last,
the user sets the LUT's strength with a slider and exports the result as a JPEG to the Android gallery, with the
camera's metadata.

> **Status:** M1–M9 implemented on branch `ft/develop`, one commit per milestone. Pending: the D70 hardware checks
> (M2, M9) and an export on an Android 8–9 device (M8). See `docs/TASKS.md`. Part 2 (RAW, §7): R1, L1, R2 and stage B
> (raw development as a Settings option) done; the D70 checks are pending.

This plan follows the repo's conventions: `AGENTS.md` hard rules, the `ARCHITECTURE.md` decisions and the task style of
`docs/TASKS.md`. Each milestone below is one branch (or one group of commits), can be tested on its own, and ends in a
state that can be merged.

---

## 0. Scope change and ground rules

- **This feature changes v1 scope.** `AGENTS.md` lists "image download" as out of scope. The first milestone updates
  `AGENTS.md` ("What this project is" and Status), `ARCHITECTURE.md` §9 ("Preview download" moves into the main
  sections) and `docs/TASKS.md` so agents don't reject the work.
- **Read-only on the camera.** The feature uses only standard PTP read operations (GetObjectHandles, GetObjectInfo,
  GetThumb, GetObject, GetPartialObject). It never deletes, formats, or writes objects (AGENTS "Hardware safety").
- **Rule 1 still holds.** `ptp-core` gains the object operations but no image decoding. The LUT engine is pure Kotlin
  in a new JVM module, so it is tested on the JVM like `ptp-core`.
- **Rule 3 still holds.** Every card read goes through `Session`'s mutex on the PTP IO thread, through
  `CameraRepository.guard {}`.
- **Rule 8 (legal):** the `.cube` parser is written from Adobe's public *Cube LUT Specification 1.0*. The repo ships
  no third-party LUT files. The built-in film looks are generated in code and carry generic names, not film brands
  (D46).
- **Photos come from the camera, live** (Q1). The Develop tab exists only while a camera is `Connected` (D20 is
  unchanged), and there is no offline library.
- **No photo data touches disk** (Q4, D44). Card listings, thumbnails, downloaded originals and previews live in
  memory and are gone when the camera disconnects or the process dies. The only files are the user's imported
  `.cube` LUTs (their LUT library, not a cache) and the exported JPEG in the gallery.
- **Not in this feature** (leave room for them): RAW (NEF) development, deleting or protecting photos on the card,
  crops and other edits, batch export, live view.

---

## 1. Technical facts and risks to settle first

| Topic | Fact / risk | Plan |
|---|---|---|
| Transfer speed | The D70 is USB 1.1 full speed. Expect about 0.5–1 MB/s. A Large Fine JPEG (~2.5–3 MB) takes 3–6 s, and a NEF (~5 MB) about 10 s. | Show thumbnails in the grid (GetThumb, ~5–10 KB each). Download the full image only after a photo is selected, with a progress bar. Keep the last 3 originals in memory so going back and forth doesn't re-download (D44). |
| Session blocking | `Session` holds its mutex for a whole transaction. One GetObject of 3 MB blocks capture and exposure changes for seconds. | Use **GetPartialObject 0x101B** in 512 KB chunks when the camera supports it. Other operations can run between chunks, the download can be cancelled between chunks, and progress is exact. Fall back to a single GetObject. Pick the method once at open (D9 style). |
| Interval runs | A long download or a burst of GetThumb calls could push a shot past the 500 ms "late" threshold. | While an interval runs, card reads pause: the grid shows the thumbnails already in memory and a "Paused while an interval runs" note. Originals already in memory stay editable. See D41. |
| Memory | `UsbPtpTransport.receive()` puts the whole container in RAM (64 MB cap). Everything else is in memory too (D44). | Chunked reads keep each container small; a fallback GetObject of ≤ 10 MB is acceptable. Budget, roughly: thumbnails ≤ 4 MB (LRU), originals ≤ 3 × ~3 MB, editor previews ~13 MB (two 1280 px bitmaps), picker previews ~2 MB, and a transient ~24 MB full-resolution bitmap during export. That is about 55 MB at the peak, well inside a phone's heap. Everything is released on disconnect and under `onTrimMemory`. |
| NEF | Android can't decode Nikon RAW. NEF files embed a JPEG preview, but on the D70 it is small (to be checked on hardware). | v1 develops **JPEG objects only**. A NEF that has a JPEG sibling (NEF+JPEG: same file stem) is developed from that JPEG. A NEF on its own appears in the grid with a `RAW` badge and is disabled, with a short reason. See D40. |
| Format codes | JPEG is 0x3801 (EXIF/JPEG). The D70 may report NEF as 0x3000 (Undefined) or a vendor code. Folders are associations (0x3001). | Classify by format code **and** by file extension. Skip associations. Check the real codes on the D70 and record them in `docs/PROTOCOL.md`. |
| Handle stability | PTP object handles may change between sessions. | The in-memory caches are cleared on disconnect, so handles are valid keys for the session's lifetime. Each key adds `size + captureDate` anyway, as a guard against handle reuse. |
| Orientation | `BitmapFactory` doesn't apply the EXIF Orientation tag. | Keep the pixels unrotated and copy the Orientation tag unchanged, so the gallery rotates the export the same way it rotates the original. Previews rotate in Compose from the tag. |
| Metadata | `ExifInterface.saveAttributes()` needs a file or a seekable descriptor and writes a temp file internally, which conflicts with D44. Rewriting EXIF can also break a MakerNote's internal offsets. | **Splice the original's EXIF segment, byte for byte, into the new JPEG in memory** (D45). Every tag survives, including the Nikon MakerNote. The old embedded thumbnail is unlinked (one 4-byte offset set to 0). The LUT name and strength go into a small XMP segment (`xmp:CreatorTool = Shashinki`, `dc:description`). |
| Gallery write | MediaStore needs no permission on API 29+. API 26–28 needs `WRITE_EXTERNAL_STORAGE`. | `WRITE_EXTERNAL_STORAGE` with `maxSdkVersion="28"`, requested only when exporting on API 26–28. On 29+, insert with `IS_PENDING` under `Pictures/Shashinki` and write the finished bytes straight to the `ContentResolver` output stream. |
| LUT performance | The D70 makes 6 MP images (3008×2000). A pure-Kotlin trilinear LUT over 6 MP takes roughly 0.3–1 s across cores. | Export is a one-off job with progress. The slider preview doesn't recompute the LUT; it blends two precomputed bitmaps (see M7). |

---

## 2. Target architecture

```
app
 ├─ ui/develop/   DevelopTab (Library → LutPicker → Editor), DevelopViewModel
 ├─ data/develop/ PhotoLibrary (card listing, in-memory thumbs + originals) ──► CameraRepository ──► NikonCamera
 │                LutStore (imported .cube files: the only files written)
 │                Developer (decode from bytes, apply LUT, preview pair)  ──► develop-core
 │                GalleryExporter (in-memory JPEG + spliced EXIF → MediaStore stream)
 │
develop-core (NEW, pure Kotlin/JVM, explicitApi)   dev.shashinki.develop
 │   CubeParser, Lut (3D + 1D), LutApplier (IntArray ARGB, strength), FilmLooks (generated),
 │   JpegMetadata (EXIF APP1 splice, thumbnail unlink, XMP segment)
 │
ptp-core (extended)
     Datasets: ObjectInfo;  Session: getObjectHandles/getObjectInfo/getThumb/getObject/getPartialObject
     NikonCamera: listObjects(), thumbnail(), download(…) with a DownloadMethod chosen at open
     FakeCamera: a FakeCard with injectable objects
```

New dependencies: none required. Orientation and DateTimeOriginal are read by `develop-core`'s `JpegMetadata` (it
already parses the EXIF segment). `androidx.exifinterface` is optional, for reading from a `ByteArrayInputStream`
only. There is no image-loading library: thumbnails are small `ByteArray`s decoded with `BitmapFactory` into an
`LruCache`.

UI state machine of the tab (no Navigation library, so D20 and D31 stay):

```
Library(grid) ──select──► LutPicker(photo) ──select LUT──► Editor(photo, lut, strength) ──Export──► done toast
     ▲                         │  ▲                              │
     └────────── Back ─────────┘  └──────────── Back ────────────┘
```

`DevelopViewModel` holds the step. Back (a `BackHandler` inside the tab) moves up one step. The selected handle, LUT
id and strength survive rotation through `SavedStateHandle`.

---

## 3. Milestones

Dependency graph. **Track A** (card) and **Track B** (LUT) are independent until M6:

```
Track A:  M1 ptp-core objects ─► M2 hardware probe ─► M3 PhotoLibrary ─► M4 Develop tab + grid ─┐
                                                                                                ├─► M6 LUT picker ─► M7 Editor ─► M8 Export ─► M9 Polish
Track B:  M5a develop-core LUT engine ─► M5b LutStore + import ─────────────────────────────────┘
```

Each milestone lists its **goal**, **tasks** (one commit each), **tests**, and **done when** (the exit check).

---

### M1: `ptp-core` card objects (branch `dv1-ptp-objects`)

**Goal:** list and read the card's objects through `NikonCamera`, with JVM tests and an emulated card in `FakeCamera`.

Tasks:
- [x] M1.1 Constants in `Ptp`: `OC_GET_OBJECT_HANDLES 0x1007`, `OC_GET_OBJECT_INFO 0x1008`, `OC_GET_OBJECT 0x1009`,
      `OC_GET_THUMB 0x100A`, `OC_GET_PARTIAL_OBJECT 0x101B`. Format codes `OFC_ASSOCIATION 0x3001`,
      `OFC_EXIF_JPEG 0x3801`, `OFC_UNDEFINED 0x3000`. Responses `RC_INVALID_OBJECT_HANDLE 0x2009`,
      `RC_NO_THUMBNAIL_PRESENT 0x2010` (add any that are missing).
- [x] M1.2 `ObjectInfo` dataset (parse + encode, ISO 15740 §5.5.2) in `Datasets.kt`: storageId, format, protection,
      compressedSize, thumbFormat, thumbSize, thumb W×H, image W×H, bitDepth, parent, associationType/Desc, sequence,
      filename, captureDate, modificationDate, keywords. Add a PTP DateTime string parser
      (`YYYYMMDDThhmmss[.s]`) that returns a plain value type (no `java.time` zones).
- [x] M1.3 `Session`: `getObjectHandles(storage = 0xFFFFFFFF, format = 0, parent = 0)`, `getObjectInfo(handle)`,
      `getThumb(handle)`, `getObject(handle)`, `getPartialObject(handle, offset, max)`.
- [x] M1.4 `NikonCamera`:
  - `DownloadMethod { PARTIAL, WHOLE, NONE }`, resolved once at open from DeviceInfo operations (D9);
  - `suspend fun listObjects(): List<CardObject>`: walks the handles, skips associations, and returns typed
    `CardObject(handle, info, kind = JPEG | RAW | OTHER)`, newest first by capture date, then sequence;
  - `suspend fun thumbnail(handle): ByteArray?`: `null` on NoThumbnailPresent;
  - `fun download(handle, size): Flow<DownloadProgress>`: a cold flow that emits `Chunk(bytes, offset, total)` and
    yields between chunks, so cancellation and other transactions can interleave. One `getPartialObject` per
    512 KB chunk, or one `getObject` for WHOLE;
  - typed errors: `CardException.NotSupported`, `CardException.ObjectGone(handle)`, `CardException.NoCard`
    (add them to `NikonErrors.kt` and to the §6 error model).
- [x] M1.5 `FakeCamera` card: a `FakeCard` holding `FakeObject(name, format, bytes, thumb, captureDate, w, h)`,
      injectable through the constructor (`FakeCamera(card = …)`). It answers all five operations, with switches for
      "no GetPartialObject", "no thumbnails" and "no card". A capture adds a new object produced by an injectable
      `(shotIndex) -> FakeObject` factory. The default factory returns a small fixed byte array (PTP doesn't care what
      the bytes are). The capture event's handle is the new object's handle (it already emits `0x10000 + shots`).
- [x] M1.6 Docs: `docs/PROTOCOL.md` gets the object operations, the ObjectInfo layout and the format codes, marked
      *not yet checked on the D70*. `ARCHITECTURE.md` gets §2.2 file table rows and D39/D40 (see §5). `AGENTS.md`
      gets the scope note.

Tests (JVM, test-first per AGENTS):
- ObjectInfo round-trip, with a hand-built byte vector that includes empty strings and a DateTime with `.s`;
- handle listing skips associations and sorts newest first;
- PARTIAL download reassembles exactly (an odd size, not a multiple of the chunk size) and emits monotonic progress;
- WHOLE fallback when `GetPartialObject` isn't advertised;
- cancelling the download flow mid-way leaves the session usable (the next `readExposure` works);
- a capture during a PARTIAL download interleaves between chunks (both complete);
- InvalidObjectHandle becomes `ObjectGone`, and NoThumbnailPresent becomes a `null` thumbnail;
- capture then `listObjects()` shows the new object with the handle from `CaptureResult`.

**Done when:** `./gradlew :ptp-core:test` is green, and the existing 48+ tests still pass.

---

### M2: Transport check and hardware probe (branch `dv2-probe`)

**Goal:** confirm the operations on a real D70 before any UI depends on them. This repeats what H2 did for shutter
speeds.

Tasks:
- [x] M2.1 `ptp-android` test: `SimulatedUsb` with a multi-MB data container (e.g. 3 MB GetObject) and with
      GetPartialObject chunks over 64-byte packets. Checks reassembly, ZLP handling at exact packet multiples, and
      that the 10 s read timeout applies per bulk read, not per container.
- [x] M2.2 Settings → Camera details: add a "Card" section to `CameraRepository.cameraDetails()`: the advertised
      object operations, `DownloadMethod`, the object count, and the first 5 objects (filename, format code, size,
      thumb size, image W×H, capture date). Copy already exists.
- [x] M2.3 Same report: time one GetThumb and one 512 KB GetPartialObject and print the throughput in KB/s.
- [ ] Manual (D70, pending: needs the camera): read Camera details with a card that holds JPEG, NEF and NEF+JPEG shots. Record in
      `docs/PROTOCOL.md` ✅ the NEF format code, whether 0x101B is supported, the thumbnail size and format, the
      measured throughput, and the size of the NEF's embedded preview if it can be seen.

Tests: `./gradlew :ptp-android:testDebugUnitTest`, and the `cameraDetails` test in `app` with `FakeCameraLink`.

**Done when:** the protocol facts the later milestones rely on are ✅ in `docs/PROTOCOL.md`, or marked as unknown with
the fallback that will be used. **If the D70 lacks GetPartialObject**, M3 keeps the WHOLE path and the interval gating
(D41) becomes mandatory rather than precautionary.

---

### M3: `PhotoLibrary` data layer (branch `dv3-library`)

**Goal:** an app-level repository that the Develop UI observes. It needs no UI to test.

Tasks:
- [x] M3.1 `data/develop/CardPhoto` (the UI model: id key, handle, filename, capture date, W×H, kind, `jpegSibling`
      for NEF+JPEG pairs, `developable: Boolean`, the reason when it isn't) and the pairing logic (same stem,
      same folder).
- [x] M3.2 `PhotoLibrary` (`@Singleton`):
  - `photos: StateFlow<LibraryState>` (`Idle | Loading | Ready(list) | NoCard | Unsupported | Paused | Error(UiText)`);
  - `refresh()` reads through `CameraRepository.guard { camera.listObjects() }`. It runs on connect, on each
    `ObjectAdded` event (debounced 500 ms, which reuses the `DevicePropChanged` re-read pattern) and when the user
    pulls to refresh;
  - `thumbnail(photo): ByteArray?`: a memory `LruCache` (~4 MB, sized in bytes), then the camera. The library
    fetches thumbnails lazily as grid cells appear, one at a time through the session;
  - `download(photo): Flow<Progress | Done(ByteArray)>`: chunks are assembled into one `ByteArray` presized from
    ObjectInfo's `compressedSize`. The finished original goes into an in-memory LRU of the **last 3 originals**, and
    a cancelled download releases its buffer. Nothing is written to disk (D44);
  - **interval gating** (D41): while `IntervalController.progress.running`, camera reads are refused with
    `Paused`, and the in-memory caches still serve;
  - **memory pressure**: `onTrimMemory(RUNNING_LOW / UI_HIDDEN)` clears the originals except the one being edited,
    and `TRIM_MEMORY_COMPLETE` clears everything.
- [x] M3.3 `CameraRepository`: expose `listObjects` / `thumbnail` / `download` wrappers through `guard {}`, so a
      transport failure closes the camera and sets `Failed`, as it does for other operations. Clear all of
      `PhotoLibrary`'s memory on disconnect.
- [x] M3.4 Demo content: `DemoCardContent` (app) renders test photos with Android `Bitmap`/`Canvas` and encodes them
      as JPEG. Use gradients, colour patches and a skin-tone strip, so LUT differences show. Add EXIF Make/Model/
      exposure taken from the demo exposure at capture time, plus a 160×120 thumbnail. Inject it through
      `FakeCamera(card = …)` in `connectDemo()`. The demo card starts with ~6 photos plus one NEF-only and one
      NEF+JPEG pair, so badges and pairing show.

Tests (JVM, `FakeCameraLink` with the real `NikonCamera`, as the existing repository tests do):
- refresh lists the fake card; a capture adds an item through ObjectAdded;
- thumbnail cache hits avoid a second PTP read (count the operations in `FakeCamera`);
- download returns the exact bytes; a fourth original evicts the oldest; re-selecting a cached original makes no PTP
  read; cancellation leaves nothing cached;
- disconnect empties every cache; no file appears under `cacheDir` or `filesDir` during listing or download;
- NEF+JPEG pairing; a NEF on its own is not developable;
- `Paused` during a running interval, and back to `Ready` after it ends;
- a transport error during download sets `CameraState.Failed`;
- no card gives `NoCard`.

**Done when:** `./gradlew :app:testDebugUnitTest` is green.

---

### M4: Develop tab and photo grid (branch `dv4-tab`)

**Goal:** the fourth tab is visible and shows the card. Selecting a photo downloads it. Nothing is applied yet.

Tasks:
- [x] M4.1 `ShootTab.DEVELOP` with the existing `px_image` pixel icon (Memory set, already licensed) and `tab_develop` in `strings.xml`. Check that four keys fit the bottom bar
      at 360 dp, and the side rail in landscape.
- [x] M4.2 `ui/develop/DevelopViewModel`: the step machine (`Library | LutPicker | Editor`), the selected photo,
      download progress. Uses `SavedStateHandle`.
- [x] M4.3 `ui/develop/LibraryPane`: a `LazyVerticalGrid` (adaptive, min 96 dp cells, 3–4 columns on phones) with
      square thumbnails, a filename caption, `RAW` / `NEF+JPG` badges, a disabled look for undevelopable items,
      newest first, pull-to-refresh, and empty / no-card / paused / error states in the design's components
      (`Meta`, `Rule`, `Toast`; tokens from `Shashinki.colors` / `Shashinki.type`).
- [x] M4.4 Selecting a photo starts the download, with a progress overlay (percentage plus a Cancel button), then moves
      to the `LutPicker` step. For now the step shows only the downloaded image (a placeholder until M6).
- [x] M4.5 Wide layout (≥ 600 dp landscape): grid | selected-photo panel, following the other tabs' two-column split.
- [x] M4.6 Back inside the tab steps back. Leaving the tab keeps the step. Disconnecting the camera ends the
      session and drops all photo memory (Q1, D44). An export already in progress finishes, because it holds its own
      copy of the bytes.

Tests: Robolectric Compose tests of the stateless `LibraryPane` (states, badges, the disabled click) and the tab bar
showing four tabs. ViewModel tests for the step machine and download cancellation.

Manual (emulator, demo camera): the grid shows the demo photos; a capture on Control adds a tile on Develop;
selecting a photo shows progress and the photo; rotation keeps the selection.

**Done when:** the app tests and `:app:lintDebug` are clean, and the emulator check above passes.

---

### M5a: `develop-core` LUT engine (branch `dv5-lut-core`; can start in parallel with M1)

**Goal:** parse `.cube` files and apply them to pixels, with strength, as pure Kotlin tested on the JVM.

Tasks:
- [x] M5a.1 New module `:develop-core` (Kotlin/JVM, `explicitApi()`, JDK 17, no dependencies but the stdlib).
      Register it in `settings.gradle.kts`, the version catalog and `ARCHITECTURE.md` §2 (`app ──► develop-core`).
- [x] M5a.2 `CubeParser.parse(text: Sequence<String>): Lut`. It supports:
  - `TITLE`, `LUT_3D_SIZE` (2–256), `LUT_1D_SIZE` (2–65536), `DOMAIN_MIN` / `DOMAIN_MAX`, `#` comments and blank lines;
  - the red-fastest data order, and CRLF line endings.
  It fails with a typed `CubeException`: `MissingSize`, `WrongEntryCount(expected, got)`, `BadNumber(line)`,
  `BadDomain`, `SizeOutOfRange`, `Both1DAnd3D` (unsupported). It also caps file size at 32 MB, so a malformed import
  can't exhaust memory.
- [x] M5a.3 `Lut` (sealed: `Lut3D(size, FloatArray)`, `Lut1D(size, FloatArray)`), with `title` and `domain`.
- [x] M5a.4 `LutApplier.apply(src: IntArray /*ARGB*/, dst: IntArray, lut, strength: Float)`. It uses **tetrahedral**
      interpolation for 3D (more accurate than trilinear on hue edges, with the same cost) and linear interpolation
      for 1D. Domain scaling, alpha passed through, `strength ∈ [0,1]` blended as
      `out = in + (lut(in) − in)·s` in 8-bit sRGB, rounded and clamped. Run over row bands with a configurable
      parallelism (the app passes `Dispatchers.Default`).
- [x] M5a.5 `FilmLooks`: four film-era looks, each a parametric transform (per-channel tone curves, a saturation
      and hue matrix, split toning, a black-point lift) baked into a 33³ `Lut3D` in code. They are tuned by eye
      against a colour chart and skin tones; they are not measured from real stock. Generic names, no brands (D46):

      | Name | Inspired by (docs only, not shown in the UI) | Character |
      |---|---|---|
      | **Golden 200** | Kodak Gold 200 (1980s consumer colour negative) | Warm yellow-gold highlights, medium contrast, a little extra colour; bright sun and golden hour |
      | **Emerald 400** | Fujifilm Superia 400 (1990s consumer colour negative) | Cool emerald-green shadows, punchy contrast; overcast, shade and flash |
      | **Cine 800T** | Kodak Vision3 500T / 800T (tungsten motion-picture negative) | Cyan-blue shadows, warm highlights, deep blacks, a red push in the brightest highlights (halation itself is a glow a LUT can't make) |
      | **Silver 400** | Ilford HP5 Plus 400 (classic black-and-white negative) | Neutral silver monochrome, panchromatic mix, classic contrast with a soft toe |

      The first set (Portrait 400, Slide 50, Cine 500T, Mono 400) was replaced by these at the user's request.
      Grain isn't a colour mapping, so no look includes it.

      Generation runs once per process, lazily, takes a few ms, and is cached.
- [x] M5a.6 `JpegMetadata` (pure Kotlin, used by M8): a JPEG segment reader and writer. It
  - finds the EXIF APP1 segment;
  - reads Orientation and DateTimeOriginal (IFD0 and the EXIF sub-IFD);
  - unlinks IFD1 (the thumbnail) by setting IFD0's next-IFD offset to 0, with byte order respected;
  - builds an XMP APP1 segment;
  - `splice(newJpeg, exifApp1, xmp): ByteArray` inserts both segments after SOI and removes any APP0/APP1 the encoder
    wrote.

Tests (JVM): identity LUT (sizes 2, 17, 33) returns the input exactly; known vectors (a LUT that swaps R/B, a
1D gamma); `strength = 0` returns the input and `0.5` the midpoint; corners and out-of-domain values clamp; every
parser error case; a 33³ file with a DOMAIN header and comments; a benchmark smoke test (6 MP, 33³, logs ms, not
asserted).
Film looks: deterministic output (a golden checksum), no NaN, black stays dark and white stays light (luminance is
monotonic along the grey axis), Silver 400 gives R = G = B, and each colour look moves a reference skin tone and a
reference sky in the intended direction.
`JpegMetadata`: splice round-trip on a hand-built JPEG with a big-endian (Nikon) and a little-endian EXIF; the
original APP1 is byte-identical apart from the 4 unlinked bytes; Orientation and the date are read back; a JPEG
without EXIF gets only XMP.

**Done when:** `./gradlew :develop-core:test` is green.

---

### M5b: LUT library and import (branch `dv5b-lut-store`)

**Goal:** the user can import `.cube` files, which persist and are listed and deleted. Testable without the photo UI.

Tasks:
- [x] M5b.1 `data/develop/LutStore`: imported files are copied into `filesDir/luts/<uuid>.cube`, and an index (id,
      display name from `TITLE` or the filename, size, import date) is kept as JSON in a Preferences DataStore,
      reusing the PresetStore pattern (D35). The four film looks are listed first and can't be deleted. These files
      are the user's LUT library, so they persist, unlike photo data (D44).
- [x] M5b.2 Import uses `ActivityResultContracts.OpenMultipleDocuments` with `*/*`, because `.cube` has no standard MIME
      type. Each file is accepted by its `.cube` extension and a successful parse. The result is a typed summary
      ("3 imported, 1 skipped: wrong entry count"). Duplicates (same content hash) are skipped.
- [x] M5b.3 Parsed LUTs are kept in memory (`LruCache` by id, sized by float count) so the picker doesn't re-parse.
- [x] M5b.4 Delete (store side); the in-place confirm is part of the M6 picker.

Tests: store round-trip (Robolectric, as in `DataStorePresetsTest`), import of valid, invalid and duplicate files from
a temp `Uri`, delete removes both the file and the index entry, built-ins can't be deleted.

**Done when:** the app tests are green. A debug-only check (or the M6 UI) shows imported LUTs surviving an app restart.

---

### M6: LUT picker (branch `dv6-picker`; needs M4 + M5b)

**Goal:** after a photo is chosen, show a grid of that photo rendered with each LUT, plus an Import tile.

Tasks:
- [x] M6.1 `data/develop/Developer.previewBase(bytes)`: decode the in-memory original
      (`BitmapFactory.decodeByteArray`) with `inSampleSize` to about 1280 px on the long edge (the editor's base) and
      to about 256 px (the picker's base). Read Orientation through `JpegMetadata` for display rotation.
- [x] M6.2 `Developer.thumbnail(lut, base256)`: apply the LUT at strength 1 on `Dispatchers.Default` and cache it per
      (photo, lut). Render lazily as cells appear, with at most 2 jobs at once, cancelled when they scroll away.
- [x] M6.3 `ui/develop/LutPickerPane`: the photo header (filename, capture date) and a `LazyVerticalGrid`. The cells
      are *Original* (no LUT), then the built-ins, then the imported LUTs; each shows the preview thumbnail and the
      name. The last cell, **Import .cube**, opens M5b's picker; new LUTs appear and render in place. Long-press
      opens Delete for imported LUTs.
- [x] M6.4 Selecting a LUT moves to `Editor`.

Tests: Robolectric pane test (cells, the Import tile, the long-press delete confirm); a `Developer` test with a
synthetic bitmap and an R/B-swap LUT (the thumbnail pixels are swapped); ViewModel transitions.

Manual (emulator, demo camera): pick a demo photo, see each built-in rendered on it, import a `.cube` from the
emulator's Downloads, and see it appear.

**Done when:** the tests are green and the emulator check passes.

---

### M7: Editor with the strength slider (branch `dv7-editor`)

**Goal:** a live preview of the chosen LUT on the photo, with a strength slider.

Tasks:
- [x] M7.1 Preview pair: when the editor opens, compute `graded = apply(lut, base1280, strength = 1)` once. Because
      the strength blend is linear in the same 8-bit space the engine uses, drawing `graded` at
      `alpha = strength` over `original` gives the same result as applying at that strength (D42). The slider
      therefore never recomputes, and dragging is a redraw.
- [x] M7.2 `ui/develop/EditorPane`: the image (fit, orientation applied), a 0–100% slider (default 100%, 1% steps,
      the value shown in the design's type), **press and hold the image to compare** with the original, a LUT
      name with Change (back to the picker). The **Export** button lands with M8.
- [x] M7.3 Pinch to zoom and pan on the preview (optional; 1:1 inspection is useful before export).
- [x] M7.4 Wide layout: the image on the left, the controls on the right.

Tests: ViewModel (strength clamped, survives rotation); a Compose test (slider semantics, hold-to-compare state);
a unit test that compares, pixel by pixel within ±1, the alpha-composited preview math with
`LutApplier.apply(strength = s)`, which guards D42.

**Done when:** the tests are green, and on the emulator the slider drags without jank (no recomputation logged).

---

### M8: Export to the gallery with metadata (branch `dv8-export`)

**Goal:** save the developed photo at full resolution as a JPEG in the gallery, with the camera's EXIF.

Tasks:
- [x] M8.1 `GalleryExporter.export(original: ByteArray, lut, strength)`. JPEG quality is **fixed at 95** and the size
      is the **original's full resolution** (Q2; there are no settings for these yet). Every step stays in memory
      (D44):
  1. decode the original bytes at full resolution (`ARGB_8888`; 6 MP is 24 MB, mutable). An `OutOfMemoryError`
     becomes `ExportException.OutOfMemory` (band decoding with `BitmapRegionDecoder` was dropped: `compress` needs the
     whole bitmap anyway);
  2. apply the LUT in place on `Dispatchers.Default`, one band of rows at a time through a reused `IntArray`,
     reporting progress per band;
  3. `compress(JPEG, 95)` into a `ByteArrayOutputStream` presized to about 1.5× the original. Recycle the bitmap
     straight after;
  4. `JpegMetadata.splice`: the original's EXIF APP1 copied verbatim (every tag: Make, Model, dates, exposure, lens,
     Orientation, GPS, the Nikon MakerNote) with IFD1 unlinked, plus an XMP segment with
     `xmp:CreatorTool = Shashinki` and `dc:description = "<LUT name> <NN>%"`. Pixels stay unrotated, so the copied
     Orientation stays correct;
  5. insert into `MediaStore.Images` with `DISPLAY_NAME = <stem>_<lut>.jpg`, `MIME_TYPE`, `DATE_TAKEN` (from
     DateTimeOriginal), `DESCRIPTION`, and on 29+ `RELATIVE_PATH = Pictures/Shashinki` and `IS_PENDING = 1`. Write
     the bytes to `openOutputStream(uri)`, then clear `IS_PENDING`. On failure, delete the pending row. On 26–28,
     write to `Pictures/Shashinki` with the legacy permission;
  6. return the content `Uri`, or a typed `ExportException` (`OutOfMemory`, `NoSpace`, `PermissionDenied`,
     `WriteFailed`).
- [x] M8.2 The export runs in an application-scoped job, so a rotation or a tab switch doesn't kill it. The UI shows
      progress, then a toast: "Saved to Pictures/Shashinki" with **Open**, which sends `ACTION_VIEW` on the Uri.
- [x] M8.3 Manifest: `WRITE_EXTERNAL_STORAGE` with `android:maxSdkVersion="28"`. The runtime request happens only on
      API ≤ 28, when Export is tapped.
- [x] M8.4 `strings.xml` error copy, in the plan §9.3 tone.

Tests (Robolectric): the exported bytes carry the original's EXIF segment unchanged apart from the IFD1 link (using a
fixture JPEG generated in the test with a MakerNote-like blob), plus the XMP description; the inserted MediaStore row
has the right name, path and date; a failed write leaves no pending row; the pixels of a small image match
`LutApplier` output within JPEG tolerance (compare the mean error); no file appears under `cacheDir`; typed failures
map to messages.

Manual (emulator and a real phone): the exported image appears in Google Photos / Files with the right date and
rotation, and its details show the camera model, shutter, aperture and ISO.

**Done when:** the tests are green, and the manual check passes on the emulator (API 34+) and on one API 26–28 device
or emulator.

---

### M9: Polish, docs and hardware run (branch `dv9-polish`)

Tasks:
- [ ] M9.1 (pending a real phone) Performance pass with the `android-profiler` skill: grid scroll with 300+ objects, picker rendering, export
      time on a 6 MP image. Use a GPU path (AGSL `RuntimeShader` on API 33+) only if CPU export takes more than ~2 s
      on a mid-range phone. The CPU path stays the reference and the fallback.
- [x] M9.2 Accessibility: content descriptions on tiles (filename, date, RAW state), slider state description, 48 dp
      targets.
- [ ] M9.3 Not adopted: a Log entry per export. The Log counts frames and Control's LAST line shows the newest
      entry, so an export there would read as a shot. The export toast and the gallery are the record instead.
- [x] M9.4 Docs: the `ARCHITECTURE.md` module table, data flow (§5.7 Develop), threading (who runs LUT work), error
      model (CardException, CubeException, ExportException), decisions D39–D46; `README.md` feature list and a
      screenshot; `docs/TASKS.md` section ticked; `AGENTS.md` Status line.
- [ ] Manual (D70, pending: needs the camera): the full flow on a card with 50+ shots: the grid loads, thumbnails arrive, a JPEG Fine download
      shows real progress, an export opens in the gallery with D70 EXIF, and an interval run pauses card reads
      without late shots. Record the results in `docs/PROTOCOL.md` ✅.

**Done when:** all module tests and lint pass, the D70 checklist is done, and the docs are updated.

---

## 4. Full-feature acceptance test (after M9)

1. Connect the D70 (or the demo camera) and take 3 shots on Control. Develop shows them first, with thumbnails.
2. Select a JPEG. A progress bar runs and the LUT grid appears with previews of *that* photo.
3. Import two `.cube` files (one 33³, one with DOMAIN headers) and one broken file. Two are added, one is reported as
   skipped.
4. Pick a LUT. Drag the slider from 0 to 100% smoothly. Hold the image to compare.
5. Export at 70%. The toast's Open shows the image in the gallery, with the right orientation, the D70's EXIF and the
   description "Warm 70%".
6. Start a 5 s × 5 interval and open Develop. Card reads pause, photos already in memory stay editable, and the
   interval summary has no late shots.
7. Unplug during a download. The download is cancelled, the photo memory is released, and the app shows "Camera
   disconnected". Plugging back in lists the card again from scratch.
8. Check that no photo data was written outside the gallery: `run-as dev.shashinki.app ls -R cache files` shows only
   `files/luts/` and the DataStore files.

---

## 5. Proposed decisions (to add to `ARCHITECTURE.md` §8)

| # | Decision | Reason | Alternatives rejected |
|---|---|---|---|
| D39 | Card reads through `NikonCamera` with a `DownloadMethod` (PARTIAL via 0x101B in 512 KB chunks, WHOLE via 0x1009) resolved at open | USB 1.1 transfers take seconds. Chunks let capture interleave, allow cancellation, and give exact progress | Always GetObject (blocks the session for seconds); a streaming `Transport` API (larger change to a blocking interface) |
| D40 | Develop JPEG objects only. NEF+JPEG pairs use the JPEG, and a NEF on its own is listed but disabled | Android can't decode NEF, and a RAW decoder (LibRaw: LGPL/CDDL; dcraw-derived code) has licence and size costs | Developing the NEF's embedded preview (too small on the D70, to be confirmed in M2) |
| D41 | Card reads pause during an interval run; photos already in memory stay editable | Keeps shots on schedule (the 500 ms late threshold) | Allowing reads with lower priority (the session has no priorities) |
| D42 | The slider preview is an alpha composite of a strength-1 graded preview over the original; export applies the same blend per pixel | The blend is linear in 8-bit sRGB, so the composite matches the export exactly; the slider never recomputes | Re-applying the LUT on every slider change (janky on 1 MP); a GPU shader (needs API 33+ or GL plumbing) |
| D43 | New pure-Kotlin `develop-core` module for `.cube` parsing, LUT application, film looks and JPEG metadata splicing | JVM-testable, no Android, and it keeps image processing out of `ptp-core` (which is about PTP) | Putting it in `app` (Robolectric-only tests); in `ptp-core` (wrong responsibility) |
| D44 | Photo data lives only in memory: thumbnail LRU (~4 MB), the last 3 originals, previews; all cleared on disconnect and trimmed under memory pressure. Only imported LUTs and the gallery export touch storage | Photos are read live from the camera (Q1). Nothing goes stale, and nothing is left behind on the phone. The peak is about 55 MB | A disk cache in `cacheDir` (re-download avoided, but leaves copies and needs a "clear" setting) |
| D45 | Export metadata: the original EXIF APP1 is spliced verbatim into the new JPEG, with IFD1 unlinked; LUT details go in XMP | Keeps every camera tag, including the MakerNote, and needs neither a temp file nor an EXIF rewriter | `ExifInterface.saveAttributes` (needs a file or descriptor and writes a temp file; a tag whitelist drops the MakerNote) |
| D46 | Four built-in film looks generated in code under generic names that allude to their film (Golden 200, Emerald 400, Cine 800T, Silver 400) | Rule 8 (no third-party LUT files). Generic names avoid implying a film maker's endorsement or a measured emulation | Shipping downloaded film LUTs; naming them after film stocks |

---

## 6. Answered questions

- **Q1: Develop without a camera?** No. Photos are read directly from the camera, and Develop exists only while
  `Connected`.
- **Q2: Export options.** Fixed for now: JPEG quality 95, full resolution. A later change can make them settings.
- **Q3: Built-in looks.** Yes: 3–4 film-era looks (M5a.5, D46).
- **Q4: Cache.** Everything stays in memory (D44, D45). There is no disk cache and no "clear" setting.
- **Q5: RAW (NEF) development?** Yes, in stages (§7): first the JPEG preview embedded in the NEF, then, after a
  decision gate, a pure-Kotlin raw decoder for the D70.

---

## 7. Part 2: RAW (NEF) development

Today a NEF on its own is listed but can't be developed (D40). Part 2 makes NEFs developable in two stages, with a
gate between them. Stage A reuses the whole JPEG pipeline; stage B decodes the sensor data itself.

**Ground rules, as in §0:**
- Read-only on the camera.
- Photo data in memory only (D44).
- No GPL or LGPL code and no native code (stage B is pure Kotlin in `develop-core`). Format facts and colour matrices
  are facts and may be used (rule 8).
- The D70 is the reference body: other bodies' NEFs get stage A only, unless stage B is extended to them.

### 7.1 Facts to settle first

| Topic | What is expected (public documentation) | Settled by |
|---|---|---|
| NEF layout | A TIFF file. IFD0 holds a small thumbnail. SubIFDs (tag 0x014A) hold the embedded JPEG preview (`JPEGInterchangeFormat` 0x0201 / `…Length` 0x0202) and the raw image (`NewSubfileType` 0, Nikon compression 34713). | R1 probe |
| Preview size | ✅ D70: a full-size 3008×2000 JPEG of about 770 KB at offset 131 072, so stage A exports at full resolution. | R1 probe |
| Where things sit | The preview and the raw strip are at offsets the IFDs give, so they can be read with GetPartialObject without downloading the whole ~5 MB file. | R1 probe |
| Raw encoding | ✅ D70: 3040×2014, 12-bit, compression 34713, NEFCompression 1 (lossy type 1), linearization table present (1 412 B), CFA BGGR. ⚠ `WB_RBLevels` (0x000C) is absent: white balance must come from another MakerNote tag (probably ColorBalance 0x0097). The black level is still to be found. | R1 probe, then R4/R5 |
| Colour | The D70's camera-to-XYZ matrix is a published constant (it ships in open-source raw converters and Adobe's DNG profiles). It is copied as a number table, not as code. | R5 |

### 7.1a Card listing speed (L1, before R2)

✅ D70: listing a 133-file card took **34.4 s** (about 260 ms per GetObjectInfo), and the grid shows nothing until
it's done.

- [x] L1.1 `PhotoLibrary` lists in two steps. First GetObjectHandles (one request), which shows placeholder tiles at
      once, newest first by handle. Then ObjectInfo for each handle, one at a time in the background, visible tiles first, filling in names,
      dates, kinds and thumbnails as they arrive.
- [x] L1.2 ObjectInfo already read is kept in memory for the session (D44), so reopening the tab or refreshing only
      reads new handles. A refresh diffs the handle list.
- [x] L1.3 Interval gating (D41) pauses the page reads too.
- [x] L1.4 Tests: tiles appear before any ObjectInfo is read; the visible range is read first; a refresh reads only
      new handles (count operations in `FakeCamera`).
- [ ] Manual (D70): time to first tiles and to a complete listing on the 133-file card.

### 7.2 Stage A: the embedded preview

#### R1: NEF probe (branch `raw1-probe`)

**Goal:** know what a D70 NEF holds before relying on it. Testable without any UI change.

- [x] R1.1 `develop-core`: `Tiff` (reader over `SparseBytes`), a general reader for TIFF IFDs. It follows the IFD chain and SubIFDs, both
      byte orders, and the EXIF and MakerNote pointers (Nikon's MakerNote carries its own TIFF header). It reuses and
      generalizes `JpegMetadata`'s internal reader.
- [x] R1.2 `develop-core`: `NefLayout.parse(head: ByteArray, size: Long)`. From the first bytes of a NEF it lists the
      images (thumbnail, preview, raw) with offset, length, dimensions and compression. When an IFD points past
      `head`, it reports how many more bytes it needs, so the caller can read further (`NeedMore(offset, length)`).
- [x] R1.3 Settings → Camera details → Card: for the first NEF on the card, read its head with GetPartialObject and
      print `NefLayout`: preview size and bytes, raw size and compression, and where the MakerNote's
      linearization table and WB levels sit.
- [ ] Manual (D70, pending: needs the camera): run the probe and record the facts in `docs/PROTOCOL.md` ✅ (new section "NEF on the D70").

Tests (JVM): a hand-built little-endian and big-endian TIFF with SubIFDs; a truncated head returns `NeedMore`; a
synthetic NEF-shaped file (IFD0 thumbnail, SubIFD preview JPEG, SubIFD raw strip) is parsed exactly.

**Done when:** `./gradlew :develop-core:test` is green and the D70's NEF layout is recorded.

#### R2: develop NEFs from their preview (branch `raw2-preview`)

**Goal:** a NEF on its own opens in the picker and exports like a JPEG.

- [x] R2.1 `NikonCamera` / `PhotoLibrary`: `downloadRange(handle, offset, length)` (GetPartialObject), and
      `previewOf(photo)`. It reads the head (64 KB, then more if `NeedMore`), then only the preview's byte range.
      With the WHOLE download method it falls back to the whole file and slices it in memory.
- [x] R2.2 `CardPhoto`: a lone NEF becomes developable from its preview (`source = PREVIEW`). The badge stays `RAW`,
      and the photo header says "camera preview".
- [x] R2.3 EXIF for the export: the preview has no EXIF of its own, so the NEF's EXIF (IFD0 + EXIF IFD + MakerNote)
      is rebuilt as an APP1 segment from the TIFF. Tags whose offsets point into the TIFF must be relocated, so
      `JpegMetadata` gains a writer that copies IFD entries with their values. The Nikon MakerNote is copied as is
      (its offsets are relative to itself); it is dropped only if the segment would exceed 64 KB.
- [x] R2.4 Not needed: the D70's preview is full size (3008×2000). Other bodies with a smaller preview would cap the
      export at its size, and the editor would say so.
- [x] R2.5 Docs: D40 superseded by D47 (below); `PROTOCOL.md`; `ARCHITECTURE.md`; the AGENTS scope line.

Tests: preview extraction from a synthetic NEF via a `FakeCard` object, with partial reads only (count the bytes
read in `FakeCamera`); the WHOLE fallback; the rebuilt EXIF round-trips Make, Model, exposure, date and Orientation.

Manual (emulator): the demo card's lone NEF gets a real embedded preview (`RenderedDemoCamera` builds a NEF-shaped
TIFF) and exports.
Manual (D70): a NEF opens in a fraction of the full-file download time.

**Done when:** the tests are green, and a lone NEF develops end to end on the emulator and on the D70.

### 7.3 Decision gate (after R2)

Look at stage A's results on real D70 files, then decide whether stage B is worth its cost:

- **Stop after stage A** if the preview is full size and good enough, and the extra latitude of raw data isn't needed.
- **Go on to stage B** for highlight and shadow recovery, white-balance changes and full quality. It is about four
  more milestones, a decode of an estimated 1–3 s per photo, and D70-specific code.

### 7.4 Stage B: a pure-Kotlin raw decoder (D70)

> **Done as an option** (after the gate, at the user's request): Settings → *Develop NEFs from* → Camera preview
> (default) or Raw data. Implemented as B1 (decoder), B2 (colour), B3 (app, setting, sliders, demo raw data), B4
> (docs); see `docs/TASKS.md`. Differences from the R3–R7 sketch below: R3 downloads the whole NEF (the raw strip is
> most of it anyway); R5 uses bilinear demosaicing for export and 2×2 binning for previews (AHD left for later); R6's
> white-balance control is a warmth slider on top of the as-shot balance. Still to do: the D70 check (R7).

All decoding lives in `develop-core` (pure Kotlin, JVM tests). Memory, at full size:
- 3008 × 2000 × 16-bit raw ≈ 12 MB;
- an RGB working buffer as packed `IntArray` ≈ 24 MB;
- the transient total stays under about 60 MB, inside D44's budget.

#### R3: download the raw data (branch `raw3-fetch`)

- [ ] R3.1 `previewOf` grows `rawOf(photo)`: the raw strip plus the MakerNote tags it needs, read with
      GetPartialObject. The D70 should take about 5–10 s, with progress shown.
- [ ] R3.2 Interval gating (D41) applies as for JPEG downloads.

#### R4: decompress (branch `raw4-decode`)

- [ ] R4.1 `NikonDecoder`: the Huffman tables and difference decoding for Nikon's compressed NEF, then the
      linearization curve, giving a `RawImage` (12-bit values, CFA pattern, black and white levels). It is written
      from the public format description. No converter's code is copied.
- [ ] R4.2 Tests: a synthetic encoder in the test sources writes a known pattern, and the decoder returns it exactly;
      a real D70 NEF fixture is **not** committed (rule 8: no camera binaries). A local-only test reads one from a
      path in `local.properties` if present.

#### R5: colour (branch `raw5-colour`)

- [ ] R5.1 Demosaic: bilinear first (fast, for the picker's 256 px previews and the editor's 1280 px preview, done
      on a 2×-binned image), then a better algorithm for export (AHD or similar), chosen by measured quality and time.
- [ ] R5.2 White balance from the MakerNote levels, the camera matrix → linear sRGB, highlight clipping or
      reconstruction, and the sRGB tone curve. The output is a `PixelImage`, so the LUT pipeline runs unchanged.
- [ ] R5.3 Tests: colour-matrix and white-balance maths on known vectors; a grey patch stays neutral; bilinear and
      the export algorithm agree on flat areas.

#### R6: raw controls in the editor (branch `raw6-controls`)

- [ ] R6.1 For raw sources only: exposure (±2 EV), white balance (as shot / temperature + tint), and highlight
      recovery. They are applied before the LUT.
- [ ] R6.2 Preview cost: each change re-renders the 1280 px preview from a cached half-size linear image. D42 still
      covers the LUT strength, which stays a redraw.
- [ ] R6.3 Export applies the same settings at full size. The XMP note records them next to the look.

#### R7: polish and hardware (branch `raw7-polish`)

- [ ] R7.1 Performance on a mid-range phone: decode, demosaic and export times. Bands in parallel, as `LutRendering`
      does.
- [ ] R7.2 Docs: D48 (below), `PROTOCOL.md` NEF section, `ARCHITECTURE.md` (`develop-core` files, data flow).
- [ ] Manual (D70): NEF + JPEG of the same scene, developed both ways; compare highlight recovery and colour; record
      the timings.

**Done when:** all tests and lint pass, and a D70 NEF develops from raw on a real phone in acceptable time.

### 7.5 Proposed decisions

| # | Decision | Reason | Alternatives rejected |
|---|---|---|---|
| D47 (supersedes D40) | A lone NEF is developed from its embedded JPEG preview, read by byte range with GetPartialObject; the NEF's EXIF is rebuilt for the export | Reuses the JPEG pipeline; reads only the preview over the slow USB link | Downloading the whole NEF to get the preview |
| D48 (stage B only) | Raw decoding in pure Kotlin in `develop-core`, D70 first | JVM-testable, no NDK, no LGPL obligations, fits rules 1 and 8 | LibRaw through the NDK (native code, about 1–2 MB per ABI, LGPL-2.1/CDDL); converting NEF to DNG for Android's decoder (as much work, with less control) |

## 8. Open after shot (D49)

A Settings choice, **Open each shot in the Dark Room** (Off / App / App + body, off by default): a new single shot
switches to the Dark Room and opens in the LUT picker, ready to export in two taps. Interval shots never open.

- [x] `Settings.openAfterShot` (DataStore `open_after_shot`) and its chooser in the Settings sheet.
- [x] `CameraRepository.bodyShots`: ObjectAdded outside an app capture and its 2 s grace; `FakeCamera.pressShutter()`.
- [x] `PhotoLibrary.awaitPhoto`: the tile for a handle, waiting briefly for the other half of a NEF+JPEG pair.
- [x] `ShootViewModel.openInDarkRoom`, `DevelopViewModel.openCaptured` (replaces the open photo, except during an
  export), `fromShot` (Back from the picker returns to Control); the Shoot tab hoisted to `ShootRoute`.
- [ ] Hardware (plan §10.3 step 9): app shots (JPEG, NEF+JPEG) and body-button shots on the D70.

