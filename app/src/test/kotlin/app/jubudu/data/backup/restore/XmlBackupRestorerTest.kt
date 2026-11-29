package app.jubudu.data.backup.restore

import android.app.NotificationManager
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.backup.BackupDataFile
import app.jubudu.data.backup.BackupOptions
import app.jubudu.data.backup.XmlBackupExporter
import app.jubudu.data.backup.xml.ExtrasKey
import app.jubudu.data.backup.xml.JubuduExtrasWriter
import app.jubudu.data.backup.xml.MessageExtras
import app.jubudu.data.backup.xml.ScheduledExtra
import app.jubudu.data.db.AccountEntity
import app.jubudu.data.db.AttachmentEntity
import app.jubudu.data.db.DeliveryStatus
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.db.MmsStatus
import app.jubudu.data.db.ReminderEntity
import app.jubudu.data.db.ThreadPinEntity
import app.jubudu.data.db.TransactionEntity
import app.jubudu.data.repository.MessageRepositoryImpl
import app.jubudu.data.rules.BundledRuleLoader
import app.jubudu.data.rules.RuleEngine
import app.jubudu.domain.categorizer.MessageCategorizer
import app.jubudu.domain.model.AccountType
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.ReminderType
import app.jubudu.domain.model.TransactionType
import app.jubudu.mms.AttachmentStore
import app.jubudu.sms.TelephonyWriter
import app.jubudu.testing.MemoryBackupDocumentStore
import app.jubudu.testing.RecordingSmsProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException

/**
 * Reader -> dry run -> restore against an in-memory database. Every test body runs under [timed]
 * (a JUnit Timeout rule does not mix with the Robolectric sandbox thread). All data is invented;
 * numbers are in the fake range `+989000000001` upward.
 */
