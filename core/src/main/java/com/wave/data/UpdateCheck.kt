package com.wave.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.wave.core.BuildConfig
import com.wave.data.DebugLog as Log
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.Request

/**
 * Whether a newer Wave is published on GitHub Releases, and which of its
 * APKs fits this phone.
 *
 * GitHub's API allows 60 requests an hour from one address, and on mobile
 * data many phones share one, so it often says no. Then the latest release
 * is read from where github.com/…/releases/latest redirects to, which has no
 * such limit, and the APK's address is built from the release's file names.
 */
object UpdateCheck {
    private const val SITE_LIST = "https://listenwave.vercel.app/releases.json"
    private const val LATEST = "https://api.github.com/repos/bhabanisoren16-ship-it/listenwave-music/releases/latest"
    private const val LATEST_PAGE = "https://github.com/bhabanisoren16-ship-it/listenwave-music/releases/latest"
    private const val DOWNLOADS = "https://github.com/bhabanisoren16-ship-it/listenwave-music/releases/download"
    const val RELEASES_PAGE = "https://github.com/bhabanisoren16-ship-it/listenwave-music/releases"
    /** How often the automatic check goes online, at most. */
    private const val AUTO_EVERY_MS = 15L * 60 * 1000
    /**
     * How often it goes online while a found release is waiting: on a day
     * with several releases, the one offered should be the newest, not the
     * first one this phone happened to see.
     */
    private const val RECHECK_FOUND_MS = 10L * 60 * 1000
    /** The processors releases carry their own APK for; anything else gets the universal one. */
    private val BUILT_FOR = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
    private val TAG_IN_URL = Regex("""/releases/tag/v?([0-9][0-9A-Za-z.\-]*)$""")

    /** One file attached to a release. */
    data class Asset(val name: String, val url: String, val bytes: Long)

    data class Release(
        val version: String,
        val page: String,
        val notes: String,
        /** The APK for this phone's processor, or the universal one; null when neither is attached. */
        val apk: Asset?,
        /** SHA256SUMS.txt, when the release has one. */
        val sums: Asset?,
    )

    sealed interface Result {
        data class Newer(val release: Release) : Result
        data object UpToDate : Result
        data object NoReleases : Result
        data class Failed(val reason: String) : Result
    }

    suspend fun check(): Result = withContext(Dispatchers.IO) {
        val abis = Build.SUPPORTED_ABIS.toList()
        val live = okhttp3.CacheControl.FORCE_NETWORK
        val fromSite = runCatching {
            Http.client.newCall(Request.Builder().url(SITE_LIST).cacheControl(live).build()).execute().use { r ->
                if (!r.isSuccessful) return@use Result.Failed("Site answered ${r.code}")
                val release = newestFromFeed(Json.parseToJsonElement(r.body?.string().orEmpty()).jsonArray, abis)
                    ?: return@use Result.NoReleases
                compare(release)
            }
        }.getOrElse { Result.Failed(it.message ?: "No connection") }
        val fromApi = runCatching {
            Http.client.newCall(
                Request.Builder().url(LATEST).cacheControl(live).header("Accept", "application/vnd.github+json").build(),
            ).execute().use { r ->
                if (r.code == 404) return@use Result.NoReleases
                if (!r.isSuccessful) return@use Result.Failed("GitHub answered ${r.code}")
                val release = parse(Json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject, abis)
                    ?: return@use Result.NoReleases
                compare(release)
            }
        }.getOrElse { Result.Failed(it.message ?: "No connection") }
        val fromGitHub = if (fromApi !is Result.Failed) fromApi else {
            // The API said no (usually its hourly limit); the release page's redirect has none.
            Log.w(TAG, "Release API failed (${fromApi.reason}); reading the releases page")
            runCatching {
                Http.client.newCall(Request.Builder().url(LATEST_PAGE).cacheControl(live).build()).execute().use { r ->
                    if (!r.isSuccessful) return@use Result.Failed("GitHub answered ${r.code}")
                    val release = fromPage(r.request.url.toString(), abis) ?: return@use Result.NoReleases
                    compare(release)
                }
            }.getOrElse { fromApi }
        }
        pickBestResult(fromSite, fromGitHub)
    }

