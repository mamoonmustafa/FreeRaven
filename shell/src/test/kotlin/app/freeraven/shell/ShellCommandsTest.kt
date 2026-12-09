package app.freeraven.shell

import app.freeraven.shell.ShellCommands.AppAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShellCommandsTest {
    @Test fun togglesAreFixedArgumentLists() {
        assertEquals(listOf("/system/bin/cmd", "wifi", "set-wifi-enabled", "disabled"), ShellCommands.wifi(false))
        assertEquals(listOf("/system/bin/cmd", "bluetooth_manager", "enable"), ShellCommands.bluetooth(true))
        assertEquals(listOf("/system/bin/cmd", "phone", "data", "disable"), ShellCommands.mobileData(false))
    }

    @Test fun settingsAreAllowlistedAndValidated() {
        val b = ShellCommands.setting("brightness", "40%")!!
        assertEquals(listOf("/system/bin/cmd", "display", "set-brightness", "0.40"), b.apply.last())
        assertEquals("60000", ShellCommands.setting("screen_timeout", "60")!!.expected)
        assertEquals(listOf("/system/bin/cmd", "uimode", "night", "yes"), ShellCommands.setting("dark_mode", "on")!!.apply.single())
        assertNull(ShellCommands.setting("brightness", "150"))
        assertNull(ShellCommands.setting("screen_timeout", "5"))
        assertNull(ShellCommands.setting("adb_enabled", "1"))           // not on the list
        assertNull(ShellCommands.setting("dark_mode", "on; reboot"))    // values are checked, not passed through
    }

    @Test fun appsRefuseBadOrProtectedPackages() {
        assertEquals(listOf("/system/bin/cmd", "package", "uninstall", "--user", "0", "com.spotify.music"),
            ShellCommands.app(AppAction.UNINSTALL, "com.spotify.music", "app.freeraven"))
        assertNull(ShellCommands.app(AppAction.UNINSTALL, "app.freeraven", "app.freeraven"))
        assertNull(ShellCommands.app(AppAction.DISABLE, "com.android.systemui", "app.freeraven"))
        assertNull(ShellCommands.app(AppAction.FORCE_STOP, "com.x; rm -rf /", "app.freeraven"))
        assertNull(ShellCommands.app(AppAction.FORCE_STOP, "nodots", "app.freeraven"))
    }

    @Test fun inputIsBounded() {
        assertEquals(listOf("/system/bin/cmd", "input", "text", "hello%sworld"), ShellCommands.text("hello world"))
        assertNull(ShellCommands.text("café"))
        assertNull(ShellCommands.text("100%"))
        assertNull(ShellCommands.tap(-1, 5))
        assertNull(ShellCommands.key("power"))
        assertEquals(listOf("/system/bin/cmd", "input", "keyevent", "KEYCODE_BACK"), ShellCommands.key("Back"))
        assertEquals(listOf("/system/bin/sh", "-c", "ls /sdcard"), ShellCommands.shell(" ls /sdcard "))
    }
}
