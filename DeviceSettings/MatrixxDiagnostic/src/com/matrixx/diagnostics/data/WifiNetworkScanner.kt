// SPDX-License-Identifier: Apache-2.0

package com.matrixx.diagnostics.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.net.wifi.WifiInfo
import android.os.SystemClock
import android.os.SystemProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class WifiNetwork(
    val name: String,
    val frequency: Int,
    val signalDbm: Int?,
    val standard: Int,
    val width: Int,
    val securityTypes: List<Int>,
    val bssid: String = "",
    val beacons: Long? = null,
    val lastSeenElapsed: Long? = null
)

internal data class WifiNetworkScan(
    val networks: List<WifiNetwork> = emptyList(),
    val updatedElapsed: Long = 0,
    val scanning: Boolean = false,
    val failed: Boolean = false,
    val live: Boolean = false,
    val connectedBssid: String? = null,
    val clients: List<String> = emptyList()
)

internal object WifiNetworkScanner {
    private val macHex = Regex("[0-9A-F]{12}")
    private val mutableState = MutableStateFlow(WifiNetworkScan())
    private val scanLock = Mutex()
    val state = mutableState.asStateFlow()

    fun isWifiEnabled(context: Context): Boolean =
        context.getSystemService(WifiManager::class.java).isWifiEnabled

    @Suppress("DEPRECATION")
    fun readCached(context: Context, fresh: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        val results = context.getSystemService(WifiManager::class.java).scanResults
            .filter { it.timestamp / 1000 in (now - 60_000).coerceAtLeast(0)..now }
        val networks = results.map { result ->
            WifiNetwork(
                name = result.SSID.takeUnless { it == WifiManager.UNKNOWN_SSID }.orEmpty(),
                frequency = result.frequency,
                signalDbm = result.level,
                standard = result.wifiStandard,
                width = result.channelWidth,
                securityTypes = result.securityTypes.toList(),
                bssid = result.BSSID.orEmpty(),
                lastSeenElapsed = result.timestamp / 1000
            )
        }.groupBy { it.name to it.frequency }
            .values.map { entries -> entries.maxBy { it.signalDbm ?: Int.MIN_VALUE } }
            .sortedWith(compareByDescending<WifiNetwork> { it.signalDbm ?: Int.MIN_VALUE }.thenBy { it.name })
            .take(64)
        val observed = if (fresh) now else results.maxOfOrNull { it.timestamp / 1000 } ?: 0
        if (observed > 0) {
            mutableState.update { it.copy(networks = networks, updatedElapsed = observed) }
        }
    }

    fun clearMonitor() {
        if (mutableState.value.live) mutableState.value = WifiNetworkScan()
    }

