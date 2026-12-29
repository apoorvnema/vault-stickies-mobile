package app.vaultstickies.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

/** The same cases as the desktop's `tests/lists.test.js`. */
class ListsTest {
    private class Body(body: String) {
        val lines = body.split("\n")
        val n = lines.size
        private val infos = lines.map { s ->
            TASK_LINE.matchEntire(s)?.let { ListInfo(it.groupValues[1].length, it.groupValues[3] != " ") }
                ?: BULLET_LINE.matchEntire(s)?.let { ListInfo(it.groupValues[1].length) }
                ?: NUMBER_LINE.matchEntire(s)?.let { val g = it.groupValues; ListInfo(g[1].length, num = g[2].toInt(), delim = g[3]) }
        }
        val info: (Int) -> ListInfo? = { infos[it] }
    }

    private fun shown(body: String) = Body(body).run { doneLast(n, info).joinToString("\n") { lines[it] } }
    private fun numbers(body: String) = Body(body).run { listNumbers(n, info).map { it?.num } }

    private fun drop(body: String, from: Int, slot: Int, want: Int? = null): String = Body(body).run {
        val place = dropPlace(n, info, from, slot, (want ?: info(from)?.indent ?: 0).toFloat()) ?: return body
        val by = info(from)?.let { place.indent - it.indent } ?: 0
        val end = groupEnd(n, info, from)
        movedOrder(n, info, from, place.at).joinToString("\n") { i ->
            if (i in from until end) " ".repeat(info(i)?.let { it.indent + by } ?: 0) + lines[i].trimStart() else lines[i]
        }
    }

    private fun randomBody(r: Random, kinds: List<String>) =
        (0..r.nextInt(9)).joinToString("\n") { " ".repeat(2 * r.nextInt(3)) + kinds.random(r) + it }

    @Test
    fun tickedItemsShowLast() {
        assertEquals("- [ ] b\n- [ ] d\n- [x] a\n  - [ ] sub\n- [x] c\n\nAfter", shown("- [x] a\n  - [ ] sub\n- [ ] b\n- [x] c\n- [ ] d\n\nAfter"))
        assertEquals("- [ ] b\n- [x] a\n  1. one", shown("- [x] a\n  1. one\n- [ ] b"))
    }

    @Test
    fun theShownOrderLeadsBackToTheFiles() {
        val r = Random(7)
        repeat(20_000) {
            val b = Body(randomBody(r, listOf("- [ ] ", "- [x] ", "- [ ] ", "- [x] ", "- ", "1. ", "text ")))
            val order = doneLast(b.n, b.info)
            val back = fileOrder(b.n, { i -> b.info(order[i]) }) { i -> order[i].toDouble() }.map { order[it] }
            assertEquals(b.lines.joinToString("\n"), order.indices.toList(), back)
        }
    }

    @Test
    fun numbersCountUpPerListAndLevel() {
        assertEquals(listOf(1, 2, 3), numbers("1. a\n1. b\n5. c"))
        assertEquals(listOf(5, 6), numbers("5. a\n9. b"))
        assertEquals(listOf(1, 1, 2, 2, 3), numbers("1. a\n    1. x\n    7. y\n8. b\n    3. z"))
        assertEquals(listOf(1, null, 2), numbers("1. a\n    - note\n3. b"))
        assertEquals(listOf(1, null, 1, null, 4), numbers("1. a\n\n1. b\ntext\n4. c"))
        assertEquals(listOf(1, null, 3), numbers("1. a\n- x\n3. b"))
        assertEquals(listOf(1, 1, 2), numbers("1. a\n1) b\n2) c"))
        // Cards and widgets show them too.
        assertEquals(listOf(5, 6), mdLines("5. a\n5. b").map { (it as MdLine.Numbered).number })
    }

    @Test
    fun rowsFitInWhereTheyAreDropped() {
        val l = "- a\n  - a1\n- b\n- c"
        assertEquals("- b\n- a\n  - a1\n- c", drop(l, 0, 3))
        assertEquals("- c\n- a\n  - a1\n- b", drop(l, 3, 0))
        assertEquals(l, drop(l, 0, 1))
        assertEquals("- a\n  - b\n  - a1", drop("- a\n  - a1\n- b", 2, 1))
        assertEquals("- a\n  - a1\n- c\n- b", drop(l, 3, 2, 0))
        assertEquals("- a\n  - a1\n  - c\n- b", drop(l, 3, 2, 2))
        assertEquals("- a\n  - b", drop("- a\n- b", 1, 1, 2))
        assertEquals("- a\n- b", drop("- a\n  - b", 1, 1, 0))
        assertEquals("1. a\n    2. b", drop("1. a\n2. b", 1, 1, 3))
        assertEquals("- a\n  - a1\ntext\n- b", drop("text\n- a\n  - a1\n- b", 0, 2))
    }

    @Test
    fun openItemsStayAboveTheTickedOnes() {
        assertEquals("- [ ] b\n- [ ] a\n- [x] c\n- [x] d", drop("- [ ] a\n- [ ] b\n- [x] c\n- [x] d", 0, 4))
        assertEquals("- [ ] b\n- [ ] a\n- [x] c\n  - [ ] c1", drop("- [ ] a\n- [ ] b\n- [x] c\n  - [ ] c1", 0, 3))
        assertEquals("- [ ] a\n  - [x] a1\n- [ ] c\n- [ ] b", drop("- [ ] a\n  - [x] a1\n- [ ] b\n- [ ] c", 3, 2, 0))
    }

    @Test
    fun everyDropKeepsEveryLineOnce() {
        val r = Random(11)
        repeat(20_000) {
            val body = randomBody(r, listOf("- [ ] ", "- [x] ", "- ", "1. ", "text "))
            val n = body.split("\n").size
            val got = drop(body, r.nextInt(n), r.nextInt(n + 1), r.nextInt(7))
            assertEquals(body.split("\n").map { it.trim() }.sorted(), got.split("\n").map { it.trim() }.sorted())
        }
    }

    @Test
    fun steppingAndIndenting() {
        fun step(body: String, i: Int, dir: Int) = Body(body).run { stepPlace(n, info, i, dir) }
        val l = "- a\n  - a1\n- b\n- c"
        assertEquals(DropPlace(1, 0), step(l, 0, 1))
        assertEquals(DropPlace(0, 0), step(l, 2, -1))
        assertEquals(DropPlace(0, 0), step(l, 1, -1))
        assertNull(step(l, 0, -1))
        assertNull(step(l, 3, 1))
        assertNull(step("- [ ] a\n- [x] b", 0, 1))
        fun to(body: String, i: Int, dir: Int) = Body(body).run { indentTo(n, info, i, dir) }
        assertEquals(2, to("- a\n- b", 1, 1))
        assertEquals(4, to("1. a\n2. b", 1, 1))
        assertEquals(2, to("- a\n  - b", 1, 1))
        assertEquals(0, to("1. a\n    - b", 1, -1))
        val b = Body("9. new\n5. a\n6. b")
        assertEquals(5, startFor(b.n, b.info, 0))
        assertEquals(1, startFor(b.n, b.info, 2))
    }
}
