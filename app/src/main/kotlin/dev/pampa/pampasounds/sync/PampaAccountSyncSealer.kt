package dev.pampa.pampasounds.sync

import android.content.Context
import android.os.SystemClock
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.KeyPurpose
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.crypto.PampaEnvelope
import dev.antigravity.fluidengine.account.crypto.PampaLabels
import dev.antigravity.fluidengine.sync.SyncSealContext
import dev.antigravity.fluidengine.sync.SyncSealException
import dev.antigravity.fluidengine.sync.SyncSealedPayload
import dev.antigravity.fluidengine.sync.SyncSealer
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException

/**
 * End-to-end AEAD [SyncSealer] backed by [PampaAccount.appKey] (`KeyPurpose.APP`) and [PampaEnvelope]:
 * - Encrypts every record with AES-256-GCM and a fresh 96-bit random nonce.
 * - Authenticates `(accountId | packageName | collection | recordId | version)` as AAD (K4) so the
 *   relay can never move, swap, or cross-replay records across accounts, collections, IDs, or versions.
 * - Enforces in-session anti-rollback per `(accountId | collection | recordId)` alongside `engine-sync`'s
 *   persisted `baseVersion` monotonicity across restarts.
 * - Verifies `accountId` before AND after fetching app keys (TOCTOU guard) so an account switch can
 *   never seal or open a record with mismatched AAD and key material.
 * - Caches keys strictly in ephemeral memory for a short TTL (never on disk), invalidated immediately
 *   on missing epoch, account switch, refresh, or remote wipe.
 */
