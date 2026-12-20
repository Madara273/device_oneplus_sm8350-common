// SPDX-License-Identifier: Apache-2.0

package com.matrixx.diagnostics.data

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.os.SystemProperties
import com.matrixx.diagnostics.service.WifiMonitorService

internal data class WifiMonitorStatus(
    val state: String = "",
    val pending: Boolean = false,
    val transitioning: Boolean = false,
    val frequency: Int? = null,
    val preferredFrequency: Int? = null,
    val rxPackets: Long? = null,
    val rxBytes: Long? = null,
    val dropped: Long? = null,
    val liveScanner: Boolean = false,
    val associatedClients: Boolean = false,
    val scannerState: String = "",
    val hopping: Boolean = false,
    val preferredHopping: Boolean = false,
    val include5Ghz: Boolean = false,
    val has5Ghz: Boolean = false,
    val supports24GhzHopping: Boolean = false,
    val frequencies: List<Int> = emptyList()
) {
    val active get() = state == "active"
    val supported get() = state.isNotEmpty() && state != "unsupported"
    val checked get() = pending || active
    val busy get() = transitioning || state == "starting" || state == "stopping"
    val canHop get() = liveScanner && (include5Ghz || supports24GhzHopping)
}

internal fun wifiChannel(frequency: Int): Int? = when {
    frequency == 2484 -> 14
    frequency == 5935 -> 2
    frequency in 2412..2472 -> (frequency - 2407) / 5
    frequency in 5000..5895 -> (frequency - 5000) / 5
    frequency in 5955..7115 -> (frequency - 5950) / 5
    else -> null
}

internal fun isMonitorFrequency(frequency: Int, include5Ghz: Boolean): Boolean =
    (frequency in 2412..2472 && (frequency - 2412) % 5 == 0) ||
        (include5Ghz && frequency in 5180..5885 && frequency % 5 == 0)

internal object WifiMonitorControls {
    private const val REQUEST = "sys.matrixx.monitor.request"
    private const val STATE = "vendor.matrixx.monitor.state"

    @Volatile var transitioning = false

    fun state(): String = SystemProperties.get(STATE)

    fun snapshot(context: Context): WifiMonitorStatus {
        val state = state()
        val options = options(context)
        val include5Ghz = options.getBoolean("include_5ghz", false)
        val frequencies = (0..7).flatMap { index ->
            SystemProperties.get("vendor.matrixx.monitor.channels$index")
                .split(' ').mapNotNull(String::toIntOrNull)
        }.distinct().filter { isMonitorFrequency(it, include5Ghz = true) }.sorted()
        fun counter(key: String): Long? = if (state == "active") {
            SystemProperties.get("vendor.matrixx.monitor.$key").toLongOrNull()?.takeIf { it >= 0 }
        } else null
        return WifiMonitorStatus(
            state = state,
            pending = hasSession(context),
            transitioning = transitioning,
            frequency = counter("frequency")?.toInt()?.takeIf { it > 0 },
            preferredFrequency = options.getInt("frequency", 0).takeIf { isMonitorFrequency(it, include5Ghz) },
            rxPackets = counter("rx_packets"),
            rxBytes = counter("rx_bytes"),
            dropped = counter("rx_dropped"),
            liveScanner = SystemProperties.get("vendor.matrixx.monitor.scanner_backend") == "airodump-ng",
            associatedClients = SystemProperties.get("vendor.matrixx.monitor.associated_clients") == "1",
            scannerState = SystemProperties.get("vendor.matrixx.monitor.scanner"),
            hopping = state == "active" && SystemProperties.get("vendor.matrixx.monitor.hopping") == "1",
            preferredHopping = options.getBoolean("hopping", false),
            include5Ghz = include5Ghz,
            has5Ghz = frequencies.any { it >= 5000 },
            supports24GhzHopping = SystemProperties.get("vendor.matrixx.monitor.hopping_24ghz") == "1",
            frequencies = frequencies.filter { isMonitorFrequency(it, include5Ghz) }
        )
    }

    fun request(frequency: Int?, hopping: Boolean = false, include5Ghz: Boolean = false,
                connectedBssid: String? = null) {
        val tuning = when {
            frequency == null -> "off"
            !hopping -> frequency.toString()
            include5Ghz -> "hop:$frequency"
            else -> "hop24:$frequency"
        }
        val request = if (frequency != null && connectedBssid != null) "$tuning@$connectedBssid" else tuning
        SystemProperties.set(REQUEST, request)
    }

    fun heartbeat() = SystemProperties.set("sys.matrixx.monitor.heartbeat", SystemClock.elapsedRealtime().toString())

    fun preferences(context: Context) =
        context.getSharedPreferences("wifi_monitor_session", Context.MODE_PRIVATE)

    fun hasSession(context: Context): Boolean = preferences(context).getBoolean("restore_pending", false)

    private fun options(context: Context) = context.getSharedPreferences("wifi_monitor_options", Context.MODE_PRIVATE)

    fun setPreferredFrequency(context: Context, frequency: Int?): Boolean {
        val status = snapshot(context)
        if (status.busy || (frequency != null && frequency !in status.frequencies)) return false
        if (status.active && frequency != null) {
            context.startService(Intent(context, WifiMonitorService::class.java)
                .setAction(WifiMonitorService.ACTION_CHANGE_CHANNEL)
                .putExtra(WifiMonitorService.EXTRA_FREQUENCY, frequency))
            return true
        }
        if (status.state != "off" || status.pending) return false
        savePreferredFrequency(context, frequency)
        if (frequency != null) saveHopping(context, false)
        return true
    }

    fun savePreferredFrequency(context: Context, frequency: Int?) {
        options(context).edit().putInt("frequency", frequency ?: 0).apply()
    }

    fun saveHopping(context: Context, enabled: Boolean) {
        options(context).edit().putBoolean("hopping", enabled).apply()
    }

    fun setHopping(context: Context, enabled: Boolean): Boolean {
        val status = snapshot(context)
        if (status.busy || !status.canHop) return false
        if (status.active) {
            context.startService(Intent(context, WifiMonitorService::class.java)
                .setAction(WifiMonitorService.ACTION_CHANGE_MODE)
                .putExtra(WifiMonitorService.EXTRA_HOPPING, enabled))
            return true
        }
        if (status.state != "off" || status.pending) return false
        saveHopping(context, enabled)
        return true
    }

    fun save5Ghz(context: Context, enabled: Boolean) {
        options(context).edit().putBoolean("include_5ghz", enabled).apply()
    }

    fun set5Ghz(context: Context, enabled: Boolean): Boolean {
        val status = snapshot(context)
        if (status.busy || (enabled && !status.has5Ghz)) return false
        if (status.active) {
            context.startService(Intent(context, WifiMonitorService::class.java)
                .setAction(WifiMonitorService.ACTION_CHANGE_BAND)
                .putExtra(WifiMonitorService.EXTRA_INCLUDE_5GHZ, enabled))
            return true
        }
        if (status.state != "off" || status.pending) return false
        save5Ghz(context, enabled)
        return true
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.startForegroundService(Intent(context, WifiMonitorService::class.java).apply {
            action = if (enabled) WifiMonitorService.ACTION_START else WifiMonitorService.ACTION_STOP
        })
    }

    fun scanDuringSession(context: Context) {
        context.startService(Intent(context, WifiMonitorService::class.java)
            .setAction(WifiMonitorService.ACTION_SCAN))
    }
}
