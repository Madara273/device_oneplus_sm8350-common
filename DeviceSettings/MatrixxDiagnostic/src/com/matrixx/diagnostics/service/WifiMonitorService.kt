// SPDX-License-Identifier: Apache-2.0

package com.matrixx.diagnostics.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.IBinder
import android.provider.Settings
import android.widget.Toast
import com.matrixx.diagnostics.DiagnosticsActivity
import com.matrixx.diagnostics.R
import com.matrixx.diagnostics.data.WifiMonitorControls
import com.matrixx.diagnostics.data.WifiMonitorStatus
import com.matrixx.diagnostics.data.WifiNetworkScanner
import com.matrixx.diagnostics.data.isMonitorFrequency
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

class WifiMonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val wifi by lazy { getSystemService(WifiManager::class.java) }
    private val preferences by lazy { WifiMonitorControls.preferences(this) }
    private var session: Job? = null
    private var stopping = false
    private var scanRequested = false
    private var connectedBssid: String? = null
    private data class Tuning(val frequency: Int, val hopping: Boolean, val include5Ghz: Boolean)

    private var requestedTuning: Tuning? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.device_wifi_monitor), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null && intent.action in setOf(ACTION_SCAN, ACTION_CHANGE_CHANNEL, ACTION_CHANGE_MODE, ACTION_CHANGE_BAND)) {
            if (session?.isActive != true) {
                stopSelf(startId)
                return START_NOT_STICKY
            }
            if (!stopping && !WifiMonitorControls.transitioning && WifiMonitorControls.state() == "active") {
                val status = WifiMonitorControls.snapshot(this)
                when (intent.action) {
                    ACTION_SCAN -> scanRequested = true
                    ACTION_CHANGE_MODE -> status.frequency?.takeIf { status.canHop }?.let { frequency ->
                        requestedTuning = Tuning(frequency,
                            intent.getBooleanExtra(EXTRA_HOPPING, false), status.include5Ghz)
                    }
                    ACTION_CHANGE_CHANNEL -> {
                        val frequency = intent.getIntExtra(EXTRA_FREQUENCY, 0)
                        if (frequency in status.frequencies && (frequency != status.frequency || status.hopping)) {
                            requestedTuning = Tuning(frequency, false, status.include5Ghz)
                        }
                    }
                    ACTION_CHANGE_BAND -> {
                        val include5Ghz = intent.getBooleanExtra(EXTRA_INCLUDE_5GHZ, false)
                        if (include5Ghz != status.include5Ghz && (!include5Ghz || status.has5Ghz)) {
                            changeBand(status, include5Ghz)
                        }
                    }
                }
            }
            return START_STICKY
        }
        if (intent?.action == ACTION_STOP || intent == null) stopping = true
        if (session?.isActive == true) return START_STICKY
        startForeground(NOTIFICATION, notification(R.string.device_wifi_monitor_preparing))
        session = scope.launch {
            val heartbeat = launch {
                while (true) {
                    runCatching { WifiMonitorControls.heartbeat() }
                    delay(2000)
                }
            }
            try {
                if (!stopping && !WifiMonitorControls.hasSession(this@WifiMonitorService)) {
                    runSession()
                }
            } catch (_: Exception) {
                Toast.makeText(this@WifiMonitorService, R.string.device_apply_error, Toast.LENGTH_LONG).show()
            } finally {
                withContext(NonCancellable) {
                    WifiMonitorControls.transitioning = true
                    val restored = restoreWifi()
                    WifiMonitorControls.transitioning = false
                    if (restored) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        stopping = true
                        updateNotification(R.string.device_wifi_monitor_restore_error)
                    }
                }
                heartbeat.cancel()
            }
        }
        return START_STICKY
    }

    @Suppress("DEPRECATION")
    private suspend fun runSession() {
        check(!wifi.isWifiApEnabled) { "Hotspot is active" }
        check(WifiMonitorControls.state() == "off") { "Monitor control is unavailable" }
        WifiMonitorControls.transitioning = true
        val status = WifiMonitorControls.snapshot(this)
        val connection = wifi.connectionInfo
        connectedBssid = null
        if (status.associatedClients && wifi.isWifiEnabled && connection.networkId >= 0) {
            connectedBssid = connection.bssid?.replace(":", "")?.uppercase(Locale.ROOT)?.takeIf {
                it.matches(BSSID) && it != "000000000000" && it != "020000000000" &&
                    it[1].digitToInt(16) % 2 == 0
            }
        }
        val frequency = status.preferredFrequency?.takeIf { it in status.frequencies }
            ?: connection.frequency.takeIf {
                isMonitorFrequency(it, status.include5Ghz) && (status.frequencies.isEmpty() || it in status.frequencies)
            } ?: status.frequencies.firstOrNull() ?: 2412
        val previousScan = Settings.Global.getInt(contentResolver, Settings.Global.WIFI_SCAN_ALWAYS_AVAILABLE, 0)
        val previousWifi = wifi.wifiState in setOf(WifiManager.WIFI_STATE_ENABLED, WifiManager.WIFI_STATE_ENABLING)
        // Save recovery information before changing any system setting, including across reboots.
        check(withContext(Dispatchers.IO) {
            preferences.edit().putBoolean("restore_pending", true)
                .putBoolean("wifi_enabled", previousWifi)
                .putInt("scan_always", previousScan).putInt("frequency", frequency).commit()
        })
        check(Settings.Global.putInt(contentResolver, Settings.Global.WIFI_SCAN_ALWAYS_AVAILABLE, 0))
        setWifiEnabled(false)
        if (stopping) return
        check(startMonitor(Tuning(frequency, status.canHop && status.preferredHopping, status.include5Ghz)))
        WifiMonitorControls.transitioning = false
        updateNotification(R.string.device_wifi_monitor_active)
        while (!stopping && WifiMonitorControls.state() == "active" && !wifi.isWifiEnabled) {
            requestedTuning?.let { tuning ->
                requestedTuning = null
                changeChannel(tuning)
            }
            if (stopping) break
            if (scanRequested) {
                scanRequested = false
                scanNetworks(frequency)
            }
            delay(500)
        }
    }

    private suspend fun scanNetworks(sessionFrequency: Int) {
        val status = WifiMonitorControls.snapshot(this)
        if (status.liveScanner) {
            withContext(Dispatchers.IO) { WifiNetworkScanner.readMonitor(status) }
            return
        }
        val frequency = status.frequency?.takeIf { isMonitorFrequency(it, status.include5Ghz) }
            ?: sessionFrequency
        WifiMonitorControls.transitioning = true
        updateNotification(R.string.device_wifi_network_scanning)
        pauseMonitor()
        if (stopping) return
        setWifiEnabled(true)
        if (stopping) return
        WifiNetworkScanner.refresh(this)
        if (stopping) return
        setWifiEnabled(false)
        if (stopping) return
        check(startMonitor(Tuning(frequency, false, status.include5Ghz)))
        WifiMonitorControls.transitioning = false
        updateNotification(R.string.device_wifi_monitor_active)
    }

    private fun changeBand(status: WifiMonitorStatus, include5Ghz: Boolean) {
        val frequency = status.frequency?.takeIf { isMonitorFrequency(it, include5Ghz) }
            ?: status.frequencies.firstOrNull { isMonitorFrequency(it, include5Ghz) }
        if (frequency == null) {
            Toast.makeText(this, R.string.device_apply_error, Toast.LENGTH_SHORT).show()
            return
        }
        if (!status.hopping && frequency == status.frequency) {
            WifiMonitorControls.save5Ghz(this, include5Ghz)
        } else {
            val hopping = status.hopping && (include5Ghz || status.supports24GhzHopping)
            requestedTuning = Tuning(frequency, hopping, include5Ghz)
        }
    }

    private suspend fun changeChannel(tuning: Tuning) {
        val previous = WifiMonitorControls.snapshot(this)
        val previousFrequency = previous.frequency
        WifiMonitorControls.transitioning = true
        updateNotification(R.string.device_wifi_monitor_tuning)
        pauseMonitor()
        if (stopping) return
        if (startMonitor(tuning)) {
            WifiMonitorControls.save5Ghz(this, tuning.include5Ghz)
            WifiMonitorControls.savePreferredFrequency(this, tuning.frequency)
            WifiMonitorControls.saveHopping(this, tuning.hopping)
        } else {
            Toast.makeText(this, R.string.device_apply_error, Toast.LENGTH_LONG).show()
            pauseMonitor()
            if (stopping) return
            check(previousFrequency != null && startMonitor(Tuning(previousFrequency, previous.hopping, previous.include5Ghz)))
        }
        WifiMonitorControls.transitioning = false
        updateNotification(R.string.device_wifi_monitor_active)
    }

    private suspend fun pauseMonitor() {
        WifiMonitorControls.request(null)
        check(waitUntil { WifiMonitorControls.state() in setOf("off", "unsupported") }
            && WifiMonitorControls.state() == "off")
    }

    private suspend fun startMonitor(tuning: Tuning): Boolean {
        WifiMonitorControls.request(tuning.frequency, tuning.hopping, tuning.include5Ghz, connectedBssid)
        return waitUntil {
            WifiMonitorControls.state() in setOf("active", "error", "unsupported")
        } && WifiMonitorControls.snapshot(this).let {
            it.active && it.hopping == tuning.hopping && (tuning.hopping || it.frequency == tuning.frequency)
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun setWifiEnabled(enabled: Boolean) {
        val expectedState = if (enabled) WifiManager.WIFI_STATE_ENABLED else WifiManager.WIFI_STATE_DISABLED
        if (wifi.wifiState != expectedState) {
            check(wifi.setWifiEnabled(enabled))
            check(waitUntil { wifi.wifiState == expectedState })
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun restoreWifi(): Boolean = try {
        updateNotification(R.string.device_wifi_monitor_stopping)
        WifiMonitorControls.request(null)
        if (!waitUntil { WifiMonitorControls.state() in setOf("off", "unsupported") }) {
            false
        } else if (!WifiMonitorControls.hasSession(this)) {
            true
        } else {
            val previousScan = preferences.getInt("scan_always", 0)
            val previousWifi = preferences.getBoolean("wifi_enabled", false)
            val scanRestored = Settings.Global.putInt(
                contentResolver, Settings.Global.WIFI_SCAN_ALWAYS_AVAILABLE, previousScan
            )
            setWifiEnabled(previousWifi)
            if (scanRestored) {
                withContext(Dispatchers.IO) { preferences.edit().clear().commit() }
            } else false
        }
    } catch (_: Exception) {
        false
    }

    private suspend fun waitUntil(condition: () -> Boolean): Boolean =
        withTimeoutOrNull(30_000) {
            while (!condition()) delay(200)
            true
        } ?: false

    private fun updateNotification(message: Int) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(message))
    }

    private fun notification(message: Int): Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, DiagnosticsActivity::class.java).setAction(ACTION_SHOW_MONITOR)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0,
            Intent(this, WifiMonitorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_wifi_monitor)
            .setContentTitle(getString(R.string.device_wifi_monitor))
            .setContentText(getString(message))
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, getString(R.string.device_wifi_monitor_stop), stop).build())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.matrixx.diagnostics.MONITOR_START"
        const val ACTION_STOP = "com.matrixx.diagnostics.MONITOR_STOP"
        const val ACTION_SHOW_MONITOR = "com.matrixx.diagnostics.SHOW_MONITOR"
        const val ACTION_SCAN = "com.matrixx.diagnostics.MONITOR_SCAN"
        const val ACTION_CHANGE_CHANNEL = "com.matrixx.diagnostics.MONITOR_CHANGE_CHANNEL"
        const val ACTION_CHANGE_MODE = "com.matrixx.diagnostics.MONITOR_CHANGE_MODE"
        const val ACTION_CHANGE_BAND = "com.matrixx.diagnostics.MONITOR_CHANGE_BAND"
        const val EXTRA_FREQUENCY = "frequency"
        const val EXTRA_HOPPING = "hopping"
        const val EXTRA_INCLUDE_5GHZ = "include_5ghz"
        private val BSSID = Regex("[0-9A-F]{12}")
        private const val CHANNEL = "matrixx_wifi_monitor"
        private const val NOTIFICATION = 9004
    }
}

class WifiMonitorRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED) &&
            WifiMonitorControls.hasSession(context)) {
            WifiMonitorControls.setEnabled(context, false)
        }
    }
}
