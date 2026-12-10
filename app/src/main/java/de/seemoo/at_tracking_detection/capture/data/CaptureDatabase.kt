package de.seemoo.at_tracking_detection.capture.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Separate database for capture mode.
 *
 * Kept apart from the main `AppDatabase` on purpose:
 * - capture data is never part of the statistics donation or the tracker export,
 * - it can grow large and be wiped without touching the user's tracker history,
 * - its size can be measured on its own (see [CaptureRepository.usedBytes]).
 */
@Database(
    entities = [CaptureSession::class, CaptureSample::class, CaptureLocation::class, CaptureFinding::class],
    version = 2,
    exportSchema = true,
    autoMigrations = [
        // 2: CaptureSession.uploadedAt
        AutoMigration(from = 1, to = 2),
    ],
)
abstract class CaptureDatabase : RoomDatabase() {

    abstract fun captureDao(): CaptureDao

    companion object {
        const val NAME = "capture_db"

        fun build(context: Context): CaptureDatabase =
            Room.databaseBuilder(context, CaptureDatabase::class.java, NAME)
                .addCallback(object : Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        db.execSQL("PRAGMA foreign_keys=ON")
                    }
                })
                .build()
    }
}
