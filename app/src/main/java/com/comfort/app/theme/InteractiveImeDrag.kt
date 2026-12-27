package com.comfort.app.theme

import android.graphics.Insets
import android.os.Build
import android.os.CancellationSignal
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsAnimationControlListener
import android.view.WindowInsetsAnimationController
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.unit.Velocity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure decision helper for whether an interactive keyboard drag should settle open (`true`) or
 * closed (`false`) when the finger lifts.
 */
internal fun shouldSettleImeOpen(
    currentBottomPx: Float,
    hiddenBottomPx: Int,
    shownBottomPx: Int,
    velocityYPxPerSec: Float,
): Boolean {
    val span = (shownBottomPx - hiddenBottomPx).coerceAtLeast(1)
    val visibleFraction = ((currentBottomPx - hiddenBottomPx) / span).coerceIn(0f, 1f)
    return when {
        velocityYPxPerSec > 450f -> false // flung downward -> close
        velocityYPxPerSec < -450f -> true // flung upward -> keep open
        else -> visibleFraction > 0.65f // dragged down more than 35% -> close
    }
}

/**
 * Drives Android 11+ (API 30+) interactive 1:1 finger-tracked IME movement for bottom sheets so
 * dragging slowly downward pulls the keyboard (and sheet via `imePadding()`) down pixel-for-pixel,
 * reversing direction pulls both right back up, and releasing smoothly settles open or closed.
 *
 * Uses window-space coordinates via [hostCoordinates] so the sheet moving downward with
 * `imePadding()` never feeds back into local pointer deltas. Falls back cleanly to standard
 * keyboard hide on API 24-29 or if an IME refuses interactive control.
 */
