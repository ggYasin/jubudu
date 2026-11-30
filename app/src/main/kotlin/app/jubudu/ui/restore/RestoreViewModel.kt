package app.jubudu.ui.restore

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.jubudu.R
import app.jubudu.data.backup.BackupFileNames
import app.jubudu.data.backup.restore.BackupFileDetector
import app.jubudu.data.backup.restore.BackupFileKind
import app.jubudu.data.backup.restore.DataOperationLock
import app.jubudu.data.backup.restore.RestoreCoordinator
import app.jubudu.data.backup.restore.RestoreEngine
import app.jubudu.data.backup.restore.RestoreLauncher
import app.jubudu.data.backup.restore.RestoreMode
import app.jubudu.data.backup.restore.RestoreRejectedException
import app.jubudu.data.backup.restore.RestoreReport
import app.jubudu.data.backup.restore.RestoreRequest
import app.jubudu.data.backup.restore.RestoreRun
import app.jubudu.data.backup.restore.RestoreScheduleSink
import app.jubudu.data.backup.restore.RestoredDraftCleaner
import app.jubudu.data.backup.restore.RestoredScheduleStore
import app.jubudu.data.backup.restore.RestoredScheduledItem
import app.jubudu.data.backup.xml.SmsBackupXmlReader
import app.jubudu.diagnostics.Diag
import app.jubudu.ui.common.UiPrefs
import app.jubudu.work.BackupDocumentStore
import app.jubudu.work.RestoreSourceFactory
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.ZoneId
import javax.inject.Inject

/** A backup found in the chosen backup folder. */
data class FoundBackup(
    val fileName: String,
    /** By NAME only (a listing opens no file body); the real kind is decided by content when it is picked. */
    val kind: BackupFileKind,
    /** When the backup was made, from its name; null when the name carries none. */
    val dateMs: Long?,
    val sizeBytes: Long,
    /** Messages the file says it holds; null for the old format or when unreadable. */
    val count: Int?,
    val hasExtras: Boolean,
    /** The `jubudu-data` file of the same backup is in the folder. */
    val hasData: Boolean = false,
)

sealed interface RestorePhase {
    data object Start : RestorePhase

    data class Analyzing(
        val label: String,
    ) : RestorePhase

    /** The dry run is done: the user decides. */
    data class Preview(
        val label: String,
        val report: RestoreReport,
        val hasExtras: Boolean,
    ) : RestorePhase

    data class Running(
        val label: String,
        val done: Int,
        val total: Int,
        val report: RestoreReport?,
    ) : RestorePhase

    data class Done(
        val report: RestoreReport,
    ) : RestorePhase

    /** [reason] is a short cause for the user, or null for the general text. */
    data class Failed(
        val reason: String?,
    ) : RestorePhase
}

data class RestoreScreenState(
    val phase: RestorePhase = RestorePhase.Start,
    val hasFolder: Boolean = false,
    val backups: List<FoundBackup> = emptyList(),
    val listing: Boolean = false,
    val appIsDefaultSmsApp: Boolean = false,
    /** A message import or a backup is running: a restore cannot start now (the screen says so). */
    val otherJobRunning: Boolean = false,
    /** Scheduled messages brought back as drafts that wait for the user's "Schedule again". */
    val scheduled: List<RestoredScheduledItem> = emptyList(),
    /** A message was scheduled again but its draft in the chat was edited, so it was left in place. */
    val draftLeftNotice: Boolean = false,
)

/**
 * Restore screen logic. Every restore goes: pick (the kind is decided by the file's STRUCTURE), DRY RUN (counts,
 * nothing written), the user confirms, and the restore runs in a background worker ([RestoreLauncher]) whose progress
 * and result come from [RestoreCoordinator], so leaving the screen does not stop it. Nothing here deletes anything.
 */
