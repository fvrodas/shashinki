package dev.shashinki.ptp

import java.io.ByteArrayOutputStream

/** PTP data type codes. Only the integer types are supported. */
public object DataType {
    public const val INT8: Int = 0x0001
    public const val UINT8: Int = 0x0002
    public const val INT16: Int = 0x0003
    public const val UINT16: Int = 0x0004
    public const val INT32: Int = 0x0005
    public const val UINT32: Int = 0x0006

    /** Encoded size in bytes, or 0 for an unsupported type. */
    public fun sizeOf(dataType: Int): Int = when (dataType) {
        INT8, UINT8 -> 1
        INT16, UINT16 -> 2
        INT32, UINT32 -> 4
        else -> 0
    }
}

/** The DeviceInfo dataset (op 0x1001). */
public data class DeviceInfo(
    val standardVersion: Int = 100,
    val vendorExtensionId: Long = 0,
    val vendorExtensionVersion: Int = 0,
    val vendorExtensionDesc: String = "",
    val functionalMode: Int = 0,
    val operations: List<Int> = emptyList(),
    val events: List<Int> = emptyList(),
    val properties: List<Int> = emptyList(),
    val captureFormats: List<Int> = emptyList(),
    val imageFormats: List<Int> = emptyList(),
    val manufacturer: String = "",
    val model: String = "",
    val deviceVersion: String = "",
    val serialNumber: String = "",
) {
    /** Whether the device advertises an operation. */
    public fun supportsOp(op: Int): Boolean = op in operations

    /** Whether the device advertises a property. */
    public fun supportsProp(prop: Int): Boolean = prop in properties

    /** Serializes the dataset (used by the fake camera and tests). */
    public fun encode(): ByteArray = DataWriter().apply {
        u16(standardVersion)
        u32(vendorExtensionId)
        u16(vendorExtensionVersion)
        string(vendorExtensionDesc)
        u16(functionalMode)
        listOf(operations, events, properties, captureFormats, imageFormats).forEach(::u16Array)
        listOf(manufacturer, model, deviceVersion, serialNumber).forEach(::string)
    }.toByteArray()

    public companion object {
        /** Parses a DeviceInfo dataset. */
        public fun parse(bytes: ByteArray): DeviceInfo {
            val r = DataReader(bytes)
            return DeviceInfo(
                standardVersion = r.u16(),
                vendorExtensionId = r.u32(),
                vendorExtensionVersion = r.u16(),
                vendorExtensionDesc = r.string(),
                functionalMode = r.u16(),
                operations = r.u16Array(),
                events = r.u16Array(),
                properties = r.u16Array(),
                captureFormats = r.u16Array(),
                imageFormats = r.u16Array(),
                manufacturer = r.string(),
                model = r.string(),
                deviceVersion = r.string(),
                serialNumber = r.string(),
            )
        }
    }
}

/** The allowed values of a property, as the device describes them. */
public sealed interface PropForm {
    /** Any value of the data type. */
    public data object None : PropForm

    /** `min..max` in increments of `step`. */
    public data class Range(val min: Long, val max: Long, val step: Long) : PropForm

    /** An explicit list of values. */
    public data class Enumeration(val values: List<Long>) : PropForm
}

/** A DevicePropDesc dataset (op 0x1014), restricted to integer properties. */
public data class PropDesc(
    val code: Int,
    val dataType: Int,
    /** `true` when the property can be set now (GetSet = 1). */
    val writable: Boolean,
    val default: Long,
    val current: Long,
    val form: PropForm = PropForm.None,
) {
    /** Whether [value] is permitted by the form. Range steps are not enforced, as on the camera. */
    public fun allows(value: Long): Boolean = when (form) {
        PropForm.None -> true
        is PropForm.Range -> value in form.min..form.max
        is PropForm.Enumeration -> value in form.values
    }

    /** Serializes the dataset (used by the fake camera and tests). */
    public fun encode(): ByteArray = DataWriter().apply {
        u16(code)
        u16(dataType)
        u8(if (writable) 1 else 0)
        int(dataType, default)
        int(dataType, current)
        when (form) {
            PropForm.None -> u8(0)
            is PropForm.Range -> {
                u8(1)
                int(dataType, form.min)
                int(dataType, form.max)
                int(dataType, form.step)
            }
            is PropForm.Enumeration -> {
                u8(2)
                u16(form.values.size)
                form.values.forEach { int(dataType, it) }
            }
        }
    }.toByteArray()

    public companion object {
        /** Parses an integer DevicePropDesc. */
        public fun parse(bytes: ByteArray): PropDesc {
            val r = DataReader(bytes)
            val code = r.u16()
            val dataType = r.u16()
            val writable = r.u8() == 1
            val default = r.int(dataType)
            val current = r.int(dataType)
            val form = when (r.u8()) {
                1 -> PropForm.Range(r.int(dataType), r.int(dataType), r.int(dataType))
                2 -> PropForm.Enumeration(List(r.u16()) { r.int(dataType) })
                else -> PropForm.None
            }
            return PropDesc(code, dataType, writable, default, current, form)
        }
    }
}

