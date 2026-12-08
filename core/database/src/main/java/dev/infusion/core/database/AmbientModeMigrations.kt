package dev.infusion.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.infusion.core.domain.home.HomePresentationDefaults
import dev.infusion.core.domain.home.SpotlightAmbientInterval

object AmbientModeMigrations {

    const val DEFAULT_AMBIENT_MINUTES: Int = HomePresentationDefaults.SPOTLIGHT_AMBIENT_MINUTES

    val MIGRATION_26_27 = object : Migration(26, 27) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE `home_presentation_preferences` " +
                    "ADD COLUMN `spotlight_ambient_minutes` INTEGER NOT NULL DEFAULT " +
                    "$DEFAULT_AMBIENT_MINUTES",
            )
        }
    }
}
