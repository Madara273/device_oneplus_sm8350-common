// SPDX-License-Identifier: Apache-2.0

package com.matrixx.diagnostics.data

import android.content.Context
import android.os.SystemProperties
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.delay

internal enum class GpuMode { ECONOMY, NORMAL, FAST, CUSTOM }

/**
 * The limits of the GPU clock.
 *
 * @property clocks the clocks of all power levels in MHz, the highest one first
 * @property max the level of the highest allowed clock
 * @property min the level of the lowest allowed clock
 */
internal data class GpuLimits(
    val clocks: List<Int>,
    val max: Int,
    val min: Int,
    val mode: GpuMode
)

/**
 * The power HAL moves the devfreq limits all the time. These are the separate limits of the driver,
 * which it leaves alone. The thermal limit still wins over them.
 */
internal object GpuControls {
    /** The highest clock of the economy mode and the lowest one of the fast mode. */
    private const val MIDDLE_MHZ = 540
    private const val MAX_PROP = "persist.sys.matrixx.tuning.gpu_max"
    private const val MIN_PROP = "persist.sys.matrixx.tuning.gpu_min"
    private const val CUSTOM_KEY = "gpu_custom_limits"
    private val kgsl = File("/sys/class/kgsl/kgsl-3d0")

    fun read(context: Context): GpuLimits? {
        val clocks = readKernelText(File(kgsl, "gpu_available_frequencies"))
            ?.split(Regex("\\s+"))?.mapNotNull { it.toLongOrNull() }
            ?.map { (it / 1_000_000).toInt() }.orEmpty()
        val (max, min) = levels() ?: return null
        if (clocks.size < 3 || max !in clocks.indices || min !in clocks.indices) return null

        val middle = middle(clocks)
        val mode = when {
            devicePreferences(context).getBoolean(CUSTOM_KEY, false) -> GpuMode.CUSTOM
            max == 0 && min == clocks.lastIndex -> GpuMode.NORMAL
            max == middle && min == clocks.lastIndex -> GpuMode.ECONOMY
            max == 0 && min == middle -> GpuMode.FAST
            else -> GpuMode.CUSTOM
        }
        return GpuLimits(clocks, max, min, mode)
    }

    suspend fun applyMode(context: Context, limits: GpuLimits, mode: GpuMode): Boolean {
        val lowest = limits.clocks.lastIndex
        val applied = when (mode) {
            GpuMode.ECONOMY -> apply(middle(limits.clocks), lowest)
            GpuMode.NORMAL -> apply(0, lowest)
            GpuMode.FAST -> apply(0, middle(limits.clocks))
            GpuMode.CUSTOM -> true
        }
        if (applied) {
            devicePreferences(context).edit()
                .putBoolean(CUSTOM_KEY, mode == GpuMode.CUSTOM).apply()
        }
        return applied
    }

    /** Lets init write the levels now and after each boot. */
    suspend fun apply(max: Int, min: Int): Boolean {
        if (max > min) return false
        val previous = levels() ?: return false
        if (request(max, min)) return true
        // Keep the last confirmed limits if the kernel rejected these.
        request(previous.first, previous.second)
        return false
    }

    private suspend fun request(max: Int, min: Int): Boolean {
        try {
            SystemProperties.set(MAX_PROP, max.toString())
            SystemProperties.set(MIN_PROP, min.toString())
        } catch (_: RuntimeException) {
            return false
        }
        repeat(12) {
            delay(100)
            if (levels() == max to min) return true
        }
        return false
    }

    private fun levels(): Pair<Int, Int>? {
        val max = readKernelText(File(kgsl, "max_pwrlevel"))?.toIntOrNull() ?: return null
        val min = readKernelText(File(kgsl, "min_pwrlevel"))?.toIntOrNull() ?: return null
        return max to min
    }

    fun middle(clocks: List<Int>): Int =
        clocks.indices.minBy { abs(clocks[it] - MIDDLE_MHZ) }
}
