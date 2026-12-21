package dev.pampa.pampasounds.sync

import android.content.Context
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.TokenResult
import dev.antigravity.fluidengine.account.crypto.PampaBase64
import dev.antigravity.fluidengine.sync.SyncAccepted
import dev.antigravity.fluidengine.sync.SyncFailure
import dev.antigravity.fluidengine.sync.SyncPullResult
import dev.antigravity.fluidengine.sync.SyncPushBatch
import dev.antigravity.fluidengine.sync.SyncPushResult
import dev.antigravity.fluidengine.sync.SyncRelayException
import dev.antigravity.fluidengine.sync.SyncRemoteRow
import dev.antigravity.fluidengine.sync.SyncSealedPayload
import dev.antigravity.fluidengine.sync.SyncSnapshotRelay
import dev.antigravity.fluidengine.sync.SyncSpaceId
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Thrown when an HTTP response body exceeds [UrlConnectionSyncHttp.MAX_RESPONSE_BYTES]. */
class ResponseTooLargeException(limitBytes: Int) : IOException("Sync relay response exceeded $limitBytes bytes")

/**
 * HTTP request passed to [SyncHttpTransport].
 * Intentionally NOT a data class so [toString] never leaks `Authorization: Bearer` tokens into logs/crash traces.
 */
class SyncHttpRequest(
  val method: String,
  val path: String,
  val headers: Map<String, String> = emptyMap(),
  val body: ByteArray? = null,
) {
  override fun toString(): String {
    val safeHeaders = headers.entries.joinToString(", ") { (k, v) ->
      if (k.equals("authorization", ignoreCase = true)) "$k=<redacted>" else "$k=$v"
    }
    return "SyncHttpRequest(method=$method, path=$path, headers={$safeHeaders}, bodyBytes=${body?.size ?: 0})"
  }
}

/** HTTP response returned by [SyncHttpTransport]. */
class SyncHttpResponse(
  val status: Int,
  val body: ByteArray,
  val serverTimeMillis: Long? = null,
) {
  val json: JsonObject? by lazy {
    runCatching { Json.parseToJsonElement(body.decodeToString()) as JsonObject }.getOrNull()
  }
}

/** Testable HTTP transport targeting `https://account.pampa-apps.com` without extra libraries. */
fun interface SyncHttpTransport {
  suspend fun execute(baseUrl: String, request: SyncHttpRequest): SyncHttpResponse
}

/** Default `HttpURLConnection` transport: no redirects, no cache, bounded response size, keep-alive friendly. */
object UrlConnectionSyncHttp : SyncHttpTransport {
  private const val CONNECT_TIMEOUT_MS = 10_000
  private const val READ_TIMEOUT_MS = 20_000
  private const val ACCOUNT_USER_AGENT = "FluidEngine-Account/1"
  internal const val MAX_RESPONSE_BYTES = 10 * 1024 * 1024

  override suspend fun execute(baseUrl: String, request: SyncHttpRequest): SyncHttpResponse =
    withContext(Dispatchers.IO) {
      val connection = (URL(baseUrl.trimEnd('/') + request.path).openConnection() as HttpURLConnection).apply {
        requestMethod = request.method
        instanceFollowRedirects = false
        useCaches = false
        connectTimeout = CONNECT_TIMEOUT_MS
        readTimeout = READ_TIMEOUT_MS
        // R39.1 · E-209: fixed User-Agent so Android does not leak OS version and device model.
        setRequestProperty("User-Agent", ACCOUNT_USER_AGENT)
        for ((k, v) in request.headers) setRequestProperty(k, v)
        if (request.body != null) {
          doOutput = true
          setRequestProperty("content-type", "application/json")
        }
      }
      var keepAliveOk = false
      try {
        request.body?.let { payload -> connection.outputStream.use { it.write(payload) } }
        val status = connection.responseCode
        val stream = if (status >= 400) connection.errorStream else connection.inputStream
        val bytes = stream?.use { readBounded(it, MAX_RESPONSE_BYTES) } ?: ByteArray(0)
        val serverTime = connection.getHeaderField("date")?.let(::parseHttpDate)
        keepAliveOk = status in 200..299
        SyncHttpResponse(status = status, body = bytes, serverTimeMillis = serverTime)
      } finally {
        if (!keepAliveOk) connection.disconnect()
      }
    }

