package dev.pampa.pampasounds.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalSize
import androidx.glance.action.actionStartActivity
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.width
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.storage.EngineSettingsStore
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeThreshold
import dev.antigravity.fluidengine.widget.EngineWidgetActionButton
import dev.antigravity.fluidengine.widget.EngineWidgetGauge
import dev.antigravity.fluidengine.widget.EngineWidgetGroup
import dev.antigravity.fluidengine.widget.EngineWidgetHairline
import dev.antigravity.fluidengine.widget.EngineWidgetHeader
import dev.antigravity.fluidengine.widget.EngineWidgetLayout
import dev.antigravity.fluidengine.widget.EngineWidgetMessage
import dev.antigravity.fluidengine.widget.EngineWidgetMetrics
import dev.antigravity.fluidengine.widget.EngineWidgetRow
import dev.antigravity.fluidengine.widget.EngineWidgetSurface
import dev.antigravity.fluidengine.widget.EngineWidgetTone
import dev.antigravity.fluidengine.widget.engineWidgetPalette
import dev.antigravity.fluidengine.widget.resolveEngineWidgetLayout
import dev.pampa.pampasounds.MainActivity
import dev.pampa.pampasounds.PampaSoundsApp
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.audio.MeterState
import dev.pampa.pampasounds.data.SessionListItem
import dev.pampa.pampasounds.dsp.DoseCriterion
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.TimeWeighting
import dev.pampa.pampasounds.dsp.dbfsToSpl
import dev.pampa.pampasounds.settings.MeterPreferences
import dev.pampa.pampasounds.ui.format.formatDb
import dev.pampa.pampasounds.ui.format.formatDurationWords
import dev.pampa.pampasounds.ui.format.formatPercent
import dev.pampa.pampasounds.ui.format.formatSessionStart
import dev.pampa.pampasounds.ui.format.isRawDbfsSession
import dev.pampa.pampasounds.ui.format.unitLabel
import dev.pampa.pampasounds.ui.theme.CautionDb
import dev.pampa.pampasounds.ui.theme.DangerDb
import dev.pampa.pampasounds.ui.theme.PampaSoundsBrand
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** Pure, immutable snapshot rendered by [SoundsWidgetContent] (both on the Home screen and in `FluidWidgetShowcase`). */
data class SoundsWidgetSnapshot(
  val isLive: Boolean,
  val primaryDb: Double?,
  val maxDb: Double?,
  val maxIsSlow: Boolean,
  val dosePercent: Double?,
  val unitLabel: String,
  val sessionTitle: String?,
  val sessionDuration: String?,
  val criterionLabel: String,
  val isRawDbfs: Boolean = false,
) {
  companion object {
    /** Representative sample snapshot for `FluidWidgetShowcase` previews. */
    fun sample(context: Context): SoundsWidgetSnapshot = SoundsWidgetSnapshot(
      isLive = false,
      primaryDb = 54.2,
      maxDb = 68.5,
      maxIsSlow = false,
      dosePercent = 1.4,
      unitLabel = FrequencyWeighting.A.unitLabel(),
      sessionTitle = context.getString(R.string.widget_preview_sample_detail),
      sessionDuration = "12 min",
      criterionLabel = context.getString(R.string.live_dose_niosh),
    )

    fun fromState(
      context: Context,
      meterState: MeterState,
      latest: SessionListItem?,
      prefs: MeterPreferences,
    ): SoundsWidgetSnapshot {
      val systemLocale = context.resources.configuration.locales.let { if (it.isEmpty) null else it[0] }
      val locale = FluidLanguage.of(context).formatLocale(systemLocale)
      val isOsha = prefs.doseCriterion == DoseCriterion.Osha
      val criterionLabel = context.getString(if (isOsha) R.string.live_dose_osha else R.string.live_dose_niosh)
      val w = prefs.weighting.ordinal
      val t = prefs.timeWeighting.ordinal

      if (meterState.isMeasuring) {
        val offset = meterState.offsetDb
        val liveNow = meterState.tick?.let {
          dbfsToSpl(if (prefs.timeWeighting == TimeWeighting.Fast) it.fastDb[w] else it.slowDb[w], offset)
        }?.takeUnless { it.isNaN() }
        val liveMax = meterState.summary?.maxDb?.get(w)?.get(t)?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() }
        val dose = if (isOsha) meterState.doseOsha else meterState.doseNiosh
        return SoundsWidgetSnapshot(
          isLive = true,
          primaryDb = liveNow,
          maxDb = liveMax,
          maxIsSlow = prefs.timeWeighting == TimeWeighting.Slow,
          dosePercent = dose,
          unitLabel = prefs.weighting.unitLabel(),
          sessionTitle = context.getString(R.string.widget_status_live),
          sessionDuration = formatDurationWords(meterState.traceSeconds.toDouble()),
          criterionLabel = criterionLabel,
        )
      }

      if (latest == null) {
        return SoundsWidgetSnapshot(
          isLive = false,
          primaryDb = null,
          maxDb = null,
          maxIsSlow = false,
          dosePercent = null,
          unitLabel = FrequencyWeighting.A.unitLabel(),
          sessionTitle = null,
          sessionDuration = null,
          criterionLabel = criterionLabel,
        )
      }

      val offset = latest.session.offsetDb
      val rawDbfs = isRawDbfsSession(latest.session.source, offset)
      val leq = latest.leqA?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() }
      val max = latest.maxA?.let { dbfsToSpl(it, offset) }?.takeUnless { it.isNaN() }
      val dose = if (isOsha) latest.session.doseOsha else latest.session.doseNiosh
      val title = latest.session.name ?: formatSessionStart(
        epochMillis = latest.session.startedAt,
        todayLabel = context.getString(R.string.date_today),
        yesterdayLabel = context.getString(R.string.date_yesterday),
        locale = locale,
      )
      return SoundsWidgetSnapshot(
        isLive = false,
        primaryDb = leq,
        maxDb = max,
        maxIsSlow = false,
        dosePercent = dose,
        unitLabel = FrequencyWeighting.A.unitLabel(rawDbfs = rawDbfs),
        sessionTitle = title,
        sessionDuration = formatDurationWords(latest.session.durationSeconds),
        criterionLabel = criterionLabel,
        isRawDbfs = rawDbfs,
      )
    }

    suspend fun load(context: Context): SoundsWidgetSnapshot {
      val app = context.applicationContext as? PampaSoundsApp ?: return sample(context)
      val container = app.container
      val prefs = container.meterSettings.preferences.first()
      val meterState = container.meterEngine.state.value
      val latest = container.sessions.latestFinished()
      return fromState(context, meterState, latest, prefs)
    }

    /** Reactive, 1 Hz throttled flow observed inside `provideContent` so live Glance sessions never go stale. */
    fun observe(context: Context): Flow<SoundsWidgetSnapshot> {
      val app = context.applicationContext as? PampaSoundsApp ?: return flowOf(sample(context))
      val container = app.container
      val throttledMeter = container.meterEngine.state
        .distinctUntilChanged { old, new ->
          old.isMeasuring == new.isMeasuring &&
            old.sessionId == new.sessionId &&
            old.traceSeconds == new.traceSeconds &&
            (old.tick != null) == (new.tick != null) &&
            old.offsetDb == new.offsetDb
        }
      val latestFlow = container.sessions.observeFinished()
        .map { it.firstOrNull() }
        .distinctUntilChanged()
      return combine(throttledMeter, latestFlow, container.meterSettings.preferences) { state, latest, prefs ->
        fromState(context, state, latest, prefs)
      }.distinctUntilChanged()
    }
  }
}

