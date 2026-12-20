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

package com.matrixx.diagnostics.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.matrixx.diagnostics.R
import com.matrixx.diagnostics.data.GpuCollector
import com.matrixx.diagnostics.data.GpuSnapshot
import com.matrixx.diagnostics.ui.components.MetricProgressCard
import com.matrixx.diagnostics.ui.components.MonoText
import com.matrixx.diagnostics.ui.components.SparklineChart
import com.matrixx.diagnostics.ui.components.StatCard
import com.matrixx.diagnostics.ui.components.StatRow
import com.matrixx.diagnostics.util.LaunchedActiveEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun GpuScreen(modifier: Modifier = Modifier) {
    var gpu by remember { mutableStateOf<GpuSnapshot?>(null) }
    var usageHistory by remember { mutableStateOf<List<Float>>(emptyList()) }

    LaunchedActiveEffect {
        while (true) {
            val snapshot = withContext(Dispatchers.IO) { GpuCollector.collect() }
            gpu = snapshot
            snapshot.busyPercent?.let {
                usageHistory = (usageHistory + it.toFloat()).takeLast(32)
            }
            delay(2000)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        gpu?.let { g ->
            if (g.available) {
                g.busyPercent?.let { busy ->
                    MetricProgressCard(
                        title = stringResource(R.string.gpu_usage),
                        primary = "$busy%",
                        secondary = g.frequencyMhz?.let { "$it MHz" }.orEmpty(),
                        percent = busy.toFloat()
                    )
                    StatCard(stringResource(R.string.gpu_usage_history)) {
                        SparklineChart(usageHistory, color = MaterialTheme.colorScheme.primary)
                    }
                }
                if (listOf(g.frequencyMhz, g.minFrequencyMhz, g.maxFrequencyMhz, g.governor)
                        .any { it != null }) {
                    StatCard(stringResource(R.string.gpu_freq_gov)) {
                        g.frequencyMhz?.let { StatRow(stringResource(R.string.gpu_clock_current), "$it MHz") }
                        g.minFrequencyMhz?.let { StatRow(stringResource(R.string.gpu_clock_min), "$it MHz") }
                        g.maxFrequencyMhz?.let { StatRow(stringResource(R.string.gpu_clock_max), "$it MHz") }
                        g.governor?.let { StatRow(stringResource(R.string.gpu_active_governor), it) }
                    }
                }

                if (g.availableFrequencies.isNotEmpty()) {
                    StatCard(stringResource(R.string.gpu_avail_freqs)) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            g.availableFrequencies.chunked(3).forEach { chunk ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    chunk.forEach { freq ->
                                        MonoText("$freq MHz", modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
