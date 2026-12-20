// SPDX-License-Identifier: Apache-2.0

package com.matrixx.diagnostics.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.android.axion.compose.preferences.ClickablePreference
import com.matrixx.diagnostics.R
import com.matrixx.diagnostics.data.KernelChoice
import com.matrixx.diagnostics.data.SakuraRelease
import com.matrixx.diagnostics.data.SakuraReleases
import com.matrixx.diagnostics.service.SakuraUpdateJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun SchedulerItem(
    schedulers: List<KernelChoice>,
    enabled: Boolean,
    onChange: (KernelChoice, String) -> Unit
) {
    val title = stringResource(R.string.device_io_short)
    if (schedulers.size == 1) {
        val choice = schedulers.single()
        ChoiceItem(title, choice, enabled, icon = Icons.Rounded.Storage) { onChange(choice, it) }
        return
    }

    var open by rememberSaveable { mutableStateOf(false) }
    var selectedDisk by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    fun close() {
        open = false
        selectedDisk = null
    }

    val commonScheduler = schedulers.map(KernelChoice::selected).distinct().singleOrNull()
    ClickablePreference(
        title = title,
        icon = Icons.Rounded.Storage,
        summary = commonScheduler ?: stringResource(R.string.device_io_disk_count, schedulers.size),
        enabled = enabled,
        onClick = { open = true }
    )
    if (!open) return

    val disk = schedulers.firstOrNull { it.key == selectedDisk }
    if (disk != null) {
        KernelChoiceDialog(
            title = stringResource(R.string.device_io_scheduler, disk.key),
            choice = disk,
            icon = Icons.Rounded.Storage,
            onDismiss = ::close,
            onBack = { selectedDisk = null }
        ) { option ->
            close()
            onChange(disk, option)
        }
    } else {
        PickerDialog(title, Icons.Rounded.Storage, onDismiss = ::close) {
            LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(schedulers, key = { it.key }) { choice ->
                    PickerRow(
                        title = choice.key,
                        summary = choice.selected,
                        modifier = Modifier.clickable { selectedDisk = choice.key },
                        trailingIcon = Icons.AutoMirrored.Rounded.KeyboardArrowRight
                    )
                }
            }
        }
    }
}

@Composable
internal fun ChoiceItem(
    title: String,
    choice: KernelChoice,
    enabled: Boolean,
    icon: ImageVector,
    change: (String) -> Unit
) {
    var open by rememberSaveable(choice.key) { mutableStateOf(false) }
    ClickablePreference(
        title = title,
        summary = choice.selected,
        enabled = enabled,
        icon = icon,
        onClick = { open = true }
    )
    if (open) {
        KernelChoiceDialog(title, choice, icon, onDismiss = { open = false }) { option ->
            open = false
            change(option)
        }
    }
}

@Composable
private fun KernelChoiceDialog(
    title: String,
    choice: KernelChoice,
    icon: ImageVector,
    onDismiss: () -> Unit,
    onBack: (() -> Unit)? = null,
    onChoose: (String) -> Unit
) {
    PickerDialog(title, icon, onDismiss = onDismiss, onBack = onBack) {
        LazyColumn(
            modifier = Modifier.selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(choice.options, key = { it }) { option ->
                val selected = option == choice.selected
                PickerRow(
                    title = option,
                    selected = selected,
                    modifier = Modifier.selectable(
                        selected = selected,
                        role = Role.RadioButton,
                        onClick = { onChoose(option) }
                    ),
                    trailingIcon = if (selected) Icons.Rounded.Check else null
                )
            }
        }
    }
}