/** Pure, unit-testable layout budget for [SoundsWidgetContent] subtracting header, padding, and gauge before sizing rows. */
internal data class SoundsWidgetBudget(
  val gaugeSize: Dp,
  val sideBySide: Boolean,
  val detailRows: Int,
)

internal fun computeSoundsWidgetBudget(
  size: DpSize,
  layout: EngineWidgetLayout,
  fontScale: Float = 1f,
): SoundsWidgetBudget {
  val headerH = if (layout.compact) EngineWidgetMetrics.CompactHeaderHeight else EngineWidgetMetrics.HeaderHeight
  val bodyW = (size.width - layout.padding * 2).coerceAtLeast(48.dp)
  val bodyH = (size.height - layout.padding * 2 - headerH - EngineWidgetMetrics.Gap).coerceAtLeast(48.dp)
  val rowH = (if (layout.compact) EngineWidgetMetrics.CompactRowHeight else EngineWidgetMetrics.RowHeight) *
    fontScale.coerceAtLeast(1f)

  if (layout.compact) {
    val gauge = minOf(bodyW, bodyH).coerceIn(56.dp, 94.dp)
    return SoundsWidgetBudget(gaugeSize = gauge, sideBySide = false, detailRows = 0)
  }

  if (size.height < 220.dp) {
    // Medium (4x2): gauge beside detail rows; constrain gauge strictly inside bodyH so it never clips.
    val gauge = minOf(bodyH, bodyW * 0.34f, 84.dp).coerceAtLeast(52.dp)
    val rows = (bodyH.value / rowH.value).toInt().coerceIn(0, minOf(2, layout.rowLimit))
    return SoundsWidgetBudget(gaugeSize = gauge, sideBySide = true, detailRows = rows)
  }

  // Large (4x4): gauge over detail rows; subtract gauge + gap BEFORE counting how many rows fit!
  val gauge = minOf(bodyW * 0.45f, bodyH * 0.42f, 108.dp).coerceAtLeast(64.dp)
  val remainingForRows = (bodyH - gauge - EngineWidgetMetrics.Gap).coerceAtLeast(0.dp)
  val rows = (remainingForRows.value / rowH.value).toInt().coerceIn(0, layout.rowLimit)
  return SoundsWidgetBudget(gaugeSize = gauge, sideBySide = false, detailRows = rows)
}

