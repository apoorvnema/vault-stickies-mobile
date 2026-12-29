package app.vaultstickies.data

import java.time.LocalDate

/**
 * Project folders and journals, as in the desktop app (`src-tauri/src/folders.rs`).
 *
 * A project is a subfolder of the notes folder; a note's id is its path inside
 * the notes folder (`Project A/Plan.md`). A journal is a folder named
 * `Journal`, in a project or at the top, with one note per day
 * (`Project A/Journal/2026-12-29.md`). Its id is the folder with a slash at
 * the end (`Project A/Journal/`).
 */
object Folders {
    const val JOURNAL = "Journal"
    /** Where the apps keep images; never a project. */
    const val ATTACHMENTS = "attachments"
    /** How deep notes may be: seven folders and the file. */
    const val MAX_DEPTH = 8

    data class Folder(val path: String, val journal: Boolean)

    /** The folder a note or journal is in; empty at the top. */
    fun folderOf(id: String) = id.trimEnd('/').substringBeforeLast('/', "")

    fun fileOf(id: String) = id.substringAfterLast('/')

    /** `folder/name`, or just `name` at the top. */
    fun join(folder: String, name: String) = if (folder.isEmpty()) name else "$folder/$name"

    fun isIn(id: String, folder: String) = folder.isEmpty() || id.startsWith("$folder/")

    fun isJournalFolder(path: String) = fileOf(path).equals(JOURNAL, ignoreCase = true)

    fun isJournal(id: String) = id.endsWith("/")

    private val DATE = Regex("""\d{4}-\d{2}-\d{2}""")

    fun dateOf(file: String): LocalDate? = file.removeSuffix(".md").takeIf { it != file && DATE.matches(it) }
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    /** For a journal's page: the journal's id and the page's day. */
    fun pageOf(id: String): Pair<String, LocalDate>? {
        val folder = folderOf(id)
        val day = dateOf(fileOf(id)) ?: return null
        return if (!isJournal(id) && isJournalFolder(folder)) "$folder/" to day else null
    }

    fun page(journal: String, day: LocalDate) = "$journal$day.md"

    /** A project's name for display: `A / B` for one inside another. */
    fun label(path: String) = path.split('/').joinToString(" / ")

    /** [id] after the folder [from] became [to]; both without a slash at the end. */
    fun moved(id: String, from: String, to: String) = if (id.startsWith("$from/")) to + id.substring(from.length) else id

    /** True for paths the sync looks at: a note with no hidden file or folder on the way. */
    fun isNotePath(path: String): Boolean {
        val parts = path.split('/')
        return path.endsWith(".md") && '\\' !in path && parts.size <= MAX_DEPTH && parts.all { it.isNotEmpty() && !it.startsWith(".") }
    }
}
