package dev.pampa.pampasounds.ui.live

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.ui.PampaAccountAvatar
import dev.antigravity.fluidengine.account.ui.rememberPampaAccountMenuAction
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidButtonSize
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidColumnSection
import dev.antigravity.fluidengine.ui.fluid.FluidColumnsDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidGauge
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeThreshold
import dev.antigravity.fluidengine.ui.fluid.FluidGlassBadge
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroup
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroupItem
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroupSeparator
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSize
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabs
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabsSize
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidRowValue
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.fluidColumns
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.fluidPermissionSource
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.GraphicEq
import dev.antigravity.fluidengine.ui.fluid.icons.Info
import dev.antigravity.fluidengine.ui.fluid.icons.Mic
import dev.antigravity.fluidengine.ui.fluid.icons.Settings
import dev.antigravity.fluidengine.ui.fluid.icons.Stop
import dev.antigravity.fluidengine.ui.fluid.icons.Tune
import dev.antigravity.fluidengine.ui.fluid.FluidMenuActions
import dev.antigravity.fluidengine.ui.fluid.FluidMenuOpensOn
import dev.antigravity.fluidengine.ui.fluid.rememberFluidScreenMetrics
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
import dev.pampa.pampasounds.ui.theme.CautionDb
import dev.pampa.pampasounds.ui.theme.DangerDb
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
 * Primary sound level meter tab: R35 `FluidGauge` with 70/85 dB thresholds, `FluidGlassTabs` for
 * A/C/Z and Fast/Slow, `FluidGlassButtonGroup` quick actions, adaptive 2-column tablet layout via
 * `fluidColumns`, statistics, 30-second trace, NIOSH/OSHA dose, percentiles and reference levels.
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
  val metrics = rememberFluidScreenMetrics()
  val columns = metrics.columns(maxColumns = 2)
  var showInfo by remember { mutableStateOf(false) }

  val timeLabel = stringResource(prefs.timeWeighting.labelRes())
  val context = LocalContext.current
  val appContext = remember(context) { context.applicationContext }
  val accountState by remember(appContext) { PampaAccount.state(appContext) }.collectAsStateWithLifecycle()
  val showAccount by remember(appContext) { PampaAccount.accountVisible(appContext) }.collectAsStateWithLifecycle()
  val accountMenuAction = rememberPampaAccountMenuAction()
  val accountMenuCd = stringResource(R.string.account_menu_cd)
  val settingsTabLabel = stringResource(R.string.tab_settings)

  FluidScreen(
    title = stringResource(R.string.live_title),
    subtitle = subtitleFor(chrome),
    contentMaxWidth = FluidColumnsDefaults.WideContentMaxWidth,
    metrics = metrics,
    ambient = remember { FluidAmbient(tone = FluidHeroTone.Primary) },
    toolbar = {
      // While the account is closed to the public the whole button goes: Settings has its own tab.
      if (showAccount) {
        item(
          id = "account",
          label = accountMenuCd,
          opensOn = FluidMenuOpensOn.Tap,
          menu = {
            FluidMenuActions {
              listOf(
                accountMenuAction(),
                FluidContextAction(
                  label = settingsTabLabel,
                  icon = FluidIcons.Settings,
                  startsSection = true,
                  onClick = { onOpenTab(SoundsTab.Settings) },
                ),
              )
            }
          },
        ) {
          PampaAccountAvatar(state = accountState)
        }
      }
    },
  ) {
    noticeItem(chrome, meter)

    fluidColumns(
      key = "live-dashboard",
      columns = columns,
      sections = listOf(
        FluidColumnSection(key = "hero") {
          Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            LiveGaugeCard(
              stateFlow = engine.state,
              isFront = isFront,
              prefs = prefs,
              palette = palette,
              onWeightingChange = { scope.launch { container.meterSettings.setWeighting(it) } },
              onTimeWeightingChange = { scope.launch { container.meterSettings.setTimeWeighting(it) } },
              onOpenSpectrum = { onOpenTab(SoundsTab.Spectrum) },
              onOpenCalibration = { onOpenTab(SoundsTab.Settings) },
              onShowInfo = { showInfo = true },
            )
            LiveControlBlock(chrome = chrome, meter = meter, isFront = isFront)
          }
        },
        FluidColumnSection(key = "stats") {
          Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FluidSectionHeader(
              title = stringResource(R.string.live_section_stats),
              detail = if (!chrome.hasSummary) null else stringResource(R.string.live_section_stats_detail, prefs.weighting.shortLabel(), timeLabel),
            )
            LiveStatsSection(engine = engine, isFront = isFront, prefs = prefs, palette = palette)
          }
        },
        FluidColumnSection(key = "recent") {
          Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FluidSectionHeader(title = stringResource(R.string.live_section_recent), detail = timeLabel)
            LiveRecentCard(
              engine = engine,
              isFront = isFront,
              prefs = prefs,
              palette = palette,
              onOpenHistory = { onOpenTab(SoundsTab.History) },
            )
          }
        },
        FluidColumnSection(key = "exposure") {
          Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FluidSectionHeader(
              title = stringResource(R.string.live_section_exposure),
              detail = stringResource(R.string.live_section_exposure_detail),
            )
            ExposureGroup(chrome, preferred = prefs.doseCriterion)
          }
        },
        FluidColumnSection(key = "percentiles") {
          Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FluidSectionHeader(
              title = stringResource(R.string.live_section_percentiles),
              detail = stringResource(R.string.live_section_percentiles_detail, prefs.weighting.shortLabel()),
            )
            LivePercentilesSection(engine = engine, isFront = isFront, weighting = prefs.weighting)
          }
        },
        FluidColumnSection(key = "reference") {
          Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FluidSectionHeader(
              title = stringResource(R.string.live_section_reference),
              detail = stringResource(R.string.live_section_reference_detail),
            )
            LiveReferenceSection(engine = engine, isFront = isFront, prefs = prefs)
          }
        },
      ),
    )

    item(key = "footnote") {
      FluidSectionFootnote(stringResource(R.string.live_footnote))
    }
  }

  if (showInfo) {
    FluidAlert(
      onDismissRequest = { showInfo = false },
      title = stringResource(R.string.live_info_title),
      message = stringResource(R.string.live_info_message),
      actions = listOf(
        FluidAlertAction(stringResource(R.string.action_done), onClick = { showInfo = false }, emphasis = FluidAlertAction.Emphasis.Preferred),
      ),
    )
  }
}

