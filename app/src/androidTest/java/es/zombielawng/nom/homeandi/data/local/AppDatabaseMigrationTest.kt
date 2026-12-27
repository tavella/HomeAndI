package es.zombielawng.nom.homeandi.data.local

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 4: v4 → v5 migration test.
 *
 * Verifies the upgrade path that real devices take (the Pixel Fold carries a
 * live v4 database): the trash columns get added with the right defaults and
 * existing rows are untouched. Search needs no schema change — it runs as a
 * Kotlin-side scan (see the AppDatabase companion note).
 *
 * Schema JSONs live in app/schemas and are wired as androidTest assets in
 * build.gradle.kts (sourceSets.androidTest.assets.srcDirs).
 */
@RunWith(AndroidJUnit4::class)
class AppDatabaseMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    @Test
    fun migrate4to5_addsTrashColumnsWithSaneDefaults() {
        helper.createDatabase(DATABASE_NAME, 4).use { db ->
            db.execSQL(
                "INSERT INTO chat_sessions (id, title, modelName, createdAt, updatedAt, screenshotPath) " +
                        "VALUES ('s1', 'Café trip', 'test-model', 1000, 2000, NULL)"
            )
            db.execSQL(
                "INSERT INTO chat_messages (id, sessionId, role, content, attachmentPathsJson, timestamp, status) " +
                        "VALUES ('m1', 's1', 'user', 'Le café était délicat', '[]', 1500, 'SENT')"
            )
        }

        val db = helper.runMigrationsAndValidate(
            DATABASE_NAME, 5, true, AppDatabase.MIGRATION_4_5
        )

        // Pre-existing session becomes an active (non-trashed) row.
        db.query("SELECT isTrashed, trashedAt, title FROM chat_sessions WHERE id = 's1'").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0)) // isTrashed defaults to false
            assertEquals(true, cursor.isNull(1)) // trashedAt starts NULL
            assertEquals("Café trip", cursor.getString(2)) // data untouched
        }

        // Messages survive the migration untouched.
        db.query("SELECT content FROM chat_messages WHERE id = 'm1'").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals("Le café était délicat", cursor.getString(0))
        }
    }

    @Test
    fun migrate4to5_purgeQueryHandlesNullTrashedAt() {
        helper.createDatabase(DATABASE_NAME + "_purge", 4).use { db ->
            db.execSQL(
                "INSERT INTO chat_sessions (id, title, modelName, createdAt, updatedAt, screenshotPath) " +
                        "VALUES ('old', 'Old chat', 'm', 1, 2, NULL)"
            )
        }
        val db = helper.runMigrationsAndValidate(
            DATABASE_NAME + "_purge", 5, true, AppDatabase.MIGRATION_4_5
        )

        // Trashed-but-NULL-trashedAt row older than the fallback cutoff is purged.
        db.execSQL(
            "UPDATE chat_sessions SET isTrashed = 1, trashedAt = NULL WHERE id = 'old'"
        )
        db.execSQL(
            "UPDATE chat_sessions SET updatedAt = 1 WHERE id = 'old'"
        )
        val purged = db.compileStatement(
            "DELETE FROM chat_sessions WHERE isTrashed = 1 AND " +
                    "(trashedAt IS NOT NULL AND trashedAt < ? OR trashedAt IS NULL AND updatedAt < ?)"
        )
        purged.bindLong(1, System.currentTimeMillis())
        purged.bindLong(2, System.currentTimeMillis())
        assertEquals(1, purged.executeUpdateDelete())
    }

    private companion object {
        const val DATABASE_NAME = "migration-test-4-5"
    }
}