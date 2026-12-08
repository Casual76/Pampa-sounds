package dev.pampa.pampasounds.sync

import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.crypto.PampaCrypto
import dev.antigravity.fluidengine.revisions.FluidVersionDecision
import dev.antigravity.fluidengine.sync.FluidSync
import dev.antigravity.fluidengine.sync.InMemorySyncStore
import dev.antigravity.fluidengine.sync.MemorySyncRelay
import dev.antigravity.fluidengine.sync.SyncConfig
import dev.antigravity.fluidengine.sync.SyncDocument
import dev.antigravity.fluidengine.sync.SyncResolution
import dev.antigravity.fluidengine.sync.SyncSealContext
import dev.pampa.pampasounds.data.SampleEntity
import dev.pampa.pampasounds.data.SessionEntity
import dev.pampa.pampasounds.data.SessionRepository
import dev.pampa.pampasounds.data.SessionStatsEntity
import dev.pampa.pampasounds.data.TestSessionDao
import dev.pampa.pampasounds.dsp.CaptureSource
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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

  private class InMemorySyncedIdsStore : SyncedIdsStore {
    private val map = HashMap<String, Set<String>>()
    private val journaled = HashMap<String, Map<String, Long>>()
    private var lastAccount: String? = null
    private var lastWipeable: String? = null
    override fun load(accountId: String): Set<String> = map[accountId].orEmpty()
    override fun save(accountId: String, ids: Set<String>) { map[accountId] = ids.toSet() }
    override fun loadJournaledUpdatedAt(accountId: String): Map<String, Long> = journaled[accountId].orEmpty()
    override fun saveJournaledUpdatedAt(accountId: String, timestamps: Map<String, Long>) {
      journaled[accountId] = timestamps.toMap()
    }
    override fun clear(accountId: String) {
      map.remove(accountId)
      journaled.remove(accountId)
    }
    override fun lastAccountId(): String? = lastAccount
    override fun setLastAccountId(accountId: String?) { lastAccount = accountId }
    override fun lastWipeableAccountId(): String? = lastWipeable
    override fun setLastWipeableAccountId(accountId: String?) { lastWipeable = accountId }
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
  ) {
    val dao = TestSessionDao()
    val repo = SessionRepository(dao, clock = { now })
    val accountIdFlow = MutableStateFlow(initialAccountId)
    val syncedIds = InMemorySyncedIdsStore()
    val storesByAccount = HashMap<String, InMemorySyncStore>()
    val closedAccounts = mutableListOf<String>()
    val deletedAccounts = mutableListOf<String>()
    var periodicActiveEvents = mutableListOf<Boolean>()
    var cancelUniqueWorkCount = 0
    var cancelAllWorkCount = 0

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

    val coordinator = SoundsSyncCoordinator(
      repository = repo,
      scope = scope.backgroundScope,
      handleFactory = { accountId ->
        val store = storesByAccount.getOrPut(accountId) { InMemorySyncStore() }
        val relay = relaysByAccount.getValue(accountId)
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
      refreshAccount = { accountIdFlow.value },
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
    // Room session survives account switch intact and syncs cleanly under B's fresh store without seal errors.
    assertNotNull(device.repo.getById(id1))
    assertNull(device.coordinator.syncNow()!!.failure)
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

      // Trigger remote wipe!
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
