/*
 * Copyright 2025-2026 AxionOS
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.matrixx.diagnostics.data

import java.io.File
import kotlin.math.roundToInt

data class GpuSnapshot(
    val frequencyMhz: Int?,
    val maxFrequencyMhz: Int?,
    val minFrequencyMhz: Int?,
    val busyPercent: Int?,
    val governor: String?,
    val availableFrequencies: List<Int>
) {
    val available get() = frequencyMhz != null || busyPercent != null ||
        maxFrequencyMhz != null || minFrequencyMhz != null || governor != null ||
        availableFrequencies.isNotEmpty()
}

object GpuCollector {
    private val kgsl = File("/sys/class/kgsl/kgsl-3d0")
    private val devfreqRoot = File("/sys/class/devfreq")

    fun collect(): GpuSnapshot {
        val devfreq = sequenceOf(File(kgsl, "devfreq"), File(devfreqRoot, "3d00000.gpu"))
            .plus(devfreqRoot.listFiles().orEmpty().asSequence().filter {
                val name = it.name.lowercase()
                name.contains("kgsl") || name.contains("adreno") ||
                    name.endsWith(".gpu") || name == "gpu" || name == "gpufreq"
            })
            .firstOrNull { File(it, "cur_freq").canRead() }
        val frequencies = text(devfreq, "available_frequencies")
            ?: text(kgsl, "gpu_available_frequencies")
        return GpuSnapshot(
            frequencyMhz = frequency(text(devfreq, "cur_freq")) ?: frequency(text(kgsl, "gpuclk")),
            maxFrequencyMhz = frequency(text(devfreq, "max_freq")) ?: frequency(text(kgsl, "max_gpuclk")),
            minFrequencyMhz = frequency(text(devfreq, "min_freq"))
                ?: text(kgsl, "min_clock_mhz")?.toIntOrNull()?.takeIf { it > 0 },
            busyPercent = text(kgsl, "gpu_busy_percentage")?.removeSuffix("%")?.trim()
                ?.toIntOrNull()?.takeIf { it in 0..100 } ?: kgslBusyPercent(),
            governor = text(devfreq, "governor"),
            availableFrequencies = frequencies.orEmpty().split(Regex("\\s+"))
                .mapNotNull(::frequency).distinct().sorted()
        )
    }

    private fun text(dir: File?, name: String): String? =
        dir?.let { readKernelText(File(it, name)) }

    private fun frequency(hz: String?): Int? =
        hz?.toLongOrNull()?.takeIf { it > 0L }?.let { (it / 1_000_000.0).roundToInt() }

    private fun kgslBusyPercent(): Int? {
        val times = text(kgsl, "gpubusy")?.split(Regex("\\s+")) ?: return null
        val busy = times.getOrNull(0)?.toLongOrNull() ?: return null
        val total = times.getOrNull(1)?.toLongOrNull() ?: return null
        return if (total > 0L && busy in 0..total) (100.0 * busy / total).roundToInt() else null
    }
}
