package app.jubudu.data.backup.restore

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** The state of THE restore of this app, kept outside any screen so leaving the screen changes nothing. */
sealed interface RestoreRun {
    data object Idle : RestoreRun

    data class Running(
        val label: String,
        val done: Int,
        val total: Int,
        val report: RestoreReport?,
    ) : RestoreRun

    data class Finished(
        val report: RestoreReport,
    ) : RestoreRun

    data class Failed(
        val reason: String?,
    ) : RestoreRun
}

/**
 * App-wide, in-memory record of the one restore. [tryBegin] is the synchronous gate: it is true for exactly one
 * caller until the run finishes, fails or is reset, which is what makes a double tap harmless. (The data jobs
 * themselves are kept apart by [DataOperationLock]; this is the screen-facing half.)
 */
@Singleton
class RestoreCoordinator
    @Inject
    constructor() {
        private val _state = MutableStateFlow<RestoreRun>(RestoreRun.Idle)
        val state: StateFlow<RestoreRun> = _state.asStateFlow()

        /** Marks a restore as started (Running at once). False when one is already running. */
        @Synchronized
        fun tryBegin(label: String): Boolean {
            if (_state.value is RestoreRun.Running) return false
            _state.value = RestoreRun.Running(label, 0, -1, null)
            return true
        }

        @Synchronized
        fun progress(
            done: Int,
            total: Int,
            report: RestoreReport,
        ) {
            val cur = _state.value as? RestoreRun.Running ?: return
            _state.value = cur.copy(done = done, total = total, report = report)
        }

        @Synchronized
        fun finish(report: RestoreReport) {
            _state.value = RestoreRun.Finished(report)
        }

        @Synchronized
        fun fail(reason: String?) {
            _state.value = RestoreRun.Failed(reason)
        }

        /** Back to Idle (not while running). */
        @Synchronized
        fun reset() {
            if (_state.value !is RestoreRun.Running) _state.value = RestoreRun.Idle
        }

        val isRunning: Boolean get() = _state.value is RestoreRun.Running
    }
