package org.netcheck.app.calls

import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberFormat

internal const val MAX_IMPORT_BYTES = 2 * 1024 * 1024
internal const val MAX_IMPORT_NUMBERS = 5_000

/** [numbers] are in E.164. [unread] counts the lines without a valid number. */
internal class FoundNumbers(val numbers: Set<String>, val unread: Int)

/** Stops as soon as there is one number more than [MAX_IMPORT_NUMBERS]. */
internal fun findNumbers(lines: Sequence<String>, home: String): FoundNumbers {
    val util = PhoneNumberUtil.getInstance()
    val numbers = LinkedHashSet<String>()
    var unread = 0
    for (line in lines) {
        var found = false
        for (match in util.findNumbers(line, home)) {
            found = true
            numbers += util.format(match.number(), PhoneNumberFormat.E164)
            if (numbers.size > MAX_IMPORT_NUMBERS) return FoundNumbers(numbers, unread)
        }
        if (!found && line.isNotBlank()) unread++
    }
    return FoundNumbers(numbers, unread)
}
