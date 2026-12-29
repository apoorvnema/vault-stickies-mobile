package app.vaultstickies.note

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * Reminders as they are written in the notes, the same as the sync engine's
 * `remind.rs` (desktop repository):
 *
 * - on a checklist item, `- [ ] Call mum ⏰ 2026-12-30 18:00`;
 * - on a whole note, `reminder: 2026-12-30 18:00` in the frontmatter.
 *
 * The time is the clock's time wherever the device is. Stopping a reminder
 * takes it out of the note and snoozing changes its time, so both reach other
 * devices like any other edit.
 */
object Remind {
    const val KEY = "reminder"

    private val ITEM = Regex(""" *⏰\uFE0F? *(\d{4}-\d{2}-\d{2})[ T](\d{2}:\d{2})(?!\d)""")
    private val FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    /** Reads `2026-12-30 18:00`, also as Obsidian's date-and-time property (`2026-12-30T18:00:00`) and in quotes. */
    fun parse(s: String?): LocalDateTime? = s?.trim()?.trim('"', '\'')?.replaceFirst(' ', 'T')
        ?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }

    fun format(at: LocalDateTime): String = at.format(FORMAT)

    private fun find(text: String): Pair<IntRange, LocalDateTime>? =
        ITEM.findAll(text).firstNotNullOfOrNull { m -> parse("${m.groupValues[1]} ${m.groupValues[2]}")?.let { m.range to it } }

    /** The reminder in a checklist item's text. */
    fun of(text: String): LocalDateTime? = find(text)?.second

    /** An item's text without its reminder. */
    fun strip(text: String): String = find(text)?.let { text.removeRange(it.first) } ?: text

    /** An item's text with its reminder set, changed or (null) removed. */
    fun with(text: String, at: LocalDateTime?): String {
        if (at == null) return strip(text)
        val chip = " ⏰ ${format(at)}"
        return find(text)?.let { text.replaceRange(it.first, chip) } ?: (text.trimEnd() + chip)
    }

    /** A reminder that is set: on the item [text], or on the whole note when that is null. */
    data class Set(val text: String?, val at: LocalDateTime)

    /** The reminders of the items still to do in a note's body. */
    fun items(body: String): List<Set> = body.lineSequence().mapNotNull { line ->
        val text = NoteFormat.taskText(line)?.takeIf { !NoteFormat.isDone(line) } ?: return@mapNotNull null
        of(text)?.let { Set(strip(text), it) }
    }.toList()

    /**
     * Changes the reminder of the item [text] that is set to [was], and ticks
     * the item too when [tick]. Null when there is no such item any more.
     */
    fun changeItem(body: String, text: String, was: LocalDateTime, to: LocalDateTime?, tick: Boolean): String? {
        val lines = body.split("\n").toMutableList()
        val i = lines.indexOfFirst { l -> NoteFormat.taskText(l)?.let { of(it) == was && strip(it) == text } == true }
        if (i < 0) return null
        val old = NoteFormat.taskText(lines[i]).orEmpty()
        val head = lines[i].removeSuffix(old).let { if (tick) it.replaceFirst("[ ]", "[x]") else it }
        lines[i] = head + with(old, to)
        return lines.joinToString("\n")
    }

    // ------------------------------------------------------------ showing and choosing

    /** "Today, 18:00", "Tomorrow, 08:00", "2 Jan, 09:00". [relative] is off where the text stays for days. */
    fun label(at: LocalDateTime, today: LocalDate = LocalDate.now(), relative: Boolean = true): String {
        val near = if (relative) mapOf(-1L to "Yesterday", 0L to "Today", 1L to "Tomorrow")[ChronoUnit.DAYS.between(today, at.toLocalDate())] else null
        val day = near ?: at.format(DateTimeFormatter.ofPattern(if (at.year == today.year) "d MMM" else "d MMM yyyy"))
        return "$day, ${at.format(DateTimeFormatter.ofPattern("HH:mm"))}"
    }

    /** Keep's quick choices that are still to come. */
    fun choices(now: LocalDateTime): List<Pair<String, LocalDateTime>> {
        val today = now.toLocalDate()
        return listOf(
            "Later today" to today.atTime(18, 0),
            "Tomorrow" to today.plusDays(1).atTime(8, 0),
            "Next week" to today.plusDays(8L - today.dayOfWeek.value).atTime(8, 0),
        ).filter { it.second > now }
    }
}
