package app.jubudu.data.backup.restore

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.backup.AccountBackup
import app.jubudu.data.backup.BackupDataFile
import app.jubudu.data.backup.BackupDocument
import app.jubudu.data.backup.BackupOptions
import app.jubudu.data.backup.DataFileDocument
import app.jubudu.data.backup.MessageBackup
import app.jubudu.data.backup.RuleBackup
import app.jubudu.data.backup.XmlBackupExporter
import app.jubudu.data.backup.xml.ExtrasKey
import app.jubudu.data.backup.xml.JubuduExtrasWriter
import app.jubudu.data.backup.xml.MessageExtras
import app.jubudu.data.db.AccountEntity
import app.jubudu.data.db.DeliveryStatus
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.db.MmsStatus
import app.jubudu.data.db.ProviderTombstoneEntity
import app.jubudu.data.db.ReminderEntity
import app.jubudu.data.db.TransactionEntity
import app.jubudu.data.repository.ImportedSmsRow
import app.jubudu.data.repository.MessageRepositoryImpl
import app.jubudu.data.repository.ProviderTombstones
import app.jubudu.data.repository.SystemSmsDeleter
import app.jubudu.data.rules.BundledRuleLoader
import app.jubudu.data.rules.RuleEngine
import app.jubudu.data.rules.RuleSources
import app.jubudu.domain.categorizer.MessageCategorizer
import app.jubudu.domain.model.AccountType
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.ReminderType
import app.jubudu.domain.model.TransactionType
import app.jubudu.mms.AttachmentStore
import app.jubudu.sms.TelephonyWriter
import app.jubudu.testing.MemoryBackupDocumentStore
import app.jubudu.testing.StoreMmsProvider
import app.jubudu.testing.StoreSmsProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The review fixes of WO-m5-03: no restore path deletes, a cancel never writes a message twice, one restore at a
 * time, scheduled messages never armed, tombstoned and blocked messages, the manual choice through main's path,
 * app-only rows linked by the importer, the old JSON add-only. All data is invented.
 */
