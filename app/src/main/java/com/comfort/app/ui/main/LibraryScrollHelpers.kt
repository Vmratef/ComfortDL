package com.comfort.app.ui.main

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil.Coil
import coil.request.ImageRequest
import coil.size.Scale
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import com.comfort.app.util.MediaShape
import com.comfort.app.util.thumbnailCacheKey
import com.comfort.app.util.thumbnailModel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Marks every item of [lists] as already shown ([shown], the lists' "played its entrance" set).
 * The entrance animation is only for an item that just arrived, so items that are already in the
 * library must not re-play entrance animations while scrolling down or up. */
@Composable
internal fun <T> MarkShownAfterFirstFrame(shown: MutableSet<String>, vararg lists: List<T>, id: (T) -> String) {
    SideEffect {
        lists.forEach { list -> list.forEach { shown.add(id(it)) } }
    }
}

/** Gap between grid tiles, horizontally and vertically (dp). */
internal const val GRID_GAP_DP = 2f

/** The width (dp) the grid's tile sizes are measured against at most — about a big phone's. */
internal const val GRID_SIZE_REF_DP = 480f

internal suspend fun LazyListState.fastSmoothScrollToTop(
    density: Density,
) {
    if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) return

    // If very far down (> 50 items), snap closer first so the user isn't waiting
    // through dozens of off-screen items.
    if (firstVisibleItemIndex > 50) {
        scrollToItem(30)
    }

    val avgCardSize = layoutInfo.visibleItemsInfo.filter { it.index != 0 }
        .map { it.size }
        .average()
        .toFloat()
        .takeIf { !it.isNaN() && it > 0 } ?: with(density) { 85.dp.toPx() }

    val estimatedHeaderSize = with(density) { 260.dp.toPx() }

    val aAccel = with(density) { 24000.dp.toPx() }
    val aDecel = with(density) { 16000.dp.toPx() }
    val maxV = with(density) {
        (4000f + (firstVisibleItemIndex * 90f).coerceAtMost(4500f)).dp.toPx()
    }

    var v = 0f
    var prevTimeNanos = 0L
    var reachedTop = false

    scroll(MutatePriority.Default) {
        while (!reachedTop && (firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0)) {
            withFrameNanos { frameTimeNanos ->
                val dt = if (prevTimeNanos == 0L) {
                    1f / 120f
                } else {
                    ((frameTimeNanos - prevTimeNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                }
                prevTimeNanos = frameTimeNanos

                val item0 = layoutInfo.visibleItemsInfo.find { it.index == 0 }
                val remaining = if (firstVisibleItemIndex == 0) {
                    firstVisibleItemScrollOffset.toFloat()
                } else if (item0 != null) {
                    (-item0.offset).toFloat()
                } else {
                    firstVisibleItemScrollOffset.toFloat() +
                        (firstVisibleItemIndex - 1).coerceAtLeast(0) * avgCardSize +
                        estimatedHeaderSize
                }

                if (remaining <= 0.5f) {
                    reachedTop = true
                    return@withFrameNanos
                }

                val targetVDecel = kotlin.math.sqrt(kotlin.math.max(0f, 2f * aDecel * remaining))
                val targetV = minOf(maxV, targetVDecel)
                v = minOf(v + aAccel * dt, targetV)

                val delta = minOf(v * dt, remaining)
                val consumed = scrollBy(-delta)
                if (consumed == 0f && delta > 0.5f) {
                    reachedTop = true
                }
            }
            if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) {
                break
            }
        }
    }

    if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset in 1..2) {
        scrollToItem(0, 0)
    }
}

/** Target decode size for a justified-grid tile, capped at 960 px on the longer edge so full-width
 * tiles on 1080p/1440p phones stay inside [MediaStoreThumbnailFetcher]'s 1024 px limit and use the
 * system thumbnail cache instead of decoding raw video/photo files via VideoFrameDecoder. */
