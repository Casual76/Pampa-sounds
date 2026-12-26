package dev.pampa.pampasounds.ui

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.FluidFirstUseKeys
import dev.antigravity.fluidengine.foundation.FluidFirstUseMemory
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidWelcomeState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampasounds.LaunchCommand
import dev.pampa.pampasounds.PampaSoundsApp
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.data.SampleEntity
import dev.pampa.pampasounds.data.SessionEntity
import dev.pampa.pampasounds.data.SessionStatsEntity
import dev.pampa.pampasounds.dsp.CaptureSource
import dev.pampa.pampasounds.dsp.DoseCriterion
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.ui.session.SessionExportSheet
import dev.pampa.pampasounds.ui.session.SessionScreen
import dev.pampa.pampasounds.ui.settings.CalibrationDialog
import dev.pampa.pampasounds.ui.theme.PampaSoundsTheme
import dev.pampa.pampasounds.ui.theme.rememberLevelPalette
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Engine behaviours the app relies on: dialogs whose only purpose is typing open with the field
 * focused, and a pushed session page (with its tab underneath) survives state restoration.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "it-w360dp-h800dp-xhdpi")
class PampaSoundsDialogsAndPagesTest {

  @get:Rule
  val compose = createComposeRule()

  private fun app(): PampaSoundsApp = ApplicationProvider.getApplicationContext()

  private fun seedSession(
    app: PampaSoundsApp,
    name: String = "Sala Prove Acustica",
    notes: String = "Finestre chiuse, microfono su stativo.",
    durationSeconds: Double = 3600.0,
    sampleCount: Int = 20,
  ): Long = runBlocking {
    val startedAt = 1_700_000_000_000L
    val endedAt = startedAt + (durationSeconds * 1000.0).toLong()
    val entity = SessionEntity(
      id = 0L,
      startedAt = startedAt,
      endedAt = endedAt,
      name = name,
      source = CaptureSource.Unprocessed.name,
      sampleRate = 48_000,
      offsetDb = 130.0,
      durationSeconds = durationSeconds,
      peakDbfs = -12.0,
      doseNiosh = 12.5,
      doseOsha = 0.0,
      bandsDbfs = List(30) { "-42.00" }.joinToString(","),
      notes = notes,
      syncId = "ui-test-$name",
      updatedAt = endedAt,
    )
    val stats = FrequencyWeighting.entries.map { w ->
      SessionStatsEntity(0L, w.ordinal, -45.0, -35.0, -55.0, -38.0, -52.0, -40.0, -45.0, -50.0)
    }
    val samples = List(sampleCount) { i ->
      SampleEntity(0L, i * 180, -45f, -44f, -43f, -40f, -39f, -38f, -50f, -49f, -48f, -20f)
    }
    app.container.sessions.saveImportedBatch(listOf(Triple(entity, stats, samples))).single()
  }

