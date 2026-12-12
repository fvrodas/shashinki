package dev.shashinki.ptp

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Standard PTP (ISO 15740) codes used by this library. Codes are unsigned 16-bit values held in an [Int]. */
public object Ptp {
    /** Size of the generic container header: length, type, code, transaction ID. */
    public const val HEADER_LEN: Int = 12

    // Container types.
    public const val TYPE_COMMAND: Int = 1
    public const val TYPE_DATA: Int = 2
    public const val TYPE_RESPONSE: Int = 3
    public const val TYPE_EVENT: Int = 4

    // Operations.
    public const val OC_GET_DEVICE_INFO: Int = 0x1001
    public const val OC_OPEN_SESSION: Int = 0x1002
    public const val OC_CLOSE_SESSION: Int = 0x1003
    public const val OC_GET_STORAGE_IDS: Int = 0x1004
    public const val OC_GET_STORAGE_INFO: Int = 0x1005
    public const val OC_GET_OBJECT_HANDLES: Int = 0x1007
    public const val OC_GET_OBJECT_INFO: Int = 0x1008
    public const val OC_GET_OBJECT: Int = 0x1009
    public const val OC_GET_THUMB: Int = 0x100A
    public const val OC_INITIATE_CAPTURE: Int = 0x100E
    public const val OC_GET_DEVICE_PROP_DESC: Int = 0x1014
    public const val OC_GET_DEVICE_PROP_VALUE: Int = 0x1015
    public const val OC_SET_DEVICE_PROP_VALUE: Int = 0x1016
    public const val OC_GET_PARTIAL_OBJECT: Int = 0x101B

    // Object format codes.
    public const val OFC_UNDEFINED: Int = 0x3000
    public const val OFC_ASSOCIATION: Int = 0x3001
    public const val OFC_EXIF_JPEG: Int = 0x3801
    public const val OFC_JFIF: Int = 0x3808

    // Events.
    public const val EC_OBJECT_ADDED: Int = 0x4002
    public const val EC_DEVICE_PROP_CHANGED: Int = 0x4006
    public const val EC_STORE_FULL: Int = 0x400A
    public const val EC_CAPTURE_COMPLETE: Int = 0x400D

    // Responses.
    public const val RC_OK: Int = 0x2001
    public const val RC_GENERAL_ERROR: Int = 0x2002
    public const val RC_SESSION_NOT_OPEN: Int = 0x2003
    public const val RC_OPERATION_NOT_SUPPORTED: Int = 0x2005
    public const val RC_PARAMETER_NOT_SUPPORTED: Int = 0x2006
    public const val RC_INCOMPLETE_TRANSFER: Int = 0x2007
    public const val RC_INVALID_OBJECT_HANDLE: Int = 0x2009
    public const val RC_DEVICE_PROP_NOT_SUPPORTED: Int = 0x200A
    public const val RC_STORE_FULL: Int = 0x200C
    public const val RC_OBJECT_WRITE_PROTECTED: Int = 0x200D
    public const val RC_STORE_READ_ONLY: Int = 0x200E
    public const val RC_ACCESS_DENIED: Int = 0x200F
    public const val RC_NO_THUMBNAIL_PRESENT: Int = 0x2010
    public const val RC_STORE_NOT_AVAILABLE: Int = 0x2013
    public const val RC_CAPTURE_ALREADY_TERMINATED: Int = 0x2018
    public const val RC_DEVICE_BUSY: Int = 0x2019
    public const val RC_INVALID_DEVICE_PROP_VALUE: Int = 0x201C
    public const val RC_INVALID_PARAMETER: Int = 0x201D
    public const val RC_SESSION_ALREADY_OPEN: Int = 0x201E