    internal fun pickBestResult(first: Result, second: Result): Result {
        val candidates = listOf(first, second).filterIsInstance<Result.Newer>()
        if (candidates.isNotEmpty()) {
            return candidates.maxWithOrNull { a, b ->
                when {
                    isNewer(a.release.version, b.release.version) -> 1
                    isNewer(b.release.version, a.release.version) -> -1
                    // Prefer the copy that carries full notes and exact file byte size.
                    a.release.notes.isNotBlank() && b.release.notes.isBlank() -> 1
                    (a.release.apk?.bytes ?: 0L) > (b.release.apk?.bytes ?: 0L) -> 1
                    else -> -1
                }
            }!!
        }
        return when {
            first is Result.UpToDate || second is Result.UpToDate -> Result.UpToDate
            first is Result.NoReleases || second is Result.NoReleases -> Result.NoReleases
            else -> if (first is Result.Failed) first else second
        }
    }

    internal fun newestFromFeed(array: JsonArray, abis: List<String>): Release? =
        array.mapNotNull { it as? JsonObject }
            .filter { r ->
                val draft = (r["draft"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() == true
                val pre = (r["prerelease"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() == true
                !draft && !pre
            }
            .mapNotNull { obj ->
                val rel = parse(obj, abis) ?: return@mapNotNull null
                if (rel.apk == null || rel.version.firstOrNull()?.isDigit() != true) return@mapNotNull null
                val highlights = (obj["highlights"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    ?.takeIf { it.isNotEmpty() }
                    ?.joinToString("\n") { "• $it" }
                if (highlights != null && rel.notes.isBlank()) rel.copy(notes = highlights) else rel
            }
            .maxWithOrNull { a, b -> if (isNewer(a.version, b.version)) 1 else if (isNewer(b.version, a.version)) -1 else 0 }

    private fun compare(release: Release): Result =
        if (isNewer(release.version, BuildConfig.VERSION_NAME)) Result.Newer(release) else Result.UpToDate

    private val _pending = MutableStateFlow<Release?>(null)
    /**
     * A newer release than this one, known from the last check, including
     * one the user said "not now" to. Shown as a dot until it's installed.
     */
    val pending: StateFlow<Release?> = _pending.asStateFlow()

    private val _lastCheckedAt = MutableStateFlow(0L)
    val lastCheckedAt: StateFlow<Long> = _lastCheckedAt.asStateFlow()

    /** Reads the pending release a past check remembered, at start. */
    fun init(context: Context) {
        val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
        val known = found(prefs)
        if (known == null || !isNewer(known.version, BuildConfig.VERSION_NAME)) {
            forget(context, prefs)
        } else {
            _pending.value = known
        }
        _lastCheckedAt.value = prefs.getLong("checkedAt", 0L)
        Updater.clearInstalled(context)
    }

    /** Clears pending update state and cancels any update notification once an update is installed. */
    fun onInstalled(context: Context) {
        val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
        found(prefs)?.let { recordInstalled(prefs, it) }
        forget(context, prefs)
        Updater.clearInstalled(context)
        UpdateLock.init(context)
    }

    /** Saves the release notes of the update about to be installed so "What's new" can show them after restart. */
    fun recordInstalling(context: Context, release: Release) {
        val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
        recordInstalled(prefs, release)
    }

    /** Returns GitHub release notes cached for [version] when it was installed via the in-app updater. */
    fun installedNotes(context: Context, version: String): String {
        val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
        val storedVersion = prefs.getString(K_INSTALLED_VERSION, null) ?: return ""
        if (storedVersion != version) return ""
        return prefs.getString(K_INSTALLED_NOTES, "").orEmpty()
    }

    private fun recordInstalled(prefs: android.content.SharedPreferences, release: Release) {
        if (release.notes.isBlank()) return
        prefs.edit {
            putString(K_INSTALLED_VERSION, release.version)
            putString(K_INSTALLED_NOTES, release.notes)
        }
    }

    /** Dismisses any posted update notification from Android's notification shade. */
    fun clearNotification(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(CHANNEL.hashCode()) }
    }

    /** Dismisses any post-update confirmation notification once the user sees what's new. */
    fun clearUpdatedNotification(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(UPDATED_NOTIFY_ID) }
    }

    /** Announces right after an app update that the latest version and its changes are installed. */
    fun notifyUpdated(context: Context) {
        if (!com.wave.data.releases.NewReleases.canNotify(context)) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, com.wave.i18n.Tr.t("App updates"), NotificationManager.IMPORTANCE_DEFAULT))
        }
        val notes = BuildConfig.CHANGELOG.ifBlank { installedNotes(context, BuildConfig.VERSION_NAME) }
        val summary = notificationSummary(notes)
        val firstLine = summary.lineSequence().firstOrNull().orEmpty()
        val open = PendingIntent.getActivity(
            context, UPDATED_NOTIFY_ID,
            AppHooks.openApp(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(com.wave.core.R.drawable.ic_stat_wave)
            .setContentTitle(com.wave.i18n.Tr.f("Updated to Wave {0}", BuildConfig.VERSION_NAME))
            .setContentText(if (firstLine.isNotBlank()) firstLine else com.wave.i18n.Tr.t("Tap to see what's new"))
            .setContentIntent(open)
            .setAutoCancel(true)
        if (summary.isNotBlank()) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(summary))
        }
        try {
            NotificationManagerCompat.from(context).notify(UPDATED_NOTIFY_ID, builder.build())
        } catch (e: SecurityException) {
            Log.w(TAG, "Not allowed to notify", e)
        }
    }

    /**
     * [release], or a newer one published since it was found, so the
     * update installed is the latest even when it was found hours ago.
     */
    suspend fun newest(context: Context, release: Release): Release {
        val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong("checkedAt", 0) < 2 * 60 * 1000L) return release
        val fresh = (checkNow(context) as? Result.Newer)?.release ?: return release
        return if (isNewer(fresh.version, release.version)) fresh else release
    }