@Stable
internal class InteractiveImeDragController(
    private val view: View,
    private val scope: CoroutineScope,
    private val focusManager: FocusManager,
    private val keyboardController: SoftwareKeyboardController?,
) {
    internal var hostCoordinates: LayoutCoordinates? = null

    private var animController: WindowInsetsAnimationController? = null
    private var cancelSignal: CancellationSignal? = null
    private var requesting = false
    private var activeDrag = false
    private var pointerDown = false
    private var settling = false
    private var pendingDeltaY = 0f
    private var releasedBeforeReady = false
    private var releaseVelocityY = 0f
    private var currentBottomPx = 0f
    private var settleJob: Job? = null

    fun isImeCurrentlyVisible(): Boolean {
        val insets = ViewCompat.getRootWindowInsets(view) ?: return false
        return insets.isVisible(WindowInsetsCompat.Type.ime())
    }

    /** True while the current finger gesture is actively pulling the keyboard. */
    val isActiveDrag: Boolean
        get() = activeDrag

    /** True whenever we hold or are requesting an IME animation controller (including settling). */
    val isControlling: Boolean
        get() = activeDrag || requesting || animController != null

    fun toWindowOffset(local: Offset): Offset =
        hostCoordinates?.takeIf { it.isAttached }?.localToWindow(local) ?: local

    fun onPointerDown() {
        pointerDown = true
    }

    fun onPointerUp() {
        pointerDown = false
        // If a gesture was cancelled mid-drag without a normal UP event, settle safely so the
        // WindowInsetsAnimationController is never left open in limbo.
        if (activeDrag) {
            onDragEnd(0f)
        }
    }

    /** Consumes downward/upward pixel deltas (`deltaY > 0` = pulling down) to move the keyboard
     * 1:1 with the finger. Returns how much of `deltaY` was consumed by the keyboard. */
    fun onDragDelta(deltaY: Float): Float {
        if (deltaY == 0f) return 0f
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            if (deltaY > 18f && isImeCurrentlyVisible()) {
                focusManager.clearFocus(force = true)
                keyboardController?.hide()
                return deltaY
            }
            return 0f
        }
        return onDragDeltaApi30(deltaY)
    }

    fun onDragEnd(velocityY: Float = 0f) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            activeDrag = false
            return
        }
        onDragEndApi30(velocityY)
    }

    fun dispose() {
        settleJob?.cancel()
        settleJob = null
        cancelSignal?.cancel()
        cancelSignal = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val ctrl = animController
            animController = null
            if (ctrl != null && ctrl.isReady && !ctrl.isFinished && !ctrl.isCancelled) {
                runCatching { ctrl.finish(isImeCurrentlyVisible()) }
            }
        }
        requesting = false
        activeDrag = false
        pointerDown = false
        settling = false
        pendingDeltaY = 0f
        releasedBeforeReady = false
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun onDragDeltaApi30(deltaY: Float): Float {
        if (settling) {
            settleJob?.cancel()
            settleJob = null
            settling = false
        }

        val ctrl = animController
        if (ctrl != null && ctrl.isReady && !ctrl.isFinished && !ctrl.isCancelled) {
            activeDrag = true
            return applyDeltaToController(ctrl, deltaY)
        }

        if (requesting) {
            pendingDeltaY += deltaY
            return if (deltaY > 0f || pendingDeltaY > 0f) deltaY else 0f
        }

        // Start interactive control only when pulling downward while the keyboard is open.
        if (deltaY <= 0f || !isImeCurrentlyVisible()) return 0f
        val insetsController = view.windowInsetsController ?: return 0f

        requesting = true
        activeDrag = true
        releasedBeforeReady = false
        releaseVelocityY = 0f
        pendingDeltaY = deltaY
        val signal = CancellationSignal()
        cancelSignal = signal

        insetsController.controlWindowInsetsAnimation(
            WindowInsets.Type.ime(),
            -1L,
            null,
            signal,
            object : WindowInsetsAnimationControlListener {
                override fun onReady(controller: WindowInsetsAnimationController, types: Int) {
                    requesting = false
                    cancelSignal = null
                    animController = controller
                    currentBottomPx = controller.currentInsets.bottom.toFloat()
                    val buffered = pendingDeltaY
                    pendingDeltaY = 0f
                    if (buffered != 0f) {
                        applyDeltaToController(controller, buffered)
                    }
                    if (releasedBeforeReady) {
                        releasedBeforeReady = false
                        settleControllerApi30(controller, releaseVelocityY)
                    }
                }

                override fun onFinished(controller: WindowInsetsAnimationController) {
                    if (animController === controller) animController = null
                    requesting = false
                    activeDrag = false
                    settling = false
                    pendingDeltaY = 0f
                    releasedBeforeReady = false
                }

                override fun onCancelled(controller: WindowInsetsAnimationController?) {
                    val wasRefusedBeforeReady = controller == null && requesting
                    val shouldFallbackHide = wasRefusedBeforeReady &&
                        (pendingDeltaY > 36f || (releasedBeforeReady && releaseVelocityY > 450f))
                    if (controller == null || animController === controller) animController = null
                    requesting = false
                    activeDrag = false
                    settling = false
                    pendingDeltaY = 0f
                    releasedBeforeReady = false
                    cancelSignal = null
                    if (shouldFallbackHide) {
                        focusManager.clearFocus(force = true)
                        keyboardController?.hide()
                    }
                }
            },
        )
        return deltaY
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun applyDeltaToController(controller: WindowInsetsAnimationController, deltaY: Float): Float {
        val hidden = controller.hiddenStateInsets.bottom
        val shown = controller.shownStateInsets.bottom
        if (shown <= hidden) return 0f

        val prev = currentBottomPx
        val next = (prev - deltaY).coerceIn(hidden.toFloat(), shown.toFloat())
        val consumedY = prev - next
        currentBottomPx = next

        val visibleFraction = ((next - hidden) / (shown - hidden)).coerceIn(0f, 1f)
        runCatching {
            controller.setInsetsAndAlpha(
                Insets.of(0, 0, 0, next.roundToInt()),
                1f,
                1f - visibleFraction,
            )
        }
        return consumedY
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun onDragEndApi30(velocityY: Float) {
        activeDrag = false
        if (requesting) {
            releasedBeforeReady = true
            releaseVelocityY = velocityY
            return
        }
        if (settling) return
        val ctrl = animController ?: return
        settleControllerApi30(ctrl, velocityY)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun settleControllerApi30(controller: WindowInsetsAnimationController, velocityY: Float) {
        if (!controller.isReady || controller.isFinished || controller.isCancelled) {
            animController = null
            activeDrag = false
            settling = false
            return
        }
        val hidden = controller.hiddenStateInsets.bottom
        val shown = controller.shownStateInsets.bottom
        val keepOpen = shouldSettleImeOpen(currentBottomPx, hidden, shown, velocityY)
        val targetBottom = if (keepOpen) shown.toFloat() else hidden.toFloat()
        val startBottom = currentBottomPx

        settling = true
        settleJob?.cancel()
        settleJob = scope.launch {
            try {
                val anim = Animatable(startBottom)
                anim.animateTo(
                    targetValue = targetBottom,
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                ) {
                    if (!controller.isReady || controller.isFinished || controller.isCancelled) return@animateTo
                    currentBottomPx = value
                    val visibleFraction = ((value - hidden) / (shown - hidden).coerceAtLeast(1)).coerceIn(0f, 1f)
                    runCatching {
                        controller.setInsetsAndAlpha(
                            Insets.of(0, 0, 0, value.roundToInt()),
                            1f,
                            1f - visibleFraction,
                        )
                    }
                }
                if (controller.isReady && !controller.isFinished && !controller.isCancelled) {
                    runCatching { controller.finish(keepOpen) }
                }
                if (!keepOpen) {
                    focusManager.clearFocus(force = true)
                }
            } finally {
                if (animController === controller) animController = null
                activeDrag = false
                settling = false
            }
        }
    }

    /** Connects inner scrollable lists inside a bottom sheet so scrolling down past the top hands
     * off cleanly to interactive 1:1 keyboard dragging without letting ModalBottomSheet detach. */
    val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput) return Offset.Zero
            if (isControlling && available.y != 0f) {
                // While interactive IME control is active, consume scroll so ModalBottomSheet
                // never drags away from the keyboard; Initial-pass window-space tracking drives
                // exact 1:1 motion while the finger is down.
                return if (pointerDown) Offset(0f, available.y) else Offset(0f, onDragDelta(available.y))
            }
            return Offset.Zero
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput) return Offset.Zero
            if (available.y > 0f && isImeCurrentlyVisible()) {
                val took = onDragDelta(available.y)
                if (took != 0f) return Offset(0f, took)
            }
            return Offset.Zero
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (isControlling) {
                // Only settle here if the finger already lifted (if a child scrollable cancelled
                // because our Initial pass took over mid-gesture, pointerDown is still true and
                // interactiveImeDrag will settle on the real finger lift).
                if (!pointerDown) {
                    onDragEnd(available.y)
                }
                return Velocity(0f, available.y)
            }
            return Velocity.Zero
        }
    }
}

