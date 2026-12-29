package app.vaultstickies

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.vaultstickies.data.Folders
import app.vaultstickies.data.Note
import app.vaultstickies.float.Stickies
import app.vaultstickies.data.SyncStatus
import app.vaultstickies.update.Release
import app.vaultstickies.update.Updater
import app.vaultstickies.data.Vault
import app.vaultstickies.remind.Reminders
import app.vaultstickies.sync.CloudSettings
import app.vaultstickies.sync.CloudSync
import app.vaultstickies.sync.text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import app.vaultstickies.note.NoteFormat
import app.vaultstickies.ui.AddImage
import app.vaultstickies.widget.Widgets
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDateTime

sealed interface Screen {
    data object Notes : Screen
    data object Trash : Screen
    data object Settings : Screen
    /** [id] is null for a new note, made in the project [folder]. A journal's id opens today's page. */
    data class Editor(val id: String?, val checklist: Boolean = false, val folder: String = "", val add: AddImage? = null, val key: Long = System.nanoTime()) : Screen
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val vault = Vault.get(app)

    var hasFolder by mutableStateOf(vault.hasFolder())
        private set
    /** The app's own sync status, or the Obsidian plugin's report; null hides the Sync button. */
    var sync by mutableStateOf<SyncStatus?>(null)
    /** When Sync was tapped (0 = not waiting). */
    var syncAsked by mutableLongStateOf(0L)
    fun loadSync() = viewModelScope.launch {
        sync = vault.syncStatus()
        val s = sync
        if (syncAsked != 0L && (s == null || !s.waiting(syncAsked, System.currentTimeMillis()))) syncAsked = 0L
    }

    init {
        // The app's own sync: show its progress at once, and reload notes it changed.
        viewModelScope.launch { CloudSync.status.collect { st -> if (st != null || sync?.app == true) sync = st } }
        viewModelScope.launch { CloudSync.changes.drop(1).collect { refresh() } }
    }

    /** A computer's pairing link (its QR code), waiting for the user to confirm. */
    var pairRequest by mutableStateOf<uniffi.vault_stickies_ffi.PairInfo?>(null)

    fun askPair(link: String) {
        runCatching { uniffi.vault_stickies_ffi.parsePairLink(link) }
            .onSuccess { pairRequest = it }
            .onFailure { error = (it as? uniffi.vault_stickies_ffi.SyncException)?.text ?: "That pairing link doesn't work." }
    }

    fun confirmPair() {
        val p = pairRequest ?: return
        pairRequest = null
        CloudSync.pair(getApplication(), p)
        error = "Paired with ${p.name}. Syncing…"
        syncAsked = System.currentTimeMillis()
    }

    /** Sync button / pull to refresh, with the app's own sync. */
    fun syncNow() {
        syncAsked = System.currentTimeMillis()
        viewModelScope.launch {
            val o = CloudSync.sync(getApplication(), retryComputer = true)
            if (o is CloudSync.Outcome.Failed) error = "Sync failed: ${o.message}"
            syncAsked = 0L
        }
    }

    /**
     * While the app is in front: sync once, then ask the server every 30 s
     * whether anything changed (one cheap request).
     */
    suspend fun syncWhileOpen() {
        val app = getApplication<Application>()
        if (!CloudSync.enabled(app)) return
        CloudSync.sync(app)
        // A paired computer tells us about its changes at once.
        if (CloudSettings.load(app).usesPeer) CloudSync.watchPeer(app)
        while (true) {
            delay(CloudSync.POLL_MS)
            CloudSync.poll(app)
        }
    }

    // ------------------------------------------------------------ updates

    /** A newer release with an APK, once a check found one. */
    var update by mutableStateOf<Release?>(null)
        private set
    /** Last result of a manual check, for Settings ("You're up to date", errors). */
    var updateMessage by mutableStateOf<String?>(null)
    var checkingUpdate by mutableStateOf(false)
        private set
    /** Download progress 0..1 while an update downloads, else null. */
    var updateProgress by mutableStateOf<Float?>(null)
        private set
    /** Set when Android must first allow installs from this app. */
    var needsInstallPermission by mutableStateOf(false)
    var updateBannerHidden by mutableStateOf(false)

