// SPDX-License-Identifier: GPL-3.0-only
package betterjet.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Device temperatures are integer half-degree Celsius steps, never rounded floats. */
object Temperature {
    fun celsius(step: Int): Double = step / 2.0
    fun fahrenheit(step: Int): Double = (320 + 9 * step) / 10.0

    // Provisional remote display mapping. Verify on real hardware.
    fun displayFahrenheit(step: Int, truncate: Boolean): Int =
        (320 + 9 * step + if (truncate) 0 else 5) / 10

    /** Move to the next *visible* temperature, not simply the next wire step. */
    fun adjacentStep(step: Int, direction: Int, minimum: Int, maximum: Int,
                     celsius: Boolean, truncate: Boolean): Int? {
        val min = maxOf(38, minimum)
        val max = minOf(86, maximum)
        if (min > max || direction !in listOf(-1, 1)) return null
        if (step < min) return if (direction > 0) min else null
        if (step > max) return if (direction < 0) max else null
        var next = step + direction
        while (next in min..max) {
            if (celsius || displayFahrenheit(next, truncate) != displayFahrenheit(step, truncate)) return next
            next += direction
        }
        return null
    }
}

/** Latest-wins absolute setpoint queue. The transport owns timing and confirmation. */
class TemperatureQueue {
    var desiredStep: Int? = null
        private set
    private var attempts = 0

    fun request(step: Int) {
        if (desiredStep == step) return
        desiredStep = step
        attempts = 0
    }

    fun takeAttempt(): Int? {
        val step = desiredStep ?: return null
        if (attempts >= 3) return null
        attempts++
        return step
    }

    fun confirm(step: Int): Boolean {
        if (desiredStep != step) return false
        cancel()
        return true
    }

    fun cancel() {
        desiredStep = null
        attempts = 0
    }
}

data class BedJetStatus(
    val modeCode: Int,
    val targetStep: Int,
    val outletStep: Int,
    val ambientStep: Int,
    val fanPercent: Int,
    val remainingSeconds: Int,
    val maxRuntimeMinutes: Int,
    val minTargetStep: Int,
    val maxTargetStep: Int,
    val dualZone: Boolean?,
    val notificationCode: Int?,
    val ledEnabled: Boolean?,
    val beepsMuted: Boolean?,
    val bioSequenceStep: Int?,
)

object BedJetProtocol {
    val serviceUuid = "00001000-bed0-0080-aa55-4265644a6574"
    val statusUuid = "00002000-bed0-0080-aa55-4265644a6574"
    val commandUuid = "00002004-bed0-0080-aa55-4265644a6574"
    val nameUuid = "00002001-bed0-0080-aa55-4265644a6574"
    val biodataFullUuid = "00002006-bed0-0080-aa55-4265644a6574"

    private fun ByteArray.u(index: Int): Int = this[index].toInt() and 255

    fun decodeStatus(bytes: ByteArray): BedJetStatus? {
        if (bytes.size < 19 || bytes.u(1) != 0x56 || bytes.u(3) != 1) return null
        val mode = bytes.u(9)
        val target = bytes.u(8)
        val outlet = bytes.u(7)
        val ambient = bytes.u(17)
        val fan = bytes.u(10)
        val min = bytes.u(13)
        val max = bytes.u(14)
        if (mode !in 0..6 || target !in 38..86 || outlet !in 2..100 ||
            ambient !in 2..100 || fan !in 0..19 ||
            bytes.u(5) > 59 || bytes.u(6) > 59 || bytes.u(12) > 59) return null
        return BedJetStatus(
            mode, target, outlet, ambient, 5 + 5 * fan,
            bytes.u(4) * 3600 + bytes.u(5) * 60 + bytes.u(6),
            bytes.u(11) * 60 + bytes.u(12), min, max,
            if (bytes.size > 22) bytes.u(22) and 2 != 0 else null,
            if (bytes.size > 29) bytes.u(29) else null,
            if (bytes.size > 27) bytes.u(27) and 0x10 != 0 else null,
            if (bytes.size > 27) bytes.u(27) and 1 != 0 else null,
            if (bytes.size > 28) bytes.u(28) else null,
        )
    }

    fun needsContinuation(bytes: ByteArray): Boolean =
        bytes.size >= 19 && bytes.u(0) == 1 && bytes.u(1) == 0x56 &&
            bytes.u(3) == 1 && bytes.u(2) in (bytes.size + 1)..32

