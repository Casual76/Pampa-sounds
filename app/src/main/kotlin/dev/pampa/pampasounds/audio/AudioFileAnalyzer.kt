package dev.pampa.pampasounds.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import dev.pampa.pampasounds.data.SampleEntity
import dev.pampa.pampasounds.data.SessionEntity
import dev.pampa.pampasounds.data.SessionStatsEntity
import dev.pampa.pampasounds.dsp.Calibration
import dev.pampa.pampasounds.dsp.DoseCriterion
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.LevelHistogram
import dev.pampa.pampasounds.dsp.LevelProcessor
import dev.pampa.pampasounds.dsp.LevelSecond
import dev.pampa.pampasounds.dsp.LevelTick
import dev.pampa.pampasounds.dsp.NoiseDose
import dev.pampa.pampasounds.dsp.SILENCE_DBFS
import dev.pampa.pampasounds.dsp.SpectrumAnalyzer
import dev.pampa.pampasounds.dsp.ThirdOctave
import dev.pampa.pampasounds.dsp.TimeWeighting
import dev.pampa.pampasounds.dsp.dbToPower
import dev.pampa.pampasounds.dsp.powerToDb
import dev.pampa.pampasounds.ui.format.SOURCE_IMPORTED_AUDIO
import dev.pampa.pampasounds.ui.format.SOURCE_IMPORTED_CSV
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import kotlin.math.min

/** Complete analyzed acoustic session ready to persist atomically into Room. */
data class ImportedSessionData(
  val session: SessionEntity,
  val stats: List<SessionStatsEntity>,
  val samples: List<SampleEntity>,
)

/**
 * Offline acoustic DSP analyzer for external audio files (WAV directly on JVM; M4A/MP3/OGG/FLAC/AAC/Opus
 * via Android `MediaExtractor` + `MediaCodec`) and Pampa Sounds calibrated CSV exports.
 *
 * Streams PCM in bounded chunks (O(1) RAM), validates binary headers before any text probe,
 * enforces cooperative cancellation and codec progress deadlines, and feeds the exact `:dsp`
 * [LevelProcessor] + [SpectrumAnalyzer] pipeline used during live measurements.
 */
object AudioFileAnalyzer {

  /** Hard safety ceiling to avoid runaway decodes from crafted files (2 hours). */
  private const val MAX_DURATION_SECONDS = 2.0 * 3600.0
  private const val PCM_CHUNK_FRAMES = 4096
  private const val CODEC_TIMEOUT_US = 10_000L
  private const val MAX_NO_PROGRESS_NANOS = 5_000_000_000L
  private const val MAX_EOS_DRAIN_NANOS = 3_000_000_000L
  private const val MAX_CSV_HEADER_BYTES = 1024
  private const val MAX_CSV_LINE_BYTES = 2048
  private const val MAX_CSV_COLUMNS = 32
  private const val MIN_SUPPORTED_CSV_SPL = -19.0
  private const val MAX_SUPPORTED_CSV_SPL = 150.0

  /**
   * Canonical offset used when importing calibrated dB SPL CSV files so stored samples/stats follow
   * Room's dBFS invariant (`spl = dbfs + offsetDb`) and fit inside [LevelHistogram] (`-160..+20 dBFS`).
   */
  internal const val CSV_IMPORT_OFFSET_DB = Calibration.UNPROCESSED_BASE_DB

  // Standard WAVE_FORMAT_EXTENSIBLE SubFormat GUID tails: 0000-0010-8000-00AA00389B71
  private val EXTENSIBLE_GUID_TAIL = byteArrayOf(
    0x00, 0x00, 0x10, 0x00,
    0x80.toByte(), 0x00, 0x00, 0xAA.toByte(),
    0x00, 0x38, 0x9B.toByte(), 0x71,
  )

  private val KNOWN_CSV_LEVEL_HEADERS = setOf("laeq", "lceq", "lzeq")

  /**
   * Analyzes [file] using content-based detection (binary WAV signature first, bounded CSV header
   * check second, compressed Android audio last — completely independent of user-editable [displayName]).
   */
  fun analyzeFile(
    file: File,
    displayName: String,
    offsetDb: Double,
    computeDose: Boolean = true,
    startedAt: Long = System.currentTimeMillis(),
    ensureActive: () -> Unit = {},
  ): ImportedSessionData {
    ensureActive()
    val cleanTitle = displayName.substringBeforeLast('.').trim().ifEmpty { displayName }
    if (looksLikeWav(file)) {
      return FileInputStream(file).use { input ->
        analyzeWavStream(
          inputStream = input,
          sessionName = cleanTitle,
          offsetDb = offsetDb,
          computeDose = computeDose,
          startedAt = startedAt,
          ensureActive = ensureActive,
        )
      }
    }
    if (looksLikeCsvHeader(file)) {
      return analyzeCsvFile(file, sessionName = cleanTitle, startedAt = startedAt, ensureActive = ensureActive)
    }
    if (file.extension.equals("csv", ignoreCase = true)) {
      throw IllegalArgumentException("CSV file missing required level columns")
    }
    return analyzeCompressedAudioFile(
      file = file,
      sessionName = cleanTitle,
      offsetDb = offsetDb,
      computeDose = computeDose,
      startedAt = startedAt,
      ensureActive = ensureActive,
    )
  }

