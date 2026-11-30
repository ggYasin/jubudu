package app.jubudu.domain.model

/** The unit Iranian amounts are DISPLAYED in. Amounts are always stored in Rial; Toman is `rial / 10`. */
enum class IranUnit(
    /** The unit word written after the number. */
    val label: String,
) {
    TOMAN("تومان"),
    RIAL("ریال"),
}

/** The user's display choices for Iranian amounts (see [MoneyFormat.iranDisplay]). */
data class IranDisplay(
    val unit: IranUnit = IranUnit.TOMAN,
    val persianDigits: Boolean = false,
)
