package app.freeraven.capabilities

import app.freeraven.core.data.log.AppLog
import app.freeraven.capabilities.tools.AlarmSetTool
import app.freeraven.capabilities.tools.AppsLaunchTool
import app.freeraven.capabilities.tools.DeviceStatusTool
import app.freeraven.capabilities.tools.FlashlightTool
import app.freeraven.capabilities.tools.MapsNavigateTool
import app.freeraven.capabilities.tools.SettingsOpenTool
import app.freeraven.capabilities.tools.TimerStartTool
import app.freeraven.capabilities.tools.CalendarCreateEventTool
import app.freeraven.capabilities.tools.CalendarReadTool
import app.freeraven.capabilities.tools.CameraCaptureTool
import app.freeraven.capabilities.tools.ContactsSearchTool
import app.freeraven.capabilities.tools.FilesSearchTool
import app.freeraven.capabilities.tools.LocationGetTool
import app.freeraven.capabilities.tools.PhoneCallTool
import app.freeraven.capabilities.tools.SmsSendTool
import app.freeraven.capabilities.tools.SmsReadTool
import app.freeraven.capabilities.tools.WhatsAppMessageTool
import app.freeraven.capabilities.tools.TelegramShareTool
import app.freeraven.capabilities.tools.YouTubeSearchTool
import app.freeraven.capabilities.tools.SpotifySearchTool
import app.freeraven.capabilities.tools.WebOpenTool
import app.freeraven.capabilities.tools.ScreenReadTool
import app.freeraven.capabilities.tools.ScreenActTool
import app.freeraven.capabilities.tools.MediaControlTool
import app.freeraven.capabilities.tools.GallerySearchTool
import app.freeraven.capabilities.tools.AppsManageTool
import app.freeraven.capabilities.tools.BluetoothSetTool
import app.freeraven.capabilities.tools.InputInjectTool
import app.freeraven.capabilities.tools.MobileDataSetTool
import app.freeraven.capabilities.tools.SettingsWriteTool
import app.freeraven.capabilities.tools.ShellRunTool
import app.freeraven.capabilities.tools.WifiSetTool
import app.freeraven.capabilities.tools.NotificationsReadTool
import app.freeraven.orchestrator.agent.Access
import app.freeraven.orchestrator.agent.AgentTool
import app.freeraven.orchestrator.agent.ForegroundBridge
import app.freeraven.orchestrator.agent.PhoneTool
import app.freeraven.orchestrator.agent.Readiness
import app.freeraven.orchestrator.agent.ToolContext
import app.freeraven.orchestrator.agent.ToolGate
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The phone side of every tool call. [check] runs first and has no side
 * effects; [acquire] shows Android's permission dialog, and only runs after guardrails and
 * approval passed. Anything that cannot be confirmed counts as not ready (fails closed).
 */
