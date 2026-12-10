// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.data

import androidx.compose.runtime.Immutable
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.element
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

val ContractJson: Json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    encodeDefaults = true
    explicitNulls = false
}

object A2hModes {
    const val OFF = "off"
    const val GLOBAL = "global"
    const val WHITELIST = "whitelist"
}

object SyncStates {
    const val BOOTSTRAPPING = "bootstrapping"
    const val VERIFIED_ACTIVE = "verified_active"
    const val READY_IDLE = "ready_idle"
    const val APPLYING = "applying"
    const val RESYNCING = "resyncing"
    const val UNSUPPORTED = "unsupported"
    const val ERROR = "error"
}

object RouteCapabilities {
    const val SUPPORTED = "supported"
    const val EXPERIMENTAL = "experimental"
    const val UNAVAILABLE = "unavailable"
    const val UNSUPPORTED = "unsupported"

    fun isActionable(capability: String): Boolean =
        capability == SUPPORTED || capability == EXPERIMENTAL
}

object DspSinkPolicies {
    const val AUTO = "auto"
    const val TDM_A2H = "tdm_a2h"
    const val TDM_PCM = "tdm_pcm"
    const val INPUT_FF = "input_ff"

    val all: List<Pair<String, String>> = listOf(
        AUTO to "自动优选（TDM A2H）",
        TDM_A2H to "强制 TDM A2H",
        TDM_PCM to "备用 ASP PCM",
        INPUT_FF to "备用 FF/OWT",
    )

    fun sanitize(value: String?): String = when (value) {
        AUTO, TDM_A2H, TDM_PCM, INPUT_FF -> value
        else -> AUTO
    }
}

object ActivePaths {
    const val NONE = "none"
    const val PATH1_SPEAKER_FAST = "path1_speaker_fast"
    const val PATH2_ISOLATED_DSP = "path2_isolated_dsp"
    const val PAUSE_GATE = "pause_gate"
    const val BLOCKED_CALL = "blocked_call"
    const val BLOCKED_SETTING = "blocked_setting"
    const val UNSUPPORTED = "unsupported"
}

object ActiveSinks {
    const val NONE = "none"
    const val STOCK_SPEAKER_A2H = "stock_speaker_a2h"
    const val TDM_A2H_SLOT23 = "tdm_a2h_slot23"
    const val FALLBACK_ASP_PCM = "fallback_asp_pcm"
    const val FALLBACK_OWT_PWLE = "fallback_owt_pwle"
}

@Immutable
@Serializable
data class WhitelistEntry(
    @SerialName("package")
    val packageName: String = "",
    val enabled: Boolean = true,
)

@Immutable
@Serializable
data class SpeakerRouteConfig(
    val enabled: Boolean = true,
)

@Immutable
@Serializable
data class BackgroundRouteConfig(
    val enabled: Boolean = false,
    @SerialName("keep_on_screen_off")
    val keepOnScreenOff: Boolean = true,
    @SerialName("pause_when_silent")
    val pauseWhenSilent: Boolean = true,
)

@Immutable
@Serializable
data class BluetoothRouteConfig(
    val enabled: Boolean = false,
    @SerialName("auto_codec_compensation")
    val autoCodecCompensation: Boolean = true,
    @SerialName("latency_offset_ms")
    val latencyOffsetMs: Int = 160,
    @SerialName("device_offsets")
    val deviceOffsets: Map<String, Int> = emptyMap(),
)

@Immutable
@Serializable
data class UsbRouteConfig(
    val enabled: Boolean = false,
    @SerialName("preserve_hires_direct")
    val preserveHiresDirect: Boolean = true,
    @SerialName("latency_offset_ms")
    val latencyOffsetMs: Int = 20,
    @SerialName("device_offsets")
    val deviceOffsets: Map<String, Int> = emptyMap(),
)

@Immutable
@Serializable
data class RoutesConfig(
    val speaker: SpeakerRouteConfig = SpeakerRouteConfig(),
    val background: BackgroundRouteConfig = BackgroundRouteConfig(),
    val bluetooth: BluetoothRouteConfig = BluetoothRouteConfig(),
    val usb: UsbRouteConfig = UsbRouteConfig(),
)

@Immutable
@Serializable
data class DspConfig(
    @SerialName("sink_policy")
    val sinkPolicy: String = DspSinkPolicies.AUTO,
    @SerialName("follow_media_volume")
    val followMediaVolume: Boolean = true,
    @SerialName("gain_scale")
    val gainScale: Float = 1.0f,
)

@Immutable
@Serializable
data class A2hConfig(
    val schema: Int = 3,
    val revision: Long = 1L,
    val mode: String = A2hModes.WHITELIST,
    val logging: Boolean = true,
    val whitelist: List<WhitelistEntry> = PoolBudget.defaultOfficialWhitelist(),
    val routes: RoutesConfig = RoutesConfig(),
    val dsp: DspConfig = DspConfig(),
)

@Immutable
@Serializable
data class CommitPayload(
    @SerialName("expected_revision")
    val expectedRevision: Long? = null,
    val mode: String,
    val logging: Boolean,
    val whitelist: List<WhitelistEntry>,
    val routes: RoutesConfig = RoutesConfig(),
    val dsp: DspConfig = DspConfig(),
)

@Immutable
@Serializable
data class PoolTelemetry(
    @SerialName("active_count")
    val activeCount: Int = 0,
    @SerialName("total_count")
    val totalCount: Int = 0,
    @SerialName("bytes_used")
    val bytesUsed: Int = 0,
    @SerialName("bytes_max")
    val bytesMax: Int = PoolBudget.DEFAULT_BYTES_MAX,
    @SerialName("double_buffered")
    val doubleBuffered: Boolean = true,
)

