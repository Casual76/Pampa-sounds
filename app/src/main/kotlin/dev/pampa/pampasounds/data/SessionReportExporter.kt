package dev.pampa.pampasounds.data

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.output.FluidPdfDocument
import dev.antigravity.fluidengine.ui.fluid.output.fluidPdfDocument
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.dsp.DoseCriterion
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.NoiseDose
import dev.pampa.pampasounds.dsp.ThirdOctave
import dev.pampa.pampasounds.dsp.dbfsToSpl
import dev.pampa.pampasounds.ui.charts.BandChart
import dev.pampa.pampasounds.ui.charts.LevelLineChart
import dev.pampa.pampasounds.ui.charts.TimeLabel
import dev.pampa.pampasounds.ui.charts.spectrumTop
import dev.pampa.pampasounds.ui.format.formatClock
import dev.pampa.pampasounds.ui.format.formatDb
import dev.pampa.pampasounds.ui.format.formatDuration
import dev.pampa.pampasounds.ui.format.formatHourMinute
import dev.pampa.pampasounds.ui.format.formatPercent
import dev.pampa.pampasounds.ui.format.formatSampleRateKhz
import dev.pampa.pampasounds.ui.format.formatSessionStartAbsolute
import dev.pampa.pampasounds.ui.format.isRawDbfsSession
import dev.pampa.pampasounds.ui.format.sourceLabelRes
import dev.pampa.pampasounds.ui.format.unitLabel
import dev.pampa.pampasounds.ui.theme.PampaSoundsTheme
import dev.pampa.pampasounds.ui.theme.rememberLevelPalette
import java.util.Locale

data class PdfReportOptions(
  val includeChart: Boolean = true,
  val includeSpectrum: Boolean = true,
  val includeNotes: Boolean = true,
)

/**
 * Builds a structured acoustic report as a [FluidPdfDocument] ready for [dev.antigravity.fluidengine.ui.fluid.output.FluidPdfWriter].
 * Embedded vector charts are always wrapped in forced Light theme + static motion so dark UI never prints pale ink on white paper.
 */
