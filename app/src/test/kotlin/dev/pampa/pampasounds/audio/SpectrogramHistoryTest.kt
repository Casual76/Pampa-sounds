package dev.pampa.pampasounds.audio

import dev.pampa.pampasounds.dsp.SpectrumFrame
import dev.pampa.pampasounds.dsp.ThirdOctave
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectrogramHistoryTest {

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
  fun `row frequencies increase strictly logarithmically between 20 Hz and Nyquist`() {
    val history = SpectrogramHistory(sampleRate = 48_000, fftSize = 1024, columns = 4, rows = 16)
    assertEquals(20.0, history.minHz, 1e-6)
    assertEquals(20_000.0, history.maxHz, 1e-6)
    for (i in 1 until history.rows) {
      assertTrue(history.rowFrequencies[i] > history.rowFrequencies[i - 1])
    }
  }

  @Test
  fun `ring buffer returns oldest to newest columns after wraparound`() {
    val columns = 4
    val rows = 8
    val history = SpectrogramHistory(sampleRate = 48_000, fftSize = 1024, columns = columns, rows = rows)
    val out = FloatArray(columns * rows)

    history.copyChronological(out)
    assertEquals(SpectrogramHistory.SILENT, out[0], 1e-4f)

    // Push 6 frames into a 4-column ring buffer -> columns should hold frames 2, 3, 4, 5 (-60, -50, -40, -30)
    val levels = listOf(-80f, -70f, -60f, -50f, -40f, -30f)
    levels.forEach { history.push(flatFrame(it)) }
    assertEquals(6L, history.written)

    history.copyChronological(out)
    assertEquals(-60f, out[0 * rows], 1e-3f)
    assertEquals(-50f, out[1 * rows], 1e-3f)
    assertEquals(-40f, out[2 * rows], 1e-3f)
    assertEquals(-30f, out[3 * rows], 1e-3f)
  }
}
