// SPDX-License-Identifier: GPL-3.0-only
package betterjet.core

import kotlin.test.*

class BedJetProtocolTest {
    @Test fun fahrenheitControlSkipsDuplicateDisplayValues() {
        assertEquals(49, Temperature.adjacentStep(51, -1, 38, 86, false, true))
        assertEquals(52, Temperature.adjacentStep(50, 1, 38, 86, false, true))
        assertEquals(50, Temperature.adjacentStep(51, -1, 38, 86, true, true))
        assertNull(Temperature.adjacentStep(38, -1, 38, 86, false, true))
        assertNull(Temperature.adjacentStep(86, 1, 38, 86, false, true))
        assertEquals(52, Temperature.adjacentStep(49, 1, 52, 86, false, true))
        assertNull(Temperature.adjacentStep(49, -1, 52, 86, false, true))
    }

    @Test fun queueCoalescesAndBoundsRetries() {
        val queue = TemperatureQueue()
        queue.request(52)
        assertEquals(52, queue.takeAttempt())
        queue.request(53)
        queue.request(54)
        assertFalse(queue.confirm(52))
        assertEquals(54, queue.takeAttempt())
        queue.request(54)
        assertEquals(54, queue.takeAttempt())
        assertEquals(54, queue.takeAttempt())
        assertNull(queue.takeAttempt())
        assertTrue(queue.confirm(54))
        assertNull(queue.desiredStep)
        queue.request(55)
        queue.cancel()
        assertNull(queue.takeAttempt())
    }

    @Test fun documentedSettingsAndMetadata() {
        val session = BedJetSession()
        assertContentEquals(byteArrayOf(8, 23, 59), session.clockCommand(23, 59))
        assertNull(session.clockCommand(24, 0))
        assertContentEquals(byteArrayOf(1, 0x46), BedJetProtocol.ledCommand(true))
        assertContentEquals(byteArrayOf(1, 0x48), BedJetProtocol.muteCommand(true))
        assertContentEquals(byteArrayOf(1, 0x82.toByte()), BedJetProtocol.biorhythmCommand(3))
        assertContentEquals(byteArrayOf(0x41, 1, 0), BedJetProtocol.metadataCommand(1, 0))
        val response = ByteArray(50).apply {
            this[0] = 1
            "Sleep".encodeToByteArray().copyInto(this, 2)
            this[34] = 1
        }
        assertEquals("Sleep", BedJetProtocol.metadataSlot(response, 1, 0, 1))
        assertEquals("Default", BedJetProtocol.metadataSlot(response, 1, 0, 2))
        assertNull(BedJetProtocol.metadataSlot(response, 1, 0, 3))
        assertNull(BedJetProtocol.metadataSlot(response, 1, 1, 1))
    }

    @Test fun extendedFlagsSurvivePartialNotifications() {
        val session = BedJetSession()
        session.receive(packet())
        val extra = ByteArray(11).apply { this[7] = 0x11; this[8] = 2 }
        assertTrue(session.receiveContinuation(extra))
        assertEquals(true, session.status?.ledEnabled)
        assertEquals(true, session.status?.beepsMuted)
        assertEquals(2, session.status?.bioSequenceStep)
        session.receive(packet())
        assertEquals(true, session.status?.ledEnabled)
        assertTrue(session.receiveContinuation(ByteArray(11)))
        assertEquals(false, session.status?.ledEnabled)
    }
    private fun packet() = byteArrayOf(
        1, 0x56, 32, 1, 1, 23, 45, 50, 52, 1, 6, 4, 0, 38, 86, 0, 0, 44, 0, 0
    )

    @Test fun temperaturesAreExact() {
        assertEquals(26.0, Temperature.celsius(52))
        assertEquals(78.8, Temperature.fahrenheit(52))
        assertEquals(78, Temperature.displayFahrenheit(52, true))
        assertEquals(79, Temperature.displayFahrenheit(52, false))
    }

    @Test fun statusAndContinuation() {
        val session = BedJetSession()
        assertTrue(session.receive(packet()))
        val status = assertNotNull(session.status)
        assertEquals(52, status.targetStep)
        assertEquals(35, status.fanPercent)
        assertEquals(5025, status.remainingSeconds)
        assertNull(status.dualZone)
        val extra = ByteArray(12).apply { this[2] = 2; this[9] = 1 }
        assertTrue(session.receiveContinuation(extra))
        assertEquals(true, session.status?.dualZone)
        assertEquals(1, session.status?.notificationCode)
        session.reset()
        assertNull(session.status)
    }

    @Test fun invalidContinuationDoesNotReplaceStatus() {
        val session = BedJetSession()
        session.receive(packet())
        assertFalse(session.receiveContinuation(ByteArray(5)))
        assertNull(session.status?.dualZone)
        assertFalse(session.receiveContinuation(ByteArray(12)))
    }

    @Test fun rejectsMalformedPackets() {
        assertNull(BedJetProtocol.decodeStatus(packet().copyOf(18)))
        assertNull(BedJetProtocol.decodeStatus(packet().apply { this[10] = 20 }))
        assertNull(BedJetProtocol.decodeStatus(packet().apply { this[1] = 0 }))
        assertNull(BedJetProtocol.decodeStatus(packet().apply { this[9] = 7 }))
    }

    @Test fun commandsRespectReportedLimits() {
        val session = BedJetSession()
        assertNull(session.targetCommand(52))
        session.receive(packet())
        assertContentEquals(byteArrayOf(3, 52), session.targetCommand(52))
        assertContentEquals(byteArrayOf(7, 6), session.fanCommand(35))
        assertContentEquals(byteArrayOf(2, 3, 30), session.timerCommand(210))
        assertNull(session.targetCommand(87))
        assertNull(session.fanCommand(37))
        assertNull(session.timerCommand(241))
        assertEquals(52, session.stepForFahrenheit(78, true))
        assertEquals(52, session.stepForFahrenheit(79, false))
        assertNull(session.stepForFahrenheit(120, true))
        session.receive(packet().apply { this[9] = 2 })
        assertNull(session.targetCommand(52))
        assertNull(session.fanCommand(35))
    }

    @Test fun modeAndMemoryCommands() {
        assertContentEquals(byteArrayOf(1, 1), BedJetProtocol.modeCommand(0))
        assertContentEquals(byteArrayOf(1, 2), BedJetProtocol.modeCommand(4))
        assertContentEquals(byteArrayOf(1, 6), BedJetProtocol.modeCommand(3))
        assertContentEquals(byteArrayOf(1, 0x22), BedJetProtocol.memoryCommand(3))
        assertNull(BedJetProtocol.modeCommand(6))
        assertNull(BedJetProtocol.memoryCommand(0))
    }
}
