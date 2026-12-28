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
 * Phase 4: v4 → v5 migration test. Phase 5 extends it with v5 → v6.
 *
 * Verifies the upgrade path that real devices take (the Pixel Fold carries a
 * live database): the trash columns get added with the right defaults and
 * existing rows are untouched; v6 adds the host/prompt preset tables plus the
 * per-session persona column. Search needs no schema change — it runs as a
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

    @Test
    fun migrate5to6_addsPresetTablesAndPersonaColumn() {
        // Room creates the full v5 schema from the exported 5.json asset;
        // isTrashed is NOT NULL with no default, so seed it explicitly.
        helper.createDatabase(DATABASE_NAME + "_56", 5).use { db ->
            db.execSQL(
                "INSERT INTO chat_sessions (id, title, modelName, createdAt, updatedAt, screenshotPath, isTrashed) " +
                        "VALUES ('s1', 'Café trip', 'test-model', 1000, 2000, NULL, 0)"
            )
        }

        val db = helper.runMigrationsAndValidate(
            DATABASE_NAME + "_56", 6, true, AppDatabase.MIGRATION_5_6
        )

        // Pre-existing sessions get a NULL persona id → legacy per-model path.
        db.query("SELECT systemPromptPresetId, title FROM chat_sessions WHERE id = 's1'").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals(true, cursor.isNull(0))
            assertEquals("Café trip", cursor.getString(1))
        }

        // Both preset tables are live and usable after the migration.
        db.execSQL(
            "INSERT INTO prompt_presets (id, name, instructions, isBuiltIn) " +
                    "VALUES ('p1', 'Concise', 'Be brief.', 1)"
        )
        db.query("SELECT name, isBuiltIn FROM prompt_presets WHERE id = 'p1'").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals("Concise", cursor.getString(0))
            assertEquals(1, cursor.getInt(1))
        }
        db.execSQL(
            "INSERT INTO host_presets (id, name, host, port, keyRef, createdAt) " +
                    "VALUES ('h1', 'Home', '10.0.0.5', 8000, NULL, 5)"
        )
        db.query("SELECT host, port, keyRef FROM host_presets WHERE id = 'h1'").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals("10.0.0.5", cursor.getString(0))
            assertEquals(8000, cursor.getInt(1))
            assertEquals(true, cursor.isNull(2)) // keyRef starts NULL (no key stored)
        }
    }

    @Test
    fun migrate7to8_addsTokenUsageColumns() {
        helper.createDatabase(DATABASE_NAME + "_78", 7).use { db ->
            db.execSQL(
                "INSERT INTO chat_sessions (id, title, modelName, createdAt, updatedAt, screenshotPath, isTrashed, systemPromptPresetId) " +
                        "VALUES ('s1', 'Token chat', 'test-model', 1000, 2000, NULL, 0, NULL)"
            )
            db.execSQL(
                "INSERT INTO chat_messages (id, sessionId, role, content, attachmentPathsJson, timestamp, status) " +
                        "VALUES ('m1', 's1', 'assistant', 'Hello!', '[]', 1500, 'SENT')"
            )
        }

        val db = helper.runMigrationsAndValidate(
            DATABASE_NAME + "_78", 8, true, AppDatabase.MIGRATION_7_8
        )

        // Pre-existing rows keep their data; new usage columns start NULL.
        db.query("SELECT content, promptTokens, completionTokens FROM chat_messages WHERE id = 'm1'").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals("Hello!", cursor.getString(0))
            assertEquals(true, cursor.isNull(1))
            assertEquals(true, cursor.isNull(2))
        }
    }

    private companion object {
        const val DATABASE_NAME = "migration-test-4-5"
    }
}