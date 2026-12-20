// SPDX-License-Identifier: Apache-2.0

package com.matrixx.diagnostics.data

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import org.json.JSONArray

internal data class SakuraArchive(val filename: String, val url: String)

internal data class SakuraRelease(
    val id: Long,
    val version: String,
    val publishedAt: Instant,
    val archives: List<SakuraArchive>
)

internal object SakuraReleases {
    private const val RELEASE_LIMIT = 4
    private const val RELEASES =
        "https://api.github.com/repos/Madara273/Sakura.MTX-OP9-Pro/releases?per_page=$RELEASE_LIMIT"
    private const val DOWNLOAD_ROOT =
        "https://github.com/Madara273/Sakura.MTX-OP9-Pro/releases/download/"

    fun fetch(): List<SakuraRelease> {
        val connection = URL(RELEASES).openConnection() as HttpURLConnection
        connection.connectTimeout = 8000
        connection.readTimeout = 8000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        return try {
            connection.inputStream.bufferedReader().use { parse(it.readText()) }
        } finally {
            connection.disconnect()
        }
    }

    internal fun parse(body: String): List<SakuraRelease> {
        val releases = JSONArray(body)
        val published = buildList {
            for (i in 0 until releases.length()) {
                val release = releases.getJSONObject(i)
                if (release.optBoolean("draft") || release.isNull("published_at")) continue
                val id = release.getLong("id")
                val assets = release.getJSONArray("assets")
                val archives = buildList {
                    for (index in 0 until assets.length()) {
                        val asset = assets.getJSONObject(index)
                        val name = asset.getString("name")
                        val url = asset.getString("browser_download_url")
                        if (name.endsWith(".zip", ignoreCase = true) &&
                            '/' !in name && '\\' !in name && url.startsWith(DOWNLOAD_ROOT)) {
                            add(SakuraArchive(name, url))
                        }
                    }
                }.distinctBy(SakuraArchive::url)
                add(SakuraRelease(
                    id, release.getString("tag_name"), Instant.parse(release.getString("published_at")), archives
                ))
            }
        }
        return published.sortedWith(compareByDescending<SakuraRelease> { it.publishedAt }.thenByDescending { it.id })
            .take(RELEASE_LIMIT)
    }

    fun download(context: Context, archive: SakuraArchive) {
        val request = DownloadManager.Request(Uri.parse(archive.url))
            .setTitle(archive.filename)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, archive.filename)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        checkNotNull(context.getSystemService(DownloadManager::class.java)).enqueue(request)
    }
}
