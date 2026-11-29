package app.jubudu.data.repository

/** Body fingerprint stored in a provider tombstone (FNV-1a, 64 bit; stable across runs and devices). */
internal object ProviderTombstones {
    fun bodyHash(body: String): Long {
        var h = -3750763034362895579L // 0xcbf29ce484222325
        for (c in body) {
            h = (h xor c.code.toLong()) * 1099511628211L
        }
        return h
    }
}
