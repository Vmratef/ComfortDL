@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.comfort.app.ui.main

import android.content.Context
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.viewinterop.AndroidView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import coil.size.Scale
import com.comfort.app.R
import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import com.comfort.app.util.MediaShape
import com.comfort.app.util.thumbnailCacheKey
import com.comfort.app.util.thumbnailModel
import java.net.URI
import java.util.Date

/**
 * Scroll-state bridge between the native [RecyclerView] and [DownloadsHistoryScreen]'s Compose
 * overlays (compact header bar, status bar scrim, scroll-to-top FAB).
 */
@Stable
internal class LibraryRecyclerState {
    var firstVisibleItemIndex by mutableIntStateOf(0)
        internal set
    var firstVisibleItemScrollOffset by mutableIntStateOf(0)
        internal set
    var scrollFraction by mutableFloatStateOf(0f)
        internal set
    var isScrollableEnough by mutableStateOf(false)
        internal set
    var isScrollInProgress by mutableStateOf(false)
        internal set
    var scrollActivityTick by mutableIntStateOf(0)
        internal set
    internal var recyclerView: RecyclerView? = null
    private var savedPosition: Int = 0
    private var savedTopPx: Int = 0
    private var pendingRestore: Boolean = false

    internal fun attachRecyclerView(rv: RecyclerView) {
        recyclerView = rv
        isScrollInProgress = false
    }

    internal fun detachRecyclerView(rv: RecyclerView) {
        if (recyclerView === rv) {
            val lm = rv.layoutManager as? GridLayoutManager
            val firstPos = lm?.findFirstVisibleItemPosition() ?: RecyclerView.NO_POSITION
            if (firstPos != RecyclerView.NO_POSITION) {
                savedPosition = firstPos.coerceAtLeast(0)
                savedTopPx = lm?.findViewByPosition(firstPos)?.top ?: 0
                pendingRestore = savedPosition > 0 || savedTopPx != 0
            }
            recyclerView = null
            isScrollInProgress = false
        }
    }

    internal fun restoreIfPending(rv: RecyclerView, itemCount: Int) {
        if (!pendingRestore || itemCount <= 0) return
        pendingRestore = false
        val lm = rv.layoutManager as? GridLayoutManager ?: return
        lm.scrollToPositionWithOffset(savedPosition.coerceAtMost(itemCount - 1), savedTopPx)
        syncPosition(rv)
    }

    internal fun syncPosition(rv: RecyclerView) {
        val lm = rv.layoutManager as? GridLayoutManager ?: return
        val firstPos = lm.findFirstVisibleItemPosition()
        if (firstPos == RecyclerView.NO_POSITION) return
        val clampedPos = firstPos.coerceAtLeast(0)
        val newOffset = if (clampedPos == 0) {
            val firstView = lm.findViewByPosition(0)
            if (firstView != null) (-firstView.top).coerceAtLeast(0) else 0
        } else 0
        if (firstVisibleItemIndex != clampedPos) firstVisibleItemIndex = clampedPos
        if (firstVisibleItemScrollOffset != newOffset) firstVisibleItemScrollOffset = newOffset
        syncScrollMetrics(rv)
    }

