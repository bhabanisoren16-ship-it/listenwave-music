package com.wave.ui.island

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.wave.data.library.LibraryStore
import com.wave.data.settings.AppSettings
import com.wave.playback.toSong
import com.wave.ui.Links
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Interactive Dynamic Island overlay for Android: shows a compact capsule at the top cutout/status
 * bar while music is playing outside the app (requiring "Display over other apps"), expanding on
 * tap into Play/Pause, Previous, Next, Seek, Like, and Open Player controls.
 */
object DynamicIsland {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var appContext: Context? = null
    private var startedActivities = 0
    private var dismissed = false
    private var window: WindowManager? = null
    private var pill: DynamicIslandPill? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var activePlayer: Player? = null
    private var installed = false

    private val progressTick = object : Runnable {
        override fun run() {
            val p = activePlayer
            val view = pill
            if (p != null && view != null && view.expanded) {
                view.updateProgress(p.currentPosition, p.duration)
                mainHandler.postDelayed(this, PROGRESS_TICK_MS)
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = refresh()
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = refresh()
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            dismissed = false
            refresh()
        }
        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) = refresh()
        override fun onPlaybackStateChanged(playbackState: Int) = refresh()
    }

    fun install(app: Application) {
        if (installed) return
        installed = true
        appContext = app.applicationContext

        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
                dismissed = false
                refresh()
            }
            override fun onActivityStopped(activity: Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                refresh()
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })

        scope.launch {
            combine(AppSettings.ui, LibraryStore.liked) { ui, _ -> ui.dynamicIsland }
                .collect { refresh() }
        }
    }

    fun allowed(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun permissionIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:${context.packageName}"))

    fun onPlayer(player: Player?) {
        mainHandler.post {
            if (activePlayer === player) {
                refresh()
                return@post
            }
            activePlayer?.removeListener(playerListener)
            activePlayer = player
            player?.addListener(playerListener)
            refresh()
        }
    }

    private fun refresh() {
        val ctx = appContext ?: return
        val p = activePlayer
        val item = p?.currentMediaItem
        val wanted = AppSettings.ui.value.dynamicIsland &&
            startedActivities == 0 &&
            !dismissed &&
            allowed(ctx) &&
            p != null &&
            item != null &&
            (p.isPlaying || p.playWhenReady || pill != null && p.playbackState != Player.STATE_IDLE && p.playbackState != Player.STATE_ENDED)

        if (!wanted || p == null || item == null) {
            remove()
            return
        }

        val view = pill ?: add(ctx) ?: return
        val meta = item.mediaMetadata
        val state = DynamicIslandPill.State(
            mediaId = item.mediaId,
            title = meta.title?.toString().orEmpty().ifBlank { com.wave.i18n.Tr.t("Wave") },
            artist = meta.artist?.toString().orEmpty(),
            artworkUri = meta.artworkUri,
            isPlaying = p.isPlaying || p.playWhenReady,
            liked = LibraryStore.isLiked(item.mediaId),
            durationMs = p.duration.takeIf { it > 0L } ?: meta.durationMs ?: 0L,
            positionMs = p.currentPosition.coerceAtLeast(0L),
        )
        view.bind(state)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun add(context: Context): DynamicIslandPill? {
        if (!allowed(context)) return null
        val wm = context.getSystemService(WindowManager::class.java) ?: return null
        val metrics = context.resources.displayMetrics
        val maxWidth = (metrics.widthPixels - (24 * metrics.density).toInt()).coerceAtMost((360 * metrics.density).toInt())
        val statusResId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val statusHeightPx = if (statusResId > 0) context.resources.getDimensionPixelSize(statusResId) else (32 * metrics.density).toInt()
        val cutoutRect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val cutout = wm.currentWindowMetrics.windowInsets.displayCutout
            val centerX = metrics.widthPixels / 2
            cutout?.boundingRects?.firstOrNull { r -> r.left <= centerX + r.width() && r.right >= centerX - r.width() }
        } else null
        val compactHeightPx = (32 * metrics.density).toInt()
        val compactY = if (cutoutRect != null && cutoutRect.height() > 0) {
            (cutoutRect.top + (cutoutRect.height() - compactHeightPx) / 2).coerceAtLeast((3 * metrics.density).toInt())
        } else {
            ((statusHeightPx - compactHeightPx) / 2).coerceAtLeast((4 * metrics.density).toInt())
        }
        val expandedY = maxOf(statusHeightPx + (4 * metrics.density).toInt(), (cutoutRect?.bottom ?: 0) + (4 * metrics.density).toInt())
        val compactX = if (cutoutRect != null) -(14 * metrics.density).toInt() else 0

        val view = DynamicIslandPill(
            context = context,
            maxExpandedWidthPx = maxWidth,
            onExpandToggle = { expanded ->
                mainHandler.removeCallbacks(progressTick)
                if (expanded) mainHandler.post(progressTick)
                pill?.let { p ->
                    layoutParams?.let { lp ->
                        lp.x = if (expanded) 0 else compactX
                        lp.y = if (expanded) expandedY else compactY
                        runCatching { wm.updateViewLayout(p, lp) }
                    }
                }
            },
            onPlayPause = {
                val p = activePlayer ?: return@DynamicIslandPill
                if (p.isPlaying || p.playWhenReady) p.pause()
                else {
                    if (p.playbackState == Player.STATE_IDLE) p.prepare()
                    p.play()
                }
            },
            onPrevious = {
                val p = activePlayer ?: return@DynamicIslandPill
                if (p.hasPreviousMediaItem()) p.seekToPrevious() else p.seekTo(0L)
            },
            onNext = {
                val p = activePlayer ?: return@DynamicIslandPill
                if (p.hasNextMediaItem()) p.seekToNext()
            },
            onToggleLike = {
                val song = activePlayer?.currentMediaItem?.toSong() ?: return@DynamicIslandPill
                LibraryStore.setLiked(song, !LibraryStore.isLiked(song.videoId))
            },
            onSeekToFraction = { frac ->
                val p = activePlayer ?: return@DynamicIslandPill
                val dur = p.duration
                if (dur > 0L) p.seekTo((dur * frac).toLong().coerceIn(0L, dur))
            },
            onOpenPlayer = {
                pill?.setExpanded(false)
                val intent = com.wave.data.AppHooks.openPlayer(context)
                runCatching { context.startActivity(intent) }
            },
        )

        cutoutRect?.let { r ->
            view.setCutoutGapPx(r.width() + (8 * metrics.density).toInt())
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = compactX
            y = compactY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        val swipeOut = 32f * metrics.density
        var downY = 0f
        var dragging = false
        view.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = ev.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.rawY - downY
                    if (!dragging && abs(dy) > slop) dragging = true
                    if (dragging && dy < 0f) {
                        view.translationY = dy.coerceAtLeast(-swipeOut * 1.4f)
                        view.alpha = (1f + dy / (swipeOut * 1.6f)).coerceIn(0.25f, 1f)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dy = ev.rawY - downY
                    if (dragging && dy <= -swipeOut) {
                        dismissed = true
                        remove()
                    } else if (!dragging) {
                        view.setExpanded(!view.expanded)
                    } else {
                        view.animate().translationY(0f).alpha(1f).setDuration(140).start()
                    }
                    true
                }
                else -> false
            }
        }

        if (runCatching { wm.addView(view, lp) }.isFailure) return null
        view.translationY = -44f * metrics.density
        view.alpha = 0f
        view.scaleX = 0.88f
        view.scaleY = 0.88f
        view.animate()
            .translationY(0f)
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(260L)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.05f))
            .start()
        window = wm
        layoutParams = lp
        pill = view
        return view
    }

    private fun remove() {
        mainHandler.removeCallbacks(progressTick)
        pill?.let { p -> runCatching { window?.removeView(p) } }
        pill = null
        layoutParams = null
        window = null
    }

    private const val PROGRESS_TICK_MS = 1_000L
}
