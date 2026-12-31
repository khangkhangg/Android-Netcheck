package org.netcheck.app.calls

import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberFormat
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class CallChannel { SMS_156, SMS_33700, SMS_7726, FORM_DE, FORM_ES, DO_NOT_CALL }

/** [sim] and [network] are the country codes that Android gives, or null. [caller] is the country of the number. */
internal fun callChannels(sim: String?, network: String?, caller: String): List<CallChannel> = listOfNotNull(
    CallChannel.SMS_156.takeIf { sim.equals("VN", true) || network.equals("VN", true) },
    CallChannel.SMS_33700.takeIf { sim.equals("FR", true) },
    CallChannel.SMS_7726.takeIf { sim.equals("GB", true) },
    CallChannel.FORM_DE.takeIf { sim.equals("DE", true) },
    CallChannel.FORM_ES.takeIf { sim.equals("ES", true) },
    CallChannel.DO_NOT_CALL.takeIf { caller == "US" || sim.equals("US", true) },
)

/** Without accents, because accents make an SMS longer. */
internal fun smsTo156(e164: String, fraud: Boolean, time: ZonedDateTime): String {
    val start = "${if (fraud) "LD" else "V"} ${localNumber(e164, 84)}"
    val what = if (fraud) "Cuoc goi co dau hieu lua dao" else "Cuoc goi rac"
    return "$start $what luc ${time.format(DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy", Locale.ROOT))}"
}

internal fun smsTo33700(e164: String) = "spam vocal ${localNumber(e164, 33)}"

internal fun smsTo7726(e164: String) = "Call ${localNumber(e164, 44)}"

internal fun euFormDetails(e164: String, callingCode: Int, time: ZonedDateTime): String =
    "Number that called: ${localNumber(e164, callingCode)}\n" +
        time.format(DateTimeFormatter.ofPattern("'Date of call: 'dd/MM/yyyy'\nTime of call: 'HH:mm", Locale.ROOT))

internal fun doNotCallDetails(e164: String, time: ZonedDateTime): String =
    "Number that called: ${localNumber(e164, 1)}\n" +
        time.format(DateTimeFormatter.ofPattern("'Date of call: 'MM/dd/yyyy'\nTime of call: 'h:mm a", Locale.US))

/** Digits as dialled inside the country with this [callingCode]. Other numbers stay in E.164. */
private fun localNumber(e164: String, callingCode: Int): String {
    val util = PhoneNumberUtil.getInstance()
    val number = util.parse(e164, null)
    return if (number.countryCode != callingCode) e164
    else util.format(number, PhoneNumberFormat.NATIONAL).filter { it.isDigit() }
}
