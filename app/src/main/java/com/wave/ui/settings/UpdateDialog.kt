package com.wave.ui.settings

import com.wave.ui.theme.AppShapes

import com.wave.ui.theme.tabular
import android.content.Intent
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import com.wave.ui.theme.Icon
import com.wave.ui.components.FloatingCard
import com.wave.ui.components.ReleaseHero
import com.wave.ui.components.ReleaseNotes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.wave.ui.theme.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.wave.BuildConfig
import com.wave.data.UpdateCheck
import com.wave.data.Updater
import com.wave.ui.components.FloatingDialog
import com.wave.ui.components.SheetButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import com.wave.ui.theme.AppIcons

/**
 * Downloading a release's APK and handing it to Android's installer, with the
 * progress and the error to show: the update dialog's and the update lock's.
 */
internal class UpdateInstall(private val context: android.content.Context, private val scope: kotlinx.coroutines.CoroutineScope, found: UpdateCheck.Release) {
    /** Swapped for a newer release if one came out since it was found. */
    var release by mutableStateOf(found)
    var progress by mutableStateOf<Float?>(null)
    var installing by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var waitingForPermission by mutableStateOf(false)
    var launchedInstaller by mutableStateOf(false)
    var kept by mutableStateOf(Updater.cachedBytes(context))
    private var job: Job? = null

    fun start(onHandedOver: () -> Unit = {}) {
        if (!Updater.canInstall(context)) {
            waitingForPermission = true
            runCatching { context.startActivity(Updater.allowInstallsIntent(context)) }
            error = "Allow Wave to install apps — installation will start automatically when you return."
            return
        }
        waitingForPermission = false
        error = null
        progress = 0f
        installing = false
        job = scope.launch {
            try {
                release = UpdateCheck.newest(context, release)
                // Remove old cached APKs, screens, and stale Home data right when updating.
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    Updater.deleteOtherCached(context, release.apk?.name)
                    com.wave.data.MusicRepository.clearHomeCache(context)
                }
                com.wave.ui.ScreenCache.clear()
                com.wave.data.UpdateCheck.clearUpdatedNotification(context)
                UpdateCheck.recordInstalling(context, release)
                val file = Updater.download(context, release) { p -> progress = p }
                installing = true
                // Off the main thread: it copies the whole APK into the installer, which froze the screen.
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Updater.install(context, file) }
                onHandedOver()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                installing = false
                error = e.message ?: "Download failed"
            } finally {
                progress = null
                kept = Updater.cachedBytes(context)
            }
        }
    }

    fun resumeAfterPermission(onHandedOver: () -> Unit = {}) {
        if (waitingForPermission && Updater.canInstall(context) && progress == null && !installing) {
            start(onHandedOver)
        }
    }

    fun cancel() {
        waitingForPermission = false
        installing = false
        job?.cancel()
    }

    fun openReleasePage() {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, release.page.toUri())) }
    }
}

@Composable
internal fun rememberUpdateInstall(found: UpdateCheck.Release): UpdateInstall {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(found) { UpdateInstall(context, scope, found) }
}

/**
 * A newer release: what changed, and a button that downloads the APK for
 * this phone and opens Android's installer. Falls back to the release page
 * when the release has no APK to offer.
 */
