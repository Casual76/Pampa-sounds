package dev.pampa.pampasounds.ui.session

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidBarAction
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidLoadingBlock
import dev.antigravity.fluidengine.ui.fluid.FluidMenuOpensOn
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidPromptAlert
import dev.antigravity.fluidengine.ui.fluid.FluidPromptValidation
import dev.antigravity.fluidengine.ui.fluid.FluidRowValue
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSegmentedControl
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.icons.Delete
import dev.antigravity.fluidengine.ui.fluid.icons.Edit
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.IosShare
import dev.antigravity.fluidengine.ui.fluid.icons.MoreHoriz
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidMetricTile
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampasounds.AppContainer
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.data.SampleEntity
import dev.pampa.pampasounds.data.SessionDetail
import dev.pampa.pampasounds.data.bands
import dev.pampa.pampasounds.data.levels
import dev.pampa.pampasounds.dsp.CaptureSource
import dev.pampa.pampasounds.dsp.DoseCriterion
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.NoiseDose
import dev.pampa.pampasounds.dsp.ThirdOctave
import dev.pampa.pampasounds.dsp.dbfsToSpl
import dev.pampa.pampasounds.ui.charts.BandChart
import dev.pampa.pampasounds.ui.charts.LevelLineChart
import dev.pampa.pampasounds.ui.charts.TimeLabel
import dev.pampa.pampasounds.ui.charts.spectrumTop
import dev.pampa.pampasounds.ui.common.DeleteSessionAlert
import dev.pampa.pampasounds.ui.format.formatClock
import dev.pampa.pampasounds.ui.format.formatDb
import dev.pampa.pampasounds.ui.format.formatDuration
import dev.pampa.pampasounds.ui.format.formatHourMinute
import dev.pampa.pampasounds.ui.format.formatPercent
import dev.pampa.pampasounds.ui.format.formatSampleRateKhz
import dev.pampa.pampasounds.ui.format.formatSessionStart
import dev.pampa.pampasounds.ui.format.labelRes
import dev.pampa.pampasounds.ui.format.unitLabel
import dev.pampa.pampasounds.ui.theme.LevelPalette
import dev.pampa.pampasounds.ui.theme.rememberLevelPalette
import kotlinx.coroutines.launch

