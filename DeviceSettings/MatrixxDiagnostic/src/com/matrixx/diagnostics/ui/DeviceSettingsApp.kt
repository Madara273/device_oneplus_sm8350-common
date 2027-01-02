// SPDX-License-Identifier: Apache-2.0

package com.matrixx.diagnostics.ui

import android.system.Os
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.android.axion.compose.preferences.BasePreference
import com.android.axion.compose.preferences.ClickablePreference
import com.android.axion.compose.preferences.PreferenceGroup
import com.android.axion.compose.preferences.PreferenceGroupScope
import com.android.axion.compose.preferences.SwitchPreference
import com.matrixx.diagnostics.ui.components.EngineScaffold
import com.android.axion.compose.theme.AxionTheme
import com.matrixx.diagnostics.R
import com.matrixx.diagnostics.data.CpuCollector
import com.matrixx.diagnostics.data.DeviceControl
import com.matrixx.diagnostics.data.GpuCollector
import com.matrixx.diagnostics.data.GpuControls
import com.matrixx.diagnostics.data.GpuLimits
import com.matrixx.diagnostics.data.GpuMode
import com.matrixx.diagnostics.data.KernelChoice
import com.matrixx.diagnostics.data.KernelControls
import com.matrixx.diagnostics.data.ProtectionControl
import com.matrixx.diagnostics.data.VibrationControls
import com.matrixx.diagnostics.data.VibrationStrength
import com.matrixx.diagnostics.data.WifiMonitorStatus
import com.matrixx.diagnostics.ui.components.SparklineChart
import com.matrixx.diagnostics.ui.components.StatCard
import com.matrixx.diagnostics.ui.components.StatRow
import com.matrixx.diagnostics.util.LaunchedActiveEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val DashboardSpacing = 12.dp

private data class Capabilities(
    val controls: Map<DeviceControl, Int>,
    val protection: Map<ProtectionControl, Int>,
    val vibration: VibrationStrength?,
    val schedulers: List<KernelChoice>,
    val tcp: KernelChoice?,
    val canChangeTcp: Boolean,
    val gpu: GpuLimits?
)

@Composable
fun DeviceSettingsApp(
    onClose: () -> Unit,
    openSakuraUpdates: Boolean = false,
    openWifiMonitor: Boolean = false
) {
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    var showWifiMonitor by rememberSaveable { mutableStateOf(openWifiMonitor) }
    var updatesOpen by rememberSaveable { mutableStateOf(openSakuraUpdates) }
    BackHandler(showDiagnostics) { showDiagnostics = false }
    AxionTheme {
        if (showWifiMonitor) {
            WifiMonitorScreen(onClose = { showWifiMonitor = false })
        } else if (showDiagnostics) {
            DiagnosticsApp(onBack = { showDiagnostics = false })
        } else {
            DeviceSettingsScreen(
                onClose, onDiagnostics = { showDiagnostics = true },
                onSakuraUpdates = { updatesOpen = true },
                onWifiMonitor = { showWifiMonitor = true }
            )
            if (updatesOpen) SakuraUpdatesDialog { updatesOpen = false }
        }
    }
}

@Composable
private fun DeviceSettingsScreen(
    onClose: () -> Unit,
    onDiagnostics: () -> Unit,
    onSakuraUpdates: () -> Unit,
    onWifiMonitor: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var capabilities by remember { mutableStateOf<Capabilities?>(null) }
    var pending by remember { mutableStateOf(false) }

    suspend fun refresh() {
        capabilities = withContext(Dispatchers.IO) {
            Capabilities(
                controls = DeviceControl.entries.mapNotNull { control ->
                    control.read()?.let { control to it }
                }.toMap(),
                protection = ProtectionControl.entries.associateWith { it.read(context) },
                vibration = VibrationControls.read(),
                schedulers = KernelControls.ioSchedulers(),
                tcp = KernelControls.tcpAlgorithm(),
                canChangeTcp = KernelControls.isTcpControlReady(),
                gpu = GpuControls.read(context)
            )
        }
    }

    LaunchedActiveEffect { refresh() }

    fun change(action: suspend () -> Boolean) {
        if (pending) return
        pending = true
        scope.launch {
            try {
                val success = withContext(Dispatchers.IO) { action() }
                if (!success) Toast.makeText(context, R.string.device_apply_error, Toast.LENGTH_SHORT).show()
                refresh()
            } finally {
                pending = false
            }
        }
    }

    val release = remember { Os.uname().release }
    EngineScaffold(
        title = stringResource(R.string.device_dashboard_title),
        onBackClick = onClose
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(DashboardSpacing)
        ) {
            HomeStatusPanels()
            HardwareControls(
                controls = capabilities?.controls.orEmpty(),
                vibration = capabilities?.vibration,
                enabled = !pending,
                onSwitchChange = { control, value -> change { control.write(context, value) } },
                onVibrationChange = { quarters -> change { VibrationControls.write(context, quarters) } }
            )
            capabilities?.gpu?.let { gpu ->
                GpuSection(
                    limits = gpu,
                    enabled = !pending,
                    onModeChange = { mode -> change { GpuControls.applyMode(context, gpu, mode) } },
                    onLimitsChange = { max, min -> change { GpuControls.apply(max, min) } }
                )
            }
            SystemControls(capabilities, release, !pending, onWifiMonitor) { choice, option ->
                change { KernelControls.apply(choice, option) }
            }
            ProtectionControls(capabilities?.protection.orEmpty(), !pending) { control, value ->
                change { control.write(context, value) }
            }
            ToolsMenu(onDiagnostics, onSakuraUpdates)
        }
    }
}

