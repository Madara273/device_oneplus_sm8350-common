// SPDX-License-Identifier: Apache-2.0

package com.matrixx.diagnostics.data

import android.content.Context
import android.os.SystemProperties
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.delay

internal enum class DeviceControl(val key: String, path: String) {
    EDGE("edge_touch", "/proc/touchpanel/oplus_tp_direction"),
    GAME("game_mode", "/proc/touchpanel/game_switch_enable"),
    CHARGE("usb2_fast_charge", "/sys/module/oplus_chg/parameters/force_fast_charge");

    private val file = File(path)

    fun read(): Int? {
        if (!file.canWrite()) return null
        return readKernelText(file)?.let { value ->
            when (value) {
                "Y", "y" -> 1
                "N", "n" -> 0
                else -> value.toIntOrNull()
            }
        }
    }

    fun write(context: Context, value: Int): Boolean = runCatching {
        FileOutputStream(file).use { it.write(value.toString().toByteArray()) }
        if (read() != value) return false
        devicePreferences(context).edit().putBoolean(key, value == 1).apply()
        true
    }.getOrDefault(false)
}

internal fun devicePreferences(context: Context) = context.getSharedPreferences(
    context.packageName + "_preferences", Context.MODE_PRIVATE
)

internal data class VibrationStrength(val quarters: Int, val fine: Boolean) {
    val step get() = if (fine) 1 else 4
}

internal object VibrationControls {
    const val MIN = 4
    const val MAX = 12

    private val fineLevel = File("/sys/class/leds/vibrator/level_fine")
    private val legacyLevel = File("/sys/class/leds/vibrator/level")

    fun read(): VibrationStrength? {
        if (fineLevel.canWrite()) {
            val level = readKernelText(fineLevel)?.toIntOrNull()
            if (level != null) return VibrationStrength(level.coerceIn(MIN, MAX), fine = true)
        }
        val level = if (legacyLevel.canWrite()) readKernelText(legacyLevel)?.toIntOrNull() else null
        return level?.let { VibrationStrength(it.coerceIn(1, 3) * 4, fine = false) }
    }

    fun write(context: Context, quarters: Int): Boolean = runCatching {
        val current = read() ?: return false
        if (quarters !in MIN..MAX || (quarters - MIN) % current.step != 0) return false

        val file = if (current.fine) fineLevel else legacyLevel
        FileOutputStream(file).use {
            it.write((if (current.fine) quarters else quarters / 4).toString().toByteArray())
        }
        if (read() != VibrationStrength(quarters, current.fine)) return false

        val prefs = devicePreferences(context).edit().putInt("vib_strength", (quarters + 2) / 4)
        if (current.fine) prefs.putInt("vib_strength_fine", quarters)
        else prefs.remove("vib_strength_fine")
        prefs.apply()
        true
    }.getOrDefault(false)
}

internal data class KernelChoice(
    val key: String,
    val selected: String,
    val options: List<String>
)

internal object KernelControls {
    private const val TCP = "tcp"
    private const val TCP_READY_PROP = "sys.matrixx.tuning.tcp_ready"
    private const val TCP_ROOT = "/proc/sys/net/ipv4"
    private const val PROP_PREFIX = "persist.sys.matrixx.tuning."
    private val disks = ('a'..'h').map { "sd$it" } + "mmcblk0"

    fun ioSchedulers(): List<KernelChoice> = disks.mapNotNull(::readChoice)
        .filter { it.options.size > 1 }

    fun activeIoSchedulers(): Map<String, String> =
        disks.mapNotNull(::readChoice).associate { it.key to it.selected }

    fun tcpAlgorithm(): KernelChoice? = readChoice(TCP)?.takeIf { it.options.size > 1 }

    fun activeTcpAlgorithm(): String? = readKernelText(File(TCP_ROOT, "tcp_congestion_control"))

    fun isTcpControlReady(): Boolean = SystemProperties.getBoolean(TCP_READY_PROP, false)

    suspend fun apply(choice: KernelChoice, option: String): Boolean {
        if (choice.key == TCP && !isTcpControlReady()) return false
        val current = readChoice(choice.key) ?: return false
        if (option !in current.options) return false
        if (option == current.selected) return true

        val property = PROP_PREFIX + choice.key
        val previousRequest = SystemProperties.get(property)
        try {
            // Force a fresh init trigger if a previous request no longer matches the kernel.
            if (previousRequest == option) SystemProperties.set(property, "")
            SystemProperties.set(property, option)
        } catch (_: RuntimeException) {
            return false
        }

        val readAttempts = if (choice.key == TCP) 25 else 12
        repeat(readAttempts) {
            if (readChoice(choice.key)?.selected == option) return true
            delay(100)
        }
        // Keep the last confirmed setting if the kernel rejected this value.
        runCatching {
            SystemProperties.set(property, if (previousRequest == option) "" else previousRequest)
        }
        return false
    }

    private fun readChoice(key: String): KernelChoice? {
        val active: String
        val options: List<String>
        if (key == TCP) {
            active = activeTcpAlgorithm() ?: return null
            options = tokens(readKernelText(File(TCP_ROOT, "tcp_available_congestion_control")))
        } else {
            if (key !in disks) return null
            val schedulers = tokens(readKernelText(File("/sys/block/$key/queue/scheduler")))
            active = schedulers.firstOrNull { it.startsWith('[') && it.endsWith(']') }
                ?.removeSurrounding("[", "]") ?: return null
            options = schedulers.map { it.removeSurrounding("[", "]") }
        }
        val available = options.filter { it.matches(Regex("[a-zA-Z0-9_-]+")) }.distinct()
        return if (active in available) {
            KernelChoice(key, active, available)
        } else null
    }

    private fun tokens(text: String?): List<String> =
        text?.split(Regex("\\s+")).orEmpty()
}