internal fun gridThumbnailSizePx(
    gridWidthDp: Float,
    span: Int,
    heightDp: Float,
    density: Density,
): Pair<Int, Int> {
    val rawW = with(density) { (gridWidthDp * span / JUSTIFIED_COLUMNS).dp.roundToPx() }.coerceAtLeast(1)
    val rawH = with(density) { heightDp.dp.roundToPx() }.coerceAtLeast(1)
    val maxDim = maxOf(rawW, rawH)
    val cap = 960
    if (maxDim <= cap) return rawW to rawH
    val scale = cap.toFloat() / maxDim.toFloat()
    return (rawW * scale).toInt().coerceAtLeast(1) to (rawH * scale).toInt().coerceAtLeast(1)
}

internal suspend fun LazyGridState.fastSmoothScrollToTop(
    context: Context,
    items: List<DownloadEntity>,
    gridWidthDp: Float,
    density: Density,
    cells: List<JustifiedCell>,
    measuredHeaderHeightPx: Float,
) {
    if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) return

    val viewportHeight = layoutInfo.viewportSize.height.toFloat()
        .takeIf { it > 0f } ?: with(density) { 800.dp.toPx() }
    val gapPx = with(density) { GRID_GAP_DP.dp.roundToPx() }
    val headerPx = measuredHeaderHeightPx.takeIf { it > 0f } ?: with(density) { 240.dp.toPx() }

    // Exact integer-pixel row top (below the header + gap) for every tile, matching smoothTileSize's
    // height.roundToPx() and Arrangement.spacedBy(GRID_GAP_DP.dp) so the total pixel distance is
    // exact and can be driven by a single continuous animateScrollBy with zero per-frame jitter.
    val rowTopsPx = computeGridGeometry(cells, gapPx, density).rowTopsPx

    val imageLoader = Coil.imageLoader(context)
    fun thumbRequest(cellIdx: Int): ImageRequest? {
        if (gridWidthDp <= 0f) return null
        val item = items.getOrNull(cellIdx) ?: return null
        if (item.thumbnailPath.isNullOrBlank() || item.status == DownloadStatus.DELETED) return null
        val cell = cells.getOrNull(cellIdx) ?: return null
        val (w, h) = gridThumbnailSizePx(gridWidthDp, cell.span, cell.height, density)
        return ImageRequest.Builder(context)
            .data(item.thumbnailModel())
            .size(w, h)
            .scale(Scale.FILL)
            .crossfade(false)
            .memoryCacheKey(thumbnailCacheKey(item.id))
            .build()
    }

    fun exactRemainingPx(): Float {
        val item0 = layoutInfo.visibleItemsInfo.find { it.index == 0 }
        if (firstVisibleItemIndex == 0) return firstVisibleItemScrollOffset.toFloat()
        if (item0 != null) return (-item0.offset.y).coerceAtLeast(0).toFloat()
        val cellIdx = (firstVisibleItemIndex - 1).coerceIn(0, (rowTopsPx.size - 1).coerceAtLeast(0))
        val tilesAbovePx = if (rowTopsPx.isNotEmpty()) rowTopsPx[cellIdx].toFloat() else 0f
        return firstVisibleItemScrollOffset.toFloat() + tilesAbovePx + headerPx + gapPx
    }

    // Match List view's ~2.4-screen runway when deep in the grid; moderate scrolls glide all the
    // way without snapping at all.
    val initialRemaining = exactRemainingPx()
    var didSnap = false
    if (initialRemaining > viewportHeight * 3.0f && rowTopsPx.isNotEmpty()) {
        val targetTilesPx = (viewportHeight * 2.4f - headerPx - gapPx).coerceAtLeast(0f).toInt()
        var snapCellIdx = rowTopsPx.indexOfFirst { it >= targetTilesPx }
        if (snapCellIdx < 0) snapCellIdx = rowTopsPx.lastIndex
        val snapItemIndex = (snapCellIdx + 1).coerceAtLeast(1)
        if (firstVisibleItemIndex > snapItemIndex) {
            // Pre-decode the landing viewport (plus one row immediately above it) into Coil's
            // memory cache BEFORE teleporting via scrollToItem, eliminating the 1-2 frame solid
            // black flash when jumping to evicted tiles.
            val snapTop = rowTopsPx[snapCellIdx]
            val landingEnd = (snapCellIdx until rowTopsPx.size)
                .takeWhile { rowTopsPx[it] < snapTop + viewportHeight }
                .lastOrNull() ?: snapCellIdx
            val prevRowTop = if (snapCellIdx > 0) rowTopsPx[snapCellIdx - 1] else snapTop
            val landingStart = (snapCellIdx - 1 downTo 0)
                .takeWhile { rowTopsPx[it] == prevRowTop }
                .lastOrNull() ?: snapCellIdx
            val landingRequests = (landingStart..landingEnd).mapNotNull { thumbRequest(it) }
            if (landingRequests.isNotEmpty()) {
                withTimeoutOrNull(140L) {
                    coroutineScope {
                        landingRequests.forEach { req ->
                            launch { runCatching { imageLoader.execute(req) } }
                        }
                    }
                }
            }
            // Pre-warm the rest of the runway (closest rows first, up to 0) asynchronously so
            // rows entering from the top edge during the glide are already in RAM on frame 0.
            val runwayStart = (landingStart - 1).coerceAtLeast(-1)
            val runwayFloor = (runwayStart - 39).coerceAtLeast(0)
            for (i in runwayStart downTo runwayFloor) {
                thumbRequest(i)?.let { imageLoader.enqueue(it) }
            }
            scrollToItem(snapItemIndex, 0)
            didSnap = true
        }
    }
    if (!didSnap && rowTopsPx.isNotEmpty()) {
        val startCell = (firstVisibleItemIndex - 2).coerceIn(-1, items.lastIndex)
        val floor = (startCell - 39).coerceAtLeast(0)
        for (i in startCell downTo floor) {
            thumbRequest(i)?.let { imageLoader.enqueue(it) }
        }
    }

    val totalPx = exactRemainingPx()
    if (totalPx <= 1f) {
        scrollToItem(0, 0)
        return
    }
    val screens = (totalPx / viewportHeight).coerceAtLeast(0.1f)
    val durationMs = (320f + screens * 145f).toInt().coerceIn(340, 660)
    // Out of a snap, launch straight into smooth upward motion (no brief stall after the cut)
    // and feather gently into the header; moderate non-snapped scrolls ease in from rest.
    val easing = if (didSnap) {
        CubicBezierEasing(0.12f, 0.04f, 0.18f, 1f)
    } else {
        CubicBezierEasing(0.25f, 0f, 0.20f, 1f)
    }
    val consumed = animateScrollBy(
        value = -(totalPx + 2f),
        animationSpec = tween(
            durationMillis = durationMs,
            easing = easing,
        ),
    )

    // Guarantee arrival at exact (0, 0) without a visible second bounce if any residual remains.
    val finishedMost = kotlin.math.abs(consumed) >= totalPx * 0.85f || firstVisibleItemIndex == 0
    if (finishedMost && (firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0)) {
        if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset <= 12) {
            scrollToItem(0, 0)
        } else {
            animateScrollToItem(0, 0)
        }
    }
}