@RunWith(RobolectricTestRunner::class)
class RestoreReviewFixesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val dbs = mutableListOf<JubuduDatabase>()
    private val now = 1_790_000_000_000L
    private val deleterCalls = mutableListOf<List<Long>>()

    private inner class Env(
        name: String,
        blocked: Set<String> = emptySet(),
        binEnabled: Boolean = true,
    ) {
        val db: JubuduDatabase =
            Room
                .inMemoryDatabaseBuilder(context, JubuduDatabase::class.java)
                .allowMainThreadQueries()
                .build()
                .also { dbs += it }
        val repository =
            MessageRepositoryImpl(
                database = db,
                categorizer = MessageCategorizer(ruleEngine = RuleEngine(), senderIdLookup = { null }, contactLookup = { false }),
                bundledRuleLoader =
                    BundledRuleLoader(
                        context,
                        db.ruleDao(),
                        json,
                        PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("$name.preferences_pb") },
                    ),
                json = json,
                systemSmsDeleter =
                    SystemSmsDeleter {
                        deleterCalls += it
                        it.size
                    },
                blockedSenders = { blocked },
                recycleBinEnabled = { binEnabled },
            )
        val scheduleStore = RestoredScheduleStore(context)
        val restorer =
            XmlBackupRestorer(
                context,
                db,
                repository,
                TelephonyWriter(context),
                AttachmentStore(context),
                BackupDataFile(db, json),
                scheduleStore,
                json,
            )
    }

    @Before
    fun setUp() {
        DataOperationLock.reset()
        deleterCalls.clear()
    }

    @After
    fun tearDown() {
        DataOperationLock.reset()
        StoreSmsProvider.afterInsert = null
        dbs.forEach { it.close() }
        scope.cancel()
    }

    private fun timed(block: suspend () -> Unit) = runBlocking { withTimeout(300_000) { block() } }

    private fun number(i: Int) = "+98900000" + (1000 + i).toString().padStart(4, '0')

    private fun smsXml(
        date: Long,
        address: String,
        body: String,
        type: Int = 1,
    ) = "  <sms protocol=\"0\" address=\"$address\" date=\"$date\" type=\"$type\" subject=\"null\" body=\"$body\" " +
        "toa=\"null\" sc_toa=\"null\" service_center=\"null\" read=\"1\" status=\"-1\" locked=\"0\" date_sent=\"0\" sub_id=\"-1\" />\n"

    private fun xml(vararg records: String) =
        "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\n<smses count=\"${records.size}\">\n" +
            records.joinToString("") + "</smses>\n"

    private fun source(
        text: String,
        extras: ByteArray? = null,
    ) = RestoreSource("test", { text.byteInputStream() }, extras?.let { { it.inputStream() } })

    private fun extrasFile(vararg entries: MessageExtras): ByteArray {
        val out = ByteArrayOutputStream()
        JubuduExtrasWriter(out).use { w -> entries.forEach { w.write(it) } }
        return out.toByteArray()
    }

    private fun smallFile(n: Int = 5) =
        xml(*(1..n).map { smsXml(1_700_000_000_000L + it * 1000L, number(it), "invented $it") }.toTypedArray())

    // region B2: a cancel never writes a message twice

    @Test
    fun `a cancel at every position of a small batch never writes a message twice`() =
        timed {
            for (k in 1..5) {
                StoreSmsProvider.install(context)
                val env = Env("cancel$k")
                val text = smallFile(5)
                val job = scope.launch(start = CoroutineStart.LAZY) { runCatching { env.restorer.restore(source(text), now) } }
                StoreSmsProvider.afterInsert = { n -> if (n == k) job.cancel() }
                job.start()
                job.join()
                StoreSmsProvider.afterInsert = null

                val again = env.restorer.restore(source(text), now)

                assertThat(StoreSmsProvider.rows).hasSize(5)
                assertThat(StoreSmsProvider.rows.map { it.body }.toSet()).hasSize(5)
                assertThat(env.db.messageDao().getAll()).hasSize(5)
                assertThat(
                    env.db
                        .messageDao()
                        .getAll()
                        .map { it.systemSmsId }
                        .toSet(),
                ).hasSize(5)
                assertThat(StoreSmsProvider.deleted).isEmpty()
                assertThat(again.writtenToPhoneStore).isEqualTo(0)
            }
        }

    @Test
    fun `an app cancel between two batches then a second run keeps one copy of everything`() =
        timed {
            StoreSmsProvider.install(context)
            val env = Env("cancel-mid")
            val text = xml(*(1..250).map { smsXml(1_700_000_000_000L + it * 1000L, number(it), "invented text $it") }.toTypedArray())
            var seen = 0
            val job = scope.launch(start = CoroutineStart.LAZY) { runCatching { env.restorer.restore(source(text), now) } }
            StoreSmsProvider.afterInsert = { if (++seen == 130) job.cancel() }
            job.start()
            job.join()
            StoreSmsProvider.afterInsert = null

            env.restorer.restore(source(text), now)

            assertThat(StoreSmsProvider.rows).hasSize(250)
            assertThat(env.db.messageDao().getAll()).hasSize(250)
        }

    // endregion

    // region B3: one restore at a time

    @Test
    fun `a second restore while one runs is refused and nothing is written twice`() =
        timed {
            StoreSmsProvider.install(context)
            val env = Env("concurrent")
            val text = smallFile(3)
            val entered = CountDownLatch(1)
            val gate = CountDownLatch(1)
            StoreSmsProvider.afterInsert = { n ->
                if (n == 1) {
                    entered.countDown()
                    gate.await(60, TimeUnit.SECONDS)
                }
            }
            val first = scope.async { env.restorer.restore(source(text), now) }
            assertThat(entered.await(60, TimeUnit.SECONDS)).isTrue()

            val refused = assertThrows(RestoreRejectedException::class.java) { runBlocking { env.restorer.restore(source(text), now) } }
            assertThat(refused.message).contains("already running")
            // The reverse: the import and a backup cannot start while a restore runs.
            assertThat(DataOperationLock.tryAcquireShared(DataOperationLock.Kind.IMPORT)).isFalse()
            assertThat(DataOperationLock.tryAcquireShared(DataOperationLock.Kind.BACKUP)).isFalse()
            gate.countDown()
            first.await()

            assertThat(StoreSmsProvider.rows).hasSize(3)
            assertThat(env.db.messageDao().getAll()).hasSize(3)
            // Free again afterwards.
            assertThat(DataOperationLock.tryAcquireShared(DataOperationLock.Kind.IMPORT)).isTrue()
        }

    @Test
    fun `a restore is refused with a clear message while the import or a backup runs`() =
        timed {
            StoreSmsProvider.install(context)
            val env = Env("busy")
            assertThat(DataOperationLock.tryAcquireShared(DataOperationLock.Kind.IMPORT)).isTrue()

            val refused =
                assertThrows(RestoreRejectedException::class.java) { runBlocking { env.restorer.restore(source(smallFile(2)), now) } }

            assertThat(refused.message).contains("import or a backup is running")
            assertThat(StoreSmsProvider.rows).isEmpty()
            assertThat(env.db.messageDao().getAll()).isEmpty()
            DataOperationLock.releaseShared(DataOperationLock.Kind.IMPORT)
        }

    // endregion

    // region B4: scheduled messages are never armed

    @Test
    fun `restored scheduled messages are drafts and a list, nothing is armed or sent`() =
        timed {
            StoreSmsProvider.install(context)
            val env = Env("sched")
            val future = now + 3_600_000L
            val extras =
                extrasFile(
                    MessageExtras(
                        key = ExtrasKey.forScheduled("+989000000001", future, "later"),
                        scheduled =
                            app.jubudu.data.backup.xml
                                .ScheduledExtra("+989000000001", "later", future, future),
                    ),
                )

            val report = env.restorer.restore(source(xml(), extras), now)

            assertThat(report.scheduledAsDraft).isEqualTo(1)
            assertThat(
                env.db
                    .messageDao()
                    .getAll()
                    .filter { it.deliveryStatus == DeliveryStatus.SCHEDULED },
            ).isEmpty()
            assertThat(
                env.scheduleStore
                    .current()
                    .single()
                    .scheduledAtMs,
            ).isEqualTo(future)
            assertThat(StoreSmsProvider.rows).isEmpty()
        }

    // endregion

    // region H1 / H2

    @Test
    fun `a message deleted for ever whose copy stayed in the phone store is brought back and its tombstone cleared`() =
        timed {
            StoreSmsProvider.install(context)
            val date = 1_700_000_001_000L
            StoreSmsProvider.rows += StoreSmsProvider.Row(55L, date, "gone for ever", "+989000000001")
            val env = Env("tomb")
            env.db.providerTombstoneDao().insertAll(
                listOf(ProviderTombstoneEntity(55L, ProviderTombstones.bodyHash("gone for ever"), date, now)),
            )

            val report = env.restorer.restore(source(xml(smsXml(date, "+989000000001", "gone for ever"))), now)

            assertThat(report.added).isEqualTo(1)
            assertThat(report.broughtBack).isEqualTo(1)
            assertThat(report.keptOutByBlockList).isEqualTo(0)
            assertThat(
                env.db
                    .messageDao()
                    .getAll()
                    .single()
                    .systemSmsId,
            ).isEqualTo(55L)
            assertThat(env.db.providerTombstoneDao().byIds(listOf(55L))).isEmpty()
            assertThat(StoreSmsProvider.rows).hasSize(1)
        }

    @Test
    fun `a blocked sender is only kept out of the app and the phone store is never written or deleted`() =
        timed {
            StoreSmsProvider.install(context)
            val date = 1_700_000_001_000L
            StoreSmsProvider.rows += StoreSmsProvider.Row(61L, date, "from a blocked number", "+989000000009")
            // Bin off: the importer's own block path would delete the phone-store copy of a dropped row.
            val env = Env("blocked", blocked = setOf("+989000000009"), binEnabled = false)

            val report =
                env.restorer.restore(
                    source(
                        xml(
                            smsXml(date, "+989000000009", "from a blocked number"),
                            smsXml(date + 1000, "+989000000009", "blocked and not in the store"),
                            smsXml(date + 2000, "+989000000002", "fine"),
                        ),
                    ),
                    now,
                )

            assertThat(report.keptOutByBlockList).isEqualTo(2)
            assertThat(report.added).isEqualTo(1)
            assertThat(deleterCalls).isEmpty()
            assertThat(StoreSmsProvider.deleted).isEmpty()
            assertThat(StoreSmsProvider.rows.map { it.body }).containsExactly("from a blocked number", "fine")
            assertThat(
                env.db
                    .messageDao()
                    .getAll()
                    .map { it.body },
            ).containsExactly("fine")
        }

    // endregion

    // region M3: the manual choice goes through setVerdict and survives a re-sort

    @Test
    fun `a restored spam choice has no finance rows and survives sorting again`() =
        timed {
            val env = Env("verdict")
            val d = 1_700_000_001_000L
            val body = "Rs 500.00 debited from A/c XX1234 at SHOP on 01-01-24. Avl Bal Rs 1000.00"
            val extras =
                extrasFile(
                    MessageExtras(key = ExtrasKey.forSms(d, "AX-BANK", body), userCategory = "SPAM", userCategoryAt = 1_700_000_900_000L),
                )

            val report = env.restorer.restore(source(xml(smsXml(d, "AX-BANK", body)), extras), now)

            assertThat(report.extrasApplied).isEqualTo(1)

            suspend fun check() {
                val row =
                    env.db
                        .messageDao()
                        .getAll()
                        .single()
                assertThat(row.userCategory).isEqualTo(Category.SPAM)
                assertThat(row.category).isEqualTo(Category.SPAM)
                assertThat(row.userCategoryAt).isEqualTo(1_700_000_900_000L)
                assertThat(row.extractedOtp).isNull()
                assertThat(env.db.transactionDao().getAll()).isEmpty()
            }
            check()
            env.repository.recategorizeAll()
            check()
        }

    // endregion

    // region M1: the importer links an app-only message instead of duplicating it

    @Test
    fun `an equal provider row in the same second with the same number is linked, not inserted`() =
        timed {
            val env = Env("link-later2")
            env.restorer.restore(source(xml(smsXml(1_700_000_001_000L, "+989000000001", "app only text"))), now)

            val inserted =
                env.repository.persistImportedPage(
                    listOf(
                        ImportedSmsRow(777L, "+989000000001", "app only text", 1_700_000_001_500L, true, null),
                        ImportedSmsRow(778L, "+989000000001", "a different message", 1_700_000_001_600L, true, null),
                    ),
                )

            assertThat(inserted.map { it.body }).containsExactly("a different message")
            val all = env.db.messageDao().getAll()
            assertThat(all.map { it.body }).containsExactly("app only text", "a different message")
            assertThat(all.first { it.body == "app only text" }.systemSmsId).isEqualTo(777L)
        }

    // endregion

    // region M2: MMS already in the phone store

    @Test
    fun `an mms the phone store already has is left to the importer`() =
        timed {
            val src = Env("mms-src")
            val id =
                src.db.messageDao().insert(
                    MessageEntity(
                        threadId = 1L,
                        sender = number(7),
                        normalizedSender = "n7",
                        body = "caption",
                        timestamp = 1_700_000_007_000L,
                        category = Category.PERSONAL,
                        mmsStatus = MmsStatus.DOWNLOADED,
                    ),
                )
            assertThat(id).isGreaterThan(0L)
            val store = MemoryBackupDocumentStore()
            XmlBackupExporter(src.db, AttachmentStore(context)).export(store, BackupOptions(nowMs = now))
            val text = store.openForRead(store.listFileNames().single { it.endsWith(".xml") })!!.use { String(it.readBytes()) }
            val mid = Regex("m_id=\"([^\"]+)\"").find(text)!!.groupValues[1]
            StoreMmsProvider.install()
            StoreMmsProvider.rows += Triple(1_700_000_007L, mid, null)
            val dst = Env("mms-dst")

            val report = dst.restorer.restore(source(text), now)

            assertThat(report.mmsAdded).isEqualTo(0)
            assertThat(report.alreadyPresent).isEqualTo(1)
        }

    // endregion

    // region B1 / old JSON / data file: add only

    private fun oldJson(doc: BackupDocument) = json.encodeToString(BackupDocument.serializer(), doc)

    @Test
    fun `an old json backup restores add-only and deletes nothing`() =
        timed {
            val env = Env("old")
            val appOnly =
                env.db.messageDao().insert(
                    MessageEntity(
                        threadId = 1L,
                        sender = number(5),
                        normalizedSender = "n5",
                        body = "only in the app",
                        timestamp = 1_700_000_005_000L,
                        category = Category.PERSONAL,
                        systemSmsId = -5L,
                    ),
                )
            env.db.accountDao().insert(
                AccountEntity(accountNumber = "9999", bankName = "Kept Bank", type = AccountType.SAVINGS, lastUpdated = now),
            )
            val doc =
                BackupDocument(
                    createdAt = now,
                    messages =
                        listOf(
                            MessageBackup(1, 1, "+989000000001", "n1", "from the old file", 1_700_000_001_000L, true, false, "PERSONAL"),
                            MessageBackup(2, 1, number(5), "n5", "only in the app", 1_700_000_005_000L, true, false, "PERSONAL"),
                        ),
                    accounts = listOf(AccountBackup(1, "1234", "Bank Example", "SAVINGS", lastUpdated = now)),
                    rules = listOf(RuleBackup("mine", "Mine", 5, "{}", "{}", true, RuleSources.USER, now)),
                )
            val rs = RestoreSource("old", null, openOldJson = { oldJson(doc).byteInputStream() })

            val first = env.restorer.restore(rs, now)
            val second = env.restorer.restore(rs, now)

            assertThat(first.added).isEqualTo(1)
            assertThat(first.alreadyPresent).isEqualTo(1)
            assertThat(first.dataAccounts).isEqualTo(1)
            assertThat(first.dataRules).isEqualTo(1)
            assertThat(second.added).isEqualTo(0)
            assertThat(
                env.db
                    .messageDao()
                    .getAll()
                    .map { it.body },
            ).containsExactly("only in the app", "from the old file")
            assertThat(env.db.messageDao().getById(appOnly)).isNotNull()
            assertThat(
                env.db
                    .accountDao()
                    .getAll()
                    .map { it.bankName },
            ).containsExactly("Kept Bank", "Bank Example")
            assertThat(env.db.ruleDao().getBySource(RuleSources.USER)).hasSize(1)
        }

    @Test
    fun `a data file picked alone restores only its tables, add-only, and no message`() =
        timed {
            val env = Env("dataonly")
            env.db.messageDao().insert(
                MessageEntity(
                    threadId = 1L,
                    sender = number(5),
                    normalizedSender = "n5",
                    body = "kept",
                    timestamp = 1_700_000_005_000L,
                    category = Category.PERSONAL,
                ),
            )
            val before = env.db.messageDao().getAll()
            val doc =
                DataFileDocument(
                    createdAt = now,
                    accounts = listOf(AccountBackup(1, "1234", "Bank Example", "SAVINGS", lastUpdated = now)),
                )
            val rs = RestoreSource("data", null, openData = { json.encodeToString(DataFileDocument.serializer(), doc).byteInputStream() })

            val report = env.restorer.restore(rs, now)

            assertThat(report.inFile).isEqualTo(0)
            assertThat(report.dataAccounts).isEqualTo(1)
            assertThat(env.db.messageDao().getAll()).isEqualTo(before)
        }

    @Test
    fun `a data file with empty finance lists is recognised as a data file and even if it were read as old JSON nothing is deleted`() =
        timed {
            val dataFileText =
                """{"format":"jubudu-data","version":1,"createdAt":5,"accounts":[],"transactions":[],"reminders":[],"pins":[]}"""
            assertThat(BackupFileDetector.detect { dataFileText.byteInputStream() }).isEqualTo(BackupFileKind.DATA)
            val env = Env("datajson")
            env.db.messageDao().insert(
                MessageEntity(
                    threadId = 1L,
                    sender = number(5),
                    normalizedSender = "n5",
                    body = "kept",
                    timestamp = 1_700_000_005_000L,
                    category = Category.PERSONAL,
                ),
            )
            val before = env.db.messageDao().getAll()

            val report = env.restorer.restore(RestoreSource("x", null, openOldJson = { dataFileText.byteInputStream() }), now)

            assertThat(report.added).isEqualTo(0)
            assertThat(env.db.messageDao().getAll()).isEqualTo(before)
        }

    @Test
    fun `the data file carries notes, dismissals, hand edits and rules onto the rows this restore derived`() =
        timed {
            val src = Env("edit-src")
            val msgId =
                src.db.messageDao().insert(
                    MessageEntity(
                        threadId = 1L,
                        sender = number(3),
                        normalizedSender = "n3",
                        body = "invented statement",
                        timestamp = 1_700_000_003_000L,
                        category = Category.PERSONAL,
                    ),
                )
            src.db.accountDao().insert(
                AccountEntity(
                    accountNumber = "1234",
                    bankName = "Bank Example",
                    type = AccountType.CREDIT_CARD,
                    creditLimit = 5000.0,
                    lastUpdated = now,
                ),
            )
            src.db.transactionDao().insert(
                TransactionEntity(
                    amount = 50.0,
                    type = TransactionType.DEBIT,
                    accountNumber = "1234",
                    bankName = "Bank Example",
                    timestamp = 1_700_000_003_000L,
                    rawSmsId = msgId,
                    note = "my note",
                ),
            )
            src.db.reminderDao().insert(
                ReminderEntity(type = ReminderType.OTHER, dueDate = now, rawSmsId = msgId, createdAt = now, dismissedAt = now),
            )
            src.db.ruleDao().insert(
                app.jubudu.data.db
                    .RuleEntity("user-1", "Mine", 5, "{}", "{}", true, RuleSources.USER, now),
            )
            val out = ByteArrayOutputStream()
            BackupDataFile(src.db, json).write(out, now)
            val dataBytes = out.toByteArray()
            val store = MemoryBackupDocumentStore()
            XmlBackupExporter(src.db, AttachmentStore(context)).export(store, BackupOptions(nowMs = now))
            val xmlText = store.openForRead(store.listFileNames().single { it.endsWith(".xml") })!!.use { String(it.readBytes()) }

            val dst = Env("edit-dst")
            // The destination derives its own transaction, reminder and account from the restored message.
            val rs = RestoreSource("t", { xmlText.byteInputStream() }, null, { dataBytes.inputStream() })
            val report = dst.restorer.restore(rs, now)

            assertThat(report.dataRules).isEqualTo(1)
            assertThat(dst.db.ruleDao().getBySource(RuleSources.USER)).hasSize(1)
            assertThat(dst.db.accountDao().getAll()).hasSize(1)
        }

    // endregion

    // region second review: N1 (blocked flag never restored), N2 (old JSON never writes the phone store)

    @Test
    fun `the blocked extra is never restored so the app start reconcile adds no sender to the block list`() =
        timed {
            val env = Env("n1")
            val date = 1_700_000_001_000L
            val extras = extrasFile(MessageExtras(ExtrasKey.forSms(date, "+989000000001", "was blocked once"), blocked = true))

            env.restorer.restore(source(xml(smsXml(date, "+989000000001", "was blocked once")), extras), now)

            val row =
                env.db
                    .messageDao()
                    .getAll()
                    .single()
            assertThat(row.isBlockedSender).isFalse()
            assertThat(env.repository.legacyBlockedSenderFlags()).isEmpty()
        }

    @Test
    fun `an old json flag blocked is not restored either`() =
        timed {
            val env = Env("n1-old")
            val doc =
                BackupDocument(
                    createdAt = now,
                    messages =
                        listOf(
                            MessageBackup(
                                1,
                                1,
                                "+989000000001",
                                "n1",
                                "old blocked",
                                1_700_000_001_000L,
                                true,
                                false,
                                "PERSONAL",
                                isBlockedSender = true,
                            ),
                        ),
                )

            env.restorer.restore(RestoreSource("old", null, openOldJson = { oldJson(doc).byteInputStream() }), now)

            assertThat(
                env.db
                    .messageDao()
                    .getAll()
                    .single()
                    .isBlockedSender,
            ).isFalse()
            assertThat(env.repository.legacyBlockedSenderFlags()).isEmpty()
        }

    private fun oldJsonSource(vararg m: MessageBackup) =
        RestoreSource("old", null, openOldJson = { oldJson(BackupDocument(createdAt = now, messages = m.toList())).byteInputStream() })

    @Test
    fun `an old json message the phone store holds as sent is linked as outgoing and nothing is inserted`() =
        timed {
            StoreSmsProvider.install(context)
            val date = 1_700_000_001_000L
            StoreSmsProvider.rows += StoreSmsProvider.Row(70L, date, "i sent this", "+989000000001", type = 2)
            val env = Env("n2-linked")

            env.restorer.restore(
                oldJsonSource(MessageBackup(1, 1, "+989000000001", "n1", "i sent this", date, true, false, "PERSONAL")),
                now,
            )

            val row =
                env.db
                    .messageDao()
                    .getAll()
                    .single()
            assertThat(row.systemSmsId).isEqualTo(70L)
            assertThat(row.isOutgoing).isTrue()
            assertThat(StoreSmsProvider.inserted).isEqualTo(0)
        }

    @Test
    fun `an old json message not in the phone store stays in the app only even as default app and is reported`() =
        timed {
            StoreSmsProvider.install(context)
            val env = Env("n2-unmatched")
            val date = 1_700_000_002_000L

            val report =
                env.restorer.restore(
                    oldJsonSource(
                        MessageBackup(1, 1, "+989000000001", "n1", "not in the store", date, true, false, "PERSONAL"),
                        MessageBackup(2, 1, "+989000000001", "n1", "maybe unsent", now + 86_400_000L, true, false, "PERSONAL"),
                    ),
                    now,
                )

            assertThat(StoreSmsProvider.inserted).isEqualTo(0)
            assertThat(StoreSmsProvider.rows).isEmpty()
            val row =
                env.db
                    .messageDao()
                    .getAll()
                    .single()
            assertThat(row.systemSmsId).isLessThan(0L)
            assertThat(row.isOutgoing).isFalse()
            assertThat(report.directionUnknown).isEqualTo(1)
            assertThat(report.oldFormat).isTrue()
            assertThat(DirectionUnknownMarks.contains(context, row.systemSmsId)).isTrue()
            assertThat(row.extractedOtp).isNull()
            assertThat(report.withProblems).isEqualTo(1)
            assertThat(report.problems.joinToString()).contains("scheduled")
        }

    // endregion

    // region second review medium: marks of the restore's provider inserts, import waiting

    @Test
    fun `failed and outbox messages are restored as failed, never as sent`() =
        timed {
            StoreSmsProvider.install(context)
            val env = Env("unsent-types")

            env.restorer.restore(
                source(
                    xml(
                        smsXml(1_700_000_001_000L, "+989000000001", "sent ok", type = 2),
                        smsXml(1_700_000_002_000L, "+989000000001", "failed one", type = 5),
                        smsXml(1_700_000_003_000L, "+989000000001", "outbox one", type = 4),
                        smsXml(1_700_000_004_000L, "+989000000001", "queued one", type = 6),
                    ),
                ),
                now,
            )

            assertThat(StoreSmsProvider.rows.associate { it.body to it.type })
                .containsExactly("sent ok", 2, "failed one", 5, "outbox one", 5, "queued one", 5)
            val byBody =
                env.db
                    .messageDao()
                    .getAll()
                    .associateBy { it.body }
            assertThat(byBody.getValue("failed one").deliveryStatus).isEqualTo(DeliveryStatus.FAILED)
            assertThat(byBody.getValue("outbox one").deliveryStatus).isEqualTo(DeliveryStatus.FAILED)
            assertThat(byBody.getValue("queued one").deliveryStatus).isEqualTo(DeliveryStatus.FAILED)
            assertThat(byBody.getValue("sent ok").deliveryStatus).isNotEqualTo(DeliveryStatus.FAILED)
        }

    @Test
    fun `provider rows the restore wrote are marked while it runs and the marks are cleared when it completes`() =
        timed {
            StoreSmsProvider.install(context)
            val env = Env("marks")
            var marksDuringRun: Set<Long> = emptySet()
            StoreSmsProvider.afterInsert = { marksDuringRun = RestoredProviderMarks.read(context) }

            env.restorer.restore(source(smallFile(3)), now)

            assertThat(StoreSmsProvider.inserted).isEqualTo(3)
            // At the last insert the marks of the inserts before it (and it, recorded right after) were on disk.
            assertThat(marksDuringRun).hasSize(2)
            assertThat(RestoredProviderMarks.read(context)).isEmpty()
        }

    @Test
    fun `the marks are bounded`() {
        repeat(RestoredProviderMarks.MAX + 50) { RestoredProviderMarks.record(context, it.toLong() + 1) }
        val read = RestoredProviderMarks.read(context)
        assertThat(read).hasSize(RestoredProviderMarks.MAX)
        assertThat(read).contains((RestoredProviderMarks.MAX + 50).toLong())
        RestoredProviderMarks.clear(context)
    }

    @Test
    fun `an import that waited for the restore is started again when the restore ends`() =
        timed {
            val env = Env("waiting")
            DataOperationLock.importWaiting = true

            env.restorer.restore(source(smallFile(2)), now)

            assertThat(DataOperationLock.takeImportWaiting()).isFalse()
        }

    // endregion

    // region wipe guard

    @Test
    fun `the debug wipe is refused unless it is an emulator and confirmed`() {
        val g = app.jubudu.debug.RestoreNowReceiver.WipeGuard
        assertThat(g.looksLikeEmulator("generic/sdk", "ranchu", "sdk_gphone64", "1", null)).isTrue()
        assertThat(g.looksLikeEmulator("google/panther/panther:14", "tensor", "panther", null, "0")).isFalse()
        assertThat(g.allowed(emulator = true, confirm = "WIPE_APP_DB")).isTrue()
        assertThat(g.allowed(emulator = true, confirm = null)).isFalse()
        assertThat(g.allowed(emulator = false, confirm = "WIPE_APP_DB")).isFalse()
    }

    // endregion
}
