package dev.pampa.pampasounds.sync

import dev.antigravity.fluidengine.sync.SyncDocument
import dev.antigravity.fluidengine.sync.SyncEditor
import dev.antigravity.fluidengine.sync.SyncSpaceId
import dev.pampa.pampasounds.audio.ImportedSessionData
import dev.pampa.pampasounds.data.SampleEntity
import dev.pampa.pampasounds.data.SessionEntity
import dev.pampa.pampasounds.data.SessionRepository
import dev.pampa.pampasounds.data.SessionStatsEntity
import dev.pampa.pampasounds.dsp.FrequencyWeighting
import kotlin.math.roundToInt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Lightweight scalar projection decoded without parsing stats/samples JSON (for O(1) reconcile diffs). */
internal data class SyncedSessionScalars(
  val startedAt: Long,
  val endedAt: Long,
  val name: String?,
  val notes: String?,
  val source: String,
  val sampleRate: Int,
  val offsetDb: Double,
  val durationSeconds: Double,
  val peakDbfs: Double?,
  val doseNiosh: Double?,
  val doseOsha: Double?,
  val bandsDbfs: String?,
  val updatedAt: Long,
)

/**
 * Pure Kotlin/JVM bidirectional mapper between Room measurement sessions and `engine-sync` [SyncDocument]s.
 *
 * Size & merge guarantees:
 * - [FIELD_NOTES] uses `SyncValue.LongText` (3-way merge + `FluidVersionChoiceSheet`), bounded to [MAX_NOTES_CHARS].
 * - [FIELD_NAME] uses `SyncValue.Text` (LWW), bounded to [MAX_NAME_CHARS].
 * - Timeline samples adaptively shrink within [MAX_SAMPLES_JSON_BYTES] so even with worst-case UTF-8 notes,
 *   3-way conflict alternatives, stats, bands, AES-256-GCM tag, JSON envelope, and Base64 encoding, every
 *   sealed payload stays strictly under the 64 KB inline sync limit (preventing permanent inflight wedges).
 */
object SessionSyncMapper {

  val SPACE_ID: SyncSpaceId = SyncSpaceId("sounds.sessions")

  const val FIELD_STARTED_AT = "startedAt"
  const val FIELD_ENDED_AT = "endedAt"
  const val FIELD_NAME = "name"
  const val FIELD_NOTES = "notes"
  const val FIELD_SOURCE = "source"
  const val FIELD_SAMPLE_RATE = "sampleRate"
  const val FIELD_OFFSET_DB = "offsetDb"
  const val FIELD_DURATION_SECONDS = "durationSeconds"
  const val FIELD_PEAK_DBFS = "peakDbfs"
  const val FIELD_DOSE_NIOSH = "doseNiosh"
  const val FIELD_DOSE_OSHA = "doseOsha"
  const val FIELD_BANDS_DBFS = "bandsDbfs"
  const val FIELD_STATS_JSON = "statsJson"
  const val FIELD_SAMPLES_JSON = "samplesJson"

  /** Hard character caps enforced both in UI and mapper so even multi-way multi-byte UTF-8 conflicts stay < 64 KB sealed. */
  const val MAX_NAME_CHARS = 200
  const val MAX_NOTES_CHARS = 2_500
  const val MAX_SYNC_SAMPLES = 300
  /** Byte ceiling for encoded samples JSON so worst-case document + multi-way LongText conflict stays < 64 KB sealed. */
  private const val MAX_SAMPLES_JSON_BYTES = 12_000

  fun sanitizeName(name: String?): String? =
    name?.trim()?.take(MAX_NAME_CHARS)?.takeIf { it.isNotEmpty() }

  fun sanitizeNotes(notes: String?): String? =
    notes?.trim()?.take(MAX_NOTES_CHARS)?.takeIf { it.isNotEmpty() }

