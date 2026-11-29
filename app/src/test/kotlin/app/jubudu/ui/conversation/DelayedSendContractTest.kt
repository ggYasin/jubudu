package app.jubudu.ui.conversation

import app.jubudu.data.backup.SettingsBackupCatalog
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * Source-level contract for delayed sending (GitHub #40) - the pieces a
 * refactor could silently drop without any behavioural test noticing:
 * the feature stays OFF by default (the maintainer's decision on the
 * issue), the pending snackbar's Cancel action is actually wired (a dead
 * undo action would be data loss), the bar lives exactly as long as the
 * delay, and both preference keys are registered for settings backup.
 */
class DelayedSendContractTest {
    private fun source(path: String): String {
        val file = File("src/main/kotlin/app/jubudu/$path")
        assertWithMessage("missing source file $path").that(file.exists()).isTrue()
        return file.readText()
    }

    @Test
    fun `delayed sending defaults OFF - the maintainer's decision on the issue`() {
        val impl = source("data/prefs/SettingsRepositoryImpl.kt")
        assertThat(impl).contains("it[KEY_DELAYED_SEND_ENABLED] ?: false")
    }

    @Test
    fun `the pending bubble's Cancel and Send now are wired to the ViewModel - never dead buttons (F20)`() {
        // F20 replaced the pending snackbar (and its Indefinite-duration timeout) by a bubble with its own
        // bar, so the contract moved with it: both actions must reach the ViewModel.
        val screen = source("ui/conversation/ConversationScreen.kt")
        assertThat(screen).contains("PendingSendBubbleBar(")
        assertThat(screen).contains("onPendingCancel = { viewModel.cancelDelayedSend(item.id) }")
        assertThat(screen).contains("onPendingSendNow = { viewModel.sendDelayedNow(item.id) }")
        assertThat(screen).doesNotContain("SnackbarDuration.Indefinite")
    }

    @Test
    fun `the bar has a text alternative with the seconds left and two real buttons`() {
        val bar = source("ui/conversation/PendingSendBar.kt")
        assertThat(bar).contains("stateDescription = label")
        assertThat(bar).contains("TextButton(")
        assertThat(bar).contains("onClick = onCancel")
        assertThat(bar).contains("onClick = onSendNow")
        assertThat(bar).contains("ANIMATOR_DURATION_SCALE")
    }

    @Test
    fun `a notification reply is sent at once - there is no place to cancel a delayed one`() {
        val receiver = source("notification/MessageActionReceiver.kt")
        assertThat(receiver).contains("smsSender.send(destination, text)")
        assertThat(receiver).doesNotContain("sendDispatcher")
    }

    @Test
    fun `the setting text says the delay is for the conversation screen and that attachments go at once`() {
        val strings = File("src/main/res/values/strings.xml").readText()
        val line = strings.lines().single { "name=\"settings_delayed_send_summary\"" in it }
        assertThat(line).contains("in the conversation")
        assertThat(line).contains("attachments")
        assertThat(line).contains("notification")
    }

    @Test
    fun `both preference keys are registered for settings backup`() {
        val backedUp = SettingsBackupCatalog.byName.keys
        assertThat(backedUp).contains("delayed_send_enabled")
        assertThat(backedUp).contains("delayed_send_delay")
        // And neither is (contradictorily) excluded.
        assertThat(SettingsBackupCatalog.excludedKeys).containsNoneOf("delayed_send_enabled", "delayed_send_delay")
    }

    @Test
    fun `cancelling restores the ORIGINAL typed text, not the accent-folded wire body`() {
        val dispatcher = source("sms/OutgoingSendDispatcher.kt")
        assertThat(dispatcher).contains("pendingOriginals[messageId] = body")
        assertThat(dispatcher).contains("return persisted?.let { original ?: it }")
        val vm = source("ui/conversation/ConversationViewModel.kt")
        assertThat(vm).contains("val restored = sendDispatcher.cancelDelayed(messageId)")
        assertThat(vm).contains("conversationDraft.restore(restored)")
    }

    @Test
    fun `BOTH compose bars send through the one dispatcher - the composer can never skip the delay again (issue #119)`() {
        val conversation = source("ui/conversation/ConversationViewModel.kt")
        val composer = source("ui/composemsg/ComposeMessageViewModel.kt")
        assertThat(conversation).contains("sendDispatcher.send(destination, body, attachments, chosenSim.value)")
        assertThat(composer).contains("sendDispatcher\n")
        assertThat(composer).contains(".send(current.recipient.trim(), signedBody(current.body), attachments, chosenSim.value)")
        // Neither screen reaches the radio directly for a fresh send any
        // more: the only direct sender calls left are the per-row retries.
        assertThat(composer).doesNotContain("smsSender")
        assertThat(conversation).doesNotContain("smsSender.send(")
        assertThat(conversation).doesNotContain("mmsSender.send(")
        // The delay stays SMS-only: attachments short-circuit to MMS first.
        val dispatcher = source("sms/OutgoingSendDispatcher.kt")
        assertThat(
            dispatcher.indexOf("if (attachments.isNotEmpty())"),
        ).isLessThan(dispatcher.indexOf("settings.delayedSendEnabled.first()"))
    }

    @Test
    fun `the composer's delayed send hands its Cancel bar to the conversation it opens`() {
        val composer = source("ui/composemsg/ComposeMessageViewModel.kt")
        assertThat(composer).contains("ComposerHandOff(delayedMessageId = outcome.messageId)")
        val conversation = source("ui/conversation/ConversationViewModel.kt")
        assertThat(conversation).contains("sendDispatcher.pendingDelaySeconds(messageId)")
        assertThat(conversation).contains("sendEvents.send(SendEvent.Delayed(messageId, seconds))")
    }
}
