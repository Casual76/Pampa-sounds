package dev.pampa.pampasounds.ui.live

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidButtonSize
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidRowValue
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSegmentedControl
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.fluidPermissionSource
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Mic
import dev.antigravity.fluidengine.ui.fluid.icons.Stop
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidMetricTile
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.antigravity.fluidengine.ui.theme.LocalFluidRouteFront
import dev.pampa.pampasounds.AppContainer
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.audio.CaptureFailure
import dev.pampa.pampasounds.audio.MeterEngine
import dev.pampa.pampasounds.audio.MeterState
import dev.pampa.pampasounds.audio.MeterStatus
import dev.pampa.pampasounds.dsp.DoseCriterion
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.NoiseDose
import dev.pampa.pampasounds.dsp.TICKS_PER_SECOND
import dev.pampa.pampasounds.dsp.TimeWeighting
import dev.pampa.pampasounds.dsp.dbfsToSpl
import dev.pampa.pampasounds.settings.MeterPreferences
import dev.pampa.pampasounds.ui.MeterController
import dev.pampa.pampasounds.ui.MicPermissionProblem
import dev.pampa.pampasounds.ui.SoundsTab
import dev.pampa.pampasounds.ui.charts.LevelGauge
import dev.pampa.pampasounds.ui.charts.LevelLineChart
import dev.pampa.pampasounds.ui.charts.TimeLabel
import dev.pampa.pampasounds.ui.format.ReferenceLevels
import dev.pampa.pampasounds.ui.format.formatDb
import dev.pampa.pampasounds.ui.format.formatDuration
import dev.pampa.pampasounds.ui.format.formatPercent
import dev.pampa.pampasounds.ui.format.labelRes
import dev.pampa.pampasounds.ui.format.referenceFor
import dev.pampa.pampasounds.ui.format.shortLabel
import dev.pampa.pampasounds.ui.format.unitLabel
import dev.pampa.pampasounds.ui.theme.LevelPalette
import dev.pampa.pampasounds.ui.theme.rememberLevelPalette
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Calm 1 Hz slice of [MeterState] so [LiveScreen] root does not recompose 8 times per second. */
@Immutable
private data class LiveChromeState(
  val status: MeterStatus = MeterStatus.Idle,
  val failure: CaptureFailure? = null,
  val traceSeconds: Int = 0,
  val doseNiosh: Double = 0.0,
  val doseOsha: Double = 0.0,
  val silenced: Boolean = false,
  val digitalSilence: Boolean = false,
  val hasSummary: Boolean = false,
) {
  val isMeasuring: Boolean get() = status == MeterStatus.Measuring
}

/**
 * Primary sound level meter tab: live reading, statistics, 30-second trace, NIOSH/OSHA dose,
 * percentiles and reference levels.
 */
