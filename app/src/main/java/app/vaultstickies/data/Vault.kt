package app.vaultstickies.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import app.vaultstickies.note.Images
import app.vaultstickies.note.NoteFormat
import app.vaultstickies.note.Remind
import uniffi.vault_stickies_ffi.BoardCard
import uniffi.vault_stickies_ffi.arrangeBoard
import uniffi.vault_stickies_ffi.boardKey
import uniffi.vault_stickies_ffi.mergeBody
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime

data class Note(
    /** The path in the notes folder, e.g. `Groceries.md` or `Project A/Plan.md` (same id the desktop app uses). */
    val id: String,
    val title: String,
    val body: String,
    val color: String,
    val updated: String,
    val modified: Long,
    val pinned: Boolean,
    /** Its place on the board: higher keys come first. */
    val key: Long = modified,
    /** The whole note's reminder; those of its items are in the text. */
    val reminder: LocalDateTime? = null,
    /**
     * For a journal, which the board shows as one card: its days, newest first.
     * The journal's own text, color, pin and reminder are those of the latest.
     */
    val pages: List<Note>? = null,
) {
    /** The project the note is in; empty when in none. For a journal's page, the journal's project. */
    val folder: String get() = Folders.pageOf(id)?.let { Folders.folderOf(it.first) } ?: Folders.folderOf(id)
}

/**
 * Reads and writes sticky notes, either in the app's own storage (works
 * without Obsidian) or in a folder the user picked through the Storage Access
 * Framework, such as an Obsidian vault's `Sticky` folder. The file format is
 * the same either way. Deleted notes go to `<folder>/.trash`, as on the desktop.
 */
class Vault private constructor(private val context: Context?, private val fixed: Store? = null) {

    companion object {
        private const val TRASH = ".trash"
        const val MARKER = ".stickies.json"
        private const val TRASH_DAYS = 30L
        private const val MODE_APP = "app"
        private const val MODE_SAF = "saf"

        @Volatile private var inst: Vault? = null
        private val writeLock = Mutex()

        fun get(c: Context): Vault = inst ?: synchronized(this) {
            inst ?: Vault(c.applicationContext).also { inst = it }
        }

        /** A vault over a given store, for tests. */
        internal fun forTesting(store: Store) = Vault(null, store)

        /** Called after the app changes a note (the cloud sync schedules itself here). */
        @Volatile var onLocalChange: ((Context) -> Unit)? = null

        /** The app's own sync status, when it syncs by itself; takes the place of the plugin's report. */
        @Volatile var cloudStatus: (() -> SyncStatus?)? = null
    }

    private val ctx: Context get() = context ?: error("No context")
    private val prefs by lazy { ctx.getSharedPreferences("vault", Context.MODE_PRIVATE) }
    private val resolver get() = ctx.contentResolver

    private val mode: String? get() = prefs.getString("mode", if (prefs.contains("tree")) MODE_SAF else null)
    private val tree: Uri? get() = prefs.getString("tree", null)?.let(Uri::parse)
    private val folderId: String? get() = prefs.getString("folder", null)

    /** What was read before, so a listing only opens files that changed. */
    private val cache by lazy { NoteCache(context?.let { File(it.filesDir, "notes.cache") }) }

