package app.vaultstickies.data

import app.vaultstickies.note.NoteFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The note operations, run over the app-storage backend in a temp folder. */
class VaultFileStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun vault(dir: File) = Vault.forTesting(FileStore(dir))

    @Test
    fun createSaveToggleTrashRestore() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        val v = vault(dir)

        val id = v.create("green", "Groceries\n- [ ] milk\n- [ ] eggs")
        assertEquals("Groceries.md", id)
        assertEquals("Groceries 2.md", v.create("yellow", "Groceries"))

        val text = File(dir, id).readText()
        assertTrue(text.startsWith("---\ncolor: green\ncssclasses: [sticky, sticky-green]\ncreated: "))
        assertTrue(text.contains("tags: [sticky]\n---\n\nGroceries\n- [ ] milk"))

        assertTrue(v.toggleTask(id, 2, "eggs"))
        assertTrue(File(dir, id).readText().contains("- [x] eggs"))
        // A stale line number still finds the task by its text.
        assertTrue(v.toggleTask(id, 1, "eggs"))
        assertTrue(File(dir, id).readText().contains("- [ ] milk\n- [ ] eggs"))
        assertFalse(v.toggleTask(id, 0, "nope"))

        v.setPinned(id, true)
        // (Edited within the same second as the other note, so by name on the board.)
        assertTrue(v.list().single { it.id == id }.pinned)

        v.delete(id)
        assertFalse(File(dir, id).exists())
        assertTrue(File(dir, ".trash/$id").exists())
        assertEquals(listOf(id), v.listTrash().map { it.id })
        assertEquals(id, v.restore(id))
        assertTrue(File(dir, id).exists())
        assertTrue(v.listTrash().isEmpty())
    }

    @Test
    fun savingAnExistingNoteKeepsItsExtras() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        val src = "---\ncolor: blue\naliases:\n  - X\nupdated: 2026-01-01 10:00\n---\n\nHello\n\n" +
            "%% auto-links:start %%\n**Topics:** [[Hubs/A|A]]\n%% auto-links:end %%\n"
        File(dir, "Hello.md").writeText(src)
        val v = vault(dir)

        // Saving the same text and color changes nothing on disk.
        v.save("Hello.md", "Hello", null)
        assertEquals(src, File(dir, "Hello.md").readText())

        v.save("Hello.md", "Hello again", "pink")
        val out = File(dir, "Hello.md").readText()
        assertTrue(out.contains("aliases:\n  - X\n"))
        assertTrue(out.contains("color: pink\n"))
        assertTrue(out.endsWith("Hello again\n\n%% auto-links:start %%\n**Topics:** [[Hubs/A|A]]\n%% auto-links:end %%\n"))
    }

    @Test
    fun placeholderNamesAreReplacedOnFinalize() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        File(dir, "Sticky 2026-12-17 101010.md").writeText(NoteFormat.compose(NoteFormat.newNote("yellow", "")))
        val v = vault(dir)
        assertEquals("Call mom.md", v.save("Sticky 2026-12-17 101010.md", "Call mom", null, finalize = true))
        assertTrue(File(dir, "Call mom.md").exists())
    }

    @Test
    fun emptyNotesAreDiscardedNotTrashed() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        val v = vault(dir)
        val id = v.create("yellow", "- [ ] ")
        v.delete(id, discardIfEmpty = true)
        assertFalse(File(dir, id).exists())
        assertFalse(File(dir, ".trash/$id").exists())
    }

    @Test
    fun boardOrderLikeDesktop() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        val v = vault(dir)
        val a = v.create("yellow", "A"); val b = v.create("yellow", "B"); val c = v.create("yellow", "C")
        // The last edited first, whatever the file times are: those differ between devices.
        for ((i, id) in listOf(a, b, c).withIndex()) File(dir, id).run {
            writeText(readText().replace(Regex("updated: .*"), "updated: 2026-12-0${i + 1} 10:00"))
            setLastModified(1_000_000L * (3 - i))
        }
        assertEquals(listOf(c, b, a), v.list().map { it.id })
        // A dragged order is kept.
        v.arrange(listOf(a, c, b))
        assertEquals(listOf(a, c, b), v.list().map { it.id })
        // Only the moved note says so.
        assertEquals(listOf(a), listOf(a, b, c).filter { "order: " in File(dir, it).readText() })
        // A new note goes first.
        val d = v.create("yellow", "D")
        assertEquals(listOf(d, a, c, b), v.list().map { it.id })
        // Editing a note moves it to the top; a color change alone does not.
        v.save(b, "B edited", null)
        assertEquals(b, v.list().first { it.id != d }.id)
        assertTrue("order: " in File(dir, a).readText())
        v.save(a, "A", "pink")
        assertTrue("order: " in File(dir, a).readText())
        v.save(a, "A edited", null)
        assertFalse("order: " in File(dir, a).readText())
    }

    @Test
    fun readsSyncReportAndSkipsItAsANote() = runBlocking {
        val dir = tmp.newFolder("sync")
        val v = vault(dir)
        assertEquals(null, v.syncStatus())
        File(dir, SyncStatus.FILE).writeText("""{"vault":"Vault","syncing":false,"last_ok":5,"last_error":null,"updated":5}""")
        assertEquals(5L, v.syncStatus()?.lastOk)
        assertTrue(v.list().isEmpty())
    }

    /** The note was changed in Obsidian while an editor had it open. */
    @Test
    fun savingMergesEditsMadeOutside() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        val f = File(dir, "Shop.md")
        f.writeText("---\ncolor: blue\naliases: [Shop]\n---\n- [ ] milk\n- [ ] eggs\n- [ ] bread\n- [ ] tea\n")
        val v = vault(dir)
        val sent = "- [ ] eggs\n- [ ] bread\n- [x] milk"
        val r = v.saveFrom(Vault.Base("- [ ] milk\n- [ ] eggs\n- [ ] bread", "yellow"), "Shop.md", sent, "yellow")
        assertEquals(Vault.Saved("Shop.md", "- [ ] eggs\n- [ ] bread\n- [ ] tea\n- [x] milk", "blue"), r)
        assertEquals(r.body, v.read("Shop.md")!!.body)
        assertTrue(f.readText().contains("aliases: [Shop]"))

        // Typed on before the merged text was shown: still knows only its own text.
        val again = v.saveFrom(Vault.Base(sent, "yellow"), "Shop.md", "- [x] eggs\n- [ ] bread\n- [x] milk", "yellow")
        assertEquals("- [x] eggs\n- [ ] bread\n- [ ] tea\n- [x] milk", again.body)

        // Closing an editor nothing was typed in leaves the outside edit alone.
        val before = f.readText()
        v.saveFrom(Vault.Base("- [ ] milk", "yellow"), "Shop.md", "- [ ] milk", "yellow", finalize = true)
        assertEquals(before, f.readText())
        assertEquals(1, v.list().size)
    }

    @Test
    fun savingOverAnEditOfTheSameLineKeepsBoth() = runBlocking {
        val dir = tmp.newFolder("Sticky")
        File(dir, "N.md").writeText("---\ncolor: pink\n---\ncall mum tonight\n")
        val v = vault(dir)
        val r = v.saveFrom(Vault.Base("call mum", "yellow"), "N.md", "call mum at 6", "yellow")
        assertEquals("call mum at 6", v.read("N.md")!!.body)
        assertTrue(r.copy!!.startsWith("N (conflict "))
        assertEquals("call mum tonight", v.read(r.copy!!)!!.body)
        assertEquals("pink", v.read(r.copy!!)!!.color)
    }
}
