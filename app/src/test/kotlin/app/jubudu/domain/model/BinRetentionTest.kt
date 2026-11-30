package app.jubudu.domain.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BinRetentionTest {
    private val day = 24L * 60 * 60 * 1000

    @Test
    fun `the default is 30 days`() {
        assertThat(BinRetention.DEFAULT).isEqualTo(BinRetention.DAYS_30)
    }

    @Test
    fun `cutoff is now minus the retention, and never for forever`() {
        val now = 100 * day
        assertThat(BinRetention.DAYS_7.cutoffMs(now)).isEqualTo(93 * day)
        assertThat(BinRetention.DAYS_30.cutoffMs(now)).isEqualTo(70 * day)
        assertThat(BinRetention.DAYS_90.cutoffMs(now)).isEqualTo(10 * day)
        assertThat(BinRetention.FOREVER.cutoffMs(now)).isNull()
    }

    @Test
    fun `purge instant is the binning time plus the retention`() {
        assertThat(BinRetention.DAYS_7.purgeAtMs(5 * day)).isEqualTo(12 * day)
        assertThat(BinRetention.FOREVER.purgeAtMs(5 * day)).isNull()
    }
}