@Composable
internal fun rememberInteractiveImeDragController(): InteractiveImeDragController {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val controller = remember(view, scope, focusManager, keyboardController) {
        InteractiveImeDragController(view, scope, focusManager, keyboardController)
    }
    DisposableEffect(controller) {
        onDispose { controller.dispose() }
    }
    return controller
}

/** Lets bottom sheets (drag handle, header, buttons, and scrolled-to-top lists) drag an open
 * keyboard down and back up 1:1 with the finger in stable window coordinates while leaving ALL
 * pointer events completely untouched whenever the keyboard is closed. */
internal fun Modifier.interactiveImeDrag(controller: InteractiveImeDragController): Modifier =
    this
        .onGloballyPositioned { controller.hostCoordinates = it }
        .pointerInput(controller) {
            val startSlop = viewConfiguration.touchSlop * 0.75f
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (!controller.isControlling && !controller.isImeCurrentlyVisible()) {
                    return@awaitEachGesture
                }
                controller.onPointerDown()
                try {
                    val tracker = VelocityTracker()
                    var lastWindowPos = controller.toWindowOffset(down.position)
                    tracker.addPosition(down.uptimeMillis, lastWindowPos)
                    var totalDx = 0f
                    var totalDy = 0f
                    var pointerId = down.id
                    var ignoredGesture = false

                    while (true) {
                        val initialEvent = awaitPointerEvent(PointerEventPass.Initial)
                        val initialChange = initialEvent.changes.firstOrNull { it.id == pointerId }
                            ?: initialEvent.changes.firstOrNull()
                            ?: break
                        pointerId = initialChange.id

                        val windowPos = controller.toWindowOffset(initialChange.position)
                        val windowDelta = windowPos - lastWindowPos
                        lastWindowPos = windowPos

                        if (!initialChange.pressed) {
                            if (controller.isActiveDrag) {
                                val vy = runCatching { tracker.calculateVelocity().y }.getOrDefault(0f)
                                controller.onDragEnd(vy)
                            }
                            break
                        }

                        tracker.addPosition(initialChange.uptimeMillis, windowPos)

                        if (controller.isActiveDrag) {
                            if (windowDelta.y != 0f) {
                                controller.onDragDelta(windowDelta.y)
                            }
                            initialChange.consume()
                            continue
                        }

                        val mainEvent = awaitPointerEvent(PointerEventPass.Main)
                        val mainChange = mainEvent.changes.firstOrNull { it.id == pointerId }
                            ?: mainEvent.changes.firstOrNull()
                            ?: break

                        if (!mainChange.pressed) {
                            if (controller.isActiveDrag) {
                                val vy = runCatching { tracker.calculateVelocity().y }.getOrDefault(0f)
                                controller.onDragEnd(vy)
                            }
                            break
                        }

                        if (mainChange.isConsumed || ignoredGesture) {
                            continue
                        }

                        totalDx += windowDelta.x
                        totalDy += windowDelta.y
                        if (abs(totalDx) > startSlop && abs(totalDx) > abs(totalDy)) {
                            // Horizontal gesture (e.g. chip row scroll) — hands off completely.
                            ignoredGesture = true
                            continue
                        }
                        if (abs(totalDy) > startSlop) {
                            if (totalDy > 0f && (controller.isImeCurrentlyVisible() || controller.isControlling)) {
                                controller.onDragDelta(windowDelta.y.coerceAtLeast(1f))
                                mainChange.consume()
                            } else if (totalDy < 0f) {
                                // Dragging upward on a non-scrollable area while keyboard is open.
                                ignoredGesture = true
                            }
                        }
                    }
                } finally {
                    controller.onPointerUp()
                }
            }
        }