fun buildSessionPdfDocument(
  context: Context,
  detail: SessionDetail,
  samples: List<SampleEntity>,
  weighting: FrequencyWeighting,
  criterion: DoseCriterion,
  locale: Locale,
  options: PdfReportOptions = PdfReportOptions(),
): FluidPdfDocument {
  val session = detail.session
  val offset = session.offsetDb
  val isRawDbfs = isRawDbfsSession(session.source, offset)
  val stats = detail.stats[weighting]
  val unit = weighting.unitLabel(rawDbfs = isRawDbfs)
  val peakUnit = if (isRawDbfs) "dBFS(Z)" else "dB(Z)"
  val appName = context.getString(R.string.app_name)
  val fastLabel = context.getString(R.string.label_fast)
  val startLabel = formatSessionStartAbsolute(session.startedAt, locale = locale)
  val title = session.name ?: startLabel
  val subtitle = "${context.getString(R.string.pdf_summary_title)} · $startLabel · ${formatDuration(session.durationSeconds.toLong(), locale)}"

  fun spl(dbfs: Double?): String = formatDb(dbfs?.let { dbfsToSpl(it, offset) }, locale = locale)

  val niosh = session.doseNiosh
  val osha = session.doseOsha
  val primaryDose = if (criterion == DoseCriterion.Osha) osha else niosh
  val criterionLabel = if (criterion == DoseCriterion.Osha) {
    context.getString(R.string.live_dose_osha)
  } else {
    context.getString(R.string.live_dose_niosh)
  }
  val twa = primaryDose?.let { NoiseDose.timeWeightedAverage(it, criterion) }
  val projected = if (primaryDose != null && session.durationSeconds >= 60.0) {
    formatPercent(NoiseDose.projected(primaryDose, session.durationSeconds), locale)
  } else {
    "—"
  }
  val micLabel = sourceLabelRes(session.source)?.let { context.getString(it) } ?: session.source
  val bands = session.bands()
  val lightPrintSettings = EngineSettings(themeMode = ThemeMode.LIGHT)

  return fluidPdfDocument(
    title = title,
    header = "$appName — $title",
    locale = locale,
  ) {
    title(title, subtitle = subtitle)

    if (options.includeChart && samples.size >= 2) {
      val eq = FloatArray(samples.size)
      val max = FloatArray(samples.size)
      val min = FloatArray(samples.size)
      samples.forEachIndexed { i, sample ->
        val (e, hi, lo) = sample.levels(weighting)
        eq[i] = dbfsToSpl(e, offset)
        max[i] = hi?.let { dbfsToSpl(it, offset) } ?: Float.NaN
        min[i] = lo?.let { dbfsToSpl(it, offset) } ?: Float.NaN
      }
      val last = samples.last().second
      val labels = listOf(
        TimeLabel(0f, formatHourMinute(session.startedAt, locale)),
        TimeLabel(0.5f, formatHourMinute(session.startedAt + last * 500L, locale)),
        TimeLabel(1f, formatHourMinute(session.startedAt + last * 1000L, locale)),
      )
      compose {
        PampaSoundsTheme(settings = lightPrintSettings) {
          CompositionLocalProvider(LocalFluidMotionPolicy provides FluidMotionPolicy(durationScale = 0f)) {
            val lightPalette = rememberLevelPalette(darkOverride = false)
            LevelLineChart(eq = eq, max = max, min = min, palette = lightPalette, height = 160.dp, timeLabels = labels)
          }
        }
      }
      space(12f)
    }

    heading("${context.getString(R.string.session_section_levels)} ($unit)")
    row(context.getString(R.string.live_stat_leq), "${spl(stats?.leq)} $unit", context.getString(R.string.live_stat_leq_detail))
    row("${context.getString(R.string.live_stat_max)} ($fastLabel)", "${spl(stats?.maxFast)} $unit")
    row("${context.getString(R.string.live_stat_min)} ($fastLabel)", "${spl(stats?.minFast)} $unit")
    row(context.getString(R.string.session_max_slow), "${spl(stats?.maxSlow)} $unit")
    row(context.getString(R.string.session_min_slow), "${spl(stats?.minSlow)} $unit")
    row("L10", "${spl(stats?.l10)} $unit", context.getString(R.string.session_l10_detail))
    row("L50", "${spl(stats?.l50)} $unit", context.getString(R.string.session_l50_detail))
    row("L90", "${spl(stats?.l90)} $unit", context.getString(R.string.session_l90_detail))
    row(context.getString(R.string.live_stat_peak), "${spl(session.peakDbfs)} $peakUnit", context.getString(R.string.live_stat_peak_detail))

    divider()
    heading(context.getString(R.string.session_section_exposure))
    row(context.getString(R.string.live_dose_niosh), niosh?.let { formatPercent(it, locale) } ?: "—", context.getString(R.string.session_dose_niosh_detail))
    row(context.getString(R.string.live_dose_osha), osha?.let { formatPercent(it, locale) } ?: "—", context.getString(R.string.session_dose_osha_detail))
    row(
      context.getString(R.string.session_twa_title),
      twa?.let { "${formatDb(it, locale = locale)} dB(A)" } ?: "—",
      context.getString(R.string.pdf_twa_detail_criterion, criterionLabel),
    )
    row(
      context.getString(R.string.session_projected_title),
      projected,
      context.getString(R.string.pdf_projected_detail_criterion, criterionLabel),
    )

    if (options.includeSpectrum && bands != null) {
      divider()
      heading("${context.getString(R.string.session_section_bands)} ($unit)")
      val bandLevels = FloatArray(ThirdOctave.COUNT) {
        (bands[it] + weighting.gainDb(ThirdOctave.centers[it]) + offset).toFloat()
      }
      compose {
        PampaSoundsTheme(settings = lightPrintSettings) {
          CompositionLocalProvider(LocalFluidMotionPolicy provides FluidMotionPolicy(durationScale = 0f)) {
            BandChart(levels = bandLevels, topDb = spectrumTop(bandLevels.maxOrNull() ?: 60f), height = 160.dp)
          }
        }
      }
    }

    val notes = session.notes?.takeIf { it.isNotBlank() }
    if (options.includeNotes && notes != null) {
      divider()
      heading(context.getString(R.string.session_section_notes))
      paragraph(notes)
    }

    divider()
    heading(context.getString(R.string.session_section_details))
    row(context.getString(R.string.session_detail_start), formatClock(session.startedAt, locale), startLabel)
    row(
      context.getString(R.string.session_detail_end),
      session.endedAt?.let { formatClock(it, locale) } ?: "—",
      session.endedAt?.let { formatSessionStartAbsolute(it, locale = locale) },
    )
    row(context.getString(R.string.session_detail_mic), formatSampleRateKhz(session.sampleRate, locale), micLabel)
    row(
      context.getString(R.string.session_detail_calibration),
      "${formatDb(session.offsetDb, locale = locale)} dB",
      context.getString(
        if (isRawDbfs) R.string.session_detail_calibration_raw_subtitle else R.string.session_detail_calibration_subtitle,
      ),
    )

    space(12f)
    paragraph(context.getString(R.string.pdf_disclaimer))
  }
}
