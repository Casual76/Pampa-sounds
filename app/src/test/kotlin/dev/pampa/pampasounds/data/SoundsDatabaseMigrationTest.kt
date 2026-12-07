package dev.pampa.pampasounds.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies non-destructive Room migration v1 -> v2 on a real SQLite database (via Robolectric):
 * seeds exact v1 schema from `1.json`, opens [SoundsDatabase] with [SoundsDatabase.MIGRATION_1_2]
 * (triggering Room's own schema validator), and verifies UUID backfill, uniqueness, timestamps,
 * and soft-delete tombstone filtering.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SoundsDatabaseMigrationTest {

  @Test
  fun `migrating v1 database to v2 passes Room validation and backfills unique UUID syncId and updatedAt`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "migration-test-${System.nanoTime()}.db"

    // 1. Create exact v1 schema matching schemas/.../1.json and seed two v1 sessions (finished + unfinished).
    val factory = FrameworkSQLiteOpenHelperFactory()
    val v1Helper = factory.create(
      SupportSQLiteOpenHelper.Configuration.builder(context)
        .name(dbName)
        .callback(
          object : SupportSQLiteOpenHelper.Callback(1) {
            override fun onCreate(db: SupportSQLiteDatabase) {
              db.execSQL(
                "CREATE TABLE IF NOT EXISTS `sessions` (`id` INTEGER NOT NULL, `startedAt` INTEGER NOT NULL, `endedAt` INTEGER, `name` TEXT, `source` TEXT NOT NULL, `sampleRate` INTEGER NOT NULL, `offsetDb` REAL NOT NULL, `durationSeconds` REAL NOT NULL, `peakDbfs` REAL, `doseNiosh` REAL, `doseOsha` REAL, `bandsDbfs` TEXT, PRIMARY KEY(`id`))",
              )
              db.execSQL(
                "CREATE TABLE IF NOT EXISTS `session_stats` (`sessionId` INTEGER NOT NULL, `weighting` INTEGER NOT NULL, `leq` REAL, `maxFast` REAL, `minFast` REAL, `maxSlow` REAL, `minSlow` REAL, `l10` REAL, `l50` REAL, `l90` REAL, PRIMARY KEY(`sessionId`, `weighting`), FOREIGN KEY(`sessionId`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
              )
              db.execSQL(
                "CREATE TABLE IF NOT EXISTS `samples` (`sessionId` INTEGER NOT NULL, `second` INTEGER NOT NULL, `eqA` REAL NOT NULL, `eqC` REAL NOT NULL, `eqZ` REAL NOT NULL, `maxA` REAL, `maxC` REAL, `maxZ` REAL, `minA` REAL, `minC` REAL, `minZ` REAL, `peak` REAL NOT NULL, PRIMARY KEY(`sessionId`, `second`), FOREIGN KEY(`sessionId`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
              )
              db.execSQL("CREATE INDEX IF NOT EXISTS `index_samples_sessionId` ON `samples` (`sessionId`)")
              db.execSQL(
                "INSERT INTO `sessions` VALUES (1, 1000, 2000, 'Finished v1', 'Unprocessed', 48000, 130.0, 60.0, -10.0, 1.5, 0.2, NULL)",
              )
              db.execSQL(
                "INSERT INTO `sessions` VALUES (2, 3000, NULL, 'Unfinished v1', 'Unprocessed', 48000, 130.0, 10.0, NULL, NULL, NULL, NULL)",
              )
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
          },
        )
        .build(),
    )
    v1Helper.writableDatabase.close()
    v1Helper.close()

    // 2. Open via Room v2 with MIGRATION_1_2: validates exact table & unique index schema!
    val migrated = Room.databaseBuilder(context, SoundsDatabase::class.java, dbName)
      .addMigrations(SoundsDatabase.MIGRATION_1_2)
      .allowMainThreadQueries()
      .build()
    try {
      val dao = migrated.sessions()
      val s1 = dao.getById(1L)
      val s2 = dao.getById(2L)
      assertNotNull(s1)
      assertNotNull(s2)
      // UUID v4 format: 8-4-4-4-12 lowercase hex, distinct across rows.
      val uuidPattern = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
      assertTrue("syncId 1 was ${s1!!.syncId}", uuidPattern.matches(s1.syncId))
      assertTrue("syncId 2 was ${s2!!.syncId}", uuidPattern.matches(s2.syncId))
      assertNotEquals(s1.syncId, s2.syncId)
      // updatedAt backfilled from COALESCE(endedAt, startedAt).
      assertEquals(2000L, s1.updatedAt)
      assertEquals(3000L, s2.updatedAt)
      assertNull(s1.notes)
      assertNull(s1.deletedAt)

      // 3. Soft-delete filters out deleted rows from observeFinished, getById, observe, and unfinished.
      dao.softDelete(1L, deletedAt = 9000L)
      assertNull(dao.getById(1L))
      assertNull(dao.observe(1L).first())
      assertTrue(dao.observeFinished().first().isEmpty())
    } finally {
      migrated.close()
      context.deleteDatabase(dbName)
    }
  }
}