    internal fun syncScrollMetrics(rv: RecyclerView) {
        val extent = rv.computeVerticalScrollExtent()
        val range = rv.computeVerticalScrollRange()
        val offset = rv.computeVerticalScrollOffset()
        isScrollableEnough = extent > 0 && range > extent * 2
        scrollFraction = if (range > extent) {
            (offset.toFloat() / (range - extent).toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
    }

    /** Scrubs the RecyclerView to [fraction] (0..1) for the right-edge [FastScroller]. */
    fun scrubToFraction(fraction: Float, dataItemCount: Int) {
        val rv = recyclerView ?: return
        val lm = rv.layoutManager as? GridLayoutManager ?: return
        if (dataItemCount <= 0) return
        rv.stopScroll()
        val clamped = fraction.coerceIn(0f, 1f)
        if (clamped <= 0.002f) {
            lm.scrollToPositionWithOffset(0, 0)
            firstVisibleItemIndex = 0
            firstVisibleItemScrollOffset = 0
            scrollFraction = 0f
            return
        }
        val spanCount = lm.spanCount.coerceAtLeast(1)
        val dataRows = (dataItemCount + spanCount - 1) / spanCount
        var cardHeightSum = 0
        var cardCount = 0
        var headerH = 0f
        for (i in 0 until rv.childCount) {
            val child = rv.getChildAt(i)
            val pos = rv.getChildAdapterPosition(child)
            if (pos == 0) {
                headerH = child.height.toFloat()
            } else if (pos > 0 && child.height > 0) {
                cardHeightSum += child.height
                cardCount++
            }
        }
        val avgRowH = if (cardCount > 0) {
            (cardHeightSum.toFloat() / cardCount).coerceAtLeast(1f)
        } else {
            (rv.computeVerticalScrollRange().toFloat() / (dataRows + 1).coerceAtLeast(1)).coerceAtLeast(1f)
        }
        if (clamped >= 0.998f) {
            lm.scrollToPositionWithOffset(dataItemCount, -(avgRowH.toInt() * 2))
            firstVisibleItemIndex = dataItemCount
            firstVisibleItemScrollOffset = 0
            scrollFraction = 1f
            return
        }
        val effectiveHeaderH = if (headerH > 0f) headerH else avgRowH * 2f
        val viewportPx = (rv.height - rv.paddingTop - rv.paddingBottom).coerceAtLeast(1).toFloat()
        val totalHeightPx = effectiveHeaderH + dataRows * avgRowH + rv.paddingBottom
        val maxScrollPx = (totalHeightPx - viewportPx).coerceAtLeast(1f)
        val targetY = clamped * maxScrollPx
        if (targetY < effectiveHeaderH) {
            val offset = targetY.toInt().coerceAtLeast(0)
            lm.scrollToPositionWithOffset(0, -offset)
            firstVisibleItemIndex = 0
            firstVisibleItemScrollOffset = offset
        } else {
            val inDataY = targetY - effectiveHeaderH
            val rowIdx = (inDataY / avgRowH).toInt().coerceIn(0, (dataRows - 1).coerceAtLeast(0))
            val offsetInRow = (inDataY - rowIdx * avgRowH).toInt().coerceAtLeast(0)
            val adapterPos = (1 + rowIdx * spanCount).coerceIn(1, dataItemCount)
            lm.scrollToPositionWithOffset(adapterPos, -offsetInRow)
            firstVisibleItemIndex = adapterPos
            firstVisibleItemScrollOffset = 0
        }
        scrollFraction = clamped
    }

    /** Reads the live pixel scroll offset of item 0 directly from the RecyclerView during Compose's
     * layout/draw traversal (while still reading [firstVisibleItemScrollOffset] for invalidation),
     * keeping [LibraryCompactBar] pixel-locked to the RecyclerView header with 0-frame lag. */
    fun liveHeaderScrollOffsetPx(): Float {
        // Subscribe Compose's layout/draw scope to scroll changes.
        val idx = firstVisibleItemIndex
        val fallback = firstVisibleItemScrollOffset
        val rv = recyclerView ?: return if (idx > 0) Float.POSITIVE_INFINITY else fallback.toFloat()
        val lm = rv.layoutManager as? GridLayoutManager ?: return if (idx > 0) Float.POSITIVE_INFINITY else fallback.toFloat()
        val header = lm.findViewByPosition(0) ?: return Float.POSITIVE_INFINITY
        return (-header.top).coerceAtLeast(0).toFloat()
    }

    fun idAt(point: Offset): String? {
        val rv = recyclerView ?: return null
        val child = rv.findChildViewUnder(point.x, point.y) ?: return null
        val pos = rv.getChildAdapterPosition(child)
        val adapter = rv.adapter as? LibraryRecyclerAdapter ?: return null
        return adapter.modelAtAdapterPosition(pos)?.item?.id
    }

    fun scrollBy(deltaY: Float) {
        val rv = recyclerView ?: return
        val dy = deltaY.toInt()
        if (dy == 0) return
        // Programmatic auto-scroll during DragSelect must bypass the user-scroll lock.
        val lm = rv.layoutManager as? LibraryGridLayoutManager
        val prev = lm?.scrollEnabled ?: true
        if (lm != null) lm.scrollEnabled = true
        rv.scrollBy(0, dy)
        if (lm != null) lm.scrollEnabled = prev
    }

    fun scrollItemToBottomIfOffscreen(
        listIndex: Int,
        visibleClearancePx: Int,
        landingClearancePx: Int = visibleClearancePx,
        skipIfAnyVisible: Boolean = false,
    ) {
        val rv = recyclerView ?: return
        val lm = rv.layoutManager as? GridLayoutManager ?: return
        val existing = lm.findViewByPosition(listIndex)
        if (skipIfAnyVisible && existing != null) return
        val visibleBottom = (rv.height - visibleClearancePx).coerceAtLeast(0)
        if (existing != null && existing.top >= 0 && existing.bottom <= visibleBottom) return
        val landingBottom = (rv.height - landingClearancePx).coerceAtLeast(0)
        val estimatedHeight = existing?.height
            ?: (lm.getChildAt(lm.childCount - 1)?.takeIf { lm.getPosition(it) > 0 }?.height)
            ?: (84 * rv.resources.displayMetrics.density).toInt()
        val targetTop = (landingBottom - estimatedHeight).coerceAtLeast(0)
        lm.scrollToPositionWithOffset(listIndex, targetTop)
        syncPosition(rv)
        rv.post { syncPosition(rv) }
    }

    fun scrollToTop(smooth: Boolean = false) {
        savedPosition = 0
        savedTopPx = 0
        pendingRestore = false
        val rv = recyclerView ?: return
        if (!smooth) {
            (rv.layoutManager as? GridLayoutManager)?.scrollToPositionWithOffset(0, 0)
                ?: rv.scrollToPosition(0)
            firstVisibleItemIndex = 0
            firstVisibleItemScrollOffset = 0
        } else {
            if (firstVisibleItemIndex > 40) {
                rv.scrollToPosition(20)
            }
            rv.smoothScrollToPosition(0)
        }
    }

    /** Smooth-scrolls back to the top and suspends until the scroll settles (or the view detaches),
     * so callers such as the scroll-to-top FAB can keep programmatic scroll guards active for the
     * full animation instead of releasing them on the first frame. */
    suspend fun smoothScrollToTop() {
        savedPosition = 0
        savedTopPx = 0
        pendingRestore = false
        val rv = recyclerView ?: return
        if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) return
        // Cancel any active downward fling first so startSmoothScroll doesn't fight existing
        // momentum, and do it before attaching the listener so the resulting IDLE state doesn't
        // immediately complete this coroutine.
        rv.stopScroll()
        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
            var scrollListener: RecyclerView.OnScrollListener? = null
            var attachListener: View.OnAttachStateChangeListener? = null
            fun cleanup() {
                scrollListener?.let { rv.removeOnScrollListener(it) }
                attachListener?.let { rv.removeOnAttachStateChangeListener(it) }
                scrollListener = null
                attachListener = null
            }
            scrollListener = object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    // End as soon as the smooth scroll finishes OR the user grabs the list to
                    // scroll manually — otherwise isScrollingToTop stays stuck true for the entire
                    // manual drag/fling, keeping the fast scroller hidden and the FAB unresponsive.
                    if (newState == RecyclerView.SCROLL_STATE_IDLE || newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        cleanup()
                        if (cont.isActive) cont.resumeWith(Result.success(Unit))
                    }
                }
            }.also { rv.addOnScrollListener(it) }
            attachListener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}
                override fun onViewDetachedFromWindow(v: View) {
                    cleanup()
                    if (cont.isActive) cont.resumeWith(Result.success(Unit))
                }
            }.also { rv.addOnAttachStateChangeListener(it) }
            cont.invokeOnCancellation { cleanup() }
            // Smooth-scroll to top with the exact same fast speed as stock LinearSmoothScroller,
            // only softening the final deceleration into item 0 (DecelerateInterpolator) so it
            // glides to a stop instead of braking abruptly.
            val scroller = object : androidx.recyclerview.widget.LinearSmoothScroller(rv.context) {
                private val decel = android.view.animation.DecelerateInterpolator(2.6f)
                override fun getVerticalSnapPreference(): Int = SNAP_TO_START
                override fun calculateTimeForDeceleration(dx: Int): Int =
                    (super.calculateTimeForDeceleration(dx) * 1.55f).toInt().coerceAtLeast(220)
                override fun onTargetFound(
                    targetView: View,
                    state: RecyclerView.State,
                    action: RecyclerView.SmoothScroller.Action,
                ) {
                    val dy = calculateDyToMakeVisible(targetView, verticalSnapPreference)
                    val time = calculateTimeForDeceleration(kotlin.math.abs(dy))
                    if (time > 0) {
                        action.update(0, -dy, time, decel)
                    }
                }
            }.apply { targetPosition = 0 }
            if (firstVisibleItemIndex > 40) {
                rv.scrollToPosition(20)
            }
            val lm = rv.layoutManager
            if (lm == null) {
                cleanup()
                if (cont.isActive) cont.resumeWith(Result.success(Unit))
                return@suspendCancellableCoroutine
            }
            lm.startSmoothScroll(scroller)
            if (!lm.isSmoothScrolling) {
                cleanup()
                if (cont.isActive) cont.resumeWith(Result.success(Unit))
            }
        }
    }
}

