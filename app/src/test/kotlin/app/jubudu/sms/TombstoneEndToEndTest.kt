package app.jubudu.sms

import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.ProviderTombstoneEntity
import app.jubudu.data.repository.MessageRepositoryImpl
import app.jubudu.data.repository.ProviderTombstones
import app.jubudu.data.repository.TombstonePruner
import app.jubudu.data.rules.BundledRuleLoader
import app.jubudu.data.rules.RuleEngine
import app.jubudu.domain.categorizer.MessageCategorizer
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.notification.CatchUpNotifier
import app.jubudu.notification.IncomingMessageRouter
import app.jubudu.notification.MessageNotifier
import app.jubudu.notification.MutedSenderGate
import app.jubudu.notification.NotificationSectionGate
import app.jubudu.notification.NotificationSender
import app.jubudu.notification.NotificationSenderResolver
import app.jubudu.notification.OtpNotifier
import app.jubudu.notification.SenderIconFactory
import app.jubudu.notification.TransactionNotifier
import app.jubudu.testing.FakeSettingsRepository
import app.jubudu.testing.GregorianCalendarProvider
import app.jubudu.work.CatchUpSyncScheduler
import app.jubudu.work.InitialSyncWorker
import app.jubudu.work.SyncCheckpointStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * The delete guard's tombstones end to end through the REAL classes (repository, [SystemSmsImporter],
 * [CatchUpNotifier], [CatchUpSyncScheduler], [TombstonePruner]) over a recording `content://sms`:
 * a deleted message does not come back and raises no notification, a different message that reuses
 * the id is imported and notified once, the gap probe terminates and still sees a real new message,
 * and stale tombstones (provider row gone or replaced) do not hide a reused id. Synthetic data only.
 */