@Composable
fun LiveScreen(
  container: AppContainer,
  meter: MeterController,
  onOpenTab: (SoundsTab) -> Unit,
) {
  val engine = container.meterEngine
  val isFront by LocalFluidRouteFront.current
  val chrome by remember(engine) {
    engine.state.map {
      LiveChromeState(
        status = it.status,
        failure = it.failure,
        traceSeconds = it.traceSeconds,
        doseNiosh = it.doseNiosh,
        doseOsha = it.doseOsha,
        silenced = it.silenced,
        digitalSilence = it.digitalSilence,
        hasSummary = it.summary != null,
      )
    }.distinctUntilChanged()
  }.collectAsStateWithLifecycle(initialValue = LiveChromeState())
  val prefs by container.meterSettings.preferences.collectAsStateWithLifecycle(initialValue = MeterPreferences())
  val scope = rememberCoroutineScope()
  val palette = rememberLevelPalette()

  val timeLabel = stringResource(prefs.timeWeighting.labelRes())

  FluidScreen(
    title = stringResource(R.string.live_title),
    subtitle = subtitleFor(chrome),
    ambient = remember { FluidAmbient(tone = FluidHeroTone.Primary) },
  ) {
    item(key = "gauge") {
      LiveGaugeCard(
        stateFlow = engine.state,
        isFront = isFront,
        prefs = prefs,
        palette = palette,
        onWeightingChange = { scope.launch { container.meterSettings.setWeighting(it) } },
        onTimeWeightingChange = { scope.launch { container.meterSettings.setTimeWeighting(it) } },
      )
    }

    item(key = "control") {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (chrome.isMeasuring) {
          FluidButton(
            text = stringResource(R.string.action_stop_and_save),
            onClick = meter.stop,
            style = FluidButtonStyle.Destructive,
            size = FluidButtonSize.Large,
            fillWidth = true,
            haptic = null,
            leading = { Icon(FluidIcons.Filled.Stop, contentDescription = null) },
          )
        } else {
          val sourceModifier = if (isFront) {
            Modifier.fluidPermissionSource(
              meter.micPermission,
              shape = FluidButtonDefaults.shape(FluidButtonSize.Large),
            )
          } else {
            Modifier
          }
          FluidButton(
            text = stringResource(
              if (chrome.status == MeterStatus.Idle) R.string.action_start_measuring else R.string.action_new_measurement,
            ),
            onClick = meter.start,
            size = FluidButtonSize.Large,
            fillWidth = true,
            modifier = sourceModifier,
            haptic = null,
            leading = { Icon(FluidIcons.Mic, contentDescription = null) },
          )
        }
        Text(
          text = stringResource(
            if (chrome.isMeasuring) R.string.live_control_caption_measuring else R.string.live_control_caption_idle,
          ),
          modifier = Modifier.fillMaxWidth(),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center,
        )
      }
    }

    noticeItem(chrome, meter)

    item(key = "stats-header") {
      FluidSectionHeader(
        title = stringResource(R.string.live_section_stats),
        detail = if (!chrome.hasSummary) null else stringResource(R.string.live_section_stats_detail, prefs.weighting.shortLabel(), timeLabel),
      )
    }
    item(key = "stats") {
      LiveStatsSection(engine = engine, isFront = isFront, prefs = prefs, palette = palette)
    }

    item(key = "recent-header") {
      FluidSectionHeader(title = stringResource(R.string.live_section_recent), detail = timeLabel)
    }
    item(key = "recent") {
      LiveRecentCard(
        engine = engine,
        isFront = isFront,
        prefs = prefs,
        palette = palette,
        onOpenHistory = { onOpenTab(SoundsTab.History) },
      )
    }

    item(key = "exposure-header") {
      FluidSectionHeader(
        title = stringResource(R.string.live_section_exposure),
        detail = stringResource(R.string.live_section_exposure_detail),
      )
    }
    item(key = "exposure") { ExposureGroup(chrome) }

    item(key = "percentiles-header") {
      FluidSectionHeader(
        title = stringResource(R.string.live_section_percentiles),
        detail = stringResource(R.string.live_section_percentiles_detail, prefs.weighting.shortLabel()),
      )
    }
    item(key = "percentiles") {
      LivePercentilesSection(engine = engine, isFront = isFront, weighting = prefs.weighting)
    }

    item(key = "reference-header") {
      FluidSectionHeader(
        title = stringResource(R.string.live_section_reference),
        detail = stringResource(R.string.live_section_reference_detail),
      )
    }
    item(key = "reference") {
      LiveReferenceSection(engine = engine, isFront = isFront, prefs = prefs)
    }
    item(key = "footnote") {
      FluidSectionFootnote(stringResource(R.string.live_footnote))
    }
  }
}