@RunWith(RobolectricTestRunner::class)
class XmlBackupRestorerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val dbs = mutableListOf<JubuduDatabase>()
    private val now = 1_790_000_000_000L

    private inner class Env(
        name: String,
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
                categorizer =
                    MessageCategorizer(ruleEngine = RuleEngine(), senderIdLookup = { null }, contactLookup = { false }),
                bundledRuleLoader =
                    BundledRuleLoader(
                        context,
                        db.ruleDao(),
                        json,
                        PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("$name.preferences_pb") },
                    ),
                json = json,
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
        File(context.filesDir, "mms").deleteRecursively()
    }

    @After
    fun tearDown() {
        dbs.forEach { it.close() }
        scope.cancel()
        File(context.filesDir, "mms").deleteRecursively()
    }

    private fun timed(block: suspend () -> Unit) = runBlocking { withTimeout(300_000) { block() } }

    private fun number(i: Int) = "+98900000" + (1000 + i % 9000).toString().padStart(4, '0')

    private fun smsXml(
        date: Long,
        address: String,
        body: String,
        type: Int = 1,
    ) = "  <sms protocol=\"0\" address=\"$address\" date=\"$date\" type=\"$type\" subject=\"null\" body=\"$body\" " +
        "toa=\"null\" sc_toa=\"null\" service_center=\"null\" read=\"1\" status=\"-1\" locked=\"0\" date_sent=\"0\" sub_id=\"-1\" />\n"

    private fun xml(
        vararg records: String,
        declaredCount: Int = records.size,
    ) = "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\n<smses count=\"$declaredCount\">\n" +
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

    private suspend fun rows(env: Env) = env.db.messageDao().getAll()

    private fun existing(
        i: Int,
        body: String = "existing text $i",
        timestamp: Long = 1_700_000_000_000L + i * 1000L,
        sender: String = number(i),
    ) = MessageEntity(
        threadId = 1L + i,
        sender = sender,
        normalizedSender = "n$i",
        body = body,
        timestamp = timestamp,
        category = Category.PERSONAL,
    )

    private fun fingerprint(rows: List<MessageEntity>): String {
        val md = MessageDigest.getInstance("SHA-256")
        rows.map { "${it.timestamp}|${it.sender}|${it.body}" }.sorted().forEach { md.update(it.toByteArray()) }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `dry run counts and writes nothing`() =
        timed {
            val env = Env("dry")
            env.db.messageDao().insert(existing(1, "same text", 1_700_000_001_000L, "+989000000001"))
            val text =
                xml(
                    smsXml(1_700_000_001_000L, "+989000000001", "same text"),
                    smsXml(1_700_000_002_000L, "+989000000002", "new one"),
                    smsXml(1_700_000_003_000L, "+989000000003", "a draft", type = 3),
                    smsXml(0, "+989000000004", "no date"),
                )
            val before = rows(env)

            val report = env.restorer.dryRun(source(text))

            assertThat(report.dryRun).isTrue()
            assertThat(report.inFile).isEqualTo(4)
            assertThat(report.alreadyPresent).isEqualTo(1)
            assertThat(report.toAdd).isEqualTo(1)
            assertThat(report.skippedDrafts).isEqualTo(1)
            assertThat(report.withProblems).isEqualTo(1)
            assertThat(report.problems.filter { it.startsWith("record") }.single()).contains("record 4")
            assertThat(rows(env)).isEqualTo(before)
        }

    @Test
    fun `restore is add-only and idempotent`() =
        timed {
            val env = Env("addonly")
            env.db.messageDao().insertAll((1..5).map { existing(it) })
            val before = rows(env)
            val text =
                xml(
                    *(1..5).map { smsXml(1_700_000_000_000L + it * 1000L, number(it), "existing text $it") }.toTypedArray(),
                    smsXml(1_700_000_100_000L, "+989000000042", "brand new"),
                )

            val first = env.restorer.restore(source(text), now)
            val second = env.restorer.restore(source(text), now)

            assertThat(first.added).isEqualTo(1)
            assertThat(first.alreadyPresent).isEqualTo(5)
            assertThat(second.added).isEqualTo(0)
            assertThat(second.alreadyPresent).isEqualTo(6)
            val after = rows(env)
            assertThat(after).hasSize(6)
            // Existing rows are byte-identical afterwards.
            assertThat(after.filter { it.id in before.map(MessageEntity::id) }).isEqualTo(before)
        }

    @Test
    fun `same second with different text is new, number forms match`() =
        timed {
            val env = Env("rules")
            env.db.messageDao().insert(existing(1, "first text", 1_700_000_001_000L, "+989000000001"))
            val text =
                xml(
                    smsXml(1_700_000_001_000L, "09000000001", "first text"),
                    smsXml(1_700_000_001_000L, "+989000000001", "second text"),
                )

            val report = env.restorer.restore(source(text), now)

            assertThat(report.alreadyPresent).isEqualTo(1)
            assertThat(report.added).isEqualTo(1)
            assertThat(rows(env).map { it.body }).containsExactly("first text", "second text")
        }

    @Test
    fun `without the default-app role messages go to the app only with a marker id`() =
        timed {
            val env = Env("apponly")
            val report = env.restorer.restore(source(xml(smsXml(1_700_000_001_000L, "+989000000001", "hello"))), now)

            assertThat(report.mode).isEqualTo(RestoreMode.APP_ONLY)
            assertThat(report.writtenToPhoneStore).isEqualTo(0)
            assertThat(rows(env).single().systemSmsId).isLessThan(0L)
        }

    @Test
    fun `as the default app messages are inserted into the phone store, never updated or deleted, and no notification is raised`() =
        timed {
            RecordingSmsProvider.install(context)
            val env = Env("default")
            val text =
                xml(
                    smsXml(1_700_000_001_000L, "+989000000001", "hello"),
                    smsXml(1_700_000_002_000L, "+989000000002", "sent one", type = 2),
                )

            val report = env.restorer.restore(source(text), now)

            assertThat(report.mode).isEqualTo(RestoreMode.PHONE_STORE_AND_APP)
            assertThat(report.writtenToPhoneStore).isEqualTo(2)
            assertThat(RecordingSmsProvider.inserts).hasSize(2)
            assertThat(RecordingSmsProvider.deleted).isEmpty()
            assertThat(RecordingSmsProvider.updates).isEmpty()
            assertThat(rows(env).all { (it.systemSmsId ?: 0L) >= 900L }).isTrue()
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            assertThat(shadowOf(nm).allNotifications).isEmpty()
        }

    @Test
    fun `a message already in the phone store is linked, not written again`() =
        timed {
            val roles = shadowOf(context.getSystemService(android.app.role.RoleManager::class.java))
            roles.addAvailableRole(android.app.role.RoleManager.ROLE_SMS)
            roles.addHeldRole(android.app.role.RoleManager.ROLE_SMS)
            LinkingSmsProvider.reset()
            LinkingSmsProvider.rows += listOf(55L, 1_700_000_001_000L, "already in the store", "+989000000001")
            org.robolectric.Robolectric.setupContentProvider(LinkingSmsProvider::class.java, "sms")
            val env = Env("link")
            val text =
                xml(
                    smsXml(1_700_000_001_000L, "+989000000001", "already in the store"),
                    smsXml(1_700_000_002_000L, "+989000000002", "only in the file"),
                )

            val report = env.restorer.restore(source(text), now)

            assertThat(report.added).isEqualTo(2)
            assertThat(report.writtenToPhoneStore).isEqualTo(1)
            assertThat(LinkingSmsProvider.inserts).isEqualTo(1)
            assertThat(rows(env).first { it.body == "already in the store" }.systemSmsId).isEqualTo(55L)
        }

    @Test
    fun `extras re-attach category, the manual choice, archive, bin and failure state`() =
        timed {
            val env = Env("extras")
            val d1 = 1_700_000_001_000L
            val d2 = 1_700_000_002_000L
            val d3 = 1_700_000_003_000L
            val extras =
                extrasFile(
                    MessageExtras(
                        key = ExtrasKey.forSms(d1, "+989000000001", "pick me"),
                        category = "PROMOTIONAL",
                        userCategory = "SPAM",
                        archived = true,
                    ),
                    MessageExtras(key = ExtrasKey.forSms(d2, "+989000000002", "binned"), deletedAt = 1_700_000_500_000L),
                    MessageExtras(key = ExtrasKey.forSms(d3, "+989000000003", "failed out"), sendFailureReason = "NO_SERVICE"),
                )
            val text =
                xml(
                    smsXml(d1, "+989000000001", "pick me"),
                    smsXml(d2, "+989000000002", "binned"),
                    "  <sms protocol=\"0\" address=\"+989000000003\" date=\"$d3\" type=\"2\" subject=\"null\" body=\"failed out\" " +
                        "toa=\"null\" sc_toa=\"null\" service_center=\"null\" read=\"1\" status=\"64\" locked=\"0\" date_sent=\"0\" sub_id=\"-1\" />\n",
                )

            val report = env.restorer.restore(source(text, extras), now)

            assertThat(report.hadExtras).isTrue()
            assertThat(report.extrasApplied).isEqualTo(3)
            val byBody = rows(env).associateBy { it.body }
            assertThat(byBody.getValue("pick me").userCategory).isEqualTo(Category.SPAM)
            assertThat(byBody.getValue("pick me").category).isEqualTo(Category.SPAM)
            assertThat(byBody.getValue("pick me").isArchived).isTrue()
            assertThat(byBody.getValue("binned").deletedAt).isEqualTo(1_700_000_500_000L)
            assertThat(byBody.getValue("failed out").deliveryStatus).isEqualTo(DeliveryStatus.FAILED)
            assertThat(byBody.getValue("failed out").sendFailureReason).isEqualTo("NO_SERVICE")
        }

    @Test
    fun `a binned message in the app is not brought back by a restore`() =
        timed {
            val env = Env("bin")
            env.db.messageDao().insert(
                existing(1, "deleted text", 1_700_000_001_000L, "+989000000001").copy(deletedAt = 1_700_000_900_000L),
            )

            val report = env.restorer.restore(source(xml(smsXml(1_700_000_001_000L, "+989000000001", "deleted text"))), now)

            assertThat(report.added).isEqualTo(0)
            assertThat(rows(env)).hasSize(1)
        }

    @Test
    fun `scheduled messages come back as drafts and a list, never armed, and a second run adds nothing`() =
        timed {
            File(context.filesDir, "restored-scheduled.json").delete()
            val env = Env("sched")
            val future = now + 3_600_000L
            val past = now - 3_600_000L
            val extras =
                extrasFile(
                    MessageExtras(
                        key = ExtrasKey.forScheduled("+989000000001", future, "later"),
                        scheduled = ScheduledExtra("+989000000001", "later", future, future),
                    ),
                    MessageExtras(
                        key = ExtrasKey.forScheduled("+989000000002", past, "too late"),
                        scheduled = ScheduledExtra("+989000000002", "too late", past, past),
                    ),
                )

            // Only a sender that has a conversation gets a draft in it; the other one is only in the list.
            env.restorer.restore(source(xml(smsXml(1_700_000_000_000L, "+989000000001", "hello"))), now)
            val first = env.restorer.restore(source(xml(), extras), now)

            assertThat(first.scheduledRestored).isEqualTo(0)
            assertThat(first.scheduledAsDraft).isEqualTo(2)
            // Nothing is armed: no SCHEDULED row, no alarm, no send path touched.
            assertThat(rows(env).filter { it.deliveryStatus == DeliveryStatus.SCHEDULED }).isEmpty()
            val listed = env.scheduleStore.current()
            assertThat(listed.map { it.body }).containsExactly("later", "too late")
            assertThat(listed.first { it.body == "later" }.scheduledAtMs).isEqualTo(future)
            val drafts =
                (0L..8L).mapNotNull {
                    env.db
                        .draftDao()
                        .forThread(it)
                        ?.text
                }
            assertThat(drafts).containsExactly("later", "too late")
            val second = env.restorer.restore(source(xml(), extras), now)
            assertThat(second.scheduledAsDraft).isEqualTo(0)
            assertThat(second.scheduledAlreadyPresent).isEqualTo(2)
            assertThat(env.scheduleStore.current()).hasSize(2)
        }

    @Test
    fun `cancel in the middle keeps what was added and a second run adds the rest`() =
        timed {
            val env = Env("cancel")
            val text = xml(*(1..250).map { smsXml(1_700_000_000_000L + it * 1000L, number(it), "invented text $it") }.toTypedArray())

            assertThrows(CancellationException::class.java) {
                runBlocking { env.restorer.restore(source(text), now) { throw CancellationException("user cancel") } }
            }
            val kept = rows(env).size
            assertThat(kept).isAtLeast(100)
            assertThat(kept).isLessThan(250)

            val report = env.restorer.restore(source(text), now)
            assertThat(report.added).isEqualTo(250 - kept)
            assertThat(rows(env)).hasSize(250)
        }

    @Test
    fun `a file of the original app restores, drafts are skipped`() =
        timed {
            val env = Env("golden")
            val text =
                checkNotNull(javaClass.classLoader)
                    .getResourceAsStream("backupxml/golden-original-style.xml")!!
                    .readBytes()
                    .toString(Charsets.UTF_8)

            val report = env.restorer.restore(source(text), now)

            assertThat(report.skippedDrafts).isEqualTo(1)
            assertThat(report.smsAdded).isAtLeast(2)
            assertThat(report.mmsAdded).isAtLeast(0)
            assertThat(rows(env)).isNotEmpty()
        }

    @Test
    fun `a file that is not a backup is rejected and a cut file restores what is complete`() =
        timed {
            val env = Env("bad")
            assertThrows(RestoreRejectedException::class.java) {
                runBlocking { env.restorer.restore(source("this is { \"json\": true }"), now) }
            }
            assertThrows(RestoreRejectedException::class.java) {
                runBlocking { env.restorer.restore(source("<calls count=\"0\"></calls>"), now) }
            }
            val full = xml(*(1..4).map { smsXml(1_700_000_000_000L + it * 1000L, number(it), "cut test $it") }.toTypedArray())
            val cut = full.substring(0, full.lastIndexOf("<sms") + 40)

            val report = env.restorer.restore(source(cut), now)

            assertThat(report.truncated).isTrue()
            assertThat(report.added).isEqualTo(3)
            assertThat(report.problems.joinToString()).contains("ends early")
        }

    @Test
    fun `an mms with an attachment round-trips through backup and restore`() =
        timed {
            val src = Env("mms-src")
            val id =
                src.db.messageDao().insert(existing(7, "caption of the picture").copy(mmsStatus = MmsStatus.DOWNLOADED))
            val bytes = ByteArray(5000) { (it * 7).toByte() }
            src.db.attachmentDao().insertAll(
                listOf(AttachmentEntity(messageId = id, mimeType = "image/jpeg", fileName = "0-photo.jpg", sizeBytes = 5000)),
            )
            File(File(context.filesDir, "mms"), id.toString()).apply { mkdirs() }.let { File(it, "0-photo.jpg").writeBytes(bytes) }
            val store = MemoryBackupDocumentStore()
            XmlBackupExporter(src.db, AttachmentStore(context)).export(store, BackupOptions(nowMs = now))
            val xmlName = store.listFileNames().single { it.endsWith(".xml") }
            val extrasName = store.listFileNames().single { it.endsWith(".jsonl") }
            File(context.filesDir, "mms").deleteRecursively()

            val dst = Env("mms-dst")
            val rs = RestoreSource("t", { store.openForRead(xmlName)!! }, { store.openForRead(extrasName)!! })
            val report = dst.restorer.restore(rs, now)
            val again = dst.restorer.restore(rs, now)

            assertThat(report.mmsAdded).isEqualTo(1)
            assertThat(again.added).isEqualTo(0)
            val row = rows(dst).single()
            val att =
                dst.db
                    .attachmentDao()
                    .forMessage(row.id)
                    .single()
            assertThat(att.sizeBytes).isEqualTo(5000L)
            assertThat(AttachmentStore(context).fileFor(row.id, att.fileName).readBytes()).isEqualTo(bytes)
        }

    @Test
    fun `backup then restore into an empty app gives the same date, address and body fingerprint`() =
        timed {
            val src = Env("fp-src")
            src.db.messageDao().insertAll((1..40).map { existing(it, "invented body $it") })
            val store = MemoryBackupDocumentStore()
            XmlBackupExporter(src.db, AttachmentStore(context)).export(store, BackupOptions(nowMs = now))
            val xmlName = store.listFileNames().single { it.endsWith(".xml") }
            val extrasName = store.listFileNames().singleOrNull { it.endsWith(".jsonl") }
            val dst = Env("fp-dst")

            dst.restorer.restore(RestoreSource("t", { store.openForRead(xmlName)!! }, extrasName?.let { { store.openForRead(it)!! } }), now)

            assertThat(rows(dst)).hasSize(40)
            assertThat(fingerprint(rows(dst))).isEqualTo(fingerprint(rows(src)))
        }

    @Test
    fun `the data file brings back accounts, pins, a transaction and a reminder once`() =
        timed {
            val src = Env("data-src")
            val msgId = src.db.messageDao().insert(existing(3, "invented statement text", 1_700_000_003_000L, "+989000000003"))
            src.db.accountDao().insert(
                AccountEntity(accountNumber = "1234", bankName = "Bank Example", type = AccountType.SAVINGS, lastUpdated = now),
            )
            src.db.transactionDao().insert(
                TransactionEntity(
                    amount = 50.0,
                    type = TransactionType.DEBIT,
                    accountNumber = "1234",
                    bankName = "Bank Example",
                    timestamp = 1_700_000_003_000L,
                    rawSmsId = msgId,
                ),
            )
            src.db.reminderDao().insert(ReminderEntity(type = ReminderType.OTHER, dueDate = now, rawSmsId = msgId, createdAt = now))
            src.db.threadPinDao().upsertAll(listOf(ThreadPinEntity("n3", now)))
            val store = MemoryBackupDocumentStore()
            XmlBackupExporter(src.db, AttachmentStore(context)).export(store, BackupOptions(nowMs = now))
            val xmlName = store.listFileNames().single { it.endsWith(".xml") }
            val dataName = "jubudu-data-test.json"
            store.openForWrite(dataName, "application/json")!!.use { BackupDataFile(src.db, json).write(it, now) }

            val dst = Env("data-dst")
            val rs =
                RestoreSource(
                    "t",
                    { store.openForRead(xmlName)!! },
                    null,
                    { store.openForRead(store.listFileNames().single { it.startsWith("jubudu-data") })!! },
                )
            val dry = dst.restorer.dryRun(rs)
            val first = dst.restorer.restore(rs, now)
            val again = dst.restorer.restore(rs, now)

            assertThat(dry.dataInFile).isEqualTo(4)
            assertThat(first.dataAccounts).isEqualTo(1)
            assertThat(first.dataTransactions).isEqualTo(1)
            assertThat(first.dataReminders).isEqualTo(1)
            assertThat(first.dataPins).isEqualTo(1)
            val newId = rows(dst).single().id
            assertThat(dst.db.transactionDao().findByRawSmsId(newId)).isNotNull()
            assertThat(again.dataAccounts + again.dataTransactions + again.dataReminders + again.dataPins).isEqualTo(0)
            assertThat(dst.db.transactionDao().getAll()).hasSize(1)
        }

    @Test
    fun `a file of 20000 messages restores within a memory bound`() =
        timed {
            val env = Env("big")
            val file = tmp.newFile("big.xml")
            file.bufferedWriter().use { w ->
                w.write("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\n<smses count=\"20000\">\n")
                for (i in 1..20_000) w.write(smsXml(1_600_000_000_000L + i * 1000L, number(i), "invented message number $i"))
                w.write("</smses>\n")
            }
            System.gc()
            val rt = Runtime.getRuntime()
            val before = rt.totalMemory() - rt.freeMemory()

            val report = env.restorer.restore(RestoreSource("big", { file.inputStream() }), now)

            System.gc()
            val after = rt.totalMemory() - rt.freeMemory()
            assertThat(report.added).isEqualTo(20_000)
            assertThat(after - before).isLessThan(150L * 1024 * 1024)
        }
}

/** A phone store with rows to find (`_id`, date, body, address) that counts inserts. */
class LinkingSmsProvider : android.content.ContentProvider() {
    override fun onCreate() = true

    override fun query(
        uri: android.net.Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): android.database.Cursor =
        android.database.MatrixCursor(arrayOf("_id", "date", "body", "address")).apply {
            rows.forEach { addRow(it.toTypedArray()) }
        }

    override fun getType(uri: android.net.Uri): String? = null

    override fun insert(
        uri: android.net.Uri,
        values: android.content.ContentValues?,
    ): android.net.Uri {
        inserts++
        return android.net.Uri.parse("content://sms/${900 + inserts}")
    }

    override fun delete(
        uri: android.net.Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ) = 0

    override fun update(
        uri: android.net.Uri,
        values: android.content.ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ) = 0

    companion object {
        val rows = mutableListOf<List<Any>>()
        var inserts = 0

        fun reset() {
            rows.clear()
            inserts = 0
        }
    }
}
