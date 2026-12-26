package com.comfort.app.ui.main

import android.graphics.RectF
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.Coil
import coil.memory.MemoryCache
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import com.comfort.app.ui.viewer.MediaViewerRequest
import com.comfort.app.ui.viewer.ViewerOrigin
import com.comfort.app.util.MediaShape
import com.comfort.app.util.thumbnailCacheKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Justified gallery grid host for Library with two-layer pinch-zoom cross-morph and ViewerOrigin tracking. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LibraryGridView(
    visibleItems: List<DownloadEntity>,
    visibleIds: List<String>,
    shapes: Map<String, MediaShape>,
    deletedCounts: Map<String, Int>,
    leavingIds: Set<String>,
    selectedIds: Set<String>,
    selectionMode: Boolean,
    reducedMotion: Boolean,
    isVisible: Boolean,
    gridSize: Int,
    gridState: LazyGridState,
    dragSelect: DragSelectState,
    sortTouchGuard: SortMenuTouchGuard,
    selectionBarInset: Dp,
    topPaddingWhileSelecting: Dp,
    renderHeader: @Composable (isPinchOverlay: Boolean) -> Unit,
    onGridMetricsChanged: (cells: List<JustifiedCell>, geometry: GridGeometry, widthDp: Float) -> Unit,
    onHideCompactBarForPinch: () -> Unit,
    onGridSizeChange: (Int) -> Unit,
    onSelectionChange: (Set<String>) -> Unit,
    onToggleSelectItem: (String) -> Unit,
    onStartDragSelect: (String) -> Unit,
    isClosingTap: () -> Boolean,
    onOpenViewer: (MediaViewerRequest) -> Unit,
    onDelete: (String) -> Unit,
    onDeleteFromPhone: (String) -> Unit,
    onTogglePrivate: (DownloadEntity) -> Unit,
    onToggleFavorite: (DownloadEntity) -> Unit,
    onRename: (String, String) -> Unit,
    onRedownload: (String) -> Unit,
    onDownloadMissing: (String) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val pinchSettleScope = rememberCoroutineScope()

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Gallery-style: edge to edge, hairline gaps, and rows where every tile is as wide as
        // its media's shape needs (justifiedCells) rather than identical squares. A file whose
        // shape isn't known (yet) counts as square.
        // The grid's own width (not the screen's: a tablet's nav rail takes some). Tile sizes
        // come from a phone's width at most, so a wide screen fits more tiles to a row instead
        // of making them huge (one wide picture used to fill a whole tablet screen).
        val gridWidth = maxWidth.value
        val sizeRef = minOf(gridWidth, GRID_SIZE_REF_DP)
        val aspects = remember(visibleItems, shapes) { visibleItems.map { shapes[it.id]?.aspect ?: 1f } }
        fun cellsForSize(sizeIdx: Int): List<JustifiedCell> {
            val (targetFraction, minTileFraction, maxHeightFraction) = LIBRARY_GRID_SIZES[sizeIdx.coerceIn(0, LIBRARY_GRID_SIZES.lastIndex)]
            val baseMaxPerRow = if (sizeIdx == 0) 5 else 4
            return justifiedCells(
                aspects = aspects,
                width = gridWidth,
                maxPerRow = maxOf(baseMaxPerRow, (baseMaxPerRow * gridWidth / GRID_SIZE_REF_DP).toInt()),
                targetHeight = sizeRef * targetFraction,
                gap = GRID_GAP_DP,
                // Portraits cropped only down to 0.6 wide-to-tall: a row of three is taller (bigger
                // tiles) and shows more of each video.
                minAspect = 0.6f,
                // No tile under 30% of the width: a wide video used to squeeze the portraits
                // sharing its row to a fifth of the screen. Rows that end early for that are
                // capped at 0.6x the width (tiles crop top and bottom), like Samsung Gallery.
                maxAspect = 1.78f,
                minTileWidth = sizeRef * minTileFraction,
                maxHeight = sizeRef * maxHeightFraction,
            )
        }
        val cells = remember(aspects, gridWidth, gridSize) { cellsForSize(gridSize) }
        val gridGapPx = remember(density) { with(density) { GRID_GAP_DP.dp.roundToPx() } }
        val gridGeometry = remember(cells, gridGapPx, density) { computeGridGeometry(cells, gridGapPx, density) }
        SideEffect {
            onGridMetricsChanged(cells, gridGeometry, gridWidth)
        }
        // Where each tile is, for the viewer to shrink back into on close (ViewerOrigin): only
        // a tile whose top is inside the grid's own area. Its whole rectangle, not the part
        // that shows (boundsInRoot): a tile running off the bottom, behind the nav bar, was
        // shrunk into as a shorter one, its picture cropped otherwise, and the picture jumped
        // as the tile took over (recorded). The pill's cut (visibleBottom) hides the rest.
        val wholeInRoot: (LayoutCoordinates) -> Rect = {
            Rect(it.positionInRoot(), Size(it.size.width.toFloat(), it.size.height.toFloat()))
        }
        val gridTilePlaces = remember { mutableMapOf<String, LayoutCoordinates>() }
        var gridBounds by remember { mutableStateOf<Rect?>(null) }
        // The nav pill's top, as the list finds it (its bottom padding reaches 24 dp above it):
        // a tile partly behind the pill is cut there as the viewer grows out of it or shrinks
        // back, not drawn over the pill to the screen's edge (recorded).
        val pillLift = with(LocalDensity.current) { (navBarClearance() - 24.dp).toPx() }
        val imageLoader = Coil.imageLoader(context)
        val tileLook: (String, Rect) -> ViewerOrigin.Look = { id, r ->
            val pillTop = gridBounds?.let { it.bottom - pillLift }
            // The tile's picture and the part of it that shows (it fills the tile, cropped):
            // the viewer starts as a copy of it, and fades back into it as it closes, not
            // into a frame of the video that wasn't the tile's (recorded).
            val bmp = imageLoader.memoryCache?.get(MemoryCache.Key(thumbnailCacheKey(id)))?.bitmap
                ?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
            val src = bmp?.let {
                val k = maxOf(r.width / it.width, r.height / it.height)
                val w = r.width / k
                val h = r.height / k
                RectF((it.width - w) / 2f, (it.height - h) / 2f, (it.width + w) / 2f, (it.height + h) / 2f)
            }
            ViewerOrigin.Look(
                r, 0f, 0f, bmp?.takeIf { src != null }, src,
                visibleBottom = pillTop?.takeIf { r.bottom > it } ?: Float.POSITIVE_INFINITY,
            )
        }
        // The latest (the mini player moves the pill), for the locator kept from the first frame.
        val currentTileLook by rememberUpdatedState(tileLook)
        DisposableEffect(Unit) {
            val locate: (String) -> ViewerOrigin.Look? = locate@{ id ->
                val c = gridTilePlaces[id]?.takeIf { it.isAttached } ?: return@locate null
                val r = wholeInRoot(c)
                val area = gridBounds ?: return@locate null
                if (r.width <= 0f || r.top < area.top || r.top >= area.bottom) return@locate null
                currentTileLook(id, r).takeIf { r.top < it.visibleBottom - 8f }
            }
            ViewerOrigin.locator = locate
            onDispose {
                if (ViewerOrigin.locator === locate) ViewerOrigin.locator = null
            }
        }
        // Samsung Gallery-style continuous two-layer cross-morph pinch zoom:
        // Both Layer A (current grid) and Layer B (next density) anchor at top-left right below
        // the Library header (TransformOrigin(0f, headerBottomFraction)) and are clipped below
        // the header, while an unscaled stationary header renders cleanly on top so it never
        // moves, scales, clips, or gets overlapped by scaling tiles.
        val pinchAnim = remember { Animatable(0f) }
        var livePinchProgress by remember { mutableFloatStateOf(0f) }
        var pinchActive by remember { mutableStateOf(false) }
        var pinchSettling by remember { mutableStateOf(false) }
        var headerTopInGrid by remember { mutableFloatStateOf(0f) }
        var headerHeightPx by remember { mutableIntStateOf(0) }
        var frozenHeaderTop by remember { mutableFloatStateOf(0f) }
        var frozenHeaderBottom by remember { mutableFloatStateOf(0f) }
        var pinchSettleJob by remember { mutableStateOf<Job?>(null) }
        val latestGridSize by rememberUpdatedState(gridSize)
        LaunchedEffect(isVisible, selectionMode) {
            if (!isVisible || selectionMode) {
                pinchSettleJob?.cancel()
                pinchActive = false
                pinchSettling = false
                livePinchProgress = 0f
                pinchAnim.snapTo(0f)
            }
        }

        fun currentPinchProgress(): Float = if (pinchActive) livePinchProgress else pinchAnim.value
        val morphTargetSize: Int? by remember(gridSize, reducedMotion) {
            derivedStateOf {
                if (reducedMotion || (!pinchActive && !pinchSettling)) {
                    null
                } else {
                    val p = currentPinchProgress()
                    val dir = when {
                        p > 0.005f -> +1
                        p < -0.005f -> -1
                        else -> 0
                    }
                    if (dir == 0) null else {
                        val next = (gridSize + dir).coerceIn(0, LIBRARY_GRID_SIZES.lastIndex)
                        if (next != gridSize) next else null
                    }
                }
            }
        }
        val targetMorphSize = morphTargetSize
        val isPinchMorphing = targetMorphSize != null
        // Exact visual ratio between adjacent LIBRARY_GRID_SIZES levels (~1.54x) so Layer A
        // tiles match Layer B tile scale cleanly as they cross-fade.
        fun stepVisualRatio(fromIdx: Int, toIdx: Int): Float {
            val fromFrac = LIBRARY_GRID_SIZES[fromIdx.coerceIn(0, LIBRARY_GRID_SIZES.lastIndex)].first
            val toFrac = LIBRARY_GRID_SIZES[toIdx.coerceIn(0, LIBRARY_GRID_SIZES.lastIndex)].first
            val raw = if (toFrac >= fromFrac) (toFrac / fromFrac) else (fromFrac / toFrac)
            return raw.coerceIn(1.25f, 1.65f)
        }
        val ghostCells = remember(aspects, gridWidth, targetMorphSize) {
            targetMorphSize?.let { cellsForSize(it) }
        }
        // Start Layer B at Layer A's exact scroll position on frame 0 (no 1-frame scroll jump).
        val ghostGridState = remember(targetMorphSize) {
            LazyGridState(
                firstVisibleItemIndex = gridState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = gridState.firstVisibleItemScrollOffset,
            )
        }
        // Keep thumbnail decode sizes stable while pinching/settling so both layers hit Coil's
        // RAM cache immediately with zero blank flashes.
        var settledThumbCells by remember { mutableStateOf(cells) }
        LaunchedEffect(cells, pinchActive, pinchSettling) {
            if (!pinchActive && !pinchSettling) settledThumbCells = cells
        }

        // Layer B (behind Layer A): ultra-lightweight target grid density revealed as Layer A's
        // tiles fade out during an active pinch cross-morph. Clipped strictly below the Library
        // header and anchored at top-left right under the header (matching Samsung Gallery).
        if (targetMorphSize != null && ghostCells != null) {
            val ratio = stepVisualRatio(gridSize, targetMorphSize)
            LazyVerticalGrid(
                columns = GridCells.Fixed(JUSTIFIED_COLUMNS),
                state = ghostGridState,
                contentPadding = PaddingValues(top = topPaddingWhileSelecting, bottom = navBarClearance()),
                horizontalArrangement = Arrangement.spacedBy(GRID_GAP_DP.dp),
                verticalArrangement = Arrangement.spacedBy(GRID_GAP_DP.dp),
                userScrollEnabled = false,
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        clipRect(top = frozenHeaderBottom) {
                            this@drawWithContent.drawContent()
                        }
                    }
                    .graphicsLayer {
                        val p = currentPinchProgress()
                        val t = kotlin.math.abs(p).coerceIn(0f, 1f)
                        val eased = t * t * (3f - 2f * t)
                        val s = if (p > 0f) {
                            (1f / ratio) + (1f - 1f / ratio) * t
                        } else {
                            ratio - (ratio - 1f) * t
                        }
                        val gridH = (gridBounds?.height ?: size.height).coerceAtLeast(1f)
                        val pivotY = (frozenHeaderBottom / gridH).coerceIn(0f, 0.85f)
                        scaleX = s
                        scaleY = s
                        alpha = (0.25f + 0.75f * eased).coerceIn(0f, 1f)
                        transformOrigin = TransformOrigin(0f, pivotY)
                    },
            ) {
                item(key = "ghost_header_spacer", span = { GridItemSpan(maxLineSpan) }) {
                    Spacer(Modifier.height(with(density) { headerHeightPx.toDp() }))
                }
                gridItemsIndexed(
                    visibleItems,
                    key = { _, item -> item.id },
                    contentType = { _, _ -> "ghost_tile" },
                    span = { index, _ -> GridItemSpan(ghostCells.getOrNull(index)?.span ?: JUSTIFIED_COLUMNS / 3) },
                ) { index, item ->
                    val cell = ghostCells.getOrNull(index)
                    val cellHeightDp = cell?.height ?: (gridWidth / 3)
                    val thumbCell = settledThumbCells.getOrNull(index) ?: cell
                    val (thumbW, thumbH) = gridThumbnailSizePx(
                        gridWidthDp = gridWidth,
                        span = thumbCell?.span ?: (JUSTIFIED_COLUMNS / 3),
                        heightDp = thumbCell?.height ?: cellHeightDp,
                        density = density,
                    )
                    val hasThumb = !item.thumbnailPath.isNullOrBlank() && item.status != DownloadStatus.DELETED
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(cellHeightDp.dp)
                            .background(MaterialTheme.colorScheme.surfaceContainer),
                    ) {
                        if (hasThumb) {
                            LibraryThumbnail(
                                item = item,
                                modifier = Modifier.fillMaxSize(),
                                requestWidthPx = thumbW,
                                requestHeightPx = thumbH,
                            )
                        }
                    }
                }
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(JUSTIFIED_COLUMNS),
            state = gridState,
            contentPadding = PaddingValues(top = topPaddingWhileSelecting, bottom = navBarClearance()),
            horizontalArrangement = Arrangement.spacedBy(GRID_GAP_DP.dp),
            verticalArrangement = Arrangement.spacedBy(GRID_GAP_DP.dp),
            // Pinch out for bigger tiles, in for smaller — continuous cross-morph, remembered.
            // While a drag selects, the grid doesn't scroll by the finger (DragSelect.kt).
            userScrollEnabled = !dragSelect.active && !pinchActive,
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    if (isPinchMorphing && frozenHeaderBottom > 0f) {
                        clipRect(top = frozenHeaderBottom) {
                            this@drawWithContent.drawContent()
                        }
                    } else {
                        this@drawWithContent.drawContent()
                    }
                }
                .graphicsLayer {
                    val p = currentPinchProgress()
                    if (p != 0f) {
                        val t = kotlin.math.abs(p).coerceIn(0f, 1f)
                        val targetIdx = morphTargetSize
                        val s = if (targetIdx != null) {
                            val ratio = stepVisualRatio(gridSize, targetIdx)
                            if (p > 0f) {
                                1f + (ratio - 1f) * t
                            } else {
                                1f - (1f - 1f / ratio) * t
                            }
                        } else {
                            // At min/max boundary: subtle damped bounce.
                            1f + p * 0.35f
                        }
                        val gridH = (gridBounds?.height ?: size.height).coerceAtLeast(1f)
                        val pivotY = (frozenHeaderBottom / gridH).coerceIn(0f, 0.85f)
                        scaleX = s
                        scaleY = s
                        transformOrigin = TransformOrigin(0f, pivotY)
                    }
                }
                .onGloballyPositioned { gridBounds = it.boundsInRoot() }
                .pointerInput(sortTouchGuard) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val changes = event.changes
                            if (changes.any { it.pressed && !it.previousPressed }) {
                                sortTouchGuard.onCardTouchDown()
                            }
                            if (changes.none { it.pressed } && sortTouchGuard.gestureSuppressed) {
                                sortTouchGuard.onCardTouchEnd()
                            }
                        }
                    }
                }.dragToSelect(
                    dragSelect, visibleIds,
                    itemAt = { gridState.idAt(it) },
                    scrollBy = { gridState.scrollBy(it) },
                    onSelectionChange = onSelectionChange,
                    topInset = selectionBarInset,
                    bottomInset = navBarClearance(),
                ).pinchSteps(
                    enabled = { !dragSelect.active && !selectionMode },
                    canStep = { step ->
                        (latestGridSize + step).coerceIn(0, LIBRARY_GRID_SIZES.lastIndex) != latestGridSize
                    },
                    onProgress = { progress, _ ->
                        if (!reducedMotion) {
                            if (!pinchActive && !pinchSettling) {
                                val headerVisible = gridState.firstVisibleItemIndex == 0 && headerHeightPx > 0
                                frozenHeaderTop = if (headerVisible) headerTopInGrid else -headerHeightPx.toFloat()
                                frozenHeaderBottom = if (headerVisible) (headerTopInGrid + headerHeightPx).coerceAtLeast(0f) else 0f
                                if (headerVisible) {
                                    onHideCompactBarForPinch()
                                }
                            }
                            pinchSettleJob?.cancel()
                            pinchSettling = false
                            livePinchProgress = progress
                            pinchActive = true
                        }
                    },
                    onCommitStep = { step ->
                        val cur = latestGridSize
                        val next = (cur + step).coerceIn(0, LIBRARY_GRID_SIZES.lastIndex)
                        if (next != cur) {
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            onGridSizeChange(next)
                        }
                    },
                    onRelease = { finalProgress ->
                        pinchActive = false
                        val dir = if (finalProgress >= 0f) +1 else -1
                        val cur = latestGridSize
                        val next = (cur + dir).coerceIn(0, LIBRARY_GRID_SIZES.lastIndex)
                        val shouldCommit = !reducedMotion && next != cur && kotlin.math.abs(finalProgress) >= 0.40f
                        pinchSettleJob?.cancel()
                        if (reducedMotion) {
                            if (next != cur && kotlin.math.abs(finalProgress) >= 0.40f) {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                onGridSizeChange(next)
                            }
                            livePinchProgress = 0f
                            pinchSettling = false
                        } else {
                            pinchSettling = true
                            pinchSettleJob = pinchSettleScope.launch {
                                try {
                                    pinchAnim.snapTo(finalProgress)
                                    val target = if (shouldCommit) dir.toFloat() else 0f
                                    pinchAnim.animateTo(
                                        target,
                                        spring(
                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                            stiffness = Spring.StiffnessMediumLow,
                                        ),
                                    )
                                    if (shouldCommit) {
                                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                        onGridSizeChange(next)
                                    }
                                } finally {
                                    if (!pinchActive) {
                                        withContext(NonCancellable) {
                                            pinchAnim.snapTo(0f)
                                        }
                                        livePinchProgress = 0f
                                        pinchSettling = false
                                    }
                                }
                            }
                        }
                    },
                ),
        ) {
            // Full-width span so the header isn't squeezed into a single grid cell's own 1/3
            // column — same instance, same fullHeaderContent(), as the list branch below.
            // Track its exact position & height when idle; while pinching, both grids clip below
            // frozenHeaderBottom and an unscaled stationary header renders cleanly on top.
            item(key = "library_header", contentType = "header", span = { GridItemSpan(maxLineSpan) }) {
                Box(
                    modifier = Modifier
                        .onGloballyPositioned { coords ->
                            if (!pinchActive && !pinchSettling) {
                                headerTopInGrid = coords.positionInParent().y
                                headerHeightPx = coords.size.height
                            }
                        }
                        // Hide the inline header copy while the stationary overlay is drawn on
                        // top during pinch zoom, so scaled header chips can never bleed into
                        // the first thumbnail.
                        .graphicsLayer {
                            alpha = if (isPinchMorphing && frozenHeaderBottom > 0f) 0f else 1f
                        },
                ) {
                    renderHeader(false)
                }
            }
            gridItemsIndexed(
                visibleItems,
                key = { _, item -> item.id },
                contentType = { _, _ -> "tile" },
                span = { index, _ -> GridItemSpan(cells.getOrNull(index)?.span ?: JUSTIFIED_COLUMNS / 3) },
            ) { index, item ->
                // Where the tile is, for the viewer to grow out of (ViewerOrigin); kept, not
                // measured into a state (no recomposition as it moves).
                val tilePlace = remember { arrayOfNulls<LayoutCoordinates>(1) }
                // Just switched from the list: the tiles come in one after another (LibraryViewSwitch).
                val arrive = remember {
                    if (!reducedMotion && LibraryViewSwitch.fresh()) Animatable(0f) else null
                }
                if (arrive != null) {
                    val step = (index + 1 - gridState.firstVisibleItemIndex).coerceIn(0, LibraryViewSwitch.MAX_STEPS)
                    LaunchedEffect(Unit) {
                        delay(step * LibraryViewSwitch.STEP_MS)
                        arrive.animateTo(1f, tween(LibraryViewSwitch.DURATION_MS, easing = LinearOutSlowInEasing))
                    }
                }
                DisposableEffect(item.id) { onDispose { gridTilePlaces.remove(item.id) } }
                val cell = cells.getOrNull(index)
                val cellHeightDp = cell?.height ?: (gridWidth / 3)
                val tileHeight = cellHeightDp.dp
                val thumbCell = settledThumbCells.getOrNull(index) ?: cell
                val (thumbW, thumbH) = gridThumbnailSizePx(
                    gridWidthDp = gridWidth,
                    span = thumbCell?.span ?: (JUSTIFIED_COLUMNS / 3),
                    heightDp = thumbCell?.height ?: cellHeightDp,
                    density = density,
                )
                HistoryGridItem(
                    item = item,
                    height = tileHeight,
                    shape = shapes[item.id],
                    deletedFilesCount = deletedCounts[item.id] ?: 0,
                    selected = item.id in selectedIds,
                    selectionMode = selectionMode,
                    requestWidthPx = thumbW,
                    requestHeightPx = thumbH,
                    suppressPress = sortTouchGuard.suppressComposeCardPress,
                    onTap = {
                        if (selectionMode && !isClosingTap()) {
                            onToggleSelectItem(item.id)
                        }
                    },
                    onLongPress = {
                        if (!isClosingTap()) {
                            onStartDragSelect(item.id)
                        }
                    },
                    onOpen = {
                        if (!isClosingTap()) {
                            tilePlace[0]?.takeIf { it.isAttached }?.let { ViewerOrigin.set(item.id, tileLook(item.id, wholeInRoot(it))) }
                            onOpenViewer(MediaViewerRequest(visibleItems, item.id))
                        }
                    },
                    onDelete = { onDelete(item.id) },
                    onDeleteFromPhone = { onDeleteFromPhone(item.id) },
                    onTogglePrivate = { onTogglePrivate(item) },
                    onToggleFavorite = { onToggleFavorite(item) },
                    onRename = { newTitle -> onRename(item.id, newTitle) },
                    onRedownload = { onRedownload(item.id) },
                    onDownloadMissing = { onDownloadMissing(item.id) },
                    modifier = Modifier
                        .animateItem(
                            fadeInSpec = null,
                            fadeOutSpec = if (!reducedMotion && item.id in leavingIds) tween(220) else null,
                            placementSpec = if (!reducedMotion && leavingIds.isNotEmpty()) {
                                tween(320, delayMillis = 120, easing = FastOutSlowInEasing)
                            } else null,
                        )
                        .smoothTileSize(tileHeight) { !reducedMotion && leavingIds.isNotEmpty() }
                        .onPlaced { tilePlace[0] = it; gridTilePlaces[item.id] = it }
                        // Its item out in the viewer: an empty place. Also fades out smoothly
                        // during a two-layer pinch cross-morph (while the header stays opaque).
                        .graphicsLayer {
                            val p = arrive?.value ?: 1f
                            val fadeOut = if (morphTargetSize != null) {
                                val t = kotlin.math.abs(currentPinchProgress()).coerceIn(0f, 1f)
                                1f - (t * t * (3f - 2f * t))
                            } else 1f
                            alpha = if (ViewerOrigin.hiddenCardId == item.id) 0f else p * fadeOut
                            translationY = (1f - p) * LibraryViewSwitch.RISE_DP.dp.toPx()
                        },
                )
            }
        }
        // Stationary, unscaled, unclipped Library header overlay during an active pinch so the
        // header never shifts, scales, clips on the right, or gets overlapped by scaling tiles.
        if (isPinchMorphing && frozenHeaderBottom > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { translationY = frozenHeaderTop }
                    .background(MaterialTheme.colorScheme.background),
            ) {
                renderHeader(true)
            }
        }
    }
}
