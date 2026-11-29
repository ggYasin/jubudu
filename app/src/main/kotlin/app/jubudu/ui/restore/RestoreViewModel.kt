package app.jubudu.ui.restore

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.jubudu.data.backup.BackupFileNames
import app.jubudu.data.backup.BackupManager
import app.jubudu.data.backup.RestoreResult
import app.jubudu.data.backup.restore.RestoreMode
import app.jubudu.data.backup.restore.RestoreRejectedException
import app.jubudu.data.backup.restore.RestoreReport
import app.jubudu.data.backup.restore.RestoreSource
import app.jubudu.data.backup.restore.XmlBackupRestorer
import app.jubudu.data.backup.xml.SmsBackupXmlReader
import app.jubudu.diagnostics.Diag
import app.jubudu.ui.common.UiPrefs
import app.jubudu.work.BackupDocumentStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.time.LocalDateTime
import java.time.ZoneId
import javax.inject.Inject

/** Format of a picked or listed file, decided by its content. */
enum class BackupFormat { XML, JSON, UNKNOWN }

/** A backup found in the chosen backup folder. */
data class FoundBackup(
    val fileName: String,
    val format: BackupFormat,
    /** When the backup was made, from its name; null when the name carries none. */
    val dateMs: Long?,
    val sizeBytes: Long,
    /** Messages the file says it holds; null for the old format or when unreadable. */
    val count: Int?,
    val hasExtras: Boolean,
    /** The `jubudu-data` file of the same backup is in the folder. */
    val hasData: Boolean = false,
)

