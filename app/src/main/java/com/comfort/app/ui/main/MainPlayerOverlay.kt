package com.comfort.app.ui.main

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.comfort.app.music.MusicState
import com.comfort.app.ui.music.CoverFlight
import com.comfort.app.ui.music.CoverFlightOverlay
import com.comfort.app.ui.music.MiniPlayer
import com.comfort.app.ui.music.NowPlayingScreen
import com.comfort.app.ui.music.openBackdropAlpha
import com.comfort.app.ui.music.openControlsAlpha
import com.comfort.app.ui.viewer.ViewerOrigin
import kotlinx.coroutines.delay

internal enum class PlayerOpenMode { COVER_FLIGHT, FIRST_FALLBACK, SLIDE_UP }

// Just above the navigation pill (or the bottom edge, beside a rail), on every page.
@Composable
internal fun BoxScope.MainMiniPlayerHost(
    showMiniPlayer: Boolean,
    showNowPlaying: Boolean,
    playerDragged: Boolean,
    miniPlayerNext: Boolean,
    miniPlayerByPage: Boolean,
    useNavRail: Boolean,
    selectedTab: Int,
    outgoingTab: Int?,
    tabBack: BackRevealState,
    onOpen: () -> Unit,
) {
    AnimatedVisibility(
        // Also under Now Playing while it's dragged down towards it, there as the player fades.
        visible = showMiniPlayer || (showNowPlaying && playerDragged && miniPlayerNext),
        // Shown by the page: it fades in with the page itself (the alpha below), nothing of its own.
        // Or there at once under the closing player, when its cover flies into this one.
        enter = if (miniPlayerByPage || showNowPlaying || CoverFlight.flight != null) EnterTransition.None
            else slideInVertically { it } + fadeIn(),
        // Gone at once: it has already faded with the page (the alpha below). A fade of its own,
        // started as the page change ended, brought it back at full for a moment first.
        exit = if (miniPlayerByPage || showNowPlaying) ExitTransition.None
            else slideOutVertically { it } + fadeOut(),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = navBarOnlyClearance() - if (useNavRail) 0.dp else 8.dp)
            .padding(horizontal = 16.dp)
            .widthIn(max = CONTENT_MAX_WIDTH)
            // Library-only (miniPlayerByPage): it fades with the Library page, frame for frame, as
            // Home is opened or a back swipe drags it — it stayed up over Home for ~200 ms before,
            // since the page counts as left only once that transition is over.
            // Read as it's drawn: in the frame the page change lands, it's no longer the Library
            // and draws nothing, though it's only removed in the next frame (it flashed back).
            // Leaving the Library for another tab (Settings): that page fades in over it, so this
            // fades out as it does, rather than going before the Library has.
            .graphicsLayer {
                if (miniPlayerByPage) alpha = when {
                    selectedTab == 1 -> tabBack.frontAlpha.value
                    outgoingTab == 1 -> 1f - tabBack.frontAlpha.value
                    else -> 0f
                }
            },
    ) {
        MiniPlayer(onOpen = onOpen)
    }
}

