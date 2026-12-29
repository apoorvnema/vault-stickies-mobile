package app.vaultstickies.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.filled.FormatIndentIncrease
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.AddAlert
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.vaultstickies.MainViewModel
import app.vaultstickies.Screen
import app.vaultstickies.data.NoteImages
import app.vaultstickies.data.Folders
import app.vaultstickies.data.Vault
import app.vaultstickies.note.Drawing
import app.vaultstickies.note.Images
import app.vaultstickies.note.NoteFormat
import kotlinx.coroutines.CancellationException
import app.vaultstickies.remind.pickReminder
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import androidx.compose.runtime.mutableIntStateOf
import app.vaultstickies.sync.CloudSync
import java.time.LocalDate
import java.time.LocalDateTime

@Composable
fun EditorScreen(vm: MainViewModel, screen: Screen.Editor) {
    // A journal opens on today's page; each day is a note of its own.
    val noteId = remember(screen.key) { screen.id?.let { if (Folders.isJournal(it)) Folders.page(it, LocalDate.now()) else it } }
    val page = remember(screen.key) { noteId?.let(Folders::pageOf) }
    var days by remember(page?.first) { mutableStateOf(emptySet<LocalDate>()) }
    val handle = remember(screen.key) { MainViewModel.EditorHandle(noteId, screen.folder) }
    val state = remember(screen.key) { EditorState() }
    var loaded by remember(screen.key) { mutableStateOf(false) }
    var color by remember(screen.key) { mutableStateOf("yellow") }
    var pinned by remember(screen.key) { mutableStateOf(false) }
    var reminder by remember(screen.key) { mutableStateOf<LocalDateTime?>(null) }
    var updated by remember(screen.key) { mutableStateOf("") }
    var rawMode by remember(screen.key) { mutableStateOf(false) }
    var rawText by remember(screen.key) { mutableStateOf(TextFieldValue("")) }
    var showColors by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var saved by remember(screen.key) { mutableStateOf("" to "") }
    /** Saves started here that haven't finished. */
    var ownWrites by remember(screen.key) { mutableIntStateOf(0) }

    val scope = rememberCoroutineScope()

    fun body() = if (rawMode) rawText.text.trimEnd() else state.body()

    fun save(finalize: Boolean, typing: Boolean = false): Job? {
        if (!loaded) return null
        val b = body()
        if (!finalize && saved == (b to color)) return null
        saved = b to color
        val job = vm.saveNote(handle, b, color, pinned, finalize, typing)
        if (!finalize) {
            ownWrites++
            scope.launch {
                try { job.join() } finally { ownWrites-- }
            }
        }
        return job
    }

    fun setSource(on: Boolean) {
        if (on == rawMode) return
        if (on) rawText = TextFieldValue(state.body()) else state.load(rawText.text)
        rawMode = on
    }

    // Leaving the editor (back, or a widget opening another note) saves the note
    // for good: a new note left empty is dropped, a placeholder name is replaced.
    fun close() {
        vm.screen = Screen.Notes
    }
    DisposableEffect(screen.key) {
        onDispose { save(finalize = true) }
    }

    LaunchedEffect(screen.key) {
        val id = noteId
        if (page != null) days = runCatching { vm.vault.journalDays(page.first) }.getOrDefault(days)
        if (id != null) {
            val n = runCatching { vm.readNote(id) }.getOrNull()
            // Left before it was read: another screen is showing by now.
            ensureActive()
            if (n == null && page != null) {
                // A day without a page yet looks like the journal's latest.
                val j = runCatching { vm.vault.read(page.first) }.getOrNull()
                color = j?.color ?: color; pinned = j?.pinned ?: false
                state.load("")
                saved = "" to color
                handle.base = Vault.Base("", color)
                state.focusEnd()
                loaded = true
                return@LaunchedEffect
            }
            if (n == null) {
                vm.error = "Couldn't find that note."
                vm.screen = Screen.Notes
                return@LaunchedEffect
            }
            state.load(n.body)
            color = n.color; pinned = n.pinned; updated = n.updated
            reminder = n.reminder
            saved = n.body to n.color
            handle.base = Vault.Base(n.body, n.color)
        } else {
            state.load(if (screen.checklist) "- [ ] " else "")
            saved = "" to color
            state.focusEnd()
        }
        loaded = true
    }

    // Autosave shortly after typing stops.
    LaunchedEffect(screen.key, loaded) {
        if (!loaded) return@LaunchedEffect
        snapshotFlow { body() to color }.collectLatest {
            delay(800)
            save(finalize = false, typing = true)
        }
    }

    // Changes made elsewhere (the desktop, Obsidian, a sync) show up while the
    // note is open: checked when a sync finishes and every 2 s.
    LaunchedEffect(screen.key, loaded) {
        if (!loaded) return@LaunchedEffect
        val ticks = flow { while (true) { emit(Unit); delay(2_000) } }
        merge(ticks, CloudSync.changes.drop(1).map { }).collect {
            if (ownWrites > 0 || state.dragging != null) return@collect
            val id = handle.id ?: return@collect
            val base = handle.base ?: return@collect
            val n = runCatching { vm.vault.read(id) }.getOrNull() ?: return@collect
            if (ownWrites > 0 || state.dragging != null || handle.id != id || handle.base !== base) return@collect
            reminder = n.reminder
            if (NoteFormat.sameText(n.body, base.body) && n.color == base.color) return@collect
            // Something typed here isn't saved yet: its save merges the two.
            if ((body() to color) != saved) return@collect
            if (!NoteFormat.sameText(n.body, base.body)) {
                if (rawMode) rawText = rawText.copy(text = n.body) else state.reload(n.body)
            }
            color = n.color; pinned = n.pinned; updated = n.updated
            saved = body() to n.color
            handle.base = Vault.Base(n.body, n.color)
        }
    }

    fun turnTo(day: LocalDate) {
        if (page != null) vm.screen = Screen.Editor(Folders.page(page.first, day))
    }
    // Save when the app goes to the background.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, screen.key) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP && save(finalize = false) == null) vm.refreshWidgets() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    // Photos and drawings. [at] is the line they go after.
    val ctx = LocalContext.current
    var drawing by remember(screen.key) { mutableStateOf<DrawJob?>(null) }
    var busy by remember(screen.key) { mutableStateOf(false) }
    var at by remember(screen.key) { mutableStateOf<Long?>(null) }
    var camera by remember(screen.key) { mutableStateOf<Uri?>(null) }

    fun insert(files: List<String>) {
        if (!rawMode) return state.insertImages(files, at)
        val t = rawText.text.trimEnd()
        rawText = TextFieldValue((listOf(t).filter { it.isNotEmpty() } + files.map(Images::line)).joinToString("\n") + "\n")
    }
    fun addPhotos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        busy = true
        scope.launch {
            try {
                insert(uris.map { NoteImages.add(ctx, vm.vault, it) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vm.error = e.message ?: "Couldn't add that image."
            } finally {
                busy = false
            }
        }
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { addPhotos(it) }
    val shoot = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> camera?.takeIf { ok }?.let { addPhotos(listOf(it)) } }
    fun add(what: AddImage) {
        at = state.focused ?: state.pendingFocus
        try {
            when (what) {
                AddImage.PHOTO -> gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                AddImage.CAMERA -> NoteImages.cameraTarget(ctx).let { camera = it; shoot.launch(it) }
                AddImage.DRAWING -> drawing = DrawJob(null, null, null)
            }
        } catch (_: ActivityNotFoundException) {
            vm.error = "This phone has no app for that."
        }
    }
    fun openImage(l: EdLine) {
        val file = l.file ?: return
        scope.launch {
            val old = if (Images.isDrawing(file)) runCatching { vm.vault.readImage(file) }.getOrNull()?.let { Drawing.parse(it.toString(Charsets.UTF_8)) } else null
            if (old != null) drawing = DrawJob(l.key, file, old)
            else runCatching { NoteImages.viewIntent(ctx, vm.vault, file)?.let(ctx::startActivity) }.onFailure { vm.error = "No app on this phone opened that image." }
        }
    }
    // "Take a note" with a photo or drawing.
    LaunchedEffect(screen.key, loaded) { if (loaded) screen.add?.let { if (!handle.added) { handle.added = true; add(it) } } }

    // Left open on today, the journal turns to the new day after midnight.
    LaunchedEffect(screen.key, loaded) {
        if (!loaded || page?.second != LocalDate.now()) return@LaunchedEffect
        while (page.second == LocalDate.now() || (body() to color) != saved || drawing != null || busy) delay(10_000)
        turnTo(LocalDate.now())
    }

    drawing?.let { job ->
        DrawScreen(job.start) { svg ->
            drawing = null
            if (svg == null) return@DrawScreen
            scope.launch {
                try {
                    val new = if (svg.isEmpty()) null else vm.vault.addImage("Drawing", "svg", svg.toByteArray())
                    if (job.key != null && job.file != null) state.replaceImage(job.key, job.file, new) else new?.let { insert(listOf(it)) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    vm.error = e.message ?: "Couldn't save that drawing."
                }
            }
        }
        return
    }

    BackHandler { if (state.slash != null) state.slash = null else close() }

    val context = LocalContext.current
    fun askReminder() = pickReminder(context, "Remind me of this note", reminder) {
        reminder = it
        ownWrites++
        val job = vm.setReminder(handle, it)
        scope.launch { try { job.join() } finally { ownWrites-- } }
    }

    val p = paperOf(color)
    // The note's color runs behind the status bar: light icons on a charcoal note.
    val view = LocalView.current
    val dark = LocalDark.current
    DisposableEffect(view, p) {
        val bars = (view.context as? Activity)?.window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.isAppearanceLightStatusBars = p.paper.luminance() > 0.5f
        onDispose { bars?.isAppearanceLightStatusBars = !dark }
    }
    Column(Modifier.fillMaxSize().background(p.paper).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().background(p.bar).padding(horizontal = 4.dp)) {
            IconButton(onClick = { close() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = p.ink) }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = {
                pinned = !pinned
                if (handle.id != null) vm.setPinned(handle, pinned)
            }) {
                Icon(if (pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin, if (pinned) "Unpin" else "Pin", tint = p.ink)
            }
            IconButton(onClick = { askReminder() }) {
                Icon(if (reminder != null) Icons.Filled.Notifications else Icons.Outlined.AddAlert, "Remind me of this note", tint = p.ink)
            }
            IconButton(onClick = { showColors = !showColors }) { Icon(Icons.Outlined.Palette, "Color", tint = p.ink) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More", tint = p.ink) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(if (rawMode) "Live preview" else "Markdown source") }, onClick = { menu = false; setSource(!rawMode) })
                    DropdownMenuItem(text = { Text("Open as sticky") }, onClick = {
                        menu = false
                        // Save first, so the sticky opens with this text.
                        val job = save(finalize = true)
                        loaded = false
                        scope.launch {
                            job?.join()
                            val id = handle.id
                            vm.screen = Screen.Notes
                            if (id != null) vm.float(id)
                        }
                    })
                    ShareItems(handle.id.orEmpty(), ::body, icons = false) { menu = false }
                    DropdownMenuItem(text = { Text("Notes list") }, onClick = { menu = false; close() })
                    DropdownMenuItem(text = { Text(if (page != null) "Delete this day" else "Delete note") }, onClick = {
                        menu = false
                        loaded = false // nothing more to save
                        vm.delete(handle)
                        vm.screen = Screen.Notes
                    })
                }
            }
        }

        if (showColors) {
            Row(Modifier.fillMaxWidth().background(p.bar).padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NoteFormat.COLORS.forEach { c ->
                    val cp = paperOf(c)
                    Box(
                        Modifier.size(32.dp).clip(CircleShape).background(cp.swatch)
                            .border(if (c == color) 2.dp else 1.dp, if (c == color) p.ink else p.faint.copy(alpha = 0.3f), CircleShape)
                            .clickable { color = c; showColors = false },
                    )
                }
            }
        }

        if (page != null) JournalBar(page.second, days, p, onCalendar = {
            scope.launch { runCatching { days = vm.vault.journalDays(page.first) } }
        }, onDay = ::turnTo)

        val scroll = rememberScrollState()
        Column(Modifier.weight(1f).fillMaxWidth().then(if (page != null) Modifier.turnPages(page.second, ::turnTo) else Modifier).verticalScroll(scroll).padding(end = 16.dp, top = 8.dp, bottom = 8.dp)) {
            if (!loaded) return@Column
            reminder?.let { ReminderChip(it, p, Modifier.padding(bottom = 6.dp)) { askReminder() } }
            val textStyle = TextStyle(fontSize = 16.sp, color = p.ink, lineHeight = 23.sp)
            if (rawMode) {
                BasicTextField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    textStyle = textStyle.copy(fontFamily = FontFamily.Monospace, fontSize = 14.sp),
                    cursorBrush = SolidColor(p.ink),
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp).heightIn(min = 300.dp),
                )
            } else {
                LineList(state, p, textStyle, scroll, gutter = 26.dp, onSource = { setSource(true) }, onAdd = ::add, onImage = ::openImage)
                // Tapping below the text puts the cursor at the end.
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 160.dp)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { state.focusEnd() },
                )
            }
        }

        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        FormatBar(state, p, rawMode, onSource = { setSource(!rawMode) }, onAdd = ::add)
        Text(
            if (updated.isNotEmpty()) "Edited $updated" else "",
            color = p.faint, fontSize = 11.sp, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().background(p.bar).padding(bottom = 4.dp),
        )
    }
}

