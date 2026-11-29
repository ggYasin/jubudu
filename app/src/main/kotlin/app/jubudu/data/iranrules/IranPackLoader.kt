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
import app.jubudu.domain.iranrules.IranPack
import app.jubudu.domain.iranrules.IranPackAsset
import app.jubudu.domain.iranrules.IranPackMerge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What later work orders inject: the effective Iranian pack, suspending until it is loaded. */
fun interface IranPackProvider {
    suspend fun get(): IranPack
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
 * The pack revision flag ([resortNeeded]) is true when the pack's fingerprint differs from the one the messages were last
 * sorted under. It is only a flag for now: nothing re-sorts because of it here.
 */
class IranPackLoader(
    private val readAsset: () -> String,
    private val overlay: IranOverlayRepository,
    private val rulesRevision: RulesRevision,
    private val fingerprints: PackFingerprintStore? = null,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val normalizeSenderId: (String) -> String = { SenderNormalizer.normalize(it, null) },
    /** `renamed.<old>=<new>` of the PACK file; the asset does not carry it yet. */
    private val renamedFamilies: Map<String, String> = emptyMap(),
) : IranPackProvider {
    constructor(
        context: Context,
        overlay: IranOverlayRepository,
        rulesRevision: RulesRevision,
        fingerprints: PackFingerprintStore? = null,
    ) : this(
        readAsset = { context.assets.open(IranPackAsset.ASSET_PATH).use { it.readBytes().toString(Charsets.UTF_8) } },
        overlay = overlay,
        rulesRevision = rulesRevision,
        fingerprints = fingerprints,
    )

    private val mutex = Mutex()

    @Volatile
    private var base: IranPackMerge.Base? = null

    @Volatile
    private var snapshot: IranPack? = null

    private val resort = MutableStateFlow(false)

    /** True when the pack changed since the messages were last sorted (a flag only; see class KDoc). */
    val resortNeeded: StateFlow<Boolean> = resort.asStateFlow()

    /** Milliseconds the one-time asset parse and conversion took, or -1 before the first load. */
    @Volatile
    var parseMillis: Long = -1L
        private set

    override suspend fun get(): IranPack {
        val rev = rulesRevision.current
        snapshot?.let { if (it.revision == rev) return it }
        return mutex.withLock {
            val rev2 = rulesRevision.current
            snapshot?.let { if (it.revision == rev2) return@withLock it }
            withContext(dispatcher) {
                val b = base ?: loadBase().also { base = it }
                val ov = overlay.load()
                val pack = IranPackMerge.merge(b, ov, renamedFamilies, revision = rev2)
                val report = pack.overlayReport
                if (!report.isEmpty) {
                    Diag.i(TAG, "overlay reconciled", count("dropped", report.dropped.size), count("switches", report.droppedSwitches.size))
                    overlay.reconcile(report.dropped, report.droppedSwitches, report.renamedFamilies)
                }
                snapshot = pack
                pack
            }
        }
    }

    /** Compiles every pattern of the current snapshot (background warm-up); returns how many. */
    suspend fun warm(): Int {
        val pack = get()
        return withContext(dispatcher) { pack.compileAll() }
    }

    /** Records that the messages are now sorted under the current pack (clears [resortNeeded]). */
    suspend fun markResorted() {
        val pack = get()
        fingerprints?.set(pack.fingerprint)
        resort.value = false
    }

    private suspend fun loadBase(): IranPackMerge.Base {
        val t0 = System.nanoTime()
        val asset = IranPackAsset.parse(readAsset())
        val b = IranPackMerge.base(asset, normalizeSenderId)
        parseMillis = (System.nanoTime() - t0) / 1_000_000
        val store = fingerprints
        if (store != null) {
            val seen = store.get()
            if (seen == null) store.set(asset.fingerprint) else resort.value = seen != asset.fingerprint
        }
        return b
    }

    private companion object {
        const val TAG = "IranPackLoader"
    }
}