/** What the user picked to restore. */
class RestorePick(
    val label: String,
    val format: BackupFormat,
    val openMain: () -> InputStream?,
    val openExtras: (() -> InputStream)?,
    val openData: (() -> InputStream)? = null,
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

    /** The old single-file format: asks first because it REPLACES the app's data. */
    data class ConfirmOldFormat(
        val label: String,
    ) : RestorePhase

    data class Running(
        val done: Int,
        val total: Int,
        val report: RestoreReport,
    ) : RestorePhase

    data class Done(
        val report: RestoreReport,
    ) : RestorePhase

    data class DoneOldFormat(
        val result: RestoreResult,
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
)

/**
 * Restore screen logic. Every restore goes: pick, DRY RUN (counts, nothing written), the user confirms,
 * run with progress and Cancel. A cancelled or failed run keeps what it added and can simply be run again.
 */
@HiltViewModel
class RestoreViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val restorer: XmlBackupRestorer,
        private val backupManager: BackupManager,
        private val uiPrefs: UiPrefs,
        private val storeFactory: BackupDocumentStore.Factory,
    ) : ViewModel() {
        private val _state = MutableStateFlow(RestoreScreenState())
        val state: StateFlow<RestoreScreenState> = _state.asStateFlow()

        private var pick: RestorePick? = null
        private var job: Job? = null

        init {
            refreshBackups()
        }

        fun refreshBackups() {
            viewModelScope.launch(Dispatchers.IO) {
                _state.update { it.copy(listing = true, appIsDefaultSmsApp = restorer.currentMode() == RestoreMode.PHONE_STORE_AND_APP) }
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
                val xmlBase = BackupFileNames.xmlBaseOf(name)
                val oldJson =
                    BackupFileNames.matches(BackupFileNames.AUTO_MESSAGES_PREFIX, name) ||
                        BackupFileNames.matches(BackupFileNames.MANUAL_MESSAGES_PREFIX, name)
                if (xmlBase == null && !oldJson) continue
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
                        format = if (xmlBase != null) BackupFormat.XML else BackupFormat.JSON,
                        dateMs = dateOfName(name),
                        sizeBytes = store.sizeOf(name),
                        count = count,
                        hasExtras = xmlBase != null && BackupFileNames.extrasFile(xmlBase) in names,
                        hasData = xmlBase != null && BackupFileNames.dataFor(name) in names,
                    )
            }
            return out.sortedByDescending { it.fileName }
        }

        fun pickFromFolder(found: FoundBackup) {
            viewModelScope.launch {
                val tree = uiPrefs.backupDirectoryUri.first() ?: return@launch
                val store = storeFactory.create(tree.toUri())
                val base = BackupFileNames.xmlBaseOf(found.fileName)
                val extrasName = base?.let { BackupFileNames.extrasFile(it) }?.takeIf { found.hasExtras }
                start(
                    RestorePick(
                        label = found.fileName,
                        format = found.format,
                        openMain = { store.openForRead(found.fileName) },
                        openExtras = extrasName?.let { n -> { requireNotNull(store.openForRead(n)) } },
                        openData =
                            BackupFileNames.dataFor(found.fileName).takeIf { found.hasData }?.let { n ->
                                { requireNotNull(store.openForRead(n)) }
                            },
                    ),
                )
            }
        }

        /** A file chosen with the system picker; [extras] is the optional side file chosen next to it. */
        fun pickFile(
            uri: Uri,
            extras: Uri? = null,
        ) {
            viewModelScope.launch {
                val format = withContext(Dispatchers.IO) { detect { context.contentResolver.openInputStream(uri) } }
                start(
                    RestorePick(
                        label = uri.lastPathSegment?.substringAfterLast('/') ?: "backup",
                        format = format,
                        openMain = { context.contentResolver.openInputStream(uri) },
                        openExtras = extras?.let { e -> { requireNotNull(context.contentResolver.openInputStream(e)) } },
                    ),
                )
            }
        }

        private suspend fun start(p: RestorePick) {
            val format = if (p.format == BackupFormat.UNKNOWN) withContext(Dispatchers.IO) { detect(p.openMain) } else p.format
            pick = p
            when (format) {
                BackupFormat.JSON -> _state.update { it.copy(phase = RestorePhase.ConfirmOldFormat(p.label)) }
                BackupFormat.XML -> dryRun(p)
                BackupFormat.UNKNOWN -> _state.update { it.copy(phase = RestorePhase.Failed(null)) }
            }
        }

        private fun dryRun(p: RestorePick) {
            _state.update { it.copy(phase = RestorePhase.Analyzing(p.label)) }
            job =
                viewModelScope.launch {
                    try {
                        val report = restorer.dryRun(sourceOf(p))
                        _state.update { it.copy(phase = RestorePhase.Preview(p.label, report, p.openExtras != null)) }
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

        /** The user confirmed the preview (or the old-format question). */
        fun confirm() {
            val p = pick ?: return
            if (p.format == BackupFormat.JSON || _state.value.phase is RestorePhase.ConfirmOldFormat) {
                restoreOldFormat(p)
                return
            }
            var last: RestoreReport? = (_state.value.phase as? RestorePhase.Preview)?.report
            job =
                viewModelScope.launch {
                    try {
                        val report =
                            restorer.restore(sourceOf(p)) { progress ->
                                last = progress.report
                                _state.update { it.copy(phase = RestorePhase.Running(progress.done, progress.total, progress.report)) }
                            }
                        _state.update { it.copy(phase = RestorePhase.Done(report)) }
                    } catch (e: CancellationException) {
                        // What was added stays; the screen says so and that running again adds the rest.
                        last?.let { r -> _state.update { it.copy(phase = RestorePhase.Done(r.copy(cancelled = true))) } }
                        throw e
                    } catch (e: RestoreRejectedException) {
                        _state.update { it.copy(phase = RestorePhase.Failed(e.message)) }
                    } catch (e: Exception) {
                        Diag.e(TAG, "restore failed", e)
                        _state.update { it.copy(phase = RestorePhase.Failed(null)) }
                    }
                }
        }

        private fun restoreOldFormat(p: RestorePick) {
            job =
                viewModelScope.launch {
                    _state.update { it.copy(phase = RestorePhase.Analyzing(p.label)) }
                    try {
                        val result = withContext(Dispatchers.IO) { p.openMain()?.use { backupManager.importFrom(it) } }
                        _state.update {
                            it.copy(phase = if (result != null) RestorePhase.DoneOldFormat(result) else RestorePhase.Failed(null))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IllegalArgumentException) {
                        _state.update { it.copy(phase = RestorePhase.Failed(e.message)) }
                    } catch (e: Exception) {
                        Diag.e(TAG, "old-format restore failed", e)
                        _state.update { it.copy(phase = RestorePhase.Failed(null)) }
                    }
                }
        }

        /** Cancel while analysing or running; what was added stays. */
        fun cancel() {
            job?.cancel()
        }

        /** Back to the start (also after a result). */
        fun reset() {
            job?.cancel()
            pick = null
            _state.update { it.copy(phase = RestorePhase.Start) }
            refreshBackups()
        }

        private fun sourceOf(p: RestorePick) =
            RestoreSource(
                label = p.label,
                openXml = { requireNotNull(p.openMain()) { "file not readable" } },
                openExtras = p.openExtras,
                openData = p.openData,
            )

        override fun onCleared() {
            job?.cancel()
        }

        private companion object {
            const val TAG = "RestoreViewModel"
            val BYTE_ORDER_MARK: Char = 0xFEFF.toChar()

            /** Decides by CONTENT: the first character that is not a space or a byte-order mark. */
            fun detect(open: () -> InputStream?): BackupFormat =
                try {
                    open()?.use { s ->
                        val head = ByteArray(512)
                        val n = s.read(head).coerceAtLeast(0)
                        val text = String(head, 0, n, Charsets.UTF_8).trimStart(BYTE_ORDER_MARK, ' ', '\n', '\r', '\t')
                        when {
                            text.startsWith("<") -> BackupFormat.XML
                            text.startsWith("{") || text.startsWith("[") -> BackupFormat.JSON
                            else -> BackupFormat.UNKNOWN
                        }
                    } ?: BackupFormat.UNKNOWN
                } catch (e: Exception) {
                    BackupFormat.UNKNOWN
                }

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
