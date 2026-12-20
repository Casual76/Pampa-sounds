package dev.pampa.pampasounds.sync

import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.crypto.PampaCrypto
import dev.antigravity.fluidengine.revisions.FluidVersionDecision
import dev.antigravity.fluidengine.sync.FluidSync
import dev.antigravity.fluidengine.sync.InMemorySyncStore
import dev.antigravity.fluidengine.sync.MemorySyncRelay
import dev.antigravity.fluidengine.sync.SyncConfig
import dev.antigravity.fluidengine.sync.SyncDocument
import dev.antigravity.fluidengine.sync.SyncPullResult
import dev.antigravity.fluidengine.sync.SyncPushBatch
import dev.antigravity.fluidengine.sync.SyncPushResult
import dev.antigravity.fluidengine.sync.SyncResolution
import dev.antigravity.fluidengine.sync.SyncSealContext
import dev.antigravity.fluidengine.sync.SyncSnapshotRelay
import dev.antigravity.fluidengine.sync.SyncSpaceId
import dev.pampa.pampasounds.data.SampleEntity
import dev.pampa.pampasounds.data.SessionEntity
import dev.pampa.pampasounds.data.SessionRepository
import dev.pampa.pampasounds.data.SessionStatsEntity
import dev.pampa.pampasounds.data.TestSessionDao
import dev.pampa.pampasounds.dsp.CaptureSource
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SoundsSyncCoordinatorTest {

  private val keyAccountA = PampaCrypto.random(32)
  private val keyAccountB = PampaCrypto.random(32)

  /** Drains both `backgroundScope` (`runCurrent`) and foreground (`advanceUntilIdle`) tasks in coroutines-test 1.9+. */
  private fun TestScope.drainAll() {
    runCurrent()
    advanceUntilIdle()
    runCurrent()
  }

  private class DeviceHarness(
    val node: String,
    val relaysByAccount: Map<String, MemorySyncRelay>,
    val keysByAccount: Map<String, ByteArray>,
    scope: TestScope,
    dispatcher: CoroutineDispatcher,
    var now: Long,
    initialAccountId: String? = "accA",
    var keyOverride: (() -> AppKeyResult)? = null,
    syncMeta: String? = null,
  ) {
    val dao = TestSessionDao()
    val repo = SessionRepository(dao, clock = { now })
    val accountIdFlow = MutableStateFlow(initialAccountId)
    private val metaDir = java.nio.file.Files.createTempDirectory("pampa-sync-meta").toFile().apply { deleteOnExit() }
    val metaFile = java.io.File(metaDir, "meta.json").apply {
      syncMeta?.let { writeText(it) }
      deleteOnExit()
    }
    val syncedIds = NoBackupSyncedIdsStore(metaFile)

    /** What the app finds if its process dies now and starts again. */
    fun storedMeta() = NoBackupSyncedIdsStore(metaFile)

    /** While [failing], the metadata file cannot be written. */
    fun breakMetaWrites(failing: Boolean) {
      if (failing) {
        metaDir.deleteRecursively()
        metaDir.writeText("not a directory")
      } else {
        metaDir.delete()
        metaDir.mkdirs()
      }
    }

    val storesByAccount = HashMap<String, InMemorySyncStore>()
    val closedAccounts = mutableListOf<String>()
    val deletedAccounts = mutableListOf<String>()
    var periodicActiveEvents = mutableListOf<Boolean>()
    var cancelUniqueWorkCount = 0
    var cancelAllWorkCount = 0

    /** The engine's durable `exitPendingAt`: a remote exit whose wipe has not completed yet. */
    var exitPending = false
    /** The Store is there but gives no usable answer: the cached account stays published. */
    var storeUnsure = false
    /** When set, every push hangs on it, like a token request waiting for the engine's session lock. */
    var pushGate: CompletableDeferred<Unit>? = null

    /** Same contract as `PampaAccountClient.syncRemoteWipe`: true for `Confirmed`. */
    suspend fun engineRefresh(): Boolean {
      if (storeUnsure) return false
      if (!exitPending) return true
      return try {
        coordinator.handleRemoteWipe()
        exitPending = false
        true
      } catch (_: java.io.IOException) {
        false
      }
    }

    /** Like the production relay: records confirmed ids from the server's own replies only. */
    private inner class ConfirmingRelay(
      private val accountId: String,
      private val relay: MemorySyncRelay,
    ) : SyncSnapshotRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int) = record(relay.pull(space, since, limit))

      override suspend fun pullSnapshot(space: SyncSpaceId, since: Long, limit: Int) =
        record(relay.pullSnapshot(space, since, limit))

      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        pushGate?.await()
        val result = relay.push(space, batch)
        val deleted = batch.changes.filter { it.deleted }.map { it.recordId }.toSet()
        syncedIds.addConfirmed(accountId, result.accepted.map { it.recordId }.toSet() - deleted)
        return result
      }

      private fun record(result: SyncPullResult): SyncPullResult {
        if (result is SyncPullResult.Rows) {
          syncedIds.addConfirmed(accountId, result.rows.filter { !it.deleted }.map { it.recordId }.toSet())
        }
        return result
      }
    }

    val sealer = PampaAccountSyncSealer(
      packageName = "dev.pampa.pampasounds",
      accountIdProvider = { accountIdFlow.value },
      appKeyProvider = {
        keyOverride?.invoke() ?: run {
          val id = accountIdFlow.value ?: return@run AppKeyResult.SignedOut
          val key = keysByAccount[id] ?: return@run AppKeyResult.NotAllowed
          AppKeyResult.Ok(1, mapOf(1 to key))
        }
      },
      elapsedMillis = { now },
    )

    val coordinator: SoundsSyncCoordinator = SoundsSyncCoordinator(
      repository = repo,
      scope = scope.backgroundScope,
      handleFactory = { accountId ->
        val store = storesByAccount.getOrPut(accountId) { InMemorySyncStore() }
        val relay = ConfirmingRelay(accountId, relaysByAccount.getValue(accountId))
        val fluidSync = FluidSync(
          store = store,
          relay = relay,
          sealer = sealer,
          node = node,
          wall = { now },
          dispatcher = dispatcher,
          config = SyncConfig(pageSize = SoundsSyncCoordinator.PAGE_SIZE),
        )
        AccountSyncHandle(
          accountId = accountId,
          engine = fluidSync,
          closer = { closedAccounts += accountId },
          deleter = {
            deletedAccounts += accountId
            storesByAccount.remove(accountId)
          },
        )
      },
      accountIdFlow = accountIdFlow,
      currentAccountId = { accountIdFlow.value },
      refreshAccount = {
        engineRefresh()
        accountIdFlow.value
      },
      confirmNoPendingWipe = { accountId -> engineRefresh() && accountIdFlow.value == accountId },
      probeAppKey = {
        keyOverride?.invoke() ?: run {
          val id = accountIdFlow.value ?: return@run AppKeyResult.SignedOut
          val key = keysByAccount[id] ?: return@run AppKeyResult.NotAllowed
          AppKeyResult.Ok(1, mapOf(1 to key))
        }
      },
      syncedIdsStore = syncedIds,
      onPeriodicWorkChanged = { periodicActiveEvents += it },
      onCancelUniqueWork = { cancelUniqueWorkCount++ },
      onCancelAllWork = { cancelAllWorkCount++ },
      onResetSealer = { sealer.reset() },
      onDeleteAccountPersistence = { accountId ->
        deletedAccounts += accountId
        storesByAccount.remove(accountId)
      },
      ioDispatcher = dispatcher,
    )
  }

  private fun buildSession(
    syncId: String,
    name: String = "Studio Recording",
    notes: String? = "Window closed.\nMic on tripod.",
    durationSeconds: Double = 3600.0,
    offsetDb: Double = 130.0,
    startedAt: Long = 1_700_000_000_000L,
    sampleCount: Int = 3600,
    leqA: Double = -45.123456,
  ): Triple<SessionEntity, List<SessionStatsEntity>, List<SampleEntity>> {
    val endedAt = startedAt + (durationSeconds * 1000.0).toLong()
    val session = SessionEntity(
      id = 0L,
      startedAt = startedAt,
      endedAt = endedAt,
      name = name,
      source = CaptureSource.Unprocessed.name,
      sampleRate = 48_000,
      offsetDb = offsetDb,
      durationSeconds = durationSeconds,
      peakDbfs = -12.0,
      doseNiosh = 12.5,
      doseOsha = 0.0,
      bandsDbfs = List(30) { "-40.00" }.joinToString(","),
      notes = notes,
      syncId = syncId,
      updatedAt = endedAt,
    )
    val stats = FrequencyWeighting.entries.map { w ->
      SessionStatsEntity(0L, w.ordinal, leqA, -35.0, -55.0, -38.0, -52.0, -40.0, -45.0, -50.0)
    }
    val samples = List(sampleCount) { sec ->
      SampleEntity(0L, sec, -45f, -44f, -43f, -40f, -39f, -38f, -50f, -49f, -48f, -20f)
    }
    return Triple(session, stats, samples)
  }

  @Test
  fun `two devices converge E2E sessions, preserve full samples and stats precision, scale recalibrated doses, resolve Keep Both with copy suffix, and propagate tombstones`() =
    runTest {
      val dispatcher = StandardTestDispatcher(testScheduler)
      val relays = mapOf("accA" to MemorySyncRelay())
      val keys = mapOf("accA" to keyAccountA)
      val deviceA = DeviceHarness("phoneA", relays, keys, this, dispatcher, now = 1_700_000_000_000L)
      val deviceB = DeviceHarness("tabletB", relays, keys, this, dispatcher, now = 1_700_000_000_500L)

      deviceA.coordinator.start()
      deviceB.coordinator.start()
      drainAll()

      // 1. Device A saves a 3600-second session with high-precision stats (-45.123456).
      val syncId = "session-uuid-1"
      val idA = deviceA.repo.saveImportedBatch(listOf(buildSession(syncId, sampleCount = 3600))).single()
      drainAll()

      assertNull(deviceA.coordinator.syncNow()!!.failure)
      assertNull(deviceB.coordinator.syncNow()!!.failure)
      drainAll()

      val syncedB = deviceB.repo.getBySyncIdRaw(syncId)!!
      assertEquals("Studio Recording", syncedB.name)
      assertEquals(3, deviceB.repo.statsFor(syncedB.id).size)
      val samplesOnB = deviceB.repo.samples(syncedB.id)
      assertTrue(
        "Expected 120..300 downsampled points, got ${samplesOnB.size}",
        samplesOnB.size in 120..SessionSyncMapper.MAX_SYNC_SAMPLES,
      )

      // 2. Device B recalibrates (+3 dB -> 133 dB -> 88 dB(A) for 1 h = 25% NIOSH) and renames while A edits notes.
      deviceB.now += 5_000_000L
      deviceB.repo.rename(syncedB.id, "Master Studio")
      deviceB.repo.recalibrate(syncedB.id, 133.0)
      assertEquals(25.0, deviceB.repo.getById(syncedB.id)!!.doseNiosh!!, 1.0) // H4: scaled dose, NOT 2%!

      deviceA.now += 5_001_000L
      deviceA.repo.updateNotes(idA, "Window closed.\nMic on tripod.\nAC turned off.")
      drainAll()

      assertNull(deviceA.coordinator.syncNow()!!.failure)
      assertNull(deviceB.coordinator.syncNow()!!.failure)
      assertNull(deviceA.coordinator.syncNow()!!.failure)
      drainAll()

      assertTrue(deviceA.coordinator.conflicts.value.isEmpty())
      assertTrue(deviceB.coordinator.conflicts.value.isEmpty())
      val mergedA = deviceA.repo.getById(idA)!!
      val mergedB = deviceB.repo.getById(syncedB.id)!!
      assertEquals("Master Studio", mergedA.name)
      assertEquals(133.0, mergedA.offsetDb, 1e-6)
      assertEquals(25.0, mergedA.doseNiosh!!, 1.0) // H4: Device A recomputed exact dose from 3600 samples!
      assertEquals("Window closed.\nMic on tripod.\nAC turned off.", mergedB.notes)
      assertEquals(3600, deviceA.repo.samples(idA).size) // Full samples preserved!
      // L6: Device A's full-precision originating stats are NOT degraded to 2 decimals.
      assertEquals(-45.123456, deviceA.repo.statsFor(idA).first { it.weighting == 0 }.leq!!, 1e-6)

      // 3. Concurrent conflicting edits on same line -> Keep Both labels copy cleanly and preserves both texts!
      deviceA.now += 5_000L
      deviceB.now += 6_000L
      deviceA.repo.updateNotes(idA, "Phone note: fan loud at 60 Hz")
      deviceB.repo.updateNotes(syncedB.id, "Tablet note: traffic outside window")
      drainAll()

      assertNull(deviceA.coordinator.syncNow()!!.failure)
      assertNull(deviceB.coordinator.syncNow()!!.failure)
      drainAll()

      val conflictItem = deviceB.coordinator.conflicts.value.single()
      val choice = conflictItem.toVersionChoice(
        fallbackTitle = "Fallback",
        thisDeviceLabel = "This device",
        otherDeviceSingleLabel = "Other device",
        otherDeviceNumberedLabel = { "Other device $it" },
      )
      assertEquals(2, choice.versions.size)
      assertTrue(choice.versions.any { it.source == "This device" })
      assertTrue(choice.versions.any { it.source == "Other device" })

      val decision = FluidVersionDecision(keep = choice.ids, shown = choice.ids)
      val resolution = deviceB.coordinator.resolveConflict(conflictItem, decision, copySuffix = "copy")
      assertTrue(resolution is SyncResolution.Resolved)
      val copySyncId = (resolution as SyncResolution.Resolved).copies.single()
      drainAll()

      val originalOnB = deviceB.repo.getBySyncIdRaw(syncId)!!
      val copyOnB = deviceB.repo.getBySyncIdRaw(copySyncId)!!
      assertEquals("Master Studio (copy)", copyOnB.name)
      assertEquals(
        setOf("Phone note: fan loud at 60 Hz", "Tablet note: traffic outside window"),
        setOf(originalOnB.notes, copyOnB.notes),
      )
      assertEquals(3, deviceB.repo.statsFor(copyOnB.id).size)
      assertTrue(deviceB.repo.samples(copyOnB.id).isNotEmpty())

      // 4. Deletion tombstone on Device B propagates cleanly to Device A.
      deviceB.now += 2_000L
      deviceB.repo.delete(syncedB.id)
      drainAll()
      assertNull(deviceB.coordinator.syncNow()!!.failure)
      assertNull(deviceA.coordinator.syncNow()!!.failure)
      drainAll()

      assertNull(deviceA.repo.getById(idA))
      assertNotNull(deviceA.repo.getBySyncIdRaw(syncId)?.deletedAt)
    }

  @Test
  fun `H1 edits made while signed out are never reverted and sync cleanly after signing back in`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val relays = mapOf("accA" to MemorySyncRelay())
    val keys = mapOf("accA" to keyAccountA)
    val deviceA = DeviceHarness("phoneA", relays, keys, this, dispatcher, now = 1_700_000_000_000L)
    val deviceB = DeviceHarness("tabletB", relays, keys, this, dispatcher, now = 1_700_000_000_500L)

    deviceA.coordinator.start()
    deviceB.coordinator.start()
    drainAll()

    val syncId = "signed-out-edit-1"
    val idA = deviceA.repo.saveImportedBatch(listOf(buildSession(syncId, name = "Before SignOut", notes = "Original", sampleCount = 10))).single()
    drainAll()
    assertNull(deviceA.coordinator.syncNow()!!.failure)
    assertNull(deviceB.coordinator.syncNow()!!.failure)
    drainAll()

    // Sign out on Device A, then rename & edit notes while signed out!
    deviceA.accountIdFlow.value = null
    drainAll()
    deviceA.now += 10_000_000L
    deviceA.repo.rename(idA, "Renamed While Signed Out")
    deviceA.repo.updateNotes(idA, "Edited offline while signed out")
    drainAll()

    // Sign back in on Device A: edits MUST survive and propagate to Device B!
    deviceA.accountIdFlow.value = "accA"
    drainAll()
    assertNull(deviceB.coordinator.syncNow()!!.failure)
    drainAll()

    assertEquals("Renamed While Signed Out", deviceA.repo.getById(idA)!!.name)
    assertEquals("Edited offline while signed out", deviceA.repo.getById(idA)!!.notes)
    val onB = deviceB.repo.getBySyncIdRaw(syncId)!!
    assertEquals("Renamed While Signed Out", onB.name)
    assertEquals("Edited offline while signed out", onB.notes)
  }

  @Test
  fun `H2 switching accounts closes old store, isolates cursors and stores, and preserves Room sessions`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val relays = mapOf("accA" to MemorySyncRelay(), "accB" to MemorySyncRelay())
    val keys = mapOf("accA" to keyAccountA, "accB" to keyAccountB)
    val device = DeviceHarness("phoneA", relays, keys, this, dispatcher, now = 1_700_000_000_000L, initialAccountId = "accA")

    device.coordinator.start()
    drainAll()

    val id1 = device.repo.saveImportedBatch(listOf(buildSession("s-a1", name = "Account A Session", sampleCount = 5))).single()
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)

    // Switch directly from accA -> accB (true -> true transition!).
    device.accountIdFlow.value = "accB"
    drainAll()

    assertTrue("Account A store must be closed on switch", "accA" in device.closedAccounts)
    assertEquals(setOf("accA", "accB"), device.storesByAccount.keys)
    // Room session survives account switch intact, but it is A's: B's fresh store syncs without it.
    assertNotNull(device.repo.getById(id1))
    assertNull(device.coordinator.syncNow()!!.failure)
    assertNull(device.coordinator.engine.space(SessionSyncMapper.SPACE_ID).document("s-a1"))
  }

  @Test
  fun `H6 remote wipe deletes only confirmed synced finished rows, keeps live and unsynced rows, and closes store before deleting`() =
    runTest {
      val dispatcher = StandardTestDispatcher(testScheduler)
      val relays = mapOf("accA" to MemorySyncRelay())
      val keys = mapOf("accA" to keyAccountA)
      val device = DeviceHarness("phoneA", relays, keys, this, dispatcher, now = 1_700_000_000_000L, initialAccountId = "accA")

      device.coordinator.start()
      drainAll()

      // 1. Confirmed synced finished session.
      val syncedId = device.repo.saveImportedBatch(listOf(buildSession("synced-1", name = "Synced", sampleCount = 5))).single()
      drainAll()
      assertNull(device.coordinator.syncNow()!!.failure)

      // 2. Active live recording (endedAt == null).
      val liveRow = SessionEntity(
        id = 999_001L, startedAt = 1_700_000_500_000L, endedAt = null, name = "Live Now",
        source = CaptureSource.Unprocessed.name, sampleRate = 48_000, offsetDb = 130.0,
        durationSeconds = 0.0, peakDbfs = null, doseNiosh = null, doseOsha = null,
        bandsDbfs = null, syncId = "live-recording", updatedAt = 1_700_000_500_000L,
      )
      device.repo.create(liveRow)

      // 3. Local-only finished session created while sync was unavailable (never confirmed on relay).
      device.keyOverride = { AppKeyResult.Locked }
      device.coordinator.syncNow()
      val unsyncedId = device.repo.saveImportedBatch(listOf(buildSession("local-only-1", name = "Local Only", sampleCount = 5))).single()
      drainAll()

      // Trigger remote wipe! The engine publishes SignedOut before it calls the handler.
      device.accountIdFlow.value = null
      device.coordinator.handleRemoteWipe()

      assertNull("Synced session must be wiped", device.dao.rawSession(syncedId))
      assertNotNull("Active live recording must NEVER be wiped", device.dao.rawSession(999_001L))
      assertNotNull("Unsynced local-only session must NEVER be wiped", device.dao.rawSession(unsyncedId))
      assertTrue("Old store must be closed before delete", "accA" in device.closedAccounts)
      assertTrue("Old store persistence must be deleted", "accA" in device.deletedAccounts)
      assertTrue(device.cancelAllWorkCount >= 1)
    }

  @Test
  fun `H3 cold startup when signed out does not cancel UniqueName work and M8 surfaces NotEnabledYet calmly`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val relays = mapOf("accA" to MemorySyncRelay())
    val keys = mapOf("accA" to keyAccountA)
    val device = DeviceHarness(
      "phoneA", relays, keys, this, dispatcher, now = 1_700_000_000_000L,
      initialAccountId = null,
    )

    device.coordinator.start()
    drainAll()
    // H3: Cold start signed-out MUST NOT cancel UniqueName or touch periodic work unnecessarily!
    assertEquals(0, device.cancelAllWorkCount)
    assertTrue(device.periodicActiveEvents.isEmpty())
    assertEquals(SyncAvailability.SignedOut, device.coordinator.availability.value)

    // M8: NotAllowed maps to SyncAvailability.NotEnabledYet without scheduling work or crashing.
    device.keyOverride = { AppKeyResult.NotAllowed }
    device.accountIdFlow.value = "accA"
    drainAll()
    assertEquals(SyncAvailability.NotEnabledYet, device.coordinator.availability.value)
    assertFalse(device.periodicActiveEvents.last())
  }

  @Test
  fun `H5 worst-case session with max name, max multi-byte notes, 2-way conflict alternative, samples, stats, and bands stays strictly under 64 KB sealed`() =
    runTest {
      val sealerA = PampaAccountSyncSealer(
        packageName = "dev.pampa.pampasounds",
        accountIdProvider = { "acc-size-test" },
        appKeyProvider = { AppKeyResult.Ok(1, mapOf(1 to keyAccountA)) },
        elapsedMillis = { 100L },
      )
      val sealerB = PampaAccountSyncSealer(
        packageName = "dev.pampa.pampasounds",
        accountIdProvider = { "acc-size-test" },
        appKeyProvider = { AppKeyResult.Ok(1, mapOf(1 to keyAccountA)) },
        elapsedMillis = { 100L },
      )
      val relay = MemorySyncRelay()
      val syncA = FluidSync(InMemorySyncStore(), relay, sealerA, node = "sizeA", wall = { 1_700_000_000_000L })
      val syncB = FluidSync(InMemorySyncStore(), relay, sealerB, node = "sizeB", wall = { 1_700_000_005_000L })
      val spaceA = syncA.space(SessionSyncMapper.SPACE_ID)
      val spaceB = syncB.space(SessionSyncMapper.SPACE_ID)

      // Worst-case multi-byte UTF-8 notes & name + 1000 samples + 30 bands + 3 stats, then force a 2-way conflict!
      val (session, stats, samples) = buildSession(
        syncId = "worst-case",
        name = "A".repeat(SessionSyncMapper.MAX_NAME_CHARS + 50),
        notes = "à".repeat(SessionSyncMapper.MAX_NOTES_CHARS + 500),
        sampleCount = 1000,
      )
      spaceA.edit("worst-case") { SessionSyncMapper.writeFullSession(this, session, stats, samples) }
      assertNull(spaceA.sync().failure)
      assertNull(spaceB.sync().failure)

      // Both sides edit the exact same multi-byte note concurrently -> creates full-size LongText conflict alternative!
      spaceA.edit("worst-case") { SessionSyncMapper.writeNotes(this, "è".repeat(SessionSyncMapper.MAX_NOTES_CHARS)) }
      spaceB.edit("worst-case") { SessionSyncMapper.writeNotes(this, "ò".repeat(SessionSyncMapper.MAX_NOTES_CHARS)) }
      assertNull(spaceA.sync().failure)
      assertNull(spaceB.sync().failure)

      val doc = spaceB.document("worst-case")!!
      assertTrue("Expected conflicted notes field", doc.conflictedFields.contains(SessionSyncMapper.FIELD_NOTES))
      val encoded = dev.antigravity.fluidengine.sync.SyncDocumentCodec.encode(doc)
      val sealed = sealerB.seal(SyncSealContext(SessionSyncMapper.SPACE_ID, "worst-case", 3L), encoded)
      assertTrue(
        "Worst-case conflicted sealed envelope (${sealed.bytes.size} B) must stay strictly under 64 KB inline limit",
        sealed.bytes.size < PampaAccountSyncRelay.INLINE_MAX_BYTES,
      )
    }

  @Test
  fun `M2 partial sync document is repaired to a full session before pushing`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val relays = mapOf("accA" to MemorySyncRelay())
    val keys = mapOf("accA" to keyAccountA)
    val deviceA = DeviceHarness("phoneA", relays, keys, this, dispatcher, now = 1_700_000_000_000L)
    val deviceB = DeviceHarness("tabletB", relays, keys, this, dispatcher, now = 1_700_000_000_500L)

    deviceA.coordinator.start()
    deviceB.coordinator.start()
    drainAll()

    val syncId = "partial-repair-1"
    val idA = deviceA.repo.saveImportedBatch(listOf(buildSession(syncId, name = "Initial", sampleCount = 10))).single()
    drainAll()
    // Simulate a corrupted/partial doc in the local store containing only `name` (missing startedAt/endedAt/etc.).
    val spaceA = deviceA.coordinator.engine.space(SessionSyncMapper.SPACE_ID)
    spaceA.edit("corrupt-partial") { SessionSyncMapper.writeRename(this, "Orphan Rename") }
    // Seed a Room row with the same syncId -> coordinator MUST repair it into a full valid session doc!
    deviceA.repo.saveImportedBatch(listOf(buildSession("corrupt-partial", name = "Repaired Session", sampleCount = 8)))
    drainAll()

    assertNull(deviceA.coordinator.syncNow()!!.failure)
    assertNull(deviceB.coordinator.syncNow()!!.failure)
    drainAll()

    val repairedOnB = deviceB.repo.getBySyncIdRaw("corrupt-partial")
    assertNotNull("Partial doc must be repaired and replicated to Device B", repairedOnB)
    assertEquals("Repaired Session", repairedOnB!!.name)
    assertNotNull(deviceA.repo.getById(idA))
  }

  @Test
  fun `M6 purged tombstone on cursor-expired full resync deletes local Room row instead of resurrecting it`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    var relayNow = 1_700_000_000_000L
    val relay = MemorySyncRelay(now = { relayNow }, tombstoneRetentionMillis = 1_000L)
    val relays = mapOf("accA" to relay)
    val keys = mapOf("accA" to keyAccountA)
    val deviceA = DeviceHarness("phoneA", relays, keys, this, dispatcher, now = relayNow)
    val deviceB = DeviceHarness("tabletB", relays, keys, this, dispatcher, now = relayNow + 500L)

    deviceA.coordinator.start()
    deviceB.coordinator.start()
    drainAll()

    val syncId = "purge-resync-1"
    val idA = deviceA.repo.saveImportedBatch(listOf(buildSession(syncId, name = "Ephemeral", sampleCount = 5))).single()
    drainAll()
    assertNull(deviceA.coordinator.syncNow()!!.failure)
    assertNull(deviceB.coordinator.syncNow()!!.failure)
    // Pull once more on Device A so its cursor advances to seq = 1 (required for CursorExpired: 1 until purgedThrough).
    assertNull(deviceA.coordinator.syncNow()!!.failure)
    drainAll()
    val idB = deviceB.repo.getBySyncIdRaw(syncId)!!.id

    // Device B deletes the session (seq = 2) and pushes; relay purges expired tombstone (purgedThrough = 2) while A is offline!
    relayNow += 2_000L
    deviceB.now = relayNow
    deviceB.repo.delete(idB)
    drainAll()
    assertNull(deviceB.coordinator.syncNow()!!.failure)
    relayNow += 5_000L
    assertEquals(1, relay.purge())

    // Device A comes back online -> cursor expired -> full resync -> row MUST be soft-deleted in Room, NOT resurrected!
    deviceA.now = relayNow
    val report = deviceA.coordinator.syncNow()!!
    assertNull(report.failure)
    assertTrue("Expected fullResync after cursor expiry", report.fullResync)
    drainAll()

    assertNull("Purged session must not remain active on Device A", deviceA.repo.getById(idA))
    assertNotNull("Purged session must be marked deleted on Device A", deviceA.repo.getBySyncIdRaw(syncId)?.deletedAt)
  }

  @Test
  fun `remote wipe preserves unpushed pending local sessions and still wipes confirmed rows even after sign-out`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val relays = mapOf("accA" to MemorySyncRelay())
    val keys = mapOf("accA" to keyAccountA)
    val device = DeviceHarness("phoneA", relays, keys, this, dispatcher, now = 1_700_000_000_000L, initialAccountId = "accA")

    device.coordinator.start()
    drainAll()

    // 1. Confirmed synced row on relay.
    val confirmedId = device.repo.saveImportedBatch(listOf(buildSession("confirmed-1", name = "Confirmed", sampleCount = 5))).single()
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)

    // 2. Local row journaled into SyncSpace while offline (pending in SyncStore, NEVER pushed to relay!).
    val pendingId = device.repo.saveImportedBatch(listOf(buildSession("pending-1", name = "Pending Local", sampleCount = 5))).single()
    drainAll()
    assertNotNull("Pending row is in SyncStore journal", device.coordinator.engine.space(SessionSyncMapper.SPACE_ID).document("pending-1"))

    // 3. Sign out BEFORE remote wipe callback fires (Codex High-3 race!).
    device.accountIdFlow.value = null
    drainAll()
    device.coordinator.handleRemoteWipe()

    assertNull("Confirmed synced row must be wiped even when sign-out raced first", device.dao.rawSession(confirmedId))
    assertNotNull("Unconfirmed pending local row MUST survive remote wipe", device.dao.rawSession(pendingId))
    assertTrue("Account store persistence must be deleted even after sign-out", "accA" in device.deletedAccounts)
  }

  @Test
  fun `a pending wipe of account A finishing while B is signing in removes A's rows and never reaches B`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val relays = mapOf("accA" to MemorySyncRelay(), "accB" to MemorySyncRelay())
    val keys = mapOf("accA" to keyAccountA, "accB" to keyAccountB)
    val device = DeviceHarness("phoneA", relays, keys, this, dispatcher, now = 1_700_000_000_000L)

    device.coordinator.start()
    drainAll()
    val syncedA = device.repo.saveImportedBatch(listOf(buildSession("a-synced", sampleCount = 5))).single()
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)
    device.accountIdFlow.value = null
    drainAll()
    val localOnly = device.repo.saveImportedBatch(listOf(buildSession("local-only", sampleCount = 5))).single()

    // B signs in while A's remote exit is still unfinished: the engine finishes it on the next read.
    device.exitPending = true
    device.accountIdFlow.value = "accB"
    drainAll()

    assertFalse("The pending exit must be settled before B takes over", device.exitPending)
    assertNull("A's confirmed session must be wiped", device.dao.rawSession(syncedA))
    assertNotNull("Sessions never sent to A must survive", device.dao.rawSession(localOnly))
    assertEquals(listOf("accA"), device.deletedAccounts)
    assertNull(device.coordinator.syncNow()!!.failure)
    val spaceB = device.coordinator.engine.space(SessionSyncMapper.SPACE_ID)
    assertNull("A's session must not be handed over to B", spaceB.document("a-synced"))
    assertNotNull(spaceB.document("local-only"))
  }

  @Test
  fun `a late wipe never deletes sessions or sync data of the account that is signed in`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val relays = mapOf("accA" to MemorySyncRelay(), "accB" to MemorySyncRelay())
    val keys = mapOf("accA" to keyAccountA, "accB" to keyAccountB)
    val device = DeviceHarness("phoneA", relays, keys, this, dispatcher, now = 1_700_000_000_000L, initialAccountId = "accB")

    device.coordinator.start()
    drainAll()
    val syncedB = device.repo.saveImportedBatch(listOf(buildSession("b-synced", sampleCount = 5))).single()
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)

    device.coordinator.handleRemoteWipe()
    drainAll()

    assertNotNull("B's confirmed session must survive", device.dao.rawSession(syncedB))
    assertTrue(device.deletedAccounts.isEmpty())
    assertEquals(setOf("b-synced"), device.syncedIds.load("accB"))
    assertEquals("B's scheduled work must not be cancelled", 0, device.cancelAllWorkCount)
    assertEquals(SyncAvailability.Ready, device.coordinator.availability.value)
  }

  private fun TestScope.twoAccountDevice(
    node: String,
    relays: Map<String, MemorySyncRelay>,
    initialAccountId: String?,
  ) = DeviceHarness(
    node, relays, mapOf("accA" to keyAccountA, "accB" to keyAccountB), this, StandardTestDispatcher(testScheduler),
    now = 1_700_000_000_000L, initialAccountId = initialAccountId,
  )

  private fun TestScope.switchTo(device: DeviceHarness, accountId: String?) {
    device.accountIdFlow.value = accountId
    drainAll()
  }

  /** What a brand new device signed in to [accountId] receives from the server. */
  private suspend fun TestScope.seenByNewDevice(relays: Map<String, MemorySyncRelay>, accountId: String): Map<String, String?> {
    val fresh = twoAccountDevice("fresh${accountId}${testScheduler.currentTime}", relays, accountId)
    fresh.coordinator.start()
    drainAll()
    assertNull(fresh.coordinator.syncNow()!!.failure)
    drainAll()
    return fresh.dao.allRawSessions().filter { it.deletedAt == null }.associate { it.syncId to it.notes }
  }

  @Test
  fun `a session stays with its account, and an edit made under another one reaches only its owner`() = runTest {
    val relays = mapOf("accA" to MemorySyncRelay(), "accB" to MemorySyncRelay())
    val device = twoAccountDevice("phone", relays, "accB")
    device.coordinator.start()
    drainAll()
    val ofB = device.repo.saveImportedBatch(listOf(buildSession("of-b", notes = "Common", sampleCount = 5))).single()
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)

    switchTo(device, "accA")
    device.now += 10_000L
    device.repo.updateNotes(ofB, "Edited")
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)
    assertEquals(emptyMap<String, String?>(), seenByNewDevice(relays, "accA"))
    assertEquals("A never confirmed it, so wiping A must not delete it", emptySet<String>(), device.syncedIds.load("accA"))

    switchTo(device, "accB")
    assertNull(device.coordinator.syncNow()!!.failure)
    assertEquals(mapOf("of-b" to "Edited"), seenByNewDevice(relays, "accB"))
  }

  @Test
  fun `a session on both servers is never overwritten, deleted or wiped through the other account`() = runTest {
    val relays = mapOf("accA" to MemorySyncRelay(), "accB" to MemorySyncRelay())
    val phoneOfA = twoAccountDevice("phoneOfA", relays, "accA")
    phoneOfA.coordinator.start()
    drainAll()
    val onPhoneOfA = phoneOfA.repo.saveImportedBatch(listOf(buildSession("both", notes = "Private to A"))).single()
    drainAll()
    assertNull(phoneOfA.coordinator.syncNow()!!.failure)

    // Room moved to this device with a transfer, the sync metadata did not: B takes the session over.
    val device = twoAccountDevice("phone", relays, "accB")
    val local = device.repo.saveImportedBatch(listOf(buildSession("both", notes = "Common"))).single()
    device.coordinator.start()
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)

    switchTo(device, "accA")
    assertNull(device.coordinator.syncNow()!!.failure)
    assertEquals("Precondition: A's server has it too", setOf("both"), device.syncedIds.load("accA"))
    assertEquals("Common", device.dao.rawSession(local)!!.notes)

    phoneOfA.now += 10_000L
    phoneOfA.repo.delete(onPhoneOfA)
    drainAll()
    assertNull(phoneOfA.coordinator.syncNow()!!.failure)
    assertNull(device.coordinator.syncNow()!!.failure)
    assertNull(device.dao.rawSession(local)!!.deletedAt)

    switchTo(device, null)
    device.exitPending = true
    switchTo(device, "accB")
    assertNull(device.coordinator.syncNow()!!.failure)

    assertTrue("accA" in device.deletedAccounts)
    assertEquals("The full resolution samples survive", 3600, device.dao.samples(local).size)
    assertEquals(mapOf("both" to "Common"), seenByNewDevice(relays, "accB"))
  }

  @Test
  fun `deleting a session under another account does not delete that account's copy`() = runTest {
    val relays = mapOf("accA" to MemorySyncRelay(), "accB" to MemorySyncRelay())
    val phoneOfA = twoAccountDevice("phoneOfA", relays, "accA")
    phoneOfA.coordinator.start()
    drainAll()
    phoneOfA.repo.saveImportedBatch(listOf(buildSession("both", notes = "Of A", sampleCount = 5)))
    drainAll()
    assertNull(phoneOfA.coordinator.syncNow()!!.failure)
    val device = twoAccountDevice("phone", relays, "accB")
    val local = device.repo.saveImportedBatch(listOf(buildSession("both", notes = "Of B", sampleCount = 5))).single()
    device.coordinator.start()
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)

    device.now += 10_000L
    device.repo.delete(local)
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)
    switchTo(device, "accA")
    assertNull(device.coordinator.syncNow()!!.failure)

    assertEquals(emptyMap<String, String?>(), seenByNewDevice(relays, "accB"))
    assertEquals(mapOf("both" to "Of A"), seenByNewDevice(relays, "accA"))
  }

  @Test
  fun `sessions A never sent survive its wipe, stay out of B, and sync when A is back`() = runTest {
    val relays = mapOf("accA" to MemorySyncRelay(), "accB" to MemorySyncRelay())
    val device = twoAccountDevice("phone", relays, "accA")
    device.coordinator.start()
    drainAll()
    device.repo.saveImportedBatch(listOf(buildSession("unsent", notes = "Private A", sampleCount = 5)))
    drainAll()
    device.keyOverride = { AppKeyResult.Locked }
    device.coordinator.syncNow()
    device.repo.saveImportedBatch(listOf(buildSession("while-locked", notes = "Private A too", sampleCount = 5)))
    drainAll()
    device.keyOverride = null

    device.accountIdFlow.value = null
    device.exitPending = true
    drainAll()
    switchTo(device, "accB")
    assertNull(device.coordinator.syncNow()!!.failure)

    assertTrue("accA" in device.deletedAccounts)
    assertEquals(2, device.dao.allRawSessions().count { it.deletedAt == null })
    assertEquals(emptyMap<String, String?>(), seenByNewDevice(relays, "accB"))

    switchTo(device, "accA")
    assertNull(device.coordinator.syncNow()!!.failure)
    assertEquals(
      mapOf("unsent" to "Private A", "while-locked" to "Private A too"),
      seenByNewDevice(relays, "accA"),
    )
  }

  @Test
  fun `an edit of B made while A's wipe is interrupted is kept and synced`() = runTest {
    val relays = mapOf("accA" to MemorySyncRelay(), "accB" to MemorySyncRelay())
    val device = twoAccountDevice("phone", relays, "accB")
    device.coordinator.start()
    drainAll()
    val ofB = device.repo.saveImportedBatch(listOf(buildSession("of-b", notes = "Common", sampleCount = 5))).single()
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)
    switchTo(device, "accA")
    val ofA = device.repo.saveImportedBatch(listOf(buildSession("of-a", sampleCount = 5))).single()
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)

    switchTo(device, null)
    device.exitPending = true
    device.dao.failWipe = true
    switchTo(device, "accB")
    device.now += 10_000L
    device.repo.updateNotes(ofB, "B pending")
    drainAll()
    device.dao.failWipe = false
    advanceTimeBy(SoundsSyncCoordinator.ACTIVATION_RETRY_MIN_MILLIS * 4)
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)

    assertNull(device.dao.rawSession(ofA))
    assertEquals("B pending", device.dao.rawSession(ofB)!!.notes)
    assertEquals(mapOf("of-b" to "B pending"), seenByNewDevice(relays, "accB"))
  }

  @Test
  fun `a session recorded while B waits for the Store belongs to B, not to the handle still open`() = runTest {
    val relays = mapOf("accA" to MemorySyncRelay(), "accB" to MemorySyncRelay())
    val device = twoAccountDevice("phone", relays, "accA")
    device.coordinator.start()
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)

    device.storeUnsure = true
    switchTo(device, "accB")
    device.repo.saveImportedBatch(listOf(buildSession("of-b", notes = "Private B", sampleCount = 5)))
    drainAll()
    device.storeUnsure = false
    assertNull(device.coordinator.syncNow()!!.failure)
    assertEquals(mapOf("of-b" to "Private B"), seenByNewDevice(relays, "accB"))

    device.accountIdFlow.value = null
    device.exitPending = true
    drainAll()
    switchTo(device, "accA")
    assertNull(device.coordinator.syncNow()!!.failure)
    assertEquals(emptyMap<String, String?>(), seenByNewDevice(relays, "accA"))
  }

  @Test
  fun `a session recorded for B while A's handle is still syncing is not taken by A`() = runTest {
    val relays = mapOf("accA" to MemorySyncRelay(), "accB" to MemorySyncRelay())
    val device = twoAccountDevice("phone", relays, "accA")
    device.coordinator.start()
    drainAll()
    var published = false
    device.dao.beforeAllFinished = {
      if (!published) {
        published = true
        device.accountIdFlow.value = "accB"
        device.repo.saveImportedBatch(listOf(buildSession("of-b", notes = "Private B", sampleCount = 5)))
      }
    }
    device.coordinator.syncNow()
    drainAll()
    assertTrue("Precondition: B signed in during A's pass", published)
    assertNull(device.coordinator.syncNow()!!.failure)

    assertEquals(emptyMap<String, String?>(), seenByNewDevice(relays, "accA"))
    assertEquals(mapOf("of-b" to "Private B"), seenByNewDevice(relays, "accB"))
  }

  @Test
  fun `a received session keeps its owner when the pass that stored it is interrupted`() = runTest {
    val relays = mapOf("accA" to MemorySyncRelay(), "accB" to MemorySyncRelay())
    val other = twoAccountDevice("other", relays, "accA")
    other.coordinator.start()
    drainAll()
    other.repo.saveImportedBatch(listOf(buildSession("incoming", notes = "Private A", sampleCount = 5)))
    drainAll()
    assertNull(other.coordinator.syncNow()!!.failure)

    val device = twoAccountDevice("phone", relays, "accA")
    device.repo.saveImportedBatch(listOf(buildSession("outgoing", sampleCount = 5)))
    device.dao.beforeInsert = {
      assertTrue("The owner is on disk before Room has the row", it.syncId in device.storedMeta().claimedByOthers("accB"))
    }
    var interrupted = false
    device.dao.beforeAllFinished = {
      if (!interrupted && device.dao.allRawSessions().any { it.syncId == "incoming" }) {
        interrupted = true
        kotlinx.coroutines.awaitCancellation()
      }
    }
    device.coordinator.start()
    drainAll()
    assertTrue("Precondition: a pass was interrupted after storing the session", interrupted)

    switchTo(device, "accB")
    assertNull(device.coordinator.syncNow()!!.failure)
    assertEquals(emptyMap<String, String?>(), seenByNewDevice(relays, "accB"))
  }

  @Test
  fun `a session belongs to the account it was recorded under, even when another one is back before it is mirrored`() = runTest {
    val relays = mapOf("accA" to MemorySyncRelay(), "accB" to MemorySyncRelay())
    val device = twoAccountDevice("phone", relays, "accB")
    device.coordinator.start()
    drainAll()
    device.dao.beforeInsert = {
      assertTrue("The owner is on disk before Room has the row", it.syncId in device.storedMeta().claimedByOthers("accA"))
    }
    val imported = buildSession("imported", notes = "Private B", sampleCount = 5)
    val recorded = buildSession("recorded", notes = "Private B too", sampleCount = 5).first
      .copy(id = device.repo.allocateSessionId(), endedAt = null)
    device.repo.saveImportedBatch(listOf(imported))
    device.repo.create(recorded)
    // A is back before anything above reached the sync journal, and while B's recording is still running.
    device.accountIdFlow.value = "accA"
    val silence = List(3) { doubleArrayOf(-50.0, -50.0) }.toTypedArray()
    val levels = DoubleArray(3) { -50.0 }
    device.repo.finish(
      recorded,
      dev.pampa.pampasounds.data.SessionResult(
        endedAt = device.now,
        offsetDb = 130.0,
        summary = dev.pampa.pampasounds.dsp.LevelSummary(
          durationSeconds = 5.0, leqDb = levels, maxDb = silence, minDb = silence,
          l10Db = levels, l50Db = levels, l90Db = levels, peakDb = -20.0,
        ),
        doseNiosh = 1.0,
        doseOsha = 1.0,
        bandsDbfs = null,
      ),
    )
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)
    assertEquals(emptyMap<String, String?>(), seenByNewDevice(relays, "accA"))

    switchTo(device, "accB")
    assertNull(device.coordinator.syncNow()!!.failure)
    assertEquals(mapOf("imported" to "Private B", "recorded" to "Private B too"), seenByNewDevice(relays, "accB"))
  }

  @Test
  fun `a session two accounts shared before the update never gives B the note of A`() = runTest {
    val relays = mapOf("accA" to MemorySyncRelay(), "accB" to MemorySyncRelay())
    val before = twoAccountDevice("phone", relays, "accB")
    before.coordinator.start()
    drainAll()
    val common = buildSession("shared", notes = "Common", sampleCount = 5)
    before.repo.saveImportedBatch(listOf(common))
    drainAll()
    assertNull(before.coordinator.syncNow()!!.failure)

    val a = SoundsSyncCoordinator.accountStoreSlug("accA")
    val b = SoundsSyncCoordinator.accountStoreSlug("accB")
    val revision = common.first.updatedAt
    val device = DeviceHarness(
      "phone", relays, mapOf("accA" to keyAccountA, "accB" to keyAccountB), this, StandardTestDispatcher(testScheduler),
      // Later than everything above, so a note of A sent to B would win there.
      now = revision + 60_000L, initialAccountId = "accB",
      syncMeta = """{"lastWipeableAccountId":"accA","confirmed":{"$a":["shared"],"$b":["shared"]},""" +
        """"journaled":{"$a":{"shared":${revision + 10}},"$b":{"shared":$revision}}}""",
    )
    // The same phone after the update: B's sync store is still there.
    device.storesByAccount += before.storesByAccount
    device.dao.upsert(common.first.copy(id = 1L, notes = "Private to A", updatedAt = revision + 10))
    device.exitPending = true
    device.coordinator.start()
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)

    assertTrue("accA" in device.deletedAccounts)
    assertEquals("B gets its own version back", "Common", device.dao.allRawSessions().single().notes)
    assertEquals(mapOf("shared" to "Common"), seenByNewDevice(relays, "accB"))
  }

  @Test
  fun `a received session is not stored until its owner can be saved`() = runTest {
    val relays = mapOf("accA" to MemorySyncRelay(), "accB" to MemorySyncRelay())
    val other = twoAccountDevice("other", relays, "accA")
    other.coordinator.start()
    drainAll()
    other.repo.saveImportedBatch(listOf(buildSession("incoming", notes = "Private A", sampleCount = 5)))
    drainAll()
    assertNull(other.coordinator.syncNow()!!.failure)

    val device = twoAccountDevice("phone", relays, "accA")
    device.breakMetaWrites(failing = true)
    device.coordinator.start()
    drainAll()
    device.coordinator.syncNow()
    device.repo.saveImportedBatch(listOf(buildSession("recorded", notes = "Private A too", sampleCount = 5)))
    drainAll()
    assertEquals("Only the user's own measurement is stored", listOf("recorded"), device.dao.allRawSessions().map { it.syncId })
    assertEquals(mapOf("incoming" to "Private A"), seenByNewDevice(relays, "accA"))

    device.breakMetaWrites(failing = false)
    assertNull(device.coordinator.syncNow()!!.failure)
    drainAll()
    assertEquals(setOf("incoming", "recorded"), device.storedMeta().claimedByOthers("accB"))
    assertEquals(setOf("incoming", "recorded"), device.dao.allRawSessions().map { it.syncId }.toSet())
    assertEquals(mapOf("incoming" to "Private A", "recorded" to "Private A too"), seenByNewDevice(relays, "accA"))
  }

  @Test
  fun `an edit made right after a synced update is sent even if its mutation is lost`() = runTest {
    val relays = mapOf("accA" to MemorySyncRelay(), "accB" to MemorySyncRelay())
    val device = twoAccountDevice("phone", relays, "accA")
    val other = twoAccountDevice("other", relays, "accA")
    device.coordinator.start()
    other.coordinator.start()
    drainAll()
    val id = device.repo.saveImportedBatch(listOf(buildSession("s", notes = "First", sampleCount = 5))).single()
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)
    assertNull(other.coordinator.syncNow()!!.failure)
    drainAll()
    other.now += 10_000L
    other.repo.rename(other.dao.allRawSessions().single().id, "Renamed elsewhere")
    drainAll()
    assertNull(other.coordinator.syncNow()!!.failure)

    // Written straight to Room, as if the process died before the outbox was read.
    device.now += 20_000L
    device.dao.afterUpdateFromSync = {
      device.dao.afterUpdateFromSync = {}
      device.dao.updateNotes(id, "Edited meanwhile", device.dao.rawSession(id)!!.updatedAt + 1L)
    }
    assertNull(device.coordinator.syncNow()!!.failure)
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)

    assertEquals("Renamed elsewhere", device.dao.rawSession(id)!!.name)
    assertEquals("Edited meanwhile", device.dao.rawSession(id)!!.notes)
    assertEquals(mapOf("s" to "Edited meanwhile"), seenByNewDevice(relays, "accA"))
  }

  @Test
  fun `an id confirmed while a remote deletion is being applied is not lost`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val relays = mapOf("accA" to MemorySyncRelay())
    val keys = mapOf("accA" to keyAccountA)
    val phone = DeviceHarness("phoneA", relays, keys, this, dispatcher, now = 1_700_000_000_000L)
    val tablet = DeviceHarness("tabletA", relays, keys, this, dispatcher, now = 1_700_000_000_000L)
    phone.coordinator.start()
    tablet.coordinator.start()
    drainAll()
    phone.repo.saveImportedBatch(listOf(buildSession("doomed", sampleCount = 5)))
    drainAll()
    assertNull(phone.coordinator.syncNow()!!.failure)
    assertNull(tablet.coordinator.syncNow()!!.failure)
    drainAll()
    tablet.now += 10_000L
    tablet.repo.delete(tablet.dao.allRawSessions().single().id)
    drainAll()
    assertNull(tablet.coordinator.syncNow()!!.failure)

    var confirmedMeanwhile = false
    phone.dao.duringDelete = {
      confirmedMeanwhile = true
      phone.syncedIds.addConfirmed("accA", setOf("just-confirmed"))
    }
    phone.now += 20_000L
    assertNull(phone.coordinator.syncNow()!!.failure)
    drainAll()

    assertTrue("Precondition: the confirmation arrived during the deletion", confirmedMeanwhile)
    assertEquals(setOf("just-confirmed"), phone.syncedIds.load("accA"))
  }

  /** A synced on account A, then A is remotely signed out and its wipe fails midway. */
  private suspend fun TestScope.deviceWithInterruptedWipeOfA(): Pair<DeviceHarness, Long> {
    val accounts = listOf("accA", "accB", "accC")
    val device = DeviceHarness(
      "phoneA",
      accounts.associateWith { MemorySyncRelay() },
      mapOf("accA" to keyAccountA, "accB" to keyAccountB, "accC" to PampaCrypto.random(32)),
      this,
      StandardTestDispatcher(testScheduler),
      now = 1_700_000_000_000L,
    )
    device.coordinator.start()
    drainAll()
    val syncedA = device.repo.saveImportedBatch(listOf(buildSession("a-synced", sampleCount = 5))).single()
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)
    device.accountIdFlow.value = null
    device.exitPending = true
    device.dao.failWipe = true
    assertFalse(device.engineRefresh())
    drainAll()
    return device to syncedA
  }

  @Test
  fun `an interrupted wipe of A keeps B inactive even for WorkManager, then B activates by itself`() = runTest {
    val (device, syncedA) = deviceWithInterruptedWipeOfA()

    device.accountIdFlow.value = "accB"
    drainAll()
    device.coordinator.engine // what FluidSyncWorker reads
    assertNull("B must not sync while A's wipe is unfinished", device.coordinator.syncNow())
    assertNull("B must not adopt A's rows", device.storesByAccount["accB"])
    assertNotNull(device.dao.rawSession(syncedA))

    // Nobody taps "sync": the signed-in account id never changes again, only the retry can activate B.
    device.dao.failWipe = false
    advanceTimeBy(SoundsSyncCoordinator.ACTIVATION_RETRY_MIN_MILLIS * 4)
    drainAll()

    assertNull(device.dao.rawSession(syncedA))
    assertEquals(SyncAvailability.Ready, device.coordinator.availability.value)
    assertEquals("accB", device.syncedIds.lastWipeableAccountId())
    assertNull(device.coordinator.engine.space(SessionSyncMapper.SPACE_ID).document("a-synced"))
  }

  @Test
  fun `A signing back in during its interrupted wipe keeps its sessions`() = runTest {
    val (device, syncedA) = deviceWithInterruptedWipeOfA()

    device.accountIdFlow.value = "accB"
    drainAll()
    device.accountIdFlow.value = "accA"
    device.dao.failWipe = false
    drainAll()
    advanceTimeBy(SoundsSyncCoordinator.ACTIVATION_RETRY_MIN_MILLIS * 4)
    drainAll()

    assertNull(device.coordinator.syncNow()!!.failure)
    assertNotNull("A is signed in again: its session must survive", device.dao.rawSession(syncedA))
    assertFalse("accA" in device.deletedAccounts)
    assertNull(device.storesByAccount["accB"])
  }

  @Test
  fun `an exit of A finished late never hits C when B signs in afterwards`() = runTest {
    val (device, syncedA) = deviceWithInterruptedWipeOfA()

    device.accountIdFlow.value = "accC"
    drainAll()
    device.dao.failWipe = false
    assertNull(device.coordinator.syncNow()!!.failure)
    assertNull(device.dao.rawSession(syncedA))
    val syncedC = device.repo.saveImportedBatch(listOf(buildSession("c-synced", sampleCount = 5))).single()
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)

    device.accountIdFlow.value = "accB"
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)

    assertNotNull(device.dao.rawSession(syncedC))
    assertFalse("accC" in device.deletedAccounts)
  }

  @Test
  fun `an unanswered Store keeps the new account inactive until A's exit is known`() = runTest {
    val (device, syncedA) = deviceWithInterruptedWipeOfA()
    device.dao.failWipe = false
    device.storeUnsure = true

    device.accountIdFlow.value = "accB"
    drainAll()
    assertNull(device.coordinator.syncNow())
    assertEquals("accA", device.syncedIds.lastWipeableAccountId())
    assertNull(device.storesByAccount["accB"])

    device.storeUnsure = false
    assertNull(device.coordinator.syncNow()!!.failure)
    assertNull(device.dao.rawSession(syncedA))
    assertFalse("accB" in device.deletedAccounts)
  }

  @Test
  fun `a remote wipe does not wait for a sync pass that is itself waiting for the engine`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val device = DeviceHarness(
      "phoneA", mapOf("accA" to MemorySyncRelay()), mapOf("accA" to keyAccountA), this, dispatcher,
      now = 1_700_000_000_000L,
    )
    device.coordinator.start()
    drainAll()
    val unsent = device.repo.saveImportedBatch(listOf(buildSession("unsent", sampleCount = 5))).single()
    drainAll()
    device.pushGate = CompletableDeferred() // never completes: only the wipe's end could release it
    val sync = backgroundScope.launch { device.coordinator.syncNow() }
    runCurrent()
    assertTrue("The pass must be in flight", sync.isActive)

    device.accountIdFlow.value = null
    val wipe = backgroundScope.launch { device.coordinator.handleRemoteWipe() }
    drainAll()

    assertTrue("The wipe must complete", wipe.isCompleted)
    assertTrue(sync.isCompleted)
    assertTrue("accA" in device.deletedAccounts)
    assertNotNull(device.dao.rawSession(unsent))
  }

  @Test
  fun `sessions left pending by a capped but successful pass are never treated as confirmed`() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val device = DeviceHarness(
      "phoneA", mapOf("accA" to MemorySyncRelay()), mapOf("accA" to keyAccountA), this, dispatcher,
      now = 1_700_000_000_000L,
    )
    device.coordinator.start()
    drainAll()
    // One more than the engine sends in a pass (4 rounds of 100).
    device.repo.saveImportedBatch(List(401) { buildSession("bulk-$it", sampleCount = 1) })
    drainAll()
    assertNull(device.coordinator.syncNow()!!.failure)
    assertEquals("Precondition: the pass is capped", 400, device.syncedIds.load("accA").size)

    device.accountIdFlow.value = null
    device.coordinator.handleRemoteWipe()

    assertEquals("The session never sent must survive", 1, device.dao.allRawSessions().size)
  }

  @Test
  fun `optimistic applyRemoteUpsert never clobbers a concurrent local edit and NoBackupSyncedIdsStore round-trips atomically`() =
    runTest {
      val dao = TestSessionDao()
      var now = 1_700_000_000_000L
      val repo = SessionRepository(dao, clock = { now })
      val (session, stats, samples) = buildSession("opt-1", name = "Initial", notes = "Original", sampleCount = 5)
      val id = repo.saveImportedBatch(listOf(Triple(session, stats, samples))).single()
      val staleUpdatedAt = repo.getById(id)!!.updatedAt

      // Concurrent local notes edit bumps updatedAt strictly above staleUpdatedAt.
      now += 100L
      repo.updateNotes(id, "Fresh local note")

      // Stale remote upsert with old expectedUpdatedAt MUST abort cleanly (return null) and preserve local note!
      val applied = repo.applyRemoteUpsert(
        session = session.copy(notes = "Stale remote note", updatedAt = now + 50L),
        stats = stats,
        samples = samples,
        expectedUpdatedAt = staleUpdatedAt,
      )
      assertNull("Stale remote upsert must abort when Room revision changed", applied)
      assertEquals("Fresh local note", repo.getById(id)!!.notes)

      // NoBackupSyncedIdsStore atomic JSON persistence round-trip & empty-store seed safety (Medium-2).
      val tmpFile = java.io.File.createTempFile("pampa_sync_meta_test", ".json")
      try {
        val store1 = NoBackupSyncedIdsStore(tmpFile)
        store1.addConfirmed("accA", setOf("id-1", "id-2"))
        store1.saveJournaledUpdatedAt("accA", mapOf("id-1" to 42L))
        store1.setLastAccountId("accA")
        store1.setLastWipeableAccountId("accA")

        val store2 = NoBackupSyncedIdsStore(tmpFile)
        assertEquals(setOf("id-1", "id-2"), store2.load("accA"))
        assertEquals(mapOf("id-1" to 42L), store2.loadJournaledUpdatedAt("accA"))
        assertEquals("accA", store2.lastAccountId())
        assertEquals("accA", store2.lastWipeableAccountId())
        store2.removeConfirmed("accA", setOf("id-1"))
        assertEquals(setOf("id-2"), NoBackupSyncedIdsStore(tmpFile).load("accA"))

        store2.saveJournaledUpdatedAt("accA", mapOf("id-2" to 1L, "unsent" to 2L))
        assertEquals(emptySet<String>(), store2.claimedByOthers("accA"))
        store2.forgetConfirmed("accA")
        val store3 = NoBackupSyncedIdsStore(tmpFile)
        assertEquals(emptySet<String>(), store3.load("accA"))
        assertEquals("Only sessions A never confirmed stay its own", setOf("id-1", "unsent"), store3.claimedByOthers("accB"))
      } finally {
        tmpFile.delete()
      }
    }

  @Test
  fun `SessionSyncMapper rejects invalid documents and preserves downsample endpoints`() {
    assertNull(SessionSyncMapper.fromDocument("empty", SyncDocument.Empty))
    val samples = List(500) { sec ->
      SampleEntity(1L, sec, -40f, -40f, -40f, null, null, null, null, null, null, -20f)
    }
    val down = SessionSyncMapper.downsampleTimeline(samples, SessionSyncMapper.MAX_SYNC_SAMPLES)
    assertEquals(SessionSyncMapper.MAX_SYNC_SAMPLES, down.size)
    assertEquals(0, down.first().second)
    assertEquals(499, down.last().second)
  }
}
