package org.netcheck.app.calls

import com.google.i18n.phonenumbers.NumberParseException
import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberFormat
import com.google.i18n.phonenumbers.geocoding.PhoneNumberOfflineGeocoder
import java.util.Locale
import org.netcheck.app.core.CallAction
import org.netcheck.app.core.Prefs
import org.netcheck.app.core.Rule
import org.netcheck.app.core.RuleKind
import org.netcheck.app.core.SpamInfo

internal const val UNKNOWN_COUNTRY = "??"

/** [e164] is null when the number could not be parsed. [place] is empty when only the country is known. */
internal data class Caller(val e164: String?, val display: String, val country: String, val place: String)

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
    return Caller(util.format(number, PhoneNumberFormat.E164), util.format(number, PhoneNumberFormat.INTERNATIONAL), country, place)
}

internal fun decide(
    caller: Caller, prefs: Prefs, rules: List<Rule>, spam: SpamInfo?, home: String?, emergency: Boolean,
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
        else -> Verdict(CallAction.ALLOWED, NUMBER_KINDS.entries.find { (_, starts) -> starts.any(caller.e164::startsWith) }?.key)
    }
}

private const val SALES = "Number reserved for sales calls"

/** Spain (BOE-A-2026-8409) and Slovakia (286/2022) allow only sales calls from these. */
private fun isSalesNumber(e164: String) = e164.startsWith("+34400") || e164.startsWith("+421888")

/** Shown but never blocked. The French ranges also carry useful calls, such as city health services. */
private val NUMBER_KINDS = mapOf(
    "Number for automated calls" to
        listOf(162, 163, 270, 271, 377, 378, 424, 425, 568, 569, 948, 949).map { "+33$it" },
    "Premium rate number, costly to call back" to listOf("+979"),
    "Satellite phone, costly to call back" to listOf("+881", "+870"),
)

private fun reported(spam: SpamInfo) = when (spam.reports) {
    0 -> "On a public list: ${spam.source}"
    1 -> "Reported 1 time"
    else -> "Reported ${spam.reports} times"
}
