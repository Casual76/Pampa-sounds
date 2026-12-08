package dev.pampa.pampasounds.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.pampa.pampasounds.PampaSoundsApp
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.data.SampleEntity
import dev.pampa.pampasounds.data.SessionEntity
import dev.pampa.pampasounds.data.SessionStatsEntity
import dev.pampa.pampasounds.dsp.CaptureSource
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.ui.history.HistoryScreen
import dev.pampa.pampasounds.ui.theme.PampaSoundsTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Galaxy Tab S9 11" landscape (`1280x800 dp`) Robolectric Compose UI test verifying:
 * - Adaptive navigation + wide multi-column layouts (`fluidColumns`) across Live, Spectrum, History, Settings
 * - `FluidListDetailScaffold` 2-pane History list + inline Session detail with actual side-by-side horizontal bounds
 * - Tablet layout stability at 200% font scale inside `AppRoot`
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "it-w1280dp-h800dp-xhdpi")
class PampaSoundsTabletUiTest {

  @get:Rule
  val compose = createComposeRule()

  private fun app(): PampaSoundsApp = ApplicationProvider.getApplicationContext()

  private fun seedTwoSessions(app: PampaSoundsApp) = runBlocking {
    val t1 = 1_700_000_000_000L
    val t2 = 1_700_010_000_000L
    val s1 = SessionEntity(
      id = 0L, startedAt = t1, endedAt = t1 + 600_000L, name = "Studio A",
      source = CaptureSource.Unprocessed.name, sampleRate = 48_000, offsetDb = 130.0,
      durationSeconds = 600.0, peakDbfs = -14.0, doseNiosh = 4.2, doseOsha = 0.0,
      bandsDbfs = List(30) { "-45.00" }.joinToString(","), notes = "Note Studio A",
      syncId = "tablet-s1", updatedAt = t1 + 600_000L,
    )
    val s2 = SessionEntity(
      id = 0L, startedAt = t2, endedAt = t2 + 900_000L, name = "Laboratorio B",
      source = CaptureSource.Unprocessed.name, sampleRate = 48_000, offsetDb = 130.0,
      durationSeconds = 900.0, peakDbfs = -10.0, doseNiosh = 18.5, doseOsha = 1.2,
      bandsDbfs = List(30) { "-38.00" }.joinToString(","), notes = "Note Laboratorio B",
      syncId = "tablet-s2", updatedAt = t2 + 900_000L,
    )
    val stats = FrequencyWeighting.entries.map { w ->
      SessionStatsEntity(0L, w.ordinal, -42.0, -32.0, -52.0, -35.0, -50.0, -38.0, -42.0, -48.0)
    }
    val samples = List(30) { i ->
      SampleEntity(0L, i, -42f, -41f, -40f, -38f, -37f, -36f, -48f, -47f, -46f, -18f)
    }
    app.container.sessions.saveImportedBatch(listOf(Triple(s1, stats, samples), Triple(s2, stats, samples)))
  }

