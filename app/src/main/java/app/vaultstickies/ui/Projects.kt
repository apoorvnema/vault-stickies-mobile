package app.vaultstickies.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vaultstickies.MainViewModel
import app.vaultstickies.data.Folders
import app.vaultstickies.data.Note

/** The row of projects above the board. Tapping the chosen one again opens its menu. */
@Composable
internal fun ProjectRow(vm: MainViewModel) {
    val projects = vm.projects ?: return
    var naming by remember { mutableStateOf<Naming?>(null) }
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (projects.isNotEmpty()) FilterChip(vm.folder.isEmpty(), onClick = { vm.folder = "" }, label = { Text("All notes") })
        for (f in projects) Box {
            val on = f == vm.folder
            FilterChip(
                on, onClick = { if (on) menu = true else vm.folder = f }, label = { Text(Folders.label(f), maxLines = 1) },
                trailingIcon = if (on) ({ Icon(Icons.Filled.ArrowDropDown, "Project menu", Modifier.size(18.dp)) }) else null,
            )
            DropdownMenu(expanded = on && menu, onDismissRequest = { menu = false }) {
                if (vm.journalIn(f) == null) DropdownMenuItem(text = { Text("Add a daily journal") }, onClick = { menu = false; vm.openJournal(f) })
                DropdownMenuItem(text = { Text("Rename project") }, onClick = { menu = false; naming = Naming(f) })
                DropdownMenuItem(text = { Text("Delete project") }, onClick = { menu = false; deleting = f })
            }
        }
        AssistChip(onClick = { naming = Naming(null) }, label = { Text("New project") }, leadingIcon = { Icon(Icons.Filled.Add, null, Modifier.size(18.dp)) })
    }
    naming?.let { n -> NameDialog(n, vm) { naming = null } }
    deleting?.let { f ->
        val n = vm.countIn(f)
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete the project “${Folders.label(f)}”?") },
            text = { Text(when (n) { 0 -> "It has no notes."; 1 -> "Its note goes to Trash."; else -> "Its $n notes go to Trash." }) },
            confirmButton = { TextButton(onClick = { deleting = null; vm.delete(f, folder = true) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

/** Asking for a project's name: the one to rename, or null for a new one. */
internal class Naming(val project: String?)

@Composable
private fun NameDialog(n: Naming, vm: MainViewModel, done: () -> Unit) {
    var name by remember(n) { mutableStateOf(n.project?.let(Folders::fileOf).orEmpty()) }
    var problem by remember(n) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = done,
        title = { Text(if (n.project == null) "New project" else "Rename project") },
        text = {
            OutlinedTextField(
                name, onValueChange = { name = it; problem = null }, label = { Text("Name") }, singleLine = true,
                isError = problem != null, supportingText = problem?.let { { Text(it) } },
            )
        },
        confirmButton = { TextButton(onClick = { vm.nameProject(n.project, name) { problem = it; if (it == null) done() } }) { Text("Save") } },
        dismissButton = { TextButton(onClick = done) { Text("Cancel") } },
    )
}

/** Which project a note should be in. */
@Composable
internal fun MoveDialog(note: Note, vm: MainViewModel, done: () -> Unit) {
    AlertDialog(
        onDismissRequest = done,
        title = { Text("Move to a project") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                for (f in listOf("") + vm.projects.orEmpty()) if (f != note.folder) Row(
                    Modifier.fillMaxWidth().clickable { done(); vm.move(note.id, f) }.padding(vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Folder, null, Modifier.size(20.dp))
                    Text(if (f.isEmpty()) "No project" else Folders.label(f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp))
                }
                if (vm.projects.isNullOrEmpty()) Text("There are no projects yet. Add one with “New project” above your notes.")
            }
        },
        confirmButton = { TextButton(onClick = done) { Text("Cancel") } },
    )
}
