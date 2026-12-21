package com.glosso.app.course

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.glosso.app.DownloadControls
import com.glosso.app.DownloadStateButton
import com.glosso.app.LocalAppConfig
import com.glosso.app.PrimaryButton
import com.glosso.app.ProgressLine
import com.glosso.app.SecondaryButton
import com.glosso.app.SectionLabel
import com.glosso.app.TrackScreen
import com.glosso.app.appApi
import com.glosso.app.designsystem.GlossoColors
import com.glosso.app.designsystem.Space
import com.glosso.app.download.DownloadFailure
import com.glosso.app.download.DownloadIds
import com.glosso.app.download.DownloadItemState
import com.glosso.app.download.DownloadStatus
import com.glosso.app.download.LocalDownloader
import com.glosso.app.downloadStatusText
import com.glosso.app.formatBytes
import com.glosso.app.platform.rememberConnectivity
import com.glosso.app.rememberNotificationPermissionRequest
import com.glosso.app.resources.*
import org.jetbrains.compose.resources.stringResource

/** A level's download on the course map: its state at a glance, and the sheet that starts, follows or removes it. */
@Composable
internal fun LevelDownload(vm: CourseViewModel, course: String, language: String, level: String) {
    if (!LocalAppConfig.current.offlineDownloads) return
    val offline by CourseOffline.state.collectAsState()
    val downloads by LocalDownloader.current.state.collectAsState()
    val key = packKey(course, language, level)
    val item = downloads.item(DownloadIds.course(key))
    val active = item?.takeIf { it.isActive }
    val busy = active != null || key in offline.preparing
    val pack = offline.packs[key]
    // Under another content version the course may name clips this download does not hold.
    val stale = pack != null && pack.version != appApi.contentVersion
    var sheet by rememberSaveable(level) { mutableStateOf(false) }
    DownloadStateButton(downloading = busy, downloaded = pack != null && !stale, progress = active?.progress ?: 0f) { sheet = true }
    if (sheet) {
        TrackScreen("download_sheet")
        val title = stringResource(Res.string.lessons_level_n, level)
        LevelDownloadSheet(
            title = title,
            line = levelLine(level),
            pack = pack,
            stale = stale,
            busy = busy,
            active = active,
            failure = item?.failure?.takeIf { item.status == DownloadStatus.FAILED } ?: offline.failures[key],
            onDownload = { vm.downloadLevel(level, title) },
            onRemove = { vm.removeLevel(level) },
            onDismiss = { sheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LevelDownloadSheet(
    title: String,
    line: String,
    pack: CoursePack?,
    stale: Boolean,
    busy: Boolean,
    active: DownloadItemState?,
    failure: DownloadFailure?,
    onDownload: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val online by rememberConnectivity().online.collectAsState()
    val requestNotifications = rememberNotificationPermissionRequest()
    val download = {
        onDownload()
        requestNotifications()
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.gutter).padding(bottom = Space.x24)) {
            SectionLabel(stringResource(Res.string.course_offline_sheet))
            Spacer(Modifier.height(Space.x8))
            Text(title, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(Space.x4))
            Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(Space.x20))
            when {
                busy -> {
                    val progress = active?.progress ?: 0f
                    ProgressLine(progress)
                    Spacer(Modifier.height(Space.x8))
                    Text(
                        if (active == null || active.status == DownloadStatus.RUNNING) {
                            stringResource(Res.string.lessons_downloading, (progress * 100).toInt())
                        } else {
                            downloadStatusText(active)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = GlossoColors.accentText,
                    )
                    if (active != null) {
                        Spacer(Modifier.height(Space.x4))
                        DownloadControls(active)
                    }
                }

                pack != null -> {
                    Text(
                        stringResource(Res.string.lessons_downloaded_bytes, formatBytes(pack.bytes)),
                        style = MaterialTheme.typography.bodyLarge,
                        color = GlossoColors.accentText,
                    )
                    Spacer(Modifier.height(Space.x8))
                    Text(
                        stringResource(if (stale) Res.string.course_offline_stale else Res.string.course_offline_note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(Space.x20))
                    if (stale) {
                        PrimaryButton(stringResource(Res.string.course_offline_update), onClick = download, enabled = online)
                        Spacer(Modifier.height(Space.x8))
                    }
                    SecondaryButton(
                        onClick = {
                            onRemove()
                            onDismiss()
                        },
                        contentColor = GlossoColors.danger,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(Res.string.lessons_delete_device), style = MaterialTheme.typography.labelLarge)
                    }
                }

                else -> {
                    Text(
                        stringResource(if (online) Res.string.course_offline_detail else Res.string.lessons_offline_needs_connection),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Spacer(Modifier.height(Space.x20))
                    PrimaryButton(stringResource(Res.string.lessons_download_for_offline), onClick = download, enabled = online)
                }
            }
            if (!busy && failure != null) {
                Spacer(Modifier.height(Space.x12))
                Text(stringResource(failure.message), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
