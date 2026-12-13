# PTP protocol reference

Started from `ANDROID_PORT_PLAN.md` §6 (verified on a Nikon D70, fw V2.00).
Facts marked ✅ were verified on hardware. When you verify a new fact, mark it here with the model and firmware.

All multi-byte values are **little-endian**.

## 1. USB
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

## 2. Container (12-byte header)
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

## 3. Datasets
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
- **StorageIDs** (op 0x1004): a u32 array of storage IDs. An ID whose low 16 bits are 0 names an empty slot (ISO 15740 §5.5.2).
- **StorageInfo** (op 0x1005, param = storage ID), in order (ISO 15740 §5.5.3; not yet checked on the D70):
  - u16 StorageType, u16 FilesystemType, u16 AccessCapability
  - u64 MaxCapacity, u64 FreeSpaceInBytes
  - u32 FreeSpaceInImages (0xFFFFFFFF = not reported)
  - str StorageDescription, str VolumeLabel
- **ObjectInfo** (op 0x1008, param = handle), in order (ISO 15740 §5.5.2; not yet checked on the D70):
  - u32 StorageID, u16 ObjectFormat, u16 ProtectionStatus, u32 ObjectCompressedSize
  - u16 ThumbFormat, u32 ThumbCompressedSize, u32 ThumbPixWidth, u32 ThumbPixHeight
  - u32 ImagePixWidth, u32 ImagePixHeight, u32 ImageBitDepth
  - u32 ParentObject, u16 AssociationType, u32 AssociationDesc, u32 SequenceNumber
  - str Filename, str CaptureDate, str ModificationDate, str Keywords (parsed as optional: some bodies end early)
- **PTP DateTime:** `YYYYMMDDThhmmss[.s]`, optionally followed by a zone (`Z`, `±hhmm`), which is ignored.
- **Object handles** (op 0x1007, params storage, format, parent): a u32 array. Storage 0xFFFFFFFF = all storages,
  format 0 = all formats, parent 0 = all objects (0xFFFFFFFF = root only). Folders are associations (format 0x3001).
- Data types: 0x0001 INT8, 0x0002 UINT8, 0x0003 INT16, 0x0004 UINT16, 0x0005 INT32, 0x0006 UINT32. Only integers are needed here.
- **Set a value:** op 0x1016 with param = prop code. The data phase is the raw value, sized by dataType.

## 4. Codes used

