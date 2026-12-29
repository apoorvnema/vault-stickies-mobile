package app.vaultstickies.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import app.vaultstickies.note.Images
import app.vaultstickies.note.Remind
import java.time.LocalDateTime

enum class Kind { TEXT, TASK, BULLET, NUMBER, HEADING, RULE, LINK, IMAGE;

    /** A line that is one piece, with no text to put the cursor in. */
    val isBlock get() = this == RULE || this == LINK || this == IMAGE
}

/** One line of the editor; mirrors one Markdown line, like the desktop's `<div class="ln">`. */
class EdLine(
    val key: Long,
    kind: Kind,
    indent: String,
    val marker: String,
    checked: Boolean,
    level: Int,
    value: TextFieldValue,
    raw: String?,
) {
    var kind by mutableStateOf(kind)
    var indent by mutableStateOf(indent)
    var checked by mutableStateOf(checked)
    var level by mutableStateOf(level)
    var value by mutableStateOf(value)
    /** The line exactly as read from the file, until it is edited. For links and rules, the whole line. */
    var raw: String? = raw
    /** A checklist item's reminder, shown as a chip after its text. */
    var remind by mutableStateOf<LocalDateTime?>(null)
    /** A link pasted just now: its Markdown becomes `[Page title](url)` once the title is known. */
    var fresh = false
    /** A numbered line's number and `.` or `)`. */
    var number by mutableStateOf(1)
    var delim = "."
    /** What the line's list counts from. */
    var start: Int? = null
    /** Where the line is in the file, which keeps ticked items in their place; null once it is moved. */
    var rank: Double? = null

    fun info(): ListInfo? = when (kind) {
        Kind.TASK -> ListInfo(indent.length, checked)
        Kind.BULLET -> ListInfo(indent.length)
        Kind.NUMBER -> ListInfo(indent.length, num = number, delim = delim, start = start)
        else -> null
    }

    val text get() = value.text

    fun markdown(): String {
        raw?.let { return it }
        return when (kind) {
            Kind.TASK -> "$indent$marker [${if (checked) "x" else " "}] ${remind?.let { Remind.with(value.text, it) } ?: value.text}"
            Kind.BULLET -> "$indent$marker ${value.text}"
            Kind.NUMBER -> "$indent$number$delim ${value.text}"
            Kind.HEADING -> "#".repeat(level) + " " + value.text
            Kind.RULE -> "---"
            Kind.LINK, Kind.IMAGE -> value.text
            Kind.TEXT -> value.text
        }
    }

    /** The image's file name (for [Kind.IMAGE]). */
    val file get() = Images.only(raw ?: value.text)

    /** The link's url and title (for [Kind.LINK]). */
    fun link(): Pair<String, String> {
        val m = LINK_LINE.matchEntire(raw ?: value.text) ?: return value.text to ""
        return m.groupValues[2].ifEmpty { m.groupValues[3] } to m.groupValues[1]
    }
}

/** Slash-menu entries, as on the desktop. */
enum class SlashItem(val label: String, val hint: String) {
    TEXT("Text", "Plain text"),
    H1("Heading 1", "#"),
    H2("Heading 2", "##"),
    H3("Heading 3", "###"),
    BULLET("Bulleted list", "-"),
    NUMBER("Numbered list", "1."),
    TASK("Checklist", "[ ]"),
    RULE("Divider", "---"),
    IMAGE("Image", "Photo"),
    DRAWING("Drawing", "Pen"),
    SOURCE("Markdown source", "Edit raw Markdown"),
}

/**
 * The line editor behind a note: live Markdown shortcuts, Keep-style lists,
 * dividers and link cards. Same rules as the desktop sticky editor.
 */
