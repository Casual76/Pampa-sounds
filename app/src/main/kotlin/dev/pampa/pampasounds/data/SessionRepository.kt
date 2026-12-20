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
import dev.pampa.pampasounds.sync.SessionSyncMapper
import dev.pampa.pampasounds.ui.format.isRawDbfsSession
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import kotlin.math.abs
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

/** Recomputes NIOSH and OSHA dose percentages from A-weighted dBFS samples and a new [offsetDb]. */
internal fun computeRecalibratedDoses(
  eqADbfs: Iterable<Double>,
  offsetDb: Double,
  secondsPerEntry: Double = 1.0,
): Pair<Double, Double> {
  val histogram = LevelHistogram()
  for (value in eqADbfs) {
    if (value.isFinite()) histogram.add(value)
  }
  val niosh = NoiseDose.percent(histogram, offsetDb, DoseCriterion.Niosh, secondsPerEntry = secondsPerEntry)
  val osha = NoiseDose.percent(histogram, offsetDb, DoseCriterion.Osha, secondsPerEntry = secondsPerEntry)
  return niosh to osha
}

/** True when [sampleCount] represents a full 1-second local recording rather than a downsampled synced summary. */
internal fun hasCompleteLocalSamples(sampleCount: Int, durationSeconds: Double): Boolean =
  sampleCount > 0 && durationSeconds > 0.0 && sampleCount.toDouble() >= durationSeconds * 0.9

/** Local session mutation carrying the exact committed Room `updatedAt` revision for [dev.pampa.pampasounds.sync.SoundsSyncCoordinator]. */
sealed interface SessionMutation {
  data class Upserted(val sessionId: Long, val updatedAt: Long) : SessionMutation
  data class Renamed(val syncId: String, val name: String?, val updatedAt: Long) : SessionMutation
  data class NotesUpdated(val syncId: String, val notes: String?, val updatedAt: Long) : SessionMutation
  data class Recalibrated(
    val syncId: String,
    val offsetDb: Double,
    val doseNiosh: Double?,
    val doseOsha: Double?,
    val updatedAt: Long,
  ) : SessionMutation
  data class Deleted(val syncIds: List<String>) : SessionMutation
}