  fun writeFullSession(
    editor: SyncEditor,
    session: SessionEntity,
    stats: List<SessionStatsEntity>,
    samples: List<SampleEntity>,
  ) {
    editor.integer(FIELD_STARTED_AT, session.startedAt)
    editor.integer(FIELD_ENDED_AT, session.endedAt)
    editor.text(FIELD_NAME, sanitizeName(session.name))
    editor.longText(FIELD_NOTES, sanitizeNotes(session.notes))
    editor.text(FIELD_SOURCE, session.source)
    editor.integer(FIELD_SAMPLE_RATE, session.sampleRate.toLong())
    editor.real(FIELD_OFFSET_DB, session.offsetDb)
    editor.real(FIELD_DURATION_SECONDS, session.durationSeconds)
    editor.real(FIELD_PEAK_DBFS, session.peakDbfs)
    editor.real(FIELD_DOSE_NIOSH, session.doseNiosh)
    editor.real(FIELD_DOSE_OSHA, session.doseOsha)
    editor.text(FIELD_BANDS_DBFS, session.bandsDbfs)
    if (stats.isNotEmpty()) {
      editor.text(FIELD_STATS_JSON, encodeStats(stats))
    }
    val encodedSamples = encodeSamplesWithinBudget(samples)
    if (encodedSamples != null) {
      editor.text(FIELD_SAMPLES_JSON, encodedSamples)
    }
  }

  fun writeRename(editor: SyncEditor, name: String?) {
    editor.text(FIELD_NAME, sanitizeName(name))
  }

  fun writeNotes(editor: SyncEditor, notes: String?) {
    editor.longText(FIELD_NOTES, sanitizeNotes(notes))
  }

  fun writeRecalibration(
    editor: SyncEditor,
    offsetDb: Double,
    doseNiosh: Double?,
    doseOsha: Double?,
  ) {
    editor.real(FIELD_OFFSET_DB, offsetDb)
    editor.real(FIELD_DOSE_NIOSH, doseNiosh)
    editor.real(FIELD_DOSE_OSHA, doseOsha)
  }

  /** Fast scalar decode (zero JSON parsing) used to skip unchanged Room rows during reconcile. */
  internal fun readScalars(syncId: String, doc: SyncDocument): SyncedSessionScalars? {
    if (doc.isDeleted || syncId.isBlank()) return null
    val startedAt = doc.integer(FIELD_STARTED_AT)?.takeIf { it > 0L } ?: return null
    val endedAt = doc.integer(FIELD_ENDED_AT)?.takeIf { it >= startedAt } ?: return null
    val source = doc.text(FIELD_SOURCE)?.takeIf { it.isNotBlank() } ?: return null
    val sampleRate = doc.integer(FIELD_SAMPLE_RATE)?.toInt()?.takeIf { it in 1..384_000 } ?: return null
    val offsetDb = doc.real(FIELD_OFFSET_DB)?.takeIf { it.isFinite() }
      ?.coerceIn(SessionRepository.MIN_OFFSET_DB, SessionRepository.MAX_OFFSET_DB) ?: return null
    val durationSeconds = doc.real(FIELD_DURATION_SECONDS)?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
    val peakDbfs = doc.real(FIELD_PEAK_DBFS)?.takeIf { it.isFinite() }
    val doseNiosh = doc.real(FIELD_DOSE_NIOSH)?.takeIf { it.isFinite() && it >= 0.0 }
    val doseOsha = doc.real(FIELD_DOSE_OSHA)?.takeIf { it.isFinite() && it >= 0.0 }
    val name = sanitizeName(doc.text(FIELD_NAME))
    val notes = sanitizeNotes(doc.text(FIELD_NOTES))
    val bandsDbfs = doc.text(FIELD_BANDS_DBFS)?.takeIf { it.isNotBlank() }
    val updatedAt = maxOf(doc.latestStamp.millis, endedAt)
    return SyncedSessionScalars(
      startedAt = startedAt,
      endedAt = endedAt,
      name = name,
      notes = notes,
      source = source,
      sampleRate = sampleRate,
      offsetDb = offsetDb,
      durationSeconds = durationSeconds,
      peakDbfs = peakDbfs,
      doseNiosh = doseNiosh,
      doseOsha = doseOsha,
      bandsDbfs = bandsDbfs,
      updatedAt = updatedAt,
    )
  }

