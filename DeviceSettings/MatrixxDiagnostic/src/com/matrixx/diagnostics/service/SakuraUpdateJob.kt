// SPDX-License-Identifier: Apache-2.0

package com.matrixx.diagnostics.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import com.matrixx.diagnostics.DiagnosticsActivity
import com.matrixx.diagnostics.R
import com.matrixx.diagnostics.data.SakuraRelease
import com.matrixx.diagnostics.data.SakuraReleases
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class SakuraUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            SakuraUpdateJob.schedule(context)
        }
    }
}

class SakuraUpdateJob : JobService() {
    private var check: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (!getSystemService(NotificationManager::class.java).areNotificationsEnabled()) return false

        check = CoroutineScope(Dispatchers.IO).launch {
            val retry = try {
                val release = SakuraReleases.fetch().firstOrNull()
                ensureActive()
                if (release != null) observeLatest(this@SakuraUpdateJob, release, notify = true)
                false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not check for Sakura releases", e)
                true
            }
            withContext(Dispatchers.Main) {
                check = null
                jobFinished(params, retry)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        check?.cancel()
        check = null
        return true
    }

    companion object {
        const val ACTION_SHOW_RELEASES = "com.matrixx.diagnostics.SAKURA_RELEASES"

        private const val TAG = "SakuraUpdateJob"
        private const val JOB_ID = 0x53414b
        private const val NOTIFICATION_ID = 0x53414b
        private const val CHANNEL_ID = "sakura_updates"
        private const val PREFS = "sakura_updates"
        private const val LATEST_ID = "latest_id"
        private const val LATEST_PUBLICATION = "latest_publication"

        internal fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, SakuraUpdateJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(TimeUnit.HOURS.toMillis(6))
                .setPersisted(true)
                .build()
            if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
                Log.w(TAG, "Could not schedule the release check")
            }
        }

        @Synchronized
        internal fun observeLatest(context: Context, release: SakuraRelease, notify: Boolean) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val previousPublication = prefs.getLong(LATEST_PUBLICATION, Long.MIN_VALUE)
            val previousId = prefs.getLong(LATEST_ID, 0L)
            val publication = release.publishedAt.toEpochMilli()
            if (publication < previousPublication ||
                (publication == previousPublication && release.id <= previousId)) return

            if (notify && previousId != 0L && release.id != previousId) showNotification(context, release)
            prefs.edit().putLong(LATEST_PUBLICATION, publication).putLong(LATEST_ID, release.id).apply()
        }

        private fun showNotification(context: Context, release: SakuraRelease) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, context.getString(R.string.device_sakura), NotificationManager.IMPORTANCE_LOW
            ))
            val intent = Intent(context, DiagnosticsActivity::class.java)
                .setAction(ACTION_SHOW_RELEASES)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            val open = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            val notification = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_sakura_update)
                .setContentTitle(context.getString(R.string.device_sakura_new_release))
                .setContentText(release.version)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build()
            manager.notify(NOTIFICATION_ID, notification)
        }
    }
}
