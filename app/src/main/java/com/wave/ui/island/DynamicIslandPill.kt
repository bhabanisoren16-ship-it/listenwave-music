package com.wave.ui.island

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PorterDuff
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.toBitmap
import com.wave.ui.theme.AppIcons

/**
 * Controllable Dynamic Island capsule displayed over the top cutout/status bar area on Android.
 *
 * Compact state shows cover art, track title, and playing status; tapping expands into full
 * playback controls (Previous, Play/Pause, Next, SeekBar, Like, and Open Player).
 */
@SuppressLint("ViewConstructor")
internal class DynamicIslandPill(
    context: Context,
    maxExpandedWidthPx: Int,
    private val onExpandToggle: (Boolean) -> Unit,
    private val onPlayPause: () -> Unit,
    private val onPrevious: () -> Unit,
    private val onNext: () -> Unit,
    private val onToggleLike: () -> Unit,
    private val onSeekToFraction: (Float) -> Unit,
    private val onOpenPlayer: () -> Unit,
) : FrameLayout(context) {

    internal data class State(
        val mediaId: String,
        val title: String,
        val artist: String,
        val artworkUri: Uri?,
        val isPlaying: Boolean,
        val liked: Boolean,
        val durationMs: Long,
        val positionMs: Long,
    )

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    var expanded: Boolean = false
        private set

    private var seeking = false
    private var loadedArtUri: String? = null
    private var loadedBitmap: Bitmap? = null
    private var lastBoundId: String? = null
    private val hidePopSubtitle = Runnable { compactArtist.visibility = View.GONE }

    private val shellBg = GradientDrawable().apply {
        cornerRadius = 26f * density
        setColor(0xF50B0C10.toInt())
        setStroke(dp(1f).coerceAtLeast(1), 0x26FFFFFF)
    }

    // Compact container
    private val compactRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10f), dp(6f), dp(12f), dp(6f))
    }
    private val compactArt = roundedArtView(24f, 8f)
    private val compactTitle = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTextColor(0xFFFFFFFF.toInt())
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }
    private val compactArtist = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        setTextColor(0xB3FFFFFF.toInt())
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        visibility = View.GONE
    }
    private val compactTextStack = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(8f), 0, dp(8f), 0)
        addView(compactTitle)
        addView(compactArtist)
    }
    private val compactStateBtn = ImageButton(context).apply {
        background = null
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setColorFilter(0xFFFFFFFF.toInt(), PorterDuff.Mode.SRC_IN)
        setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        contentDescription = com.wave.i18n.Tr.t("Play or pause")
        setOnClickListener { onPlayPause() }
    }

    // Expanded container
    private val expandedCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
        visibility = View.GONE
    }
    private val expandedArt = roundedArtView(46f, 12f)
    private val expandedTitle = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(0xFFFFFFFF.toInt())
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }
    private val expandedArtist = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTextColor(0xB3FFFFFF.toInt())
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }
    private val likeBtn = actionIconButton(AppIcons.FavoriteBorder, 36f, 20f, "Like") { onToggleLike() }
    private val collapseBtn = actionIconButton(AppIcons.ExpandLess, 36f, 22f, "Collapse") { setExpanded(false) }

    private val posLabel = timeLabel()
    private val durLabel = timeLabel().apply { gravity = Gravity.END }
    private val seekBar = SeekBar(context).apply {
        max = 1000
        splitTrack = false
        setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        progressDrawable.setColorFilter(0xFFFFFFFF.toInt(), PorterDuff.Mode.SRC_IN)
        thumb?.setColorFilter(0xFFFFFFFF.toInt(), PorterDuff.Mode.SRC_IN)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && lastDurationMs > 0L) {
                    posLabel.text = formatTime((lastDurationMs * progress) / 1000L)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { seeking = true }
            override fun onStopTrackingTouch(sb: SeekBar?) {
                seeking = false
                onSeekToFraction(((sb?.progress ?: 0) / 1000f).coerceIn(0f, 1f))
            }
        })
    }
    private var lastDurationMs = 0L

    private val prevBtn = actionIconButton(AppIcons.SkipPrevious, 44f, 28f, "Previous") { onPrevious() }
    private val playPauseBtn = ImageButton(context).apply {
        val sz = dp(48f)
        layoutParams = LinearLayout.LayoutParams(sz, sz)
        background = GradientDrawable().apply {
            cornerRadius = 24f * density
            setColor(0xFFFFFFFF.toInt())
        }
        setColorFilter(0xFF0B0C10.toInt(), PorterDuff.Mode.SRC_IN)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val pad = dp(10f)
        setPadding(pad, pad, pad, pad)
        setImageResource(AppIcons.PlayArrow)
        contentDescription = com.wave.i18n.Tr.t("Play or pause")
        setOnClickListener { onPlayPause() }
    }
    private val nextBtn = actionIconButton(AppIcons.SkipNext, 44f, 28f, "Next") { onNext() }
    private val openBtn = actionIconButton(AppIcons.OpenInNew, 38f, 20f, "Open player") { onOpenPlayer() }

    init {
        background = shellBg
        elevation = 10f * density
        clipChildren = true
        clipToPadding = true

        compactRow.layoutParams = LayoutParams(dp(236f).coerceAtMost(maxExpandedWidthPx), LayoutParams.WRAP_CONTENT).apply {
            height = LayoutParams.WRAP_CONTENT
        }
        compactRow.minimumHeight = dp(40f)
        compactRow.addView(compactArt)
        compactRow.addView(compactTextStack, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        compactRow.addView(compactStateBtn, LinearLayout.LayoutParams(dp(28f), dp(28f)))
        addView(compactRow)

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), 0, dp(8f), 0)
            addView(expandedTitle)
            addView(expandedArtist, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2f)
            })
        }
        titleStack.setOnClickListener { onOpenPlayer() }
        expandedArt.setOnClickListener { onOpenPlayer() }
        headerRow.addView(expandedArt)
        headerRow.addView(titleStack, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(likeBtn)
        headerRow.addView(collapseBtn)

        val timeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(posLabel, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(durLabel, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }

        val controlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(4f), 0, 0)
            addView(openBtn)
            addView(prevBtn, LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { marginStart = dp(12f) })
            addView(playPauseBtn, LinearLayout.LayoutParams(dp(48f), dp(48f)).apply { marginStart = dp(12f); marginEnd = dp(12f) })
            addView(nextBtn, LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { marginEnd = dp(12f) })
            addView(View(context), LinearLayout.LayoutParams(dp(38f), dp(1f)))
        }

        expandedCol.layoutParams = LayoutParams(maxExpandedWidthPx, LayoutParams.WRAP_CONTENT)
        expandedCol.addView(headerRow)
        expandedCol.addView(seekBar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) })
        expandedCol.addView(timeRow)
        expandedCol.addView(controlsRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })
        addView(expandedCol)
    }

    fun setExpanded(expand: Boolean) {
        if (expanded == expand) return
        expanded = expand
        if (expand) {
            removeCallbacks(hidePopSubtitle)
            compactArtist.visibility = View.GONE
        }
        compactRow.visibility = if (expand) View.GONE else View.VISIBLE
        expandedCol.visibility = if (expand) View.VISIBLE else View.GONE
        shellBg.cornerRadius = (if (expand) 28f else 22f) * density
        onExpandToggle(expand)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hidePopSubtitle)
        super.onDetachedFromWindow()
    }

    fun bind(state: State) {
        compactTitle.text = state.title
        compactArtist.text = state.artist.ifBlank { com.wave.i18n.Tr.t("Unknown artist") }
        if (lastBoundId != state.mediaId) {
            lastBoundId = state.mediaId
            removeCallbacks(hidePopSubtitle)
            if (state.artist.isNotBlank() && !expanded) {
                compactArtist.visibility = View.VISIBLE
                postDelayed(hidePopSubtitle, 3_200L)
            } else {
                compactArtist.visibility = View.GONE
            }
        }
        expandedTitle.text = state.title
        expandedArtist.text = state.artist.ifBlank { com.wave.i18n.Tr.t("Unknown artist") }

        val playIcon = if (state.isPlaying) AppIcons.Pause else AppIcons.PlayArrow
        compactStateBtn.setImageResource(playIcon)
        playPauseBtn.setImageResource(playIcon)
        likeBtn.setImageResource(if (state.liked) AppIcons.Favorite else AppIcons.FavoriteBorder)
        likeBtn.setColorFilter(if (state.liked) 0xFFFF6B81.toInt() else 0xFFFFFFFF.toInt(), PorterDuff.Mode.SRC_IN)

        lastDurationMs = state.durationMs
        if (!seeking) {
            if (state.durationMs > 0L) {
                seekBar.isEnabled = true
                seekBar.progress = ((state.positionMs.toDouble() / state.durationMs.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
                posLabel.text = formatTime(state.positionMs)
                durLabel.text = formatTime(state.durationMs)
            } else {
                seekBar.isEnabled = false
                seekBar.progress = 0
                posLabel.text = "0:00"
                durLabel.text = "0:00"
            }
        }
        loadArtwork(state.artworkUri)
    }

    fun updateProgress(positionMs: Long, durationMs: Long) {
        lastDurationMs = durationMs
        if (seeking || !expanded) return
        if (durationMs > 0L) {
            seekBar.isEnabled = true
            seekBar.progress = ((positionMs.toDouble() / durationMs.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
            posLabel.text = formatTime(positionMs)
            durLabel.text = formatTime(durationMs)
        }
    }

    private fun loadArtwork(uri: Uri?) {
        val key = uri?.toString()
        if (key == loadedArtUri) {
            loadedBitmap?.let { bmp ->
                compactArt.setImageBitmap(bmp)
                expandedArt.setImageBitmap(bmp)
            }
            return
        }
        loadedArtUri = key
        loadedBitmap = null
        compactArt.setImageResource(AppIcons.MusicNote)
        expandedArt.setImageResource(AppIcons.MusicNote)
        if (uri == null) return

        val req = ImageRequest.Builder(context)
            .data(uri)
            .size(dp(64f))
            .precision(Precision.EXACT)
            .allowHardware(false)
            .target(onSuccess = { img ->
                if (loadedArtUri != key) return@target
                val bmp = img.toBitmap()
                loadedBitmap = bmp
                compactArt.setImageBitmap(bmp)
                expandedArt.setImageBitmap(bmp)
            })
            .build()
        SingletonImageLoader.get(context).enqueue(req)
    }

    private fun roundedArtView(sizeDp: Float, radiusDp: Float) = ImageView(context).apply {
        val sz = dp(sizeDp)
        layoutParams = LinearLayout.LayoutParams(sz, sz)
        scaleType = ImageView.ScaleType.CENTER_CROP
        clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radiusDp * density)
            }
        }
        background = GradientDrawable().apply {
            cornerRadius = radiusDp * density
            setColor(0xFF1E2028.toInt())
        }
        setImageResource(AppIcons.MusicNote)
    }

    private fun actionIconButton(resId: Int, boxDp: Float, iconDp: Float, label: String, onClick: () -> Unit) =
        ImageButton(context).apply {
            val sz = dp(boxDp)
            val pad = ((boxDp - iconDp) / 2f).coerceAtLeast(4f)
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            background = null
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
            setImageResource(resId)
            setColorFilter(0xFFFFFFFF.toInt(), PorterDuff.Mode.SRC_IN)
            contentDescription = com.wave.i18n.Tr.t(label)
            setOnClickListener { onClick() }
        }

    private fun timeLabel() = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTextColor(0x99FFFFFF.toInt())
        includeFontPadding = false
        text = "0:00"
    }

    private fun formatTime(ms: Long): String {
        val total = (ms / 1000L).coerceAtLeast(0L)
        val m = total / 60L
        val s = total % 60L
        return "%d:%02d".format(m, s)
    }
}
