package dev.pampa.pampasounds.data

import dev.pampa.pampasounds.dsp.DoseCriterion
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import dev.pampa.pampasounds.dsp.LevelHistogram
import dev.pampa.pampasounds.dsp.LevelSecond
import dev.pampa.pampasounds.dsp.LevelSummary
import dev.pampa.pampasounds.dsp.NoiseDose
import dev.pampa.pampasounds.dsp.SILENCE_DBFS
import dev.pampa.pampasounds.dsp.TimeWeighting
import dev.pampa.pampasounds.dsp.dbToPower
import dev.pampa.pampasounds.dsp.powerToDb
import dev.pampa.pampasounds.ui.format.isRawDbfsSession
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Full session detail: entity + per-weighting statistics. */
data class SessionDetail(
  val session: SessionEntity,
  val stats: Map<FrequencyWeighting, SessionStatsEntity>,
)

/** Final measurement summary handed over by [dev.pampa.pampasounds.audio.MeterEngine]. */
class SessionResult(
  val endedAt: Long,
  val offsetDb: Double,
  val summary: LevelSummary,
  val doseNiosh: Double,
  val doseOsha: Double,
  val bandsDbfs: DoubleArray?,
)

/** Recomputes NIOSH and OSHA dose percentages from per-second A-weighted dBFS samples and a new [offsetDb]. */
internal fun computeRecalibratedDoses(eqADbfs: Iterable<Double>, offsetDb: Double): Pair<Double, Double> {
  val histogram = LevelHistogram()
  for (value in eqADbfs) {
    if (value.isFinite()) histogram.add(value)
  }
  val niosh = NoiseDose.percent(histogram, offsetDb, DoseCriterion.Niosh)
  val osha = NoiseDose.percent(histogram, offsetDb, DoseCriterion.Osha)
  return niosh to osha
}

