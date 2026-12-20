package dev.pampa.pampasounds.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** Shared in-memory [SessionDao] for unit tests (eliminates duplicate fake DAOs across test suites). */
internal class TestSessionDao : SessionDao {
  private val sessions = MutableStateFlow<Map<Long, SessionEntity>>(emptyMap())
  private val stats = MutableStateFlow<Map<Long, List<SessionStatsEntity>>>(emptyMap())
  private val samples = LinkedHashMap<Long, MutableList<SampleEntity>>()

  fun rawSession(id: Long): SessionEntity? = sessions.value[id]
  fun allRawSessions(): List<SessionEntity> = sessions.value.values.toList()

  override fun observeFinished(): Flow<List<SessionListItem>> = sessions.map { map ->
    map.values
      .filter { it.endedAt != null && it.deletedAt == null }
      .sortedByDescending { it.startedAt }
      .map { s ->
        val a = stats.value[s.id]?.firstOrNull { it.weighting == 0 }
        SessionListItem(s, a?.leq, a?.maxFast)
      }
  }

  override suspend fun latestFinished(): SessionListItem? =
    sessions.value.values
      .filter { it.endedAt != null && it.deletedAt == null }
      .maxByOrNull { it.startedAt }
      ?.let { s ->
        val a = stats.value[s.id]?.firstOrNull { it.weighting == 0 }
        SessionListItem(s, a?.leq, a?.maxFast)
      }

  override fun observe(id: Long): Flow<SessionEntity?> = sessions.map { it[id]?.takeIf { s -> s.deletedAt == null } }
  override suspend fun getById(id: Long): SessionEntity? = sessions.value[id]?.takeIf { it.deletedAt == null }
  override suspend fun getBySyncIdRaw(syncId: String): SessionEntity? = sessions.value.values.firstOrNull { it.syncId == syncId }
  /** Suspends the query, like Room on its own threads. */
  var beforeAllFinished: suspend () -> Unit = {}

  override suspend fun allFinishedRaw(): List<SessionEntity> {
    beforeAllFinished()
    return sessions.value.values.filter { it.endedAt != null }
  }
  override fun observeStats(id: Long): Flow<List<SessionStatsEntity>> = stats.map { it[id].orEmpty() }
  override suspend fun statsFor(id: Long): List<SessionStatsEntity> = stats.value[id].orEmpty().sortedBy { it.weighting }
  override suspend fun samples(id: Long): List<SampleEntity> = samples[id].orEmpty().sortedBy { it.second }
  override suspend fun maxSessionId(): Long = sessions.value.keys.maxOrNull() ?: 0L

  override suspend fun upsert(session: SessionEntity) {
    sessions.value = sessions.value + (session.id to session)
  }

  /** Runs right before a new row is stored. */
  var beforeInsert: (SessionEntity) -> Unit = {}

  override suspend fun insertSessionStrict(session: SessionEntity) {
    beforeInsert(session)
    require(session.id !in sessions.value) { "Duplicate session id: ${session.id}" }
    sessions.value = sessions.value + (session.id to session)
  }

  override suspend fun upsertStats(stats: List<SessionStatsEntity>) {
    if (stats.isEmpty()) return
    val id = stats.first().sessionId
    this.stats.value = this.stats.value + (id to stats)
  }

  override suspend fun insertStatsStrict(stats: List<SessionStatsEntity>) {
    if (stats.isEmpty()) return
    val id = stats.first().sessionId
    require(id !in this.stats.value) { "Duplicate stats for session id: $id" }
    this.stats.value = this.stats.value + (id to stats)
  }

  override suspend fun insertSamples(samples: List<SampleEntity>) {
    for (s in samples) {
      this.samples.getOrPut(s.sessionId) { mutableListOf() }.add(s)
    }
  }