@Composable
private fun WifiMonitorPreference(status: WifiMonitorStatus, onOpen: () -> Unit) {
    ClickablePreference(
        title = stringResource(R.string.device_wifi_monitor),
        summary = if (status.active && status.frequency != null) {
            stringResource(R.string.device_wifi_monitor_details, status.frequency)
        } else {
            stringResource(R.string.device_wifi_monitor_menu_summary)
        },
        icon = Icons.Default.WifiTethering,
        iconTint = MaterialTheme.colorScheme.onSecondaryContainer,
        iconBackgroundColor = MaterialTheme.colorScheme.secondaryContainer,
        onClick = onOpen
    )
}

@Composable
internal fun BackIcon(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.device_back))
    }
}

private data class HomeStatus(
    val cpuMhz: Int?,
    val gpuMhz: Int?,
    val tcp: String?,
    val schedulers: Map<String, String>
)

@Composable
private fun HomeStatusPanels() {
    var status by remember { mutableStateOf<HomeStatus?>(null) }
    var cpuHistory by remember { mutableStateOf<List<Float>>(emptyList()) }
    var gpuHistory by remember { mutableStateOf<List<Float>>(emptyList()) }
    LaunchedActiveEffect {
        while (true) {
            val sample = withContext(Dispatchers.IO) {
                val cpu = CpuCollector.collect(maxAgeMs = 1000).cores
                    .maxOfOrNull { it.frequencyMhz }?.takeIf { it > 0 }
                HomeStatus(
                    cpuMhz = cpu,
                    gpuMhz = GpuCollector.collect().frequencyMhz,
                    tcp = KernelControls.activeTcpAlgorithm(),
                    schedulers = KernelControls.activeIoSchedulers()
                )
            }
            status = sample
            sample.cpuMhz?.let { cpuHistory = (cpuHistory + it.toFloat()).takeLast(20) }
            sample.gpuMhz?.let { gpuHistory = (gpuHistory + it.toFloat()).takeLast(20) }
            delay(2000)
        }
    }

    val sample = status ?: return
    if (sample.cpuMhz != null || sample.gpuMhz != null) {
        StatCard(stringResource(R.string.device_live_clocks)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                sample.cpuMhz?.let { mhz ->
                    LiveClock(
                        stringResource(R.string.device_cpu_peak), mhz, cpuHistory,
                        MaterialTheme.colorScheme.primary, Modifier.weight(1f)
                    )
                }
                sample.gpuMhz?.let { mhz ->
                    LiveClock(
                        stringResource(R.string.tab_gpu), mhz, gpuHistory,
                        MaterialTheme.colorScheme.tertiary, Modifier.weight(1f)
                    )
                }
            }
        }
    }

    if (sample.tcp != null || sample.schedulers.isNotEmpty()) {
        StatCard(stringResource(R.string.device_active_algorithms)) {
            sample.tcp?.let { StatRow(stringResource(R.string.device_tcp_short), it) }
            if (sample.tcp != null && sample.schedulers.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }
            val disksByScheduler = sample.schedulers.entries.groupBy({ it.value }, { it.key })
            disksByScheduler.forEach { (scheduler, disks) ->
                val label = if (disksByScheduler.size == 1) {
                    stringResource(R.string.device_io_short)
                } else {
                    stringResource(R.string.device_io_scheduler, disks.joinToString())
                }
                StatRow(label, scheduler)
            }
        }
    }
}