    /** The app's own notes folder (`Android/data/<app>/files/Sticky`, or internal storage). */
    private val appDir: File get() = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "Sticky")

    val usesAppStorage: Boolean get() = mode == MODE_APP

    /** Where notes are kept, for display. */
    val folderLabel: String
        get() = when (mode) {
            MODE_APP -> "App storage"
            MODE_SAF -> folderId?.substringAfter(':')?.ifEmpty { "/" } ?: ""
            else -> ""
        }

    /** True once a storage location was chosen (and, for a folder, access is still granted). */
    fun hasFolder(): Boolean = when (mode) {
        MODE_APP -> true
        MODE_SAF -> {
            val t = tree
            t != null && folderId != null && resolver.persistedUriPermissions.any { it.uri == t && it.isWritePermission }
        }
        else -> false
    }

    private fun store(): Store = fixed ?: when (mode) {
        MODE_APP -> FileStore(appDir)
        MODE_SAF -> SafStore(resolver, tree ?: error("No folder chosen"), folderId ?: error("No folder chosen"))
        else -> error("No storage chosen")
    }

    /** Keeps notes in the app's own storage. */
    suspend fun useAppStorage(): String = withContext(Dispatchers.IO) {
        appDir.mkdirs()
        prefs.edit().putString("mode", MODE_APP).apply()
        folderLabel
    }

    /**
     * Keeps access to the picked folder. When it is an Obsidian vault root that
     * has a `Sticky` folder, that folder is used.
     */
    suspend fun setFolder(picked: Uri): String = withContext(Dispatchers.IO) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        tree?.let { old -> if (old != picked) runCatching { resolver.releasePersistableUriPermission(old, flags) } }
        resolver.takePersistableUriPermission(picked, flags)
        val root = DocumentsContract.getTreeDocumentId(picked)
        val kids = SafStore(resolver, picked, root).children(root)
        val sticky = kids.firstOrNull { it.isDir && it.name == "Sticky" }
        val isVault = kids.any { it.isDir && it.name == ".obsidian" }
        val folder = if (isVault && sticky != null) sticky.ref else root
        prefs.edit().putString("mode", MODE_SAF).putString("tree", picked.toString()).putString("folder", folder).apply()
        ensureMarker()
        folderLabel
    }

    // ------------------------------------------------------------ helpers

    /** A notes folder that is itself a vault only uses its top level: its folders are the rest of the vault. */
    private fun isVaultRoot(s: Store) = hasVault(s.children(s.root))
    private fun hasVault(kids: List<Store.Entry>) = kids.any { it.isDir && it.name == ".obsidian" }

    /** The notes in a folder and the folders in it, all named by their path there. */
    private class Tree(val notes: List<Store.Entry>, val folders: List<Folders.Folder>, val isVault: Boolean)

    /**
     * Everything in [dir] except hidden files and folders. Fails when a folder
     * can't be read, so that its notes aren't taken for deleted ones.
     */
    private fun tree(s: Store, dir: String): Tree {
        val notes = mutableListOf<Store.Entry>()
        val folders = mutableListOf<Folders.Folder>()
        fun walk(kids: List<Store.Entry>, prefix: String, depth: Int) {
            for (e in kids) {
                if (e.name.startsWith(".")) continue
                val path = prefix + e.name
                if (!e.isDir) { if (e.name.endsWith(".md")) notes += e.copy(name = path) }
                else if (depth < Folders.MAX_DEPTH) {
                    walk(s.children(e.ref), "$path/", depth + 1)
                    if (!path.equals(Folders.ATTACHMENTS, ignoreCase = true)) folders += Folders.Folder(path, Folders.isJournalFolder(path))
                }
            }
        }
        val top = s.children(dir)
        val vault = hasVault(top)
        walk(if (vault) top.filter { !it.isDir } else top, "", 1)
        return Tree(notes, folders.sortedBy { it.path.lowercase() }, vault)
    }

    private fun notes(s: Store, dir: String) = tree(s, dir).notes

    /** The folder at [path] inside [dir] (which it is itself when empty), made when missing and [create]; or null. */
    private fun folder(s: Store, dir: String, path: String, create: Boolean = false): String? {
        var ref = dir
        for (name in path.split('/')) {
            if (name.isEmpty()) continue
            ref = s.children(ref).firstOrNull { it.isDir && it.name == name }?.ref
                ?: if (create) s.createDir(ref, name) else return null
        }
        return ref
    }

    /** The file at [path] inside [dir]. */
    private fun find(s: Store, dir: String, path: String): Store.Entry? {
        val parent = folder(s, dir, Folders.folderOf(path)) ?: return null
        val name = Folders.fileOf(path)
        return s.children(parent).firstOrNull { it.name == name && !it.isDir }
    }

    /** Creates an empty file at [path] inside [dir], with the folders it is in. */
    private fun createFile(s: Store, dir: String, path: String): String =
        s.createFile(folder(s, dir, Folders.folderOf(path), create = true)!!, Folders.fileOf(path))

    /** A free path in [folder] of [dir] for a note called [base]. */
    private fun freePath(s: Store, dir: String, folder: String, base: String): String {
        val taken = folder(s, dir, folder)?.let { s.children(it).map { e -> e.name }.toSet() }.orEmpty()
        return Folders.join(folder, NoteFormat.uniqueName(taken, base))
    }

    /** Removes [path]'s folder, and the ones around it, when nothing is left in them. */
    private fun removeEmptyFolders(s: Store, dir: String, path: String) {
        var at = Folders.folderOf(path)
        while (at.isNotEmpty()) {
            val ref = folder(s, dir, at) ?: return
            // A document provider deletes a folder with everything in it: look first.
            if (s.children(ref).isNotEmpty()) return
            s.delete(ref)
            at = Folders.folderOf(at)
        }
    }

    /** Moves a note's file to the trash, which keeps the note's folder. Returns its path there. */
    private fun toTrash(s: Store, id: String, e: Store.Entry): String {
        val trash = trashDir(s, create = true) ?: error("Could not create .trash")
        val to = freePath(s, trash, Folders.folderOf(id), NoteFormat.stem(Folders.fileOf(id)))
        // Copy, then delete: the new file's time records when it was trashed.
        s.writeBytes(createFile(s, trash, to), s.readBytes(e.ref))
        s.delete(e.ref)
        return to
    }

    private fun trashDir(s: Store, create: Boolean): String? {
        s.children(s.root).firstOrNull { it.isDir && it.name == TRASH }?.let { return it.ref }
        return if (create) s.createDir(s.root, TRASH) else null
    }

    private fun toNote(s: Store, e: Store.Entry): Note? = runCatching {
        val p = NoteFormat.parse(s.read(e.ref))
        val updated = NoteFormat.fmGet(p.fm, "updated")
        Note(
            id = e.name,
            title = NoteFormat.titleOf(p.body, Folders.fileOf(e.name)),
            body = p.body,
            color = NoteFormat.colorOf(p.fm),
            updated = updated.orEmpty().take(16), // to the minute
            modified = e.modified,
            pinned = NoteFormat.isPinned(p.fm),
            key = runCatching { boardKey(NoteFormat.fmGet(p.fm, "order"), updated, e.modified) }.getOrDefault(e.modified),
            reminder = Remind.parse(NoteFormat.fmGet(p.fm, Remind.KEY)),
        )
    }.getOrNull()

    private suspend fun <R> io(block: (Store) -> R): R = withContext(Dispatchers.IO) { block(store()) }

    private suspend fun <R> write(block: (Store) -> R): R {
        val r = withContext(Dispatchers.IO) { writeLock.withLock { block(store()) } }
        context?.let { c -> onLocalChange?.invoke(c) }
        return r
    }

    // ------------------------------------------------------------ for the sync engine
    //
    // Blocking calls made from the sync thread, one write at a time with the
    // app's own edits. They don't report a local change: the sync made them.

    /** One note as the sync engine sees it; [name] is its path in the notes folder. */
    data class SyncFile(val name: String, val size: Long, val mtime: Long)

    private fun <R> locked(block: (Store) -> R): R = runBlocking { writeLock.withLock { block(store()) } }

    private fun Store.Entry.toSync(path: String) = SyncFile(path, size, modified)

    /**
     * Notes and their images only, like the desktop's list: hidden files (the
     * flags for taking turns with Obsidian) stay on this device. A flag that
     * changes on every sync would otherwise be uploaded every time and wake
     * the paired computer into another sync, forever.
     */
    fun syncList(): List<SyncFile> = store().let { s ->
        val images = folder(s, s.root, Images.DIR)?.let { d -> s.children(d).filter { !it.isDir && Images.isImage(it.name) } }.orEmpty()
        notes(s, s.root).map { it.toSync(it.name) } + images.map { it.toSync("${Images.DIR}/${it.name}") }
    }

    /** False for a whole vault: its folders are not projects. */
    fun syncSubfolders(): Boolean = !isVaultRoot(store())

    fun syncStat(name: String): SyncFile? = store().let { s -> find(s, s.root, name)?.toSync(name) }

    fun syncRead(name: String): ByteArray = store().let { s ->
        s.readBytes((find(s, s.root, name) ?: error("$name is gone")).ref)
    }

    fun syncWrite(name: String, data: ByteArray): SyncFile = locked { s ->
        val ref = find(s, s.root, name)?.ref ?: createFile(s, s.root, name)
        s.writeBytes(ref, data)
        (find(s, s.root, name) ?: error("Could not write $name")).toSync(name)
    }

    /** Moves a note deleted on another device to `.trash`, as deleting it here does. */
    fun syncTrash(name: String): Unit = locked { s ->
        if (Folders.folderOf(name) == Images.DIR && Images.isImage(name)) return@locked moveImage(s, Folders.fileOf(name), toTrash = true)
        val e = find(s, s.root, name) ?: return@locked
        toTrash(s, name, e)
        removeEmptyFolders(s, s.root, name)
    }

    /** Removes a note that another device moved: it is already at its new place. */
    fun syncRemove(name: String): Unit = locked { s ->
        s.delete((find(s, s.root, name) ?: return@locked).ref)
        removeEmptyFolders(s, s.root, name)
    }

    /**
     * Small flag files that stay on this device (dot-files never sync), used
     * to take turns with Obsidian syncing the same folder. Only a picked
     * folder can be in an Obsidian vault, so app storage has none.
     */
    private fun sharedWithObsidian() = fixed != null || (mode == MODE_SAF && hasFolder())

    fun readFlag(name: String): String? = if (!sharedWithObsidian()) null else runCatching {
        store().let { s -> find(s, s.root, name)?.let { s.read(it.ref) } }
    }.getOrNull()

    fun writeFlag(name: String, text: String) {
        if (!sharedWithObsidian()) return
        runCatching { locked { s -> s.write(find(s, s.root, name)?.ref ?: s.createFile(s.root, name), text) } }
    }

    fun deleteFlag(name: String) {
        if (!sharedWithObsidian()) return
        runCatching { locked { s -> find(s, s.root, name)?.let { s.delete(it.ref) } } }
    }

    /** Names this notes folder; a sync starts over when it changes. */
    val localId: String
        get() = when (mode) {
            MODE_APP -> "app:" + appDir.absolutePath
            MODE_SAF -> "saf:$tree|$folderId"
            else -> fixed?.root ?: ""
        }

    /**
     * Where this folder probably sits in an Obsidian vault, as (vault, path):
     * a picked `MyVault/Sticky` gives ("MyVault", "Sticky"). Null when it
     * can't be told, e.g. for app storage.
     */
    fun vaultPlace(): Pair<String, String>? {
        if (mode != MODE_SAF) return null
        val path = folderId?.substringAfter(':')?.trim('/') ?: return null
        val parts = path.split('/').filter { it.isNotEmpty() }
        return if (parts.size >= 2) parts[parts.size - 2] to parts.last() else null
    }

    // ------------------------------------------------------------ notes

    // ------------------------------------------------------------ board order

    /**
     * Puts these notes (one section of the board, pinned or not) in this
     * order, by an `order:` in as few of them as possible, so that it syncs.
     * A journal's place is that of its latest page.
     */
    suspend fun arrange(ids: List<String>) = write { s ->
        val files = notes(s, s.root).associateBy { it.name }
        val cards = ids.mapNotNull { id -> fileId(s, id)?.let(files::get)?.let { toNote(s, it) } }.map { BoardCard(it.id, it.key) }
        for (c in arrangeBoard(cards)) {
            val ref = files.getValue(c.name).ref
            val p = NoteFormat.parse(readSettled(s, ref))
            NoteFormat.fmSet(p.fm, "order", c.key.toString())
            s.write(ref, NoteFormat.compose(p))
        }
    }

    /** Moves a card order made in version 0.6 or before, kept on this device, into the notes. */
    private suspend fun moveOrderToNotes() {
        if (context == null) return
        val ids = prefs.getString("order", null)?.split('\n')?.filter { it.isNotEmpty() } ?: return
        val pinned = io { s -> notes(s, s.root).filter { it.name in ids }.mapNotNull { toNote(s, it) }.filter { it.pinned }.map { it.id }.toSet() }
        ids.partition { it in pinned }.toList().forEach { arrange(it) }
        prefs.edit().remove("order").apply()
    }

    /** Board order: the last edited first, and those moved by hand where they were put. */
    private fun ordered(notes: List<Note>) = notes.sortedWith(compareByDescending<Note> { it.key }.thenBy { it.id })

    /** All notes in all projects, with every journal page as a note of its own. */
    suspend fun list(): List<Note> {
        runCatching { moveOrderToNotes() }
        return io { s -> ordered(cache.notes(notes(s, s.root)) { toNote(s, it) }) }
    }

    /** The board: the notes with each journal as one, and the projects (null in a whole vault, which has none). */
    data class Board(val notes: List<Note>, val folders: List<Folders.Folder>?)

    suspend fun board(): Board {
        runCatching { moveOrderToNotes() }
        return io(::board)
    }

    private fun board(s: Store): Board {
        val t = tree(s, s.root)
        val (pages, notes) = cache.notes(t.notes) { toNote(s, it) }.partition { Folders.pageOf(it.id) != null }
        val days = pages.groupBy { Folders.pageOf(it.id)!!.first }
        val journals = t.folders.filter { it.journal }.map { journal(it.path + "/", days[it.path + "/"].orEmpty()) }
        return Board(ordered(notes + journals), t.folders.takeUnless { t.isVault })
    }

    private fun journal(id: String, pages: List<Note>): Note {
        val days = pages.sortedByDescending { it.id }
        val latest = days.firstOrNull()
        // One without pages was just made: first on the board.
        return latest?.copy(id = id, title = Folders.JOURNAL, modified = days.maxOf { it.modified }, pages = days)
            ?: Note(id, Folders.JOURNAL, "", "yellow", "", Long.MAX_VALUE, false, pages = emptyList())
    }

    /** The files of a journal's pages, by day. */
    private fun pageFiles(s: Store, journal: String): Map<LocalDate, Store.Entry> =
        folder(s, s.root, journal)?.let { s.children(it) }.orEmpty().filter { !it.isDir }
            .mapNotNull { e -> Folders.dateOf(e.name)?.let { it to e } }.toMap()

    /** The days a journal has pages for. */
    suspend fun journalDays(journal: String): Set<LocalDate> = io { s -> pageFiles(s, journal).keys }

    /** The note [id] stands for: for a journal, its latest page. */
    private fun fileId(s: Store, id: String): String? =
        if (!Folders.isJournal(id)) id else pageFiles(s, id).keys.maxOrNull()?.let { Folders.page(id, it) }

    // ------------------------------------------------------------ projects

    /** A problem to show as it is. */
    private fun refuse(why: String): Nothing = throw IllegalArgumentException(why)

    /** [name] as a new folder in [parent], checked against what is there. */
    private fun newFolder(t: Tree, parent: String, name: String, now: String? = null): String {
        if (t.isVault) refuse("Projects need a notes folder inside the vault, such as “Sticky”, not the whole vault.")
        val n = NoteFormat.safeName(name)
        if (n.isEmpty()) refuse("Type a name for the project.")
        if (n.equals(Folders.JOURNAL, ignoreCase = true) || (parent.isEmpty() && n.equals(Folders.ATTACHMENTS, ignoreCase = true)))
            refuse("“$n” is a name the app uses itself. Choose another one.")
        val path = Folders.join(parent, n)
        if (t.folders.any { it.path != now && it.path.equals(path, ignoreCase = true) }) refuse("There is already a project “$path”.")
        return path
    }

    /** Makes a project; returns its path. */
    suspend fun createFolder(name: String): String = write { s ->
        newFolder(tree(s, s.root), "", name).also { folder(s, s.root, it, create = true) }
    }

    /** Renames a project; returns its new path. */
    suspend fun renameFolder(path: String, name: String): String = write { s ->
        val to = newFolder(tree(s, s.root), Folders.folderOf(path), name, now = path)
        if (to == path) return@write path
        val ref = folder(s, s.root, path) ?: refuse("There is no project “$path”.")
        if (!s.rename(ref, Folders.fileOf(to))) refuse("Couldn't rename the project.")
        to
    }

    /** Makes a project's journal, or finds the one it has. Returns its id. */
    suspend fun createJournal(project: String): String = write { s ->
        val t = tree(s, s.root)
        if (t.isVault) refuse("A journal needs a notes folder inside the vault, such as “Sticky”, not the whole vault.")
        t.folders.firstOrNull { it.journal && Folders.folderOf(it.path) == project }?.let { return@write it.path + "/" }
        Folders.join(project, Folders.JOURNAL).also { folder(s, s.root, it, create = true) } + "/"
    }

    /** Moves a note into [project] (empty: out of all). Returns its new id. */
    suspend fun move(id: String, project: String): String = write { s ->
        if (Folders.folderOf(id) == project) return@write id
        val e = find(s, s.root, id) ?: refuse("Couldn't find that note.")
        val to = freePath(s, s.root, project, NoteFormat.stem(Folders.fileOf(id)))
        s.writeBytes(createFile(s, s.root, to), s.readBytes(e.ref))
        s.delete(e.ref)
        to
    }

    /** Makes a folder again after its deletion was undone. */
    suspend fun remakeFolder(path: String) = write { s -> folder(s, s.root, path, create = true); Unit }

    /** A note in the trash, and the id it had. */
    data class Trashed(val trash: String, val id: String)

    /** Moves a project's or journal's notes to the trash, and removes its folder when nothing else is in it. */
    suspend fun deleteFolder(id: String): List<Trashed> = write { s ->
        val path = id.trimEnd('/')
        // Notes that aren't pages of a day stay when only the journal goes.
        val out = notes(s, s.root).filter { if (Folders.isJournal(id)) Folders.pageOf(it.name)?.first == id else Folders.isIn(it.name, path) }
            .map { e -> Trashed(toTrash(s, e.name, e), e.name) }
        fun removeEmpty(ref: String) {
            s.children(ref).forEach { if (it.isDir) removeEmpty(it.ref) }
            if (s.children(ref).isEmpty()) s.delete(ref)
        }
        folder(s, s.root, path)?.let(::removeEmpty)
        out
    }

    /** A note, or a journal with its pages. */
    suspend fun read(id: String): Note? = io { s ->
        if (!Folders.isJournal(id)) find(s, s.root, id)?.let { toNote(s, it) }
        else if (folder(s, s.root, id) == null) null
        else journal(id, pageFiles(s, id).mapNotNull { (day, e) -> toNote(s, e.copy(name = Folders.page(id, day))) })
    }

    /** Creates a note named after its first line, in [folder] (empty: the top). Returns its id. */
    suspend fun create(color: String, body: String, folder: String = ""): String = write { s ->
        val title = NoteFormat.safeName(NoteFormat.titleOf(body, ""))
        val base = title.ifEmpty { NoteFormat.fallbackBaseName() }
        val id = freePath(s, s.root, folder, base)
        s.write(createFile(s, s.root, id), NoteFormat.compose(NoteFormat.newNote(color, body)))
        id
    }

    /** What an editor's text started from: the note as it was when loaded or last saved there. */
    data class Base(val body: String, val color: String)

    /**
     * The outcome of [saveFrom]: the (possibly new) id and what the file now
     * holds, which differs from what was sent when the note was also changed
     * elsewhere. [copy] names the other version when both changed the same lines.
     */
    data class Saved(val id: String, val body: String, val color: String, val copy: String? = null)

    /** A note's text. Obsidian empties a file before it fills it again, so an empty one gets a moment to settle. */
    private fun readSettled(s: Store, ref: String): String {
        repeat(3) {
            s.read(ref).let { if (it.isNotEmpty()) return it }
            Thread.sleep(40)
        }
        return s.read(ref)
    }

    /**
     * Saves a note's body and color. With [finalize], a note that still has a
     * placeholder name (`Sticky 20…`) is renamed after its first line.
     * Returns the (possibly new) id.
     */
    suspend fun save(id: String, body: String, color: String?, finalize: Boolean = false): String =
        saveFrom(null, id, body, color, finalize).id

    /**
     * [save] for an editor that started from [base]. If the file changed since,
     * the two edits are merged; if they overlap, the editor's text keeps the
     * note and the other version becomes a note of its own.
     */
    suspend fun saveFrom(base: Base?, id: String, text: String, chosen: String?, finalize: Boolean = false): Saved = write { s ->
        val e = find(s, s.root, id)
        val ref = e?.ref ?: createFile(s, s.root, id)
        val p = if (e != null) NoteFormat.parse(if (base != null) readSettled(s, ref) else s.read(ref)) else NoteFormat.Parsed(mutableListOf(), "", "")
        var body = text
        var copy: String? = null
        if (base != null && e != null && !NoteFormat.sameText(p.body, base.body) && !NoteFormat.sameText(p.body, text)) {
            val merged = runCatching { mergeBody(NoteFormat.tidy(base.body), NoteFormat.tidy(text), NoteFormat.tidy(p.body)) }.getOrNull()
            if (merged != null) body = merged.trimEnd() else {
                val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm"))
                val name = freePath(s, s.root, Folders.folderOf(id), "${NoteFormat.stem(Folders.fileOf(id))} (conflict $stamp)")
                s.write(createFile(s, s.root, name), NoteFormat.compose(p))
                copy = name
            }
        }
        // A color this editor didn't touch stays as it is in the file.
        val color = chosen.takeUnless { e != null && base != null && it == base.color }
        val unchanged = p.body.trimEnd() == body.trimEnd() && (color == null || color == NoteFormat.colorOf(p.fm))
        if (!unchanged || e == null) {
            val had = Images.embeds(p.body)
            val has = Images.embeds(body)
            NoteFormat.applySave(p, body, color)
            s.write(ref, NoteFormat.compose(p))
            bringBack(s, has - had)
            dropUnused(s, had - has)
        }
        if (finalize && Folders.fileOf(id).startsWith(NoteFormat.PLACEHOLDER)) {
            val title = NoteFormat.safeName(NoteFormat.titleOf(p.body, ""))
            if (title.isNotEmpty()) {
                val nid = freePath(s, s.root, Folders.folderOf(id), title)
                if (s.rename(ref, Folders.fileOf(nid))) return@write Saved(nid, body, NoteFormat.colorOf(p.fm), copy)
            }
        }
        Saved(id, body, NoteFormat.colorOf(p.fm), copy)
    }

    /**
     * [saveFrom] for a journal's page, which has a file only while it has text.
     * A new page takes the journal's [pin].
     */
    suspend fun savePage(base: Base?, id: String, text: String, color: String, pin: Boolean, finalize: Boolean): Saved {
        val fresh = read(id) == null
        val empty = NoteFormat.isEffectivelyEmpty(text)
        if (fresh && empty) return Saved(id, text, color)
        val r = saveFrom(base, id, text, color)
        if (fresh && pin) setPinned(id, true)
        if (finalize && empty) delete(id, discardIfEmpty = true)
        return r
    }

    suspend fun setPinned(id: String, pinned: Boolean) = write { s ->
        val e = fileId(s, id)?.let { find(s, s.root, it) } ?: return@write
        val p = NoteFormat.parse(s.read(e.ref))
        s.write(e.ref, NoteFormat.compose(NoteFormat.setPinned(p, pinned)))
    }

    /** Sets the whole note's reminder, or removes it. False when the note has no file. */
    suspend fun setReminder(id: String, at: LocalDateTime?): Boolean = write { s ->
        val e = fileId(s, id)?.let { find(s, s.root, it) } ?: return@write false
        val p = NoteFormat.parse(s.read(e.ref))
        s.write(e.ref, NoteFormat.compose(NoteFormat.setReminder(p, at)))
        true
    }

    /**
     * Answers the reminder set to [was] on the item [text], or on the whole
     * note when that is null: removes it, or moves it to [to]. [tick] ticks the
     * item. Nothing happens when it was changed or removed meanwhile.
     */
    suspend fun answerReminder(id: String, text: String?, was: LocalDateTime, to: LocalDateTime?, tick: Boolean) = write { s ->
        val e = find(s, s.root, id) ?: return@write
        val p = NoteFormat.parse(readSettled(s, e.ref))
        if (text == null) {
            if (Remind.parse(NoteFormat.fmGet(p.fm, Remind.KEY)) != was) return@write
            NoteFormat.setReminder(p, to)
        } else {
            NoteFormat.applySave(p, Remind.changeItem(p.body, text, was, to, tick) ?: return@write, null)
        }
        s.write(e.ref, NoteFormat.compose(p))
    }

    /**
     * Ticks or unticks a task. [expected] is the task's text as it was shown;
     * if the file changed meanwhile, the matching task line is found again,
     * and nothing happens when there is none.
     */
    suspend fun toggleTask(id: String, line: Int, expected: String?): Boolean = write { s ->
        val e = fileId(s, id)?.let { find(s, s.root, it) } ?: return@write false
        val p = NoteFormat.parse(s.read(e.ref))
        val lines = p.body.split("\n")
        val at = when {
            expected == null -> line
            NoteFormat.taskText(lines.getOrElse(line) { "" }) == expected -> line
            else -> lines.indexOfFirst { NoteFormat.taskText(it) == expected }
        }
        if (at < 0 || !NoteFormat.isTask(lines.getOrElse(at) { "" })) return@write false
        NoteFormat.applySave(p, NoteFormat.toggleTask(p.body, at), null)
        s.write(e.ref, NoteFormat.compose(p))
        true
    }

    /**
     * Moves a note to `.trash` and returns its name there (for Undo); an empty
     * note is removed outright when [discardIfEmpty], and null is returned.
     */
    suspend fun delete(id: String, discardIfEmpty: Boolean = false): String? = write { s ->
        val e = find(s, s.root, id) ?: return@write null
        val text = s.read(e.ref)
        if (discardIfEmpty && NoteFormat.isEffectivelyEmpty(NoteFormat.parse(text).body)) {
            s.delete(e.ref)
            return@write null
        }
        toTrash(s, id, e)
    }

    /** Saves a note's color only (the board's palette). */
    suspend fun setColor(id: String, color: String) = write { s ->
        val e = fileId(s, id)?.let { find(s, s.root, it) } ?: return@write
        val p = NoteFormat.parse(s.read(e.ref))
        if (NoteFormat.colorOf(p.fm) == color) return@write
        s.write(e.ref, NoteFormat.compose(NoteFormat.applySave(p, p.body, color)))
    }

    /**
     * Leaves `.stickies.json` in a picked folder, like the desktop app, so the
     * Vault Stickies Bridge Obsidian plugin knows which folder is managed. An
     * existing marker is kept: it holds the desktop app's location.
     */
    suspend fun ensureMarker() = write { s ->
        if (mode != MODE_SAF) return@write
        if (s.children(s.root).any { it.name == MARKER }) return@write
        val json = "{\n  \"app\": \"Vault Stickies\",\n  \"exe\": \"\",\n  \"version\": \"0.2.0\"\n}"
        runCatching { s.write(s.createFile(s.root, MARKER), json) }
    }

    /**
     * The app's own sync status when it syncs with a server; otherwise the
     * bridge plugin's report of the last Remotely Save run. Only a picked
     * folder in an Obsidian vault has that; app storage never does.
     */
    suspend fun syncStatus(): SyncStatus? {
        if (context != null) cloudStatus?.invoke()?.let { return it }
        if (fixed == null && (mode != MODE_SAF || !hasFolder())) return null
        return runCatching { io { s -> find(s, s.root, SyncStatus.FILE)?.let { SyncStatus.parse(s.read(it.ref)) } } }.getOrNull()
    }

    // ------------------------------------------------------------ photos and drawings

    /** Where images were found last, by file name: listing a picked folder is slow, and files don't change. */
    @Volatile private var imageRefs: Map<String, String> = emptyMap()

    /** Images are in the attachments folder, next to the notes (where Obsidian may put them), or in the trash. */
    private fun findImages(s: Store): Map<String, String> = buildMap {
        val trash = trashDir(s, create = false)
        for (d in listOfNotNull(trash?.let { folder(s, it, Images.DIR) }, s.root, folder(s, s.root, Images.DIR))) {
            for (e in s.children(d)) if (!e.isDir && Images.isImage(e.name)) put(e.name, e.ref)
        }
    }

    /** An image's file, or null when it isn't on this device (yet). */
    suspend fun readImage(file: String): ByteArray? = io { s ->
        imageRefs[file]?.let { ref -> runCatching { s.readBytes(ref) }.getOrNull()?.let { return@io it } }
        imageRefs = findImages(s)
        imageRefs[file]?.let { s.readBytes(it) }
    }

    /** Adds an image; returns its file name. [kind] is `Photo` or `Drawing`. */
    suspend fun addImage(kind: String, ext: String, data: ByteArray): String = write { s ->
        require(data.size <= Images.MAX_BYTES) { "That image is too large (25 MB at most)." }
        // Many photos in one second can draw the same name.
        val file = generateSequence { Images.newName(kind, ext) }.first { it !in imageRefs }
        val ref = s.createFile(folder(s, s.root, Images.DIR, create = true)!!, file)
        s.writeBytes(ref, data)
        imageRefs = imageRefs + (file to ref)
        file
    }

    /** Moves an image between the attachments folder and the trash; the copy's time is when it moved. */
    private fun moveImage(s: Store, file: String, toTrash: Boolean) {
        val trash = trashDir(s, create = toTrash) ?: return
        val from = folder(s, if (toTrash) s.root else trash, Images.DIR) ?: return
        val e = find(s, from, file) ?: return
        val to = folder(s, if (toTrash) trash else s.root, Images.DIR, create = true)!!
        if (find(s, to, file) == null) {
            val ref = s.createFile(to, file)
            s.writeBytes(ref, s.readBytes(e.ref))
            imageRefs = imageRefs + (file to ref)
        }
        s.delete(e.ref)
    }

    private fun bringBack(s: Store, files: Set<String>) {
        if (files.isEmpty() || trashDir(s, create = false)?.let { folder(s, it, Images.DIR) } == null) return
        files.forEach { moveImage(s, it, toTrash = false) }
    }

    /** The images named by any note, in folders and the trash too. Fails when a note can't be read: then nothing is known to be unused. */
    private fun inUse(s: Store): Set<String> {
        val out = mutableSetOf<String>()
        fun walk(dir: String, depth: Int) {
            for (e in s.children(dir)) when {
                e.isDir -> if (depth < 9 && (!e.name.startsWith(".") || e.name == TRASH) && e.name != Images.DIR) walk(e.ref, depth + 1)
                e.name.endsWith(".md") -> out += Images.embeds(s.read(e.ref))
            }
        }
        walk(s.root, 0)
        return out
    }

    private val cleaning by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }

    /**
     * Moves those of [files] that no note shows any more to the trash. Reading
     * every note takes a while in a large vault, so nothing waits for it.
     */
    private fun dropUnused(s: Store, files: Set<String>) {
        val ours = files.filter(Images::isOurs)
        if (ours.isEmpty()) return
        fun unused() = runCatching { ours - inUse(s) }.getOrDefault(emptyList())
        if (context == null) return unused().forEach { moveImage(s, it, toTrash = true) }
        cleaning.launch {
            val gone = unused()
            if (gone.isNotEmpty()) runCatching { write { gone.forEach { moveImage(s, it, toTrash = true) } } }
        }
    }

    /** Deletes images that have been in the trash since before [cutoff], unless a note still shows them. */
    private fun purgeImages(s: Store, trash: String, cutoff: Long) {
        val old = s.children(folder(s, trash, Images.DIR) ?: return).filter { !it.isDir && it.modified in 1 until cutoff }
        if (old.isEmpty()) return
        val used = runCatching { inUse(s) }.getOrNull() ?: return
        for (e in old) runCatching { if (e.name in used) moveImage(s, e.name, toTrash = false) else s.delete(e.ref) }
    }

    // ------------------------------------------------------------ trash

    suspend fun listTrash(): List<Note> = io { s ->
        val trash = trashDir(s, create = false) ?: return@io emptyList()
        notes(s, trash).mapNotNull { toNote(s, it) }.sortedByDescending { it.modified }
    }

    /** Puts a note back into the folder it was in, or at [to] when that is free. */
    suspend fun restore(id: String, to: String? = null): String = write { s ->
        val trash = trashDir(s, create = false) ?: error("No trash")
        val e = find(s, trash, id) ?: error("Not in trash")
        val text = s.read(e.ref)
        val nid = to?.takeIf { find(s, s.root, it) == null }
            ?: freePath(s, s.root, Folders.folderOf(to ?: id), NoteFormat.stem(Folders.fileOf(to ?: id)))
        s.write(createFile(s, s.root, nid), text)
        s.delete(e.ref)
        removeEmptyFolders(s, trash, id)
        bringBack(s, Images.embeds(text))
        nid
    }

    suspend fun deleteForever(id: String) = write { s ->
        val trash = trashDir(s, create = false) ?: return@write
        val e = find(s, trash, id) ?: return@write
        val had = Images.embeds(s.read(e.ref))
        s.delete(e.ref)
        removeEmptyFolders(s, trash, id)
        dropUnused(s, had)
    }

    suspend fun emptyTrash() = write { s ->
        val trash = trashDir(s, create = false) ?: return@write
        val had = mutableSetOf<String>()
        notes(s, trash).forEach { had += Images.embeds(s.read(it.ref)); s.delete(it.ref); removeEmptyFolders(s, trash, it.name) }
        dropUnused(s, had)
    }

    /** Removes notes that have been in the trash for over 30 days. */
    suspend fun purgeOldTrash() = write { s ->
        val trash = trashDir(s, create = false) ?: return@write
        val cutoff = System.currentTimeMillis() - TRASH_DAYS * 86_400_000L
        purgeImages(s, trash, cutoff)
        val had = mutableSetOf<String>()
        notes(s, trash).filter { it.modified in 1 until cutoff }.forEach {
            runCatching { had += Images.embeds(s.read(it.ref)); s.delete(it.ref); removeEmptyFolders(s, trash, it.name) }
        }
        dropUnused(s, had)
    }
}