    /** A check made from settings: remembered like the automatic one, so the dot agrees with it. */
    suspend fun checkNow(context: Context): Result {
        val result = check()
        val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
        if (result !is Result.Failed) {
            val now = System.currentTimeMillis()
            prefs.edit { putLong("checkedAt", now) }
            _lastCheckedAt.value = now
        }
        when (result) {
            is Result.Newer -> remember(prefs, result.release)
            Result.UpToDate, Result.NoReleases -> forget(context, prefs)
            is Result.Failed -> Unit
        }
        return result
    }

    /**
     * The release that github.com/…/releases/latest led to ([finalUrl] ends
     * in /releases/tag/vX.Y.Z), with its files' addresses built from the
     * names every release uses. Sizes and notes aren't known this way.
     */
    internal fun fromPage(finalUrl: String, abis: List<String>): Release? {
        val clean = finalUrl.substringBefore('?')
        val version = TAG_IN_URL.find(clean)?.groupValues?.get(1) ?: return null
        val releasesRoot = clean.substringBefore("/tag/").takeIf { it.contains("/releases") } ?: RELEASES_PAGE
        val repoRoot = releasesRoot.substringBefore("/releases")
        val abi = abis.firstOrNull { it in BUILT_FOR } ?: "universal"
        val name = when (abi) {
            "arm64-v8a" -> "Wave-v$version-Android-Phone-64bit-arm64-v8a.apk"
            "armeabi-v7a" -> "Wave-v$version-Android-Phone-32bit-armeabi-v7a.apk"
            "x86_64" -> "Wave-v$version-Android-Emulator-Chromebook-x86_64.apk"
            else -> "Wave-v$version-Android-All-Devices-universal.apk"
        }
        val downloadsBase = if (repoRoot.startsWith("http")) "$repoRoot/releases/download" else DOWNLOADS
        return Release(
            version = version,
            page = "$releasesRoot/tag/v$version",
            notes = "",
            apk = Asset(name, "$downloadsBase/v$version/$name", 0),
            sums = Asset("SHA256SUMS.txt", "$downloadsBase/v$version/SHA256SUMS.txt", 0),
        )
    }

