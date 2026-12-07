package dev.pampa.pampasounds.audio

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.foundation.live.FluidLiveAction
import dev.antigravity.fluidengine.foundation.live.FluidLiveKind
import dev.antigravity.fluidengine.foundation.live.FluidLiveOutcome
import dev.antigravity.fluidengine.foundation.live.FluidLiveTime
import dev.antigravity.fluidengine.foundation.live.FluidLiveUpdate
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.pampa.pampasounds.PampaSoundsApp
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.TimeWeighting
import dev.pampa.pampasounds.tile.MeterTileService
import dev.pampa.pampasounds.ui.format.formatDb
import dev.pampa.pampasounds.ui.format.formatDuration
import dev.pampa.pampasounds.ui.format.unitLabel
import dev.pampa.pampasounds.dsp.dbfsToSpl
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Keeps the microphone open with the screen off using a `FOREGROUND_SERVICE_TYPE_MICROPHONE`
 * service backed by Fluid Engine 4.0 `engine-notify` Live Updates (promoted on Android 16 with
 * status bar decibel chip + chronometer, ongoing progress notification on Android 8–15).
 */
class MeterService : Service() {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var observer: Job? = null
  private var wakeLock: PowerManager.WakeLock? = null
  private var startedElapsedMillis: Long = 0L

