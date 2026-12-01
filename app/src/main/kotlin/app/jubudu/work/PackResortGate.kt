package app.jubudu.work

import app.jubudu.data.iranrules.IranPackLoader

/**
 * Whether the messages were sorted under an older Iranian rule pack than the current one
 * ([IranPackLoader.resortNeeded]) and the one place that records a finished sort ([IranPackLoader.markResorted]).
 */
interface PackResortGate {
    suspend fun needed(): Boolean

    suspend fun markResorted()
}

class LoaderPackResortGate(
    private val loader: IranPackLoader,
) : PackResortGate {
    /** Loads the pack first: the flag is only meaningful once the pack has been read. */
    override suspend fun needed(): Boolean {
        loader.getOrNull()
        return loader.resortNeeded.value
    }

    override suspend fun markResorted() = loader.markResorted()
}