// The music player's full screen, over everything. Pre-composed once a song is loaded (after
// a short idle delay so cold startup on Home stays fast) and kept warm while hidden — opening
// then skips the ~100ms composition/lyrics/SmallBlur stall and slides up smoothly from rest.
@Composable
internal fun MainNowPlayingOverlay(
    showNowPlaying: Boolean,
    music: MusicState,
    playerOpenMode: PlayerOpenMode,
    playerReducedMotion: Boolean,
    isMediaViewerOpen: () -> Boolean,
    awaitIdleForPrewarm: suspend () -> Unit,
    onPlayerOpenModeChange: (PlayerOpenMode) -> Unit,
    onPlayerSettledChange: (Boolean) -> Unit,
    onPlayerDraggedChange: (Boolean) -> Unit,
    onCloseNowPlaying: () -> Unit,
) {
    val latestShowNowPlaying by rememberUpdatedState(showNowPlaying)
    val latestMusic by rememberUpdatedState(music)
    val latestPlayerOpenMode by rememberUpdatedState(playerOpenMode)
    val latestPlayerReducedMotion by rememberUpdatedState(playerReducedMotion)
    val latestIsMediaViewerOpen by rememberUpdatedState(isMediaViewerOpen)
    val latestAwaitIdleForPrewarm by rememberUpdatedState(awaitIdleForPrewarm)

    var playerPrewarmed by remember { mutableStateOf(false) }
    // Pre-warm NowPlayingScreen once a song is loaded, or once the app is idle after launch,
    // waiting until no tab switch or Library scroll is in flight so it never stalls Library.
    LaunchedEffect(music.song != null) {
        if (music.song != null && !playerPrewarmed) {
            delay(350)
            latestAwaitIdleForPrewarm()
            playerPrewarmed = true
        }
    }
    LaunchedEffect(Unit) {
        if (!playerPrewarmed) {
            delay(1_300)
            latestAwaitIdleForPrewarm()
            playerPrewarmed = true
        }
    }
    val playerOpenProgress = remember { Animatable(0f) }
    var playerClosingWithFlight by remember { mutableStateOf(false) }
    val playerTargetOpen = showNowPlaying && music.song != null
    LaunchedEffect(playerTargetOpen) {
        if (playerTargetOpen) {
            playerClosingWithFlight = false
            playerPrewarmed = true
            when (latestPlayerOpenMode) {
                PlayerOpenMode.COVER_FLIGHT -> {
                    try {
                        // Hold cleanly at p = 0 (cover sitting pixel-matched over the tapped card)
                        // until sheetCover is measured and two consecutive frames land on time
                        // (capped at 150 ms) so cold first-song setup never eats the lift-off frames.
                        var last = withFrameNanos { it }
                        val holdUntil = last + 150_000_000L
                        var onTime = 0
                        while ((CoverFlight.sheetCover == null || onTime < 2) && last < holdUntil) {
                            val now = withFrameNanos { it }
                            onTime = if (now - last < 20_000_000L) onTime + 1 else 0
                            last = now
                        }
                        if (CoverFlight.sheetCover != null && CoverFlight.openingFlight != null) {
                            // FastOutSlowInEasing (matching the Media Viewer's growth curve): an even
                            // start lets the eye clearly see the cover lift out of the Library card
                            // before gliding smoothly into Now Playing's cover position.
                            playerOpenProgress.animateTo(
                                targetValue = 1f,
                                animationSpec = tween(
                                    durationMillis = 440,
                                    easing = FastOutSlowInEasing,
                                ),
                            ) {
                                CoverFlight.openingProgress = value
                            }
                        } else {
                            // Graceful fallback if destination cover wasn't measured yet.
                            CoverFlight.finishOpen()
                            if (!latestIsMediaViewerOpen()) ViewerOrigin.closed()
                            onPlayerOpenModeChange(PlayerOpenMode.FIRST_FALLBACK)
                            playerOpenProgress.animateTo(
                                targetValue = 1f,
                                animationSpec = tween(
                                    durationMillis = if (latestPlayerReducedMotion) 180 else 340,
                                    easing = CubicBezierEasing(0.2f, 0f, 0f, 1f),
                                ),
                            )
                        }
                    } finally {
                        CoverFlight.finishOpen()
                        if (!latestIsMediaViewerOpen()) ViewerOrigin.closed()
                    }
                }
                PlayerOpenMode.FIRST_FALLBACK -> {
                    CoverFlight.finishOpen()
                    withFrameNanos { it }
                    playerOpenProgress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = if (latestPlayerReducedMotion) 180 else 340,
                            easing = CubicBezierEasing(0.2f, 0f, 0f, 1f),
                        ),
                    )
                }
                PlayerOpenMode.SLIDE_UP -> {
                    // Existing MiniPlayer slide-up path, preserved as-is.
                    var last = withFrameNanos { it }
                    val holdUntil = last + 250_000_000L
                    var onTime = 0
                    while (onTime < 2 && last < holdUntil) {
                        val now = withFrameNanos { it }
                        onTime = if (now - last < 20_000_000L) onTime + 1 else 0
                        last = now
                    }
                    playerOpenProgress.animateTo(
                        1f,
                        tween(
                            durationMillis = 400,
                            easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f),
                        ),
                    )
                }
            }
        } else if (playerOpenProgress.value > 0f) {
            CoverFlight.finishOpen()
            if (!latestIsMediaViewerOpen()) ViewerOrigin.closed()
            val withFlight = CoverFlight.flight != null
            playerClosingWithFlight = withFlight
            playerOpenProgress.animateTo(
                0f,
                if (withFlight) tween(160)
                else tween(300, easing = FastOutSlowInEasing),
            )
            playerClosingWithFlight = false
            onPlayerDraggedChange(false)
        }
    }
    val playerActive by remember {
        derivedStateOf { (latestShowNowPlaying && latestMusic.song != null) || playerOpenProgress.value > 0f }
    }
    val settledNow by remember {
        derivedStateOf { (latestShowNowPlaying && latestMusic.song != null) && playerOpenProgress.value >= 1f }
    }
    SideEffect { onPlayerSettledChange(settledNow) }
    if (playerPrewarmed || (music.song != null && playerActive)) {
        val isCoverFlightOpen = playerOpenMode == PlayerOpenMode.COVER_FLIGHT && playerTargetOpen && !settledNow
        val controlsRisePx = with(LocalDensity.current) { 24.dp.toPx() }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    if (!playerActive) {
                        layout(0, 0) {}
                    } else {
                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    }
                }
                .graphicsLayer {
                    val p = playerOpenProgress.value
                    when {
                        playerClosingWithFlight -> {
                            alpha = p
                            translationY = 0f
                        }
                        playerOpenMode == PlayerOpenMode.COVER_FLIGHT && playerTargetOpen -> {
                            alpha = 1f
                            translationY = 0f
                        }
                        playerOpenMode == PlayerOpenMode.FIRST_FALLBACK && playerTargetOpen -> {
                            alpha = p
                            translationY = if (playerReducedMotion) 0f else (1f - p) * 36.dp.toPx()
                        }
                        else -> {
                            alpha = 1f
                            translationY = (1f - p) * size.height
                        }
                    }
                },
        ) {
            NowPlayingScreen(
                onClose = {
                    CoverFlight.finishOpen()
                    if (!latestIsMediaViewerOpen()) ViewerOrigin.closed()
                    // The mini player comes back where it will be seen: the cover shrinks into it.
                    if (CoverFlight.miniPlayerNext) CoverFlight.start(latestMusic.song)
                    onCloseNowPlaying()
                },
                showing = playerTargetOpen,
                active = playerActive,
                settled = settledNow,
                onDragged = onPlayerDraggedChange,
                openInPlace = playerOpenMode != PlayerOpenMode.SLIDE_UP && playerTargetOpen,
                backdropAlpha = {
                    if (isCoverFlightOpen) openBackdropAlpha(playerOpenProgress.value) else 1f
                },
                controlsAlpha = {
                    if (isCoverFlightOpen) openControlsAlpha(playerOpenProgress.value) else 1f
                },
                controlsOffsetY = {
                    if (isCoverFlightOpen && !playerReducedMotion) {
                        (1f - openControlsAlpha(playerOpenProgress.value)) * controlsRisePx
                    } else 0f
                },
            )
        }
    }
    // Its cover on the way into the mini player, over the fading player.
    CoverFlightOverlay()
}
