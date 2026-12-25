package dev.pampa.pampasounds.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.pampa.pampasounds.MainActivity
import dev.pampa.pampasounds.PampaSoundsApp
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.data.SampleEntity
import dev.pampa.pampasounds.data.SessionEntity
import dev.pampa.pampasounds.data.SessionStatsEntity
import dev.pampa.pampasounds.dsp.CaptureSource
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.ui.session.SessionScreen
import dev.pampa.pampasounds.ui.settings.SettingsScreen
import dev.pampa.pampasounds.ui.theme.PampaSoundsTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * End-to-end Robolectric Compose UI matrix covering Light / Dark / AMOLED distinct palettes,
 * destination-specific assertions on all 4 tabs, 200% font scale, real mirrored RTL geometry,
 * reduced motion policy, Italian + English locales, localized third-party licenses, synced
 * summary timeline notice, saved-instance state restoration, and MainActivity recreation.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "it-w360dp-h800dp-xhdpi")
class PampaSoundsUiMatrixTest {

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

  /** Walks all 4 tabs and verifies destination-specific content (not merely the tapped tab label). */
  private fun verifyFourTabsWithDestinationContent(app: PampaSoundsApp, expectEmptyHistory: Boolean = true) {
    compose.waitForIdle()
    // 1. Live tab destination content: Start button and A/Z weighting tabs.
    compose.onAllNodesWithText(app.getString(R.string.action_start_measuring)).onFirst().assertIsDisplayed()
    compose.onAllNodesWithText("dB(A)").onFirst().assertIsDisplayed()

    // 2. Spectrum tab destination content: idle spectrum header & empty-state prompt.
    compose.onAllNodesWithText(app.getString(R.string.tab_spectrum)).onFirst().performClick()
    compose.waitForIdle()
    compose.onAllNodesWithText(app.getString(R.string.spectrum_empty_idle_title)).onFirst().assertIsDisplayed()
    compose.onAllNodesWithText(app.getString(R.string.spectrum_subtitle_idle)).onFirst().assertIsDisplayed()

    // 3. History tab destination content: empty state or seeded session list.
    compose.onAllNodesWithText(app.getString(R.string.tab_history)).onFirst().performClick()
    compose.waitForIdle()
    if (expectEmptyHistory) {
      compose.onAllNodesWithText(app.getString(R.string.history_empty_title)).onFirst().assertIsDisplayed()
    }

    // 4. Settings tab destination content: Calibration section header.
    compose.onAllNodesWithText(app.getString(R.string.tab_settings)).onFirst().performClick()
    compose.waitForIdle()
    compose.onAllNodesWithText(app.getString(R.string.settings_section_calibration), ignoreCase = true)
      .onFirst()
      .assertIsDisplayed()
  }

