package app.jubudu.domain.model

/**
 * What happens when a verification code arrives (setting "When a code
 * arrives"). The stored name is the enum constant name.
 */
enum class CodeArrivalMode {
    /** Codes get no special handling: the message arrives like any other. */
    OFF,

    /** The code is copied to the clipboard; no code notification is posted. */
    COPY_SILENT,

    /** The code is copied and a code notification (with a Copy action) is posted. Default. */
    COPY_AND_NOTIFY,

    /** The code is shown in a popup window (the overlay arrives in a later release; until then a heads-up code notification stands in). */
    POPUP,
    ;

    companion object {
        val DEFAULT = COPY_AND_NOTIFY

        /** Tolerant reader for stored values and old backups: null or unknown gives [DEFAULT]. */
        fun fromStored(name: String?): CodeArrivalMode = entries.firstOrNull { it.name == name } ?: DEFAULT

        /** One-time migration of the old boolean "Auto copy" setting (true meant copy and the code notification). */
        fun fromLegacyAutoCopy(autoCopy: Boolean): CodeArrivalMode = if (autoCopy) COPY_AND_NOTIFY else OFF
    }
}
