package app.freeraven.capabilities.tools

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.Settings
import app.freeraven.capabilities.Parsing
import app.freeraven.capabilities.bool
import app.freeraven.capabilities.error
import app.freeraven.capabilities.open
import app.freeraven.capabilities.params
import app.freeraven.capabilities.text
import app.freeraven.core.data.db.CapabilityMethod
import app.freeraven.orchestrator.agent.CapabilitySpec
import app.freeraven.orchestrator.agent.ForegroundBridge
import app.freeraven.orchestrator.agent.PhoneTool
import app.freeraven.orchestrator.agent.ToolContext
import app.freeraven.orchestrator.agent.ToolResult
import app.freeraven.orchestrator.agent.ToolRisk
import app.freeraven.orchestrator.agent.ToolSpec
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

private const val CLOCK = "Clock"
private const val DEVICE = "Device"
private const val APPS = "Apps and settings"
private const val MAPS = "Maps"

class AlarmSetTool @Inject constructor(private val bridge: ForegroundBridge) : PhoneTool {
    override val spec = ToolSpec("alarm_set", "Set an alarm in the phone's clock app.", params {
        string("time", "When it rings: \"07:30\", \"6:45 pm\", \"tomorrow 7am\" or \"in 20 minutes\"")
        string("label", "Short label shown when it rings", required = false)
        string("days", "Repeat days, e.g. \"weekdays\" or \"mon,wed,fri\"; leave out for once", required = false)
    })
    override val risk = ToolRisk.REVERSIBLE
    override val capability = CapabilitySpec("Alarms", CLOCK, CapabilityMethod.INTENT, how = "Uses your clock app")

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val raw = args.text("time") ?: return error("Missing time")
        val parsed = Parsing.alarmTime(raw, java.time.LocalDateTime.now())
            ?: return error("Could not read the time \"$raw\". Use HH:MM (e.g. 07:30), \"7 am\" or \"in 20 minutes\".")
        val hour = parsed.hour
        val minute = parsed.minute
        // The clock app always sets the next HH:MM; for "tomorrow 7am" said before 7 that would be today.
        if (parsed.tomorrowButToday && args.text("days") == null) return error(String.format(Locale.US,
            "The clock app can only set the next %02d:%02d, which is later today, not tomorrow. Ask the user whether today is fine.", hour, minute))
        val days = args.text("days")?.let { Parsing.weekDays(it) ?: return error("Could not read the days \"$it\".") }
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        args.text("label")?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it.take(60)) }
        if (!days.isNullOrEmpty()) intent.putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(days))
        bridge.open(intent, "set alarms")?.let { return it }
        val time = String.format(Locale.US, "%02d:%02d", hour, minute)
        return ToolResult("Alarm set for $time" + (args.text("days")?.let { " ($it)" } ?: "") + ".")
    }
}

class TimerStartTool @Inject constructor(private val bridge: ForegroundBridge) : PhoneTool {
    override val spec = ToolSpec("timer_start", "Start a countdown timer in the phone's clock app.", params {
        string("duration", "How long, e.g. \"10m\", \"1h30m\", \"90s\"")
        string("label", "Short label", required = false)
    })
    override val risk = ToolRisk.REVERSIBLE
    override val capability = CapabilitySpec("Timers", CLOCK, CapabilityMethod.INTENT, how = "Uses your clock app")

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val raw = args.text("duration") ?: return error("Missing duration")
        val seconds = Parsing.durationSeconds(raw) ?: return error("Could not read the duration \"$raw\". Use e.g. 10m or 1h30m.")
        if (seconds > 86_400) return error("Timers can be at most 24 hours.")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        args.text("label")?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it.take(60)) }
        bridge.open(intent, "start timers")?.let { return it }
        return ToolResult("Timer started for ${Parsing.describeSeconds(seconds)}.")
    }
}

@Singleton
class FlashlightTool @Inject constructor(@ApplicationContext context: Context) : PhoneTool {
    override val spec = ToolSpec("flashlight_toggle", "Turn the flashlight on or off.", params {
        boolean("on", "true to turn on, false to turn off; leave out to switch it", required = false)
    })
    override val risk = ToolRisk.REVERSIBLE
    override val capability = CapabilitySpec("Flashlight", DEVICE, CapabilityMethod.NATIVE_API, how = "Camera flash, no permission needed")