class SessionRepository(
  private val dao: SessionDao,
  private val clock: () -> Long = { System.currentTimeMillis() },
) {
  private val lastAllocatedId = AtomicLong(0L)

  /** Allocates a strictly increasing session ID above both the wall clock and any persisted row ID. */
  fun allocateSessionId(suggested: Long = clock()): Long =
    lastAllocatedId.updateAndGet { prev -> maxOf(suggested, prev + 1L) }

  /** Seeds [lastAllocatedId] from existing database rows so live measurements never collide with prior imports. */
  suspend fun syncSessionIdFloor() {
    val dbMax = dao.maxSessionId()
    lastAllocatedId.updateAndGet { prev -> maxOf(prev, dbMax) }
  }

  fun observeFinished(): Flow<List<SessionListItem>> = dao.observeFinished()

  suspend fun latestFinished(): SessionListItem? = dao.latestFinished()

  fun observeDetail(id: Long): Flow<SessionDetail?> =
    combine(dao.observe(id), dao.observeStats(id)) { session, stats ->
      session?.let { found ->
        SessionDetail(
          session = found,
          stats = stats.associateBy { FrequencyWeighting.entries[it.weighting] },
        )
      }
    }

  suspend fun samples(id: Long): List<SampleEntity> = dao.samples(id)

  suspend fun rename(id: Long, name: String?) {
    dao.rename(id, name?.trim()?.takeIf { it.isNotEmpty() }, clock())
  }

  suspend fun updateNotes(id: Long, notes: String?) {
    dao.updateNotes(id, notes?.trim()?.takeIf { it.isNotEmpty() }, clock())
  }

  /**
   * Shifts a saved session's calibration offset to [newOffsetDb] (rounded to 0.1 dB within safe
   * calibration bounds) and recomputes its NIOSH/OSHA dose from stored per-second A-weighted dBFS
   * samples so all statistics remain consistent. Clears stale doses when no samples are present.
   */
  suspend fun recalibrate(id: Long, newOffsetDb: Double): Boolean {
    if (!newOffsetDb.isFinite()) return false
    val clampedOffset = ((newOffsetDb.coerceIn(MIN_OFFSET_DB, MAX_OFFSET_DB)) * 10.0).roundToInt() / 10.0
    val session = dao.getById(id) ?: return false
    val samples = dao.samples(id)
    val (niosh, osha) = if (samples.isNotEmpty() && !isRawDbfsSession(session.source, clampedOffset)) {
      withContext(Dispatchers.Default) {
        computeRecalibratedDoses(samples.map { it.eqA.toDouble() }, clampedOffset)
      }
    } else {
      null to null
    }
    dao.recalibrate(id, clampedOffset, niosh, osha, clock())
    return true
  }

  suspend fun delete(id: Long) = dao.softDelete(id, clock())

  suspend fun deleteMany(ids: Collection<Long>) {
    if (ids.isEmpty()) return
    val now = clock()
    ids.chunked(DELETE_CHUNK_SIZE).forEach { chunk -> dao.softDeleteAll(chunk, now) }
  }

  /**
   * Atomically persists an entire batch of analyzed imported sessions in a single Room transaction
   * with DB-allocated non-colliding IDs and ABORT conflict checks.
   */
  suspend fun saveImportedBatch(
    batch: List<Triple<SessionEntity, List<SessionStatsEntity>, List<SampleEntity>>>,
  ): List<Long> {
    if (batch.isEmpty()) return emptyList()
    val now = clock()
    val normalized = batch.map { (session, stats, samples) ->
      Triple(
        session.copy(
          syncId = session.syncId.ifBlank { UUID.randomUUID().toString() },
          updatedAt = if (session.updatedAt > 0L) session.updatedAt else (session.endedAt ?: session.startedAt),
        ),
        stats,
        samples,
      )
    }
    val ids = dao.insertImportedBatch(normalized, maxOf(now, lastAllocatedId.get() + 1L))
    ids.maxOrNull()?.let { maxId -> lastAllocatedId.updateAndGet { prev -> maxOf(prev, maxId) } }
    return ids
  }

  // --- Writes from MeterEngine ---

  suspend fun create(session: SessionEntity) {
    val normalized = session.copy(
      syncId = session.syncId.ifBlank { UUID.randomUUID().toString() },
      updatedAt = if (session.updatedAt > 0L) session.updatedAt else session.startedAt,
    )
    dao.insertSessionStrict(normalized)
  }

  suspend fun appendSeconds(sessionId: Long, seconds: List<LevelSecond>) {
    if (seconds.isEmpty()) return
    dao.insertSamples(seconds.map { it.toEntity(sessionId) })
  }

  suspend fun finish(session: SessionEntity, result: SessionResult) {
    val summary = result.summary
    dao.upsert(
      session.copy(
        endedAt = result.endedAt,
        offsetDb = result.offsetDb,
        durationSeconds = summary.durationSeconds,
        peakDbfs = summary.peakDb.orNull(),
        doseNiosh = result.doseNiosh,
        doseOsha = result.doseOsha,
        bandsDbfs = result.bandsDbfs?.joinToString(",") { "%.2f".format(Locale.ROOT, it) },
        syncId = session.syncId.ifBlank { UUID.randomUUID().toString() },
        updatedAt = result.endedAt,
      ),
    )
    dao.upsertStats(
      FrequencyWeighting.entries.map { w ->
        val i = w.ordinal
        SessionStatsEntity(
          sessionId = session.id,
          weighting = i,
          leq = summary.leqDb[i].orNull(),
          maxFast = summary.maxDb[i][TimeWeighting.Fast.ordinal].orNull(),
          minFast = summary.minDb[i][TimeWeighting.Fast.ordinal].orNull(),
          maxSlow = summary.maxDb[i][TimeWeighting.Slow.ordinal].orNull(),
          minSlow = summary.minDb[i][TimeWeighting.Slow.ordinal].orNull(),
          l10 = summary.l10Db[i].orNull(),
          l50 = summary.l50Db[i].orNull(),
          l90 = summary.l90Db[i].orNull(),
        )
      },
    )
  }

  /**
   * Recovers sessions left open after a process kill mid-measurement, reconstructing summary stats
   * and NIOSH/OSHA dose from the persisted per-second samples.
   */
  suspend fun recoverUnfinished() {
    syncSessionIdFloor()
    for (session in dao.unfinished()) {
      val samples = dao.samples(session.id)
      if (samples.size < MIN_SECONDS_TO_KEEP) {
        dao.hardDelete(session.id)
        continue
      }
      val weightings = FrequencyWeighting.entries
      val leq = DoubleArray(weightings.size)
      val histograms = Array(weightings.size) { LevelHistogram() }
      val max = DoubleArray(weightings.size) { Double.NEGATIVE_INFINITY }
      val min = DoubleArray(weightings.size) { Double.POSITIVE_INFINITY }
      var peak = SILENCE_DBFS
      for (sample in samples) {
        val eq = doubleArrayOf(sample.eqA.toDouble(), sample.eqC.toDouble(), sample.eqZ.toDouble())
        val mx = arrayOf(sample.maxA, sample.maxC, sample.maxZ)
        val mn = arrayOf(sample.minA, sample.minC, sample.minZ)
        for (i in weightings.indices) {
          leq[i] += dbToPower(eq[i])
          histograms[i].add(eq[i])
          mx[i]?.let { if (it > max[i]) max[i] = it.toDouble() }
          mn[i]?.let { if (it < min[i]) min[i] = it.toDouble() }
        }
        if (sample.peak > peak) peak = sample.peak.toDouble()
      }
      fun finite(v: Double) = if (v.isInfinite()) Double.NaN else v
      val summary = LevelSummary(
        durationSeconds = samples.size.toDouble(),
        leqDb = DoubleArray(weightings.size) { powerToDb(leq[it] / samples.size) },
        maxDb = Array(weightings.size) { doubleArrayOf(finite(max[it]), Double.NaN) },
        minDb = Array(weightings.size) { doubleArrayOf(finite(min[it]), Double.NaN) },
        l10Db = DoubleArray(weightings.size) { histograms[it].exceeded(10.0) ?: Double.NaN },
        l50Db = DoubleArray(weightings.size) { histograms[it].exceeded(50.0) ?: Double.NaN },
        l90Db = DoubleArray(weightings.size) { histograms[it].exceeded(90.0) ?: Double.NaN },
        peakDb = peak,
      )
      val doseHistogram = histograms[FrequencyWeighting.A.ordinal]
      finish(
        session,
        SessionResult(
          endedAt = session.startedAt + samples.size * 1000L,
          offsetDb = session.offsetDb,
          summary = summary,
          doseNiosh = NoiseDose.percent(doseHistogram, session.offsetDb, DoseCriterion.Niosh),
          doseOsha = NoiseDose.percent(doseHistogram, session.offsetDb, DoseCriterion.Osha),
          bandsDbfs = null,
        ),
      )
    }
  }

  companion object {
    /** Measurements shorter than 3 seconds are discarded as accidental taps. */
    const val MIN_SECONDS_TO_KEEP = 3
    private const val DELETE_CHUNK_SIZE = 500
    internal const val MIN_OFFSET_DB = -30.0
    internal const val MAX_OFFSET_DB = 180.0
  }
}

