package dev.pampa.pampasounds.ui.format

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.dsp.CaptureSource
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.MusicalNote
import dev.pampa.pampasounds.dsp.TimeWeighting
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** "62,4" (IT) or "62.4" (EN) — one decimal by default, em dash when missing. */
fun formatDb(value: Double?, decimals: Int = 1, locale: Locale = Locale.getDefault()): String {
  if (value == null || value.isNaN() || value.isInfinite()) return "—"
  return String.format(locale, "%.${decimals}f", value)
}

fun FrequencyWeighting.unitLabel(rawDbfs: Boolean = false): String =
  if (rawDbfs) "dBFS(${name})" else "dB(${name})"

fun FrequencyWeighting.shortLabel(): String = name

@StringRes
fun TimeWeighting.labelRes(): Int = when (this) {
  TimeWeighting.Fast -> R.string.label_fast
  TimeWeighting.Slow -> R.string.label_slow
}

fun TimeWeighting.label(): String = when (this) {
  TimeWeighting.Fast -> "Fast"
  TimeWeighting.Slow -> "Slow"
}

/** "12:04", or "1:02:03" past one hour. */
fun formatDuration(totalSeconds: Long, locale: Locale = Locale.getDefault()): String {
  val s = totalSeconds.coerceAtLeast(0)
  val hours = s / 3600
  val minutes = (s % 3600) / 60
  val seconds = s % 60
  return if (hours > 0) String.format(locale, "%d:%02d:%02d", hours, minutes, seconds)
  else String.format(locale, "%d:%02d", minutes, seconds)
}

/** "2 h 14 min", "14 min", "38 s": compact words for list rows. */
fun formatDurationWords(totalSeconds: Double): String {
  val s = totalSeconds.roundToInt().coerceAtLeast(0)
  return when {
    s >= 3600 -> "${s / 3600} h ${(s % 3600) / 60} min"
    s >= 60 -> "${s / 60} min"
    else -> "$s s"
  }
}

/** "440 Hz", "1,25 kHz" (IT) or "1.25 kHz" (EN). */
fun formatFrequency(hz: Double, locale: Locale = Locale.getDefault()): String = when {
  hz >= 10_000 -> String.format(locale, "%.1f kHz", hz / 1000)
  hz >= 1000 -> String.format(locale, "%.2f kHz", hz / 1000)
  else -> String.format(locale, "%.0f Hz", hz)
}

/** "48 kHz" or "44,1 kHz" (IT) / "44.1 kHz" (EN). */
fun formatSampleRateKhz(sampleRate: Int, locale: Locale = Locale.getDefault()): String {
  val khz = sampleRate / 1000.0
  return if (sampleRate % 1000 == 0) {
    String.format(locale, "%d kHz", sampleRate / 1000)
  } else {
    String.format(locale, "%.1f kHz", khz)
  }
}

private val ItalianNoteNames = listOf("Do", "Do♯", "Re", "Re♯", "Mi", "Fa", "Fa♯", "Sol", "Sol♯", "La", "La♯", "Si")
private val InternationalNoteNames = listOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")

/** "La4 +3 cent" (IT) or "A4 +3 cents" (EN). */
fun MusicalNote.label(locale: Locale = Locale.getDefault()): String {
  val isItalian = locale.language.equals("it", ignoreCase = true)
  val names = if (isItalian) ItalianNoteNames else InternationalNoteNames
  val unit = if (isItalian || abs(cents) == 1) "cent" else "cents"
  val centsPart = when {
    cents > 0 -> " +$cents $unit"
    cents < 0 -> " −${-cents} $unit"
    else -> ""
  }
  return "${names[pitchClass]}$octave$centsPart"
}

/** "12 %" (IT) or "12%" (EN). */
fun formatPercent(value: Double, locale: Locale = Locale.getDefault()): String {
  if (value.isNaN() || value.isInfinite()) return "—"
  val space = if (locale.language.equals("it", ignoreCase = true)) " " else ""
  return if (value < 1 && value > 0) {
    String.format(locale, "%.1f%s%%", value, space)
  } else {
    String.format(locale, "%.0f%s%%", value, space)
  }
}

private fun dayFormatter(locale: Locale) = DateTimeFormatter.ofPattern(
  if (locale.language.equals("it", ignoreCase = true)) "EEEE d MMMM" else "EEEE, MMM d",
  locale,
)

private fun shortDayFormatter(locale: Locale) = DateTimeFormatter.ofPattern(
  if (locale.language.equals("it", ignoreCase = true)) "d MMM yyyy" else "MMM d, yyyy",
  locale,
)

private fun fullDayTitleFormatter(locale: Locale) = DateTimeFormatter.ofPattern(
  if (locale.language.equals("it", ignoreCase = true)) "EEEE d MMMM yyyy" else "EEEE, MMMM d, yyyy",
  locale,
)

private fun timeFormatter(locale: Locale) = DateTimeFormatter.ofPattern("HH:mm", locale)
private fun clockFormatter(locale: Locale) = DateTimeFormatter.ofPattern("HH:mm:ss", locale)

