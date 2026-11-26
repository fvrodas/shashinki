package dev.shashinki.ptp.nikon

/** Nikon vendor codes and the standard exposure properties used with them. */
public object Nikon {
    /** Nikon's USB vendor ID. */
    public const val VENDOR_ID: Int = 0x04B0

    // Vendor operations.
    /** Capture to the card; param 0xFFFFFFFF. Fallback when InitiateCapture (0x100E) is absent. */
    public const val OC_CAPTURE: Int = 0x90C0

    /** Returns queued events over bulk: u16 n, then n × {u16 code, u32 param}. */
    public const val OC_CHECK_EVENT: Int = 0x90C7

    /** OK when idle, DeviceBusy while busy. */
    public const val OC_DEVICE_READY: Int = 0x90C8

    // Vendor responses.
    /** AF did not lock. Not fatal. */
    public const val RC_OUT_OF_FOCUS: Int = 0xA002

    /** The camera's state forbids the change (e.g. the mode dial, or the aperture ring isn't locked). */
    public const val RC_INVALID_STATUS: Int = 0xA004

    // Properties (standard PTP unless noted).
    /** UINT8, percent. Read-only. */
    public const val PROP_BATTERY_LEVEL: Int = 0x5001

    /** UINT16, f-number × 100 (560 = f/5.6). */
    public const val PROP_F_NUMBER: Int = 0x5007

    /** UINT32, units of 1/10000 s; [SHUTTER_BULB] = Bulb. */
    public const val PROP_EXPOSURE_TIME: Int = 0x500D

    /** UINT16, the mode dial. Read-only. See [ExposureMode]. */
    public const val PROP_EXPOSURE_PROGRAM: Int = 0x500E

    /** UINT16, ISO. */
    public const val PROP_EXPOSURE_INDEX: Int = 0x500F

    /** Nikon shutter speed, numerator shl 16 or denominator, in seconds. Used when 0x500D is absent. */
    public const val PROP_NIKON_SHUTTER: Int = 0xD100

    /** ExposureTime value meaning Bulb. */
    public const val SHUTTER_BULB: Long = 0xFFFFFFFFL
}

/** ExposureProgramMode (0x500E) values, including Nikon's scene ("Digital Vari-Program") modes. */
public object ExposureMode {
    public const val MANUAL: Long = 1
    public const val PROGRAM: Long = 2
    public const val APERTURE: Long = 3
    public const val SHUTTER: Long = 4

    private val names = mapOf(
        MANUAL to "M (manual)",
        PROGRAM to "P (program)",
        APERTURE to "A (aperture priority)",
        SHUTTER to "S (shutter priority)",
        5L to "Creative",
        6L to "Action",
        7L to "Portrait",
        0x8010L to "Auto",
        0x8011L to "Portrait",
        0x8012L to "Landscape",
        0x8013L to "Close up",
        0x8014L to "Sports",
        0x8015L to "Night portrait",
        0x8016L to "Auto (flash off)",
        0x8017L to "Child",
        0x8018L to "Night landscape",
    )

    /** Long name, e.g. `A (aperture priority)` or `Night portrait`. */
    public fun name(mode: Long): String = names[mode] ?: "mode 0x%04X".format(mode)

    /** Compact name: `M`, `P`, `A`, `S`, or the scene name. */
    public fun shortName(mode: Long): String =
        if (mode in MANUAL..SHUTTER) "MPAS"[(mode - 1).toInt()].toString() else name(mode)

    /** Whether [mode] is one of P/S/A/M (not a scene mode). */
    public fun isPsam(mode: Long): Boolean = mode in MANUAL..SHUTTER
}

/** A known Nikon body in PTP mode. */
public data class NikonModel(val pid: Int, val name: String, val verified: Boolean = false)

/** Nikon PTP-mode product IDs (from libgphoto2's public device table). */
public object NikonModels {
    public val all: List<NikonModel> = listOf(
        NikonModel(0x0402, "D100"),
        NikonModel(0x0404, "D2H"),
        NikonModel(0x0406, "D70", verified = true),
        NikonModel(0x0408, "D2X"),
        NikonModel(0x040A, "D50"),
        NikonModel(0x040C, "D2Hs"),
        NikonModel(0x040E, "D70s"),
        NikonModel(0x0416, "D2Xs"),
    )

    /** The model with this product ID, or `null` for an unknown (untested) body. */
    public fun byPid(pid: Int): NikonModel? = all.firstOrNull { it.pid == pid }
}
