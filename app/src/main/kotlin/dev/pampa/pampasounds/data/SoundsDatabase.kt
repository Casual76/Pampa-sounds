package dev.pampa.pampasounds.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {

  @Query(
    """
    SELECT s.*, st.leq AS leqA, st.maxFast AS maxA
    FROM sessions s
    LEFT JOIN session_stats st ON st.sessionId = s.id AND st.weighting = 0
    WHERE s.endedAt IS NOT NULL AND s.deletedAt IS NULL
    ORDER BY s.startedAt DESC
    """,
  )
  fun observeFinished(): Flow<List<SessionListItem>>

  @Query(
    """
    SELECT s.*, st.leq AS leqA, st.maxFast AS maxA
    FROM sessions s
    LEFT JOIN session_stats st ON st.sessionId = s.id AND st.weighting = 0
    WHERE s.endedAt IS NOT NULL AND s.deletedAt IS NULL
    ORDER BY s.startedAt DESC
    LIMIT 1
    """,
  )
  suspend fun latestFinished(): SessionListItem?

  @Query("SELECT * FROM sessions WHERE id = :id AND deletedAt IS NULL")
  fun observe(id: Long): Flow<SessionEntity?>

  @Query("SELECT * FROM sessions WHERE id = :id AND deletedAt IS NULL")
  suspend fun getById(id: Long): SessionEntity?

  @Query("SELECT * FROM session_stats WHERE sessionId = :id ORDER BY weighting")
  fun observeStats(id: Long): Flow<List<SessionStatsEntity>>

  @Query("SELECT * FROM samples WHERE sessionId = :id ORDER BY second")
  suspend fun samples(id: Long): List<SampleEntity>

  @Query("SELECT COALESCE(MAX(id), 0) FROM sessions")
  suspend fun maxSessionId(): Long

  @Upsert
  suspend fun upsert(session: SessionEntity)

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertSessionStrict(session: SessionEntity)

  @Upsert
  suspend fun upsertStats(stats: List<SessionStatsEntity>)

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertStatsStrict(stats: List<SessionStatsEntity>)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertSamples(samples: List<SampleEntity>)

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertSamplesStrict(samples: List<SampleEntity>)

  @Query("UPDATE sessions SET name = :name, updatedAt = :updatedAt WHERE id = :id AND deletedAt IS NULL")
  suspend fun rename(id: Long, name: String?, updatedAt: Long)

  @Query("UPDATE sessions SET notes = :notes, updatedAt = :updatedAt WHERE id = :id AND deletedAt IS NULL")
  suspend fun updateNotes(id: Long, notes: String?, updatedAt: Long)

  @Query(
    """
    UPDATE sessions
    SET offsetDb = :offsetDb, doseNiosh = :doseNiosh, doseOsha = :doseOsha, updatedAt = :updatedAt
    WHERE id = :id AND deletedAt IS NULL
    """,
  )
  suspend fun recalibrate(id: Long, offsetDb: Double, doseNiosh: Double?, doseOsha: Double?, updatedAt: Long)

  @Query("UPDATE sessions SET deletedAt = :deletedAt, updatedAt = :deletedAt WHERE id = :id AND deletedAt IS NULL")
  suspend fun markDeleted(id: Long, deletedAt: Long)

  @Query("UPDATE sessions SET deletedAt = :deletedAt, updatedAt = :deletedAt WHERE id IN (:ids) AND deletedAt IS NULL")
  suspend fun markDeletedAll(ids: List<Long>, deletedAt: Long)

  @Query("DELETE FROM samples WHERE sessionId = :id")
  suspend fun deleteSamplesFor(id: Long)

  @Query("DELETE FROM samples WHERE sessionId IN (:ids)")
  suspend fun deleteSamplesForAll(ids: List<Long>)

  @Query("DELETE FROM session_stats WHERE sessionId = :id")
  suspend fun deleteStatsFor(id: Long)

  @Query("DELETE FROM session_stats WHERE sessionId IN (:ids)")
  suspend fun deleteStatsForAll(ids: List<Long>)

  /** Soft-deletes a session (keeping tombstone metadata for E2E sync) and reclaims sample/stat storage. */
  @Transaction
  suspend fun softDelete(id: Long, deletedAt: Long) {
    markDeleted(id, deletedAt)
    deleteSamplesFor(id)
    deleteStatsFor(id)
  }

  /** Soft-deletes a batch of sessions (keeping tombstone metadata for E2E sync) and reclaims storage. */
  @Transaction
  suspend fun softDeleteAll(ids: List<Long>, deletedAt: Long) {
    markDeletedAll(ids, deletedAt)
    deleteSamplesForAll(ids)
    deleteStatsForAll(ids)
  }

  /**
   * Atomically allocates non-colliding database IDs and inserts an entire imported batch with
   * ABORT conflict handling so imports can never overwrite live sessions, samples, or tombstones,
   * and partial batch failures roll back completely.
   */
  @Transaction
  suspend fun insertImportedBatch(
    batch: List<Triple<SessionEntity, List<SessionStatsEntity>, List<SampleEntity>>>,
    nowMillis: Long,
  ): List<Long> {
    var nextId = maxOf(nowMillis, maxSessionId() + 1L)
    val allocated = ArrayList<Long>(batch.size)
    for ((session, stats, samples) in batch) {
      val id = nextId++
      insertSessionStrict(session.copy(id = id))
      if (stats.isNotEmpty()) insertStatsStrict(stats.map { it.copy(sessionId = id) })
      if (samples.isNotEmpty()) insertSamplesStrict(samples.map { it.copy(sessionId = id) })
      allocated += id
    }
    return allocated
  }

  /** Permanently deletes an aborted short recording that was never finished. */
  @Query("DELETE FROM sessions WHERE id = :id")
  suspend fun hardDelete(id: Long)

  /** Sessions left open when a process was killed mid-measurement (excluding tombstones). */
  @Query("SELECT * FROM sessions WHERE endedAt IS NULL AND deletedAt IS NULL")
  suspend fun unfinished(): List<SessionEntity>

  @Query("SELECT COUNT(*) FROM samples WHERE sessionId = :id")
  suspend fun sampleCount(id: Long): Int
}

@Database(
  entities = [SessionEntity::class, SessionStatsEntity::class, SampleEntity::class],
  version = 2,
  exportSchema = true,
)
abstract class SoundsDatabase : RoomDatabase() {
  abstract fun sessions(): SessionDao

  companion object {
    /** Non-destructive migration v1 -> v2: adds notes, unique UUID syncId, updatedAt, deletedAt and backfills existing rows. */
    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE sessions ADD COLUMN notes TEXT")
        db.execSQL("ALTER TABLE sessions ADD COLUMN syncId TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE sessions ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE sessions ADD COLUMN deletedAt INTEGER")
        db.execSQL(
          """
          UPDATE sessions SET syncId = lower(
            hex(randomblob(4)) || '-' ||
            hex(randomblob(2)) || '-' ||
            '4' || substr(hex(randomblob(2)), 2) || '-' ||
            substr('89ab', 1 + (abs(random()) % 4), 1) || substr(hex(randomblob(2)), 2) || '-' ||
            hex(randomblob(6))
          ) WHERE syncId = ''
          """.trimIndent(),
        )
        db.execSQL("UPDATE sessions SET updatedAt = COALESCE(endedAt, startedAt) WHERE updatedAt = 0")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_sessions_syncId ON sessions (syncId)")
      }
    }

    fun create(context: Context): SoundsDatabase =
      Room.databaseBuilder(context, SoundsDatabase::class.java, "sounds.db")
        .addMigrations(MIGRATION_1_2)
        .build()
  }
}
