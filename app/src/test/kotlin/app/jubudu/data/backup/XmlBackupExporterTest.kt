package app.jubudu.data.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.jubudu.data.backup.xml.JubuduExtrasReader
import app.jubudu.data.backup.xml.MessageExtras
import app.jubudu.data.backup.xml.SmsBackupXmlReader
import app.jubudu.data.backup.xml.XmlMms
import app.jubudu.data.backup.xml.XmlSms
import app.jubudu.data.db.AttachmentEntity
import app.jubudu.data.db.DeliveryStatus
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.model.BackupKeep
import app.jubudu.domain.model.Category
import app.jubudu.mms.AttachmentStore
import app.jubudu.testing.MemoryBackupDocumentStore
import app.jubudu.work.DirectoryBackupDocumentStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.OutputStream

/**
 * The exporter against an in-memory Room database and an in-memory (or temp-directory) document
 * store. Every test body runs under [timed]: a hang fails after two minutes instead of stalling
 * the run (a JUnit Timeout rule does not mix with the Robolectric sandbox thread, so the timeout
 * is on the coroutine side).
 */
@RunWith(RobolectricTestRunner::class)
class XmlBackupExporterTest {
    private lateinit var context: Context
    private lateinit var db: JubuduDatabase
    private lateinit var exporter: XmlBackupExporter
    private lateinit var store: MemoryBackupDocumentStore
    private val now = 1_790_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, JubuduDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        exporter = XmlBackupExporter(db, AttachmentStore(context))
        store = MemoryBackupDocumentStore()
        File(context.filesDir, "mms").deleteRecursively()
    }

    @After
    fun tearDown() {
        db.close()
        File(context.filesDir, "mms").deleteRecursively()
    }

    private fun timed(block: suspend () -> Unit) = runBlocking { withTimeout(120_000) { block() } }

    private fun sms(
        i: Int,
        body: String = "invented text $i",
        incoming: Boolean = true,
        deletedAt: Long? = null,
        status: DeliveryStatus? = null,
        category: Category = Category.PERSONAL,
        timestamp: Long = 1_700_000_000_000L + i * 1000L,
    ) = MessageEntity(
        threadId = 1L,
        sender = "+98900000" + (1000 + i % 9000).toString().padStart(4, '0'),
        normalizedSender = "9000001",
        body = body,
        timestamp = timestamp,
        category = category,
        isOutgoing = !incoming,
        deletedAt = deletedAt,
        deliveryStatus = status,
    )

    private suspend fun mmsWithAttachment(
        size: Int,
        writeFile: Boolean = true,
        fileName: String = "0-photo.jpg",
    ): Long {
        val id =
            db.messageDao().insert(
                sms(900, body = "caption of the picture").copy(mmsStatus = app.jubudu.data.db.MmsStatus.DOWNLOADED),
            )
        val row = AttachmentEntity(messageId = id, mimeType = "image/jpeg", fileName = fileName, sizeBytes = size.toLong())
        db.attachmentDao().insertAll(listOf(row))
        if (writeFile) {
            val dir = File(File(context.filesDir, "mms"), id.toString()).apply { mkdirs() }
            File(dir, fileName).writeBytes(ByteArray(size) { (it * 7).toByte() })
        }
        return id
    }

    private fun readBack(name: String): Pair<List<Any>, Int?> {
        val bytes = store.documents.getValue(name).toByteArray()
        val reader = SmsBackupXmlReader(bytes.inputStream(), dataSink = { _ -> DiscardingStream })
        val records = reader.records().toList()
        assertThat(reader.error).isNull()
        return records to reader.header?.count
    }

    private object DiscardingStream : OutputStream() {
        override fun write(b: Int) = Unit
    }

    private fun extras(name: String): List<MessageExtras> {
        val bytes = store.documents.getValue(name).toByteArray()
        val reader = JubuduExtrasReader(bytes.inputStream())
        val entries = reader.entries().toList()
        assertThat(reader.problems).isEmpty()
        return entries
    }

    private fun xmlName() = BackupFileNames.xmlFile(BackupFileNames.xmlBase(now))

    private fun extrasName() = BackupFileNames.extrasFile(BackupFileNames.xmlBase(now))

    @Test
    fun `writes sms and mms with attachment bytes, the extras file and no temporary file`() =
        timed {
            db.messageDao().insertAll((1..3).map { sms(it, category = Category.IMPORTANT) })
            mmsWithAttachment(size = 5000)

            val outcome = exporter.export(store, BackupOptions(nowMs = now))

            assertThat(outcome.fileName).isEqualTo(xmlName())
            assertThat(outcome.messages).isEqualTo(4)
            assertThat(outcome.verified).isTrue()
            assertThat(outcome.sizeBytes).isGreaterThan(0)
            assertThat(store.listFileNames()).containsExactly(xmlName(), extrasName())
            val (records, count) = readBack(xmlName())
            assertThat(count).isEqualTo(4)
            assertThat(records.filterIsInstance<XmlSms>()).hasSize(3)
            val mms = records.filterIsInstance<XmlMms>().single()
            assertThat(mms.parts.any { it.dataLength == 5000L }).isTrue()
            // Categories travel in the extras (the XML cannot carry them).
            assertThat(extras(extrasName()).count { it.category == "IMPORTANT" }).isEqualTo(3)
        }

    @Test
    fun `binned messages are included with their bin state in the extras, unless switched off`() =
        timed {
            db.messageDao().insertAll(listOf(sms(1), sms(2, deletedAt = 1_700_000_500_000L)))

            val withBin = exporter.export(store, BackupOptions(nowMs = now, includeBin = true))
            assertThat(withBin.messages).isEqualTo(2)
            assertThat(extras(extrasName()).mapNotNull { it.deletedAt }).containsExactly(1_700_000_500_000L)

            store.documents.clear()
            val without = exporter.export(store, BackupOptions(nowMs = now, includeBin = false))
            assertThat(without.messages).isEqualTo(1)
            assertThat(extras(extrasName()).mapNotNull { it.deletedAt }).isEmpty()
        }

    @Test
    fun `scheduled messages are left out of the xml, counted, and carried in the extras`() =
        timed {
            db.messageDao().insertAll(
                listOf(
                    sms(1),
                    sms(2, incoming = false, status = DeliveryStatus.SCHEDULED).copy(scheduledAt = 1_800_000_000_000L),
                ),
            )

            val outcome = exporter.export(store, BackupOptions(nowMs = now))

            assertThat(outcome.messages).isEqualTo(1)
            assertThat(outcome.skippedScheduled).isEqualTo(1)
            assertThat(readBack(xmlName()).second).isEqualTo(1)
            assertThat(extras(extrasName()).count { it.scheduled != null }).isEqualTo(1)
        }

    @Test
    fun `attachments off writes the mms without file bytes`() =
        timed {
            mmsWithAttachment(size = 4000)

            exporter.export(store, BackupOptions(nowMs = now, includeAttachments = false))

            val mms = readBack(xmlName()).first.filterIsInstance<XmlMms>().single()
            assertThat(mms.parts.none { it.hasData && it.dataLength > 0 }).isTrue()
        }

    @Test
    fun `an attachment file that is gone does not fail the backup, it is counted`() =
        timed {
            mmsWithAttachment(size = 4000, writeFile = false)

            val outcome = exporter.export(store, BackupOptions(nowMs = now))

            assertThat(outcome.missingAttachments).isEqualTo(1)
            assertThat(outcome.messages).isEqualTo(1)
        }

    @Test
    fun `an old otp is left out when a cutoff is given`() =
        timed {
            db.messageDao().insertAll(
                listOf(
                    sms(1, category = Category.OTP, timestamp = 1_000L),
                    sms(2, category = Category.OTP, timestamp = 9_000L),
                    sms(3, category = Category.PERSONAL, timestamp = 1_000L),
                ),
            )

            val outcome = exporter.export(store, BackupOptions(nowMs = now, otpCutoffMs = 5_000L))

            assertThat(outcome.messages).isEqualTo(2)
        }

    @Test
    fun `bodies with newlines, quotes and controls read back and verify`() =
        timed {
            db.messageDao().insertAll(
                listOf(
                    sms(1, body = "line one\nline two \"quoted\" <tag> & more\r\nend"),
                    sms(2, body = "control \u0001 char and emoji 😀 and null"),
                    sms(3, body = "null"),
                ),
            )

            val outcome = exporter.export(store, BackupOptions(nowMs = now))

            assertThat(outcome.verified).isTrue()
            assertThat(outcome.messages).isEqualTo(3)
        }

    @Test
    fun `a message count that changes while writing is repeated`() =
        timed {
            db.messageDao().insertAll((1..250).map { sms(it) })
            var calls = 0

            val outcome =
                exporter.export(store, BackupOptions(nowMs = now)) { _, _ ->
                    // After the first page of the first attempt one row disappears.
                    if (++calls == 1) db.messageDao().deleteById(250L)
                }

            assertThat(outcome.messages).isEqualTo(249)
            assertThat(calls).isGreaterThan(2)
            assertThat(store.listFileNames()).containsExactly(xmlName(), extrasName())
        }

    // ---- atomicity ------------------------------------------------------------------------

    private fun oldBackup(stamp: String) {
        store.documents["jubudu-sms-$stamp.xml"] = java.io.ByteArrayOutputStream().apply { write("old".toByteArray()) }
        store.documents["jubudu-sms-$stamp.jubudu-extras.jsonl"] = java.io.ByteArrayOutputStream().apply { write("old".toByteArray()) }
    }

    private fun assertOnlyOldBackups(vararg stamps: String) {
        val expected = stamps.flatMap { listOf("jubudu-sms-$it.xml", "jubudu-sms-$it.jubudu-extras.jsonl") }
        assertThat(store.listFileNames()).containsExactlyElementsIn(expected)
        stamps.forEach { assertThat(store.text("jubudu-sms-$it.xml")).isEqualTo("old") }
    }

    @Test
    fun `a write error leaves no partial file and keeps the old backups`() =
        timed {
            oldBackup("20200101000000")
            db.messageDao().insertAll((1..50).map { sms(it) })
            store.failWriteAfterBytes = 2000
            store.failWriteOf = { it.endsWith(".xml.tmp") }

            val e = assertThrows(BackupExportException::class.java) { runBlocking { exporter.export(store, BackupOptions(nowMs = now)) } }

            assertThat(e.failure).isEqualTo(BackupFailure.WRITE_FAILED)
            assertOnlyOldBackups("20200101000000")
        }

    @Test
    fun `a read-back that differs fails the backup and removes everything`() =
        timed {
            oldBackup("20200101000000")
            db.messageDao().insertAll((1..5).map { sms(it, body = "invented text $it") })
            // One body of the written file reads back changed: same size, different content.
            store.readTransform = { name, bytes ->
                if (name.endsWith(".xml.tmp")) {
                    String(bytes, Charsets.UTF_8).replace("invented text 3", "invented text 4").toByteArray()
                } else {
                    bytes
                }
            }

            val e = assertThrows(BackupExportException::class.java) { runBlocking { exporter.export(store, BackupOptions(nowMs = now)) } }

            assertThat(e.failure).isEqualTo(BackupFailure.VERIFY_FAILED)
            assertOnlyOldBackups("20200101000000")
        }

    @Test
    fun `a short read-back fails the backup`() =
        timed {
            db.messageDao().insertAll((1..5).map { sms(it) })
            store.readTransform = { name, bytes -> if (name.endsWith(".xml.tmp")) bytes.copyOf(bytes.size - 200) else bytes }

            val e = assertThrows(BackupExportException::class.java) { runBlocking { exporter.export(store, BackupOptions(nowMs = now)) } }

            assertThat(e.failure).isEqualTo(BackupFailure.VERIFY_FAILED)
            assertThat(store.listFileNames()).isEmpty()
        }

    @Test
    fun `a failed rename of the xml removes the already renamed extras and keeps old backups`() =
        timed {
            oldBackup("20200101000000")
            db.messageDao().insertAll((1..3).map { sms(it) })
            store.failRenameOf += xmlName() + BackupFileNames.TEMP_SUFFIX

            val e = assertThrows(BackupExportException::class.java) { runBlocking { exporter.export(store, BackupOptions(nowMs = now)) } }

            assertThat(e.failure).isEqualTo(BackupFailure.RENAME_FAILED)
            assertOnlyOldBackups("20200101000000")
        }

    @Test
    fun `a failed rename of the extras removes the temporary files`() =
        timed {
            db.messageDao().insertAll((1..3).map { sms(it) })
            store.failRenameOf += extrasName() + BackupFileNames.TEMP_SUFFIX

            assertThrows(BackupExportException::class.java) { runBlocking { exporter.export(store, BackupOptions(nowMs = now)) } }

            assertThat(store.listFileNames()).isEmpty()
        }

    @Test
    fun `an unavailable folder fails without leaving anything`() =
        timed {
            db.messageDao().insertAll((1..3).map { sms(it) })
            store.available = false

            val e = assertThrows(BackupExportException::class.java) { runBlocking { exporter.export(store, BackupOptions(nowMs = now)) } }

            assertThat(e.failure).isEqualTo(BackupFailure.FOLDER_UNAVAILABLE)
            store.available = true
            assertThat(store.listFileNames()).isEmpty()
        }

    @Test
    fun `a temporary file of a killed run is removed at the next run, finished backups stay`() =
        timed {
            oldBackup("20200101000000")
            store.documents["jubudu-sms-20200202020202.xml.tmp"] = java.io.ByteArrayOutputStream()
            db.messageDao().insertAll((1..2).map { sms(it) })

            exporter.export(store, BackupOptions(nowMs = now))

            assertThat(store.listFileNames().none { it.endsWith(".tmp") }).isTrue()
            assertThat(store.listFileNames()).contains("jubudu-sms-20200101000000.xml")
        }

    // ---- pruning --------------------------------------------------------------------------

    private fun stamps() = listOf("20200101000000", "20210101000000", "20220101000000", "20230101000000", "20240101000000")

    @Test
    fun `pruning counts the xml and its extras as one backup and keeps the newest`() {
        stamps().forEach { oldBackup(it) }
        store.documents["unrelated.txt"] = java.io.ByteArrayOutputStream()

        val deleted = exporter.prune(store, BackupKeep.KEEP_2)

        assertThat(deleted).containsExactly(
            "jubudu-sms-20200101000000.xml",
            "jubudu-sms-20210101000000.xml",
            "jubudu-sms-20220101000000.xml",
        )
        assertThat(store.listFileNames()).containsExactly(
            "jubudu-sms-20230101000000.xml",
            "jubudu-sms-20230101000000.jubudu-extras.jsonl",
            "jubudu-sms-20240101000000.xml",
            "jubudu-sms-20240101000000.jubudu-extras.jsonl",
            "unrelated.txt",
        )
    }

    @Test
    fun `pruning never deletes the protected newest verified backup, even when it sorts oldest`() {
        stamps().forEach { oldBackup(it) }

        exporter.prune(store, BackupKeep.KEEP_2, protect = "jubudu-sms-20200101000000.xml")

        assertThat(store.listFileNames()).contains("jubudu-sms-20200101000000.xml")
        assertThat(store.listFileNames()).contains("jubudu-sms-20240101000000.xml")
    }

    @Test
    fun `keeping all deletes nothing, and an orphan extras file is cleaned`() {
        stamps().forEach { oldBackup(it) }
        store.documents["jubudu-sms-20190101000000.jubudu-extras.jsonl"] = java.io.ByteArrayOutputStream()

        exporter.prune(store, BackupKeep.ALL)

        assertThat(store.listFileNames()).hasSize(stamps().size * 2)
        assertThat(store.listFileNames()).doesNotContain("jubudu-sms-20190101000000.jubudu-extras.jsonl")
    }

    @Test
    fun `an export prunes to the chosen count`() =
        timed {
            stamps().forEach { oldBackup(it) }
            db.messageDao().insertAll((1..2).map { sms(it) })

            exporter.export(store, BackupOptions(nowMs = now), BackupKeep.KEEP_3)

            val xmls = store.listFileNames().filter { it.endsWith(".xml") }
            assertThat(xmls).hasSize(3)
            assertThat(xmls).contains(xmlName())
        }

    // ---- memory ---------------------------------------------------------------------------

    @Test
    fun `twenty thousand messages and a large attachment stream through bounded writes`() =
        timed {
            val dir = File(context.cacheDir, "export-bound").apply { deleteRecursively() }
            val disk = DirectoryBackupDocumentStore(dir)
            val largest = IntArray(1)
            var total = 0L
            val counting =
                object : app.jubudu.work.BackupDocumentStore by disk {
                    override fun openForWrite(
                        fileName: String,
                        mimeType: String,
                    ): OutputStream? {
                        val inner = disk.openForWrite(fileName, mimeType) ?: return null
                        return object : OutputStream() {
                            override fun write(b: Int) {
                                total++
                                inner.write(b)
                            }

                            override fun write(
                                b: ByteArray,
                                off: Int,
                                len: Int,
                            ) {
                                if (len > largest[0]) largest[0] = len
                                total += len
                                inner.write(b, off, len)
                            }

                            override fun close() = inner.close()
                        }
                    }
                }
            for (start in 0 until 20_000 step 2_000) {
                db.messageDao().insertAll((start until start + 2_000).map { sms(it % 8000, body = "invented generated text number $it") })
            }
            mmsWithAttachment(size = 3 * 1024 * 1024)

            val outcome = exporter.export(counting, BackupOptions(nowMs = now))

            assertThat(outcome.messages).isEqualTo(20_001)
            assertThat(total).isGreaterThan(4_000_000L)
            // Nothing is written in one piece of the size of the data: the 3 MB file and the
            // 20,000 records go out through the writer's fixed buffers.
            assertThat(largest[0]).isAtMost(64 * 1024)
            dir.deleteRecursively()
        }

    @Test
    fun `one unreadable attachment is skipped and counted, the backup still completes and verifies`() =
        timed {
            db.messageDao().insertAll((1..2).map { sms(it) })
            val id = mmsWithAttachment(size = 3000)
            val file = File(File(File(context.filesDir, "mms"), id.toString()), "0-photo.jpg")
            file.setReadable(false)
            // Running as root (some CI images) can still read it: then there is nothing to skip.
            org.junit.Assume.assumeFalse(file.canRead())

            val outcome = exporter.export(store, BackupOptions(nowMs = now))

            assertThat(outcome.verified).isTrue()
            assertThat(outcome.missingAttachments).isEqualTo(1)
            assertThat(outcome.messages).isEqualTo(3)
            val mms = readBack(xmlName()).first.filterIsInstance<XmlMms>().single()
            assertThat(mms.parts.none { it.dataLength > 0 }).isTrue()
        }

    @Test
    fun `two backups in the same second get distinct names and both are kept`() =
        timed {
            db.messageDao().insertAll((1..2).map { sms(it) })

            val first = exporter.export(store, BackupOptions(nowMs = now), BackupKeep.ALL)
            val second = exporter.export(store, BackupOptions(nowMs = now), BackupKeep.ALL)

            assertThat(first.fileName).isEqualTo(xmlName())
            assertThat(second.fileName).isNotEqualTo(first.fileName)
            assertThat(store.listFileNames().filter { BackupFileNames.xmlBaseOf(it) != null }).hasSize(2)
            assertThat(store.listFileNames().filter { it.endsWith(".tmp") }).isEmpty()
        }
}
