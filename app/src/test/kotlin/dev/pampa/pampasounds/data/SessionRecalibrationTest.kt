package dev.pampa.pampasounds.data

import dev.pampa.pampasounds.dsp.CaptureSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionRecalibrationTest {

  @Test
  fun `computeRecalibratedDoses doubles NIOSH dose on +3 dB shift and OSHA dose on +5 dB shift`() {
    // 1 hour (3600 s) at -45 dBFS:
    // offset 130 dB -> 85 dB(A): 1/8 of 8-hour NIOSH limit = 12.5%
    // offset 133 dB -> 88 dB(A): 1/4 of 8-hour NIOSH limit = 25.0%
    val samples = List(3600) { -45.0 }
    val (niosh85, _) = computeRecalibratedDoses(samples, offsetDb = 130.0)
    val (niosh88, _) = computeRecalibratedDoses(samples, offsetDb = 133.0)
    assertEquals(12.5, niosh85, 0.5)
    assertEquals(25.0, niosh88, 1.0)

    // offset 135 dB -> 90 dB(A): 1/8 of 8-hour OSHA limit = 12.5%
    // offset 140 dB -> 95 dB(A): 1/4 of 8-hour OSHA limit = 25.0%
    val (_, osha90) = computeRecalibratedDoses(samples, offsetDb = 135.0)
    val (_, osha95) = computeRecalibratedDoses(samples, offsetDb = 140.0)
    assertEquals(12.5, osha90, 0.5)
    assertEquals(25.0, osha95, 1.0)
  }

  @Test
  fun `recalibrate updates offsetDb, NIOSH-OSHA doses, and updatedAt timestamp`() = runTest {
    val dao = FakeSessionDao()
    var now = 10_000L
    val repo = SessionRepository(dao, clock = { now })

    val session = SessionEntity(
      id = 1L,
      startedAt = 1_000L,
      endedAt = 4_600_000L,
      name = "Workshop",
      source = CaptureSource.Unprocessed.name,
      sampleRate = 48_000,
      offsetDb = 130.0,
      durationSeconds = 3600.0,
      peakDbfs = -10.0,
      doseNiosh = 12.5,
      doseOsha = 0.0,
      bandsDbfs = null,
      syncId = "sync-1",
      updatedAt = 4_600_000L,
    )
    dao.upsert(session)
    dao.insertSamples(
      List(3600) { sec ->
        SampleEntity(1L, sec, -45f, -45f, -45f, -44f, -44f, -44f, -46f, -46f, -46f, -35f)
      },
    )

    now = 20_000L
    assertTrue(repo.recalibrate(1L, newOffsetDb = 133.0))
    val updated = dao.getById(1L)!!
    assertEquals(133.0, updated.offsetDb, 1e-6)
    assertEquals(25.0, updated.doseNiosh!!, 1.0)
    assertEquals(20_000L, updated.updatedAt)

    assertFalse(repo.recalibrate(999L, newOffsetDb = 130.0))
    assertFalse(repo.recalibrate(1L, newOffsetDb = Double.NaN))
    assertFalse(repo.recalibrate(1L, newOffsetDb = Double.POSITIVE_INFINITY))
  }

  @Test
  fun `recalibrate rounds offset to 0_1 dB, clamps bounds, and clears stale dose when samples are empty`() = runTest {
    val dao = FakeSessionDao()
    val repo = SessionRepository(dao, clock = { 50_000L })
    dao.upsert(
      SessionEntity(
        id = 10L, startedAt = 1_000L, endedAt = 2_000L, name = "No samples", source = CaptureSource.Unprocessed.name,
        sampleRate = 48_000, offsetDb = 130.0, durationSeconds = 10.0, peakDbfs = null,
        doseNiosh = 42.0, doseOsha = 15.0, bandsDbfs = null, syncId = "sync-10", updatedAt = 2_000L,
      ),
    )
    assertTrue(repo.recalibrate(10L, newOffsetDb = 130.0 + 0.1f.toDouble()))
    val updated = dao.getById(10L)!!
    assertEquals(130.1, updated.offsetDb, 1e-9)
    assertNull(updated.doseNiosh)
    assertNull(updated.doseOsha)

    assertTrue(repo.recalibrate(10L, newOffsetDb = 500.0))
    assertEquals(SessionRepository.MAX_OFFSET_DB, dao.getById(10L)!!.offsetDb, 1e-9)
  }

  @Test
  fun `updateNotes trims whitespace, clears blank notes, and deleteMany soft-deletes tombstones`() = runTest {
    val dao = FakeSessionDao()
    var now = 5_000L
    val repo = SessionRepository(dao, clock = { now })
    val base = SessionEntity(
      id = 1L, startedAt = 100L, endedAt = 200L, name = "A", source = "Unprocessed",
      sampleRate = 48_000, offsetDb = 130.0, durationSeconds = 10.0, peakDbfs = null,
      doseNiosh = null, doseOsha = null, bandsDbfs = null,
    )
    repo.create(base)
    repo.create(base.copy(id = 2L, name = "B"))
    assertTrue(dao.getById(1L)!!.syncId.isNotBlank())

    now = 6_000L
    repo.updateNotes(1L, "  Window closed  ")
    assertEquals("Window closed", dao.getById(1L)!!.notes)
    assertEquals(6_000L, dao.getById(1L)!!.updatedAt)

    now = 7_000L
    repo.updateNotes(1L, "   ")
    assertNull(dao.getById(1L)!!.notes)

    now = 8_000L
    repo.deleteMany(listOf(1L, 2L))
    assertNull(dao.getById(1L))
    assertNull(dao.getById(2L))
    // Tombstones remain in storage with deletedAt/updatedAt set for E2E sync while samples/stats are cleared.
    assertEquals(8_000L, dao.rawSession(1L)?.deletedAt)
    assertEquals(8_000L, dao.rawSession(2L)?.deletedAt)
    assertEquals(0, dao.sampleCount(1L))
  }

  @Test
  fun `allocateSessionId and saveImportedBatch never collide with existing sessions or tombstones`() = runTest {
    val dao = FakeSessionDao()
    val fixedNow = 100_000L
    val repo = SessionRepository(dao, clock = { fixedNow })

    // Pre-existing session at fixedNow (simulating concurrent live recording or tombstone).
    dao.insertSessionStrict(
      SessionEntity(
        id = fixedNow, startedAt = fixedNow, endedAt = null, name = "Live",
        source = CaptureSource.Unprocessed.name, sampleRate = 48_000, offsetDb = 130.0,
        durationSeconds = 0.0, peakDbfs = null, doseNiosh = null, doseOsha = null,
        bandsDbfs = null, syncId = "live-1", updatedAt = fixedNow,
      ),
    )
    repo.syncSessionIdFloor()

    val nextLiveId = repo.allocateSessionId(fixedNow)
    assertTrue(nextLiveId > fixedNow)

    val imported = SessionEntity(
      id = 0L, startedAt = fixedNow, endedAt = fixedNow + 1000L, name = "Import 1",
      source = "ImportedAudio", sampleRate = 48_000, offsetDb = 0.0,
      durationSeconds = 1.0, peakDbfs = -6.0, doseNiosh = null, doseOsha = null,
      bandsDbfs = null, syncId = "imp-1", updatedAt = fixedNow,
    )
    val batchIds = repo.saveImportedBatch(
      listOf(
        Triple(imported, listOf(SessionStatsEntity(0L, 0, -9.0, -8.0, -10.0, null, null, null, null, null)), emptyList()),
        Triple(imported.copy(name = "Import 2", syncId = "imp-2"), emptyList(), emptyList()),
      ),
    )
    assertEquals(2, batchIds.size)
    assertTrue(batchIds.all { it > fixedNow })
    assertEquals(2, batchIds.toSet().size)
    assertEquals("Live", dao.rawSession(fixedNow)?.name)
  }

  @Test
  fun `recalibrate clears dose when imported audio is set to raw 0 dB offset and computes dose when calibrated`() = runTest {
    val dao = FakeSessionDao()
    val repo = SessionRepository(dao, clock = { 50_000L })
    val rawImport = SessionEntity(
      id = 20L, startedAt = 1_000L, endedAt = 3_601_000L, name = "Studio Clip",
      source = "ImportedAudio", sampleRate = 48_000, offsetDb = 0.0, durationSeconds = 3600.0,
      peakDbfs = -10.0, doseNiosh = null, doseOsha = null, bandsDbfs = null,
      syncId = "sync-20", updatedAt = 3_601_000L,
    )
    dao.upsert(rawImport)
    dao.insertSamples(
      List(3600) { sec -> SampleEntity(20L, sec, -45f, -45f, -45f, -44f, -44f, -44f, -46f, -46f, -46f, -35f) },
    )

    assertTrue(repo.recalibrate(20L, newOffsetDb = 130.0))
    assertEquals(12.5, dao.getById(20L)!!.doseNiosh!!, 0.5)

    assertTrue(repo.recalibrate(20L, newOffsetDb = 0.0))
    assertNull(dao.getById(20L)!!.doseNiosh)
    assertNull(dao.getById(20L)!!.doseOsha)
  }
}