@RunWith(RobolectricTestRunner::class)
class TombstoneEndToEndTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private lateinit var db: JubuduDatabase
    private lateinit var checkpoints: SyncCheckpointStore
    private lateinit var importer: SystemSmsImporter
    private lateinit var repository: MessageRepositoryImpl
    private lateinit var notifier: CatchUpNotifier
    private lateinit var scheduler: CatchUpSyncScheduler
    private lateinit var workManager: WorkManager

    @Before
    fun setUp() {
        E2eSmsProvider.reset()
        Robolectric.setupContentProvider(E2eSmsProvider::class.java, "sms")
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        workManager = WorkManager.getInstance(context)
        db =
            Room
                .inMemoryDatabaseBuilder(context, JubuduDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("e2e.preferences_pb") }
        // The delete guard is ON (the default): nothing in the app may delete from the phone's store.
        val writer = TelephonyWriter(context, ProviderDeleteGuard { true })
        repository =
            MessageRepositoryImpl(
                database = db,
                categorizer =
                    MessageCategorizer(
                        ruleEngine = RuleEngine(),
                        senderIdLookup = SenderIdLookup { null },
                        contactLookup = { false },
                    ),
                bundledRuleLoader = BundledRuleLoader(context, db.ruleDao(), json, dataStore),
                json = json,
                systemSmsDeleter = writer,
                systemSmsReinserter = writer,
            )
        checkpoints = SyncCheckpointStore(dataStore)
        val settings = FakeSettingsRepository()
        importer = SystemSmsImporter(context, repository, checkpoints, MutedSenderGate(settings), Dispatchers.IO)
        notifier = buildNotifier(settings)
        // The MMS walk is up to date, so only the SMS probe is under test.
        runBlocking { checkpoints.beginMmsWalk() }
        scheduler = CatchUpSyncScheduler(context, db.messageDao(), workManager, checkpoints, Dispatchers.IO)
    }

    @After
    fun tearDown() {
        workManager.cancelAllWork().result.get()
        db.close()
        scope.cancel()
    }

    private fun buildNotifier(settings: FakeSettingsRepository): CatchUpNotifier {
        val iconFactory = SenderIconFactory(context)
        val rawResolver =
            object : NotificationSenderResolver(context, ContactsSource(context), SenderIdLookup { null }) {
                override fun resolve(sender: String) = NotificationSender(name = sender, monogram = "X")
            }

        fun gate() = NotificationSectionGate(FakeSettingsRepository())

        fun muted() = MutedSenderGate(FakeSettingsRepository())
        val router =
            IncomingMessageRouter(
                context = context,
                settingsRepository = settings,
                otpNotifier = OtpNotifier(context, rawResolver, iconFactory, gate(), muted()),
                messageNotifier = MessageNotifier(context, rawResolver, iconFactory, gate(), muted()),
                transactionNotifier =
                    TransactionNotifier(context, json, rawResolver, iconFactory, gate(), muted(), GregorianCalendarProvider),
                mutedSenderGate = MutedSenderGate(settings),
                applicationScope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob()),
            )
        return CatchUpNotifier(context, router, gate())
    }

    private fun shadeSize() = shadowOf(context.getSystemService(NotificationManager::class.java)).size()

    private fun enqueued(): Int = workManager.getWorkInfosForUniqueWork(InitialSyncWorker.WORK_NAME).get().size

    private fun inbox(
        id: Long,
        body: String = "hey there $id",
        address: String = "98765000$id",
        date: Long = BASE + id * 1000,
    ) = E2eSmsProvider.rows.put(id, E2eSmsProvider.Row(id, address, body, date, type = 1))

    /** Imports rows 1 and 2 silently, then row 3 as a fresh, notified message. */
    private suspend fun seedThreeWithNotifiedThird() {
        inbox(1)
        inbox(2)
        importer.importAll()
        inbox(3)
        val result = importer.importAll()
        assertThat(result.freshCount).isEqualTo(1)
        notifier.notifyFresh(result.freshMessages, result.freshCount)
        assertThat(shadeSize()).isEqualTo(1)
        // Start the assertions from an empty shade (notification ids follow thread ids, which can repeat).
        context.getSystemService(NotificationManager::class.java).cancelAll()
        assertThat(shadeSize()).isEqualTo(0)
    }

    private suspend fun deleteThirdInTheApp() {
        val dao = db.messageDao()
        val third = dao.getAll().single { it.systemSmsId == 3L }
        repository.deleteMessages(listOf(third.id))
        assertThat(dao.getAll().map { it.systemSmsId }).containsExactly(1L, 2L)
        assertThat(E2eSmsProvider.deleted).isEmpty()
        assertThat(db.providerTombstoneDao().count()).isEqualTo(1)
    }

    private suspend fun rewindCheckpointBeforeThird() =
        checkpoints.set(SyncCheckpointStore.Checkpoint(lastSystemSmsId = 2L, processedCount = 2))

    // region importer and notifier

    @Test
    fun `a tombstoned message does not come back and raises no notification`() =
        runBlocking<Unit> {
            seedThreeWithNotifiedThird()
            deleteThirdInTheApp()
            rewindCheckpointBeforeThird()

            val result = importer.importAll()
            notifier.notifyFresh(result.freshMessages, result.freshCount)

            assertThat(result.inserted).isEqualTo(0)
            assertThat(result.freshCount).isEqualTo(0)
            assertThat(db.messageDao().getAll().map { it.systemSmsId }).containsExactly(1L, 2L)
            assertThat(shadeSize()).isEqualTo(0)
        }

    @Test
    fun `a new message that reuses the deleted id is imported and notified once`() =
        runBlocking<Unit> {
            seedThreeWithNotifiedThird()
            deleteThirdInTheApp()
            // The provider hands id 3 to a different message (another sender, other text and time).
            inbox(3, body = "a different message", address = "98700000099", date = BASE + 90_000)
            rewindCheckpointBeforeThird()

            val result = importer.importAll()
            notifier.notifyFresh(result.freshMessages, result.freshCount)

            assertThat(result.inserted).isEqualTo(1)
            assertThat(result.freshCount).isEqualTo(1)
            assertThat(shadeSize()).isEqualTo(1)
            assertThat(db.providerTombstoneDao().count()).isEqualTo(0)

            // Importing again (even from a rewound checkpoint) adds and notifies nothing.
            rewindCheckpointBeforeThird()
            val again = importer.importAll()
            notifier.notifyFresh(again.freshMessages, again.freshCount)
            assertThat(again.inserted).isEqualTo(0)
            assertThat(again.freshCount).isEqualTo(0)
            assertThat(shadeSize()).isEqualTo(1)
        }

    // endregion

    // region gap probe

    @Test
    fun `the probe terminates after the newest message was deleted`() =
        runBlocking<Unit> {
            seedThreeWithNotifiedThird()
            deleteThirdInTheApp()

            scheduler.onRoleChecked(held = true, regained = false)
            scheduler.onRoleChecked(held = true, regained = false)

            assertThat(enqueued()).isEqualTo(0)
        }

    @Test
    fun `the probe still sees a real new message above the tombstone maximum`() =
        runBlocking<Unit> {
            seedThreeWithNotifiedThird()
            deleteThirdInTheApp()
            inbox(4)

            scheduler.onRoleChecked(held = true, regained = false)

            assertThat(enqueued()).isEqualTo(1)
            val result = importer.importAll()
            assertThat(result.inserted).isEqualTo(1)
            assertThat(result.freshCount).isEqualTo(1)
        }

    @Test
    fun `L1 a stale tombstone on a reused id does not hide the new message from the probe`() =
        runBlocking<Unit> {
            inbox(1)
            inbox(2)
            importer.importAll()
            // A tombstone for id 3 whose provider row is gone (crash window); the provider reuses id 3.
            db.providerTombstoneDao().insertAll(
                listOf(ProviderTombstoneEntity(3L, ProviderTombstones.bodyHash("old text"), BASE + 3_000, 1L)),
            )
            inbox(3, body = "brand new text", date = BASE + 50_000)

            scheduler.onRoleChecked(held = true, regained = false)

            assertThat(enqueued()).isEqualTo(1)
            assertThat(db.providerTombstoneDao().count()).isEqualTo(0)
            val result = importer.importAll()
            assertThat(result.inserted).isEqualTo(1)
            assertThat(db.messageDao().getAll().map { it.systemSmsId }).contains(3L)
        }

    @Test
    fun `L1 a tombstone that still matches its provider row keeps the probe quiet`() =
        runBlocking<Unit> {
            inbox(1)
            importer.importAll()
            inbox(2, body = "kept text")
            db.providerTombstoneDao().insertAll(
                listOf(ProviderTombstoneEntity(2L, ProviderTombstones.bodyHash("kept text"), BASE + 2_000, 1L)),
            )

            scheduler.onRoleChecked(held = true, regained = false)

            assertThat(enqueued()).isEqualTo(0)
            assertThat(db.providerTombstoneDao().count()).isEqualTo(1)
        }

    // endregion

    // region prune

    @Test
    fun `L1 the periodic prune removes only tombstones whose provider row is gone`() =
        runBlocking<Unit> {
            inbox(4)
            db.providerTombstoneDao().insertAll(
                listOf(
                    ProviderTombstoneEntity(3L, 1L, BASE, 1L), // provider row gone
                    ProviderTombstoneEntity(4L, 1L, BASE, 1L), // provider row still there
                ),
            )
            val pruner = TombstonePruner(context, db.providerTombstoneDao(), db.providerMmsTombstoneDao())

            val removed = pruner.prune()

            assertThat(removed).isEqualTo(1)
            assertThat(db.providerTombstoneDao().existingIds(listOf(3L, 4L))).containsExactly(4L)
        }

    // endregion

    /** `content://sms` stand-in that answers every query shape the importer, the probe and the pruner use. */
    class E2eSmsProvider : ContentProvider() {
        data class Row(
            val id: Long,
            val address: String,
            val body: String,
            val date: Long,
            val type: Int,
        )

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val matched = matching(uri, selection, selectionArgs, sortOrder)
            val columns =
                projection?.map { it.toString() }
                    ?: listOf("_id", "address", "body", "date", "type", "read", "sub_id", "date_sent")
            val cursor = MatrixCursor(columns.toTypedArray())
            matched.forEach { r ->
                cursor.addRow(
                    columns
                        .map<String, Any?> {
                            when (it) {
                                "_id" -> r.id
                                "address" -> r.address
                                "body" -> r.body
                                "date" -> r.date
                                "type" -> r.type
                                "read" -> 0
                                "date_sent" -> 0L
                                else -> null
                            }
                        }.toTypedArray(),
                )
            }
            return cursor
        }

        private fun matching(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): List<Row> {
            val byUriId = uri.lastPathSegment?.toLongOrNull()
            val importable = rows.values.filter { it.type == 1 || it.type == 2 }
            val inList = selection?.let { Regex("_id IN \\(([^)]*)\\)").find(it) }
            if (byUriId != null) return listOfNotNull(rows[byUriId])
            if (inList != null) return inList.groupValues[1].split(",").mapNotNull { rows[it.trim().toLongOrNull()] }
            if (selection?.startsWith("_id = ?") == true) return listOfNotNull(rows[selectionArgs?.firstOrNull()?.toLongOrNull()])
            if (sortOrder?.contains("DESC") == true) return listOfNotNull(importable.maxByOrNull { it.id })
            val afterId = selectionArgs?.firstOrNull()?.toLongOrNull() ?: Long.MIN_VALUE
            val limit = sortOrder?.substringAfterLast("LIMIT ", "")?.trim()?.toIntOrNull() ?: Int.MAX_VALUE
            return importable.filter { it.id > afterId }.sortedBy { it.id }.take(limit)
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            deleted += selectionArgs.orEmpty().mapNotNull { it.toLongOrNull() }
            return 0
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        companion object {
            val rows = mutableMapOf<Long, Row>()
            val deleted = mutableListOf<Long>()

            fun reset() {
                rows.clear()
                deleted.clear()
            }
        }
    }

    private companion object {
        const val BASE = 1_700_000_000_000L
    }
}
