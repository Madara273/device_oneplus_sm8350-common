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

package com.matrixx.diagnostics

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.matrixx.diagnostics.service.SakuraUpdateJob
import com.matrixx.diagnostics.service.WifiMonitorService
import com.matrixx.diagnostics.ui.DeviceSettingsApp
import com.matrixx.diagnostics.data.WifiMonitorControls

class DiagnosticsActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        SakuraUpdateJob.schedule(this)
        if (WifiMonitorControls.hasSession(this) &&
            WifiMonitorControls.state() != "active" && !WifiMonitorControls.transitioning) {
            WifiMonitorControls.setEnabled(this, false)
        }
        setContent {
            DeviceSettingsApp(
                onClose = ::finish,
                openSakuraUpdates = intent.action == SakuraUpdateJob.ACTION_SHOW_RELEASES,
                openWifiMonitor = intent.action == WifiMonitorService.ACTION_SHOW_MONITOR
            )
        }
    }

    companion object {
        const val SETTING_KEY = "matrixx_diagnostics_enabled"
    }
}
