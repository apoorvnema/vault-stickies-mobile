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

    private fun refused(block: suspend () -> Unit) =
        assertTrue(runCatching { runBlocking { block() } }.exceptionOrNull() is IllegalArgumentException)

    @Test
    fun aJournalKeepsItsPlaceOnTheBoard() = runBlocking {
        put("A.md"); put("B.md"); put("Journal/2026-12-28.md"); put("Journal/2026-12-29.md")
        val want = listOf("B.md", "Journal/", "A.md")
        v.arrange(want)
        assertEquals(want, v.board().notes.map { it.id })
        // Its place is in its latest page; the others stay as they were.
        assertFalse("order:" in File(dir, "Journal/2026-12-28.md").readText())
    }

    @Test
    fun projects() = runBlocking {
        put("Top.md"); put("attachments/pic.md"); put("Work/Plan.md")
        assertEquals("Home", v.createFolder(" Home "))
        assertEquals(listOf("Home", "Work"), v.board().folders!!.map { it.path })
        for (bad in listOf("", "home", "journal", "Attachments")) refused { v.createFolder(bad) }

        assertEquals("Home/Top.md", v.move("Top.md", "Home"))
        put("Home/Plan.md", "other")
        assertEquals("Home/Plan 2.md", v.move("Work/Plan.md", "Home"))
        assertEquals("other", v.read("Home/Plan.md")!!.body)
        assertEquals("Plan 2.md", v.move("Home/Plan 2.md", ""))

        v.arrange(listOf("Home/Top.md", "Plan 2.md", "Home/Plan.md"))
        refused { v.renameFolder("Home", "work") }
        assertEquals("HOME", v.renameFolder("Home", "HOME"))
        assertEquals("House", v.renameFolder("HOME", "House"))
        assertEquals(listOf("House/Top.md", "Plan 2.md", "House/Plan.md"), v.board().notes.map { it.id }.filter { "attach" !in it })

        val gone = v.deleteFolder("House")
        assertEquals(setOf("House/Top.md", "House/Plan.md"), gone.map { it.id }.toSet())
        assertFalse(File(dir, "House").exists())
        gone.forEach { v.restore(it.trash, it.id) }
        assertEquals("other", v.read("House/Plan.md")!!.body)
    }

    @Test
    fun aJournalIsOneNoteWithPages() = runBlocking {
        val j = v.createJournal("Work")
        assertEquals("Work/Journal/", j)
        assertEquals(j, v.createJournal("Work"))
        assertEquals(emptyList<Note>(), v.board().notes.single().pages)
        assertEquals("Work", v.read(j)!!.folder)

        val a = Folders.page(j, LocalDate.of(2026, 12, 28)); val b = Folders.page(j, LocalDate.of(2026, 12, 29))
        val blank = Vault.Base("", "blue")
        // Looking at a day doesn't make a page.
        v.savePage(blank, a, "", "blue", pin = false, finalize = true)
        assertNull(v.read(a))
        v.savePage(blank, a, "- [ ] old", "blue", pin = true, finalize = false)
        assertTrue(v.read(a)!!.pinned)
        v.savePage(Vault.Base("", "pink"), b, "new", "pink", pin = false, finalize = true)
        put("Work/Journal/Ideas.md")

        val card = v.board().notes.first { it.pages != null }
        assertEquals(listOf(b, a), card.pages!!.map { it.id })
        assertEquals(j to "new", card.id to card.body)
        assertEquals("pink", card.color)
        assertEquals(setOf("Work/Journal/", "Work/Journal/Ideas.md"), v.board().notes.map { it.id }.toSet())
        assertEquals(3, v.list().size)
        assertEquals(setOf(LocalDate.of(2026, 12, 28), LocalDate.of(2026, 12, 29)), v.journalDays(j))

        // The card's pin and color are the latest page's.
        v.setPinned(j, true); v.setColor(j, "green")
        assertTrue(v.read(b)!!.pinned); assertEquals("green", v.read(b)!!.color); assertEquals("blue", v.read(a)!!.color)

        // An emptied page goes away.
        v.savePage(Vault.Base("new", "green"), b, "", "green", pin = true, finalize = true)
        assertNull(v.read(b))
        assertEquals("- [ ] old", v.read(j)!!.body)

        // Deleting the journal leaves its other notes.
        val gone = v.deleteFolder(j)
        assertEquals(listOf(a), gone.map { it.id })
        assertTrue(File(dir, "Work/Journal/Ideas.md").exists())
        v.restore(gone[0].trash, gone[0].id)
        assertEquals("- [ ] old", v.read(a)!!.body)
    }

    @Test
    fun aWholeVaultHasNoProjects() = runBlocking {
        put("Note.md"); File(dir, ".obsidian").mkdirs()
        assertNull(v.board().folders)
        refused { v.createFolder("A") }
        refused { v.createJournal("") }
    }
}
