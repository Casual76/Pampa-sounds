package dev.pampa.pampasounds.tile

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.pampa.pampasounds.MainActivity
import dev.pampa.pampasounds.PampaSoundsApp
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.audio.MeterState
import dev.pampa.pampasounds.dsp.TimeWeighting
import dev.pampa.pampasounds.dsp.dbfsToSpl
import dev.pampa.pampasounds.settings.MeterPreferences
import dev.pampa.pampasounds.ui.format.formatDb
import dev.pampa.pampasounds.ui.format.unitLabel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Active Android Quick Settings Tile for Pampa Sounds:
 * - While listening (QS shade open), observes 1 Hz live level + preferred weighting so the subtitle stays fresh.
 * - While idle: opens [MainActivity] on the Live tab (Android 14+ forbids starting a microphone FGS from QS).
 * - While measuring: stops [MeterEngine] directly through a single idempotent in-process path (never calling
 *   `startService()` from background), which tears down [MeterService] cleanly.
 */
class MeterTileService : TileService() {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var listeningJob: Job? = null

  override fun onStartListening() {
    super.onStartListening()
    val app = applicationContext as? PampaSoundsApp ?: return
    val container = app.container
    listeningJob?.cancel()
    listeningJob = scope.launch {
      combine(
        container.meterEngine.state,
        container.meterSettings.preferences,
      ) { state, prefs -> state to prefs }
        .distinctUntilChanged { old, new ->
          old.first.isMeasuring == new.first.isMeasuring &&
            old.first.traceSeconds == new.first.traceSeconds &&
            old.second.weighting == new.second.weighting &&
            old.second.timeWeighting == new.second.timeWeighting &&
            old.first.offsetDb == new.first.offsetDb
        }
        .collect { (state, prefs) -> renderTile(state, prefs) }
    }
  }

  override fun onStopListening() {
    listeningJob?.cancel()
    listeningJob = null
    super.onStopListening()
  }

  override fun onDestroy() {
    scope.cancel()
    super.onDestroy()
  }

  override fun onClick() {
    super.onClick()
    val app = applicationContext as? PampaSoundsApp ?: return
    val engine = app.container.meterEngine
    if (engine.state.value.isMeasuring) {
      // Single idempotent stop path: MeterService observes isMeasuring == false and tears itself down safely.
      engine.stop()
      renderTile(engine.state.value, MeterPreferences())
    } else {
      val launchIntent = Intent(this, MainActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        putExtra(MainActivity.EXTRA_OPEN_LIVE, true)
      }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        val pending = PendingIntent.getActivity(
          this,
          TILE_REQUEST_CODE,
          launchIntent,
          PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        startActivityAndCollapse(pending)
      } else {
        @Suppress("DEPRECATION")
        startActivityAndCollapse(launchIntent)
      }
    }
  }

  private fun renderTile(state: MeterState, prefs: MeterPreferences) {
    val tile = qsTile ?: return
    tile.label = getString(R.string.tile_meter_label)
    if (state.isMeasuring) {
      tile.state = Tile.STATE_ACTIVE
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val systemLocale = resources.configuration.locales.let { if (it.isEmpty) null else it[0] }
        val locale = FluidLanguage.of(this).formatLocale(systemLocale)
        val w = prefs.weighting.ordinal
        val now = state.tick?.let { tick ->
          dbfsToSpl(
            if (prefs.timeWeighting == TimeWeighting.Fast) tick.fastDb[w] else tick.slowDb[w],
            state.offsetDb,
          )
        }
        tile.subtitle = if (now != null && now.isFinite()) {
          "${formatDb(now, locale = locale)} ${prefs.weighting.unitLabel()}"
        } else {
          getString(R.string.tile_meter_live_subtitle)
        }
      }
    } else {
      tile.state = Tile.STATE_INACTIVE
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        tile.subtitle = getString(R.string.tile_meter_idle_subtitle)
      }
    }
    tile.updateTile()
  }

  private companion object {
    const val TILE_REQUEST_CODE = 4201
  }
}