private class FakeSessionDao : SessionDao {
  private val sessions = MutableStateFlow<Map<Long, SessionEntity>>(emptyMap())
  private val stats = MutableStateFlow<Map<Long, List<SessionStatsEntity>>>(emptyMap())
  private val samples = LinkedHashMap<Long, MutableList<SampleEntity>>()

  fun rawSession(id: Long): SessionEntity? = sessions.value[id]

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
  override fun observeStats(id: Long): Flow<List<SessionStatsEntity>> = stats.map { it[id].orEmpty() }
  override suspend fun samples(id: Long): List<SampleEntity> = samples[id].orEmpty().sortedBy { it.second }

  override suspend fun maxSessionId(): Long = sessions.value.keys.maxOrNull() ?: 0L

  override suspend fun upsert(session: SessionEntity) {
    sessions.value = sessions.value + (session.id to session)
  }

  override suspend fun insertSessionStrict(session: SessionEntity) {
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

  override suspend fun deleteSamplesFor(id: Long) {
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

  override suspend fun hardDelete(id: Long) {
    sessions.value = sessions.value - id
    stats.value = stats.value - id
    samples.remove(id)
  }

  override suspend fun unfinished(): List<SessionEntity> =
    sessions.value.values.filter { it.endedAt == null && it.deletedAt == null }

  override suspend fun sampleCount(id: Long): Int = samples[id]?.size ?: 0
}
