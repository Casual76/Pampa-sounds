package dev.pampa.pampasounds.sync

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.work.WorkManager
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.KeyPurpose
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.foundation.SyncStatus
import dev.antigravity.fluidengine.revisions.FluidVersion
import dev.antigravity.fluidengine.revisions.FluidVersionChoice
import dev.antigravity.fluidengine.revisions.FluidVersionDecision
import dev.antigravity.fluidengine.storage.EngineInstallId
import dev.antigravity.fluidengine.sync.FluidSync
import dev.antigravity.fluidengine.sync.FluidSyncWork
import dev.antigravity.fluidengine.sync.InMemorySyncStore
import dev.antigravity.fluidengine.sync.SqliteSyncStore
import dev.antigravity.fluidengine.sync.SyncConfig
import dev.antigravity.fluidengine.sync.SyncConflict
import dev.antigravity.fluidengine.sync.SyncDocument
import dev.antigravity.fluidengine.sync.SyncFailure
import dev.antigravity.fluidengine.sync.SyncPullResult
import dev.antigravity.fluidengine.sync.SyncPushBatch
import dev.antigravity.fluidengine.sync.SyncPushResult
import dev.antigravity.fluidengine.sync.SyncRelay
import dev.antigravity.fluidengine.sync.SyncRelayException
import dev.antigravity.fluidengine.sync.SyncResolution
import dev.antigravity.fluidengine.sync.SyncSealContext
import dev.antigravity.fluidengine.sync.SyncSealException
import dev.antigravity.fluidengine.sync.SyncSealedPayload
import dev.antigravity.fluidengine.sync.SyncSealer
import dev.antigravity.fluidengine.sync.SyncSpace
import dev.antigravity.fluidengine.sync.SyncSpaceId
import dev.antigravity.fluidengine.sync.SyncSpaceReport
import dev.pampa.pampasounds.data.SessionEntity
import dev.pampa.pampasounds.data.SessionMutation
import dev.pampa.pampasounds.data.SessionRepository
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Explicit availability state of Pampa Account encrypted sync so the UI never displays a generic
 * red error when custody keys are locked, E2E needs setup, or Store policy is not enabled yet.
 */
sealed interface SyncAvailability {
  data object SignedOut : SyncAvailability
  data object Ready : SyncAvailability
  data object Locked : SyncAvailability
  data object NeedsDoor : SyncAvailability
  data object NoE2e : SyncAvailability
  data object NotEnabledYet : SyncAvailability
}

/** Handle to an account-scoped [FluidSync] engine plus its closeable/deletable backing store. */
class AccountSyncHandle(
  val accountId: String,
  val engine: FluidSync,
  private val closer: () -> Unit = {},
  private val deleter: () -> Unit = {},
) : Closeable {
  override fun close() = closer()
  fun deletePersistence() = deleter()
}

/** Persists per-account confirmed `syncId`s, last journaled Room timestamps (clock-skew-proof H1), and last active account slug (M6 & H6). */
interface SyncedIdsStore {
  fun load(accountId: String): Set<String>
  fun save(accountId: String, ids: Set<String>)
  fun clear(accountId: String)
  fun loadJournaledUpdatedAt(accountId: String): Map<String, Long> = emptyMap()
  fun saveJournaledUpdatedAt(accountId: String, timestamps: Map<String, Long>) {}
  fun lastAccountId(): String? = null
  fun setLastAccountId(accountId: String?) {}
}

internal class SharedPrefsSyncedIdsStore(context: Context) : SyncedIdsStore {
  private val prefs = context.applicationContext.getSharedPreferences("pampa_sounds_synced_ids", Context.MODE_PRIVATE)
  private fun key(accountId: String) = "ids_${SoundsSyncCoordinator.accountStoreSlug(accountId)}"
  private fun journalKey(accountId: String) = "jts_${SoundsSyncCoordinator.accountStoreSlug(accountId)}"
  override fun load(accountId: String): Set<String> = prefs.getStringSet(key(accountId), emptySet()).orEmpty().toSet()
  override fun save(accountId: String, ids: Set<String>) {
    prefs.edit().putStringSet(key(accountId), ids.toSet()).apply()
  }
  override fun loadJournaledUpdatedAt(accountId: String): Map<String, Long> {
    val raw = prefs.getStringSet(journalKey(accountId), emptySet()).orEmpty()
    if (raw.isEmpty()) return emptyMap()
    val out = HashMap<String, Long>(raw.size)
    for (entry in raw) {
      val sep = entry.lastIndexOf(':')
      if (sep <= 0) continue
      val id = entry.substring(0, sep)
      val ts = entry.substring(sep + 1).toLongOrNull() ?: continue
      out[id] = ts
    }
    return out
  }
  override fun saveJournaledUpdatedAt(accountId: String, timestamps: Map<String, Long>) {
    val encoded = timestamps.entries.mapTo(HashSet(timestamps.size)) { (id, ts) -> "$id:$ts" }
    prefs.edit().putStringSet(journalKey(accountId), encoded).apply()
  }
  override fun clear(accountId: String) {
    prefs.edit().remove(key(accountId)).remove(journalKey(accountId)).apply()
  }
  override fun lastAccountId(): String? = prefs.getString("last_account_id", null)?.takeIf { it.isNotBlank() }
  override fun setLastAccountId(accountId: String?) {
    prefs.edit().apply {
      if (accountId.isNullOrBlank()) remove("last_account_id") else putString("last_account_id", accountId)
    }.apply()
  }
}

