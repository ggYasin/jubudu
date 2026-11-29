package app.jubudu.sms

import android.net.Uri
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.repository.MessageRepository
import app.jubudu.domain.model.Category
import app.jubudu.receiver.SmsReceiver
import app.jubudu.receiver.SmsReceiver.Part
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Safety order of the incoming-SMS path: the provider write comes BEFORE
 * classification (inside ingest), the database stamp, reminders and the
 * notification, and a failure later on cannot undo it or escape the receiver.
 */
@RunWith(RobolectricTestRunner::class)
class IncomingSmsPipelineOrderTest {
    private val calls = mutableListOf<String>()

    private class Boom : RuntimeException("test failure")

    private fun steps(
        failAt: String? = null,
        duplicate: Boolean = false,
    ) = object : IncomingSmsPipeline.Steps {
        private fun step(name: String) {
            calls += name
            if (name == failAt) throw Boom()
        }

        override fun writeInbox(
            sender: String,
            body: String,
            timestampMs: Long,
            sentAtMs: Long?,
        ): Uri? {
            step("writeInbox")
            return Uri.parse("content://sms/inbox/42")
        }

        override fun threadIdOf(uri: Uri): Long? {
            step("threadIdOf")
            return 7L
        }

        override suspend fun ingestIncoming(
            sender: String,
            body: String,
            timestampMs: Long,
            systemSmsId: Long?,
            sentAtMs: Long?,
            providerThreadId: Long?,
        ): MessageRepository.IncomingIngest {
            step("ingestIncoming")
            return MessageRepository.IncomingIngest(
                MessageEntity(
                    id = 5L,
                    threadId = 1L,
                    sender = sender,
                    normalizedSender = sender,
                    body = body,
                    timestamp = timestampMs,
                    category = Category.PERSONAL,
                ),
                duplicate,
            )
        }

        override suspend fun setSubscriptionId(
            messageId: Long,
            subscriptionId: Int,
        ) = step("setSubscriptionId")

        override suspend fun scheduleReminders(messageId: Long) = step("scheduleReminders")

        override suspend fun route(entity: MessageEntity) = step("route")
    }

    private val part = Part("TESTSENDER", "test body", 1_000L)

    @Test
    fun `provider write happens before ingest, database and notification`() =
        runBlocking {
            IncomingSmsPipeline(steps()).deliver(part, subscriptionId = 3)
            assertThat(calls)
                .containsExactly("writeInbox", "threadIdOf", "ingestIncoming", "setSubscriptionId", "scheduleReminders", "route")
                .inOrder()
        }

    @Test
    fun `writeProvider false skips the provider write and thread lookup only`() =
        runBlocking {
            IncomingSmsPipeline(steps()).deliver(part, subscriptionId = 3, writeProvider = false)
            assertThat(calls)
                .containsExactly("ingestIncoming", "setSubscriptionId", "scheduleReminders", "route")
                .inOrder()
        }

    @Test
    fun `classification failure leaves the provider row written and stays inside the isolation`() =
        runBlocking {
            assertFailureIsolated(failAt = "ingestIncoming", expectedCalls = listOf("writeInbox", "threadIdOf", "ingestIncoming"))
        }

    @Test
    fun `routing failure leaves the provider row written and stays inside the isolation`() =
        runBlocking {
            assertFailureIsolated(
                failAt = "route",
                expectedCalls = listOf("writeInbox", "threadIdOf", "ingestIncoming", "setSubscriptionId", "scheduleReminders", "route"),
            )
        }

    private suspend fun assertFailureIsolated(
        failAt: String,
        expectedCalls: List<String>,
    ) {
        val pipeline = IncomingSmsPipeline(steps(failAt = failAt))
        val errors = mutableListOf<Exception>()
        SmsReceiver.processIsolating(
            listOf(part),
            onError = { _, e -> errors += e },
        ) { pipeline.deliver(it, subscriptionId = 3) }
        assertThat(errors).hasSize(1)
        assertThat(errors.single()).isInstanceOf(Boom::class.java)
        assertThat(calls.first()).isEqualTo("writeInbox")
        assertThat(calls).containsExactlyElementsIn(expectedCalls).inOrder()
    }
}