/** Saved session detail: timeline chart, stats, NIOSH/OSHA exposure, average spectrum and export. */
@Composable
fun SessionScreen(
  container: AppContainer,
  sessionId: Long,
  onBack: () -> Unit,
) {
  val detail by remember(sessionId) { container.sessions.observeDetail(sessionId) }
    .collectAsStateWithLifecycle(initialValue = null)
  val samples by produceState<List<SampleEntity>?>(initialValue = null, sessionId) {
    value = container.sessions.samples(sessionId)
  }
  val palette = rememberLevelPalette()
  val locale = fluidFormatLocale()
  val context = LocalContext.current
  val notifications = LocalFluidNotificationHostState.current
  val scope = rememberCoroutineScope()
  var weighting by rememberSaveable { mutableStateOf(FrequencyWeighting.A) }
  var renaming by remember { mutableStateOf(false) }
  var confirmDelete by remember { mutableStateOf(false) }

  val current = detail
  val formattedStart = current?.session?.let { formatSessionStart(it.startedAt) }
  val title = current?.session?.name ?: formattedStart ?: stringResource(R.string.session_default_title)
  val exportSubject = stringResource(R.string.session_export_subject, title)
  val exportChooser = stringResource(R.string.session_export_chooser)
  val exportFailedTitle = stringResource(R.string.session_export_failed_title)
  val exportFailedUnknown = stringResource(R.string.session_export_failed_unknown)
  val exportCsvLabel = stringResource(R.string.action_export_csv)
  val renameLabel = stringResource(R.string.action_rename)
  val deleteLabel = stringResource(R.string.action_delete)
  val moreLabel = stringResource(R.string.action_more)

  fun export() {
    val session = current?.session ?: return
    scope.launch {
      runCatching { container.csvExporter.export(session) }
        .onSuccess { uri ->
          val send = Intent(Intent.ACTION_SEND)
            .setType("text/csv")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, exportSubject)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          context.startActivity(Intent.createChooser(send, exportChooser))
        }
        .onFailure {
          notifications?.show(
            FluidNotification(
              id = "export-failed",
              title = exportFailedTitle,
              message = it.message ?: exportFailedUnknown,
              tone = FluidNotificationTone.Error,
            ),
          )
        }
    }
  }

  FluidScreen(
    title = title,
    subtitle = current?.session?.let { "$formattedStart · ${formatDuration(it.durationSeconds.toLong(), locale)}" },
    onBack = onBack,
    ambient = remember { FluidAmbient(tone = FluidHeroTone.SecondaryToTertiary) },
    actions = {
      FluidBarAction(icon = FluidIcons.IosShare, contentDescription = exportCsvLabel, onClick = ::export, enabled = current != null)
      FluidBarAction(
        icon = FluidIcons.MoreHoriz,
        contentDescription = moreLabel,
        onClick = {},
        enabled = current != null,
        opensOn = FluidMenuOpensOn.Tap,
        actions = {
          listOf(
            FluidContextAction(renameLabel, FluidIcons.Edit) { renaming = true },
            FluidContextAction(exportCsvLabel, FluidIcons.IosShare) { export() },
            FluidContextAction(deleteLabel, FluidIcons.Delete, destructive = true) { confirmDelete = true },
          )
        },
      )
    },
  ) {
    if (current == null) {
      item(key = "loading") { FluidLoadingBlock() }
      return@FluidScreen
    }
    val offset = current.session.offsetDb

    item(key = "weighting") {
      FluidSegmentedControl(
        options = FrequencyWeighting.entries,
        selected = weighting,
        onSelect = { weighting = it },
        modifier = Modifier.fillMaxWidth(),
        label = { it.unitLabel() },
      )
    }

    item(key = "chart") {
      FluidCard(glass = true) {
        val rows = samples
        if (rows == null || rows.size < 2) {
          FluidLoadingBlock(minHeight = 180.dp)
        } else {
          SessionChart(rows, weighting, offset, current.session.startedAt, palette)
        }
      }
    }

    item(key = "tiles") { StatTiles(current, weighting, offset, palette) }

    item(key = "stats-header") {
      FluidSectionHeader(title = stringResource(R.string.session_section_levels), detail = weighting.unitLabel())
    }
    item(key = "stats") {
      val stats = current.stats[weighting]
      val slowDetail = stringResource(R.string.session_slow_detail)
      FluidListGroup(glass = true) {
        ValueRow("L10", stringResource(R.string.session_l10_detail), stats?.l10?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() })
        FluidListDivider()
        ValueRow("L50", stringResource(R.string.session_l50_detail), stats?.l50?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() })
        FluidListDivider()
        ValueRow("L90", stringResource(R.string.session_l90_detail), stats?.l90?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() })
        FluidListDivider()
        ValueRow(stringResource(R.string.session_max_slow), slowDetail, stats?.maxSlow?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() })
        FluidListDivider()
        ValueRow(stringResource(R.string.session_min_slow), slowDetail, stats?.minSlow?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() })
      }
    }

    item(key = "dose-header") {
      FluidSectionHeader(
        title = stringResource(R.string.session_section_exposure),
        detail = stringResource(R.string.session_section_exposure_detail),
      )
    }
    item(key = "dose") { DoseGroup(current) }

    current.session.bands()?.let { bands ->
      item(key = "bands-header") {
        FluidSectionHeader(
          title = stringResource(R.string.session_section_bands),
          detail = stringResource(R.string.session_section_bands_detail, weighting.unitLabel()),
        )
      }
      item(key = "bands") {
        FluidCard(glass = true) {
          val levels = FloatArray(ThirdOctave.COUNT) {
            (bands[it] + weighting.gainDb(ThirdOctave.centers[it]) + offset).toFloat()
          }
          BandChart(levels = levels, topDb = spectrumTop(levels.maxOrNull() ?: 60f))
        }
      }
    }

    item(key = "info-header") { FluidSectionHeader(title = stringResource(R.string.session_section_details)) }
    item(key = "info") {
      val session = current.session
      val micLabel = runCatching { stringResource(CaptureSource.valueOf(session.source).labelRes()) }
        .getOrDefault(session.source)
      FluidListGroup(glass = true) {
        ValueRow(
          stringResource(R.string.session_detail_start),
          formatSessionStart(session.startedAt),
          null,
          formatClock(session.startedAt, locale),
        )
        FluidListDivider()
        ValueRow(
          stringResource(R.string.session_detail_end),
          session.endedAt?.let { formatSessionStart(it) } ?: "—",
          null,
          session.endedAt?.let { formatClock(it, locale) } ?: "—",
        )
        FluidListDivider()
        ValueRow(
          stringResource(R.string.session_detail_mic),
          micLabel,
          null,
          formatSampleRateKhz(session.sampleRate, locale),
        )
        FluidListDivider()
        ValueRow(
          stringResource(R.string.session_detail_calibration),
          stringResource(R.string.session_detail_calibration_subtitle),
          null,
          "${formatDb(session.offsetDb, locale = locale)} dB",
        )
      }
    }
    item(key = "footnote") {
      FluidSectionFootnote(stringResource(R.string.session_footnote))
    }
  }

  if (renaming && current != null) {
    FluidPromptAlert(
      title = stringResource(R.string.session_rename_title),
      message = stringResource(R.string.session_rename_message),
      onDismissRequest = { renaming = false },
      onConfirm = { name ->
        renaming = false
        scope.launch { container.sessions.rename(sessionId, name) }
      },
      initialValue = current.session.name.orEmpty(),
      placeholder = formattedStart.orEmpty(),
      validate = { FluidPromptValidation.Valid },
    )
  }

  if (confirmDelete) {
    DeleteSessionAlert(
      message = stringResource(R.string.delete_session_message_generic),
      onDismiss = { confirmDelete = false },
      onConfirm = {
        confirmDelete = false
        onBack()
        container.appScope.launch { container.sessions.delete(sessionId) }
      },
    )
  }
}

