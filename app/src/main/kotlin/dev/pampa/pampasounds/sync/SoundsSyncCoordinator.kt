package dev.pampa.pampasounds.sync

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.work.WorkManager
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.KeyPurpose
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.RemoteWipeSyncResult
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
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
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

/**
 * Account-scoped [FluidSync] handle with generation/active tracking and safe in-flight drain
 * before closing or deleting its backing SQLite store (prevents cross-account credential mixing
 * and use-after-close races on account switch or remote wipe).
 */
class AccountSyncHandle(
  val accountId: String,
  val engine: FluidSync,
  private val activeFlag: AtomicBoolean = AtomicBoolean(true),
  private val closer: () -> Unit = {},
  private val deleter: () -> Unit = {},
) : Closeable {
  private val inFlightLock = Any()
  private val inFlight = HashSet<Job>()

  val isActive: Boolean get() = activeFlag.get()

  /** Runs [block] as a cancellable in-flight pass; null when the handle is, or becomes, inactive. */
  internal suspend fun <T : Any> runInFlight(block: suspend () -> T): T? = coroutineScope {
    val pass = async(start = CoroutineStart.LAZY) { block() }
    val entered = synchronized(inFlightLock) { activeFlag.get() && inFlight.add(pass) }
    if (!entered) {
      pass.cancel()
      return@coroutineScope null
    }
    // Only once it has really ended: a cancelled caller leaves here while the pass may still be using SQLite.
    pass.invokeOnCompletion { synchronized(inFlightLock) { inFlight.remove(pass) } }
    try {
      pass.await()
    } catch (e: CancellationException) {
      currentCoroutineContext().ensureActive()
      if (activeFlag.get()) throw e
      null
    }
  }

  /**
   * Marks this handle inactive, cancels any in-flight sync pass and awaits its end BEFORE SQLite is closed.
   * Cancelling matters: during a remote wipe the engine holds its session lock, and a pass waiting for a
   * token needs that same lock to return, so merely awaiting it would never finish.
   */
  internal suspend fun invalidateAndCancelInFlight() {
    val passes = synchronized(inFlightLock) {
      activeFlag.set(false)
      inFlight.toList()
    }
    passes.forEach { it.cancel() }
    passes.joinAll()
  }

  override fun close() {
    activeFlag.set(false)
    closer()
  }

  fun deletePersistence() {
    activeFlag.set(false)
    deleter()
  }
}

/**
 * Persists per-account server-confirmed `syncId`s, last journaled Room revisions (clock-skew-proof),
 * and active/wipeable account slugs alongside `SqliteSyncStore` in `noBackupFilesDir`.
 */
interface SyncedIdsStore {
  fun load(accountId: String): Set<String>
  fun save(accountId: String, ids: Set<String>)
  fun addConfirmed(accountId: String, ids: Set<String>) {
    if (ids.isEmpty()) return
    save(accountId, load(accountId) + ids)
  }
  fun removeConfirmed(accountId: String, ids: Set<String>) {
    if (ids.isEmpty()) return
    save(accountId, load(accountId) - ids)
  }
  /** After a remote wipe: drops [accountId]'s confirmed ids. Its unsent sessions stay its own. */
  fun forgetConfirmed(accountId: String)
  /** Last mirrored Room revision per session. Having an entry here is what makes a session belong to the account. */
  fun loadJournaledUpdatedAt(accountId: String): Map<String, Long>
  /** Updates the revisions of sessions [accountId] already owns; the others keep theirs. */
  fun saveJournaledUpdatedAt(accountId: String, timestamps: Map<String, Long>)
  /**
   * Makes [accountId] the owner of the [revisions] that have none, each starting at its revision.
   * Throws when owners are not safely stored: whoever calls must not go on to send or store those sessions.
   */
  fun claim(accountId: String, revisions: Map<String, Long>)
  /** Sessions that belong to any account other than [accountId]. */
  fun claimedByOthers(accountId: String): Set<String>
  fun lastAccountId(): String? = null
  fun setLastAccountId(accountId: String?) {}
  fun lastWipeableAccountId(): String? = lastAccountId()
  fun setLastWipeableAccountId(accountId: String?) {}
}

/**
 * Atomic file-backed [SyncedIdsStore] living inside `context.noBackupFilesDir` right next to
 * `SqliteSyncStore` so OEM device transfers or cloud backups can never split sync metadata from
 * the local sync journal.
 */
internal class NoBackupSyncedIdsStore(private val file: File) : SyncedIdsStore {
  private val lock = Any()
  private var loaded = false
  private val confirmedBySlug = HashMap<String, MutableSet<String>>()
  private val journaledBySlug = HashMap<String, MutableMap<String, Long>>()
  private var lastAccount: String? = null
  private var lastWipeableAccount: String? = null
  /** Why the last write failed; null when the file holds everything in memory. */
  private var saveFailure: Throwable? = null

  private fun slug(accountId: String) = SoundsSyncCoordinator.accountStoreSlug(accountId)