    fun isStatusHeader(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes.u(1) == 0x56 && bytes.u(3) == 1

    fun modeCommand(modeCode: Int): ByteArray? {
        val button = when (modeCode) {
            0 -> 1
            1 -> 3
            2 -> 4
            3 -> 6
            4 -> 2
            5 -> 5
            else -> return null
        }
        return byteArrayOf(1, button.toByte())
    }

    fun memoryCommand(slot: Int): ByteArray? =
        if (slot in 1..3) byteArrayOf(1, (0x1f + slot).toByte()) else null

    fun biorhythmCommand(slot: Int): ByteArray? =
        if (slot in 1..3) byteArrayOf(1, (0x7f + slot).toByte()) else null

    fun ledCommand(enabled: Boolean): ByteArray =
        byteArrayOf(1, if (enabled) 0x46 else 0x47)

    fun muteCommand(muted: Boolean): ByteArray =
        byteArrayOf(1, if (muted) 0x48 else 0x49)

    /** Only documented, read-only biodata requests are supported. */
    fun metadataCommand(type: Int, tag: Int): ByteArray? =
        if (type in listOf(1, 4, 0x20) && tag in 0..1)
            byteArrayOf(0x41, type.toByte(), tag.toByte()) else null

    fun metadataSlot(bytes: ByteArray, type: Int, tag: Int, slot: Int): String? {
        if (metadataCommand(type, tag) == null || slot !in 1..3 ||
            bytes.size < 2 || bytes.u(0) != type || bytes.u(1) != tag) return null
        val start = 2 + (slot - 1) * 16
        if (start >= bytes.size) return null
        if (bytes.u(start) == 0) return "Default"
        if (bytes.u(start) == 1) return null
        val end = minOf(start + 16, bytes.size)
        return bytes.copyOfRange(start, end).takeWhile { it != 0.toByte() }
            .toByteArray().decodeToString().trim().takeIf { it.isNotEmpty() }
    }
}

/** One instance per device, confined to the owning BLE event loop. */
class BedJetSession {
    private val mutableStatus = MutableStateFlow<BedJetStatus?>(null)
    val states: StateFlow<BedJetStatus?> = mutableStatus.asStateFlow()
    val status: BedJetStatus? get() = mutableStatus.value
    private var partial: ByteArray? = null

    fun reset() {
        partial = null
        mutableStatus.value = null
    }

    /** Returns whether an additional characteristic read is required. */
    fun receive(bytes: ByteArray): Boolean {
        val decoded = BedJetProtocol.decodeStatus(bytes) ?: return false
        partial = if (BedJetProtocol.needsContinuation(bytes)) bytes.copyOf() else null
        val previous = mutableStatus.value
        // Notifications often omit the extended settings flags. Keep the
        // last known flags until the next continuation replaces them.
        mutableStatus.value = decoded.copy(
            dualZone = decoded.dualZone ?: previous?.dualZone,
            notificationCode = decoded.notificationCode ?: previous?.notificationCode,
            ledEnabled = decoded.ledEnabled ?: previous?.ledEnabled,
            beepsMuted = decoded.beepsMuted ?: previous?.beepsMuted,
            bioSequenceStep = decoded.bioSequenceStep ?: previous?.bioSequenceStep,
        )
        return partial != null
    }

    fun receiveContinuation(bytes: ByteArray): Boolean {
        val prefix = partial ?: return false
        partial = null
        val expected = prefix[2].toInt() and 255
        // BedJet 3's documented 20-byte notification + 11-byte read
        // can omit the final reserved byte of the 32-byte structure.
        val standardShortRead = prefix.size == 20 && bytes.size == 11 && expected == 32
        if (prefix.size + bytes.size != expected && !standardShortRead) return false
        val decoded = BedJetProtocol.decodeStatus(prefix + bytes) ?: return false
        mutableStatus.value = decoded
        return true
    }

    fun targetCommand(step: Int): ByteArray? {
        val s = status ?: return null
        if (s.modeCode !in listOf(1, 3, 4, 5) ||
            step !in 38..86 || step !in s.minTargetStep..s.maxTargetStep) return null
        return byteArrayOf(3, step.toByte())
    }

    fun stepForFahrenheit(degrees: Int, truncate: Boolean): Int? {
        val s = status ?: return null
        return (maxOf(38, s.minTargetStep)..minOf(86, s.maxTargetStep))
            .filter { Temperature.displayFahrenheit(it, truncate) == degrees }
            .minByOrNull { kotlin.math.abs(it - s.targetStep) }
    }

    fun fanCommand(percent: Int): ByteArray? {
        val s = status ?: return null
        if (s.modeCode !in listOf(1, 3, 4, 5) || percent !in 5..100 || percent % 5 != 0) return null
        return byteArrayOf(7, (percent / 5 - 1).toByte())
    }

    fun timerCommand(minutes: Int): ByteArray? {
        val s = status ?: return null
        if (s.modeCode !in 1..5 || minutes !in 1..s.maxRuntimeMinutes) return null
        return byteArrayOf(2, (minutes / 60).toByte(), (minutes % 60).toByte())
    }

    fun clockCommand(hour: Int, minute: Int): ByteArray? =
        if (hour in 0..23 && minute in 0..59)
            byteArrayOf(8, hour.toByte(), minute.toByte()) else null
}
