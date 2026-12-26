package com.wave.ui.settings

import android.content.Intent
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.wave.BuildConfig
import com.wave.data.UpdateCheck
import com.wave.data.UpdateLock
import com.wave.data.Updater
import com.wave.data.settings.AppSettings
import com.wave.ui.components.GroupCard
import com.wave.ui.components.GroupLabel
import com.wave.ui.components.NavRow
import com.wave.ui.components.PageHeader
import com.wave.ui.components.ReleaseHero
import com.wave.ui.components.ReleaseNotes
import com.wave.ui.components.RowDivider
import com.wave.ui.components.ToggleRow
import com.wave.ui.components.WhatsNew
import com.wave.ui.components.WhatsNewSheet
import com.wave.ui.theme.AppIcons
import com.wave.ui.theme.AppShapes
import com.wave.ui.theme.Icon
import com.wave.ui.theme.Text
import com.wave.ui.theme.tabular
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dedicated in-app update screen: checks live for new Wave releases, displays release
 * notes, and downloads/installs updates directly inside the app without leaving to a browser.
 */
@Composable
fun AppUpdateScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ui by AppSettings.ui.collectAsState()
    val pending by UpdateCheck.pending.collectAsState()
    val lastCheckedAt by UpdateCheck.lastCheckedAt.collectAsState()
    val installState by Updater.installState.collectAsState()
    val confirmIntent by Updater.confirmationIntent.collectAsState()

    var checking by remember { mutableStateOf(false) }
    var checkError by remember { mutableStateOf<String?>(null) }
    var statusNote by remember { mutableStateOf<String?>(null) }
    var canInstall by remember { mutableStateOf(Updater.canInstall(context)) }
    var autoStartAfterPermission by remember { mutableStateOf(false) }
    var launchedInstaller by remember { mutableStateOf(false) }
    var keptBytes by remember { mutableLongStateOf(0L) }
    var showWhatsNew by remember { mutableStateOf(false) }
    var install by remember { mutableStateOf<UpdateInstall?>(null) }

    LaunchedEffect(pending) {
        if (install?.progress == null && install?.installing != true) {
            install = pending?.let { UpdateInstall(context, scope, it) }
        }
        keptBytes = withContext(Dispatchers.IO) { Updater.cachedBytes(context) }
    }

    LaunchedEffect(confirmIntent) {
        if (confirmIntent == null) return@LaunchedEffect
        Updater.consumeConfirmationIntent()?.let { intent ->
            launchedInstaller = true
            runCatching { context.startActivity(intent) }
        }
    }

    LifecycleResumeEffect(Unit) {
        canInstall = Updater.canInstall(context)
        if (launchedInstaller && installState is Updater.InstallState.PendingConfirmation) {
            launchedInstaller = false
            install?.installing = false
            Updater.resetInstallState()
        }
        if (canInstall && autoStartAfterPermission) {
            autoStartAfterPermission = false
            install?.let {
                if (it.progress == null && !it.installing) it.start()
            }
        }
        scope.launch { keptBytes = withContext(Dispatchers.IO) { Updater.cachedBytes(context) } }
        onPauseOrDispose {}
    }

    DisposableEffect(Unit) {
        onDispose { Updater.resetInstallState() }
    }

    fun runCheck(manual: Boolean) {
        if (checking) return
        checking = true
        checkError = null
        if (manual) statusNote = null
        scope.launch {
            try {
                when (val res = UpdateCheck.checkNow(context)) {
                    is UpdateCheck.Result.Newer -> statusNote = null
                    UpdateCheck.Result.UpToDate -> {
                        if (manual) statusNote = com.wave.i18n.Tr.f("Wave {0} is the latest version.", BuildConfig.VERSION_NAME)
                    }
                    UpdateCheck.Result.NoReleases -> {
                        if (manual) statusNote = "No published releases found yet."
                    }
                    is UpdateCheck.Result.Failed -> checkError = res.reason
                }
                UpdateLock.refresh(context, force = true)
            } finally {
                checking = false
                keptBytes = withContext(Dispatchers.IO) { Updater.cachedBytes(context) }
            }
        }
    }

    val activeInstall = install
    val release = activeInstall?.release ?: pending

    LaunchedEffect(installState) {
        if (installState is Updater.InstallState.Succeeded) {
            activeInstall?.installing = false
            release?.let { UpdateCheck.recordInstalling(context, it) }
            UpdateCheck.onInstalled(context)
            com.wave.data.MusicRepository.refreshHomeRecommendations()
            com.wave.data.config.RemoteConfig.refresh(force = true)
            com.wave.ui.ScreenCache.clear()
            statusNote = com.wave.i18n.Tr.f("Updated to {0} · latest features are ready.", release?.version ?: BuildConfig.VERSION_NAME)
            showWhatsNew = true
        } else if (installState is Updater.InstallState.Failed) {
            activeInstall?.installing = false
        }
    }

    LaunchedEffect(Unit) {
        Updater.resetInstallState()
        runCheck(manual = false)
    }

    if (showWhatsNew) {
        val targetVersion = release?.version ?: BuildConfig.VERSION_NAME
        val targetNotes = release?.notes?.takeIf { it.isNotBlank() }
            ?: BuildConfig.CHANGELOG.ifBlank { UpdateCheck.installedNotes(context, targetVersion) }
        WhatsNewSheet(
            WhatsNew.since(null, targetVersion, targetNotes),
            targetVersion,
            onDismiss = { showWhatsNew = false },
        )
    }

    val progress = activeInstall?.progress
    val apk = release?.apk
    val lastCheckSummary = when {
        checking -> "Checking releases…"
        checkError != null -> com.wave.i18n.Tr.f("Couldn't check: {0}", checkError!!)
        statusNote != null -> statusNote!!
        lastCheckedAt > 0L -> com.wave.i18n.Tr.f(
            "Last checked {0}",
            DateUtils.getRelativeTimeSpanString(lastCheckedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS),
        )
        else -> com.wave.i18n.Tr.f("Current version: {0}", BuildConfig.VERSION_NAME)
    }

    LazyColumn(
        contentPadding = contentPadding,
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "header") {
            PageHeader(com.wave.ui.theme.tr("App updates"), onBack = onBack)
        }

        if (release != null) {
            item(key = "hero-available") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    ReleaseHero(
                        release.version,
                        com.wave.i18n.Tr.f("Update available · you have {0}", BuildConfig.VERSION_NAME),
                    )
                    if (apk != null) {
                        Column(
                            Modifier.fillMaxWidth().clip(AppShapes.large)
                                .background(MaterialTheme.colorScheme.surfaceContainer).padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text("Ready to install on this phone", style = MaterialTheme.typography.titleMedium)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Icon(
                                    ImageVector.vectorResource(AppIcons.Android),
                                    null,
                                    Modifier.size(28.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(apk.name, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        if (apk.bytes > 0) com.wave.i18n.Tr.f("Android APK · {0}", Formatter.formatShortFileSize(context, apk.bytes))
                                        else "Android APK",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            progress?.let { p ->
                                LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                                Text(
                                    com.wave.i18n.Tr.f("Downloading update · {0}%", (p * 100).toInt()),
                                    style = MaterialTheme.typography.labelMedium.tabular,
                                )
                            }
                            if (installState is Updater.InstallState.PendingConfirmation) {
                                Text(
                                    "Confirm the update in Android's prompt to finish installing.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            val hasCachedApk = remember(release, keptBytes) { Updater.cachedApkFor(context, release) != null }
                            val isInstalling = activeInstall?.installing == true || installState is Updater.InstallState.PendingConfirmation
                            Button(
                                enabled = progress == null && !isInstalling,
                                onClick = {
                                    Updater.resetInstallState()
                                    if (!canInstall) {
                                        autoStartAfterPermission = true
                                        runCatching { context.startActivity(Updater.allowInstallsIntent(context)) }
                                    } else {
                                        activeInstall?.start()
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            ) {
                                Text(
                                    when {
                                        progress != null -> "Downloading…"
                                        isInstalling -> "Installing…"
                                        !canInstall -> "Allow Wave to install updates"
                                        hasCachedApk -> com.wave.i18n.Tr.f("Install {0}", release.version)
                                        else -> com.wave.i18n.Tr.f("Update to {0}", release.version)
                                    },
                                )
                            }
                            if (progress != null) {
                                TextButton(
                                    onClick = { activeInstall?.cancel() },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Cancel download")
                                }
                            }
                        }
                    } else {
                        Button(
                            onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, release.page.toUri())) } },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        ) {
                            Text("Open release page")
                        }
                    }

                    val errorText = activeInstall?.error ?: (installState as? Updater.InstallState.Failed)?.reason
                    val conflict = (installState as? Updater.InstallState.Failed)?.signatureConflict == true ||
                        errorText?.contains("signing key", ignoreCase = true) == true ||
                        errorText?.contains("signed differently", ignoreCase = true) == true
                    if (errorText != null) {
                        Column(
                            Modifier.fillMaxWidth().clip(AppShapes.medium)
                                .background(MaterialTheme.colorScheme.errorContainer).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (conflict) {
                                Text(
                                    "One-time reinstall needed",
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    "Your installed Wave uses an older signing key. Save the downloaded update to Downloads, uninstall the old app once, then tap the APK in Downloads to install — all future updates will install automatically in-app.",
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                val cached = withContext(Dispatchers.IO) { Updater.cachedApkFor(context, release) }
                                                val saved = cached?.let { withContext(Dispatchers.IO) { Updater.saveToDownloads(context, it) } }
                                                if (saved != null) {
                                                    statusNote = "Saved $saved — uninstall old Wave, then open it to install."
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
                                        modifier = Modifier.weight(1.3f),
                                    ) {
                                        Text("Save & uninstall")
                                    }
                                    OutlinedButton(
                                        onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, release.page.toUri())) } },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("Release page")
                                    }
                                }
                            } else {
                                Text(
                                    errorText,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Updater.cachedApkFor(context, release)?.let { file ->
                                    OutlinedButton(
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

                    ReleaseNotes(release.notes.ifBlank { "Includes the latest features, UI improvements, and bug fixes." })
                }
            }
        } else {
            item(key = "hero-current") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    ReleaseHero(
                        BuildConfig.VERSION_NAME,
                        if (checking) "Checking for updates…" else "You're on the latest version",
                    )
                    if (BuildConfig.CHANGELOG.isNotBlank()) {
                        ReleaseNotes(BuildConfig.CHANGELOG)
                    }
                }
            }
        }

        item(key = "options-label") { GroupLabel("Options") }
        item(key = "options-card") {
            GroupCard {
                NavRow(
                    "Check for updates now",
                    onClick = { runCheck(manual = true) },
                    summary = lastCheckSummary,
                    icon = ImageVector.vectorResource(AppIcons.Refresh),
                    busy = checking,
                )
                RowDivider()
                ToggleRow(
                    "Check for updates automatically",
                    ui.checkForUpdates,
                    { v ->
                        AppSettings.updateUi { it.copy(checkForUpdates = v) }
                        UpdateCheck.schedule(context)
                    },
                    summary = "Checks for new releases and shows them here",
                    icon = ImageVector.vectorResource(AppIcons.Autorenew),
                )
                RowDivider()
                NavRow(
                    "What's new",
                    onClick = { showWhatsNew = true },
                    summary = com.wave.i18n.Tr.f("Highlights and improvements in {0}", BuildConfig.VERSION_NAME),
                    icon = ImageVector.vectorResource(AppIcons.FiberNew),
                )
                if (keptBytes > 0L) {
                    RowDivider()
                    NavRow(
                        "Delete downloaded updates",
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { Updater.deleteCached(context) }
                                keptBytes = 0L
                                if (activeInstall != null) activeInstall.kept = 0L
                                statusNote = "Downloaded update APK deleted."
                            }
                        },
                        summary = com.wave.i18n.Tr.f("Using {0}", Formatter.formatShortFileSize(context, keptBytes)),
                        icon = ImageVector.vectorResource(AppIcons.DeleteSweep),
                    )
                }
                RowDivider()
                NavRow(
                    "All releases on GitHub",
                    onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, UpdateCheck.RELEASES_PAGE.toUri())) }
                    },
                    summary = "Browse previous versions and full changelogs",
                    icon = ImageVector.vectorResource(AppIcons.OpenInNew),
                )
            }
        }
    }
}
