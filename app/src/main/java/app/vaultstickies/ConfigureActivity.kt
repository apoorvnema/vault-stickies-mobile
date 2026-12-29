package app.vaultstickies

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.RadioButton
import androidx.compose.ui.Alignment
import app.vaultstickies.widget.NotesWidget
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import app.vaultstickies.data.Folders
import app.vaultstickies.data.Note
import app.vaultstickies.data.Vault
import app.vaultstickies.ui.NoteCard
import app.vaultstickies.ui.SetupScreen
import app.vaultstickies.ui.setUpWindow
import app.vaultstickies.ui.StickiesTheme
import app.vaultstickies.widget.SingleNoteWidget
import app.vaultstickies.widget.Widgets
import kotlinx.coroutines.launch

/** Picks the note a single-note widget shows. */
class ConfigureActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUpWindow()
        val appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        setResult(RESULT_CANCELED, result)
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }
        val vault = Vault.get(this)
        val provider = AppWidgetManager.getInstance(this).getAppWidgetInfo(appWidgetId)?.provider?.className.orEmpty()
        if (provider.endsWith("NotesWidgetReceiver")) return showFilterChooser(appWidgetId, result)

        setContent {
            StickiesTheme {
                val scope = rememberCoroutineScope()
                var notes by remember { mutableStateOf<List<Note>?>(null) }
                LaunchedEffect(Unit) { if (vault.hasFolder()) notes = runCatching { vault.board().notes }.getOrDefault(emptyList()) }
                if (!vault.hasFolder()) {
                    val open = { startActivity(Intent(this, MainActivity::class.java)); finish() }
                    SetupScreen(onAppStorage = open, onPick = open)
                    return@StickiesTheme
                }
                Scaffold(topBar = { TopAppBar(title = { Text("Choose a note") }) }) { pad ->
                    LazyVerticalStaggeredGrid(
                        columns = StaggeredGridCells.Adaptive(160.dp),
                        contentPadding = PaddingValues(10.dp),
                        verticalItemSpacing = 8.dp,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize().padding(pad),
                    ) {
                        items(notes.orEmpty(), key = { it.id }) { n ->
                            NoteCard(n, onOpen = {
                                scope.launch {
                                    val glanceId = GlanceAppWidgetManager(this@ConfigureActivity).getGlanceIdBy(appWidgetId)
                                    updateAppWidgetState(this@ConfigureActivity, glanceId) { it[Widgets.NOTE_ID] = n.id }
                                    SingleNoteWidget().update(this@ConfigureActivity, glanceId)
                                    setResult(RESULT_OK, result)
                                    finish()
                                }
                            }, onToggle = { _, _ -> })
                        }
                    }
                }
            }
        }
    }

    /** Asks which notes a list widget shows: all, pinned only, or unpinned only. */
    @OptIn(ExperimentalMaterial3Api::class)
    private fun showFilterChooser(appWidgetId: Int, result: Intent) {
        setContent {
            StickiesTheme {
                val scope = rememberCoroutineScope()
                var choice by remember { mutableStateOf(Widgets.Filter.ALL.name) }
                var projects by remember { mutableStateOf(emptyList<String>()) }
                LaunchedEffect(Unit) {
                    val glanceId = GlanceAppWidgetManager(this@ConfigureActivity).getGlanceIdBy(appWidgetId)
                    choice = getAppWidgetState(this@ConfigureActivity, PreferencesGlanceStateDefinition, glanceId)[Widgets.FILTER] ?: choice
                    val vault = Vault.get(this@ConfigureActivity)
                    if (vault.hasFolder()) projects = runCatching { vault.board().folders.orEmpty().filter { !it.journal }.map { it.path } }.getOrDefault(projects)
                }
                Scaffold(topBar = { TopAppBar(title = { Text("Show in this widget") }) }) { pad ->
                    Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp)) {
                        val choices = Widgets.Filter.entries.map { it.name to it.label } + projects.map { Widgets.PROJECT + it to Folders.label(it) }
                        choices.forEach { (f, label) ->
                            Row(
                                Modifier.fillMaxWidth().clickable { choice = f }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = choice == f, onClick = { choice = f })
                                Text(label, modifier = Modifier.padding(start = 8.dp))
                            }
                        }
                        Button(
                            onClick = {
                                scope.launch {
                                    val glanceId = GlanceAppWidgetManager(this@ConfigureActivity).getGlanceIdBy(appWidgetId)
                                    updateAppWidgetState(this@ConfigureActivity, glanceId) { it[Widgets.FILTER] = choice }
                                    NotesWidget().update(this@ConfigureActivity, glanceId)
                                    setResult(RESULT_OK, result)
                                    finish()
                                }
                            },
                            modifier = Modifier.padding(top = 16.dp).fillMaxWidth(),
                        ) { Text("Done") }
                    }
                }
            }
        }
    }
}