@Composable
internal fun rememberLibraryRecyclerState(): LibraryRecyclerState = remember { LibraryRecyclerState() }

internal data class LibraryCardColors(
    val cardBg: Int,
    val cardSelectedBg: Int,
    val thumbBg: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val primary: Int,
    val onPrimary: Int,
    val secondaryContainer: Int,
    val onSecondaryContainer: Int,
    val error: Int,
    val errorContainer: Int,
    val onErrorContainer: Int,
    val ripple: Int,
)

internal data class LibraryRowModel(
    val item: DownloadEntity,
    val displayTitle: String,
    val subtitle: String,
    val dateText: String,
    val sizeText: String,
    val durationText: String?,
    /** A video's quality ("1080p"), from its file's short side as on the grid's tiles. */
    val qualityText: String? = null,
    val isCbz: Boolean = false,
    val deletedCount: Int,
)

/**
 * Native Android [RecyclerView] implementation of the Library list view, hosted inside Compose via
 * [AndroidView]. Item 0 is a [ComposeView] hosting [headerContent] (`LibraryHeader` + audio bar),
 * and every download card is a recycled native Android [View] `ViewHolder` with Coil hardware
 * thumbnails and [ItemTouchHelper] swipe-to-delete — avoiding Compose per-card composition and
 * measurement during flings on budget/midrange CPUs.
 */