@Composable
fun UpdateDialog(
    found: UpdateCheck.Release,
    onDismiss: () -> Unit,
    onNotNow: (UpdateCheck.Release) -> Unit = { onDismiss() },
    onOpenUpdateScreen: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val install = rememberUpdateInstall(found)
    val installState by Updater.installState.collectAsState()
    val confirmIntent by Updater.confirmationIntent.collectAsState()
    val release = install.release
    val progress = install.progress
    val hasCachedApk = remember(release, install.kept) { Updater.cachedApkFor(context, release) != null }
    val error = install.error ?: (installState as? Updater.InstallState.Failed)?.reason
    val conflict = (installState as? Updater.InstallState.Failed)?.signatureConflict == true
    val kept = install.kept
    val apk = release.apk
    fun start() = install.start()

    LifecycleResumeEffect(Unit) {
        if (install.launchedInstaller && installState is Updater.InstallState.PendingConfirmation) {
            install.launchedInstaller = false
            install.installing = false
            Updater.resetInstallState()
        }
        install.resumeAfterPermission()
        onPauseOrDispose {}
    }

    LaunchedEffect(confirmIntent) {
        if (confirmIntent == null) return@LaunchedEffect
        Updater.consumeConfirmationIntent()?.let { pending ->
            install.launchedInstaller = true
            runCatching { context.startActivity(pending) }
        }
    }

    LaunchedEffect(installState) {
        if (installState is Updater.InstallState.Succeeded) {
            install.installing = false
            onDismiss()
        } else if (installState is Updater.InstallState.Failed) {
            install.installing = false
        }
    }

    FloatingCard(
        onDismiss = onDismiss,
        title = "A new Wave",
        dismissible = progress == null,
        actions = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
                Button(enabled = progress == null && !install.installing, onClick = {
                    if (apk == null) {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, release.page.toUri())) }
                        onDismiss()
                    } else start()
                }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    Text(
                        when {
                            progress != null -> "Downloading…"
                            install.installing -> "Installing…"
                            apk == null -> "Open release page"
                            hasCachedApk -> "Install Wave"
                            else -> "Update Wave"
                        },
                    )
                }
                if (progress == null && onOpenUpdateScreen != null) {
                    TextButton(onClick = onOpenUpdateScreen, modifier = Modifier.fillMaxWidth()) {
                        Text("Open update screen")
                    }
                }
                TextButton(onClick = {
                    if (progress != null) install.cancel() else onNotNow(release)
                }, modifier = Modifier.fillMaxWidth()) { Text(if (progress != null) "Cancel download" else "Not now") }
            }
        },
    ) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
            .padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            ReleaseHero(release.version, com.wave.i18n.Tr.f("Update available · you have {0}", BuildConfig.VERSION_NAME))
            ReleaseNotes(release.notes)
            if (apk != null) {
                Column(Modifier.fillMaxWidth().clip(AppShapes.large)
                    .background(MaterialTheme.colorScheme.surfaceContainer).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Ready for your phone", style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Icon(ImageVector.vectorResource(AppIcons.Android), null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(apk.name, style = MaterialTheme.typography.bodyMedium)
                            Text(if (apk.bytes > 0) com.wave.i18n.Tr.f("Android app · {0}", Formatter.formatShortFileSize(context, apk.bytes)) else "Android app",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    progress?.let { p ->
                        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                        Text(com.wave.i18n.Tr.f("Downloading · {0}%", (p * 100).toInt()), style = MaterialTheme.typography.labelMedium.tabular)
                    }
                    if (progress == null && kept > 0) TextButton(onClick = { Updater.deleteCached(context); install.kept = 0 }) {
                        Text(com.wave.i18n.Tr.f("Remove saved update ({0})", Formatter.formatShortFileSize(context, kept)))
                    }
                }
            }
            error?.let {
                val signatureConflict = conflict ||
                    it.contains("signing key", ignoreCase = true) ||
                    it.contains("signed differently", ignoreCase = true)
                Column(
                    modifier = Modifier.fillMaxWidth().clip(AppShapes.medium)
                        .background(MaterialTheme.colorScheme.errorContainer).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (signatureConflict) {
                        Text(
                            "One-time reinstall needed",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            "Your installed Wave uses an older signing key. Save the APK to Downloads, uninstall once, then tap it in Downloads to install. Future updates will install automatically in-app.",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        androidx.compose.material3.OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val cached = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        Updater.cachedApkFor(context, release)
                                    }
                                    val saved = cached?.let {
                                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                            Updater.saveToDownloads(context, it)
                                        }
                                    }
                                    if (saved != null) {
                                        com.wave.data.Pills.info("Saved $saved. Open it after uninstalling.", context)
                                    }
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_DELETE, "package:${context.packageName}".toUri())
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Save APK & uninstall old app")
                        }
                    } else {
                        Text(it, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
                        Updater.cachedApkFor(context, release)?.let { file ->
                            androidx.compose.material3.OutlinedButton(
                                onClick = {
                                    Updater.systemInstallIntent(context, file)?.let { runCatching { context.startActivity(it) } }
                                        ?: runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, release.page.toUri())) }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Open Android installer")
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
