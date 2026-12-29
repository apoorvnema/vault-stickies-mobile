package app.vaultstickies.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.AddAlert
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vaultstickies.data.Note
import app.vaultstickies.note.NoteFormat
import app.vaultstickies.note.Remind
import app.vaultstickies.remind.pickReminder
import java.time.LocalDateTime

private const val MAX_LINES = 40
/** Card text is cut off here with a fade, like the desktop board, so the grid stays even. */
private val MAX_BODY = 260.dp
private val FADE = 40.dp

/** Actions a board card offers (pin, color, delete), like the desktop card toolbar. */
class CardActions(
    val onPin: (Boolean) -> Unit,
    val onColor: (String) -> Unit,
    val onDelete: () -> Unit,
    val onRemind: (LocalDateTime?) -> Unit,
    /** The long-press menu; the board opens it when a long press ends without a drag. */
    val onFloat: (() -> Unit)? = null,
    /** Moves the note to another project; null where that isn't possible. */
    val onMove: (() -> Unit)? = null,
    val menuOpen: Boolean = false,
    val onMenu: (Boolean) -> Unit = {},
)

/**
 * A Keep-style note card: the note's Markdown in its color. Tasks can be ticked
 * right here by their checkbox (a tap on the text opens the note), the pin toggles pinning, and a long press opens colors and Delete.
 */
@Composable
fun NoteCard(note: Note, onOpen: () -> Unit, onToggle: (line: Int, text: String) -> Unit, modifier: Modifier = Modifier, actions: CardActions? = null, project: String = "") {
    val p = paperOf(note.color)
    val shape = RoundedCornerShape(12.dp)
    var ownMenu by remember { mutableStateOf(false) }
    val menu = actions?.menuOpen ?: ownMenu
    fun setMenu(v: Boolean) { if (actions != null) actions.onMenu(v) else ownMenu = v }
    Box(modifier) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(p.paper)
                .border(BorderStroke(1.dp, p.bar), shape)
                .clickable(onClick = onOpen)
                .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val journal = journalLabel(note)
            val unwritten = note.pages?.isEmpty() == true
            if (journal != null) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 22.dp, bottom = 2.dp)) {
                Icon(Icons.Outlined.Book, null, tint = p.faint, modifier = Modifier.size(14.dp))
                Text(journal, color = p.faint, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.padding(start = 5.dp))
            }
            val lines = shownLines(note.body).dropWhile { it is MdLine.Blank }
            if (lines.isEmpty()) Text(if (unwritten) "Tap to write today's page" else "Empty note", color = p.faint, fontSize = 14.sp)
            val maxPx = with(androidx.compose.ui.platform.LocalDensity.current) { MAX_BODY.roundToPx() }
            var clipped by remember { mutableStateOf(false) }
            Box(Modifier.fillMaxWidth().heightIn(max = MAX_BODY).clipToBounds()) {
                Column(
                    Modifier.fillMaxWidth()
                        .wrapContentHeight(align = Alignment.Top, unbounded = true)
                        .onSizeChanged { clipped = it.height > maxPx || lines.size > MAX_LINES },
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    lines.take(MAX_LINES).forEachIndexed { i, l ->
                        Box(Modifier.padding(end = if (i == 0 && actions != null && journal == null) 22.dp else 0.dp)) { MdLineView(l, p, compact = true, onText = onOpen, onToggle = onToggle) }
                    }
                }
                if (clipped) {
                    Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(FADE)
                            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(p.paper.copy(alpha = 0f), p.paper))),
                    )
                }
            }
            note.reminder?.let { ReminderChip(it, p, Modifier.padding(top = 4.dp)) }
            if (project.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                Icon(Icons.Outlined.Folder, "Project", tint = p.faint, modifier = Modifier.size(12.dp))
                Text(project, color = p.faint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp))
            }
            if (note.updated.isNotEmpty()) {
                Text(note.updated, color = p.faint, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
        if (actions != null) {
            if (note.pages?.isEmpty() != true) Icon(
                if (note.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                if (note.pinned) "Unpin" else "Pin note",
                tint = if (note.pinned) p.ink else p.faint,
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(32.dp).clip(CircleShape)
                    .clickable { actions.onPin(!note.pinned) }.padding(7.dp),
            )
            DropdownMenu(expanded = menu, onDismissRequest = { setMenu(false) }) {
                // An empty journal has no page yet to color, pin or remind of.
                val written = note.pages?.isEmpty() != true
                if (written) Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NoteFormat.COLORS.forEach { c ->
                        Box(
                            Modifier.size(28.dp).clip(CircleShape).background(paperOf(c).swatch)
                                .border(if (c == note.color) 2.dp else 1.dp, if (c == note.color) p.ink else p.faint.copy(alpha = 0.3f), CircleShape)
                                .clickable { setMenu(false); actions.onColor(c) },
                        )
                    }
                }
                if (written) DropdownMenuItem(
                    text = { Text(if (note.pinned) "Unpin" else "Pin") },
                    leadingIcon = { Icon(Icons.Outlined.PushPin, null) },
                    onClick = { setMenu(false); actions.onPin(!note.pinned) },
                )
                val context = LocalContext.current
                if (written) DropdownMenuItem(
                    text = { Text("Remind me…") },
                    leadingIcon = { Icon(Icons.Outlined.AddAlert, null) },
                    onClick = { setMenu(false); pickReminder(context, "Remind me of this note", note.reminder, actions.onRemind) },
                )
                actions.onFloat?.let { f ->
                    DropdownMenuItem(
                        text = { Text("Open as sticky") },
                        leadingIcon = { Icon(Icons.Outlined.PictureInPictureAlt, null) },
                        onClick = { setMenu(false); f() },
                    )
                }
                actions.onMove?.let { f ->
                    DropdownMenuItem(
                        text = { Text("Move to a project…") },
                        leadingIcon = { Icon(Icons.Outlined.Folder, null) },
                        onClick = { setMenu(false); f() },
                    )
                }
                ShareItems(note.id, { note.body }, icons = true) { setMenu(false) }
                DropdownMenuItem(
                    text = { Text(if (note.pages != null) "Delete journal" else "Delete note") },
                    leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                    onClick = { setMenu(false); actions.onDelete() },
                )
            }
        }
    }
}

