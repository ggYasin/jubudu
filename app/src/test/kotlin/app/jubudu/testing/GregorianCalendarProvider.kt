package app.jubudu.testing

import app.jubudu.domain.calendar.CalendarStyle
import app.jubudu.domain.calendar.CalendarStyleProvider

/** The Gregorian default for tests that build a `TransactionNotifier` and do not care about the calendar. */
val GregorianCalendarProvider = CalendarStyleProvider { CalendarStyle() }
