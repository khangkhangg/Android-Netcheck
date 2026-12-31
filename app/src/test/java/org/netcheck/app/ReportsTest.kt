package org.netcheck.app

import java.net.URLDecoder
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.netcheck.app.calls.CallChannel.DO_NOT_CALL
import org.netcheck.app.calls.CallChannel.FORM_DE
import org.netcheck.app.calls.CallChannel.FORM_ES
import org.netcheck.app.calls.CallChannel.SMS_156
import org.netcheck.app.calls.CallChannel.SMS_33700
import org.netcheck.app.calls.CallChannel.SMS_7726
import org.netcheck.app.calls.MAX_IMPORT_NUMBERS
import org.netcheck.app.calls.callChannels
import org.netcheck.app.calls.doNotCallDetails
import org.netcheck.app.calls.euFormDetails
import org.netcheck.app.calls.findNumbers
import org.netcheck.app.calls.smsTo156
import org.netcheck.app.calls.smsTo33700
import org.netcheck.app.calls.smsTo7726
import org.netcheck.app.scan.AppReport

class ReportsTest {
    private val time = ZonedDateTime.of(2026, 12, 7, 14, 5, 0, 0, ZoneOffset.UTC)

    @Test fun channelsFitTheSimAndNumber() {
        assertEquals(listOf(SMS_156), callChannels("vn", "vn", "VN"))
        assertEquals(listOf(SMS_156, DO_NOT_CALL), callChannels("us", "vn", "VN"))
        assertEquals(listOf(FORM_DE, DO_NOT_CALL), callChannels("de", "de", "US"))
        assertEquals(listOf(SMS_33700), callChannels("fr", "de", "FR"))
        assertEquals(listOf(SMS_7726), callChannels("gb", "gb", "GB"))
        assertEquals(listOf(FORM_ES), callChannels("es", "es", "ES"))
        assertTrue(callChannels(null, "", "??").isEmpty())
    }

    @Test fun messageTo156() {
        assertEquals("V 0912345678 Cuoc goi rac luc 14:05 07/12/2026", smsTo156("+84912345678", false, time))
        assertEquals("LD +12025550143 Cuoc goi co dau hieu lua dao luc 14:05 07/12/2026", smsTo156("+12025550143", true, time))
    }

    @Test fun europeanReports() {
        assertEquals("spam vocal 0612345678", smsTo33700("+33612345678"))
        assertEquals("spam vocal +12025550143", smsTo33700("+12025550143"))
        assertEquals("Call 07123456789", smsTo7726("+447123456789"))
        assertEquals(
            "Number that called: 03012345678\nDate of call: 07/12/2026\nTime of call: 14:05",
            euFormDetails("+493012345678", 49, time),
        )
    }

    @Test fun detailsForDoNotCall() = assertEquals(
        "Number that called: 2025550143\nDate of call: 12/07/2026\nTime of call: 2:05 PM",
        doNotCallDetails("+12025550143", time),
    )

    @Test fun issueHoldsOnlyTheAppAndIsEncoded() {
        val report = AppReport("Bad`\n@app & co", "com.bad", "com.store", "ab12")
        val body = URLDecoder.decode(report.issueUrl.substringAfter("&body="), "UTF-8")
        assertEquals("App name: `Bad @app & co`\nPackage name: `com.bad`\nSHA-256 of the APK: `ab12`", body)
    }

    @Test fun numbersInTextAndCsv() {
        val lines = sequenceOf(
            "number,name,date", "0912345678,Loan,2026-12-07", "+84 912 345 678", "\"(202) 555-0143\"", "",
            "+1 202-555-0143; +84912345679",
        )
        val found = findNumbers(lines, "VN")
        assertEquals(listOf("+84912345678", "+12025550143", "+84912345679"), found.numbers.toList())
        assertEquals(2, found.unread)
        assertTrue(findNumbers(sequenceOf("0912345678"), "").numbers.isEmpty())
    }

    @Test fun importStopsAfterTheLimit() {
        val lines = generateSequence(912_000_000) { it + 1 }.map { "0$it" }
        assertEquals(MAX_IMPORT_NUMBERS + 1, findNumbers(lines, "VN").numbers.size)
    }
}
