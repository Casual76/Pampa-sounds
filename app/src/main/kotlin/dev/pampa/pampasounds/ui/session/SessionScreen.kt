package dev.pampa.pampasounds.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.revisions.FluidVersionChoiceSheet
import dev.antigravity.fluidengine.sync.SyncResolution
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidAlertInitialFocus
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidConfirmationPreset
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidGlassBadge
import dev.antigravity.fluidengine.ui.fluid.FluidGlassIconButton
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSize
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabs
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabsSize
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidLoadingBlock
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidPromptAlert
import dev.antigravity.fluidengine.ui.fluid.FluidPromptValidation
import dev.antigravity.fluidengine.ui.fluid.FluidRowValue
import dev.antigravity.fluidengine.ui.fluid.FluidRulerDial
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.icons.Close
import dev.antigravity.fluidengine.ui.fluid.icons.Delete
import dev.antigravity.fluidengine.ui.fluid.icons.Description
import dev.antigravity.fluidengine.ui.fluid.icons.Edit
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.IosShare
import dev.antigravity.fluidengine.ui.fluid.icons.MoreHoriz
import dev.antigravity.fluidengine.ui.fluid.icons.Tune
import dev.antigravity.fluidengine.ui.fluid.output.FluidOutputTooLargeException
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareItem
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareSheet
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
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
import dev.pampa.pampasounds.data.SessionRepository
import dev.pampa.pampasounds.data.bands
import dev.pampa.pampasounds.data.hasCompleteLocalSamples
import dev.pampa.pampasounds.data.levels
import dev.pampa.pampasounds.dsp.Calibration
import dev.pampa.pampasounds.dsp.DoseCriterion
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.NoiseDose
import dev.pampa.pampasounds.dsp.ThirdOctave
import dev.pampa.pampasounds.dsp.dbfsToSpl
import dev.pampa.pampasounds.settings.MeterPreferences
import dev.pampa.pampasounds.sync.SessionSyncMapper
import dev.pampa.pampasounds.ui.LocalSoundsConfirmation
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
import dev.pampa.pampasounds.ui.format.isRawDbfsSession
import dev.pampa.pampasounds.ui.format.sourceLabelRes
import dev.pampa.pampasounds.ui.format.unitLabel
import dev.pampa.pampasounds.ui.theme.LevelPalette
import dev.pampa.pampasounds.ui.theme.rememberLevelPalette
import java.io.IOException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Saved session detail on Fluid Engine 4.0 R35:
 * - Declared `toolbar { }` with Export & More menu
 * - `FluidGlassTabs` for A/C/Z weighting
 * - Interactive finger scrubbing on the timeline chart with exact second readout
 * - Session notes editor (`FluidTextField`)
 * - Session recalibration (`FluidRulerDial` ±30 dB delta, live Leq preview, recomputed NIOSH/OSHA dose + `FluidFullScreenConfirmation`)
 * - Multi-format Export Sheet (PDF Report + Image Card + CSV) feeding `FluidShareSheet`
 */