@Composable
internal fun LibraryRecyclerList(
    items: List<DownloadEntity>,
    shapes: Map<String, MediaShape>,
    deletedCounts: Map<String, Int>,
    selectedIds: Set<String>,
    selectionMode: Boolean,
    activeMenuItemId: String?,
    swipeToRemove: Boolean,
    twoColumns: Boolean,
    reducedMotion: Boolean,
    userScrollEnabled: Boolean,
    bottomPadding: Dp,
    state: LibraryRecyclerState,
    headerContent: @Composable () -> Unit,
    onScrollDelta: (dy: Int, scrollValuePx: Float) -> Unit,
    onTap: (DownloadEntity) -> Unit,
    onLongPress: (DownloadEntity) -> Unit,
    onOpen: (DownloadEntity) -> Unit,
    onOpenBatch: (DownloadEntity) -> Unit,
    onOpenMenu: (item: DownloadEntity, anchorOffset: IntOffset) -> Unit,
    onSwipeDelete: (DownloadEntity) -> Unit,
    onCardTouchDown: () -> Boolean = { false },
    onCardTouchEnd: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val colors = remember(scheme) {
        LibraryCardColors(
            cardBg = scheme.surfaceContainerHigh.toArgb(),
            cardSelectedBg = lerp(scheme.surfaceContainerHigh, scheme.primaryContainer, 0.45f).toArgb(),
            thumbBg = scheme.surfaceContainerHighest.toArgb(),
            onSurface = scheme.onSurface.toArgb(),
            onSurfaceVariant = scheme.onSurfaceVariant.toArgb(),
            primary = scheme.primary.toArgb(),
            onPrimary = scheme.onPrimary.toArgb(),
            secondaryContainer = scheme.secondaryContainer.toArgb(),
            onSecondaryContainer = scheme.onSecondaryContainer.toArgb(),
            error = scheme.error.toArgb(),
            errorContainer = scheme.errorContainer.toArgb(),
            onErrorContainer = scheme.onErrorContainer.toArgb(),
            ripple = scheme.onSurface.copy(alpha = 0.12f).toArgb(),
        )
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val outerDensity = LocalDensity.current
    val bottomPaddingPx = with(outerDensity) { bottomPadding.roundToPx() }
    // Pre-warm the first 30 Library thumbnails into Coil's memory cache shortly after startup
    // (while the user is still on Home) so the very first scroll after a cold start hits RAM
    // cache instead of competing with RenderThread for disk I/O and JPEG/WebP decoding.
    val preloadThumbPx = remember(context) {
        (76f * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
    }
    androidx.compose.runtime.LaunchedEffect(items.firstOrNull()?.id, items.size) {
        if (items.isEmpty()) return@LaunchedEffect
        kotlinx.coroutines.delay(250)
        val loader = coil.Coil.imageLoader(context)
        for (item in items.take(30)) {
            if (item.thumbnailPath.isNullOrBlank() || item.status == DownloadStatus.DELETED) continue
            val req = coil.request.ImageRequest.Builder(context)
                .data(item.thumbnailModel())
                .size(preloadThumbPx, preloadThumbPx)
                .scale(Scale.FILL)
                .memoryCacheKey(thumbnailCacheKey(item.id))
                .build()
            loader.enqueue(req)
        }
    }
    val unknownSite = remember(context) { context.getString(R.string.unknown_site) }
    // Pre-format immutable row metadata once per item/shape/deletedCount change so selection taps,
    // drag-select, and menu toggles never re-run URI/date/size formatting or DiffUtil over all N items.
    val rowModels = remember(items, shapes, deletedCounts) {
        val df = historyDateFormat()
        items.map { item ->
            val domain = runCatching { URI(item.url).host?.removePrefix("www.") }.getOrNull() ?: unknownSite
            val durMs = shapes[item.id]?.durationMs
            LibraryRowModel(
                item = item,
                displayTitle = songTitle(item.title, item.artist.takeIf { item.isAudio }).ifBlank { item.url },
                subtitle = if (item.isAudio) audioSubtitle(item.artist, item.album) ?: domain else domain,
                dateText = df.format(Date(item.libraryDate)),
                sizeText = context.getString(R.string.size_x, formatFileSize(item.totalBytes)),
                durationText = durMs?.let { formatGridDuration(it) },
                qualityText = shapes[item.id]?.takeIf { !item.isAudio && it.durationMs != null }?.shortSide?.let { qualityLabel(it) },
                isCbz = isCbzDownload(item),
                deletedCount = deletedCounts[item.id] ?: 0,
            )
        }
    }

    val callbacks = remember { LibraryAdapterCallbacks() }
    callbacks.onTap = onTap
    callbacks.onLongPress = onLongPress
    callbacks.onOpen = onOpen
    callbacks.onOpenBatch = onOpenBatch
    callbacks.onOpenMenu = onOpenMenu
    callbacks.onSwipeDelete = onSwipeDelete
    callbacks.onCardTouchDown = onCardTouchDown
    callbacks.onCardTouchEnd = onCardTouchEnd
    // A card swiped away for a delete that was then called off (Cancel on the question, or
    // Android's OK refused) slides back. It stayed swiped off, only the red delete backdrop
    // where it was.
    androidx.compose.runtime.LaunchedEffect(Unit) {
        com.comfort.app.data.DeletedFiles.kept.collect { ids ->
            val rv = state.recyclerView ?: return@collect
            val adapter = rv.adapter as? LibraryRecyclerAdapter ?: return@collect
            (rv.tag as? LibrarySwipeCallback)?.putBack(rv, ids.map { adapter.positionOfId(it) }.filter { it > 0 })
        }
    }
    callbacks.onScrollDelta = onScrollDelta
    callbacks.headerContentState.value = headerContent
    callbacks.densityState.value = outerDensity
    callbacks.statusBarTopState.value = androidx.compose.foundation.layout.WindowInsets.statusBarsIgnoringVisibility
        .asPaddingValues().calculateTopPadding()

    // Where an item's card is, for the media viewer to shrink back into (ViewerOrigin): a card
    // on the screen, above the nav pill at least in part.
    androidx.compose.runtime.DisposableEffect(state) {
        val locate: (String) -> com.comfort.app.ui.viewer.ViewerOrigin.Look? = locate@{ id ->
            val rv = state.recyclerView?.takeIf { it.isShown } ?: return@locate null
            val at = IntArray(2)
            rv.getLocationInWindow(at)
            for (i in 0 until rv.childCount) {
                val holder = rv.getChildViewHolder(rv.getChildAt(i)) as? CardViewHolder ?: continue
                if (holder.itemId != id) continue
                val look = holder.thumbnailLook() ?: return@locate null
                // Any card showing above the nav pill, even in part (the viewer goes in behind the
                // pill then); one wholly behind it is off the screen.
                return@locate look.takeIf { it.rect.top >= at[1] && it.rect.top < it.visibleBottom - 8f }
            }
            null
        }
        com.comfort.app.ui.viewer.ViewerOrigin.locator = locate
        onDispose {
            if (com.comfort.app.ui.viewer.ViewerOrigin.locator === locate) com.comfort.app.ui.viewer.ViewerOrigin.locator = null
        }
    }

    LibraryHiddenCard(state)

    AndroidView(
        modifier = modifier,
        factory = { context ->
            val rv = LibraryRecyclerView(context, callbacks).apply {
                clipToPadding = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                // Instant, but for cards leaving because their files were deleted outside the
                // app (see LibraryLeaveAnimator).
                itemAnimator = LibraryLeaveAnimator()
                setItemViewCacheSize(10)
                // Keep the single header ComposeView alive in the pool when scrolled far past
                // the 10-item cache so returning to the top reuses its live composition instead
                // of recreating a 0-height ComposeView mid-scroll.
                recycledViewPool.setMaxRecycledViews(LibraryRecyclerAdapter.VIEW_TYPE_HEADER, 1)
            }
            val lm = LibraryGridLayoutManager(context, if (twoColumns) 2 else 1)
            lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int = if (position == 0) lm.spanCount else 1
            }
            rv.layoutManager = lm

            val adapter = LibraryRecyclerAdapter(context, colors, twoColumns, reducedMotion, callbacks)
            rv.adapter = adapter
            // Just switched from the grid: the cards come in one after another (LibraryViewSwitch).
            if (!reducedMotion && LibraryViewSwitch.fresh()) LibraryViewSwitch.cascadeIn(rv)

            val swipeCallback = LibrarySwipeCallback(context, adapter, callbacks)
            val swipeHelper = ItemTouchHelper(swipeCallback)
            swipeHelper.attachToRecyclerView(rv)
            swipeCallback.helper = swipeHelper
            rv.tag = swipeCallback

            // Record touch-down X so ItemTouchHelper yields the outer 80dp strips to PageSwipe
            // (matching SwipeToDeleteCard's pageSwipeEdges behavior).
            rv.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
                override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                        swipeCallback.lastDownX = e.x
                    }
                    return false
                }
            })

            // The thumbnails' parallax follows the cards when they move without a scroll too:
            // the header growing or shrinking (selecting: it becomes the selection bar) lays the
            // cards out higher or lower, no scroll event, and the pictures stood still in their
            // frames, then all jumped ~24 px at the next scroll event at the end.
            var lastParallaxLayout = Long.MIN_VALUE
            fun computeParallaxLayoutKey(recyclerView: RecyclerView): Long {
                var key = recyclerView.childCount.toLong()
                for (i in 0 until recyclerView.childCount) {
                    val c = recyclerView.getChildAt(i)
                    key = key * 31 + c.top + recyclerView.getChildAdapterPosition(c) * 7919L
                }
                return key
            }
            val preDrawListener = android.view.ViewTreeObserver.OnPreDrawListener {
                // Every row's place (the first row is often the header, whose top stays at 0 as
                // it shrinks and the cards under it move).
                val key = computeParallaxLayoutKey(rv)
                if (key != lastParallaxLayout) {
                    lastParallaxLayout = key
                    adapter.applyParallaxOnly(rv)
                }
                true
            }
            var preDrawAttached = false
            fun attachPreDraw() {
                if (!preDrawAttached && rv.viewTreeObserver.isAlive) {
                    rv.viewTreeObserver.addOnPreDrawListener(preDrawListener)
                    preDrawAttached = true
                }
            }
            fun detachPreDraw() {
                if (preDrawAttached) {
                    if (rv.viewTreeObserver.isAlive) {
                        rv.viewTreeObserver.removeOnPreDrawListener(preDrawListener)
                    }
                    preDrawAttached = false
                }
            }
            rv.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) { attachPreDraw() }
                override fun onViewDetachedFromWindow(v: View) { detachPreDraw() }
            })
            if (rv.isAttachedToWindow) attachPreDraw()
            rv.onReleasePreDraw = { detachPreDraw() }

            rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    val firstPos = lm.findFirstVisibleItemPosition().coerceAtLeast(0)
                    // Only write Compose scroll-offset state while item 0 (header) is visible;
                    // deep in the list, avoid mutating Compose state on every scroll pixel.
                    var stateChanged = false
                    if (state.firstVisibleItemIndex != firstPos) {
                        state.firstVisibleItemIndex = firstPos
                        stateChanged = true
                    }
                    val newOffset = if (firstPos == 0) {
                        val firstView = lm.findViewByPosition(0)
                        if (firstView != null) (-firstView.top).coerceAtLeast(0) else 0
                    } else 0
                    if (state.firstVisibleItemScrollOffset != newOffset) {
                        state.firstVisibleItemScrollOffset = newOffset
                        stateChanged = true
                    }
                    if (dy != 0) {
                        callbacks.onScrollDelta(dy, firstPos * 1_000_000f + newOffset)
                        state.scrollActivityTick++
                    }
                    state.syncScrollMetrics(recyclerView)
                    // Flush Compose snapshot notifications immediately while near the header so
                    // LibraryCompactBar tracks the RecyclerView header in the exact same frame.
                    if (stateChanged && firstPos == 0) {
                        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                    }
                    adapter.scrollingDown = dy > 0
                    adapter.applyScrollEffects(recyclerView)
                    // Sync the parallax layout key so the immediately following onPreDraw doesn't
                    // re-run applyParallaxOnly + imageMatrix invalidation twice per scroll frame.
                    lastParallaxLayout = computeParallaxLayoutKey(recyclerView)
                }

                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    val scrolling = newState != RecyclerView.SCROLL_STATE_IDLE
                    adapter.isScrolling = scrolling
                    state.isScrollInProgress = scrolling
                    state.syncScrollMetrics(recyclerView)
                    if (!scrolling) {
                        adapter.scrollingDown = false
                    }
                }
            })

            state.attachRecyclerView(rv)
            rv
        },
        update = { rv ->
            val lm = rv.layoutManager as LibraryGridLayoutManager
            val targetSpan = if (twoColumns) 2 else 1
            if (lm.spanCount != targetSpan) {
                lm.spanCount = targetSpan
            }
            // Disable RecyclerView's own vertical scroll while DragSelect owns the finger.
            lm.scrollEnabled = userScrollEnabled
            if (rv.paddingBottom != bottomPaddingPx) {
                rv.setPadding(0, 0, 0, bottomPaddingPx)
            }
            val adapter = rv.adapter as LibraryRecyclerAdapter
            adapter.updateConfig(
                newColors = colors,
                newTwoColumns = twoColumns,
                newReducedMotion = reducedMotion,
                newSwipeEnabled = !selectionMode && swipeToRemove,
            )
            val modelsChanged = adapter.submitModels(rowModels)
            state.restoreIfPending(rv, rowModels.size)
            adapter.updateUiState(selectedIds, selectionMode, activeMenuItemId)
            if (modelsChanged) {
                rv.post {
                    state.syncPosition(rv)
                    adapter.applyScrollEffects(rv)
                }
            }
            state.recyclerView = rv
        },
        onRelease = { rv ->
            rv.onReleasePreDraw?.invoke()
            rv.onReleasePreDraw = null
            state.detachRecyclerView(rv)
        },
    )
}

