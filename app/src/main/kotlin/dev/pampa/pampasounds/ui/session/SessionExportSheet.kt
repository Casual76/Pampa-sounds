package dev.pampa.pampasounds.ui.session

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidCheckbox
import dev.antigravity.fluidengine.ui.fluid.FluidGauge
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeThreshold
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabs
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabsSize
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.FluidSheetDetent
import dev.antigravity.fluidengine.ui.fluid.FluidTextStyles
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.action.FluidActionPreset
import dev.antigravity.fluidengine.ui.fluid.action.FluidDropletActionButton
import dev.antigravity.fluidengine.ui.fluid.action.rememberFluidActionRunner
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.icons.Description
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Image
import dev.antigravity.fluidengine.ui.fluid.icons.PictureAsPdf
import dev.antigravity.fluidengine.ui.fluid.output.FluidShareImageFormat
import dev.antigravity.fluidengine.ui.fluid.output.FluidShareImageFrame
import dev.antigravity.fluidengine.ui.fluid.output.rememberFluidPdfWriter
import dev.antigravity.fluidengine.ui.fluid.output.rememberFluidShareImageRenderer
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareItem
import dev.pampa.pampasounds.AppContainer
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.data.PdfReportOptions
import dev.pampa.pampasounds.data.SampleEntity
import dev.pampa.pampasounds.data.SessionDetail
import dev.pampa.pampasounds.data.bands
import dev.pampa.pampasounds.data.buildSessionPdfDocument
import dev.pampa.pampasounds.data.levels
import dev.pampa.pampasounds.dsp.DoseCriterion
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.dbfsToSpl
import dev.pampa.pampasounds.ui.charts.LevelLineChart
import dev.pampa.pampasounds.ui.format.formatDb
import dev.pampa.pampasounds.ui.format.formatDuration
import dev.pampa.pampasounds.ui.format.formatPercent
import dev.pampa.pampasounds.ui.format.formatSessionStartAbsolute
import dev.pampa.pampasounds.ui.format.isRawDbfsSession
import dev.pampa.pampasounds.ui.format.unitLabel
import dev.pampa.pampasounds.ui.theme.CautionDb
import dev.pampa.pampasounds.ui.theme.DangerDb
import dev.pampa.pampasounds.ui.theme.LevelPalette
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException

private enum class ExportFormat(@get:StringRes val labelRes: Int) {
  Pdf(R.string.session_export_format_pdf),
  Card(R.string.session_export_format_card),
  Csv(R.string.session_export_format_csv),
}

private enum class CardAspect(@get:StringRes val labelRes: Int, val format: FluidShareImageFormat) {
  Portrait(R.string.session_export_card_portrait, FluidShareImageFormat.Portrait),
  Story(R.string.session_export_card_story, FluidShareImageFormat.Story),
  Square(R.string.session_export_card_square, FluidShareImageFormat.Square),
}

/**
 * Glass export builder sheet allowing the user to export a session as a paginated PDF report
 * (`FluidPdf`), a crisp shareable image card (`FluidShareImageRenderer`), or calibrated CSV,
 * handing the generated [FluidShareItem] directly to `FluidShareSheet`.
 */
