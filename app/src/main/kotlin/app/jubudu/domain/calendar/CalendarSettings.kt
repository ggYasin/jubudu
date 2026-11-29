package app.jubudu.domain.calendar

/** Which calendar every date in the app is written in (requirement F13). Stored by name. */
enum class CalendarSystem { GREGORIAN, SHAMSI }

/** Month names of Shamsi dates: Latin transliterations or Persian script. */
enum class ShamsiMonthNames { LATIN, PERSIAN }

/** Digits of Shamsi dates: ASCII or Persian. */
enum class ShamsiDigits { ASCII, PERSIAN }

/**
 * The four calendar choices as one value, so a view model or a composition local carries one thing.
 * [shamsiNames] and [shamsiDigits] only matter while [system] is [CalendarSystem.SHAMSI].
 */
data class CalendarStyle(
    val system: CalendarSystem = CalendarSystem.GREGORIAN,
    val shamsiNames: ShamsiMonthNames = ShamsiMonthNames.LATIN,
    val shamsiDigits: ShamsiDigits = ShamsiDigits.ASCII,
) {
    val isShamsi: Boolean get() = system == CalendarSystem.SHAMSI

    val shamsiOptions: ShamsiFormatOptions
        get() =
            ShamsiFormatOptions(
                persianNames = shamsiNames == ShamsiMonthNames.PERSIAN,
                persianDigits = shamsiDigits == ShamsiDigits.PERSIAN,
            )
}

/**
 * The current [CalendarStyle] as a synchronous read, for code on the receive path (notifications) that must never
 * read the DataStore per message. Backed by a warm cache that waits briefly for the first real emission, so a cold
 * start does not format with the Gregorian initial value (see `DataModule.provideCalendarStyleProvider`).
 */
fun interface CalendarStyleProvider {
    suspend fun current(): CalendarStyle
}
