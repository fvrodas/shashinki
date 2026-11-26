package dev.shashinki.ptp.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CameraDiscoveryTest {
    private val bulk = 2
    private val interrupt = 3
    private val dirIn = 0x80
    private val dirOut = 0

    @Test
    fun `interface classes decide the mode`() {
        assertEquals(UsbMode.PTP, classify(listOf(6)))
        assertEquals(UsbMode.MASS_STORAGE, classify(listOf(8)))
        assertEquals(UsbMode.PTP, classify(listOf(8, 6)))
        assertEquals(UsbMode.UNSUPPORTED, classify(listOf(255)))
        assertEquals(UsbMode.UNSUPPORTED, classify(emptyList()))
    }

    @Test
    fun `endpoints are picked by type and direction`() {
        // D70 order: bulk IN, bulk OUT, interrupt IN.
        val d70 = listOf(EndpointInfo(bulk, dirIn), EndpointInfo(bulk, dirOut), EndpointInfo(interrupt, dirIn))
        assertEquals(EndpointSelection(0, 1, 2), selectEndpoints(d70))

        val shuffled = listOf(EndpointInfo(interrupt, dirIn), EndpointInfo(bulk, dirOut), EndpointInfo(bulk, dirIn))
        assertEquals(EndpointSelection(2, 1, 0), selectEndpoints(shuffled))

        assertEquals(EndpointSelection(0, 1, null), selectEndpoints(d70.take(2)))
        assertNull(selectEndpoints(listOf(EndpointInfo(bulk, dirIn), EndpointInfo(interrupt, dirIn))))
    }
}
