package app.jubudu.domain.iranrules

/** Per-call switches of a [CodeExtractor] (rules-port-spec 2.3, step 1 and the F24 conversation overrides). */
data class CodeFlags(
    /** The conversation is marked "never retrieve codes": nothing is extracted. */
    val neverRetrieveCodes: Boolean = false,
)

/** Whether a found value is an ordinary code or a delivery hand-over code (a copy chip, never auto-copied). */
enum class CodeKind { CODE, HANDOVER }

/** Which stage of the pipeline produced the value. */
enum class CodeStep {
    /** A keyword followed by the code (filler words allowed in between). */
    KEYWORD_THEN_CODE,

    /** The bare word for code in the label form (`<keyword> <up to 3 words>: <code>`), without a context word. */
    LABEL_FORM,

    /** A delivery hand-over qualifier followed the keyword. */
    HANDOVER_QUALIFIER,

    /** The code stands before a keyword (`<code> ... <keyword>`), the message holds a context word. */
    CODE_BEFORE_KEYWORD,

    /** English "NNN NNN to verify", joined to one value. */
    ENGLISH_SPLIT_VERIFY,

    /** The message is only a bank header in asterisks and a 4-8 digit number. */
    BARE_BANK_FORM,
}

/** Why no code was produced. */
enum class NoCodeReason {
    /** The conversation override says never retrieve codes. */
    OVERRIDE,

    /** The body has no text after normalisation. */
    EMPTY_TEXT,

    /** A veto phrase cancelled the code; [CodeResult.None.vetoFile] names the list. */
    VETO,

    /** No active keyword occurs in the text. */
    NO_KEYWORD,

    /** Keywords occur, but only the weak keyword without a context word (and not in the label form). */
    WEAK_KEYWORD_WITHOUT_CONTEXT,

    /** Every keyword occurrence is followed by a non-secret qualifier (tracking, national id ...). */
    NON_SECRET_QUALIFIER,

    /** Keywords occur but no candidate token follows them within the window and the gap limits. */
    NO_CANDIDATE,

    /** The candidate is an Iranian mobile or Tehran landline number. */
    PHONE_LIKE,

    /** The candidate is part of a date or a time. */
    DATE_OR_TIME,

    /** The candidate is part of an amount, or followed by a currency, thousand, size or percent word. */
    AMOUNT_LIKE,

    /** The candidate is a card fragment: masked card, or right after the card word. */
    CARD_FRAGMENT,

    /** The candidate is a digit run longer than ten digits. */
    LONG_DIGIT_RUN,

    /** The candidate has the wrong length or too few digits for its shape. */
    BAD_SHAPE,

    /** The candidate sits next to `*` or `#` (USSD form). */
    STAR_OR_HASH,

    /** The candidate is glued to `@` or to a dot inside a word (address, domain). */
    GLUED_TO_ADDRESS,
}

/** The outcome of one extraction. */
sealed interface CodeResult {
    /**
     * A code. [value] is the code with hyphens removed. [start] and [endExclusive] are offsets in the ORIGINAL body
     * (through the normaliser's offset map; for the joined English form they span both groups).
     */
    data class Code(
        val value: String,
        val kind: CodeKind,
        val step: CodeStep,
        val start: Int,
        val endExclusive: Int,
    ) : CodeResult

    /** No code. [vetoFile] is the veto list's name (for example `veto-discount`) when [reason] is [NoCodeReason.VETO]. */
    data class None(
        val reason: NoCodeReason,
        val vetoFile: String? = null,
    ) : CodeResult
}

/** Extracts a verification code from a message body. Pure function of its arguments. */
interface CodeExtractor {
    /**
     * @param body the raw message body (normalised internally through the rule text)
     * @param sender the raw sender address; reserved (the Iranian algorithm does not use it)
     */
    fun extract(
        body: String,
        sender: String? = null,
        flags: CodeFlags = CodeFlags(),
    ): CodeResult
}
