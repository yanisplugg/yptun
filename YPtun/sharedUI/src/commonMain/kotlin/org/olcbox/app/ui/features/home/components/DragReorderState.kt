package org.olcbox.app.ui.features.home.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.zIndex
import kotlin.math.abs

@Stable
class DragReorderState(
    private val onPreviewOrder: (List<String>) -> Unit,
    private val onCommitOrder: (List<String>) -> Unit,
) {
    var draggingId by mutableStateOf<String?>(null)
        private set
    var draggingOffsetX by mutableFloatStateOf(0f)
        private set
    var draggingOffsetY by mutableFloatStateOf(0f)
        private set

    private var currentOrder: MutableList<String> = mutableListOf()
    private var twoColumns: Boolean = false
    private val itemWidths = mutableMapOf<String, Float>()
    private val itemHeights = mutableMapOf<String, Float>()
    private val latestSections = mutableMapOf<String, List<String>>()

    fun registerSection(id: String, sectionIds: List<String>) {
        latestSections[id] = sectionIds
    }

    fun recordSize(id: String, width: Float, height: Float) {
        if (width > 0f) itemWidths[id] = width
        if (height > 0f) itemHeights[id] = height
    }

    fun startDrag(id: String, fallbackSectionIds: List<String>, twoColumns: Boolean) {
        val sectionIds = latestSections[id] ?: fallbackSectionIds
        if (sectionIds.size < 2 || id !in sectionIds) return
        draggingId = id
        draggingOffsetX = 0f
        draggingOffsetY = 0f
        currentOrder = sectionIds.toMutableList()
        this.twoColumns = twoColumns
    }

    fun dragBy(delta: Offset) {
        val id = draggingId ?: return
        val index = currentOrder.indexOf(id)
        if (index < 0) return

        draggingOffsetX += delta.x
        draggingOffsetY += delta.y

        val width = itemWidths[id] ?: 200f
        val height = itemHeights[id] ?: 80f

        if (twoColumns) {
            val col = index % 2
            if (col == 0 && draggingOffsetX > width * 0.5f && index + 1 < currentOrder.size) {
                swap(index, index + 1)
                draggingOffsetX -= width
                return
            }
            if (col == 1 && draggingOffsetX < -width * 0.5f && index - 1 >= 0) {
                swap(index, index - 1)
                draggingOffsetX += width
                return
            }
            val step = 2
            if (draggingOffsetY > height * 0.55f && index + step < currentOrder.size) {
                val targetHeight = itemHeights[currentOrder[index + step]] ?: height
                swap(index, index + step)
                draggingOffsetY -= targetHeight
            } else if (draggingOffsetY < -height * 0.55f && index - step >= 0) {
                val targetHeight = itemHeights[currentOrder[index - step]] ?: height
                swap(index, index - step)
                draggingOffsetY += targetHeight
            }
        } else {
            if (draggingOffsetY > height * 0.55f && index + 1 < currentOrder.size) {
                val nextId = currentOrder[index + 1]
                val nextHeight = itemHeights[nextId] ?: height
                swap(index, index + 1)
                draggingOffsetY -= nextHeight
            } else if (draggingOffsetY < -height * 0.55f && index - 1 >= 0) {
                val prevId = currentOrder[index - 1]
                val prevHeight = itemHeights[prevId] ?: height
                swap(index, index - 1)
                draggingOffsetY += prevHeight
            }
        }
    }

    private fun swap(from: Int, to: Int) {
        val tmp = currentOrder[from]
        currentOrder[from] = currentOrder[to]
        currentOrder[to] = tmp
        onPreviewOrder(currentOrder.toList())
    }

    fun endDrag() {
        val id = draggingId ?: return
        val committed = currentOrder.toList()
        draggingId = null
        draggingOffsetX = 0f
        draggingOffsetY = 0f
        currentOrder.clear()
        if (committed.size >= 2 && id in committed) {
            onCommitOrder(committed)
        }
    }

    fun cancelDrag() {
        draggingId = null
        draggingOffsetX = 0f
        draggingOffsetY = 0f
        currentOrder.clear()
    }
}

@Composable
fun rememberDragReorderState(
    onPreviewOrder: (List<String>) -> Unit,
    onCommitOrder: (List<String>) -> Unit,
): DragReorderState {
    val latestPreview by rememberUpdatedState(onPreviewOrder)
    val latestCommit by rememberUpdatedState(onCommitOrder)
    return remember {
        DragReorderState(
            onPreviewOrder = { latestPreview(it) },
            onCommitOrder = { latestCommit(it) },
        )
    }
}

fun Modifier.dragReorderItem(
    state: DragReorderState,
    id: String,
    sectionIds: List<String>,
    twoColumns: Boolean,
    enabled: Boolean,
): Modifier {
    if (enabled) {
        state.registerSection(id, sectionIds)
    }
    val isDragging = state.draggingId == id
    return this
        .onGloballyPositioned { coords ->
            state.recordSize(id, coords.size.width.toFloat(), coords.size.height.toFloat())
        }
        .zIndex(if (isDragging) 1f else 0f)
        .graphicsLayer {
            if (isDragging) {
                translationX = if (twoColumns) state.draggingOffsetX else 0f
                translationY = state.draggingOffsetY
                scaleX = 1.02f
                scaleY = 1.02f
                shadowElevation = 12f
            }
        }
        .then(
            if (!enabled) Modifier
            else Modifier
                .pointerInput(state, id, twoColumns) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (down.type != PointerType.Mouse) return@awaitEachGesture
                        val slop = viewConfiguration.touchSlop
                        var started = false
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    break
                                }
                                val delta = change.positionChange()
                                if (!started) {
                                    val total = change.position - down.position
                                    if (abs(total.y) > slop || (twoColumns && abs(total.x) > slop)) {
                                        started = true
                                        state.startDrag(id, sectionIds, twoColumns)
                                        state.dragBy(total)
                                        change.consume()
                                    }
                                } else {
                                    if (delta != Offset.Zero) {
                                        state.dragBy(delta)
                                    }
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
                .pointerInput(state, id, twoColumns) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { state.startDrag(id, sectionIds, twoColumns) },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            state.dragBy(dragAmount)
                        },
                        onDragEnd = { state.endDrag() },
                        onDragCancel = { state.endDrag() },
                    )
                }
        )
}

fun Modifier.dragReorderHandle(
    state: DragReorderState,
    id: String,
    sectionIds: List<String>,
    twoColumns: Boolean,
    enabled: Boolean,
): Modifier {
    if (!enabled) return this
    state.registerSection(id, sectionIds)
    return this.pointerInput(state, id, twoColumns) {
        detectDragGestures(
            onDragStart = { state.startDrag(id, sectionIds, twoColumns) },
            onDrag = { change, dragAmount ->
                change.consume()
                state.dragBy(dragAmount)
            },
            onDragEnd = { state.endDrag() },
            onDragCancel = { state.endDrag() },
        )
    }
}
