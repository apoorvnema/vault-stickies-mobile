package app.vaultstickies.widget

import android.app.Application
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.graphics.Bitmap
import android.os.Parcel
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ListView
import android.widget.RemoteViews
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.runComposition
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.work.Configuration
import androidx.work.WorkManager
import app.vaultstickies.data.Folders
import app.vaultstickies.data.Vault
import app.vaultstickies.note.Images
import app.vaultstickies.ui.AppTheme
import app.vaultstickies.ui.paperOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as RoboConfig
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.io.ByteArrayOutputStream
import java.util.Random

/** The widgets as Android gets them: what they show first, and how large they are. */
@OptIn(ExperimentalGlanceApi::class)
@RunWith(RobolectricTestRunner::class)
@RoboConfig(sdk = [34], application = Application::class)
class WidgetTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val vault get() = Vault.get(app)

    @Before fun setUp() {
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        runBlocking { 
            vault.useAppStorage()
            vault.list().forEach { vault.delete(it.id) }
        }
    }

    private fun add(receiver: Class<out GlanceAppWidgetReceiver>): GlanceId {
        val info = AppWidgetProviderInfo().apply {
            provider = ComponentName(app, receiver)
            ReflectionHelpers.setField(this, "providerInfo", app.packageManager.getReceiverInfo(provider, 0))
        }
        val id = nextId++
        shadowOf(AppWidgetManager.getInstance(app)).run { addInstalledProvider(info); addBoundWidget(id, info) }
        return GlanceAppWidgetManager(app).getGlanceIdBy(id)
    }

    private suspend fun single(note: String) =
        add(SingleNoteWidgetReceiver::class.java).also { id -> updateAppWidgetState(app, id) { it[Widgets.NOTE_ID] = note } }

    /** The first thing the widget shows. */
    private suspend fun GlanceAppWidget.show(id: GlanceId): RemoteViews = withTimeout(20_000) { runComposition(app, id).first() }

    private fun bytes(rv: RemoteViews): Int {
        val p = Parcel.obtain()
        try { rv.writeToParcel(p, 0); return p.dataSize() } finally { p.recycle() }
    }

    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ListView -> (0 until (v.adapter?.count ?: 0)).flatMap { texts(v.adapter.getView(it, null, v)) }
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun texts(rv: RemoteViews) = texts(rv.apply(app, AppWidgetHostView(app)))

    private fun checklist(name: String, n: Int) = "$name\n" + (1..n).joinToString("\n") { "- [ ] item number $it to buy" }

    @Test
    fun aWidgetShowsOneProject() = runBlocking {
        vault.create("yellow", "Elsewhere"); vault.create("yellow", "Plan of work", "Work")
        val day = java.time.LocalDate.of(2026, 12, 29)
        vault.savePage(null, "Work/Journal/$day.md", "Wrote tests", "blue", pin = false, finalize = true)
        val id = add(NotesWidgetReceiver::class.java)
        single("Elsewhere.md") // Glance looks up the kinds of widgets only once
        updateAppWidgetState(app, id) { it[Widgets.FILTER] = Widgets.PROJECT + "Work" }
        val shown = texts(NotesWidget().show(id)).joinToString("\n")
        for (t in listOf("Work", "Plan of work", "Wrote tests", "Journal · Tue 29 Dec")) assertTrue(shown, t in shown)
        assertTrue(shown, "Elsewhere" !in shown)
        // The project gets another name, and the widget goes with it.
        vault.renameFolder("Work", "Office")
        Widgets.moved(app) { Folders.moved(it, "Work", "Office") }
        assertTrue("Plan of work" in texts(NotesWidget().show(id)).joinToString("\n"))
        vault.deleteFolder("Office"); Unit
    }

    @Test
    fun manyChecklistsFitInOneMessage() = runBlocking {
        repeat(60) { vault.create("yellow", checklist("Note $it", 10)) }
        val rv = NotesWidget().show(add(NotesWidgetReceiver::class.java))
        assertTrue("${bytes(rv)} bytes", bytes(rv) < LIMIT)
        assertTrue(texts(rv).last(), texts(rv).last().endsWith("more notes in the app"))
    }

    @Test
    fun manyShortNotesFitInOneMessage() = runBlocking {
        repeat(60) { vault.create("yellow", "Note $it\n" + (1..5).joinToString("\n") { "- line $it" }) }
        val rv = NotesWidget().show(add(NotesWidgetReceiver::class.java))
        assertTrue("${bytes(rv)} bytes", bytes(rv) < LIMIT)
    }

    @Test
    fun longNotesFitInOneMessage() = runBlocking {
        for (body in listOf(
            checklist("Tasks", 500),
            "Bullets\n" + (1..2000).joinToString("\n") { "- line $it" },
            "Text\n" + "word ".repeat(60_000),
            "Task\n- [ ] " + "word ".repeat(60_000),
            "Long tasks\n" + (1..100).joinToString("\n") { "- [ ] " + "word ".repeat(300) },
        )) {
            val rv = SingleNoteWidget().show(single(vault.create("blue", body)))
            assertTrue("${body.lines().first()}: ${bytes(rv)} bytes", bytes(rv) < LIMIT)
        }
    }

    @Test
    fun singleNoteShowsItsNoteFirst() = runBlocking {
        val rv = SingleNoteWidget().show(single(vault.create("green", "Groceries\n- [ ] milk")))
        assertEquals(listOf("Groceries", "milk"), texts(rv).filter { it.isNotEmpty() })
    }

    @Test
    fun widgetsAreRedrawnInAnotherTheme() = runBlocking {
        val note = vault.create("yellow", "Groceries\n- [ ] milk")
        val id = single(note)
        fun ink(rv: RemoteViews): Int {
            fun find(v: View): TextView? = when (v) {
                is TextView -> v.takeIf { it.text.toString() == "Groceries" }
                is ListView -> (0 until (v.adapter?.count ?: 0)).firstNotNullOfOrNull { find(v.adapter.getView(it, null, v)) }
                is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
                else -> null
            }
            return find(rv.apply(app, AppWidgetHostView(app)))!!.currentTextColor
        }
        try {
            for (t in AppTheme.entries) {
                AppTheme.set(app, t)
                assertTrue("$t", SingleNoteWidget().changed(app, id))
                val rv = SingleNoteWidget().show(id)
                assertEquals("$t", paperOf("yellow", dark = t == AppTheme.DARK).ink.toArgb(), ink(rv))
            }
        } finally {
            AppTheme.set(app, AppTheme.SYSTEM)
        }
    }

    @Test
    fun oneCopyPerWidget() {
        assertEquals(SizeMode.Single, NotesWidget().sizeMode)
        assertEquals(SizeMode.Single, SingleNoteWidget().sizeMode)
    }

    @Test
    fun onlyWidgetsThatChangedAreRefreshed() = runBlocking {
        val milk = vault.create("green", "Groceries\n- [ ] milk")
        val other = vault.create("blue", "Other")
        val id = single(milk)
        suspend fun rev() = getAppWidgetState(app, PreferencesGlanceStateDefinition, id)[Widgets.REV]
        SingleNoteWidget().show(id)

        vault.save(other, "Other, changed", null)
        Widgets.refreshAll(app)
        assertEquals(null, rev())

        vault.toggleTask(milk, 1, "milk")
        Widgets.refreshAll(app)
        assertNotEquals(null, rev())

        val before = rev()
        Thread.sleep(5)
        Widgets.refreshAll(app, force = id)
        assertNotEquals(before, rev())
    }

    private fun images(v: View): Int = when (v) {
        is ImageView -> if (v.contentDescription?.startsWith("🖼") == true) 1 else 0
        is ListView -> (0 until (v.adapter?.count ?: 0)).sumOf { images(v.adapter.getView(it, null, v)) }
        is ViewGroup -> (0 until v.childCount).sumOf { images(v.getChildAt(it)) }
        else -> 0
    }

    /** A picture that is hard to make small. */
    private fun noise(): ByteArray {
        val r = Random(1)
        val b = Bitmap.createBitmap(IntArray(1600 * 1200) { r.nextInt() or (0xFF shl 24) }, 1600, 1200, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun notesWithPhotosFitInOneMessage() = runBlocking {
        val photo = noise()
        repeat(12) { vault.create("yellow", "Trip $it\n" + (1..4).joinToString("\n") { Images.line(runBlocking { vault.addImage("Photo", "jpg", photo) }) } + "\n- [ ] pack") }
        val rv = NotesWidget().show(add(NotesWidgetReceiver::class.java))
        assertTrue("${bytes(rv)} bytes", bytes(rv) in 60_000 until LIMIT)
        assertEquals(WidgetFit.MAX_IMAGES, images(rv.apply(app, AppWidgetHostView(app))))
        assertTrue("🖼 Photo" in texts(rv))

        val one = SingleNoteWidget().show(single(vault.list().first().id))
        assertEquals(WidgetFit.MAX_IMAGES, images(one.apply(app, AppWidgetHostView(app))))
    }

    @Test
    fun aMissingPhotoIsNamed() = runBlocking {
        val rv = SingleNoteWidget().show(single(vault.create("green", "Trip\n![[Photo 2026-12-29 121530 a1b2.jpg]]")))
        assertEquals(listOf("Trip", "🖼 Photo"), texts(rv).filter { it.isNotEmpty() })
    }

    private companion object {
        var nextId = 1

        /** Half of Android's 1 MB limit goes to messages on their way to the launcher; stay well below. */
        const val LIMIT = 400_000
    }
}