/** What the add buttons add. */
enum class AddImage { PHOTO, CAMERA, DRAWING }

/** A drawing on the board: a new one, or the one shown by line [key]. */
private class DrawJob(val key: Long?, val file: String?, val start: Drawing?)

/** Bold, italic, strike, highlight, code, lists, indent and Markdown source, like the desktop format bar. */
@Composable
internal fun FormatBar(state: EditorState, p: Paper, rawMode: Boolean, onSource: () -> Unit, onAdd: ((AddImage) -> Unit)? = null) {
    @Composable
    fun TextBtn(label: String, style: TextStyle, onClick: () -> Unit) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).clickable(enabled = !rawMode, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { Text(label, style = style.copy(color = if (rawMode) p.faint else p.ink, fontSize = 17.sp)) }
    }

    @Composable
    fun IconBtn(icon: ImageVector, desc: String, on: Boolean = false, enabled: Boolean = !rawMode, onClick: () -> Unit) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(if (on) p.ink.copy(alpha = 0.12f) else Color.Transparent)
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, desc, tint = if (enabled) p.ink else p.faint, modifier = Modifier.size(22.dp)) }
    }
    Row(
        Modifier.fillMaxWidth().background(p.bar).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onAdd != null) {
            // First, so they are seen without scrolling the bar.
            var menu by remember { mutableStateOf(false) }
            Box {
                IconBtn(Icons.Outlined.Image, "Add image", enabled = true) { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Take photo") }, leadingIcon = { Icon(Icons.Outlined.PhotoCamera, null) }, onClick = { menu = false; onAdd(AddImage.CAMERA) })
                    DropdownMenuItem(text = { Text("Choose image") }, leadingIcon = { Icon(Icons.Outlined.Image, null) }, onClick = { menu = false; onAdd(AddImage.PHOTO) })
                }
            }
            IconBtn(Icons.Outlined.Draw, "Add drawing", enabled = true) { onAdd(AddImage.DRAWING) }
        }
        TextBtn("B", TextStyle(fontWeight = FontWeight.Bold)) { state.toggleMark("**") }
        TextBtn("I", TextStyle(fontStyle = FontStyle.Italic)) { state.toggleMark("*") }
        TextBtn("S", TextStyle(textDecoration = TextDecoration.LineThrough)) { state.toggleMark("~~") }
        TextBtn("H", TextStyle(background = Highlight)) { state.toggleMark("==") }
        TextBtn("<>", TextStyle(fontFamily = FontFamily.Monospace)) { state.toggleMark("`") }
        IconBtn(Icons.AutoMirrored.Filled.FormatListBulleted, "Bulleted list") { state.toggleKind(Kind.BULLET) }
        IconBtn(Icons.Filled.FormatListNumbered, "Numbered list") { state.toggleKind(Kind.NUMBER) }
        IconBtn(Icons.Outlined.CheckBox, "Checklist") { state.toggleKind(Kind.TASK) }
        val context = LocalContext.current
        IconBtn(Icons.Outlined.AddAlert, "Remind me of this item") {
            val l = state.item()
            if (l == null) Toast.makeText(context, "Tap a checklist item first.", Toast.LENGTH_SHORT).show()
            else pickItemReminder(context, state, l)
        }
        IconBtn(Icons.AutoMirrored.Filled.FormatIndentDecrease, "Outdent") { state.indent(-1) }
        IconBtn(Icons.AutoMirrored.Filled.FormatIndentIncrease, "Indent") { state.indent(1) }
        Spacer(Modifier.width(8.dp))
        IconBtn(Icons.Filled.Code, "Markdown source", on = rawMode, enabled = true, onClick = onSource)
    }
}

