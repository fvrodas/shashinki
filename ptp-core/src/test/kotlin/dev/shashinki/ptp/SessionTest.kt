package dev.shashinki.ptp

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.StandardTestDispatcher

/** A transport that records what it is sent and answers from a script. */
private class ScriptedTransport(private val answer: (Container) -> List<Container>) : Transport {
    val sent = mutableListOf<Container>()
    private val queue = ArrayDeque<Container>()
    var closed = false

    override fun send(container: Container) {
        sent += container
        if (container.type == Ptp.TYPE_COMMAND) queue += answer(container)
    }

    override fun receive(): Container = queue.removeFirstOrNull() ?: throw PtpTransportException("empty")

    override fun close() {
        closed = true
    }
}

private fun response(cmd: Container, code: Int = Ptp.RC_OK) = Container(Ptp.TYPE_RESPONSE, code, cmd.txId)

class SessionTest {
    @Test
    fun `OpenSession uses txid 0 and later transactions count up`() = runTest {
        val t = ScriptedTransport { listOf(response(it)) }
        val s = Session(t, StandardTestDispatcher(testScheduler))
        s.open()
        s.transaction(0x9000)
        s.transaction(0x9001)
        assertEquals(listOf(0, 1, 2), t.sent.map { it.txId })
        assertEquals(listOf(1L), t.sent[0].params)
    }

    @Test
    fun `SessionAlreadyOpen is accepted`() = runTest {
        val t = ScriptedTransport { listOf(response(it, Ptp.RC_SESSION_ALREADY_OPEN)) }
        Session(t, StandardTestDispatcher(testScheduler)).open()
    }

    @Test
    fun `non-OK responses throw a typed error`() = runTest {
        val t = ScriptedTransport { listOf(response(it, Ptp.RC_STORE_FULL)) }
        val e = assertFailsWith<PtpResponseException> {
            Session(t, StandardTestDispatcher(testScheduler)).transaction(Ptp.OC_INITIATE_CAPTURE)
        }
        assertEquals(Ptp.OC_INITIATE_CAPTURE, e.op)
        assertEquals(Ptp.RC_STORE_FULL, e.code)
    }

    @Test
    fun `DeviceBusy is retried once after the delay`() = runTest {
        var busy = 1
        val t = ScriptedTransport { listOf(response(it, if (busy-- > 0) Ptp.RC_DEVICE_BUSY else Ptp.RC_OK)) }
        val s = Session(t, StandardTestDispatcher(testScheduler), busyRetryDelay = 1.seconds)
        s.transaction(0x9000)
        assertEquals(2, t.sent.size)
        assertEquals(1000, testScheduler.currentTime)

        busy = 2
        assertFailsWith<PtpResponseException> { s.transaction(0x9000) }
        busy = 1
        assertFailsWith<PtpResponseException> { s.transactionOnce(0x9000) }
    }

    @Test
    fun `data phases are concatenated and bulk events ignored`() = runTest {
        val t = ScriptedTransport {
            listOf(
                Container(Ptp.TYPE_DATA, it.code, it.txId, byteArrayOf(1, 2)),
                Container(Ptp.TYPE_EVENT, Ptp.EC_OBJECT_ADDED, 0),
                Container(Ptp.TYPE_DATA, it.code, it.txId, byteArrayOf(3)),
                response(it),
            )
        }
        val r = Session(t, StandardTestDispatcher(testScheduler)).transaction(0x9000, wantData = true)
        assertContentEquals(byteArrayOf(1, 2, 3), r.data)
    }

    @Test
    fun `data is null without a data phase unless requested`() = runTest {
        val t = ScriptedTransport { listOf(response(it)) }
        val s = Session(t, StandardTestDispatcher(testScheduler))
        assertNull(s.transaction(0x9000).data)
        assertEquals(0, s.transaction(0x9000, wantData = true).data?.size)
    }

    @Test
    fun `data out is sent after the command with the same txid`() = runTest {
        val t = ScriptedTransport { listOf(response(it)) }
        Session(t, StandardTestDispatcher(testScheduler)).setDevicePropValue(0x5007, byteArrayOf(0x30, 0x02))
        assertEquals(listOf(Ptp.TYPE_COMMAND, Ptp.TYPE_DATA), t.sent.map { it.type })
        assertEquals(t.sent[0].txId, t.sent[1].txId)
        assertContentEquals(byteArrayOf(0x30, 0x02), t.sent[1].payload)
    }

    @Test
    fun `close closes the transport even if CloseSession fails`() = runTest {
        val t = ScriptedTransport { emptyList() }
        Session(t, StandardTestDispatcher(testScheduler)).close()
        assertTrue(t.closed)
    }
}