@Composable
internal fun SessionExportSheet(
  visible: Boolean,
  container: AppContainer,
  detail: SessionDetail,
  samples: List<SampleEntity>,
  weighting: FrequencyWeighting,
  criterion: DoseCriterion,
  palette: LevelPalette,
  onDismiss: () -> Unit,
  onShareReady: (FluidShareItem) -> Unit,
  onError: (Throwable) -> Unit,
) {
  val context = LocalContext.current
  val locale = fluidFormatLocale()
  val pdfWriter = rememberFluidPdfWriter()
  val imageRenderer = rememberFluidShareImageRenderer()
  val runner = rememberFluidActionRunner(preset = FluidActionPreset.Save)

  var format by rememberSaveable { mutableStateOf(ExportFormat.Pdf) }
  var includeChart by rememberSaveable { mutableStateOf(true) }
  var includeSpectrum by rememberSaveable { mutableStateOf(true) }
  var includeNotes by rememberSaveable { mutableStateOf(true) }
  var cardAspect by rememberSaveable { mutableStateOf(CardAspect.Portrait) }

  val session = detail.session
  val startLabel = remember(session.startedAt, locale) { formatSessionStartAbsolute(session.startedAt, locale = locale) }
  val title = session.name ?: startLabel
  val hasBands = remember(session.bandsDbfs) { session.bands() != null }
  val hasNotes = !session.notes.isNullOrBlank()
  val fileStamp = remember(session.startedAt) {
    DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.ROOT)
      .format(Instant.ofEpochMilli(session.startedAt).atZone(ZoneId.systemDefault()))
  }
  val subject = stringResource(R.string.session_export_subject, title)
  val formatLabels = ExportFormat.entries.associateWith { stringResource(it.labelRes) }
  val aspectLabels = CardAspect.entries.associateWith { stringResource(it.labelRes) }

  FluidGlassSheet(
    visible = visible,
    onDismissRequest = onDismiss,
    detents = setOf(FluidSheetDetent.Medium, FluidSheetDetent.Large),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        // With large text the options do not fit the half-height sheet: scroll instead of overlapping.
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 20.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      Text(
        text = stringResource(R.string.session_export_title),
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
      )

      FluidGlassTabs(
        options = ExportFormat.entries,
        selected = format,
        onSelect = { format = it },
        size = FluidGlassTabsSize.Regular,
        label = { formatLabels.getValue(it) },
      )

      when (format) {
        ExportFormat.Pdf -> {
          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FluidCheckbox(
              checked = includeChart,
              onCheckedChange = { includeChart = it },
              label = stringResource(R.string.session_export_opt_chart),
              enabled = samples.size >= 2,
            )
            if (hasBands) {
              FluidCheckbox(
                checked = includeSpectrum,
                onCheckedChange = { includeSpectrum = it },
                label = stringResource(R.string.session_export_opt_spectrum),
              )
            }
            if (hasNotes) {
              FluidCheckbox(
                checked = includeNotes,
                onCheckedChange = { includeNotes = it },
                label = stringResource(R.string.session_export_opt_notes),
              )
            }
          }
        }
        ExportFormat.Card -> {
          FluidGlassTabs(
            options = CardAspect.entries,
            selected = cardAspect,
            onSelect = { cardAspect = it },
            size = FluidGlassTabsSize.Compact,
            scrollable = true,
            label = { aspectLabels.getValue(it) },
          )
        }
        ExportFormat.Csv -> {
          val isRawDbfs = isRawDbfsSession(session.source, session.offsetDb)
          Text(
            text = stringResource(
              if (isRawDbfs) R.string.session_export_csv_summary_raw else R.string.session_export_csv_summary,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      val actionIcon = when (format) {
        ExportFormat.Pdf -> FluidIcons.PictureAsPdf
        ExportFormat.Card -> FluidIcons.Image
        ExportFormat.Csv -> FluidIcons.Description
      }

      FluidDropletActionButton(
        label = stringResource(R.string.session_export_generate),
        pendingLabel = stringResource(R.string.session_export_working),
        successLabel = stringResource(R.string.session_export_ready),
        errorLabel = stringResource(R.string.session_export_error),
        icon = actionIcon,
        state = runner.state,
        resetAfterMillis = 1200L,
        modifier = Modifier.align(Alignment.End),
        onClick = {
          runner.run {
            try {
              val item = when (format) {
                ExportFormat.Pdf -> {
                  val doc = buildSessionPdfDocument(
                    context = context,
                    detail = detail,
                    samples = samples,
                    weighting = weighting,
                    criterion = criterion,
                    locale = locale,
                    options = PdfReportOptions(
                      includeChart = includeChart,
                      includeSpectrum = includeSpectrum && hasBands,
                      includeNotes = includeNotes && hasNotes,
                    ),
                  )
                  val file = pdfWriter.writeToFile(doc, "pampa-sounds-$fileStamp.pdf")
                  // Omit `print = doc` so FluidShareItem.Saver survives rotation/process death (PDF files print directly).
                  FluidShareItem.file(context, file, "application/pdf", title = title).copy(subject = subject)
                }
                ExportFormat.Card -> {
                  val chosenAspect = cardAspect
                  val file = imageRenderer.renderToFile(chosenAspect.format, "pampa-sounds-$fileStamp.png") {
                    SessionSummaryCard(
                      aspect = chosenAspect,
                      title = title,
                      subtitle = "$startLabel · ${formatDuration(session.durationSeconds.toLong(), locale)}",
                      detail = detail,
                      samples = samples,
                      weighting = weighting,
                      criterion = criterion,
                      palette = palette,
                      locale = locale,
                    )
                  }
                  FluidShareItem.file(context, file, "image/png", title = title).copy(subject = subject)
                }
                ExportFormat.Csv -> {
                  val file = container.csvExporter.exportFile(session)
                  FluidShareItem.file(context, file, "text/csv", title = title).copy(subject = subject)
                }
              }
              onDismiss()
              onShareReady(item)
            } catch (e: CancellationException) {
              throw e
            } catch (err: Throwable) {
              onError(err)
              throw err
            }
          }
        },
      )
    }
  }
}

/**
 * Offscreen-rendered shareable summary card framed with `FluidShareImageFrame` (which already wraps
 * its content inside a `FluidPrintPanel`). Forces static motion so `FluidGauge` draws its full arc
 * in a single synchronous render pass, and adapts spacing/size per [CardAspect] to prevent clipping.
 */
@Composable
private fun SessionSummaryCard(
  aspect: CardAspect,
  title: String,
  subtitle: String,
  detail: SessionDetail,
  samples: List<SampleEntity>,
  weighting: FrequencyWeighting,
  criterion: DoseCriterion,
  palette: LevelPalette,
  locale: Locale,
) {
  val session = detail.session
  val offset = session.offsetDb
  val isRawDbfs = isRawDbfsSession(session.source, offset)
  val stats = detail.stats[weighting]
  val leq = stats?.leq?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() }
  val max = stats?.maxFast?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() }
  val min = stats?.minFast?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() }
  val unit = weighting.unitLabel(rawDbfs = isRawDbfs)
  val isOsha = criterion == DoseCriterion.Osha
  val doseValue = if (isOsha) session.doseOsha else session.doseNiosh
  val doseLabel = stringResource(if (isOsha) R.string.live_dose_osha else R.string.live_dose_niosh)

  val gaugeSize = when (aspect) {
    CardAspect.Square -> 108.dp
    CardAspect.Portrait -> 116.dp
    CardAspect.Story -> 156.dp
  }
  val spacing = when (aspect) {
    CardAspect.Square -> 8.dp
    CardAspect.Portrait -> 8.dp
    CardAspect.Story -> 14.dp
  }
  val chartHeight = when (aspect) {
    CardAspect.Square -> null
    CardAspect.Portrait -> 64.dp
    CardAspect.Story -> 136.dp
  }

  CompositionLocalProvider(LocalFluidMotionPolicy provides FluidMotionPolicy(durationScale = 0f)) {
    FluidShareImageFrame(signature = stringResource(R.string.app_name)) {
      Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacing),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        Column(
          modifier = Modifier.fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          Text(
            text = title,
            style = if (aspect == CardAspect.Square) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          if (aspect != CardAspect.Square) {
            Text(
              text = subtitle,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }

        FluidGauge(
          value = (leq ?: Double.NEGATIVE_INFINITY).toFloat(),
          range = if (isRawDbfs) -100f..0f else 20f..120f,
          style = FluidGaugeStyle.Arc,
          label = "${stringResource(R.string.live_stat_leq)} · $unit",
          valueText = { v -> if (!v.isFinite()) "—" else formatDb(v.toDouble(), locale = locale) },
          minLabel = if (isRawDbfs) "-100" else "20",
          maxLabel = if (isRawDbfs) "0" else "120",
          thresholds = if (isRawDbfs) {
            emptyList()
          } else {
            listOf(
              FluidGaugeThreshold(CautionDb.toFloat(), color = palette.caution),
              FluidGaugeThreshold(DangerDb.toFloat(), color = palette.danger),
            )
          },
          color = if (isRawDbfs) MaterialTheme.colorScheme.primary else palette.safe,
          size = gaugeSize,
        )

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
          CardStat(stringResource(R.string.live_stat_max), formatDb(max, locale = locale))
          CardStat(stringResource(R.string.live_stat_min), formatDb(min, locale = locale))
          CardStat(doseLabel, doseValue?.let { formatPercent(it, locale) } ?: "—")
        }

        if (chartHeight != null && samples.size >= 2) {
          val eq = FloatArray(samples.size) { dbfsToSpl(samples[it].levels(weighting).first, offset) }
          LevelLineChart(eq = eq, palette = palette, height = chartHeight)
        }
      }
    }
  }
}

@Composable
private fun CardStat(label: String, value: String) {
  Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(
      text = value,
      style = FluidTextStyles.numeric,
      color = MaterialTheme.colorScheme.onSurface,
    )
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}
