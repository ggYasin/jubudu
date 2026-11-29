package app.jubudu.data.senderid

import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.model.SenderInfo

/**
 * The production [SenderIdLookup]: every sender is unknown, and no file is
 * read. The bundled directory behind [SenderIdStore] lists Indian senders;
 * `sender_ids.db` stays in the repository for tests but is left out of the
 * APK (see `androidResources` in `app/build.gradle.kts`).
 */
object NoSenderDirectory : SenderIdLookup {
    override fun lookup(senderId: String): SenderInfo? = null
}