/**
 * The card whose item is out in the viewer, emptied (ViewerOrigin.hiddenCardId). Its own scope:
 * read in the list's, the change re-ran the AndroidView's update (the whole list resubmitted).
 * Applied before the frame is drawn, the same frame the viewer goes or starts to grow.
 */
@Composable
private fun LibraryHiddenCard(state: LibraryRecyclerState) {
    val id = com.comfort.app.ui.viewer.ViewerOrigin.hiddenCardId
    androidx.compose.runtime.SideEffect {
        val rv = state.recyclerView ?: return@SideEffect
        (rv.adapter as? LibraryRecyclerAdapter)?.setHiddenCard(rv, id)
    }
}

private class LibraryRecyclerView(
    context: Context,
    private val callbacks: LibraryAdapterCallbacks,
) : RecyclerView(context) {
    var onReleasePreDraw: (() -> Unit)? = null
    private var suppressCardPress = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val child = findChildViewUnder(ev.x, ev.y)
            val isCard = child != null && getChildViewHolder(child) is CardViewHolder
            suppressCardPress = isCard && callbacks.onCardTouchDown()
        }
        val handled = super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (suppressCardPress) {
                suppressCardPress = false
                callbacks.onCardTouchEnd()
            }
        }
        return handled
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        val intercepted = super.onInterceptTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_DOWN && suppressCardPress) {
            // Keep child cards from receiving ACTION_DOWN so card/button press ripples never flash,
            // while RecyclerView.onTouchEvent still receives ACTION_DOWN and scrolls on first drag.
            return true
        }
        return intercepted
    }
}

