package dev.pampa.pampasounds.data

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A recorded measurement session.
 *
 * Levels are stored in raw dBFS alongside [offsetDb]: recalibrating [offsetDb] shifts every
 * derived metric and recomputes NIOSH/OSHA dose cleanly without touching raw samples.
 */
@Entity(
  tableName = "sessions",
  indices = [Index(value = ["syncId"], unique = true)],
)
data class SessionEntity(
  @PrimaryKey val id: Long,
  val startedAt: Long,
  /** Null while measuring (or if the process died before finishing). */
  val endedAt: Long?,
  val name: String?,
  /** `CaptureSource.name` */
  val source: String,
  val sampleRate: Int,
  val offsetDb: Double,
  val durationSeconds: Double,
  /** Unweighted peak, dBFS. */
  val peakDbfs: Double?,
  /** Dose at session end (or after recalibration), percent, computed with [offsetDb]. */
  val doseNiosh: Double?,
  val doseOsha: Double?,
  /** Average 1/3-octave spectrum (Z, dBFS), 30 comma-separated values. */
  val bandsDbfs: String?,
  /** Free-form user notes for this session (added in schema v2). */
  val notes: String? = null,
  /** Stable globally-unique identifier for encrypted cross-device sync (added in schema v2). */
  @ColumnInfo(defaultValue = "")
  val syncId: String = "",
  /** Last modification timestamp in epoch millis (added in schema v2). */
  @ColumnInfo(defaultValue = "0")
  val updatedAt: Long = 0L,
  /** Soft-delete tombstone timestamp for sync (added in schema v2). */
  val deletedAt: Long? = null,
)

/** Per-weighting statistics for a session. Three rows per session: A, C, Z. */
@Entity(
  tableName = "session_stats",
  primaryKeys = ["sessionId", "weighting"],
  foreignKeys = [
    ForeignKey(
      entity = SessionEntity::class,
      parentColumns = ["id"],
      childColumns = ["sessionId"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
)
data class SessionStatsEntity(
  val sessionId: Long,
  /** `FrequencyWeighting.ordinal` */
  val weighting: Int,
  val leq: Double?,
  val maxFast: Double?,
  val minFast: Double?,
  val maxSlow: Double?,
  val minSlow: Double?,
  val l10: Double?,
  val l50: Double?,
  val l90: Double?,
)

/** One second of timeline data with A, C and Z weightings. */
@Entity(
  tableName = "samples",
  primaryKeys = ["sessionId", "second"],
  foreignKeys = [
    ForeignKey(
      entity = SessionEntity::class,
      parentColumns = ["id"],
      childColumns = ["sessionId"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
  indices = [Index("sessionId")],
)
data class SampleEntity(
  val sessionId: Long,
  val second: Int,
  val eqA: Float,
  val eqC: Float,
  val eqZ: Float,
  val maxA: Float?,
  val maxC: Float?,
  val maxZ: Float?,
  val minA: Float?,
  val minC: Float?,
  val minZ: Float?,
  val peak: Float,
)

/** List row projection: session + primary A-weighted Leq and Fast max. */
data class SessionListItem(
  @Embedded val session: SessionEntity,
  val leqA: Double?,
  val maxA: Double?,
)
