package org.netcheck.app.ui.screens

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewLineTest {
    private val day = 86_400_000L

    @Test fun oldByVersionOrByAge() {
        assertFalse(isOldWebView("161.0.8219.7", day))
        assertTrue(isOldWebView("99.0.4844.88", day))
        assertTrue(isOldWebView("161.0.8219.7", 91 * day))
        assertFalse(isOldWebView(null, day))
    }
}