private class LibraryGridLayoutManager(context: Context, spanCount: Int) : GridLayoutManager(context, spanCount) {
    var scrollEnabled = true
    override fun canScrollVertically(): Boolean = scrollEnabled && super.canScrollVertically()
}

/**
 * The Library switching between its list and its grid: the new one's cards come in from just
 * below, fading in, one after another from the top (the header stays as it is). [at] is when the
 * switch was made; what's built within [WINDOW_MS] of it comes in that way.
 */
internal object LibraryViewSwitch {
    private const val WINDOW_MS = 450L
    const val STEP_MS = 28L
    const val MAX_STEPS = 10
    const val DURATION_MS = 320
    const val RISE_DP = 18f

    @Volatile var at = 0L

    fun switched() { at = android.os.SystemClock.uptimeMillis() }

    fun fresh(): Boolean = android.os.SystemClock.uptimeMillis() - at < WINDOW_MS

    /** The list's cards, on the first frame they're laid out (the header, item 0, left alone). */
    fun cascadeIn(rv: RecyclerView) {
        val started = android.os.SystemClock.uptimeMillis()
        val rise = RISE_DP * rv.resources.displayMetrics.density
        val observer = rv.viewTreeObserver
        observer.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val cards = (0 until rv.childCount).map { rv.getChildAt(it) }
                    .filter { rv.getChildViewHolder(it) is CardViewHolder }
                    .sortedWith(compareBy({ it.top }, { it.left }))
                if (cards.isEmpty() && android.os.SystemClock.uptimeMillis() - started < 800L) return true
                if (rv.viewTreeObserver.isAlive) rv.viewTreeObserver.removeOnPreDrawListener(this)
                cards.forEachIndexed { i, card ->
                    card.alpha = 0f
                    card.translationY = rise
                    card.animate().alpha(1f).translationY(0f)
                        .setStartDelay(minOf(i, MAX_STEPS) * STEP_MS)
                        .setDuration(DURATION_MS.toLong())
                        .setInterpolator(android.view.animation.DecelerateInterpolator(2f))
                        .start()
                }
                return true
            }
        })
    }
}
