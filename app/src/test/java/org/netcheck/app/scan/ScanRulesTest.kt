package org.netcheck.app.scan

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.netcheck.app.core.RiskReason.Kind

class ScanRulesTest {
    private fun kinds(app: AppFacts) = reasonsFor(app).map { it.kind }

    @Test fun missingIconAloneIsNotFlagged() {
        assertEquals(emptyList<Kind>(), kinds(AppFacts("Keyboard", hasIcon = false)))
        assertEquals(emptyList<Kind>(), kinds(AppFacts("Phone services", system = true, hasIcon = false, deviceAdmin = true)))
        assertEquals(listOf(Kind.SCREEN_READER, Kind.HIDDEN), kinds(AppFacts("Helper", hasIcon = false, readsScreen = true)))
    }

    @Test fun permissionsAreJudgedByKindOfApp() {
        val mix = setOf("microphone", "location", "messages")
        assertEquals(listOf(Kind.PERMISSION), kinds(AppFacts("Chat", canUse = mix)))
        assertEquals(emptyList<Kind>(), kinds(AppFacts("Messages", canUse = mix, handlesCalls = true)))
        assertEquals(emptyList<Kind>(), kinds(AppFacts("Maps", canUse = setOf("location"))))
        assertEquals("Can use contacts and location",
            reasonsFor(AppFacts("Bright Flashlight", canUse = setOf("location", "contacts"))).single().title)
    }

    @Test fun onlyListMatchesAreCalledSpyware() {
        val exact = reasonsFor(AppFacts("A", system = true, spyware = "Example")).single()
        assertEquals(Kind.SPYWARE, exact.kind)
        assertTrue("get help first" in exact.detail)
        val watch = reasonsFor(AppFacts("A", spyware = "Example (watchware)")).single()
        assertEquals(Kind.SPYWARE to MONITORING_APP, watch.kind to watch.title)
        assertTrue("get help first" in watch.detail)
        assertEquals(Kind.PERMISSION, reasonsFor(AppFacts("A", spyware = "Example (name match only)")).single().kind)
        assertEquals(listOf(Kind.SIDELOADED, Kind.SIDELOADED),
            kinds(AppFacts("A", sideloaded = true, spyware = "Example (name match only)")))
    }

    @Test fun readsClassNamesAndRejectsBrokenDex() {
        val name = "Lcom/example/Ads;"
        val dex = ByteBuffer.allocate(200).order(ByteOrder.LITTLE_ENDIAN)
        dex.putInt(0, 0x0a786564)
        dex.putInt(60, 112).putInt(68, 116).putInt(96, 1).putInt(100, 120)
        dex.putInt(112, 152)
        dex.put(152, name.length.toByte())
        name.forEachIndexed { i, c -> dex.put(153 + i, c.code.toByte()) }
        assertEquals(listOf("com.example.Ads"), dexClasses(dex).toList())

        dex.putInt(112, 1_000_000)
        assertThrows(IndexOutOfBoundsException::class.java) { dexClasses(dex).toList() }
        assertThrows(IOException::class.java) { dexClasses(ByteBuffer.allocate(200)).toList() }
    }
}
