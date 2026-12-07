package dev.pampa.pampasounds.ui.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.ThirdOctave
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** Frequency tick labels across octaves from 31.5 Hz to 16 kHz. */
private val FrequencyTicks = listOf(
  31.5 to "31", 63.0 to "63", 125.0 to "125", 250.0 to "250", 500.0 to "500",
  1000.0 to "1k", 2000.0 to "2k", 4000.0 to "4k", 8000.0 to "8k", 16000.0 to "16k",
)

/** Vertical span in dB for spectrum charts. */
const val SpectrumSpanDb = 90f

/** Scale ceiling rounded up to multiples of 10 dB, never below 40 dB. */
fun spectrumTop(peakDb: Float): Float = max(40f, ceil((peakDb + 5f) / 10f) * 10f)

/** Weighting gain in dB per FFT bin. */
fun binWeights(weighting: FrequencyWeighting, sampleRate: Int, fftSize: Int): FloatArray =
  FloatArray(fftSize / 2 + 1) { k ->
    if (k == 0) -200f else weighting.gainDb(k * sampleRate.toDouble() / fftSize).toFloat()
  }

/** Reusable scratch buffers so 23 Hz live spectrum redraws allocate zero arrays or Paths per frame. */
private class SpectrumScratch {
  val fillPath = Path()
  val linePath = Path()
  val peakPath = Path()
  var currentCols = FloatArray(0)
  var peakCols = FloatArray(0)

  fun ensureColumns(count: Int) {
    if (currentCols.size != count) {
      currentCols = FloatArray(count)
      peakCols = FloatArray(count)
    }
  }
}

/**
 * Fine-resolution logarithmic FFT spectrum chart (20 Hz – 20 kHz).
 * Reads [revision] and [topDb] inside draw scope so live 23 Hz frames redraw without recomposing.
 */
@Composable
fun SpectrumChart(
  levels: () -> FloatArray?,
  binHz: Double,
  topDb: () -> Float,
  modifier: Modifier = Modifier,
  peakHold: () -> FloatArray? = { null },
  markerHz: () -> Double? = { null },
  revision: () -> Long = { 0L },
  height: Dp = 220.dp,
) {
  val lineColor = MaterialTheme.colorScheme.primary
  val peakColor = MaterialTheme.colorScheme.tertiary
  val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
  val markerColor = MaterialTheme.colorScheme.onSurfaceVariant
  val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
  val measurer = rememberTextMeasurer()
  val freqLayouts = remember(measurer, labelStyle) {
    FrequencyTicks.map { (hz, label) -> hz to measurer.measure(label, labelStyle) }
  }
  val scratch = remember { SpectrumScratch() }

  Canvas(
    modifier
      .fillMaxWidth()
      .height(height)
      .graphicsLayer(),
  ) {
    revision()
    val rawLevels = levels()
    val plot = plotArea()
    val top = topDb()
    val lo = top - SpectrumSpanDb
    val maxHz = if (rawLevels != null && rawLevels.isNotEmpty()) {
      min(20_000.0, (rawLevels.size - 1) * binHz)
    } else {
      20_000.0
    }
    drawDbGrid(plot, lo, top, gridColor, measurer, labelStyle)
    drawFrequencyGrid(plot, maxHz, gridColor, freqLayouts)
    if (rawLevels == null || rawLevels.size < 2 || plot.width <= 0f) return@Canvas

    val step = 2.dp.toPx()
    val count = max(2, (plot.width / step).toInt())
    scratch.ensureColumns(count)

    fillColumns(rawLevels, binHz, maxHz, scratch.currentCols)
    buildSpectrumPath(scratch.currentCols, plot, lo, closed = true, target = scratch.fillPath)
    buildSpectrumPath(scratch.currentCols, plot, lo, closed = false, target = scratch.linePath)

    drawPath(
      scratch.fillPath,
      Brush.verticalGradient(
        listOf(lineColor.copy(alpha = 0.32f), lineColor.copy(alpha = 0.02f)),
        startY = plot.top,
        endY = plot.bottom,
      ),
    )
    drawPath(scratch.linePath, lineColor, style = Stroke(1.6.dp.toPx(), join = StrokeJoin.Round))

    val peak = peakHold()
    if (peak != null && peak.size >= 2) {
      fillColumns(peak, binHz, maxHz, scratch.peakCols)
      buildSpectrumPath(scratch.peakCols, plot, lo, closed = false, target = scratch.peakPath)
      drawPath(scratch.peakPath, peakColor.copy(alpha = 0.8f), style = Stroke(1.dp.toPx(), join = StrokeJoin.Round))
    }

    val marker = markerHz()
    if (marker != null && marker in 20.0..maxHz) {
      val x = plot.left + plot.width * fractionAt(marker, maxHz)
      drawLine(
        markerColor,
        Offset(x, plot.top),
        Offset(x, plot.bottom),
        strokeWidth = 1.dp.toPx(),
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())),
      )
    }
  }
}

