package app.vaultstickies.ui

import kotlin.math.abs

/*
 * The rules for lists: ticked items last, automatic numbers, and moving rows.
 * The desktop's `ui/lists.js`, function by function, with the same tests.
 *
 * The functions work on line numbers. `info(i)` describes line `i`, and is null
 * for anything but a list line.
 */

/** A list line: its indent, whether it is ticked (null: no checkbox), and for a numbered one its number, `.` or `)`, and what its list counts from. */
class ListInfo(val indent: Int, val done: Boolean? = null, val num: Int? = null, val delim: String = ".", val start: Int? = null)

val NUMBER_LINE = Regex("""^(\s*)(\d{1,9})([.)]) (.*)$""")

/** The end (exclusive) of line [i] and the lines nested under it. */
fun groupEnd(n: Int, info: (Int) -> ListInfo?, i: Int): Int {
    val it = info(i) ?: return i + 1
    var j = i + 1
    while (j < n && (info(j)?.indent ?: -1) > it.indent) j++
    return j
}

/**
 * Goes through the lines, and hands each run of checklist items side by side to
 * [arrange]: the items to do and the ticked ones, each a list of line numbers
 * (the item and what is nested under it). Returns all line numbers as arranged.
 */
private fun arrangeRuns(n: Int, info: (Int) -> ListInfo?, arrange: (List<List<Int>>, List<List<Int>>) -> List<List<Int>>): List<Int> {
    fun walk(from: Int, to: Int): List<Int> {
        val out = mutableListOf<Int>()
        var i = from
        while (i < to) {
            val first = info(i)
            if (first?.done == null) { out += i++; continue }
            val todo = mutableListOf<List<Int>>()
            val done = mutableListOf<List<Int>>()
            while (i < to) {
                val it = info(i)
                if (it?.done == null || it.indent != first.indent) break
                val end = minOf(to, groupEnd(n, info, i))
                (if (it.done) done else todo) += listOf(i) + walk(i + 1, end)
                i = end
            }
            arrange(todo, done).forEach { out += it }
        }
        return out
    }
    return walk(0, n)
}

/**
 * The order to show [n] lines in: within each run of checklist items, ticked
 * ones go after those still to do, like Google Keep. An item keeps the lines
 * nested under it. The file keeps its own order, so an unticked item is back in its place.
 */
fun doneLast(n: Int, info: (Int) -> ListInfo?): List<Int> = arrangeRuns(n, info) { todo, done -> todo + done }

/**
 * The reverse of [doneLast]: the order the shown lines have in the file.
 * [rank] is where a line was in the file, or null for a line that is new or was
 * moved: it goes after the item shown above it.
 */
fun fileOrder(n: Int, info: (Int) -> ListInfo?, rank: (Int) -> Double?): List<Int> {
    fun ranked(items: List<List<Int>>): List<Pair<List<Int>, Double>> {
        var last: Double? = null
        val known = items.map { lines -> lines to (rank(lines[0]) ?: last).also { last = it } }
        val first = known.firstNotNullOfOrNull { it.second }
        return known.map { (lines, at) -> lines to (at ?: first?.minus(0.5) ?: -1.0) }
    }
    return arrangeRuns(n, info) { todo, done ->
        val a = ArrayDeque(ranked(todo))
        val b = ArrayDeque(ranked(done))
        buildList {
            while (a.isNotEmpty() || b.isNotEmpty()) {
                val from = if (b.isEmpty() || (a.isNotEmpty() && a.first().second <= b.first().second)) a else b
                add(from.removeFirst().first)
            }
        }
    }
}

/** A line's number, and what its list counts from. */
data class ListNumber(val num: Int, val start: Int)

/**
 * The number each numbered line gets (null for other lines). A list counts up
 * from its first number; the start is kept so that the next item takes over
 * when the first one goes. Lists end at any line that isn't nested in them,
 * also an empty one.
 */
fun listNumbers(n: Int, info: (Int) -> ListInfo?): List<ListNumber?> {
    class Open(val indent: Int, val delim: String, val start: Int, var next: Int)
    val open = mutableListOf<Open>()
    return (0 until n).map { i ->
        val it = info(i)
        if (it == null) { open.clear(); return@map null }
        open.retainAll { l -> l.indent < it.indent || (l.indent == it.indent && it.num != null && l.delim == it.delim) }
        if (it.num == null) return@map null
        val list = open.find { l -> l.indent == it.indent }
            ?: (it.start ?: it.num).let { s -> Open(it.indent, it.delim, s, s) }.also(open::add)
        ListNumber(list.next++, list.start)
    }
}