/** Always-absolute timestamp ("7 dic 2026, 11:42" / "Dec 7, 2026, 11:42") for shared PDF/image reports. */
fun formatSessionStartAbsolute(
  epochMillis: Long,
  locale: Locale = Locale.getDefault(),
  zone: ZoneId = ZoneId.systemDefault(),
): String {
  val time = Instant.ofEpochMilli(epochMillis).atZone(zone)
  return "${shortDayFormatter(locale).format(time)}, ${timeFormatter(locale).format(time)}"
}

/** "oggi, 11:42" (IT) · "today, 11:42" (EN). */
fun formatSessionStart(
  epochMillis: Long,
  todayLabel: String,
  yesterdayLabel: String,
  today: LocalDate = LocalDate.now(),
  locale: Locale = Locale.getDefault(),
  zone: ZoneId = ZoneId.systemDefault(),
): String {
  val time = Instant.ofEpochMilli(epochMillis).atZone(zone)
  val day = time.toLocalDate()
  val dayLabel = when {
    day == today -> todayLabel
    day == today.minusDays(1) -> yesterdayLabel
    day.year == today.year -> dayFormatter(locale).format(time)
    else -> shortDayFormatter(locale).format(time)
  }
  return "$dayLabel, ${timeFormatter(locale).format(time)}"
}

@Composable
fun formatSessionStart(epochMillis: Long): String = formatSessionStart(
  epochMillis = epochMillis,
  todayLabel = stringResource(R.string.date_today),
  yesterdayLabel = stringResource(R.string.date_yesterday),
  locale = fluidFormatLocale(),
)

fun formatDayTitle(
  day: LocalDate,
  todayLabel: String,
  yesterdayLabel: String,
  today: LocalDate = LocalDate.now(),
  locale: Locale = Locale.getDefault(),
): String = when (day) {
  today -> todayLabel
  today.minusDays(1) -> yesterdayLabel
  else -> fullDayTitleFormatter(locale).format(day).replaceFirstChar { it.titlecase(locale) }
}

fun formatClock(
  epochMillis: Long,
  locale: Locale = Locale.getDefault(),
  zone: ZoneId = ZoneId.systemDefault(),
): String = clockFormatter(locale).format(Instant.ofEpochMilli(epochMillis).atZone(zone))

fun formatHourMinute(
  epochMillis: Long,
  locale: Locale = Locale.getDefault(),
  zone: ZoneId = ZoneId.systemDefault(),
): String = timeFormatter(locale).format(Instant.ofEpochMilli(epochMillis).atZone(zone))

@StringRes
fun CaptureSource.labelRes(): Int = when (this) {
  CaptureSource.Unprocessed -> R.string.source_unprocessed
  CaptureSource.VoiceRecognition -> R.string.source_voice_recognition
  CaptureSource.Mic -> R.string.source_mic
}

const val SOURCE_IMPORTED_AUDIO = "ImportedAudio"
const val SOURCE_IMPORTED_CSV = "ImportedCsv"

/** True when [source] is an imported audio file analyzed in raw digital full-scale (0 dB offset). */
fun isRawDbfsSession(source: String, offsetDb: Double): Boolean =
  source == SOURCE_IMPORTED_AUDIO && offsetDb == 0.0

@StringRes
fun sourceLabelRes(source: String): Int? = when (source) {
  SOURCE_IMPORTED_AUDIO -> R.string.source_imported_audio
  SOURCE_IMPORTED_CSV -> R.string.source_imported_csv
  else -> runCatching { CaptureSource.valueOf(source).labelRes() }.getOrNull()
}

/** A typical ambient reference level in dB(A). */
data class ReferenceLevel(
  val db: Int,
  @get:StringRes val labelRes: Int,
  @get:StringRes val exampleRes: Int,
)

/** Approximate reference levels in dB(A). */
val ReferenceLevels: List<ReferenceLevel> = listOf(
  ReferenceLevel(20, R.string.ref_20_label, R.string.ref_20_example),
  ReferenceLevel(30, R.string.ref_30_label, R.string.ref_30_example),
  ReferenceLevel(40, R.string.ref_40_label, R.string.ref_40_example),
  ReferenceLevel(50, R.string.ref_50_label, R.string.ref_50_example),
  ReferenceLevel(60, R.string.ref_60_label, R.string.ref_60_example),
  ReferenceLevel(70, R.string.ref_70_label, R.string.ref_70_example),
  ReferenceLevel(80, R.string.ref_80_label, R.string.ref_80_example),
  ReferenceLevel(85, R.string.ref_85_label, R.string.ref_85_example),
  ReferenceLevel(100, R.string.ref_100_label, R.string.ref_100_example),
  ReferenceLevel(120, R.string.ref_120_label, R.string.ref_120_example),
)

/** Nearest reference level below [db]. */
fun referenceFor(db: Double): ReferenceLevel {
  if (db.isNaN()) return ReferenceLevels.first()
  return ReferenceLevels.lastOrNull { db >= it.db - 5 } ?: ReferenceLevels.first()
}
