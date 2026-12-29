package app.vaultstickies.note

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawingTest {
    /** As the desktop app wrote it. */
    private val desktop = """
        <svg xmlns="http://www.w3.org/2000/svg" data-app="vault-stickies" viewBox="34 22 392 196" width="392" height="196">
        <rect x="34" y="22" width="392" height="196" fill="#ffffff"/>
        <path d="M80 90L130 40L180 90.5" fill="none" stroke="#d93025" stroke-width="4" stroke-linecap="round" stroke-linejoin="round"/>
        <path d="M60 120L180 120L400 120" fill="none" stroke="#f29900" stroke-width="20" stroke-opacity="0.4" stroke-linecap="round" stroke-linejoin="round"/>
        </svg>
    """.trimIndent()

    @Test
    fun readsTheDesktopsDrawings() {
        val d = Drawing.parse(desktop)!!
        assertEquals(listOf(34f, 22f, 392f, 196f), listOf(d.x, d.y, d.width, d.height))
        assertEquals(2, d.strokes.size)
        assertArrayEquals(floatArrayOf(80f, 90f, 130f, 40f, 180f, 90.5f), d.strokes[0].points, 0f)
        assertEquals(0xFFD93025.toInt(), d.strokes[0].color)
        assertEquals(0.4f, d.strokes[1].opacity)
        assertEquals(20f, d.strokes[1].width)
        assertNull(Drawing.parse("<svg viewBox=\"0 0 1 1\"><path d=\"M0 0L1 1\"/></svg>"))
    }

    @Test
    fun writesTheSameFormat() {
        val s = listOf(Stroke(0xFFD93025.toInt(), 4f, 1f, floatArrayOf(-0.54f, 10f, 300f, 200.26f)), Stroke(0xFF202124.toInt(), 14f, 0.4f, floatArrayOf(5f, 5f)))
        val svg = Drawing.svg(s)
        assertTrue(svg, svg.contains("""<path d="M-0.5 10L300 200.3" fill="none" stroke="#d93025" stroke-width="4" stroke-linecap="round" stroke-linejoin="round"/>"""))
        assertTrue(svg, svg.contains("""<path d="M5 5L5 5" fill="none" stroke="#202124" stroke-width="14" stroke-opacity="0.4""""))
        assertEquals(svg, Drawing.svg(Drawing.parse(svg)!!.strokes))
        assertEquals("", Drawing.svg(emptyList()))
    }

    @Test
    fun measuresTheDistanceToALine() {
        val s = Stroke(0, 4f, 1f, floatArrayOf(0f, 0f, 10f, 0f))
        assertEquals(3f, s.distance(5f, 3f), 0.01f)
        assertEquals(5f, s.distance(13f, 4f), 0.01f)
    }

    @Test
    fun findsTheImagesInANote() {
        val body = "![[A b.jpg]]\ntext ![[x/C.png|300]] [[Note]] ![[Other note]]\n![d](attachments/D%20e.svg) ![f](<attachments/F g.png>)\n![w](https://x.org/w.png)"
        assertEquals(setOf("A b.jpg", "C.png", "D e.svg", "F g.png"), Images.embeds(body))
        assertEquals("A b.jpg", Images.only(" ![[A b.jpg]] "))
        assertNull(Images.only("text ![[A b.jpg]]"))
        assertNull(Images.only("![[A]] and ![[B.png]]"))
        assertTrue(Images.isOurs(Images.newName("Photo", "jpg")))
        assertEquals("Trip", NoteFormat.titleOf("![[A b.jpg]]\n# Trip", ""))
        assertEquals("", NoteFormat.titleOf("![[A b.jpg]]", ""))
    }
}