/** Takes every touch on it, so nothing under it (a hidden header's buttons) gets one. */
internal fun Modifier.blockTouches(): Modifier = this.pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
}

/** A grid tile's size changing as its row is laid out again (a tile beside it deleted): when
 * [animate], it grows or shrinks to its new size along with the slide to its new place, its
 * picture cropped afresh as it goes. It jumped to the new size at once before, its picture zooming
 * in a frame (recorded). Otherwise, as scrolling or turning the phone, it takes the new size at once. */
private class TileSize {
    var target: IntSize? = null
    var from = IntSize.Zero
    var job: Job? = null
    var anim: Animatable<Float, AnimationVector1D>? = null
}

internal fun Modifier.smoothTileSize(
    height: Dp,
    delayMs: Int = 120,
    durationMs: Int = 320,
    animate: () -> Boolean,
): Modifier = composed {
    val scope = rememberCoroutineScope()
    val state = remember { TileSize() }
    val latestAnimate = rememberUpdatedState(animate).value
    val latestDelayMs = rememberUpdatedState(delayMs).value
    val latestDurationMs = rememberUpdatedState(durationMs).value
    layout { measurable, constraints ->
        if (!constraints.hasBoundedWidth) {
            val placeable = measurable.measure(constraints)
            return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }
        val target = IntSize(constraints.maxWidth, height.roundToPx())
        // Where it's drawn now: between where it was and its new size while it runs (the run's
        // fraction, read here so each frame lays it out again), else its size.
        fun shown(): IntSize {
            val to = state.target ?: return target
            val anim = state.anim ?: return to
            if (state.job?.isActive != true) return to
            val t = anim.value
            return IntSize(
                (state.from.width + (to.width - state.from.width) * t).let { kotlin.math.round(it).toInt() },
                (state.from.height + (to.height - state.from.height) * t).let { kotlin.math.round(it).toInt() },
            )
        }
        val old = state.target
        if (old != null && old != target) {
            val from = shown()
            state.job?.cancel()
            state.target = target
            if (latestAnimate()) {
                state.from = from
                val anim = state.anim ?: Animatable(0f).also { state.anim = it }
                // From 0 now, so this frame draws it where it was (not a frame at the new size).
                state.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    anim.snapTo(0f)
                    anim.animateTo(1f, tween(latestDurationMs, delayMillis = latestDelayMs, easing = FastOutSlowInEasing))
                }
            } else {
                state.job = null
            }
        } else if (old == null) {
            state.target = target
        }
        val now = shown()
        val placeable = measurable.measure(Constraints.fixed(now.width.coerceAtLeast(1), now.height.coerceAtLeast(1)))
        layout(constraints.maxWidth, placeable.height) { placeable.place(0, 0) }
    }
}

