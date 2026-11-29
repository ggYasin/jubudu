package app.jubudu.data.iranrules

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.jubudu.data.repository.SenderNormalizer
import app.jubudu.data.rules.RulesRevision
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import app.jubudu.domain.iranrules.IranOverlay
import app.jubudu.domain.iranrules.IranPack
import app.jubudu.domain.iranrules.IranPackAsset
import app.jubudu.domain.iranrules.IranPackMerge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Thrown by [IranPackProvider.get] when the pack could not be loaded; callers that can fall back use [IranPackProvider.getOrNull]. */
class IranPackUnavailableException : IllegalStateException("The Iranian rule pack is unavailable")

/** What later work orders inject: the effective Iranian pack, suspending until it is loaded. */
interface IranPackProvider {
    /**
     * The pack, or null when the asset is missing or broken (remembered for the process: no re-parse).
     * Callers fall back to the generic rules.
     */
    suspend fun getOrNull(): IranPack?

    suspend fun get(): IranPack = getOrNull() ?: throw IranPackUnavailableException()
}

/** Remembers which pack fingerprint the stored messages were last sorted under. */
interface PackFingerprintStore {
    suspend fun get(): String?

    suspend fun set(fingerprint: String)
}

/** [PackFingerprintStore] over the settings DataStore, under its own key (not part of the settings backup). */
class DataStorePackFingerprintStore(
    private val dataStore: DataStore<Preferences>,
) : PackFingerprintStore {
    private val key = stringPreferencesKey("iran_pack_fingerprint_sorted")

    override suspend fun get(): String? = dataStore.data.first()[key]

    override suspend fun set(fingerprint: String) {
        dataStore.edit { it[key] = fingerprint }
    }
}

/**
 * Loads `assets/rules/iran/pack.json` ONCE per process, off the main thread (rules-port-spec 3.1, 3.6), merges the user's
 * overlay and publishes an immutable [IranPack] keyed by the [RulesRevision]: every user edit bumps it and the next [get]
 * rebuilds the cheap merge (never the parse). Patterns compile lazily; [warm] compiles all of them in the background.
 *
 * A missing or broken asset is caught once, logged once and remembered: [getOrNull] then returns null without reading it again.
 * The pack revision flag ([resortNeeded]) is true when the pack's fingerprint differs from the one the messages were last
 * sorted under, or none is recorded yet. It is only a flag for now: nothing re-sorts because of it here.
 */
class IranPackLoader(
    private val readAsset: () -> String,
    private val overlay: IranOverlayRepository,
    private val rulesRevision: RulesRevision,
    private val fingerprints: PackFingerprintStore? = null,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val normalizeSenderId: (String) -> String = { SenderNormalizer.normalize(it, null) },
    /** Where the overlay clean-up runs (never inside [getOrNull]); null = only an explicit [reconcile] cleans up (tests). */
    private val scope: CoroutineScope? = null,
) : IranPackProvider {
    constructor(
        context: Context,
        overlay: IranOverlayRepository,
        rulesRevision: RulesRevision,
        fingerprints: PackFingerprintStore? = null,
        scope: CoroutineScope? = null,
    ) : this(
        readAsset = { context.assets.open(IranPackAsset.ASSET_PATH).use { it.readBytes().toString(Charsets.UTF_8) } },
        overlay = overlay,
        rulesRevision = rulesRevision,
        fingerprints = fingerprints,
        scope = scope,
    )

    private val mutex = Mutex()
    private val cleanupMutex = Mutex()

    @Volatile
    private var base: IranPackMerge.Base? = null

    @Volatile
    private var snapshot: IranPack? = null

    /** Set once when the asset cannot be read or parsed: never retried in this process. */
    @Volatile
    private var failed = false

    private val resort = MutableStateFlow(false)

    /** True when the pack differs from the one the messages were last sorted under (or none was recorded yet). A flag only. */
    val resortNeeded: StateFlow<Boolean> = resort.asStateFlow()

    /** Milliseconds the one-time asset parse and conversion took, or -1 before the first load. */
    @Volatile
    var parseMillis: Long = -1L
        private set

    override suspend fun getOrNull(): IranPack? {
        if (failed) return null
        val rev = rulesRevision.current
        snapshot?.let { if (it.revision == rev) return it }
        val published =
            mutex.withLock {
                if (failed) return@withLock null
                val rev2 = rulesRevision.current
                snapshot?.let { if (it.revision == rev2) return@withLock it }
                withContext(dispatcher) {
                    val b = base ?: loadBase()?.also { base = it }
                    if (b == null) {
                        failed = true
                        Diag.w(TAG, "Iranian pack unavailable; falling back to the generic rules")
                        return@withContext null
                    }
                    val overlayRead = runCatching { overlay.load() }
                    val pack = IranPackMerge.merge(b, overlayRead.getOrDefault(IranOverlay.EMPTY), revision = rev2)
                    // A failed overlay read is served without the overlay but not cached: the next call retries.
                    if (overlayRead.isSuccess) snapshot = pack
                    pack
                }
            }
        val report = published?.overlayReport
        if (report != null && scope != null &&
            (report.deletable.isNotEmpty() || report.droppedSwitches.isNotEmpty() || report.renamedFamilies.isNotEmpty())
        ) {
            scope.launch(dispatcher) { reconcile() }
        }
        return published
    }

    /**
     * Deletes the overlay rows the current snapshot's report says are dead (spec 5.3) and moves renamed families. The user's own
     * added phrases are never deleted: they stay in the table and in [IranPack.overlayReport]. Runs outside [getOrNull].
     */
    suspend fun reconcile() {
        val report = snapshot?.overlayReport ?: return
        cleanupMutex.withLock {
            runCatching { overlay.reconcile(report.deletable, report.droppedSwitches, report.renamedFamilies) }
                .onFailure { if (it is CancellationException) throw it }
        }
    }

    /** Compiles every pattern of the current snapshot (background warm-up); returns how many, 0 when the pack is unavailable. */
    suspend fun warm(): Int {
        val pack = getOrNull() ?: return 0
        return withContext(dispatcher) { pack.compileAll() }
    }

    /** App start: loads and compiles the pack on a background dispatcher, so neither start-up nor the first message waits for it. */
    fun warmInBackground() {
        scope?.launch(dispatcher) { runCatching { warm() }.onFailure { if (it is CancellationException) throw it } }
    }

    /** Records that the messages are now sorted under the current pack (clears [resortNeeded]). */
    suspend fun markResorted() {
        val pack = getOrNull() ?: return
        runCatching { fingerprints?.set(pack.fingerprint) }.onFailure { if (it is CancellationException) throw it }
        resort.value = false
    }

    private suspend fun loadBase(): IranPackMerge.Base? {
        val t0 = System.nanoTime()
        val b =
            try {
                IranPackMerge.base(IranPackAsset.parse(readAsset()), normalizeSenderId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return null
            }
        parseMillis = (System.nanoTime() - t0) / 1_000_000
        val seen = fingerprints?.let { store -> runCatching { store.get() }.getOrNull() }
        resort.value = fingerprints != null && seen != b.asset.fingerprint
        return b
    }

    private companion object {
        const val TAG = "IranPackLoader"
    }
}
