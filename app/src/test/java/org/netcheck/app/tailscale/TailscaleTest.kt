package org.netcheck.app.tailscale

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TailscaleTest {
    @Test fun addresses() {
        for (ip in listOf("100.64.0.1", "100.100.100.100", "100.127.255.255", "fd7a:115c:a1e0::1", "fd7a:115c:a1e0:ab12::1"))
            assertTrue(ip, isTailscaleAddress(ip))
        for (ip in listOf("100.63.0.1", "100.128.0.1", "10.100.0.1", "8.8.8.8", "fd7a:115c:a1e1::1", "2001:db8::1"))
            assertFalse(ip, isTailscaleAddress(ip))
    }

    @Test fun names() {
        assertTrue(isTailscaleName("?NAS.tail1.ts.net", "tail1.ts.net"))
        assertFalse(isTailscaleName("?nas.tail2.ts.net", "tail1.ts.net"))
        assertFalse(isTailscaleName("?eviltail1.ts.net", "tail1.ts.net"))
        assertFalse(isTailscaleName("?example.com", ""))
        assertFalse(isTailscaleName("recheck", "tail1.ts.net"))
        assertFalse(isTailscaleName(null, "tail1.ts.net"))
    }
}
