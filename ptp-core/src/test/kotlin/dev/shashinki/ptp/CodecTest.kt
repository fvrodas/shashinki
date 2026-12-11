package dev.shashinki.ptp

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CodecTest {
    @Test
    fun `OpenSession command encodes to the canonical first packet`() {
        val bytes = Container.command(Ptp.OC_OPEN_SESSION, 0, 1).encode()
        val want = byteArrayOf(0x10, 0, 0, 0, 0x01, 0x00, 0x02, 0x10, 0, 0, 0, 0, 1, 0, 0, 0)
        assertContentEquals(want, bytes)

        val c = Container.decode(bytes)
        assertEquals(Ptp.TYPE_COMMAND, c.type)
        assertEquals(Ptp.OC_OPEN_SESSION, c.code)
        assertEquals(0, c.txId)
        assertEquals(listOf(1L), c.params)
    }

    @Test
    fun `container round-trips unsigned fields`() {
        val c = Container(Ptp.TYPE_RESPONSE, 0xA002, -1, Container.command(0, 0, 0xFFFFFFFFL, 7).payload)
        val d = Container.decode(c.encode())
        assertEquals(0xA002, d.code)
        assertEquals(-1, d.txId)
        assertEquals(listOf(0xFFFFFFFFL, 7L), d.params)
        assertEquals(c.encode().size.toLong(), Container.declaredLength(c.encode()))
    }

    @Test
    fun `params are capped at five`() {
        val c = Container.command(0x1234, 1, 1, 2, 3, 4, 5, 6)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), c.params)
    }

    @Test
    fun `decode rejects bad lengths`() {
        assertFailsWith<PtpProtocolException> {
            Container.decode(byteArrayOf(0xFF.toByte(), 0, 0, 0, 1, 0, 2, 0x10, 0, 0, 0, 0))
        }
        assertFailsWith<PtpProtocolException> { Container.decode(byteArrayOf(12, 0, 0, 0)) }
        assertFailsWith<PtpProtocolException> {
            Container.decode(byteArrayOf(4, 0, 0, 0, 1, 0, 2, 0x10, 0, 0, 0, 0))
        }
    }

    @Test
    fun `decode ignores trailing bytes after the declared length`() {
        val bytes = Container.command(0x1001, 3).encode() + byteArrayOf(9, 9, 9)
        assertEquals(0, Container.decode(bytes).payload.size)
    }

    @Test
    fun `DeviceInfo round-trips`() {
        val d = DeviceInfo(
            standardVersion = 100,
            vendorExtensionId = 10,
            vendorExtensionDesc = "microsoft.com: 1.0",
            operations = listOf(0x1001, 0x90C5, 0x90C6),
            properties = listOf(0xD02B),
            manufacturer = "Nikon Corporation",
            model = "D70",
            deviceVersion = "V1.0",
            serialNumber = "123",
        )
        val p = DeviceInfo.parse(d.encode())
        assertEquals(d, p)
        assertTrue(p.supportsOp(0x90C6))
        assertTrue(p.supportsProp(0xD02B))
        assertFalse(p.supportsOp(0x100E))
    }

    @Test
    fun `DeviceInfo parse fails on truncated data`() {
        val bytes = DeviceInfo(model = "D70").encode()
        assertFailsWith<PtpProtocolException> { DeviceInfo.parse(bytes.copyOf(bytes.size - 3)) }
    }

    @Test
    fun `PropDesc round-trips every form`() {
        val forms = listOf(
            PropForm.Enumeration(listOf(0L, 1, 2, 3, 4, 5, 6)),
            PropForm.Range(0, 6, 1),
            PropForm.None,
        )
        for (form in forms) {
            val d = PropDesc(0xD02B, DataType.UINT8, writable = true, default = 1, current = 3, form = form)
            assertEquals(d, PropDesc.parse(d.encode()))
        }
        val e = PropDesc.parse(PropDesc(0xD02B, DataType.UINT8, true, 1, 3, forms[0]).encode())
        assertTrue(e.allows(6))
        assertFalse(e.allows(7))
    }

    @Test
    fun `integer types keep sign and width`() {
        val cases = listOf(
            DataType.INT8 to -5L, DataType.UINT8 to 250L,
            DataType.INT16 to -300L, DataType.UINT16 to 65000L,
            DataType.INT32 to -70000L, DataType.UINT32 to 0xFFFFFFFFL,
        )
        for ((dt, v) in cases) {
            val raw = encodeValue(dt, v)
            assertEquals(DataType.sizeOf(dt), raw.size)
            assertEquals(v, decodeValue(dt, raw), "type 0x%04X".format(dt))
        }
        assertFailsWith<PtpProtocolException> { decodeValue(0xFFFF, byteArrayOf(1)) }
    }

    @Test
    fun `PTP strings encode the count with the NUL, and empty as one zero byte`() {
        assertContentEquals(byteArrayOf(0), DataWriter().apply { string("") }.toByteArray())
        val ab = DataWriter().apply { string("Ab") }.toByteArray()
        assertContentEquals(byteArrayOf(3, 'A'.code.toByte(), 0, 'b'.code.toByte(), 0, 0, 0), ab)
        for (s in listOf("", "D70", "Nikon Corporation", "写真機")) {
            assertEquals(s, DataReader(DataWriter().apply { string(s) }.toByteArray()).string())
        }
    }

    @Test
    fun `StorageInfo parses the ISO 15740 dataset`() {
        val w = DataWriter()
        w.u16(0x0004) // removable RAM
        w.u16(0x0002) // generic hierarchical
        w.u16(0x0000) // read-write
        w.u64(1_024_000_000L)
        w.u64(512_000_000L)
        w.u32(412)
        w.string("CF")
        w.string("NIKON D70")
        val info = StorageInfo.parse(w.toByteArray())
        assertEquals(StorageInfo(0x0004, 0x0002, 0x0000, 1_024_000_000L, 512_000_000L, 412, "CF", "NIKON D70"), info)
        assertEquals(info, StorageInfo.parse(info.encode()))
        assertEquals(412L, info.freeImages)
        assertEquals(null, info.copy(freeSpaceInImages = StorageInfo.UNKNOWN_IMAGES).freeImages)
    }

    @Test
    fun `u32 arrays and u64 round-trip`() {
        val w = DataWriter()
        w.u32Array(listOf(0x00010001L, 0xFFFFFFFFL))
        w.u64(Long.MAX_VALUE)
        val r = DataReader(w.toByteArray())
        assertEquals(listOf(0x00010001L, 0xFFFFFFFFL), r.u32Array())
        assertEquals(Long.MAX_VALUE, r.u64())
        assertFailsWith<PtpProtocolException> { DataReader(byteArrayOf(9, 0, 0, 0)).u32Array() }
    }
}
