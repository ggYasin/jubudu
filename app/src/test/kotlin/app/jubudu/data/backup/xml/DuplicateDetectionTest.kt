package app.jubudu.data.backup.xml

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DuplicateDetectionTest {
    private val d = 1767200000123L

    @Test
    fun dateMatchesExactOrTruncatedToSeconds() {
        assertThat(DuplicateDetection.smsMatches(d, "hi", "+989000000001", d, "hi", "+989000000001")).isTrue()
        assertThat(DuplicateDetection.smsMatches(1767200000000L, "hi", "+989000000001", d, "hi", "+989000000001")).isTrue()
        assertThat(DuplicateDetection.smsMatches(d, "hi", "+989000000001", 1767200000000L, "hi", "+989000000001")).isFalse()
        assertThat(DuplicateDetection.smsMatches(d + 1, "hi", "+989000000001", d, "hi", "+989000000001")).isFalse()
    }

    @Test
    fun bodyMustBeExactButNullEqualsEmpty() {
        assertThat(DuplicateDetection.smsMatches(d, "hi", "a1", d, "Hi", "a1")).isFalse()
        assertThat(DuplicateDetection.smsMatches(d, null, "a1", d, "", "a1")).isTrue()
    }

    @Test
    fun addressVariants() {
        val m = DuplicateDetection::addressesMatch
        assertThat(m("+98 (900) 000-0001", "+989000000001")).isTrue()
        assertThat(m("+989000000001", "09000000001")).isTrue()
        assertThat(m("+989000000001", "9000000001")).isTrue()
        assertThat(m("09000000001", "+989000000001")).isTrue()
        assertThat(m("Bank Shahr", "Bank Shahr")).isTrue()
        assertThat(m("Bank Shahr", "Bank Melli")).isFalse()
        assertThat(m("+989000000001", "09000000002")).isFalse()
        // remainder shorter than 7 digits never matches
        assertThat(m("+98123456", "0123456")).isFalse()
        // Persian digits are folded
        assertThat(m("۰۹۰۰۰۰۰۰۰۰۱", "09000000001")).isTrue()
    }

    @Test
    fun existingEmptyAddressIsNeverADuplicate() {
        assertThat(DuplicateDetection.smsMatches(d, "hi", "", d, "hi", "")).isFalse()
        val idx = SmsDuplicateIndex()
        idx.add(d, "hi", "")
        idx.add(d, "hi", "+989000000001")
        assertThat(idx.isDuplicate(d, "hi", "+989000000001")).isFalse() // empty candidate first ends the check
        val idx2 = SmsDuplicateIndex()
        idx2.add(d, "hi", "+989000000001")
        idx2.add(d, "hi", "")
        assertThat(idx2.isDuplicate(d, "hi", "09000000001")).isTrue()
    }

    @Test
    fun indexCatchesDuplicatesInsideTheBackupToo() {
        val idx = SmsDuplicateIndex()
        idx.add(1767200000000L, "سلام", "+989000000001")
        assertThat(idx.checkAndAdd(1767200000999L, "سلام", "09000000001")).isFalse() // different ms, not same
        assertThat(idx.checkAndAdd(1767200000999L, "سلام", "09000000001")).isTrue() // second time
        assertThat(idx.checkAndAdd(1767200000000L, "سلام", "09000000001")).isTrue() // truncated date of the 999 one
        assertThat(idx.checkAndAdd(1767200000000L, "other", "09000000001")).isFalse()
        assertThat(idx.size).isEqualTo(3)
    }

    @Test
    fun mmsRule() {
        val m = DuplicateDetection::mmsMatches
        assertThat(m(10, "a", null, 10, "a", null)).isTrue()
        assertThat(m(10, "a", "t1", 10, "b", "t1")).isFalse()
        assertThat(m(10, null, null, 10, null, null)).isTrue() // documented weakness of the original
        assertThat(m(10, "a", "t1", 11, "a", "t1")).isFalse()
        assertThat(m(10, null, "proto:x", 10, null, "smsbr-x")).isTrue()
        assertThat(m(10, null, "t1", 10, null, "t2")).isFalse()
    }
}