@Composable
private fun LiveClock(
    label: String,
    mhz: Int,
    history: List<Float>,
    color: Color,
    modifier: Modifier
) {
    Column(modifier = modifier) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.device_clock_mhz, mhz), style = MaterialTheme.typography.titleLarge, color = color)
        SparklineChart(history, modifier = Modifier.padding(top = 8.dp).height(40.dp), color = color)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DeviceSection(title: Int, content: PreferenceGroupScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(DashboardSpacing)) {
        Text(
            text = stringResource(title),
            modifier = Modifier.fillMaxWidth().semantics { heading() },
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = MaterialTheme.colorScheme.primary
        )
        PreferenceGroup(content = content)
    }
}

@Composable
private fun HardwareControls(
    controls: Map<DeviceControl, Int>,
    vibration: VibrationStrength?,
    enabled: Boolean,
    onSwitchChange: (DeviceControl, Int) -> Unit,
    onVibrationChange: (Int) -> Unit
) {
    if (controls.isEmpty() && vibration == null) return
    val iconTint = MaterialTheme.colorScheme.onSecondaryContainer
    val iconBackground = MaterialTheme.colorScheme.secondaryContainer
    DeviceSection(R.string.device_group_hardware) {
        fun addSwitch(control: DeviceControl, title: Int, summary: Int, icon: ImageVector) {
            val value = controls[control] ?: return
            item {
                SwitchPreference(
                    title = stringResource(title),
                    summary = stringResource(summary),
                    checked = value == 1,
                    enabled = enabled,
                    icon = icon,
                    iconTint = iconTint,
                    iconBackgroundColor = iconBackground,
                    onCheckedChange = { onSwitchChange(control, if (it) 1 else 0) }
                )
            }
        }
        addSwitch(
            DeviceControl.EDGE, R.string.device_edge,
            R.string.device_edge_summary, Icons.Default.TouchApp
        )
        addSwitch(
            DeviceControl.GAME, R.string.device_game,
            R.string.device_game_summary, Icons.Default.SportsEsports
        )
        addSwitch(
            DeviceControl.CHARGE, R.string.device_fast_charge,
            R.string.device_fast_charge_summary, Icons.Default.Bolt
        )
        if (vibration != null) {
            item { VibrationSlider(vibration, enabled, onVibrationChange) }
        }
    }
}

@Composable
private fun GpuSection(
    limits: GpuLimits,
    enabled: Boolean,
    onModeChange: (GpuMode) -> Unit,
    onLimitsChange: (max: Int, min: Int) -> Unit
) {
    val clocks = limits.clocks
    val middle = GpuControls.middle(clocks)
    val modes = listOf(
        stringResource(R.string.device_gpu_economy, clocks[middle]),
        stringResource(R.string.device_gpu_normal, clocks.last(), clocks.first()),
        stringResource(R.string.device_gpu_fast, clocks[middle]),
        stringResource(R.string.device_gpu_custom)
    )
    val labels = clocks.map { stringResource(R.string.device_clock_mhz, it) }
    DeviceSection(R.string.device_group_gpu) {
        item {
            ChoiceItem(
                stringResource(R.string.device_gpu_mode),
                KernelChoice("gpu_mode", modes[limits.mode.ordinal], modes),
                enabled, Icons.Default.Speed
            ) { option -> onModeChange(GpuMode.entries[modes.indexOf(option)]) }
        }
        if (limits.mode == GpuMode.CUSTOM) {
            item {
                ChoiceItem(
                    stringResource(R.string.gpu_clock_min),
                    KernelChoice("gpu_min", labels[limits.min], labels.drop(limits.max).asReversed()),
                    enabled, Icons.Default.KeyboardArrowDown
                ) { option -> onLimitsChange(limits.max, labels.indexOf(option)) }
            }
            item {
                ChoiceItem(
                    stringResource(R.string.gpu_clock_max),
                    KernelChoice("gpu_max", labels[limits.max], labels.take(limits.min + 1)),
                    enabled, Icons.Default.KeyboardArrowUp
                ) { option -> onLimitsChange(labels.indexOf(option), limits.min) }
            }
        }
    }
}

