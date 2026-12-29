package app.vaultstickies.ui

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import app.vaultstickies.note.NoteFormat
import java.io.File

/** Shares a note's text through the system's share sheet, without the frontmatter. */
object Share {
    private const val DAY_MS = 86_400_000L

    fun textIntent(id: String, body: String): Intent = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, NoteFormat.stem(NoteFormat.shareName(body, id)))
        .putExtra(Intent.EXTRA_TEXT, body.trim('\n').trimEnd())

    /** The note as an `.md` file named after its title. */
    fun fileIntent(c: Context, id: String, body: String): Intent {
        val dir = File(c.cacheDir, "shared").apply { mkdirs() }
        // Earlier ones can go once the app they were shared with has read them.
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > DAY_MS }?.forEach { it.delete() }
        val file = File(dir, NoteFormat.shareName(body, id))
        file.writeText(NoteFormat.tidy(body))
        // Plain text: more apps take it than text/markdown, and the name says the rest.
        return Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(c, "${c.packageName}.files", file))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/** The menu items for sharing a note. [onPick] closes the menu. */
@Composable
fun ShareItems(id: String, body: () -> String, icons: Boolean, onPick: () -> Unit) {
    val context = LocalContext.current
    fun send(intent: () -> Intent) {
        onPick()
        runCatching { context.startActivity(Intent.createChooser(intent(), null)) }
            .onFailure { Toast.makeText(context, "Couldn't share the note", Toast.LENGTH_SHORT).show() }
    }
    val icon: (@Composable () -> Unit)? = if (icons) ({ Icon(Icons.Outlined.Share, null) }) else null
    DropdownMenuItem(text = { Text("Share as text") }, leadingIcon = icon, onClick = { send { Share.textIntent(id, body()) } })
    DropdownMenuItem(text = { Text("Share as .md file") }, leadingIcon = icon, onClick = { send { Share.fileIntent(context, id, body()) } })
}
