package app.vaultstickies.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import app.vaultstickies.note.Drawing
import app.vaultstickies.note.Stroke
import kotlin.math.hypot
import kotlin.math.min
import androidx.compose.ui.graphics.drawscope.Stroke as Line

/** The same colors and sizes as the desktop's drawing board. */
private val INKS = listOf(0xFF202124, 0xFF5F6368, 0xFFD93025, 0xFFF29900, 0xFF188038, 0xFF1A73E8, 0xFF9334E6, 0xFFA0522D).map { it.toInt() }

internal enum class Pen(val label: String, val icon: ImageVector, val widths: List<Float>, val opacity: Float) {
    PEN("Pen", drawIcon("m4 20 1-4L16 5l3 3L8 19l-4 1zM14 7l3 3"), listOf(2f, 4f, 8f), 1f),
    MARKER("Highlighter", drawIcon("m9 15-3-3 9-9 5 5-9 9zM6 12l-1 4 2 2 4-1M3 21h8"), listOf(14f, 20f, 28f), 0.4f),
    ERASER("Eraser", drawIcon("m7 20-4-4a1.5 1.5 0 0 1 0-2L13 4a1.5 1.5 0 0 1 2 0l5 5a1.5 1.5 0 0 1 0 2l-9 9zM8 9l7 7M7 20h13"), emptyList(), 1f),
}