class PampaAccountSyncSealer(
  private val packageName: String,
  private val accountIdProvider: suspend () -> String?,
  private val appKeyProvider: suspend () -> AppKeyResult,
  private val refreshAccount: suspend () -> Unit = {},
  private val elapsedMillis: () -> Long = { SystemClock.elapsedRealtime() },
  private val expectedAccountId: String? = null,
  private val isActive: () -> Boolean = { true },
) : SyncSealer {

  private class CachedKeys(
    val accountId: String,
    val result: AppKeyResult.Ok,
    val fetchedAtMillis: Long,
  )

  private val seenVersions = ConcurrentHashMap<String, Long>()
  @Volatile private var activeAccountId: String? = null
  @Volatile private var cachedKeys: CachedKeys? = null

  private fun ensureAccountScope(accountId: String) {
    if (activeAccountId != accountId) {
      synchronized(this) {
        if (activeAccountId != accountId) {
          seenVersions.clear()
          cachedKeys = null
          activeAccountId = accountId
        }
      }
    }
  }

  /** Refreshes account state from Pampa Store and invalidates the ephemeral in-memory key cache. */
  suspend fun refreshSession() {
    cachedKeys = null
    refreshAccount()
  }

  private suspend fun fetchAccountAndKeys(requiredEpoch: Int? = null): Pair<String, AppKeyResult.Ok> {
    if (!isActive()) throw SyncSealException("Sync account handle was invalidated")
    val beforeId = accountIdProvider()?.takeIf { it.isNotBlank() }
      ?: throw SyncSealException("Pampa Account is not signed in")
    if (expectedAccountId != null && beforeId != expectedAccountId) {
      reset()
      throw SyncSealException("Pampa Account mismatch for bound sync handle")
    }
    ensureAccountScope(beforeId)

    val now = elapsedMillis()
    val cached = cachedKeys
    if (
      cached != null &&
      cached.accountId == beforeId &&
      now - cached.fetchedAtMillis in 0L..KEY_CACHE_TTL_MS &&
      (requiredEpoch == null || cached.result.keys.containsKey(requiredEpoch))
    ) {
      return beforeId to cached.result
    }

    val keyResult = when (val res = appKeyProvider()) {
      is AppKeyResult.Ok -> res
      AppKeyResult.NoStore -> throw SyncSealException("Pampa Store is not installed")
      AppKeyResult.SignedOut -> throw SyncSealException("Pampa Account is signed out")
      AppKeyResult.Locked -> throw SyncSealException("Device custody keys are locked")
      AppKeyResult.NoE2e -> throw SyncSealException("Account end-to-end encryption is not active")
      AppKeyResult.NeedsDoor -> throw SyncSealException("Account requires verification in Pampa Store")
      AppKeyResult.NotAllowed -> throw SyncSealException("Sync key access is not enabled for this app")
    }

    // Re-read handle active flag and accountId after IPC to prevent sealing with A's AAD and B's key.
    if (!isActive()) {
      reset()
      throw SyncSealException("Sync account handle invalidated during key fetch")
    }
    val afterId = accountIdProvider()?.takeIf { it.isNotBlank() }
      ?: throw SyncSealException("Pampa Account signed out during key fetch")
    if (
      afterId != beforeId ||
      (expectedAccountId != null && afterId != expectedAccountId) ||
      (keyResult.accountId != null && keyResult.accountId != afterId)
    ) {
      reset()
      throw SyncSealException("Pampa Account changed during key fetch")
    }

    cachedKeys = CachedKeys(accountId = afterId, result = keyResult, fetchedAtMillis = elapsedMillis())
    return afterId to keyResult
  }

  override suspend fun seal(context: SyncSealContext, plaintext: ByteArray): SyncSealedPayload {
    val (accountId, keySet) = fetchAccountAndKeys()
    val key = keySet.keys[keySet.current]
      ?: throw SyncSealException("Missing key for epoch ${keySet.current}")
    val envelope = try {
      val aad = PampaLabels.recordAad(accountId, packageName, context.space.value, context.recordId, context.version)
      PampaEnvelope.seal(key, keySet.current, plaintext, aad)
    } catch (e: CancellationException) {
      throw e
    } catch (e: SyncSealException) {
      throw e
    } catch (e: Throwable) {
      throw SyncSealException("Failed to seal record ${context.recordId}", e)
    }
    val bytes = envelope.toJson().toByteArray(Charsets.UTF_8)
    // Reject >64 KiB BEFORE SyncSpace persists MetaInflight so oversized records can never wedge the queue (M1).
    if (bytes.size > PampaAccountSyncRelay.INLINE_MAX_BYTES) {
      throw SyncSealException(
        "Sealed record ${context.recordId} (${bytes.size} B) exceeds ${PampaAccountSyncRelay.INLINE_MAX_BYTES} B inline limit",
      )
    }
    return SyncSealedPayload(bytes, keySet.current)
  }

  override suspend fun open(context: SyncSealContext, payload: SyncSealedPayload): ByteArray {
    val envelope = try {
      PampaEnvelope.parseJson(payload.bytes.decodeToString())
    } catch (e: Throwable) {
      throw SyncSealException("Unreadable encrypted envelope for ${context.recordId}", e)
    }
    val (accountId, keySet) = fetchAccountAndKeys(requiredEpoch = envelope.epoch)
    val versionKey = "$accountId|${context.space.value}|${context.recordId}"
    val lastSeen = seenVersions[versionKey]
    if (lastSeen != null && context.version < lastSeen) {
      throw SyncSealException("Rollback detected for ${context.recordId}: version ${context.version} < $lastSeen")
    }
    val plaintext = try {
      val key = keySet.keys[envelope.epoch]
        ?: throw SyncSealException("Missing key for epoch ${envelope.epoch}")
      val aad = PampaLabels.recordAad(accountId, packageName, context.space.value, context.recordId, context.version)
      envelope.open(key, aad)
    } catch (e: CancellationException) {
      throw e
    } catch (e: SyncSealException) {
      throw e
    } catch (e: Throwable) {
      throw SyncSealException("Failed to authenticate or decrypt record ${context.recordId}", e)
    }
    seenVersions.merge(versionKey, context.version) { prev, next -> maxOf(prev, next) }
    return plaintext
  }

  /** Clears in-memory anti-rollback watermarks and ephemeral key cache (on sign-out, account switch, or wipe). */
  fun reset() {
    synchronized(this) {
      seenVersions.clear()
      cachedKeys = null
      activeAccountId = null
    }
  }

  companion object {
    private const val KEY_CACHE_TTL_MS = 10_000L

    fun forAccount(
      context: Context,
      expectedAccountId: String,
      isActive: () -> Boolean,
    ): PampaAccountSyncSealer {
      val app = context.applicationContext
      return PampaAccountSyncSealer(
        packageName = app.packageName,
        accountIdProvider = { (PampaAccount.state(app).value as? AccountState.SignedIn)?.profile?.id },
        appKeyProvider = { PampaAccount.appKey(app, KeyPurpose.APP) },
        refreshAccount = { PampaAccount.refresh(app) },
        expectedAccountId = expectedAccountId,
        isActive = isActive,
      )
    }
  }
}
