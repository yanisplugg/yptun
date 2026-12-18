package org.olcbox.app.ui.features.home.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.zIndex
import kotlin.math.abs

private data class SlotMetrics(
    val centerX: Float,
    val centerY: Float,
    val width: Float,
    val height: Float,
)

@Stable
class DragReorderState(
    private val onPreviewOrder: (List<String>) -> Unit,
    private val onCommitOrder: (List<String>) -> Unit,
    private val onStartHaptic: () -> Unit = {},
    private val onSwapHaptic: () -> Unit = {},
) {
    var draggingId by mutableStateOf<String?>(null)
        private set
    var draggingOffsetX by mutableFloatStateOf(0f)
        private set
    var draggingOffsetY by mutableFloatStateOf(0f)
        private set

    private var currentOrder: MutableList<String> = mutableListOf()
    private var twoColumns: Boolean = false

    // Resting (pre-graphicsLayer) slot bounds for each item id in window coordinates.
    private val slotMetrics = mutableMapOf<String, SlotMetrics>()
    private val itemCoordsMap = mutableMapOf<String, LayoutCoordinates>()
    private val handleCoordsMap = mutableMapOf<String, LayoutCoordinates>()

    // Fixed slot centers captured at drag start (since list scroll is locked while dragging).
    private var slotCentersX: FloatArray = FloatArray(0)
    private var slotCentersY: FloatArray = FloatArray(0)
    private var grabOffsetX: Float = 0f
    private var grabOffsetY: Float = 0f
    private var fallbackStepY: Float = 84f

    fun recordItemCoords(id: String, coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        itemCoordsMap[id] = coords
        val pos = coords.positionInWindow()
        val w = coords.size.width.toFloat()
        val h = coords.size.height.toFloat()
        if (w > 0f && h > 0f) {
            slotMetrics[id] = SlotMetrics(
                centerX = pos.x + w * 0.5f,
                centerY = pos.y + h * 0.5f,
                width = w,
                height = h,
            )
        }
    }

    fun recordHandleCoords(id: String, coords: LayoutCoordinates) {
        if (coords.isAttached) {
            handleCoordsMap[id] = coords
        }
    }

    fun pointerToWindow(id: String, localPos: Offset, fromHandle: Boolean): Offset? {
        if (fromHandle) {
            val coords = handleCoordsMap[id]?.takeIf { it.isAttached }
                ?: itemCoordsMap[id]?.takeIf { it.isAttached }
                ?: return null
            return coords.localToWindow(localPos)
        }
        val coords = itemCoordsMap[id]?.takeIf { it.isAttached } ?: return null
        val base = coords.localToWindow(localPos)
        return if (draggingId == id) {
            Offset(base.x + if (twoColumns) draggingOffsetX else 0f, base.y + draggingOffsetY)
        } else {
            base
        }
    }

    fun startDrag(id: String, sectionIds: List<String>, twoColumns: Boolean, fingerWindow: Offset) {
        if (sectionIds.size < 2 || id !in sectionIds) return
        val startIndex = sectionIds.indexOf(id)
        if (startIndex < 0) return

        currentOrder = sectionIds.toMutableList()
        this.twoColumns = twoColumns

        // Compute average vertical step from measured items in this section.
        val measuredHeights = sectionIds.mapNotNull { slotMetrics[it]?.height }
        val avgH = if (measuredHeights.isNotEmpty()) measuredHeights.average().toFloat() else 72f
        val step = if (twoColumns) 2 else 1
        val measuredSteps = buildList {
            for (i in 0 until sectionIds.size - step) {
                val a = slotMetrics[sectionIds[i]]?.centerY
                val b = slotMetrics[sectionIds[i + step]]?.centerY
                if (a != null && b != null && b > a) add(b - a)
            }
        }
        fallbackStepY = if (measuredSteps.isNotEmpty()) measuredSteps.average().toFloat() else avgH + 12f

        val startMetrics = slotMetrics[id]
        val baseY = startMetrics?.centerY ?: fingerWindow.y
        val baseX = startMetrics?.centerX ?: fingerWindow.x
        val colWidth = startMetrics?.width ?: 180f

        slotCentersX = FloatArray(sectionIds.size) { idx ->
            slotMetrics[sectionIds[idx]]?.centerX ?: if (twoColumns) {
                val startCol = startIndex % 2
                val idxCol = idx % 2
                baseX + (idxCol - startCol) * (colWidth + 6f)
            } else {
                baseX
            }
        }
        slotCentersY = FloatArray(sectionIds.size) { idx ->
            slotMetrics[sectionIds[idx]]?.centerY ?: run {
                val rowDelta = if (twoColumns) (idx / 2) - (startIndex / 2) else idx - startIndex
                baseY + rowDelta * fallbackStepY
            }
        }

        grabOffsetX = fingerWindow.x - slotCentersX[startIndex]
        grabOffsetY = fingerWindow.y - slotCentersY[startIndex]

        draggingId = id
        draggingOffsetX = 0f
        draggingOffsetY = 0f
        onStartHaptic()
    }

    fun dragTo(fingerWindow: Offset) {
        val id = draggingId ?: return
        var index = currentOrder.indexOf(id)
        if (index < 0 || slotCentersY.size != currentOrder.size) return

        val minY = slotCentersY.first() - fallbackStepY * 0.35f
        val maxY = slotCentersY.last() + fallbackStepY * 0.35f
        val targetCenterY = (fingerWindow.y - grabOffsetY).coerceIn(minY, maxY)
        val targetCenterX = fingerWindow.x - grabOffsetX

        var swapped = false
        if (twoColumns) {
            val step = 2
            // Horizontal swap within the same row
            val col = index % 2
            if (col == 0 && index + 1 < currentOrder.size) {
                val midX = (slotCentersX[index] + slotCentersX[index + 1]) * 0.5f
                if (targetCenterX > midX) {
                    swapInMemory(index, index + 1)
                    index += 1
                    swapped = true
                }
            } else if (col == 1 && index - 1 >= 0) {
                val midX = (slotCentersX[index - 1] + slotCentersX[index]) * 0.5f
                if (targetCenterX < midX) {
                    swapInMemory(index, index - 1)
                    index -= 1
                    swapped = true
                }
            }
            // Vertical swaps across rows (loop handles fast flicks across multiple rows)
            while (index + step < currentOrder.size && targetCenterY > slotCentersY[index + step]) {
                swapInMemory(index, index + step)
                index += step
                swapped = true
            }
            while (index - step >= 0 && targetCenterY < slotCentersY[index - step]) {
                swapInMemory(index, index - step)
                index -= step
                swapped = true
            }
        } else {
            // Single-column swaps — while loop cleanly tracks fast drags across multiple items in one frame.
            while (index + 1 < currentOrder.size && targetCenterY > slotCentersY[index + 1]) {
                swapInMemory(index, index + 1)
                index += 1
                swapped = true
            }
            while (index - 1 >= 0 && targetCenterY < slotCentersY[index - 1]) {
                swapInMemory(index, index - 1)
                index -= 1
                swapped = true
            }
        }

        if (swapped) {
            onSwapHaptic()
            onPreviewOrder(currentOrder.toList())
        }

        // Pin card visually to the finger relative to its current slot's fixed resting center.
        draggingOffsetY = targetCenterY - slotCentersY[index]
        draggingOffsetX = if (twoColumns) targetCenterX - slotCentersX[index] else 0f
    }

    private fun swapInMemory(from: Int, to: Int) {
        val tmp = currentOrder[from]
        currentOrder[from] = currentOrder[to]
        currentOrder[to] = tmp
    }

    fun endDrag() {
        val id = draggingId ?: return
        val committed = currentOrder.toList()
        draggingId = null
        draggingOffsetX = 0f
        draggingOffsetY = 0f
        currentOrder.clear()
        slotCentersX = FloatArray(0)
        slotCentersY = FloatArray(0)
        if (committed.size >= 2 && id in committed) {
            onCommitOrder(committed)
        }
    }

    fun cancelDrag() {
        draggingId = null
        draggingOffsetX = 0f
        draggingOffsetY = 0f
        currentOrder.clear()
        slotCentersX = FloatArray(0)
        slotCentersY = FloatArray(0)
    }
}