    /**
     * The automatic check: online at most every few hours, otherwise the
     * newer release a recent check found (in the app or in the background),
     * so a release found while the app was closed is still offered when it
     * opens. Null when there's nothing newer, or the user said "not now" to it.
     */
    suspend fun checkIfDue(context: Context): Release? {
        val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val every = if (found(prefs) != null) RECHECK_FOUND_MS else AUTO_EVERY_MS
        if (now - prefs.getLong("checkedAt", 0) >= every) {
            val result = check()
            if (result !is Result.Failed) {
                prefs.edit { putLong("checkedAt", now) }
                _lastCheckedAt.value = now
            }
            when (result) {
                is Result.Newer -> remember(prefs, result.release)
                Result.UpToDate, Result.NoReleases -> forget(context, prefs)
                is Result.Failed -> Log.w(TAG, "Update check failed: ${result.reason}")
            }
        }
        val release = found(prefs)?.takeIf { isNewer(it.version, BuildConfig.VERSION_NAME) } ?: run {
            clearNotification(context)
            return null
        }
        _pending.value = release
        // A version the user said "not now" to isn't offered again until the next one.
        if (prefs.getString("skipped", null) == release.version) return null
        notifyIfNeeded(context, prefs, release)
        return release
    }

    fun skip(context: Context, version: String) {
        context.getSharedPreferences("updates", Context.MODE_PRIVATE).edit { putString("skipped", version) }
        clearNotification(context)
    }

    private const val TAG = "UpdateCheck"
    private const val K_FOUND = "found"
    private const val K_INSTALLED_VERSION = "installed_version"
    private const val K_INSTALLED_NOTES = "installed_notes"

    private fun remember(prefs: android.content.SharedPreferences, r: Release) {
        // Never step back: a slower path (the releases page) can lag behind the API,
        // while allowing richer notes / file size to enrich the same known version.
        val known = found(prefs)
        if (known != null && isNewer(known.version, r.version)) return
        val merged = if (known != null && known.version == r.version) {
            r.copy(
                notes = r.notes.ifBlank { known.notes },
                apk = r.apk?.takeIf { it.bytes > 0 || known.apk == null } ?: known.apk,
                sums = r.sums ?: known.sums,
            )
        } else r
        prefs.edit {
            putString(K_FOUND, listOf(merged.version, merged.page, merged.notes, merged.apk?.name, merged.apk?.url, merged.apk?.bytes, merged.sums?.url).joinToString(SEP) { it?.toString().orEmpty() })
        }
        _pending.value = merged
    }

    private fun forget(context: Context, prefs: android.content.SharedPreferences) {
        prefs.edit {
            remove(K_FOUND)
            remove("notified")
            remove("skipped")
        }
        _pending.value = null
        clearNotification(context)
    }

    private fun found(prefs: android.content.SharedPreferences): Release? {
        val f = prefs.getString(K_FOUND, null)?.split(SEP) ?: return null
        if (f.size < 7) return null
        return Release(
            version = f[0],
            page = f[1],
            notes = f[2],
            apk = if (f[3].isNotEmpty() && f[4].isNotEmpty()) Asset(f[3], f[4], f[5].toLongOrNull() ?: 0) else null,
            sums = f[6].takeIf { it.isNotEmpty() }?.let { Asset("SHA256SUMS.txt", it, 0) },
        )
    }

    /** Joins a remembered release's fields; not a character release notes contain. */
    private const val SEP = "\u001F"