class EditorState {
    val lines = mutableStateListOf<EdLine>()
    var focused by mutableStateOf<Long?>(null)
    /** Line to focus next (its value already carries the cursor). */
    var pendingFocus by mutableStateOf<Long?>(null)
    /** The line showing the slash menu, and the menu's filter text. */
    var slash by mutableStateOf<Pair<Long, String>?>(null)
    /** The row being dragged. */
    var dragging by mutableStateOf<Long?>(null)
    private var nextKey = 0L
    /** The loaded body, and the same lines with their lists numbered, to tell an unedited note. */
    private var original = "" to ""

    private fun mk(kind: Kind, text: String, raw: String? = null, indent: String = "", marker: String = "-", checked: Boolean = false, level: Int = 1, cursor: Int = text.length) =
        EdLine(nextKey++, kind, indent, marker, checked, level, TextFieldValue(text, TextRange(cursor)), raw)

    private fun parseLine(s: String): EdLine {
        if (LINK_LINE.matches(s)) return mk(Kind.LINK, s, raw = s)
        if (Images.only(s) != null) return mk(Kind.IMAGE, s, raw = s)
        if (RULE_LINE.matches(s)) return mk(Kind.RULE, "", raw = s)
        TASK_LINE.matchEntire(s)?.let { val g = it.groupValues; return mk(Kind.TASK, Remind.strip(g[4]), s, g[1], g[2], g[3] != " ").also { l -> l.remind = Remind.of(g[4]) } }
        BULLET_LINE.matchEntire(s)?.let { val g = it.groupValues; return mk(Kind.BULLET, g[3], s, g[1], g[2]) }
        NUMBER_LINE.matchEntire(s)?.let {
            val g = it.groupValues
            return mk(Kind.NUMBER, g[4], s, g[1]).apply { number = g[2].toInt(); delim = g[3] }
        }
        Regex("""^(#{1,3}) (.*)$""").matchEntire(s)?.let { return mk(Kind.HEADING, it.groupValues[2], s, level = it.groupValues[1].length) }
        return mk(Kind.TEXT, s, s)
    }

    fun load(body: String) {
        lines.clear()
        lines.addAll(body.split("\n").map(::parseLine))
        lines.forEachIndexed { i, l -> l.rank = i.toDouble() }
        val before = markdown()
        renumber()
        original = before to markdown()
        showInOrder(lines.toList())
        ensureTrailingText()
        slash = null
    }

    /** Loads a version changed elsewhere, keeping the cursor on the same line of text. */
    fun reload(body: String) {
        val at = index(focused)
        val old = lines.getOrNull(at)
        val nth = if (old == null) 0 else lines.take(at).count { it.text == old.text }
        load(body)
        if (old == null) return
        val same = lines.filter { it.text == old.text }
        val line = same.getOrNull(nth) ?: same.lastOrNull() ?: lines[at.coerceAtMost(lines.lastIndex)]
        focus(line, old.value.selection.start)
    }

    private fun markdown() = inFileOrder().joinToString("\n") { it.markdown() }.trimEnd()

    /** The note's Markdown. Until something is edited it is the text as loaded, so opening a note never renumbers its file. */
    fun body(): String = markdown().let { if (it == original.second) original.first else it }

    private fun info(of: List<EdLine>): (Int) -> ListInfo? = of.map { it.info() }.let { all -> { i -> all[i] } }

    /** The lines in the order of the file, where ticked items keep their place. */
    private fun inFileOrder(): List<EdLine> = fileOrder(lines.size, info(lines)) { lines[it].rank }.map { lines[it] }

    /** Shows [file], given in file order, with the ticked items last. */
    private fun showInOrder(file: List<EdLine>) = arrange(doneLast(file.size, info(file)).map { file[it] })

    private fun arrange(order: List<EdLine>) {
        if (order == lines.toList()) return
        lines.clear()
        lines.addAll(order)
    }

    /** Every edit goes through here: afterwards the lists are numbered and the lines know their place in the file. */
    private inline fun <T> change(edit: () -> T): T {
        val out = edit()
        renumber()
        inFileOrder().forEachIndexed { i, l -> l.rank = i.toDouble() }
        return out
    }

