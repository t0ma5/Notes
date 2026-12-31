package notesync.app.ui

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.unit.toRect
import androidx.compose.ui.zIndex

class Spot(val index: Int, val key: Any, val corner: IntOffset, val size: IntSize)

// What dragging needs to know of a list or a grid
interface Scrolled {
    val places: List<Spot>
    val width: Int
    val top: Int
    val bottom: Int
    val canGoUp: Boolean
    val canGoDown: Boolean
    val first: Int

    // Stays where it is, whatever moves
    fun hold()
    suspend fun scrollBy(step: Float)
}

private class ScrolledList(private val list: LazyListState) : Scrolled {
    private val layout get() = list.layoutInfo
    override val places get() = layout.visibleItemsInfo.map { Spot(it.index, it.key, IntOffset(0, it.offset), IntSize(width, it.size)) }
    override val width get() = layout.viewportSize.width
    override val top get() = layout.viewportStartOffset
    override val bottom get() = layout.viewportEndOffset - layout.afterContentPadding
    override val canGoUp get() = list.canScrollBackward
    override val canGoDown get() = list.canScrollForward
    override val first get() = list.firstVisibleItemIndex
    override fun hold() = list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
    override suspend fun scrollBy(step: Float) {
        list.scrollBy(step)
    }
}

private class ScrolledGrid(private val grid: LazyGridState) : Scrolled {
    private val layout get() = grid.layoutInfo
    override val places get() = layout.visibleItemsInfo.map { Spot(it.index, it.key, it.offset, it.size) }
    override val width get() = layout.viewportSize.width
    override val top get() = layout.viewportStartOffset
    override val bottom get() = layout.viewportEndOffset - layout.afterContentPadding
    override val canGoUp get() = grid.canScrollBackward
    override val canGoDown get() = grid.canScrollForward
    override val first get() = grid.firstVisibleItemIndex
    override fun hold() = grid.requestScrollToItem(grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset)
    override suspend fun scrollBy(step: Float) {
        grid.scrollBy(step)
    }
}

// Moves items by dragging. The order changes only here while dragging, and is saved when the finger lifts. Items as wide
// as the list only go up and down. Narrower ones are tiles beside each other, and go anywhere among the other tiles.
@Stable
class Reorder(private val list: Scrolled) {
    // The order while dragging; null = nothing is being dragged
    var order by mutableStateOf<List<String>?>(null)
        private set
    var dragged by mutableStateOf<String?>(null)
        private set
    private var corner by mutableStateOf(Offset.Zero)
    private var isTile = false

    private fun place(id: String?) = list.places.firstOrNull { it.key == id }

    fun shift(id: String): Offset = if (id == dragged) place(id)?.let { corner - it.corner.toOffset() } ?: Offset.Zero else Offset.Zero

    fun start(id: String, ids: List<String>) {
        val item = place(id) ?: return
        corner = item.corner.toOffset()
        isTile = item.size.width < list.width * 3 / 4
        order = ids
        dragged = id
    }

    fun drag(amount: Offset) {
        corner += if (isTile) amount else Offset(0f, amount.y)
        settle()
    }

    private fun settle() {
        val ids = order ?: return
        val places = list.places
        val item = places.firstOrNull { it.key == dragged } ?: return
        val target = (if (isTile) under(ids, places, item) else beside(ids, places, item)) ?: return
        // The list holds on to its first visible item, which would scroll it along
        if (list.first in minOf(item.index, target.index)..maxOf(item.index, target.index)) {
            list.hold()
        }
        order = ids.toMutableList().apply {
            remove(item.key)
            add(ids.indexOf(target.key), item.key as String)
        }
    }

    // The neighbor that is half covered
    private fun beside(ids: List<String>, places: List<Spot>, item: Spot): Spot? {
        val index = ids.indexOf(dragged)
        val above = places.firstOrNull { it.key == ids.getOrNull(index - 1) }
        val below = places.firstOrNull { it.key == ids.getOrNull(index + 1) }
        return when {
            above != null && above.corner.y < item.corner.y && corner.y < above.corner.y + above.size.height / 2f -> above
            below != null && below.corner.y > item.corner.y && corner.y + item.size.height > below.corner.y + below.size.height / 2f -> below
            else -> null
        }
    }