    /** Background checks, once an hour while automatic checks are on. */
    fun schedule(context: Context) {
        val work = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
        if (!com.wave.data.settings.AppSettings.ui.value.checkForUpdates) {
            work.cancelUniqueWork(WORK)
            return
        }
        val request = PeriodicWorkRequestBuilder<Worker>(1, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(5, TimeUnit.MINUTES)
            .build()
        work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    private const val WORK = "update-check"
    private const val CHANNEL = "updates"
    private const val UPDATED_NOTIFY_ID = 73001

    /** Checks in the background and, when there's a new version, says so in a notification with an Update button. */
    class Worker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): androidx.work.ListenableWorker.Result {
            if (!com.wave.data.settings.AppSettings.ui.value.checkForUpdates) return androidx.work.ListenableWorker.Result.success()
            val prefs = applicationContext.getSharedPreferences("updates", Context.MODE_PRIVATE)
            val release = checkIfDue(applicationContext) ?: return androidx.work.ListenableWorker.Result.success()
            notifyIfNeeded(applicationContext, prefs, release)
            return androidx.work.ListenableWorker.Result.success()
        }
    }

    private fun notifyIfNeeded(context: Context, prefs: android.content.SharedPreferences, release: Release) {
        val token = "${release.version}:${release.notes.hashCode()}"
        if (prefs.getString("notified", null) == token) return
        if (prefs.getString("skipped", null) == release.version) return
        notify(context, release)
        prefs.edit { putString("notified", token) }
    }

    /** Formats release notes cleanly for notification summary / BigTextStyle and in-app banners. */
    fun notificationSummary(notes: String, maxLines: Int = 4): String =
        notes.lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.startsWith("**What's new", ignoreCase = true) }
            .map { it.trimStart('#').replace("**", "").trim() }
            .filter { it.isNotBlank() }
            .take(maxLines)
            .joinToString("\n")

    internal fun notify(context: Context, release: Release) {
        if (!com.wave.data.releases.NewReleases.canNotify(context)) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, com.wave.i18n.Tr.t("App updates"), NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = PendingIntent.getActivity(
            context, CHANNEL.hashCode(),
            AppHooks.openUpdates(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val summary = notificationSummary(release.notes)
        val firstLine = summary.lineSequence().firstOrNull().orEmpty()
        val shortText = if (firstLine.isNotBlank()) firstLine else com.wave.i18n.Tr.f("Tap to update from {0}", BuildConfig.VERSION_NAME)
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(com.wave.core.R.drawable.ic_stat_wave)
            .setContentTitle(com.wave.i18n.Tr.f("Wave {0} is out", release.version))
            .setContentText(shortText)
            .setContentIntent(open)
            .addAction(com.wave.core.R.drawable.ic_stat_wave, com.wave.i18n.Tr.t("Update"), open)
            .setAutoCancel(true)
        if (summary.isNotBlank()) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(summary))
        }
        try {
            NotificationManagerCompat.from(context).notify(CHANNEL.hashCode(), builder.build())
        } catch (e: SecurityException) {
            Log.w(TAG, "Not allowed to notify", e)
        }
    }

    /** A GitHub release object, with the APK picked for [abis] (most preferred first). */
    internal fun parse(obj: JsonObject, abis: List<String>): Release? {
        val tag = obj.str("tag_name")?.removePrefix("v") ?: return null
        val assets = (obj["assets"] as? JsonArray).orEmpty().mapNotNull { a ->
            val o = a as? JsonObject ?: return@mapNotNull null
            Asset(
                name = o.str("name") ?: return@mapNotNull null,
                url = o.str("browser_download_url") ?: return@mapNotNull null,
                bytes = (o["size"] as? JsonPrimitive)?.longOrNull ?: 0,
            )
        }
        val apks = assets.filter { it.name.endsWith(".apk") }
        val apk = abis.firstNotNullOfOrNull { abi -> apks.firstOrNull { it.name.endsWith("-$abi.apk") } }
            ?: apks.firstOrNull { it.name.endsWith("-universal.apk") }
        return Release(
            version = tag,
            page = obj.str("html_url") ?: RELEASES_PAGE,
            notes = obj.str("body").orEmpty(),
            apk = apk,
            sums = assets.firstOrNull { it.name.startsWith("SHA256SUMS") },
        )
    }

    /** Compares dotted versions number by number: 1.10 is newer than 1.9. */
    fun isNewer(candidate: String, current: String): Boolean {
        val a = candidate.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
}