@Composable
private fun SessionChart(
  rows: List<SampleEntity>,
  weighting: FrequencyWeighting,
  offset: Double,
  startedAt: Long,
  palette: LevelPalette,
) {
  val series = remember(rows, weighting, offset) {
    val eq = FloatArray(rows.size)
    val max = FloatArray(rows.size)
    val min = FloatArray(rows.size)
    rows.forEachIndexed { i, sample ->
      val (e, hi, lo) = sample.levels(weighting)
      eq[i] = dbfsToSpl(e, offset)
      max[i] = hi?.let { dbfsToSpl(it, offset) } ?: Float.NaN
      min[i] = lo?.let { dbfsToSpl(it, offset) } ?: Float.NaN
    }
    Triple(eq, max, min)
  }
  val last = rows.last().second
  val locale = fluidFormatLocale()
  LevelLineChart(
    eq = series.first,
    max = series.second,
    min = series.third,
    palette = palette,
    height = 200.dp,
    timeLabels = listOf(
      TimeLabel(0f, formatHourMinute(startedAt, locale)),
      TimeLabel(0.5f, formatHourMinute(startedAt + last * 500L, locale)),
      TimeLabel(1f, formatHourMinute(startedAt + last * 1000L, locale)),
    ),
  )
}

@Composable
private fun StatTiles(detail: SessionDetail, weighting: FrequencyWeighting, offset: Double, palette: LevelPalette) {
  val locale = fluidFormatLocale()
  val stats = detail.stats[weighting]
  val leq = stats?.leq?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() }
  val max = stats?.maxFast?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() }
  val min = stats?.minFast?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() }
  val peak = detail.session.peakDbfs?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() }
  val fastLabel = stringResource(R.string.label_fast)
  Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      FluidMetricTile(
        label = stringResource(R.string.live_stat_leq),
        value = formatDb(leq, locale = locale),
        detail = weighting.unitLabel(),
        modifier = Modifier.weight(1f),
        tone = leq?.let { palette.toneFor(it) } ?: FluidTone.Neutral,
        glass = true,
      )
      FluidMetricTile(
        label = stringResource(R.string.live_stat_max),
        value = formatDb(max, locale = locale),
        detail = fastLabel,
        modifier = Modifier.weight(1f),
        tone = max?.let { palette.toneFor(it) } ?: FluidTone.Neutral,
        glass = true,
      )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      FluidMetricTile(
        label = stringResource(R.string.live_stat_min),
        value = formatDb(min, locale = locale),
        detail = fastLabel,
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
private fun DoseGroup(detail: SessionDetail) {
  val locale = fluidFormatLocale()
  val niosh = detail.session.doseNiosh ?: 0.0
  val osha = detail.session.doseOsha ?: 0.0
  val duration = detail.session.durationSeconds
  FluidListGroup(glass = true) {
    FluidListRow(
      title = stringResource(R.string.live_dose_niosh),
      subtitle = stringResource(R.string.session_dose_niosh_detail),
      badge = { FluidStatusBadge(label = formatPercent(niosh, locale), tone = doseTone(niosh)) },
    )
    FluidListDivider()
    FluidListRow(
      title = stringResource(R.string.live_dose_osha),
      subtitle = stringResource(R.string.session_dose_osha_detail),
      badge = { FluidStatusBadge(label = formatPercent(osha, locale), tone = doseTone(osha)) },
    )
    FluidListDivider()
    FluidListRow(
      title = stringResource(R.string.session_twa_title),
      subtitle = stringResource(R.string.session_twa_detail),
      badge = { FluidRowValue(NoiseDose.timeWeightedAverage(niosh, DoseCriterion.Niosh)?.let { "${formatDb(it, locale = locale)} dB(A)" } ?: "—") },
    )
    FluidListDivider()
    FluidListRow(
      title = stringResource(R.string.session_projected_title),
      subtitle = stringResource(R.string.session_projected_detail),
      badge = { FluidRowValue(if (duration < 60) "—" else formatPercent(NoiseDose.projected(niosh, duration), locale)) },
    )
  }
}

@Composable
private fun ValueRow(title: String, subtitle: String, value: Double?, text: String? = null) {
  val locale = fluidFormatLocale()
  FluidListRow(title = title, subtitle = subtitle, badge = { FluidRowValue(text ?: formatDb(value, locale = locale)) })
}

private fun doseTone(percent: Double): FluidTone = when {
  percent >= 100 -> FluidTone.Danger
  percent >= 50 -> FluidTone.Warning
  percent > 0 -> FluidTone.Info
  else -> FluidTone.Neutral
}
