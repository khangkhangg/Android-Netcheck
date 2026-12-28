package org.netcheck.app.data

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.netcheck.app.core.Rule
import org.netcheck.app.core.RuleKind

class BackupTest {
    @Test fun onlyThePasswordOpensIt() {
        val data = "secret key".toByteArray()
        val file = seal(data, "correct horse")
        assertArrayEquals(data, unseal(file, "correct horse"))
        assertFalse(String(file, Charsets.ISO_8859_1).contains("secret"))
        assertThrows(BadBackup::class.java) { unseal(file, "wrong horse") }
        file[file.size - 1] = (file.last() + 1).toByte()
        assertThrows(BadBackup::class.java) { unseal(file, "correct horse") }
        assertThrows(BadBackup::class.java) { unseal("a photo".toByteArray(), "correct horse") }
    }

    @Test fun rulesSurviveAndUnknownKindsAreLeftOut() {
        val config = Config(
            listOf(Rule(4, RuleKind.NUMBER, "+84123", "Spam", false)),
            mapOf("a.b" to AppChoice(wifi = false, kept = true)),
        )
        val json = JSONObject(writeRules(config).toString())
        json.getJSONArray("rules").put(JSONObject("""{"kind":"NEW","value":"x","label":"x","enabled":true}"""))
        val read = readRules(json)
        assertEquals(config.rules.map { it.copy(id = 0) }, read.rules)
        assertEquals(config.apps, read.apps)
    }
}
