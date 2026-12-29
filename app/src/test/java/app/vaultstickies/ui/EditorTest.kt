package app.vaultstickies.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorTest {
    private fun preview(s: String, cursor: Int?) = LivePreview(Color.Black, Color.Gray, cursor).filter(AnnotatedString(s))

    @Test
    fun markersAreHiddenAwayFromTheCursor() {
        val t = preview("a **bold** and ~~gone~~ ==hl== [[Hub|Alias]] [site](https://x.io) *it*", null)
        assertEquals("a bold and gone hl Alias site it", t.text.text)
        // Offsets map both ways and stay in range.
        val s = "a **bold** b"
        val m = preview(s, null)
        assertEquals("a bold b", m.text.text)
        assertEquals(2, m.offsetMapping.originalToTransformed(2))
        assertEquals(2, m.offsetMapping.originalToTransformed(4)) // inside the hidden "**"
        assertEquals(6, m.offsetMapping.originalToTransformed(10))
        for (o in 0..s.length) {
            val tt = m.offsetMapping.originalToTransformed(o)
            assertTrue(tt in 0..m.text.length)
        }
        for (tt in 0..m.text.length) assertTrue(m.offsetMapping.transformedToOriginal(tt) in 0..s.length)
    }

    @Test
    fun markersShowAtTheCursor() {
        assertEquals("a **bold** b", preview("a **bold** b", 5).text.text)
        assertEquals("a bold b", preview("a **bold** b", 11).text.text)
    }

    private fun type(st: EditorState, i: Int, text: String) = st.onChange(i, TextFieldValue(text, TextRange(text.length)))

    @Test
    fun roundTripKeepsLinesUnchanged() {
        val body = "# Title\n- [ ] milk\n  - [x] eggs\n* star bullet\n---\nhttps://example.com\n[Site](https://x.io)\nplain **b**"
        val st = EditorState()
        st.load(body)
        assertEquals(body, st.body())
        assertEquals(Kind.HEADING, st.lines[0].kind)
        assertEquals(Kind.RULE, st.lines[4].kind)
        assertEquals(Kind.LINK, st.lines[5].kind)
        assertEquals(Kind.TEXT, st.lines.last().kind) // a text line after the link card
    }

    // Same cases as the iPhone app's DoneLastTests.
    @Test
    fun tickedItemsShowLastAndKeepTheirLines() {
        val body = "Shopping\n- [x] Milk\n  - [ ] skimmed\n- [ ] Bread\n- [x] Eggs\n- [ ] Tea\n\nAfter"
        assertEquals(listOf(0, 3, 5, 1, 2, 4, 6, 7), shownLines(body).map { it.index })
        assertEquals(listOf(1, 0, 2, 4, 3), shownLines("- [x] a\n- [ ] b\nText\n- [x] c\n- [ ] d").map { it.index })
        // Nested items are sorted too, inside their parent.
        assertEquals(listOf(0, 2, 1, 3), shownLines("- [ ] a\n  - [x] b\n  - [ ] c\n- [ ] d").map { it.index })
    }

    @Test
    fun tickingMovesTheItemToTheBottomOfItsList() {
        val st = EditorState()
        st.load("List\n- [ ] a\n  - note\n- [ ] b\n- [ ] c\n\nAfter")
        val a = st.lines[1].key
        st.toggleChecked(1)
        // Only shown there: the file keeps its order.
        assertEquals("List\n- [x] a\n  - note\n- [ ] b\n- [ ] c\n\nAfter", st.body())
        assertEquals(3, st.index(a)) // the same line, so the cursor stays with it
        // Unticked, it is back in its place, also after closing the note.
        val again = EditorState()
        again.load(st.body())
        assertEquals("a", again.lines[3].text)
        for (s in listOf(st, again)) {
            s.toggleChecked(3)
            assertEquals(listOf("List", "a", "note", "b", "c", "", "After"), s.lines.map { it.text })
            assertEquals("List\n- [ ] a\n  - note\n- [ ] b\n- [ ] c\n\nAfter", s.body())
        }
    }

    @Test
    fun openingANoteDoesNotRewriteItsOrder() {
        val body = "- [x] a\n- [ ] b"
        val st = EditorState()
        st.load(body)
        assertEquals("b", st.lines[0].text)
        assertEquals(body, st.body()) // unedited: nothing to save
        type(st, 0, "bb")
        assertEquals("- [x] a\n- [ ] bb", st.body())
    }

    @Test
    fun typingWithTickedItemsShownLast() {
        val st = EditorState()
        st.load("- [ ] a\n- [x] b\n- [ ] c")
        st.onChange(0, TextFieldValue("a\n", TextRange(2)))
        type(st, 1, "a2")
        assertEquals("- [ ] a\n- [ ] a2\n- [x] b\n- [ ] c", st.body())
        // Enter on a ticked item starts a new one, still to do.
        st.onChange(3, TextFieldValue("b\n", TextRange(2)))
        assertEquals(listOf("a", "a2", "c", "", "b"), st.lines.map { it.text })
        assertEquals("", st.lines[st.index(st.pendingFocus)].text)
    }

    @Test
    fun numberedListsNumberThemselves() {
        val st = EditorState()
        st.load("")
        type(st, 0, "1. ")
        assertEquals(Kind.NUMBER, st.lines[0].kind)
        type(st, 0, "one")
        st.onChange(0, TextFieldValue("one\n", TextRange(4)))
        type(st, 1, "three")
        st.onChange(0, TextFieldValue("one\n", TextRange(4)))
        type(st, 1, "two")
        assertEquals("1. one\n2. two\n3. three", st.body())
        st.focused = st.lines[1].key
        st.indent(1)
        assertEquals("1. one\n    1. two\n2. three", st.body())
        st.indent(-1)
        st.backspaceAtStart(0)
        assertEquals("one\n1. two\n2. three", st.body())
        st.toggleKind(Kind.NUMBER)
        assertEquals("one\ntwo\n1. three", st.body())
    }

    @Test
    fun openingANoteDoesNotRenumberItsFile() {
        val st = EditorState()
        st.load("5. a\n5. b\n5. c")
        assertEquals(listOf(5, 6, 7), st.lines.map { it.number })
        assertEquals("5. a\n5. b\n5. c", st.body())
        st.step(2, -1)
        assertEquals("5. a\n6. c\n7. b", st.body())
        st.step(1, -1)
        assertEquals("5. c\n6. a\n7. b", st.body())
    }

    @Test
    fun rowsMoveWithTheirSubItems() {
        val st = EditorState()
        st.load("- [ ] a\n  - [ ] a1\n- [ ] b\n- [x] c\n- [ ] d\n")
        val a = st.lines[0].key
        st.dragging = a
        assertEquals(setOf(a, st.lines[1].key), st.held())
        st.dragging = null
        st.move(0, st.dropPlace(a, st.lines.size, 0f)!!) // below everything: still above the ticked one
        assertEquals(listOf("b", "d", "a", "a1", "c"), st.lines.map { it.text }.take(5))
        assertEquals("- [ ] b\n- [x] c\n- [ ] d\n- [ ] a\n  - [ ] a1", st.body())
        // Held further right, a row becomes a sub-item.
        val d = st.lines[1].key
        st.move(1, st.dropPlace(d, 1, 2f)!!)
        assertEquals("- [ ] b\n  - [ ] d\n- [x] c\n- [ ] a\n  - [ ] a1", st.body())
        assertFalse(st.movable(st.lines.first { it.checked }))
    }

    @Test
    fun blockShortcuts() {
        val st = EditorState()
        st.load("")
        type(st, 0, "[] ")
        assertEquals(Kind.TASK, st.lines[0].kind)
        assertEquals("", st.lines[0].text)
        type(st, 0, "milk")
        assertEquals("- [ ] milk", st.body())

        st.load("")
        type(st, 0, "## ")
        assertEquals(Kind.HEADING, st.lines[0].kind)
        type(st, 0, "Plan")
        assertEquals("## Plan", st.body())

        st.load("")
        type(st, 0, "- ")
        assertEquals(Kind.BULLET, st.lines[0].kind)

        st.load("")
        type(st, 0, "---")
        assertEquals(Kind.RULE, st.lines[0].kind)
        assertEquals("---", st.body())
    }

    @Test
    fun enterContinuesAndEndsLists() {
        val st = EditorState()
        st.load("- [ ] milk")
        st.onChange(0, TextFieldValue("- [ ] milk".removePrefix("- [ ] ") + "\n", TextRange(5)))
        assertEquals(Kind.TASK, st.lines[1].kind)
        assertEquals("- [ ] milk\n- [ ] ", st.lines.joinToString("\n") { it.markdown() })
        // Enter on the empty item ends the list.
        st.onChange(1, TextFieldValue("\n", TextRange(1)))
        assertEquals(Kind.TEXT, st.lines[1].kind)
        assertEquals("- [ ] milk", st.body())
    }

    @Test
    fun backspaceDropsMarkerThenJoins() {
        val st = EditorState()
        st.load("one\n- [ ] two")
        assertTrue(st.backspaceAtStart(1))
        assertEquals("one\ntwo", st.body())
        assertTrue(st.backspaceAtStart(1))
        assertEquals("onetwo", st.body())
        assertFalse(st.backspaceAtStart(0))
    }

    @Test
    fun slashMenuAndMarks() {
        val st = EditorState()
        st.load("")
        st.focused = st.lines[0].key
        type(st, 0, "/che")
        assertEquals(listOf(SlashItem.TASK), st.slashItems())
        st.applySlash(SlashItem.TASK)
        assertEquals(Kind.TASK, st.lines[0].kind)
        type(st, 0, "word")
        st.lines[0].value = TextFieldValue("word", TextRange(0, 4))
        st.toggleMark("**")
        assertEquals("- [ ] **word**", st.body())
        st.toggleMark("**")
        assertEquals("- [ ] word", st.body())
        st.indent(1)
        assertEquals("  - [ ] word", st.body())
    }

    @Test
    fun pastedLinkBecomesCard() {
        val st = EditorState()
        st.load("")
        st.onChange(0, TextFieldValue("https://example.com/page", TextRange(24)))
        assertEquals(Kind.LINK, st.lines[0].kind)
        assertEquals("https://example.com/page", st.body())
    }

    @Test
    fun reloadingKeepsTheCursorOnItsLine() {
        val s = EditorState()
        s.load("- [ ] milk\n- [ ] eggs")
        s.focused = s.lines[1].key
        s.lines[1].value = s.lines[1].value.copy(selection = TextRange(2))
        s.reload("- [ ] tea\n- [ ] milk\n- [ ] eggs")
        assertEquals(s.lines[2].key, s.pendingFocus)
        assertEquals(TextRange(2), s.lines[2].value.selection)
        // Not being edited: no focus is taken.
        val t = EditorState()
        t.load("one"); t.reload("two")
        assertEquals(null, t.pendingFocus)
    }

    @Test
    fun imagesAreLinesOfTheirOwn() {
        val s = EditorState()
        s.load("Trip\n![[A.jpg]]\n- [ ] pack")
        assertEquals(listOf(Kind.TEXT, Kind.IMAGE, Kind.TASK), s.lines.map { it.kind })
        assertEquals("A.jpg", s.lines[1].file)
        s.insertImages(listOf("B.png", "C.svg"), s.lines[0].key)
        assertEquals("Trip\n![[B.png]]\n![[C.svg]]\n\n![[A.jpg]]\n- [ ] pack", s.body())
        s.replaceImage(s.lines[2].key, "C.svg", "D.svg")
        s.replaceImage(-1, "B.png", null)
        assertEquals("Trip\n![[D.svg]]\n\n![[A.jpg]]\n- [ ] pack", s.body())
        // Backspace below an image removes it in one go.
        s.backspaceAtStart(2)
        assertEquals("Trip\n\n![[A.jpg]]\n- [ ] pack", s.body())
    }

    @Test
    fun anEmptyNoteTakesAnImageAsItsFirstLine() {
        val s = EditorState()
        s.load("")
        s.insertImages(listOf("A.jpg"))
        assertEquals("![[A.jpg]]", s.body())
    }

    @Test
    fun theBoardUndoesAWholeEraserDrag() {
        fun line(y: Float) = app.vaultstickies.note.Stroke(0, 4f, 1f, floatArrayOf(0f, y, 100f, y))
        val b = Board(listOf(line(0f), line(50f)))
        assertEquals(null, b.result())
        assertTrue(b.erase(10f, 1f, 4f, continued = false))
        assertTrue(b.erase(10f, 50f, 4f, continued = true))
        assertEquals("", b.result())
        b.undo()
        assertEquals(2, b.strokes.size)
        b.redo()
        assertEquals(0, b.strokes.size)
    }
}
