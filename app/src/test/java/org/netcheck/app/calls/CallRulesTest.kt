package org.netcheck.app.calls

import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberFormat
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.netcheck.app.core.CallAction.ALLOWED
import org.netcheck.app.core.CallAction.BLOCKED
import org.netcheck.app.core.CallAction.SPAM
import org.netcheck.app.core.Prefs
import org.netcheck.app.core.Rule
import org.netcheck.app.core.RuleKind
import org.netcheck.app.core.SpamInfo

class CallRulesTest {
    private val us = "+12025550143"
    private val spam = SpamInfo(212, "", "test")
    private val numberRule = Rule(1, RuleKind.NUMBER, us, "", true)
    private val countryRule = Rule(2, RuleKind.CALL_COUNTRY, "US", "", true)

    private fun action(
        prefs: Prefs = Prefs(), rules: List<Rule> = emptyList(), spam: SpamInfo? = null,
        home: String? = "US", emergency: Boolean = false, number: String? = us, country: String = "US",
    ) = decide(Caller(number, "", country, ""), prefs, rules, spam, home, emergency).action

    /** The library's own example numbers, for countries with no reserved fictional numbers. */
    private fun example(region: String, type: PhoneNumberType = PhoneNumberType.MOBILE) = PhoneNumberUtil.getInstance()
        .run { format(getExampleNumberForType(region, type), PhoneNumberFormat.E164) }

    @Test fun rulesBlock() {
        assertEquals(ALLOWED, action())
        assertEquals(BLOCKED, action(rules = listOf(numberRule)))
        assertEquals(BLOCKED, action(rules = listOf(countryRule)))
        assertEquals(ALLOWED, action(rules = listOf(numberRule.copy(enabled = false))))
        assertEquals(BLOCKED, action(spam = spam))
        assertEquals(SPAM, action(Prefs(blockSpamCalls = false), spam = spam))
    }

    @Test fun weakListsOnlyWarn() {
        assertEquals(SPAM, action(spam = spam.copy(warnOnly = true)))
        assertEquals(BLOCKED, action(number = "+34400123456", country = "ES"))
        assertEquals(SPAM, action(Prefs(blockSpamCalls = false), number = "+421888123456", country = "SK"))
        assertEquals(ALLOWED, action(number = "+33162001234", country = "FR"))
    }

    @Test fun allowingComesBeforeBlocking() {
        val all = listOf(numberRule, countryRule)
        assertEquals(ALLOWED, action(Prefs(callBlocking = false), all))
        assertEquals(ALLOWED, action(Prefs(notSpam = setOf(us)), all, spam))
        assertEquals(ALLOWED, action(rules = all, spam = spam, emergency = true))
        assertEquals(ALLOWED, action(Prefs(blockForeignCalls = true), all, number = null, country = "??"))
    }

    @Test fun foreignCallsNeedTwoKnownCountries() {
        val prefs = Prefs(blockForeignCalls = true)
        assertEquals(ALLOWED, action(prefs))
        assertEquals(BLOCKED, action(prefs, home = "CA"))
        assertEquals(ALLOWED, action(prefs, home = null))
        assertEquals(ALLOWED, action(prefs, home = "CA", country = "??"))
    }

    @Test fun regionsThatShareAPrefix() {
        assertEquals("US", parseCaller(us, null).country)
        assertEquals("CA", parseCaller("+16135550178", "US").country)
        assertEquals("RU", parseCaller(example("RU"), "US").country)
        assertEquals("KZ", parseCaller(example("KZ"), "US").country)
        assertEquals("VN", parseCaller(example("VN"), "US").country)
        assertEquals("KP", parseCaller(example("KP"), "US").country)
    }

    @Test fun warningsNeverBlock() {
        fun note(raw: String, recent: Int = 0) =
            decide(parseCaller(raw, "VN"), Prefs(), emptyList(), null, "VN", false, recent).let {
                assertEquals(ALLOWED, it.action)
                it.note
            }
        assertNull(note("+84912345678"))
        assertNull(note("156"))
        assertNull(note("19001234"))
        assertNull(note("+84912345678", recent = 1))
        assertEquals("3 calls in the last hour", note("+84912345678", recent = 2))
        val faked = "No real number has this length, so it is probably faked"
        assertEquals(faked, note("+8491234567890"))
        assertEquals(faked, note("+120255501"))
        assertEquals("Number for automated calls", note("+590598712345"))
    }

    @Test fun localAndUnreadableNumbers() {
        assertEquals(us, parseCaller("(202) 555-0143", "US").e164)
        assertNull(parseCaller("(202) 555-0143", null).e164)
        assertEquals("??", parseCaller("unknown", "US").country)
    }
}
