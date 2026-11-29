package app.jubudu.sms

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * An incoming SMS must never be lost: inside `IncomingSmsPipeline.deliver`
 * the provider write is the first real work, and `SmsReceiver` reaches
 * repository, router and provider writer only through the pipeline.
 * Source-reading test (the receivers need a platform broadcast to run).
 */
class IncomingSmsPipelineConventionTest {
    private fun source(path: String) = File("src/main/kotlin/app/jubudu", path).readText()

    @Test
    fun `only logging and parameter handling precede the provider write in deliver`() {
        val src = source("sms/IncomingSmsPipeline.kt")
        val deliver = src.substring(src.indexOf("suspend fun deliver("))
        val body = deliver.substring(deliver.indexOf(") {") + 3)
        val write = body.indexOf("steps.writeInbox(")
        assertWithMessage("deliver must call steps.writeInbox").that(write).isAtLeast(0)
        val before =
            body
                .substring(0, write)
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("//") }
        // Allowed: the val declaration that holds the write, its if-guard, and Diag logging.
        val allowed =
            before.all { line ->
                line.startsWith("val providerUri") ||
                    line.startsWith("if (writeProvider)") ||
                    line.startsWith("Diag.")
            }
        assertWithMessage("code before the provider write: $before").that(allowed).isTrue()
        for (other in listOf("steps.ingestIncoming(", "steps.setSubscriptionId(", "steps.scheduleReminders(", "steps.route(")) {
            assertThat(body.indexOf(other)).isGreaterThan(write)
        }
    }

    @Test
    fun `the receiver reaches repository, dao, router and provider only through the pipeline`() {
        val src = source("receiver/SmsReceiver.kt")
        val forbidden =
            listOf(
                "messageRepository",
                "MessageRepository",
                "messageDao",
                "incomingMessageRouter",
                "telephonyWriter",
                "reminderAlarmScheduler",
                "TelephonyWriter",
                "ReminderAlarmScheduler",
                "IncomingMessageRouter",
                "MessageDao",
                "writeProvider",
            )
        for (name in forbidden) {
            assertWithMessage("SmsReceiver must not use $name").that(src).doesNotContain(name)
        }
        assertThat(src).contains("incomingSmsPipeline.deliver(")
    }
}
