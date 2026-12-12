package dev.infusion.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object LastPlayedMigrations {

    val MIGRATION_27_28 = object : Migration(27, 28) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `last_played_sources` (
                    `profile_id` TEXT NOT NULL,
                    `unit_key` TEXT NOT NULL,
                    `canonical_title_id` TEXT NOT NULL,
                    `source_id` TEXT NOT NULL,
                    `native_item_id` TEXT NOT NULL,
                    `family_id` TEXT NOT NULL,
                    `candidate_id` TEXT,
                    `provider_name` TEXT NOT NULL,
                    `original_label` TEXT NOT NULL,
                    `provider_description` TEXT,
                    `resolution` TEXT,
                    `size_bytes` INTEGER,
                    `committed_at_ms` INTEGER NOT NULL,
                    `commit_order` INTEGER NOT NULL,
                    PRIMARY KEY(`profile_id`, `unit_key`),
                    FOREIGN KEY(`profile_id`) REFERENCES `profiles`(`profile_id`)
                        ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`source_id`) REFERENCES `sources`(`source_id`)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_last_played_sources_source_id` " +
                    "ON `last_played_sources` (`source_id`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_last_played_sources_canonical_title_id` " +
                    "ON `last_played_sources` (`canonical_title_id`)",
            )
        }
    }

    val MIGRATION_28_29 = object : Migration(28, 29) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `last_played_sources` ADD COLUMN `entry_evidence` TEXT")
        }
    }
}
