package app.jubudu.data.db

/**
 * Persisted send lifecycle of an OUTGOING message (null on incoming rows).
 *
 * Transitions, all recorded against the row so they survive restarts:
 *
 * - [SCHEDULED] - written when the user schedules the message for a later
 *   time instead of sending; [app.jubudu.work.MessageScheduler] fires it
 *   into the normal dispatch path at the chosen time (row flips to
 *   [SENDING]). Cancelling a schedule deletes the row - it was never sent.
 * - [SENDING] - written at dispatch by [app.jubudu.sms.SmsSender] /
 *   [app.jubudu.mms.MmsSender].
 * - [SENT] - the platform's sent report came back OK
 *   ([app.jubudu.receiver.SmsSentReceiver] / [app.jubudu.receiver.MmsSentReceiver]),
 *   or - SMS ONLY - no failure was recorded within the result window (see
 *   [app.jubudu.ui.conversation.SentMessageWatcher]). An MMS is never
 *   promoted by time: its single result can take minutes, so only the
 *   receiver's OK may move it off SENDING
 *   ([app.jubudu.ui.conversation.OutgoingSendPolicy]).
 * - [DELIVERED] - a carrier delivery report arrived. Requires the delivery
 *   reports setting to be on AND the carrier to actually send one; a message
 *   is otherwise honestly left at [SENT], never upgraded speculatively.
 * - [FAILED] - the send call threw or the radio reported a failure.
 */
enum class DeliveryStatus { SCHEDULED, SENDING, SENT, DELIVERED, FAILED }
