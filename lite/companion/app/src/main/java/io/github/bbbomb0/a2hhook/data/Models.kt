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
    const val PLANNED = "planned"
    const val UNAVAILABLE = "unavailable"
    const val UNSUPPORTED = "unsupported"

    fun isActionable(capability: String): Boolean =
        capability == SUPPORTED || capability == EXPERIMENTAL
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
    val latencyOffsetMs: Int = 180,
)

@Immutable
@Serializable
data class UsbRouteConfig(
    val enabled: Boolean = false,
    @SerialName("preserve_hires_direct")
    val preserveHiresDirect: Boolean = true,
    @SerialName("latency_offset_ms")
    val latencyOffsetMs: Int = 25,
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
data class A2hConfig(
    val schema: Int = 2,
    val revision: Long = 1L,
    val mode: String = A2hModes.WHITELIST,
    val logging: Boolean = true,
    val whitelist: List<WhitelistEntry> = PoolBudget.defaultOfficialWhitelist(),
    val routes: RoutesConfig = RoutesConfig(),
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
    @SerialName("a2h_level")
    val a2hLevel: Int = 0,
    @SerialName("dvl_algo_enable")
    val dvlAlgoEnable: Boolean = false,
    @SerialName("svc_algo_enable")
    val svcAlgoEnable: Boolean = false,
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
    @SerialName("observed_at_ms")
    val observedAtMs: Long = 0L,
)

@Immutable
@Serializable
data class RouteStatus(
    val capability: String = RouteCapabilities.PLANNED,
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
    val background: RouteStatus = RouteStatus(capability = RouteCapabilities.PLANNED),
    val bluetooth: RouteStatus = RouteStatus(capability = RouteCapabilities.PLANNED),
    val usb: RouteStatus = RouteStatus(capability = RouteCapabilities.PLANNED),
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
    val schema: Int = 2,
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
    @SerialName("last_error")
    @Serializable(with = FlexibleErrorSerializer::class)
    val lastError: ErrorDetail? = null,
)

object StateJsonParser {
    /**
     * Parses either a direct StateSnapshot v2 JSON object OR a UDS envelope
     * `{"ok":true,"code":0,"event":"state","data":{...}}`.
     */
    fun parseStateSnapshot(raw: String): StateSnapshot? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching {
            val root = ContractJson.parseToJsonElement(trimmed).jsonObject
            val payload = when {
                root["data"] is JsonObject -> root["data"]!!.jsonObject
                else -> root
            }
            val schema = payload["schema"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            if (schema != null && schema != 2) return null
            ContractJson.decodeFromJsonElement(StateSnapshot.serializer(), payload)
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

    /** Curated media/music packages for smart recommendations and category filtering. */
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

    fun defaultOfficialWhitelist(): List<WhitelistEntry> =
        officialPackages.map { (pkg, _) -> WhitelistEntry(packageName = pkg, enabled = true) }

    fun isValidPackageName(pkg: String): Boolean {
        if (pkg.isEmpty() || pkg.toByteArray(Charsets.UTF_8).size > 255) return false
        return PACKAGE_REGEX.matches(pkg)
    }

    /** Byte cost of one active package entry in the NUL-delimited RW `.bss` pool (`pkg + '\0'`). */
    fun entryBytes(packageName: String): Int =
        packageName.toByteArray(Charsets.UTF_8).size + 1

    /**
     * Exact active payload bytes matching native `config_store.c` (`a2h_config_validate` &
     * `a2h_config_pack_pool`) and `CONTRACT_V2.md` Section 4.5 (`pool.bytes_used`),
     * e.g. `com.kugou.android\0com.tencent.qqmusic\0` = 18 + 20 = 38 bytes.
     * Capacity validation reserves 1 additional trailing `\0` sentinel byte (`bytes_used + 1 <= bytes_max`).
     */
    fun bytesUsed(entries: List<WhitelistEntry>): Int =
        entries.asSequence()
            .filter { it.enabled && it.packageName.isNotBlank() }
            .sumOf { entryBytes(it.packageName) }

    /**
     * Checks whether enabled entries + trailing NUL sentinel byte fit inside [bytesMax] (624 B).
     * Mirrors `native/core/config_store.c`: `if (bytes_used + 1u > pool_max_bytes) return A2H_RC_CAPACITY`.
     * Also enforces the schema cap of 64 entries.
     */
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
    val pendingPackages: Set<String> = emptySet(),
    val targetRevisionHint: Long? = null,
) {
    val effectiveMode: String
        get() = pendingMode ?: snapshot?.config?.mode ?: A2hModes.WHITELIST

    val effectiveWhitelist: List<WhitelistEntry>
        get() = pendingWhitelist ?: snapshot?.config?.whitelist ?: PoolBudget.defaultOfficialWhitelist()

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
            snapshot?.syncState == SyncStates.APPLYING ||
            snapshot?.syncState == SyncStates.RESYNCING ||
            snapshot?.syncState == SyncStates.BOOTSTRAPPING

    val isVerified: Boolean
        get() {
            val s = snapshot ?: return false
            if (pendingMode != null || pendingWhitelist != null) return false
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

    fun onSnapshotReceived(
        incoming: StateSnapshot,
        clearPendingMode: Boolean = false,
        clearPendingWhitelist: Boolean = false,
    ): OptimisticSyncState {
        val keepMode = !clearPendingMode && pendingMode != null && incoming.config.mode != pendingMode
        val keepList = !clearPendingWhitelist && pendingWhitelist != null
        return copy(
            snapshot = incoming,
            pendingMode = if (keepMode) pendingMode else null,
            pendingWhitelist = if (keepList) pendingWhitelist else null,
            pendingPackages = if (keepList) pendingPackages else emptySet(),
            targetRevisionHint = if (!keepMode && !keepList) null else targetRevisionHint,
        )
    }

    fun revertPending(): OptimisticSyncState = copy(
        pendingMode = null,
        pendingWhitelist = null,
        pendingPackages = emptySet(),
        targetRevisionHint = null,
    )
}
