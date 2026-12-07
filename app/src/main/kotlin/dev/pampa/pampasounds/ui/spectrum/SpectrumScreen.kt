package dev.pampa.pampasounds.ui.spectrum

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidRowValue
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSegmentedControl
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.fluidPermissionSource
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.LocalFluidRouteFront
import dev.pampa.pampasounds.AppContainer
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.dsp.DominantTone
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.Pitch
import dev.pampa.pampasounds.dsp.SpectrumFrame
import dev.pampa.pampasounds.dsp.ThirdOctave
import dev.pampa.pampasounds.settings.MeterPreferences
import dev.pampa.pampasounds.settings.SpectrumMode
import dev.pampa.pampasounds.ui.MeterController
import dev.pampa.pampasounds.ui.charts.BandChart
import dev.pampa.pampasounds.ui.charts.SpectrogramView
import dev.pampa.pampasounds.ui.charts.SpectrumChart
import dev.pampa.pampasounds.ui.charts.binWeights
import dev.pampa.pampasounds.ui.charts.spectrumTop
import dev.pampa.pampasounds.ui.format.formatDb
import dev.pampa.pampasounds.ui.format.formatFrequency
import dev.pampa.pampasounds.ui.format.formatSampleRateKhz
import dev.pampa.pampasounds.ui.format.label
import dev.pampa.pampasounds.ui.format.unitLabel
import dev.pampa.pampasounds.ui.theme.rememberLevelPalette
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.max

/** Peak-hold decay rate (dB/s): slow enough to read transient spikes. */
private const val PeakDecayDbPerSecond = 12f

/** Minimum interval between text readouts of dominant pitch to avoid 23 Hz recomposition of list rows. */
private const val DominantUiThrottleNanos = 250_000_000L

@Immutable
internal data class SpectrumMeta(
  val fftSize: Int,
  val sampleRate: Int,
  val binHz: Double,
)

@Immutable
private data class SpectrumChromeSlice(
  val isMeasuring: Boolean = false,
  val sessionId: Long? = null,
  val offsetDb: Double = 0.0,
)

/**
 * Reusable display buffers for live 23 Hz spectrum rendering.
 * Updated in place inside a lifecycle- and visibility-gated collector, and cleared whenever a new
 * measurement session starts so stale peaks and scale ceiling never bleed into the next session.
 */
@Stable
internal class SpectrumDisplayHolder(
  private val nanoClock: () -> Long = { System.nanoTime() },
) {
  var meta: SpectrumMeta? by mutableStateOf(null)
  var dominant: DominantTone? by mutableStateOf(null)
  var topDb: Float by mutableFloatStateOf(80f)
  var revision: Long by mutableLongStateOf(0L)

  var lineLevels: FloatArray? = null
  var bandLevels: FloatArray? = null
  var linePeak: FloatArray? = null
  var bandPeak: FloatArray? = null
  var latestMarkerHz: Double? = null

  private var activeSessionId: Long? = null
  private var cachedWeights: FloatArray? = null
  private var cachedWeightsKey: Triple<Int, Int, FrequencyWeighting>? = null
  private var cachedBandWeights: FloatArray? = null
  private var cachedBandWeighting: FrequencyWeighting? = null
  private var lastDominantNanos: Long = Long.MIN_VALUE

  /** Resets all session-scoped spectrum state whenever the active measurement session changes. */
  fun syncSession(sessionId: Long?) {
    if (sessionId == activeSessionId) return
    activeSessionId = sessionId
    resetSession()
  }

  fun resetSession() {
    meta = null
    dominant = null
    topDb = 80f
    lineLevels = null
    bandLevels = null
    linePeak = null
    bandPeak = null
    latestMarkerHz = null
    lastDominantNanos = Long.MIN_VALUE
    revision++
  }

  fun resetPeaks() {
    linePeak = null
    bandPeak = null
    topDb = 80f
    revision++
  }

  fun ingest(
    frame: SpectrumFrame,
    weighting: FrequencyWeighting,
    offsetDb: Float,
    mode: SpectrumMode,
    forceFacts: Boolean = false,
  ) {
    val nextMeta = SpectrumMeta(frame.fftSize, frame.sampleRate, frame.binHz)
    if (meta != nextMeta) meta = nextMeta

    val weightsKey = Triple(frame.fftSize, frame.sampleRate, weighting)
    val weights = if (cachedWeightsKey == weightsKey && cachedWeights != null) {
      cachedWeights!!
    } else {
      binWeights(weighting, frame.sampleRate, frame.fftSize).also {
        cachedWeights = it
        cachedWeightsKey = weightsKey
      }
    }
    val bandWeights = if (cachedBandWeighting == weighting && cachedBandWeights != null) {
      cachedBandWeights!!
    } else {
      FloatArray(ThirdOctave.COUNT) { weighting.gainDb(ThirdOctave.centers[it]).toFloat() }.also {
        cachedBandWeights = it
        cachedBandWeighting = weighting
      }
    }

    val lineBuf = lineLevels?.takeIf { it.size == frame.lineDb.size } ?: FloatArray(frame.lineDb.size).also { lineLevels = it }
    for (i in lineBuf.indices) {
      lineBuf[i] = frame.lineDb[i] + weights[i] + offsetDb
    }

    val bandBuf = bandLevels ?: FloatArray(ThirdOctave.COUNT).also { bandLevels = it }
    for (i in 0 until ThirdOctave.COUNT) {
      bandBuf[i] = frame.bandDb[i] + bandWeights[i] + offsetDb
    }

    val decay = PeakDecayDbPerSecond * (2048f / frame.sampleRate)
    linePeak = holdInPlace(linePeak, lineBuf, decay)
    bandPeak = holdInPlace(bandPeak, bandBuf, decay)

    val reference = if (mode == SpectrumMode.Bands) bandPeak else linePeak
    if (reference != null && reference.isNotEmpty()) {
      var peak = Float.NEGATIVE_INFINITY
      for (v in reference) if (v > peak) peak = v
      if (peak.isFinite()) topDb = spectrumTop(peak)
    }

    val nowNanos = nanoClock()
    if (forceFacts || lastDominantNanos == Long.MIN_VALUE || nowNanos - lastDominantNanos >= DominantUiThrottleNanos) {
      val peak = Pitch.dominant(frame.lineDb, frame.binHz)
      latestMarkerHz = peak?.frequencyHz
      dominant = peak
      lastDominantNanos = nowNanos
    }
    revision++
  }
}