  private val container get() = (application as PampaSoundsApp).container

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_STOP -> {
        container.meterEngine.stop()
        shutDown()
      }
      else -> {
        startedElapsedMillis = SystemClock.elapsedRealtime()
        if (!startInForeground()) {
          container.meterEngine.reportStartFailure()
          shutDown()
          return START_NOT_STICKY
        }
        val started = container.meterEngine.start()
        if (started.isFailure) {
          shutDown()
        } else {
          startedElapsedMillis = container.meterEngine.state.value.startedAtElapsedMillis
            .takeIf { it > 0L } ?: startedElapsedMillis
          acquireWakeLock()
          requestTileUpdate()
          observe()
        }
      }
    }
    // Never auto-restart if killed by the system: an unexpected microphone open is unacceptable.
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    container.meterEngine.stop()
    FluidNotify.get(this).liveUpdates.finish(LIVE_ACTIVITY_ID, FluidLiveOutcome.Silent)
    releaseWakeLock()
    requestTileUpdate()
    scope.cancel()
    super.onDestroy()
  }

  private fun observe() {
    observer?.cancel()
    val engine = container.meterEngine
    val live = FluidNotify.get(this).liveUpdates
    observer = scope.launch {
      combine(engine.state, container.meterSettings.preferences) { state, prefs -> state to prefs }
        .distinctUntilChanged { old, new ->
          old.first.status == new.first.status &&
            old.first.traceSeconds == new.first.traceSeconds &&
            old.second.weighting == new.second.weighting &&
            old.second.timeWeighting == new.second.timeWeighting &&
            old.first.offsetDb == new.first.offsetDb
        }
        .collect { (state, prefs) ->
          if (!state.isMeasuring) {
            shutDown()
            return@collect
          }
          live.publish(buildLiveUpdate(state, prefs.weighting, prefs.timeWeighting))
        }
    }
  }

  private fun startInForeground(): Boolean {
    val live = FluidNotify.get(this).liveUpdates
    val initial = buildLiveUpdate(null, FrequencyWeighting.A, TimeWeighting.Fast)
    return try {
      val notification = live.foreground(initial, NOTIFICATION_ID)
      ServiceCompat.startForeground(
        this,
        NOTIFICATION_ID,
        notification,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0,
      )
      true
    } catch (t: Throwable) {
      Log.e(TAG, "Unable to promote MeterService to foreground", t)
      live.finish(LIVE_ACTIVITY_ID, FluidLiveOutcome.Silent)
      false
    }
  }

  private fun shutDown() {
    observer?.cancel()
    releaseWakeLock()
    FluidNotify.get(this).liveUpdates.finish(LIVE_ACTIVITY_ID, FluidLiveOutcome.Silent)
    runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
    requestTileUpdate()
    stopSelf()
  }

  private fun buildLiveUpdate(
    state: MeterState?,
    weighting: FrequencyWeighting,
    timeWeighting: TimeWeighting,
  ): FluidLiveUpdate {
    val w = weighting.ordinal
    val fallbackChip = getString(R.string.badge_live).take(MAX_CHIP_LENGTH)
    val title: String
    val text: String
    val chip: String
    if (state?.tick == null) {
      title = getString(R.string.meter_notification_starting_title)
      text = getString(R.string.meter_notification_starting_text)
      chip = fallbackChip
    } else {
      val systemLocale = resources.configuration.locales.let { if (it.isEmpty) null else it[0] }
      val locale = FluidLanguage.of(this).formatLocale(systemLocale)
      val tick = state.tick
      val now = dbfsToSpl(if (timeWeighting == TimeWeighting.Fast) tick.fastDb[w] else tick.slowDb[w], state.offsetDb)
      val leq = state.summary?.leqDb?.get(w)?.let { dbfsToSpl(it, state.offsetDb) }
      title = "${formatDb(now, locale = locale)} ${weighting.unitLabel()}"
      text = buildString {
        if (leq != null && !leq.isNaN()) append("Leq ${formatDb(leq, locale = locale)} · ")
        append(formatDuration(state.traceSeconds.toLong(), locale = locale))
      }
      chip = formatLiveChip(now, fallbackChip)
    }

    val anchor = state?.startedAtElapsedMillis?.takeIf { it > 0L } ?: startedElapsedMillis
    return FluidLiveUpdate(
      id = LIVE_ACTIVITY_ID,
      kind = FluidLiveKind.Recording,
      title = title,
      text = text,
      time = if (anchor > 0L) FluidLiveTime.since(anchor) else null,
      chip = chip,
      actions = listOf(
        FluidLiveAction(
          label = getString(R.string.meter_notification_stop),
          onClick = {
            container.meterEngine.stop()
            shutDown()
          },
          destructive = true,
          key = "stop",
        ),
      ),
    )
  }

  private fun requestTileUpdate() {
    runCatching {
      TileService.requestListeningState(this, ComponentName(this, MeterTileService::class.java))
    }
  }

  private fun acquireWakeLock() {
    if (wakeLock?.isHeld == true) return
    val power = getSystemService(PowerManager::class.java)
    wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PampaSounds:measure").apply {
      setReferenceCounted(false)
      acquire(MAX_MEASURE_MILLIS)
    }
  }

  private fun releaseWakeLock() {
    wakeLock?.let { if (it.isHeld) it.release() }
    wakeLock = null
  }

  companion object {
    const val LIVE_ACTIVITY_ID = "meter"
    private const val TAG = "MeterService"
    private const val NOTIFICATION_ID = 1001
    private const val ACTION_STOP = "dev.pampa.pampasounds.action.STOP"
    private const val MAX_CHIP_LENGTH = 6
    private const val MAX_MEASURE_MILLIS = 24L * 60 * 60 * 1000

    /** Formats a status-bar chip guaranteed strictly < 7 chars (Android 16 Live Update guideline). */
    internal fun formatLiveChip(nowDb: Double, fallback: String = "LIVE"): String {
      if (!nowDb.isFinite()) return fallback.take(MAX_CHIP_LENGTH)
      val rounded = nowDb.roundToInt()
      val spaced = "$rounded dB"
      if (spaced.length <= MAX_CHIP_LENGTH) return spaced
      val tight = "${rounded}dB"
      if (tight.length <= MAX_CHIP_LENGTH) return tight
      return fallback.take(MAX_CHIP_LENGTH)
    }

    /** Starts the foreground measurement service; returns false if Android denies foreground start. */
    fun start(context: Context): Boolean = runCatching {
      ContextCompat.startForegroundService(context, Intent(context, MeterService::class.java))
      true
    }.getOrElse { err ->
      Log.e(TAG, "startForegroundService failed", err)
      false
    }

    fun stop(context: Context) {
      runCatching {
        context.startService(Intent(context, MeterService::class.java).setAction(ACTION_STOP))
      }
    }
  }
}
