package de.seemoo.at_tracking_detection.hilt

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.seemoo.at_tracking_detection.capture.CapturePolicy
import de.seemoo.at_tracking_detection.capture.data.CaptureDatabase
import de.seemoo.at_tracking_detection.capture.data.CaptureRepository
import de.seemoo.at_tracking_detection.capture.upload.CaptureUploadConfig
import de.seemoo.at_tracking_detection.capture.processing.ProcessingParams
import javax.inject.Singleton

/** Dependencies of capture mode. Kept separate from [DatabaseModule] because it is its own database. */
@Module
@InstallIn(SingletonComponent::class)
object CaptureModule {

    @Provides
    @Singleton
    fun provideCaptureDatabase(@ApplicationContext context: Context): CaptureDatabase =
        CaptureDatabase.build(context)

    @Provides
    @Singleton
    fun provideCaptureRepository(database: CaptureDatabase): CaptureRepository =
        CaptureRepository(database, uploadActive = { CaptureUploadConfig.isActive })

    @Provides
    fun provideCapturePolicy(): CapturePolicy = CapturePolicy()

    @Provides
    fun provideProcessingParams(): ProcessingParams = ProcessingParams()
}
