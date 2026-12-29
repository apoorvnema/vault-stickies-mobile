package app.vaultstickies.ui

import android.app.Application
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.work.Configuration
import androidx.work.WorkManager
import app.vaultstickies.MainActivity
import app.vaultstickies.data.Vault
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Projects and the journal, tapped through in the real app. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ProjectsUiTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val vault get() = Vault.get(app)
    // As in the app, screens load on the main thread. The rule's own dispatcher goes on
    // wherever a file was read, where a change can miss its redraw and leave the page blank.
    private val ui = createAndroidComposeRule<MainActivity>(StandardTestDispatcher())

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
            runBlocking {
                vault.useAppStorage()
                vault.list().forEach { vault.delete(it.id) }
                vault.create("yellow", "Loose note")
            }
        }
    }).around(ui)

    /** Waits for [what]; when it doesn't come, the failure says what is on the screen instead. */
    private fun await(what: SemanticsMatcher) = try {
        ui.waitUntilAtLeastOneExists(what, 30_000)
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("${what.description} didn't come. On the screen:\n" + ui.onAllNodes(isRoot()).printToString(maxDepth = Int.MAX_VALUE), e)
    }
    private fun await(text: String) = await(hasText(text))
    private fun tap(text: String) { await(text); ui.onNodeWithText(text).performClick() }
    /** Taps a project above the board, not a card that names it. */
    private fun chip(text: String) { await(text); ui.onNode(hasText(text) and isSelectable()).performClick() }
    private fun ids() = runBlocking { vault.list().map { it.id }.toSet() }
    private fun awaitIds(vararg ids: String) = ui.waitUntil("notes are ${ids.toList()}, not ${ids()}", 30_000) { ids() == ids.toSet() }

    @Test
    fun aProjectWithAJournal() {
        await("Loose note")
        tap("New project")
        ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("Work")
        tap("Save")
        await("No notes in this project yet")

        // The note moves into the project from its menu.
        chip("All notes")
        await("Loose note")
        ui.onNodeWithText("Loose note").performTouchInput { longClick() }
        tap("Move to a project…")
        await(hasText("No project") or hasText("Move to a project"))
        ui.onAllNodes(hasText("Work")).let { n -> n[n.fetchSemanticsNodes().size - 1].performClick() }
        awaitIds("Work/Loose note.md")

        // Its journal opens on today, and only what is written gets a page.
        chip("Work")
        tap("Loose note")
        ui.onNodeWithContentDescription("Back").performClick()
        await(hasContentDescription("Project menu", substring = true))
        chip("Work")
        tap("Add a daily journal")
        val today = LocalDate.now()
        await("Today")
        await(hasSetTextAction())
        ui.onNode(hasSetTextAction()).performTextInput("Shipped it")
        ui.onNodeWithContentDescription("Previous day").performClick()
        await("Yesterday")
        awaitIds("Work/Loose note.md", "Work/Journal/$today.md")
        ui.onNodeWithText("Yesterday").performClick()
        await(hasContentDescription("Today, has a page"))
        ui.onNodeWithContentDescription("Today, has a page").performClick()
        await("Shipped it")
        ui.onNodeWithContentDescription("Back").performClick()
        await("Journal · Today")
        ui.onNodeWithText("Shipped it").assertIsDisplayed()
        assertNull(runBlocking { vault.read("Work/Journal/${today.minusDays(1)}.md") })

        // A renamed project keeps everything in it.
        chip("Work"); tap("Rename project")
        ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("Home")
        tap("Save")
        ui.waitUntil(30_000) { ids().size == 2 && ids().none { it.startsWith("Work/") } }
        assertEquals(2, ids().size)
    }
}