/**
 * Live frequency spectrum tab: fine FFT curve or IEC 61260 1/3-octave bands, dominant pitch,
 * and 20-second waterfall spectrogram.
 */
@Composable
fun SpectrumScreen(container: AppContainer, meter: MeterController) {
  val engine = container.meterEngine
  val isFront by LocalFluidRouteFront.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val locale = fluidFormatLocale()
  val chrome by remember(engine) {
    engine.state.map {
      SpectrumChromeSlice(isMeasuring = it.isMeasuring, sessionId = it.sessionId, offsetDb = it.offsetDb)
    }.distinctUntilChanged()
  }.collectAsStateWithLifecycle(initialValue = SpectrumChromeSlice())
  val prefs by container.meterSettings.preferences.collectAsStateWithLifecycle(initialValue = MeterPreferences())
  val scope = rememberCoroutineScope()
  val palette = rememberLevelPalette()
  val weighting = prefs.weighting
  val offset = chrome.offsetDb.toFloat()

  val display = remember { SpectrumDisplayHolder() }

  // Clear stale peaks & scale ceiling whenever a new measurement session begins (even while hidden).
  LaunchedEffect(chrome.sessionId) {
    display.syncSession(chrome.sessionId)
  }

  // Reset peak-hold arrays whenever weighting or calibration offset changes.
  LaunchedEffect(weighting, offset) {
    display.resetPeaks()
    if (isFront) {
      engine.spectrum.value?.let { last ->
        display.ingest(last, weighting, offset, prefs.spectrumMode, forceFacts = true)
      }
    }
  }

  // Consume 23 Hz spectrum frames ONLY when this tab is visible AND the Activity lifecycle is STARTED.
  LaunchedEffect(isFront, lifecycleOwner, engine, chrome.sessionId, weighting, offset, prefs.spectrumMode) {
    if (!isFront) return@LaunchedEffect
    display.syncSession(chrome.sessionId)
    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      engine.spectrum.collect { frame ->
        if (frame == null) {
          display.resetSession()
        } else {
          display.ingest(frame, weighting, offset, prefs.spectrumMode)
        }
      }
    }
  }

  val meta = display.meta
  val dominant = display.dominant
  val dominantNote = remember(dominant) { dominant?.let { Pitch.note(it.frequencyHz) } }

  FluidScreen(
    title = stringResource(R.string.spectrum_title),
    subtitle = dominant?.let { stringResource(R.string.spectrum_subtitle_dominant, formatFrequency(it.frequencyHz, locale)) }
      ?: stringResource(R.string.spectrum_subtitle_idle),
    ambient = remember { FluidAmbient(tone = FluidHeroTone.PrimaryToSecondary) },
  ) {
    if (meta == null) {
      item(key = "empty") {
        FluidCard(glass = true) {
          FluidEmptyState(
            title = stringResource(if (chrome.isMeasuring) R.string.spectrum_empty_measuring_title else R.string.spectrum_empty_idle_title),
            detail = stringResource(if (chrome.isMeasuring) R.string.spectrum_empty_measuring_detail else R.string.spectrum_empty_idle_detail),
          )
          if (!chrome.isMeasuring) {
            val sourceModifier = if (isFront) Modifier.fluidPermissionSource(meter.micPermission) else Modifier
            FluidButton(
              text = stringResource(R.string.action_start_measuring),
              onClick = meter.start,
              fillWidth = true,
              modifier = sourceModifier,
              haptic = null,
            )
          }
        }
      }
      return@FluidScreen
    }

    item(key = "chart") {
      val linesLabel = stringResource(R.string.spectrum_mode_lines)
      val bandsLabel = stringResource(R.string.spectrum_mode_bands)
      FluidCard(glass = true) {
        FluidSegmentedControl(
          options = SpectrumMode.entries,
          selected = prefs.spectrumMode,
          onSelect = { scope.launch { container.meterSettings.setSpectrumMode(it) } },
          modifier = Modifier.fillMaxWidth(),
          label = { if (it == SpectrumMode.Lines) linesLabel else bandsLabel },
        )
        if (prefs.spectrumMode == SpectrumMode.Lines) {
          SpectrumChart(
            levels = { display.lineLevels },
            binHz = meta.binHz,
            topDb = { display.topDb },
            peakHold = { if (prefs.peakHold) display.linePeak else null },
            markerHz = { display.latestMarkerHz },
            revision = { display.revision },
          )
        } else {
          BandChart(
            levels = { display.bandLevels },
            topDb = { display.topDb },
            peakHold = { if (prefs.peakHold) display.bandPeak else null },
            revision = { display.revision },
          )
        }
        Text(
          text = stringResource(
            if (chrome.isMeasuring) R.string.spectrum_caption_live else R.string.spectrum_caption_last,
            weighting.unitLabel(),
          ),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    item(key = "facts") {
      FluidListGroup(glass = true) {
        FluidListRow(
          title = stringResource(R.string.spectrum_dominant_title),
          subtitle = stringResource(R.string.spectrum_dominant_subtitle),
          badge = { FluidRowValue(dominant?.let { formatFrequency(it.frequencyHz, locale) } ?: "—") },
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.spectrum_note_title),
          subtitle = stringResource(R.string.spectrum_note_subtitle),
          badge = { FluidRowValue(dominantNote?.label(locale) ?: "—") },
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.spectrum_peak_level_title),
          subtitle = stringResource(R.string.spectrum_peak_level_subtitle, weighting.unitLabel()),
          badge = {
            val level = dominant?.let { it.levelDb + weighting.gainDb(it.frequencyHz) + offset }
            FluidRowValue(formatDb(level, locale = locale))
          },
        )
        FluidListDivider()
        FluidToggleRow(
          title = stringResource(R.string.spectrum_peak_hold_title),
          subtitle = stringResource(R.string.spectrum_peak_hold_subtitle),
          checked = prefs.peakHold,
          onCheckedChange = { scope.launch { container.meterSettings.setPeakHold(it) } },
        )
      }
    }

    val history = engine.spectrogram
    if (history != null) {
      item(key = "spectrogram-header") {
        FluidSectionHeader(
          title = stringResource(R.string.spectrum_section_spectrogram),
          detail = stringResource(R.string.spectrum_section_spectrogram_detail),
        )
      }
      item(key = "spectrogram") {
        FluidCard(glass = true) {
          SpectrogramView(
            history = history,
            frameCount = { display.revision },
            weighting = weighting,
            offsetDb = chrome.offsetDb,
            topDb = { display.topDb },
            palette = palette,
          )
          Text(
            text = stringResource(R.string.spectrum_spectrogram_caption),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }
    item(key = "footnote") {
      FluidSectionFootnote(
        stringResource(
          R.string.spectrum_footnote,
          meta.fftSize,
          formatSampleRateKhz(meta.sampleRate, locale),
          formatFrequency(meta.binHz, locale),
        ),
      )
    }
  }
}

/** Updates peak hold in place to avoid allocating a 4097-float array 23 times per second. */
private fun holdInPlace(previous: FloatArray?, current: FloatArray, decay: Float): FloatArray {
  val target = if (previous != null && previous.size == current.size) {
    previous
  } else {
    return current.copyOf()
  }
  for (i in current.indices) {
    target[i] = max(current[i], target[i] - decay)
  }
  return target
}