private fun drawIcon(path: String): ImageVector = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
    .addPath(addPathNodes(path), stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
    .build()

/** The strokes on the board, with undo and redo. */
internal class Board(start: List<Stroke>) {
    var strokes by mutableStateOf(start)
        private set
    private var past by mutableStateOf(listOf<List<Stroke>>())
    private var future by mutableStateOf(listOf<List<Stroke>>())
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    fun change(next: List<Stroke>) {
        past = past + listOf(strokes)
        future = emptyList()
        strokes = next
    }

    fun undo() {
        val to = past.lastOrNull() ?: return
        future = future + listOf(strokes)
        past = past.dropLast(1)
        strokes = to
    }

    fun redo() {
        val to = future.lastOrNull() ?: return
        past = past + listOf(strokes)
        future = future.dropLast(1)
        strokes = to
    }

    /** Removes the strokes at a point. One drag of the eraser ([continued]) is one step to undo. Returns whether any were. */
    fun erase(x: Float, y: Float, slack: Float, continued: Boolean): Boolean {
        val left = strokes.filter { it.distance(x, y) > it.width / 2 + slack }
        if (left.size == strokes.size) return false
        if (continued) strokes = left else change(left)
        return true
    }

    /** What to save: the file, empty for an empty board, or null when nothing changed. */
    fun result(): String? = if (canUndo) Drawing.svg(strokes) else null
}

private fun Stroke.path() = Path().also { p ->
    p.moveTo(points[0], points[1])
    if (size == 1) p.lineTo(points[0], points[1])
    for (i in 1 until size) p.lineTo(points[2 * i], points[2 * i + 1])
}

private fun DrawScope.line(s: Stroke, path: Path) =
    drawPath(path, Color(s.color), alpha = s.opacity, style = Line(s.width, cap = StrokeCap.Round, join = StrokeJoin.Round))

/**
 * The drawing board: a white sheet with a pen, a highlighter and an eraser.
 * Going back keeps the drawing, like Google Keep; [onDone] gets its file, an
 * empty text when it was emptied, or null when nothing changed.
 */
@OptIn(ExperimentalComposeUiApi::class) // the pointer's positions between frames
@Composable
internal fun DrawScreen(start: Drawing?, onDone: (String?) -> Unit) {
    val board = remember { Board(start?.strokes.orEmpty()) }
    var pen by remember { mutableStateOf(Pen.PEN) }
    var color by remember { mutableIntStateOf(INKS[0]) }
    var size by remember { mutableIntStateOf(1) }
    /** The stroke being drawn. */
    var current by remember { mutableStateOf<Stroke?>(null) }
    val done = { onDone(board.result()) }
    BackHandler { done() }

    val view = LocalView.current
    DisposableEffect(view) {
        val bars = (view.context as? Activity)?.window?.let { WindowCompat.getInsetsController(it, view) }
        val was = bars?.isAppearanceLightStatusBars
        bars?.isAppearanceLightStatusBars = true
        onDispose { if (was != null) bars.isAppearanceLightStatusBars = was }
    }

    val ink = Color(0xFF202124)
    val bar = Color(0xFFF1F3F4)
    val on = Color(0xFF1A73E8)
    Column(Modifier.fillMaxSize().background(bar).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = done) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to the note", tint = ink) }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = board::undo, enabled = board.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo", tint = ink.copy(alpha = if (board.canUndo) 1f else 0.3f)) }
            IconButton(onClick = board::redo, enabled = board.canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "Redo", tint = ink.copy(alpha = if (board.canRedo) 1f else 0.3f)) }
            TextButton(onClick = done) { Text("Done", color = ink) }
        }

        // The sheet's unit is a dp, so a line is as thick as on the desktop.
        val density = LocalDensity.current.density
        var scale by remember { mutableFloatStateOf(density) }
        var origin by remember { mutableStateOf(Offset.Zero) }
        val paths = remember(board.strokes) { board.strokes.map { it to it.path() } }
        Canvas(
            Modifier.weight(1f).fillMaxWidth().background(Color.White).clipToBounds().pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val erase = pen == Pen.ERASER || down.type == PointerType.Eraser
                    var erased = false
                    val points = ArrayList<Float>()
                    fun at(p: Offset) {
                        val x = (p.x - origin.x) / scale
                        val y = (p.y - origin.y) / scale
                        if (erase) {
                            if (board.erase(x, y, 8 * density / scale, erased)) erased = true
                            return
                        }
                        val n = points.size
                        if (n > 0 && hypot(x - points[n - 2], y - points[n - 1]) * scale < 1.5f * density) return
                        points += x; points += y
                    }
                    fun show() {
                        if (!erase) current = Stroke(color, pen.widths[size], pen.opacity, points.toFloatArray())
                    }
                    at(down.position); show()
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        c.historical.forEach { at(it.position) }
                        at(c.position); show()
                        c.consume()
                        if (!c.pressed) break
                    }
                    current?.let { board.change(board.strokes + it) }
                    current = null
                }
            },
        ) {
            if (start != null) {
                scale = min(density, min(this.size.width / start.width, this.size.height / start.height))
                origin = Offset(
                    (this.size.width - start.width * scale) / 2 - start.x * scale,
                    (this.size.height - start.height * scale) / 2 - start.y * scale,
                )
            }
            withTransform({ translate(origin.x, origin.y); scale(scale, scale, Offset.Zero) }) {
                paths.forEach { (s, path) -> line(s, path) }
                current?.let { line(it, it.path()) }
            }
        }

        @Composable
        fun Tool(label: String, selected: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(if (selected) on.copy(alpha = 0.16f) else Color.Transparent)
                    .clickable(onClickLabel = label, onClick = onClick),
                contentAlignment = Alignment.Center,
            ) { content() }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            Pen.entries.forEach { t -> Tool(t.label, pen == t, { pen = t }) { Icon(t.icon, t.label, tint = ink) } }
            Spacer(Modifier.size(12.dp))
            listOf("Thin", "Medium", "Thick").forEachIndexed { i, label ->
                Tool(label, size == i, { size = i }) { Box(Modifier.size((6 + 5 * i).dp).clip(CircleShape).background(ink)) }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp), horizontalArrangement = Arrangement.Center) {
            INKS.forEach { c ->
                Box(
                    Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = "Color") { color = c; if (pen == Pen.ERASER) pen = Pen.PEN },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(32.dp).border(2.dp, if (c == color) on else Color.Transparent, CircleShape).padding(5.dp)
                            .clip(CircleShape).background(Color(c)),
                    )
                }
            }
        }
    }
}
