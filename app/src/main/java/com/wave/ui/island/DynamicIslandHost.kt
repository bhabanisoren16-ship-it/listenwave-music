package com.wave.ui.island

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.wave.data.library.LibraryStore
import com.wave.data.model.ROW_ART_PX
import com.wave.data.model.artworkAt
import com.wave.ui.PlayerViewModel
import com.wave.ui.components.Artwork
import com.wave.ui.theme.AppIcons
import com.wave.ui.theme.Icon
import com.wave.ui.theme.Text
import kotlinx.coroutines.delay

/**
 * Automatic in-app Dynamic Island capsule anchored at the top camera cutout/status bar space.
 * Appears as soon as playback starts without requiring manual settings toggles or overlay grants,
 * and offers a one-tap option to pin the island over all other apps when overlay permission is off.
 */
@Composable
internal fun DynamicIslandHost(
    vm: PlayerViewModel,
    visible: Boolean,
    onOpenPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val song by vm.currentSong.collectAsState()
    val playing by vm.isPlaying.collectAsState()
    val durationMs by vm.durationMs.collectAsState()
    val likedIds by LibraryStore.liked.collectAsState()
    val context = LocalContext.current

    var expanded by remember { mutableStateOf(false) }
    var dismissed by rememberSaveable { mutableStateOf(false) }
    var popping by remember { mutableStateOf(false) }
    var overlayAllowed by remember { mutableStateOf(DynamicIsland.allowed(context)) }
    var posMs by remember { mutableLongStateOf(0L) }
    var draggingSeek by remember { mutableStateOf(false) }
    var dragFrac by remember { mutableFloatStateOf(0f) }

    LifecycleResumeEffect(Unit) {
        overlayAllowed = DynamicIsland.allowed(context)
        onPauseOrDispose { }
    }

    LaunchedEffect(song?.videoId, playing) {
        if (song != null) {
            dismissed = false
            popping = true
            delay(3_000L)
            popping = false
        } else {
            popping = false
        }
    }

    LaunchedEffect(expanded, playing, song?.videoId) {
        if (!expanded) return@LaunchedEffect
        while (true) {
            if (!draggingSeek) posMs = vm.positionMs().coerceAtLeast(0L)
            delay(500L)
        }
    }

    val activeSong = song
    val show = visible && activeSong != null && !dismissed

    AnimatedVisibility(
        visible = show,
        enter = slideInVertically(spring(dampingRatio = 0.74f, stiffness = Spring.StiffnessMediumLow)) { -it } +
            scaleIn(initialScale = 0.86f, transformOrigin = TransformOrigin(0.5f, 0f)) +
            fadeIn(tween(180)),
        exit = slideOutVertically(tween(180)) { -it } +
            scaleOut(targetScale = 0.86f, transformOrigin = TransformOrigin(0.5f, 0f)) +
            fadeOut(tween(150)),
        modifier = modifier.padding(top = 6.dp, start = 12.dp, end = 12.dp),
    ) {
        if (activeSong != null) {
            val liked = likedIds.any { it.videoId == activeSong.videoId }
            val shape = RoundedCornerShape(if (expanded) 28.dp else 22.dp)
            var dragY = 0f

            Box(
                modifier = Modifier
                    .widthIn(
                        min = if (expanded) 300.dp else if (popping) 216.dp else 184.dp,
                        max = if (expanded) 360.dp else if (popping) 276.dp else 232.dp,
                    )
                    .clip(shape)
                    .background(Color(0xF50B0C10), shape)
                    .border(1.dp, Color(0x28FFFFFF), shape)
                    .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
                    .pointerInput(expanded) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                if (dragY < -48f) {
                                    expanded = false
                                    dismissed = true
                                } else if (dragY > 48f && !expanded) {
                                    expanded = true
                                    popping = false
                                }
                                dragY = 0f
                            },
                            onVerticalDrag = { _, amount -> dragY += amount },
                        )
                    }
                    .clickable(enabled = !expanded) {
                        expanded = true
                        popping = false
                    },
            ) {
                if (!expanded) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = if (popping) 7.dp else 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Artwork(
                            url = activeSong.thumbnailUrl.artworkAt(ROW_ART_PX),
                            modifier = Modifier.size(if (popping) 24.dp else 22.dp),
                            shape = RoundedCornerShape(7.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                activeSong.title,
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (popping && activeSong.artist.isNotBlank()) {
                                Text(
                                    activeSong.artist,
                                    color = Color(0xB3FFFFFF),
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                        if (playing) {
                            IslandEqualizer(Modifier.padding(end = 6.dp))
                        }
                        IconButton(
                            onClick = vm::togglePlayPause,
                            modifier = Modifier.size(26.dp),
                        ) {
                            Icon(
                                ImageVector.vectorResource(if (playing) AppIcons.Pause else AppIcons.PlayArrow),
                                contentDescription = if (playing) "Pause" else "Play",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Artwork(
                                url = activeSong.thumbnailUrl.artworkAt(ROW_ART_PX),
                                modifier = Modifier
                                    .size(44.dp)
                                    .clickable {
                                        expanded = false
                                        onOpenPlayer()
                                    },
                                shape = RoundedCornerShape(12.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable {
                                        expanded = false
                                        onOpenPlayer()
                                    },
                            ) {
                                Text(
                                    activeSong.title,
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    activeSong.artist,
                                    color = Color(0xB3FFFFFF),
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(
                                onClick = { LibraryStore.setLiked(activeSong, !liked) },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    ImageVector.vectorResource(if (liked) AppIcons.Favorite else AppIcons.FavoriteBorder),
                                    contentDescription = if (liked) "Remove from Liked" else "Like",
                                    tint = if (liked) Color(0xFFFF6B81) else Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(
                                onClick = { expanded = false },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    ImageVector.vectorResource(AppIcons.ExpandLess),
                                    contentDescription = "Collapse",
                                    tint = Color(0xCCFFFFFF),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }

                        if (durationMs > 0L) {
                            val shownFrac = if (draggingSeek) dragFrac else (posMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                            Column {
                                Slider(
                                    value = shownFrac,
                                    onValueChange = {
                                        draggingSeek = true
                                        dragFrac = it
                                    },
                                    onValueChangeFinished = {
                                        draggingSeek = false
                                        vm.seekTo((durationMs * dragFrac).toLong().coerceIn(0L, durationMs))
                                    },
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color.White,
                                        activeTrackColor = Color.White,
                                        inactiveTrackColor = Color(0x38FFFFFF),
                                    ),
                                    modifier = Modifier.fillMaxWidth().height(24.dp),
                                )
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(formatIslandTime(if (draggingSeek) (durationMs * dragFrac).toLong() else posMs), color = Color(0x99FFFFFF), fontSize = 11.sp)
                                    Text(formatIslandTime(durationMs), color = Color(0x99FFFFFF), fontSize = 11.sp)
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = {
                                expanded = false
                                onOpenPlayer()
                            }) {
                                Icon(ImageVector.vectorResource(AppIcons.OpenInNew), contentDescription = "Open player", tint = Color(0xCCFFFFFF), modifier = Modifier.size(20.dp))
                            }
                            IconButton(onClick = vm::skipPrevious) {
                                Icon(ImageVector.vectorResource(AppIcons.SkipPrevious), contentDescription = "Previous", tint = Color.White, modifier = Modifier.size(28.dp))
                            }
                            IconButton(
                                onClick = vm::togglePlayPause,
                                modifier = Modifier.size(46.dp).clip(CircleShape).background(Color.White),
                            ) {
                                Icon(
                                    ImageVector.vectorResource(if (playing) AppIcons.Pause else AppIcons.PlayArrow),
                                    contentDescription = if (playing) "Pause" else "Play",
                                    tint = Color(0xFF0B0C10),
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                            IconButton(onClick = vm::skipNext) {
                                Icon(ImageVector.vectorResource(AppIcons.SkipNext), contentDescription = "Next", tint = Color.White, modifier = Modifier.size(28.dp))
                            }
                            IconButton(onClick = {
                                expanded = false
                                dismissed = true
                            }) {
                                Icon(ImageVector.vectorResource(AppIcons.Close), contentDescription = "Hide", tint = Color(0xCCFFFFFF), modifier = Modifier.size(20.dp))
                            }
                        }

                        if (!overlayAllowed) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0x1FFFFFFF))
                                    .clickable {
                                        runCatching { context.startActivity(DynamicIsland.permissionIntent(context)) }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "Allow over other apps to keep outside Wave",
                                    color = Color(0xE6FFFFFF),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatIslandTime(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    return "%d:%02d".format(total / 60L, total % 60L)
}

@Composable
private fun IslandEqualizer(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "islandEq")
    val bar0 by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(380), RepeatMode.Reverse),
        label = "b0",
    )
    val bar1 by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.3f,
        animationSpec = infiniteRepeatable(tween(440), RepeatMode.Reverse),
        label = "b1",
    )
    val bar2 by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(tween(340), RepeatMode.Reverse),
        label = "b2",
    )
    Row(
        modifier = modifier.height(14.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOf(bar0, bar1, bar2).forEach { frac ->
            Box(
                Modifier
                    .width(2.5.dp)
                    .height((12.dp * frac).coerceAtLeast(4.dp))
                    .clip(CircleShape)
                    .background(Color(0xFFFF5A65)),
            )
        }
    }
}
