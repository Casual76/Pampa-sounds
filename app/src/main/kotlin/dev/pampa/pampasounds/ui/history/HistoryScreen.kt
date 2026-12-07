package dev.pampa.pampasounds.ui.history

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSegmentedControl
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.fluidGlassGroups
import dev.antigravity.fluidengine.ui.fluid.fluidPermissionSource
import dev.antigravity.fluidengine.ui.fluid.icons.Delete
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.GraphicEq
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.antigravity.fluidengine.ui.theme.LocalFluidRouteFront
import dev.pampa.pampasounds.AppContainer
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.data.SessionListItem
import dev.pampa.pampasounds.dsp.dbfsToSpl
import dev.pampa.pampasounds.settings.MeterPreferences
import dev.pampa.pampasounds.ui.MeterController
import dev.pampa.pampasounds.ui.charts.LevelLineChart
import dev.pampa.pampasounds.ui.charts.TimeLabel
import dev.pampa.pampasounds.ui.common.DeleteSessionAlert
import dev.pampa.pampasounds.ui.format.formatDayTitle
import dev.pampa.pampasounds.ui.format.formatDb
import dev.pampa.pampasounds.ui.format.formatDurationWords
import dev.pampa.pampasounds.ui.format.formatHourMinute
import dev.pampa.pampasounds.ui.format.formatPercent
import dev.pampa.pampasounds.ui.format.formatSessionStart
import dev.pampa.pampasounds.ui.format.unitLabel
import dev.pampa.pampasounds.ui.theme.rememberLevelPalette
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Time window shown for the active/last measurement trace. */
enum class TraceRange(@get:StringRes val labelRes: Int, val seconds: Int?) {
  Minute(R.string.history_trace_range_1m, 60),
  FiveMinutes(R.string.history_trace_range_5m, 300),
  Quarter(R.string.history_trace_range_15m, 900),
  Hour(R.string.history_trace_range_1h, 3600),
  All(R.string.history_trace_range_all, null),
}

@Immutable
private data class HistoryMeterSlice(
  val isMeasuring: Boolean = false,
  val sessionId: Long? = null,
  val startedAt: Long = 0L,
  val offsetDb: Double = 0.0,
  val traceSeconds: Int = 0,
)

