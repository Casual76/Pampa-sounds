package dev.pampa.pampasounds

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.ui.fluid.FluidLaunchOrigin
import dev.antigravity.fluidengine.ui.fluid.fluidFirstFrame
import dev.antigravity.fluidengine.ui.glass.field.LocalFluidGlassMotionLight
import dev.pampa.pampasounds.ui.AppRoot
import dev.pampa.pampasounds.ui.theme.PampaSoundsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Pending navigation command delivered via Quick Settings Tile, Widget, or Share-In analysis. */
sealed interface LaunchCommand {
  data object OpenLive : LaunchCommand
  data class OpenSession(val sessionId: Long) : LaunchCommand
}

class MainActivity : ComponentActivity() {

  private var pendingCommand by mutableStateOf<LaunchCommand?>(null)
  private var launchedDirectly by mutableStateOf(false)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      window.isNavigationBarContrastEnforced = false
    }
    fluidFirstFrame()
    handleLaunchIntent(intent)
    val container = container
    setContent {
      // First-frame ready: lastKnown() reads the cached choice without blocking DataStore.
      val initial = remember { lastSettings ?: container.engineSettings.lastKnown() }
      val settings by container.engineSettings.settings.collectAsStateWithLifecycle(initialValue = initial)
      val resolved = settings ?: return@setContent
      SideEffect { lastSettings = resolved }

      // Never collect full 8 Hz meterEngine.state at root: only track boolean measuring flag.
      val keepOn by remember(container) {
        combine(
          container.meterEngine.state.map { it.isMeasuring }.distinctUntilChanged(),
          container.meterSettings.preferences.map { it.keepScreenOn }.distinctUntilChanged(),
        ) { measuring, pref -> measuring && pref }.distinctUntilChanged()
      }.collectAsStateWithLifecycle(initialValue = false)

      val glassMotionLight by remember(container) {
        container.meterSettings.preferences.map { it.glassMotionLight }.distinctUntilChanged()
      }.collectAsStateWithLifecycle(initialValue = false)

      LaunchedEffect(keepOn) {
        if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      }

      CompositionLocalProvider(LocalFluidGlassMotionLight provides glassMotionLight) {
        PampaSoundsTheme(settings = resolved) {
          AppRoot(
            container = container,
            launchCommand = pendingCommand,
            launchedDirectly = launchedDirectly,
            onConsumeLaunchCommand = { pendingCommand = null },
          )
        }
      }
    }
  }

  override fun onResume() {
    super.onResume()
    lifecycleScope.launch(Dispatchers.IO) {
      runCatching { PampaAccount.refresh(applicationContext) }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleLaunchIntent(intent)
  }

  private fun handleLaunchIntent(intent: Intent?) {
    if (intent == null) return
    val fromNotify = FluidNotify.get(this).handleIntent(intent)
    val sessionId = intent.getLongExtra(EXTRA_OPEN_SESSION_ID, -1L)
    val openLive = intent.getBooleanExtra(EXTRA_OPEN_LIVE, false)
    if (FluidLaunchOrigin.isDirect(intent) || fromNotify || sessionId > 0L || openLive) {
      launchedDirectly = true
    }
    when {
      sessionId > 0L -> {
        pendingCommand = LaunchCommand.OpenSession(sessionId)
        intent.removeExtra(EXTRA_OPEN_SESSION_ID)
      }
      openLive -> {
        pendingCommand = LaunchCommand.OpenLive
        intent.removeExtra(EXTRA_OPEN_LIVE)
      }
    }
  }

  companion object {
    const val EXTRA_OPEN_LIVE = "dev.pampa.pampasounds.extra.OPEN_LIVE"
    const val EXTRA_OPEN_SESSION_ID = "dev.pampa.pampasounds.extra.OPEN_SESSION_ID"

    // Process-scoped cache so configuration changes never flash a blank frame.
    private var lastSettings: EngineSettings? = null
  }
}
