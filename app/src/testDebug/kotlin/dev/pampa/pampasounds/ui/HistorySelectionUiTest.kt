package dev.pampa.pampasounds.ui

import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.pampa.pampasounds.PampaSoundsApp
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.data.SessionEntity
import dev.pampa.pampasounds.dsp.CaptureSource
import dev.pampa.pampasounds.ui.history.HistoryScreen
import dev.pampa.pampasounds.ui.theme.PampaSoundsTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Also runs against 1.2.0. All selections and confirmations go through the real History screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "it-w600dp-h1000dp-xhdpi")
class HistorySelectionUiTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val app get() = ApplicationProvider.getApplicationContext<PampaSoundsApp>()
  private val repository get() = app.container.sessions
  private val delete get() = app.getString(R.string.action_delete)
  private val title get() = app.getString(R.string.delete_session_title)

  private fun insert(name: String, notes: String? = null): Long = runBlocking {
    val session = SessionEntity(
      id = 0L, startedAt = 1_700_000_000_000L, endedAt = 1_700_000_010_000L, name = name,
      source = CaptureSource.Unprocessed.name, sampleRate = 48_000, offsetDb = 130.0,
      durationSeconds = 10.0, peakDbfs = null, doseNiosh = null, doseOsha = null,
      bandsDbfs = null, notes = notes,
    )
    repository.saveImportedBatch(listOf(Triple(session, emptyList(), emptyList()))).single()
  }

  private fun showHistory() {
    compose.setContent {
      PampaSoundsTheme(settings = EngineSettings()) {
        HistoryScreen(app.container, rememberMeterController(app.container), onOpenSession = {})
      }
    }
    await(hasText("Sala A"))
  }

  private fun await(matcher: SemanticsMatcher) {
    compose.waitUntil(timeoutMillis = 5_000L) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
  }

  private fun tap(label: String) {
    val matcher = hasContentDescription(label) or hasText(label)
    await(matcher)
    compose.onAllNodes(matcher).onFirst().performClick()
    compose.waitForIdle()
  }

  private fun selectAll() {
    tap("Seleziona")
    tap("Seleziona tutto")
  }

  private fun notesFilter() {
    // Fluid shows categories when the query is nonempty. Every seeded row matches "Sala".
    compose.onNode(hasSetTextAction()).performTextReplacement("Sala")
    tap(app.getString(R.string.history_filter_notes))
    compose.onNode(hasSetTextAction()).performTextReplacement("")
    compose.waitForIdle()
    compose.onNode(hasText("Sala B")).assertDoesNotExist()
  }

  private fun assertCount(count: Int) {
    val text = if (count == 1) "1 selezionato" else "$count selezionati"
    await(hasContentDescription(text) or hasText(text))
  }

  private fun assertConfirmation(count: Int) {
    val message = app.resources.getQuantityString(R.plurals.delete_sessions_bulk_message, count, count)
    await(hasText(message))
  }

  private fun confirm(leaveImmediately: Boolean = false) {
    await(hasText(title))
    val button = compose.onNode(hasText(delete) and hasClickAction() and hasAnyAncestor(isDialog()))
    if (leaveImmediately) {
      // Detach before the first suspended Room operation can resume on the main thread.
      val activity = compose.activity
      val click = checkNotNull(button.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
      compose.runOnIdle {
        click()
        activity.setContentView(View(activity))
      }
    } else {
      button.performClick()
    }
  }

  private fun assertRemaining(deleted: Long, vararg expected: Long) {
    compose.waitUntil(timeoutMillis = 5_000L) {
      // The deletion runs in the scope of the app, on the real main thread: the test clock does not drive it.
      shadowOf(Looper.getMainLooper()).idle()
      runBlocking { repository.observeDetail(deleted).first() == null }
    }
    val ids = runBlocking { repository.observeFinished().first().map { it.session.id } }
    assertEquals(expected.size, ids.size)
    assertEquals(expected.toSet(), ids.toSet())
  }

  @Test fun removingNotesFilterDoesNotExpandSelectAll() {
    val a = insert("Sala A", "Finestra aperta")
    val b = insert("Sala B")
    insert("Sala C", "Porta chiusa")
    showHistory()
    notesFilter()
    selectAll()
    tap(app.getString(R.string.history_filter_notes))
    await(hasText("Sala B"))
    tap(delete)
    confirm()
    assertRemaining(a, b)
  }

  @Test fun newSessionBeforeDeleteIsNotSelected() {
    val a = insert("Sala A")
    insert("Sala B")
    showHistory()
    selectAll()
    val c = insert("Sala C")
    await(hasText("Sala C"))
    tap(delete)
    confirm()
    assertRemaining(a, c)
  }

  @Test fun newSessionDuringConfirmationDoesNotChangeTargets() {
    val a = insert("Sala A")
    insert("Sala B")
    showHistory()
    selectAll()
    tap(delete)
    assertConfirmation(2)
    val c = insert("Sala C")
    await(hasText("Sala C"))
    assertConfirmation(2)
    confirm()
    assertRemaining(a, c)
  }

  @Test fun recreationKeepsOnlySelectedRowsAndDoesNotOpenConfirmation() {
    val a = insert("Sala A")
    val b = insert("Sala B")
    showHistory()
    tap("Seleziona")
    tap("Sala A")
    assertCount(1)
    compose.activityRule.scenario.recreate()
    showHistory()
    compose.onNode(hasText(title)).assertDoesNotExist()
    assertCount(1)
    tap(delete)
    assertConfirmation(1)
    confirm()
    assertRemaining(a, b)
  }

  /** The chosen session disappears under the open confirmation: it closes, and must not come back for the next choice. */
  private fun assertConfirmationIsNotReusedFor(gone: Long, chosen: Long, untouched: Long) {
    runBlocking { repository.delete(gone) }
    compose.waitUntil(timeoutMillis = 5_000L) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isEmpty() }
    tap("Sala B")
    assertCount(1)
    compose.onNode(hasText(title)).assertDoesNotExist()
    tap(delete)
    assertConfirmation(1)
    confirm()
    assertRemaining(chosen, untouched)
  }

  @Test fun openConfirmationIsNotReusedForAnotherChoice() {
    val a = insert("Sala A")
    val b = insert("Sala B")
    val c = insert("Sala C")
    showHistory()
    tap("Seleziona")
    tap("Sala A")
    tap(delete)
    assertConfirmation(1)
    assertConfirmationIsNotReusedFor(gone = a, chosen = b, untouched = c)
  }

  @Test fun confirmationOpenAtRecreationIsNotReusedForAnotherChoice() {
    val a = insert("Sala A")
    val b = insert("Sala B")
    val c = insert("Sala C")
    showHistory()
    tap("Seleziona")
    tap("Sala A")
    tap(delete)
    assertConfirmation(1)
    compose.activityRule.scenario.recreate()
    showHistory()
    assertConfirmation(1)
    assertConfirmationIsNotReusedFor(gone = a, chosen = b, untouched = c)
  }

  @Test fun hiddenSelectionsAreExcludedFromBarConfirmationAndDeletion() {
    val a = insert("Sala A", "Porta chiusa")
    val b = insert("Sala B")
    val c = insert("Sala C", "Finestra aperta")
    showHistory()
    tap("Seleziona")
    tap("Sala A")
    tap("Sala B")
    assertCount(2)
    notesFilter()
    assertCount(1)
    tap(delete)
    assertConfirmation(1)
    confirm()
    assertRemaining(a, b, c)
  }

  @Test fun leavingHistoryDoesNotCancelBulkDelete() {
    val a = insert("Sala A")
    insert("Sala B")
    showHistory()
    selectAll()
    tap(delete)
    confirm(leaveImmediately = true)
    assertRemaining(a)
  }

  @Test fun leavingHistoryDoesNotCancelSingleDelete() {
    val a = insert("Sala A")
    val b = insert("Sala B")
    showHistory()
    val row = compose.onNode(hasText("Sala A")).fetchSemanticsNode()
    val action = row.config[SemanticsActions.CustomActions].first { it.label == delete }
    compose.runOnIdle { action.action() }
    confirm(leaveImmediately = true)
    assertRemaining(a, b)
  }
}
