package app.jubudu.ui.navigation

import android.os.Bundle

/**
 * Drops saved UI state written by a different app build.
 *
 * The NavController's saved back stack names routes; after an update the graph
 * may no longer match (seen: "Restore State failed: route alerts cannot be
 * found from the current destination null"). State is only restored when it
 * was written by the SAME version code; otherwise the app starts fresh on its
 * start destination (the inbox fallback).
 */
object SavedStateGuard {
    const val KEY = "jubudu:savedByVersion"

    /** The bundle to hand to super.onCreate: [saved] only when [versionCode] wrote it. */
    fun usable(
        saved: Bundle?,
        versionCode: Int,
    ): Bundle? = saved?.takeIf { it.getInt(KEY, -1) == versionCode }

    fun stamp(
        out: Bundle,
        versionCode: Int,
    ) = out.putInt(KEY, versionCode)
}
