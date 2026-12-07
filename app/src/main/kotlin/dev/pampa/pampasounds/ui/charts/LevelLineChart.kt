package dev.pampa.pampasounds.ui.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.LocalFluidHaptics
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.dsp.dbToPower
import dev.pampa.pampasounds.dsp.powerToDb
import dev.pampa.pampasounds.ui.theme.CautionDb
import dev.pampa.pampasounds.ui.theme.DangerDb
import dev.pampa.pampasounds.ui.theme.LevelPalette
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Time axis label positioned along 0..1. */
data class TimeLabel(val fraction: Float, val text: String)

private class LineChartScratch {
  val bandPath = Path()
  val linePath = Path()
  val fillPath = Path()
  var bEq = FloatArray(0)
  var bMax = FloatArray(0)
  var bMin = FloatArray(0)

  fun ensureBuckets(buckets: Int) {
    if (bEq.size != buckets) {
      bEq = FloatArray(buckets)
      bMax = FloatArray(buckets)
      bMin = FloatArray(buckets)
    }
  }
}

/**
 * Sound level timeline: energetic Leq curve with optional Fast min–max envelope, 70/85 dB thresholds,
 * and optional interactive finger scrubbing ([scrubIndex] + [onScrubIndexChange]).
 */
@Composable
fun LevelLineChart(
  eq: FloatArray,
  palette: LevelPalette,
  modifier: Modifier = Modifier,
  max: FloatArray? = null,
  min: FloatArray? = null,
  height: Dp = 180.dp,
  timeLabels: List<TimeLabel> = emptyList(),
  scrubIndex: Int? = null,
  onScrubIndexChange: ((Int?) -> Unit)? = null,
  chartDescription: String? = null,
) {
  val lineColor = MaterialTheme.colorScheme.primary
  val bandColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
  val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
  val surfaceColor = MaterialTheme.colorScheme.surface
  val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
  val measurer = rememberTextMeasurer()
  val scratch = remember { LineChartScratch() }
  val haptics = LocalFluidHaptics.current
  val density = LocalDensity.current
  val gutterLeftPx = with(density) { 30.dp.toPx() }
  val latestOnScrub by rememberUpdatedState(onScrubIndexChange)
  val defaultCd = stringResource(R.string.session_chart_cd)
  val prevLabel = stringResource(R.string.session_scrub_prev)
  val nextLabel = stringResource(R.string.session_scrub_next)
  val clearLabel = stringResource(R.string.session_scrub_clear)

  val scrubModifier = if (onScrubIndexChange != null && eq.size >= 2) {
    val maxIdx = eq.size - 1
    Modifier
      .semantics {
        contentDescription = chartDescription ?: defaultCd
        progressBarRangeInfo = ProgressBarRangeInfo((scrubIndex ?: 0).toFloat(), 0f..maxIdx.toFloat(), steps = (maxIdx - 1).coerceAtLeast(0))
        setProgress { target ->
          val next = target.roundToInt().coerceIn(0, maxIdx)
          latestOnScrub?.invoke(next)
          true
        }
        customActions = buildList {
          add(
            CustomAccessibilityAction(nextLabel) {
              val cur = scrubIndex ?: -1
              latestOnScrub?.invoke((cur + 1).coerceIn(0, maxIdx))
              true
            },
          )
          add(
            CustomAccessibilityAction(prevLabel) {
              val cur = scrubIndex ?: 1
              latestOnScrub?.invoke((cur - 1).coerceIn(0, maxIdx))
              true
            },
          )
          if (scrubIndex != null) {
            add(
              CustomAccessibilityAction(clearLabel) {
                latestOnScrub?.invoke(null)
                true
              },
            )
          }
        }
      }
      .pointerInput(eq.size, gutterLeftPx) {
        fun indexFor(x: Float): Int {
          val plotWidth = (size.width - gutterLeftPx).coerceAtLeast(1f)
          val fraction = ((x - gutterLeftPx) / plotWidth).coerceIn(0f, 1f)
          return (fraction * (eq.size - 1)).roundToInt().coerceIn(0, eq.size - 1)
        }
        var lastIdx = -1
        detectHorizontalDragGestures(
          onDragStart = { offset ->
            val idx = indexFor(offset.x)
            lastIdx = idx
            haptics.play(FluidHapticEvent.Tick)
            latestOnScrub?.invoke(idx)
          },
          onHorizontalDrag = { change, _ ->
            change.consume()
            val idx = indexFor(change.position.x)
            if (idx != lastIdx) {
              lastIdx = idx
              latestOnScrub?.invoke(idx)
            }
          },
          onDragEnd = { lastIdx = -1 },
          onDragCancel = { lastIdx = -1 },
        )
      }
      .pointerInput(eq.size, gutterLeftPx) {
        fun indexFor(x: Float): Int {
          val plotWidth = (size.width - gutterLeftPx).coerceAtLeast(1f)
          val fraction = ((x - gutterLeftPx) / plotWidth).coerceIn(0f, 1f)
          return (fraction * (eq.size - 1)).roundToInt().coerceIn(0, eq.size - 1)
        }
        detectTapGestures(
          onTap = { offset ->
            haptics.play(FluidHapticEvent.Tick)
            latestOnScrub?.invoke(indexFor(offset.x))
          },
        )
      }
  } else {
    Modifier
  }

  Canvas(
    modifier = modifier
      .fillMaxWidth()
      .height(height)
      .then(scrubModifier)
      .graphicsLayer(),
  ) {
    val gutterLeft = 30.dp.toPx()
    val gutterBottom = if (timeLabels.isEmpty()) 4.dp.toPx() else 18.dp.toPx()
    val plotWidth = size.width - gutterLeft
    val plotHeight = size.height - gutterBottom
    if (eq.isEmpty() || plotWidth <= 0f) return@Canvas

    val buckets = max(1, min(eq.size, (plotWidth / 2f).toInt()))
    scratch.ensureBuckets(buckets)
    val bEq = scratch.bEq
    val bMax = scratch.bMax
    val bMin = scratch.bMin

    for (b in 0 until buckets) {
      val from = (b.toLong() * eq.size / buckets).toInt()
      val to = max(from + 1, ((b + 1).toLong() * eq.size / buckets).toInt())
      var power = 0.0
      var count = 0
      var hi = Float.NaN
      var lo = Float.NaN
      for (i in from until min(to, eq.size)) {
        val v = eq[i]
        if (!v.isNaN()) {
          power += dbToPower(v.toDouble())
          count++
        }
        val top = max?.getOrNull(i)?.takeUnless { it.isNaN() } ?: v
        val bottom = min?.getOrNull(i)?.takeUnless { it.isNaN() } ?: v
        if (!top.isNaN() && (hi.isNaN() || top > hi)) hi = top
        if (!bottom.isNaN() && (lo.isNaN() || bottom < lo)) lo = bottom
      }
      bEq[b] = if (count > 0) powerToDb(power / count).toFloat() else Float.NaN
      bMax[b] = hi
      bMin[b] = lo
    }

    var dataLo = Float.POSITIVE_INFINITY
    var dataHi = Float.NEGATIVE_INFINITY
    for (b in 0 until buckets) {
      if (!bMin[b].isNaN()) dataLo = min(dataLo, bMin[b])
      if (!bMax[b].isNaN()) dataHi = max(dataHi, bMax[b])
    }
    if (dataLo.isInfinite() || dataHi.isInfinite()) return@Canvas
    var lo = floor((dataLo - 3f) / 10f) * 10f
    var hi = ceil((dataHi + 3f) / 10f) * 10f
    if (hi - lo < 30f) {
      val mid = (hi + lo) / 2f
      lo = floor((mid - 15f) / 10f) * 10f
      hi = lo + 30f
    }
    fun y(db: Float) = plotHeight - (db - lo) / (hi - lo) * plotHeight
    fun x(index: Int) = gutterLeft + if (buckets == 1) plotWidth / 2f else index * plotWidth / (buckets - 1)

    val step = if (hi - lo > 60f) 20 else 10
    var level = (ceil(lo / step) * step).toInt()
    while (level <= hi) {
      val yy = y(level.toFloat())
      drawLine(gridColor, Offset(gutterLeft, yy), Offset(size.width, yy), 1.dp.toPx())
      val text = measurer.measure(level.toString(), labelStyle)
      drawText(text, topLeft = Offset(0f, (yy - text.size.height / 2f).coerceIn(0f, plotHeight - text.size.height)))
      level += step
    }
    for ((threshold, color) in listOf(CautionDb to palette.caution, DangerDb to palette.danger)) {
      val t = threshold.toFloat()
      if (t in lo..hi) {
        drawLine(
          color = color.copy(alpha = 0.7f),
          start = Offset(gutterLeft, y(t)),
          end = Offset(size.width, y(t)),
          strokeWidth = 1.5.dp.toPx(),
          pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())),
        )
      }
    }

    if (max != null || min != null) {
      val band = scratch.bandPath
      band.rewind()
      var open = false
      for (b in 0 until buckets) {
        if (bMax[b].isNaN()) continue
        if (!open) band.moveTo(x(b), y(bMax[b])) else band.lineTo(x(b), y(bMax[b]))
        open = true
      }
      for (b in buckets - 1 downTo 0) {
        if (bMin[b].isNaN()) continue
        band.lineTo(x(b), y(bMin[b]))
      }
      if (open) {
        band.close()
        drawPath(band, bandColor)
      }
    }

    val line = scratch.linePath
    val fill = scratch.fillPath
    line.rewind()
    fill.rewind()
    var started = false
    var lastX = 0f
    var firstX = 0f
    for (b in 0 until buckets) {
      val v = bEq[b]
      if (v.isNaN()) continue
      val px = x(b)
      val py = y(v)
      if (!started) {
        line.moveTo(px, py)
        fill.moveTo(px, plotHeight)
        fill.lineTo(px, py)
        firstX = px
        started = true
      } else {
        line.lineTo(px, py)
        fill.lineTo(px, py)
      }
      lastX = px
    }
    if (started) {
      fill.lineTo(lastX, plotHeight)
      fill.lineTo(firstX, plotHeight)
      fill.close()
      drawPath(
        fill,
        Brush.verticalGradient(listOf(lineColor.copy(alpha = 0.18f), lineColor.copy(alpha = 0f)), endY = plotHeight),
      )
      drawPath(line, lineColor, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }

    // Interactive scrub indicator: hairline + halo dot seated directly on the plotted bucket curve.
    if (scrubIndex != null && scrubIndex in eq.indices) {
      val bucketIdx = ((scrubIndex.toLong() * buckets) / eq.size).toInt().coerceIn(0, buckets - 1)
      val sx = x(bucketIdx)
      drawLine(
        color = lineColor.copy(alpha = 0.7f),
        start = Offset(sx, 0f),
        end = Offset(sx, plotHeight),
        strokeWidth = 1.5.dp.toPx(),
      )
      val sv = bEq[bucketIdx].takeUnless { it.isNaN() } ?: eq[scrubIndex]
      if (!sv.isNaN()) {
        val sy = y(sv).coerceIn(0f, plotHeight)
        val dotColor = palette.colorFor(sv.toDouble())
        drawCircle(color = dotColor.copy(alpha = 0.24f), radius = 8.dp.toPx(), center = Offset(sx, sy))
        drawCircle(color = surfaceColor, radius = 4.5.dp.toPx(), center = Offset(sx, sy))
        drawCircle(color = dotColor, radius = 3.2.dp.toPx(), center = Offset(sx, sy))
      }
    }

    for (label in timeLabels) {
      val text = measurer.measure(label.text, labelStyle)
      val cx = gutterLeft + label.fraction * plotWidth
      val left = (cx - text.size.width / 2f).coerceIn(gutterLeft, size.width - text.size.width)
      drawText(text, topLeft = Offset(left, size.height - text.size.height))
    }
  }
}
