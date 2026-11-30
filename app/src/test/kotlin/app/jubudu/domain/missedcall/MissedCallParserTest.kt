package app.jubudu.domain.missedcall

import app.jubudu.domain.irfinance.IrDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MissedCallParserTest {
    private val ad = "برای فعال سازی بسته جدید #70*1 را شماره گیری کنید my.irancell.ir/x"

    private fun sentence(
        date: String,
        time: String,
        n: Int,
        number: String,
    ) = "شما در تاریخ $date $time تعداد $n تماس از $number داشته اید."

    @Test
    fun singleSentence() {
        val body = sentence("10/08/1405", "18:57", 1, "+989000000001") + "  " + ad
        val notice = MissedCallParser.parse(body)!!
        assertEquals(1, notice.calls.size)
        assertEquals("+989000000001", notice.calls[0].callerNumber)
        assertEquals(1, notice.calls[0].count)
        val t = Instant.ofEpochMilli(notice.calls[0].callTimeMillis).atZone(IrDate.ZONE)
        assertEquals(2026, t.year)
        assertEquals(11, t.monthValue)
        assertEquals(1, t.dayOfMonth)
        assertEquals(18, t.hour)
        assertEquals(57, t.minute)
        assertTrue(body.substring(notice.usefulEnd).trim() == ad)
    }

    @Test
    fun twoSentencesOutOfOrderWithArabicLetters() {
        val body =
            (sentence("10/08/1405", "18:58", 2, "+982188880002") + " " + sentence("10/08/1405", "18:57", 1, "+989000000003") + "  " + ad)
                .replace('ی', 'ي')
        val notice = MissedCallParser.parse(body)!!
        assertEquals(listOf(2, 1), notice.calls.map { it.count })
        assertEquals("+982188880002", notice.calls[0].callerNumber)
        assertTrue(notice.calls[0].callTimeMillis > notice.calls[1].callTimeMillis)
    }

    @Test
    fun notANoticeOrInvalid() {
        assertNull(MissedCallParser.parse("سلام، فردا میایی؟"))
        assertNull(MissedCallParser.parse(ad + " " + sentence("10/08/1405", "18:57", 1, "+989000000001")))
        assertNull(MissedCallParser.parse(sentence("10/13/1405", "18:57", 1, "+989000000001")))
        assertNull(MissedCallParser.parse(sentence("10/08/1405", "25:57", 1, "+989000000001")))
    }

    @Test
    fun displaySplitAndPreview() {
        val body = sentence("10/08/1405", "18:57", 1, "+989000000001") + "  " + ad
        val split = MissedCallDisplay.split(body)!!
        assertEquals(sentence("10/08/1405", "18:57", 1, "+989000000001"), split.useful)
        assertEquals(ad, split.muted)
        assertEquals(split.useful, MissedCallDisplay.previewText(body))
        assertEquals("hello", MissedCallDisplay.previewText("hello"))
        assertNull(MissedCallDisplay.split("hello"))
    }
}