    fun checkForUpdates(auto: Boolean = false) {
        if (checkingUpdate) return
        if (auto && !Updater.due(getApplication())) return
        viewModelScope.launch {
            checkingUpdate = true
            if (!auto) updateMessage = null
            when (val r = Updater.check(getApplication(), BuildConfig.VERSION_NAME)) {
                is Updater.Result.Available -> { update = r.release; updateBannerHidden = false }
                Updater.Result.UpToDate -> { update = null; if (!auto) updateMessage = "You're up to date." }
                is Updater.Result.Failed -> if (!auto || !r.offline) updateMessage = r.message
            }
            checkingUpdate = false
        }
    }

    /** Downloads the update and opens the system installer. */
    fun installUpdate() {
        val r = update ?: return
        if (updateProgress != null) return
        val app = getApplication<Application>()
        if (!Updater.canInstall(app)) { needsInstallPermission = true; return }
        viewModelScope.launch {
            updateProgress = 0f
            runCatching { Updater.download(app, r) { p -> updateProgress = p } }
                .onSuccess { f -> runCatching { Updater.install(app, f) }.onFailure { updateMessage = "Couldn't open the installer: ${it.message}" } }
                .onFailure { updateMessage = "Download failed: ${it.message ?: "network error"}" }
            updateProgress = null
        }
    }

    var folderLabel by mutableStateOf(vault.folderLabel)
        private set
    var notes by mutableStateOf<List<Note>>(emptyList())
        private set
    /** The folders in the notes folder; null when they aren't projects (a whole vault). */
    var folders by mutableStateOf<List<Folders.Folder>?>(null)
        private set
    /** The projects, without their journals. */
    val projects: List<String>? get() = folders?.filter { !it.journal }?.map { it.path }
    /** The project the board shows; empty for all notes. */
    var folder by mutableStateOf("")
    var trash by mutableStateOf<List<Note>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var query by mutableStateOf("")
    var screen by mutableStateOf<Screen>(Screen.Notes)

    /** A request to open floating stickies, handled by the activity (it may need to ask for permission). */
    data class FloatRequest(val id: String?, val showAll: Boolean = false, val fromLink: Boolean = false)
    var floatRequest by mutableStateOf<FloatRequest?>(null)
    fun float(id: String?) { floatRequest = FloatRequest(id) }
    /** What Undo takes back: a delete, or a note's move to another project. */
    sealed interface Undo { val text: String }
    data class UndoDelete(override val text: String, val notes: List<Vault.Trashed>, val project: String? = null) : Undo
    data class UndoMove(override val text: String, val id: String, val folder: String) : Undo
    var undo by mutableStateOf<Undo?>(null)

    private var purged = false

    fun pickedFolder(uri: Uri) = viewModelScope.launch {
        runCatching { vault.setFolder(uri) }
            .onSuccess { folderLabel = it; hasFolder = true; refresh(); Widgets.refreshAll(getApplication()) }
            .onFailure { error = "Couldn't use that folder: ${it.message}" }
    }

    /** Keeps notes in the app's own storage (no Obsidian needed). */
    fun useAppStorage() = viewModelScope.launch {
        runCatching { vault.useAppStorage() }
            .onSuccess { folderLabel = it; hasFolder = true; screen = Screen.Notes; refresh(); Widgets.refreshAll(getApplication()) }
            .onFailure { error = "Couldn't use app storage: ${it.message}" }
    }

    fun refresh() {
        if (!vault.hasFolder()) { hasFolder = false; return }
        viewModelScope.launch {
            loading = true
            runCatching {
                if (!purged) { purged = true; vault.purgeOldTrash(); vault.ensureMarker() }
                loadBoard()
                Reminders.checkSoon(getApplication())
                sync = vault.syncStatus()
                if (screen == Screen.Trash) trash = vault.listTrash()
            }.onFailure { error = "Couldn't read notes: ${it.message}" }
            loading = false
        }
    }

    private suspend fun loadBoard() {
        val b = vault.board()
        notes = b.notes; folders = b.folders
        // It may be gone or have another name, also through a sync.
        if (folder.isNotEmpty() && folder !in projects.orEmpty()) folder = ""
    }