/** When a note or item reminds. Faded once that has passed, or [off]: a ticked item doesn't remind. */
@Composable
fun ReminderChip(at: LocalDateTime, p: Paper, modifier: Modifier = Modifier, off: Boolean = false, onClick: (() -> Unit)? = null) {
    val faded = off || at <= LocalDateTime.now()
    Row(
        modifier.clip(RoundedCornerShape(10.dp)).background(p.ink.copy(alpha = 0.08f))
            .then(if (onClick != null) Modifier.clickable(onClickLabel = "Change reminder", onClick = onClick) else Modifier)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Alarm, "Reminder", tint = p.faint, modifier = Modifier.size(12.dp))
        Text(Remind.label(at), color = if (faded) p.faint else p.ink, fontSize = 11.sp, maxLines = 1, modifier = Modifier.padding(start = 3.dp))
    }
}

/**
 * One Markdown line, for cards and read-only views. Only a task's checkbox
 * ticks it; its text takes [onText]. The text needs its own click target:
 * Compose widens the small checkbox's touch area to 48 dp, which would
 * otherwise cover the first words.
 */
@Composable
fun MdLineView(line: MdLine, p: Paper, compact: Boolean, onText: () -> Unit, onToggle: (Int, String) -> Unit) {
    val size = if (compact) 14.sp else 16.sp
    val lh = if (compact) 19.sp else 22.sp
    when (line) {
        is MdLine.Task -> Row(
            Modifier.fillMaxWidth().padding(start = (line.indent * 6).dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                if (line.done) Icons.Filled.CheckBox else Icons.Filled.CheckBoxOutlineBlank,
                if (line.done) "Mark not done" else "Mark done",
                tint = p.faint,
                modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable { onToggle(line.index, line.text) }
                    .padding(top = 1.dp, end = 6.dp).size(17.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    inlineMd(Remind.strip(line.text), p.ink),
                    color = if (line.done) p.faint else p.ink,
                    fontSize = size, lineHeight = lh,
                    textDecoration = if (line.done) TextDecoration.LineThrough else null,
                    modifier = Modifier.fillMaxWidth().clickable(interactionSource = null, indication = null, onClick = onText),
                )
                Remind.of(line.text)?.let { ReminderChip(it, p, Modifier.padding(vertical = 2.dp), off = line.done) }
            }
        }
        is MdLine.Bullet -> Row(Modifier.padding(start = (line.indent * 6).dp)) {
            Text("•", color = p.ink, fontSize = size, modifier = Modifier.padding(end = 8.dp))
            Text(inlineMd(line.text, p.ink), color = p.ink, fontSize = size, lineHeight = lh)
        }
        is MdLine.Numbered -> Row(Modifier.padding(start = (line.indent * 6).dp)) {
            Text("${line.number}${line.delim}", color = p.ink, fontSize = size, modifier = Modifier.padding(end = 6.dp))
            Text(inlineMd(line.text, p.ink), color = p.ink, fontSize = size, lineHeight = lh)
        }
        is MdLine.Heading -> Text(
            inlineMd(line.text, p.ink),
            color = p.ink,
            fontWeight = FontWeight.Bold,
            fontSize = when (line.level) { 1 -> if (compact) 17.sp else 22.sp; 2 -> if (compact) 16.sp else 19.sp; else -> size },
            modifier = Modifier.padding(top = 2.dp),
        )
        is MdLine.Link -> LinkCard(line.url, line.title, p, compact = compact)
        is MdLine.Image -> NoteImage(line.file, p, compact = compact, onClick = onText)
        is MdLine.Rule -> HorizontalDivider(Modifier.padding(vertical = 4.dp), color = p.faint.copy(alpha = 0.3f))
        is MdLine.Blank -> Spacer(Modifier.height(6.dp))
        is MdLine.Text -> Text(inlineMd(line.text, p.ink), color = p.ink, fontSize = size, lineHeight = lh)
    }
}