| Kind | Code | Name | Use |
|---|---|---|---|
| Op | 0x1001 | GetDeviceInfo | Supported ops and props |
| Op | 0x1002 / 0x1003 | Open/CloseSession | |
| Op | 0x1004 / 0x1005 | GetStorageIDs / GetStorageInfo | Frames left on the card (FreeSpaceInImages) for the LCD. Standard PTP; not yet checked on the D70 |
| Op | 0x1007 / 0x1008 | GetObjectHandles / GetObjectInfo | Card listing for the Develop tab. Read-only. ✅ D70 fw V2.00 (133 files listed) |
| Op | 0x1009 | GetObject (param handle) | Whole-object download (fallback). ✅ advertised by the D70 fw V2.00 |
| Op | 0x100A | GetThumb (param handle) | Grid thumbnails. ✅ D70 fw V2.00: JFIF (0x3808) 160×120, about 7.7 KB, about 135 ms each |
| Op | 0x101B | GetPartialObject (handle, offset, max) | Chunked download; response param 1 = bytes sent. Preferred when offered. ✅ D70 fw V2.00: 512 KB in 612 ms (836 KB/s) |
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
| Prop | **0xD100** | Nikon shutter | UINT32 numerator<<16 \| denominator (65786 = 1/250, 655385 = 10/25 = 0.4"), 0xFFFFFFFF = Bulb. Preferred over 0x500D when offered. ✅ D70 advertises it (writable, 55 speeds + Bulb) |
| Event | 0x4002 | ObjectAdded (param handle) | ✅ capture done |
| Event | 0x400D | CaptureComplete | ✅ capture done |
| Event | 0x400A | StoreFull | Fatal |
| Event | 0x4006 | DevicePropChanged | Optional: refresh the UI |
| Resp | 0x2001 | OK | |
| Resp | 0x2009 | InvalidObjectHandle | The object is gone (deleted on the camera) |
| Resp | 0x2010 | NoThumbnailPresent | GetThumb on an object without one; not an error |
| Resp | 0x2019 | DeviceBusy | Retry once after 1 s |
| Resp | 0x200C | StoreFull | Fatal |
| Resp | 0x2013 | StoreNotAvailable | No card; fatal |
| Resp | 0x201C | InvalidDevicePropValue | |
| Resp | 0x201E | SessionAlreadyOpen | Treat as OK |
| Resp | 0xA002 | Nikon OutOfFocus | AF failed; **not** fatal |
| Resp | 0xA004 | Nikon InvalidStatus | Camera state forbids the change (e.g. the mode dial) |

To check the object operations on a body, open Settings → Camera details: the **Card** section lists the advertised
operations, the download method, the first files' ObjectInfo, and the measured GetThumb and 512 KB GetPartialObject
times. Record the results here with ✅.

Object formats: 0x3000 Undefined, 0x3001 Association (folder), 0x3801 EXIF/JPEG, 0x3808 JFIF. Classify by format
**and** file extension (`.NEF`, `.NRW`): ✅ the D70 (fw V2.00) reports NEF as **0x3000**, about 5.28 MB each, with
ObjectInfo image size **3040×2014** (the full sensor; the D70's JPEGs are 3008×2000, so a raw decode must crop).
At 836 KB/s a whole NEF takes about 6.3 s; one 512 KB chunk about 0.6 s, which bounds how long a capture waits
behind a download (D39).

### NEF files (RAW plan R1)
✅ D70 fw V2.00, from the Camera details probe (DSC_5055.NEF, 5 287 479 B; read 114 688 B in 4 requests):
- Big-endian ("MM") TIFF; Make `NIKON CORPORATION`, Model `NIKON D70`.
- Thumbnail: 160×120 RGB, uncompressed, 57 600 B at offset 34 820.
- **Embedded preview: a full-size 3008×2000 JPEG** (compression 6), 769 848 B at offset 131 072. At 836 KB/s it
  downloads in about 0.9 s, against about 6.3 s for the whole NEF.
- Raw: 3040×2014, 12-bit, compression 34713, 4 386 319 B at offset 901 160, CFA 2×2 **BGGR**.
- MakerNote v0210 at offset 988: NEFCompression **1** (lossy type 1); NEFLinearizationTable present (1 412 B at
  offset 6 312). **WB_RBLevels (0x000C) is absent**: white balance must come from another tag (probably
  ColorBalance 0x0097; to check before RAW R5).

Raw decoding (stage B, D48), **to be checked on a D70 NEF**: the decoder assumes the 12-bit lossy Huffman tree
`{0,1,5,1,1,1,1,1,1,2,0,0,0,0,0,0 | 5,4,3,6,2,7,1,0,8,9,11,10,12}`, starting predictors at bytes 2–9 of the
linearization table and its curve at byte 12 (1 412 B = 12 + 700 × 2, so a 700-entry direct curve), white balance
from ColorBalance (0x0097) version 0103 (levels R, G, B, G after 20 bytes), and the D70 colour matrix
`7732 −2422 −789 / −8238 15884 2498 / −859 783 7330` (× 1/10 000, camera → XYZ D65). If a real file decodes with
more than 1% out-of-curve samples, the app falls back to the preview and says so.

Expected layout in general (other bodies may differ):
- IFD0: a small thumbnail (160×120 RGB strips), Make/Model, SubIFDs (0x014A) and the EXIF IFD (0x8769).
- A SubIFD with the embedded JPEG preview (JPEGInterchangeFormat 0x0201 / Length 0x0202). Its size is the open
  question for stage A; the probe reads it from the JPEG's frame header.
- A SubIFD with the raw data: NewSubfileType 0, Compression 34713 (Nikon compressed), 12 bits, CFA tags 0x828D/0x828E.
- EXIF IFD → MakerNote (0x927C), Nikon type 3: `Nikon\0`, two version bytes (`02 10`), two more bytes, then a TIFF
  whose offsets count from that header. Tags used later: 0x0093 NEFCompression, 0x000C WB_RBLevels, 0x0096
  NEFLinearizationTable.
- All of these are reached by following offsets, so the probe reads a 64 KB head and then only the ranges it needs
  with GetPartialObject.

Mode values (0x500E): 1 M, 2 P, 3 A, 4 S, then 0x8010 Auto, 0x8011 Portrait, 0x8012 Landscape, 0x8013 Close up, 0x8014 Sports, 0x8015 Night portrait, 0x8016 Auto (flash off), 0x8017 Child, 0x8018 Night landscape.

## 5. D70 behaviour (verified ✅)
- **Allowed values come from the camera.** Use the PropDesc **enum** lists; never hard-code them. Aperture follows the lens: the test lens gave f/3.8 … f/25. ISO is 200 … 1600 in 1/3 steps. Shutter: 0x500D lists 53 values plus Bulb (1 and 2 stand for two speeds each); 0xD100 lists all 55 speeds, 1/8000 … 30", plus Bulb (✅ D70 fw V2.00, raw dump).
- **Shutter truncation.** Because 0x500D counts in 1/10000 s, fast speeds arrive truncated: 1/8000 and 1/6400 → 1, 1/5000 and 1/4000 → 2, 1/3200 → 3, 1/2500 → 4, 1/1600 → 6, 1/320 → 31, 1/160 → 62.
  - **Shared values resolve to the slower speed** (✅ D70 fw V2.00, checked on hardware): writing 1 sets 1/6400 and writing 2 sets 1/4000, so 1/8000 and 1/5000 can't be set through 0x500D. Reading 1 or 2 is ambiguous: the body reports 1 at both 1/8000 and 1/6400 (✅ D70 fw V2.00). Label a shared value as the slower speed in value lists (what a write gives), but show a reading as both speeds (`1/8000|6400`, `1/5000|4000`). This corrects the earlier reading (1 → 1/8000, 2 → 1/5000) taken from the plan, which never wrote those values back.
  - **Use 0xD100 instead.** The D70 also offers 0xD100, with exact values for every speed (1/8000 = 1<<16|8000, 1/6400 = 1<<16|6400), so the app prefers it. The 0x500D rules here remain the fallback for bodies without 0xD100. Writing 0xD100 on the D70 is still to be checked on hardware.
  - Otherwise snap a value to the nearest **nominal 1/3-stop speed** when it's within half a stop (log2 distance < 0.5).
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
