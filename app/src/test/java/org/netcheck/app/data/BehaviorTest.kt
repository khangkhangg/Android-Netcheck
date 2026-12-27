package org.netcheck.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.netcheck.app.core.Risk
import org.netcheck.app.core.RiskReason
import org.netcheck.app.core.RiskReason.Kind
import org.netcheck.app.core.scoreOf

class BehaviorTest {
    private fun reason(kind: Kind, title: String = kind.name) = RiskReason(kind, title, "")
    private fun every(minutes: Int, count: Int = 12, shift: (Int) -> Long = { 0 }) =
        List(count) { it * minutes * 60_000L + shift(it) }

    @Test fun signsAddUp() {
        assertEquals(Risk.WATCH, riskOf(listOf(reason(Kind.SCREEN_READER))))
        assertEquals(Risk.WATCH, riskOf(listOf(reason(Kind.SCREEN_READER), reason(Kind.SIDELOADED))))
        assertEquals(Risk.HIGH, riskOf(listOf(reason(Kind.SCREEN_READER), reason(Kind.SIDELOADED), reason(Kind.HIDDEN))))
        assertEquals(Risk.HIGH, riskOf(listOf(reason(Kind.SCREEN_READER), reason(Kind.SIDELOADED), reason(Kind.TRAFFIC))))
        assertEquals(65, scoreOf(listOf(reason(Kind.COUNTRY, "A"), reason(Kind.COUNTRY, "B"))))
        assertEquals(100, scoreOf(listOf(reason(Kind.SPYWARE), reason(Kind.COUNTRY))))
    }

    @Test fun regularContacts() {
        assertEquals(15 * 60_000L, regularGap(every(15)))
        assertEquals(15 * 60_000L, regularGap(every(15) { it % 3 * 10_000L } + every(15) { 2_000L }))
        assertNull(regularGap(every(15, count = 9)))
        assertNull(regularGap(List(20) { it * it * 60_000L }))
        assertNull(regularGap(emptyList()))
    }

    @Test fun namedServersNeedAnotherSign() {
        fun found(named: Boolean, vararg scan: RiskReason) =
            behaviorReasons(emptyList(), listOf(Contacts("a", "x", named, every(15))), mapOf("a" to scan.toList())) { "$it" }["a"]
        assertNull(found(named = true))
        assertNull(found(named = true, reason(Kind.TRACKER)))
        assertTrue("x, about every 15 minutes." in found(named = true, reason(Kind.SCREEN_READER))!!.single().detail)
        assertEquals(Kind.TRAFFIC, found(named = false)!!.single().kind)
    }

    @Test fun onlyLargeUploadsCount() {
        fun found(vararg days: Unseen) = behaviorReasons(days.toList(), emptyList(), emptyMap()) { "$it B" }["a"]
        assertNull(found(Unseen("a", 4_000_000, 0), Unseen("a", 4_000_000, 0)))
        assertNull(found(Unseen("a", 9_000_000, 8_000_000)))
        assertTrue("9000000 B" in found(Unseen("a", 6_000_000, 0), Unseen("a", 9_000_000, 1_000_000))!!.single().detail)
    }
}