@Composable
private fun LiveControlBlock(
  chrome: LiveChromeState,
  meter: MeterController,
  isFront: Boolean,
) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LiveGaugeCard(
  stateFlow: StateFlow<MeterState>,
  isFront: Boolean,
  prefs: MeterPreferences,
  palette: LevelPalette,
  onWeightingChange: (FrequencyWeighting) -> Unit,
  onTimeWeightingChange: (TimeWeighting) -> Unit,
  onOpenSpectrum: () -> Unit,
  onOpenCalibration: () -> Unit,
  onShowInfo: () -> Unit,
) {
  val fastLabel = stringResource(R.string.label_fast)
  val slowLabel = stringResource(R.string.label_slow)

  FluidCard(glass = true) {
    Column(
      modifier = Modifier.fillMaxWidth(),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      // Isolated 8 Hz ticking scope: tabs and quick actions below never recompose on live ticks.
      LiveGaugeReadingSection(
        stateFlow = stateFlow,
        isFront = isFront,
        prefs = prefs,
        palette = palette,
      )

      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        FluidGlassTabs(
          options = FrequencyWeighting.entries,
          selected = prefs.weighting,
          onSelect = onWeightingChange,
          size = FluidGlassTabsSize.Compact,
          label = { it.unitLabel() },
        )

        FluidGlassTabs(
          options = TimeWeighting.entries,
          selected = prefs.timeWeighting,
          onSelect = onTimeWeightingChange,
          size = FluidGlassTabsSize.Compact,
          label = { if (it == TimeWeighting.Fast) fastLabel else slowLabel },
        )
      }

      FluidGlassButtonGroup(
        size = FluidGlassSize.Compact,
        label = stringResource(R.string.live_quick_actions_label),
      ) {
        FluidGlassButtonGroupItem(
          icon = FluidIcons.GraphicEq,
          contentDescription = stringResource(R.string.tab_spectrum),
          reveal = stringResource(R.string.tab_spectrum),
          onClick = onOpenSpectrum,
        )
        FluidGlassButtonGroupSeparator()
        FluidGlassButtonGroupItem(
          icon = FluidIcons.Tune,
          contentDescription = stringResource(R.string.action_calibrate),
          reveal = stringResource(R.string.action_calibrate),
          onClick = onOpenCalibration,
        )
        FluidGlassButtonGroupSeparator()
        FluidGlassButtonGroupItem(
          icon = FluidIcons.Info,
          contentDescription = stringResource(R.string.action_info),
          reveal = stringResource(R.string.action_info),
          onClick = onShowInfo,
        )
      }
    }
  }
}

