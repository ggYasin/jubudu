package app.jubudu.work

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import app.jubudu.data.backup.BackupFileNames
import app.jubudu.data.backup.BackupManager
import app.jubudu.data.backup.RoomUserRuleStore
import app.jubudu.data.backup.SettingsBackupManager
import app.jubudu.data.backup.XmlBackupExporter
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.prefs.SettingsRepositoryImpl
import app.jubudu.data.rules.RuleImporter
import app.jubudu.domain.model.BackupKeep
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.OtpAutoDeletePolicy
import app.jubudu.mms.AttachmentStore
import app.jubudu.testing.MemoryBackupDocumentStore
import app.jubudu.ui.common.BackupFrequency
import app.jubudu.ui.common.UiPrefs
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class BackupWorkerTest {
    private lateinit var context: Context
    private lateinit var db: JubuduDatabase
    private lateinit var uiPrefs: UiPrefs
    private lateinit var settings: SettingsRepositoryImpl
    private lateinit var settingsDataStore: DataStore<Preferences>
    private lateinit var fakeStore: MemoryBackupDocumentStore

    private val storeFactory =
        object : BackupDocumentStore.Factory {
            override fun create(treeUri: Uri): BackupDocumentStore = fakeStore
        }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        db =
            Room
                .inMemoryDatabaseBuilder(context, JubuduDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        uiPrefs =
            UiPrefs(
                PreferenceDataStoreFactory.create {
                    File.createTempFile("ui_settings", ".preferences_pb")
                },
            )
        settingsDataStore =
            PreferenceDataStoreFactory.create {
                File.createTempFile("settings", ".preferences_pb")
            }
        settings = SettingsRepositoryImpl(settingsDataStore)
        fakeStore = MemoryBackupDocumentStore()
        runBlocking {
            uiPrefs.setBackupDirectoryUri("content://com.android.externalstorage.documents/tree/primary%3ABackups")
            uiPrefs.setBackupDirectoryError(false)
            uiPrefs.setLastAutoBackupMs(0L)
        }
    }

    @After
    fun tearDown() {
        // No worker may be left RUNNING when the test ends - an abandoned
        // worker future is finalized exceptionally by the GC long after this
        // WorkManager's database is closed and fails an unrelated later
        // runTest - see AutoResortSchedulerTest.tearDown.
        WorkManager
            .getInstance(context)
            .cancelAllWork()
            .result
            .get()
        db.close()
    }

    private fun buildWorker(manual: Boolean = false): BackupWorker {
        val json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
        val exporter = XmlBackupExporter(db, AttachmentStore(context))
        val settingsManager =
            SettingsBackupManager(settingsDataStore, json, "test", RoomUserRuleStore(db), RuleImporter(json))
        return TestListenableWorkerBuilder<BackupWorker>(context)
            .setInputData(Data.Builder().putBoolean(BackupWorker.INPUT_MANUAL, manual).build())
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters,
                    ): ListenableWorker =
                        BackupWorker(
                            appContext,
                            workerParameters,
                            exporter,
                            BackupManager(db, json),
                            settingsManager,
                            uiPrefs,
                            settings,
                            storeFactory,
                        )
                },
            ).build()
    }

    private fun otpMessage(
        id: Long,
        timestamp: Long,
        body: String,
    ) = MessageEntity(
        id = id,
        threadId = 1L,
        sender = "AX-OTP",
        normalizedSender = "OTP",
        body = body,
        timestamp = timestamp,
        category = Category.OTP,
    )

    private fun soleDocument(prefix: String): String {
        val names = fakeStore.documents.keys.filter { BackupFileNames.matches(prefix, it) }
        assertThat(names).hasSize(1)
        return fakeStore.documents.getValue(names.single()).toString(Charsets.UTF_8.name())
    }

    private fun xmlBackups() = fakeStore.documents.keys.filter { BackupFileNames.xmlBaseOf(it) != null }

    private fun soleXml(): String {
        assertThat(xmlBackups()).hasSize(1)
        return fakeStore.text(xmlBackups().single())
    }

    @Test
    fun `scheduled run writes the XML backup, its extras and the settings backup into the chosen directory`() =
        runBlocking {
            uiPrefs.setBackupFrequency(BackupFrequency.DAILY)
            db.messageDao().insertAll(listOf(otpMessage(1, System.currentTimeMillis(), "invented hello")))

            val result = buildWorker().doWork()

            assertThat(result).isEqualTo(ListenableWorker.Result.success())
            // XML + extras + the transitional old-format JSON + the settings JSON.
            assertThat(fakeStore.documents).hasSize(4)
            assertThat(soleXml()).contains("<smses")
            assertThat(fakeStore.documents.keys.count { it.endsWith(".jubudu-extras.jsonl") }).isEqualTo(1)
            // Transitional: Restore in the app still reads this file, and it carries what the XML cannot.
            val legacy = soleDocument(BackupFileNames.AUTO_MESSAGES_PREFIX)
            assertThat(legacy).contains("\"accounts\"")
            assertThat(legacy).contains("\"reminders\"")
            assertThat(legacy).contains("invented hello")
            val settingsDocument = soleDocument(BackupFileNames.AUTO_SETTINGS_PREFIX)
            assertThat(settingsDocument).contains("\"settings\"")
            // The automatic settings backup carries the user's rules too, so
            // a scheduled backup restores the same setup a manual one does.
            assertThat(settingsDocument).contains("\"rules\"")
        }

    @Test
    fun `prunes message backups to the chosen count and settings backups to three`() =
        runBlocking {
            uiPrefs.setBackupFrequency(BackupFrequency.DAILY)
            settings.setBackupKeep(BackupKeep.KEEP_2)
            // Pre-existing older backups, oldest first; unrelated files survive.
            for (stamp in listOf("202601010101", "202602020202", "202603030303")) {
                fakeStore.documents["jubudu-backup-settings-$stamp.json"] = ByteArrayOutputStream()
                fakeStore.documents["jubudu-sms-${stamp}00.xml"] = ByteArrayOutputStream()
                fakeStore.documents["jubudu-sms-${stamp}00.jubudu-extras.jsonl"] = ByteArrayOutputStream()
                fakeStore.documents["jubudu-backup-messages-$stamp.json"] = ByteArrayOutputStream()
            }
            fakeStore.documents["unrelated.json"] = ByteArrayOutputStream()

            assertThat(buildWorker().doWork()).isEqualTo(ListenableWorker.Result.success())

            val settings =
                fakeStore.documents.keys
                    .filter { BackupFileNames.matches(BackupFileNames.AUTO_SETTINGS_PREFIX, it) }
            assertThat(xmlBackups()).hasSize(2)
            assertThat(settings).hasSize(BackupWorker.KEEP_PER_KIND)
            assertThat(fakeStore.documents.keys).doesNotContain("jubudu-sms-20260101010100.xml")
            assertThat(fakeStore.documents.keys).doesNotContain("jubudu-sms-20260101010100.jubudu-extras.jsonl")
            assertThat(fakeStore.documents.keys).doesNotContain("jubudu-backup-settings-202601010101.json")
            assertThat(fakeStore.documents.keys).contains("unrelated.json")
            // The old-format JSON belongs to the set: pruned to the same count (the new one + one older).
            assertThat(fakeStore.documents.keys.count { BackupFileNames.matches(BackupFileNames.AUTO_MESSAGES_PREFIX, it) }).isEqualTo(2)
            assertThat(fakeStore.documents.keys).doesNotContain("jubudu-backup-messages-202601010101.json")
        }

    @Test
    fun `timestamped name format and prefix matching are exact`() {
        val name = BackupFileNames.manualSettings(0L)
        assertThat(name).startsWith("jubudu-settings-")
        assertThat(name).endsWith(".json")
        assertThat(BackupFileNames.matches("jubudu-settings", name)).isTrue()
        // A manual messages backup never matches the auto-messages prefix and
        // vice versa: the remainder must be exactly the 12-digit stamp.
        assertThat(
            BackupFileNames.matches("jubudu-backup", "jubudu-backup-messages-202608091011.json"),
        ).isFalse()
        assertThat(
            BackupFileNames.matches("jubudu-backup-messages", "jubudu-backup-202608091011.json"),
        ).isFalse()
        assertThat(BackupFileNames.matches("jubudu-backup", "jubudu-backup-2026.json")).isFalse()
    }

    @Test
    fun `no directory chosen fails the run and raises the settings warning flag`() =
        runBlocking {
            uiPrefs.setBackupFrequency(BackupFrequency.DAILY)
            uiPrefs.setBackupDirectoryUri(null)

            val result = buildWorker().doWork()

            assertThat(result).isEqualTo(ListenableWorker.Result.failure())
            assertThat(uiPrefs.backupDirectoryError.first()).isTrue()
            assertThat(fakeStore.documents).isEmpty()
        }

    @Test
    fun `directory gone at run time fails gracefully and raises the settings warning flag`() =
        runBlocking {
            uiPrefs.setBackupFrequency(BackupFrequency.DAILY)
            fakeStore.available = false

            val result = buildWorker().doWork()

            assertThat(result).isEqualTo(ListenableWorker.Result.failure())
            assertThat(uiPrefs.backupDirectoryError.first()).isTrue()
        }

    @Test
    fun `successful run clears a previously raised warning flag`() =
        runBlocking {
            uiPrefs.setBackupFrequency(BackupFrequency.DAILY)
            uiPrefs.setBackupDirectoryError(true)

            buildWorker().doWork()

            assertThat(uiPrefs.backupDirectoryError.first()).isFalse()
        }

    @Test
    fun `OFF frequency exports nothing`() =
        runBlocking {
            uiPrefs.setBackupFrequency(BackupFrequency.OFF)

            val result = buildWorker().doWork()

            assertThat(result).isEqualTo(ListenableWorker.Result.success())
            assertThat(fakeStore.documents).isEmpty()
        }

    @Test
    fun `WEEKLY skips the export while the last successful run is fresh`() =
        runBlocking {
            uiPrefs.setBackupFrequency(BackupFrequency.WEEKLY)
            uiPrefs.setLastAutoBackupMs(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1))

            val result = buildWorker().doWork()

            assertThat(result).isEqualTo(ListenableWorker.Result.success())
            assertThat(fakeStore.documents).isEmpty()

            // A stale last run exports again.
            uiPrefs.setLastAutoBackupMs(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(8))
            buildWorker().doWork()
            assertThat(fakeStore.documents).isNotEmpty()
        }

    @Test
    fun `a manual run backs up even with the frequency off and writes no settings backup`() =
        runBlocking {
            uiPrefs.setBackupFrequency(BackupFrequency.OFF)
            db.messageDao().insertAll(listOf(otpMessage(1, System.currentTimeMillis(), "invented hello")))

            val result = buildWorker(manual = true).doWork()

            assertThat(result).isEqualTo(ListenableWorker.Result.success())
            assertThat(xmlBackups()).hasSize(1)
            // The settings backup is scheduled-only; the old-format JSON is written by every run.
            assertThat(fakeStore.documents.keys.none { BackupFileNames.matches(BackupFileNames.AUTO_SETTINGS_PREFIX, it) }).isTrue()
            assertThat(fakeStore.documents.keys.count { BackupFileNames.matches(BackupFileNames.AUTO_MESSAGES_PREFIX, it) }).isEqualTo(1)
            val status = uiPrefs.lastBackupStatus.first()!!
            assertThat(status.error).isNull()
            assertThat(status.verified).isTrue()
            assertThat(status.messages).isEqualTo(1)
            assertThat(status.sizeBytes).isGreaterThan(0L)
            assertThat(status.legacyJsonWritten).isTrue()
            assertThat(status.lastSuccessAtMs).isEqualTo(status.atMs)
            // A manual run does not count as the scheduled one (WEEKLY throttle).
            assertThat(uiPrefs.lastAutoBackupMs.first()).isEqualTo(0L)
        }

    @Test
    fun `the backup settings drive what is written`() =
        runBlocking {
            uiPrefs.setBackupFrequency(BackupFrequency.DAILY)
            settings.setBackupIncludeBin(false)
            val now = System.currentTimeMillis()
            db.messageDao().insertAll(
                listOf(
                    otpMessage(1, now, "KEPT-TEXT"),
                    otpMessage(2, now, "BINNED-TEXT").copy(deletedAt = now),
                ),
            )

            buildWorker().doWork()

            val text = soleXml()
            assertThat(text).contains("KEPT-TEXT")
            assertThat(text).doesNotContain("BINNED-TEXT")
        }

    @Test
    fun `a failed verification fails a manual run, records the reason and leaves nothing`() =
        runBlocking {
            db.messageDao().insertAll(listOf(otpMessage(1, System.currentTimeMillis(), "invented hello")))
            fakeStore.readTransform = { name, bytes -> if (name.endsWith(".xml.tmp")) bytes.copyOf(bytes.size - 50) else bytes }

            val result = buildWorker(manual = true).doWork()

            assertThat(result).isEqualTo(ListenableWorker.Result.failure())
            assertThat(fakeStore.documents).isEmpty()
            val status = uiPrefs.lastBackupStatus.first()!!
            assertThat(status.error).isEqualTo("VERIFY_FAILED")
            assertThat(status.verified).isFalse()
        }

    @Test
    fun `a failed verification of a scheduled run is retried`() =
        runBlocking {
            uiPrefs.setBackupFrequency(BackupFrequency.DAILY)
            db.messageDao().insertAll(listOf(otpMessage(1, System.currentTimeMillis(), "invented hello")))
            fakeStore.readTransform = { name, bytes -> if (name.endsWith(".xml.tmp")) bytes.copyOf(bytes.size - 50) else bytes }

            val result = buildWorker().doWork()

            assertThat(result).isEqualTo(ListenableWorker.Result.retry())
            assertThat(fakeStore.documents).isEmpty()
            assertThat(uiPrefs.lastAutoBackupMs.first()).isEqualTo(0L)
        }

    @Test
    fun `scheduled work waits for a phone with enough battery and storage`() {
        val constraints = BackupWorker.scheduledConstraints()
        assertThat(constraints.requiresBatteryNotLow()).isTrue()
        assertThat(constraints.requiresStorageNotLow()).isTrue()

        BackupWorker.applyFrequency(context, BackupFrequency.DAILY)
        shadowOf(Looper.getMainLooper()).idle()
        val info =
            WorkManager
                .getInstance(context)
                .getWorkInfosForUniqueWork(BackupWorker.WORK_NAME)
                .get()
                .single()
        assertThat(info.constraints.requiresBatteryNotLow()).isTrue()
        assertThat(info.constraints.requiresStorageNotLow()).isTrue()
    }

    @Test
    fun `the manual request is expedited and carries the manual flag`() {
        val request = BackupWorker.manualRequest()
        assertThat(request.workSpec.expedited).isTrue()
        assertThat(request.workSpec.input.getBoolean(BackupWorker.INPUT_MANUAL, false)).isTrue()
    }

    @Test
    fun `applyFrequency OFF schedules nothing and cancels existing work`() {
        BackupWorker.applyFrequency(context, BackupFrequency.OFF)
        shadowOf(Looper.getMainLooper()).idle()
        val workManager = WorkManager.getInstance(context)
        assertThat(workManager.getWorkInfosForUniqueWork(BackupWorker.WORK_NAME).get()).isEmpty()

        BackupWorker.applyFrequency(context, BackupFrequency.DAILY)
        shadowOf(Looper.getMainLooper()).idle()
        var infos = workManager.getWorkInfosForUniqueWork(BackupWorker.WORK_NAME).get()
        assertThat(infos).hasSize(1)
        assertThat(infos.single().state).isNotEqualTo(WorkInfo.State.CANCELLED)

        BackupWorker.applyFrequency(context, BackupFrequency.OFF)
        shadowOf(Looper.getMainLooper()).idle()
        infos = workManager.getWorkInfosForUniqueWork(BackupWorker.WORK_NAME).get()
        assertThat(infos.none { !it.state.isFinished }).isTrue()
    }

    @Test
    fun `automatic backup honors the OTP retention policy`() =
        runBlocking {
            uiPrefs.setBackupFrequency(BackupFrequency.DAILY)
            settings.setOtpAutoDeletePolicy(OtpAutoDeletePolicy.HOURS_24)
            val now = System.currentTimeMillis()
            db.messageDao().insertAll(
                listOf(
                    otpMessage(1, now - TimeUnit.DAYS.toMillis(2), "STALE-OTP-111111"),
                    otpMessage(2, now - TimeUnit.HOURS.toMillis(1), "FRESH-OTP-222222"),
                ),
            )

            buildWorker().doWork()

            val text = soleXml()
            assertThat(text).contains("FRESH-OTP-222222")
            assertThat(text).doesNotContain("STALE-OTP-111111")
        }

    @Test
    fun `a failing old-format file keeps the verified XML and is reported as failed with detail`() =
        runBlocking {
            db.messageDao().insertAll(listOf(otpMessage(1, System.currentTimeMillis(), "invented hello")))
            fakeStore.failWriteAfterBytes = 0
            fakeStore.failWriteOf = { it.startsWith(BackupFileNames.AUTO_MESSAGES_PREFIX) }

            val result = buildWorker(manual = true).doWork()

            assertThat(result).isEqualTo(ListenableWorker.Result.success())
            assertThat(xmlBackups()).hasSize(1)
            assertThat(fakeStore.documents.keys.none { it.startsWith(BackupFileNames.AUTO_MESSAGES_PREFIX) }).isTrue()
            val status = uiPrefs.lastBackupStatus.first()!!
            assertThat(status.error).isEqualTo("LEGACY_JSON_FAILED")
            assertThat(status.verified).isTrue()
            assertThat(status.legacyJsonWritten).isFalse()
            assertThat(status.lastSuccessAtMs).isEqualTo(status.atMs)
        }

    @Test
    fun `a failed run keeps the time of the last success`() =
        runBlocking {
            db.messageDao().insertAll(listOf(otpMessage(1, System.currentTimeMillis(), "invented hello")))
            buildWorker(manual = true).doWork()
            val good = uiPrefs.lastBackupStatus.first()!!
            fakeStore.readTransform = { name, bytes -> if (name.endsWith(".xml.tmp")) bytes.copyOf(bytes.size - 50) else bytes }

            buildWorker(manual = true).doWork()

            val failed = uiPrefs.lastBackupStatus.first()!!
            assertThat(failed.error).isEqualTo("VERIFY_FAILED")
            assertThat(failed.lastSuccessAtMs).isEqualTo(good.atMs)
            assertThat(failed.lastSuccessMessages).isEqualTo(1)
        }

    @Test
    fun `after three system stops the scheduled run waits for the next schedule, and a recent stop backs off`() =
        runBlocking {
            uiPrefs.setBackupFrequency(BackupFrequency.DAILY)
            db.messageDao().insertAll(listOf(otpMessage(1, System.currentTimeMillis(), "invented hello")))

            uiPrefs.setBackupInterrupts(3, System.currentTimeMillis())
            assertThat(buildWorker().doWork()).isEqualTo(ListenableWorker.Result.success())
            assertThat(fakeStore.documents).isEmpty()
            assertThat(uiPrefs.backupInterruptStreak()).isEqualTo(0)

            uiPrefs.setBackupInterrupts(1, System.currentTimeMillis())
            assertThat(buildWorker().doWork()).isEqualTo(ListenableWorker.Result.retry())
            assertThat(fakeStore.documents).isEmpty()

            // Once the wait is over the run goes ahead and a success clears the count.
            uiPrefs.setBackupInterrupts(1, System.currentTimeMillis() - TimeUnit.HOURS.toMillis(2))
            assertThat(buildWorker().doWork()).isEqualTo(ListenableWorker.Result.success())
            assertThat(uiPrefs.backupInterruptStreak()).isEqualTo(0)
        }

    @Test
    fun `the foreground service carries the dataSync type in the manifest and the worker`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertThat(manifest).contains("android.permission.FOREGROUND_SERVICE_DATA_SYNC")
        assertThat(manifest).contains("androidx.work.impl.foreground.SystemForegroundService")
        assertThat(manifest).contains("android:foregroundServiceType=\"dataSync\"")
        val info = runBlocking { buildWorker(manual = true).getForegroundInfo() }
        assertThat(info.foregroundServiceType).isEqualTo(android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
}