    private fun renumber() {
        listNumbers(lines.size, info(lines)).forEachIndexed { i, x ->
            if (x == null) return@forEachIndexed
            val l = lines[i]
            if (l.number != x.num) { l.number = x.num; l.raw = null }
            l.start = x.start
        }
    }

    /** Makes a line the first of a list, or the top of the list below it. */
    private fun setNumber(l: EdLine) {
        l.start = startFor(lines.size, info(lines), index(l.key))
        l.number = l.start ?: 1
        l.raw = null
    }

    fun index(key: Long?) = lines.indexOfFirst { it.key == key }

    private fun focus(l: EdLine, cursor: Int = l.text.length) {
        l.value = l.value.copy(selection = TextRange(cursor.coerceIn(0, l.text.length)))
        pendingFocus = l.key
    }

    /** Always leave a text line at the end, so you can type after a card or divider. */
    private fun ensureTrailingText() {
        val last = lines.lastOrNull()
        if (last == null || last.kind.isBlock) lines.add(mk(Kind.TEXT, ""))
    }

    private fun insertAfter(i: Int, l: EdLine): EdLine {
        lines.add(i + 1, l)
        return l
    }

    fun onChange(i: Int, v: TextFieldValue) {
        if (lines.getOrNull(i)?.text == v.text) edit(i, v) else change { edit(i, v) }
    }

    private fun edit(i: Int, v: TextFieldValue) {
        val l = lines.getOrNull(i) ?: return
        val old = l.text
        if (v.text == old) { l.value = v; updateSlash(l); return }
        l.raw = null

        if ('\n' in v.text) return enter(i, l, v)

        // A link pasted on an empty line becomes a preview card.
        val single = v.text.trim()
        if (l.kind == Kind.TEXT && old.isEmpty() && v.text.length > 1 && Regex("""^https?://\S+$""").matches(single)) {
            l.kind = Kind.LINK; l.value = TextFieldValue(single); l.raw = single; l.fresh = true
            val next = lines.getOrNull(i + 1)
            if (next != null && next.kind == Kind.TEXT) focus(next, 0) else focus(insertAfter(i, mk(Kind.TEXT, "")))
            return
        }

        val cur = v.selection.start
        // Block shortcuts typed at the start of a line: "[] ", "# ", "- ", "---".
        if (l.kind == Kind.TEXT || l.kind == Kind.BULLET) {
            Regex("""^(?:[-*+] )?\[( |x|X)?] """).find(v.text)?.let { m ->
                if (cur == m.value.length && !Regex("""^(?:[-*+] )?\[( |x|X)?] """).containsMatchIn(old)) {
                    l.kind = Kind.TASK
                    l.checked = m.groupValues[1].isNotEmpty() && m.groupValues[1] != " "
                    l.value = TextFieldValue(v.text.substring(m.value.length), TextRange(0))
                    return
                }
            }
        }
        if (l.kind == Kind.TEXT) {
            Regex("""^(#{1,3}) """).find(v.text)?.let { m ->
                if (cur == m.value.length && !old.startsWith(m.value)) {
                    l.kind = Kind.HEADING; l.level = m.groupValues[1].length
                    l.value = TextFieldValue(v.text.substring(m.value.length), TextRange(0))
                    return
                }
            }
            Regex("""^([-*+]) """).find(v.text)?.let { m ->
                if (cur == 2 && !old.startsWith(m.value)) {
                    l.kind = Kind.BULLET
                    l.indent = ""
                    l.value = TextFieldValue(v.text.substring(2), TextRange(0))
                    return
                }
            }
            Regex("""^(\d{1,9})([.)]) """).find(v.text)?.let { m ->
                if (cur == m.value.length && !old.startsWith(m.value)) {
                    l.kind = Kind.NUMBER
                    l.indent = ""
                    l.number = m.groupValues[1].toInt(); l.start = l.number; l.delim = m.groupValues[2]
                    l.value = TextFieldValue(v.text.substring(m.value.length), TextRange(0))
                    return
                }
            }
            if (v.text == "---" && cur == 3) {
                l.kind = Kind.RULE; l.value = TextFieldValue(""); l.raw = "---"
                val next = lines.getOrNull(i + 1)
                if (next != null && next.kind == Kind.TEXT && next.text.isEmpty()) focus(next, 0) else focus(insertAfter(i, mk(Kind.TEXT, "")))
                return
            }
        }
        l.value = v
        updateSlash(l)
    }

