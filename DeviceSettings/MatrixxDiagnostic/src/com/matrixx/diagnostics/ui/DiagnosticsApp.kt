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

package com.matrixx.diagnostics.ui

import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.android.axion.compose.scaffold.AxionPinnedTopAppBar
import com.matrixx.diagnostics.DiagnosticsActivity
import com.matrixx.diagnostics.R
import com.matrixx.diagnostics.data.GpuCollector
import com.matrixx.diagnostics.data.readKernelText
import java.io.File
import com.matrixx.diagnostics.data.ThermalCollector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.matrixx.diagnostics.service.MonitorService
import com.matrixx.diagnostics.service.CpuOverlayService
import com.matrixx.diagnostics.ui.screens.AppPowerScreen
import com.matrixx.diagnostics.ui.screens.BatteryScreen
import com.matrixx.diagnostics.ui.screens.CpuScreen
import com.matrixx.diagnostics.ui.screens.GpuScreen
import com.matrixx.diagnostics.ui.screens.MemoryScreen
import com.matrixx.diagnostics.ui.screens.MoreScreen
import com.matrixx.diagnostics.ui.screens.OverviewScreen
import com.matrixx.diagnostics.ui.screens.StorageScreen
import com.matrixx.diagnostics.ui.screens.ThermalScreen

private val allTabs = listOf(
    R.string.tab_overview,
    R.string.tab_apps,
    R.string.tab_cpu,
    R.string.tab_gpu,
    R.string.tab_memory,
    R.string.tab_battery,
    R.string.tab_thermal,
    R.string.more_storage,
    R.string.tab_more
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsApp(onBack: () -> Unit) {
    val context = LocalContext.current
    val cr = context.contentResolver
    var enabled by remember {
        mutableStateOf(
            Settings.Secure.getInt(cr, DiagnosticsActivity.SETTING_KEY, 0) == 1
        )
    }

    if (!enabled) {
        DisabledScreen(
            onBack = onBack,
            onEnable = {
                Settings.Secure.putInt(cr, DiagnosticsActivity.SETTING_KEY, 1)
                MonitorService.setComponentEnabled(context, true)
                MonitorService.start(context)
                enabled = true
            }
        )
        return
    }

    val tabs by produceState<List<Int>?>(null) {
        value = withContext(Dispatchers.IO) {
            val hasGpu = GpuCollector.collect().available
            val thermal = ThermalCollector.collect()
            allTabs.filter {
                when (it) {
                    R.string.tab_cpu -> readKernelText(File("/proc/stat")) != null
                R.string.tab_gpu -> hasGpu
                    R.string.tab_thermal -> thermal.zones.isNotEmpty() || thermal.coolingDevices.isNotEmpty()
                    else -> true
                }
            }
        }
    }
    val tabTitles = tabs ?: return
    val pagerState = rememberPagerState(pageCount = { tabTitles.size })
    val coroutineScope = rememberCoroutineScope()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            Column {
                AxionPinnedTopAppBar(
                    title = stringResource(R.string.device_diagnostics),
                    navigationIcon = { BackIcon(onBack) },
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    actions = {
                        FilledTonalButton(
                            onClick = {
                                Settings.Secure.putInt(cr, DiagnosticsActivity.SETTING_KEY, 0)
                                MonitorService.stop(context)
                                CpuOverlayService.stop(context)
                                MonitorService.setComponentEnabled(context, false)
                                enabled = false
                            },
                            modifier = Modifier.padding(end = 12.dp)
                        ) {
                            Text(stringResource(R.string.action_disable))
                        }
                    }
                )
                ScrollableTabRow(
                    selectedTabIndex = pagerState.currentPage,
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    edgePadding = 16.dp
                ) {
                    tabTitles.forEachIndexed { index, titleRes ->
                        Tab(
                            selected = pagerState.currentPage == index,
                            onClick = {
                                coroutineScope.launch {
                                    pagerState.animateScrollToPage(index)
                                }
                            },
                            text = { Text(stringResource(titleRes)) }
                        )
                    }
                }
            }
        }
    ) { padding ->
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) { page ->
            when (tabTitles[page]) {
                R.string.tab_overview -> OverviewScreen()
                R.string.tab_apps -> AppPowerScreen()
                R.string.tab_cpu -> CpuScreen()
                R.string.tab_gpu -> GpuScreen()
                R.string.tab_memory -> MemoryScreen()
                R.string.tab_battery -> BatteryScreen()
                R.string.tab_thermal -> ThermalScreen()
                R.string.more_storage -> StorageScreen()
                R.string.tab_more -> MoreScreen()
            }
        }
    }
}

@Composable
private fun DisabledScreen(onBack: () -> Unit, onEnable: () -> Unit) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            AxionPinnedTopAppBar(
                title = stringResource(R.string.device_diagnostics),
                navigationIcon = { BackIcon(onBack) }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                stringResource(R.string.disabled_message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(24.dp))
            FilledTonalButton(onClick = onEnable) {
                Text(stringResource(R.string.action_enable))
            }
        }
    }
}
