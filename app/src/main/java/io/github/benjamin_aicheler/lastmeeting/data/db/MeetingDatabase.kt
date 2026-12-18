// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [MeetingEntity::class],
    version = 5,
    exportSchema = true
)
abstract class MeetingDatabase : RoomDatabase() {

    abstract fun meetingDao(): MeetingDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE meetings ADD COLUMN transcriptGeneration INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE meetings ADD COLUMN protocolGeneration INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE meetings ADD COLUMN isDamaged INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE meetings ADD COLUMN transcriptError TEXT")
                db.execSQL("ALTER TABLE meetings ADD COLUMN protocolError TEXT")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // SQLite does not support ALTER COLUMN DROP NOT NULL, so rebuild the table to make
                // audioFilePath nullable while preserving every existing column and row.
                db.execSQL(
                    """
                    CREATE TABLE meetings_new (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        title TEXT NOT NULL,
                        startTime INTEGER NOT NULL,
                        endTime INTEGER NOT NULL,
                        audioFilePath TEXT,
                        transcript TEXT,
                        protocol TEXT,
                        createdAt INTEGER NOT NULL,
                        transcriptGeneration INTEGER NOT NULL DEFAULT 0,
                        protocolGeneration INTEGER NOT NULL DEFAULT 0,
                        isDamaged INTEGER NOT NULL DEFAULT 0,
                        transcriptError TEXT,
                        protocolError TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO meetings_new (
                        id, title, startTime, endTime, audioFilePath, transcript, protocol,
                        createdAt, transcriptGeneration, protocolGeneration, isDamaged,
                        transcriptError, protocolError
                    )
                    SELECT
                        id, title, startTime, endTime, audioFilePath, transcript, protocol,
                        createdAt, transcriptGeneration, protocolGeneration, isDamaged,
                        transcriptError, protocolError
                    FROM meetings
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE meetings")
                db.execSQL("ALTER TABLE meetings_new RENAME TO meetings")
            }
        }

        @Volatile
        private var INSTANCE: MeetingDatabase? = null

        fun getDatabase(context: Context): MeetingDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    MeetingDatabase::class.java,
                    "last_meeting_db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5).build()
                INSTANCE = instance
                instance
            }
        }
    }
}