/** Right-edge Material 3 fast scroller for Library Grid and List views. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibraryFastScroller(
    gridView: Boolean,
    gridState: LazyGridState,
    recyclerState: LibraryRecyclerState,
    visibleItems: List<DownloadEntity>,
    shapes: Map<String, MediaShape>,
    sortOption: LibrarySort,
    todayLabel: String,
    yesterdayLabel: String,
    gridGeometry: () -> GridGeometry,
    measuredHeaderHeightPx: Float,
    selectionBarHeightPx: Float,
    selectionMode: Boolean,
    showEmptyState: Boolean,
    showDuplicatesOnly: Boolean,
    dragSelectActive: Boolean,
    isScrollingToTop: Boolean,
    reducedMotion: Boolean,
    bottomClearance: Dp,
    bottomClearancePx: Float,
    gapPx: Int,
    onScrubStart: () -> Unit,
    onScrubEnd: () -> Unit,
) {
    val density = LocalDensity.current
    val scrubScope = rememberCoroutineScope()
    val libraryStatusBarTop = WindowInsets.statusBarsIgnoringVisibility
        .asPaddingValues().calculateTopPadding()
    val fallbackHeaderPx = remember(density) { with(density) { 240.dp.toPx() } }
    val scrubJobRef = remember { arrayOfNulls<Job>(1) }
    val scrubNowMs = remember(visibleItems.size, sortOption) { System.currentTimeMillis() }
    val videoTypeLabel = stringResource(LibraryFileType.VIDEO.labelRes)
    val photoTypeLabel = stringResource(LibraryFileType.PHOTO.labelRes)
    val audioTypeLabel = stringResource(LibraryFileType.AUDIO.labelRes)
    val comicTypeLabel = stringResource(LibraryFileType.COMIC.labelRes)
    val otherTypeLabel = stringResource(LibraryFileType.OTHER.labelRes)
    val fileTypeLabel: (LibraryFileType) -> String = remember(
        videoTypeLabel,
        photoTypeLabel,
        audioTypeLabel,
        comicTypeLabel,
        otherTypeLabel,
    ) {
        { type ->
            when (type) {
                LibraryFileType.VIDEO -> videoTypeLabel
                LibraryFileType.PHOTO -> photoTypeLabel
                LibraryFileType.AUDIO -> audioTypeLabel
                LibraryFileType.COMIC -> comicTypeLabel
                LibraryFileType.OTHER -> otherTypeLabel
            }
        }
    }
    FastScroller(
        fraction = {
            if (gridView) {
                val headerPx = measuredHeaderHeightPx.takeIf { it > 0f } ?: fallbackHeaderPx
                gridScrollFraction(gridState, gridGeometry(), headerPx, gapPx, bottomClearancePx)
            } else {
                recyclerState.scrollFraction
            }
        },
        scrollable = {
            if (gridView) {
                val headerPx = measuredHeaderHeightPx.takeIf { it > 0f } ?: fallbackHeaderPx
                gridIsScrollableEnough(gridState, gridGeometry(), headerPx, gapPx, bottomClearancePx)
            } else {
                recyclerState.isScrollableEnough
            }
        },
        isScrolling = {
            if (gridView) gridState.isScrollInProgress else recyclerState.isScrollInProgress
        },
        scrollActivityKey = {
            if (gridView) {
                gridState.firstVisibleItemIndex * 100_000 + gridState.firstVisibleItemScrollOffset
            } else {
                recyclerState.scrollActivityTick
            }
        },
        onScrubStart = onScrubStart,
        onScrub = { frac ->
            if (gridView) {
                val headerPx = measuredHeaderHeightPx.takeIf { it > 0f } ?: fallbackHeaderPx
                val viewportPx = gridState.layoutInfo.viewportSize.height.toFloat().coerceAtLeast(1f)
                val (itemIdx, offsetPx, _) = gridScrubTarget(
                    fraction = frac,
                    geometry = gridGeometry(),
                    headerPx = headerPx,
                    gapPx = gapPx,
                    viewportPx = viewportPx,
                    bottomPaddingPx = bottomClearancePx,
                )
                scrubJobRef[0]?.cancel()
                scrubJobRef[0] = scrubScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    gridState.scrollToItem(itemIdx, offsetPx)
                }
            } else {
                recyclerState.scrubToFraction(frac, visibleItems.size)
            }
        },
        onScrubEnd = onScrubEnd,
        enabled = !showEmptyState && !showDuplicatesOnly && !dragSelectActive && visibleItems.isNotEmpty(),
        fadeOutQuietly = isScrollingToTop,
        reducedMotion = reducedMotion,
        topPadding = if (selectionMode) {
            with(density) { selectionBarHeightPx.toDp() } + 8.dp
        } else {
            val headerDp = with(density) { measuredHeaderHeightPx.toDp() }
            (if (headerDp > 0.dp) headerDp else libraryStatusBarTop + 176.dp) + 4.dp
        },
        // With the scroll-to-top FAB on the bottom-left, the right-edge fast scroller can
        // extend all the way down above the navigation bar clearance.
        bottomPadding = bottomClearance + 8.dp,
        bubbleLabel = { frac ->
            if (visibleItems.isEmpty()) {
                null
            } else {
                val idx = if (gridView) {
                    val headerPx = measuredHeaderHeightPx.takeIf { it > 0f } ?: fallbackHeaderPx
                    val viewportPx = gridState.layoutInfo.viewportSize.height.toFloat().coerceAtLeast(1f)
                    gridScrubTarget(
                        fraction = frac,
                        geometry = gridGeometry(),
                        headerPx = headerPx,
                        gapPx = gapPx,
                        viewportPx = viewportPx,
                        bottomPaddingPx = bottomClearancePx,
                    ).third
                } else {
                    (frac * (visibleItems.size - 1)).toInt().coerceIn(0, visibleItems.lastIndex)
                }
                visibleItems.getOrNull(idx)?.let { item ->
                    formatLibraryFastScrollLabel(
                        item = item,
                        sort = sortOption,
                        nowMs = scrubNowMs,
                        todayLabel = todayLabel,
                        yesterdayLabel = yesterdayLabel,
                        shape = shapes[item.id],
                        fileTypeLabel = fileTypeLabel,
                    )
                }
            }
        },
    )
}
