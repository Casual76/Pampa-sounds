package dev.pampa.pampasounds.sync

import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.TokenResult
import dev.antigravity.fluidengine.account.crypto.PampaBase64
import dev.antigravity.fluidengine.account.crypto.PampaCrypto
import dev.antigravity.fluidengine.account.crypto.PampaEnvelope
import dev.antigravity.fluidengine.sync.SyncFailure
import dev.antigravity.fluidengine.sync.SyncPullResult
import dev.antigravity.fluidengine.sync.SyncPushBatch
import dev.antigravity.fluidengine.sync.SyncPushChange
import dev.antigravity.fluidengine.sync.SyncRelayException
import dev.antigravity.fluidengine.sync.SyncSealContext
import dev.antigravity.fluidengine.sync.SyncSealException
import dev.antigravity.fluidengine.sync.SyncSealedPayload
import dev.antigravity.fluidengine.sync.SyncSpaceId
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PampaAccountSyncSecurityTest {

  private val space = SessionSyncMapper.SPACE_ID
  private val keyEpoch1 = PampaCrypto.random(32)
  private val keyEpoch2 = PampaCrypto.random(32)

  @Test
  fun `sealer enforces AES-256-GCM integrity, unique nonces, K4 AAD across account-package-space-id-version, rotation, and M12 anti-rollback`() =
    runTest {
      var currentEpoch = 1
      var keys = mapOf(1 to keyEpoch1)
      var elapsed = 1_000L
      val sealer = PampaAccountSyncSealer(
        packageName = "dev.pampa.pampasounds",
        accountIdProvider = { "acc-42" },
        appKeyProvider = { AppKeyResult.Ok(currentEpoch, keys) },
        elapsedMillis = { elapsed },
      )

      val ctxV1 = SyncSealContext(space, "rec-1", version = 1L)
      val plain = "acoustic-session-payload".toByteArray(Charsets.UTF_8)
      val sealedA = sealer.seal(ctxV1, plain)
      val sealedB = sealer.seal(ctxV1, plain)
      assertEquals(1, sealedA.keyVersion)
      assertArrayEquals(plain, sealer.open(ctxV1, sealedA))

      // Fresh random 96-bit nonce on every seal of identical plaintext.
      val envA = PampaEnvelope.parseJson(sealedA.bytes.decodeToString())
      val envB = PampaEnvelope.parseJson(sealedB.bytes.decodeToString())
      assertFalse(envA.nonce.contentEquals(envB.nonce))

      // Bit-flip ciphertext tamper MUST fail authentication.
      val tamperedBytes = sealedA.bytes.decodeToString().let { json ->
        val tamperedCipher = envA.ciphertext.copyOf().apply { this[0] = (this[0].toInt() xor 0xFF).toByte() }
        json.replace(PampaBase64.encode(envA.ciphertext), PampaBase64.encode(tamperedCipher)).toByteArray(Charsets.UTF_8)
      }
      assertFailsWith<SyncSealException> { sealer.open(ctxV1, SyncSealedPayload(tamperedBytes, 1)) }

      // K4: Cross-record, cross-version, cross-space, cross-account, and cross-package AAD mismatches MUST fail.
      assertFailsWith<SyncSealException> { sealer.open(SyncSealContext(space, "rec-other", 1L), sealedA) }
      assertFailsWith<SyncSealException> { sealer.open(SyncSealContext(space, "rec-1", 2L), sealedA) }
      assertFailsWith<SyncSealException> { sealer.open(SyncSealContext(SyncSpaceId("other.space"), "rec-1", 1L), sealedA) }

      val otherAccountSealer = PampaAccountSyncSealer(
        packageName = "dev.pampa.pampasounds",
        accountIdProvider = { "acc-99" },
        appKeyProvider = { AppKeyResult.Ok(1, mapOf(1 to keyEpoch1)) },
        elapsedMillis = { elapsed },
      )
      assertFailsWith<SyncSealException> { otherAccountSealer.open(ctxV1, sealedA) }

      val otherPackageSealer = PampaAccountSyncSealer(
        packageName = "dev.pampa.otherapp",
        accountIdProvider = { "acc-42" },
        appKeyProvider = { AppKeyResult.Ok(1, mapOf(1 to keyEpoch1)) },
        elapsedMillis = { elapsed },
      )
      assertFailsWith<SyncSealException> { otherPackageSealer.open(ctxV1, sealedA) }

      // Key rotation: epoch 2 becomes current while epoch 1 stays in keyring; missing epoch fails cleanly.
      currentEpoch = 2
      keys = mapOf(1 to keyEpoch1, 2 to keyEpoch2)
      elapsed += 20_000L // expire 10s cache
      val ctxV2 = SyncSealContext(space, "rec-1", version = 2L)
      val sealedV2 = sealer.seal(ctxV2, "updated-v2".toByteArray(Charsets.UTF_8))
      assertEquals(2, sealedV2.keyVersion)
      assertArrayEquals("updated-v2".toByteArray(Charsets.UTF_8), sealer.open(ctxV2, sealedV2))
      // Idempotent re-open of same version 2 succeeds.
      assertArrayEquals("updated-v2".toByteArray(Charsets.UTF_8), sealer.open(ctxV2, sealedV2))

      // Missing epoch throws SyncSealException (and bypasses key cache to re-fetch).
      val missingEpochSealer = PampaAccountSyncSealer(
        packageName = "dev.pampa.pampasounds",
        accountIdProvider = { "acc-42" },
        appKeyProvider = { AppKeyResult.Ok(1, mapOf(1 to keyEpoch1)) },
        elapsedMillis = { elapsed },
      )
      assertFailsWith<SyncSealException> { missingEpochSealer.open(ctxV2, sealedV2) }

      // M12: Version rollback (2 -> 1) rejected until reset().
      assertFailsWith<SyncSealException> { sealer.open(ctxV1, sealedA) }
      sealer.reset()
      assertArrayEquals(plain, sealer.open(ctxV1, sealedA))
    }

  @Test
  fun `sealer guards against TOCTOU account switch, invalid key sizes, and locked or signed-out states`() = runTest {
    // M7: accountId switches mid-IPC between before and after appKey() -> rejected!
    var call = 0
    val toctouSealer = PampaAccountSyncSealer(
      packageName = "dev.pampa.pampasounds",
      accountIdProvider = { if (call++ == 0) "acc-A" else "acc-B" },
      appKeyProvider = { AppKeyResult.Ok(1, mapOf(1 to keyEpoch1)) },
      elapsedMillis = { 100L },
    )
    assertFailsWith<SyncSealException> { toctouSealer.seal(SyncSealContext(space, "r", 1L), byteArrayOf(1)) }

    // L4: malformed 16-byte key wraps IllegalArgumentException into SyncSealException (never crashes app).
    val badKeySealer = PampaAccountSyncSealer(
      packageName = "dev.pampa.pampasounds",
      accountIdProvider = { "acc-1" },
      appKeyProvider = { AppKeyResult.Ok(1, mapOf(1 to ByteArray(16))) },
      elapsedMillis = { 100L },
    )
    assertFailsWith<SyncSealException> { badKeySealer.seal(SyncSealContext(space, "r", 1L), byteArrayOf(1)) }

    val locked = PampaAccountSyncSealer("dev.pampa.pampasounds", { "acc-1" }, { AppKeyResult.Locked }, elapsedMillis = { 100L })
    assertFailsWith<SyncSealException> { locked.seal(SyncSealContext(space, "r", 1L), byteArrayOf(1)) }

    val signedOut = PampaAccountSyncSealer("dev.pampa.pampasounds", { null }, { AppKeyResult.SignedOut }, elapsedMillis = { 100L })
    assertFailsWith<SyncSealException> { signedOut.seal(SyncSealContext(space, "r", 1L), byteArrayOf(1)) }
  }

  @Test
  fun `relay speaks v1 sync protocol, validates push JSON, redacts tokens, and maps all HTTP and security failures`() =
    runTest {
      var lastRequest: SyncHttpRequest? = null
      val samplePayload = """{"v":1,"e":1}""".toByteArray(Charsets.UTF_8)
      val sampleB64 = PampaBase64.encode(samplePayload)

      val relay = PampaAccountSyncRelay(
        tokenProvider = { TokenResult.Ok("secret-bearer-token-999", Long.MAX_VALUE) },
        transport = { _, req ->
          lastRequest = req
          when {
            req.method == "GET" && req.path.contains("rescan=1") -> SyncHttpResponse(
              status = 200,
              body = """{"records":[],"checkpoint":10}""".toByteArray(),
              serverTimeMillis = 1_700_000_000_000L,
            )
            req.method == "GET" && req.path.contains("since=0") -> SyncHttpResponse(
              status = 200,
              body = """{"records":[{"recordId":"s-1","version":1,"seq":7,"deleted":false,"keyVersion":1,"ciphertext":"$sampleB64"}],"checkpoint":7}""".toByteArray(),
              serverTimeMillis = 1_700_000_000_000L,
            )
            req.method == "GET" && req.path.contains("since=99") -> SyncHttpResponse(
              status = 200,
              body = """{"cursorExpired":true}""".toByteArray(),
              serverTimeMillis = 1_700_000_000_000L,
            )
            req.method == "POST" -> SyncHttpResponse(
              status = 200,
              body = """{"seq":8,"accepted":[{"recordId":"s-2","version":1}],"conflicts":[]}""".toByteArray(),
              serverTimeMillis = 1_700_000_001_000L,
            )
            else -> SyncHttpResponse(500, ByteArray(0))
          }
        },
      )

      val pulled = relay.pull(space, since = 0L, limit = 50) as SyncPullResult.Rows
      assertEquals("Bearer secret-bearer-token-999", lastRequest!!.headers["authorization"])
      // L1: SyncHttpRequest.toString() MUST redact Bearer tokens!
      assertFalse(lastRequest!!.toString().contains("secret-bearer-token-999"))
      assertTrue(lastRequest!!.toString().contains("<redacted>"))
      assertEquals("/v1/sync/sounds.sessions?since=0&limit=50", lastRequest!!.path)
      assertEquals(1, pulled.rows.size)
      assertArrayEquals(samplePayload, pulled.rows.first().payload!!.bytes)

      // pullSnapshot sets rescan=1.
      relay.pullSnapshot(space, since = 5L, limit = 50)
      assertEquals("/v1/sync/sounds.sessions?since=5&limit=50&rescan=1", lastRequest!!.path)

      assertTrue(relay.pull(space, since = 99L, limit = 50) is SyncPullResult.CursorExpired)

      // Push sends exact JSON schema with ciphertext, keyVersion, deleted, idempotency-key.
      val pushed = relay.push(
        space,
        SyncPushBatch(
          idempotencyKey = "idem-123",
          changes = listOf(SyncPushChange("s-2", 0L, false, SyncSealedPayload(samplePayload, 2))),
        ),
      )
      assertEquals("idem-123", lastRequest!!.headers["idempotency-key"])
      assertEquals(1, pushed.accepted.size)
      val pushJson = Json.parseToJsonElement(lastRequest!!.body!!.decodeToString()) as JsonObject
      val changeObj = (pushJson["changes"] as JsonArray).first() as JsonObject
      assertEquals("s-2", (changeObj["recordId"] as JsonPrimitive).content)
      assertEquals(2, (changeObj["keyVersion"] as JsonPrimitive).intOrNull)
      assertEquals(false, (changeObj["deleted"] as JsonPrimitive).booleanOrNull)
      assertEquals(sampleB64, (changeObj["ciphertext"] as JsonPrimitive).content)

      // Inline size > 64 KB rejected cleanly before network call.
      val oversized = assertRelayFailure(SyncFailure.Rejected::class.java) {
        relay.push(
          space,
          SyncPushBatch("idem-big", listOf(SyncPushChange("s-big", 0L, false, SyncSealedPayload(ByteArray(65 * 1024), 1)))),
        )
      }
      assertEquals("inline_size", oversized.code)

      // L3: Rejects "..", leading dot, and path traversal before network call.
      assertRelayFailure(SyncFailure.Rejected::class.java) { relay.pull(SyncSpaceId(".."), 0L, 10) }
      assertRelayFailure(SyncFailure.Rejected::class.java) { relay.pull(SyncSpaceId("a..b"), 0L, 10) }
      assertRelayFailure(SyncFailure.Rejected::class.java) { relay.pull(SyncSpaceId("../escape"), 0L, 10) }

      // HTTP & transport error mappings (L2, M5).
      fun relayReturning(block: () -> SyncHttpResponse) = PampaAccountSyncRelay(
        tokenProvider = { TokenResult.Ok("tok", Long.MAX_VALUE) },
        transport = { _, _ -> block() },
      )
      assertRelayFailure(SyncFailure.Offline::class.java) { relayReturning { throw IOException("No net") }.pull(space, 0L, 10) }
      assertEquals(
        "response_too_large",
        assertRelayFailure(SyncFailure.Rejected::class.java) {
          relayReturning { throw ResponseTooLargeException(1024) }.pull(space, 0L, 10)
        }.code,
      )
      assertEquals(
        "unexpected_redirect",
        assertRelayFailure(SyncFailure.Rejected::class.java) { relayReturning { SyncHttpResponse(302, ByteArray(0)) }.pull(space, 0L, 10) }.code,
      )
      assertEquals(
        "unauthorized",
        assertRelayFailure(SyncFailure.Rejected::class.java) { relayReturning { SyncHttpResponse(401, ByteArray(0)) }.pull(space, 0L, 10) }.code,
      )
      assertEquals(
        10_000L,
        assertRelayFailure(SyncFailure.RetryLater::class.java) { relayReturning { SyncHttpResponse(202, ByteArray(0)) }.pull(space, 0L, 10) }.afterMillis,
      )
      assertEquals(
        12_000L,
        assertRelayFailure(SyncFailure.RetryLater::class.java) {
          relayReturning { SyncHttpResponse(429, """{"error":"rate_limited","retryAfter":12}""".toByteArray()) }.pull(space, 0L, 10)
        }.afterMillis,
      )
      assertRelayFailure(SyncFailure.Offline::class.java) { relayReturning { SyncHttpResponse(503, ByteArray(0)) }.pull(space, 0L, 10) }
      assertEquals(
        "unreadable_response",
        assertRelayFailure(SyncFailure.Rejected::class.java) {
          relayReturning { SyncHttpResponse(200, "not-json".toByteArray()) }.pull(space, 0L, 10)
        }.code,
      )
      assertEquals(
        "blob",
        assertRelayFailure(SyncFailure.Rejected::class.java) {
          relayReturning {
            SyncHttpResponse(
              200,
              """{"records":[{"recordId":"b-1","version":1,"seq":1,"deleted":false,"keyVersion":1,"blob":{"size":70000,"ready":true}}],"checkpoint":1}""".toByteArray(),
            )
          }.pull(space, 0L, 10)
        }.code,
      )

      // TokenResult.NotAllowed never calls transport.
      val notAllowedRelay = PampaAccountSyncRelay(
        tokenProvider = { TokenResult.NotAllowed },
        transport = { _, _ -> fail("Transport must not run when token is denied"); SyncHttpResponse(200, ByteArray(0)) },
      )
      assertEquals("not_allowed", assertRelayFailure(SyncFailure.Rejected::class.java) { notAllowedRelay.pull(space, 0L, 10) }.code)

      // UrlConnectionSyncHttp.readBounded enforces strict upper bound.
      assertArrayEquals(byteArrayOf(1, 2, 3), UrlConnectionSyncHttp.readBounded(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3))
      assertFailsWith<ResponseTooLargeException> {
        UrlConnectionSyncHttp.readBounded(ByteArrayInputStream(ByteArray(10)), 9)
      }
    }

  @Test
  fun `bound sealer and relay reject mismatched account or invalidated handle and sealer rejects over-64KB payloads before inflight`() =
    runTest {
      val keyA = PampaCrypto.random(32)
      var currentAccount: String? = "acc-A"
      var handleActive = true
      val boundSealer = PampaAccountSyncSealer(
        packageName = "dev.pampa.pampasounds",
        accountIdProvider = { currentAccount },
        appKeyProvider = { AppKeyResult.Ok(1, mapOf(1 to keyA)) },
        elapsedMillis = { 100L },
        expectedAccountId = "acc-A",
        isActive = { handleActive },
      )
      val ctx = SyncSealContext(SessionSyncMapper.SPACE_ID, "rec-1", 1L)

      // Oversized payload (>64 KB after envelope + Base64) MUST fail inside seal() BEFORE inflight persistence (Medium-1).
      assertFailsWith<SyncSealException> {
        boundSealer.seal(ctx, ByteArray(55_000) { 0x42 })
      }

      // Account switch to B MUST immediately fail bound sealer even before handle flag flips (High-2).
      currentAccount = "acc-B"
      assertFailsWith<SyncSealException> { boundSealer.seal(ctx, "hello".toByteArray()) }

      // Invalidated handle MUST immediately fail bound sealer & bound relay (High-2).
      currentAccount = "acc-A"
      handleActive = false
      assertFailsWith<SyncSealException> { boundSealer.seal(ctx, "hello".toByteArray()) }

      var relayAccount: String? = "acc-A"
      var relayActive = true
      val confirmed = mutableSetOf<String>()
      val boundRelay = PampaAccountSyncRelay(
        tokenProvider = { TokenResult.Ok("tok", Long.MAX_VALUE) },
        transport = { _, _ ->
          SyncHttpResponse(
            200,
            """{"records":[{"recordId":"r-conf","version":1,"seq":1,"deleted":false,"keyVersion":1,"ciphertext":"YWJj"}],"checkpoint":1}""".toByteArray(),
          )
        },
        accountIdProvider = { relayAccount },
        expectedAccountId = "acc-A",
        isActive = { relayActive },
        onConfirmedIds = { confirmed += it },
      )
      boundRelay.pull(SessionSyncMapper.SPACE_ID, 0L, 10)
      assertEquals(setOf("r-conf"), confirmed)

      relayAccount = "acc-B"
      assertEquals(
        "account_changed",
        assertRelayFailure(SyncFailure.Rejected::class.java) { boundRelay.pull(SessionSyncMapper.SPACE_ID, 0L, 10) }.code,
      )
      relayAccount = "acc-A"
      relayActive = false
      assertEquals(
        "handle_closed",
        assertRelayFailure(SyncFailure.Rejected::class.java) { boundRelay.pull(SessionSyncMapper.SPACE_ID, 0L, 10) }.code,
      )
    }

  @Test
  fun `UrlConnectionSyncHttp sends fixed FluidEngine-Account User-Agent without device model (E-209)`() {
    val seenHeaders = ArrayList<String>()
    ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
      val responder = thread(isDaemon = true) {
        server.accept().use { socket ->
          val reader = socket.getInputStream().bufferedReader()
          while (true) {
            val line = reader.readLine()?.takeIf { it.isNotEmpty() } ?: break
            seenHeaders += line
          }
          socket.getOutputStream().run {
            write("HTTP/1.1 200 OK\r\ncontent-length: 2\r\nconnection: close\r\n\r\n{}".toByteArray())
            flush()
          }
        }
      }
      val response = runBlocking {
        UrlConnectionSyncHttp.execute(
          baseUrl = "http://127.0.0.1:${server.localPort}",
          request = SyncHttpRequest(method = "GET", path = "/v1/sync/sounds.sessions?since=0&limit=10"),
        )
      }
      responder.join(5_000)
      assertEquals(200, response.status)
    }
    val userAgents = seenHeaders
      .filter { it.startsWith("User-Agent:", ignoreCase = true) }
      .map { it.substringAfter(':').trim() }
    assertEquals(listOf("FluidEngine-Account/1"), userAgents)
  }

  private suspend inline fun <reified T : Throwable> assertFailsWith(block: suspend () -> Unit) {
    try {
      block()
      fail("Expected ${T::class.java.simpleName} to be thrown")
    } catch (e: Throwable) {
      if (e !is T) throw e
    }
  }

  private suspend fun <T : SyncFailure> assertRelayFailure(cls: Class<T>, block: suspend () -> Unit): T {
    try {
      block()
      fail("Expected SyncRelayException(${cls.simpleName})")
      error("unreachable")
    } catch (e: SyncRelayException) {
      assertTrue("Expected ${cls.simpleName} but got ${e.failure}", cls.isInstance(e.failure))
      @Suppress("UNCHECKED_CAST")
      return e.failure as T
    }
  }
}
