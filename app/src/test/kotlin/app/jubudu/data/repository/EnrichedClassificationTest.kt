package app.jubudu.data.repository

import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.model.CategorizationResult
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.SubCategory
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test

class EnrichedClassificationTest {
    private val json = Json

    private val base =
        MessageEntity(
            threadId = 1L,
            sender = "S",
            normalizedSender = "s",
            body = "b",
            timestamp = 5L,
            isRead = true,
            category = Category.UNKNOWN,
            subCategory = SubCategory.BILL,
            extractedOtp = "old",
            extractedDataJson = "{\"old\":\"1\"}",
        )

    private fun enriched(
        category: Category,
        sub: SubCategory?,
        extracted: Map<String, String>,
        otp: String?,
    ) = MessageRepositoryImpl.Enriched(
        result = CategorizationResult(category, sub, extracted),
        extracted = extracted,
        otpCode = otp,
        transaction = null,
        reminder = null,
    )

    @Test
    fun `copies all four classification fields and nothing else`() {
        val out =
            base.withClassification(
                enriched(Category.OTP, SubCategory.OTP, mapOf("otp_code" to "1111"), "4821"),
                json,
            )
        assertThat(out.category).isEqualTo(Category.OTP)
        assertThat(out.subCategory).isEqualTo(SubCategory.OTP)
        assertThat(out.extractedOtp).isEqualTo("4821")
        assertThat(out.extractedDataJson).isEqualTo("{\"otp_code\":\"1111\"}")
        val restored =
            out.copy(
                category = base.category,
                subCategory = base.subCategory,
                extractedOtp = base.extractedOtp,
                extractedDataJson = base.extractedDataJson,
            )
        assertThat(restored).isEqualTo(base)
    }

    @Test
    fun `empty extracted map becomes null json and absent otp stays null`() {
        val out = base.withClassification(enriched(Category.PERSONAL, null, emptyMap(), null), json)
        assertThat(out.extractedDataJson).isNull()
        assertThat(out.extractedOtp).isNull()
        assertThat(out.subCategory).isNull()
    }

    @Test
    fun `null enrichment yields personal with nothing extracted`() {
        val out = base.withClassification(null, json)
        assertThat(out.category).isEqualTo(Category.PERSONAL)
        assertThat(out.subCategory).isNull()
        assertThat(out.extractedOtp).isNull()
        assertThat(out.extractedDataJson).isNull()
    }
}
