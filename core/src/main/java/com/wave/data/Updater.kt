package com.wave.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import com.wave.core.BuildConfig
import com.wave.data.DebugLog as Log
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Downloads a release's APK and hands it to Android's package installer,
 * which shows its own confirmation. The file is checked against the
 * release's SHA256SUMS first. Android itself refuses an APK signed with a
 * different key than the installed app.
 */
object Updater {
    private const val TAG = "Updater"

    sealed interface InstallState {
        data object Idle : InstallState
        data object PendingConfirmation : InstallState
        data object Succeeded : InstallState
        data class Failed(val reason: String, val signatureConflict: Boolean = false) : InstallState
    }

    private val _installState = MutableStateFlow<InstallState>(InstallState.Idle)
    val installState: StateFlow<InstallState> = _installState.asStateFlow()

    /** Installer confirmation intent saved for foreground Activity launch (avoids Android 12–16 BAL blocks). */
    private val _confirmationIntent = MutableStateFlow<Intent?>(null)
    val confirmationIntent: StateFlow<Intent?> = _confirmationIntent.asStateFlow()

    @Volatile private var installerLaunched = false

    fun consumeConfirmationIntent(): Intent? = _confirmationIntent.value.also {
        if (it != null) {
            _confirmationIntent.value = null
            installerLaunched = true
        }
    }

    fun consumeInstallerLaunched(): Boolean = installerLaunched.also { installerLaunched = false }

    fun resetInstallState() {
        _installState.value = InstallState.Idle
        _confirmationIntent.value = null
        installerLaunched = false
    }

    /** Whether Android lets the app install apps; if not, [allowInstallsIntent] opens the switch. */
    fun canInstall(context: Context) = context.packageManager.canRequestPackageInstalls()