  /** Decodes and validates a synced [SyncDocument] into Room entities (`session.id = 0L` until persisted). */
  fun fromDocument(syncId: String, doc: SyncDocument): ImportedSessionData? {
    val scalars = readScalars(syncId, doc) ?: return null
    val session = scalars.toSessionEntity(syncId)
    val stats = doc.text(FIELD_STATS_JSON)?.let(::decodeStats).orEmpty()
    val samples = doc.text(FIELD_SAMPLES_JSON)?.let(::decodeSamples).orEmpty()
    return ImportedSessionData(session = session, stats = stats, samples = samples)
  }

  internal fun SyncedSessionScalars.toSessionEntity(syncId: String) = SessionEntity(
    id = 0L,
    startedAt = startedAt,
    endedAt = endedAt,
    name = name,
    source = source,
    sampleRate = sampleRate,
    offsetDb = offsetDb,
    durationSeconds = durationSeconds,
    peakDbfs = peakDbfs,
    doseNiosh = doseNiosh,
    doseOsha = doseOsha,
    bandsDbfs = bandsDbfs,
    notes = notes,
    syncId = syncId,
    updatedAt = updatedAt,
    deletedAt = null,
  )

  internal fun decodeStatsOnly(doc: SyncDocument): List<SessionStatsEntity> =
    doc.text(FIELD_STATS_JSON)?.let(::decodeStats).orEmpty()

  internal fun decodeSamplesOnly(doc: SyncDocument): List<SampleEntity> =
    doc.text(FIELD_SAMPLES_JSON)?.let(::decodeSamples).orEmpty()

  private fun encodeSamplesWithinBudget(samples: List<SampleEntity>): String? {
    if (samples.isEmpty()) return null
    for (limit in intArrayOf(MAX_SYNC_SAMPLES, 180, 120, 75, 30)) {
      val json = encodeSamples(downsampleTimeline(samples, limit))
      if (json.toByteArray(Charsets.UTF_8).size <= MAX_SAMPLES_JSON_BYTES) return json
    }
    return null
  }

  /** Uniformly downsamples [samples] to at most [maxPoints], always preserving first and last point. */
  internal fun downsampleTimeline(samples: List<SampleEntity>, maxPoints: Int): List<SampleEntity> {
    if (samples.size <= maxPoints || maxPoints < 2) return samples
    val out = ArrayList<SampleEntity>(maxPoints)
    val lastIdx = samples.lastIndex
    val step = lastIdx.toDouble() / (maxPoints - 1).toDouble()
    var prevIndex = -1
    for (i in 0 until maxPoints) {
      val idx = if (i == maxPoints - 1) lastIdx else (i * step).roundToInt().coerceIn(0, lastIdx)
      if (idx != prevIndex) {
        out += samples[idx]
        prevIndex = idx
      }
    }
    return out
  }

  private fun encodeStats(stats: List<SessionStatsEntity>): String = buildJsonArray {
    for (s in stats.sortedBy { it.weighting }) {
      addJsonObject {
        put("w", s.weighting)
        s.leq?.takeIf { it.isFinite() }?.let { put("leq", round2(it)) }
        s.maxFast?.takeIf { it.isFinite() }?.let { put("maxF", round2(it)) }
        s.minFast?.takeIf { it.isFinite() }?.let { put("minF", round2(it)) }
        s.maxSlow?.takeIf { it.isFinite() }?.let { put("maxS", round2(it)) }
        s.minSlow?.takeIf { it.isFinite() }?.let { put("minS", round2(it)) }
        s.l10?.takeIf { it.isFinite() }?.let { put("l10", round2(it)) }
        s.l50?.takeIf { it.isFinite() }?.let { put("l50", round2(it)) }
        s.l90?.takeIf { it.isFinite() }?.let { put("l90", round2(it)) }
      }
    }
  }.toString()

