package app.vaultstickies.float

import android.app.Application
import android.content.Intent
import android.os.Looper
import androidx.work.Configuration
import androidx.work.WorkManager
import app.vaultstickies.data.Folders
import app.vaultstickies.data.Vault
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import java.time.LocalDate

/** A journal as one floating sticky that turns its pages. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class JournalStickyTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val vault get() = Vault.get(app)
    private val today = LocalDate.now()
    private fun page(j: String, d: LocalDate) = runBlocking { vault.read(Folders.page(j, d))?.body }

    private fun await(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (ok()) return
            assertTrue(what, System.currentTimeMillis() < until)
            Thread.sleep(20)
        }
    }

    @Before fun setUp() {
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        ShadowSettings.setCanDrawOverlays(true)
        runBlocking { vault.useAppStorage(); vault.list().forEach { vault.delete(it.id) } }
    }

    @Test
    fun turnsPages() {
        val j = runBlocking { vault.createJournal("Work") }
        val yesterday = today.minusDays(1)
        runBlocking { vault.savePage(null, Folders.page(j, yesterday), "Written yesterday", "blue", pin = false, finalize = true) }
        val intent = Intent(app, StickyService::class.java).setAction(StickyService.ACTION_OPEN).putExtra(StickyService.EXTRA_ID, j)
        val service = Robolectric.buildService(StickyService::class.java, intent).create().startCommand(0, 1)
        try {
            val s = service.get().windows.single()
            await("loaded") { s.loaded }
            // Today has no page yet, and looks like the latest one.
            assertEquals(today to "blue", s.day to s.color)
            s.state.load("Now")
            s.goToDay(yesterday)
            await("yesterday's page") { s.loaded && s.body() == "Written yesterday" }
            await("today is saved") { page(j, today) == "Now" }
            // Opening the journal again keeps to this one sticky.
            service.startCommand(0, 2)
            assertEquals(1, service.get().windows.size)
            assertEquals(setOf(j), FloatPrefs(app).open.toSet())

            // The project gets another name while the sticky is open.
            runBlocking { vault.renameFolder("Work", "Home") }
            Stickies.moved(app) { Folders.moved(it, "Work", "Home") }
            assertEquals(setOf("Home/Journal/"), FloatPrefs(app).open.toSet())
            s.goToDay(today)
            await("today's page") { s.loaded && s.body() == "Now" }
            s.state.load("Now and then")
            s.goToDay(today.plusDays(1))
            await("the change is saved") { page("Home/Journal/", today) == "Now and then" }
            await("tomorrow") { s.loaded }
            assertEquals("", s.body())

            // Deleting a day leaves the sticky open on an empty page.
            s.goToDay(yesterday)
            await("yesterday again") { s.loaded && s.body() == "Written yesterday" }
            s.delete()
            await("the page is gone") { s.loaded && s.body().isEmpty() }
            assertEquals(listOf("Home/Journal/$today.md"), runBlocking { vault.list() }.map { it.id })
        } finally { service.destroy() }
    }
}