  internal fun readBounded(stream: InputStream, maxBytes: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0
    while (true) {
      val n = stream.read(buf)
      if (n <= 0) break
      total += n
      if (total > maxBytes) throw ResponseTooLargeException(maxBytes)
      out.write(buf, 0, n)
    }
    return out.toByteArray()
  }

  private fun parseHttpDate(text: String): Long? =
    runCatching { SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(text)?.time }.getOrNull()
}

/**
 * [SyncSnapshotRelay] client speaking the Pampa Account `/v1/sync/{collection}` wire contract
 * (`GET ?since=&limit=&rescan=1` and `POST` with `Idempotency-Key` + `Authorization: Bearer`).
 *
 * The server only ever sees AEAD-sealed bytes (`ciphertext`), opaque versions, and sequence numbers.
 */
class PampaAccountSyncRelay(
  private val baseUrl: String = DEFAULT_BASE_URL,
  private val tokenProvider: suspend () -> TokenResult,
  private val transport: SyncHttpTransport = UrlConnectionSyncHttp,
  private val clock: () -> Long = System::currentTimeMillis,
  private val accountIdProvider: () -> String? = { null },
  private val expectedAccountId: String? = null,
  private val isActive: () -> Boolean = { true },
  private val onConfirmedIds: (Set<String>) -> Unit = {},
) : SyncSnapshotRelay {

  private fun verifyAccountBound() {
    if (!isActive()) {
      throw SyncRelayException(SyncFailure.Rejected("handle_closed", "Sync handle invalidated"))
    }
    if (expectedAccountId != null && accountIdProvider() != expectedAccountId) {
      throw SyncRelayException(SyncFailure.Rejected("account_changed", "Account changed during sync"))
    }
  }

  override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult =
    readPage(space, since, limit, rescan = false)

  override suspend fun pullSnapshot(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult =
    readPage(space, since, limit, rescan = true)

  private suspend fun readPage(space: SyncSpaceId, since: Long, limit: Int, rescan: Boolean): SyncPullResult = guard {
    verifyAccountBound()
    val collection = validateCollection(space.value)
    val token = requireBearerToken()
    verifyAccountBound()
    val query = "since=$since&limit=$limit" + if (rescan) "&rescan=1" else ""
    val resp = callJson("GET", "/v1/sync/$collection?$query", token = token)
    val serverTime = resp.serverTimeMillis ?: clock()
    val body = resp.json ?: unreadableResponse()
    if (body.optionalBoolean("cursorExpired") == true) {
      return@guard SyncPullResult.CursorExpired(serverTime)
    }
    val rows = body.array("records").map(::parseRemoteRow)
    val confirmed = rows.filter { !it.deleted }.mapTo(HashSet()) { it.recordId }
    if (confirmed.isNotEmpty()) onConfirmedIds(confirmed)
    val next = body.number("next")
    val checkpoint = maxOf(body.number("checkpoint") ?: since, rows.maxOfOrNull { it.seq } ?: since)
    SyncPullResult.Rows(
      rows = rows,
      next = next ?: checkpoint,
      hasMore = next != null,
      serverTimeMillis = serverTime,
    )
  }

  override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult = guard {
    verifyAccountBound()
    val collection = validateCollection(space.value)
    val token = requireBearerToken()
    verifyAccountBound()
    val bodyJson = buildJsonObject {
      putJsonArray("changes") {
        for (c in batch.changes) {
          addJsonObject {
            put("recordId", c.recordId)
            put("baseVersion", c.baseVersion)
            put("deleted", c.deleted)
            put("keyVersion", c.payload?.keyVersion ?: 1)
            if (!c.deleted) {
              val bytes = c.payload?.bytes
                ?: throw SyncRelayException(SyncFailure.Rejected("missing_payload", "Non-deleted sync change missing sealed payload"))
              if (bytes.size > INLINE_MAX_BYTES) {
                throw SyncRelayException(SyncFailure.Rejected("inline_size", "Record exceeds 64 KB inline sync limit"))
              }
              put("ciphertext", PampaBase64.encode(bytes))
            }
          }
        }
      }
    }
    val resp = callJson(
      method = "POST",
      path = "/v1/sync/$collection",
      token = token,
      body = bodyJson.toString().toByteArray(Charsets.UTF_8),
      extraHeaders = mapOf(HEADER_IDEMPOTENCY_KEY to batch.idempotencyKey),
    )
    val body = resp.json ?: unreadableResponse()
    val seq = body.number("seq") ?: 0L
    fun parseAccepted(key: String): List<SyncAccepted> =
      (body[key] as? JsonArray).orEmpty().map { item ->
        val row = item as? JsonObject ?: unreadableResponse()
        val version = row.number("version")?.takeIf { it > 0L } ?: unreadableResponse()
        SyncAccepted(recordId = row.recordId(), version = version, seq = seq)
      }
    val accepted = parseAccepted("accepted") + parseAccepted("applied")
    val conflicts = (body["conflicts"] as? JsonArray).orEmpty().map(::parseRemoteRow)
    val confirmed = HashSet<String>()
    val deletedIds = batch.changes.filter { it.deleted }.mapTo(HashSet()) { it.recordId }
    for (a in accepted) {
      if (a.recordId !in deletedIds) confirmed += a.recordId
    }
    for (c in conflicts) {
      if (!c.deleted) confirmed += c.recordId
    }
    if (confirmed.isNotEmpty()) onConfirmedIds(confirmed)
    SyncPushResult(
      accepted = accepted,
      conflicts = conflicts,
      serverTimeMillis = resp.serverTimeMillis ?: clock(),
    )
  }

  private suspend fun requireBearerToken(): String = when (val t = tokenProvider()) {
    is TokenResult.Ok -> {
      if (expectedAccountId != null && t.accountId != null && t.accountId != expectedAccountId) {
        throw SyncRelayException(SyncFailure.Rejected("account_mismatch", "Token belongs to a different account"))
      }
      t.token
    }
    TokenResult.Offline -> throw SyncRelayException(SyncFailure.Offline)
    TokenResult.SignedOut -> throw SyncRelayException(SyncFailure.Rejected("signed_out", "Signed out"))
    TokenResult.Disconnected -> throw SyncRelayException(SyncFailure.Rejected("disconnected", "Account disconnected"))
    TokenResult.NotAllowed -> throw SyncRelayException(SyncFailure.Rejected("not_allowed", "Sync scope not enabled yet"))
    is TokenResult.Unavailable -> throw SyncRelayException(SyncFailure.Rejected("unavailable", t.reason))
  }

  private suspend fun callJson(
    method: String,
    path: String,
    token: String,
    body: ByteArray? = null,
    extraHeaders: Map<String, String> = emptyMap(),
  ): SyncHttpResponse {
    val headers = buildMap {
      put("accept", "application/json")
      put("authorization", "Bearer $token")
      putAll(extraHeaders)
    }
    val resp = transport.execute(baseUrl, SyncHttpRequest(method, path, headers, body))
    if (resp.status in 200..299 && resp.status != 202) return resp
    val errJson = resp.json
    val code = (errJson?.get("error") as? JsonPrimitive)?.content
    val reason = (errJson?.get("reason") as? JsonPrimitive)?.content
    val message = (errJson?.get("message") as? JsonPrimitive)?.content
    val retryAfter = (errJson?.get("retryAfter") as? JsonPrimitive)?.longOrNull
    throw SyncRelayException(
      when {
        resp.status == 202 -> SyncFailure.RetryLater((retryAfter ?: 10L).coerceAtLeast(1L) * 1000L)
        resp.status == 429 -> SyncFailure.RetryLater((retryAfter ?: 60L).coerceAtLeast(1L) * 1000L)
        resp.status in 300..399 -> SyncFailure.Rejected("unexpected_redirect", "Redirects are disabled for sync")
        resp.status == 401 -> SyncFailure.Rejected("unauthorized", message ?: "Sync token rejected")
        resp.status >= 500 || code == "unavailable" -> SyncFailure.Offline
        else -> SyncFailure.Rejected(reason ?: code ?: "http_${resp.status}", message)
      },
    )
  }

  private fun parseRemoteRow(value: JsonElement): SyncRemoteRow {
    val row = value as? JsonObject ?: unreadableResponse()
    val deleted = row.optionalBoolean("deleted") ?: unreadableResponse()
    val version = row.number("version")?.takeIf { it > 0L || deleted } ?: unreadableResponse()
    val seq = row.number("seq") ?: unreadableResponse()
    val keyVersion = row.number("keyVersion")?.takeIf { it in 1L..Int.MAX_VALUE.toLong() } ?: unreadableResponse()
    val id = row.recordId()
    if (row["blob"] != null && row["blob"] !is JsonNull) {
      throw SyncRelayException(SyncFailure.Rejected("blob", "Unexpected blob record in inline collection"))
    }
    val ciphertext = row["ciphertext"]
    val payload = when {
      deleted && (ciphertext == null || ciphertext is JsonNull) -> null
      ciphertext is JsonPrimitive && ciphertext.isString -> try {
        SyncSealedPayload(PampaBase64.decode(ciphertext.content), keyVersion.toInt())
      } catch (_: IllegalArgumentException) {
        unreadableResponse()
      }
      else -> unreadableResponse()
    }
    return SyncRemoteRow(recordId = id, version = version, deleted = deleted, payload = payload, seq = seq)
  }

  private fun validateCollection(name: String): String {
    if (!COLLECTION_REGEX.matches(name) || name.contains("..")) {
      throw SyncRelayException(SyncFailure.Rejected("invalid_collection", "Invalid sync collection name"))
    }
    return name
  }

  private fun JsonObject.array(key: String): JsonArray = this[key] as? JsonArray ?: unreadableResponse()

  private fun JsonObject.recordId(): String =
    (this["recordId"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
      ?: unreadableResponse()

  private fun JsonObject.number(key: String): Long? {
    val value = this[key]
    if (value == null || value is JsonNull) return null
    return (value as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0L }
      ?: unreadableResponse()
  }

  private fun JsonObject.optionalBoolean(key: String): Boolean? {
    val value = this[key] ?: return null
    return (value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: unreadableResponse()
  }

  private fun unreadableResponse(): Nothing =
    throw SyncRelayException(SyncFailure.Rejected("unreadable_response", "Unreadable sync relay response"))

  private inline fun <T> guard(block: () -> T): T = try {
    block()
  } catch (e: SyncRelayException) {
    throw e
  } catch (e: ResponseTooLargeException) {
    throw SyncRelayException(SyncFailure.Rejected("response_too_large", e.message), e)
  } catch (e: IOException) {
    throw SyncRelayException(SyncFailure.Offline, e)
  }

  companion object {
    const val DEFAULT_BASE_URL = "https://account.pampa-apps.com"
    const val AUDIENCE_SYNC = "sync"
    const val SCOPE_SYNC_DATA = "sync.data"
    internal const val INLINE_MAX_BYTES = 64 * 1024
    private const val HEADER_IDEMPOTENCY_KEY = "idempotency-key"
    private val COLLECTION_REGEX = Regex("[a-z0-9][a-z0-9._-]{0,63}")

    fun forAccount(
      context: Context,
      expectedAccountId: String,
      isActive: () -> Boolean,
      onConfirmedIds: (Set<String>) -> Unit = {},
    ): PampaAccountSyncRelay {
      val app = context.applicationContext
      return PampaAccountSyncRelay(
        baseUrl = DEFAULT_BASE_URL,
        tokenProvider = { PampaAccount.token(app, AUDIENCE_SYNC, setOf(SCOPE_SYNC_DATA)) },
        accountIdProvider = { (PampaAccount.state(app).value as? AccountState.SignedIn)?.profile?.id },
        expectedAccountId = expectedAccountId,
        isActive = isActive,
        onConfirmedIds = onConfirmedIds,
      )
    }
  }
}
