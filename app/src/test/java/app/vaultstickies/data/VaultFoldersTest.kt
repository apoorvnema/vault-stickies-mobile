package app.vaultstickies.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate

/** Notes in project folders, over the app-storage backend. */
class VaultFoldersTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dir by lazy { tmp.newFolder("Sticky") }
    private val v by lazy { Vault.forTesting(FileStore(dir)) }

    private fun put(path: String, text: String = "text") = File(dir, path).run { parentFile!!.mkdirs(); writeText(text) }

    @Test
    fun paths() {
        assertEquals("P/Journal/" to LocalDate.of(2026, 12, 29), Folders.pageOf("P/Journal/2026-12-29.md"))
        assertEquals("Journal/" to LocalDate.of(2026, 12, 29), Folders.pageOf("Journal/2026-12-29.md"))
        for (id in listOf("2026-12-29.md", "P/2026-12-29.md", "Journal/2026-13-29.md", "Journal/2026-12-29 2.md", "Journal/Ideas.md", "Journal/"))
            assertNull(id, Folders.pageOf(id))
        assertEquals("P", Folders.folderOf("P/Journal/"))
        assertEquals("", Folders.folderOf("N.md"))
        assertEquals("B/x.md", Folders.moved("A/x.md", "A", "B"))
        assertEquals("AB/x.md", Folders.moved("AB/x.md", "A", "B"))
    }

    @Test
    fun notesLiveInFolders() = runBlocking {
        put("Top.md"); put("A/One.md"); put("A/B/Deep.md"); put(".trash/A/Old.md"); put("A/.hidden/No.md"); put("A/image.png")
        assertEquals(setOf("Top.md", "A/One.md", "A/B/Deep.md"), v.list().map { it.id }.toSet())

        val id = v.create("blue", "One", "A")
        assertEquals("A/One 2.md", id)
        v.save(id, "Changed", null)
        assertEquals("Changed", v.read(id)!!.body)

        // The trash keeps the folder, and a restored note goes back into it.
        val trashed = v.delete("A/One.md")!!
        assertEquals("A/One.md", trashed)
        assertTrue(File(dir, ".trash/A/One.md").exists())
        assertEquals("A/One.md", v.restore(trashed))
        v.deleteForever("A/Old.md")
        assertFalse(File(dir, ".trash/A").exists())

        // A placeholder name is replaced in the same folder.
        put("A/Sticky 2026-12-29 101010.md", "")
        assertEquals("A/Plan.md", v.save("A/Sticky 2026-12-29 101010.md", "Plan", null, finalize = true))
    }

    @Test
    fun syncSeesPaths() {
        val f = v.syncWrite("A/B/Deep.md", "deep".toByteArray())
        assertEquals("A/B/Deep.md", f.name)
        assertEquals(f, v.syncStat("A/B/Deep.md"))
        assertEquals(listOf(f), v.syncList())
        assertTrue(v.syncSubfolders())
        // Folders left empty go away; the trash keeps the path.
        v.syncTrash("A/B/Deep.md")
        assertFalse(File(dir, "A").exists())
        assertTrue(File(dir, ".trash/A/B/Deep.md").exists())
        v.syncWrite("A/x.md", "x".toByteArray()); v.syncWrite("A/y.md", "y".toByteArray())
        v.syncRemove("A/x.md")
        assertEquals(listOf("A/y.md"), v.syncList().map { it.name })
        assertFalse(File(dir, ".trash/A/x.md").exists())
    }

    @Test
    fun aWholeVaultKeepsItsFoldersToItself() = runBlocking {
        put("Note.md"); put("Other/Private.md"); File(dir, ".obsidian").mkdirs()
        assertEquals(listOf("Note.md"), v.list().map { it.id })
        assertEquals(listOf("Note.md"), v.syncList().map { it.name })
        assertFalse(v.syncSubfolders())
    }
}