    /** The notes of the chosen project; a search also finds a journal's pages one by one. */
    fun visibleNotes(): List<Note> {
        val here = notes.filter { Folders.isIn(it.id, folder) }
        val q = query.trim()
        if (q.isEmpty()) return here
        return here.flatMap { it.pages ?: listOf(it) }.filter { it.body.contains(q, ignoreCase = true) || it.id.contains(q, ignoreCase = true) }
    }

    fun journalIn(project: String) = notes.firstOrNull { it.pages != null && it.folder == project }
    fun countIn(project: String) = notes.filter { Folders.isIn(it.id, project) }.sumOf { it.pages?.size ?: 1 }

    /** Opens today's page of the project's journal, which is made when there is none. */
    fun openJournal(project: String) = mutate { screen = Screen.Editor(vault.createJournal(project)) }

    /** Makes a project, or renames [project]. [done] gets what is wrong with the name, or null. */
    fun nameProject(project: String?, name: String, done: (String?) -> Unit) = viewModelScope.launch {
        val r = runCatching { if (project == null) vault.createFolder(name) else vault.renameFolder(project, name) }
        r.onSuccess { path ->
            if (project != null && path != project) moved { Folders.moved(it, project, path) }
            mutate { }.join()
            folder = path
        }
        done(r.exceptionOrNull()?.let { it.message ?: "Couldn't save that name." })
    }

    /** Open stickies and widgets follow notes that got another id. */
    private suspend fun moved(id: (String) -> String) {
        Stickies.moved(getApplication(), id)
        Widgets.moved(getApplication(), id)
    }

    fun move(id: String, project: String, undoable: Boolean = true) = mutate {
        val from = Folders.folderOf(id)
        val to = vault.move(id, project)
        moved { if (it == id) to else it }
        if (undoable) undo = UndoMove(if (project.isEmpty()) "Moved out of the project" else "Moved to ${Folders.label(project)}", to, from)
    }

    /**
     * Runs a change, then reloads the list and the widgets. Survives leaving
     * the screen. While [typing], the widgets wait until the typing stops.
     */
    private fun mutate(typing: Boolean = false, block: suspend () -> Unit) = viewModelScope.launch {
        withContext(NonCancellable) {
            runCatching { block() }.onFailure { error = it.message ?: "Something went wrong" }
            runCatching { loadBoard(); if (screen == Screen.Trash) trash = vault.listTrash() }
            if (typing) Widgets.refreshSoon(getApplication()) else Widgets.refreshAll(getApplication())
        }
    }

    /** Shows the latest notes in the widgets now, e.g. when the app is left. */
    fun refreshWidgets() = viewModelScope.launch { withContext(NonCancellable) { Widgets.refreshAll(getApplication()) } }

    fun openTrash() {
        screen = Screen.Trash
        viewModelScope.launch { runCatching { trash = vault.listTrash() } }
    }

    fun setPinned(id: String, pinned: Boolean) = mutate { vault.setPinned(id, pinned) }

    fun setReminder(id: String, at: LocalDateTime?) = mutate { vault.setReminder(id, at) }
    fun stopReminder(r: Reminders.Reminder) = mutate { Reminders.answer(getApplication(), r) }

