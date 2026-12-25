package com.wave.ui.island

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.SystemClock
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
import kotlin.math.sin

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

    private val shellBg = GradientDrawable().apply {
        cornerRadius = 20f * density
        setColor(0xFF000000.toInt())
        setStroke(dp(1f).coerceAtLeast(1), 0x22FFFFFF)
    }

    // Compact container: [Artwork] [Cutout Gap] [Cyan Waveform ||||..]
    private val compactRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6f), dp(5f), dp(8f), dp(5f))
    }
    private val compactArt = roundedArtView(22f, 6f)
    private val cutoutSpacer = View(context)
    private val compactWaveform = IslandWaveformView(context)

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

        compactRow.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        compactRow.minimumHeight = dp(32f)
        compactRow.addView(compactArt)
        compactRow.addView(cutoutSpacer, LinearLayout.LayoutParams(dp(34f), dp(1f)))
        compactRow.addView(compactWaveform, LinearLayout.LayoutParams(dp(26f), dp(16f)))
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

    fun setCutoutGapPx(gapPx: Int) {
        val lp = cutoutSpacer.layoutParams ?: return
        val target = gapPx.coerceIn(dp(28f), dp(72f))
        if (lp.width != target) {
            lp.width = target
            cutoutSpacer.layoutParams = lp
        }
    }

    fun setExpanded(expand: Boolean) {
        if (expanded == expand) return
        expanded = expand
        compactRow.visibility = if (expand) View.GONE else View.VISIBLE
        expandedCol.visibility = if (expand) View.VISIBLE else View.GONE
        shellBg.cornerRadius = (if (expand) 28f else 20f) * density
        onExpandToggle(expand)
    }

    fun bind(state: State) {
        compactWaveform.setPlaying(state.isPlaying)
        expandedTitle.text = state.title
        expandedArtist.text = state.artist.ifBlank { com.wave.i18n.Tr.t("Unknown artist") }

        val playIcon = if (state.isPlaying) AppIcons.Pause else AppIcons.PlayArrow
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

    private class IslandWaveformView(context: Context) : View(context) {
        private val d = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF00E5FF.toInt()
            style = Paint.Style.FILL
        }
        private val barRect = RectF()
        private var playing = false

        fun setPlaying(active: Boolean) {
            if (playing == active) return
            playing = active
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val count = 6
            val barW = 2.1f * d
            val gap = 2.0f * d
            val totalW = count * barW + (count - 1) * gap
            var x = (w - totalW) / 2f
            val cy = h / 2f
            val t = SystemClock.uptimeMillis() / 1000.0
            val maxH = 13.5f * d
            val minH = 2.2f * d
            val radius = barW / 2f

            for (i in 0 until count) {
                val frac = if (!playing) {
                    if (i < 4) 0.28f else 0.16f
                } else {
                    val phase = sin(t * 7.2 + i * 1.45).toFloat() * 0.5f + 0.5f
                    if (i < 4) 0.36f + 0.64f * phase else 0.16f + 0.22f * phase
                }
                val bh = (maxH * frac).coerceAtLeast(minH)
                barRect.set(x, cy - bh / 2f, x + barW, cy + bh / 2f)
                canvas.drawRoundRect(barRect, radius, radius, paint)
                x += barW + gap
            }
            if (playing && isAttachedToWindow) {
                postInvalidateOnAnimation()
            }
        }
    }
}