  /** Dialogs render in the in-window glass host, as in `AppRoot`, not in a separate window. */
  @Composable
  private fun WithAppModalHost(content: @Composable () -> Unit) {
    val modalHost = rememberFluidGlassModalHostState()
    PampaSoundsTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT)) {
      CompositionLocalProvider(LocalFluidGlassModalHostState provides modalHost) {
        Box(Modifier.fillMaxSize()) {
          content()
          FluidGlassModalHost(state = modalHost, backdrop = rememberGlassBackdrop())
        }
      }
    }
  }

  private fun waitForNode(matcher: SemanticsMatcher) {
    compose.waitUntil(timeoutMillis = 5_000L) {
      compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }
  }

  @Test
  fun notesDialogOpensReadyToType() {
    val app = app()
    val sessionId = seedSession(app)
    compose.setContent {
      WithAppModalHost {
        SessionScreen(container = app.container, sessionId = sessionId, onBack = {})
      }
    }
    waitForNode(hasText("Sala Prove Acustica", substring = true))
    val notes = "Finestre chiuse"
    compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText(notes, substring = true))
    compose.onAllNodesWithText(notes, substring = true).onFirst().performClick()
    compose.waitForIdle()
    compose.onNode(hasSetTextAction()).assertIsFocused()
  }

  @Test
  fun calibrationDialogOpensReadyToType() {
    compose.setContent {
      WithAppModalHost {
        CalibrationDialog(currentReading = 54.0, unit = "dB(A)", onDismiss = {}, onConfirm = { _, _ -> })
      }
    }
    compose.waitForIdle()
    compose.onNode(hasSetTextAction()).assertIsFocused()
  }

  @Test
  fun whatsNewSheetOpensAfterAnUpdateAndNamesFluidGlass() {
    val memory = object : FluidFirstUseMemory {
      private val values = mutableMapOf<String, String>()
      override suspend fun read(key: String): String? = values[key]
      override suspend fun write(key: String, value: String?) {
        if (value == null) values.remove(key) else values[key] = value
      }
    }
    compose.setContent {
      WithAppModalHost {
        val welcome = rememberFluidWelcomeState(versionName = WHATS_NEW_VERSION, hasNews = true, freshInstall = false, memory = memory)
        SoundsWelcomeSheet(welcome = welcome, onFinish = welcome::dismiss)
      }
    }
    waitForNode(hasText("Fluid Glass 4.0", substring = true))
    compose.onAllNodes(hasText("Liquid Glass", substring = true, ignoreCase = true)).assertCountEquals(0)
  }

  @Test
  fun aCorrectiveReleaseDoesNotShowTheSameNewsAgain() {
    val app = app()
    // What 1.2.0 leaves on the phone once its news have been shown.
    runBlocking { app.container.firstUseStore.write(FluidFirstUseKeys.welcomeSeen("app"), "1.2.0") }
    compose.setContent {
      PampaSoundsTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT)) { AppRoot(container = app.container) }
    }
    waitForNode(hasText(app.getString(R.string.tab_live)))
    compose.mainClock.advanceTimeBy(3_000L)
    compose.waitForIdle()
    compose.onAllNodes(hasText(app.getString(R.string.whats_new_glass_title))).assertCountEquals(0)
  }

  @Test
  fun exportSheetAt200PercentKeepsButtonBelowOptionsAndReachable() {
    val app = app()
    val sessionId = seedSession(app)
    val detail = runBlocking { checkNotNull(app.container.sessions.observeDetail(sessionId).first()) }
    val samples = List(20) { i -> SampleEntity(sessionId, i * 180, -45f, -44f, -43f, -40f, -39f, -38f, -50f, -49f, -48f, -20f) }
    compose.setContent {
      val density = LocalDensity.current.density
      CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 2f)) {
        WithAppModalHost {
          SessionExportSheet(
            visible = true,
            container = app.container,
            detail = detail,
            samples = samples,
            weighting = FrequencyWeighting.A,
            criterion = DoseCriterion.Niosh,
            palette = rememberLevelPalette(),
            onDismiss = {},
            onShareReady = {},
            onError = {},
          )
        }
      }
    }
    val lastOption = compose.onNodeWithText(app.getString(R.string.session_export_opt_notes), useUnmergedTree = true)
    val button = compose.onAllNodesWithText(app.getString(R.string.session_export_generate), useUnmergedTree = true).onFirst()
    val optionBottom = lastOption.getUnclippedBoundsInRoot().bottom
    val buttonTop = button.getUnclippedBoundsInRoot().top
    assertTrue("Button at $buttonTop over the last option, which ends at $optionBottom", buttonTop >= optionBottom)

    button.performScrollTo()
    val buttonBottom = button.getUnclippedBoundsInRoot().bottom
    val screenBottom = compose.onAllNodes(isRoot()).onFirst().getUnclippedBoundsInRoot().bottom
    assertTrue("Button ends at $buttonBottom, screen at $screenBottom", buttonBottom <= screenBottom)
  }

  @Test
  fun openSessionPageSurvivesStateRestorationAndBackReturnsToHistory() {
    val app = app()
    val sessionId = seedSession(app)
    var back: OnBackPressedDispatcher? = null
    var command: LaunchCommand? = LaunchCommand.OpenSession(sessionId)
    val restorationTester = StateRestorationTester(compose)
    restorationTester.setContent {
      back = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
      PampaSoundsTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT)) {
        AppRoot(
          container = app.container,
          launchCommand = command,
          launchedDirectly = true,
          onConsumeLaunchCommand = { command = null },
        )
      }
    }
    // The share button exists only on the session page: the list underneath shows the same name.
    val onSessionPage = hasContentDescription(app.getString(R.string.action_share))
    waitForNode(onSessionPage)

    restorationTester.emulateSavedInstanceStateRestore()
    waitForNode(onSessionPage)
    compose.onAllNodes(onSessionPage).onFirst().assertIsDisplayed()
    waitForNode(hasText("Sala Prove Acustica", substring = true))

    compose.runOnIdle { checkNotNull(back).onBackPressed() }
    compose.waitUntil(timeoutMillis = 5_000L) {
      compose.onAllNodes(onSessionPage).fetchSemanticsNodes().isEmpty()
    }
    compose.onAllNodesWithText(app.getString(R.string.tab_history)).onFirst().assertIsDisplayed()
    compose.onAllNodesWithText("Sala Prove Acustica", substring = true).onFirst().assertIsDisplayed()
  }
}
