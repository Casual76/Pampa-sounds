package dev.pampa.pampasounds.ui.format

import dev.pampa.pampasounds.dsp.MusicalNote
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FormatsTest {

  @Test
  fun `formatDb respects locale decimals and handles NaN`() {
    assertEquals("62,4", formatDb(62.4, locale = Locale.ITALY))
    assertEquals("62.4", formatDb(62.4, locale = Locale.US))
    assertEquals("—", formatDb(Double.NaN, locale = Locale.US))
    assertEquals("—", formatDb(null, locale = Locale.ITALY))
  }

  @Test
  fun `formatFrequency respects Italian and English decimal separators`() {
    assertEquals("440 Hz", formatFrequency(440.0, locale = Locale.ITALY))
    assertEquals("1,25 kHz", formatFrequency(1250.0, locale = Locale.ITALY))
    assertEquals("1.25 kHz", formatFrequency(1250.0, locale = Locale.US))
    assertEquals("12.5 kHz", formatFrequency(12_500.0, locale = Locale.US))
  }

  @Test
  fun `formatSampleRateKhz formats integer and fractional kHz per locale`() {
    assertEquals("48 kHz", formatSampleRateKhz(48_000, locale = Locale.ITALY))
    assertEquals("44,1 kHz", formatSampleRateKhz(44_100, locale = Locale.ITALY))
    assertEquals("44.1 kHz", formatSampleRateKhz(44_100, locale = Locale.US))
  }

  @Test
  fun `musical notes use solfege in Italian and scientific letters in English`() {
    val a4Sharp = MusicalNote(midi = 69, cents = 3)
    assertEquals("La4 +3 cent", a4Sharp.label(Locale.ITALY))
    assertEquals("A4 +3 cents", a4Sharp.label(Locale.US))

    val c5Flat1 = MusicalNote(midi = 72, cents = -1)
    assertEquals("Do5 −1 cent", c5Flat1.label(Locale.ITALY))
    assertEquals("C5 −1 cent", c5Flat1.label(Locale.US))

    val e4Exact = MusicalNote(midi = 64, cents = 0)
    assertEquals("Mi4", e4Exact.label(Locale.ITALY))
    assertEquals("E4", e4Exact.label(Locale.US))
  }

  @Test
  fun `formatPercent formats space in Italian and tight symbol in English`() {
    assertEquals("12 %", formatPercent(12.0, Locale.ITALY))
    assertEquals("12%", formatPercent(12.0, Locale.US))
    assertEquals("0,4 %", formatPercent(0.4, Locale.ITALY))
    assertEquals("0.4%", formatPercent(0.4, Locale.US))
    assertEquals("—", formatPercent(Double.NaN, Locale.US))
  }

  @Test
  fun `formatDuration and formatDurationWords handle short and long durations`() {
    assertEquals("0:00", formatDuration(-5, Locale.US))
    assertEquals("12:04", formatDuration(12 * 60 + 4, Locale.US))
    assertEquals("1:02:03", formatDuration(3723, Locale.US))
    assertEquals("38 s", formatDurationWords(38.0))
    assertEquals("14 min", formatDurationWords(14 * 60.0))
    assertEquals("2 h 14 min", formatDurationWords(2 * 3600.0 + 14 * 60.0))
  }

  @Test
  fun `formatSessionStart and formatDayTitle respect today yesterday and locale`() {
    val today = LocalDate.of(2026, 12, 7)
    val todayNoon = today.atTime(11, 42).toInstant(ZoneOffset.UTC).toEpochMilli()
    val yesterdayEve = today.minusDays(1).atTime(23, 10).toInstant(ZoneOffset.UTC).toEpochMilli()
    val oldDate = LocalDate.of(2025, 3, 3).atTime(9, 15).toInstant(ZoneOffset.UTC).toEpochMilli()

    assertEquals("today, 11:42", formatSessionStart(todayNoon, "today", "yesterday", today, Locale.US, ZoneOffset.UTC))
    assertEquals("oggi, 11:42", formatSessionStart(todayNoon, "oggi", "ieri", today, Locale.ITALY, ZoneOffset.UTC))
    assertEquals("yesterday, 23:10", formatSessionStart(yesterdayEve, "today", "yesterday", today, Locale.US, ZoneOffset.UTC))
    assertTrue(formatSessionStart(oldDate, "today", "yesterday", today, Locale.US, ZoneOffset.UTC).endsWith(", 09:15"))

    assertEquals("Today", formatDayTitle(today, "Today", "Yesterday", today, Locale.US))
    assertEquals("Ieri", formatDayTitle(today.minusDays(1), "Oggi", "Ieri", today, Locale.ITALY))

    val absEn = formatSessionStartAbsolute(todayNoon, Locale.US, ZoneOffset.UTC)
    val absIt = formatSessionStartAbsolute(todayNoon, Locale.ITALY, ZoneOffset.UTC)
    assertTrue("Expected year in $absEn", absEn.contains("2026") && absEn.endsWith(", 11:42"))
    assertTrue("Expected year in $absIt", absIt.contains("2026") && absIt.endsWith(", 11:42"))
  }

  @Test
  fun `referenceFor maps decibels to expected bracket`() {
    assertEquals(20, referenceFor(Double.NaN).db)
    assertEquals(20, referenceFor(15.0).db)
    assertEquals(60, referenceFor(58.0).db)
    assertEquals(85, referenceFor(85.0).db)
    assertEquals(120, referenceFor(130.0).db)
  }
}
