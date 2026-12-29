package app.vaultstickies.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import app.vaultstickies.data.Vault
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShareTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test
    fun sharesTextOrAFileNamedAfterTheTitle() {
        val body = "# Trip # Goa?\n- [ ] pack\n"
        val text = Share.textIntent("Sticky 1.md", body)
        assertEquals("# Trip # Goa?\n- [ ] pack", text.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals("Trip Goa", text.getStringExtra(Intent.EXTRA_SUBJECT))

        val file = Share.fileIntent(app, "Sticky 1.md", body)
        val uri = file.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals("Trip Goa.md", uri.lastPathSegment)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, file.flags)
        assertEquals("# Trip # Goa?\n- [ ] pack\n", app.contentResolver.openInputStream(uri)!!.bufferedReader().readText())
    }

    /** Version 0.6 kept the card order on the device. */
    @Test
    fun anOrderKeptOnThisDeviceMovesIntoTheNotes() = runBlocking {
        val vault = Vault.get(app)
        vault.useAppStorage()
        vault.list().forEach { vault.delete(it.id) }
        val ids = listOf("A", "B", "C").map { vault.create("yellow", it) }
        vault.setPinned(ids[2], true)
        val prefs = app.getSharedPreferences("vault", Context.MODE_PRIVATE)
        prefs.edit().putString("order", listOf(ids[1], ids[2], "gone.md", ids[0]).joinToString("\n")).commit()
        assertEquals(listOf(ids[1], ids[0]), vault.list().filter { !it.pinned }.map { it.id })
        assertFalse(prefs.contains("order"))
        assertEquals(listOf(ids[1], ids[0]), vault.list().filter { !it.pinned }.map { it.id })
    }
}
