package com.comfort.app.theme

import android.view.WindowManager
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

/** How far a bottom sheet must be dragged down before letting go closes it (matches the music
 * player's ⋮ sheet: fast flicks under this distance always spring back). */
val SheetDismissDragThreshold: Dp = 160.dp

/**
 * Shared sturdy state for every bottom sheet in the app (default for [AppBottomSheet]):
 * a drag must pull the sheet at least [minDismissDrag] below its resting open position to close
 * it — shorter drags and fast flicks spring right back, matching the music player's ⋮ sheet.
 * Back presses and tapping outside still dismiss immediately.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberAppBottomSheetState(
    minDismissDrag: Dp = SheetDismissDragThreshold,
    resetKey: Any? = Unit,
): SheetState {
    val density = LocalDensity.current
    val minDismissDragPx = with(density) { minDismissDrag.toPx() }
    val stateRef = remember { arrayOfNulls<SheetState>(1) }
    val expandedOffset = remember { mutableFloatStateOf(Float.NaN) }
    val state = remember {
        SheetState(
            skipPartiallyExpanded = true,
            positionalThreshold = { with(density) { minDismissDrag.toPx() } },
            velocityThreshold = { with(density) { 10_000.dp.toPx() } },
            initialValue = SheetValue.Hidden,
            confirmValueChange = { target ->
                if (target != SheetValue.Hidden) true
                else {
                    // Back and the scrim ask with the sheet where it sits (not dragged): those close.
                    val offset = stateRef[0]?.let { runCatching { it.requireOffset() }.getOrNull() }
                    val open = expandedOffset.floatValue
                    val dragged = if (offset == null || open.isNaN()) null else offset - open
                    dragged == null || dragged < 1f || dragged >= minDismissDragPx
                }
            },
            skipHiddenState = false,
        )
    }
    stateRef[0] = state
    // Where the sheet sits open, read whenever it comes to rest there — and updated if the
    // sheet grows taller while open (e.g. importing links into a previously short sheet shifts
    // requireOffset() upward without leaving Expanded).
    LaunchedEffect(state) {
        snapshotFlow {
            Triple(
                state.currentValue,
                state.isAnimationRunning,
                runCatching { state.requireOffset() }.getOrNull(),
            )
        }.collect { (value, animating, offset) ->
            if (value == SheetValue.Expanded && !animating && offset != null) {
                val prev = expandedOffset.floatValue
                if (prev.isNaN() || offset < prev) {
                    expandedOffset.floatValue = offset
                }
            } else if (value == SheetValue.Hidden) {
                expandedOffset.floatValue = Float.NaN
            }
        }
    }
    // Re-sample the resting offset when sheet content changes size or the keyboard opens/closes.
    val imeBottom = WindowInsets.ime.getBottom(density)
    LaunchedEffect(state, resetKey, imeBottom) {
        withFrameNanos { }
        if (state.currentValue == SheetValue.Expanded && !state.isAnimationRunning) {
            runCatching { state.requireOffset() }.getOrNull()?.let { expandedOffset.floatValue = it }
        }
    }
    return state
}

/** Configures the ModalBottomSheet dialog window for edge-to-edge animated IME insets so sheets
 * using `imePadding()` glide frame-by-frame in sync with the keyboard instead of snapping. */
@Composable
private fun SyncImeDialogWindow() {
    val view = LocalView.current
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
}

/** The app's colours outside any sheet: a sheet opened from inside another isn't lifted twice. */
private val LocalSheetBaseScheme = compositionLocalOf<ColorScheme?> { null }

/**
 * Every bottom sheet in the app. In dark mode a sheet's default colour (surfaceContainerLow) is
 * the page's own near-black (#0A0A0A on pure black), so it hardly stood out from the screen behind
 * it. Here it's drawn a clear step up (surfaceContainerHighest), and the greys inside move up with
 * it: cards, chips and menus keep their contrast on the lighter sheet. Light mode is unchanged and
 * keeps [containerColor].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberAppBottomSheetState(),
    shape: Shape = SheetTopShape,
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    dragHandle: @Composable (() -> Unit)? = { BottomSheetDefaults.DragHandle() },
    contentWindowInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.windowInsets },
    /** The page's own black in dark mode, not the step up: the download sheets (a link's preview,
     * its picker and their panels), as the share screen's picker always was. */
    black: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val base = LocalSheetBaseScheme.current ?: MaterialTheme.colorScheme
    val dark = base.background.luminance() < 0.5f
    if (!dark) {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            sheetState = sheetState,
            shape = shape,
            containerColor = containerColor,
            dragHandle = dragHandle,
            contentWindowInsets = contentWindowInsets,
        ) {
            SyncImeDialogWindow()
            content()
        }
        return
    }
    if (black) {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            sheetState = sheetState,
            shape = shape,
            containerColor = base.surface,
            contentColor = base.onSurface,
            dragHandle = dragHandle,
            contentWindowInsets = contentWindowInsets,
        ) {
            SyncImeDialogWindow()
            CompositionLocalProvider(LocalSheetBaseScheme provides base) {
                MaterialTheme(colorScheme = base) { content() }
            }
        }
        return
    }
    val raised = remember(base) { raisedForSheet(base) }
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        shape = shape,
        containerColor = raised.surfaceContainerLow,
        contentColor = raised.onSurface,
        dragHandle = dragHandle,
        contentWindowInsets = contentWindowInsets,
    ) {
        SyncImeDialogWindow()
        CompositionLocalProvider(LocalSheetBaseScheme provides base) {
            MaterialTheme(colorScheme = raised) { content() }
        }
    }
}

/** [base] for a sheet's inside: matches the viewer info sheet's near-black surfaceContainerLow
 * (#0A0A0A on Deep Black), while stepping inner containers subtly above it so cards, chips, and
 * menus keep clean contrast. */
internal fun raisedForSheet(base: ColorScheme): ColorScheme {
    val sheet = base.surfaceContainerLow
    fun up(alpha: Float) = base.onSurface.copy(alpha = alpha).compositeOver(sheet)
    return base.copy(
        surface = sheet,
        surfaceContainerLowest = sheet,
        surfaceContainerLow = sheet,
        surfaceContainer = up(0.06f),
        surfaceContainerHigh = up(0.08f),
        surfaceContainerHighest = up(0.13f),
        surfaceVariant = up(0.13f),
        surfaceBright = up(0.17f),
    )
}