/** History tab: active/last trace and saved measurement sessions grouped by day. */
@Composable
fun HistoryScreen(
  container: AppContainer,
  meter: MeterController,
  onOpenSession: (Long) -> Unit,
) {
  val engine = container.meterEngine
  val isFront by LocalFluidRouteFront.current
  val locale = fluidFormatLocale()
  // Only collect 1 Hz trace updates while History is visible and STARTED; offscreen tabs do zero snapshot copies.
  val slice = if (isFront) {
    remember(engine) {
      engine.state.map {
        HistoryMeterSlice(
          isMeasuring = it.isMeasuring,
          sessionId = it.sessionId,
          startedAt = it.startedAt,
          offsetDb = it.offsetDb,
          traceSeconds = it.traceSeconds,
        )
      }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = engine.state.value.let {
      HistoryMeterSlice(it.isMeasuring, it.sessionId, it.startedAt, it.offsetDb, it.traceSeconds)
    }).value
  } else {
    val s = engine.state.value
    HistoryMeterSlice(s.isMeasuring, s.sessionId, s.startedAt, s.offsetDb, s.traceSeconds)
  }
  val prefs by container.meterSettings.preferences.collectAsStateWithLifecycle(initialValue = MeterPreferences())
  val sessions by container.sessions.observeFinished().collectAsStateWithLifecycle(initialValue = null)
  val palette = rememberLevelPalette()
  val scope = rememberCoroutineScope()
  var range by rememberSaveable { mutableStateOf(TraceRange.FiveMinutes) }
  var pendingDelete by remember { mutableStateOf<SessionListItem?>(null) }

  val trace = remember(isFront, slice.traceSeconds, prefs.weighting, slice.sessionId) {
    if (isFront) engine.trace.snapshot(prefs.weighting) else null
  }
  val todayTitle = stringResource(R.string.date_today_title)
  val yesterdayTitle = stringResource(R.string.date_yesterday_title)
  val deleteLabel = stringResource(R.string.action_delete)
  val rangeLabels = TraceRange.entries.associateWith { stringResource(it.labelRes) }

  val subtitle = sessions?.let { list ->
    if (list.isEmpty()) stringResource(R.string.history_subtitle_empty)
    else pluralStringResource(R.plurals.history_subtitle_count, list.size, list.size)
  }

  FluidScreen(
    title = stringResource(R.string.history_title),
    subtitle = subtitle,
    ambient = remember { FluidAmbient(tone = FluidHeroTone.SecondaryToTertiary) },
  ) {
    if (trace != null && trace.size >= 2) {
      item(key = "live-header") {
        FluidSectionHeader(
          title = stringResource(if (slice.isMeasuring) R.string.history_live_header_measuring else R.string.history_live_header_last),
          detail = stringResource(R.string.history_live_detail, prefs.weighting.unitLabel()),
        )
      }
      item(key = "live") {
        FluidCard(glass = true) {
          FluidSegmentedControl(
            options = TraceRange.entries,
            selected = range,
            onSelect = { range = it },
            modifier = Modifier.fillMaxWidth(),
            label = { rangeLabels.getValue(it) },
          )
          val count = range.seconds?.coerceAtMost(trace.size) ?: trace.size
          val from = trace.size - count
          val offset = slice.offsetDb
          fun sliceArray(source: FloatArray) = FloatArray(count) { dbfsToSpl(source[from + it], offset) }
          val startMillis = slice.startedAt + from * 1000L
          val endMillis = slice.startedAt + trace.size * 1000L
          LevelLineChart(
            eq = sliceArray(trace.eq),
            max = sliceArray(trace.max),
            min = sliceArray(trace.min),
            palette = palette,
            timeLabels = listOf(
              TimeLabel(0f, formatHourMinute(startMillis, locale = locale)),
              TimeLabel(1f, if (slice.isMeasuring) stringResource(R.string.label_now) else formatHourMinute(endMillis, locale = locale)),
            ),
          )
          Text(
            text = stringResource(R.string.history_live_caption),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }

    val list = sessions
    when {
      list == null -> Unit
      list.isEmpty() -> item(key = "empty") {
        FluidCard(glass = true) {
          FluidEmptyState(
            title = stringResource(R.string.history_empty_title),
            detail = stringResource(R.string.history_empty_detail),
          )
          if (!slice.isMeasuring) {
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
      else -> {
        val byDay = list.groupBy { dayOf(it.session.startedAt) }
        byDay.forEach { (day, items) ->
          item(key = "day-$day") {
            FluidSectionHeader(title = formatDayTitle(day, todayTitle, yesterdayTitle, locale = locale))
          }
          fluidGlassGroups(items, key = "group-$day") { entry ->
            val offset = entry.session.offsetDb
            val leq = entry.leqA?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() }
            val max = entry.maxA?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() }
            val dose = entry.session.doseNiosh?.takeIf { it >= 1 }
            FluidListRow(
              title = entry.session.name ?: formatSessionStart(entry.session.startedAt),
              subtitle = stringResource(
                R.string.history_row_subtitle,
                formatDurationWords(entry.session.durationSeconds),
                formatDb(leq, locale = locale),
              ),
              meta = if (dose != null) {
                stringResource(R.string.history_row_meta_dose, formatDb(max, locale = locale), formatPercent(dose, locale))
              } else {
                stringResource(R.string.history_row_meta, formatDb(max, locale = locale))
              },
              tone = leq?.let { palette.toneFor(it) } ?: FluidTone.Neutral,
              leading = { Icon(FluidIcons.GraphicEq, contentDescription = null) },
              onClick = { onOpenSession(entry.session.id) },
              contextActions = {
                listOf(
                  FluidContextAction(deleteLabel, FluidIcons.Delete, destructive = true) { pendingDelete = entry },
                )
              },
            )
          }
        }
      }
    }
  }

  pendingDelete?.let { item ->
    val displayName = item.session.name ?: formatSessionStart(item.session.startedAt)
    DeleteSessionAlert(
      message = stringResource(R.string.delete_session_message_named, displayName),
      onDismiss = { pendingDelete = null },
      onConfirm = {
        pendingDelete = null
        scope.launch { container.sessions.delete(item.session.id) }
      },
    )
  }
}

private fun dayOf(epochMillis: Long): LocalDate =
  Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate()