@Immutable
@Serializable
data class StructOffsets(
    @SerialName("a2h_support")
    val a2hSupport: String = "",
    @SerialName("a2h_ui_enable")
    val a2hUiEnable: String = "",
    @SerialName("a2h_mode")
    val a2hMode: String = "",
    @SerialName("a2h_level")
    val a2hLevel: String = "",
    @SerialName("vibrator_status")
    val vibratorStatus: String = "",
    @SerialName("app_map")
    val appMap: String = "",
    @SerialName("app_map_head")
    val appMapHead: String = "",
    @SerialName("app_map_size")
    val appMapSize: String = "",
) {
    fun asDisplayPairs(): List<Pair<String, String>> = listOf(
        "mA2HSupport" to a2hSupport,
        "mA2HUIEnable" to a2hUiEnable,
        "mA2HMode" to a2hMode,
        "mA2HLevel" to a2hLevel,
        "mVibratorStatus" to vibratorStatus,
        "mA2HAppMap" to appMap,
        "AppMap.head" to appMapHead,
        "AppMap.size" to appMapSize,
    ).filter { it.second.isNotBlank() }
}

@Immutable
@Serializable
data class HalTelemetry(
    val process: String = "",
    val pid: Int = 0,
    @SerialName("target_elf")
    val targetElf: String = "",
    @SerialName("elf_sha256")
    val elfSha256: String = "",
    @SerialName("build_id")
    val buildId: String = "",
    @SerialName("page_size")
    val pageSize: Int = 4096,
    @SerialName("resolver_tier")
    val resolverTier: String = "",
    @SerialName("is_a2h_app_va")
    val isA2hAppVa: String = "",
    @SerialName("rw_pool_va")
    val rwPoolVa: String = "",
    @SerialName("rw_tail_bytes")
    val rwTailBytes: Int = 0,
    @SerialName("tier1_offsets_ok")
    val tier1OffsetsOk: Boolean = false,
    @SerialName("struct_offsets")
    val structOffsets: StructOffsets = StructOffsets(),
    @SerialName("rollback_armed")
    val rollbackArmed: Boolean = false,
    @SerialName("restarts_recovered")
    val restartsRecovered: Int = 0,
)

@Immutable
@Serializable
data class HardwareTelemetry(
    @SerialName("a2h_prop")
    val a2hProp: Int = 0,
    @SerialName("system_haptic_media_enabled")
    val systemHapticMediaEnabled: Boolean = true,
    @SerialName("haptics_source")
    val hapticsSource: String = "Off",
    @SerialName("haptics_source_has_a2h")
    val hapticsSourceHasA2h: Boolean = false,
    @SerialName("asp_a2h_slot")
    val aspA2hSlot: String = "0",
    @SerialName("asp_pcm_slot")
    val aspPcmSlot: String = "0",
    @SerialName("a2h_level")
    val a2hLevel: Int = 0,
    @SerialName("a2h_delay")
    val a2hDelay: Int = 0,
    @SerialName("lra_f0_hz")
    val lraF0Hz: Float = 0f,
    @SerialName("dsp_bypass")
    val dspBypass: Boolean = false,
    @SerialName("dvl_algo_enable")
    val dvlAlgoEnable: Boolean = false,
    @SerialName("svc_algo_enable")
    val svcAlgoEnable: Boolean = false,
)

@Immutable
@Serializable
data class PlaybackStreamInfo(
    val uid: Int = 0,
    @SerialName("package")
    val packageName: String = "",
    val piid: Int = 0,
    val session: Int = 0,
    val usage: Int = 0,
    val flags: Int = 0,
    val active: Boolean = false,
    val foreground: Boolean = false,
    val route: String = "",
    val authorized: Boolean = false,
    @SerialName("capture_allowed")
    val captureAllowed: Boolean = true,
    @SerialName("gain_db")
    val gainDb: Float = 0f,
)

@Immutable
@Serializable
data class PlaybackTelemetry(
    @SerialName("helper_connected")
    val helperConnected: Boolean = false,
    @SerialName("active_route")
    val activeRoute: String = "idle",
    @SerialName("audio_mode")
    val audioMode: Int = 0,
    val playing: Boolean = false,
    @SerialName("active_players")
    val activePlayers: Int = 0,
    @SerialName("foreground_uid")
    val foregroundUid: Int = 0,
    @SerialName("vibrator_active")
    val vibratorActive: Boolean = false,
    @SerialName("bt_codec")
    val btCodec: String = "",
    @SerialName("bt_device")
    val btDevice: String = "",
    @SerialName("usb_device")
    val usbDevice: String = "",
    @SerialName("usb_hires_direct")
    val usbHiresDirect: Boolean = false,
    @SerialName("observed_at_ms")
    val observedAtMs: Long = 0L,
    val streams: List<PlaybackStreamInfo> = emptyList(),
)

@Immutable
@Serializable
data class RouteStatus(
    val capability: String = RouteCapabilities.SUPPORTED,
    val active: Boolean = false,
    val verified: Boolean = false,
    val backend: String = "",
    @SerialName("latency_ms")
    val latencyMs: Int = 0,
    val code: String = "",
    val detail: String = "",
)

@Immutable
@Serializable
data class RoutesStatus(
    val speaker: RouteStatus = RouteStatus(capability = RouteCapabilities.SUPPORTED),
    val background: RouteStatus = RouteStatus(capability = RouteCapabilities.SUPPORTED),
    val bluetooth: RouteStatus = RouteStatus(capability = RouteCapabilities.SUPPORTED),
    val usb: RouteStatus = RouteStatus(capability = RouteCapabilities.SUPPORTED),
)