@Composable
fun rememberDragReorderState(
    onPreviewOrder: (List<String>) -> Unit,
    onCommitOrder: (List<String>) -> Unit,
): DragReorderState {
    val latestPreview by rememberUpdatedState(onPreviewOrder)
    val latestCommit by rememberUpdatedState(onCommitOrder)
    val haptic = LocalHapticFeedback.current
    val latestHaptic by rememberUpdatedState(haptic)
    return remember {
        DragReorderState(
            onPreviewOrder = { latestPreview(it) },
            onCommitOrder = { latestCommit(it) },
            onStartHaptic = { latestHaptic.performHapticFeedback(HapticFeedbackType.LongPress) },
            onSwapHaptic = { latestHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
        )
    }
}

fun Modifier.dragReorderItem(
    state: DragReorderState,
    id: String,
    sectionIdsProvider: () -> List<String>,
    twoColumns: Boolean,
    enabled: Boolean,
): Modifier {
    val isDragging = state.draggingId == id
    return this
        // Placed BEFORE graphicsLayer so coords.positionInWindow() reports the unshifted resting slot.
        .onGloballyPositioned { coords ->
            state.recordItemCoords(id, coords)
        }
        .zIndex(if (isDragging) 10f else 0f)
        .graphicsLayer {
            if (isDragging) {
                translationX = if (twoColumns) state.draggingOffsetX else 0f
                translationY = state.draggingOffsetY
                scaleX = 1.03f
                scaleY = 1.03f
                alpha = 0.96f
                shadowElevation = 18f
            }
        }
        .then(
            if (!enabled) Modifier
            else Modifier.pointerInput(state, id, twoColumns) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.type != PointerType.Mouse) return@awaitEachGesture
                    val downWin = state.pointerToWindow(id, down.position, fromHandle = false)
                        ?: return@awaitEachGesture
                    val slop = viewConfiguration.touchSlop
                    var started = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val curWin = state.pointerToWindow(id, change.position, fromHandle = false)
                                ?: continue
                            if (!started) {
                                val dy = curWin.y - downWin.y
                                val dx = curWin.x - downWin.x
                                if (abs(dy) > slop || (twoColumns && abs(dx) > slop)) {
                                    started = true
                                    state.startDrag(id, sectionIdsProvider(), twoColumns, downWin)
                                    state.dragTo(curWin)
                                    change.consume()
                                }
                            } else {
                                state.dragTo(curWin)
                                change.consume()
                            }
                        }
                    } finally {
                        if (started && state.draggingId == id) {
                            state.endDrag()
                        }
                    }
                }
            }
        )
}

fun Modifier.dragReorderHandle(
    state: DragReorderState,
    id: String,
    sectionIdsProvider: () -> List<String>,
    twoColumns: Boolean,
    enabled: Boolean,
): Modifier {
    if (!enabled) return this
    return this
        .onGloballyPositioned { coords ->
            state.recordHandleCoords(id, coords)
        }
        .pointerInput(state, id, twoColumns) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val downWin = state.pointerToWindow(id, down.position, fromHandle = true)
                    ?: return@awaitEachGesture
                down.consume()
                state.startDrag(id, sectionIdsProvider(), twoColumns, downWin)
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        val curWin = state.pointerToWindow(id, change.position, fromHandle = true)
                        if (curWin != null) {
                            state.dragTo(curWin)
                        }
                        change.consume()
                    }
                } finally {
                    if (state.draggingId == id) {
                        state.endDrag()
                    }
                }
            }
        }
}
