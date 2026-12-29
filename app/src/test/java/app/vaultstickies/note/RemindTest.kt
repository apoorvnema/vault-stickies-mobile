package app.vaultstickies.note

import app.vaultstickies.data.FileStore
import app.vaultstickies.data.Vault
import app.vaultstickies.ui.EditorState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime

class RemindTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun t(s: String): LocalDateTime = Remind.parse(s)!!

    @Test fun readsAndWritesAnItemsReminder() {
        val item = "Call mum ⏰ 2026-12-30 18:00"
        assertEquals(t("2026-12-30 18:00"), Remind.of(item))
        assertEquals("Call mum", Remind.strip(item))
        assertEquals(item, Remind.with("Call mum", Remind.of(item)))
        assertEquals("Call mum ⏰ 2027-01-02 08:05", Remind.with(item, t("2027-01-02 08:05")))
        assertEquals("Call mum", Remind.with(item, null))
        val due = "Pay ⏰\uFE0F2026-12-30T18:00 📅 2026-12-31"
        assertEquals("Pay 📅 2026-12-31", Remind.strip(due))
        assertEquals("Pay ⏰ 2026-12-31 09:00 📅 2026-12-31", Remind.with(due, t("2026-12-31 09:00")))
    }

    @Test fun otherTextIsNoReminder() {
        for (s in listOf("", "⏰", "wake up ⏰ early", "⏰ 2026-12-30", "⏰ 2026-13-30 18:00", "⏰ 2026-12-30 18:001", "at 2026-12-30 18:00")) {
            assertNull(s, Remind.of(s))
            assertEquals(s, Remind.strip(s))
        }
        assertEquals(t("2026-12-30 18:00"), Remind.parse("\"2026-12-30T18:00:00\""))
        assertNull(Remind.parse("tomorrow"))
    }

    @Test fun findsAndChangesItems() {
        val body = "Home\n- [ ] Milk ⏰ 2026-12-30 18:00\n- [x] Eggs ⏰ 2026-12-30 19:00\nnot a task ⏰ 2026-12-30 20:00"
        val at = t("2026-12-30 18:00")
        assertEquals(listOf(Remind.Set("Milk", at)), Remind.items(body))
        assertEquals(body.replace("[ ] Milk ⏰ 2026-12-30 18:00", "[x] Milk"), Remind.changeItem(body, "Milk", at, null, true))
        assertEquals(body.replace("30 18:00", "31 08:00"), Remind.changeItem(body, "Milk", at, t("2026-12-31 08:00"), false))
        assertNull(Remind.changeItem(body, "Milk", t("2026-12-30 18:01"), null, false)) // snoozed meanwhile
    }

    @Test fun offersOnlyTimesToCome() {
        val names = { s: String -> Remind.choices(t(s)).map { it.first to Remind.format(it.second) } }
        assertEquals(listOf("Later today" to "2026-12-29 18:00", "Tomorrow" to "2026-12-30 08:00", "Next week" to "2027-01-04 08:00"), names("2026-12-29 10:00"))
        assertEquals(listOf("Tomorrow" to "2026-12-29 08:00", "Next week" to "2027-01-04 08:00"), names("2026-12-28 18:00"))
    }

    @Test fun labels() {
        val today = LocalDate.of(2026, 12, 29)
        assertEquals("Tomorrow, 08:00", Remind.label(t("2026-12-30 08:00"), today))
        assertEquals("Yesterday, 08:00", Remind.label(t("2026-12-28 08:00"), today))
        assertEquals("30 Dec, 08:00", Remind.label(t("2026-12-30 08:00"), today, relative = false))
        assertEquals("2 Jan 2027, 08:00", Remind.label(t("2027-01-02 08:00"), today))
    }

    @Test fun aTitleLeavesOutTheReminder() {
        assertEquals("Call mum", NoteFormat.titleOf("- [ ] Call mum ⏰ 2026-12-30 18:00", ""))
    }

    @Test fun theEditorKeepsAReminderWithItsItem() {
        val s = EditorState().apply { load("- [ ] Milk ⏰ 2026-12-30 18:00\n- [ ] Eggs") }
        val milk = s.lines[0]
        assertEquals("Milk", milk.text)
        s.onChange(0, androidx.compose.ui.text.input.TextFieldValue("Oat milk\n"))
        assertEquals("- [ ] Oat milk ⏰ 2026-12-30 18:00\n- [ ] \n- [ ] Eggs", s.body())
        s.setReminder(milk, null)
        s.setReminder(s.lines[2], t("2026-12-31 08:00"))
        assertEquals("- [ ] Oat milk\n- [ ] \n- [ ] Eggs ⏰ 2026-12-31 08:00", s.body())
    }

    @Test fun theVaultAnswersReminders(): Unit = runBlocking {
        val dir = tmp.newFolder()
        val v = Vault.forTesting(FileStore(dir))
        val text = { File(dir, "A.md").readText() }
        val at = t("2026-12-30 18:00")
        v.create("yellow", "A\n- [ ] Milk ⏰ 2026-12-30 18:00")
        v.setReminder("A.md", at)
        assertEquals(at, v.read("A.md")!!.reminder)
        assertEquals(true, "\nreminder: 2026-12-30 18:00\n" in text())

        v.answerReminder("A.md", null, at.plusDays(1), null, false) // another time: already changed elsewhere
        assertEquals(at, v.read("A.md")!!.reminder)
        v.answerReminder("A.md", null, at, at.plusMinutes(10), false)
        assertEquals(at.plusMinutes(10), v.read("A.md")!!.reminder)
        v.answerReminder("A.md", null, at.plusMinutes(10), null, false)
        assertEquals(false, "reminder:" in text())
        v.answerReminder("A.md", "Milk", at, null, true)
        assertEquals("A\n- [x] Milk", v.read("A.md")!!.body)
    }
}
