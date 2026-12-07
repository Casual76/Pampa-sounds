package dev.pampa.pampasounds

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
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.fluidFirstFrame
import dev.antigravity.fluidengine.ui.glass.field.LocalFluidGlassMotionLight
import dev.pampa.pampasounds.ui.AppRoot
import dev.pampa.pampasounds.ui.theme.PampaSoundsTheme
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      window.isNavigationBarContrastEnforced = false
    }
    fluidFirstFrame()
    val container = container
    setContent {
      // Primo fotogramma pronto: lastKnown() legge l'ultima scelta senza bloccare DataStore;
      // se non esiste ancora (primo avvio dopo aggiornamento da 1.1.x) attende il primo valore reale.
      val initial = remember { lastSettings ?: container.engineSettings.lastKnown() }
      val settings by container.engineSettings.settings.collectAsStateWithLifecycle(initialValue = initial)
      val resolved = settings ?: return@setContent
      SideEffect { lastSettings = resolved }

      // Non raccogliamo `meterEngine.state` intero alla radice (8 Hz): il flag schermo acceso
      // cambia solo a start/stop o al cambio preferenza, evitando ricomposizioni a 8 Hz di tutta l'app.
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
          AppRoot(container)
        }
      }
    }
  }

  private companion object {
    // Per processo: una rotazione non deve rileggere il DataStore e lasciare un fotogramma vuoto.
    var lastSettings: EngineSettings? = null
  }
}
