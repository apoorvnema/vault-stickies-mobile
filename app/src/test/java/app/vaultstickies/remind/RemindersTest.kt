package app.vaultstickies.remind

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.work.Configuration
import androidx.work.WorkManager
import app.vaultstickies.data.Vault
import app.vaultstickies.note.Remind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The alerts and the alarm Android gets for the notes' reminders.
 *
 * `instrumentedPackages` gives these tests their own copy of the app's static
 * state: answering refreshes the widgets, and Glance would then remember for
 * WidgetTest too that there are none.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, instrumentedPackages = ["app.vaultstickies.remind"])
class RemindersTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val vault get() = Vault.get(app)
    private val now = LocalDateTime.of(2026, 12, 30, 18, 0)

    @Before fun setUp() {
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        runBlocking {
            vault.useAppStorage()
            vault.list().forEach { vault.delete(it.id) }
        }
        Reminders.init(app)
        Thread.sleep(700) // its own first check
    }

    private fun alerts() = app.getSystemService(NotificationManager::class.java).activeNotifications.map { it.notification }
    private fun titles() = alerts().map { it.extras.getString(Notification.EXTRA_TITLE) }.toSet()
    private fun check(at: LocalDateTime = now) = runBlocking { Reminders.check(app, at) }
    private fun alarm(): LocalDateTime? = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
        .singleOrNull()?.let { java.time.Instant.ofEpochMilli(it.triggerAtMs).atZone(ZoneId.systemDefault()).toLocalDateTime() }

    @Test fun alertsForWhatIsDueAndSetsTheNextAlarm() = runBlocking {
        val id = vault.create("yellow", "Home\n- [ ] Milk ⏰ 2026-12-30 18:00\n- [x] Eggs ⏰ 2026-12-30 18:00\n- [ ] Tea ⏰ 2026-12-30 19:00\n- [ ] Old ⏰ 2026-12-01 18:00")
        vault.setReminder(id, now.plusDays(1))
        check(now.minusMinutes(1))
        assertEquals(emptySet<String>(), titles())
        assertEquals(now, alarm())
        check()
        assertEquals(setOf("Milk"), titles())
        assertEquals(now.plusHours(1), alarm())
        check(now.plusDays(1))
        assertEquals(setOf("Milk", "Tea", "Home"), titles())
        assertNull(alarm())
    }

    @Test fun anAlertGoesAwayWhenItIsAnsweredElsewhere() = runBlocking {
        val id = vault.create("yellow", "- [ ] Milk ⏰ 2026-12-30 18:00\n- [ ] Tea ⏰ 2026-12-30 18:00")
        check()
        assertEquals(setOf("Milk", "Tea"), titles())
        vault.save(id, "- [ ] Milk\n- [ ] Tea ⏰ 2026-12-30 18:10", null) // stopped, and snoozed
        check(now.plusMinutes(1))
        assertEquals(emptySet<String>(), titles())
        assertEquals(now.plusMinutes(10), alarm())
    }

    @Test fun answersFromTheAlertChangeTheNote() = runBlocking {
        // Answering checks again, by the real clock.
        val now = LocalDateTime.now().minusMinutes(1).withSecond(0).withNano(0)
        val id = vault.create("yellow", listOf("Milk", "Tea", "Jam").joinToString("\n") { "- [ ] $it ⏰ ${Remind.format(now)}" })
        check(LocalDateTime.now())
        fun press(item: String, button: String) {
            val n = alerts().single { it.extras.getString(Notification.EXTRA_TITLE) == item }
            val i = shadowOf(n.actions.single { it.title.startsWith(button) }.actionIntent).savedIntent
            val r = Reminders.from(i)!!
            assertEquals(item to now, r.text to r.at)
            ReminderReceiver().onReceive(app, i)
            repeat(100) {
                if (runBlocking { Remind.items(vault.read(id)!!.body).none { it.text == item && it.at == now } }) return
                Thread.sleep(50)
            }
            error("$button did nothing")
        }
        press("Milk", "Done")
        press("Tea", "Stop")
        press("Jam", "Snooze")
        val body = vault.read(id)!!.body
        assertEquals("- [x] Milk\n- [ ] Tea", body.lines().take(2).joinToString("\n"))
        val jam = Remind.items(body).single()
        assertEquals("Jam", jam.text)
        assertEquals(true, jam.at > LocalDateTime.now().plusMinutes(8))
    }
}