/**
 * Conflict descriptor binding an `engine-sync` [SyncConflict] (typically on `notes`) to local
 * session metadata for [dev.antigravity.fluidengine.revisions.FluidVersionChoiceSheet].
 */
data class SessionConflictItem(
  val syncId: String,
  val localSessionId: Long?,
  val sessionTitle: String?,
  val startedAt: Long?,
  val conflict: SyncConflict,
  val localNode: String,
) {
  val key: String get() = "$syncId:${conflict.field}"

  fun toVersionChoice(
    fallbackTitle: String,
    thisDeviceLabel: String,
    otherDeviceSingleLabel: String,
    otherDeviceNumberedLabel: (Int) -> String,
  ): FluidVersionChoice {
    val remoteCount = conflict.versions.count { it.node != localNode }
    var remoteIndex = 0
    val versions = conflict.versions.map { version ->
      val source = if (version.node == localNode) {
        thisDeviceLabel
      } else {
        remoteIndex++
        if (remoteCount > 1) otherDeviceNumberedLabel(remoteIndex) else otherDeviceSingleLabel
      }
      FluidVersion(
        id = version.revision,
        source = source,
        timeMillis = version.millis,
        text = version.text.orEmpty(),
        current = version.current,
      )
    }
    return FluidVersionChoice(
      title = sessionTitle?.takeIf { it.isNotBlank() } ?: fallbackTitle,
      versions = versions,
      key = key,
    )
  }
}

/**
 * Coordinates Room [SessionRepository] ↔ per-account `engine-sync` [FluidSync] ↔ [PampaAccount]:
 * - **Per-account isolated SQLite sync stores** (`fluid_sync_<hash>.db`): switching accounts cleanly
 *   closes the old store and opens an isolated cursor/inflight queue without contaminating Room or
 *   leaking account A's cursor/base versions into account B.
 * - **Offline-first signed-out edits**: local mutations flow through a non-blocking outbox; when
 *   signed out Room stays authoritative, and upon sign-in the seed diffs Room vs store so edits made
 *   while signed out push cleanly instead of reverting.
 * - **Safe remote wipe**: deletes only confirmed-synced finished sessions (`endedAt IS NOT NULL`),
 *   preserving any live recording and local-only unsynced measurements, and closes the SQLite WAL
 *   store cleanly before deleting its files.
 * - **Background-worker safe startup**: refreshes account state before deciding periodic schedules,
 *   never cancelling an active `FluidSyncWork.UniqueName` worker at app startup.
 */
