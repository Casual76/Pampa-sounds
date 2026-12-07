package dev.pampa.pampasounds.ui.spectrum

import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.SpectrumFrame
import dev.pampa.pampasounds.dsp.ThirdOctave
import dev.pampa.pampasounds.settings.SpectrumMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectrumDisplayStateTest {

  private fun flatFrame(db: Float, sampleRate: Int = 48_000, fftSize: Int = 1024): SpectrumFrame {
    val bins = fftSize / 2 + 1
    return SpectrumFrame(
      sampleRate = sampleRate,
      fftSize = fftSize,
      lineDb = FloatArray(bins) { db },
      bandDb = FloatArray(ThirdOctave.COUNT) { db },
      bandPower = DoubleArray(ThirdOctave.COUNT) { 0.0 },
    )
  }

  @Test
  fun `new session clears previous loud session peaks and ceiling even when hidden during restart`() {
    var clock = 1_000_000_000L
    val holder = SpectrumDisplayHolder(nanoClock = { clock })

    // Session 1: loud room (-10 dBFS + 130 dB offset = 120 dB SPL).
    holder.syncSession(1L)
    holder.ingest(
      frame = flatFrame(db = -10f),
      weighting = FrequencyWeighting.Z,
      offsetDb = 130f,
      mode = SpectrumMode.Lines,
    )
    assertNotNull(holder.linePeak)
    assertTrue("Expected high scale ceiling after loud session, got ${holder.topDb}", holder.topDb >= 120f)
    assertEquals(120f, holder.linePeak!![10], 1e-3f)

    // Session 2 starts while Spectrum tab is hidden: syncSession(2L) clears state immediately.
    holder.syncSession(2L)
    assertNull(holder.meta)
    assertNull(holder.linePeak)
    assertNull(holder.bandPeak)
    assertNull(holder.dominant)
    assertEquals(80f, holder.topDb, 1e-3f)

    // User returns during quiet session 2 (-90 dBFS + 130 dB offset = 40 dB SPL).
    clock += 500_000_000L
    holder.ingest(
      frame = flatFrame(db = -90f),
      weighting = FrequencyWeighting.Z,
      offsetDb = 130f,
      mode = SpectrumMode.Lines,
    )
    assertEquals(40f, holder.linePeak!![10], 1e-3f)
    assertEquals(50f, holder.topDb, 1e-3f)
  }

  @Test
  fun `resetPeaks clears peaks and restores baseline ceiling on weighting or calibration change`() {
    val holder = SpectrumDisplayHolder(nanoClock = { 1_000_000_000L })
    holder.syncSession(1L)
    holder.ingest(flatFrame(-15f), FrequencyWeighting.Z, 130f, SpectrumMode.Bands)
    assertTrue(holder.topDb >= 110f)

    holder.resetPeaks()
    assertNull(holder.linePeak)
    assertNull(holder.bandPeak)
    assertEquals(80f, holder.topDb, 1e-3f)
  }
}
