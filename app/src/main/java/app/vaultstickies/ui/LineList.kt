package app.vaultstickies.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.flow.collectLatest

/** How far one space of indent moves a row to the right. */
internal val INDENT = 8.dp

private val DROP_LINE = Color(0xFFC15F3C)

/** A row being dragged: where its finger is, and where the rows are. */
private class RowDrag(private val state: EditorState, private val scroll: ScrollState) {
    /** Top and height of each row, by key, in the list. */
    val rows = HashMap<Long, Pair<Float, Int>>()
    var offset by mutableStateOf(Offset.Zero)
    var place by mutableStateOf<DropPlace?>(null)
    private var startY = 0f
    private var startScroll = 0

    /** How far the held rows are from their place: the finger's way, and what the note scrolled under it. */
    val shift get() = Offset(offset.x, offset.y + scroll.value - startScroll)
    val fingerY get() = startY + shift.y

    fun start(key: Long, y: Float) {
        startY = (rows[key]?.first ?: 0f) + y
        startScroll = scroll.value
        offset = Offset.Zero
        place = null
        state.dragging = key
    }

    fun update(indentPx: Float) {
        val key = state.dragging ?: return
        var slot = state.lines.indexOfFirst { l -> rows[l.key]?.let { (top, h) -> fingerY < top + h / 2 } ?: false }
        if (slot < 0) slot = state.lines.size
        place = state.dropPlace(key, slot, offset.x / indentPx)
    }

    /** Where the line that marks [place] goes. */
    fun markY(): Float? {
        val at = place?.at ?: return null
        val held = state.held()
        val rest = state.lines.filter { it.key !in held }
        rest.getOrNull(at)?.let { return rows[it.key]?.first }
        return rest.getOrNull(at - 1)?.let { l -> rows[l.key]?.let { it.first + it.second } }
    }

    /** -1 or 1 while the finger is near the top or bottom of what is shown. */
    fun atEdge(edge: Float): Int {
        val y = startY + offset.y - startScroll
        return if (y < edge) -1 else if (y > scroll.viewportSize - edge) 1 else 0
    }

    fun end(drop: Boolean) {
        val key = state.dragging ?: return
        val to = place
        state.dragging = null
        place = null
        if (drop && to != null) state.move(state.index(key), to)
    }
}

/**
 * The rows of a note, each with a grip on its left to drag it by, like Google
 * Keep. Sub-items come along; holding a row further right or left changes its
 * level. Open checklist items always show their grip, other rows while the
 * cursor is in them.
 */
@Composable
internal fun LineList(state: EditorState, p: Paper, style: TextStyle, scroll: ScrollState, gutter: Dp, onSource: () -> Unit, onAdd: ((AddImage) -> Unit)? = null, onImage: (EdLine) -> Unit = {}) {
    val drag = remember(state) { RowDrag(state, scroll) }
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val indentPx = with(density) { INDENT.toPx() }
    val edge = with(density) { 48.dp.toPx() }
    val held = if (state.dragging == null) emptySet() else state.held()

    // Near the top or bottom edge the note scrolls along.
    LaunchedEffect(drag) {
        snapshotFlow { if (state.dragging == null) 0 else drag.atEdge(edge) }.collectLatest { way ->
            while (way != 0) {
                withFrameNanos { }
                if (scroll.dispatchRawDelta(way * edge / 6) == 0f) break
                drag.update(indentPx)
            }
        }
    }

    Column(
        Modifier.fillMaxWidth().drawWithContent {
            drawContent()
            val y = drag.markY() ?: return@drawWithContent
            val x = gutter.toPx() + (drag.place?.indent ?: 0) * indentPx
            drawLine(DROP_LINE, Offset(x, y), Offset(size.width, y), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        },
    ) {
        state.lines.forEach { l ->
            key(l.key) {
                val up = l.key in held
                Row(
                    Modifier.fillMaxWidth()
                        .zIndex(if (up) 1f else 0f)
                        .onPlaced { drag.rows[l.key] = it.positionInParent().y to it.size.height }
                        .graphicsLayer {
                            if (up) { translationX = drag.shift.x; translationY = drag.shift.y }
                        }
                        .background(if (up) p.bar else Color.Transparent),
                ) {
                    val shown = state.movable(l) && (l.kind == Kind.TASK || state.focused == l.key || l.kind == Kind.LINK || l.kind == Kind.IMAGE || up)
                    Box(
                        Modifier.width(gutter).height(27.dp).then(
                            if (!shown) Modifier else Modifier
                                .semantics {
                                    customActions = listOf(
                                        CustomAccessibilityAction("Move up") { state.step(state.index(l.key), -1); true },
                                        CustomAccessibilityAction("Move down") { state.step(state.index(l.key), 1); true },
                                    )
                                }
                                .pointerInput(l.key, indentPx) {
                                    try {
                                        detectDragGestures(
                                            onDragStart = { drag.start(l.key, it.y); haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                                            onDragEnd = { drag.end(true) },
                                            onDragCancel = { drag.end(false) },
                                        ) { change, by ->
                                            change.consume()
                                            drag.offset += by
                                            drag.update(indentPx)
                                        }
                                    } finally {
                                        if (state.dragging == l.key) drag.end(false)
                                    }
                                },
                        ),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        if (shown) Icon(Icons.Filled.DragIndicator, "Drag to move", tint = p.faint.copy(alpha = 0.6f), modifier = Modifier.size(20.dp))
                    }
                    Box(Modifier.weight(1f)) { LineEditor(state, l, p, style, onSource, onAdd, onImage) }
                }
            }
        }
    }
}
