// SPDX-License-Identifier: Apache-2.0

package com.matrixx.diagnostics.ui

import android.os.SystemClock
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.text.format.DateUtils
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.axion.compose.preferences.ClickablePreference
import com.android.axion.compose.preferences.PreferenceGroup
import com.android.axion.compose.preferences.SwitchPreference
import com.matrixx.diagnostics.R
import com.matrixx.diagnostics.data.WifiMonitorControls
import com.matrixx.diagnostics.data.WifiMonitorStatus
import com.matrixx.diagnostics.data.WifiNetwork
import com.matrixx.diagnostics.data.WifiNetworkScan
import com.matrixx.diagnostics.data.WifiNetworkScanner
import com.matrixx.diagnostics.data.wifiChannel
import com.matrixx.diagnostics.data.wifiStandardName
import com.matrixx.diagnostics.ui.components.EngineScaffold
import com.matrixx.diagnostics.ui.components.SparklineChart
import com.matrixx.diagnostics.ui.components.StatCard
import com.matrixx.diagnostics.ui.components.StatRow
import com.matrixx.diagnostics.util.LaunchedActiveEffect
import java.text.NumberFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun rememberWifiMonitorStatus(): WifiMonitorStatus {
    val context = LocalContext.current
    var status by remember { mutableStateOf(WifiMonitorStatus()) }
    LaunchedActiveEffect {
        while (true) {
            status = withContext(Dispatchers.IO) { WifiMonitorControls.snapshot(context) }
            withContext(Dispatchers.IO) {
                if (status.active && status.liveScanner) {
                    WifiNetworkScanner.readMonitor(status)
                } else if (!status.checked && !status.busy) {
                    WifiNetworkScanner.clearMonitor()
                }
            }
            if (status.pending && !status.busy && status.state in setOf("off", "error", "unsupported")) {
                runCatching { WifiMonitorControls.setEnabled(context, false) }
            }
            delay(if (status.hopping) 500 else 1000)
        }
    }
    return status
}