@Composable
private fun LiveGaugeReadingSection(
  stateFlow: StateFlow<MeterState>,
  isFront: Boolean,
  prefs: MeterPreferences,
  palette: LevelPalette,
) {
  val locale = fluidFormatLocale()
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
  val cautionLabel = stringResource(R.string.live_gauge_threshold_caution)
  val dangerLabel = stringResource(R.string.live_gauge_threshold_danger)
  val thresholds = remember(palette, cautionLabel, dangerLabel) {
    listOf(
      FluidGaugeThreshold(CautionDb.toFloat(), label = cautionLabel, color = palette.caution),
      FluidGaugeThreshold(DangerDb.toFloat(), label = dangerLabel, color = palette.danger),
    )
  }
  // Stable formatter used for BOTH the live reading and the 70/85 threshold legend (never ignores its argument).
  val valueFormatter = remember(locale) {
    { v: Float -> if (!v.isFinite()) "—" else formatDb(v.toDouble(), locale = locale) }
  }
  // Use NEGATIVE_INFINITY when idle: ProgressBarRangeInfo coerces it cleanly to range.start (no NaN crash),
  // fluidGaugeReading maps non-finite to fraction 0f, and valueFormatter renders "—"; finite out-of-range
  // readings stay unclamped so FluidGauge keeps its honest "never lying" numeric readout.
  val rawGaugeValue = if (now.isFinite()) now.toFloat() else Float.NEGATIVE_INFINITY

  Column(
    modifier = Modifier.fillMaxWidth(),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (state.isMeasuring) {
        FluidGlassBadge(
          text = stringResource(R.string.badge_live),
          color = palette.colorFor(now),
        )
      } else {
        FluidGlassBadge(text = prefs.weighting.unitLabel())
      }
      if (!max.isNaN()) {
        FluidGlassBadge(
          text = stringResource(R.string.live_max_badge, formatDb(max, locale = locale)),
          color = palette.colorFor(max),
        )
      }
    }

    FluidGauge(
      value = { rawGaugeValue },
      range = 20f..120f,
      style = FluidGaugeStyle.Arc,
      label = stringResource(R.string.live_gauge_label, prefs.weighting.unitLabel()),
      valueText = valueFormatter,
      minLabel = "20",
      maxLabel = "120",
      thresholds = thresholds,
      color = palette.safe,
      size = 180.dp,
    )

    Text(
      text = caption,
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center,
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
private fun ExposureGroup(state: LiveChromeState, preferred: DoseCriterion) {
  val locale = fluidFormatLocale()
  val elapsed = state.traceSeconds.toDouble()
  val primaryDose = if (preferred == DoseCriterion.Niosh) state.doseNiosh else state.doseOsha
  val projected = NoiseDose.projected(primaryDose, elapsed)
  val twa = NoiseDose.timeWeightedAverage(primaryDose, preferred)
  FluidListGroup(glass = true) {
    FluidListRow(
      title = stringResource(R.string.live_dose_niosh),
      subtitle = stringResource(R.string.live_dose_niosh_detail),
      selected = preferred == DoseCriterion.Niosh,
      badge = { FluidStatusBadge(label = formatPercent(state.doseNiosh, locale), tone = doseTone(state.doseNiosh)) },
    )
    FluidListDivider()
    FluidListRow(
      title = stringResource(R.string.live_dose_osha),
      subtitle = stringResource(R.string.live_dose_osha_detail),
      selected = preferred == DoseCriterion.Osha,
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