@Immutable
@Serializable
data class L1HalDiagnostics(
    @SerialName("pool_magic")
    val poolMagic: String = "",
    @SerialName("pool_mode_effective")
    val poolModeEffective: String = "",
    @SerialName("stock_suppressed_for_path2")
    val stockSuppressedForPath2: Boolean = false,
    @SerialName("pool_bytes_used")
    val poolBytesUsed: Int = 0,
    @SerialName("pool_bytes_max")
    val poolBytesMax: Int = PoolBudget.DEFAULT_BYTES_MAX,
    @SerialName("rollback_verified_against_disk")
    val rollbackVerifiedAgainstDisk: Boolean = false,
)

@Immutable
@Serializable
data class L2PolicyDiagnostics(
    @SerialName("active_path")
    val activePath: String = ActivePaths.NONE,
    @SerialName("block_reason")
    val blockReason: String = "",
    @SerialName("call_blocked")
    val callBlocked: Boolean = false,
    @SerialName("mute_haptic_ignored_count")
    val muteHapticIgnoredCount: Int = 0,
    @SerialName("scope_generation")
    val scopeGeneration: Long = 0L,
    @SerialName("authorized_uids")
    val authorizedUids: List<Int> = emptyList(),
    @SerialName("blocked_uids")
    val blockedUids: List<Int> = emptyList(),
    @SerialName("capture_state")
    val captureState: String = "idle",
    @SerialName("capture_rate_hz")
    val captureRateHz: Int = 16000,
    @SerialName("capture_channels")
    val captureChannels: Int = 1,
    @SerialName("capture_clock_stable")
    val captureClockStable: Boolean = false,
    @SerialName("raw_zero_windows")
    val rawZeroWindows: Int = 0,
)

@Immutable
@Serializable
data class L3AlsaLeaseDiagnostics(
    @SerialName("dsp_connected")
    val dspConnected: Boolean = false,
    @SerialName("dsp_pid")
    val dspPid: Int = 0,
    @SerialName("guardian_pid")
    val guardianPid: Int = 0,
    @SerialName("lease_held")
    val leaseHeld: Boolean = false,
    @SerialName("lease_owner")
    val leaseOwner: String = "none",
    @SerialName("lease_generation")
    val leaseGeneration: Long = 0L,
    @SerialName("busy_foreign")
    val busyForeign: Boolean = false,
    @SerialName("haptics_source")
    val hapticsSource: String = "Off",
    @SerialName("asp_a2h_slot")
    val aspA2hSlot: String = "0",
    @SerialName("asp_pcm_slot")
    val aspPcmSlot: String = "0",
    @SerialName("dl3_ch3_on")
    val dl3Ch3On: Boolean = false,
    @SerialName("dl3_ch4_on")
    val dl3Ch4On: Boolean = false,
    @SerialName("cs35l43_state")
    val cs35l43State: String = "",
    @SerialName("cs35l43_isolation_ok")
    val cs35l43IsolationOk: Boolean = false,
    @SerialName("cs35l43_checks_passed")
    val cs35l43ChecksPassed: Int = 0,
    @SerialName("cs35l43_checks_total")
    val cs35l43ChecksTotal: Int = 12,
    @SerialName("cs35l43_failed_control")
    val cs35l43FailedControl: String = "",
) {
    /**
     * Honest tri-state resolution for the 12 CS35L43 SmartPA isolation checks.
     * Supports explicit `cs35l43_state` (`"pass"` | `"standby"` | `"fail"`) while remaining
     * backward-compatible with older v3/v2 snapshots so idle/standby/BT-off NEVER show false red failure.
     */
    fun resolveIsolationState(): IsolationTriState {
        return when (cs35l43State.trim().lowercase()) {
            "pass", "ok" -> IsolationTriState.PASS
            "standby", "idle", "unchecked", "none" -> IsolationTriState.STANDBY
            "fail", "failed", "error" -> IsolationTriState.FAIL
            else -> when {
                cs35l43IsolationOk -> IsolationTriState.PASS
                cs35l43FailedControl.isNotBlank() -> IsolationTriState.FAIL
                leaseHeld && cs35l43ChecksTotal > 0 && cs35l43ChecksPassed < cs35l43ChecksTotal ->
                    IsolationTriState.FAIL
                !leaseHeld && cs35l43ChecksPassed > 0 && cs35l43ChecksTotal > 0 && cs35l43ChecksPassed < cs35l43ChecksTotal ->
                    IsolationTriState.FAIL
                else -> IsolationTriState.STANDBY
            }
        }
    }
}

enum class IsolationTriState {
    PASS,
    STANDBY,
    FAIL,
}

enum class HardwareBadgeTone {
    LIVE,
    NEUTRAL,
    WARNING,
    ERROR,
}

@Immutable
data class HardwareStateBadge(
    val label: String,
    val tone: HardwareBadgeTone,
)

/**
 * Shared pure-JVM helpers for honest hardware state badge labeling & coloring.
 * Guarantees:
 * - `STOPPED` / `YIELDED` / `CLOSED` are NEVER colored green (`LIVE`).
 * - Bluetooth / USB routes when paused or idle NEVER report stock speaker `STOCK A2H` / `原厂共振`.
 */
object TelemetryHonesty {
    fun isBluetoothRoute(route: String): Boolean =
        route == "bluetooth_a2dp" || route == "bluetooth_ble" || route == "bluetooth_sco"

    fun isUsbRoute(route: String): Boolean = route == "usb"

    fun isExternalPeripheralRoute(route: String): Boolean =
        isBluetoothRoute(route) || isUsbRoute(route)