@Composable
internal fun WifiMonitorScreen(onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val status = rememberWifiMonitorStatus()
    val scan by WifiNetworkScanner.state.collectAsState()
    val scope = rememberCoroutineScope()
    val showLiveNetworks = status.active && status.liveScanner
    val refreshNetworks: () -> Unit = {
        if (status.active) {
            runCatching { WifiMonitorControls.scanDuringSession(context) }.onFailure {
                Toast.makeText(context, R.string.device_apply_error, Toast.LENGTH_SHORT).show()
            }
        } else {
            scope.launch { WifiNetworkScanner.refresh(context) }
        }
    }
    val latestStatus by rememberUpdatedState(status)
    val numberFormat = remember { NumberFormat.getIntegerInstance() }
    val rateFormat = remember { NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 } }
    var wifiEnabled by remember { mutableStateOf(false) }
    var preferredFrequency by remember(status.preferredFrequency) { mutableStateOf(status.preferredFrequency) }
    var preferredHopping by remember(status.preferredHopping) { mutableStateOf(status.preferredHopping) }
    var include5Ghz by remember(status.include5Ghz) { mutableStateOf(status.include5Ghz) }
    var packetHistory by remember { mutableStateOf<List<Float>>(emptyList()) }
    var packetsPerSecond by remember { mutableStateOf<Float?>(null) }
    LaunchedActiveEffect {
        var previousPackets: Long? = null
        var previousFrequency: Int? = null
        var previousHopping = false
        var previousTime = 0L
        while (true) {
            val enabled = withContext(Dispatchers.IO) { WifiNetworkScanner.isWifiEnabled(context) }
            if (enabled && !wifiEnabled && !latestStatus.checked && !latestStatus.busy) {
                withContext(Dispatchers.IO) { runCatching { WifiNetworkScanner.readCached(context) } }
            }
            wifiEnabled = enabled
            val sample = latestStatus
            val now = SystemClock.elapsedRealtime()
            val packets = sample.rxPackets.takeIf { !sample.busy }
            val previous = previousPackets
            if (sample.active && (sample.frequency == previousFrequency || sample.hopping && previousHopping) &&
                packets != null && previous != null && packets >= previous) {
                val rate = (packets - previous) * 1000f / (now - previousTime).coerceAtLeast(1)
                packetsPerSecond = rate
                packetHistory = (packetHistory + rate).takeLast(40)
            } else {
                packetHistory = emptyList()
                packetsPerSecond = null
            }
            previousPackets = packets
            previousFrequency = sample.frequency
            previousHopping = sample.hopping
            previousTime = now
            delay(1000)
        }
    }
    val stateLabel = when {
        status.state == "error" -> R.string.device_wifi_monitor_restore_error
        status.state == "stopping" -> R.string.device_wifi_monitor_stopping
        status.busy -> R.string.device_wifi_monitor_preparing
        status.active -> R.string.device_wifi_monitor_enabled
        else -> R.string.device_wifi_monitor_disabled
    }
    EngineScaffold(
        title = stringResource(R.string.device_wifi_monitor),
        onBackClick = onClose
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.primaryContainer) {
                Row(
                    Modifier.fillMaxWidth().padding(24.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.WifiTethering, null, Modifier.size(48.dp),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(stateLabel), style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer)
                        if (status.active) Text("wlan0", style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
            }
            PreferenceGroup {
                item {
                    SwitchPreference(
                        title = stringResource(R.string.device_wifi_monitor),
                        summary = stringResource(R.string.device_wifi_monitor_summary),
                        icon = Icons.Rounded.Radar,
                        checked = status.checked,
                        enabled = status.supported && !status.busy && !scan.scanning,
                        onCheckedChange = {
                            runCatching { WifiMonitorControls.setEnabled(context, it) }.onFailure {
                                Toast.makeText(context, R.string.device_apply_error, Toast.LENGTH_LONG).show()
                            }
                        }
                    )
                }
                if (status.has5Ghz || status.include5Ghz) {
                    item {
                        SwitchPreference(
                            title = stringResource(R.string.device_wifi_monitor_5ghz),
                            summary = stringResource(R.string.device_wifi_monitor_5ghz_summary),
                            checked = if (status.active) status.include5Ghz else include5Ghz,
                            icon = Icons.Default.Wifi,
                            enabled = status.supported && !status.busy,
                            onCheckedChange = { enabled ->
                                val accepted = runCatching {
                                    WifiMonitorControls.set5Ghz(context, enabled)
                                }.getOrDefault(false)
                                if (accepted && !status.active) include5Ghz = enabled
                                if (!accepted) Toast.makeText(context, R.string.device_apply_error, Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                }
                if (status.liveScanner) {
                    item {
                        SwitchPreference(
                            title = stringResource(R.string.device_wifi_monitor_hopping),
                            summary = stringResource(if (status.canHop) R.string.device_wifi_monitor_hopping_summary
                                else R.string.device_wifi_monitor_24ghz_hopping_pending),
                            icon = Icons.Rounded.SwapVert,
                            checked = status.canHop && (if (status.active) status.hopping else preferredHopping),
                            enabled = status.canHop && status.supported && !status.busy,
                            onCheckedChange = { enabled ->
                                val accepted = runCatching {
                                    WifiMonitorControls.setHopping(context, enabled)
                                }.getOrDefault(false)
                                if (accepted && !status.active) preferredHopping = enabled
                                if (!accepted) Toast.makeText(context, R.string.device_apply_error, Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                }
                item {
                    ChannelPicker(status, preferredFrequency) { frequency ->
                        val accepted = runCatching {
                            WifiMonitorControls.setPreferredFrequency(context, frequency)
                        }.getOrDefault(false)
                        if (accepted && !status.active) {
                            preferredFrequency = frequency
                            if (frequency != null) preferredHopping = false
                        } else if (!accepted) {
                            Toast.makeText(context, R.string.device_apply_error, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            if (status.active) {
                StatCard(stringResource(R.string.device_wifi_monitor_traffic)) {
                    Text(
                        packetsPerSecond?.let { stringResource(R.string.device_wifi_monitor_packet_rate, rateFormat.format(it)) } ?: "—",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    status.frequency?.let { frequency ->
                        val mhz = stringResource(R.string.device_clock_mhz, frequency)
                        val radioLabel = wifiChannel(frequency)?.let { channel ->
                            stringResource(R.string.device_wifi_network_channel, channel, mhz)
                        } ?: mhz
                        Surface(
                            modifier = Modifier.padding(top = 8.dp),
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Sensors, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(radioLabel, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    SparklineChart(
                        values = packetHistory,
                        modifier = Modifier.fillMaxWidth().height(64.dp).padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (status.rxPackets == 0L) {
                        Text(stringResource(R.string.device_wifi_monitor_no_packets),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (showLiveNetworks) {
                        val scannerFailed = status.scannerState in setOf("error", "unavailable")
                        val liveScan = if (scan.live) scan else WifiNetworkScan(
                            live = true, scanning = !scannerFailed, failed = scannerFailed
                        )
                        NearbyNetworks(liveScan, wifiEnabled, status, embedded = true, onRefresh = refreshNetworks)
                        if (status.associatedClients && liveScan.updatedElapsed != 0L) {
                            ConnectedNetworkClients(liveScan)
                        }
                    }
                    StatRow(stringResource(R.string.device_wifi_monitor_packets),
                        status.rxPackets?.let(numberFormat::format) ?: "—")
                    StatRow(stringResource(R.string.device_wifi_monitor_received),
                        status.rxBytes?.let { Formatter.formatShortFileSize(context, it) } ?: "—")
                    StatRow(stringResource(R.string.device_wifi_monitor_dropped),
                        status.dropped?.let(numberFormat::format) ?: "—")
                }
            }
            if (!showLiveNetworks) {
                NearbyNetworks(scan, wifiEnabled, status, onRefresh = refreshNetworks)
            }
        }
    }
}

@Composable
private fun ChannelPicker(
    status: WifiMonitorStatus,
    preferredFrequency: Int?,
    onSelect: (Int?) -> Unit
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val canOpen = !status.busy && status.frequencies.isNotEmpty()
    val canSelect = canOpen && (status.active || status.state == "off" && !status.pending)
    val selectedFrequency = if (status.active) status.frequency
        else preferredFrequency?.takeIf { it in status.frequencies }
    val selectedChannel = selectedFrequency?.let(::wifiChannel)
    val summary = when {
        status.frequencies.isEmpty() -> stringResource(R.string.device_wifi_monitor_channels_pending)
        selectedFrequency == null || selectedChannel == null -> stringResource(R.string.device_wifi_monitor_automatic)
        else -> stringResource(R.string.device_wifi_network_channel, selectedChannel,
            stringResource(R.string.device_clock_mhz, selectedFrequency))
    }
    ClickablePreference(
        title = stringResource(R.string.device_wifi_monitor_fixed_channel),
        summary = summary,
        icon = Icons.Default.WifiTethering,
        enabled = canOpen,
        onClick = { open = true }
    )
    if (!open || !canOpen) return
    PickerDialog(
        title = stringResource(R.string.device_wifi_monitor_channels),
        icon = Icons.Default.WifiTethering,
        onDismiss = { open = false }
    ) {
        LazyColumn(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(listOf(null) + status.frequencies, key = { it ?: 0 }) { frequency ->
                val selected = frequency == selectedFrequency && (frequency != null || !status.active)
                val channel = frequency?.let(::wifiChannel)
                PickerRow(
                    title = channel?.let { stringResource(R.string.device_wifi_monitor_channel_number, it) }
                        ?: stringResource(R.string.device_wifi_monitor_automatic),
                    summary = frequency?.let { stringResource(R.string.device_clock_mhz, it) },
                    selected = selected,
                    trailingIcon = if (selected) Icons.Rounded.Check else null,
                    modifier = Modifier.selectable(selected,
                        enabled = canSelect && (frequency != null || !status.active),
                        role = Role.RadioButton, onClick = {
                        open = false
                        onSelect(frequency)
                    })
                )
            }
        }
    }
}

@Composable
private fun NearbyNetworks(
    scan: WifiNetworkScan,
    wifiEnabled: Boolean,
    monitor: WifiMonitorStatus,
    embedded: Boolean = false,
    onRefresh: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var selectedNetwork by remember { mutableStateOf<WifiNetwork?>(null) }
    val content: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (scan.live && monitor.active) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    val badgeColor = if (scan.failed) colors.errorContainer else colors.primaryContainer
                    val badgeContent = if (scan.failed) colors.onErrorContainer else colors.onPrimaryContainer
                    Surface(shape = MaterialTheme.shapes.large, color = badgeColor) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Sensors, null, Modifier.size(18.dp), tint = badgeContent)
                            val label = when {
                                scan.failed -> R.string.device_wifi_network_stopped
                                scan.scanning -> R.string.device_wifi_network_scanning
                                else -> R.string.device_wifi_network_live
                            }
                            Text(stringResource(label),
                                style = MaterialTheme.typography.labelLarge, color = badgeContent)
                        }
                    }
                    Text(stringResource(R.string.device_wifi_network_count, scan.networks.size),
                        style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
            } else FilledTonalButton(
                onClick = onRefresh,
                enabled = !monitor.busy && !scan.scanning &&
                    (monitor.active || wifiEnabled && !monitor.checked)
            ) {
                if (scan.scanning) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                }
                Text(
                    stringResource(if (scan.scanning) R.string.device_wifi_network_scanning
                        else R.string.device_wifi_network_refresh),
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
            val message = when {
                scan.live && scan.failed -> R.string.device_wifi_network_live_error
                scan.live && scan.scanning -> null
                scan.live && scan.networks.isEmpty() -> R.string.device_wifi_network_empty
                scan.live -> R.string.device_wifi_network_live_summary
                scan.failed -> R.string.device_wifi_network_scan_failed
                monitor.active -> R.string.device_wifi_network_monitor_active
                monitor.busy -> null
                !wifiEnabled -> R.string.device_wifi_network_wifi_off
                scan.scanning -> null
                scan.updatedElapsed == 0L -> R.string.device_wifi_network_no_scan
                scan.networks.isEmpty() -> R.string.device_wifi_network_empty
                else -> null
            }
            message?.let {
                Text(stringResource(it), style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant)
            }
            if (!scan.live && scan.updatedElapsed > 0 && scan.networks.isNotEmpty()) {
                val age = (SystemClock.elapsedRealtime() - scan.updatedElapsed).coerceAtLeast(0)
                val now = System.currentTimeMillis()
                val whenScanned = DateUtils.getRelativeTimeSpanString(now - age, now, DateUtils.MINUTE_IN_MILLIS)
                Text(stringResource(R.string.device_wifi_network_last_scan, whenScanned),
                    style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
            scan.networks.forEach { network ->
                HorizontalDivider(color = colors.outlineVariant)
                Surface(
                    onClick = { selectedNetwork = network },
                    shape = MaterialTheme.shapes.medium,
                    color = colors.surfaceContainer
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SignalBars(network.signalDbm, Modifier.size(30.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(network.name.ifBlank { stringResource(R.string.device_wifi_network_hidden) },
                                    style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val frequency = stringResource(R.string.device_clock_mhz, network.frequency)
                                val description = wifiChannel(network.frequency)?.let {
                                    stringResource(R.string.device_wifi_network_channel, it, frequency)
                                } ?: frequency
                                Text(description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                network.beacons?.let {
                                    Text(stringResource(R.string.device_wifi_network_beacons_count, it),
                                        style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                                }
                            }
                            Surface(shape = MaterialTheme.shapes.medium, color = colors.secondaryContainer) {
                                Text(network.signalDbm?.let { stringResource(R.string.device_wifi_network_signal, it) } ?: "—",
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    style = MaterialTheme.typography.labelLarge, color = colors.onSecondaryContainer)
                            }
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null,
                                tint = colors.onSurfaceVariant)
                        }
                        if (network.bssid.isNotEmpty()) {
                            Text(
                                stringResource(R.string.device_wifi_network_bssid_line, network.bssid),
                                modifier = Modifier.padding(start = 42.dp),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = colors.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
    val title = stringResource(R.string.device_wifi_networks)
    if (embedded) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            HorizontalDivider(color = colors.outlineVariant)
            Text(title, style = MaterialTheme.typography.titleSmall, color = colors.primary)
            content()
            HorizontalDivider(color = colors.outlineVariant)
        }
    } else {
        StatCard(title, Modifier.animateContentSize(), content = content)
    }
    selectedNetwork?.let { selected ->
        val current = scan.networks.firstOrNull { it.bssid == selected.bssid && it.frequency == selected.frequency }
            ?: selected
        NetworkDetails(current) { selectedNetwork = null }
    }
}

@Composable
private fun ConnectedNetworkClients(scan: WifiNetworkScan) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(stringResource(R.string.device_wifi_connected_clients),
            style = MaterialTheme.typography.titleSmall, color = colors.primary)
        val bssid = scan.connectedBssid
        if (bssid == null) {
            Text(stringResource(R.string.device_wifi_connected_clients_join),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        } else {
            val summary = scan.networks.firstOrNull { it.bssid == bssid }?.name?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.device_wifi_network_bssid_line, bssid)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            if (scan.clients.isEmpty()) {
                Text(stringResource(R.string.device_wifi_connected_clients_empty),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            scan.clients.forEach { address ->
                Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceContainer) {
                    Text(address, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
    }
}

@Composable
private fun SignalBars(signal: Int?, modifier: Modifier = Modifier) {
    val active = MaterialTheme.colorScheme.primary
    val inactive = MaterialTheme.colorScheme.outlineVariant
    val strength = when {
        signal == null -> 0
        signal >= -55 -> 4
        signal >= -67 -> 3
        signal >= -80 -> 2
        else -> 1
    }
    Canvas(modifier) {
        val gap = 3.dp.toPx()
        val width = (size.width - gap * 3) / 4
        repeat(4) { index ->
            val height = size.height * (index + 1) / 4
            drawRoundRect(if (index < strength) active else inactive,
                topLeft = Offset(index * (width + gap), size.height - height),
                size = Size(width, height), cornerRadius = CornerRadius(2.dp.toPx()))
        }
    }
}

@Composable
private fun NetworkDetails(network: WifiNetwork, onClose: () -> Unit) {
    val security = network.securityTypes.mapNotNull { type ->
        when (type) {
            WifiInfo.SECURITY_TYPE_OPEN -> stringResource(R.string.device_wifi_network_open)
            WifiInfo.SECURITY_TYPE_WEP -> "WEP"
            WifiInfo.SECURITY_TYPE_PSK -> "WPA/WPA2"
            WifiInfo.SECURITY_TYPE_EAP -> "WPA/WPA2 Enterprise"
            WifiInfo.SECURITY_TYPE_SAE -> "WPA3"
            WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE -> "WPA3 Enterprise"
            WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT -> "WPA3 Enterprise (192-bit)"
            WifiInfo.SECURITY_TYPE_OWE -> "OWE"
            WifiInfo.SECURITY_TYPE_WAPI_PSK, WifiInfo.SECURITY_TYPE_WAPI_CERT -> "WAPI"
            WifiInfo.SECURITY_TYPE_PASSPOINT_R1_R2, WifiInfo.SECURITY_TYPE_PASSPOINT_R3 -> "Passpoint"
            WifiInfo.SECURITY_TYPE_DPP -> "DPP"
            else -> null
        }
    }.distinct()
    val width = when (network.width) {
        ScanResult.CHANNEL_WIDTH_20MHZ -> 20
        ScanResult.CHANNEL_WIDTH_40MHZ -> 40
        ScanResult.CHANNEL_WIDTH_80MHZ -> 80
        ScanResult.CHANNEL_WIDTH_160MHZ -> 160
        ScanResult.CHANNEL_WIDTH_320MHZ -> 320
        else -> null
    }
    PickerDialog(
        title = stringResource(R.string.device_wifi_network_details),
        icon = Icons.Default.WifiTethering,
        onDismiss = onClose
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(stringResource(R.string.device_wifi_network_ssid),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(network.name.ifBlank { stringResource(R.string.device_wifi_network_hidden) },
                style = MaterialTheme.typography.titleMedium)
            if (network.bssid.isNotEmpty()) {
                StatRow(stringResource(R.string.device_wifi_network_bssid), network.bssid)
            }
            wifiChannel(network.frequency)?.let {
                StatRow(stringResource(R.string.device_wifi_monitor_channel), it.toString())
            }
            StatRow(stringResource(R.string.device_wifi_monitor_frequency),
                stringResource(R.string.device_clock_mhz, network.frequency))
            StatRow(stringResource(R.string.device_wifi_network_signal_title),
                network.signalDbm?.let { stringResource(R.string.device_wifi_network_signal, it) } ?: "—")
            network.beacons?.let {
                StatRow(stringResource(R.string.device_wifi_network_beacons), NumberFormat.getIntegerInstance().format(it))
            }
            network.lastSeenElapsed?.let { elapsed ->
                val now = System.currentTimeMillis()
                val age = (SystemClock.elapsedRealtime() - elapsed).coerceAtLeast(0)
                StatRow(stringResource(R.string.device_wifi_network_last_seen),
                    DateUtils.getRelativeTimeSpanString(now - age, now, DateUtils.SECOND_IN_MILLIS).toString())
            }
            if (width != null) {
                StatRow(stringResource(R.string.device_wifi_network_width),
                    stringResource(R.string.device_clock_mhz, width))
            } else if (network.width == ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ) {
                StatRow(stringResource(R.string.device_wifi_network_width),
                    stringResource(R.string.device_wifi_network_width_split))
            }
            wifiStandardName(network.standard)?.let {
                StatRow(stringResource(R.string.device_wifi_network_standard), it)
            }
            if (security.isNotEmpty()) {
                StatRow(stringResource(R.string.device_wifi_network_security), security.joinToString(" / "))
            }
        }
    }
}