  private fun decodeStats(raw: String): List<SessionStatsEntity> {
    val array = runCatching { Json.parseToJsonElement(raw) as JsonArray }.getOrNull() ?: return emptyList()
    val validWeightings = FrequencyWeighting.entries.indices
    val seen = HashSet<Int>()
    return array.mapNotNull { el ->
      val o = el as? JsonObject ?: return@mapNotNull null
      val w = o.intField("w")?.takeIf { it in validWeightings && seen.add(it) } ?: return@mapNotNull null
      SessionStatsEntity(
        sessionId = 0L,
        weighting = w,
        leq = o.doubleField("leq"),
        maxFast = o.doubleField("maxF"),
        minFast = o.doubleField("minF"),
        maxSlow = o.doubleField("maxS"),
        minSlow = o.doubleField("minS"),
        l10 = o.doubleField("l10"),
        l50 = o.doubleField("l50"),
        l90 = o.doubleField("l90"),
      )
    }
  }

  private fun encodeSamples(samples: List<SampleEntity>): String = buildJsonArray {
    for (s in samples) {
      addJsonArray {
        add(s.second)
        add(round1(s.eqA))
        add(round1(s.eqC))
        add(round1(s.eqZ))
        s.maxA?.takeIf { it.isFinite() }?.let { add(round1(it)) } ?: add(JsonNull)
        s.maxC?.takeIf { it.isFinite() }?.let { add(round1(it)) } ?: add(JsonNull)
        s.maxZ?.takeIf { it.isFinite() }?.let { add(round1(it)) } ?: add(JsonNull)
        s.minA?.takeIf { it.isFinite() }?.let { add(round1(it)) } ?: add(JsonNull)
        s.minC?.takeIf { it.isFinite() }?.let { add(round1(it)) } ?: add(JsonNull)
        s.minZ?.takeIf { it.isFinite() }?.let { add(round1(it)) } ?: add(JsonNull)
        add(round1(s.peak))
      }
    }
  }.toString()

  private fun decodeSamples(raw: String): List<SampleEntity> {
    val array = runCatching { Json.parseToJsonElement(raw) as JsonArray }.getOrNull() ?: return emptyList()
    val out = ArrayList<SampleEntity>(minOf(array.size, MAX_SYNC_SAMPLES))
    val seenSeconds = HashSet<Int>()
    for (el in array) {
      if (out.size >= MAX_SYNC_SAMPLES) break
      val row = el as? JsonArray ?: continue
      if (row.size < 11) continue
      val sec = (row[0] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 && seenSeconds.add(it) } ?: continue
      val eqA = row.floatAt(1) ?: continue
      val eqC = row.floatAt(2) ?: continue
      val eqZ = row.floatAt(3) ?: continue
      val peak = row.floatAt(10) ?: continue
      out += SampleEntity(
        sessionId = 0L,
        second = sec,
        eqA = eqA,
        eqC = eqC,
        eqZ = eqZ,
        maxA = row.floatAt(4),
        maxC = row.floatAt(5),
        maxZ = row.floatAt(6),
        minA = row.floatAt(7),
        minC = row.floatAt(8),
        minZ = row.floatAt(9),
        peak = peak,
      )
    }
    return out.sortedBy { it.second }
  }

  private fun round1(v: Float): Double = if (v.isFinite()) (v.toDouble() * 10.0).roundToInt() / 10.0 else -160.0
  private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0

  private fun JsonObject.intField(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

  private fun JsonObject.doubleField(key: String): Double? =
    (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it.isFinite() }

  private fun JsonArray.floatAt(index: Int): Float? {
    val el = getOrNull(index) ?: return null
    if (el is JsonNull) return null
    return (el as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it.isFinite() }?.toFloat()
  }
}
