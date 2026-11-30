package app.jubudu.sms

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import app.jubudu.data.repository.SenderNormalizer
import app.jubudu.data.repository.SqliteChunker
import app.jubudu.data.repository.SystemSmsDeleter
import app.jubudu.data.repository.SystemSmsReadWriter
import app.jubudu.data.repository.SystemSmsReinserter
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import app.jubudu.diagnostics.DiagField.Companion.flag
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Writes messages into the system SMS provider (`content://sms`).
 *
 * A default SMS app is responsible for persisting incoming and outgoing
 * messages to the platform provider so other apps (and a future default app)
 * can see them. All writes are no-ops when Jubudu is not the default app,
 * because only the default app may write to the provider.
 */
@Singleton
class TelephonyWriter
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val deleteGuard: ProviderDeleteGuard = ProviderDeleteGuard.ALWAYS_KEEP,
    ) : SystemSmsDeleter,
        SystemSmsReadWriter,
        SystemSmsReinserter {
        /**
         * Inserts a received message into the inbox. Returns the row uri, or
         * null. [timestampMs] is when this device received it (`DATE`);
         * [dateSentMs] is the sender's network timestamp (`DATE_SENT`) -
         * the same split AOSP's telephony stack writes, so other SMS apps
         * that read the row see both. Written only when known; the provider
         * keeps its 0 default otherwise.
         */
        fun writeInbox(
            sender: String,
            body: String,
            timestampMs: Long,
            dateSentMs: Long? = null,
            subscriptionId: Int? = null,
        ): Uri? =
            insert(
                Telephony.Sms.Inbox.CONTENT_URI,
                ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, sender)
                    put(Telephony.Sms.BODY, body)
                    put(Telephony.Sms.DATE, timestampMs)
                    if (dateSentMs != null) put(Telephony.Sms.DATE_SENT, dateSentMs)
                    // A6: which SIM received it, for other apps and a later reinstall.
                    if (subscriptionId != null) put("sub_id", subscriptionId)
                    put(Telephony.Sms.READ, 0)
                    put(Telephony.Sms.SEEN, 0)
                },
            )

        /** Inserts an outgoing message into the sent box. Returns the row uri, or null. */
        fun writeSent(
            destination: String,
            body: String,
            timestampMs: Long,
        ): Uri? =
            insert(
                Telephony.Sms.Sent.CONTENT_URI,
                ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, destination)
                    put(Telephony.Sms.BODY, body)
                    put(Telephony.Sms.DATE, timestampMs)
                    put(Telephony.Sms.READ, 1)
                    put(Telephony.Sms.SEEN, 1)
                },
            )

        /**
         * Re-inserts a restored incoming message (recycle-bin restore) into
         * the provider inbox, preserving its read state. Returns the fresh
         * row id, or null when not the default app / on failure - the
         * in-app restore proceeds regardless.
         */
        override fun reinsertInbox(
            sender: String,
            body: String,
            timestampMs: Long,
            read: Boolean,
        ): Long? =
            insert(
                Telephony.Sms.Inbox.CONTENT_URI,
                ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, sender)
                    put(Telephony.Sms.BODY, body)
                    put(Telephony.Sms.DATE, timestampMs)
                    put(Telephony.Sms.READ, if (read) 1 else 0)
                    // Restored history is never "new": no notification badge.
                    put(Telephony.Sms.SEEN, 1)
                },
            )?.rowId()

        /**
         * True when the provider still holds row [systemId] with this body and
         * date - i.e. the copy a binned message kept (delete guard on) is
         * still there, so a restore must not insert a duplicate. When the
         * provider cannot be read the answer is true: a missing provider
         * copy is recoverable, a duplicate is not.
         */
        override fun providerRowExists(
            systemId: Long,
            body: String,
            timestampMs: Long,
        ): Boolean =
            try {
                context.contentResolver
                    .query(
                        Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, systemId.toString()),
                        arrayOf(Telephony.Sms.BODY, Telephony.Sms.DATE),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        cursor.moveToFirst() && cursor.getString(0) == body && cursor.getLong(1) == timestampMs
                    } ?: true
            } catch (e: Exception) {
                Diag.w(TAG, "provider row check failed", e, flag("denied", e is SecurityException))
                true
            }

        /** Re-inserts a restored outgoing message into the provider sent box. */
        override fun reinsertSent(
            destination: String,
            body: String,
            timestampMs: Long,
        ): Long? = writeSent(destination, body, timestampMs)?.rowId()

        /**
         * Adds a message read from a backup to the provider (restore): an INSERT only, never an
         * update or a delete. [outgoing] picks the sent box, otherwise the inbox. `seen` is set so
         * the platform shows no "new message" badge for restored history. Returns the new row id,
         * or null when this app is not the default SMS app or the provider refused.
         */
        fun insertRestoredSms(
            address: String,
            body: String,
            dateMs: Long,
            dateSentMs: Long?,
            outgoing: Boolean,
            read: Boolean,
            subscriptionId: Int?,
            failed: Boolean = false,
        ): Long? =
            insert(
                Telephony.Sms.CONTENT_URI,
                ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, address)
                    put(Telephony.Sms.BODY, body)
                    put(Telephony.Sms.DATE, dateMs)
                    if (dateSentMs != null && dateSentMs > 0L) put(Telephony.Sms.DATE_SENT, dateSentMs)
                    put(
                        Telephony.Sms.TYPE,
                        when {
                            outgoing && failed -> Telephony.Sms.MESSAGE_TYPE_FAILED
                            outgoing -> Telephony.Sms.MESSAGE_TYPE_SENT
                            else -> Telephony.Sms.MESSAGE_TYPE_INBOX
                        },
                    )
                    put(Telephony.Sms.READ, if (read || outgoing) 1 else 0)
                    put(Telephony.Sms.SEEN, 1)
                    if (subscriptionId != null) put("sub_id", subscriptionId)
                },
            )?.rowId()

        /** Row id from a provider insert uri (`content://sms/<id>`), or null. */
        private fun Uri.rowId(): Long? = lastPathSegment?.toLongOrNull()

        /**
         * The provider's `thread_id` for a row this app just inserted - the
         * platform's canonical conversation identity, read back rather than
         * computed (see [app.jubudu.data.repository.ThreadIdentity]). Null
         * when the row cannot be read (no longer the default app, provider
         * omitted the column): the caller falls back to the sender key.
         */
        fun threadIdOf(messageUri: Uri): Long? {
            if (!DefaultSmsAppHelper.isDefaultSmsApp(context)) return null
            return try {
                context.contentResolver
                    .query(messageUri, arrayOf(Telephony.Sms.THREAD_ID), null, null, null)
                    ?.use { cursor ->
                        val index = cursor.getColumnIndex(Telephony.Sms.THREAD_ID)
                        if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) {
                            cursor.getLong(index).takeIf { it > 0L }
                        } else {
                            null
                        }
                    }
            } catch (e: Exception) {
                Diag.w(TAG, "provider thread id read failed", e, flag("denied", e is SecurityException))
                null
            }
        }

        /** Marks a previously written outgoing message as failed. */
        fun markFailed(messageUri: Uri) {
            update(
                messageUri,
                ContentValues().apply {
                    put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_FAILED)
                },
            )
        }

        /**
         * Turns the provider row [systemId] (a failed outgoing message being
         * retried) back into a normal sent row, so a retry reuses the row
         * instead of deleting it and inserting a second one. Returns the
         * row's uri, or null when the row no longer exists / not the default
         * app / the provider refused - the caller then writes a fresh row.
         */
        fun markSent(
            systemId: Long,
            recipient: String,
            body: String,
            timestampMs: Long,
        ): Uri? {
            if (!DefaultSmsAppHelper.isDefaultSmsApp(context)) return null
            val uri = Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, systemId.toString())
            return try {
                // Provider ids are reusable: only touch the row when it is still THIS
                // message (same normalised address, same body, date inside a small window).
                val isOurRow =
                    context.contentResolver
                        .query(uri, arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE), null, null, null)
                        ?.use { c ->
                            c.moveToFirst() &&
                                SenderNormalizer.normalize(c.getString(0).orEmpty()) == SenderNormalizer.normalize(recipient) &&
                                c.getString(1) == body &&
                                kotlin.math.abs(c.getLong(2) - timestampMs) <= MARK_SENT_DATE_WINDOW_MS
                        } ?: false
                if (!isOurRow) return null
                val values =
                    ContentValues().apply {
                        put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT)
                        put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_NONE)
                    }
                if (context.contentResolver.update(uri, values, null, null) > 0) uri else null
            } catch (e: Exception) {
                Diag.w(TAG, "provider mark-sent failed", e, flag("denied", e is SecurityException))
                null
            }
        }

        /** Records a successful delivery report against an outgoing message. */
        fun markDelivered(messageUri: Uri) {
            update(
                messageUri,
                ContentValues().apply {
                    put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_COMPLETE)
                },
            )
        }

        /**
         * Deletes provider rows by `_id`, in chunks below SQLite's variable
         * limit. No-ops (returns 0) while the delete guard is on - the
         * phone's SMS store is never touched then - and when Jubudu is not
         * the default app (only the default app may delete). Degrades to a logged warning on
         * [SecurityException] - the local Room deletion has already
         * succeeded, so the user-visible operation still completes.
         */
        override fun deleteBySystemIds(systemIds: List<Long>): Int {
            if (systemIds.isEmpty()) return 0
            // THE guard check: the only provider delete in the app comes after it
            // (pinned by ProviderDeleteConventionTest).
            if (deleteGuard.keepProviderMessages()) return 0
            if (!DefaultSmsAppHelper.isDefaultSmsApp(context)) return 0
            var deleted = 0
            for (chunk in SqliteChunker.chunk(systemIds)) {
                deleted +=
                    try {
                        val placeholders = chunk.joinToString(",") { "?" }
                        context.contentResolver.delete(
                            Telephony.Sms.CONTENT_URI,
                            "${Telephony.Sms._ID} IN ($placeholders)",
                            chunk.map(Long::toString).toTypedArray(),
                        )
                    } catch (e: Exception) {
                        // SecurityException = not the default app any more;
                        // the local delete already happened, the provider
                        // row lingers. Worth a trace when a user reports
                        // "deleted messages came back".
                        Diag.w(TAG, "provider delete failed", e, count("rows", chunk.size), flag("denied", e is SecurityException))
                        0
                    }
            }
            return deleted
        }

        /**
         * Propagates read-state to the system SMS provider's `read` column by
         * `_id`, in chunks below SQLite's variable limit. This is what makes a
         * "mark read" survive reinstalls and stay in sync with other SMS apps:
         * the provider is the shared source of truth, and the importer seeds
         * each message's read-state from it. No-ops when Jubudu is not the
         * default app, and degrades to a logged warning on failure (the local
         * Room update has already succeeded).
         */
        override fun setReadBySystemIds(
            systemIds: List<Long>,
            read: Boolean,
        ) {
            if (systemIds.isEmpty()) return
            if (!DefaultSmsAppHelper.isDefaultSmsApp(context)) return
            val values = ContentValues().apply { put(Telephony.Sms.READ, if (read) 1 else 0) }
            for (chunk in SqliteChunker.chunk(systemIds)) {
                try {
                    val placeholders = chunk.joinToString(",") { "?" }
                    context.contentResolver.update(
                        Telephony.Sms.CONTENT_URI,
                        values,
                        "${Telephony.Sms._ID} IN ($placeholders)",
                        chunk.map(Long::toString).toTypedArray(),
                    )
                } catch (e: Exception) {
                    Diag.w(
                        TAG,
                        "provider read-state update failed",
                        e,
                        count("rows", chunk.size),
                        flag("read", read),
                        flag("denied", e is SecurityException),
                    )
                }
            }
        }

        private fun insert(
            uri: Uri,
            values: ContentValues,
        ): Uri? {
            if (!DefaultSmsAppHelper.isDefaultSmsApp(context)) return null
            return try {
                context.contentResolver.insert(uri, values)
            } catch (e: Exception) {
                // A missing provider row means other SMS apps (and a later
                // reinstall) never see this message.
                Diag.w(TAG, "provider insert failed", e, flag("denied", e is SecurityException))
                null
            }
        }

        private fun update(
            uri: Uri,
            values: ContentValues,
        ) {
            if (!DefaultSmsAppHelper.isDefaultSmsApp(context)) return
            try {
                context.contentResolver.update(uri, values, null, null)
            } catch (e: Exception) {
                Diag.w(TAG, "provider update failed", e, flag("denied", e is SecurityException))
            }
        }

        private companion object {
            const val TAG = "TelephonyWriter"

            /** How far a provider row's DATE may differ from the message's timestamp and still be that message. */
            const val MARK_SENT_DATE_WINDOW_MS = 2_000L
        }
    }
