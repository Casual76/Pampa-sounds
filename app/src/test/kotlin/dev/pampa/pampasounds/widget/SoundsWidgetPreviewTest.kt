package dev.pampa.pampasounds.widget

import android.content.Context
import android.text.TextUtils
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.widget.EngineWidgetMetrics
import dev.antigravity.fluidengine.widget.engineWidgetIsDark
import dev.antigravity.fluidengine.widget.resolveEngineWidgetLayout
import dev.pampa.pampasounds.R
import dev.pampa.pampasounds.audio.MeterService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies Pampa Sounds widget launcher layouts (`previewLayout` + neutral `initialLayout`),
 * Glance vertical/horizontal height budgets across 100%–200% font scales, dark theme rules,
 * and Android 16 Live Update chip length guarantees.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SoundsWidgetPreviewTest {

  @Test
  fun `launcher previewLayout and neutral initialLayout inflate cleanly as RemoteViews with ellipsized single-line text`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val parent = FrameLayout(context)

    val preview = RemoteViews(context.packageName, R.layout.widget_sounds_preview).apply(context, parent)
    assertNotNull(preview)
    val pTitle = preview.findViewById<TextView>(R.id.widget_preview_title)
    val pValue = preview.findViewById<TextView>(R.id.widget_preview_value)
    val pSub = preview.findViewById<TextView>(R.id.widget_preview_subtitle)
    for (tv in listOf(pTitle, pValue, pSub)) {
      assertNotNull(tv)
      assertEquals(1, tv.maxLines)
      assertEquals(TextUtils.TruncateAt.END, tv.ellipsize)
    }

    val initial = RemoteViews(context.packageName, R.layout.widget_sounds_initial).apply(context, parent)
    assertNotNull(initial)
    val iTitle = initial.findViewById<TextView>(R.id.widget_initial_title)
    val iValue = initial.findViewById<TextView>(R.id.widget_initial_value)
    val iSub = initial.findViewById<TextView>(R.id.widget_initial_subtitle)
    for (tv in listOf(iTitle, iValue, iSub)) {
      assertNotNull(tv)
      assertEquals(1, tv.maxLines)
      assertEquals(TextUtils.TruncateAt.END, tv.ellipsize)
    }
    // Initial placeholder must never pretend a fake live decibel measurement (54.2).
    assertFalse(iValue.text.toString().contains("54"))
    assertTrue(iValue.text.toString().contains("—"))
  }

  @Test
  fun `widget layout budget never overflows height across 2x2, 4x2, 4x4 and 200 percent font scale`() {
    val sizes = listOf(
      DpSize(130.dp, 130.dp),
      DpSize(158.dp, 158.dp),
      DpSize(338.dp, 158.dp),
      DpSize(338.dp, 354.dp),
    )
    for (size in sizes) {
      for (fontScale in listOf(1f, 1.3f, 2f)) {
        val layout = resolveEngineWidgetLayout(size, hasFooter = false, maxRows = 3, fontScale = fontScale)
        val budget = computeSoundsWidgetBudget(size, layout, fontScale = fontScale)
        val headerH = if (layout.compact) EngineWidgetMetrics.CompactHeaderHeight else EngineWidgetMetrics.HeaderHeight
        val bodyH = (size.height - layout.padding * 2 - headerH - EngineWidgetMetrics.Gap).coerceAtLeast(0.dp)
        val rowH = (if (layout.compact) EngineWidgetMetrics.CompactRowHeight else EngineWidgetMetrics.RowHeight) * fontScale
        val rowsH = rowH * budget.detailRows

        if (budget.sideBySide) {
          assertTrue("Side-by-side gauge exceeded body height at $size x $fontScale", budget.gaugeSize <= bodyH + 1.dp)
          assertTrue("Side-by-side rows exceeded body height at $size x $fontScale", rowsH <= bodyH + 1.dp)
        } else if (budget.detailRows > 0) {
          val stacked = budget.gaugeSize + EngineWidgetMetrics.Gap + rowsH
          assertTrue("Stacked gauge+rows ($stacked) exceeded body ($bodyH) at $size x $fontScale", stacked <= bodyH + 1.dp)
        } else {
          assertTrue("Compact gauge exceeded body height at $size x $fontScale", budget.gaugeSize <= maxOf(bodyH, 56.dp))
        }
      }
    }

    // Verify dark theme resolution follows Fluid Engine rules.
    assertTrue(engineWidgetIsDark(EngineSettings(themeMode = ThemeMode.DARK), launcherIsDark = false))
    assertFalse(engineWidgetIsDark(EngineSettings(themeMode = ThemeMode.LIGHT), launcherIsDark = true))
    assertTrue(engineWidgetIsDark(EngineSettings(themeMode = ThemeMode.SYSTEM), launcherIsDark = true))
    assertFalse(engineWidgetIsDark(EngineSettings(themeMode = ThemeMode.SYSTEM), launcherIsDark = false))
  }

  @Test
  fun `Live Update status-bar chip stays strictly within 6 characters across all readings`() {
    val samples = listOf(-120.0, -45.2, 0.0, 54.6, 99.4, 100.0, 128.4, Double.NaN, Double.POSITIVE_INFINITY)
    for (db in samples) {
      val chip = MeterService.formatLiveChip(db, fallback = "LIVE")
      assertTrue("Chip '$chip' for $db exceeded 6 chars", chip.length <= 6)
      assertTrue("Chip for $db was empty", chip.isNotEmpty())
    }
    assertEquals("55 dB", MeterService.formatLiveChip(54.6))
    assertEquals("105 dB", MeterService.formatLiveChip(105.2))
    assertEquals("-45 dB", MeterService.formatLiveChip(-45.2))
    assertEquals("-105dB", MeterService.formatLiveChip(-105.2))
    assertEquals("LIVE", MeterService.formatLiveChip(Double.NaN))
  }
}
