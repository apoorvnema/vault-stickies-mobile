package app.vaultstickies.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Dragging rows with a finger, on the real composables. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LineListTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val state = EditorState()
    private val scroll = ScrollState(0)

    private fun show(body: String) {
        state.load(body)
        rule.setContent {
            val p = paperOf("yellow")
            Column(Modifier.width(320.dp).height(300.dp).background(p.paper).verticalScroll(scroll)) {
                LineList(state, p, TextStyle(fontSize = 16.sp, color = p.ink, lineHeight = 23.sp), scroll, gutter = 26.dp, onSource = {})
            }
        }
    }

    /** Set VS_SHOTS to a folder to look at the result. */
    private fun shot(name: String) {
        val dir = System.getenv("VS_SHOTS") ?: return
        val view = rule.activity.window.decorView
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(image)) }
        File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun grips() = rule.onAllNodesWithContentDescription("Drag to move")

    @Test
    fun aRowIsDraggedWithItsSubItems() {
        show("- [ ] tent\n- [ ] food\n  - [ ] bread\n- [ ] map\n- [x] car\n1. one\n2. two")
        grips().assertCountEquals(4) // not the ticked item
        val row = with(rule.density) { (grips()[3].getBoundsInRoot().top - grips()[2].getBoundsInRoot().top).toPx() }
        grips()[1].performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(0f, row * 0.21f)) }
        }
        rule.waitForIdle()
        shot("drag")
        assertEquals(0, scroll.value) // the note doesn't scroll instead
        grips()[1].performTouchInput { up() }
        rule.waitForIdle()
        shot("dropped")
        assertEquals("- [ ] tent\n- [ ] map\n- [ ] food\n  - [ ] bread\n- [x] car\n1. one\n2. two", state.body())
    }

    @Test
    fun holdingARowFurtherRightMakesItASubItem() {
        show("- [ ] tent\n- [ ] food")
        grips()[1].performTouchInput {
            down(center)
            repeat(8) { moveBy(Offset(10f, 0f)) }
            up()
        }
        rule.waitForIdle()
        assertEquals("- [ ] tent\n  - [ ] food", state.body())
    }

    @Test
    fun aLongNoteScrollsWhileDragging() {
        show((1..40).joinToString("\n") { "- [ ] item $it" })
        grips()[0].performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(0f, 55f)) }
        }
        rule.waitForIdle() // until the end is reached
        assertTrue("scrolled ${scroll.value}", scroll.value > 1000)
        grips()[0].performTouchInput { up() }
        rule.waitForIdle()
        assertTrue(state.body().endsWith("item 1"))
    }
}
