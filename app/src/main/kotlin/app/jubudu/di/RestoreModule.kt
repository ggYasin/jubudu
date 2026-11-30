package app.jubudu.di

import androidx.room.withTransaction
import app.jubudu.data.backup.restore.RestoreEngine
import app.jubudu.data.backup.restore.RestoreLauncher
import app.jubudu.data.backup.restore.RestoreRunner
import app.jubudu.data.backup.restore.RestoreScheduleSink
import app.jubudu.data.backup.restore.RestoredDraftCleaner
import app.jubudu.data.backup.restore.XmlBackupRestorer
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.RestoreDao
import app.jubudu.data.repository.SenderNormalizer
import app.jubudu.work.MessageScheduler
import app.jubudu.work.WorkManagerRestoreLauncher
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
    fun provideRestoreEngine(restorer: XmlBackupRestorer): RestoreEngine = restorer

    @Provides
    fun provideRestoreRunner(restorer: XmlBackupRestorer): RestoreRunner = restorer

    @Provides
    fun provideRestoreLauncher(impl: WorkManagerRestoreLauncher): RestoreLauncher = impl

    @Provides
    fun provideRestoredDraftCleaner(database: JubuduDatabase): RestoredDraftCleaner =
        RestoredDraftCleaner { recipient, body ->
            // Compare and delete in one transaction: a draft the user changed stays.
            database.withTransaction {
                val thread = database.messageDao().threadIdFor(SenderNormalizer.normalize(recipient))
                val draft = thread?.let { database.draftDao().forThread(it) }
                when {
                    thread == null || draft == null -> {
                        true
                    }

                    draft.text == body -> {
                        database.draftDao().delete(thread)
                        true
                    }

                    else -> {
                        false
                    }
                }
            }
        }

    @Provides
    fun provideRestoreScheduleSink(scheduler: MessageScheduler): RestoreScheduleSink =
        RestoreScheduleSink { destination, body, subscriptionId, scheduledAtMs ->
            scheduler.schedule(destination, body, subscriptionId, scheduledAtMs)
        }
}