    private val cameras = context.getSystemService(CameraManager::class.java)
    @Volatile private var torchOn = false
    private val torchCamera: String? = runCatching {
        cameras.cameraIdList.firstOrNull { id ->
            val c = cameras.getCameraCharacteristics(id)
            c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        }
    }.getOrNull()

    init {
        runCatching {
            cameras.registerTorchCallback(object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                    if (cameraId == torchCamera) torchOn = enabled
                }
            }, Handler(Looper.getMainLooper()))
        }
    }

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val id = torchCamera ?: return error("This phone has no flashlight FreeRaven can use.")
        val on = args.bool("on") ?: !torchOn
        return runCatching {
            cameras.setTorchMode(id, on)
            torchOn = on
            ToolResult(if (on) "Flashlight on." else "Flashlight off.")
        }.getOrElse { error("Could not switch the flashlight: ${it.message ?: "the camera is in use"}") }
    }
}

class DeviceStatusTool @Inject constructor(@ApplicationContext private val context: Context) : PhoneTool {
    override val spec = ToolSpec("device_status",
        "Phone status: battery, charging, temperature, storage, memory, network, power saving, next alarm, sound mode, Do Not Disturb.", params())
    override val risk = ToolRisk.READ
    override val capability = CapabilitySpec("Phone status", DEVICE, CapabilityMethod.NATIVE_API, how = "Battery, storage, memory and network")

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val lines = mutableListOf<String>()
        lines += "Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}"
        runCatching {
            val bm = context.getSystemService(BatteryManager::class.java)
            val sticky = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val temp = sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }
            lines += "Battery: ${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%" +
                (if (bm.isCharging) ", charging" else ", not charging") +
                (temp?.let { ", ${it / 10.0} °C" } ?: "")
        }
        runCatching {
            val fs = StatFs(Environment.getDataDirectory().path)
            lines += "Storage: ${gb(fs.availableBytes)} GB free of ${gb(fs.totalBytes)} GB"
        }
        runCatching {
            val mi = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
            lines += "Memory: ${gb(mi.availMem)} GB free of ${gb(mi.totalMem)} GB" + if (mi.lowMemory) " (low)" else ""
        }
        runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            lines += "Network: " + when {
                caps == null -> "offline"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                else -> "connected"
            } + if (caps != null && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) " (metered)" else ""
        }
        runCatching {
            val pm = context.getSystemService(PowerManager::class.java)
            lines += "Battery saver: " + (if (pm.isPowerSaveMode) "on" else "off") + ", heat: " + when (pm.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "normal"
                PowerManager.THERMAL_STATUS_LIGHT -> "warm"
                PowerManager.THERMAL_STATUS_MODERATE -> "hot"
                else -> "very hot (slowing down)"
            }
        }
        runCatching {
            // The next alarm in any clock app (Android shares only the next one, not the list).
            val next = context.getSystemService(android.app.AlarmManager::class.java).nextAlarmClock
            lines += "Next alarm: " + (next?.let {
                java.time.Instant.ofEpochMilli(it.triggerTime).atZone(java.time.ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH))
            } ?: "none set")
        }
        runCatching {
            val am = context.getSystemService(AudioManager::class.java)
            val nm = context.getSystemService(NotificationManager::class.java)
            lines += "Sound: " + when (am.ringerMode) {
                AudioManager.RINGER_MODE_SILENT -> "silent"
                AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                else -> "ring"
            } + ", Do Not Disturb: " + if (nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL) "on" else "off"
        }
        return ToolResult(lines.joinToString("\n"))
    }

    private fun gb(bytes: Long) = String.format(Locale.US, "%.1f", bytes / 1_073_741_824.0)
}

class AppsLaunchTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val bridge: ForegroundBridge,
) : PhoneTool {
    override val spec = ToolSpec("apps_launch", "Open an installed app by its name, e.g. \"Spotify\".", params {
        string("app", "The app's name as shown on the home screen")
    })
    override val risk = ToolRisk.REVERSIBLE
    override val capability = CapabilitySpec("Open apps", APPS, CapabilityMethod.INTENT, how = "Opens apps from your home screen")

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val query = args.text("app") ?: return error("Missing app name")
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .distinctBy { it.second }
        val hits = Parsing.bestApps(query, apps)
        return when {
            hits.isEmpty() -> error("No installed app is called \"$query\".")
            hits.size > 1 -> error("Several apps match \"$query\": ${hits.take(8).joinToString { it.first }}. Ask the user which one.")
            else -> {
                val (label, pkg) = hits.single()
                val launch = pm.getLaunchIntentForPackage(pkg) ?: return error("$label cannot be opened directly.")
                bridge.open(launch, "open $label") ?: ToolResult("Opened $label.")
            }
        }
    }
}

class SettingsOpenTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val bridge: ForegroundBridge,
) : PhoneTool {
    override val spec = ToolSpec("settings_open", "Open a page of the phone's Settings so the user can change it.", params {
        string("page", "Which settings page", oneOf = PAGES.keys.toList())
    })
    override val risk = ToolRisk.REVERSIBLE
    override val capability = CapabilitySpec("Open settings", APPS, CapabilityMethod.INTENT, how = "Opens a Settings page for you to change")

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val page = args.text("page")?.lowercase()?.replace(' ', '_') ?: return error("Missing page")
        val action = PAGES[page] ?: return error("Unknown page \"$page\". Pick one of: ${PAGES.keys.joinToString()}.")
        val intent = if (action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            Intent(action, Uri.fromParts("package", context.packageName, null)) else Intent(action)
        // Some phones lack a page; fall back to the main Settings screen.
        if (bridge.open(intent, "open that page") == null) return ToolResult("Opened the $page settings.")
        return bridge.open(Intent(Settings.ACTION_SETTINGS), "open Settings")
            ?: ToolResult("That page is not available on this phone, so the main Settings screen was opened.")
    }

    companion object {
        val PAGES = linkedMapOf(
            "internet" to Settings.Panel.ACTION_INTERNET_CONNECTIVITY,
            "wifi" to Settings.ACTION_WIFI_SETTINGS,
            "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
            "mobile_data" to Settings.ACTION_DATA_USAGE_SETTINGS,
            "airplane" to Settings.ACTION_AIRPLANE_MODE_SETTINGS,
            "nfc" to Settings.ACTION_NFC_SETTINGS,
            "volume" to Settings.Panel.ACTION_VOLUME,
            "sound" to Settings.ACTION_SOUND_SETTINGS,
            "do_not_disturb" to "android.settings.ZEN_MODE_SETTINGS",
            "display" to Settings.ACTION_DISPLAY_SETTINGS,
            "battery" to Intent.ACTION_POWER_USAGE_SUMMARY,
            "location" to Settings.ACTION_LOCATION_SOURCE_SETTINGS,
            "notifications" to "android.settings.NOTIFICATION_SETTINGS",
            "apps" to Settings.ACTION_APPLICATION_SETTINGS,
            "storage" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
            "security" to Settings.ACTION_SECURITY_SETTINGS,
            "privacy" to Settings.ACTION_PRIVACY_SETTINGS,
            "accessibility" to Settings.ACTION_ACCESSIBILITY_SETTINGS,
            "date_time" to Settings.ACTION_DATE_SETTINGS,
            "language" to Settings.ACTION_LOCALE_SETTINGS,
            "developer" to Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
            "about_phone" to Settings.ACTION_DEVICE_INFO_SETTINGS,
            "freeraven" to Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            "main" to Settings.ACTION_SETTINGS,
        )
    }
}

class MapsNavigateTool @Inject constructor(private val bridge: ForegroundBridge) : PhoneTool {
    override val spec = ToolSpec("maps_navigate", "Start directions to a place in the phone's maps app.", params {
        string("destination", "Address or place name")
        string("mode", "How to travel", required = false, oneOf = listOf("driving", "walking", "bicycling", "transit"))
    })
    override val risk = ToolRisk.REVERSIBLE
    override val capability = CapabilitySpec("Directions", MAPS, CapabilityMethod.INTENT, how = "Opens your maps app")

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val destination = args.text("destination") ?: return error("Missing destination")
        val mode = args.text("mode")?.lowercase()?.takeIf { it in setOf("driving", "walking", "bicycling", "transit") } ?: "driving"
        // Maps URLs open the installed maps app, or the browser if there is none.
        val uri = Uri.parse("https://www.google.com/maps/dir/").buildUpon()
            .appendQueryParameter("api", "1")
            .appendQueryParameter("destination", destination)
            .appendQueryParameter("travelmode", mode)
            .appendQueryParameter("dir_action", "navigate")
            .build()
        return bridge.open(Intent(Intent.ACTION_VIEW, uri), "show directions")
            ?: ToolResult("Started $mode directions to $destination.")
    }
}