@Composable
private fun LiveGaugeCard(
  stateFlow: StateFlow<MeterState>,
  isFront: Boolean,
  prefs: MeterPreferences,
  palette: LevelPalette,
  onWeightingChange: (FrequencyWeighting) -> Unit,
  onTimeWeightingChange: (TimeWeighting) -> Unit,
) {
  val state = if (isFront) stateFlow.collectAsStateWithLifecycle().value else stateFlow.value
  val w = prefs.weighting.ordinal
  val t = prefs.timeWeighting.ordinal
  val offset = state.offsetDb
  val now = state.tick?.let {
    dbfsToSpl(if (prefs.timeWeighting == TimeWeighting.Fast) it.fastDb[w] else it.slowDb[w], offset)
  } ?: Double.NaN
  val max = state.summary?.maxDb?.get(w)?.get(t)?.let { dbfsToSpl(it, offset) } ?: Double.NaN
  val caption = when {
    !now.isNaN() -> stringResource(referenceFor(now).labelRes)
    state.isMeasuring -> stringResource(R.string.live_gauge_no_signal)
    else -> stringResource(R.string.live_gauge_tap_start)
  }

  FluidCard(glass = true) {
    LevelGauge(
      levelDb = now,
      maxDb = max,
      unit = prefs.weighting.unitLabel(),
      caption = caption,
      palette = palette,
    )
    FluidSegmentedControl(
      options = FrequencyWeighting.entries,
      selected = prefs.weighting,
      onSelect = onWeightingChange,
      modifier = Modifier.fillMaxWidth(),
      label = { it.unitLabel() },
    )
    val fastLabel = stringResource(R.string.label_fast)
    val slowLabel = stringResource(R.string.label_slow)
    FluidSegmentedControl(
      options = TimeWeighting.entries,
      selected = prefs.timeWeighting,
      onSelect = onTimeWeightingChange,
      modifier = Modifier.fillMaxWidth(),
      label = { if (it == TimeWeighting.Fast) fastLabel else slowLabel },
    )
  }
}

@Composable
private fun LiveStatsSection(
  engine: MeterEngine,
  isFront: Boolean,
  prefs: MeterPreferences,
  palette: LevelPalette,
) {
  val state = if (isFront) engine.state.collectAsStateWithLifecycle().value else engine.state.value
  val w = prefs.weighting.ordinal
  val t = prefs.timeWeighting.ordinal
  val offset = state.offsetDb
  val summary = state.summary
  val leq = summary?.leqDb?.get(w)?.let { dbfsToSpl(it, offset) } ?: Double.NaN
  val max = summary?.maxDb?.get(w)?.get(t)?.let { dbfsToSpl(it, offset) } ?: Double.NaN
  val min = summary?.minDb?.get(w)?.get(t)?.let { dbfsToSpl(it, offset) } ?: Double.NaN
  val peak = summary?.peakDb?.let { dbfsToSpl(it, offset) } ?: Double.NaN
  val timeLabel = stringResource(prefs.timeWeighting.labelRes())
  val locale = fluidFormatLocale()

  Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      FluidMetricTile(
        label = stringResource(R.string.live_stat_leq),
        value = formatDb(leq, locale = locale),
        detail = stringResource(R.string.live_stat_leq_detail),
        modifier = Modifier.weight(1f),
        tone = tileTone(palette, leq),
        glass = true,
      )
      FluidMetricTile(
        label = stringResource(R.string.live_stat_max),
        value = formatDb(max, locale = locale),
        detail = timeLabel,
        modifier = Modifier.weight(1f),
        tone = tileTone(palette, max),
        glass = true,
      )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      FluidMetricTile(
        label = stringResource(R.string.live_stat_min),
        value = formatDb(min, locale = locale),
        detail = timeLabel,
        modifier = Modifier.weight(1f),
        glass = true,
      )
      FluidMetricTile(
        label = stringResource(R.string.live_stat_peak),
        value = formatDb(peak, locale = locale),
        detail = stringResource(R.string.live_stat_peak_detail),
        modifier = Modifier.weight(1f),
        glass = true,
      )
    }
  }
}

