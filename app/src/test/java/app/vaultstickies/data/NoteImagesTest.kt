package app.vaultstickies.data

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import app.vaultstickies.note.Drawing
import app.vaultstickies.note.Stroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteImagesTest {
    private fun image(w: Int, h: Int, f: Bitmap.CompressFormat, color: Int = Color.RED) =
        ByteArrayOutputStream().also { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(f, 90, it) }.toByteArray()

    @Test
    fun photosAreShrunkTurnedAndLoseTheirLocation() {
        val f = File.createTempFile("photo", ".jpg").apply { writeBytes(image(3000, 1500, Bitmap.CompressFormat.JPEG)) }
        ExifInterface(f.path).run {
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "12/1,30/1,0/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(ExifInterface.TAG_ORIENTATION, "6") // held upright
            saveAttributes()
        }
        assertTrue(ExifInterface(f.path).getAttribute(ExifInterface.TAG_GPS_LATITUDE) != null)
        val (out, ext) = NoteImages.shrink(f.readBytes())!!
        assertEquals("jpg", ext)
        val b = NoteImages.decode(out, "x.jpg", 5000)!!
        assertEquals(1024 to 2048, b.width to b.height)
        assertNull(ExifInterface(out.inputStream()).getAttribute(ExifInterface.TAG_GPS_LATITUDE))
    }

    @Test
    fun screenshotsStayPng() {
        val (out, ext) = NoteImages.shrink(image(400, 300, Bitmap.CompressFormat.PNG, Color.TRANSPARENT))!!
        assertEquals("png", ext)
        assertEquals(0, Color.alpha(NoteImages.decode(out, "x.png", 400)!!.getPixel(5, 5)))
        assertNull(NoteImages.shrink("not an image".toByteArray()))
    }

    @Test
    fun drawingsAreDrawnOnWhite() {
        val svg = Drawing.svg(listOf(Stroke(Color.RED, 8f, 1f, floatArrayOf(0f, 0f, 300f, 0f))))
        val b = NoteImages.decode(svg.toByteArray(), "Drawing.svg", 640)!!
        assertEquals(640, b.width)
        assertEquals(Color.WHITE, b.getPixel(2, 2))
        assertEquals(Color.RED, b.getPixel(b.width / 2, b.height / 2))
        assertFalse(b.hasAlpha() && Color.alpha(b.getPixel(0, 0)) < 255)
    }
}