    private fun enter(i: Int, l: EdLine, v: TextFieldValue) {
        val parts = v.text.split("\n")
        val rest = parts.drop(1)
        slash = null
        val listy = l.info() != null
        if (rest.size == 1 && listy && parts[0].isEmpty() && rest[0].isEmpty()) {
            // Enter on an empty item ends the list.
            l.kind = Kind.TEXT; l.indent = ""
            l.value = TextFieldValue("")
            return
        }
        l.value = TextFieldValue(parts[0], TextRange(parts[0].length))
        if (rest.size == 1) {
            // Enter: the new line continues a list, carrying the text after the cursor.
            val n = if (listy) mk(l.kind, rest[0], indent = l.indent, marker = l.marker, cursor = 0) else mk(Kind.TEXT, rest[0], cursor = 0)
            n.number = l.number; n.delim = l.delim; n.start = l.start
            n.rank = l.rank?.plus(0.5)
            // The rest of a ticked item stays ticked; a new item is still to do.
            val done = l.kind == Kind.TASK && l.checked
            n.checked = done && rest[0].isNotBlank()
            insertAfter(i, n)
            if (done) showInOrder(inFileOrder())
            pendingFocus = n.key
        } else {
            // Pasted lines keep their Markdown.
            var at = i
            var last = l
            for (s in rest) { last = parseLine(s).also { it.raw = null }; insertAfter(at++, last) }
            ensureTrailingText()
            focus(last)
        }
    }

    private fun updateSlash(l: EdLine) {
        val m = Regex("""^/([\w ]{0,20})$""").matchEntire(l.text)
        slash = if (l.kind == Kind.TEXT && m != null && l.value.selection.start == l.text.length) l.key to m.groupValues[1].trim() else null
    }

    fun slashItems(): List<SlashItem> {
        val q = slash?.second?.lowercase() ?: return emptyList()
        return SlashItem.entries.filter { it.label.lowercase().contains(q) }
    }

    /** Applies a slash-menu choice; returns true for one the screen carries out (Markdown source, an image, a drawing). */
    fun applySlash(item: SlashItem): Boolean = change { slashChosen(item) }

    private fun slashChosen(item: SlashItem): Boolean {
        val i = index(slash?.first)
        slash = null
        val l = lines.getOrNull(i) ?: return false
        l.value = TextFieldValue(""); l.raw = null
        when (item) {
            SlashItem.SOURCE -> return true
            SlashItem.IMAGE, SlashItem.DRAWING -> { focus(l, 0); return true }
            SlashItem.RULE -> {
                l.kind = Kind.RULE; l.raw = "---"
                val next = lines.getOrNull(i + 1)
                if (next != null && next.kind == Kind.TEXT && next.text.isEmpty()) focus(next, 0) else focus(insertAfter(i, mk(Kind.TEXT, "")))
                return false
            }
            SlashItem.TEXT -> l.kind = Kind.TEXT
            SlashItem.H1, SlashItem.H2, SlashItem.H3 -> { l.kind = Kind.HEADING; l.level = item.ordinal }
            SlashItem.BULLET -> l.kind = Kind.BULLET
            SlashItem.NUMBER -> { l.kind = Kind.NUMBER; setNumber(l) }
            SlashItem.TASK -> { l.kind = Kind.TASK; l.checked = false }
        }
        focus(l, 0)
        return false
    }