    /**
     * Saves the board after a drag: the new card order, and the moved note's
     * pin state when it was dropped in the other section.
     */
    fun reorder(board: List<Note>, moved: String, pinned: Boolean) {
        val before = notes.firstOrNull { it.id == moved }?.pinned
        // Notes of other projects keep their places between the ones shown.
        val shown = board.map { it.id }.toSet()
        val next = board.iterator()
        val all = notes.map { if (it.id in shown && next.hasNext()) next.next() else it }
        vault.saveOrder(all.map { it.id })
        notes = all
        if (before != null && before != pinned) setPinned(moved, pinned)
        else viewModelScope.launch { Widgets.refreshAll(getApplication()) }
    }
    fun toggleTask(id: String, line: Int, text: String) = mutate { vault.toggleTask(id, line, text) }
    /** Deletes a note, a whole journal, or with [folder] a project; all go to the trash. */
    fun delete(id: String, folder: Boolean = false) = mutate {
        undo = when {
            folder -> UndoDelete("Project moved to Trash", vault.deleteFolder(id), id)
            Folders.isJournal(id) -> UndoDelete("Journal moved to Trash", vault.deleteFolder(id), id.trimEnd('/'))
            else -> vault.delete(id)?.let { UndoDelete("Note moved to Trash", listOf(Vault.Trashed(it, id))) }
        }
    }
    fun setColor(id: String, color: String) = mutate { vault.setColor(id, color) }
    fun undoLast() {
        val u = undo ?: return
        undo = null
        when (u) {
            is UndoDelete -> mutate {
                u.notes.forEach { vault.restore(it.trash, it.id) }
                // One without notes is only a folder.
                if (u.notes.isEmpty() && u.project != null) vault.remakeFolder(u.project)
            }
            is UndoMove -> move(u.id, u.folder, undoable = false)
        }
    }
    fun restore(id: String) = mutate { vault.restore(id) }
    fun deleteForever(id: String) = mutate { vault.deleteForever(id) }
    fun emptyTrash() = mutate { vault.emptyTrash() }

    /** The note an editor is showing; its id changes when the note is created or renamed. */
    class EditorHandle(@Volatile var id: String?, val folder: String = "") {
        @Volatile var createdHere = id == null
        /** The photo or drawing the note was opened to add was asked for. */
        var added = false
        /** What the editor's text started from; saves merge with changes made since. */
        @Volatile var base: Vault.Base? = null
        /** The reminder picked for a new note that has no file yet. */
        @Volatile var reminder: LocalDateTime? = null
    }

    private val saveLock = Mutex()

    /**
     * Saves an editor's note. Creates the file for a new note once it has text;
     * on [finalize] (leaving the editor) a note created here and left empty is removed.
     */
    fun saveNote(h: EditorHandle, body: String, color: String, pinned: Boolean, finalize: Boolean, typing: Boolean = false) = mutate(typing) {
        saveLock.withLock {
            val id = h.id
            if (id == null) {
                if (NoteFormat.isEffectivelyEmpty(body)) return@withLock
                val nid = vault.create(color, body, h.folder)
                if (pinned) vault.setPinned(nid, true)
                h.reminder?.let { vault.setReminder(nid, it) }
                h.id = nid
                h.base = Vault.Base(body, color)
            } else if (finalize && h.createdHere && NoteFormat.isEffectivelyEmpty(body)) {
                vault.delete(id, discardIfEmpty = true)
                h.id = null
            } else {
                val page = Folders.pageOf(id) != null
                val r = if (page) vault.savePage(h.base, id, body, color, pinned, finalize) else vault.saveFrom(h.base, id, body, color, finalize)
                // Picked before the page had a file.
                if (page) h.reminder?.let { vault.setReminder(id, it); h.reminder = null }
                h.id = r.id
                // The editor still holds what it sent, whatever the file now says.
                h.base = Vault.Base(body, color)
                if (r.copy != null) error = "This note was also changed elsewhere. That version was saved as a separate note."
            }
        }
    }

    /** A note as the editor should start with it: after any save that is still on its way. */
    suspend fun readNote(id: String): Note? = saveLock.withLock { vault.read(id) }

    /** A journal is pinned as a whole, whatever day is shown. */
    fun setPinned(h: EditorHandle, pinned: Boolean) = mutate {
        saveLock.withLock { h.id?.let { vault.setPinned(Folders.pageOf(it)?.first ?: it, pinned) } }
    }

    fun setReminder(h: EditorHandle, at: LocalDateTime?) = mutate {
        saveLock.withLock { h.reminder = at; h.id?.let { if (vault.setReminder(it, at)) h.reminder = null } }
    }

    fun delete(h: EditorHandle) = mutate {
        saveLock.withLock { h.id?.let { id -> undo = vault.delete(id, discardIfEmpty = h.createdHere)?.let { UndoDelete("Note moved to Trash", listOf(Vault.Trashed(it, id))) } }; h.id = null }
    }
}