  /**
   * Pure JVM WAV analyzer (PCM 8/16/24/32-bit integer and 32-bit IEEE float, mono or multi-channel,
   * including strict `WAVE_FORMAT_EXTENSIBLE` GUID, chunk-size, alignment, and EOF validation).
   */
  fun analyzeWavStream(
    inputStream: InputStream,
    sessionName: String?,
    offsetDb: Double,
    computeDose: Boolean = true,
    startedAt: Long = System.currentTimeMillis(),
    ensureActive: () -> Unit = {},
  ): ImportedSessionData {
    ensureActive()
    val buffered = BufferedInputStream(inputStream, 32 * 1024)
    val riff = readExact(buffered, 12)
    val riffTag = String(riff, 0, 4, Charsets.US_ASCII)
    val riffSize = ByteBuffer.wrap(riff, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFF_FFFFL
    val waveTag = String(riff, 8, 4, Charsets.US_ASCII)
    require(riffTag == "RIFF" && waveTag == "WAVE" && riffSize >= 36L) { "Not a valid RIFF/WAVE file" }

    var audioFormat = -1
    var channels = -1
    var sampleRate = -1
    var byteRate = -1L
    var blockAlign = -1
    var bitsPerSample = -1
    var dataBytes = -1L

    val chunkHeader = ByteArray(8)
    var remainingRiff = riffSize - 4L // 4 bytes already consumed by "WAVE"
    while (remainingRiff >= 8L) {
      ensureActive()
      val read = readFullyOrEof(buffered, chunkHeader)
      if (read < 8) break
      remainingRiff -= 8L
      val chunkId = String(chunkHeader, 0, 4, Charsets.US_ASCII)
      val chunkSize = ByteBuffer.wrap(chunkHeader, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFF_FFFFL
      require(chunkSize <= remainingRiff) { "WAV chunk '$chunkId' ($chunkSize B) exceeds RIFF payload ($remainingRiff B)" }
      when (chunkId) {
        "fmt " -> {
          require(chunkSize in 16L..65536L) { "Invalid WAV fmt chunk size: $chunkSize" }
          val fmt = readExact(buffered, chunkSize.toInt())
          val bb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
          audioFormat = bb.short.toInt() and 0xFFFF
          channels = bb.short.toInt() and 0xFFFF
          sampleRate = bb.int
          byteRate = bb.int.toLong() and 0xFFFF_FFFFL
          blockAlign = bb.short.toInt() and 0xFFFF
          bitsPerSample = bb.short.toInt() and 0xFFFF
          if (audioFormat == 0xFFFE) {
            require(chunkSize >= 40L) { "Truncated WAVE_FORMAT_EXTENSIBLE fmt chunk" }
            val subTag = bb.getInt(24)
            require(subTag == 1 || subTag == 3) { "Unsupported extensible WAV subformat tag: $subTag" }
            for (k in EXTENSIBLE_GUID_TAIL.indices) {
              require(fmt[28 + k] == EXTENSIBLE_GUID_TAIL[k]) { "Unsupported extensible WAV SubFormat GUID" }
            }
            audioFormat = subTag
          }
          val pad = chunkSize and 1L
          if (pad == 1L) skipExact(buffered, 1L)
          remainingRiff -= (chunkSize + pad)
        }
        "data" -> {
          dataBytes = chunkSize
          break
        }
        else -> {
          val pad = chunkSize and 1L
          val toSkip = chunkSize + pad
          skipExact(buffered, toSkip)
          remainingRiff -= toSkip
        }
      }
    }

    require(audioFormat == 1 || audioFormat == 3) { "Unsupported WAV encoding: $audioFormat" }
    require(channels in 1..16) { "Unsupported WAV channel count: $channels" }
    require(sampleRate in 8_000..192_000) { "Unsupported WAV sample rate: $sampleRate" }
    val bytesPerSample = bitsPerSample / 8
    require(
      (audioFormat == 1 && (bitsPerSample == 8 || bitsPerSample == 16 || bitsPerSample == 24 || bitsPerSample == 32)) ||
        (audioFormat == 3 && bitsPerSample == 32),
    ) { "Unsupported WAV bit depth: $bitsPerSample (format $audioFormat)" }
    val expectedBlockAlign = channels * bytesPerSample
    require(blockAlign == expectedBlockAlign) { "WAV blockAlign mismatch: $blockAlign != $expectedBlockAlign" }
    val expectedByteRate = sampleRate.toLong() * expectedBlockAlign.toLong()
    require(byteRate == expectedByteRate) { "WAV byteRate mismatch: $byteRate != $expectedByteRate" }
    require(dataBytes > 0L && dataBytes % expectedBlockAlign.toLong() == 0L) {
      "Invalid WAV data chunk size: $dataBytes (frame size $expectedBlockAlign)"
    }

    val maxFrames = (MAX_DURATION_SECONDS * sampleRate).toLong()
    val totalFrames = min(dataBytes / expectedBlockAlign.toLong(), maxFrames)
    require(totalFrames > 0L) { "WAV file has zero complete audio frames" }

    return analyzePcm(
      sampleRate = sampleRate,
      offsetDb = offsetDb,
      computeDose = computeDose,
      sessionName = sessionName,
      startedAt = startedAt,
      source = SOURCE_IMPORTED_AUDIO,
    ) { consume ->
      val byteBuf = ByteArray(PCM_CHUNK_FRAMES * expectedBlockAlign)
      val floatBuf = FloatArray(PCM_CHUNK_FRAMES)
      var remainingFrames = totalFrames
      while (remainingFrames > 0L) {
        ensureActive()
        val framesToRead = min(remainingFrames, PCM_CHUNK_FRAMES.toLong()).toInt()
        val bytesToRead = framesToRead * expectedBlockAlign
        val actuallyRead = readFullyOrEof(buffered, byteBuf, bytesToRead)
        if (actuallyRead < bytesToRead) {
          throw EOFException("Truncated WAV data chunk (expected $bytesToRead B, got $actuallyRead B)")
        }
        decodeWavFramesToMono(
          raw = byteBuf,
          frames = framesToRead,
          channels = channels,
          audioFormat = audioFormat,
          bitsPerSample = bitsPerSample,
          out = floatBuf,
        )
        consume(floatBuf, framesToRead)
        remainingFrames -= framesToRead
      }
    }
  }

  /**
   * Pure JVM CSV session importer supporting Pampa Sounds calibrated CSV exports
   * (`second,time,LAeq,LCeq,LZeq,LAFmax,LAFmin,LCFmax,LZFmax,LZpeak`) with strict line/column bounds,
   * duplicate/monotonic timestamp validation, and honest handling of absent metrics.
   */
  fun analyzeCsvFile(
    file: File,
    sessionName: String?,
    startedAt: Long = System.currentTimeMillis(),
    ensureActive: () -> Unit = {},
  ): ImportedSessionData = FileInputStream(file).use { input ->
    analyzeCsvStream(input, sessionName = sessionName, startedAt = startedAt, ensureActive = ensureActive)
  }

  fun analyzeCsvStream(
    inputStream: InputStream,
    sessionName: String?,
    startedAt: Long = System.currentTimeMillis(),
    ensureActive: () -> Unit = {},
  ): ImportedSessionData {
    ensureActive()
    val buffered = BufferedInputStream(inputStream, 16 * 1024)
    val headerLine = readBoundedLine(buffered, MAX_CSV_HEADER_BYTES)
      ?.trimStart('\uFEFF')
      ?: throw IllegalArgumentException("Empty CSV file")
    val headers = splitBoundedCsv(headerLine)
    val colSec = headers.indexOfFirst { it.equals("second", ignoreCase = true) }
    val colLa = headers.indexOfFirst { it.equals("laeq", ignoreCase = true) }
    val colLc = headers.indexOfFirst { it.equals("lceq", ignoreCase = true) }
    val colLz = headers.indexOfFirst { it.equals("lzeq", ignoreCase = true) }
    val colLafMax = headers.indexOfFirst { it.equals("lafmax", ignoreCase = true) }
    val colLafMin = headers.indexOfFirst { it.equals("lafmin", ignoreCase = true) }
    val colLcfMax = headers.indexOfFirst { it.equals("lcfmax", ignoreCase = true) }
    val colLzfMax = headers.indexOfFirst { it.equals("lzfmax", ignoreCase = true) }
    val colLzPeak = headers.indexOfFirst { it.equals("lzpeak", ignoreCase = true) }
    require(colLa >= 0 || colLc >= 0 || colLz >= 0) { "CSV header does not contain LAeq/LCeq/LZeq columns" }

    val samples = ArrayList<SampleEntity>()
    val offset = CSV_IMPORT_OFFSET_DB.toFloat()
    var lastSecond = -1L
    var hasValidA = false

    while (true) {
      ensureActive()
      val line = readBoundedLine(buffered, MAX_CSV_LINE_BYTES) ?: break
      if (line.isBlank()) continue
      val cols = splitBoundedCsv(line)
      fun colDbfs(idx: Int): Float? {
        if (idx !in cols.indices) return null
        val raw = cols[idx].trim()
        if (raw.isEmpty()) return null
        val spl = raw.toDoubleOrNull() ?: throw IllegalArgumentException("Invalid numeric CSV value: $raw")
        require(spl.isFinite() && spl in MIN_SUPPORTED_CSV_SPL..MAX_SUPPORTED_CSV_SPL) {
          "CSV level $spl dB SPL out of supported range ($MIN_SUPPORTED_CSV_SPL..$MAX_SUPPORTED_CSV_SPL)"
        }
        return (spl - offset).toFloat()
      }

      val la = colDbfs(colLa)
      val lc = colDbfs(colLc)
      val lz = colDbfs(colLz)
      if (la == null && lc == null && lz == null) continue
      if (la != null) hasValidA = true

      val secLong: Long = if (colSec in cols.indices && cols[colSec].trim().isNotEmpty()) {
        cols[colSec].trim().toLongOrNull()
          ?: throw IllegalArgumentException("Invalid CSV second column: ${cols[colSec]}")
      } else {
        lastSecond + 1L
      }
      require(secLong in 0L..Int.MAX_VALUE.toLong()) { "CSV second out of range: $secLong" }
      require(secLong > lastSecond) { "CSV second column must be strictly increasing without duplicates ($secLong <= $lastSecond)" }
      lastSecond = secLong

      val maxA = colDbfs(colLafMax)
      val minA = colDbfs(colLafMin)
      val maxC = colDbfs(colLcfMax)
      val maxZ = colDbfs(colLzfMax)
      val peak = colDbfs(colLzPeak)

      samples += SampleEntity(
        sessionId = startedAt,
        second = secLong.toInt(),
        eqA = la ?: Float.NaN,
        eqC = lc ?: Float.NaN,
        eqZ = lz ?: Float.NaN,
        maxA = maxA,
        maxC = maxC,
        maxZ = maxZ,
        minA = minA,
        minC = null,
        minZ = null,
        peak = peak ?: Float.NaN,
      )
      if (samples.size >= MAX_DURATION_SECONDS.toInt()) break
    }
    require(samples.isNotEmpty()) { "CSV file contains no readable level rows" }

    val weightings = FrequencyWeighting.entries
    val powerSums = DoubleArray(weightings.size)
    val powerCounts = IntArray(weightings.size)
    val aHistogram = LevelHistogram()
    val maxFast = DoubleArray(weightings.size) { Double.NEGATIVE_INFINITY }
    val minFast = DoubleArray(weightings.size) { Double.POSITIVE_INFINITY }
    var peak = Double.NEGATIVE_INFINITY

    for (s in samples) {
      val eqs = doubleArrayOf(s.eqA.toDouble(), s.eqC.toDouble(), s.eqZ.toDouble())
      val highs = arrayOf(s.maxA?.toDouble(), s.maxC?.toDouble(), s.maxZ?.toDouble())
      val lows = arrayOf(s.minA?.toDouble(), s.minC?.toDouble(), s.minZ?.toDouble())
      for (w in weightings.indices) {
        val v = eqs[w]
        if (v.isFinite()) {
          powerSums[w] += dbToPower(v)
          powerCounts[w]++
          if (w == 0) aHistogram.add(v)
        }
        val hi = highs[w]
        val lo = lows[w]
        if (hi != null && hi.isFinite() && hi > maxFast[w]) maxFast[w] = hi
        if (lo != null && lo.isFinite() && lo < minFast[w]) minFast[w] = lo
      }
      if (s.peak.isFinite() && s.peak.toDouble() > peak) peak = s.peak.toDouble()
    }

    val duration = samples.size.toDouble()
    val endedAt = startedAt + (duration * 1000.0).toLong()
    val doseNiosh = if (hasValidA && aHistogram.total > 0L) {
      NoiseDose.percent(aHistogram, offsetDb = CSV_IMPORT_OFFSET_DB, DoseCriterion.Niosh)
    } else {
      null
    }
    val doseOsha = if (hasValidA && aHistogram.total > 0L) {
      NoiseDose.percent(aHistogram, offsetDb = CSV_IMPORT_OFFSET_DB, DoseCriterion.Osha)
    } else {
      null
    }

    val session = SessionEntity(
      id = startedAt,
      startedAt = startedAt,
      endedAt = endedAt,
      name = sessionName,
      source = SOURCE_IMPORTED_CSV,
      sampleRate = 1,
      offsetDb = CSV_IMPORT_OFFSET_DB,
      durationSeconds = duration,
      peakDbfs = peak.takeIf { it.isFinite() },
      doseNiosh = doseNiosh,
      doseOsha = doseOsha,
      bandsDbfs = null,
      syncId = UUID.randomUUID().toString(),
      updatedAt = endedAt,
    )
    // Preserve honest nulls: absent Fast min/max and 125ms Fast L10/L50/L90 are never fabricated from 1s Leq.
    val stats = weightings.map { w ->
      val i = w.ordinal
      val leq = if (powerCounts[i] > 0) powerToDb(powerSums[i] / powerCounts[i]) else null
      SessionStatsEntity(
        sessionId = startedAt,
        weighting = i,
        leq = leq?.takeIf { it.isFinite() },
        maxFast = maxFast[i].takeIf { it.isFinite() },
        minFast = minFast[i].takeIf { it.isFinite() },
        maxSlow = null,
        minSlow = null,
        l10 = null,
        l50 = null,
        l90 = null,
      )
    }
    return ImportedSessionData(session = session, stats = stats, samples = samples)
  }

  /** Core streaming PCM -> `:dsp` analyzer shared by WAV and MediaCodec decoders. */
  internal fun analyzePcm(
    sampleRate: Int,
    offsetDb: Double,
    computeDose: Boolean,
    sessionName: String?,
    startedAt: Long,
    source: String,
    feedSamples: (consume: (FloatArray, Int) -> Unit) -> Unit,
  ): ImportedSessionData {
    val processor = LevelProcessor(sampleRate, warmupSeconds = 0.0)
    val fftSize = if (sampleRate >= 32_000) 8192 else 4096
    val analyzer = SpectrumAnalyzer(sampleRate, fftSize = fftSize)
    val bandSum = DoubleArray(ThirdOctave.COUNT)
    var bandFrames = 0
    val seconds = ArrayList<LevelSecond>()

    val listener = object : LevelProcessor.Listener {
      override fun onTick(tick: LevelTick) = Unit
      override fun onSecond(second: LevelSecond) {
        seconds += second
      }
    }

    feedSamples { buffer, count ->
      if (count <= 0) return@feedSamples
      processor.process(buffer, count, listener)
      analyzer.push(buffer, count) { frame ->
        for (i in 0 until ThirdOctave.COUNT) bandSum[i] += frame.bandPower[i]
        bandFrames++
      }
    }
    // Flush any trailing partial tick and partial second with exact sample counts.
    processor.finish(listener)

    val summary = processor.summary()
    require(summary.durationSeconds > 0.0) { "Audio stream produced zero analyzed samples" }
    val doseNiosh = if (computeDose) {
      NoiseDose.percent(processor.secondHistograms[0], offsetDb, DoseCriterion.Niosh)
    } else {
      null
    }
    val doseOsha = if (computeDose) {
      NoiseDose.percent(processor.secondHistograms[0], offsetDb, DoseCriterion.Osha)
    } else {
      null
    }
    val bands = if (bandFrames > 0) {
      DoubleArray(ThirdOctave.COUNT) { powerToDb(bandSum[it] / bandFrames) }
    } else {
      null
    }
    val endedAt = startedAt + (summary.durationSeconds * 1000.0).toLong()

    val session = SessionEntity(
      id = startedAt,
      startedAt = startedAt,
      endedAt = endedAt,
      name = sessionName,
      source = source,
      sampleRate = sampleRate,
      offsetDb = offsetDb,
      durationSeconds = summary.durationSeconds,
      peakDbfs = summary.peakDb.takeIf { it.isFinite() },
      doseNiosh = doseNiosh,
      doseOsha = doseOsha,
      bandsDbfs = bands?.joinToString(",") { "%.2f".format(Locale.ROOT, it) },
      syncId = UUID.randomUUID().toString(),
      updatedAt = endedAt,
    )
    val stats = FrequencyWeighting.entries.map { w ->
      val i = w.ordinal
      SessionStatsEntity(
        sessionId = startedAt,
        weighting = i,
        leq = summary.leqDb[i].takeIf { it.isFinite() },
        maxFast = summary.maxDb[i][TimeWeighting.Fast.ordinal].takeIf { it.isFinite() },
        minFast = summary.minDb[i][TimeWeighting.Fast.ordinal].takeIf { it.isFinite() },
        maxSlow = summary.maxDb[i][TimeWeighting.Slow.ordinal].takeIf { it.isFinite() },
        minSlow = summary.minDb[i][TimeWeighting.Slow.ordinal].takeIf { it.isFinite() },
        l10 = summary.l10Db[i].takeIf { it.isFinite() },
        l50 = summary.l50Db[i].takeIf { it.isFinite() },
        l90 = summary.l90Db[i].takeIf { it.isFinite() },
      )
    }
    val sampleEntities = seconds.map { sec ->
      SampleEntity(
        sessionId = startedAt,
        second = sec.index,
        eqA = sec.eqDb[0].toFloat(),
        eqC = sec.eqDb[1].toFloat(),
        eqZ = sec.eqDb[2].toFloat(),
        maxA = sec.fastMaxDb[0].takeIf { it.isFinite() }?.toFloat(),
        maxC = sec.fastMaxDb[1].takeIf { it.isFinite() }?.toFloat(),
        maxZ = sec.fastMaxDb[2].takeIf { it.isFinite() }?.toFloat(),
        minA = sec.fastMinDb[0].takeIf { it.isFinite() }?.toFloat(),
        minC = sec.fastMinDb[1].takeIf { it.isFinite() }?.toFloat(),
        minZ = sec.fastMinDb[2].takeIf { it.isFinite() }?.toFloat(),
        peak = sec.peakDb.toFloat(),
      )
    }
    return ImportedSessionData(session = session, stats = stats, samples = sampleEntities)
  }

  /**
   * Android `MediaExtractor` + `MediaCodec` streaming decoder for compressed audio formats.
   * Assigns [codec] before `configure`/`start`, initializes DSP lazily from the decoder's actual
   * negotiated PCM output format, processes output in bounded [PCM_CHUNK_FRAMES] blocks, releases
   * dequeued output buffers in `finally`, and enforces no-progress + EOS drain deadlines and
   * cooperative cancellation.
   */
  private fun analyzeCompressedAudioFile(
    file: File,
    sessionName: String?,
    offsetDb: Double,
    computeDose: Boolean,
    startedAt: Long,
    ensureActive: () -> Unit,
  ): ImportedSessionData {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    var codecStarted = false
    try {
      extractor.setDataSource(file.absolutePath)
      var trackIndex = -1
      var trackFormat: MediaFormat? = null
      for (i in 0 until extractor.trackCount) {
        val fmt = extractor.getTrackFormat(i)
        val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
        if (mime.startsWith("audio/")) {
          trackIndex = i
          trackFormat = fmt
          break
        }
      }
      require(trackIndex >= 0 && trackFormat != null) { "No audio track found in file" }
      extractor.selectTrack(trackIndex)

      val mime = trackFormat.getString(MediaFormat.KEY_MIME)!!
      var negotiatedRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
        trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
      } else {
        48_000
      }
      var negotiatedChannels = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
        trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
      } else {
        1
      }
      var negotiatedEncoding = if (trackFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
        trackFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
      } else {
        AudioFormat.ENCODING_PCM_16BIT
      }

      // Assign immediately before configure/start so finally always releases the codec on failure.
      val created = MediaCodec.createDecoderByType(mime)
      codec = created
      created.configure(trackFormat, null, null, 0)
      created.start()
      codecStarted = true

      var processor: LevelProcessor? = null
      var analyzer: SpectrumAnalyzer? = null
      val bandSum = DoubleArray(ThirdOctave.COUNT)
      var bandFrames = 0
      val seconds = ArrayList<LevelSecond>()
      val listener = object : LevelProcessor.Listener {
        override fun onTick(tick: LevelTick) = Unit
        override fun onSecond(second: LevelSecond) {
          seconds += second
        }
      }
      var activeSampleRate = -1
      var maxFrames = Long.MAX_VALUE
      var totalFrames = 0L

      fun ensureDspInitialized() {
        if (processor != null) return
        require(negotiatedRate in 8_000..192_000) { "Unsupported decoded sample rate: $negotiatedRate" }
        require(negotiatedChannels in 1..16) { "Unsupported decoded channel count: $negotiatedChannels" }
        require(negotiatedEncoding == AudioFormat.ENCODING_PCM_16BIT || negotiatedEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
          "Unsupported decoded PCM encoding: $negotiatedEncoding"
        }
        activeSampleRate = negotiatedRate
        maxFrames = (MAX_DURATION_SECONDS * activeSampleRate).toLong()
        processor = LevelProcessor(activeSampleRate, warmupSeconds = 0.0)
        val fftSize = if (activeSampleRate >= 32_000) 8192 else 4096
        analyzer = SpectrumAnalyzer(activeSampleRate, fftSize = fftSize)
      }

      val bufferInfo = MediaCodec.BufferInfo()
      val scratchFloat = FloatArray(PCM_CHUNK_FRAMES)
      var inputDone = false
      var outputDone = false
      var lastProgressNanos = System.nanoTime()
      var eosSubmittedNanos = 0L

      while (!outputDone && totalFrames < maxFrames) {
        ensureActive()
        val nowNanos = System.nanoTime()
        if (nowNanos - lastProgressNanos > MAX_NO_PROGRESS_NANOS) {
          throw IllegalStateException("Audio decoder timed out without progress")
        }
        if (inputDone && eosSubmittedNanos > 0L && nowNanos - eosSubmittedNanos > MAX_EOS_DRAIN_NANOS) {
          throw IllegalStateException("Audio decoder timed out draining EOS")
        }

        if (!inputDone) {
          val inIndex = created.dequeueInputBuffer(CODEC_TIMEOUT_US)
          if (inIndex >= 0) {
            lastProgressNanos = System.nanoTime()
            val inBuf = created.getInputBuffer(inIndex)!!
            val sampleSize = extractor.readSampleData(inBuf, 0)
            if (sampleSize < 0) {
              created.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
              inputDone = true
              eosSubmittedNanos = System.nanoTime()
            } else {
              created.queueInputBuffer(inIndex, 0, sampleSize, extractor.sampleTime, 0)
              extractor.advance()
            }
          }
        }

        val outIndex = created.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
        when {
          outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
            lastProgressNanos = System.nanoTime()
            val outFmt = created.outputFormat
            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
              val nextRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
              if (activeSampleRate > 0 && nextRate != activeSampleRate) {
                throw IllegalArgumentException("Mid-stream sample rate change ($activeSampleRate -> $nextRate) unsupported")
              }
              negotiatedRate = nextRate
            }
            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
              negotiatedChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }
            if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
              negotiatedEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
            }
          }
          outIndex >= 0 -> {
            lastProgressNanos = System.nanoTime()
            try {
              if (bufferInfo.size > 0) {
                ensureDspInitialized()
                val activeProc = processor!!
                val activeSpec = analyzer!!
                val bytesPerFrame = (if (negotiatedEncoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2) * negotiatedChannels
                require(bufferInfo.size % bytesPerFrame == 0) { "Misaligned decoded PCM buffer" }
                val outBuf = created.getOutputBuffer(outIndex)
                if (outBuf != null) {
                  outBuf.position(bufferInfo.offset)
                  outBuf.limit(bufferInfo.offset + bufferInfo.size)
                  val slice = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN)
                  var remaining = min((bufferInfo.size / bytesPerFrame).toLong(), maxFrames - totalFrames).toInt()
                  while (remaining > 0) {
                    ensureActive()
                    val chunk = min(remaining, PCM_CHUNK_FRAMES)
                    if (negotiatedEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                      for (f in 0 until chunk) {
                        var sum = 0f
                        for (c in 0 until negotiatedChannels) {
                          val s = slice.float
                          sum += if (s.isFinite()) s.coerceIn(-1f, 1f) else 0f
                        }
                        scratchFloat[f] = sum / negotiatedChannels
                      }
                    } else {
                      for (f in 0 until chunk) {
                        var sum = 0f
                        for (c in 0 until negotiatedChannels) sum += slice.short / 32768f
                        scratchFloat[f] = sum / negotiatedChannels
                      }
                    }
                    activeProc.process(scratchFloat, chunk, listener)
                    activeSpec.push(scratchFloat, chunk) { frame ->
                      for (i in 0 until ThirdOctave.COUNT) bandSum[i] += frame.bandPower[i]
                      bandFrames++
                    }
                    totalFrames += chunk
                    remaining -= chunk
                  }
                }
              }
            } finally {
              created.releaseOutputBuffer(outIndex, false)
            }
            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
              outputDone = true
            }
          }
        }
      }

      val finalProc = processor ?: throw IllegalArgumentException("Audio stream produced zero decoded PCM frames")
      finalProc.finish(listener)
      val summary = finalProc.summary()
      require(summary.durationSeconds > 0.0) { "Audio stream produced zero analyzed samples" }

      val doseNiosh = if (computeDose) {
        NoiseDose.percent(finalProc.secondHistograms[0], offsetDb, DoseCriterion.Niosh)
      } else {
        null
      }
      val doseOsha = if (computeDose) {
        NoiseDose.percent(finalProc.secondHistograms[0], offsetDb, DoseCriterion.Osha)
      } else {
        null
      }
      val bands = if (bandFrames > 0) {
        DoubleArray(ThirdOctave.COUNT) { powerToDb(bandSum[it] / bandFrames) }
      } else {
        null
      }
      val endedAt = startedAt + (summary.durationSeconds * 1000.0).toLong()

      val session = SessionEntity(
        id = startedAt,
        startedAt = startedAt,
        endedAt = endedAt,
        name = sessionName,
        source = SOURCE_IMPORTED_AUDIO,
        sampleRate = activeSampleRate,
        offsetDb = offsetDb,
        durationSeconds = summary.durationSeconds,
        peakDbfs = summary.peakDb.takeIf { it.isFinite() },
        doseNiosh = doseNiosh,
        doseOsha = doseOsha,
        bandsDbfs = bands?.joinToString(",") { "%.2f".format(Locale.ROOT, it) },
        syncId = UUID.randomUUID().toString(),
        updatedAt = endedAt,
      )
      val stats = FrequencyWeighting.entries.map { w ->
        val i = w.ordinal
        SessionStatsEntity(
          sessionId = startedAt,
          weighting = i,
          leq = summary.leqDb[i].takeIf { it.isFinite() },
          maxFast = summary.maxDb[i][TimeWeighting.Fast.ordinal].takeIf { it.isFinite() },
          minFast = summary.minDb[i][TimeWeighting.Fast.ordinal].takeIf { it.isFinite() },
          maxSlow = summary.maxDb[i][TimeWeighting.Slow.ordinal].takeIf { it.isFinite() },
          minSlow = summary.minDb[i][TimeWeighting.Slow.ordinal].takeIf { it.isFinite() },
          l10 = summary.l10Db[i].takeIf { it.isFinite() },
          l50 = summary.l50Db[i].takeIf { it.isFinite() },
          l90 = summary.l90Db[i].takeIf { it.isFinite() },
        )
      }
      val sampleEntities = seconds.map { sec ->
        SampleEntity(
          sessionId = startedAt,
          second = sec.index,
          eqA = sec.eqDb[0].toFloat(),
          eqC = sec.eqDb[1].toFloat(),
          eqZ = sec.eqDb[2].toFloat(),
          maxA = sec.fastMaxDb[0].takeIf { it.isFinite() }?.toFloat(),
          maxC = sec.fastMaxDb[1].takeIf { it.isFinite() }?.toFloat(),
          maxZ = sec.fastMaxDb[2].takeIf { it.isFinite() }?.toFloat(),
          minA = sec.fastMinDb[0].takeIf { it.isFinite() }?.toFloat(),
          minC = sec.fastMinDb[1].takeIf { it.isFinite() }?.toFloat(),
          minZ = sec.fastMinDb[2].takeIf { it.isFinite() }?.toFloat(),
          peak = sec.peakDb.toFloat(),
        )
      }
      return ImportedSessionData(session = session, stats = stats, samples = sampleEntities)
    } finally {
      if (codecStarted) runCatching { codec?.stop() }
      runCatching { codec?.release() }
      runCatching { extractor.release() }
    }
  }

  private fun decodeWavFramesToMono(
    raw: ByteArray,
    frames: Int,
    channels: Int,
    audioFormat: Int,
    bitsPerSample: Int,
    out: FloatArray,
  ) {
    val bytesPerSample = bitsPerSample / 8
    var offset = 0
    for (f in 0 until frames) {
      var sum = 0f
      for (c in 0 until channels) {
        val sample = when {
          audioFormat == 3 && bitsPerSample == 32 -> {
            val bits = (raw[offset].toInt() and 0xFF) or
              ((raw[offset + 1].toInt() and 0xFF) shl 8) or
              ((raw[offset + 2].toInt() and 0xFF) shl 16) or
              ((raw[offset + 3].toInt() and 0xFF) shl 24)
            val decoded = Float.fromBits(bits)
            if (decoded.isFinite()) decoded.coerceIn(-1f, 1f) else 0f
          }
          bitsPerSample == 8 -> ((raw[offset].toInt() and 0xFF) - 128) / 128f
          bitsPerSample == 16 -> {
            val s = (raw[offset].toInt() and 0xFF) or (raw[offset + 1].toInt() shl 8)
            s.toShort() / 32768f
          }
          bitsPerSample == 24 -> {
            val s = (raw[offset].toInt() and 0xFF) or
              ((raw[offset + 1].toInt() and 0xFF) shl 8) or
              (raw[offset + 2].toInt() shl 16)
            s / 8388608f
          }
          else -> {
            val s = (raw[offset].toInt() and 0xFF) or
              ((raw[offset + 1].toInt() and 0xFF) shl 8) or
              ((raw[offset + 2].toInt() and 0xFF) shl 16) or
              (raw[offset + 3].toInt() shl 24)
            (s.toDouble() / 2147483648.0).toFloat()
          }
        }
        sum += sample
        offset += bytesPerSample
      }
      out[f] = sum / channels
    }
  }

  private fun looksLikeWav(file: File): Boolean = runCatching {
    FileInputStream(file).use { input ->
      val head = ByteArray(12)
      val n = readFullyOrEof(input, head)
      n == 12 &&
        String(head, 0, 4, Charsets.US_ASCII) == "RIFF" &&
        String(head, 8, 4, Charsets.US_ASCII) == "WAVE"
    }
  }.getOrDefault(false)

  /** Bounded binary-safe CSV header probe: reads at most [MAX_CSV_HEADER_BYTES], rejects NUL bytes, checks exact headers. */
  private fun looksLikeCsvHeader(file: File): Boolean = runCatching {
    FileInputStream(file).use { input ->
      val buf = ByteArray(MAX_CSV_HEADER_BYTES)
      val n = readFullyOrEof(input, buf)
      if (n <= 0) return@use false
      var lineEnd = n
      for (i in 0 until n) {
        val b = buf[i].toInt() and 0xFF
        if (b == 0) return@use false // Binary file, never CSV
        if (b == '\n'.code || b == '\r'.code) {
          lineEnd = i
          break
        }
      }
      val header = String(buf, 0, lineEnd, Charsets.UTF_8).trimStart('\uFEFF')
      val cols = splitBoundedCsv(header).map { it.lowercase(Locale.ROOT) }
      cols.any { it in KNOWN_CSV_LEVEL_HEADERS }
    }
  }.getOrDefault(false)

  /** Reads one UTF-8 line capped strictly at [maxBytes] bytes so crafted single-line files cannot exhaust heap. */
  private fun readBoundedLine(input: InputStream, maxBytes: Int): String? {
    val bytes = ByteArray(maxBytes)
    var len = 0
    while (true) {
      val b = input.read()
      if (b < 0) return if (len == 0) null else String(bytes, 0, len, Charsets.UTF_8)
      if (b == 0) throw IllegalArgumentException("Binary NUL byte encountered in CSV stream")
      if (b == '\n'.code) break
      if (b == '\r'.code) continue
      if (len >= maxBytes) throw IllegalArgumentException("CSV line exceeds $maxBytes byte limit")
      bytes[len++] = b.toByte()
    }
    return String(bytes, 0, len, Charsets.UTF_8)
  }

  private fun splitBoundedCsv(line: String): List<String> {
    val out = ArrayList<String>(12)
    var start = 0
    for (i in line.indices) {
      if (line[i] == ',') {
        out += line.substring(start, i).trim()
        require(out.size < MAX_CSV_COLUMNS) { "CSV row exceeds $MAX_CSV_COLUMNS columns" }
        start = i + 1
      }
    }
    out += line.substring(start).trim()
    return out
  }

  private fun readExact(input: InputStream, count: Int): ByteArray {
    val buf = ByteArray(count)
    val n = readFullyOrEof(input, buf, count)
    if (n < count) throw EOFException("Unexpected end of stream")
    return buf
  }

  private fun readFullyOrEof(input: InputStream, dest: ByteArray, length: Int = dest.size): Int {
    var total = 0
    while (total < length) {
      val read = input.read(dest, total, length - total)
      if (read < 0) break
      total += read
    }
    return total
  }

  private fun skipExact(input: InputStream, bytes: Long) {
    var remaining = bytes
    val scratch = ByteArray(4096)
    while (remaining > 0L) {
      val skipped = input.skip(remaining)
      if (skipped > 0L) {
        remaining -= skipped
      } else {
        val read = input.read(scratch, 0, min(remaining, scratch.size.toLong()).toInt())
        if (read < 0) throw EOFException("Unexpected end of stream while skipping chunk")
        remaining -= read
      }
    }
  }
}