    /** Backspace with the cursor at the start of a line. Returns true if handled. */
    fun backspaceAtStart(i: Int): Boolean = change { backspace(i) }

    private fun backspace(i: Int): Boolean {
        val l = lines.getOrNull(i) ?: return false
        if (l.info() != null || l.kind == Kind.HEADING) {
            // The first Backspace drops the checkbox, bullet or heading, like Keep.
            l.kind = Kind.TEXT; l.indent = ""; l.raw = null
            return true
        }
        if (i == 0) return false
        val prev = lines[i - 1]
        if (prev.kind.isBlock) {
            lines.removeAt(i - 1) // remove the card or divider above in one go
            return true
        }
        val join = prev.text.length
        if (prev.remind == null) prev.remind = l.remind
        prev.value = TextFieldValue(prev.text + l.text, TextRange(join))
        prev.raw = null
        lines.removeAt(i)
        pendingFocus = prev.key
        return true
    }

    /** Ticks or unticks an item. It moves to the ticked ones, or back to its place. */
    fun toggleChecked(i: Int) = change {
        val l = lines.getOrNull(i) ?: return@change
        val file = inFileOrder()
        l.checked = !l.checked
        l.raw = null
        showInOrder(file)
    }

    /** The item with the cursor, for the format bar's bell. */
    fun item(): EdLine? = target()?.takeIf { it.kind == Kind.TASK }

    fun setReminder(l: EdLine, at: LocalDateTime?) {
        l.remind = at
        l.raw = null
    }

    /** Ticked items stay below the others, so they are not moved by hand; an empty line has nothing to hold. */
    fun movable(l: EdLine) = if (l.kind == Kind.TEXT) l.text.isNotBlank() else !(l.kind == Kind.TASK && l.checked)

    /** The keys of the row being dragged and those nested under it. */
    fun held(): Set<Long> {
        val i = index(dragging)
        return if (i < 0) emptySet() else lines.subList(i, groupEnd(lines.size, info(lines), i)).map { it.key }.toSet()
    }

    /** Where the row [key] lands when dropped above line [slot], held [levels] spaces to the right. */
    fun dropPlace(key: Long, slot: Int, levels: Float): DropPlace? {
        val i = index(key)
        if (i < 0) return null
        // The empty line kept at the end is not a place to drop below.
        var s = slot
        while (s == lines.size && s > 0 && lines[s - 1].let { it.kind == Kind.TEXT && it.text.isBlank() }) s--
        return dropPlace(lines.size, info(lines), i, s, lines[i].indent.length + levels)
    }

    /** Moves a line and what is nested under it one step up (-1) or down (1). */
    fun step(i: Int, dir: Int) {
        val l = lines.getOrNull(i) ?: return
        if (movable(l)) stepPlace(lines.size, info(lines), i, dir)?.let { move(i, it) }
    }

    /** Moves a line and what is nested under it to a place from [dropPlace] or [stepPlace]. */
    fun move(from: Int, to: DropPlace) = change {
        val head = lines.getOrNull(from) ?: return@change
        val order = movedOrder(lines.size, info(lines), from, to.at)
        if (head.info() != null) shift(from, to.indent - head.indent.length)
        arrange(order.map { lines[it] })
        head.rank = null // its place in the file follows from where it is now
        if (head.kind == Kind.NUMBER) setNumber(head)
        showInOrder(inFileOrder())
        ensureTrailingText()
    }

    /** Changes the indent of a line and what is nested under it. */
    private fun shift(i: Int, by: Int) {
        if (by == 0) return
        for (l in lines.subList(i, groupEnd(lines.size, info(lines), i)).toList()) {
            l.indent = " ".repeat((l.indent.length + by).coerceAtLeast(0))
            l.raw = null
        }
    }

    fun remove(i: Int) = change {
        if (i !in lines.indices) return@change
        lines.removeAt(i)
        ensureTrailingText()
        val f = lines[(i - 1).coerceAtLeast(0)]
        if (!f.kind.isBlock) focus(f)
    }