class SoundsSyncCoordinator(
  private val repository: SessionRepository,
  private val scope: CoroutineScope,
  private val handleFactory: (accountId: String) -> AccountSyncHandle,
  private val accountIdFlow: Flow<String?>,
  private val currentAccountId: () -> String?,
  private val refreshAccount: suspend () -> String?,
  private val probeAppKey: suspend () -> AppKeyResult,
  private val syncedIdsStore: SyncedIdsStore,
  private val onPeriodicWorkChanged: (Boolean) -> Unit = {},
  private val onCancelAllWork: () -> Unit = {},
  private val onResetSealer: () -> Unit = {},
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
  /** Serializes account lifecycle transitions (always acquired BEFORE [lifecycleMutex], never inside it). */
  private val transitionMutex = Mutex()
  private val lifecycleMutex = Mutex()
  private val activeHandleRef = AtomicReference<AccountSyncHandle?>(null)
  private var observerJob: Job? = null
  private var accountJob: Job? = null
  private var outboxJob: Job? = null
  private val lastReconciledDocs = HashMap<String, SyncDocument>()

  private val _syncStatus = MutableStateFlow(SyncStatus())
  val syncStatus: StateFlow<SyncStatus> = _syncStatus.asStateFlow()

  private val _availability = MutableStateFlow<SyncAvailability>(SyncAvailability.SignedOut)
  val availability: StateFlow<SyncAvailability> = _availability.asStateFlow()

  private val _conflicts = MutableStateFlow<List<SessionConflictItem>>(emptyList())
  val conflicts: StateFlow<List<SessionConflictItem>> = _conflicts.asStateFlow()

  /** Lazy no-op fallback engine returned to `FluidSyncHost` only when signed out / unavailable. */
  private val signedOutFallbackEngine: FluidSync by lazy {
    FluidSync(
      store = InMemorySyncStore(),
      relay = SignedOutNoOpRelay,
      sealer = SignedOutNoOpSealer,
      node = "signedout",
      dispatcher = ioDispatcher,
      config = SyncConfig(pageSize = PAGE_SIZE),
    )
  }

  /**
   * Current [FluidSync] exposed to `FluidSyncHost` for WorkManager background jobs.
   * On a cold WorkManager wakeup before `start()` finishes IPC refresh, initializes the last known
   * account's per-account handle synchronously on the worker thread so pending edits sync immediately.
   */
  val engine: FluidSync
    get() {
      activeHandleRef.get()?.let { return it.engine }
      val candidateId = currentAccountId() ?: syncedIdsStore.lastAccountId() ?: return signedOutFallbackEngine
      synchronized(this) {
        activeHandleRef.get()?.let { return it.engine }
        val created = handleFactory(candidateId)
        activeHandleRef.set(created)
        return created.engine
      }
    }

  /** Starts account observation and non-blocking mutation outbox consumption off the Main thread. */
  fun start() {
    startOutboxConsumer()
    accountJob?.cancel()
    accountJob = scope.launch(ioDispatcher) {
      // Wait for initial Store cache/refresh BEFORE acting on states so startup never cancels a live worker (H3).
      val initialAccountId = runCatching { refreshAccount() }.getOrElse { currentAccountId() }
      var hadSignedInAccount = initialAccountId != null
      var lastObserved: String? = initialAccountId
      if (initialAccountId != null) {
        onAccountChanged(initialAccountId, triggerSync = true)
      }
      accountIdFlow.distinctUntilChanged().collect { accountId ->
        if (accountId == lastObserved) return@collect
        lastObserved = accountId
        if (accountId != null) {
          hadSignedInAccount = true
          onAccountChanged(accountId, triggerSync = true)
        } else if (hadSignedInAccount) {
          // Only cancel periodic sync on a real SignedIn -> SignedOut transition, never on cold-start NoStore.
          hadSignedInAccount = false
          detachActiveHandle(cancelPeriodic = true)
        }
      }
    }
  }

  private fun startOutboxConsumer() {
    if (outboxJob?.isActive == true) return
    outboxJob = scope.launch(ioDispatcher) {
      for (mutation in repository.mutationOutbox) {
        try {
          handleLocalMutation(mutation)
        } catch (e: CancellationException) {
          throw e
        } catch (t: Throwable) {
          logWarn("Failed to mirror local mutation to sync journal", t)
        }
      }
    }
  }

  private suspend fun onAccountChanged(accountId: String, triggerSync: Boolean) {
    val swapped = transitionMutex.withLock {
      val needsSwap = lifecycleMutex.withLock {
        val current = activeHandleRef.get()
        current == null || current.accountId != accountId
      }
      if (needsSwap) {
        stopObserversForTransition()
      }
      lifecycleMutex.withLock {
        syncedIdsStore.setLastAccountId(accountId)
        val current = activeHandleRef.get()
        if (current != null && current.accountId == accountId) {
          if (observerJob?.isActive != true) {
            attachObserversLocked(current)
            true
          } else {
            false
          }
        } else {
          closeActiveHandleOnlyLocked()
          onResetSealer()
          val next = handleFactory(accountId)
          activeHandleRef.set(next)
          lastReconciledDocs.clear()
          attachObserversLocked(next)
          true
        }
      }
    }
    val avail = refreshAvailabilityInternal(accountId)
    onPeriodicWorkChanged(avail == SyncAvailability.Ready)
    if (avail == SyncAvailability.Ready) {
      val handle = activeHandleRef.get()?.takeIf { it.accountId == accountId } ?: return
      if (swapped) {
        runCatching { seedLocalSessionsToSpace(handle) }
      }
      if (triggerSync) {
        syncNow()
      }
    }
  }

  private suspend fun detachActiveHandle(cancelPeriodic: Boolean) {
    transitionMutex.withLock {
      stopObserversForTransition()
      lifecycleMutex.withLock {
        syncedIdsStore.setLastAccountId(null)
        closeActiveHandleOnlyLocked()
        onResetSealer()
        lastReconciledDocs.clear()
        _syncStatus.value = SyncStatus()
        _conflicts.value = emptyList()
        _availability.value = SyncAvailability.SignedOut
      }
    }
    if (cancelPeriodic) {
      onPeriodicWorkChanged(false)
    }
  }

  /** Cancels and joins [observerJob] OUTSIDE [lifecycleMutex] so an observer waiting on the mutex never deadlocks. */
  private suspend fun stopObserversForTransition() {
    val prevJob = lifecycleMutex.withLock {
      val job = observerJob
      observerJob = null
      job
    }
    prevJob?.cancelAndJoin()
  }

  private fun closeActiveHandleOnlyLocked() {
    val prev = activeHandleRef.getAndSet(null)
    prev?.let { runCatching { it.close() } }
  }

  private fun attachObserversLocked(handle: AccountSyncHandle) {
    val targetEngine = handle.engine
    val targetSpace = targetEngine.space(SessionSyncMapper.SPACE_ID)
    observerJob = scope.launch(ioDispatcher) {
      launch {
        targetEngine.status.collect { _syncStatus.value = it }
      }
      launch {
        targetSpace.load()
        targetSpace.state.collectLatest { spaceState ->
          if (spaceState.loading) return@collectLatest
          runCatching {
            lifecycleMutex.withLock {
              if (activeHandleRef.get() !== handle) return@withLock
              reconcileFromSpaceLocked(handle, targetSpace)
              publishConflictsLocked(handle, spaceState.conflicts)
            }
          }.onFailure { t ->
            if (t is CancellationException) throw t
            logWarn("Reconcile error in sync observer", t)
          }
        }
      }
    }
  }

  private suspend fun refreshAvailabilityInternal(accountId: String?): SyncAvailability {
    if (accountId == null) {
      _availability.value = SyncAvailability.SignedOut
      return SyncAvailability.SignedOut
    }
    val next = when (runCatching { probeAppKey() }.getOrNull()) {
      is AppKeyResult.Ok -> SyncAvailability.Ready
      AppKeyResult.Locked -> SyncAvailability.Locked
      AppKeyResult.NeedsDoor -> SyncAvailability.NeedsDoor
      AppKeyResult.NoE2e -> SyncAvailability.NoE2e
      AppKeyResult.NotAllowed -> SyncAvailability.NotEnabledYet
      AppKeyResult.SignedOut, AppKeyResult.NoStore, null -> SyncAvailability.SignedOut
    }
    _availability.value = next
    return next
  }

  /**
   * Refreshes account & key availability, seeds any local diffs into the account's sync store,
   * runs a full encrypted pull+push pass, and reconciles Room safely. Never throws on network/store errors.
   */
  suspend fun syncNow(): SyncSpaceReport? = withContext(ioDispatcher) {
    try {
      val accountId = runCatching { refreshAccount() }.getOrElse { currentAccountId() } ?: return@withContext null
      // Ensure the active engine matches the refreshed account (detects background account switches!).
      if (activeHandleRef.get()?.accountId != accountId) {
        onAccountChanged(accountId, triggerSync = false)
      }
      val avail = refreshAvailabilityInternal(accountId)
      onPeriodicWorkChanged(avail == SyncAvailability.Ready)
      if (avail != SyncAvailability.Ready) return@withContext null

      lifecycleMutex.withLock {
        val handle = activeHandleRef.get()?.takeIf { it.accountId == accountId } ?: return@withLock null
        val targetSpace = handle.engine.space(SessionSyncMapper.SPACE_ID)
        targetSpace.load()
        seedLocalSessionsToSpaceLocked(handle, targetSpace)
        val report = targetSpace.sync()
        if (report.failure == null) {
          val updatedKnown = syncedIdsStore.load(accountId) + targetSpace.state.value.records.keys
          syncedIdsStore.save(accountId, updatedKnown)
        }
        reconcileFromSpaceLocked(handle, targetSpace)
        publishConflictsLocked(handle, targetSpace.state.value.conflicts)
        report
      }
    } catch (e: CancellationException) {
      throw e
    } catch (t: Throwable) {
      logWarn("syncNow failed cleanly", t)
      null
    }
  }

  /**
   * Resolves a `FluidVersionChoiceSheet` decision against `engine-sync`, reconciles Room immediately,
   * and labels any newly created "Keep Both" copies cleanly with [copySuffix].
   */
  suspend fun resolveConflict(
    item: SessionConflictItem,
    decision: FluidVersionDecision,
    copySuffix: String = "copy",
  ): SyncResolution = withContext(ioDispatcher) {
    lifecycleMutex.withLock {
      val handle = activeHandleRef.get() ?: return@withLock SyncResolution.NotFound
      val targetSpace = handle.engine.space(SessionSyncMapper.SPACE_ID)
      val result = targetSpace.resolve(
        recordId = item.syncId,
        field = item.conflict.field,
        keep = decision.keep,
        seen = decision.shown,
      )
      if (result is SyncResolution.Resolved && result.copies.isNotEmpty()) {
        for (copyId in result.copies) {
          val copyDoc = targetSpace.document(copyId)
          val baseName = copyDoc?.text(SessionSyncMapper.FIELD_NAME)?.takeIf { it.isNotBlank() }
          if (baseName != null) {
            val labeled = SessionSyncMapper.sanitizeName("$baseName ($copySuffix)")
            targetSpace.edit(copyId) { SessionSyncMapper.writeRename(this, labeled) }
          }
        }
      }
      reconcileFromSpaceLocked(handle, targetSpace)
      publishConflictsLocked(handle, targetSpace.state.value.conflicts)
      result
    }
  }

  /**
   * Handles `PampaAccount.onWiped` (remote wipe from another device):
   * stops all sync jobs, closes the SQLite WAL sync store BEFORE deleting it, deletes ONLY
   * confirmed-synced finished sessions in Room (never live recordings or unsynced local-only rows),
   * clears persisted synced-IDs and sealer watermarks, and leaves the app cleanly signed out.
   */
  suspend fun handleRemoteWipe() = withContext(ioDispatcher) {
    onCancelAllWork()
    transitionMutex.withLock {
      stopObserversForTransition()
      lifecycleMutex.withLock {
        val handle = activeHandleRef.get()
        val accountId = handle?.accountId ?: currentAccountId()
        val idsToDelete = HashSet<String>()
        if (accountId != null) {
          idsToDelete += syncedIdsStore.load(accountId)
        }
        if (handle != null) {
          val targetSpace = handle.engine.space(SessionSyncMapper.SPACE_ID)
          runCatching {
            targetSpace.load()
            idsToDelete += targetSpace.state.value.records.keys
          }
        }

        // Close SQLite WAL connection BEFORE deleting database files (M1).
        closeActiveHandleOnlyLocked()
        if (idsToDelete.isNotEmpty()) {
          repository.deleteFinishedBySyncIds(idsToDelete)
        }
        if (accountId != null) {
          syncedIdsStore.clear(accountId)
        }
        syncedIdsStore.setLastAccountId(null)
        handle?.let { runCatching { it.deletePersistence() } }
        onResetSealer()
        lastReconciledDocs.clear()
        _syncStatus.value = SyncStatus()
        _conflicts.value = emptyList()
        _availability.value = SyncAvailability.SignedOut
      }
    }
  }

  private fun recordJournaledUpdatedAt(accountId: String, syncId: String, updatedAt: Long) {
    val current = syncedIdsStore.loadJournaledUpdatedAt(accountId)
    if (current[syncId] == updatedAt) return
    val next = HashMap(current)
    next[syncId] = updatedAt
    syncedIdsStore.saveJournaledUpdatedAt(accountId, next)
  }

  private fun removeJournaledUpdatedAt(accountId: String, syncIds: Collection<String>) {
    if (syncIds.isEmpty()) return
    val current = syncedIdsStore.loadJournaledUpdatedAt(accountId)
    if (syncIds.none { it in current }) return
    val next = HashMap(current)
    syncIds.forEach { next.remove(it) }
    syncedIdsStore.saveJournaledUpdatedAt(accountId, next)
  }

  private suspend fun handleLocalMutation(mutation: SessionMutation) {
    lifecycleMutex.withLock {
      val handle = activeHandleRef.get() ?: return@withLock
      if (_availability.value != SyncAvailability.Ready) return@withLock
      val targetSpace = handle.engine.space(SessionSyncMapper.SPACE_ID)
      targetSpace.load()
      when (mutation) {
        is SessionMutation.Upserted -> {
          val session = repository.getById(mutation.sessionId) ?: return@withLock
          writeFullSessionToSpace(handle.accountId, targetSpace, session)
        }
        is SessionMutation.Renamed -> {
          val session = repository.getBySyncIdRaw(mutation.syncId)?.takeIf { it.deletedAt == null }
          val existingDoc = targetSpace.document(mutation.syncId)
          if (existingDoc == null || SessionSyncMapper.readScalars(mutation.syncId, existingDoc) == null) {
            if (session != null) writeFullSessionToSpace(handle.accountId, targetSpace, session)
          } else {
            targetSpace.edit(mutation.syncId) { SessionSyncMapper.writeRename(this, mutation.name) }
            if (session != null) recordJournaledUpdatedAt(handle.accountId, mutation.syncId, session.updatedAt)
          }
        }
        is SessionMutation.NotesUpdated -> {
          val session = repository.getBySyncIdRaw(mutation.syncId)?.takeIf { it.deletedAt == null }
          val existingDoc = targetSpace.document(mutation.syncId)
          if (existingDoc == null || SessionSyncMapper.readScalars(mutation.syncId, existingDoc) == null) {
            if (session != null) writeFullSessionToSpace(handle.accountId, targetSpace, session)
          } else {
            targetSpace.edit(mutation.syncId) { SessionSyncMapper.writeNotes(this, mutation.notes) }
            if (session != null) recordJournaledUpdatedAt(handle.accountId, mutation.syncId, session.updatedAt)
          }
        }
        is SessionMutation.Recalibrated -> {
          val session = repository.getBySyncIdRaw(mutation.syncId)?.takeIf { it.deletedAt == null }
          val existingDoc = targetSpace.document(mutation.syncId)
          if (existingDoc == null || SessionSyncMapper.readScalars(mutation.syncId, existingDoc) == null) {
            if (session != null) writeFullSessionToSpace(handle.accountId, targetSpace, session)
          } else {
            targetSpace.edit(mutation.syncId) {
              SessionSyncMapper.writeRecalibration(this, mutation.offsetDb, mutation.doseNiosh, mutation.doseOsha)
            }
            if (session != null) recordJournaledUpdatedAt(handle.accountId, mutation.syncId, session.updatedAt)
          }
        }
        is SessionMutation.Deleted -> {
          for (syncId in mutation.syncIds) {
            targetSpace.delete(syncId)
          }
          removeJournaledUpdatedAt(handle.accountId, mutation.syncIds)
        }
      }
    }
  }

  private suspend fun writeFullSessionToSpace(accountId: String, targetSpace: SyncSpace, session: SessionEntity) {
    if (session.endedAt == null || session.syncId.isBlank()) return
    val stats = repository.statsFor(session.id)
    val samples = repository.samples(session.id)
    targetSpace.edit(session.syncId) {
      SessionSyncMapper.writeFullSession(this, session, stats, samples)
    }
    recordJournaledUpdatedAt(accountId, session.syncId, session.updatedAt)
  }

  /** Idempotently seeds missing sessions, repairs partial docs, and pushes edits made while signed out (H1, M2). */
  private suspend fun seedLocalSessionsToSpace(handle: AccountSyncHandle) {
    lifecycleMutex.withLock {
      if (activeHandleRef.get() !== handle) return@withLock
      val targetSpace = handle.engine.space(SessionSyncMapper.SPACE_ID)
      targetSpace.load()
      seedLocalSessionsToSpaceLocked(handle, targetSpace)
    }
  }

  private suspend fun seedLocalSessionsToSpaceLocked(handle: AccountSyncHandle, targetSpace: SyncSpace) {
    var knownSynced = syncedIdsStore.load(handle.accountId)
    val journaled = HashMap(syncedIdsStore.loadJournaledUpdatedAt(handle.accountId))
    var journaledDirty = false
    val all = repository.allFinishedRaw()
    for (session in all) {
      val syncId = session.syncId.takeIf { it.isNotBlank() } ?: continue
      val existingDoc = targetSpace.document(syncId)
      if (session.deletedAt != null) {
        if (existingDoc != null && !existingDoc.isDeleted) {
          targetSpace.delete(syncId)
        }
        if (journaled.remove(syncId) != null) journaledDirty = true
        continue
      }
      // Never re-seed a row that was previously confirmed synced and purged from the store by a remote full-resync (M6).
      if (existingDoc == null && syncId in knownSynced) {
        repository.applyRemoteDelete(syncId)
        knownSynced = knownSynced - syncId
        syncedIdsStore.save(handle.accountId, knownSynced)
        if (journaled.remove(syncId) != null) journaledDirty = true
        continue
      }
      val existingScalars = existingDoc?.let { SessionSyncMapper.readScalars(syncId, it) }
      if (existingDoc == null || (!existingDoc.isDeleted && existingScalars == null)) {
        // Missing or corrupted partial doc -> write complete session (M2).
        val stats = repository.statsFor(session.id)
        val samples = repository.samples(session.id)
        targetSpace.edit(syncId) {
          SessionSyncMapper.writeFullSession(this, session, stats, samples)
        }
        journaled[syncId] = session.updatedAt
        journaledDirty = true
      } else if (!existingDoc.isDeleted && existingScalars != null) {
        val lastJournaled = journaled[syncId]
        val hasLocalEdit = if (lastJournaled != null) {
          session.updatedAt > lastJournaled
        } else {
          session.updatedAt > existingDoc.latestStamp.millis
        }
        if (hasLocalEdit) {
          // Local Room row was edited while signed out / disconnected -> diff fields and journal only changed ones (H1).
          val cleanName = SessionSyncMapper.sanitizeName(session.name)
          val cleanNotes = SessionSyncMapper.sanitizeNotes(session.notes)
          val nameChanged = cleanName != existingScalars.name
          val notesChanged = cleanNotes != existingScalars.notes
          val offsetChanged = abs(session.offsetDb - existingScalars.offsetDb) > 1e-6
          if (nameChanged || notesChanged || offsetChanged) {
            targetSpace.edit(syncId) {
              if (nameChanged) SessionSyncMapper.writeRename(this, cleanName)
              if (notesChanged) SessionSyncMapper.writeNotes(this, cleanNotes)
              if (offsetChanged) {
                SessionSyncMapper.writeRecalibration(this, session.offsetDb, session.doseNiosh, session.doseOsha)
              }
            }
          }
          journaled[syncId] = session.updatedAt
          journaledDirty = true
        } else if (lastJournaled == null) {
          journaled[syncId] = session.updatedAt
          journaledDirty = true
        }
      }
    }
    if (journaledDirty) {
      syncedIdsStore.saveJournaledUpdatedAt(handle.accountId, journaled)
    }
  }

  /**
   * Incremental O(changed) reconciliation from `engine-sync` into Room (M4):
   * - Diffs `records` against [lastReconciledDocs] and compares scalars before parsing any JSON.
   * - Never overwrites a Room row with unjournaled local edits (clock-skew-proof via [SyncedIdsStore], H1).
   * - Propagates both tombstones and background full-resync purges using persisted [syncedIdsStore] (M6).
   */
  private suspend fun reconcileFromSpaceLocked(handle: AccountSyncHandle, targetSpace: SyncSpace) {
    val records = targetSpace.state.value.records
    val journaled = HashMap(syncedIdsStore.loadJournaledUpdatedAt(handle.accountId))
    var journaledDirty = false
    for ((syncId, doc) in records) {
      if (lastReconciledDocs[syncId] == doc) continue
      val scalars = SessionSyncMapper.readScalars(syncId, doc) ?: continue
      val existing = repository.getBySyncIdRaw(syncId)
      if (existing != null && existing.deletedAt != null) {
        lastReconciledDocs[syncId] = doc
        continue
      }
      // Never revert a Room row that has newer local edits not yet committed to the sync store (H1).
      val lastJournaled = journaled[syncId]
      val hasPendingLocalEdit = existing != null && (
        if (lastJournaled != null) existing.updatedAt > lastJournaled else existing.updatedAt > doc.latestStamp.millis
        )
      if (hasPendingLocalEdit) {
        continue
      }
      val unchanged = existing != null &&
        existing.endedAt == scalars.endedAt &&
        existing.name == scalars.name &&
        existing.notes == scalars.notes &&
        abs(existing.offsetDb - scalars.offsetDb) <= 1e-6 &&
        existing.durationSeconds == scalars.durationSeconds &&
        existing.peakDbfs == scalars.peakDbfs &&
        existing.doseNiosh == scalars.doseNiosh &&
        existing.doseOsha == scalars.doseOsha &&
        existing.bandsDbfs == scalars.bandsDbfs
      if (unchanged) {
        if (lastJournaled != existing.updatedAt) {
          journaled[syncId] = existing.updatedAt
          journaledDirty = true
        }
        lastReconciledDocs[syncId] = doc
        continue
      }
      val needsStats = existing == null || repository.statsFor(existing.id).isEmpty()
      val needsSamples = existing == null || repository.samples(existing.id).isEmpty()
      val stats = if (needsStats) SessionSyncMapper.decodeStatsOnly(doc) else emptyList()
      val samples = if (needsSamples) SessionSyncMapper.decodeSamplesOnly(doc) else emptyList()
      val appliedUpdatedAt = repository.nowMillis()
      val session = with(SessionSyncMapper) { scalars.toSessionEntity(syncId).copy(updatedAt = appliedUpdatedAt) }
      repository.applyRemoteUpsert(session, stats, samples)
      journaled[syncId] = appliedUpdatedAt
      journaledDirty = true
      lastReconciledDocs[syncId] = doc
    }
    lastReconciledDocs.keys.retainAll(records.keys)

    // Propagate deletions (tombstones AND purged rows from background full-resync, M6).
    var knownSynced = syncedIdsStore.load(handle.accountId)
    val removedKnown = HashSet<String>()
    val localFinished = repository.allFinishedRaw()
    for (local in localFinished) {
      if (local.deletedAt != null) continue
      val syncId = local.syncId.takeIf { it.isNotBlank() } ?: continue
      if (syncId in records) continue
      val doc = targetSpace.document(syncId)
      val deletedByTombstone = doc != null && doc.isDeleted
      val purgedByFullResync = doc == null && syncId in knownSynced
      if (deletedByTombstone || purgedByFullResync) {
        val deletedAt = doc?.deleted?.millis?.takeIf { it > 0L } ?: repository.nowMillis()
        repository.applyRemoteDelete(syncId, deletedAt)
        removedKnown += syncId
        if (journaled.remove(syncId) != null) journaledDirty = true
      }
    }
    if (removedKnown.isNotEmpty()) {
      knownSynced = knownSynced - removedKnown
      syncedIdsStore.save(handle.accountId, knownSynced)
    }
    if (journaledDirty) {
      syncedIdsStore.saveJournaledUpdatedAt(handle.accountId, journaled)
    }
  }

  private fun logWarn(message: String, t: Throwable) {
    runCatching { Log.w(TAG, message, t) }
  }

  private suspend fun publishConflictsLocked(handle: AccountSyncHandle, rawConflicts: List<SyncConflict>) {
    if (rawConflicts.isEmpty()) {
      _conflicts.value = emptyList()
      return
    }
    val node = handle.engine.node
    val items = rawConflicts.mapNotNull { conflict ->
      if (conflict.versions.size < 2) return@mapNotNull null
      val local = repository.getBySyncIdRaw(conflict.recordId)
      if (local?.deletedAt != null) return@mapNotNull null
      SessionConflictItem(
        syncId = conflict.recordId,
        localSessionId = local?.id,
        sessionTitle = local?.name,
        startedAt = local?.startedAt,
        conflict = conflict,
        localNode = node,
      )
    }
    _conflicts.value = items
  }

  private object SignedOutNoOpRelay : SyncRelay {
    override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult =
      throw SyncRelayException(SyncFailure.Rejected("signed_out", "Signed out"))
    override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult =
      throw SyncRelayException(SyncFailure.Rejected("signed_out", "Signed out"))
  }

  private object SignedOutNoOpSealer : SyncSealer {
    override suspend fun seal(context: SyncSealContext, plaintext: ByteArray): SyncSealedPayload =
      throw SyncSealException("Signed out")
    override suspend fun open(context: SyncSealContext, payload: SyncSealedPayload): ByteArray =
      throw SyncSealException("Signed out")
  }

  companion object {
    private const val TAG = "SoundsSyncCoordinator"
    internal const val PAGE_SIZE = 50

    internal fun accountStoreSlug(accountId: String): String {
      val digest = MessageDigest.getInstance("SHA-256").digest(accountId.toByteArray(Charsets.UTF_8))
      return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    fun create(
      context: Context,
      repository: SessionRepository,
      scope: CoroutineScope,
    ): SoundsSyncCoordinator {
      val app = context.applicationContext
      val sealer = PampaAccountSyncSealer.forContext(app)
      val relay = PampaAccountSyncRelay.forContext(app)
      val syncedIdsStore = SharedPrefsSyncedIdsStore(app)
      return SoundsSyncCoordinator(
        repository = repository,
        scope = scope,
        handleFactory = { accountId ->
          val dbName = "fluid_sync_${accountStoreSlug(accountId)}.db"
          val store = SqliteSyncStore(app, name = dbName)
          val node = EngineInstallId.get(app)
          val fluidSync = FluidSync(
            store = store,
            relay = relay,
            sealer = sealer,
            node = node,
            dispatcher = Dispatchers.IO,
            config = SyncConfig(pageSize = PAGE_SIZE),
            scheduler = FluidSyncWork.scheduler(app),
          )
          AccountSyncHandle(
            accountId = accountId,
            engine = fluidSync,
            closer = { store.close() },
            deleter = { SQLiteDatabase.deleteDatabase(File(app.noBackupFilesDir, dbName)) },
          )
        },
        accountIdFlow = PampaAccount.state(app).map { (it as? AccountState.SignedIn)?.profile?.id },
        currentAccountId = { (PampaAccount.state(app).value as? AccountState.SignedIn)?.profile?.id },
        refreshAccount = {
          sealer.refreshSession()
          (PampaAccount.state(app).value as? AccountState.SignedIn)?.profile?.id
        },
        probeAppKey = { PampaAccount.appKey(app, KeyPurpose.APP) },
        syncedIdsStore = syncedIdsStore,
        onPeriodicWorkChanged = { active ->
          runCatching {
            if (active) {
              FluidSyncWork.schedulePeriodic(app)
            } else {
              WorkManager.getInstance(app).cancelUniqueWork(FluidSyncWork.PeriodicName)
            }
          }
        },
        onCancelAllWork = {
          runCatching {
            val wm = WorkManager.getInstance(app)
            wm.cancelUniqueWork(FluidSyncWork.PeriodicName)
            wm.cancelUniqueWork(FluidSyncWork.UniqueName)
          }
        },
        onResetSealer = { sealer.reset() },
      )
    }
  }
}