@Composable
fun SessionScreen(
  container: AppContainer,
  sessionId: Long,
  onBack: () -> Unit,
) {
  val detail by remember(sessionId) { container.sessions.observeDetail(sessionId) }
    .collectAsStateWithLifecycle(initialValue = null)
  val prefs by container.meterSettings.preferences.collectAsStateWithLifecycle(initialValue = MeterPreferences())
  val allConflicts by container.syncCoordinator.conflicts.collectAsStateWithLifecycle()
  val samples by produceState<List<SampleEntity>?>(initialValue = null, sessionId) {
    value = container.sessions.samples(sessionId)
  }
  val palette = rememberLevelPalette()
  val locale = fluidFormatLocale()
  val notifications = LocalFluidNotificationHostState.current
  val confirmation = LocalSoundsConfirmation.current
  val scope = rememberCoroutineScope()

  var weighting by rememberSaveable { mutableStateOf(FrequencyWeighting.A) }
  var renaming by rememberSaveable { mutableStateOf(false) }
  var editingNotes by rememberSaveable { mutableStateOf(false) }
  var recalibrating by rememberSaveable { mutableStateOf(false) }
  var showExportSheet by rememberSaveable { mutableStateOf(false) }
  var confirmDelete by rememberSaveable { mutableStateOf(false) }
  var resolvingConflict by rememberSaveable { mutableStateOf(false) }
  var shareItem by rememberSaveable(stateSaver = FluidShareItem.Saver) { mutableStateOf(null) }

  val current = detail
  val sessionConflict = remember(current?.session?.syncId, allConflicts) {
    val syncId = current?.session?.syncId?.takeIf { it.isNotBlank() } ?: return@remember null
    allConflicts.firstOrNull { it.syncId == syncId }
  }
  val formattedStart = current?.session?.let { formatSessionStart(it.startedAt) }
  val title = current?.session?.name ?: formattedStart ?: stringResource(R.string.session_default_title)
  val exportFailedTitle = stringResource(R.string.session_export_failed_title)
  val exportFailedMemory = stringResource(R.string.session_export_failed_memory)
  val exportFailedIo = stringResource(R.string.session_export_failed_io)
  val exportFailedUnknown = stringResource(R.string.session_export_failed_unknown)
  val shareLabel = stringResource(R.string.action_share)
  val renameLabel = stringResource(R.string.action_rename)
  val notesLabel = stringResource(R.string.session_section_notes)
  val recalibrateLabel = stringResource(R.string.session_recalibrate_action)
  val deleteLabel = stringResource(R.string.action_delete)
  val moreLabel = stringResource(R.string.action_more)
  val recalibratedDoneLabel = stringResource(R.string.session_recalibrated_done)

  FluidScreen(
    title = title,
    subtitle = current?.session?.let { "$formattedStart · ${formatDuration(it.durationSeconds.toLong(), locale)}" },
    onBack = onBack,
    ambient = remember { FluidAmbient(tone = FluidHeroTone.SecondaryToTertiary) },
    toolbar = {
      button(
        id = "share",
        icon = FluidIcons.IosShare,
        label = shareLabel,
        enabled = current != null,
        onClick = { showExportSheet = true },
      )
      action(
        id = "more",
        icon = FluidIcons.MoreHoriz,
        label = moreLabel,
        menu = {
          if (current == null) {
            emptyList()
          } else {
            listOf(
              FluidContextAction(renameLabel, FluidIcons.Edit) { renaming = true },
              FluidContextAction(notesLabel, FluidIcons.Description) { editingNotes = true },
              FluidContextAction(recalibrateLabel, FluidIcons.Tune) { recalibrating = true },
              FluidContextAction(shareLabel, FluidIcons.IosShare) { showExportSheet = true },
              FluidContextAction(deleteLabel, FluidIcons.Delete, destructive = true) { confirmDelete = true },
            )
          }
        },
      )
    },
  ) {
    if (current == null) {
      item(key = "loading") { FluidLoadingBlock() }
      return@FluidScreen
    }
    val offset = current.session.offsetDb
    val isRawDbfs = isRawDbfsSession(current.session.source, offset)
    val unit = weighting.unitLabel(rawDbfs = isRawDbfs)

    item(key = "weighting") {
      FluidGlassTabs(
        options = FrequencyWeighting.entries,
        selected = weighting,
        onSelect = { weighting = it },
        size = FluidGlassTabsSize.Regular,
        label = { it.unitLabel(rawDbfs = isRawDbfs) },
      )
    }

    item(key = "chart") {
      FluidCard(glass = true) {
        val rows = samples
        when {
          rows == null -> FluidLoadingBlock(minHeight = 180.dp)
          rows.size < 2 -> Text(
            text = stringResource(R.string.session_chart_too_short),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          else -> {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
              SessionChart(rows, weighting, offset, current.session.startedAt, palette, isRawDbfs)
              if (!hasCompleteLocalSamples(rows.size, current.session.durationSeconds)) {
                Text(
                  text = stringResource(R.string.session_synced_summary_notice),
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        }
      }
    }

    item(key = "tiles") { StatTiles(current, weighting, offset, palette, isRawDbfs) }

    item(key = "stats-header") {
      FluidSectionHeader(title = stringResource(R.string.session_section_levels), detail = unit)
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
        detail = stringResource(
          if (isRawDbfs) R.string.session_exposure_uncalibrated_detail else R.string.session_section_exposure_detail,
        ),
      )
    }
    item(key = "dose") { DoseGroup(current, preferred = prefs.doseCriterion) }

    current.session.bands()?.let { bands ->
      item(key = "bands-header") {
        FluidSectionHeader(
          title = stringResource(R.string.session_section_bands),
          detail = stringResource(R.string.session_section_bands_detail, unit),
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

    item(key = "notes-header") { FluidSectionHeader(title = stringResource(R.string.session_section_notes)) }
    if (sessionConflict != null) {
      item(key = "notes-conflict") {
        FluidInlineMessage(
          title = stringResource(R.string.sync_conflict_title),
          message = stringResource(R.string.sync_conflict_session_message),
          tone = FluidTone.Warning,
          action = stringResource(R.string.sync_conflict_action),
          onClick = { resolvingConflict = true },
          glass = true,
        )
      }
    }
    item(key = "notes") {
      val notesText = current.session.notes
      FluidListGroup(glass = true) {
        FluidListRow(
          title = if (notesText.isNullOrBlank()) stringResource(R.string.session_notes_add) else notesText,
          subtitle = if (notesText.isNullOrBlank()) stringResource(R.string.session_notes_empty) else "",
          onClick = { editingNotes = true },
        )
      }
    }

    item(key = "info-header") { FluidSectionHeader(title = stringResource(R.string.session_section_details)) }
    item(key = "info") {
      val session = current.session
      val micLabel = sourceLabelRes(session.source)?.let { stringResource(it) } ?: session.source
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
        FluidListRow(
          title = stringResource(R.string.session_detail_calibration),
          subtitle = stringResource(
            if (isRawDbfs) R.string.session_detail_calibration_raw_subtitle else R.string.session_detail_calibration_subtitle,
          ),
          badge = { FluidRowValue("${formatDb(session.offsetDb, locale = locale)} dB") },
          onClick = { recalibrating = true },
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
        container.appScope.launch { container.sessions.rename(sessionId, name) }
      },
      initialValue = current.session.name.orEmpty(),
      placeholder = formattedStart.orEmpty(),
      validate = { FluidPromptValidation.Valid },
    )
  }

  if (editingNotes && current != null) {
    NotesDialog(
      initialNotes = current.session.notes.orEmpty(),
      onDismiss = { editingNotes = false },
      onSave = { updated ->
        editingNotes = false
        container.appScope.launch { container.sessions.updateNotes(sessionId, updated) }
      },
    )
  }

  if (recalibrating && current != null) {
    val currentLeqDbfs = current.stats[weighting]?.leq
    RecalibrateDialog(
      source = current.session.source,
      currentOffsetDb = current.session.offsetDb,
      currentLeqDbfs = currentLeqDbfs,
      weighting = weighting,
      onDismiss = { recalibrating = false },
      onConfirm = { newOffset ->
        recalibrating = false
        container.appScope.launch {
          if (container.sessions.recalibrate(sessionId, newOffset)) {
            confirmation?.show(
              title = recalibratedDoneLabel,
              subtitle = "${formatDb(newOffset, locale = locale)} dB",
              preset = FluidConfirmationPreset.Saved,
              sweepOrigin = null,
            )
          }
        }
      },
    )
  }

  if (current != null) {
    SessionExportSheet(
      visible = showExportSheet,
      container = container,
      detail = current,
      samples = samples.orEmpty(),
      weighting = weighting,
      criterion = prefs.doseCriterion,
      palette = palette,
      onDismiss = { showExportSheet = false },
      onShareReady = { item -> shareItem = item },
      onError = { err ->
        val friendlyMessage = when (err) {
          is FluidOutputTooLargeException -> exportFailedMemory
          is IOException -> exportFailedIo
          else -> exportFailedUnknown
        }
        scope.launch {
          notifications?.show(
            FluidNotification(
              id = "export-failed",
              title = exportFailedTitle,
              message = friendlyMessage,
              tone = FluidNotificationTone.Error,
            ),
          )
        }
      },
    )
  }

  FluidShareSheet(
    item = shareItem,
    onDismissRequest = { shareItem = null },
  )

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

  val thisDeviceLabel = stringResource(R.string.sync_device_this)
  val otherDeviceLabel = stringResource(R.string.sync_device_other)
  val otherDeviceNumberedTemplate = stringResource(R.string.sync_device_other_numbered)
  val copySuffix = stringResource(R.string.sync_conflict_copy_suffix)
  val copyCreatedTitle = stringResource(R.string.sync_conflict_title)
  val copyCreatedMessage = stringResource(R.string.sync_conflict_copy_created)
  val conflictChoice = remember(
    resolvingConflict, sessionConflict, title, thisDeviceLabel, otherDeviceLabel, otherDeviceNumberedTemplate, locale,
  ) {
    if (resolvingConflict && sessionConflict != null) {
      sessionConflict.toVersionChoice(
        fallbackTitle = title,
        thisDeviceLabel = thisDeviceLabel,
        otherDeviceSingleLabel = otherDeviceLabel,
        otherDeviceNumberedLabel = { n -> String.format(locale, otherDeviceNumberedTemplate, n) },
      )
    } else {
      null
    }
  }
  FluidVersionChoiceSheet(
    choice = conflictChoice,
    onDecision = { decision ->
      val item = sessionConflict ?: return@FluidVersionChoiceSheet
      scope.launch {
        when (val res = container.syncCoordinator.resolveConflict(item, decision, copySuffix = copySuffix)) {
          is SyncResolution.Resolved -> {
            resolvingConflict = false
            if (res.copies.isNotEmpty()) {
              notifications?.show(
                FluidNotification(
                  id = "sync-conflict-copy",
                  title = copyCreatedTitle,
                  message = copyCreatedMessage,
                  tone = FluidNotificationTone.Success,
                ),
              )
            }
          }
          SyncResolution.NotFound -> resolvingConflict = false
          is SyncResolution.Stale -> if (res.current == null) resolvingConflict = false
        }
      }
    },
    onDismissRequest = { resolvingConflict = false },
  )
}

@Composable
private fun NotesDialog(
  initialNotes: String,
  onDismiss: () -> Unit,
  onSave: (String) -> Unit,
) {
  var text by rememberSaveable(initialNotes) { mutableStateOf(initialNotes.take(SessionSyncMapper.MAX_NOTES_CHARS)) }
  FluidAlert(
    onDismissRequest = onDismiss,
    title = stringResource(R.string.session_section_notes),
    actions = listOf(
      FluidAlertAction(stringResource(R.string.action_cancel), onClick = onDismiss),
      FluidAlertAction(stringResource(R.string.action_save), onClick = { onSave(text) }, emphasis = FluidAlertAction.Emphasis.Preferred),
    ),
    initialFocus = FluidAlertInitialFocus.FirstControl,
  ) {
    FluidTextField(
      value = text,
      onValueChange = { text = it.take(SessionSyncMapper.MAX_NOTES_CHARS) },
      placeholder = stringResource(R.string.session_notes_placeholder),
      singleLine = false,
      minLines = 3,
      maxLines = 6,
      modifier = Modifier.fillMaxWidth(),
    )
  }
}

@Composable
private fun RecalibrateDialog(
  source: String,
  currentOffsetDb: Double,
  currentLeqDbfs: Double?,
  weighting: FrequencyWeighting,
  onDismiss: () -> Unit,
  onConfirm: (Double) -> Unit,
) {
  val locale = fluidFormatLocale()
  val trimRange = Calibration.TRIM_RANGE_DB.toFloat()
  var deltaDb by rememberSaveable { mutableFloatStateOf(0f) }
  val candidateOffset = (((currentOffsetDb + deltaDb.toDouble()).coerceIn(
    SessionRepository.MIN_OFFSET_DB,
    SessionRepository.MAX_OFFSET_DB,
  )) * 10.0).roundToInt() / 10.0
  val previewLeq = currentLeqDbfs?.let { dbfsToSpl(it, candidateOffset) }
  val unit = weighting.unitLabel(rawDbfs = isRawDbfsSession(source, candidateOffset))

  FluidAlert(
    onDismissRequest = onDismiss,
    title = stringResource(R.string.session_recalibrate_title),
    message = stringResource(R.string.session_recalibrate_subtitle),
    actions = listOf(
      FluidAlertAction(stringResource(R.string.action_cancel), onClick = onDismiss),
      FluidAlertAction(
        stringResource(R.string.action_save),
        onClick = { onConfirm(candidateOffset) },
        emphasis = FluidAlertAction.Emphasis.Preferred,
        enabled = deltaDb != 0f,
      ),
    ),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth(),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      FluidRulerDial(
        value = { deltaDb },
        onValueChange = { deltaDb = (it * 10f).roundToInt() / 10f },
        valueRange = -trimRange..trimRange,
        step = 0.1f,
        majorEvery = 10,
        neutralValue = 0f,
        valueText = { v -> "${if (v > 0f) "+" else ""}${formatDb(v.toDouble(), locale = locale)} dB" },
        contentDescription = stringResource(R.string.session_recalibrate_title),
        modifier = Modifier.fillMaxWidth(),
      )
      if (previewLeq != null && !previewLeq.isNaN()) {
        Text(
          text = stringResource(
            R.string.session_recalibrate_preview,
            formatDb(previewLeq, locale = locale),
            unit,
            formatDb(candidateOffset, locale = locale),
          ),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionChart(
  rows: List<SampleEntity>,
  weighting: FrequencyWeighting,
  offset: Double,
  startedAt: Long,
  palette: LevelPalette,
  isRawDbfs: Boolean,
) {
  val locale = fluidFormatLocale()
  val unit = weighting.unitLabel(rawDbfs = isRawDbfs)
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
  var scrubIndex by remember(rows, weighting) { mutableStateOf<Int?>(null) }
  val last = rows.last().second

  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val idx = scrubIndex
    val chartCd = if (idx != null && idx in rows.indices) {
      val sample = rows[idx]
      val sampleTime = formatClock(startedAt + sample.second * 1000L, locale)
      val eqVal = series.first[idx].toDouble()
      stringResource(R.string.session_chart_scrub_cd, sampleTime, formatDb(eqVal, locale = locale), unit)
    } else {
      stringResource(R.string.session_chart_cd)
    }

    if (idx != null && idx in rows.indices) {
      val sample = rows[idx]
      val sampleTime = formatClock(startedAt + sample.second * 1000L, locale)
      val eqVal = series.first[idx].toDouble()
      val minVal = series.third[idx].toDouble()
      val maxVal = series.second[idx].toDouble()
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        FlowRow(
          modifier = Modifier.weight(1f),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          FluidGlassBadge(
            text = stringResource(R.string.session_scrub_readout, sampleTime, formatDb(eqVal, locale = locale), unit),
            color = if (isRawDbfs) MaterialTheme.colorScheme.primary else palette.colorFor(eqVal),
          )
          if (!minVal.isNaN() && !maxVal.isNaN()) {
            Text(
              text = stringResource(R.string.session_scrub_minmax, formatDb(minVal, locale = locale), formatDb(maxVal, locale = locale)),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.align(Alignment.CenterVertically),
            )
          }
        }
        FluidGlassIconButton(
          onClick = { scrubIndex = null },
          size = FluidGlassSize.Compact,
        ) {
          Icon(
            imageVector = FluidIcons.Close,
            contentDescription = stringResource(R.string.session_scrub_clear),
          )
        }
      }
    } else {
      Text(
        text = stringResource(R.string.session_scrub_hint),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }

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
      scrubIndex = scrubIndex,
      onScrubIndexChange = { scrubIndex = it },
      chartDescription = chartCd,
    )
  }
}

@Composable
private fun StatTiles(
  detail: SessionDetail,
  weighting: FrequencyWeighting,
  offset: Double,
  palette: LevelPalette,
  isRawDbfs: Boolean,
) {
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
        detail = weighting.unitLabel(rawDbfs = isRawDbfs),
        modifier = Modifier.weight(1f),
        tone = if (isRawDbfs) FluidTone.Neutral else (leq?.let { palette.toneFor(it) } ?: FluidTone.Neutral),
        glass = true,
      )
      FluidMetricTile(
        label = stringResource(R.string.live_stat_max),
        value = formatDb(max, locale = locale),
        detail = fastLabel,
        modifier = Modifier.weight(1f),
        tone = if (isRawDbfs) FluidTone.Neutral else (max?.let { palette.toneFor(it) } ?: FluidTone.Neutral),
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
private fun DoseGroup(detail: SessionDetail, preferred: DoseCriterion) {
  val locale = fluidFormatLocale()
  val niosh = detail.session.doseNiosh
  val osha = detail.session.doseOsha
  val duration = detail.session.durationSeconds
  val primaryDose = if (preferred == DoseCriterion.Niosh) niosh else osha
  FluidListGroup(glass = true) {
    FluidListRow(
      title = stringResource(R.string.live_dose_niosh),
      subtitle = stringResource(R.string.session_dose_niosh_detail),
      selected = preferred == DoseCriterion.Niosh,
      badge = {
        if (niosh != null) {
          FluidStatusBadge(label = formatPercent(niosh, locale), tone = doseTone(niosh))
        } else {
          FluidRowValue("—")
        }
      },
    )
    FluidListDivider()
    FluidListRow(
      title = stringResource(R.string.live_dose_osha),
      subtitle = stringResource(R.string.session_dose_osha_detail),
      selected = preferred == DoseCriterion.Osha,
      badge = {
        if (osha != null) {
          FluidStatusBadge(label = formatPercent(osha, locale), tone = doseTone(osha))
        } else {
          FluidRowValue("—")
        }
      },
    )
    FluidListDivider()
    FluidListRow(
      title = stringResource(R.string.session_twa_title),
      subtitle = stringResource(R.string.session_twa_detail),
      badge = {
        FluidRowValue(
          primaryDose?.let { NoiseDose.timeWeightedAverage(it, preferred) }
            ?.let { "${formatDb(it, locale = locale)} dB(A)" } ?: "—",
        )
      },
    )
    FluidListDivider()
    FluidListRow(
      title = stringResource(R.string.session_projected_title),
      subtitle = stringResource(R.string.session_projected_detail),
      badge = {
        FluidRowValue(
          if (primaryDose == null || duration < 60) "—" else formatPercent(NoiseDose.projected(primaryDose, duration), locale),
        )
      },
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