/** The StorageInfo dataset (ISO 15740 §5.5.3), returned by GetStorageInfo. */
public data class StorageInfo(
    val storageType: Int = 0,
    val filesystemType: Int = 0,
    val accessCapability: Int = 0,
    val maxCapacity: Long = 0,
    val freeSpaceInBytes: Long = 0,
    /** Free space in images, or [UNKNOWN_IMAGES] if the device doesn't say. */
    val freeSpaceInImages: Long = UNKNOWN_IMAGES,
    val description: String = "",
    val volumeLabel: String = "",
) {
    /** Images that still fit, or `null` if the device doesn't report it. */
    val freeImages: Long? get() = freeSpaceInImages.takeIf { it != UNKNOWN_IMAGES }

    /** Serializes the dataset (used by the fake camera and tests). */
    public fun encode(): ByteArray = DataWriter().apply {
        u16(storageType)
        u16(filesystemType)
        u16(accessCapability)
        u64(maxCapacity)
        u64(freeSpaceInBytes)
        u32(freeSpaceInImages)
        string(description)
        string(volumeLabel)
    }.toByteArray()

    public companion object {
        /** FreeSpaceInImages value meaning "not reported". */
        public const val UNKNOWN_IMAGES: Long = 0xFFFFFFFFL

        /** Parses a StorageInfo dataset. */
        public fun parse(bytes: ByteArray): StorageInfo {
            val r = DataReader(bytes)
            return StorageInfo(
                storageType = r.u16(),
                filesystemType = r.u16(),
                accessCapability = r.u16(),
                maxCapacity = r.u64(),
                freeSpaceInBytes = r.u64(),
                freeSpaceInImages = r.u32(),
                description = r.string(),
                volumeLabel = r.string(),
            )
        }
    }
}

/** Encodes an integer property value for SetDevicePropValue. */
public fun encodeValue(dataType: Int, value: Long): ByteArray =
    DataWriter().apply { int(dataType, value) }.toByteArray()

/** Decodes a raw integer property value. */
public fun decodeValue(dataType: Int, bytes: ByteArray): Long = DataReader(bytes).int(dataType)

/** Sequential little-endian reader for PTP datasets. Throws [PtpProtocolException] when truncated. */
public class DataReader(private val bytes: ByteArray) {
    private var pos = 0

    /** Bytes left to read. */
    public val remaining: Int get() = bytes.size - pos

    private fun need(n: Int) {
        if (remaining < n) throw PtpProtocolException("dataset truncated at byte $pos (need $n more)")
    }

    public fun u8(): Int {
        need(1)
        return bytes[pos++].toInt() and 0xFF
    }

    public fun u16(): Int {
        need(2)
        val v = (bytes[pos].toInt() and 0xFF) or ((bytes[pos + 1].toInt() and 0xFF) shl 8)
        pos += 2
        return v
    }

    public fun u32(): Long {
        need(4)
        var v = 0L
        for (i in 3 downTo 0) v = (v shl 8) or (bytes[pos + i].toLong() and 0xFF)
        pos += 4
        return v
    }

    public fun u64(): Long {
        val lo = u32()
        val hi = u32()
        return (hi shl 32) or lo
    }

    /** A PTP u32 array: u32 count, then the elements. */
    public fun u32Array(): List<Long> {
        val n = u32()
        if (n > remaining / 4) throw PtpProtocolException("array of $n elements exceeds the dataset")
        return List(n.toInt()) { u32() }
    }

    /** A PTP string: u8 character count (including the NUL; 0 = empty), then UTF-16LE units. */
    public fun string(): String {
        val n = u8()
        if (n == 0) return ""
        val chars = CharArray(n) { u16().toChar() }
        var end = n
        while (end > 0 && chars[end - 1] == '\u0000') end--
        return String(chars, 0, end)
    }

    /** A PTP u16 array: u32 count, then the elements. */
    public fun u16Array(): List<Int> {
        val n = u32()
        if (n > remaining / 2) throw PtpProtocolException("array of $n elements exceeds the dataset")
        return List(n.toInt()) { u16() }
    }

    /** An integer of the given PTP data type, sign-extended for the signed types. */
    public fun int(dataType: Int): Long = when (dataType) {
        DataType.INT8 -> u8().toByte().toLong()
        DataType.UINT8 -> u8().toLong()
        DataType.INT16 -> u16().toShort().toLong()
        DataType.UINT16 -> u16().toLong()
        DataType.INT32 -> u32().toInt().toLong()
        DataType.UINT32 -> u32()
        else -> throw PtpProtocolException("unsupported data type ${dataType.hex()}")
    }
}

/** Little-endian writer for PTP datasets. */
public class DataWriter {
    private val out = ByteArrayOutputStream()

    public fun u8(v: Int) {
        out.write(v and 0xFF)
    }

    public fun u16(v: Int) {
        u8(v)
        u8(v shr 8)
    }

    public fun u32(v: Long) {
        for (i in 0 until 4) u8((v shr (8 * i)).toInt())
    }

    /** Writes a PTP string; the empty string is a single zero byte. */
    public fun string(s: String) {
        if (s.isEmpty()) return u8(0)
        require(s.length < 255) { "PTP string too long (${s.length} chars)" }
        u8(s.length + 1)
        s.forEach { u16(it.code) }
        u16(0)
    }

    public fun u16Array(values: List<Int>) {
        u32(values.size.toLong())
        values.forEach(::u16)
    }

    public fun u64(v: Long) {
        u32(v and 0xFFFFFFFFL)
        u32(v ushr 32)
    }

    public fun u32Array(values: List<Long>) {
        u32(values.size.toLong())
        values.forEach(::u32)
    }

    /** Writes an integer of the given PTP data type (truncated to its size). */
    public fun int(dataType: Int, v: Long) {
        when (DataType.sizeOf(dataType)) {
            1 -> u8(v.toInt())
            2 -> u16(v.toInt())
            4 -> u32(v)
            else -> throw IllegalArgumentException("unsupported data type ${dataType.hex()}")
        }
    }

    public fun toByteArray(): ByteArray = out.toByteArray()
}