class SessionRepository(
  private val dao: SessionDao,
  private val clock: () -> Long = { System.currentTimeMillis() },
) {
  private val lastAllocatedId = AtomicLong(0L)

  /** Unbounded in-memory mutation outbox: repository writes never block on or fail due to sync. */
  internal val mutationOutbox = Channel<SessionMutation>(Channel.UNLIMITED)

  /** Current local wall-clock timestamp used for session `updatedAt` tracking. */
  internal fun nowMillis(): Long = clock()

  /** Records which account new sessions belong to. Called before Room stores them, so the owner is never unknown later. */
  internal var claimNewSessions: suspend (syncIds: List<String>) -> Unit = {}

  private fun enqueueMutation(mutation: SessionMutation) {
    mutationOutbox.trySend(mutation)
  }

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

  suspend fun statsFor(id: Long): List<SessionStatsEntity> = dao.statsFor(id)

  suspend fun getById(id: Long): SessionEntity? = dao.getById(id)

  suspend fun getBySyncIdRaw(syncId: String): SessionEntity? = dao.getBySyncIdRaw(syncId)

  suspend fun allFinishedRaw(): List<SessionEntity> = dao.allFinishedRaw()

  suspend fun rename(id: Long, name: String?) {
    val clean = SessionSyncMapper.sanitizeName(name)
    val existing = dao.getById(id) ?: return
    val committedAt = dao.renameMonotonic(id, clean, clock()) ?: return
    if (existing.endedAt != null && existing.syncId.isNotBlank()) {
      enqueueMutation(SessionMutation.Renamed(existing.syncId, clean, committedAt))
    }
  }

  suspend fun updateNotes(id: Long, notes: String?) {
    val clean = SessionSyncMapper.sanitizeNotes(notes)
    val existing = dao.getById(id) ?: return
    val committedAt = dao.updateNotesMonotonic(id, clean, clock()) ?: return
    if (existing.endedAt != null && existing.syncId.isNotBlank()) {
      enqueueMutation(SessionMutation.NotesUpdated(existing.syncId, clean, committedAt))
    }
  }

  /**
   * Shifts a saved session's calibration offset to [newOffsetDb] (rounded to 0.1 dB within safe
   * calibration bounds) and recomputes its NIOSH/OSHA dose from stored A-weighted dBFS samples
   * (scaling each entry cleanly when operating on a downsampled synced timeline).
   */
  suspend fun recalibrate(id: Long, newOffsetDb: Double): Boolean {
    if (!newOffsetDb.isFinite()) return false
    val clampedOffset = ((newOffsetDb.coerceIn(MIN_OFFSET_DB, MAX_OFFSET_DB)) * 10.0).roundToInt() / 10.0
    val session = dao.getById(id) ?: return false
    val samples = dao.samples(id)
    val (niosh, osha) = if (samples.isNotEmpty() && !isRawDbfsSession(session.source, clampedOffset)) {
      val secondsPerEntry = if (
        session.durationSeconds > 0.0 && !hasCompleteLocalSamples(samples.size, session.durationSeconds)
      ) {
        session.durationSeconds / samples.size.toDouble()
      } else {
        1.0
      }
      withContext(Dispatchers.Default) {
        computeRecalibratedDoses(samples.map { it.eqA.toDouble() }, clampedOffset, secondsPerEntry = secondsPerEntry)
      }
    } else {
      null to null
    }
    val committedAt = dao.recalibrateMonotonic(id, clampedOffset, niosh, osha, clock()) ?: return false
    if (session.endedAt != null && session.syncId.isNotBlank()) {
      enqueueMutation(SessionMutation.Recalibrated(session.syncId, clampedOffset, niosh, osha, committedAt))
    }
    return true
  }

  suspend fun delete(id: Long) {
    val existing = dao.getById(id)
    dao.softDelete(id, clock())
    if (existing != null && existing.endedAt != null && existing.syncId.isNotBlank()) {
      enqueueMutation(SessionMutation.Deleted(listOf(existing.syncId)))
    }
  }

  suspend fun deleteMany(ids: Collection<Long>) {
    if (ids.isEmpty()) return
    val syncIds = ids.mapNotNull { id ->
      dao.getById(id)?.takeIf { it.endedAt != null && it.syncId.isNotBlank() }?.syncId
    }
    val now = clock()
    ids.chunked(DELETE_CHUNK_SIZE).forEach { chunk -> dao.softDeleteAll(chunk, now) }
    if (syncIds.isNotEmpty()) {
      enqueueMutation(SessionMutation.Deleted(syncIds))
    }
  }

  /**
   * Reconciles a remote synced session into Room without firing local mutation echo events.
   * When a remote recalibration arrives on the originating device with full 1-second samples,
   * recomputes exact NIOSH/OSHA doses locally so downsampled estimates never degrade precision.
   */
  suspend fun applyRemoteUpsert(
    session: SessionEntity,
    stats: List<SessionStatsEntity>,
    samples: List<SampleEntity>,
    expectedUpdatedAt: Long? = null,
  ): Long? {
    val existing = dao.getBySyncIdRaw(session.syncId)
    val effectiveSession = if (existing != null && existing.deletedAt == null) {
      val localSamples = dao.samples(existing.id)
      val offsetChanged = abs(existing.offsetDb - session.offsetDb) > 1e-6
      if (hasCompleteLocalSamples(localSamples.size, existing.durationSeconds)) {
        if (isRawDbfsSession(existing.source, session.offsetDb)) {
          session.copy(doseNiosh = null, doseOsha = null)
        } else if (offsetChanged || existing.doseNiosh == null || existing.doseOsha == null) {
          val (exactNiosh, exactOsha) = withContext(Dispatchers.Default) {
            computeRecalibratedDoses(localSamples.map { it.eqA.toDouble() }, session.offsetDb, secondsPerEntry = 1.0)
          }
          session.copy(doseNiosh = exactNiosh, doseOsha = exactOsha)
        } else {
          // Keep full-precision originating doses when offset did not change.
          session.copy(doseNiosh = existing.doseNiosh, doseOsha = existing.doseOsha)
        }
      } else {
        session
      }
    } else {
      session
    }

    val insertedId = dao.applyRemoteUpsert(
      effectiveSession,
      stats,
      samples,
      maxOf(clock(), lastAllocatedId.get() + 1L),
      expectedUpdatedAt = expectedUpdatedAt,
    )
    if (insertedId != null) {
      lastAllocatedId.updateAndGet { prev -> maxOf(prev, insertedId) }
    }
    return insertedId
  }

  /** Applies a remote deletion tombstone cleanly without firing local mutation echo events. */
  suspend fun applyRemoteDelete(syncId: String, deletedAt: Long = clock()) {
    dao.applyRemoteDelete(syncId, deletedAt)
  }

  /** Removes only confirmed-synced finished sessions (invoked on `PampaAccount.onWiped` remote wipe). */
  suspend fun deleteFinishedBySyncIds(syncIds: Collection<String>) {
    if (syncIds.isEmpty()) return
    syncIds.chunked(DELETE_CHUNK_SIZE).forEach { chunk -> dao.deleteFinishedBySyncIds(chunk) }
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
          name = SessionSyncMapper.sanitizeName(session.name),
          notes = SessionSyncMapper.sanitizeNotes(session.notes),
          syncId = session.syncId.ifBlank { UUID.randomUUID().toString() },
          updatedAt = if (session.updatedAt > 0L) session.updatedAt else (session.endedAt ?: session.startedAt),
        ),
        stats,
        samples,
      )
    }
    claimNewSessions(normalized.map { it.first.syncId })
    val ids = dao.insertImportedBatch(normalized, maxOf(now, lastAllocatedId.get() + 1L))
    ids.maxOrNull()?.let { maxId -> lastAllocatedId.updateAndGet { prev -> maxOf(prev, maxId) } }
    ids.zip(normalized).forEach { (id, triple) ->
      enqueueMutation(SessionMutation.Upserted(id, triple.first.updatedAt))
    }
    return ids
  }

  // --- Writes from MeterEngine ---

  suspend fun create(session: SessionEntity) {
    val normalized = session.copy(
      syncId = session.syncId.ifBlank { UUID.randomUUID().toString() },
      updatedAt = if (session.updatedAt > 0L) session.updatedAt else session.startedAt,
    )
    claimNewSessions(listOf(normalized.syncId))
    dao.insertSessionStrict(normalized)
  }

  suspend fun appendSeconds(sessionId: Long, seconds: List<LevelSecond>) {
    if (seconds.isEmpty()) return
    dao.insertSamples(seconds.map { it.toEntity(sessionId) })
  }

  suspend fun finish(session: SessionEntity, result: SessionResult) {
    val summary = result.summary
    val syncId = session.syncId.ifBlank { UUID.randomUUID().toString() }
    // Already claimed by [create], unless nobody was signed in then.
    claimNewSessions(listOf(syncId))
    dao.upsert(
      session.copy(
        endedAt = result.endedAt,
        offsetDb = result.offsetDb,
        durationSeconds = summary.durationSeconds,
        peakDbfs = summary.peakDb.orNull(),
        doseNiosh = result.doseNiosh,
        doseOsha = result.doseOsha,
        bandsDbfs = result.bandsDbfs?.joinToString(",") { "%.2f".format(Locale.ROOT, it) },
        syncId = syncId,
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
    enqueueMutation(SessionMutation.Upserted(session.id, result.endedAt))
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
