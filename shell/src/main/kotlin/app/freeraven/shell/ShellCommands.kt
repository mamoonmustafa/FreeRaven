package app.freeraven.shell

/**
 * Fixed command templates. Every value is validated and passed as its own
 * argument, never through a shell, so nothing a model writes can add a second command.
 * Commands verified against AOSP 14–16 sources (cmd wifi / bluetooth_manager / phone /
 * settings / uimode / display / am / pm / input).
 */
object ShellCommands {
    private const val CMD = "/system/bin/cmd"

    fun wifi(on: Boolean) = listOf(CMD, "wifi", "set-wifi-enabled", if (on) "enabled" else "disabled")
    fun bluetooth(on: Boolean) = listOf(CMD, "bluetooth_manager", if (on) "enable" else "disable")
    fun mobileData(on: Boolean) = listOf(CMD, "phone", "data", if (on) "enable" else "disable")

    /** A setting the user may let agents change, with how to apply and read it back. */
    data class SettingCommand(val apply: List<List<String>>, val readBack: List<String>?, val expected: String?)

    /** The settings agents may change. Anything else is refused. */
    val SETTINGS = listOf("brightness", "screen_timeout", "dark_mode", "night_light", "auto_rotate")

    /**
     * brightness: 0–100 (%); screen_timeout: seconds, 15–1800; dark_mode: on/off/auto;
     * night_light: on/off; auto_rotate: on/off. Returns null for anything not allowed.
     */
    fun setting(name: String, value: String): SettingCommand? {
        val v = value.trim().lowercase()
        return when (name) {
            "brightness" -> {
                val pct = v.removeSuffix("%").trim().toIntOrNull()?.takeIf { it in 0..100 } ?: return null
                // Manual mode first, or auto-brightness overrides it.
                SettingCommand(listOf(
                    listOf(CMD, "settings", "put", "system", "screen_brightness_mode", "0"),
                    listOf(CMD, "display", "set-brightness", "%.2f".format(java.util.Locale.US, pct / 100.0)),
                ), null, null)
            }
            "screen_timeout" -> {
                val s = v.removeSuffix("s").trim().toIntOrNull()?.takeIf { it in 15..1800 } ?: return null
                SettingCommand(listOf(listOf(CMD, "settings", "put", "system", "screen_off_timeout", "${s * 1000}")),
                    listOf(CMD, "settings", "get", "system", "screen_off_timeout"), "${s * 1000}")
            }
            "dark_mode" -> {
                val mode = when (v) { "on", "yes", "true" -> "yes"; "off", "no", "false" -> "no"; "auto" -> "auto"; else -> return null }
                SettingCommand(listOf(listOf(CMD, "uimode", "night", mode)), null, null)
            }
            "night_light" -> {
                val b = onOff(v) ?: return null
                SettingCommand(listOf(listOf(CMD, "settings", "put", "secure", "night_display_activated", if (b) "1" else "0")),
                    listOf(CMD, "settings", "get", "secure", "night_display_activated"), if (b) "1" else "0")
            }
            "auto_rotate" -> {
                val b = onOff(v) ?: return null
                SettingCommand(listOf(listOf(CMD, "settings", "put", "system", "accelerometer_rotation", if (b) "1" else "0")),
                    listOf(CMD, "settings", "get", "system", "accelerometer_rotation"), if (b) "1" else "0")
            }
            else -> null
        }
    }

    fun onOff(v: String): Boolean? = when (v.trim().lowercase()) {
        "on", "yes", "true", "enable", "enabled", "1" -> true
        "off", "no", "false", "disable", "disabled", "0" -> false
        else -> null
    }

    private val PACKAGE = Regex("""^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$""")

    /** "com.spotify.music" yes; "Dr.Web" or "Google Maps" no (needs a dot between word parts, no spaces). */
    fun isPackageName(s: String) = PACKAGE.matches(s) && s.count { it == '.' } >= 1 && s.none { it.isWhitespace() } &&
        s.split('.').all { it.isNotEmpty() && it.first().isLowerCase() }

    /** Never touched: the system UI, settings, phone, the launcher's core, Shizuku and FreeRaven itself. */
    val PROTECTED = setOf("android", "com.android.systemui", "com.android.settings", "com.android.phone",
        "com.android.shell", "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.android.providers.settings", "com.android.providers.telephony", "com.oplus.launcher",
        "com.android.launcher3", "com.google.android.gms", ShizukuManager.MANAGER)

    enum class AppAction { FORCE_STOP, UNINSTALL, DISABLE, ENABLE }

    /** Null if the package name is malformed, protected, or FreeRaven itself. */
    fun app(action: AppAction, pkg: String, self: String): List<String>? {
        if (!PACKAGE.matches(pkg) || pkg in PROTECTED || pkg == self) return null
        return when (action) {
            AppAction.FORCE_STOP -> listOf(CMD, "activity", "force-stop", pkg)
            // For this user only; "pm install-existing" brings it back.
            AppAction.UNINSTALL -> listOf(CMD, "package", "uninstall", "--user", "0", pkg)
            // Shell may only switch between enabled and disabled-by-user.
            AppAction.DISABLE -> listOf(CMD, "package", "disable-user", "--user", "0", pkg)
            AppAction.ENABLE -> listOf(CMD, "package", "enable", "--user", "0", pkg)
        }
    }

    private val KEYS = mapOf(
        "back" to "KEYCODE_BACK", "home" to "KEYCODE_HOME", "recents" to "KEYCODE_APP_SWITCH", "enter" to "KEYCODE_ENTER",
        "delete" to "KEYCODE_DEL", "tab" to "KEYCODE_TAB", "up" to "KEYCODE_DPAD_UP", "down" to "KEYCODE_DPAD_DOWN",
        "left" to "KEYCODE_DPAD_LEFT", "right" to "KEYCODE_DPAD_RIGHT", "volume_up" to "KEYCODE_VOLUME_UP",
        "volume_down" to "KEYCODE_VOLUME_DOWN", "play_pause" to "KEYCODE_MEDIA_PLAY_PAUSE",
    )
    val KEY_NAMES get() = KEYS.keys

    fun tap(x: Int, y: Int) = if (x in 0..10_000 && y in 0..10_000) listOf(CMD, "input", "tap", "$x", "$y") else null

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) =
        if (listOf(x1, y1, x2, y2).all { it in 0..10_000 } && ms in 50..5000)
            listOf(CMD, "input", "swipe", "$x1", "$y1", "$x2", "$y2", "$ms") else null

    fun key(name: String) = KEYS[name.trim().lowercase()]?.let { listOf(CMD, "input", "keyevent", it) }

    /** Plain ASCII only (the virtual keyboard map cannot type other characters); spaces become %s. */
    fun text(t: String): List<String>? {
        if (t.isEmpty() || t.length > 500 || t.any { it.code !in 32..126 } || '%' in t) return null
        return listOf(CMD, "input", "text", t.replace(" ", "%s"))
    }

    /** shell_run: the user's own command through sh. Off by default; always shown in full for approval. */
    fun shell(command: String): List<String>? = command.trim().takeIf { it.isNotEmpty() && it.length <= 2000 }
        ?.let { listOf("/system/bin/sh", "-c", it) }
}