private fun Double.orNull(): Double? = if (isNaN() || isInfinite()) null else this

private fun Double.orNullFloat(): Float? = if (isNaN() || isInfinite()) null else toFloat()

private fun LevelSecond.toEntity(sessionId: Long) = SampleEntity(
  sessionId = sessionId,
  second = index,
  eqA = eqDb[0].toFloat(),
  eqC = eqDb[1].toFloat(),
  eqZ = eqDb[2].toFloat(),
  maxA = fastMaxDb[0].orNullFloat(),
  maxC = fastMaxDb[1].orNullFloat(),
  maxZ = fastMaxDb[2].orNullFloat(),
  minA = fastMinDb[0].orNullFloat(),
  minC = fastMinDb[1].orNullFloat(),
  minZ = fastMinDb[2].orNullFloat(),
  peak = peakDb.toFloat(),
)

/** Per-sample levels for [weighting]: (Leq, Fast max, Fast min) in dBFS. */
fun SampleEntity.levels(weighting: FrequencyWeighting): Triple<Float, Float?, Float?> = when (weighting) {
  FrequencyWeighting.A -> Triple(eqA, maxA, minA)
  FrequencyWeighting.C -> Triple(eqC, maxC, minC)
  FrequencyWeighting.Z -> Triple(eqZ, maxZ, minZ)
}

/** Stored average 1/3-octave spectrum (30 bands, Z, dBFS), or null. */
fun SessionEntity.bands(): DoubleArray? =
  bandsDbfs?.split(',')?.mapNotNull { it.toDoubleOrNull() }?.toDoubleArray()?.takeIf { it.size == 30 }