    fun isSpeakerStockA2hLive(snapshot: StateSnapshot?): Boolean {
        if (snapshot == null) return false
        val route = snapshot.playback.activeRoute
        if (isExternalPeripheralRoute(route)) return false
        val l2 = snapshot.diagnostics.l2Policy
        val l4 = snapshot.diagnostics.l4PcmLive
        if (l2.callBlocked || l2.activePath == ActivePaths.PAUSE_GATE || l2.activePath == ActivePaths.PATH2_ISOLATED_DSP) {
            return false
        }
        if (snapshot.config.mode == A2hModes.OFF || snapshot.syncState == SyncStates.READY_IDLE) {
            return false
        }
        val srcA2h = snapshot.hardware.hapticsSource.equals("A2H", ignoreCase = true) ||
            snapshot.diagnostics.l3AlsaLease.hapticsSource.equals("A2H", ignoreCase = true)
        if (l4.activeSink == ActiveSinks.STOCK_SPEAKER_A2H) return srcA2h
        return srcA2h && (l2.activePath == ActivePaths.PATH1_SPEAKER_FAST || snapshot.isLegacyLiteDaemon) && snapshot.playback.playing
    }

    fun isPath2Live(snapshot: StateSnapshot?): Boolean {
        if (snapshot == null) return false
        val l4 = snapshot.diagnostics.l4PcmLive
        return l4.pcmState.equals("RUNNING", ignoreCase = true) &&
            (l4.activeSink == ActiveSinks.TDM_A2H_SLOT23 || l4.fallbackActive)
    }

    fun resolveHardwarePcmBadge(snapshot: StateSnapshot?): HardwareStateBadge {
        if (snapshot == null) return HardwareStateBadge("未连接", HardwareBadgeTone.NEUTRAL)
        val l4 = snapshot.diagnostics.l4PcmLive
        val pcmUpper = l4.pcmState.trim().uppercase()
        if (pcmUpper == "RUNNING") {
            return HardwareStateBadge(
                label = "RUNNING",
                tone = if (l4.fallbackActive) HardwareBadgeTone.WARNING else HardwareBadgeTone.LIVE,
            )
        }
        if (isSpeakerStockA2hLive(snapshot)) {
            return HardwareStateBadge("STOCK A2H", HardwareBadgeTone.LIVE)
        }
        return when (pcmUpper) {
            "STOPPED" -> HardwareStateBadge("STOPPED", HardwareBadgeTone.NEUTRAL)
            "YIELDED", "PAUSED" -> HardwareStateBadge("YIELDED", HardwareBadgeTone.NEUTRAL)
            "PREPARED", "SETUP" -> HardwareStateBadge(pcmUpper, HardwareBadgeTone.WARNING)
            "XRUN", "ERROR", "DISCONNECTED" -> HardwareStateBadge(pcmUpper, HardwareBadgeTone.ERROR)
            "CLOSED", "IDLE", "" -> HardwareStateBadge("待机", HardwareBadgeTone.NEUTRAL)
            else -> HardwareStateBadge(pcmUpper, HardwareBadgeTone.NEUTRAL)
        }
    }

    fun standbyBadgeForRoute(route: String): String = when {
        route == "bluetooth_a2dp" || route == "bluetooth_ble" -> "蓝牙待机"
        route == "usb" -> "USB 待机"
        route == "speaker" -> "外放待机"
        else -> "待机"
    }

    /**
     * Maps `L2PolicyDiagnostics` to a concise (<= 4 CJK chars) badge so the
     * `L2 · 策略与 UID 裁决` header never wraps next to raw `path1_speaker_fast` enums.
     */
    fun resolveL2PolicyBadge(
        l2: L2PolicyDiagnostics?,
        isStockLive: Boolean,
        isPath2Live: Boolean,
    ): HardwareStateBadge = when {
        l2 == null -> HardwareStateBadge("未知", HardwareBadgeTone.NEUTRAL)
        l2.callBlocked || l2.activePath == ActivePaths.BLOCKED_CALL ->
            HardwareStateBadge("通话护体", HardwareBadgeTone.WARNING)
        l2.captureState == "capturing" ->
            HardwareStateBadge("采集中", HardwareBadgeTone.LIVE)
        l2.activePath == ActivePaths.PATH1_SPEAKER_FAST ->
            if (isStockLive) HardwareStateBadge("原厂直通", HardwareBadgeTone.LIVE)
            else HardwareStateBadge("原厂待命", HardwareBadgeTone.NEUTRAL)
        l2.activePath == ActivePaths.PATH2_ISOLATED_DSP ->
            if (isPath2Live) HardwareStateBadge("独立 DSP", HardwareBadgeTone.LIVE)
            else HardwareStateBadge("DSP 待命", HardwareBadgeTone.NEUTRAL)
        l2.activePath == ActivePaths.PAUSE_GATE ->
            HardwareStateBadge("自动让位", HardwareBadgeTone.WARNING)
        l2.activePath == ActivePaths.BLOCKED_SETTING ->
            HardwareStateBadge("系统未开", HardwareBadgeTone.WARNING)
        l2.activePath == ActivePaths.UNSUPPORTED ->
            HardwareStateBadge("暂不支持", HardwareBadgeTone.ERROR)
        else -> HardwareStateBadge("待机", HardwareBadgeTone.NEUTRAL)
    }

    /** Clear human-readable Chinese reason for failed `a2hctl dsp-test` payloads. */
    fun formatDspTestFailureReason(
        parsed: DspTestResult?,
        apiMessage: String?,
        stderr: String,
        exitCode: Int,
    ): String {
        val code = parsed?.code?.trim().orEmpty()
        val errno = parsed?.writeErrno ?: 0
        val parsedMsg = parsed?.message?.trim().orEmpty()
        val trimmedApiMsg = apiMessage?.trim().orEmpty()
        return when {
            errno == 125 -> "马达被系统触感/通知临时打断 (ECANCELED)，请松手静置后重试"
            code == "BUSY_UNKNOWN_OWNER" -> "ALSA 通道正被其他进程占用，请稍后重试"
            code == "ISOLATION_FAIL" -> "CS35L43 扬声器隔离校验未通过，已安全中止"
            code == "START_FAILED" -> if (errno != 0) "TDM 硬件通道启动失败 (errno=$errno)" else "TDM 硬件通道启动失败"
            parsed != null && errno != 0 -> "PCM 写入失败 (errno=$errno)"
            parsed != null && !parsed.alsaRestored -> "ALSA 控件未完全复位，请点「重新探测」检查"
            parsed != null && !parsed.ok && !parsed.hwAdvanced && parsed.activeSink != ActiveSinks.NONE ->
                "硬件帧指针未推进 (appl=${parsed.applPtr}, hw=${parsed.hwPtr})"
            parsedMsg.isNotEmpty() -> parsedMsg
            trimmedApiMsg.isNotEmpty() -> trimmedApiMsg
            code.isNotBlank() -> "自测异常 ($code)"
            stderr.isNotBlank() -> stderr.trim().take(120)
            else -> "a2hctl dsp-test 返回退出码 $exitCode"
        }
    }
}

