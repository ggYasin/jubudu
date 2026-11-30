package app.jubudu.notification

/** The current time, injectable so the age of a code message is testable. */
fun interface WallClock {
    fun nowMs(): Long
}