private data class WidgetDetailRow(
  val title: String,
  val subtitle: String?,
  val trailing: String,
  val tone: EngineWidgetTone,
)

/**
 * Shared Glance widget UI rendered by [SoundsGlanceWidget] on the Home screen AND by
 * `FluidWidgetPreview.Glance` inside Settings' `FluidWidgetShowcase`.
 */
@Composable
fun SoundsWidgetContent(
  context: Context,
  snapshot: SoundsWidgetSnapshot,
  settings: EngineSettings,
) {
  val size = LocalSize.current
  val fontScale = context.resources.configuration.fontScale.coerceAtLeast(1f)
  val palette = engineWidgetPalette(context, settings, PampaSoundsBrand)
  val layout = resolveEngineWidgetLayout(size, hasFooter = false, maxRows = 3, fontScale = fontScale)
  val budget = computeSoundsWidgetBudget(size, layout, fontScale = fontScale)
  val systemLocale = context.resources.configuration.locales.let { if (it.isEmpty) null else it[0] }
  val locale = FluidLanguage.of(context).formatLocale(systemLocale)
  val openApp = actionStartActivity<MainActivity>()

  val thresholds = if (snapshot.isRawDbfs) {
    emptyList()
  } else {
    listOf(
      FluidGaugeThreshold(CautionDb.toFloat(), label = context.getString(R.string.live_gauge_threshold_caution)),
      FluidGaugeThreshold(DangerDb.toFloat(), label = context.getString(R.string.live_gauge_threshold_danger)),
    )
  }
  val gaugeRange = if (snapshot.isRawDbfs) -100f..0f else 20f..120f
  val gaugeMinText = if (snapshot.isRawDbfs) "-100" else "20"
  val gaugeMaxText = if (snapshot.isRawDbfs) "0" else "120"

  val headerSubtitle = when {
    snapshot.isLive -> context.getString(R.string.widget_status_live)
    snapshot.primaryDb != null -> context.getString(R.string.widget_status_last)
    else -> null
  }
  val isDanger = !snapshot.isRawDbfs && (snapshot.primaryDb ?: 0.0) >= DangerDb

  EngineWidgetSurface(palette = palette, layout = layout, onClick = openApp) {
    EngineWidgetHeader(
      title = context.getString(if (layout.compact) R.string.widget_title_short else R.string.app_name),
      subtitle = headerSubtitle,
      subtitleIsWarning = isDanger,
      palette = palette,
      layout = layout,
      trailing = {
        EngineWidgetActionButton(
          icon = R.drawable.ic_widget_open,
          contentDescription = context.getString(R.string.widget_open_cd),
          action = openApp,
          palette = palette,
          layout = layout,
        )
      },
    )

    Spacer(GlanceModifier.height(EngineWidgetMetrics.Gap))

    val db = snapshot.primaryDb
    if (db == null) {
      val msgTitle = if (snapshot.isLive) {
        context.getString(R.string.meter_notification_starting_title)
      } else {
        context.getString(R.string.widget_empty_title)
      }
      val msgDetail = if (snapshot.isLive) {
        context.getString(R.string.meter_notification_starting_text)
      } else {
        context.getString(R.string.widget_empty_detail)
      }
      EngineWidgetMessage(
        message = msgTitle,
        detail = msgDetail,
        icon = R.drawable.ic_stat_meter,
        tone = palette.primaryTone,
        palette = palette,
        layout = layout,
      )
      return@EngineWidgetSurface
    }

    val valueText = formatDb(db, locale = locale)
    val gaugeTone = when {
      snapshot.isRawDbfs -> palette.primaryTone.content
      db >= DangerDb -> palette.dangerTone.content
      db >= CautionDb -> palette.warningTone.content
      else -> palette.successTone.content
    }

    val rows = if (budget.detailRows <= 0) {
      emptyList()
    } else {
      buildList {
        snapshot.sessionTitle?.let { title ->
          add(
            WidgetDetailRow(
              title = title,
              subtitle = snapshot.sessionDuration,
              trailing = "$valueText ${snapshot.unitLabel}",
              tone = when {
                snapshot.isRawDbfs -> palette.primaryTone
                db >= DangerDb -> palette.dangerTone
                db >= CautionDb -> palette.warningTone
                else -> palette.primaryTone
              },
            ),
          )
        }
        snapshot.maxDb?.let { maxVal ->
          add(
            WidgetDetailRow(
              title = context.getString(if (snapshot.maxIsSlow) R.string.widget_row_max_slow else R.string.widget_row_max),
              subtitle = null,
              trailing = "${formatDb(maxVal, locale = locale)} ${snapshot.unitLabel}",
              tone = when {
                snapshot.isRawDbfs -> palette.secondaryTone
                maxVal >= DangerDb -> palette.dangerTone
                maxVal >= CautionDb -> palette.warningTone
                else -> palette.secondaryTone
              },
            ),
          )
        }
        snapshot.dosePercent?.let { doseVal ->
          add(
            WidgetDetailRow(
              title = context.getString(R.string.widget_row_dose),
              subtitle = snapshot.criterionLabel,
              trailing = formatPercent(doseVal, locale),
              tone = if (doseVal >= 100.0) palette.dangerTone else palette.neutralTone,
            ),
          )
        }
      }.take(budget.detailRows)
    }

    when {
      budget.sideBySide && rows.isNotEmpty() -> {
        Row(
          modifier = GlanceModifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          EngineWidgetGauge(
            value = db.toFloat(),
            range = gaugeRange,
            palette = palette,
            layout = layout,
            valueText = valueText,
            style = FluidGaugeStyle.Arc,
            label = snapshot.unitLabel,
            thresholds = thresholds,
            tone = gaugeTone,
            size = budget.gaugeSize,
          )
          Spacer(GlanceModifier.width(EngineWidgetMetrics.Gap))
          Column(modifier = GlanceModifier.defaultWeight()) {
            EngineWidgetGroup(palette = palette) {
              rows.forEachIndexed { i, row ->
                if (i > 0) EngineWidgetHairline(palette, layout)
                EngineWidgetRow(
                  title = row.title,
                  subtitle = row.subtitle,
                  trailing = row.trailing,
                  icon = R.drawable.ic_stat_meter,
                  tone = row.tone,
                  palette = palette,
                  layout = layout,
                  onClick = openApp,
                )
              }
            }
          }
        }
      }
      rows.isNotEmpty() -> {
        Column(
          modifier = GlanceModifier.fillMaxWidth(),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          EngineWidgetGauge(
            value = db.toFloat(),
            range = gaugeRange,
            palette = palette,
            layout = layout,
            valueText = valueText,
            style = FluidGaugeStyle.Arc,
            label = snapshot.unitLabel,
            minText = gaugeMinText,
            maxText = gaugeMaxText,
            thresholds = thresholds,
            tone = gaugeTone,
            size = budget.gaugeSize,
          )
        }
        Spacer(GlanceModifier.height(EngineWidgetMetrics.Gap))
        EngineWidgetGroup(palette = palette) {
          rows.forEachIndexed { i, row ->
            if (i > 0) EngineWidgetHairline(palette, layout)
            EngineWidgetRow(
              title = row.title,
              subtitle = row.subtitle,
              trailing = row.trailing,
              icon = R.drawable.ic_stat_meter,
              tone = row.tone,
              palette = palette,
              layout = layout,
              onClick = openApp,
            )
          }
        }
      }
      else -> {
        Column(
          modifier = GlanceModifier.fillMaxWidth(),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          EngineWidgetGauge(
            value = db.toFloat(),
            range = gaugeRange,
            palette = palette,
            layout = layout,
            valueText = valueText,
            style = FluidGaugeStyle.Arc,
            label = snapshot.unitLabel,
            thresholds = thresholds,
            tone = gaugeTone,
            size = budget.gaugeSize,
          )
        }
      }
    }
  }
}

class SoundsGlanceWidget : GlanceAppWidget() {
  override val sizeMode: SizeMode = SizeMode.Exact

  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val settingsStore = EngineSettingsStore(context)
    val initialSettings = settingsStore.current()
    val initialSnapshot = SoundsWidgetSnapshot.load(context)
    provideContent {
      // Observe settings and throttled live/session state INSIDE provideContent so active Glance sessions
      // recompose immediately when theme, meter preferences, live levels, or saved sessions change.
      val settings by remember { settingsStore.settings }.collectAsState(initial = initialSettings)
      val snapshot by remember { SoundsWidgetSnapshot.observe(context) }.collectAsState(initial = initialSnapshot)
      SoundsWidgetContent(
        context = context,
        snapshot = snapshot,
        settings = settings,
      )
    }
  }
}

class SoundsWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = SoundsGlanceWidget()
}