/**
 * Stable 3<->4 tab model & C0-continuous pill morph math (unit-tested on JVM).
 */
enum class MainTab {
    HOME,
    APPS,
    DIAGNOSTICS,
    SETTINGS,
}

object TabNavigationMath {
    fun visibleTabs(showDiagnostics: Boolean): List<MainTab> =
        if (showDiagnostics) {
            listOf(MainTab.HOME, MainTab.APPS, MainTab.DIAGNOSTICS, MainTab.SETTINGS)
        } else {
            listOf(MainTab.HOME, MainTab.APPS, MainTab.SETTINGS)
        }

    fun resolveTabAfterVisibilityChange(current: MainTab, showDiagnostics: Boolean): MainTab =
        if (!showDiagnostics && current == MainTab.DIAGNOSTICS) MainTab.SETTINGS else current

    /**
     * Maps `dampedDragAnimation.value` (`0 .. tabsCount-1`) into continuous slot units
     * over the morphing bar (`3f + diagReveal` total units) so the active pill stays
     * pixel-locked to `SETTINGS` across both `3 -> 4` and `4 -> 3` transitions.
     */
    fun slotOffsetForMorph(value: Float, tabsCount: Int, diagReveal: Float): Float {
        val r = diagReveal.coerceIn(0f, 1f)
        return if (tabsCount >= 4) {
            val v = value.coerceIn(0f, 3f)
            if (v <= 2f) v else 2f + (v - 2f) * r
        } else {
            val v = value.coerceIn(0f, 2f)
            if (v <= 1f) v else 1f + (v - 1f) * (1f + r)
        }
    }
}

@Immutable
@Serializable
data class L4PcmLiveDiagnostics(
    @SerialName("active_sink")
    val activeSink: String = ActiveSinks.NONE,
    @SerialName("fallback_active")
    val fallbackActive: Boolean = false,
    @SerialName("fallback_reason")
    val fallbackReason: String = "",
    @SerialName("pcm_device")
    val pcmDevice: String = "",
    @SerialName("pcm_state")
    val pcmState: String = "CLOSED",
    @SerialName("appl_ptr")
    val applPtr: Long = 0L,
    @SerialName("hw_ptr")
    val hwPtr: Long = 0L,
    @SerialName("submitted_frames")
    val submittedFrames: Long = 0L,
    @SerialName("played_frames")
    val playedFrames: Long = 0L,
    @SerialName("queued_frames")
    val queuedFrames: Long = 0L,
    @SerialName("xrun_count")
    val xrunCount: Long = 0L,
    @SerialName("delay_comp_ms")
    val delayCompMs: Int = 0,
    @SerialName("vibe_state")
    val vibeState: Int = 0,
    @SerialName("observed_at_ms")
    val observedAtMs: Long = 0L,
)

@Immutable
@Serializable
data class DiagnosticsTelemetry(
    @SerialName("l1_hal")
    val l1Hal: L1HalDiagnostics = L1HalDiagnostics(),
    @SerialName("l2_policy")
    val l2Policy: L2PolicyDiagnostics = L2PolicyDiagnostics(),
    @SerialName("l3_alsa_lease")
    val l3AlsaLease: L3AlsaLeaseDiagnostics = L3AlsaLeaseDiagnostics(),
    @SerialName("l4_pcm_live")
    val l4PcmLive: L4PcmLiveDiagnostics = L4PcmLiveDiagnostics(),
)

@Immutable
@Serializable
data class DspTestResult(
    val ok: Boolean = false,
    @SerialName("active_sink")
    val activeSink: String = ActiveSinks.NONE,
    @SerialName("fallback_active")
    val fallbackActive: Boolean = false,
    @SerialName("fallback_reason")
    val fallbackReason: String = "",
    @SerialName("f0_hz")
    val f0Hz: Float = 0f,
    @SerialName("duration_ms")
    val durationMs: Int = 0,
    @SerialName("submitted_frames")
    val submittedFrames: Long = 0L,
    @SerialName("played_frames")
    val playedFrames: Long = 0L,
    @SerialName("appl_ptr")
    val applPtr: Long = 0L,
    @SerialName("hw_ptr")
    val hwPtr: Long = 0L,
    @SerialName("hw_advanced")
    val hwAdvanced: Boolean = false,
    @SerialName("xrun_count")
    val xrunCount: Long = 0L,
    @SerialName("vibe_state_peak")
    val vibeStatePeak: Int = 0,
    @SerialName("pcm_state")
    val pcmState: String = "",
    @SerialName("alsa_restored")
    val alsaRestored: Boolean = false,
    @SerialName("write_errno")
    val writeErrno: Int = 0,
    val code: String = "",
    val message: String = "",
)

@Immutable
@Serializable
data class ErrorDetail(
    val code: String = "",
    val message: String = "",
)

