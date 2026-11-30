package app.jubudu.data.repository

/** Body fingerprint and timestamp key stored in a provider tombstone; one definition for write, import skip and probe. */
internal object ProviderTombstones {
    /** FNV-1a, 64 bit; stable across runs and devices. */
    fun bodyHash(body: String): Long {
        var h = -3750763034362895579L // 0xcbf29ce484222325
        for (c in body) {
            h = (h xor c.code.toLong()) * 1099511628211L
        }
        return h
    }

    /** Compare key (stones keep the raw value): milliseconds for either unit: values below 1e11 are epoch seconds (the MMS provider), anything else is milliseconds. */
    fun normalizeTimestamp(ts: Long): Long = if (ts in 1 until 100_000_000_000L) ts * 1000L else ts

    fun sameSms(
        stoneTimestamp: Long,
        stoneHash: Long,
        body: String,
        timestamp: Long,
    ): Boolean = normalizeTimestamp(stoneTimestamp) == normalizeTimestamp(timestamp) && stoneHash == bodyHash(body)

    /** MMS: id and date only (text reads can be partial); an unknown date (<= 0) counts as a match. */
    fun sameMms(
        stoneTimestamp: Long,
        timestamp: Long,
    ): Boolean = timestamp <= 0 || normalizeTimestamp(stoneTimestamp) == normalizeTimestamp(timestamp)
}
