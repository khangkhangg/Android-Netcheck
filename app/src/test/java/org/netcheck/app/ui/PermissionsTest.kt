package org.netcheck.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.netcheck.app.ui.screens.permissionGroup

class PermissionsTest {
    @Test
    fun groups() {
        fun group(name: String) = permissionGroup("android.permission.$name")
        assertEquals("Location", group("ACCESS_BACKGROUND_LOCATION"))
        assertEquals("Files and media", group("ACCESS_MEDIA_LOCATION"))
        assertEquals("Call log", group("READ_CALL_LOG"))
        assertEquals("Phone calls", group("ANSWER_PHONE_CALLS"))
        assertEquals(null, permissionGroup("com.example.CAMERA"))
    }
}