@Composable
internal fun SakuraUpdatesDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {}
    LaunchedEffect(Unit) {
        val prefs = context.getSharedPreferences("sakura_updates", Context.MODE_PRIVATE)
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("asked_notification_permission", false)) {
            prefs.edit().putBoolean("asked_notification_permission", true).apply()
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    var attempt by rememberSaveable { mutableStateOf(0) }
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    var selectedUrl by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val result by produceState<Result<List<SakuraRelease>>?>(null, attempt) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching {
                SakuraReleases.fetch().also { releases ->
                    releases.firstOrNull()?.let { SakuraUpdateJob.observeLatest(context, it, notify = false) }
                }
            }
        }
    }
    val releases = result?.getOrNull()
    val release = releases?.firstOrNull { it.id == selectedId }
    val archive = release?.archives?.let { archives ->
        archives.singleOrNull() ?: archives.firstOrNull { it.url == selectedUrl }
    }

    if (release != null && archive != null) {
        PickerDialog(
            title = stringResource(R.string.device_release_download),
            icon = Icons.Rounded.Download,
            onDismiss = onDismiss,
            onBack = {
                if (release.archives.size == 1) selectedId = null
                selectedUrl = null
            },
            actions = {
                Button(onClick = {
                    if (runCatching { SakuraReleases.download(context, archive) }.isSuccess) {
                        onDismiss()
                    } else {
                        Toast.makeText(context, R.string.device_apply_error, Toast.LENGTH_SHORT).show()
                    }
                }) { Text(stringResource(R.string.device_download)) }
            }
        ) {
            PickerRow(title = release.version, summary = archive.filename)
        }
        return
    }

    if (release != null && release.archives.size > 1) {
        PickerDialog(release.version, Icons.Rounded.Download, onDismiss, onBack = { selectedId = null }) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(release.archives, key = { it.url }) { entry ->
                    PickerRow(
                        title = entry.filename,
                        modifier = Modifier.clickable { selectedUrl = entry.url },
                        trailingIcon = Icons.AutoMirrored.Rounded.KeyboardArrowRight
                    )
                }
            }
        }
        return
    }

    PickerDialog(stringResource(R.string.device_sakura), Icons.Rounded.SystemUpdate, onDismiss) {
        when {
            result == null -> Box(
                Modifier.fillMaxWidth().heightIn(min = 84.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            }

            releases == null -> TextButton(onClick = { attempt++ }) {
                Text(stringResource(R.string.device_release_retry))
            }

            releases.isEmpty() -> Text(
                text = stringResource(R.string.device_release_empty),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            else -> LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(releases, key = { it.id }) { entry ->
                    val available = entry.archives.isNotEmpty()
                    val summary = when (entry.archives.size) {
                        0 -> stringResource(R.string.device_release_empty)
                        1 -> entry.archives.single().filename
                        else -> stringResource(R.string.device_sakura_archive_count, entry.archives.size)
                    }
                    PickerRow(
                        title = entry.version,
                        summary = summary,
                        modifier = Modifier.clickable(enabled = available) {
                            selectedId = entry.id
                            selectedUrl = null
                        },
                        trailingIcon = if (available) Icons.AutoMirrored.Rounded.KeyboardArrowRight else null
                    )
                }
            }
        }
    }
}

@Composable
internal fun PickerDialog(
    title: String,
    icon: ImageVector,
    onDismiss: () -> Unit,
    onBack: (() -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Dialog(onDismissRequest = onBack ?: onDismiss) {
        Surface(
            modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth().heightIn(max = 580.dp),
            shape = RoundedCornerShape(30.dp),
            color = colors.surfaceContainerHigh,
            border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.65f))
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .background(colors.secondaryContainer, RoundedCornerShape(20.dp))
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (onBack != null) {
                        BackIcon(onBack)
                    } else {
                        Box(
                            Modifier.size(48.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                Modifier.size(40.dp).background(colors.surfaceContainerHigh, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(icon, contentDescription = null, tint = colors.primary)
                            }
                        }
                    }
                    Text(
                        text = title,
                        modifier = Modifier.weight(1f).semantics { heading() },
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.onSecondaryContainer
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.device_close),
                            tint = colors.onSecondaryContainer
                        )
                    }
                }
                Box(Modifier.fillMaxWidth().weight(1f, fill = false)) { content() }
                if (actions != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.End,
                        content = actions
                    )
                }
            }
        }
    }
}

@Composable
internal fun PickerRow(
    title: String,
    modifier: Modifier = Modifier,
    summary: String? = null,
    selected: Boolean = false,
    trailingIcon: ImageVector? = null
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = if (selected) colors.primaryContainer else colors.surfaceBright
    ) {
        Row(
            modifier = modifier.fillMaxWidth().heightIn(min = 54.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (selected) colors.onPrimaryContainer else colors.onSurface
                )
                if (summary != null) {
                    Text(summary, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
            }
            if (trailingIcon != null) {
                Icon(
                    imageVector = trailingIcon,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant
                )
            }
        }
    }
}
