package app.jubudu.ui.finance

/**
 * Our own simple bank tiles (a rounded square in the bank's well-known colour with a short Persian name in white).
 * No official logo is copied or downloaded: the tiles are drawn by [BankIconTile]. The key is the pack's bank key
 * (rules/iran/finance, brands.txt); [keyFor] maps a stored bank name or a sender id to it.
 */
data class IranBankIcon(
    val key: String,
    /** The short Persian name drawn on the tile. */
    val label: String,
    /** Opaque ARGB of the tile. */
    val argb: Long,
    /** Persian name fragments (normalised: yeh/keheh, spaces) that identify the bank in a stored bank name. */
    val names: List<String>,
    /** Latin or numeric sender ids (spaces, dashes and a leading plus are ignored). */
    val ids: List<String> = emptyList(),
)

object IranBankIcons {
    // Order matters: the more specific names come first ("توسعه صادرات" before "صادرات", "پست بانک" before generic ones).
    val all: List<IranBankIcon> =
        listOf(
            IranBankIcon("toseesaderat", "ت.ص", 0xFF283593, listOf("توسعه صادرات")),
            IranBankIcon("toseetaavon", "ت.ت", 0xFF3949AB, listOf("توسعه تعاون")),
            IranBankIcon("sanatmadan", "ص.م", 0xFF546E7A, listOf("صنعت و معدن")),
            IranBankIcon("postbank", "پست", 0xFF558B2F, listOf("پست بانک", "پستبانک")),
            IranBankIcon("pasargad", "پاسارگاد", 0xFFB8860B, listOf("پاسارگاد"), listOf("b.pasargad")),
            IranBankIcon("tejarat", "تجارت", 0xFF1B3F8B, listOf("بانک تجارت"), listOf("tejaratbank", "50001080", "98200070")),
            IranBankIcon(
                "shahr",
                "شهر",
                0xFFE53935,
                listOf("بانک شهر", "شهرنت"),
                listOf("bankshahr", "98200035", "9820003501", "9820003502"),
            ),
            IranBankIcon(
                "melli",
                "ملی",
                0xFF1E5AA8,
                listOf("بانک ملی"),
                listOf("bankmelli", "9830009417", "9820004000", "98200080", "981000800"),
            ),
            IranBankIcon("mellat", "ملت", 0xFFB71C1C, listOf("بانک ملت"), listOf("bankmellat")),
            IranBankIcon("ayandeh", "آینده", 0xFF7B4A2B, listOf("بانک آینده"), listOf("ayandehbank", "ba24")),
            IranBankIcon("sepah", "سپه", 0xFF0277BD, listOf("بانک سپه"), listOf("banksepah")),
            IranBankIcon("saderat", "صادرات", 0xFF1B4F9C, listOf("بانک صادرات"), listOf("9820004008")),
            IranBankIcon("maskan", "مسکن", 0xFFEF6C00, listOf("بانک مسکن"), listOf("bankmaskan", "maskanbank", "v.maskan")),
            IranBankIcon("karafarin", "کارآفرین", 0xFF00897B, listOf("کارآفرین", "کارافرین"), listOf("b.karafarin", "98200004321")),
            IranBankIcon("parsian", "پارسیان", 0xFF8E1B3D, listOf("پارسیان"), listOf("parsianbank", "50001099")),
            IranBankIcon("mehriran", "مهر", 0xFF2E7D32, listOf("مهر ایران", "مهرایران", "قرض الحسنه مهر")),
            IranBankIcon("refah", "رفاه", 0xFF0D47A1, listOf("بانک رفاه")),
            IranBankIcon("hibank", "های", 0xFF8E24AA, listOf("هی بانک"), listOf("hibank")),
            IranBankIcon("keshavarzi", "کشاورزی", 0xFF388E3C, listOf("بانک کشاورزی")),
            IranBankIcon("saman", "سامان", 0xFF0288D1, listOf("بانک سامان")),
            IranBankIcon("eghtesadnovin", "ا.نو", 0xFF7B1FA2, listOf("اقتصاد نوین")),
            IranBankIcon("sina", "سینا", 0xFF00838F, listOf("بانک سینا")),
            IranBankIcon("resalat", "رسالت", 0xFF5D4037, listOf("بانک رسالت", "قرض الحسنه رسالت")),
            IranBankIcon("day", "دی", 0xFF00695C, listOf("بانک دی")),
            IranBankIcon("sarmayeh", "سرمایه", 0xFF455A64, listOf("بانک سرمایه")),
            IranBankIcon("gardeshgari", "گردشگری", 0xFF26A69A, listOf("بانک گردشگری")),
            IranBankIcon("khavarmianeh", "خاورمیانه", 0xFFAD1457, listOf("بانک خاورمیانه")),
            IranBankIcon("iranzamin", "ایران زمین", 0xFF6D4C41, listOf("ایران زمین", "ایرانزمین")),
        )

    private val byKey: Map<String, IranBankIcon> = all.associateBy { it.key }

    fun byKey(key: String?): IranBankIcon? = key?.let(byKey::get)

    /** Persian text form: Arabic yeh/keheh to Persian, ZWNJ and runs of spaces to one space, lower case. */
    internal fun normalise(text: String): String =
        text
            .replace('ي', 'ی')
            .replace('ك', 'ک')
            .replace('‌', ' ')
            .lowercase()
            .trim()
            .replace(Regex("\\s+"), " ")

    private fun compactId(text: String): String = normalise(text).filter { it.isLetterOrDigit() || it == '.' }

    /** The bank key for a stored bank name ("بانک شهر") or a sender id ("bank melli", "+9820003502"); null when unknown. */
    fun keyFor(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val persian = normalise(text)
        all.firstOrNull { b -> b.names.any { persian.contains(normalise(it)) } }?.let { return it.key }
        val compact = compactId(text)
        if (compact.isEmpty()) return null
        return all.firstOrNull { b -> b.ids.any { id -> idMatches(compact, id) } }?.key
    }

    private fun idMatches(
        compact: String,
        id: String,
    ): Boolean = compact == id || (compact.length > 4 && id.any { it.isLetter() } && compact.contains(id))
}