/** What a numbered line at [i] would count from if it were the first: the start of the list it is put on top of, or 1. */
fun startFor(n: Int, info: (Int) -> ListInfo?, i: Int): Int {
    val it = info(i) ?: return 1
    val j = groupEnd(n, info, i)
    val next = if (j < n) info(j) else null
    return if (next?.num != null && next.indent == it.indent && next.delim == it.delim) next.start ?: next.num else 1
}

/** How far lines nested under this one are indented. Under a number, Markdown needs more room. */
private fun ListInfo.childIndent() = indent + if (num == null) 2 else 4

/** The new indent of list line [i] after indenting ([dir] 1) or outdenting (-1). */
fun indentTo(n: Int, info: (Int) -> ListInfo?, i: Int, dir: Int): Int {
    fun at(k: Int) = if (k in 0 until n) info(k) else null
    val ind = at(i)?.indent ?: return 0
    var p = i - 1
    while ((at(p)?.indent ?: -1) > ind) p--
    if (dir > 0) {
        val above = at(p) ?: return ind + 2
        return if (above.indent == ind) above.childIndent() else ind
    }
    while ((at(p)?.indent ?: -1) >= ind) p--
    return at(p)?.indent ?: 0
}

/** Where moved rows land: above line [at], counted without them, at [indent]. */
data class DropPlace(val at: Int, val indent: Int)

/**
 * Where line [from] (with what is nested under it) lands when dropped above line
 * [slot], wanted at indent [want]; null when that is where it is. An item stays
 * above the ticked ones, and nothing is dropped between an item and its
 * sub-items without becoming one of them.
 */
fun dropPlace(n: Int, info: (Int) -> ListInfo?, from: Int, slot: Int, want: Float): DropPlace? {
    val to = groupEnd(n, info, from)
    val size = to - from
    val me = info(from)
    fun it(k: Int) = if (k < 0 || k >= n - size) null else info(if (k < from) k else k + size)
    var at = if (slot <= from) slot else if (slot >= to) slot - size else from
    var ind = 0
    if (me == null) {
        while ((it(at)?.indent ?: 0) > 0 && it(at - 1) != null) at++
    } else {
        while (true) {
            // The levels that fit here: next to the line above or one of its parents, or under it.
            val low = it(at)?.indent ?: 0
            val levels = mutableListOf<Int>()
            var top = Int.MAX_VALUE
            var k = at - 1
            while (true) {
                val l = it(k--) ?: break
                if (l.indent >= top) continue
                if (top == Int.MAX_VALUE && l.done != true) levels += if (low > l.indent) low else l.childIndent()
                top = l.indent
                levels += top
            }
            ind = levels.filter { it >= low }.minByOrNull { abs(it - want) } ?: low
            if (me.done != false) break
            var ticked = -1
            top = ind + 1
            k = at - 1
            while (true) {
                val l = it(k) ?: break
                if (l.indent < top) { top = l.indent; if (l.done == true) ticked = k }
                k--
            }
            if (ticked < 0) break
            at = ticked
        }
    }
    return if (at == from && (me == null || ind == me.indent)) null else DropPlace(at, ind)
}

/** The place for one step up ([dir] -1) or down (1): past the item next to it, or into or out of a sub-list. */
fun stepPlace(n: Int, info: (Int) -> ListInfo?, i: Int, dir: Int): DropPlace? {
    val me = info(i)
    val end = groupEnd(n, info, i)
    val slot = if (dir < 0) {
        if (i == 0) return null
        var s = i - 1
        while (me != null && s > 0 && (info(s)?.indent ?: -1) > me.indent) s--
        s
    } else {
        if (end >= n) return null
        if (me != null && info(end)?.indent == me.indent) groupEnd(n, info, end) else end + 1
    }
    return dropPlace(n, info, i, slot, (me?.indent ?: 0).toFloat())
}

/** All line numbers after moving line [from] and its sub-items to [at] (see [dropPlace]). */
fun movedOrder(n: Int, info: (Int) -> ListInfo?, from: Int, at: Int): List<Int> {
    val group = (from until groupEnd(n, info, from)).toList()
    val rest = (0 until n).filter { it !in group }
    return rest.take(at) + group + rest.drop(at)
}
