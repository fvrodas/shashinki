package dev.shashinki.ptp

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The outcome of a successful transaction. */
public class TransactionResult(
    /** Response parameters. */
    public val params: List<Long>,
    /** Data-in phase, or `null` when the device sent none and none was requested. */
    public val data: ByteArray?,
)

/**
 * An open PTP session on a [Transport].
 *
 * Every transaction holds [mutex] and runs on [ioDispatcher], which must be single-threaded, so
 * transaction IDs stay ordered and only one operation is on the wire at a time.
 */
public class Session(
    private val transport: Transport,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    /** On DeviceBusy, wait this long and retry once (Nikon's SendSyncCmd does the same). Zero disables it. */
    private val busyRetryDelay: Duration = 1.seconds,
) {
    private val mutex = Mutex()
    private var txId = 0

    /** The transport's event source, or `null` if it delivers no events. */
    public val events: EventSource?
        get() = (transport as? EventSource)?.takeIf { it.hasEvents }

    /** Opens session 1. A session that is already open is accepted. */
    public suspend fun open() {
        try {
            transaction(Ptp.OC_OPEN_SESSION, longArrayOf(1))
        } catch (e: PtpResponseException) {
            if (e.code != Ptp.RC_SESSION_ALREADY_OPEN) throw e
        }
    }

    /** Closes the session (best effort) and the transport. */
    public suspend fun close() {
        try {
            transactionOnce(Ptp.OC_CLOSE_SESSION)
        } catch (_: PtpException) {
            // The device may already be gone; closing the transport is what matters.
        } finally {
            withContext(ioDispatcher) { transport.close() }
        }
    }

    /**
     * Runs one operation. [dataOut] adds a data-out phase; [wantData] guarantees a non-null
     * [TransactionResult.data] even if the device sends no data phase.
     * Retries once after [busyRetryDelay] on DeviceBusy.
     *
     * @throws PtpResponseException for a non-OK response.
     */
    public suspend fun transaction(
        op: Int,
        params: LongArray = LongArray(0),
        dataOut: ByteArray? = null,
        wantData: Boolean = false,
    ): TransactionResult = try {
        transactionOnce(op, params, dataOut, wantData)
    } catch (e: PtpResponseException) {
        if (e.code != Ptp.RC_DEVICE_BUSY || !busyRetryDelay.isPositive()) throw e
        delay(busyRetryDelay)
        transactionOnce(op, params, dataOut, wantData)
    }

    /** [transaction] without the DeviceBusy retry, for polling where Busy is an expected answer. */
    public suspend fun transactionOnce(
        op: Int,
        params: LongArray = LongArray(0),
        dataOut: ByteArray? = null,
        wantData: Boolean = false,
    ): TransactionResult = mutex.withLock {
        withContext(ioDispatcher) { transact(op, params, dataOut, wantData) }
    }

    private fun transact(op: Int, params: LongArray, dataOut: ByteArray?, wantData: Boolean): TransactionResult {
        txId = if (op == Ptp.OC_OPEN_SESSION) 0 else txId + 1
        val tx = txId
        transport.send(Container.command(op, tx, *params))
        if (dataOut != null) transport.send(Container(Ptp.TYPE_DATA, op, tx, dataOut))
        var data: ByteArray? = null
        while (true) {
            val c = transport.receive()
            when (c.type) {
                Ptp.TYPE_DATA -> data = data?.plus(c.payload) ?: c.payload
                Ptp.TYPE_RESPONSE -> {
                    if (c.code != Ptp.RC_OK) throw PtpResponseException(op, c.code)
                    return TransactionResult(c.params, data ?: if (wantData) ByteArray(0) else null)
                }
                // Events on the bulk pipe are unusual; ignore them.
                else -> Unit
            }
        }
    }

    /** Fetches and parses DeviceInfo. */
    public suspend fun getDeviceInfo(): DeviceInfo =
        DeviceInfo.parse(transaction(Ptp.OC_GET_DEVICE_INFO, wantData = true).data!!)

    /** Fetches and parses a property description. */
    public suspend fun getDevicePropDesc(code: Int): PropDesc =
        PropDesc.parse(transaction(Ptp.OC_GET_DEVICE_PROP_DESC, longArrayOf(code.toLong()), wantData = true).data!!)

    /** Returns a property's raw encoded value. */
    public suspend fun getDevicePropValue(code: Int): ByteArray =
        transaction(Ptp.OC_GET_DEVICE_PROP_VALUE, longArrayOf(code.toLong()), wantData = true).data!!

    /** Lists the storage IDs (one per card slot). */
    public suspend fun getStorageIds(): List<Long> =
        DataReader(transaction(Ptp.OC_GET_STORAGE_IDS, wantData = true).data!!).u32Array()

    /** Fetches and parses a storage's StorageInfo. */
    public suspend fun getStorageInfo(id: Long): StorageInfo =
        StorageInfo.parse(transaction(Ptp.OC_GET_STORAGE_INFO, longArrayOf(id), wantData = true).data!!)

    /** Writes a property's raw encoded value. */
    public suspend fun setDevicePropValue(code: Int, raw: ByteArray) {
        transaction(Ptp.OC_SET_DEVICE_PROP_VALUE, longArrayOf(code.toLong()), dataOut = raw)
    }
}
