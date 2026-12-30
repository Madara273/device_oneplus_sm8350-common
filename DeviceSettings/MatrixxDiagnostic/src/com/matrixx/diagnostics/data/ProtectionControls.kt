// SPDX-License-Identifier: Apache-2.0

package com.matrixx.diagnostics.data

import android.content.Context
import android.provider.Settings

/** Settings that the system itself applies, see UsbLockProtection and LockedRebootService. */
internal enum class ProtectionControl(private val key: String, val values: List<Int>) {
    /** Hours, the setting counts minutes */
    REBOOT(Settings.Global.LOCKED_REBOOT_TIMEOUT, listOf(0, 1, 4, 8, 12, 18, 24, 72)) {
        override val unit = 60
    },

    /** Off, while locked, always */
    USB(Settings.Global.USB_LOCK_PROTECTION, listOf(0, 1, 2)),
    LINKS(Settings.Global.CLEAN_COPIED_LINKS, listOf(0, 1));

    protected open val unit = 1

    fun read(context: Context): Int =
        (Settings.Global.getInt(context.contentResolver, key, 0) / unit).takeIf { it in values } ?: 0

    fun write(context: Context, value: Int): Boolean =
        value in values && Settings.Global.putInt(context.contentResolver, key, value * unit)
}
