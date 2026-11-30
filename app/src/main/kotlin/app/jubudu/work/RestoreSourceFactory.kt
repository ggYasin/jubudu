package app.jubudu.work

import android.content.Context
import androidx.core.net.toUri
import app.jubudu.data.backup.restore.BackupFileKind
import app.jubudu.data.backup.restore.RestoreRejectedException
import app.jubudu.data.backup.restore.RestoreRequest
import app.jubudu.data.backup.restore.RestoreSource
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.InputStream
import javax.inject.Inject

/** Turns a [RestoreRequest] (names in the backup folder, or picked document uris) into the streams a restore reads. */
class RestoreSourceFactory
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val storeFactory: BackupDocumentStore.Factory,
    ) {
        /** The opener of the request's main file, used to look at its content before a restore is planned. */
        fun mainOpener(request: RestoreRequest): (() -> InputStream)? = opener(request, request.mainName, request.mainUri)

        fun create(request: RestoreRequest): RestoreSource {
            val main = mainOpener(request)
            return when (request.kind) {
                BackupFileKind.XML -> {
                    RestoreSource(
                        request.label,
                        main,
                        opener(request, request.extrasName, request.extrasUri),
                        opener(request, request.dataName, request.dataUri),
                    )
                }

                BackupFileKind.OLD_JSON -> {
                    RestoreSource(request.label, null, openOldJson = main)
                }

                BackupFileKind.DATA -> {
                    RestoreSource(request.label, null, openData = main)
                }

                else -> {
                    throw RestoreRejectedException("this file cannot be restored")
                }
            }
        }

        private fun opener(
            request: RestoreRequest,
            name: String?,
            uri: String?,
        ): (() -> InputStream)? {
            val store = request.treeUri?.let { storeFactory.create(it.toUri()) }
            return when {
                name != null && store != null -> {
                    { requireNotNull(store.openForRead(name)) { "file not readable" } }
                }

                uri != null -> {
                    { requireNotNull(context.contentResolver.openInputStream(uri.toUri())) { "file not readable" } }
                }

                else -> {
                    null
                }
            }
        }
    }