@HiltViewModel
class RestoreViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val engine: RestoreEngine,
        private val coordinator: RestoreCoordinator,
        private val launcher: RestoreLauncher,
        private val uiPrefs: UiPrefs,
        private val storeFactory: BackupDocumentStore.Factory,
        private val sources: RestoreSourceFactory,
        private val scheduleStore: RestoredScheduleStore,
        private val scheduleSink: RestoreScheduleSink,
        private val draftCleaner: RestoredDraftCleaner,
    ) : ViewModel() {
        private val _state = MutableStateFlow(RestoreScreenState())
        val state: StateFlow<RestoreScreenState> = _state.asStateFlow()

        private var request: RestoreRequest? = null
        private var job: Job? = null

        init {
            refreshBackups()
            viewModelScope.launch {
                coordinator.state.collect { run ->
                    when (run) {
                        RestoreRun.Idle -> {}

                        is RestoreRun.Running -> {
                            _state.update { it.copy(phase = RestorePhase.Running(run.label, run.done, run.total, run.report)) }
                        }

                        is RestoreRun.Finished -> {
                            _state.update { it.copy(phase = RestorePhase.Done(run.report)) }
                        }

                        is RestoreRun.Failed -> {
                            _state.update { it.copy(phase = RestorePhase.Failed(run.reason)) }
                        }
                    }
                }
            }
            viewModelScope.launch { scheduleStore.items.collect { items -> _state.update { it.copy(scheduled = items) } } }
        }

        fun refreshBackups() {
            viewModelScope.launch(Dispatchers.IO) {
                _state.update {
                    it.copy(
                        listing = true,
                        appIsDefaultSmsApp = engine.currentMode() == RestoreMode.PHONE_STORE_AND_APP,
                        otherJobRunning = DataOperationLock.blockingKind() != null,
                    )
                }
                val tree = uiPrefs.backupDirectoryUri.first()
                val found =
                    if (tree == null) {
                        emptyList()
                    } else {
                        try {
                            listFolder(storeFactory.create(tree.toUri()))
                        } catch (e: Exception) {
                            Diag.w(TAG, "backup folder not readable", e)
                            emptyList()
                        }
                    }
                _state.update { it.copy(hasFolder = tree != null, backups = found, listing = false) }
            }
        }

        private fun listFolder(store: BackupDocumentStore): List<FoundBackup> {
            val names = store.listFileNames()
            val out = ArrayList<FoundBackup>()
            for (name in names) {
                val xmlBase = BackupFileNames.xmlBaseOf(name) ?: BackupFileNames.originalXmlBaseOf(name)
                val kind =
                    when {
                        xmlBase != null -> BackupFileKind.XML

                        BackupFileNames.matches(BackupFileNames.AUTO_MESSAGES_PREFIX, name) ||
                            BackupFileNames.matches(BackupFileNames.MANUAL_MESSAGES_PREFIX, name) -> BackupFileKind.OLD_JSON

                        BackupFileNames.matches(BackupFileNames.DATA_PREFIX, name) -> BackupFileKind.DATA

                        else -> continue
                    }
                // The data file belongs to the XML next to it; it is listed on its own only when no XML shares its stamp.
                if (kind == BackupFileKind.DATA &&
                    names.any { n -> BackupFileNames.xmlBaseOf(n)?.let { BackupFileNames.dataFor(n) } == name }
                ) {
                    continue
                }
                val count =
                    if (xmlBase != null) {
                        runCatching {
                            store.openForRead(name)?.use { SmsBackupXmlReader(it).readHeader()?.count }
                        }.getOrNull()
                    } else {
                        null
                    }
                out +=
                    FoundBackup(
                        fileName = name,
                        kind = kind,
                        dateMs = dateOfName(name),
                        sizeBytes = store.sizeOf(name),
                        count = count,
                        hasExtras = xmlBase != null && BackupFileNames.extrasFile(xmlBase) in names,
                        hasData = xmlBase != null && BackupFileNames.dataFor(name) in names,
                    )
            }
            return out.sortedWith(compareByDescending<FoundBackup> { it.dateMs ?: 0L }.thenByDescending { it.fileName })
        }

        fun pickFromFolder(found: FoundBackup) {
            viewModelScope.launch {
                val tree = uiPrefs.backupDirectoryUri.first() ?: return@launch
                val base = BackupFileNames.xmlBaseOf(found.fileName)
                plan(
                    RestoreRequest(
                        label = found.fileName,
                        kind = BackupFileKind.UNKNOWN,
                        treeUri = tree,
                        mainName = found.fileName,
                        extrasName = base?.let { BackupFileNames.extrasFile(it) }?.takeIf { found.hasExtras },
                        dataName = BackupFileNames.dataFor(found.fileName).takeIf { found.hasData },
                    ),
                )
            }
        }

        /** A file chosen with the system picker; [extras] and [data] are the optional files chosen next to it. */
        fun pickFile(
            uri: Uri,
            extras: Uri? = null,
            data: Uri? = null,
        ) {
            viewModelScope.launch {
                listOfNotNull(uri, extras, data).forEach { keepAccess(it) }
                plan(
                    RestoreRequest(
                        label = uri.lastPathSegment?.substringAfterLast('/') ?: "backup",
                        kind = BackupFileKind.UNKNOWN,
                        mainUri = uri.toString(),
                        extrasUri = extras?.toString(),
                        dataUri = data?.toString(),
                    ),
                )
            }
        }

        /** The grant of a picked file normally ends with the process; the restore worker may outlive it. */
        private fun keepAccess(uri: Uri) {
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
                // Not every provider offers it; the file stays readable while the process lives.
            }
        }

        /** Decides the kind by structure, then either rejects the file with a clear message or starts the dry run. */
        private suspend fun plan(raw: RestoreRequest) {
            _state.update { it.copy(phase = RestorePhase.Analyzing(raw.label)) }
            val opener = sources.mainOpener(raw)
            val kind = withContext(Dispatchers.IO) { BackupFileDetector.detect { runCatching { opener?.invoke() }.getOrNull() } }
            val reason =
                when (kind) {
                    BackupFileKind.EXTRAS -> R.string.restore_reject_extras
                    BackupFileKind.SETTINGS -> R.string.restore_reject_settings
                    BackupFileKind.UNKNOWN -> R.string.restore_reject_unknown
                    else -> null
                }
            if (reason != null) {
                _state.update { it.copy(phase = RestorePhase.Failed(context.getString(reason))) }
                return
            }
            val req = raw.copy(kind = kind)
            request = req
            dryRun(req)
        }

        private fun dryRun(req: RestoreRequest) {
            job?.cancel()
            job =
                viewModelScope.launch {
                    try {
                        val report = engine.dryRun(sources.create(req))
                        _state.update {
                            it.copy(
                                phase =
                                    RestorePhase.Preview(
                                        req.label,
                                        report,
                                        req.extrasName != null || req.extrasUri != null,
                                    ),
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: RestoreRejectedException) {
                        _state.update { it.copy(phase = RestorePhase.Failed(e.message)) }
                    } catch (e: Exception) {
                        Diag.e(TAG, "dry run failed", e)
                        _state.update { it.copy(phase = RestorePhase.Failed(null)) }
                    }
                }
        }

        /**
         * The user confirmed the preview. Starts the restore worker once: a second tap, or a tap while another restore,
         * the message import or a backup runs, starts nothing.
         */
        fun confirm() {
            val req = request ?: return
            if (_state.value.phase !is RestorePhase.Preview) return
            if (DataOperationLock.blockingKind() != null) {
                _state.update { it.copy(otherJobRunning = true) }
                return
            }
            if (!launcher.start(req)) return
            // Running at once, before the worker reports anything.
            _state.update { it.copy(phase = RestorePhase.Running(req.label, 0, -1, null), otherJobRunning = false) }
        }

        /** Cancel while analysing (the restore itself is cancelled from its notification or by [cancelRestore]). */
        fun cancel() {
            job?.cancel()
            if (_state.value.phase is RestorePhase.Analyzing) reset()
        }

        /** Stops a running restore; what was added stays, and running it again adds the rest. */
        fun cancelRestore() {
            androidx.work.WorkManager
                .getInstance(context)
                .cancelUniqueWork(app.jubudu.work.RestoreWorker.WORK_NAME)
        }

        /** Back to the start (also after a result). Not while a restore runs. */
        fun reset() {
            job?.cancel()
            if (coordinator.isRunning) return
            coordinator.reset()
            request = null
            _state.update { it.copy(phase = RestorePhase.Start) }
            refreshBackups()
        }

        /** The user's explicit "Schedule again" on a message that came back as a draft. Only this ever arms a send. */
        fun scheduleAgain(item: RestoredScheduledItem) {
            if (item.scheduledAtMs <= System.currentTimeMillis()) return
            // The item leaves the list FIRST (persisted): a second tap finds nothing, and so does a later visit.
            val taken = scheduleStore.take(item.key) ?: return
            viewModelScope.launch {
                // Not cancellable: leaving the screen cannot stop it between "scheduled" and "done".
                withContext(NonCancellable) {
                    try {
                        scheduleSink.schedule(taken.recipient, taken.body, taken.subscriptionId, taken.scheduledAtMs)
                    } catch (e: Exception) {
                        Diag.e(TAG, "schedule again failed", e)
                        scheduleStore.addAll(listOf(taken))
                        return@withContext
                    }
                    val removed =
                        try {
                            draftCleaner.removeIfUnchanged(taken.recipient, taken.body)
                        } catch (e: Exception) {
                            Diag.e(TAG, "draft cleanup failed", e)
                            true
                        }
                    if (!removed) _state.update { it.copy(draftLeftNotice = true) }
                }
            }
        }

        /** Forget a restored scheduled message (the draft in its chat stays). */
        fun dismissScheduled(item: RestoredScheduledItem) = scheduleStore.remove(item.key)

        override fun onCleared() {
            // The restore is a worker: leaving the screen does not stop it. Only the dry run belongs to this screen.
            job?.cancel()
        }

        private companion object {
            const val TAG = "RestoreViewModel"

            /** The time in a backup's name (`yyyyMMddHHmm` or `yyyyMMddHHmmss`), or null. */
            fun dateOfName(name: String): Long? {
                val digits = Regex("""-(\d{12}|\d{14})\.""").find(name)?.groupValues?.get(1) ?: return null
                return try {
                    val t =
                        LocalDateTime.of(
                            digits.substring(0, 4).toInt(),
                            digits.substring(4, 6).toInt(),
                            digits.substring(6, 8).toInt(),
                            digits.substring(8, 10).toInt(),
                            digits.substring(10, 12).toInt(),
                            if (digits.length == 14) digits.substring(12, 14).toInt() else 0,
                        )
                    t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                } catch (e: Exception) {
                    null
                }
            }
        }
    }