  private fun ensureLoadedLocked() {
    if (loaded) return
    loaded = true
    if (!file.exists()) return
    val root = runCatching { Json.parseToJsonElement(file.readText(Charsets.UTF_8)) as? JsonObject }.getOrNull()
      ?: return
    lastAccount = (root["lastAccountId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    lastWipeableAccount = (root["lastWipeableAccountId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    (root["confirmed"] as? JsonObject)?.forEach { (k, v) ->
      val set = (v as? JsonArray)?.mapNotNullTo(HashSet()) { (it as? JsonPrimitive)?.contentOrNull } ?: return@forEach
      confirmedBySlug[k] = set
    }
    (root["journaled"] as? JsonObject)?.forEach { (k, v) ->
      val map = HashMap<String, Long>()
      (v as? JsonObject)?.forEach { (id, tsEl) ->
        val ts = (tsEl as? JsonPrimitive)?.longOrNull ?: return@forEach
        map[id] = ts
      }
      journaledBySlug[k] = map
    }
    keepOneOwnerLocked()
  }

  /**
   * Up to `1.2.0` on engine R36 a session could be recorded under several accounts. It stays with the one that mirrored
   * the latest revision, because that is what Room holds; the others still have their own version on their server.
   */
  private fun keepOneOwnerLocked() {
    val active = lastWipeableAccount?.let(::slug)
    val owners = HashMap<String, String>()
    for ((s, revisions) in journaledBySlug) {
      for ((id, revision) in revisions) {
        val owner = owners[id]
        val ownerRevision = owner?.let { journaledBySlug.getValue(it).getValue(id) }
        if (ownerRevision == null || revision > ownerRevision || (revision == ownerRevision && s == active)) owners[id] = s
      }
    }
    for ((s, revisions) in journaledBySlug) revisions.keys.retainAll { owners[it] == s }
  }

  private fun persistLocked() {
    val payload = buildJsonObject {
      lastAccount?.let { put("lastAccountId", it) }
      lastWipeableAccount?.let { put("lastWipeableAccountId", it) }
      put(
        "confirmed",
        buildJsonObject {
          for ((k, ids) in confirmedBySlug) {
            if (ids.isNotEmpty()) {
              put(k, buildJsonArray { ids.forEach { add(JsonPrimitive(it)) } })
            }
          }
        },
      )
      put(
        "journaled",
        buildJsonObject {
          for ((k, map) in journaledBySlug) {
            if (map.isNotEmpty()) {
              put(k, buildJsonObject { map.forEach { (id, ts) -> put(id, ts) } })
            }
          }
        },
      )
    }.toString()
    runCatching {
      file.parentFile?.mkdirs()
      val tmp = File(file.parentFile, "${file.name}.tmp")
      tmp.writeText(payload, Charsets.UTF_8)
      if (!tmp.renameTo(file)) {
        file.writeText(payload, Charsets.UTF_8)
        tmp.delete()
      }
    }.also { saveFailure = it.exceptionOrNull() }
  }

  override fun load(accountId: String): Set<String> = synchronized(lock) {
    ensureLoadedLocked()
    confirmedBySlug[slug(accountId)]?.toSet().orEmpty()
  }

  override fun save(accountId: String, ids: Set<String>) = synchronized(lock) {
    ensureLoadedLocked()
    val s = slug(accountId)
    if (ids.isEmpty()) confirmedBySlug.remove(s) else confirmedBySlug[s] = ids.toHashSet()
    persistLocked()
  }

  override fun addConfirmed(accountId: String, ids: Set<String>) {
    if (ids.isEmpty()) return
    synchronized(lock) {
      ensureLoadedLocked()
      val set = confirmedBySlug.getOrPut(slug(accountId)) { HashSet() }
      if (set.addAll(ids)) {
        persistLocked()
      }
    }
  }

  override fun removeConfirmed(accountId: String, ids: Set<String>) {
    if (ids.isEmpty()) return
    synchronized(lock) {
      ensureLoadedLocked()
      val s = slug(accountId)
      val set = confirmedBySlug[s] ?: return
      if (set.removeAll(ids)) {
        if (set.isEmpty()) confirmedBySlug.remove(s)
        persistLocked()
      }
    }
  }

  override fun loadJournaledUpdatedAt(accountId: String): Map<String, Long> = synchronized(lock) {
    ensureLoadedLocked()
    journaledBySlug[slug(accountId)]?.toMap().orEmpty()
  }

  override fun saveJournaledUpdatedAt(accountId: String, timestamps: Map<String, Long>) = synchronized(lock) {
    ensureLoadedLocked()
    if (timestamps.isEmpty()) return@synchronized
    journaledBySlug.getOrPut(slug(accountId)) { HashMap() }.putAll(timestamps)
    persistLocked()
  }

  override fun claim(accountId: String, revisions: Map<String, Long>) = synchronized(lock) {
    ensureLoadedLocked()
    val free = revisions.filterKeys { id -> journaledBySlug.values.none { id in it } }
    journaledBySlug.getOrPut(slug(accountId)) { HashMap() }.putAll(free)
    if (free.isNotEmpty() || saveFailure != null) persistLocked()
    saveFailure?.let { throw IOException("Session owners could not be saved", it) }
    Unit
  }

  override fun claimedByOthers(accountId: String): Set<String> = synchronized(lock) {
    ensureLoadedLocked()
    val s = slug(accountId)
    journaledBySlug.filterKeys { it != s }.values.flatMapTo(HashSet()) { it.keys }
  }

  override fun forgetConfirmed(accountId: String) = synchronized(lock) {
    ensureLoadedLocked()
    val s = slug(accountId)
    val confirmed = confirmedBySlug.remove(s).orEmpty()
    journaledBySlug[s]?.let { journaled ->
      journaled.keys.removeAll(confirmed)
      if (journaled.isEmpty()) journaledBySlug.remove(s)
    }
    persistLocked()
  }

  override fun lastAccountId(): String? = synchronized(lock) {
    ensureLoadedLocked()
    lastAccount
  }

  override fun setLastAccountId(accountId: String?) = synchronized(lock) {
    ensureLoadedLocked()
    val clean = accountId?.takeIf { it.isNotBlank() }
    if (lastAccount != clean) {
      lastAccount = clean
      persistLocked()
    }
  }

  override fun lastWipeableAccountId(): String? = synchronized(lock) {
    ensureLoadedLocked()
    lastWipeableAccount
  }

  override fun setLastWipeableAccountId(accountId: String?) = synchronized(lock) {
    ensureLoadedLocked()
    val clean = accountId?.takeIf { it.isNotBlank() }
    if (lastWipeableAccount != clean) {
      lastWipeableAccount = clean
      persistLocked()
    }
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
 * Coordinates Room [SessionRepository] <-> per-account `engine-sync` [FluidSync] <-> [PampaAccount]:
 * - **Zero lock cycles:** network & `PampaAccount` IPC run strictly OUTSIDE `lifecycleMutex` / `transitionMutex`.
 * - **Per-account isolated SQLite sync stores & bound credentials:** every [AccountSyncHandle] binds
 *   its relay and sealer to its exact `accountId` and active generation, drains in-flight syncs
 *   outside locks before closing SQLite, and cancels stale background work on account switches.
 * - **Exact revision outbox & optimistic Room reconcile:** mutations carry their exact committed
 *   Room `updatedAt`, and remote upserts use optimistic revision checks so concurrent local edits
 *   are never lost or marked synced prematurely.
 * - **One owner per session:** a session belongs to the account signed in when its recording starts (or is imported), else
 *   to the first one that mirrors it. The owner is stored before Room or the server get the session. Other accounts on the
 *   same device never upload, overwrite, delete or wipe it.
 * - **Confirmed-only remote wipe & no-backup metadata:** only server-confirmed finished sessions
 *   are wiped on `PampaAccount.onWiped` (never live recordings or unsent local sessions), and sync
 *   metadata lives in `noBackupFilesDir` alongside `SqliteSyncStore`.
 */
class SoundsSyncCoordinator(
  private val repository: SessionRepository,
  private val scope: CoroutineScope,
  private val handleFactory: (accountId: String) -> AccountSyncHandle,
  private val accountIdFlow: Flow<String?>,
  private val currentAccountId: () -> String?,
  private val refreshAccount: suspend () -> String?,
  /** True only when the Store confirms [accountId] is signed in AND no remote wipe is left unfinished. */
  private val confirmNoPendingWipe: suspend (accountId: String) -> Boolean,
  private val probeAppKey: suspend () -> AppKeyResult,
  private val syncedIdsStore: SyncedIdsStore,
  private val onPeriodicWorkChanged: (Boolean) -> Unit = {},
  private val onCancelUniqueWork: () -> Unit = {},
  private val onCancelAllWork: () -> Unit = {},
  private val onResetSealer: () -> Unit = {},
  private val onDeleteAccountPersistence: (accountId: String) -> Unit = {},
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
  /** Serializes account lifecycle transitions (always acquired BEFORE [lifecycleMutex], never inside it). */
  private val transitionMutex = Mutex()
  private val handleCreationLock = Any()
  private var activationRetryJob: Job? = null
  /** Short-lived mutex ONLY for local in-memory/Room/SQLite state — NEVER held across network or PampaAccount IPC. */
  private val lifecycleMutex = Mutex()
  private val activeHandleRef = AtomicReference<AccountSyncHandle?>(null)
  private var observerJob: Job? = null
  private var accountJob: Job? = null
  private var outboxJob: Job? = null
  private val lastReconciledDocs = HashMap<String, SyncDocument>()

  init {
    repository.claimNewSessions = ::claimNewSessions
  }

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
      activeHandleRef.get()?.takeIf { it.isActive }?.let { return it.engine }
      synchronized(handleCreationLock) {
        activeHandleRef.get()?.takeIf { it.isActive }?.let { return it.engine }
        val candidateId = currentAccountId() ?: syncedIdsStore.lastAccountId() ?: return signedOutFallbackEngine
        // An account that has not been activated yet must not sync: the previous one may still need a wipe.
        val activated = syncedIdsStore.lastWipeableAccountId()
        if (activated != null && activated != candidateId) return signedOutFallbackEngine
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
        activateOrRetry(initialAccountId)
      }
      accountIdFlow.distinctUntilChanged().collect { accountId ->
        if (accountId == lastObserved) return@collect
        lastObserved = accountId
        activationRetryJob?.cancelAndJoin()
        if (accountId != null) {
          hadSignedInAccount = true
          activateOrRetry(accountId)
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

  /**
   * Activates [accountId], retrying with backoff while the Store cannot confirm it yet. The account id does
   * not change when a pending wipe completes, so [accountIdFlow] alone would never trigger a second attempt.
   */
  private suspend fun activateOrRetry(accountId: String) {
    if (onAccountChanged(accountId, triggerSync = true)) return
    activationRetryJob = scope.launch(ioDispatcher) {
      var waitMillis = ACTIVATION_RETRY_MIN_MILLIS
      while (true) {
        delay(waitMillis)
        waitMillis = minOf(waitMillis * 2, ACTIVATION_RETRY_MAX_MILLIS)
        if (currentAccountId() != accountId) continue
        if (isActivated(accountId) || onAccountChanged(accountId, triggerSync = true)) return@launch
      }
    }
  }

  private fun isActivated(accountId: String): Boolean =
    syncedIdsStore.lastWipeableAccountId() == accountId &&
      activeHandleRef.get()?.let { it.accountId == accountId && it.isActive } == true

  /**
   * Activates [accountId]; false when it stays inactive.
   *
   * Activation hands every local session without an owner over to the account, and `lastWipeableAccountId` is the
   * only record of whom a remote wipe is about. So a different account takes over only once the Store confirms that no
   * wipe is unfinished: any later wipe then belongs to the account activated last.
   */
  private suspend fun onAccountChanged(accountId: String, triggerSync: Boolean): Boolean {
    val previous = syncedIdsStore.lastWipeableAccountId()
    if (previous != accountId) {
      // Outside every lock: the Store may run handleRemoteWipe() before it answers.
      val confirmed = try {
        confirmNoPendingWipe(accountId)
      } catch (e: CancellationException) {
        throw e
      } catch (t: Throwable) {
        logWarn("Could not confirm the new account with the Store", t)
        false
      }
      if (!confirmed) {
        _availability.value = SyncAvailability.SignedOut
        return false
      }
    }
    val swapped = transitionMutex.withLock {
      // The account may have changed again while the Store was answering.
      if (currentAccountId() != accountId) return false
      val last = syncedIdsStore.lastWipeableAccountId()
      if (last != null && last != accountId && last != previous) return false
      val prevToDrain = lifecycleMutex.withLock {
        val current = activeHandleRef.get()
        if (current != null && current.accountId == accountId && current.isActive) null else current
      }
      if (prevToDrain != null) {
        // Switching away from a different account -> cancel its queued WorkManager pass & drain in-flight syncs.
        onCancelUniqueWork()
        stopObserversForTransition()
        prevToDrain.invalidateAndCancelInFlight()
      }
      lifecycleMutex.withLock {
        syncedIdsStore.setLastAccountId(accountId)
        syncedIdsStore.setLastWipeableAccountId(accountId)
        val current = activeHandleRef.get()
        if (current != null && current.accountId == accountId && current.isActive) {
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
      val handle = activeHandleRef.get()?.takeIf { it.accountId == accountId && it.isActive } ?: return true
      if (swapped) {
        runCatching { seedLocalSessionsToSpace(handle) }
      }
      if (triggerSync) {
        syncNow()
      }
    }
    return true
  }

  private suspend fun detachActiveHandle(cancelPeriodic: Boolean) {
    transitionMutex.withLock {
      stopObserversForTransition()
      // Clear lastAccountId (no cold background sync while signed out), but KEEP lastWipeableAccountId
      // so a pending remote wipe callback arriving right after sign-out still cleans confirmed rows (H3).
      takeHandleForClosing()?.invalidateAndCancelInFlight()
      lifecycleMutex.withLock {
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

  /** Stops [engine] from creating a signed-out handle again, then returns the one to close. */
  private fun takeHandleForClosing(): AccountSyncHandle? = synchronized(handleCreationLock) {
    syncedIdsStore.setLastAccountId(null)
    activeHandleRef.get()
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
              if (activeHandleRef.get() !== handle || !handle.isActive) return@withLock
              reconcileFromSpaceLocked(handle, targetSpace, authoritativeFullResync = false)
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
   * runs a full encrypted pull+push pass strictly OUTSIDE [lifecycleMutex] (zero AB-BA lock cycle
   * with `PampaAccountClient.sessionLock`), and reconciles Room safely.
   */
  suspend fun syncNow(): SyncSpaceReport? = withContext(ioDispatcher) {
    try {
      val accountId = runCatching { refreshAccount() }.getOrElse { currentAccountId() } ?: return@withContext null
      // Ensure the active engine matches the refreshed account (detects background account switches!).
      if (!isActivated(accountId) && !onAccountChanged(accountId, triggerSync = false)) return@withContext null
      val avail = refreshAvailabilityInternal(accountId)
      onPeriodicWorkChanged(avail == SyncAvailability.Ready)
      if (avail != SyncAvailability.Ready) return@withContext null

      // Step 1 (under short-lived lifecycleMutex): seed local Room diffs before network pass.
      val handle = lifecycleMutex.withLock {
        val current = activeHandleRef.get()?.takeIf { it.accountId == accountId && it.isActive }
          ?: return@withLock null
        val targetSpace = current.engine.space(SessionSyncMapper.SPACE_ID)
        targetSpace.load()
        seedLocalSessionsToSpaceLocked(current, targetSpace)
        current
      } ?: return@withContext null

      // Step 2 (OUTSIDE lifecycleMutex!): run network pull+push while tracking handle in-flight.
      val report = handle.runInFlight { handle.engine.space(SessionSyncMapper.SPACE_ID).sync() }
        ?: return@withContext null

      // Step 3 (under short-lived lifecycleMutex): validate handle still active before committing results.
      lifecycleMutex.withLock {
        if (activeHandleRef.get() !== handle || !handle.isActive) return@withLock report
        val targetSpace = handle.engine.space(SessionSyncMapper.SPACE_ID)
        // Confirmed ids are recorded by the relay from the server's own replies. A clean report does not mean
        // every record was sent: the engine caps the push rounds of a pass and leaves the rest pending.
        reconcileFromSpaceLocked(handle, targetSpace, authoritativeFullResync = report.fullResync)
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
      val handle = activeHandleRef.get()?.takeIf { it.isActive } ?: return@withLock SyncResolution.NotFound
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
      try {
        reconcileFromSpaceLocked(handle, targetSpace, authoritativeFullResync = false)
      } catch (e: IOException) {
        // The choice is already in the space: the next pass brings it to Room.
        logWarn("Could not store session owners after resolving a conflict", e)
      }
      publishConflictsLocked(handle, targetSpace.state.value.conflicts)
      result
    }
  }

  /**
   * Handles `PampaAccount.onWiped` (remote wipe from another device):
   * - Never calls back into `PampaAccount` IPC (eliminating AB-BA deadlocks with `sessionLock`).
   * - Stops all sync work, stops observers, drains in-flight syncs outside `lifecycleMutex`, and
   *   closes SQLite WAL cleanly BEFORE deleting its files.
   * - Deletes ONLY server-confirmed finished sessions (`syncedIdsStore.load(accountId)`), NEVER
   *   active live recordings or unconfirmed pending local sessions.
   * - Works even if sign-out ran first or on a cold start, through the persisted `lastWipeableAccountId`.
   * - Since engine R37 an interrupted exit is finished even when someone is signed in again. The callback
   *   carries no account id: [onAccountChanged] guarantees it is about the last activated account. If that
   *   account is the one signed in now, its sessions belong here and nothing is deleted.
   * - A failure propagates, so the engine keeps the exit pending and runs this again.
   */
  suspend fun handleRemoteWipe() = withContext(ioDispatcher) {
    transitionMutex.withLock {
      val signedInId = currentAccountId()
      val exitedId = syncedIdsStore.lastWipeableAccountId()
        ?: activeHandleRef.get()?.accountId
        ?: syncedIdsStore.lastAccountId()
      if (signedInId != null && (exitedId == null || exitedId == signedInId)) return@withLock
      onCancelAllWork()
      stopObserversForTransition()
      val handle = takeHandleForClosing()
      handle?.invalidateAndCancelInFlight()
      lifecycleMutex.withLock {
        // Close SQLite WAL connection BEFORE deleting database files (M1).
        closeActiveHandleOnlyLocked()
        if (exitedId != null) {
          repository.deleteFinishedBySyncIds(
            syncedIdsStore.load(exitedId) - syncedIdsStore.claimedByOthers(exitedId),
          )
          if (handle?.accountId == exitedId) handle.deletePersistence() else onDeleteAccountPersistence(exitedId)
          syncedIdsStore.forgetConfirmed(exitedId)
        }
        // Last on purpose: an interrupted wipe starts again from here with the same account.
        syncedIdsStore.setLastWipeableAccountId(null)
        onResetSealer()
        lastReconciledDocs.clear()
        _syncStatus.value = SyncStatus()
        _conflicts.value = emptyList()
        _availability.value = SyncAvailability.SignedOut
      }
    }
  }

  private fun recordJournaledUpdatedAt(accountId: String, syncId: String, updatedAt: Long) {
    val prev = syncedIdsStore.loadJournaledUpdatedAt(accountId)[syncId]
    if (prev == null || updatedAt > prev) syncedIdsStore.saveJournaledUpdatedAt(accountId, mapOf(syncId to updatedAt))
  }

  /**
   * Gives new sessions to the account signed in now, which may not be the one being synced: while the Store cannot
   * confirm a new account, the previous handle is still there. Revision 0 leaves all of them still to be mirrored.
   */
  private suspend fun claimNewSessions(syncIds: List<String>) {
    val accountId = currentAccountId() ?: return
    try {
      withContext(ioDispatcher) { syncedIdsStore.claim(accountId, syncIds.associateWith { 0L }) }
    } catch (e: IOException) {
      // A measurement is never lost because of sync: the owner stays in memory and the next claim stores it.
      logWarn("Could not store the owner of a new session", e)
    }
  }

  /** Starting revision of a session being claimed: its own when [doc] is at least as recent, else 0 (still to be mirrored). */
  private fun claimRevision(updatedAt: Long?, doc: SyncDocument?): Long =
    if (updatedAt != null && doc != null && updatedAt <= doc.latestStamp.millis) updatedAt else 0L

  private suspend fun handleLocalMutation(mutation: SessionMutation) {
    lifecycleMutex.withLock {
      val handle = activeHandleRef.get()?.takeIf { it.isActive } ?: return@withLock
      if (_availability.value != SyncAvailability.Ready) return@withLock
      val foreign = syncedIdsStore.claimedByOthers(handle.accountId)
      val targetSpace = handle.engine.space(SessionSyncMapper.SPACE_ID)
      targetSpace.load()
      when (mutation) {
        is SessionMutation.Upserted -> {
          val session = repository.getById(mutation.sessionId)?.takeIf { it.syncId !in foreign } ?: return@withLock
          writeFullSessionToSpace(handle.accountId, targetSpace, session, committedAt = minOf(session.updatedAt, mutation.updatedAt))
        }
        is SessionMutation.Renamed -> {
          if (mutation.syncId in foreign) return@withLock
          val existingDoc = targetSpace.document(mutation.syncId)
          if (existingDoc == null || SessionSyncMapper.readScalars(mutation.syncId, existingDoc) == null) {
            val session = repository.getBySyncIdRaw(mutation.syncId)?.takeIf { it.deletedAt == null } ?: return@withLock
            writeFullSessionToSpace(handle.accountId, targetSpace, session, committedAt = session.updatedAt)
          } else {
            targetSpace.edit(mutation.syncId) { SessionSyncMapper.writeRename(this, mutation.name) }
            // Record ONLY the exact revision of THIS mutation so a later queued notes edit is never marked synced (H4).
            recordJournaledUpdatedAt(handle.accountId, mutation.syncId, mutation.updatedAt)
          }
        }
        is SessionMutation.NotesUpdated -> {
          if (mutation.syncId in foreign) return@withLock
          val existingDoc = targetSpace.document(mutation.syncId)
          if (existingDoc == null || SessionSyncMapper.readScalars(mutation.syncId, existingDoc) == null) {
            val session = repository.getBySyncIdRaw(mutation.syncId)?.takeIf { it.deletedAt == null } ?: return@withLock
            writeFullSessionToSpace(handle.accountId, targetSpace, session, committedAt = session.updatedAt)
          } else {
            targetSpace.edit(mutation.syncId) { SessionSyncMapper.writeNotes(this, mutation.notes) }
            recordJournaledUpdatedAt(handle.accountId, mutation.syncId, mutation.updatedAt)
          }
        }
        is SessionMutation.Recalibrated -> {
          if (mutation.syncId in foreign) return@withLock
          val existingDoc = targetSpace.document(mutation.syncId)
          if (existingDoc == null || SessionSyncMapper.readScalars(mutation.syncId, existingDoc) == null) {
            val session = repository.getBySyncIdRaw(mutation.syncId)?.takeIf { it.deletedAt == null } ?: return@withLock
            writeFullSessionToSpace(handle.accountId, targetSpace, session, committedAt = session.updatedAt)
          } else {
            targetSpace.edit(mutation.syncId) {
              SessionSyncMapper.writeRecalibration(this, mutation.offsetDb, mutation.doseNiosh, mutation.doseOsha)
            }
            recordJournaledUpdatedAt(handle.accountId, mutation.syncId, mutation.updatedAt)
          }
        }
        is SessionMutation.Deleted -> {
          for (syncId in mutation.syncIds) {
            if (syncId !in foreign) targetSpace.delete(syncId)
          }
        }
      }
    }
  }

  private suspend fun writeFullSessionToSpace(
    accountId: String,
    targetSpace: SyncSpace,
    session: SessionEntity,
    committedAt: Long = session.updatedAt,
  ) {
    if (session.endedAt == null || session.syncId.isBlank()) return
    // Nobody's yet: only the account signed in now may take it.
    if (session.syncId !in syncedIdsStore.loadJournaledUpdatedAt(accountId) && currentAccountId() != accountId) return
    syncedIdsStore.claim(accountId, mapOf(session.syncId to 0L))
    val stats = repository.statsFor(session.id)
    val samples = repository.samples(session.id)
    targetSpace.edit(session.syncId) {
      SessionSyncMapper.writeFullSession(this, session, stats, samples)
    }
    recordJournaledUpdatedAt(accountId, session.syncId, committedAt)
  }

  /** Idempotently seeds missing sessions, repairs partial docs, and pushes edits made while signed out (H1, M2). */
  private suspend fun seedLocalSessionsToSpace(handle: AccountSyncHandle) {
    lifecycleMutex.withLock {
      if (activeHandleRef.get() !== handle || !handle.isActive) return@withLock
      val targetSpace = handle.engine.space(SessionSyncMapper.SPACE_ID)
      targetSpace.load()
      seedLocalSessionsToSpaceLocked(handle, targetSpace)
    }
  }

  private suspend fun seedLocalSessionsToSpaceLocked(handle: AccountSyncHandle, targetSpace: SyncSpace) {
    val all = repository.allFinishedRaw()
    // Checked after the snapshot: a session recorded once another account is signed in is never in it.
    if (currentAccountId() != handle.accountId) return
    // Stored before anything can be sent: an interrupted seed must not leave sent sessions without an owner.
    syncedIdsStore.claim(
      handle.accountId,
      all.filter { it.deletedAt == null && it.syncId.isNotBlank() }
        .associate { it.syncId to claimRevision(it.updatedAt, targetSpace.document(it.syncId)) },
    )
    val foreign = syncedIdsStore.claimedByOthers(handle.accountId)
    val journaled = HashMap(syncedIdsStore.loadJournaledUpdatedAt(handle.accountId))
    var journaledDirty = false
    try {
      for (session in all) {
        val syncId = session.syncId.takeIf { it.isNotBlank() && it !in foreign } ?: continue
        val existingDoc = targetSpace.document(syncId)
        if (session.deletedAt != null) {
          if (existingDoc != null && !existingDoc.isDeleted) {
            targetSpace.delete(syncId)
          }
          continue
        }
        val existingScalars = existingDoc?.let { SessionSyncMapper.readScalars(syncId, it) }
        if (existingDoc == null || (!existingDoc.isDeleted && existingScalars == null)) {
          // Missing or corrupted partial doc -> write complete session (never infer deletion without authoritative fullResync!).
          val stats = repository.statsFor(session.id)
          val samples = repository.samples(session.id)
          targetSpace.edit(syncId) {
            SessionSyncMapper.writeFullSession(this, session, stats, samples)
          }
          journaled[syncId] = session.updatedAt
          journaledDirty = true
        } else if (!existingDoc.isDeleted && existingScalars != null) {
          if (session.updatedAt > journaled.getValue(syncId)) {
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
          }
        }
      }
    } finally {
      if (journaledDirty) syncedIdsStore.saveJournaledUpdatedAt(handle.accountId, journaled)
    }
  }

  /**
   * Incremental O(changed) reconciliation from `engine-sync` into Room (M4):
   * - Diffs `records` against [lastReconciledDocs] and compares scalars before parsing any JSON.
   * - Uses optimistic concurrency (`expectedUpdatedAt`) on Room updates so concurrent local edits win (H4).
   * - Propagates tombstones immediately and infers missing-doc purges ONLY on an authoritative [authoritativeFullResync] (M2).
   */
  private suspend fun reconcileFromSpaceLocked(
    handle: AccountSyncHandle,
    targetSpace: SyncSpace,
    authoritativeFullResync: Boolean,
  ) {
    val records = targetSpace.state.value.records
    val foreign = syncedIdsStore.claimedByOthers(handle.accountId)
    val owned = syncedIdsStore.loadJournaledUpdatedAt(handle.accountId)
    // Stored before Room changes: an interrupted pass must not leave received sessions without an owner.
    syncedIdsStore.claim(
      handle.accountId,
      records.filterKeys { it !in foreign && it !in owned }
        .mapValues { (syncId, doc) -> claimRevision(repository.getBySyncIdRaw(syncId)?.updatedAt, doc) },
    )
    val journaled = HashMap(syncedIdsStore.loadJournaledUpdatedAt(handle.accountId))
    var journaledDirty = false
    try {
      for ((syncId, doc) in records) {
        if (syncId in foreign || lastReconciledDocs[syncId] == doc) continue
        val scalars = SessionSyncMapper.readScalars(syncId, doc) ?: continue
        val existing = repository.getBySyncIdRaw(syncId)
        if (existing != null && existing.deletedAt != null) {
          lastReconciledDocs[syncId] = doc
          continue
        }
        val lastJournaled = journaled.getValue(syncId)
        if (existing != null && existing.updatedAt > lastJournaled) {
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
        // The exact revision Room stores. Reading it back could pick up an edit made meanwhile and hide it from sync.
        val appliedUpdatedAt = maxOf(repository.nowMillis(), (existing?.updatedAt ?: 0L) + 1L)
        val session = with(SessionSyncMapper) { scalars.toSessionEntity(syncId).copy(updatedAt = appliedUpdatedAt) }
        // Room and its recorded revision change together, or the row would later look like a local edit.
        withContext(NonCancellable) {
          val appliedId = repository.applyRemoteUpsert(
            session = session,
            stats = stats,
            samples = samples,
            expectedUpdatedAt = existing?.updatedAt,
          )
          if (appliedId != null) {
            journaled[syncId] = appliedUpdatedAt
            journaledDirty = true
            lastReconciledDocs[syncId] = doc
          }
        }
      }
    } finally {
      if (journaledDirty) syncedIdsStore.saveJournaledUpdatedAt(handle.accountId, journaled)
    }
    lastReconciledDocs.keys.retainAll(records.keys)

    // Propagate explicit tombstones always; infer purged-missing rows ONLY after an authoritative fullResync (M2).
    val knownSynced = syncedIdsStore.load(handle.accountId)
    val removedKnown = HashSet<String>()
    val localFinished = repository.allFinishedRaw()
    for (local in localFinished) {
      if (local.deletedAt != null) continue
      val syncId = local.syncId.takeIf { it.isNotBlank() && it !in foreign } ?: continue
      if (syncId in records) continue
      val doc = targetSpace.document(syncId)
      val deletedByTombstone = doc != null && doc.isDeleted
      val purgedByFullResync = authoritativeFullResync && doc == null && syncId in knownSynced
      if (deletedByTombstone || purgedByFullResync) {
        val deletedAt = doc?.deleted?.millis?.takeIf { it > 0L } ?: repository.nowMillis()
        repository.applyRemoteDelete(syncId, deletedAt)
        removedKnown += syncId
      }
    }
    // Only the removed ids: the relay may have confirmed others since [knownSynced] was read.
    syncedIdsStore.removeConfirmed(handle.accountId, removedKnown)
  }

  private suspend fun publishConflictsLocked(handle: AccountSyncHandle, rawConflicts: List<SyncConflict>) {
    if (rawConflicts.isEmpty()) {
      _conflicts.value = emptyList()
      return
    }
    val node = handle.engine.node
    val foreign = syncedIdsStore.claimedByOthers(handle.accountId)
    val items = rawConflicts.mapNotNull { conflict ->
      if (conflict.versions.size < 2 || conflict.recordId in foreign) return@mapNotNull null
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

  private fun logWarn(message: String, t: Throwable) {
    runCatching { Log.w(TAG, message, t) }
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
    internal const val ACTIVATION_RETRY_MIN_MILLIS = 5_000L
    private const val ACTIVATION_RETRY_MAX_MILLIS = 300_000L
    internal const val PAGE_SIZE = 50
    private const val META_FILE_NAME = "pampa_sounds_sync_meta.json"

    internal fun accountStoreSlug(accountId: String): String {
      val digest = MessageDigest.getInstance("SHA-256").digest(accountId.toByteArray(Charsets.UTF_8))
      return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    private fun deleteSyncDatabase(app: Context, name: String) {
      val file = File(app.noBackupFilesDir, name)
      SQLiteDatabase.deleteDatabase(file)
      check(!file.exists()) { "Sync database could not be deleted" }
    }

    fun create(
      context: Context,
      repository: SessionRepository,
      scope: CoroutineScope,
    ): SoundsSyncCoordinator {
      val app = context.applicationContext
      val syncedIdsStore = NoBackupSyncedIdsStore(File(app.noBackupFilesDir, META_FILE_NAME))
      return SoundsSyncCoordinator(
        repository = repository,
        scope = scope,
        handleFactory = { accountId ->
          val activeFlag = AtomicBoolean(true)
          val dbName = "fluid_sync_${accountStoreSlug(accountId)}.db"
          val store = SqliteSyncStore(app, name = dbName)
          val node = EngineInstallId.get(app)
          val sealer = PampaAccountSyncSealer.forAccount(
            context = app,
            expectedAccountId = accountId,
            isActive = { activeFlag.get() },
          )
          val relay = PampaAccountSyncRelay.forAccount(
            context = app,
            expectedAccountId = accountId,
            isActive = { activeFlag.get() },
            onConfirmedIds = { ids -> syncedIdsStore.addConfirmed(accountId, ids) },
          )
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
            activeFlag = activeFlag,
            closer = {
              sealer.reset()
              store.close()
            },
            deleter = {
              sealer.reset()
              deleteSyncDatabase(app, dbName)
            },
          )
        },
        accountIdFlow = PampaAccount.state(app).map { (it as? AccountState.SignedIn)?.profile?.id },
        currentAccountId = { (PampaAccount.state(app).value as? AccountState.SignedIn)?.profile?.id },
        refreshAccount = {
          PampaAccount.refresh(app)
          (PampaAccount.state(app).value as? AccountState.SignedIn)?.profile?.id
        },
        confirmNoPendingWipe = { accountId ->
          val result = PampaAccount.syncRemoteWipe(app)
          val state = (result as? RemoteWipeSyncResult.Confirmed)?.state
          (state as? AccountState.SignedIn)?.profile?.id == accountId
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
        onCancelUniqueWork = {
          runCatching { WorkManager.getInstance(app).cancelUniqueWork(FluidSyncWork.UniqueName) }
        },
        onCancelAllWork = {
          runCatching {
            val wm = WorkManager.getInstance(app)
            wm.cancelUniqueWork(FluidSyncWork.PeriodicName)
            wm.cancelUniqueWork(FluidSyncWork.UniqueName)
          }
        },
        onDeleteAccountPersistence = { id ->
          deleteSyncDatabase(app, "fluid_sync_${accountStoreSlug(id)}.db")
        },
      )
    }
  }
}
