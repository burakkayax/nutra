package com.nutra.app.core.designsystem

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlin.math.abs

/**
 * Unified single-node tap + horizontal drag scrub gesture modifier for interactive Nutra charts.
 *
 * Yields vertical gestures immediately to parent scroll containers (LazyColumn / verticalScroll)
 * while capturing horizontal scrubs and tap-to-toggle inspections with haptic tick feedback.
 */
@Composable
fun Modifier.nutraChartScrub(
    scrubbedIndexState: State<Int?>,
    resolveIndex: (touchX: Float, widthPx: Int) -> Int?,
    onScrub: (Int?) -> Unit,
): Modifier {
    val haptic = LocalHapticFeedback.current
    val latestResolveIndex by rememberUpdatedState(resolveIndex)
    val latestOnScrub by rememberUpdatedState(onScrub)
    val latestScrubbedState by rememberUpdatedState(scrubbedIndexState)

    return this.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val pointerId = down.id
            val touchSlop = viewConfiguration.touchSlop
            var isHorizontalDrag = false
            var isCancelledOrVertical = false
            var lastIdx = -1
            var releaseX = down.position.x

            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                if (change.isConsumed) {
                    isCancelledOrVertical = true
                    break
                }
                if (!change.pressed) {
                    releaseX = change.position.x
                    break
                }
                val dx = change.position.x - down.position.x
                val dy = change.position.y - down.position.y
                if (abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                    // Vertical scroll takes priority; leave event unconsumed for parent list
                    isCancelledOrVertical = true
                    break
                }
                if (abs(dx) > touchSlop) {
                    isHorizontalDrag = true
                    change.consume()
                    val idx = latestResolveIndex(change.position.x, size.width)
                    if (idx != null) {
                        lastIdx = idx
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestOnScrub(idx)
                    }
                    break
                }
            }

            if (isHorizontalDrag) {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                    if (!change.pressed || change.isConsumed) break
                    change.consume()
                    val idx = latestResolveIndex(change.position.x, size.width)
                    if (idx != null && idx != lastIdx) {
                        lastIdx = idx
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestOnScrub(idx)
                    }
                }
            } else if (!isCancelledOrVertical) {
                val idx = latestResolveIndex(releaseX, size.width)
                if (idx != null) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    latestOnScrub(if (latestScrubbedState.value == idx) null else idx)
                }
            }
        }
    }
}
