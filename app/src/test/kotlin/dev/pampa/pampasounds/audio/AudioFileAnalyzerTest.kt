package dev.pampa.pampasounds.audio

import dev.pampa.pampasounds.data.bands
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.ThirdOctave
import dev.pampa.pampasounds.dsp.dbfsToSpl
import dev.pampa.pampasounds.ui.format.SOURCE_IMPORTED_AUDIO
import dev.pampa.pampasounds.ui.format.SOURCE_IMPORTED_CSV
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioFileAnalyzerTest {

  @Test
  fun `analyzes 16-bit PCM mono 1 kHz sine WAV accurately into calibrated levels and 1kHz band`() {
    val sampleRate = 48_000
    val seconds = 3
    val amplitude = 0.5 // Peak = -6.02 dBFS, RMS = -9.03 dBFS
    val wav = buildPcm16Wav(sampleRate, channels = 1, totalFrames = sampleRate * seconds, freqHz = 1000.0, amplitude = amplitude)

    val imported = AudioFileAnalyzer.analyzeWavStream(
      inputStream = ByteArrayInputStream(wav),
      sessionName = "1kHz Tone",
      offsetDb = 130.0,
      computeDose = true,
      startedAt = 1_700_000_000_000L,
    )

    assertEquals("1kHz Tone", imported.session.name)
    assertEquals(SOURCE_IMPORTED_AUDIO, imported.session.source)
    assertEquals(sampleRate, imported.session.sampleRate)
    assertEquals(3.0, imported.session.durationSeconds, 0.01)
    assertEquals(3, imported.samples.size)
    assertTrue(imported.session.syncId.isNotBlank())
    assertNotNull(imported.session.doseNiosh)
    assertNotNull(imported.session.doseOsha)

    // At 1 kHz, A/C/Z weightings all have ~0 dB gain: expected Leq ≈ -9.03 dBFS (≈ 120.97 dB SPL with +130 offset).
    val aStats = imported.stats.first { it.weighting == FrequencyWeighting.A.ordinal }
    val zStats = imported.stats.first { it.weighting == FrequencyWeighting.Z.ordinal }
    assertNotNull(aStats.leq)
    assertNotNull(zStats.leq)
    assertEquals(-9.03, aStats.leq!!, 0.25)
    assertEquals(-9.03, zStats.leq!!, 0.25)
    assertEquals(120.97, dbfsToSpl(aStats.leq!!, 130.0), 0.25)

    // 1/3-octave band centered at 1000 Hz must be the dominant band!
    val bands = imported.session.bands()
    assertNotNull(bands)
    val dominantIndex = bands!!.indices.maxBy { bands[it] }
    assertEquals(1000.0, ThirdOctave.centers[dominantIndex], 1.0)
  }

  @Test
  fun `analyzes 32-bit IEEE float stereo WAV in raw dBFS without fabricating occupational dose`() {
    val sampleRate = 44_100
    val wav = buildFloat32StereoWav(sampleRate, totalFrames = sampleRate * 2, freqHz = 440.0, amplitude = 0.25f)

    val imported = AudioFileAnalyzer.analyzeWavStream(
      inputStream = ByteArrayInputStream(wav),
      sessionName = "Stereo Float",
      offsetDb = 0.0,
      computeDose = false,
      startedAt = 1_700_000_100_000L,
    )

    assertEquals(2.0, imported.session.durationSeconds, 0.01)
    assertEquals(2, imported.samples.size)
    assertNull(imported.session.doseNiosh)
    assertNull(imported.session.doseOsha)
    // Amplitude 0.25 -> RMS = 0.25/sqrt(2) -> -15.05 dBFS (Z-weighted).
    val zStats = imported.stats.first { it.weighting == FrequencyWeighting.Z.ordinal }
    assertEquals(-15.05, zStats.leq!!, 0.25)
  }

  @Test
  fun `flushes sub-second WAV clips cleanly via LevelProcessor finish`() {
    val sampleRate = 48_000
    val halfSecondFrames = sampleRate / 2 // 0.5 s clip (< 1 s)
    val wav = buildPcm16Wav(sampleRate, channels = 1, totalFrames = halfSecondFrames, freqHz = 1000.0, amplitude = 0.5)

    val imported = AudioFileAnalyzer.analyzeWavStream(
      inputStream = ByteArrayInputStream(wav),
      sessionName = "Short Beep",
      offsetDb = 130.0,
      computeDose = true,
      startedAt = 1_700_000_150_000L,
    )

    assertEquals(0.5, imported.session.durationSeconds, 0.01)
    assertEquals(1, imported.samples.size)
    val aStats = imported.stats.first { it.weighting == FrequencyWeighting.A.ordinal }
    assertNotNull(aStats.leq)
    assertEquals(-9.03, aStats.leq!!, 0.35)
    assertNotNull(aStats.maxFast)
  }

  @Test(expected = EOFException::class)
  fun `rejects truncated WAV data chunk cleanly`() {
    val full = buildPcm16Wav(48_000, channels = 1, totalFrames = 48_000, freqHz = 1000.0, amplitude = 0.5)
    val truncated = full.copyOf(full.size / 2)
    AudioFileAnalyzer.analyzeWavStream(ByteArrayInputStream(truncated), "Truncated", 130.0)
  }

  @Test(expected = IllegalArgumentException::class)
  fun `rejects WAV with inconsistent byteRate`() {
    val wav = buildPcm16Wav(48_000, channels = 1, totalFrames = 48_000, freqHz = 1000.0, amplitude = 0.5)
    // Corrupt byteRate at offset 28..31.
    ByteBuffer.wrap(wav, 28, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(12345)
    AudioFileAnalyzer.analyzeWavStream(ByteArrayInputStream(wav), "Bad ByteRate", 130.0)
  }

  @Test
  fun `sanitizes non-finite float samples in 32-bit float WAV`() {
    val sampleRate = 48_000
    val wav = buildFloat32StereoWav(sampleRate, totalFrames = sampleRate, freqHz = 1000.0, amplitude = 0.5f)
    // Inject NaN and Infinity into the first stereo frame right after the 44-byte header.
    ByteBuffer.wrap(wav, 44, 8).order(ByteOrder.LITTLE_ENDIAN).putFloat(Float.NaN).putFloat(Float.POSITIVE_INFINITY)

    val imported = AudioFileAnalyzer.analyzeWavStream(ByteArrayInputStream(wav), "NaN Float", 0.0, computeDose = false)
    val zStats = imported.stats.first { it.weighting == FrequencyWeighting.Z.ordinal }
    assertNotNull(zStats.leq)
    assertTrue(zStats.leq!!.isFinite())
    assertTrue(imported.session.peakDbfs!!.isFinite())
  }

  @Test
  fun `imports calibrated Pampa Sounds CSV accurately with canonical offset and recomputed dose`() {
    val csv = buildString {
      appendLine("second,time,LAeq,LCeq,LZeq,LAFmax,LAFmin,LCFmax,LZFmax,LZpeak")
      repeat(60) { sec ->
        appendLine("$sec,12:00:${"%02d".format(sec)},85.0,86.0,87.0,88.0,82.0,89.0,90.0,95.0")
      }
    }

    val imported = AudioFileAnalyzer.analyzeCsvStream(
      inputStream = ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)),
      sessionName = "Workshop CSV",
      startedAt = 1_700_000_200_000L,
    )

    assertEquals("Workshop CSV", imported.session.name)
    assertEquals(SOURCE_IMPORTED_CSV, imported.session.source)
    val offset = imported.session.offsetDb
    assertEquals(AudioFileAnalyzer.CSV_IMPORT_OFFSET_DB, offset, 1e-9)
    assertEquals(60.0, imported.session.durationSeconds, 1e-6)
    assertEquals(60, imported.samples.size)
    assertEquals(95.0, dbfsToSpl(imported.session.peakDbfs!!, offset), 0.01)

    val aStats = imported.stats.first { it.weighting == FrequencyWeighting.A.ordinal }
    assertEquals(85.0, dbfsToSpl(aStats.leq!!, offset), 0.05)
    assertEquals(88.0, dbfsToSpl(aStats.maxFast!!, offset), 0.05)
    assertEquals(82.0, dbfsToSpl(aStats.minFast!!, offset), 0.05)
    // 1 minute at 85 dB(A) = 1/480 of 8-hour NIOSH limit (~0.208%).
    assertEquals(100.0 / 480.0, imported.session.doseNiosh!!, 0.05)
  }

  @Test
  fun `CSV with only LCeq leaves A-weighted stats and occupational dose null instead of fabricating them`() {
    val csv = "second,LCeq\n0,78.0\n1,80.0\n2,82.0\n"
    val imported = AudioFileAnalyzer.analyzeCsvStream(
      inputStream = ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)),
      sessionName = "C-Only CSV",
      startedAt = 1_700_000_300_000L,
    )
    assertNull(imported.session.doseNiosh)
    assertNull(imported.session.doseOsha)
    assertNull(imported.session.peakDbfs)
    val aStats = imported.stats.first { it.weighting == FrequencyWeighting.A.ordinal }
    val cStats = imported.stats.first { it.weighting == FrequencyWeighting.C.ordinal }
    assertNull(aStats.leq)
    assertNotNull(cStats.leq)
    // No LCFmax/LCFmin columns were present -> extrema and Fast percentiles must stay honest nulls.
    assertNull(cStats.maxFast)
    assertNull(cStats.minFast)
    assertNull(cStats.l10)
  }

  @Test(expected = IllegalArgumentException::class)
  fun `rejects CSV with duplicate second indices`() {
    val csv = "second,LAeq\n0,65.0\n0,66.0\n"
    AudioFileAnalyzer.analyzeCsvStream(ByteArrayInputStream(csv.toByteArray()), "Dup", 1L)
  }

  @Test(expected = IllegalArgumentException::class)
  fun `rejects CSV with out-of-range SPL values`() {
    val csv = "second,LAeq\n0,240.0\n"
    AudioFileAnalyzer.analyzeCsvStream(ByteArrayInputStream(csv.toByteArray()), "Range", 1L)
  }

  @Test(expected = IllegalArgumentException::class)
  fun `rejects oversized CSV line cleanly without unbounded buffering`() {
    val huge = "second,LAeq\n0," + "9".repeat(4096) + "\n"
    AudioFileAnalyzer.analyzeCsvStream(ByteArrayInputStream(huge.toByteArray()), "Huge", 1L)
  }

  @Test(expected = IllegalArgumentException::class)
  fun `rejects invalid CSV without level columns`() {
    val invalid = "name,value\nfoo,bar\n"
    AudioFileAnalyzer.analyzeCsvStream(ByteArrayInputStream(invalid.toByteArray()), "Bad", 1L)
  }

  private fun buildPcm16Wav(sampleRate: Int, channels: Int, totalFrames: Int, freqHz: Double, amplitude: Double): ByteArray {
    val dataSize = totalFrames * channels * 2
    val out = ByteArrayOutputStream(44 + dataSize)
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
      put("RIFF".toByteArray(Charsets.US_ASCII))
      putInt(36 + dataSize)
      put("WAVE".toByteArray(Charsets.US_ASCII))
      put("fmt ".toByteArray(Charsets.US_ASCII))
      putInt(16)
      putShort(1) // PCM
      putShort(channels.toShort())
      putInt(sampleRate)
      putInt(sampleRate * channels * 2)
      putShort((channels * 2).toShort())
      putShort(16)
      put("data".toByteArray(Charsets.US_ASCII))
      putInt(dataSize)
    }
    out.write(header.array())
    val sampleBuf = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
    for (i in 0 until totalFrames) {
      val v = (sin(2.0 * PI * freqHz * i / sampleRate) * amplitude * 32767.0).toInt().toShort()
      repeat(channels) { sampleBuf.putShort(v) }
    }
    out.write(sampleBuf.array())
    return out.toByteArray()
  }

  private fun buildFloat32StereoWav(sampleRate: Int, totalFrames: Int, freqHz: Double, amplitude: Float): ByteArray {
    val channels = 2
    val dataSize = totalFrames * channels * 4
    val out = ByteArrayOutputStream(44 + dataSize)
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
      put("RIFF".toByteArray(Charsets.US_ASCII))
      putInt(36 + dataSize)
      put("WAVE".toByteArray(Charsets.US_ASCII))
      put("fmt ".toByteArray(Charsets.US_ASCII))
      putInt(16)
      putShort(3) // IEEE Float
      putShort(channels.toShort())
      putInt(sampleRate)
      putInt(sampleRate * channels * 4)
      putShort((channels * 4).toShort())
      putShort(32)
      put("data".toByteArray(Charsets.US_ASCII))
      putInt(dataSize)
    }
    out.write(header.array())
    val sampleBuf = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
    for (i in 0 until totalFrames) {
      val v = (sin(2.0 * PI * freqHz * i / sampleRate) * amplitude).toFloat()
      sampleBuf.putFloat(v)
      sampleBuf.putFloat(v)
    }
    out.write(sampleBuf.array())
    return out.toByteArray()
  }
}
