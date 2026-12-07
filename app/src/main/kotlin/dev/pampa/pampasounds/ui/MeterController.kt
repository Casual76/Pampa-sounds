package dev.pampa.pampasounds.ui

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.foundation.FluidPermissionStatus
import dev.antigravity.fluidengine.ui.fluid.FluidPermission
import dev.antigravity.fluidengine.ui.fluid.FluidPermissionState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidPermission
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.pampa.pampasounds.AppContainer
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.audio.MeterService

/** What prevents measuring when microphone permission is not granted. */
enum class MicPermissionProblem {
  /** Denied once: can be requested again. */
  Denied,

  /** Denied permanently: system settings must re-enable it. */
  Blocked,
}

/** Starts and stops measurement using Fluid Engine 4.0's F8.11 permission flow (`rememberFluidPermission`). */
@Stable
class MeterController internal constructor(
  val start: () -> Unit,
  val stop: () -> Unit,
  val micPermission: FluidPermissionState,
  val openAppSettings: () -> Unit,
) {
  val problem: MicPermissionProblem?
    get() = when (micPermission.status) {
      FluidPermissionStatus.Denied -> MicPermissionProblem.Denied
      FluidPermissionStatus.DeniedForever -> MicPermissionProblem.Blocked
      FluidPermissionStatus.NeverAsked,
      FluidPermissionStatus.Granted,
      FluidPermissionStatus.Partial,
      -> null
    }
}

@Composable
fun rememberMeterController(container: AppContainer): MeterController {
  val context = LocalContext.current
  val haptics = rememberFluidHaptics()

  val notificationsPermission = rememberFluidPermission(
    permission = FluidPermission.Notifications,
    reason = stringResource(R.string.permission_notifications_reason),
    explain = false,
  )

  fun launchMeasurement() {
    haptics.play(FluidHapticEvent.ListenStart)
    if (!MeterService.start(context)) {
      container.meterEngine.reportStartFailure()
      return
    }
    // Notifications are optional: ask once on Android 13+ (tracked persistently in EngineFirstUseStore),
    // never blocking measurement or nagging after a decline.
    if (
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      notificationsPermission.isLoaded &&
      notificationsPermission.status == FluidPermissionStatus.NeverAsked
    ) {
      notificationsPermission.request()
    }
  }

  val micPermission = rememberFluidPermission(
    permission = FluidPermission.Microphone,
    reason = stringResource(R.string.permission_mic_reason),
    onResult = { status ->
      if (status == FluidPermissionStatus.Denied || status == FluidPermissionStatus.DeniedForever) {
        haptics.play(FluidHapticEvent.Warning)
      }
    },
    onGranted = ::launchMeasurement,
  )

  return remember(container, micPermission, haptics, context) {
    MeterController(
      start = { micPermission.request() },
      stop = {
        haptics.play(FluidHapticEvent.Stop)
        // Stop via foreground service; fall back to direct engine stop if service isn't running.
        runCatching { MeterService.stop(context) }.onFailure { container.meterEngine.stop() }
      },
      micPermission = micPermission,
      openAppSettings = { micPermission.openSettings() },
    )
  }
}
