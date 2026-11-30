package app.jubudu.domain.delivery

import app.jubudu.domain.delivery.CodeEffect.COPY
import app.jubudu.domain.delivery.CodeEffect.MARK_READ
import app.jubudu.domain.delivery.CodeEffect.NOTIFY
import app.jubudu.domain.delivery.CodeEffect.POPUP
import app.jubudu.domain.model.CodeArrivalMode
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CodeDeliveryTest {
    private fun input(
        kind: CodeKind? = CodeKind.VERIFICATION,
        contact: ContactStatus = ContactStatus.NO,
        mode: CodeArrivalMode = CodeArrivalMode.COPY_AND_NOTIFY,
        neverFromContacts: Boolean = true,
        markRead: Boolean = false,
        muted: Boolean = false,
        neverRetrieve: Boolean = false,
        showing: Boolean = false,
        locked: Boolean = false,
        ageMs: Long = 0L,
        canPost: Boolean = true,
        popupAvailable: Boolean = false,
    ) = CodeDeliveryInput(
        kind,
        contact,
        mode,
        neverFromContacts,
        markRead,
        muted,
        neverRetrieve,
        showing,
        locked,
        ageMs,
        canPost,
        popupAvailable,
    )

    @Test
    fun `copy and notify copies then notifies with the code notification`() {
        val a = CodeDelivery.decide(input())
        assertThat(a.copyToClipboard).isTrue()
        assertThat(a.notification).isEqualTo(CodeNotificationStyle.CODE)
        assertThat(a.popup).isFalse()
        assertThat(a.markRead).isFalse()
        assertThat(a.order).containsExactly(COPY, NOTIFY).inOrder()
    }

    @Test
    fun `copy silently copies and leaves the ordinary notification`() {
        val a = CodeDelivery.decide(input(mode = CodeArrivalMode.COPY_SILENT))
        assertThat(a.copyToClipboard).isTrue()
        assertThat(a.notification).isEqualTo(CodeNotificationStyle.NORMAL)
        assertThat(a.order).containsExactly(COPY, NOTIFY).inOrder()
    }

    @Test
    fun `popup mode requests the popup, falls back to the heads-up and does not copy by itself`() {
        val a = CodeDelivery.decide(input(mode = CodeArrivalMode.POPUP))
        assertThat(a.copyToClipboard).isFalse()
        assertThat(a.notification).isEqualTo(CodeNotificationStyle.HEADS_UP)
        assertThat(a.popup).isTrue()
        assertThat(a.order).containsExactly(NOTIFY, POPUP).inOrder()
    }

    @Test
    fun `popup mode with the overlay available posts no notification and marks read`() {
        val a = CodeDelivery.decide(input(mode = CodeArrivalMode.POPUP, popupAvailable = true, markRead = true, canPost = false))
        assertThat(a.notification).isEqualTo(CodeNotificationStyle.NONE)
        assertThat(a.popup).isTrue()
        assertThat(a.order).containsExactly(MARK_READ, POPUP).inOrder()
    }

    @Test
    fun `popup mode on a locked device keeps the heads-up fallback`() {
        val a = CodeDelivery.decide(input(mode = CodeArrivalMode.POPUP, popupAvailable = true, locked = true))
        assertThat(a.notification).isEqualTo(CodeNotificationStyle.HEADS_UP)
        assertThat(a.popup).isFalse()
    }

    @Test
    fun `off mode handles nothing`() {
        val a = CodeDelivery.decide(input(mode = CodeArrivalMode.OFF, markRead = true))
        assertThat(a.codeHandled).isFalse()
        assertThat(a.copyToClipboard).isFalse()
        assertThat(a.markRead).isFalse()
        assertThat(a.notification).isEqualTo(CodeNotificationStyle.NORMAL)
        assertThat(a.order).containsExactly(NOTIFY)
    }

    @Test
    fun `no code or a non verification code means ordinary delivery`() {
        for (kind in listOf(null, CodeKind.OTHER)) {
            val a = CodeDelivery.decide(input(kind = kind, markRead = true))
            assertThat(a.codeHandled).isFalse()
            assertThat(a.copyToClipboard).isFalse()
            assertThat(a.markRead).isFalse()
            assertThat(a.notification).isEqualTo(CodeNotificationStyle.NORMAL)
        }
    }

    @Test
    fun `contact tri-state with never from contacts on`() {
        assertThat(CodeDelivery.decide(input(contact = ContactStatus.YES)).codeHandled).isFalse()
        assertThat(CodeDelivery.decide(input(contact = ContactStatus.NO)).codeHandled).isTrue()
        // Without the contacts permission the sender counts as not a contact.
        assertThat(CodeDelivery.decide(input(contact = ContactStatus.UNKNOWN)).codeHandled).isTrue()
    }

    @Test
    fun `a contact is handled when never from contacts is off`() {
        val a = CodeDelivery.decide(input(contact = ContactStatus.YES, neverFromContacts = false))
        assertThat(a.codeHandled).isTrue()
        assertThat(a.copyToClipboard).isTrue()
    }

    @Test
    fun `never retrieve from this conversation wins over every mode`() {
        for (mode in CodeArrivalMode.entries) {
            val a = CodeDelivery.decide(input(mode = mode, neverRetrieve = true, markRead = true))
            assertThat(a.codeHandled).isFalse()
            assertThat(a.copyToClipboard).isFalse()
            assertThat(a.popup).isFalse()
            assertThat(a.markRead).isFalse()
        }
    }

    @Test
    fun `muted sender still gets the code actions but no ordinary notification`() {
        val notify = CodeDelivery.decide(input(muted = true))
        assertThat(notify.copyToClipboard).isTrue()
        assertThat(notify.notification).isEqualTo(CodeNotificationStyle.CODE)
        val silent = CodeDelivery.decide(input(muted = true, mode = CodeArrivalMode.COPY_SILENT))
        assertThat(silent.copyToClipboard).isTrue()
        assertThat(silent.notification).isEqualTo(CodeNotificationStyle.NONE)
        assertThat(silent.order).containsExactly(COPY)
        val popup = CodeDelivery.decide(input(muted = true, mode = CodeArrivalMode.POPUP))
        assertThat(popup.popup).isTrue()
        assertThat(popup.notification).isEqualTo(CodeNotificationStyle.HEADS_UP)
    }

    @Test
    fun `muted sender without a handled code gets nothing`() {
        val a = CodeDelivery.decide(input(muted = true, kind = null))
        assertThat(a.notification).isEqualTo(CodeNotificationStyle.NONE)
        assertThat(a.order).isEmpty()
        val contact = CodeDelivery.decide(input(muted = true, contact = ContactStatus.YES))
        assertThat(contact.notification).isEqualTo(CodeNotificationStyle.NONE)
    }

    @Test
    fun `mark read runs between the copy and the notification`() {
        val a = CodeDelivery.decide(input(markRead = true))
        assertThat(a.markRead).isTrue()
        assertThat(a.order).containsExactly(COPY, MARK_READ, NOTIFY).inOrder()
        val popup = CodeDelivery.decide(input(markRead = true, mode = CodeArrivalMode.POPUP))
        assertThat(popup.order).containsExactly(MARK_READ, NOTIFY, POPUP).inOrder()
        val silentMuted = CodeDelivery.decide(input(markRead = true, mode = CodeArrivalMode.COPY_SILENT, muted = true))
        assertThat(silentMuted.order).containsExactly(COPY, MARK_READ).inOrder()
    }

    @Test
    fun `app showing the conversation gets no notification and no popup but the copy`() {
        for (mode in listOf(CodeArrivalMode.COPY_SILENT, CodeArrivalMode.COPY_AND_NOTIFY, CodeArrivalMode.POPUP)) {
            val a = CodeDelivery.decide(input(mode = mode, showing = true, markRead = true))
            assertThat(a.copyToClipboard).isTrue()
            assertThat(a.notification).isEqualTo(CodeNotificationStyle.NONE)
            assertThat(a.popup).isFalse()
            assertThat(a.order).containsExactly(COPY, MARK_READ).inOrder()
        }
    }

    @Test
    fun `locked device does not request the popup, the heads-up stands in`() {
        val a = CodeDelivery.decide(input(mode = CodeArrivalMode.POPUP, locked = true))
        assertThat(a.popup).isFalse()
        assertThat(a.notification).isEqualTo(CodeNotificationStyle.HEADS_UP)
        assertThat(CodeDelivery.decide(input(locked = true)).order).containsExactly(COPY, NOTIFY).inOrder()
    }

    @Test
    fun `every combination keeps the invariants`() {
        var count = 0
        for (kind in listOf(null, CodeKind.VERIFICATION, CodeKind.OTHER)) {
            for (contact in ContactStatus.entries) {
                for (mode in CodeArrivalMode.entries) {
                    for (bits in 0 until 256) {
                        val never = bits and 1 != 0
                        val mark = bits and 2 != 0
                        val muted = bits and 4 != 0
                        val nr = bits and 8 != 0
                        val show = bits and 16 != 0
                        val lock = bits and 32 != 0
                        val stale = bits and 64 != 0
                        val canPost = bits and 128 != 0
                        val age = if (stale) CodeDelivery.FRESH_CODE_MS + 1 else CodeDelivery.FRESH_CODE_MS
                        val a =
                            CodeDelivery.decide(
                                CodeDeliveryInput(kind, contact, mode, never, mark, muted, nr, show, lock, age, canPost),
                            )
                        count++
                        // Order lists exactly the effects that apply, in the fixed relative order.
                        assertThat(a.order).containsNoDuplicates()
                        assertThat(a.order.contains(COPY)).isEqualTo(a.copyToClipboard)
                        assertThat(a.order.contains(MARK_READ)).isEqualTo(a.markRead)
                        assertThat(a.order.contains(POPUP)).isEqualTo(a.popup)
                        assertThat(a.order.contains(NOTIFY)).isEqualTo(a.notification != CodeNotificationStyle.NONE)
                        assertThat(a.order).isInOrder(compareBy<CodeEffect> { it.ordinal })
                        // Mark read only with the setting and a handled code, and never alone.
                        if (a.markRead) {
                            assertThat(mark).isTrue()
                            assertThat(a.codeHandled).isTrue()
                            val codeNote = a.notification == CodeNotificationStyle.CODE || a.notification == CodeNotificationStyle.HEADS_UP
                            assertThat(a.copyToClipboard || (codeNote && canPost)).isTrue()
                        }
                        // An old code is only an ordinary old message.
                        if (stale) assertThat(a.codeHandled).isFalse()
                        // Nothing code-like for an unhandled message.
                        if (!a.codeHandled) {
                            assertThat(a.copyToClipboard || a.popup || a.markRead).isFalse()
                            assertThat(a.notification).isAnyOf(CodeNotificationStyle.NORMAL, CodeNotificationStyle.NONE)
                        }
                        // Mute never silences the code: handled + not showing + not silent mode keeps a notification.
                        if (a.codeHandled && muted && !show && mode != CodeArrivalMode.COPY_SILENT) {
                            assertThat(a.notification).isNotEqualTo(CodeNotificationStyle.NONE)
                        }
                        // A muted sender never gets the ordinary notification for a code message.
                        if (a.codeHandled && muted) assertThat(a.notification).isNotEqualTo(CodeNotificationStyle.NORMAL)
                        // The contact rule only bites with the switch on.
                        if (!never && kind == CodeKind.VERIFICATION && mode != CodeArrivalMode.OFF && !nr && !stale) {
                            assertThat(a.codeHandled).isTrue()
                        }
                    }
                }
            }
        }
        assertThat(count).isEqualTo(3 * 3 * 4 * 256)
    }

    @Test
    fun `a stale code gets no copy, popup, code notification or mark read`() {
        for (mode in CodeArrivalMode.entries) {
            val a = CodeDelivery.decide(input(mode = mode, markRead = true, ageMs = CodeDelivery.FRESH_CODE_MS + 1))
            assertThat(a.codeHandled).isFalse()
            assertThat(a.copyToClipboard).isFalse()
            assertThat(a.popup).isFalse()
            assertThat(a.markRead).isFalse()
            assertThat(a.notification).isEqualTo(CodeNotificationStyle.NORMAL)
        }
        val muted = CodeDelivery.decide(input(muted = true, ageMs = CodeDelivery.FRESH_CODE_MS + 1))
        assertThat(muted.order).isEmpty()
    }

    @Test
    fun `a code from seconds ago and one exactly at the limit are fresh, a skewed future one too`() {
        for (age in listOf(5_000L, CodeDelivery.FRESH_CODE_MS, -60_000L)) {
            assertThat(CodeDelivery.decide(input(ageMs = age)).copyToClipboard).isTrue()
        }
    }

    @Test
    fun `mark read does not apply when the code notification cannot be posted and nothing was copied`() {
        val a = CodeDelivery.decide(input(mode = CodeArrivalMode.POPUP, markRead = true, canPost = false))
        assertThat(a.markRead).isFalse()
        val b = CodeDelivery.decide(input(mode = CodeArrivalMode.POPUP, markRead = true, canPost = true))
        assertThat(b.markRead).isTrue()
        // A copy alone is enough.
        assertThat(CodeDelivery.decide(input(markRead = true, canPost = false)).markRead).isTrue()
    }
}
