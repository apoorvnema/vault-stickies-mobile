package app.vaultstickies.widget

import app.vaultstickies.data.Note
import app.vaultstickies.data.NoteImages
import app.vaultstickies.note.Images
import app.vaultstickies.note.Remind
import app.vaultstickies.ui.MdLine
import app.vaultstickies.ui.journalLabel
import app.vaultstickies.ui.plainMd
import app.vaultstickies.ui.shownLines
import java.time.LocalDateTime

/**
 * Keeps a widget small enough to reach the launcher. Android sends a widget
 * with all its rows in one message, and drops one that is too large (the limit
 * is 1 MB, and half that on its way to the launcher): the widget then stays on
 * "Loading" or can't be shown. A line with a checkbox takes 2 to 3.5 KB, so a
 * few dozen checklists are enough. The sizes here are checked in WidgetTest.
 */
object WidgetFit {
    /** The largest a widget gets, in bytes, by the estimates below. */
    const val BUDGET = 300_000
    /** A line of the single-note widget, without its text. */
    private const val TASK = 3_600
    private const val LINE = 1_500
    /** A note in the list widget and each of its lines, which share one row. */
    private const val TILE = 2_500
    private const val TILE_TASK = 2_400
    private const val TILE_LINE = 600

    /** An image, whose file is at most [NoteImages.WIDGET_BYTES]. Only the first few are shown, to leave room for the notes. */
    private const val IMAGE = 45_000
    const val MAX_IMAGES = 3

    /** A row shows at most 4 lines of text; more than this can't be seen. */
    const val MAX_TEXT = 400
    /** A task longer than this has no working checkbox: ticking sends its whole text. */
    const val MAX_TASK = 2_000
    const val MAX_NOTES = 40
    const val TILE_LINES = 6

    /** A note in the list widget: its first lines, and whether there are more. */
    data class Tile(val id: String, val color: String, val pinned: Boolean, val lines: List<MdLine>, val more: Boolean, val reminder: String? = null, val journal: String? = null)

    data class Tiles(val tiles: List<Tile>, val hidden: Int)
    data class Lines(val lines: List<MdLine>, val hidden: Int)

    fun text(s: String): String = plainMd(s.take(MAX_TEXT * 2)).take(MAX_TEXT)

    private fun time(at: LocalDateTime) = "⏰ " + Remind.label(at, relative = false)

    /** A task's text, with its reminder as on a card. */
    fun task(s: String): String = Remind.of(s)?.let { text(Remind.strip(s)) + "  " + time(it) } ?: text(s)

    private fun textOf(l: MdLine) = when (l) {
        is MdLine.Task -> l.text
        is MdLine.Bullet -> l.text
        is MdLine.Numbered -> l.text
        is MdLine.Heading -> l.text
        is MdLine.Text -> l.text
        is MdLine.Link -> l.title
        else -> ""
    }

    /** A task's text is sent twice: to show it, and to find its line when it is ticked. */
    private fun cost(l: MdLine, task: Int, line: Int): Int =
        if (l is MdLine.Image) IMAGE
        else if (l is MdLine.Task && l.text.length <= MAX_TASK) task + 2 * minOf(l.text.length, MAX_TEXT) + 2 * l.text.length
        else line + 2 * minOf(textOf(l).length, MAX_TEXT)

    private fun linesOf(body: String) = shownLines(body).dropWhile { it is MdLine.Blank }

    /** Leaves the images beyond [MAX_IMAGES] out, naming them instead. [shown] counts across notes. */
    private fun fewImages(lines: List<MdLine>, shown: IntArray): List<MdLine> = lines.map { l ->
        if (l !is MdLine.Image || shown[0]++ < MAX_IMAGES) l else MdLine.Text(l.index, name(l.file))
    }

    fun name(file: String) = if (Images.isDrawing(file)) "🖼 Drawing" else "🖼 Photo"

    /** How many of [costs] fit in the budget, from the first. */
    private fun fitting(costs: List<Int>): Int {
        var left = BUDGET
        return costs.takeWhile { left -= it; left >= 0 }.size
    }

    /** The notes the list widget shows, and how many more there are. */
    fun tiles(notes: List<Note>): Tiles {
        val images = intArrayOf(0)
        val all = notes.take(MAX_NOTES).map { n ->
            val lines = linesOf(n.body)
            Tile(n.id, n.color, n.pinned, fewImages(lines.take(TILE_LINES), images), lines.size > TILE_LINES, n.reminder?.let(::time), journalLabel(n, relative = false))
        }
        val n = fitting(all.map { t -> TILE + (if (t.reminder != null) TILE_LINE else 0) + (if (t.journal != null) TILE_LINE else 0) + t.lines.sumOf { cost(it, TILE_TASK, TILE_LINE) } })
        return Tiles(all.take(n), notes.size - n)
    }

    /** The lines the single-note widget shows, and how many more there are. */
    fun lines(body: String): Lines {
        val all = fewImages(linesOf(body), intArrayOf(0))
        val n = fitting(all.map { cost(it, TASK, LINE) })
        return Lines(all.take(n), all.size - n)
    }
}