    // The tile that the middle of the dragged one is over
    private fun under(ids: List<String>, places: List<Spot>, item: Spot): Spot? {
        val middle = corner + Offset(item.size.width / 2f, item.size.height / 2f)
        val target = places.firstOrNull { it.key != dragged && it.key in ids && IntRect(it.corner, it.size).toRect().contains(middle) } ?: return null
        // Not before the last change is on the screen, or it would go back and forth
        val isShown = (item.index < target.index) == (ids.indexOf(dragged) < ids.indexOf(target.key))
        return target.takeIf { isShown }
    }

    // Returns the new order when it changed
    fun stop(ids: List<String>): List<String>? = order.takeIf { it != ids }.also {
        order = null
        dragged = null
    }

    // Its item is not on the screen any more, for example because the note was deleted on another device: nobody would
    // tell that the finger lifts
    fun drop(id: String) {
        if (id == dragged) {
            order = null
            dragged = null
        }
    }

    // -1 = held near the top, 1 = near the bottom, 0 = anywhere else, and where scrolling on would take its place in the
    // list off the screen, which would end the dragging
    fun edge(size: Float): Int {
        val item = place(dragged) ?: return 0
        return when {
            corner.y < list.top + size && list.canGoUp && item.corner.y < list.bottom - size -> -1
            corner.y + item.size.height > list.bottom - size && list.canGoDown && item.corner.y + item.size.height > list.top + size -> 1
            else -> 0
        }
    }

    suspend fun scroll(step: Float) {
        while (true) {
            withFrameNanos { }
            list.scrollBy(step)
            settle()
        }
    }
}

@Composable
fun rememberReorder(list: LazyListState): Reorder = rememberReorder(remember(list) { ScrolledList(list) })

@Composable
fun rememberReorder(grid: LazyGridState): Reorder = rememberReorder(remember(grid) { ScrolledGrid(grid) })

@Composable
private fun rememberReorder(list: Scrolled): Reorder {
    val reorder = remember(list) { Reorder(list) }
    val (edgeSize, step) = with(LocalDensity.current) { 40.dp.toPx() to 6.dp.toPx() }
    val edge by remember(reorder, edgeSize) { derivedStateOf { reorder.edge(edgeSize) } }
    if (edge != 0) {
        LaunchedEffect(reorder, edge) { reorder.scroll(edge * step) }
    }
    return reorder
}

// For the whole item
fun Modifier.movedBy(reorder: Reorder, id: String) = zIndex(if (reorder.dragged == id) 1f else 0f)
    .graphicsLayer {
        val shift = reorder.shift(id)
        translationX = shift.x
        translationY = shift.y
    }

// For the part that is dragged: a handle at once, a whole item after a long press
@Composable
fun Modifier.dragToMove(reorder: Reorder, id: String, ids: List<String>, longPress: Boolean, onMoved: (List<String>) -> Unit): Modifier {
    val haptics = LocalHapticFeedback.current
    val currentIds by rememberUpdatedState(ids)
    val moved by rememberUpdatedState(onMoved)
    DisposableEffect(reorder, id) {
        onDispose { reorder.drop(id) }
    }
    return pointerInput(reorder, id, longPress) {
        val start: (Offset) -> Unit = {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            reorder.start(id, currentIds)
        }
        val drag: (PointerInputChange, Offset) -> Unit = { change, amount ->
            change.consume()
            reorder.drag(amount)
        }
        val stop: () -> Unit = { reorder.stop(currentIds)?.let(moved) }
        if (longPress) {
            detectDragGesturesAfterLongPress(start, stop, stop, drag)
        } else {
            detectDragGestures(start, stop, stop, drag)
        }
    }
}
