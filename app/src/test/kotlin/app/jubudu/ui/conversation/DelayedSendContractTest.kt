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
    fun `the composer's Undo and Send now are wired to the ViewModel - never dead buttons (F20, Textra-style)`() {
        // The countdown moved from the bubble to the composer (Textra): the fill, Undo and Send-now act on
        // the conversation's whole waiting batch.
        val screen = source("ui/conversation/ConversationScreen.kt")
        assertThat(screen).contains("onUndo = viewModel::undoPendingBatch")
        assertThat(screen).contains("onSendNow = viewModel::sendPendingBatchNow")
        assertThat(screen).doesNotContain("SnackbarDuration.Indefinite")
        val bar = source("ui/components/MessageComposerBar.kt")
        assertThat(bar).contains("readOnly = pendingSend != null")
        assertThat(bar).contains("onClick = pendingSend?.onSendNow ?: onSend")
    }

    @Test
    fun `the Undo row says the seconds left, has a real spoken button, and respects reduced motion`() {
        val row = source("ui/components/ComposerPendingSend.kt")
        assertThat(row).contains("R.plurals.delayed_send_bar_label")
        assertThat(row).contains("FilledIconButton(onClick = onUndo")
        assertThat(row).contains("R.string.delayed_send_bar_cancel_description")
        assertThat(row).contains("ANIMATOR_DURATION_SCALE")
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