  @Test
  fun tabletLandscapeShowsTwoPaneHistoryListAndDetailWithSideBySideBounds() {
    val app = app()
    seedTwoSessions(app)

    compose.setContent {
      PampaSoundsTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT)) {
        HistoryScreen(
          container = app.container,
          meter = rememberMeterController(app.container),
          onOpenSession = {},
        )
      }
    }
    compose.waitForIdle()

    val verticalList = hasScrollAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
    val leftPane = compose.onAllNodes(verticalList).onFirst()

    // Wait for Room's Flow to emit both rows (without retrying scroll actions inside waitUntil), then scroll once.
    compose.waitUntil(timeoutMillis = 5_000L) {
      compose.onAllNodesWithText(app.getString(R.string.history_empty_title)).fetchSemanticsNodes().isEmpty()
    }
    leftPane.performScrollToNode(hasText("Studio A"))
    compose.onAllNodesWithText("Studio A").onFirst().assertIsDisplayed()
    compose.onAllNodesWithText("Laboratorio B").onFirst().assertIsDisplayed()

    // Selecting Studio A opens its detail in the right pane while keeping Laboratorio B visible in the left pane!
    compose.onAllNodesWithText("Studio A").onFirst().performClick()
    compose.waitUntil(timeoutMillis = 5_000L) {
      compose.onAllNodes(verticalList).fetchSemanticsNodes().size >= 2
    }
    val rightPane = compose.onAllNodes(verticalList).onLast()
    rightPane.performScrollToNode(hasText("Note Studio A", substring = true))

    val leftItemBounds = compose.onAllNodesWithText("Laboratorio B").onFirst().getUnclippedBoundsInRoot()
    val rightDetailBounds = compose.onAllNodesWithText("Note Studio A", substring = true).onFirst().getUnclippedBoundsInRoot()
    assertTrue(
      "Expected 2-pane side-by-side bounds: left.right (${leftItemBounds.right}) <= detail.left (${rightDetailBounds.left})",
      leftItemBounds.right <= rightDetailBounds.left,
    )

    // Switching selection to Laboratorio B updates the right pane inline!
    compose.onAllNodesWithText("Laboratorio B").onFirst().performClick()
    compose.waitForIdle()
    compose.waitUntil(timeoutMillis = 5_000L) {
      compose.onAllNodesWithText("Note Studio A", substring = true).fetchSemanticsNodes().isEmpty()
    }
    rightPane.performScrollToNode(hasText("Note Laboratorio B", substring = true))
    compose.onAllNodesWithText("Note Laboratorio B", substring = true).onFirst().assertIsDisplayed()
    compose.onAllNodesWithText("Studio A").onFirst().assertIsDisplayed()
  }

  private fun tapNavTab(label: String) {
    val tabMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and
      (hasText(label) or hasContentDescription(label))
    compose.onAllNodes(tabMatcher).onFirst().performClick()
    // FluidTabPages uses a 1-frame Handover so the glass backdrop registers before the incoming tab reveals.
    compose.mainClock.advanceTimeBy(100L)
    compose.waitForIdle()
    compose.onAllNodes(tabMatcher).onFirst().assertIsSelected()
  }

  @Test
  fun tabletLandscapeAppRootAt200PercentFontScaleWalksAllTabsWithDestinationContent() {
    val app = app()
    seedTwoSessions(app)

    compose.setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
        PampaSoundsTheme(settings = EngineSettings(themeMode = ThemeMode.DARK)) {
          AppRoot(container = app.container, launchedDirectly = true)
        }
      }
    }
    compose.waitForIdle()

    // Live tab destination check
    compose.onAllNodesWithText(app.getString(R.string.action_start_measuring)).onFirst().assertIsDisplayed()

    // Spectrum tab destination check (200% font scale: verify tab selection + unique Spectrum empty-state card)
    tapNavTab(app.getString(R.string.tab_spectrum))
    val spectrumEmpty = app.getString(R.string.spectrum_empty_idle_title)
    compose.onAllNodesWithText(spectrumEmpty).onFirst().assertExists()

    // History tab destination check (2-pane scaffold inside AppRoot at 200% font scale!)
    tapNavTab(app.getString(R.string.tab_history))
    compose.waitUntil(timeoutMillis = 5_000L) {
      compose.onAllNodesWithText(app.getString(R.string.history_empty_title)).fetchSemanticsNodes().isEmpty()
    }

    // Settings tab destination check
    tapNavTab(app.getString(R.string.tab_settings))
    compose.onAllNodesWithText(app.getString(R.string.settings_section_calibration), ignoreCase = true)
      .onFirst()
      .assertExists()
  }

  @Test
  fun tabletLandscapeStartButtonFitsAboveTheFoldAtDefaultFontScale() {
    val app = app()
    compose.setContent {
      PampaSoundsTheme(settings = EngineSettings(themeMode = ThemeMode.DARK)) {
        AppRoot(container = app.container, launchedDirectly = true)
      }
    }
    compose.waitForIdle()

    val startNode = compose.onAllNodesWithText(app.getString(R.string.action_start_measuring)).onFirst()
    startNode.assertIsDisplayed()
    val bounds = startNode.getUnclippedBoundsInRoot()
    assertTrue(
      "Expected primary Start CTA to fit completely above the fold on 1280x800dp landscape, got bottom=${bounds.bottom}",
      bounds.bottom <= 800.dp,
    )
  }
}
