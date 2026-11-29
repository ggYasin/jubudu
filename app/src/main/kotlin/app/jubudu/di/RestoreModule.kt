package app.jubudu.di

import app.jubudu.data.backup.restore.RestoreScheduleSink
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.RestoreDao
import app.jubudu.work.MessageScheduler
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Wiring of the backup restore (kept apart from [DataModule]). */
@Module
@InstallIn(SingletonComponent::class)
object RestoreModule {
    @Provides
    fun provideRestoreDao(database: JubuduDatabase): RestoreDao = database.restoreDao()

    @Provides
    fun provideRestoreScheduleSink(scheduler: MessageScheduler): RestoreScheduleSink =
        RestoreScheduleSink { destination, body, subscriptionId, scheduledAtMs ->
            scheduler.schedule(destination, body, subscriptionId, scheduledAtMs)
        }
}