    fun allowInstallsIntent(context: Context) =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())

    private fun dir(context: Context) = File(context.cacheDir, "updates")
    private val VERSION_IN_NAME = Regex("""^(?:Wave|OpenTune)-v([0-9][0-9.]*)-[A-Za-z0-9_\-]+\.apk$""")

    /** The version an update APK's file name carries, like 1.2.0 in Wave-v1.2.0-arm64-v8a.apk
     * (releases before 1.2.0 were named OpenTune-v…). */
    internal fun versionOf(fileName: String): String? = VERSION_IN_NAME.find(fileName)?.groupValues?.get(1)

    /** Update APKs kept from earlier downloads, in bytes. */
    fun cachedBytes(context: Context): Long =
        dir(context).listFiles().orEmpty().sumOf { it.length() }

    /** Deletes every downloaded update APK. */
    fun deleteCached(context: Context): Boolean = dir(context).deleteRecursively()

    /** Returns the already-downloaded APK file for [release] if it exists and passes size checks. */
    fun cachedApkFor(context: Context, release: UpdateCheck.Release): File? {
        val apk = release.apk ?: return null
        val target = File(dir(context), apk.name)
        return target.takeIf { it.isFile && it.length() > 0 && (apk.bytes <= 0 || it.length() == apk.bytes) }
    }

    /** Copies the downloaded update APK into the public Downloads folder so it survives uninstalling an older differently-signed Wave. */
    fun saveToDownloads(context: Context, apk: File): String? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?"
            val relativePath = Environment.DIRECTORY_DOWNLOADS + "/"
            resolver.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                selection,
                arrayOf(apk.name, relativePath),
            )
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, apk.name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
            resolver.openOutputStream(uri)?.use { out ->
                apk.inputStream().use { it.copyTo(out) }
            } ?: return@runCatching null
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "Downloads/${apk.name}"
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dir.mkdirs()
            val outFile = File(dir, apk.name)
            apk.inputStream().use { input -> outFile.outputStream().use { input.copyTo(it) } }
            "Downloads/${apk.name}"
        }
    }.onFailure { Log.w(TAG, "Couldn't export update APK to Downloads", it) }.getOrNull()

    /** Deletes old update APKs other than [keepName] before starting a new update. */
    fun deleteOtherCached(context: Context, keepName: String?) {
        dir(context).listFiles().orEmpty()
            .filter { keepName == null || it.name != keepName }
            .forEach { it.delete() }
    }

    /** Fallback intent opening Android's standard package installer for a cached APK via FileProvider. */
    fun systemInstallIntent(context: Context, apk: File): Intent? = runCatching {
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.share", apk)
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }.getOrNull()

    /**
     * Deletes downloads this version no longer needs: the APK of the
     * version now installed (or an older one), and unfinished downloads.
     */
    fun clearInstalled(context: Context) {
        dir(context).listFiles().orEmpty().forEach { f ->
            val version = versionOf(f.name)
            if (version == null || !UpdateCheck.isNewer(version, BuildConfig.VERSION_NAME)) f.delete()
        }
    }

    /**
     * Downloads [release]'s APK into the cache, reporting 0..1 to
     * [onProgress]; checks it and returns the file. An APK already
     * downloaded for this release is used again without fetching it.
     */
    suspend fun download(context: Context, release: UpdateCheck.Release, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val apk = release.apk ?: throw IOException("This release has no APK for this phone")
        val dir = dir(context).apply { mkdirs() }
        // Only this release's APK is worth keeping.
        dir.listFiles().orEmpty().filter { it.name != apk.name }.forEach { it.delete() }
        val target = File(dir, apk.name)
        if (target.isFile && target.length() > 0 && (apk.bytes <= 0 || target.length() == apk.bytes)) {
            val listed = release.sums?.let { listedSum(it, apk.name) }
            if (listed == null || listed.equals(sha256(target), ignoreCase = true)) {
                onProgress(1f)
                return@withContext target
            }
            target.delete()
        }
        val part = File(dir, apk.name + ".part")
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            Http.client.newCall(Request.Builder().url(apk.url).build()).execute().use { r ->
                if (!r.isSuccessful) throw IOException("GitHub answered ${r.code}")
                val body = r.body ?: throw IOException("Empty download")
                val total = body.contentLength().takeIf { it > 0 } ?: apk.bytes
                body.byteStream().use { input ->
                    part.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            done += n
                            if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            // Cut short, with no checksum to catch it, it went to the installer and failed there.
            if (apk.bytes > 0 && part.length() != apk.bytes) {
                throw IOException("The download stopped before the end; try again")
            }
            val actual = digest.digest().hex()
            release.sums?.let { sums ->
                val listed = listedSum(sums, apk.name)
                if (listed != null && !listed.equals(actual, ignoreCase = true)) {
                    throw IOException("The download is damaged (checksum mismatch)")
                }
            }
            if (target.exists() && !target.delete()) throw IOException("Couldn't replace the previous download")
            if (!part.renameTo(target)) throw IOException("Couldn't save the download")
            target
        } catch (e: Throwable) {
            part.delete()
            throw e
        }
    }

    private fun listedSum(sums: UpdateCheck.Asset, fileName: String): String? =
        Http.client.newCall(Request.Builder().url(sums.url).cacheControl(okhttp3.CacheControl.FORCE_NETWORK).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Couldn't fetch the checksums (${r.code})")
            expectedSum(r.body?.string().orEmpty(), fileName)
        }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().hex()
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    /** The hash `sha256sum` lists for [fileName]. */
    internal fun expectedSum(sums: String, fileName: String): String? =
        sums.lineSequence().map { it.trim().split(Regex("\\s+"), limit = 2) }
            .firstOrNull { it.size == 2 && it[1].removePrefix("*") == fileName }
            ?.get(0)

    /**
     * Starts installing [apk]. Uses Android's PackageInstaller session API (with silent self-update
     * requested on Android 12+ and update ownership on Android 14+). Falls back automatically to the
     * FileProvider system installer intent if a device ROM refuses session creation.
     */
    fun install(context: Context, apk: File) {
        _installState.value = InstallState.Idle
        _confirmationIntent.value = null
        installerLaunched = false
        val appContext = context.applicationContext
        val installer = appContext.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(appContext.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                setRequestUpdateOwnership(true)
            }
        }
        var sessionId = -1
        try {
            sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val statusIntent = Intent(appContext, StatusReceiver::class.java).setPackage(appContext.packageName)
                val status = PendingIntent.getBroadcast(
                    appContext,
                    sessionId,
                    statusIntent,
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                session.commit(status.intentSender)
            }
        } catch (e: Exception) {
            if (sessionId >= 0) runCatching { installer.abandonSession(sessionId) }
            Log.w(TAG, "PackageInstaller session failed; falling back to system installer", e)
            val fallback = systemInstallIntent(appContext, apk)
            if (fallback != null) {
                _installState.value = InstallState.PendingConfirmation
                _confirmationIntent.value = fallback
                return
            }
            throw e
        }
    }

    /** The installer's answers: the confirmation to show, or why it failed. */
    class StatusReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    _installState.value = InstallState.PendingConfirmation
                    if (confirm != null) {
                        // Hand off exclusively to the foreground Activity (AppRoot) so OEM BAL limits
                        // never swallow the prompt and devices never double-launch it.
                        _confirmationIntent.value = confirm
                    }
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    _confirmationIntent.value = null
                    _installState.value = InstallState.Succeeded
                    UpdateCheck.onInstalled(context)
                }
                else -> {
                    _confirmationIntent.value = null
                    val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                    Log.w(TAG, "Install failed: $status $message")
                    val conflict = status == PackageInstaller.STATUS_FAILURE_CONFLICT || status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE
                    val text = when (status) {
                        PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                            "Different signing key — tap Save APK & uninstall, then reinstall from Downloads."
                        PackageInstaller.STATUS_FAILURE_ABORTED -> "Update cancelled"
                        PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough space for the update"
                        else -> "Update failed${message?.let { ": $it" } ?: ""}"
                    }
                    _installState.value = InstallState.Failed(text, signatureConflict = conflict)
                    Pills.error(text, context)
                }
            }
        }
    }

    /** Clears pending update prompts, notifications, and cached APKs immediately after an app update finishes. */
    class PackageReplacedReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                UpdateCheck.onInstalled(context)
                UpdateCheck.notifyUpdated(context)
            }
        }
    }
}