@Composable
private fun SystemControls(
    capabilities: Capabilities?,
    release: String,
    enabled: Boolean,
    onWifiMonitor: () -> Unit,
    onChange: (KernelChoice, String) -> Unit
) {
    val monitor = rememberWifiMonitorStatus()
    DeviceSection(R.string.device_group_system) {
        item {
            BasePreference(
                title = stringResource(R.string.device_kernel_version),
                summary = release,
                icon = Icons.Default.Memory
            )
        }
        val schedulers = capabilities?.schedulers.orEmpty()
        if (schedulers.isNotEmpty()) {
            item { SchedulerItem(schedulers, enabled, onChange) }
        }
        capabilities?.tcp?.let { choice ->
            item {
                val title = stringResource(R.string.device_tcp_short)
                if (capabilities.canChangeTcp) {
                    ChoiceItem(title, choice, enabled, icon = Icons.Default.NetworkCheck) { option ->
                        onChange(choice, option)
                    }
                } else {
                    BasePreference(
                        title = title,
                        icon = Icons.Default.NetworkCheck,
                        summary = choice.selected
                    )
                }
            }
        }
        if (monitor.supported) {
            item { WifiMonitorPreference(monitor, onWifiMonitor) }
        }
    }
}

@Composable
private fun ProtectionControls(
    values: Map<ProtectionControl, Int>,
    enabled: Boolean,
    onChange: (ProtectionControl, Int) -> Unit
) {
    if (values.isEmpty()) return
    DeviceSection(R.string.device_group_protection) {
        item {
            ValueItem(
                stringResource(R.string.device_locked_reboot), ProtectionControl.REBOOT, values,
                enabled, Icons.Default.RestartAlt, onChange
            ) { hours ->
                if (hours == 0) stringResource(R.string.device_protection_off)
                else stringResource(R.string.device_locked_reboot_hours, hours)
            }
        }
        item {
            ValueItem(
                stringResource(R.string.device_usb_protection), ProtectionControl.USB, values,
                enabled, Icons.Default.Usb, onChange
            ) { mode ->
                stringResource(
                    when (mode) {
                        1 -> R.string.device_usb_protection_locked
                        2 -> R.string.device_usb_protection_always
                        else -> R.string.device_protection_off
                    }
                )
            }
        }
        item {
            SwitchPreference(
                title = stringResource(R.string.device_clean_links),
                summary = stringResource(R.string.device_clean_links_summary),
                checked = values[ProtectionControl.LINKS] == 1,
                enabled = enabled,
                icon = Icons.Default.Link,
                iconTint = MaterialTheme.colorScheme.onSecondaryContainer,
                iconBackgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                onCheckedChange = { onChange(ProtectionControl.LINKS, if (it) 1 else 0) }
            )
        }
    }
}

@Composable
private fun ValueItem(
    title: String,
    control: ProtectionControl,
    values: Map<ProtectionControl, Int>,
    enabled: Boolean,
    icon: ImageVector,
    onChange: (ProtectionControl, Int) -> Unit,
    label: @Composable (Int) -> String
) {
    val labels = control.values.map { label(it) }
    val selected = labels[control.values.indexOf(values[control] ?: 0)]
    ChoiceItem(title, KernelChoice(control.name, selected, labels), enabled, icon) { option ->
        onChange(control, control.values[labels.indexOf(option)])
    }
}

@Composable
private fun ToolsMenu(onDiagnostics: () -> Unit, onSakuraUpdates: () -> Unit) {
    val iconTint = MaterialTheme.colorScheme.onSecondaryContainer
    val iconBackground = MaterialTheme.colorScheme.secondaryContainer
    DeviceSection(R.string.device_group_tools) {
        item {
            ClickablePreference(
                title = stringResource(R.string.device_sakura),
                summary = stringResource(R.string.device_sakura_menu_summary),
                icon = Icons.Default.SystemUpdate,
                iconTint = iconTint,
                iconBackgroundColor = iconBackground,
                onClick = onSakuraUpdates
            )
        }
        item {
            ClickablePreference(
                title = stringResource(R.string.device_diagnostics),
                summary = stringResource(R.string.device_diagnostics_menu_summary),
                icon = Icons.Default.Analytics,
                iconTint = iconTint,
                iconBackgroundColor = iconBackground,
                onClick = onDiagnostics
            )
        }
    }
}