object FlexibleErrorSerializer : KSerializer<ErrorDetail?> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("FlexibleErrorDetail") {
        element<String>("code", isOptional = true)
        element<String>("message", isOptional = true)
    }

    override fun deserialize(decoder: Decoder): ErrorDetail? {
        val jsonDecoder = decoder as? JsonDecoder ?: return null
        val element = jsonDecoder.decodeJsonElement()
        return when (element) {
            is JsonNull -> null
            is JsonObject -> {
                val code = element["code"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val msg = element["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (code.isBlank() && msg.isBlank()) null else ErrorDetail(code = code, message = msg)
            }
            is JsonPrimitive -> {
                val text = element.contentOrNull.orEmpty()
                if (text.isBlank()) null else ErrorDetail(code = "ERROR", message = text)
            }
            else -> null
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: ErrorDetail?) {
        if (value == null) {
            encoder.encodeNull()
        } else {
            encoder.encodeSerializableValue(ErrorDetail.serializer(), value)
        }
    }
}

@Immutable
@Serializable
data class StateSnapshot(
    val schema: Int = 3,
    @SerialName("daemon_version")
    val daemonVersion: String = "",
    @SerialName("daemon_pid")
    val daemonPid: Int = 0,
    @SerialName("updated_at_ms")
    val updatedAtMs: Long = 0L,
    @SerialName("sync_state")
    val syncState: String = SyncStates.BOOTSTRAPPING,
    @SerialName("desired_revision")
    val desiredRevision: Long = 0L,
    @SerialName("applied_revision")
    val appliedRevision: Long = 0L,
    @SerialName("verified_revision")
    val verifiedRevision: Long = 0L,
    val config: A2hConfig = A2hConfig(),
    val pool: PoolTelemetry = PoolTelemetry(),
    val hal: HalTelemetry = HalTelemetry(),
    val hardware: HardwareTelemetry = HardwareTelemetry(),
    val playback: PlaybackTelemetry = PlaybackTelemetry(),
    val routes: RoutesStatus = RoutesStatus(),
    val diagnostics: DiagnosticsTelemetry = DiagnosticsTelemetry(),
    @SerialName("last_error")
    @Serializable(with = FlexibleErrorSerializer::class)
    val lastError: ErrorDetail? = null,
) {
    /** True when the running daemon is still A2HHook Lite v2 (`schema < 3` or `daemon_version` starts with `2.`). */
    val isLegacyLiteDaemon: Boolean
        get() = schema < 3 || daemonVersion.trim().startsWith("2.")
}

/**
 * Tracks KernelSU/Magisk pre-reboot upgrade staging window (`CONTRACT_V3_FULL` Section 2.3 Stage B).
 * Any of the 3 conditions locks Full-only mutations so Lite v2 `config.json` is never corrupted.
 */
@Immutable
data class StagedUpgradeState(
    val updateMarkerExists: Boolean = false,
    val modulesUpdatePropExists: Boolean = false,
    val legacyLiteDaemonDetected: Boolean = false,
    val runningDaemonVersion: String = "",
) {
    val isPreRebootStaged: Boolean
        get() = updateMarkerExists || modulesUpdatePropExists || legacyLiteDaemonDetected

    companion object {
        fun evaluate(
            updateMarkerExists: Boolean,
            modulesUpdatePropExists: Boolean,
            snapshot: StateSnapshot?,
        ): StagedUpgradeState {
            val isLegacy = snapshot?.isLegacyLiteDaemon == true
            val ver = snapshot?.daemonVersion?.trim().orEmpty()
            return StagedUpgradeState(
                updateMarkerExists = updateMarkerExists,
                modulesUpdatePropExists = modulesUpdatePropExists,
                legacyLiteDaemonDetected = isLegacy,
                runningDaemonVersion = ver,
            )
        }
    }
}

object StateJsonParser {
    /**
     * Parses BOTH Schema v2 (Lite) AND Schema v3 (Full) `StateSnapshot` JSON objects,
     * whether unwrapped or wrapped inside a UDS envelope `{"ok":true,"code":0,"data":{...}}`.
     */
    fun parseStateSnapshot(raw: String): StateSnapshot? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching {
            val root = ContractJson.parseToJsonElement(trimmed).jsonObject
            val payload = (root["data"] as? JsonObject) ?: root
            val schema = payload["schema"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            if (schema != null && schema != 2 && schema != 3) return null
            ContractJson.decodeFromJsonElement(StateSnapshot.serializer(), payload)
        }.getOrNull()
    }

    fun parseDspTestResult(raw: String): DspTestResult? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching {
            val root = ContractJson.parseToJsonElement(trimmed).jsonObject
            val payload = (root["data"] as? JsonObject) ?: root
            val decoded = ContractJson.decodeFromJsonElement(DspTestResult.serializer(), payload)
            // Support native `a2h_dsp --dsp-test` keys (`sink`, `max_vibe_state`, `errno`, `lra_f0_hz`, `vibe_state`)
            // alongside contract alias keys (`active_sink`, `vibe_state_peak`, `write_errno`, `f0_hz`).
            val sinkAlt = payload["sink"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val resolvedSink = when {
                payload["active_sink"] != null && decoded.activeSink.isNotBlank() && decoded.activeSink != ActiveSinks.NONE ->
                    decoded.activeSink
                sinkAlt.isNotBlank() -> sinkAlt
                else -> decoded.activeSink.ifBlank { ActiveSinks.NONE }
            }
            val resolvedVibe = when {
                payload["vibe_state_peak"] != null -> decoded.vibeStatePeak
                payload["max_vibe_state"] != null -> payload["max_vibe_state"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: decoded.vibeStatePeak
                payload["vibe_state"] != null -> payload["vibe_state"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: decoded.vibeStatePeak
                else -> decoded.vibeStatePeak
            }
            val resolvedF0 = if (decoded.f0Hz > 0f) {
                decoded.f0Hz
            } else {
                payload["lra_f0_hz"]?.jsonPrimitive?.contentOrNull?.toFloatOrNull() ?: 0f
            }
            val resolvedErrno = when {
                payload["write_errno"] != null -> decoded.writeErrno
                payload["errno"] != null -> payload["errno"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                else -> decoded.writeErrno
            }
            val resolvedHwAdvanced = if (payload["hw_advanced"] != null) {
                decoded.hwAdvanced
            } else {
                decoded.playedFrames > 0L || decoded.hwPtr > 0L
            }
            decoded.copy(
                activeSink = resolvedSink,
                vibeStatePeak = resolvedVibe,
                f0Hz = resolvedF0,
                writeErrno = resolvedErrno,
                hwAdvanced = resolvedHwAdvanced,
            )
        }.getOrNull()
    }

    /**
     * Parses `a2hctl logs --lines N` output: supports `{"lines":[...]}`, UDS envelope
     * `{"ok":true,"data":{"lines":[...]}}`, or plain newline-separated text fallback.
     */
    fun parseLogs(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.startsWith("{")) {
            val parsed = runCatching {
                val root = ContractJson.parseToJsonElement(trimmed).jsonObject
                val target = (root["data"] as? JsonObject) ?: root
                target["lines"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return trimmed.lines().filter { it.isNotBlank() }
    }

    fun parseErrorMessage(raw: String): ErrorDetail? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching {
            val root = ContractJson.parseToJsonElement(trimmed).jsonObject
            val ok = root["ok"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
            if (ok == false) {
                ErrorDetail(
                    code = root["error"]?.jsonPrimitive?.contentOrNull
                        ?: root["code"]?.jsonPrimitive?.contentOrNull
                        ?: "ERROR",
                    message = root["message"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                )
            } else null
        }.getOrNull()
    }
}

object PoolBudget {
    const val DEFAULT_BYTES_MAX = 624
    const val MAX_WHITELIST_ENTRIES = 64
    private val PACKAGE_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    val officialPackages: List<Pair<String, String>> = listOf(
        "com.kugou.android" to "酷狗音乐",
        "com.tencent.qqmusic" to "QQ音乐",
        "com.netease.cloudmusic" to "网易云音乐",
        "cn.kuwo.player" to "酷我音乐",
        "com.miui.player" to "小米音乐",
        "com.luna.music" to "汽水音乐",
    )

    val officialNameMap: Map<String, String> = officialPackages.toMap()

    val recommendedMediaPackages: Map<String, String> = linkedMapOf(
        "com.netease.cloudmusic" to "网易云音乐",
        "com.tencent.qqmusic" to "QQ音乐",
        "com.kugou.android" to "酷狗音乐",
        "com.kugou.android.lite" to "酷狗概念版",
        "cn.kuwo.player" to "酷我音乐",
        "com.miui.player" to "小米音乐",
        "com.luna.music" to "汽水音乐",
        "com.spotify.music" to "Spotify",
        "com.apple.android.music" to "Apple Music",
        "com.google.android.apps.youtube.music" to "YouTube Music",
        "tv.danmaku.bili" to "哔哩哔哩",
        "com.ss.android.ugc.aweme" to "抖音",
        "com.maxmpz.audioplayer" to "Poweramp",
        "com.salt.music" to "椒盐音乐",
        "com.hiby.music" to "海贝音乐",
        "com.ximalaya.ting.android" to "喜马拉雅",
        "com.aspiro.tidal" to "TIDAL",
        "com.foobar2000.foobar2000" to "foobar2000",
        "org.videolan.vlc" to "VLC",
        "com.mxtech.videoplayer.ad" to "MX Player",
        "com.mxtech.videoplayer.pro" to "MX Player Pro",
        "com.neutroncode.mp" to "Neutron Player",
        "com.extreamsd.usbaudioplayerpro" to "USB Audio Player PRO",
        "com.tencent.qqlive" to "腾讯视频",
        "com.qiyi.video" to "爱奇艺",
        "com.youku.phone" to "优酷视频",
        "com.google.android.youtube" to "YouTube",
    )

    val recommendedGamePackages: Map<String, String> = linkedMapOf(
        "com.tencent.tmgp.sgame" to "王者荣耀",
        "com.miHoYo.Yuanshen" to "原神",
        "com.miHoYo.hkrpg" to "崩坏：星穹铁道",
        "com.miHoYo.Nap" to "绝区零",
        "com.tencent.tmgp.pubgmhd" to "和平精英",
        "com.playdigious.deadcells.epic" to "重生细胞",
        "com.hypergryph.arknights" to "明日方舟",
        "com.kurogame.mingchao" to "鸣潮",
        "com.tencent.lolm" to "英雄联盟手游",
        "com.PigeonGames.Phigros" to "Phigros",
        "moe.low.arc" to "Arcaea",
        "com.rayark.cytus2" to "Cytus II",
    )

    fun defaultOfficialWhitelist(): List<WhitelistEntry> =
        officialPackages.map { (pkg, _) -> WhitelistEntry(packageName = pkg, enabled = true) }

    fun isValidPackageName(pkg: String): Boolean {
        if (pkg.isEmpty() || pkg.toByteArray(Charsets.UTF_8).size > 255) return false
        return PACKAGE_REGEX.matches(pkg)
    }

    fun entryBytes(packageName: String): Int =
        packageName.toByteArray(Charsets.UTF_8).size + 1

    fun bytesUsed(entries: List<WhitelistEntry>): Int =
        entries.asSequence()
            .filter { it.enabled && it.packageName.isNotBlank() }
            .sumOf { entryBytes(it.packageName) }

    fun canFit(entries: List<WhitelistEntry>, bytesMax: Int = DEFAULT_BYTES_MAX): Boolean {
        if (entries.size > MAX_WHITELIST_ENTRIES) return false
        val used = bytesUsed(entries)
        return used + 1 <= bytesMax.coerceAtLeast(1)
    }

    fun usageFraction(entries: List<WhitelistEntry>, bytesMax: Int = DEFAULT_BYTES_MAX): Float {
        val cap = (bytesMax - 1).coerceAtLeast(1)
        return (bytesUsed(entries).toFloat() / cap.toFloat()).coerceIn(0f, 1f)
    }

    fun usageFraction(bytesUsed: Int, bytesMax: Int = DEFAULT_BYTES_MAX): Float {
        val cap = (bytesMax - 1).coerceAtLeast(1)
        return (bytesUsed.toFloat() / cap.toFloat()).coerceIn(0f, 1f)
    }
}

/**
 * Pure optimistic state machine separating in-flight UI intent from verified daemon truth.
 * Fully unit-testable on the JVM.
 */
@Immutable
data class OptimisticSyncState(
    val snapshot: StateSnapshot? = null,
    val pendingMode: String? = null,
    val pendingWhitelist: List<WhitelistEntry>? = null,
    val pendingRoutes: RoutesConfig? = null,
    val pendingDsp: DspConfig? = null,
    val pendingPackages: Set<String> = emptySet(),
    val targetRevisionHint: Long? = null,
) {
    val effectiveMode: String
        get() = pendingMode ?: snapshot?.config?.mode ?: A2hModes.WHITELIST

    val effectiveWhitelist: List<WhitelistEntry>
        get() = pendingWhitelist ?: snapshot?.config?.whitelist ?: PoolBudget.defaultOfficialWhitelist()

    val effectiveRoutes: RoutesConfig
        get() = pendingRoutes ?: snapshot?.config?.routes ?: RoutesConfig()

    val effectiveDsp: DspConfig
        get() = pendingDsp ?: snapshot?.config?.dsp ?: DspConfig()

    val effectiveBytesMax: Int
        get() = snapshot?.pool?.bytesMax?.takeIf { it > 0 } ?: PoolBudget.DEFAULT_BYTES_MAX

    val effectiveBytesUsed: Int
        get() = if (pendingWhitelist != null) {
            PoolBudget.bytesUsed(pendingWhitelist)
        } else {
            val snap = snapshot
            if (snap != null && snap.pool.bytesUsed > 0) {
                snap.pool.bytesUsed
            } else {
                PoolBudget.bytesUsed(effectiveWhitelist)
            }
        }

    val effectiveActiveCount: Int
        get() = effectiveWhitelist.count { it.enabled }

    val isApplying: Boolean
        get() = pendingMode != null ||
            pendingWhitelist != null ||
            pendingRoutes != null ||
            pendingDsp != null ||
            snapshot?.syncState == SyncStates.APPLYING ||
            snapshot?.syncState == SyncStates.RESYNCING ||
            snapshot?.syncState == SyncStates.BOOTSTRAPPING

    val isVerified: Boolean
        get() {
            val s = snapshot ?: return false
            if (pendingMode != null || pendingWhitelist != null || pendingRoutes != null || pendingDsp != null) {
                return false
            }
            return (s.syncState == SyncStates.VERIFIED_ACTIVE || s.syncState == SyncStates.READY_IDLE) &&
                s.verifiedRevision >= s.desiredRevision &&
                s.desiredRevision > 0L
        }

    fun withOptimisticMode(mode: String): OptimisticSyncState = copy(
        pendingMode = mode,
        targetRevisionHint = (snapshot?.desiredRevision ?: 0L) + 1L,
    )

    fun withOptimisticWhitelist(
        entries: List<WhitelistEntry>,
        touchedPackage: String? = null,
    ): OptimisticSyncState = copy(
        pendingWhitelist = entries,
        pendingPackages = if (touchedPackage != null) pendingPackages + touchedPackage else pendingPackages,
        targetRevisionHint = (snapshot?.desiredRevision ?: 0L) + 1L,
    )

    fun withOptimisticRoutes(routes: RoutesConfig): OptimisticSyncState = copy(
        pendingRoutes = routes,
        targetRevisionHint = (snapshot?.desiredRevision ?: 0L) + 1L,
    )

    fun withOptimisticDsp(dsp: DspConfig): OptimisticSyncState = copy(
        pendingDsp = dsp,
        targetRevisionHint = (snapshot?.desiredRevision ?: 0L) + 1L,
    )

    fun onSnapshotReceived(
        incoming: StateSnapshot,
        clearPendingMode: Boolean = false,
        clearPendingWhitelist: Boolean = false,
        clearPendingRoutes: Boolean = false,
        clearPendingDsp: Boolean = false,
    ): OptimisticSyncState {
        val keepMode = !clearPendingMode && pendingMode != null && incoming.config.mode != pendingMode
        val keepList = !clearPendingWhitelist && pendingWhitelist != null
        val keepRoutes = !clearPendingRoutes && pendingRoutes != null && incoming.config.routes != pendingRoutes
        val keepDsp = !clearPendingDsp && pendingDsp != null && incoming.config.dsp != pendingDsp
        return copy(
            snapshot = incoming,
            pendingMode = if (keepMode) pendingMode else null,
            pendingWhitelist = if (keepList) pendingWhitelist else null,
            pendingRoutes = if (keepRoutes) pendingRoutes else null,
            pendingDsp = if (keepDsp) pendingDsp else null,
            pendingPackages = if (keepList) pendingPackages else emptySet(),
            targetRevisionHint = if (!keepMode && !keepList && !keepRoutes && !keepDsp) null else targetRevisionHint,
        )
    }

    fun revertPending(): OptimisticSyncState = copy(
        pendingMode = null,
        pendingWhitelist = null,
        pendingRoutes = null,
        pendingDsp = null,
        pendingPackages = emptySet(),
        targetRevisionHint = null,
    )
}
