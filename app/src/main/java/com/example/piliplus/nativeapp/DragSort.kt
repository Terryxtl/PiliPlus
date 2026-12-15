package com.example.piliplus.nativeapp

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

// Batch 6 · 拖动排序. Long-press the handle of a row and drag it, like upstream's ReorderableListView
// in fav_folder_sort, fav_sort and follow_tag_sort. Rows keep their 上移/下移 buttons for
// accessibility; nothing is sent while dragging, the page saves behind ConfirmWrite.

/**
 * Drag state for one LazyColumn. Rows are found by their LazyColumn key. [canMove] says whether
 * the dragged row may take the place of the row with the other key; [move] swaps them in the
 * caller's list; [finished] runs once when a drag ends, with the dragged key.
 */
internal class ReorderState(
    val list: LazyListState,
    private val canMove: (Any, Any) -> Boolean,
    private val move: (Any, Any) -> Unit,
    private val finished: (Any) -> Unit,
) {
    var dragged by mutableStateOf<Any?>(null)
        private set
    var offset by mutableFloatStateOf(0f)
        private set

    fun start(key: Any) {
        dragged = key
        offset = 0f
    }

    fun drag(dy: Float) {
        val key = dragged ?: return
        offset += dy
        val visible = list.layoutInfo.visibleItemsInfo
        val current = visible.firstOrNull { it.key == key } ?: return
        val middle = current.offset + offset + current.size / 2f
        val target = visible.firstOrNull {
            it.key != key && middle >= it.offset && middle <= it.offset + it.size
        } ?: return
        if (!canMove(key, target.key)) return
        move(key, target.key)
        // The row now sits where the target was; keep it under the finger.
        offset += current.offset - target.offset
    }

    fun end() {
        val key = dragged ?: return
        dragged = null
        offset = 0f
        finished(key)
    }

    fun shift(key: Any): Float = if (key == dragged) offset else 0f
}

@Composable
internal fun rememberReorderState(
    canMove: (Any, Any) -> Boolean,
    move: (Any, Any) -> Unit,
    finished: (Any) -> Unit = {},
    list: LazyListState = rememberLazyListState(),
): ReorderState {
    val canMoveNow by rememberUpdatedState(canMove)
    val moveNow by rememberUpdatedState(move)
    val finishedNow by rememberUpdatedState(finished)
    return remember(list) {
        ReorderState(list, { a, b -> canMoveNow(a, b) }, { a, b -> moveNow(a, b) }, { finishedNow(it) })
    }
}

/** Lifts the row with [key] while it is dragged. Put it on the row's outermost modifier. */
internal fun Modifier.reorderRow(state: ReorderState, key: Any): Modifier =
    zIndex(if (state.dragged == key) 1f else 0f).graphicsLayer { translationY = state.shift(key) }

/** The drag handle: long-press and drag to move the row. [label] is read by screen readers. */
@Composable
internal fun DragHandle(state: ReorderState, key: Any, label: String) {
    Box(Modifier.size(40.dp).pointerInput(state, key) {
        detectDragGesturesAfterLongPress(
            onDragStart = { state.start(key) },
            onDrag = { change, amount -> change.consume(); state.drag(amount.y) },
            onDragEnd = { state.end() },
            onDragCancel = { state.end() },
        )
    }, contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Menu, label, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Moves [key] to the index of [target] in [list], by key. Returns null when either is missing. */
internal fun <T> reorderByKey(list: List<T>, key: Any, target: Any, keyOf: (T) -> Any): List<T>? {
    val from = list.indexOfFirst { keyOf(it) == key }
    val to = list.indexOfFirst { keyOf(it) == target }
    if (from < 0 || to < 0 || from == to) return null
    return list.toMutableList().apply { add(to, removeAt(from)) }
}
