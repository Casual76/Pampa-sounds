package dev.pampa.pampasounds.update

import dev.antigravity.fluidengine.foundation.AppUpdateInstallState
import dev.antigravity.fluidengine.foundation.AppUpdater
import dev.antigravity.fluidengine.foundation.AvailableAppUpdate
import dev.antigravity.fluidengine.foundation.UpdateChannel
import dev.antigravity.fluidengine.ui.fluid.FluidUpdateController
import dev.antigravity.fluidengine.ui.fluid.FluidUpdateUiState
import dev.antigravity.fluidengine.ui.fluid.release
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateCheckOutcomeTest {

  private val found = AvailableAppUpdate(
    version = "2.0.0",
    changelog = "Fluid Engine 4.0 R35.",
    releaseTag = "stable-pampa-sounds-v2.0.0",
    apkAsset = "pampa-sounds-2.0.0.apk",
    downloadUrl = "https://example.invalid/pampa-sounds-2.0.0.apk",
    sizeBytes = 3_200_000L,
  )

  private fun fakeUpdater(result: Result<AvailableAppUpdate?>) = object : AppUpdater {
    override suspend fun check(
      currentVersionName: String,
      channel: UpdateChannel,
      ignoredVersion: String,
    ): Result<AvailableAppUpdate?> = result

    override fun install(update: AvailableAppUpdate): Flow<AppUpdateInstallState> = emptyFlow()
  }

  @Test
  fun `nessuna versione piu' nuova porta a UpToDate`() = runTest(UnconfinedTestDispatcher()) {
    val controller = FluidUpdateController(fakeUpdater(Result.success(null)), backgroundScope, currentVersion = "1.1.2", now = { 1234L })
    controller.check()
    assertEquals(FluidUpdateUiState.UpToDate, controller.state)
    assertNull(controller.available)
    assertEquals(1234L, controller.lastCheckedAtMillis)
  }

  @Test
  fun `una versione trovata si offre con peso e note`() = runTest(UnconfinedTestDispatcher()) {
    val controller = FluidUpdateController(fakeUpdater(Result.success(found)), backgroundScope, currentVersion = "1.1.2")
    controller.check()
    assertSame(found, controller.available)
    val state = controller.state as FluidUpdateUiState.Available
    assertEquals("2.0.0", state.release.version)
    assertEquals(3_200_000L, state.release.sizeBytes)
    assertEquals("Fluid Engine 4.0 R35.", state.release.notes)
  }

  @Test
  fun `un controllo fallito mostra CheckFailed e azzera la versione disponibile`() = runTest(UnconfinedTestDispatcher()) {
    val controller = FluidUpdateController(fakeUpdater(Result.failure(java.io.IOException("offline"))), backgroundScope, currentVersion = "1.1.2")
    controller.check()
    val state = controller.state as FluidUpdateUiState.CheckFailed
    assertEquals("offline", state.message)
    assertNull(controller.available)
    assertNull(controller.state.release)
    assertTrue(controller.state !is FluidUpdateUiState.UpToDate)
  }
}
