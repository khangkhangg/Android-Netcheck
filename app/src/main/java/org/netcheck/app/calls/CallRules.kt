package org.netcheck.app.calls

import com.google.i18n.phonenumbers.NumberParseException
import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberFormat
import com.google.i18n.phonenumbers.PhoneNumberUtil.ValidationResult
import com.google.i18n.phonenumbers.geocoding.PhoneNumberOfflineGeocoder
import java.util.Locale
import org.netcheck.app.core.CallAction
import org.netcheck.app.core.Prefs
import org.netcheck.app.core.Rule
import org.netcheck.app.core.RuleKind
import org.netcheck.app.core.SpamInfo

internal const val UNKNOWN_COUNTRY = "??"

/**
 * [e164] is null when the number could not be parsed. [place] is empty when only the country is known.
 * [impossible] means that no number in that country has this length.
 */
internal data class Caller(
    val e164: String?, val display: String, val country: String, val place: String, val impossible: Boolean = false,
)

private val BAD_LENGTHS =
    setOf(ValidationResult.TOO_SHORT, ValidationResult.TOO_LONG, ValidationResult.INVALID_LENGTH)

internal const val SHORT_RING = "One short ring from abroad. Do not call back, it can be costly"

internal data class Verdict(val action: CallAction, val note: String? = null)

internal fun parseCaller(raw: String, home: String?): Caller {
    val util = PhoneNumberUtil.getInstance()
    val number = try {
        util.parse(raw, home)
    } catch (_: NumberParseException) {
        return Caller(null, raw, UNKNOWN_COUNTRY, "")
    }
    // An invalid number, often a faked one, has no region. Its prefix still names the country when only one uses it.
    val country = (util.getRegionCodeForNumber(number) ?: util.getRegionCodesForCountryCode(number.countryCode).singleOrNull())
        ?.takeIf { it.length == 2 } ?: UNKNOWN_COUNTRY
    val place = PhoneNumberOfflineGeocoder.getInstance().getDescriptionForNumber(number, Locale.ENGLISH)
        .takeIf { it != Locale("", country).getDisplayCountry(Locale.ENGLISH) }.orEmpty()
    // Real services call from short numbers such as 156, so those are not judged.
    val impossible = number.nationalNumber >= 1_000_000 && util.isPossibleNumberWithReason(number) in BAD_LENGTHS
    return Caller(
        util.format(number, PhoneNumberFormat.E164), util.format(number, PhoneNumberFormat.INTERNATIONAL),
        country, place, impossible,
    )
}

/** [recent] counts the earlier calls from this number in the last hour. */
internal fun decide(
    caller: Caller, prefs: Prefs, rules: List<Rule>, spam: SpamInfo?, home: String?, emergency: Boolean, recent: Int = 0,
): Verdict {
    if (caller.e164 == null || emergency || caller.e164 in prefs.notSpam) return Verdict(CallAction.ALLOWED)
    fun blockedBy(kind: RuleKind, value: String) = rules.any { it.enabled && it.kind == kind && it.value == value }
    if (prefs.callBlocking) {
        if (blockedBy(RuleKind.NUMBER, caller.e164)) return Verdict(CallAction.BLOCKED, "Number is blocked")
        if (blockedBy(RuleKind.CALL_COUNTRY, caller.country)) return Verdict(CallAction.BLOCKED, "Country is blocked")
        if (prefs.blockForeignCalls && home != null && caller.country != UNKNOWN_COUNTRY && caller.country != home) {
            return Verdict(CallAction.BLOCKED, "Call from abroad")
        }
        if (prefs.blockSpamCalls && spam?.warnOnly == false) return Verdict(CallAction.BLOCKED, reported(spam))
        if (prefs.blockSpamCalls && isSalesNumber(caller.e164)) return Verdict(CallAction.BLOCKED, SALES)
    }
    return when {
        spam != null -> Verdict(CallAction.SPAM, reported(spam))
        isSalesNumber(caller.e164) -> Verdict(CallAction.SPAM, SALES)
        else -> Verdict(CallAction.ALLOWED, warnings(caller, caller.e164, recent))
    }
}

private fun warnings(caller: Caller, e164: String, recent: Int) = listOfNotNull(
    NUMBER_KINDS.entries.find { (_, starts) -> starts.any(e164::startsWith) }?.key,
    "No real number has this length, so it is probably faked".takeIf { caller.impossible },
    "${recent + 1} calls in the last hour".takeIf { recent >= 2 },
).joinToString(". ").ifEmpty { null }

private const val SALES = "Number reserved for sales calls"

/** Spain (BOE-A-2026-8409) and Slovakia (286/2022) allow only sales calls from these. */
private fun isSalesNumber(e164: String) = e164.startsWith("+34400") || e164.startsWith("+421888")

/** Shown but never blocked. The French ranges also carry useful calls, such as city health services. */
private val NUMBER_KINDS = mapOf(
    "Number for automated calls" to
        listOf(162, 163, 270, 271, 377, 378, 424, 425, 568, 569, 948, 949).map { "+33$it" } +
        listOf(
            "+5905987", "+5909475", "+5945988", "+5949476", "+5965989",
            "+5969477", "+2622688", "+2622689", "+2629478", "+2629479",
        ),
    "Premium rate number, costly to call back" to listOf("+979"),
    "Satellite phone, costly to call back" to listOf("+881", "+870"),
)

private fun reported(spam: SpamInfo) = when (spam.reports) {
    0 -> "On a public list: ${spam.source}"
    1 -> "Reported 1 time"
    else -> "Reported ${spam.reports} times"
}