    private val responseNames = mapOf(
        RC_OK to "OK",
        RC_GENERAL_ERROR to "GeneralError",
        RC_SESSION_NOT_OPEN to "SessionNotOpen",
        RC_OPERATION_NOT_SUPPORTED to "OperationNotSupported",
        RC_PARAMETER_NOT_SUPPORTED to "ParameterNotSupported",
        RC_INCOMPLETE_TRANSFER to "IncompleteTransfer",
        RC_INVALID_OBJECT_HANDLE to "InvalidObjectHandle",
        RC_DEVICE_PROP_NOT_SUPPORTED to "DevicePropNotSupported",
        RC_STORE_FULL to "StoreFull",
        RC_OBJECT_WRITE_PROTECTED to "ObjectWriteProtected",
        RC_STORE_READ_ONLY to "StoreReadOnly",
        RC_ACCESS_DENIED to "AccessDenied",
        RC_NO_THUMBNAIL_PRESENT to "NoThumbnailPresent",
        RC_STORE_NOT_AVAILABLE to "StoreNotAvailable",
        RC_CAPTURE_ALREADY_TERMINATED to "CaptureAlreadyTerminated",
        RC_DEVICE_BUSY to "DeviceBusy",
        RC_INVALID_DEVICE_PROP_VALUE to "InvalidDevicePropValue",
        RC_INVALID_PARAMETER to "InvalidParameter",
        RC_SESSION_ALREADY_OPEN to "SessionAlreadyOpen",
    )

    /** A readable name for a response code, or its hex value if unknown. */
    public fun responseName(code: Int): String = responseNames[code] ?: code.hex()
}

/**
 * A PTP generic container: the 12-byte header plus its payload.
 *
 * [payload] holds up to five u32 parameters for command, response and event containers,
 * or the raw bytes of a data phase.
 */
public class Container(
    /** One of `Ptp.TYPE_*`. */
    public val type: Int,
    /** Operation, response or event code. */
    public val code: Int,
    /** Transaction ID (unsigned 32-bit, stored as its bit pattern). */
    public val txId: Int,
    public val payload: ByteArray = EMPTY,
) {
    /** The payload decoded as up to five little-endian u32 parameters. */
    public val params: List<Long>
        get() {
            val n = minOf(payload.size / 4, 5)
            val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
            return List(n) { buf.getInt(it * 4).toUInt().toLong() }
        }

    /** Serializes the container with its header. */
    public fun encode(): ByteArray {
        val buf = ByteBuffer.allocate(Ptp.HEADER_LEN + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(Ptp.HEADER_LEN + payload.size)
        buf.putShort(type.toShort())
        buf.putShort(code.toShort())
        buf.putInt(txId)
        buf.put(payload)
        return buf.array()
    }

    override fun toString(): String =
        "Container(type=$type, code=${code.hex()}, txId=${txId.toUInt()}, payload=${payload.size} B)"

    public companion object {
        private val EMPTY = ByteArray(0)

        /** Builds a command container with u32 parameters. */
        public fun command(code: Int, txId: Int, vararg params: Long): Container {
            val buf = ByteBuffer.allocate(4 * params.size).order(ByteOrder.LITTLE_ENDIAN)
            params.forEach { buf.putInt(it.toInt()) }
            return Container(Ptp.TYPE_COMMAND, code, txId, buf.array())
        }

        /**
         * Reads the total container length from the first header bytes, or `null` if fewer than
         * four bytes are available. Transports use it to know how much more to read.
         */
        public fun declaredLength(header: ByteArray, size: Int = header.size): Long? =
            if (size < 4) null else ByteBuffer.wrap(header, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int.toUInt().toLong()

        /** Parses a full container. Bytes after the declared length are ignored. */
        public fun decode(bytes: ByteArray, size: Int = bytes.size): Container {
            if (size < Ptp.HEADER_LEN) throw PtpProtocolException("short container ($size bytes)")
            val buf = ByteBuffer.wrap(bytes, 0, size).order(ByteOrder.LITTLE_ENDIAN)
            val length = buf.getInt(0).toUInt().toLong()
            if (length < Ptp.HEADER_LEN || length > size) {
                throw PtpProtocolException("container length $length, have $size bytes")
            }
            return Container(
                type = buf.getShort(4).toUShort().toInt(),
                code = buf.getShort(6).toUShort().toInt(),
                txId = buf.getInt(8),
                payload = bytes.copyOfRange(Ptp.HEADER_LEN, length.toInt()),
            )
        }
    }
}