private fun fillColumns(values: FloatArray, binHz: Double, maxHz: Double, target: FloatArray) {
  val count = target.size
  for (c in 0 until count) {
    val f0 = frequencyAt(c / count.toFloat(), maxHz)
    val f1 = frequencyAt((c + 1) / count.toFloat(), maxHz)
    val k0 = f0 / binHz
    val k1 = f1 / binHz
    target[c] = if (k1 - k0 < 1.0) {
      val k = k0.toInt().coerceIn(1, values.size - 2)
      val t = (k0 - k).toFloat()
      values[k] * (1 - t) + values[k + 1] * t
    } else {
      var best = Float.NEGATIVE_INFINITY
      val start = k0.toInt().coerceAtLeast(1)
      val end = k1.toInt().coerceAtMost(values.size - 1)
      for (k in start..end) best = max(best, values[k])
      best
    }
  }
}

private fun buildSpectrumPath(
  values: FloatArray,
  plot: PlotArea,
  lo: Float,
  closed: Boolean,
  target: Path,
) {
  target.rewind()
  val count = values.size
  for (c in 0 until count) {
    val x = plot.left + plot.width * (c + 0.5f) / count
    val y = plot.top + plot.height * (1f - ((values[c] - lo) / SpectrumSpanDb).coerceIn(0f, 1f))
    if (c == 0) {
      if (closed) {
        target.moveTo(x, plot.bottom)
        target.lineTo(x, y)
      } else {
        target.moveTo(x, y)
      }
    } else {
      target.lineTo(x, y)
    }
  }
  if (closed) {
    target.lineTo(plot.right, plot.bottom)
    target.close()
  }
}

/**
 * 30-band IEC 61260 1/3-octave bar chart (static overload for saved sessions).
 */
@Composable
fun BandChart(
  levels: FloatArray,
  topDb: Float,
  modifier: Modifier = Modifier,
  peakHold: FloatArray? = null,
  height: Dp = 220.dp,
) {
  BandChart(
    levels = { levels },
    topDb = { topDb },
    modifier = modifier,
    peakHold = { peakHold },
    revision = { 0L },
    height = height,
  )
}

/**
 * 30-band IEC 61260 1/3-octave bar chart (live lambda overload for zero-recomposition 23 Hz updates).
 */