  @Test
  fun lightThemeHasBrightSurfaceAndWalksAllFourTabs() {
    val app = app()
    var bg: Color? = null
    compose.setContent {
      PampaSoundsTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT)) {
        bg = MaterialTheme.colorScheme.background
        AppRoot(container = app.container, launchedDirectly = true)
      }
    }
    verifyFourTabsWithDestinationContent(app)
    assertTrue("Light theme background must have high luminance (got ${bg?.luminance()})", (bg?.luminance() ?: 0f) > 0.5f)
  }

  @Test
  fun darkThemeHasNonBlackDarkSurfaceAndWalksAllFourTabs() {
    val app = app()
    var bg: Color? = null
    compose.setContent {
      PampaSoundsTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, amoledEnabled = false)) {
        bg = MaterialTheme.colorScheme.background
        AppRoot(container = app.container, launchedDirectly = true)
      }
    }
    verifyFourTabsWithDestinationContent(app)
    assertNotEquals("Standard Dark theme must not collapse to pure black", Color.Black, bg)
    assertTrue("Dark theme background must be dark (got ${bg?.luminance()})", (bg?.luminance() ?: 1f) < 0.25f)
  }

  @Test
  fun amoledThemeUsesPureBlackSurfaceAndWalksAllFourTabs() {
    val app = app()
    var bg: Color? = null
    compose.setContent {
      PampaSoundsTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, amoledEnabled = true)) {
        bg = MaterialTheme.colorScheme.background
        AppRoot(container = app.container, launchedDirectly = true)
      }
    }
    verifyFourTabsWithDestinationContent(app)
    assertEquals("AMOLED theme must use pure black background", Color.Black, bg)
  }

  @Test
  fun fontScale200PercentRendersSessionDetailAndSyncedSummaryNotice() {
    val app = app()
    val sessionId = seedSession(app, durationSeconds = 3600.0, sampleCount = 15)

    compose.setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
        PampaSoundsTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT)) {
          SessionScreen(
            container = app.container,
            sessionId = sessionId,
            onBack = {},
          )
        }
      }
    }
    compose.waitForIdle()

    compose.waitUntil(timeoutMillis = 5_000L) {
      compose.onAllNodesWithText("Sala Prove Acustica", substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    compose.onAllNodesWithText("Sala Prove Acustica", substring = true).onFirst().assertIsDisplayed()
    val summaryNotice = app.getString(R.string.session_synced_summary_notice)
    compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText(summaryNotice, substring = true))
    compose.onAllNodesWithText(summaryNotice, substring = true).onFirst().assertIsDisplayed()
  }

  @Test
  fun settingsAt200PercentShowsAccountWidgetShowcaseQuickTileAndThirdPartyLicenses() {
    val app = app()
    compose.setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
        PampaSoundsTheme(settings = EngineSettings(themeMode = ThemeMode.DARK)) {
          SettingsScreen(container = app.container)
        }
      }
    }
    compose.waitForIdle()

    val list = compose.onAllNodes(hasScrollAction()).onFirst()
    list.performScrollToNode(hasText(app.getString(R.string.settings_section_account), ignoreCase = true))
    compose.onAllNodesWithText(app.getString(R.string.settings_section_account), ignoreCase = true).onFirst().assertIsDisplayed()

    list.performScrollToNode(hasText(app.getString(R.string.settings_section_widget), ignoreCase = true))
    compose.onAllNodesWithText(app.getString(R.string.settings_section_widget), ignoreCase = true).onFirst().assertIsDisplayed()

    list.performScrollToNode(hasText(app.getString(R.string.settings_section_quick_tile), ignoreCase = true))
    compose.onAllNodesWithText(app.getString(R.string.settings_section_quick_tile), ignoreCase = true).onFirst().assertIsDisplayed()

    list.performScrollToNode(hasText("Bouncy Castle", substring = true))
    compose.onAllNodesWithText("Bouncy Castle", substring = true).onFirst().assertIsDisplayed()

    list.performScrollToNode(hasText("AndroidX Jetpack", substring = true))
    compose.onAllNodesWithText("AndroidX Jetpack", substring = true).onFirst().assertIsDisplayed()

    list.performScrollToNode(hasText("Protocol Buffers", substring = true))
    compose.onAllNodesWithText("Protocol Buffers", substring = true).onFirst().assertIsDisplayed()
  }

  /** Says what Pampa Store would answer about the account, and puts the real listener back at the end. */
  private fun withStoreAnswer(app: PampaSoundsApp, block: (answer: (Boolean) -> Unit) -> Unit) {
    val client = PampaAccount.client(app)
    val listener = client.javaClass.getDeclaredField("onAccountVisible").apply { isAccessible = true }
    val show = PampaAccount::class.java.getDeclaredMethod("showAccount", Boolean::class.javaPrimitiveType)
      .apply { isAccessible = true }
    val original = listener.get(client)
    listener.set(client, null)
    try {
      block { open ->
        show.invoke(PampaAccount, open)
        compose.waitForIdle()
      }
    } finally {
      listener.set(client, original)
      show.invoke(PampaAccount, client.accountVisible.value)
    }
  }

  @Test
  fun closedAccountLeavesNoInviteInLiveAndSettings() {
    val app = app()
    val section = app.getString(R.string.settings_section_account)
    val button = app.getString(R.string.account_menu_cd)
    fun titles() = compose.onAllNodesWithText(section, ignoreCase = true).fetchSemanticsNodes().size
    fun buttons() = compose.onAllNodesWithContentDescription(button).fetchSemanticsNodes().size
    withStoreAnswer(app) { answer ->
      compose.setContent {
        PampaSoundsTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT)) {
          AppRoot(container = app.container, launchedDirectly = true)
        }
      }
      answer(false)
      assertEquals("No account button in Live", 0, buttons())
      compose.onAllNodesWithText(app.getString(R.string.action_start_measuring)).onFirst().assertIsDisplayed()

      answer(true)
      assertTrue("The button comes back without a restart", buttons() > 0)

      compose.onAllNodesWithText(app.getString(R.string.tab_settings)).onFirst().performClick()
      compose.waitForIdle()
      assertTrue("Section title while the account is open", titles() > 0)
      answer(false)
      assertEquals("Neither title nor row while it is closed", 0, titles())
      compose.onAllNodesWithText(app.getString(R.string.settings_section_calibration), ignoreCase = true)
        .onFirst()
        .assertIsDisplayed()
    }
  }

  @Test
  fun rtlMirrorsHorizontalGeometryAndReducedMotionPolicyPropagates() {
    val app = app()
    var activeReducedMotion = false
    var activeDirection: LayoutDirection? = null

    compose.setContent {
      CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Rtl,
        LocalFluidMotionPolicy provides FluidMotionPolicy(durationScale = 0f),
      ) {
        PampaSoundsTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT)) {
          activeReducedMotion = LocalFluidMotionPolicy.current.reducedMotion
          activeDirection = LocalLayoutDirection.current
          AppRoot(container = app.container, launchedDirectly = true)
        }
      }
    }
    compose.waitForIdle()

    assertTrue("Reduced motion policy must propagate as true", activeReducedMotion)
    assertEquals(LayoutDirection.Rtl, activeDirection)

    // Verify actual RTL mirrored geometry on Live weighting tabs: dB(A) (start) must sit to the RIGHT of dB(Z) (end).
    val boundsA = compose.onAllNodesWithText("dB(A)").onFirst().getUnclippedBoundsInRoot()
    val boundsZ = compose.onAllNodesWithText("dB(Z)").onFirst().getUnclippedBoundsInRoot()
    assertTrue(
      "Expected dB(A) (${boundsA.left}) to sit right of dB(Z) (${boundsZ.left}) in RTL",
      boundsA.left > boundsZ.left,
    )

    verifyFourTabsWithDestinationContent(app)
  }

  @Test
  @Config(qualifiers = "en-w360dp-h800dp-xhdpi")
  fun englishLocaleRendersLocalizedTabsAndDestinationControls() {
    val app = app()
    assertEquals("Measure", app.getString(R.string.tab_live))
    assertEquals("Spectrum", app.getString(R.string.tab_spectrum))
    assertEquals("History", app.getString(R.string.tab_history))
    assertEquals("Settings", app.getString(R.string.tab_settings))

    compose.setContent {
      PampaSoundsTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT)) {
        AppRoot(container = app.container, launchedDirectly = true)
      }
    }
    verifyFourTabsWithDestinationContent(app)
  }

  @Test
  fun stateRestorationPreservesSelectedTabAndMainActivitySurvivesRecreation() {
    val app = app()
    val restorationTester = StateRestorationTester(compose)
    restorationTester.setContent {
      PampaSoundsTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT)) {
        AppRoot(container = app.container, launchedDirectly = true)
      }
    }
    compose.waitForIdle()

    // Switch to Settings, emulate full Android saved-instance state restoration, and verify Settings remains active!
    compose.onAllNodesWithText(app.getString(R.string.tab_settings)).onFirst().performClick()
    compose.waitForIdle()
    compose.onAllNodesWithText(app.getString(R.string.settings_section_calibration), ignoreCase = true)
      .onFirst()
      .assertIsDisplayed()

    restorationTester.emulateSavedInstanceStateRestore()
    compose.waitForIdle()
    compose.onAllNodesWithText(app.getString(R.string.settings_section_calibration), ignoreCase = true)
      .onFirst()
      .assertIsDisplayed()

    // Also verify real MainActivity lifecycle recreation reaches RESUMED cleanly.
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      scenario.onActivity { activity -> assertTrue(!activity.isFinishing) }
      scenario.recreate()
      scenario.onActivity { activity ->
        assertEquals(Lifecycle.State.RESUMED, activity.lifecycle.currentState)
      }
    }
  }
}