    /** Metadata published by the vendor scanner. The app never opens a raw socket. */
    fun readMonitor(status: WifiMonitorStatus) {
        if (!status.active || !status.liveScanner) return
        fun property(key: String) = SystemProperties.get("vendor.matrixx.monitor.$key")
        val generation = property("scan_generation").toLongOrNull() ?: return
        if (generation % 2 != 0L) return
        val elapsed = property("scan_elapsed").toLongOrNull() ?: 0L
        val now = SystemClock.elapsedRealtime()
        if (elapsed <= 0L || elapsed > now || now - elapsed > 5000L) {
            mutableState.value = WifiNetworkScan(live = true,
                scanning = status.scannerState == "starting",
                failed = status.scannerState in setOf("error", "unavailable"))
            return
        }
        val count = property("network_count").toIntOrNull()?.coerceIn(0, 64) ?: 0
        val networks = (0 until count).mapNotNull { index ->
            val fields = property("network$index").split(' ')
            if (fields.size != 8 || fields[0].length != 12) return@mapNotNull null
            val channel = fields[1].toIntOrNull() ?: return@mapNotNull null
            val frequency = when (channel) {
                in 1..13 -> 2407 + channel * 5
                14 -> 2484
                in 36..177 -> 5000 + channel * 5
                else -> return@mapNotNull null
            }
            if (!isMonitorFrequency(frequency, status.include5Ghz)) return@mapNotNull null
            val security = fields[4].toIntOrNull() ?: return@mapNotNull null
            val types = buildList {
                if (security and 0x0001 != 0) add(WifiInfo.SECURITY_TYPE_OPEN)
                if (security and 0x0002 != 0) add(WifiInfo.SECURITY_TYPE_WEP)
                if (security and 0x0400 != 0 && security and 0x000c != 0) add(WifiInfo.SECURITY_TYPE_PSK)
                if (security and 0x0800 != 0) add(WifiInfo.SECURITY_TYPE_EAP)
                if (security and 0x20000 != 0) add(WifiInfo.SECURITY_TYPE_SAE)
                if (security and 0x40000 != 0) add(WifiInfo.SECURITY_TYPE_OWE)
            }
            val width = when (fields[5].toIntOrNull()) {
                4 -> ScanResult.CHANNEL_WIDTH_20MHZ
                8 -> ScanResult.CHANNEL_WIDTH_40MHZ
                9 -> ScanResult.CHANNEL_WIDTH_80MHZ
                10 -> ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ
                11 -> ScanResult.CHANNEL_WIDTH_160MHZ
                else -> -1
            }
            val hex = property("ssid$index")
            if (hex.length > 64 || hex.length % 2 != 0) return@mapNotNull null
            val bytes = hex.chunked(2).map { it.toIntOrNull(16)?.toByte() ?: return@mapNotNull null }.toByteArray()
            val name = if (bytes.all { it == 0.toByte() }) "" else
                bytes.toString(Charsets.UTF_8).map { if (it.isISOControl()) '\uFFFD' else it }.joinToString("")
            val age = fields[7].toLongOrNull()?.takeIf { it in 0..60 } ?: return@mapNotNull null
            WifiNetwork(
                name = name,
                frequency = frequency,
                signalDbm = fields[2].toIntOrNull()?.takeIf { it in -127..-2 },
                standard = fields[6].toIntOrNull() ?: ScanResult.WIFI_STANDARD_UNKNOWN,
                width = width,
                securityTypes = types,
                bssid = fields[0].chunked(2).joinToString(":"),
                beacons = fields[3].toLongOrNull()?.takeIf { it >= 0 },
                lastSeenElapsed = elapsed - age * 1000
            )
        }
        val connectedBssid = if (status.associatedClients) {
            property("client_bssid").takeIf(macHex::matches)?.chunked(2)?.joinToString(":")
        } else null
        val clients = if (connectedBssid != null) {
            (0..5).flatMap { property("clients$it").split(' ') }
                .filter(macHex::matches).distinct().sorted().take(32)
                .map { it.chunked(2).joinToString(":") }
        } else emptyList()
        if (generation != property("scan_generation").toLongOrNull()) return
        mutableState.value = WifiNetworkScan(networks = networks,
            updatedElapsed = elapsed, live = true, failed = status.scannerState == "error",
            connectedBssid = connectedBssid, clients = clients)
    }

    @Suppress("DEPRECATION")
    suspend fun refresh(context: Context) = withContext(Dispatchers.IO) {
        if (!isWifiEnabled(context) || !scanLock.tryLock()) return@withContext
        mutableState.update { it.copy(scanning = true, failed = false) }
        try {
            var updated = scanOnce(context)
            if (!updated && isWifiEnabled(context)) {
                // The driver can still be busy with its initial scan after turning Wi-Fi on.
                delay(1500)
                updated = scanOnce(context)
            }
            if (updated) readCached(context, fresh = true)
            mutableState.update { it.copy(failed = !updated) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: RuntimeException) {
            mutableState.update { it.copy(failed = true) }
        } finally {
            mutableState.update { it.copy(scanning = false) }
            scanLock.unlock()
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun scanOnce(context: Context): Boolean = withTimeoutOrNull(15_000) {
        callbackFlow {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    trySend(intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false))
                }
            }
            context.registerReceiver(receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
                Context.RECEIVER_NOT_EXPORTED)
            try {
                if (!context.getSystemService(WifiManager::class.java).startScan()) trySend(false)
            } catch (error: RuntimeException) {
                close(error)
            }
            awaitClose { context.unregisterReceiver(receiver) }
        }.first()
    } ?: false
}

internal fun wifiStandardName(standard: Int): String? = when (standard) {
    ScanResult.WIFI_STANDARD_11N -> "Wi-Fi 4 (802.11n)"
    ScanResult.WIFI_STANDARD_11AC -> "Wi-Fi 5 (802.11ac)"
    ScanResult.WIFI_STANDARD_11AX -> "Wi-Fi 6 (802.11ax)"
    ScanResult.WIFI_STANDARD_11AD -> "802.11ad"
    ScanResult.WIFI_STANDARD_11BE -> "Wi-Fi 7 (802.11be)"
    else -> null
}