@Composable
private fun LiveRecentCard(
  engine: MeterEngine,
  isFront: Boolean,
  prefs: MeterPreferences,
  palette: LevelPalette,
  onOpenHistory: () -> Unit,
) {
  val state = if (isFront) engine.state.collectAsStateWithLifecycle().value else engine.state.value
  val w = prefs.weighting.ordinal
  val offset = state.offsetDb

  FluidCard(glass = true, onClick = onOpenHistory, animatePress = false) {
    val recent = state.recent
    if (recent.size < 2) {
      Text(
        text = stringResource(R.string.live_recent_empty),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    } else {
      val values = FloatArray(recent.size) { i ->
        val tick = recent[i]
        dbfsToSpl(if (prefs.timeWeighting == TimeWeighting.Fast) tick.fastDb[w] else tick.slowDb[w], offset).toFloat()
      }
      val seconds = recent.size / TICKS_PER_SECOND
      LevelLineChart(
        eq = values,
        palette = palette,
        height = 140.dp,
        timeLabels = listOf(
          TimeLabel(0f, stringResource(R.string.live_recent_seconds_ago, seconds)),
          TimeLabel(1f, stringResource(R.string.label_now)),
        ),
      )
    }
  }
}

@Composable
private fun LivePercentilesSection(
  engine: MeterEngine,
  isFront: Boolean,
  weighting: FrequencyWeighting,
) {
  val state = if (isFront) engine.state.collectAsStateWithLifecycle().value else engine.state.value
  val w = weighting.ordinal
  val offset = state.offsetDb
  val summary = state.summary

  FluidListGroup(glass = true) {
    StatRow("L10", stringResource(R.string.live_l10_detail), summary?.l10Db?.get(w)?.let { dbfsToSpl(it, offset) })
    FluidListDivider()
    StatRow("L50", stringResource(R.string.live_l50_detail), summary?.l50Db?.get(w)?.let { dbfsToSpl(it, offset) })
    FluidListDivider()
    StatRow("L90", stringResource(R.string.live_l90_detail), summary?.l90Db?.get(w)?.let { dbfsToSpl(it, offset) })
  }
}

@Composable
private fun LiveReferenceSection(
  engine: MeterEngine,
  isFront: Boolean,
  prefs: MeterPreferences,
) {
  val state = if (isFront) engine.state.collectAsStateWithLifecycle().value else engine.state.value
  val w = prefs.weighting.ordinal
  val now = if (prefs.weighting == FrequencyWeighting.A) {
    state.tick?.let {
      dbfsToSpl(if (prefs.timeWeighting == TimeWeighting.Fast) it.fastDb[w] else it.slowDb[w], state.offsetDb)
    } ?: Double.NaN
  } else {
    Double.NaN
  }
  val active = if (now.isNaN()) null else referenceFor(now)

  FluidListGroup(glass = true) {
    ReferenceLevels.forEachIndexed { index, reference ->
      if (index > 0) FluidListDivider()
      FluidListRow(
        title = stringResource(reference.labelRes),
        subtitle = stringResource(reference.exampleRes),
        selected = reference == active,
        badge = { FluidRowValue(stringResource(R.string.live_reference_db, reference.db)) },
      )
    }
  }
}

private fun LazyListScope.noticeItem(state: LiveChromeState, meter: MeterController) {
  val problem = meter.problem
  val hasNotice = problem != null || state.silenced || (state.isMeasuring && state.digitalSilence) || state.status == MeterStatus.Failed
  if (!hasNotice) return

  item(key = "notice") {
    val blocked = problem == MicPermissionProblem.Blocked
    val (title, body, tone) = when {
      problem == MicPermissionProblem.Blocked -> Triple(
        stringResource(R.string.live_notice_mic_blocked_title),
        stringResource(R.string.live_notice_mic_blocked_body),
        FluidTone.Danger,
      )
      problem == MicPermissionProblem.Denied -> Triple(
        stringResource(R.string.live_notice_mic_denied_title),
        stringResource(R.string.live_notice_mic_denied_body),
        FluidTone.Warning,
      )
      state.silenced -> Triple(
        stringResource(R.string.live_notice_mic_busy_title),
        stringResource(R.string.live_notice_mic_busy_body),
        FluidTone.Warning,
      )
      state.isMeasuring && state.digitalSilence -> Triple(
        stringResource(R.string.live_notice_digital_silence_title),
        stringResource(R.string.live_notice_digital_silence_body),
        FluidTone.Warning,
      )
      else -> Triple(
        stringResource(R.string.live_notice_failed_title),
        when (state.failure) {
          CaptureFailure.PermissionMissing -> stringResource(R.string.live_notice_failed_permission)
          CaptureFailure.Lost -> stringResource(R.string.live_notice_failed_lost)
          else -> stringResource(R.string.live_notice_failed_generic)
        },
        FluidTone.Danger,
      )
    }
    FluidInlineMessage(
      title = title,
      message = body,
      tone = tone,
      onClick = if (blocked) meter.openAppSettings else null,
      action = if (blocked) stringResource(R.string.action_open_settings) else null,
    )
  }
}

@Composable
private fun ExposureGroup(state: LiveChromeState) {
  val locale = fluidFormatLocale()
  val elapsed = state.traceSeconds.toDouble()
  val projected = NoiseDose.projected(state.doseNiosh, elapsed)
  val twa = NoiseDose.timeWeightedAverage(state.doseNiosh, DoseCriterion.Niosh)
  FluidListGroup(glass = true) {
    FluidListRow(
      title = stringResource(R.string.live_dose_niosh),
      subtitle = stringResource(R.string.live_dose_niosh_detail),
      badge = { FluidStatusBadge(label = formatPercent(state.doseNiosh, locale), tone = doseTone(state.doseNiosh)) },
    )
    FluidListDivider()
    FluidListRow(
      title = stringResource(R.string.live_dose_osha),
      subtitle = stringResource(R.string.live_dose_osha_detail),
      badge = { FluidStatusBadge(label = formatPercent(state.doseOsha, locale), tone = doseTone(state.doseOsha)) },
    )
    FluidListDivider()
    FluidListRow(
      title = stringResource(R.string.live_dose_projected),
      subtitle = when {
        elapsed < 60 -> stringResource(R.string.live_dose_projected_short)
        twa != null -> stringResource(R.string.live_dose_projected_detail_twa, formatDb(twa, locale = locale))
        else -> stringResource(R.string.live_dose_projected_detail)
      },
      badge = { FluidRowValue(if (elapsed < 60) "—" else formatPercent(projected, locale)) },
    )
  }
}

@Composable
private fun StatRow(title: String, subtitle: String, value: Double?) {
  val locale = fluidFormatLocale()
  FluidListRow(title = title, subtitle = subtitle, badge = { FluidRowValue(formatDb(value, locale = locale)) })
}

@Composable
private fun subtitleFor(state: LiveChromeState): String {
  val locale = fluidFormatLocale()
  return when (state.status) {
    MeterStatus.Measuring -> stringResource(R.string.live_subtitle_measuring, formatDuration(state.traceSeconds.toLong(), locale))
    MeterStatus.Stopped -> stringResource(R.string.live_subtitle_stopped)
    MeterStatus.Failed -> stringResource(R.string.live_subtitle_failed)
    MeterStatus.Idle -> stringResource(R.string.live_subtitle_idle)
  }
}

private fun tileTone(palette: LevelPalette, db: Double): FluidTone =
  if (db.isNaN()) FluidTone.Neutral else palette.toneFor(db)

private fun doseTone(percent: Double): FluidTone = when {
  percent >= 100 -> FluidTone.Danger
  percent >= 50 -> FluidTone.Warning
  percent > 0 -> FluidTone.Info
  else -> FluidTone.Neutral
}
