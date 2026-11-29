package app.jubudu.data.backup

import app.jubudu.domain.model.Category
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.TimeUnit

class VerdictRecordTest {
    @get:Rule
    val timeout: Timeout = Timeout(30, TimeUnit.SECONDS)

    @Test
    fun `a record round-trips through json`() {
        val r = VerdictRecord("junkco", 1_700_000_000_000L, -42L, Category.SPAM, 5L)
        assertThat(VerdictRecord.fromJson(r.toJson())).isEqualTo(r)
    }

    @Test
    fun `incomplete or unknown entries are skipped`() {
        val bad = """{"senderKey":"a","timestamp":1,"bodyHash":2,"category":"NOPE"}"""
        val good = """{"senderKey":"a","timestamp":1,"bodyHash":2,"category":"IMPORTANT"}"""
        val doc = Json.parseToJsonElement("[$bad,{\"x\":1},5,$good]")
        val list = VerdictRecord.listFromJson(doc)
        assertThat(list).hasSize(1)
        assertThat(list.single().category).isEqualTo(Category.IMPORTANT)
        assertThat(VerdictRecord.listFromJson(null)).isEmpty()
    }
}
