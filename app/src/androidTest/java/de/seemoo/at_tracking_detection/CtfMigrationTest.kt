package de.seemoo.at_tracking_detection

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.seemoo.at_tracking_detection.database.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CtfMigrationTest {
    @get:Rule val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java,
        emptyList(), FrameworkSQLiteOpenHelperFactory())

    @Test fun version26PreservesScanIdentityAndPersistsRecordingMarkerAcrossReopen() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "ctf-scan-migration-test"
        helper.createDatabase(name, 26).use {
            it.execSQL("INSERT INTO scan (scanId,isManual,scanMode,startDate,endDate,duration,noDevicesFound) " +
                "VALUES (42,1,2,'2026-11-20T12:00:00','2026-11-20T12:01:00',60,0)")
        }
        fun open() = Room.databaseBuilder(context, AppDatabase::class.java, name).build()
        var database = open()
        try {
            val scan = requireNotNull(database.scanDao().scanWithId(42))
            assertEquals(42, scan.scanId)
            assertEquals(60, scan.duration)
            assertTrue(scan.isManual)
            assertFalse(scan.phantomRecorded)
            scan.phantomRecorded = true
            database.scanDao().update(scan)
            database.close()
            database = open()
            assertTrue(requireNotNull(database.scanDao().scanWithId(42)).phantomRecorded)
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }
}