@Singleton
class CapabilityGate @Inject constructor(
    private val registry: CapabilityRegistry,
    private val access: AccessState,
    private val bridge: ForegroundBridge,
) : ToolGate {

    /**
     * Offered only if it can work: turned on, its special access/Shizuku/folder in place, and
     * the tool itself ready. Missing runtime permissions are fine (asked at first use).
     */
    override suspend fun offered(tool: AgentTool): Boolean {
        if (tool !is PhoneTool) return tool.available()
        if (!registry.isEnabled(tool)) return false
        if (registry.status(tool, true) in UNUSABLE) return false
        return tool.notReady() == null
    }

    override suspend fun check(tool: AgentTool, ctx: ToolContext): Readiness {
        val phone = tool as? PhoneTool ?: return Readiness.Ready
        val spec = phone.capability
        if (!registry.isEnabled(phone)) return Readiness.Unavailable("${spec.title} is turned off in Settings → Phone access.")
        phone.notReady()?.let { return Readiness.Unavailable(it) }
        val missing = access.missingPermissions(spec.permissions)
        // Opening another app or a permission dialog needs FreeRaven on screen. A task running in the
        // background waits for the user to open it (a notification asks), instead of failing at once.
        if ((spec.needsScreen || missing.isNotEmpty()) && !bridge.isVisible && !bridge.awaitVisible(spec.title)) {
            return Readiness.Unavailable(ForegroundBridge.NOT_VISIBLE)
        }
        return when (spec.access) {
            // Missing runtime permissions are asked for in acquire(), after approval.
            Access.NONE, Access.RUNTIME -> Readiness.Ready
            Access.NOTIFICATIONS ->
                if (access.notificationAccess()) Readiness.Ready
                else Readiness.Unavailable("Notification access is off. The user can turn it on in Settings → Phone access.")
            Access.FOLDER ->
                if (access.hasFolder()) Readiness.Ready
                else Readiness.Unavailable("No folder is shared with FreeRaven yet. The user can pick one in Settings → Phone access.")
            Access.SHIZUKU -> when {
                access.shizukuReady() -> Readiness.Ready
                // Without Shizuku these open the right Settings screen, which needs the app on screen.
                spec.shizukuFallback -> if (bridge.isVisible || bridge.awaitVisible(spec.title)) Readiness.Ready else Readiness.Unavailable(ForegroundBridge.NOT_VISIBLE)
                else -> Readiness.Unavailable("This needs Shizuku, which is not running. The user can set it up in Settings → Phone access.")
            }
        }
    }

    override suspend fun acquire(tool: AgentTool, ctx: ToolContext): Readiness {
        val phone = tool as? PhoneTool ?: return Readiness.Ready
        val permissions = phone.capability.permissions
        if (access.missingPermissions(permissions).isEmpty()) return Readiness.Ready
        // Optional ones go in the same dialog (Android asks for precise and approximate location together).
        val ask = access.missingPermissions(permissions + phone.capability.optionalPermissions)
        access.markAsked(ask)
        AppLog.i("Permission", "Asking Android for ${ask.joinToString { it.substringAfterLast('.') }}")
        bridge.requestPermissions(ask) ?: return Readiness.Unavailable(ForegroundBridge.NOT_VISIBLE)
        registry.refresh()
        // Trust only what Android reports now, not the dialog's answer.
        val still = access.missingPermissions(permissions)
        return when {
            still.isEmpty() -> Readiness.Ready
            // SMS and call-log permissions are "restricted" for apps installed from an APK: Android may refuse
            // without showing the dialog until the user allows restricted settings for FreeRaven.
            still.any { it in CapabilityRegistry.RESTRICTED } -> Readiness.Unavailable(
                "Android did not allow ${still.joinToString { CapabilityRegistry.permissionLabel(it) }}. Because FreeRaven was installed from an " +
                    "APK, Android may block this until the user opens Settings → Apps → FreeRaven, taps ⋮ (top right) → Allow restricted settings, " +
                    "then Permissions → SMS → Allow. Tell the user these steps.")
            else -> Readiness.Unavailable("Android permission not granted (${still.joinToString { CapabilityRegistry.permissionLabel(it) }}). " +
                "The user can allow it in Settings → Phone access.")
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class CapabilitiesModule {
    @Binds abstract fun gate(g: CapabilityGate): ToolGate
    @Binds abstract fun access(a: AndroidAccessState): AccessState

    // Phone tools join the same tool set as the built-in ones.
    @Binds @IntoSet abstract fun alarm(t: AlarmSetTool): AgentTool
    @Binds @IntoSet abstract fun timer(t: TimerStartTool): AgentTool
    @Binds @IntoSet abstract fun flashlight(t: FlashlightTool): AgentTool
    @Binds @IntoSet abstract fun deviceStatus(t: DeviceStatusTool): AgentTool
    @Binds @IntoSet abstract fun appsLaunch(t: AppsLaunchTool): AgentTool
    @Binds @IntoSet abstract fun settingsOpen(t: SettingsOpenTool): AgentTool
    @Binds @IntoSet abstract fun maps(t: MapsNavigateTool): AgentTool
    @Binds @IntoSet abstract fun contacts(t: ContactsSearchTool): AgentTool
    @Binds @IntoSet abstract fun call(t: PhoneCallTool): AgentTool
    @Binds @IntoSet abstract fun sms(t: SmsSendTool): AgentTool
    @Binds @IntoSet abstract fun smsRead(t: SmsReadTool): AgentTool
    @Binds @IntoSet abstract fun whatsapp(t: WhatsAppMessageTool): AgentTool
    @Binds @IntoSet abstract fun telegram(t: TelegramShareTool): AgentTool
    @Binds @IntoSet abstract fun youtube(t: YouTubeSearchTool): AgentTool
    @Binds @IntoSet abstract fun spotify(t: SpotifySearchTool): AgentTool
    @Binds @IntoSet abstract fun webOpen(t: WebOpenTool): AgentTool
    @Binds @IntoSet abstract fun screenRead(t: ScreenReadTool): AgentTool
    @Binds @IntoSet abstract fun screenAct(t: ScreenActTool): AgentTool
    @Binds @IntoSet abstract fun calendarRead(t: CalendarReadTool): AgentTool
    @Binds @IntoSet abstract fun calendarCreate(t: CalendarCreateEventTool): AgentTool
    @Binds @IntoSet abstract fun location(t: LocationGetTool): AgentTool
    @Binds @IntoSet abstract fun camera(t: CameraCaptureTool): AgentTool
    @Binds @IntoSet abstract fun files(t: FilesSearchTool): AgentTool
    @Binds @IntoSet abstract fun notifications(t: NotificationsReadTool): AgentTool
    @Binds @IntoSet abstract fun media(t: MediaControlTool): AgentTool
    @Binds @IntoSet abstract fun gallery(t: GallerySearchTool): AgentTool
    @Binds @IntoSet abstract fun wifi(t: WifiSetTool): AgentTool
    @Binds @IntoSet abstract fun bluetooth(t: BluetoothSetTool): AgentTool
    @Binds @IntoSet abstract fun mobileData(t: MobileDataSetTool): AgentTool
    @Binds @IntoSet abstract fun settingsWrite(t: SettingsWriteTool): AgentTool
    @Binds @IntoSet abstract fun appsManage(t: AppsManageTool): AgentTool
    @Binds @IntoSet abstract fun input(t: InputInjectTool): AgentTool
    @Binds @IntoSet abstract fun shellRun(t: ShellRunTool): AgentTool
}

/** States in which a tool would only fail: not offered to the model. */
private val UNUSABLE = setOf(CapabilityStatus.NEEDS_ACCESS, CapabilityStatus.NEEDS_FOLDER, CapabilityStatus.NEEDS_SHIZUKU)