    /** Adds lines that show images after the line [at] (the last one if null), in its place when it is empty. */
    fun insertImages(files: List<String>, at: Long? = null) = change {
        if (files.isEmpty() || lines.isEmpty()) return@change
        var i = index(at).takeIf { it >= 0 } ?: lines.lastIndex
        if (lines[i].kind == Kind.TEXT && lines[i].text.isBlank()) lines.removeAt(i--)
        for (f in files) Images.line(f).let { lines.add(++i, mk(Kind.IMAGE, it, raw = it)) }
        val next = lines.getOrNull(i + 1)
        if (next != null && next.kind == Kind.TEXT) focus(next, 0) else focus(insertAfter(i, mk(Kind.TEXT, "")))
    }

    /** Shows the changed drawing [new] where [old] was; a null [new] removes it. */
    fun replaceImage(key: Long, old: String, new: String?) {
        // The note may have been loaded again meanwhile, which gives lines new keys.
        val i = index(key).takeIf { it >= 0 } ?: lines.indexOfFirst { it.kind == Kind.IMAGE && it.file == old }
        if (new == null) return remove(i)
        if (i < 0) return insertImages(listOf(new))
        val raw = Images.line(new)
        lines[i] = mk(Kind.IMAGE, raw, raw = raw)
    }

    private fun target(): EdLine? = lines.getOrNull(index(focused))?.takeIf { !it.kind.isBlock }

    /** Turns the focused line into [kind] or back to text (the format bar's list buttons). */
    fun toggleKind(kind: Kind) = change { switchKind(kind) }

    private fun switchKind(kind: Kind) {
        val l = target()
        if (l == null) {
            val last = lines.last()
            val l2 = if (last.kind == Kind.TEXT && last.text.isEmpty()) last.also { it.kind = kind; it.raw = null } else mk(kind, "").also { lines.add(it) }
            if (kind == Kind.NUMBER) setNumber(l2)
            focus(l2)
            return
        }
        l.kind = if (l.kind == kind) Kind.TEXT else kind
        if (l.kind == Kind.TEXT) l.indent = ""
        if (l.kind == Kind.NUMBER) setNumber(l)
        l.checked = false
        l.raw = null
        pendingFocus = l.key
    }

    /** Tab (1) and Shift+Tab (-1): moves a list item and what is nested under it one level in or out. */
    fun indent(dir: Int) = change {
        val l = target() ?: return@change
        if (l.info() == null) return@change
        val i = index(l.key)
        shift(i, indentTo(lines.size, info(lines), i, dir) - l.indent.length)
        if (l.kind == Kind.NUMBER) setNumber(l)
        pendingFocus = l.key
    }

    /** Bold, italic, strike, highlight or code: wraps the selection, or unwraps it when already marked. */
    fun toggleMark(mark: String) {
        val l = target() ?: return
        val t = l.text
        val sel = l.value.selection
        val a = minOf(sel.start, sel.end)
        val b = maxOf(sel.start, sel.end)
        val n = mark.length
        val v = when {
            a >= n && b + n <= t.length && t.substring(a - n, a) == mark && t.substring(b, b + n) == mark ->
                TextFieldValue(t.removeRange(b, b + n).removeRange(a - n, a), TextRange(a - n, b - n))
            b - a >= 2 * n && t.substring(a, a + n) == mark && t.substring(b - n, b) == mark ->
                TextFieldValue(t.removeRange(b - n, b).removeRange(a, a + n), TextRange(a, b - 2 * n))
            else -> TextFieldValue(t.substring(0, a) + mark + t.substring(a, b) + mark + t.substring(b), TextRange(a + n, b + n))
        }
        l.value = v
        l.raw = null
        pendingFocus = l.key
    }

    fun focusEnd() {
        val last = lines.lastOrNull() ?: return
        focus(last)
    }
}