  override suspend fun insertSamplesStrict(samples: List<SampleEntity>) {
    for (s in samples) {
      val list = this.samples.getOrPut(s.sessionId) { mutableListOf() }
      require(list.none { it.second == s.second }) { "Duplicate sample second ${s.second} for session ${s.sessionId}" }
      list.add(s)
    }
  }

  override suspend fun rename(id: Long, name: String?, updatedAt: Long) {
    sessions.value[id]?.takeIf { it.deletedAt == null }?.let { upsert(it.copy(name = name, updatedAt = updatedAt)) }
  }

  override suspend fun updateNotes(id: Long, notes: String?, updatedAt: Long) {
    sessions.value[id]?.takeIf { it.deletedAt == null }?.let { upsert(it.copy(notes = notes, updatedAt = updatedAt)) }
  }

  override suspend fun recalibrate(id: Long, offsetDb: Double, doseNiosh: Double?, doseOsha: Double?, updatedAt: Long) {
    sessions.value[id]?.takeIf { it.deletedAt == null }?.let {
      upsert(it.copy(offsetDb = offsetDb, doseNiosh = doseNiosh, doseOsha = doseOsha, updatedAt = updatedAt))
    }
  }

  override suspend fun markDeleted(id: Long, deletedAt: Long) {
    sessions.value[id]?.takeIf { it.deletedAt == null }?.let {
      upsert(it.copy(deletedAt = deletedAt, updatedAt = deletedAt))
    }
  }

  override suspend fun markDeletedAll(ids: List<Long>, deletedAt: Long) {
    ids.forEach { markDeleted(it, deletedAt) }
  }

  /** Runs inside a single-session delete, like something happening on another thread meanwhile. */
  var duringDelete: () -> Unit = {}

  override suspend fun deleteSamplesFor(id: Long) {
    duringDelete()
    samples.remove(id)
  }

  override suspend fun deleteSamplesForAll(ids: List<Long>) {
    ids.forEach { samples.remove(it) }
  }

  override suspend fun deleteStatsFor(id: Long) {
    stats.value = stats.value - id
  }

  override suspend fun deleteStatsForAll(ids: List<Long>) {
    stats.value = stats.value - ids.toSet()
  }

  /** Runs right after a synced update of a row, like an edit made by the user meanwhile. */
  var afterUpdateFromSync: suspend (id: Long) -> Unit = {}

  override suspend fun updateFromSync(
    id: Long,
    endedAt: Long?,
    name: String?,
    notes: String?,
    offsetDb: Double,
    durationSeconds: Double,
    peakDbfs: Double?,
    doseNiosh: Double?,
    doseOsha: Double?,
    bandsDbfs: String?,
    updatedAt: Long,
  ) {
    sessions.value[id]?.takeIf { it.deletedAt == null }?.let {
      upsert(
        it.copy(
          endedAt = endedAt,
          name = name,
          notes = notes,
          offsetDb = offsetDb,
          durationSeconds = durationSeconds,
          peakDbfs = peakDbfs,
          doseNiosh = doseNiosh,
          doseOsha = doseOsha,
          bandsDbfs = bandsDbfs,
          updatedAt = updatedAt,
        ),
      )
    }
    afterUpdateFromSync(id)
  }

  /** Simulates a wipe interrupted midway. */
  var failWipe = false

  override suspend fun deleteFinishedBySyncIds(syncIds: List<String>) {
    if (failWipe) throw java.io.IOException("wipe interrupted")
    val set = syncIds.toSet()
    val toRemove = sessions.value.values.filter { it.endedAt != null && it.syncId in set }.map { it.id }
    for (id in toRemove) hardDelete(id)
  }

  override suspend fun hardDelete(id: Long) {
    sessions.value = sessions.value - id
    stats.value = stats.value - id
    samples.remove(id)
  }

  override suspend fun unfinished(): List<SessionEntity> =
    sessions.value.values.filter { it.endedAt == null && it.deletedAt == null }

  override suspend fun sampleCount(id: Long): Int = samples[id]?.size ?: 0
}
