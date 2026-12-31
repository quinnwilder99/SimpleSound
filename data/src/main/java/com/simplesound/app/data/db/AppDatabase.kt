package com.simplesound.app.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The on-device SQLite database holding everything the user would be upset to lose
 * on an app update: their playlists and playlist ordering, hearted tracks, and
 * per-track play stats (which drive "Recently played" / "Most played"). The file
 * (`simplesound.db`) lives in the app's private data dir and is untouched by
 * `adb install -r`, so a normal feature update keeps all of it.
 *
 * The ONE thing that breaks that guarantee is changing the schema — adding a
 * column, a table, an index, changing a type — without giving Room a [Migration].
 * When that happens Room throws `IllegalStateException` on first launch after the
 * update and the app won't start. (It does NOT silently wipe data — there is
 * deliberately no `fallbackToDestructiveMigration()` anywhere; see [DatabaseModule].)
 *
 * ### Checklist for ANY change to an @Entity in this package
 * 1. Bump [version] by one.
 * 2. Build once (`./gradlew :data:kspDebugKotlin`) so a new `data/schemas/<n>.json`
 *    is generated, and commit it.
 * 3. Add a `Migration(n-1, n)` to [MIGRATIONS] with the exact `ALTER TABLE` /
 *    `CREATE TABLE` / `CREATE INDEX` SQL. A purely-additive change to one entity
 *    can instead use `@Database(autoMigrations = [AutoMigration(from = n-1, to = n)])`.
 * 4. Run `./gradlew :data:connectedAndroidTest` — `AppDatabaseMigrationTest`
 *    replays every migration against the real historical schemas and fails if the
 *    result doesn't match what Room expects.
 * 5. Only then deploy. See DEPLOY.md.
 */
@Database(
    entities = [
        TrackEntity::class,
        PlaylistEntity::class,
        PlaylistTrackCrossRef::class,
        FavoriteTrackEntity::class,
        PlayStatsEntity::class,
        CustomOrderEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao

    abstract fun playlistDao(): PlaylistDao

    abstract fun playlistTrackDao(): PlaylistTrackDao

    abstract fun favoriteDao(): FavoriteDao

    abstract fun playStatsDao(): PlayStatsDao

    abstract fun customOrderDao(): CustomOrderDao

    companion object {
        const val NAME = "simplesound.db"

        /**
         * v1 -> v2: `tracks` gains `path` (stable identity across MediaStore id
         * changes) and `missingSinceSec` (soft-delete for tracks that vanish from
         * MediaStore, instead of immediately dropping their favorites/playlists/stats).
         * Existing rows are all present tracks, so the defaults ('' / 0) are correct;
         * `path` is filled in by the next library scan.
         */
        val MIGRATION_1_2 =
            object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `tracks` ADD COLUMN `path` TEXT NOT NULL DEFAULT ''")
                    db.execSQL("ALTER TABLE `tracks` ADD COLUMN `missingSinceSec` INTEGER NOT NULL DEFAULT 0")
                }
            }

        /**
         * v2 -> v3: `playlists` gains `createdAt` for the Playlists tab's "Date added"
         * sort. Nothing before this version could drag-reorder playlists, so every
         * existing `position` is still the order the playlists were created in;
         * `position + 1` is stored as their creation stamp. Those small numbers keep
         * that order and sort as older than any real epoch-millis stamp a new
         * playlist gets.
         */
        val MIGRATION_2_3 =
            object : Migration(2, 3) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `playlists` ADD COLUMN `createdAt` INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("UPDATE `playlists` SET `createdAt` = `position` + 1")
                }
            }

        /**
         * v3 -> v4: `tracks` gains `mediaTitle`, MediaStore's title for a track that is
         * shown under its new file name after a rename. No existing row is, so '' is right.
         */
        val MIGRATION_3_4 =
            object : Migration(3, 4) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `tracks` ADD COLUMN `mediaTitle` TEXT NOT NULL DEFAULT ''")
                }
            }

        /**
         * Every schema migration, in order. Wired into the builder in [DatabaseModule].
         * Add to it per the checklist in this file's KDoc. Never remove or reorder an
         * entry once shipped.
         */
        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
    }
}
