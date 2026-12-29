package app.vaultstickies.data

import app.vaultstickies.note.Images
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Images follow the notes that show them: into the trash, and back. */
class VaultImagesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun imagesAreCleanedUpOnceNoNoteShowsThem() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        val v = Vault.forTesting(FileStore(dir))
        val a = v.addImage("Photo", "jpg", byteArrayOf(1, 2))
        val b = v.addImage("Drawing", "svg", byteArrayOf(3))
        fun here(f: String) = File(dir, "attachments/$f").exists()
        fun trashed(f: String) = File(dir, ".trash/attachments/$f").exists()
        assertArrayEquals(byteArrayOf(1, 2), v.readImage(a))
        assertNull(v.readImage("Other.png"))

        val one = v.create("yellow", "One\n${Images.line(a)}\n${Images.line(b)}")
        val two = v.create("yellow", "Two\n${Images.line(a)}")
        // Another note still shows the photo.
        v.save(one, "One", null)
        assertTrue(here(a)); assertFalse(here(b)); assertTrue(trashed(b))
        // It can still be shown, and an undo brings it back.
        assertArrayEquals(byteArrayOf(3), v.readImage(b))
        v.save(one, "One\n${Images.line(b)}", null)
        assertTrue(here(b)); assertFalse(trashed(b))

        // A note in the trash keeps its images.
        v.delete(two)
        assertTrue(here(a))
        v.deleteForever(two)
        assertFalse(here(a)); assertTrue(trashed(a))
        v.delete(one)
        v.emptyTrash()
        assertTrue(trashed(b))

        // Old ones go for good.
        File(dir, ".trash/attachments/$a").setLastModified(System.currentTimeMillis() - 40 * 86_400_000L)
        v.purgeOldTrash()
        assertFalse(trashed(a)); assertTrue(trashed(b))
    }

    @Test
    fun manyImagesAtOnceGetNamesOfTheirOwn() = runBlocking {
        val v = Vault.forTesting(FileStore(tmp.newFolder("Sticky")))
        assertEquals(3000, List(3000) { v.addImage("Photo", "jpg", byteArrayOf(1)) }.toSet().size)
    }

    @Test
    fun filesTheUserPutThereStay() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        File(dir, "attachments").mkdirs()
        File(dir, "attachments/mine.jpg").writeText("x")
        val v = Vault.forTesting(FileStore(dir))
        val id = v.create("yellow", "One\n![[mine.jpg]]")
        v.save(id, "One", null)
        assertTrue(File(dir, "attachments/mine.jpg").exists())
        assertEquals("One", v.read(id)!!.body)
    }
}
