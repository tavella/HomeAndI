package es.zombielawng.nom.homeandi.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ChatSessionEntity::class,
        ChatMessageEntity::class,
        HostPresetEntity::class,
        PromptPresetEntity::class,
        McpServerEntity::class
    ],
    version = 8,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun chatSessionDao(): ChatSessionDao
    abstract fun chatMessageDao(): ChatMessageDao
    abstract fun hostPresetDao(): HostPresetDao
    abstract fun promptPresetDao(): PromptPresetDao
    abstract fun mcpServerDao(): McpServerDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        /**
         * Phase 4.1 note — why there is NO FTS table:
         *
         * The parity plan suggested `@Fts4` for conversation search, and the
         * first implementation attempt used a standalone FTS5 mirror with
         * `unicode61 remove_diacritics 2`. Both were abandoned after
         * verification:
         *
         *  - The framework SQLite on supported devices (verified on the
         *    target Pixel, SQLiteLog: "no such module: fts5") does not
         *    bundle FTS5 — only FTS4;
         *  - FTS4 has no `remove_diacritics` tokenizer option, so
         *    diacritic-insensitive matching would need a Kotlin-maintained
         *    folded mirror column;
         *  - Most decisively, the iOS reference implementation
         *    (`ConversationSearchService.swift`) does not use FTS either: it
         *    scans message contents in memory with
         *    `range(of: token, [.caseInsensitive, .diacriticInsensitive])` —
         *    substring semantics that no FTS tokenizer (token-based matching)
         *    can reproduce anyway.
         *
         * Search therefore runs as a Kotlin-side normalized scan
         * ([es.zombielawng.nom.homeandi.util.SearchTextUtils] + repository),
         * which is a 1:1 behavioral port of iOS and comfortably fast at
         * personal-chat scale.
         */

        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_sessions ADD COLUMN screenshotPath TEXT")
            }
        }

        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN groundingMetadataJson TEXT")
            }
        }

        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN toolCallId TEXT")
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN toolCallsJson TEXT")
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN name TEXT")
            }
        }

        /**
         * Phase 4.4: soft-delete trash columns (iOS Conversation.isTrashed /
         * trashedAt parity). Search needs no schema change — see the
         * companion note above.
         */
        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_sessions ADD COLUMN isTrashed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE chat_sessions ADD COLUMN trashedAt INTEGER")
            }
        }

        /**
         * Phase 5: host presets, prompt presets and the per-session persona
         * column (iOS HostPreset / SystemPromptPreset parity). Built-in
         * prompt presets are NOT seeded here — [PresetsRepository.seedBuiltinsIfEmpty]
         * does it at app init so the fixed built-in UUIDs stay in code.
         */
        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS host_presets (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "name TEXT NOT NULL, " +
                        "host TEXT NOT NULL, " +
                        "port INTEGER NOT NULL DEFAULT 8000, " +
                        "keyRef TEXT, " +
                        "createdAt INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS prompt_presets (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "name TEXT NOT NULL, " +
                        "instructions TEXT NOT NULL, " +
                        "isBuiltIn INTEGER NOT NULL DEFAULT 0)"
                )
                db.execSQL("ALTER TABLE chat_sessions ADD COLUMN systemPromptPresetId TEXT")
            }
        }

        /**
         * Phase 8: MCP tool servers (iOS MCPServerConfig parity).
         * Array-on-server-row decision — tools are discovered at runtime and
         * only the per-server disabled set is persisted, so there is no
         * mcp_tools table. Bearer tokens live in the Keystore-backed
         * SecretStore under `mcp.<id>`; bearerKeyRef records the account.
         */
        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS mcp_servers (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "name TEXT NOT NULL, " +
                        "url TEXT NOT NULL, " +
                        "bearerKeyRef TEXT, " +
                        "allowSelfSigned INTEGER NOT NULL DEFAULT 0, " +
                        "enabled INTEGER NOT NULL DEFAULT 1, " +
                        "disabledToolNamesJson TEXT NOT NULL DEFAULT '[]', " +
                        "createdAt INTEGER NOT NULL)"
                )
            }
        }

        /**
         * Token tracking: server-reported usage columns (iOS `tokenCount`
         * parity). NULL for pre-migration rows and servers that omit usage.
         */
        val MIGRATION_7_8 = object : androidx.room.migration.Migration(7, 8) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN promptTokens INTEGER")
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN completionTokens INTEGER")
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "lm_studio_database"
                )
                    .addMigrations(
                        MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4,
                        MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8
                    )
                    // No destructive fallback: every version 1→8 has an explicit
                    // migration, so a missing migration fails loudly instead of
                    // silently wiping chats.
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}