private fun pickItemReminder(c: Context, state: EditorState, l: EdLine) =
    pickReminder(c, "Remind me of this item", l.remind) { state.setReminder(l, it) }

@Composable
internal fun LineEditor(state: EditorState, l: EdLine, p: Paper, style: TextStyle, onSource: () -> Unit, onAdd: ((AddImage) -> Unit)? = null, onImage: (EdLine) -> Unit = {}) {
    when (l.kind) {
        Kind.RULE -> {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                HorizontalDivider(Modifier.weight(1f), thickness = 1.5.dp, color = p.faint.copy(alpha = 0.5f))
                Icon(
                    Icons.Filled.Close, "Remove divider", tint = p.faint,
                    modifier = Modifier.padding(start = 6.dp).size(18.dp).clickable { state.remove(state.index(l.key)) },
                )
            }
            return
        }
        Kind.IMAGE -> {
            NoteImage(l.file.orEmpty(), p, compact = false, onClick = { onImage(l) }, onRemove = { state.remove(state.index(l.key)) })
            return
        }
        Kind.LINK -> {
            val (url, title) = l.link()
            LinkCard(
                url, title, p, compact = false,
                onTitle = { pv ->
                    // A pasted bare link is saved as [Page title](url) once its title is known.
                    if (l.fresh && pv.title.isNotEmpty()) {
                        l.fresh = false
                        val md = "[${pv.title.replace(Regex("[\\[\\]]"), "")}]($url)"
                        l.raw = md
                        l.value = TextFieldValue(md)
                    }
                },
                onRemove = { state.remove(state.index(l.key)) },
            )
            return
        }
        else -> {}
    }

    val fr = remember(l.key) { FocusRequester() }
    LaunchedEffect(state.pendingFocus) {
        if (state.pendingFocus == l.key) {
            runCatching { fr.requestFocus() }
            state.pendingFocus = null
        }
    }
    val isFocused = state.focused == l.key
    val done = l.kind == Kind.TASK && l.checked
    val lineStyle = when {
        l.kind == Kind.HEADING -> style.copy(
            fontWeight = FontWeight.Bold,
            fontSize = when (l.level) { 1 -> 22.sp; 2 -> 19.sp; else -> 17.sp },
            lineHeight = when (l.level) { 1 -> 30.sp; 2 -> 26.sp; else -> 24.sp },
        )
        done -> style.copy(color = p.faint, textDecoration = TextDecoration.LineThrough)
        else -> style
    }
    val context = LocalContext.current
    Box {
        Column {
            Row(
                verticalAlignment = Alignment.Top,
                modifier = Modifier.fillMaxWidth().padding(start = INDENT * l.indent.length, top = if (l.kind == Kind.HEADING) 4.dp else 0.dp),
            ) {
                when (l.kind) {
                    Kind.TASK -> Icon(
                        if (l.checked) Icons.Filled.CheckBox else Icons.Filled.CheckBoxOutlineBlank,
                        if (l.checked) "Mark not done" else "Mark done",
                        tint = p.faint,
                        modifier = Modifier.padding(top = 1.dp, end = 8.dp).size(21.dp).clip(RoundedCornerShape(4.dp))
                            .clickable { state.toggleChecked(state.index(l.key)) },
                    )
                    Kind.BULLET -> Text("•", color = p.ink, fontSize = 17.sp, modifier = Modifier.width(18.dp))
                    Kind.NUMBER -> Text(
                        "${l.number}${l.delim}", style = style, softWrap = false,
                        modifier = Modifier.padding(top = 2.dp, end = 7.dp).widthIn(min = 18.dp),
                    )
                    else -> {}
                }
                BasicTextField(
                    value = l.value,
                    onValueChange = { state.onChange(state.index(l.key), it) },
                    textStyle = lineStyle,
                    cursorBrush = SolidColor(p.ink),
                    visualTransformation = LivePreview(p.ink, p.faint, if (isFocused) l.value.selection.start else null),
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 2.dp)
                        .focusRequester(fr)
                        .onFocusChanged { if (it.isFocused) state.focused = l.key else if (state.focused == l.key) state.focused = null }
                        .onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when {
                                e.key == Key.Backspace && l.value.selection.collapsed && l.value.selection.start == 0 ->
                                    state.backspaceAtStart(state.index(l.key))
                                e.key == Key.Tab -> { state.indent(if (e.isShiftPressed) -1 else 1); true }
                                e.isAltPressed && e.key == Key.DirectionUp -> { state.step(state.index(l.key), -1); true }
                                e.isAltPressed && e.key == Key.DirectionDown -> { state.step(state.index(l.key), 1); true }
                                e.isCtrlPressed && e.key == Key.B -> { state.toggleMark("**"); true }
                                e.isCtrlPressed && e.key == Key.I -> { state.toggleMark("*"); true }
                                e.isCtrlPressed && e.key == Key.T -> { state.toggleMark("~~"); true }
                                e.isCtrlPressed && e.key == Key.H -> { state.toggleMark("=="); true }
                                e.isCtrlPressed && e.key == Key.L -> { state.toggleKind(Kind.TASK); true }
                                e.isCtrlPressed && e.key == Key.M -> { onSource(); true }
                                else -> false
                            }
                        },
                )
                if (isFocused && l.kind == Kind.TASK) {
                    Icon(
                        Icons.Filled.Close, "Remove item", tint = p.faint,
                        modifier = Modifier.padding(start = 6.dp, top = 2.dp).size(20.dp).clickable { state.remove(state.index(l.key)) },
                    )
                }
            }
            l.remind?.takeIf { l.kind == Kind.TASK }?.let {
                ReminderChip(it, p, Modifier.padding(start = INDENT * l.indent.length + 29.dp, bottom = 4.dp), off = l.checked) { pickItemReminder(context, state, l) }
            }
        }
        val items = if (state.slash?.first == l.key) state.slashItems().filter { onAdd != null || (it != SlashItem.IMAGE && it != SlashItem.DRAWING) } else emptyList()
        DropdownMenu(
            expanded = items.isNotEmpty(),
            onDismissRequest = { state.slash = null },
            properties = PopupProperties(focusable = false),
        ) {
            items.forEach { item ->
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(item.label, modifier = Modifier.weight(1f))
                            Text(item.hint, fontSize = 12.sp, color = Color.Gray, modifier = Modifier.padding(start = 16.dp))
                        }
                    },
                    onClick = { 
                        if (state.applySlash(item)) when (item) {
                            SlashItem.IMAGE -> onAdd?.invoke(AddImage.PHOTO)
                            SlashItem.DRAWING -> onAdd?.invoke(AddImage.DRAWING)
                            else -> onSource()
                        }
                    },
                )
            }
        }
    }
}
