package com.comfort.app.ui.viewer

import com.comfort.app.theme.AppBottomSheet
import com.comfort.app.theme.SheetDragController
import com.comfort.app.theme.fillBelow
import com.comfort.app.theme.shouldDismissSheet
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToInt

/** The viewer's info sheets: [modal] a ModalBottomSheet as before; otherwise a sheet in the page
 * itself with no dim (its dim caught every touch): drawn on every page of the pager, it moves
 * with its item as the viewer is swiped. Dragged down by its handle or content, or Back, closes it.
 * Sits at the bottom of the box it's drawn in. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ViewerSheet(
    modal: Boolean,
    onDismiss: () -> Unit,
    containerColor: Color,
    shape: Shape = com.comfort.app.theme.SheetTopShape,
    // Slides up as it opens; a neighbouring page's (built during a swipe) is simply there.
    animateIn: Boolean = true,
    // The page on screen: only its sheet answers Back (see below).
    isCurrent: Boolean = true,
    // Set by the viewer when tapping outside or toggling ⓘ so the sheet slides down softly.
    dismissRequested: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (modal) {
        AppBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = com.comfort.app.ui.main.rememberSturdySheetState(),
            containerColor = containerColor,
            shape = shape,
            dragHandle = { BottomSheetDefaults.DragHandle() },
            content = content,
        )
        return
    }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val drag = remember { SheetDragController(if (animateIn) 2000f else 0f) }
    val openSpec = com.comfort.app.theme.sheetOpenSpec<Float>()
    LaunchedEffect(Unit) {
        if (animateIn) drag.animatePushOpen(scope, openSpec)
    }
    var sheetHeight by remember { mutableFloatStateOf(0f) }
    val exitOvershootPx = with(density) { 64.dp.toPx() }
    val backTravel = with(density) { 56.dp.toPx() }
    LaunchedEffect(dismissRequested) {
        if (dismissRequested && !drag.dismissing) {
            val targetH = sheetHeight.takeIf { it > 0f } ?: 2000f
            drag.animatePopOut(scope, targetH, fastOut = true) { onDismiss() }
        } else if (!dismissRequested && drag.dismissing) {
            drag.animatePushOpen(scope, openSpec)
        }
    }
    // Back: follows the gesture down a little (Android 13 and later), then slides away cleanly.
    // Only the page on screen's sheet answers so a neighbouring page never steals Back.
    androidx.activity.compose.PredictiveBackHandler(enabled = isCurrent && !drag.dismissing) { events ->
        try {
            events.collect { drag.snapTo(it.progress * backTravel) }
        } catch (e: CancellationException) {
            if (!drag.dismissing) drag.animateToOpen(scope)
            throw e
        }
        val targetH = sheetHeight.takeIf { it > 0f } ?: 2000f
        drag.animatePopOut(scope, targetH, fastOut = true) { onDismiss() }
    }
    fun releaseSheet(velocityPx: Float) {
        if (drag.dismissing) return
        val h = sheetHeight.takeIf { it > 0f } ?: 2000f
        if (shouldDismissSheet(drag.offset, velocityPx, h, density.density)) {
            drag.animateDismiss(
                scope = scope,
                targetHeightPx = h,
                initialVelocity = velocityPx,
                extraPx = exitOvershootPx,
            ) { onDismiss() }
        } else {
            drag.animateToOpen(scope, initialVelocity = velocityPx)
        }
    }
    val pullDown = remember(density) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y >= 0f || drag.offset <= 0f) return Offset.Zero
                val used = maxOf(available.y, -drag.offset)
                drag.dragBy(used)
                return Offset(0f, used)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y <= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
                drag.dragBy(available.y)
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (drag.offset <= 0f) return Velocity.Zero
                releaseSheet(available.y)
                return available
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (drag.offset > 0f && !drag.isAnimating) {
                    releaseSheet(0f)
                }
                return Velocity.Zero
            }
        }
    }
    val dragState = rememberDraggableState { d -> drag.dragBy(d) }
    // Leave room for the viewer's top bar (back + ⓘ buttons) so the sheet can grow tall enough to
    // show all of ExifDetailsSheet's cards without hiding its bottom rows behind a 60% cap, while
    // still keeping the top bar clear and tappable in both portrait and landscape.
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(
                WindowInsets.displayCutout
                    .union(WindowInsets.statusBarsIgnoringVisibility)
                    .only(WindowInsetsSides.Top)
            )
            .padding(top = 64.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .onSizeChanged { sheetHeight = it.height.toFloat() }
                .offset { IntOffset(0, drag.offset.roundToInt()) }
                .fillBelow(containerColor)
                .pointerInput(drag) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (drag.dismissing) event.changes.forEach { it.consume() }
                        }
                    }
                }
                // Any part that doesn't scroll drags it; scrolling content hands over via pullDown.
                // Vertical only: a sideways swipe still turns the viewer's page.
                .draggable(
                    orientation = Orientation.Vertical,
                    enabled = !drag.dismissing,
                    state = dragState,
                    onDragStarted = { drag.cancelAnimation() },
                    onDragStopped = { velocity -> releaseSheet(velocity) },
                )
                .nestedScroll(pullDown),
            shape = shape,
            color = containerColor,
        ) {
            Column(Modifier.navigationBarsPadding()) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { BottomSheetDefaults.DragHandle() }
                content()
            }
        }
    }
}