@Composable
fun BandChart(
  levels: () -> FloatArray?,
  topDb: () -> Float,
  modifier: Modifier = Modifier,
  peakHold: () -> FloatArray? = { null },
  revision: () -> Long = { 0L },
  height: Dp = 220.dp,
) {
  val barColor = MaterialTheme.colorScheme.primary
  val peakColor = MaterialTheme.colorScheme.tertiary
  val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
  val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
  val measurer = rememberTextMeasurer()
  val bandLayouts = remember(measurer, labelStyle) {
    (0 until ThirdOctave.COUNT).map { band ->
      if (band % 3 == 1) measurer.measure(ThirdOctave.labels[band].replace(",5", ""), labelStyle) else null
    }
  }

  Canvas(
    modifier
      .fillMaxWidth()
      .height(height)
      .graphicsLayer(),
  ) {
    revision()
    val rawLevels = levels()
    val plot = plotArea()
    val top = topDb()
    val lo = top - SpectrumSpanDb
    drawDbGrid(plot, lo, top, gridColor, measurer, labelStyle)
    if (rawLevels == null || rawLevels.isEmpty() || plot.width <= 0f) return@Canvas
    val peaks = peakHold()
    val slot = plot.width / ThirdOctave.COUNT
    val gap = min(2.dp.toPx(), slot * 0.25f)
    val count = min(ThirdOctave.COUNT, rawLevels.size)
    for (band in 0 until count) {
      val left = plot.left + band * slot + gap / 2
      val fraction = ((rawLevels[band] - lo) / SpectrumSpanDb).coerceIn(0f, 1f)
      val barTop = plot.bottom - plot.height * fraction
      drawRect(
        brush = Brush.verticalGradient(listOf(barColor, barColor.copy(alpha = 0.55f)), startY = barTop, endY = plot.bottom),
        topLeft = Offset(left, barTop),
        size = Size(slot - gap, plot.bottom - barTop),
      )
      peaks?.getOrNull(band)?.let { peak ->
        val py = plot.bottom - plot.height * ((peak - lo) / SpectrumSpanDb).coerceIn(0f, 1f)
        drawLine(peakColor, Offset(left, py), Offset(left + slot - gap, py), strokeWidth = 2.dp.toPx())
      }
      bandLayouts[band]?.let { text ->
        val cx = left + (slot - gap) / 2
        drawText(
          text,
          topLeft = Offset(
            (cx - text.size.width / 2f).coerceIn(plot.left, size.width - text.size.width),
            size.height - text.size.height,
          ),
        )
      }
    }
  }
}

/** Plot bounds inside axis gutters. */
internal class PlotArea(val left: Float, val top: Float, val right: Float, val bottom: Float) {
  val width: Float get() = right - left
  val height: Float get() = bottom - top
}

internal fun DrawScope.plotArea(): PlotArea =
  PlotArea(left = 30.dp.toPx(), top = 4.dp.toPx(), right = size.width, bottom = size.height - 18.dp.toPx())

internal fun DrawScope.drawDbGrid(
  plot: PlotArea,
  lo: Float,
  hi: Float,
  color: Color,
  measurer: TextMeasurer,
  style: TextStyle,
) {
  var level = (ceil(lo / 20f) * 20f).toInt()
  while (level <= hi) {
    val y = plot.bottom - plot.height * (level - lo) / (hi - lo)
    drawLine(color, Offset(plot.left, y), Offset(plot.right, y), 1.dp.toPx())
    val text = measurer.measure(level.toString(), style)
    drawText(text, topLeft = Offset(0f, (y - text.size.height / 2f).coerceIn(0f, plot.bottom - text.size.height)))
    level += 20
  }
}

private fun DrawScope.drawFrequencyGrid(
  plot: PlotArea,
  maxHz: Double,
  color: Color,
  layouts: List<Pair<Double, TextLayoutResult>>,
) {
  for ((hz, text) in layouts) {
    if (hz > maxHz) continue
    val x = plot.left + plot.width * fractionAt(hz, maxHz)
    drawLine(color, Offset(x, plot.top), Offset(x, plot.bottom), 1.dp.toPx())
    drawText(
      text,
      topLeft = Offset(
        (x - text.size.width / 2f).coerceIn(plot.left, size.width - text.size.width),
        size.height - text.size.height,
      ),
    )
  }
}

private const val MinHz = 20.0

internal fun fractionAt(hz: Double, maxHz: Double): Float =
  ((ln(hz) - ln(MinHz)) / (ln(maxHz) - ln(MinHz))).toFloat()

internal fun frequencyAt(fraction: Float, maxHz: Double): Double =
  exp(ln(MinHz) + (ln(maxHz) - ln(MinHz)) * fraction)
