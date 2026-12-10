// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import io.github.bbbomb0.a2hhook.data.A2hModes
import io.github.bbbomb0.a2hhook.data.ActivePaths
import io.github.bbbomb0.a2hhook.data.ActiveSinks
import io.github.bbbomb0.a2hhook.data.AppearancePreferences
import io.github.bbbomb0.a2hhook.data.BannerNotice
import io.github.bbbomb0.a2hhook.data.BannerTone
import io.github.bbbomb0.a2hhook.data.BluetoothRouteConfig
import io.github.bbbomb0.a2hhook.data.CommitPayload
import io.github.bbbomb0.a2hhook.data.ContractJson
import io.github.bbbomb0.a2hhook.data.CustomBackgroundManager
import io.github.bbbomb0.a2hhook.data.DspConfig
import io.github.bbbomb0.a2hhook.data.DspSinkPolicies
import io.github.bbbomb0.a2hhook.data.GlassIntensity
import io.github.bbbomb0.a2hhook.data.HardwareBadgeTone
import io.github.bbbomb0.a2hhook.data.IsolationTriState
import io.github.bbbomb0.a2hhook.data.L2PolicyDiagnostics
import io.github.bbbomb0.a2hhook.data.L3AlsaLeaseDiagnostics
import io.github.bbbomb0.a2hhook.data.MainTab
import io.github.bbbomb0.a2hhook.data.OptimisticSyncState
import io.github.bbbomb0.a2hhook.data.PersistentRootShell
import io.github.bbbomb0.a2hhook.data.PoolBudget
import io.github.bbbomb0.a2hhook.data.RootAccessStatus
import io.github.bbbomb0.a2hhook.data.RootClient
import io.github.bbbomb0.a2hhook.data.RootShellFramer
import io.github.bbbomb0.a2hhook.data.RoutesConfig
import io.github.bbbomb0.a2hhook.data.StagedUpgradeState
import io.github.bbbomb0.a2hhook.data.StateJsonParser
import io.github.bbbomb0.a2hhook.data.SyncStates
import io.github.bbbomb0.a2hhook.data.TabNavigationMath
import io.github.bbbomb0.a2hhook.data.TapSyncAudioEngineMath
import io.github.bbbomb0.a2hhook.data.TapSyncMath
import io.github.bbbomb0.a2hhook.data.TapSyncPcmStreamRenderer
import io.github.bbbomb0.a2hhook.data.TelemetryHonesty
import io.github.bbbomb0.a2hhook.data.WhitelistEntry
import io.github.bbbomb0.a2hhook.ui.components.CropTransformMath
import io.github.bbbomb0.a2hhook.ui.components.CropTransformState
import io.github.bbbomb0.a2hhook.ui.components.DisplayModeCandidate
import io.github.bbbomb0.a2hhook.ui.components.FastScrollerMath
import top.yukonga.miuix.kmp.basic.TopAppBarState
import io.github.bbbomb0.a2hhook.ui.components.PredictiveBackPolicy
import io.github.bbbomb0.a2hhook.ui.components.ResonanceFramePacer
import io.github.bbbomb0.a2hhook.ui.components.ResonanceRippleRingBuffer
import io.github.bbbomb0.a2hhook.ui.components.ResonanceVisualMode
import io.github.bbbomb0.a2hhook.ui.components.advanceResonancePhase
import io.github.bbbomb0.a2hhook.ui.components.resonanceFrameGateNs
import io.github.bbbomb0.a2hhook.ui.components.resonanceFramePeriodNs
import io.github.bbbomb0.a2hhook.ui.components.resonancePhaseSpeed
import io.github.bbbomb0.a2hhook.ui.components.retainedDisplayValue
import io.github.bbbomb0.a2hhook.ui.components.selectPreferredDisplayMode
import io.github.bbbomb0.a2hhook.ui.components.shouldAnimateResonance
import io.github.bbbomb0.a2hhook.ui.glass.DampedDragAnimation
import io.github.bbbomb0.a2hhook.ui.glass.ElasticBarPhysics
import io.github.bbbomb0.a2hhook.ui.screens.CoolApkSupporters
import io.github.bbbomb0.a2hhook.ui.screens.LegalBlockKind
import io.github.bbbomb0.a2hhook.ui.screens.LicenseTabs
import io.github.bbbomb0.a2hhook.ui.screens.ThirdPartyComponents
import io.github.bbbomb0.a2hhook.ui.screens.parseLegalDocument
import io.github.bbbomb0.a2hhook.ui.screens.parseVerbatimChunks
import io.github.bbbomb0.a2hhook.ui.theme.AcousticNeutralTokens
import io.github.bbbomb0.a2hhook.ui.theme.CuratedAccentPresets
import io.github.bbbomb0.a2hhook.ui.theme.TrueOkLch
import io.github.bbbomb0.a2hhook.ui.theme.curatedDarkColorScheme
import io.github.bbbomb0.a2hhook.ui.theme.curatedLightColorScheme
import io.github.bbbomb0.a2hhook.ui.theme.curatedPresetFromSeedColor
import io.github.bbbomb0.a2hhook.ui.theme.deriveHarmonicColor
import io.github.bbbomb0.a2hhook.ui.theme.effectiveMonetPaletteStyle
import io.github.bbbomb0.a2hhook.ui.theme.harmonizeMonetScheme
import io.github.bbbomb0.a2hhook.ui.theme.resolveAccentSeedLabel
import io.github.bbbomb0.a2hhook.ui.theme.resolveCuratedPreset
import io.github.bbbomb0.a2hhook.ui.theme.resolveSliderKeyPointForeground
import io.github.bbbomb0.a2hhook.ui.theme.wcagContrastRatio
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.yukonga.miuix.kmp.color.api.toOkLch
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle
import kotlin.math.abs
import kotlin.math.min
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ContractV3Test {
    private val fullV3StateJson = """
        {
          "schema": 3,
          "daemon_version": "3.0.0-full",
          "daemon_pid": 4102,
          "updated_at_ms": 1796475847047,
          "sync_state": "verified_active",
          "desired_revision": 313,
          "applied_revision": 313,
          "verified_revision": 313,
          "config": {
            "schema": 3,
            "revision": 313,
            "mode": "whitelist",
            "logging": true,
            "whitelist": [
              { "package": "com.netease.cloudmusic", "enabled": true },
              { "package": "cn.kuwo.player", "enabled": true },
              { "package": "com.kugou.android.lite", "enabled": true },
              { "package": "com.ss.android.ugc.aweme", "enabled": false }
            ],
            "routes": {
              "speaker": { "enabled": true },
              "background": { "enabled": true, "keep_on_screen_off": true, "pause_when_silent": true },
              "bluetooth": {
                "enabled": true,
                "auto_codec_compensation": true,
                "latency_offset_ms": 160,
                "device_offsets": { "AirPods 5": 145 }
              },
              "usb": {
                "enabled": false,
                "preserve_hires_direct": true,
                "latency_offset_ms": 20,
                "device_offsets": {}
              }
            },
            "dsp": {
              "sink_policy": "auto",
              "follow_media_volume": true,
              "gain_scale": 1.25
            }
          },
          "pool": {
            "active_count": 3,
            "total_count": 4,
            "bytes_used": 61,
            "bytes_max": 624,
            "double_buffered": true
          },
          "hal": {
            "process": "android.hardware.audio.service-aidl.mediatek",
            "pid": 1474,
            "target_elf": "/vendor/lib64/hw/audio.primary.mediatek.so",
            "elf_sha256": "e65ebef97c34c0dd7e1b586f683e742238d56bcfaa85715a8c6b1c630b603af8",
            "build_id": "08e78e0180a6cc58c3419b13fb955b32",
            "page_size": 4096,
            "resolver_tier": "tier0_tier1_dynamic",
            "is_a2h_app_va": "0x3e46a0",
            "rw_pool_va": "0x447af0",
            "rw_tail_bytes": 1296,
            "tier1_offsets_ok": true,
            "struct_offsets": {
              "a2h_support": "0x521", "a2h_ui_enable": "0x522", "a2h_mode": "0x523",
              "a2h_level": "0x524", "vibrator_status": "0x528",
              "app_map": "0x530", "app_map_head": "0x540", "app_map_size": "0x548"
            },
            "rollback_armed": true,
            "restarts_recovered": 0
          },
          "hardware": {
            "a2h_prop": 2,
            "system_haptic_media_enabled": true,
            "haptics_source": "A2H",
            "haptics_source_has_a2h": true,
            "asp_a2h_slot": "2",
            "asp_pcm_slot": "2",
            "a2h_level": 8388607,
            "a2h_delay": 0,
            "lra_f0_hz": 130.0,
            "dsp_bypass": false,
            "dvl_algo_enable": false,
            "svc_algo_enable": true
          },
          "playback": {
            "helper_connected": true,
            "active_route": "speaker",
            "audio_mode": 0,
            "playing": true,
            "active_players": 2,
            "foreground_uid": 10298,
            "vibrator_active": false,
            "bt_codec": "",
            "bt_device": "",
            "usb_device": "",
            "observed_at_ms": 1796475847000,
            "streams": [
              {
                "uid": 10488, "package": "com.kugou.android.lite", "piid": 5012, "session": 401,
                "usage": 1, "flags": 2560, "active": true, "foreground": false,
                "route": "speaker", "authorized": true, "capture_allowed": true, "gain_db": 0.0
              },
              {
                "uid": 10298, "package": "com.ss.android.ugc.aweme", "piid": 5018, "session": 409,
                "usage": 1, "flags": 2048, "active": true, "foreground": true,
                "route": "speaker", "authorized": false, "capture_allowed": true, "gain_db": 0.0
              }
            ]
          },
          "routes": {
            "speaker":    { "capability": "supported", "active": true,  "verified": true,  "backend": "mtk_stock_a2h_tier0", "latency_ms": 12,  "code": "OK", "detail": "ok" },
            "background": { "capability": "supported", "active": true,  "verified": true,  "backend": "premix_tdm_slot23_dsp", "latency_ms": 28, "code": "OK", "detail": "ok" },
            "bluetooth":  { "capability": "supported", "active": false, "verified": false, "backend": "premix_tdm_slot23_dsp", "latency_ms": 160, "code": "IDLE", "detail": "idle" },
            "usb":        { "capability": "supported", "active": false, "verified": false, "backend": "premix_tdm_slot23_dsp", "latency_ms": 20,  "code": "IDLE", "detail": "idle" }
          },
          "diagnostics": {
            "l1_hal": {
              "pool_magic": "A2H2",
              "pool_mode_effective": "off",
              "stock_suppressed_for_path2": true,
              "pool_bytes_used": 61,
              "pool_bytes_max": 624,
              "rollback_verified_against_disk": true
            },
            "l2_policy": {
              "active_path": "path2_isolated_dsp",
              "block_reason": "",
              "call_blocked": false,
              "mute_haptic_ignored_count": 2,
              "scope_generation": 4,
              "authorized_uids": [10488],
              "blocked_uids": [10298],
              "capture_state": "capturing",
              "capture_rate_hz": 16000,
              "capture_channels": 1,
              "capture_clock_stable": true,
              "raw_zero_windows": 0
            },
            "l3_alsa_lease": {
              "dsp_connected": true,
              "dsp_pid": 4310,
              "guardian_pid": 4312,
              "lease_held": true,
              "lease_owner": "self",
              "lease_generation": 2,
              "busy_foreign": false,
              "haptics_source": "A2H",
              "asp_a2h_slot": "2",
              "asp_pcm_slot": "2",
              "dl3_ch3_on": true,
              "dl3_ch4_on": true,
              "cs35l43_isolation_ok": true,
              "cs35l43_checks_passed": 12,
              "cs35l43_checks_total": 12,
              "cs35l43_failed_control": ""
            },
            "l4_pcm_live": {
              "active_sink": "tdm_a2h_slot23",
              "fallback_active": false,
              "fallback_reason": "",
              "pcm_device": "/dev/snd/pcmC0D3p",
              "pcm_state": "RUNNING",
              "appl_ptr": 48000,
              "hw_ptr": 46560,
              "submitted_frames": 48000,
              "played_frames": 46560,
              "queued_frames": 1440,
              "xrun_count": 0,
              "delay_comp_ms": 0,
              "vibe_state": 2,
              "observed_at_ms": 1796475847020
            }
          },
          "last_error": null
        }
    """.trimIndent()

    private val legacyLiteV2StateJson = """
        {
          "schema": 2,
          "daemon_version": "2.0.0-lite",
          "daemon_pid": 2043,
          "updated_at_ms": 1795805102441,
          "sync_state": "verified_active",
          "desired_revision": 312,
          "applied_revision": 312,
          "verified_revision": 312,
          "config": {
            "schema": 2,
            "revision": 312,
            "mode": "whitelist",
            "logging": true,
            "whitelist": [
              { "package": "com.netease.cloudmusic", "enabled": true },
              { "package": "cn.kuwo.player", "enabled": true },
              { "package": "com.kugou.android.lite", "enabled": true }
            ],
            "routes": {
              "speaker": { "enabled": true },
              "background": { "enabled": false, "keep_on_screen_off": true, "pause_when_silent": true },
              "bluetooth": { "enabled": false, "auto_codec_compensation": true, "latency_offset_ms": 180 },
              "usb": { "enabled": false, "preserve_hires_direct": true, "latency_offset_ms": 25 }
            }
          },
          "pool": { "active_count": 3, "total_count": 3, "bytes_used": 61, "bytes_max": 624, "double_buffered": true },
          "hal": { "pid": 1474, "tier1_offsets_ok": true, "rollback_armed": true },
          "hardware": { "a2h_prop": 2, "system_haptic_media_enabled": true, "haptics_source": "A2H" },
          "playback": { "helper_connected": true, "active_route": "speaker", "playing": true, "active_players": 1 },
          "routes": {
            "speaker": { "capability": "supported", "active": true, "verified": true },
            "background": { "capability": "planned", "active": false, "verified": false }
          },
          "last_error": null
        }
    """.trimIndent()

    @Test
    fun parsesFullV3StateSnapshotWith4LayerDiagnosticsAndStreams() {
        val snap = StateJsonParser.parseStateSnapshot(fullV3StateJson)
        assertNotNull(snap)
        snap!!
        assertEquals(3, snap.schema)
        assertEquals("3.0.0-full", snap.daemonVersion)
        assertFalse(snap.isLegacyLiteDaemon)
        assertEquals(313L, snap.verifiedRevision)
        assertEquals(145, snap.config.routes.bluetooth.deviceOffsets["AirPods 5"])
        assertEquals(1.25f, snap.config.dsp.gainScale, 1e-4f)
        assertEquals(130.0f, snap.hardware.lraF0Hz, 1e-3f)
        assertEquals(2, snap.playback.streams.size)
        assertEquals("com.kugou.android.lite", snap.playback.streams[0].packageName)
        assertTrue(snap.playback.streams[0].authorized)
        assertFalse(snap.playback.streams[0].foreground)
        assertTrue(snap.playback.streams[1].foreground)
        assertFalse(snap.playback.streams[1].authorized)

        // 4-Layer honest diagnostics assertions
        assertTrue(snap.diagnostics.l1Hal.stockSuppressedForPath2)
        assertTrue(snap.diagnostics.l1Hal.rollbackVerifiedAgainstDisk)
        assertEquals(ActivePaths.PATH2_ISOLATED_DSP, snap.diagnostics.l2Policy.activePath)
        assertEquals(listOf(10488), snap.diagnostics.l2Policy.authorizedUids)
        assertEquals(listOf(10298), snap.diagnostics.l2Policy.blockedUids)
        assertTrue(snap.diagnostics.l3AlsaLease.cs35l43IsolationOk)
        assertEquals(12, snap.diagnostics.l3AlsaLease.cs35l43ChecksPassed)
        assertEquals(ActiveSinks.TDM_A2H_SLOT23, snap.diagnostics.l4PcmLive.activeSink)
        assertFalse(snap.diagnostics.l4PcmLive.fallbackActive)
        assertEquals(48000L, snap.diagnostics.l4PcmLive.applPtr)
        assertEquals(46560L, snap.diagnostics.l4PcmLive.hwPtr)
        assertEquals(2, snap.diagnostics.l4PcmLive.vibeState)
    }

    @Test
    fun parsesLegacyLiteV2StateGracefullyAndDetectsPreRebootWindow() {
        val liteSnap = StateJsonParser.parseStateSnapshot(legacyLiteV2StateJson)
        assertNotNull(liteSnap)
        liteSnap!!
        assertEquals(2, liteSnap.schema)
        assertEquals("2.0.0-lite", liteSnap.daemonVersion)
        assertTrue(liteSnap.isLegacyLiteDaemon)
        assertEquals(312L, liteSnap.desiredRevision)
        assertEquals(180, liteSnap.config.routes.bluetooth.latencyOffsetMs)
        assertTrue(liteSnap.config.routes.bluetooth.deviceOffsets.isEmpty())
        assertEquals(DspSinkPolicies.AUTO, liteSnap.config.dsp.sinkPolicy)
        assertTrue(liteSnap.playback.streams.isEmpty())

        // Pre-reboot detection: ANY of the 3 conditions locks mutations!
        val byDaemonVer = StagedUpgradeState.evaluate(false, false, liteSnap)
        assertTrue(byDaemonVer.isPreRebootStaged)
        assertTrue(byDaemonVer.legacyLiteDaemonDetected)

        val fullSnap = StateJsonParser.parseStateSnapshot(fullV3StateJson)!!
        val byUpdateMarker = StagedUpgradeState.evaluate(updateMarkerExists = true, modulesUpdatePropExists = false, snapshot = fullSnap)
        assertTrue(byUpdateMarker.isPreRebootStaged)

        val byModulesUpdate = StagedUpgradeState.evaluate(updateMarkerExists = false, modulesUpdatePropExists = true, snapshot = fullSnap)
        assertTrue(byModulesUpdate.isPreRebootStaged)

        val cleanFull = StagedUpgradeState.evaluate(updateMarkerExists = false, modulesUpdatePropExists = false, snapshot = fullSnap)
        assertFalse(cleanFull.isPreRebootStaged)
    }

    @Test
    fun serializesV3CommitPayloadWithRoutesDeviceOffsetsAndDsp() {
        val payload = CommitPayload(
            expectedRevision = 313L,
            mode = A2hModes.WHITELIST,
            logging = true,
            whitelist = listOf(WhitelistEntry("com.kugou.android.lite", true)),
            routes = RoutesConfig(
                bluetooth = BluetoothRouteConfig(
                    enabled = true,
                    autoCodecCompensation = false,
                    latencyOffsetMs = 155,
                    deviceOffsets = mapOf("AirPods 5" to 155),
                ),
            ),
            dsp = DspConfig(
                sinkPolicy = DspSinkPolicies.TDM_A2H,
                followMediaVolume = true,
                gainScale = 1.15f,
            ),
        )
        val encoded = ContractJson.encodeToString(CommitPayload.serializer(), payload)
        assertTrue(encoded.contains("\"expected_revision\":313"))
        assertTrue(encoded.contains("\"package\":\"com.kugou.android.lite\""))
        assertTrue(encoded.contains("\"device_offsets\":{\"AirPods 5\":155}"))
        assertTrue(encoded.contains("\"sink_policy\":\"tdm_a2h\""))
        assertTrue(encoded.contains("\"follow_media_volume\":true"))
    }

    @Test
    fun parsesDspTestResultHonestAndFallbackVerdicts() {
        val passJson = """
            {"ok":true,"data":{"ok":true,"active_sink":"tdm_a2h_slot23","fallback_active":false,"f0_hz":130.0,"duration_ms":300,"appl_ptr":14400,"hw_ptr":13920,"vibe_state_peak":2,"alsa_restored":true}}
        """.trimIndent()
        val pass = StateJsonParser.parseDspTestResult(passJson)
        assertNotNull(pass)
        assertTrue(pass!!.ok)
        assertEquals(ActiveSinks.TDM_A2H_SLOT23, pass.activeSink)
        assertFalse(pass.fallbackActive)
        assertEquals(130.0f, pass.f0Hz, 1e-3f)
        assertTrue(pass.alsaRestored)

        val fbJson = """
            {"ok":true,"active_sink":"fallback_owt_pwle","fallback_active":true,"fallback_reason":"I2SOUT4 unclocked","vibe_state_peak":1,"alsa_restored":true}
        """.trimIndent()
        val fb = StateJsonParser.parseDspTestResult(fbJson)
        assertNotNull(fb)
        assertTrue(fb!!.fallbackActive)
        assertEquals(ActiveSinks.FALLBACK_OWT_PWLE, fb.activeSink)
        assertEquals("I2SOUT4 unclocked", fb.fallbackReason)
    }

    @Test
    fun tapSyncMathMatchesAutoCodecTableAndOutlierRejectedMedian() {
        assertEquals(25, TapSyncMath.defaultDelayForCodec("LC3"))
        assertEquals(35, TapSyncMath.defaultDelayForCodec("aptX-LL"))
        assertEquals(45, TapSyncMath.defaultDelayForCodec("LHDC_LL"))
        assertEquals(65, TapSyncMath.defaultDelayForCodec("aptX Adaptive"))
        assertEquals(80, TapSyncMath.defaultDelayForCodec("MIHC"))
        assertEquals(100, TapSyncMath.defaultDelayForCodec("APTX"))
        assertEquals(120, TapSyncMath.defaultDelayForCodec("LHDC"))
        assertEquals(155, TapSyncMath.defaultDelayForCodec("APTX_HD"))
        assertEquals(160, TapSyncMath.defaultDelayForCodec("AAC"))
        assertEquals(190, TapSyncMath.defaultDelayForCodec("SBC"))
        assertEquals(240, TapSyncMath.defaultDelayForCodec("LDAC"))
        assertNull(TapSyncMath.defaultDelayForCodec("UNKNOWN_CODEC"))

        // Per-device override takes precedence over codec auto table
        val btCfg = BluetoothRouteConfig(
            enabled = true,
            autoCodecCompensation = true,
            latencyOffsetMs = 160,
            deviceOffsets = mapOf("AirPods 5" to 142),
        )
        assertEquals(142, TapSyncMath.effectiveBluetoothDelayMs(btCfg, "AAC", "AirPods 5"))
        assertEquals(240, TapSyncMath.effectiveBluetoothDelayMs(btCfg, "LDAC", "Sony XM5"))
        assertEquals(160, TapSyncMath.effectiveBluetoothDelayMs(btCfg.copy(autoCodecCompensation = false), "LDAC", "Sony XM5"))

        // Tap-Sync outlier-rejected median: true BT latency = 170ms on a 600ms beat grid, with 1 wild outlier (490ms)
        val origin = 10_000L
        val taps = listOf(
            origin + 168L,
            origin + 600L + 174L,
            origin + 1200L + 165L,
            origin + 1800L + 490L, // wild distraction tap -> rejected!
            origin + 2400L + 172L,
            origin + 3000L + 171L,
        )
        val res = TapSyncMath.computeCalibration(origin, taps, beatIntervalMs = 600L, baseOffsetMs = 0)
        assertEquals(6, res.sampleCount)
        assertEquals(5, res.acceptedCount)
        assertTrue("Expected median near 171ms, got ${res.recommendedOffsetMs}", res.recommendedOffsetMs in 168..174)
        assertTrue(res.confident)
    }

    @Test
    fun poolBudgetAndOptimisticStateAndShellFramerWorkCleanly() {
        val twoApps = listOf(
            WhitelistEntry("com.kugou.android", enabled = true),
            WhitelistEntry("com.tencent.qqmusic", enabled = true),
            WhitelistEntry("com.disabled.app", enabled = false),
        )
        assertEquals(38, PoolBudget.bytesUsed(twoApps))
        assertTrue(PoolBudget.canFit(twoApps, 624))
        assertFalse(PoolBudget.isValidPackageName("com.bad;rm -rf /"))

        val snap = StateJsonParser.parseStateSnapshot(fullV3StateJson)!!
        var sync = OptimisticSyncState().onSnapshotReceived(snap)
        assertTrue(sync.isVerified)
        sync = sync.withOptimisticDsp(DspConfig(sinkPolicy = DspSinkPolicies.INPUT_FF, gainScale = 1.5f))
        assertTrue(sync.isApplying)
        assertEquals(DspSinkPolicies.INPUT_FF, sync.effectiveDsp.sinkPolicy)
        sync = sync.revertPending()
        assertEquals(DspSinkPolicies.AUTO, sync.effectiveDsp.sinkPolicy)

        assertEquals(RootAccessStatus.CONFLICT, RootClient.classifyExitStatus(73, "", "", true))
        assertEquals(RootAccessStatus.CAPACITY_EXCEEDED, RootClient.classifyExitStatus(79, "", "", true))

        val tok = "__A2H_EOC_v3_1__"
        val read = RootShellFramer.readUntilSentinel(
            BufferedReader(StringReader("{\"schema\":3}\n$tok:0\n")),
            token = tok,
            expectExitCode = true,
            maxChars = 1024,
        )
        assertTrue(read.sentinelFound)
        assertEquals(0, read.exitCode)
        assertEquals("{\"schema\":3}", read.text)

        val ring = ResonanceRippleRingBuffer(capacity = 8, maxAgeSec = 2.45f)
        ring.spawn(0.4f, 0.5f, 1.0f)
        assertEquals(1, ring.activeCount())
        ring.advance(2.50f)
        assertEquals(0, ring.activeCount())

        // 6-tier high-refresh-rate unified ambient+ripple pacing & monotonic phase invariants
        assertEquals(listOf(30, 45, 60, 90, 120, 144), AppearancePreferences.RIPPLE_FPS_TIERS)
        assertEquals(-1L, resonanceFramePeriodNs(0))
        assertEquals(-1L, resonanceFrameGateNs(0))
        assertEquals(16_666_666L, resonanceFramePeriodNs(60))
        assertTrue(resonanceFrameGateNs(120) in 6_500_000L..7_000_000L)
        assertTrue(resonanceFrameGateNs(144) in 5_200_000L..5_600_000L)
        assertFalse(shouldAnimateResonance(ResonanceVisualMode.GLOBAL, hasRipples = false, effectiveFps = 0))
        assertFalse(shouldAnimateResonance(ResonanceVisualMode.GLOBAL, hasRipples = true, effectiveFps = 0))
        assertFalse(shouldAnimateResonance(ResonanceVisualMode.IDLE, hasRipples = false, effectiveFps = 0))
        // Unified ambient + ripple clock: when effectiveFps > 0, BOTH ambient waves & tap ripples animate together!
        assertTrue(shouldAnimateResonance(ResonanceVisualMode.IDLE, hasRipples = false, effectiveFps = 60))
        assertTrue(shouldAnimateResonance(ResonanceVisualMode.ERROR, hasRipples = false, effectiveFps = 90))
        assertTrue(shouldAnimateResonance(ResonanceVisualMode.IDLE, hasRipples = true, effectiveFps = 120))
        assertTrue(shouldAnimateResonance(ResonanceVisualMode.WHITELIST, hasRipples = false, effectiveFps = 60))
        assertTrue(shouldAnimateResonance(ResonanceVisualMode.APPLYING, hasRipples = false, effectiveFps = 144))

        // Phase strictly advances even when energy suddenly drops from 1.0 -> 0.1 (no rewind bug!)
        val p1 = advanceResonancePhase(12.0f, 0.016f, resonancePhaseSpeed(ResonanceVisualMode.GLOBAL, 1.0f))
        val p2 = advanceResonancePhase(p1, 0.016f, resonancePhaseSpeed(ResonanceVisualMode.GLOBAL, 0.1f))
        assertTrue(p1 > 12.0f)
        assertTrue(p2 > p1)
        // Clamps huge dt spikes after background resume to <= 50 ms
        val pSpike = advanceResonancePhase(0f, 5.0f, 1.0f)
        assertEquals(0.05f, pSpike, 1e-4f)

        val prefs = AppearancePreferences()
        assertFalse(prefs.monet)
        assertFalse(prefs.showDiagnostics)
        assertTrue(prefs.rippleEnabled)
        assertEquals(60, prefs.rippleFps)
        assertEquals(60, prefs.effectiveRippleFps)
        assertEquals(0, prefs.copy(rippleEnabled = false).effectiveRippleFps)
        assertEquals(0, prefs.copy(reduceMotion = true).effectiveRippleFps)
        assertEquals(120, AppearancePreferences.sanitizeRippleFps(118))
        assertEquals(60, AppearancePreferences.sanitizeRippleFps(-5))
        // Clean non-overloaded seed indexing: -2=custom_bg, -1=wallpaper, 0..5=curated presets
        assertEquals(0, prefs.effectiveCuratedPresetIndex)
        assertEquals("blue", resolveCuratedPreset(0).key)
        assertEquals("teal", resolveCuratedPreset(1).key)
        assertEquals("titanium", resolveCuratedPreset(5).key)
        assertEquals("blue", resolveCuratedPreset(AppearancePreferences.ACCENT_SEED_WALLPAPER).key)
        assertTrue(prefs.predictiveBack)
        assertEquals(GlassIntensity.STANDARD, prefs.glassIntensity)
        assertEquals(6, CuratedAccentPresets.size)
        assertTrue(deriveHarmonicColor(Color(0xFF256EF0), -28f, isDark = false).toOkLch().c > 15f)
        assertEquals("3.0.0", cleanDisplayVersion("3.0.0-full"))
        assertEquals("3.0.0", cleanDisplayVersion("v3.0.0-FULL"))
    }

    @Test
    fun resolvesL3IsolationTriStateWithoutFalseIdleFailures() {
        // Explicit `cs35l43_state` contract ("pass" | "standby" | "fail")
        assertEquals(
            IsolationTriState.PASS,
            L3AlsaLeaseDiagnostics(cs35l43State = "pass", leaseHeld = false, cs35l43ChecksPassed = 12).resolveIsolationState(),
        )
        assertEquals(
            IsolationTriState.STANDBY,
            L3AlsaLeaseDiagnostics(cs35l43State = "standby", leaseHeld = false, cs35l43IsolationOk = false, cs35l43ChecksPassed = 0).resolveIsolationState(),
        )
        assertEquals(
            IsolationTriState.FAIL,
            L3AlsaLeaseDiagnostics(cs35l43State = "fail", leaseHeld = false, cs35l43ChecksPassed = 11, cs35l43FailedControl = "CS35L43L ASP1 RX1").resolveIsolationState(),
        )

        // Legacy fallback when `cs35l43_state` is absent/blank:
        // Unchecked idle (!leaseHeld, 0/12, no failed control) MUST resolve to STANDBY (never false FAIL!)
        assertEquals(
            IsolationTriState.STANDBY,
            L3AlsaLeaseDiagnostics(leaseHeld = false, cs35l43IsolationOk = false, cs35l43ChecksPassed = 0, cs35l43ChecksTotal = 12, cs35l43FailedControl = "").resolveIsolationState(),
        )
        assertEquals(
            IsolationTriState.PASS,
            L3AlsaLeaseDiagnostics(leaseHeld = true, cs35l43IsolationOk = true, cs35l43ChecksPassed = 12, cs35l43ChecksTotal = 12).resolveIsolationState(),
        )
        assertEquals(
            IsolationTriState.FAIL,
            L3AlsaLeaseDiagnostics(leaseHeld = true, cs35l43IsolationOk = false, cs35l43ChecksPassed = 10, cs35l43ChecksTotal = 12).resolveIsolationState(),
        )
        assertEquals(
            IsolationTriState.FAIL,
            L3AlsaLeaseDiagnostics(leaseHeld = false, cs35l43IsolationOk = false, cs35l43ChecksPassed = 11, cs35l43ChecksTotal = 12).resolveIsolationState(),
        )
        assertEquals(
            IsolationTriState.FAIL,
            L3AlsaLeaseDiagnostics(leaseHeld = false, cs35l43IsolationOk = false, cs35l43ChecksPassed = 0, cs35l43FailedControl = "AMP_CH3").resolveIsolationState(),
        )

        // Wire JSON parsing for additive `cs35l43_state` and `usb_hires_direct`
        val wireJson = fullV3StateJson
            .replace("\"usb_device\": \"\",", "\"usb_device\": \"FiiO KA13\", \"usb_hires_direct\": true,")
            .replace("\"cs35l43_isolation_ok\": true,", "\"cs35l43_state\": \"standby\", \"cs35l43_isolation_ok\": false,")
        val parsed = StateJsonParser.parseStateSnapshot(wireJson)!!
        assertTrue(parsed.playback.usbHiresDirect)
        assertEquals("FiiO KA13", parsed.playback.usbDevice)
        assertEquals("standby", parsed.diagnostics.l3AlsaLease.cs35l43State)
        assertEquals(IsolationTriState.STANDBY, parsed.diagnostics.l3AlsaLease.resolveIsolationState())
    }

    @Test
    fun telemetryHonestyNeverColorsStoppedGreenOrFakesBtStockA2h() {
        val base = StateJsonParser.parseStateSnapshot(fullV3StateJson)!!

        // 1. Live Path 2 TDM RUNNING -> green LIVE; fallback RUNNING -> WARNING
        val liveBadge = TelemetryHonesty.resolveHardwarePcmBadge(base)
        assertEquals("RUNNING", liveBadge.label)
        assertEquals(HardwareBadgeTone.LIVE, liveBadge.tone)

        val fbRunning = base.copy(
            diagnostics = base.diagnostics.copy(
                l4PcmLive = base.diagnostics.l4PcmLive.copy(fallbackActive = true),
            ),
        )
        assertEquals(HardwareBadgeTone.WARNING, TelemetryHonesty.resolveHardwarePcmBadge(fbRunning).tone)

        // 2. BT A2DP paused with STOPPED PCM AND stale hardware.hapticsSource="A2H"
        //    MUST NEVER show green LIVE or speaker STOCK A2H!
        val btPausedStale = base.copy(
            hardware = base.hardware.copy(hapticsSource = "A2H"),
            playback = base.playback.copy(activeRoute = "bluetooth_a2dp", playing = false, btCodec = "AAC"),
            diagnostics = base.diagnostics.copy(
                l2Policy = base.diagnostics.l2Policy.copy(activePath = ActivePaths.NONE, blockReason = "BLUETOOTH_IDLE"),
                l4PcmLive = base.diagnostics.l4PcmLive.copy(activeSink = ActiveSinks.NONE, pcmState = "STOPPED"),
            ),
        )
        assertFalse(TelemetryHonesty.isSpeakerStockA2hLive(btPausedStale))
        val btBadge = TelemetryHonesty.resolveHardwarePcmBadge(btPausedStale)
        assertEquals("STOPPED", btBadge.label)
        assertEquals(HardwareBadgeTone.NEUTRAL, btBadge.tone)

        // 3. USB paused with STOPPED PCM AND stale hapticsSource="A2H" -> NEUTRAL
        val usbPausedStale = btPausedStale.copy(
            playback = btPausedStale.playback.copy(activeRoute = "usb", playing = false),
        )
        assertFalse(TelemetryHonesty.isSpeakerStockA2hLive(usbPausedStale))
        assertEquals(HardwareBadgeTone.NEUTRAL, TelemetryHonesty.resolveHardwarePcmBadge(usbPausedStale).tone)

        // 4. Speaker idle (not playing) with STOPPED PCM and stale hapticsSource="A2H" -> NEUTRAL
        val spkIdleStale = base.copy(
            hardware = base.hardware.copy(hapticsSource = "A2H"),
            playback = base.playback.copy(activeRoute = "speaker", playing = false),
            diagnostics = base.diagnostics.copy(
                l2Policy = base.diagnostics.l2Policy.copy(activePath = ActivePaths.NONE),
                l4PcmLive = base.diagnostics.l4PcmLive.copy(activeSink = ActiveSinks.NONE, pcmState = "STOPPED"),
            ),
        )
        assertFalse(TelemetryHonesty.isSpeakerStockA2hLive(spkIdleStale))
        assertEquals(HardwareBadgeTone.NEUTRAL, TelemetryHonesty.resolveHardwarePcmBadge(spkIdleStale).tone)

        // 5. Genuine live speaker Path 1 stock A2H -> STOCK A2H (LIVE)
        val spkLive = base.copy(
            hardware = base.hardware.copy(hapticsSource = "A2H"),
            playback = base.playback.copy(activeRoute = "speaker", playing = true),
            diagnostics = base.diagnostics.copy(
                l2Policy = base.diagnostics.l2Policy.copy(activePath = ActivePaths.PATH1_SPEAKER_FAST),
                l4PcmLive = base.diagnostics.l4PcmLive.copy(activeSink = ActiveSinks.STOCK_SPEAKER_A2H, pcmState = "CLOSED"),
            ),
        )
        assertTrue(TelemetryHonesty.isSpeakerStockA2hLive(spkLive))
        val spkBadge = TelemetryHonesty.resolveHardwarePcmBadge(spkLive)
        assertEquals("STOCK A2H", spkBadge.label)
        assertEquals(HardwareBadgeTone.LIVE, spkBadge.tone)

        // 6. Standby route labels
        assertEquals("蓝牙待机", TelemetryHonesty.standbyBadgeForRoute("bluetooth_a2dp"))
        assertEquals("蓝牙待机", TelemetryHonesty.standbyBadgeForRoute("bluetooth_ble"))
        assertEquals("USB 待机", TelemetryHonesty.standbyBadgeForRoute("usb"))
        assertEquals("外放待机", TelemetryHonesty.standbyBadgeForRoute("speaker"))
        // 7. Native `a2h_dsp --dsp-test` keys (`sink`, `max_vibe_state`, `write_errno`) + failure formatting
        val nativeFailJson = """
            {"ok":false,"sink":"tdm_a2h_slot23","fallback_active":false,"fallback_reason":"","f0_hz":130.00,"duration_ms":300,"submitted_frames":2160,"played_frames":320,"appl_ptr":2160,"hw_ptr":320,"hw_advanced":true,"xrun_count":0,"max_vibe_state":1,"pcm_state":"RUNNING","alsa_restored":true,"write_errno":125}
        """.trimIndent()
        val nativeFail = StateJsonParser.parseDspTestResult(nativeFailJson)
        assertNotNull(nativeFail)
        assertFalse(nativeFail!!.ok)
        assertEquals(ActiveSinks.TDM_A2H_SLOT23, nativeFail.activeSink)
        assertEquals(1, nativeFail.vibeStatePeak)
        assertEquals(125, nativeFail.writeErrno)
        assertEquals(2160L, nativeFail.submittedFrames)
        assertEquals(320L, nativeFail.playedFrames)
        assertTrue(nativeFail.hwAdvanced)
        assertTrue(
            TelemetryHonesty.formatDspTestFailureReason(nativeFail, null, "", 1).contains("ECANCELED"),
        )

        // 8. Honest `isSpeakerStockA2hLive`: NEVER true if live `hapticsSource` is `Off`!
        val spkFalseStock = spkLive.copy(
            hardware = spkLive.hardware.copy(hapticsSource = "Off"),
            diagnostics = spkLive.diagnostics.copy(
                l3AlsaLease = spkLive.diagnostics.l3AlsaLease.copy(hapticsSource = "Off"),
            ),
        )
        assertFalse(TelemetryHonesty.isSpeakerStockA2hLive(spkFalseStock))

        // 9. L2 concise Chinese policy pills (never leaks raw `path1_speaker_fast` into header!)
        assertEquals("原厂待命", TelemetryHonesty.resolveL2PolicyBadge(L2PolicyDiagnostics(activePath = ActivePaths.PATH1_SPEAKER_FAST), isStockLive = false, isPath2Live = false).label)
        assertEquals("原厂直通", TelemetryHonesty.resolveL2PolicyBadge(L2PolicyDiagnostics(activePath = ActivePaths.PATH1_SPEAKER_FAST), isStockLive = true, isPath2Live = false).label)
        assertEquals("独立 DSP", TelemetryHonesty.resolveL2PolicyBadge(L2PolicyDiagnostics(activePath = ActivePaths.PATH2_ISOLATED_DSP), isStockLive = false, isPath2Live = true).label)
        assertEquals("DSP 待命", TelemetryHonesty.resolveL2PolicyBadge(L2PolicyDiagnostics(activePath = ActivePaths.PATH2_ISOLATED_DSP), isStockLive = false, isPath2Live = false).label)
        assertEquals("自动让位", TelemetryHonesty.resolveL2PolicyBadge(L2PolicyDiagnostics(activePath = ActivePaths.PAUSE_GATE), isStockLive = false, isPath2Live = false).label)
        assertEquals("通话护体", TelemetryHonesty.resolveL2PolicyBadge(L2PolicyDiagnostics(callBlocked = true), isStockLive = false, isPath2Live = false).label)
        assertEquals("系统未开", TelemetryHonesty.resolveL2PolicyBadge(L2PolicyDiagnostics(activePath = ActivePaths.BLOCKED_SETTING), isStockLive = false, isPath2Live = false).label)
        assertEquals("待机", TelemetryHonesty.resolveL2PolicyBadge(L2PolicyDiagnostics(activePath = ActivePaths.NONE), isStockLive = false, isPath2Live = false).label)

        // 10. Tab-scoped banner isolation
        val diagBanner = BannerNotice(tone = BannerTone.ERROR, title = "fail", scope = MainTab.DIAGNOSTICS)
        assertTrue(diagBanner.isVisibleOn(MainTab.DIAGNOSTICS))
        assertFalse(diagBanner.isVisibleOn(MainTab.HOME))
        val globalBanner = BannerNotice(tone = BannerTone.WARNING, title = "global")
        assertTrue(globalBanner.isVisibleOn(MainTab.HOME))
        assertTrue(globalBanner.isVisibleOn(MainTab.SETTINGS))
    }

    @Test
    fun allSixCuratedLightAndOledDarkPalettesPassWcagAa() {
        for (preset in CuratedAccentPresets) {
            val light = curatedLightColorScheme(preset)
            assertTrue("${preset.key} light onPrimary/primary", wcagContrastRatio(light.onPrimary, light.primary) >= 4.5f)
            assertTrue("${preset.key} light primary/card", wcagContrastRatio(light.primary, light.surfaceContainer) >= 4.5f)
            assertTrue("${preset.key} light onTertiary/tertiary", wcagContrastRatio(light.onTertiaryContainer, light.tertiaryContainer) >= 4.5f)
            assertTrue("${preset.key} light sliderKeyPointForeground/primary", wcagContrastRatio(light.sliderKeyPointForeground, light.primary) >= 4.5f)
            assertEquals(AcousticNeutralTokens.LightSurface, light.surface)

            val dark = curatedDarkColorScheme(preset)
            assertEquals(Color.Black, dark.surface) // True OLED pure black canvas
            assertEquals(AcousticNeutralTokens.DarkCard, dark.surfaceContainer)
            assertTrue("${preset.key} dark onPrimary/primary (Switch knob!)", wcagContrastRatio(dark.onPrimary, dark.primary) >= 4.5f)
            assertTrue("${preset.key} dark primary/card", wcagContrastRatio(dark.primary, dark.surfaceContainer) >= 4.5f)
            assertTrue("${preset.key} dark onTertiary/tertiary", wcagContrastRatio(dark.onTertiaryContainer, dark.tertiaryContainer) >= 4.5f)
            assertTrue("${preset.key} dark sliderKeyPointForeground/primary", wcagContrastRatio(dark.sliderKeyPointForeground, dark.primary) >= 4.5f)
        }
        // Semantic pills & neutral inks (both light and OLED dark >= 4.5:1)
        assertTrue(wcagContrastRatio(AcousticNeutralTokens.LightInk1, AcousticNeutralTokens.LightCard) >= 4.5f)
        assertTrue(wcagContrastRatio(AcousticNeutralTokens.LightInk2, AcousticNeutralTokens.LightCard) >= 4.5f)
        assertTrue(wcagContrastRatio(AcousticNeutralTokens.LightInk3, AcousticNeutralTokens.LightCard) >= 4.5f)
        assertTrue(wcagContrastRatio(AcousticNeutralTokens.LightSmallTitle, AcousticNeutralTokens.LightSurface) >= 4.5f)
        assertTrue(wcagContrastRatio(AcousticNeutralTokens.DarkInk1, AcousticNeutralTokens.DarkCard) >= 4.5f)
        assertTrue(wcagContrastRatio(AcousticNeutralTokens.DarkInk2, AcousticNeutralTokens.DarkCard) >= 4.5f)
        assertTrue(wcagContrastRatio(AcousticNeutralTokens.DarkInk3, AcousticNeutralTokens.DarkCard) >= 4.5f)
        assertTrue(wcagContrastRatio(AcousticNeutralTokens.DarkSmallTitle, AcousticNeutralTokens.DarkSurface) >= 4.5f)
        assertTrue(wcagContrastRatio(AcousticNeutralTokens.LightSuccess, AcousticNeutralTokens.LightSuccessContainer) >= 4.5f)
        assertTrue(wcagContrastRatio(AcousticNeutralTokens.LightWarning, AcousticNeutralTokens.LightWarningContainer) >= 4.5f)
        assertTrue(wcagContrastRatio(AcousticNeutralTokens.LightError, AcousticNeutralTokens.LightErrorContainer) >= 4.5f)
        assertTrue(wcagContrastRatio(AcousticNeutralTokens.LightInfo, AcousticNeutralTokens.LightInfoContainer) >= 4.5f)
        assertTrue(wcagContrastRatio(AcousticNeutralTokens.DarkSuccess, AcousticNeutralTokens.DarkSuccessContainer) >= 4.5f)
        assertTrue(wcagContrastRatio(AcousticNeutralTokens.DarkWarning, AcousticNeutralTokens.DarkWarningContainer) >= 4.5f)
        assertTrue(wcagContrastRatio(AcousticNeutralTokens.DarkError, AcousticNeutralTokens.DarkErrorContainer) >= 4.5f)
        assertTrue(wcagContrastRatio(AcousticNeutralTokens.DarkInfo, AcousticNeutralTokens.DarkInfoContainer) >= 4.5f)
    }

    @Test
    fun openSourceLicensesHaveElevenCardsFiveTabsAndLosslessLegalReflow() {
        assertEquals(11, ThirdPartyComponents.size)
        assertEquals(5, LicenseTabs.size)
        assertEquals(listOf("组件署名", "GPL-3.0", "Apache", "MIT", "Lucide"), LicenseTabs.map { it.title })

        val ids = ThirdPartyComponents.map { it.id }.toSet()
        assertTrue("materialkolor" in ids)
        assertTrue("mikuray" in ids)
        assertTrue("magisk_installer" in ids)
        for (c in ThirdPartyComponents) {
            assertFalse("No visible Full branding in ${c.name}", c.name.contains("Full", ignoreCase = true))
            assertFalse("No raw pipe table in ${c.summary}", c.summary.contains("| --- |"))
            assertTrue(c.repoUrl.startsWith("https://"))
            c.linkedTabIndex?.let { idx ->
                assertTrue("Invalid linkedTabIndex $idx for ${c.id}", idx in LicenseTabs.indices)
            }
        }

        fun assetFile(name: String): File {
            val candidates = listOf(File("src/main/assets/$name"), File("app/src/main/assets/$name"))
            return candidates.first { it.isFile }
        }
        // Verify all 5 bundled license & notice assets exist, parse losslessly, and match R6 compliance spec
        for (tab in LicenseTabs) {
            val f = assetFile(tab.assetName)
            assertTrue("${tab.assetName} must be non-empty", f.length() > 200L)
        }
        val mitRaw = assetFile("MIT-MaterialKolor.txt").readText(StandardCharsets.UTF_8)
        assertTrue(mitRaw.contains("Copyright (c) Jordon de Hoog"))
        assertTrue(mitRaw.contains("com.materialkolor:material-color-utilities-android:5.0.1"))
        val mitBlocks = parseLegalDocument(mitRaw)
        assertTrue(mitBlocks.any { it.kind == LegalBlockKind.SECTION_HEADING && it.text == "MIT License" })
        assertTrue(mitBlocks.any { it.kind == LegalBlockKind.DISCLAIMER })

        val lucideRaw = assetFile("Lucide.txt").readText(StandardCharsets.UTF_8)
        val lucideBlocks = parseLegalDocument(lucideRaw)
        val featherList = lucideBlocks.firstOrNull { it.kind == LegalBlockKind.COLLAPSIBLE_LIST }
        assertNotNull("Lucide.txt must parse collapsible Feather icon list", featherList)
        assertEquals(115, featherList!!.items.size)

        val noticesRaw = assetFile("THIRD_PARTY_NOTICES.txt").readText(StandardCharsets.UTF_8)
        assertTrue(noticesRaw.contains("MaterialKolor"))
        assertTrue(noticesRaw.contains("MikuRay"))
        assertTrue(noticesRaw.contains("Magisk"))
        assertTrue(noticesRaw.contains("100% 纯开源分发"))
        assertTrue(noticesRaw.contains("商标与测试依赖声明"))
        assertFalse(noticesRaw.contains("default_custom_bg"))
        assertFalse(noticesRaw.contains("1708187102721"))
        assertTrue(noticesRaw.contains("JUnit 4.13.2"))
        assertFalse(noticesRaw.contains("A2HHook_Full"))

        val sample = """
                                GNU GENERAL PUBLIC LICENSE
                                   Version 3, 29 June 2007

                                        Preamble

              The GNU General Public License is a free, copyleft license for
            software and other kinds of works.

              0. Definitions.

              (a) First clause wrapped across
            two ASCII lines.

            THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES.

            ${(1..25).joinToString(", ") { "icon-$it" }}
        """.trimIndent()
        val blocks = parseLegalDocument(sample)
        assertEquals(LegalBlockKind.TITLE, blocks[0].kind)
        assertEquals("GNU GENERAL PUBLIC LICENSE", blocks[0].text)
        assertEquals("Version 3, 29 June 2007", blocks[0].secondaryText)
        assertTrue(blocks.any { it.kind == LegalBlockKind.SECTION_HEADING && it.text == "Preamble" })
        assertTrue(blocks.any { it.kind == LegalBlockKind.PROSE && it.text == "The GNU General Public License is a free, copyleft license for software and other kinds of works." })
        assertTrue(blocks.any { it.kind == LegalBlockKind.SECTION_HEADING && it.text == "0. Definitions." })
        assertTrue(blocks.any { it.kind == LegalBlockKind.SUB_CLAUSE && it.label == "(a)" && !it.text.contains('\n') })
        assertTrue(blocks.any { it.kind == LegalBlockKind.DISCLAIMER })
        val iconBlock = blocks.firstOrNull { it.kind == LegalBlockKind.COLLAPSIBLE_LIST }
        assertNotNull(iconBlock)
        assertEquals(25, iconBlock!!.items.size)

        val chunks = parseVerbatimChunks((1..50).joinToString("\n") { "line $it" }, linesPerChunk = 24)
        assertEquals(3, chunks.size)
    }

    @Test
    fun tabNavigationMathMorphIsC0ContinuousAndDefaultsToThreeTabs() {
        assertFalse(AppearancePreferences().showDiagnostics)
        assertEquals(
            listOf(MainTab.HOME, MainTab.APPS, MainTab.SETTINGS),
            TabNavigationMath.visibleTabs(showDiagnostics = false),
        )
        assertEquals(
            listOf(MainTab.HOME, MainTab.APPS, MainTab.DIAGNOSTICS, MainTab.SETTINGS),
            TabNavigationMath.visibleTabs(showDiagnostics = true),
        )
        assertEquals(MainTab.SETTINGS, TabNavigationMath.resolveTabAfterVisibilityChange(MainTab.DIAGNOSTICS, false))
        assertEquals(MainTab.SETTINGS, TabNavigationMath.resolveTabAfterVisibilityChange(MainTab.SETTINGS, false))
        assertEquals(MainTab.SETTINGS, TabNavigationMath.resolveTabAfterVisibilityChange(MainTab.SETTINGS, true))
        assertEquals(MainTab.APPS, TabNavigationMath.resolveTabAfterVisibilityChange(MainTab.APPS, false))

        // Exact C0 pixel-lock continuity for HOME (0), APPS (1), and SETTINGS (2 in 3-tab == 3 in 4-tab)
        val samples = listOf(0f, 0.15f, 0.37f, 0.5f, 0.82f, 1f)
        for (r in samples) {
            assertEquals(0f, TabNavigationMath.slotOffsetForMorph(0f, 3, r), 1e-5f)
            assertEquals(0f, TabNavigationMath.slotOffsetForMorph(0f, 4, r), 1e-5f)
            assertEquals(1f, TabNavigationMath.slotOffsetForMorph(1f, 3, r), 1e-5f)
            assertEquals(1f, TabNavigationMath.slotOffsetForMorph(1f, 4, r), 1e-5f)
            val s3 = TabNavigationMath.slotOffsetForMorph(2f, 3, r)
            val s4 = TabNavigationMath.slotOffsetForMorph(3f, 4, r)
            assertEquals("SETTINGS morph discontinuity at r=$r", 2f + r, s3, 1e-5f)
            assertEquals("SETTINGS morph discontinuity at r=$r", s3, s4, 1e-5f)
        }
    }

    @Test
    fun persistentRootShellReusesSingleSession() {
        val spawns = AtomicInteger(0)
        val shell = PersistentRootShell(processFactory = {
            spawns.incrementAndGet()
            FakeShellProcess()
        })
        val r1 = shell.execute("a2hctl status --json")
        val r2 = shell.execute("a2hctl toggle-bg")
        assertEquals(0, r1.exitCode)
        assertEquals(0, r2.exitCode)
        assertEquals(1, spawns.get())
        shell.closeWhenIdle()
        assertFalse(shell.isSessionAliveForTest())
    }

    @Test
    fun bug2MonetTogglePreservesStateAndSeedWithoutTabReset() {
        // Toggling Monet ON/OFF preserves user's selected curated seed (no surprise index-0 jump!)
        val initial = AppearancePreferences(monet = false, accentSeedIndex = 2, showDiagnostics = false)
        val monetOn = initial.copy(monet = true)
        val monetOff = monetOn.copy(monet = false)
        assertEquals(2, monetOn.accentSeedIndex)
        assertEquals("琥珀金", resolveAccentSeedLabel(monetOn))
        assertEquals("琥珀金", resolveAccentSeedLabel(monetOff))
        assertFalse(monetOn.usesWallpaperSeed)

        // Wallpaper seed is explicitly -1 (never overloaded with 0 = 澎湃蓝!)
        val wallpaperOn = monetOn.copy(accentSeedIndex = AppearancePreferences.ACCENT_SEED_WALLPAPER)
        assertTrue(wallpaperOn.usesWallpaperSeed)
        assertEquals("跟随壁纸", resolveAccentSeedLabel(wallpaperOn))
        // When Monet is turned back OFF, Settings logical tab & safe curated preset stay intact
        val wallpaperOff = wallpaperOn.copy(monet = false)
        assertFalse(wallpaperOff.usesWallpaperSeed)
        assertEquals("澎湃蓝", resolveAccentSeedLabel(wallpaperOff))
        assertEquals(MainTab.SETTINGS, TabNavigationMath.resolveTabAfterVisibilityChange(MainTab.SETTINGS, wallpaperOff.showDiagnostics))
    }

    @Test
    fun bug3FractionalFpsPacerAndDisplayModeSelection() {
        fun simulateEmittedFrames(targetFps: Int, panelHz: Int, durationSec: Double = 1.0): Int {
            val pacer = ResonanceFramePacer(targetFps)
            val vsyncStepNs = (1_000_000_000.0 / panelHz.toDouble()).toLong()
            val ticks = (panelHz * durationSec).toInt()
            var emitted = 0
            for (i in 0 until ticks) {
                val dt = pacer.onFrame(i * vsyncStepNs)
                if (dt >= 0f) emitted++
            }
            return emitted
        }

        // Exact fractional pacing: 90 FPS on 120 Hz MUST NOT collapse to 60 FPS!
        val fps90On120 = simulateEmittedFrames(targetFps = 90, panelHz = 120)
        assertTrue("Expected ~90 FPS on 120 Hz panel, got $fps90On120", fps90On120 in 88..92)

        // Exact fractional pacing: 45 FPS on 60 Hz MUST NOT collapse to 30 FPS!
        val fps45On60 = simulateEmittedFrames(targetFps = 45, panelHz = 60)
        assertTrue("Expected ~45 FPS on 60 Hz panel, got $fps45On60", fps45On60 in 44..46)

        // Exact native tiers: 30 / 60 / 120 on 120 Hz and 144 on 144 Hz
        assertTrue(simulateEmittedFrames(30, 120) in 29..31)
        assertTrue(simulateEmittedFrames(60, 120) in 59..61)
        assertTrue(simulateEmittedFrames(120, 120) in 118..121)
        assertTrue(simulateEmittedFrames(144, 144) in 142..145)
        assertEquals(0, simulateEmittedFrames(0, 120))

        // Stall catch-up: a 600 ms background stall clamps dt <= 50 ms without burst-emitting
        val stallPacer = ResonanceFramePacer(60)
        assertEquals(0f, stallPacer.onFrame(0L), 1e-6f)
        val dtAfterStall = stallPacer.onFrame(600_000_000L)
        assertEquals(0.05f, dtAfterStall, 1e-5f)
        assertEquals(-1f, stallPacer.onFrame(605_000_000L), 1e-6f)

        // Exact Redmi K80 Ultra Display Mode selection (filters by resolution & lowest rate >= target)
        val k80uModes = listOf(
            DisplayModeCandidate(modeId = 1, width = 1280, height = 2772, refreshRate = 60.0f),
            DisplayModeCandidate(modeId = 2, width = 1280, height = 2772, refreshRate = 144.00002f),
            DisplayModeCandidate(modeId = 3, width = 1280, height = 2772, refreshRate = 120.00001f),
            DisplayModeCandidate(modeId = 4, width = 1280, height = 2772, refreshRate = 90.0f),
            DisplayModeCandidate(modeId = 9, width = 1080, height = 2340, refreshRate = 144.0f),
        )
        assertEquals(1, selectPreferredDisplayMode(k80uModes, 1280, 2772, 30)?.modeId)
        assertEquals(1, selectPreferredDisplayMode(k80uModes, 1280, 2772, 60)?.modeId)
        assertEquals(4, selectPreferredDisplayMode(k80uModes, 1280, 2772, 90)?.modeId)
        assertEquals(3, selectPreferredDisplayMode(k80uModes, 1280, 2772, 120)?.modeId)
        assertEquals(2, selectPreferredDisplayMode(k80uModes, 1280, 2772, 144)?.modeId)
        assertNull(selectPreferredDisplayMode(k80uModes, 1280, 2772, 0))

        // Panel capped at 120 Hz gracefully falls back to 120 Hz when 144 FPS requested
        val modes120Max = k80uModes.filter { it.modeId != 2 && it.modeId != 9 }
        assertEquals(3, selectPreferredDisplayMode(modes120Max, 1280, 2772, 144)?.modeId)
    }

    @Test
    fun bug5MonetSeedParityAndPrimaryFamilyPills() {
        // Legacy accent_seed_index migration is lossless and eliminates index-0 overload
        assertEquals(0, AppearancePreferences.migrateLegacyAccentSeedIndex(0, monet = false, alreadyMigrated = false))
        assertEquals(AppearancePreferences.ACCENT_SEED_WALLPAPER, AppearancePreferences.migrateLegacyAccentSeedIndex(0, monet = true, alreadyMigrated = false))
        assertEquals(0, AppearancePreferences.migrateLegacyAccentSeedIndex(1, monet = true, alreadyMigrated = false))
        assertEquals(5, AppearancePreferences.migrateLegacyAccentSeedIndex(6, monet = false, alreadyMigrated = false))
        assertEquals(AppearancePreferences.ACCENT_SEED_WALLPAPER, AppearancePreferences.migrateLegacyAccentSeedIndex(-1, monet = true, alreadyMigrated = true))

        // Near-achromatic Titanium seed (#4B5563) stays Neutral instead of getting chroma-boosted to vivid blue
        val titaniumSeed = CuratedAccentPresets[5].seedColor
        assertEquals(ThemePaletteStyle.Neutral, effectiveMonetPaletteStyle(titaniumSeed, "tonal"))
        assertEquals(ThemePaletteStyle.Neutral, effectiveMonetPaletteStyle(titaniumSeed, "vibrant"))
        val blueSeed = CuratedAccentPresets[0].seedColor
        assertEquals(ThemePaletteStyle.TonalSpot, effectiveMonetPaletteStyle(blueSeed, "tonal"))
        assertEquals(ThemePaletteStyle.Vibrant, effectiveMonetPaletteStyle(blueSeed, "vibrant"))
        assertEquals(ThemePaletteStyle.Expressive, effectiveMonetPaletteStyle(blueSeed, "expressive"))

        // Harmonizing Monet scheme replaces MD3's +120° rotated tertiaryContainer with primary-family pills
        fun circularHueDelta(a: Float, b: Float): Float {
            val d = abs(a - b) % 360f
            return min(d, 360f - d)
        }
        val rawLightWithClashingTertiary = curatedLightColorScheme(CuratedAccentPresets[0]).copy(
            tertiaryContainer = Color(0xFFD9F2C2), // +120° off-hue green clash
            onTertiaryContainer = Color(0xFF1F4D0B),
        )
        val harmonizedLight = harmonizeMonetScheme(rawLightWithClashingTertiary, isDark = false)
        assertTrue(
            "Light Monet pill should stay in primary hue family",
            circularHueDelta(harmonizedLight.primary.toOkLch().h, harmonizedLight.onTertiaryContainer.toOkLch().h) <= 25f,
        )
        assertTrue(wcagContrastRatio(harmonizedLight.onTertiaryContainer, harmonizedLight.tertiaryContainer) >= 4.5f)
        assertTrue(wcagContrastRatio(harmonizedLight.onPrimary, harmonizedLight.primary) >= 4.5f)
        assertEquals(AcousticNeutralTokens.LightSwitchKnobOff, harmonizedLight.onSecondary)

        val rawDarkWithClashingTertiary = curatedDarkColorScheme(CuratedAccentPresets[2]).copy(
            tertiaryContainer = Color(0xFF1B3A28), // off-hue olive green clash on amber seed
            onTertiaryContainer = Color(0xFF9DF0B5),
        )
        val harmonizedDark = harmonizeMonetScheme(rawDarkWithClashingTertiary, isDark = true)
        assertEquals(Color.Black, harmonizedDark.surface) // True OLED #000000
        assertTrue(
            "Dark Monet pill should stay in primary hue family",
            circularHueDelta(harmonizedDark.primary.toOkLch().h, harmonizedDark.onTertiaryContainer.toOkLch().h) <= 25f,
        )
        assertTrue(wcagContrastRatio(harmonizedDark.onTertiaryContainer, harmonizedDark.tertiaryContainer) >= 4.5f)
        assertTrue(wcagContrastRatio(harmonizedDark.onPrimary, harmonizedDark.primary) >= 4.5f)
        assertEquals(AcousticNeutralTokens.DarkSwitchKnobOff, harmonizedDark.onSecondary)

        // Custom-BG seed synthesizer passes WCAG-AA across diverse hues
        for (seed in listOf(Color(0xFFE03E52), Color(0xFF1F9D55), Color(0xFF2B6CB0), Color(0xFFD69E2E), Color(0xFF4B5563))) {
            val synthesized = curatedPresetFromSeedColor(seed)
            val l = curatedLightColorScheme(synthesized)
            val d = curatedDarkColorScheme(synthesized)
            assertTrue(wcagContrastRatio(l.onPrimary, l.primary) >= 4.5f)
            assertTrue(wcagContrastRatio(l.onTertiaryContainer, l.tertiaryContainer) >= 4.5f)
            assertTrue(wcagContrastRatio(d.onPrimary, d.primary) >= 4.5f)
            assertTrue(wcagContrastRatio(d.onTertiaryContainer, d.tertiaryContainer) >= 4.5f)
            assertEquals(Color.Black, d.surface)
        }
    }

    @Test
    fun dampedDragReleaseResetsVelocityAndElasticPhysicsStaysBounded() = runBlocking {
        val virtualClockNs = AtomicLong(0L)
        val testFrameClock = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
                val now = virtualClockNs.addAndGet(16_666_667L)
                return onFrame(now)
            }
        }
        val animScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + testFrameClock)
        try {
            val anim = DampedDragAnimation(
                animationScope = animScope,
                initialValue = 0f,
                valueRange = 0f..2f,
                visibilityThreshold = 0.001f,
                initialScale = 1f,
                pressedScale = 78f / 56f,
                onDragStarted = {},
                onDragStopped = {},
                onDrag = { _, _ -> },
                awaitFrameFn = {},
            )
            // Inject non-zero velocity as happens mid-drag, then release
            anim.setVelocityForTest(16.0f)
            assertTrue(anim.velocity > 10f)
            anim.release()
            anim.awaitReleaseForTest()
            assertEquals("Velocity MUST settle back to 0f on release!", 0f, anim.velocity, 0.05f)
            assertEquals(0f, anim.pressProgress, 0.01f)
            assertEquals(1f, anim.scaleX, 0.01f)
            assertEquals(1f, anim.scaleY, 0.01f)
        } finally {
            animScope.cancel()
        }

        // R4 unbounded-feel hyperbolic 2D ElasticBarPhysics symmetry, zero-wall progression & Poisson jelly stretch
        val density = 3f // 480 dpi
        assertEquals(0f, ElasticBarPhysics.panelOffsetX(0f, density), 1e-5f)
        assertEquals(0f, ElasticBarPhysics.panelOffsetY(0f, density), 1e-5f)
        val x80 = ElasticBarPhysics.panelOffsetX(80f * density, density)
        val x200 = ElasticBarPhysics.panelOffsetX(200f * density, density)
        val x360 = ElasticBarPhysics.panelOffsetX(360f * density, density)
        val x600 = ElasticBarPhysics.panelOffsetX(600f * density, density)
        val negX200 = ElasticBarPhysics.panelOffsetX(-200f * density, density)
        assertEquals(-x200, negX200, 1e-4f)
        assertTrue("Expected strictly progressive X pull without early brick wall", x80 < x200 && x200 < x360 && x360 < x600)
        assertTrue(x600 <= ElasticBarPhysics.X_SAFE_CAP_DP * density + 0.01f)

        val yUp80 = ElasticBarPhysics.panelOffsetY(-80f * density, density)
        val yUp360 = ElasticBarPhysics.panelOffsetY(-360f * density, density)
        val yUpExtreme = ElasticBarPhysics.panelOffsetY(-6000f * density, density)
        val yDownExtreme = ElasticBarPhysics.panelOffsetY(6000f * density, density)
        assertTrue("Upward Y travel should progress smoothly", yUp360 < yUp80 && yUp80 < 0f)
        assertEquals(-ElasticBarPhysics.Y_UP_SAFE_CAP_DP * density, yUpExtreme, 0.05f)
        assertEquals(ElasticBarPhysics.Y_DOWN_SAFE_CAP_DP * density, yDownExtreme, 0.05f)

        // Poisson-coupled 2D liquid jelly stretch (pulling X stretches X and slims Y; pulling Y stretches Y and slims X)
        val restPress = ElasticBarPhysics.jellyScale2D(1f, 1.055f, 0f, 0f, 900f, 192f)
        val pullX = ElasticBarPhysics.jellyScale2D(1f, 1.055f, 600f, 0f, 900f, 192f)
        val pullY = ElasticBarPhysics.jellyScale2D(1f, 1.055f, 0f, -600f, 900f, 192f)
        assertTrue("Pulling X stretches X", pullX.scaleX > restPress.scaleX && pullX.scaleX <= ElasticBarPhysics.MAX_JELLY_SCALE_X)
        assertTrue("Pulling X slims Y (Poisson)", pullX.scaleY < restPress.scaleY && pullX.scaleY >= ElasticBarPhysics.MIN_JELLY_SCALE_Y)
        assertTrue("Pulling Y stretches Y", pullY.scaleY > restPress.scaleY && pullY.scaleY <= ElasticBarPhysics.MAX_JELLY_SCALE_Y)
        assertTrue("Pulling Y slims X (Poisson)", pullY.scaleX < restPress.scaleX && pullY.scaleX >= ElasticBarPhysics.MIN_JELLY_SCALE_X)
        val unpressed = ElasticBarPhysics.jellyScale2D(0f, 1.055f, 600f, -600f, 900f, 192f)
        assertEquals(1f, unpressed.scaleX, 1e-5f)
        assertEquals(1f, unpressed.scaleY, 1e-5f)

        // Vertical play pull locks tab index; horizontal scrub switches normally
        assertTrue(ElasticBarPhysics.isVerticalPlayPull(12f, -220f, 300f, 168f))
        assertFalse(ElasticBarPhysics.isVerticalPlayPull(180f, -220f, 300f, 168f))
        assertFalse(ElasticBarPhysics.isVerticalPlayPull(12f, -60f, 300f, 168f))
    }

    @Test
    fun customBackgroundPrefsAndDominantColorExtraction() {
        // Preferences sanitization (0..24 dp smooth range + 4 detents)
        assertEquals(0, AppearancePreferences.sanitizeCustomBgBlurDp(-10))
        assertEquals(5, AppearancePreferences.sanitizeCustomBgBlurDp(5))
        assertEquals(14, AppearancePreferences.sanitizeCustomBgBlurDp(14))
        assertEquals(24, AppearancePreferences.sanitizeCustomBgBlurDp(99))
        assertEquals(0.85f, AppearancePreferences.sanitizeCustomBgScrimAlpha(1.5f), 1e-5f)
        assertEquals(0.0f, AppearancePreferences.sanitizeCustomBgScrimAlpha(-0.2f), 1e-5f)
        assertEquals(0.45f, AppearancePreferences.sanitizeCustomBgCardAlpha(0.1f), 1e-5f)
        assertEquals(0.96f, AppearancePreferences.sanitizeCustomBgCardAlpha(1.2f), 1e-5f)

        val bgPrefs = AppearancePreferences(
            customBgEnabled = true,
            customBgAccentArgb = 0xFFE5534B.toInt(),
            accentSeedIndex = AppearancePreferences.ACCENT_SEED_CUSTOM_BG,
        )
        assertTrue(bgPrefs.hasCustomBgAccent)
        assertTrue(bgPrefs.usesCustomBgSeed)
        assertEquals("背景取色", resolveAccentSeedLabel(bgPrefs))

        // Aspect-preserving downsample bounds <= 1440 x 3168 (never upscales small inputs)
        val (dw, dh) = CustomBackgroundManager.computeScaledDimensions(2160, 4800)
        assertTrue("Expected short edge <= 1440, got $dw", dw <= CustomBackgroundManager.MAX_SHORT_EDGE)
        assertTrue("Expected long edge <= 3168, got $dh", dh <= CustomBackgroundManager.MAX_LONG_EDGE)
        assertEquals(2160f / 4800f, dw.toFloat() / dh.toFloat(), 0.01f)
        assertEquals(800 to 600, CustomBackgroundManager.computeScaledDimensions(800, 600))

        // Pure-Kotlin center-weighted dominant color extraction & Rec.709 mean luminance
        val w = 32
        val h = 32
        val crimsonPixels = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            if (x in 6..25 && y in 6..25) 0xFFD9304F.toInt() else 0xFF14161A.toInt()
        }
        val crimsonHue = Color(CustomBackgroundManager.extractDominantAccentArgb(crimsonPixels, w, h)).toOkLch().h
        assertTrue("Expected red/crimson hue, got $crimsonHue", crimsonHue < 45f || crimsonHue > 325f)

        val emeraldPixels = IntArray(w * h) { 0xFF1A9E66.toInt() }
        val emeraldHue = Color(CustomBackgroundManager.extractDominantAccentArgb(emeraldPixels, w, h)).toOkLch().h
        assertTrue("Expected emerald/teal hue, got $emeraldHue", emeraldHue in 125f..195f)

        val monoPixels = IntArray(w * h) { 0xFF888888.toInt() }
        assertEquals(
            CustomBackgroundManager.FALLBACK_NEUTRAL_ARGB,
            CustomBackgroundManager.extractDominantAccentArgb(monoPixels, w, h),
        )
        assertEquals(1f, CustomBackgroundManager.computeMeanLuminance(IntArray(16) { 0xFFFFFFFF.toInt() }, 4, 4), 1e-4f)
        assertEquals(0f, CustomBackgroundManager.computeMeanLuminance(IntArray(16) { 0xFF000000.toInt() }, 4, 4), 1e-4f)
        assertTrue(CustomBackgroundManager.computeMeanLuminance(monoPixels, w, h) in 0.50f..0.56f)
    }

    @Test
    fun r7PureCanvasDefaultsZeroDefaultWallpaperAssetAndUpgradeMigration() {
        // 1. ZERO bundled default_custom_bg.webp asset anywhere in src/main/assets/
        val assetDirs = listOf(File("src/main/assets"), File("app/src/main/assets"))
        val assetsDir = assetDirs.firstOrNull { it.isDirectory }
        assertNotNull("src/main/assets directory must exist", assetsDir)
        assertFalse(
            "Bundled default_custom_bg.webp MUST be completely deleted",
            File(assetsDir, "default_custom_bg.webp").exists(),
        )
        val mainSrcDir = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        val strayWallpaperFiles = mainSrcDir.walkTopDown()
            .filter { it.isFile && (it.name.contains("default_custom_bg", ignoreCase = true) || it.name.contains("1708187102721")) }
            .toList()
        assertTrue("No bundled default wallpaper file allowed in src/main: $strayWallpaperFiles", strayWallpaperFiles.isEmpty())

        // 2. Fresh install defaults: pure canvas (customBgEnabled=false), playback collapsed, fast scroller right, diagnostics hidden
        val defaults = AppearancePreferences()
        assertFalse(defaults.customBgEnabled)
        assertFalse(defaults.hasCustomBgAccent)
        assertFalse(defaults.usesCustomBgSeed)
        assertFalse(defaults.playbackCardExpanded)
        assertTrue(defaults.appsFastScrollerDockedRight)
        assertFalse(defaults.showDiagnostics)

        // 3. Clean R4–R6 upgrade migration: orphaned customBgEnabled=true WITHOUT user filesDir/custom_bg.webp auto-resets!
        val legacyNoMonet = AppearancePreferences(
            monet = false,
            accentSeedIndex = AppearancePreferences.ACCENT_SEED_CUSTOM_BG,
            customBgEnabled = true,
            customBgAccentArgb = 0xFF6E8ACF.toInt(),
            customBgAccentAlgoVer = 2,
            customBgPrevAccentSeedIndex = 0,
        )
        val migratedNoMonet = AppearancePreferences.reconcileCustomBgStorage(legacyNoMonet, hasUserBgFileOnDisk = false)
        assertFalse(migratedNoMonet.customBgEnabled)
        assertEquals(0, migratedNoMonet.customBgAccentArgb)
        assertEquals(0, migratedNoMonet.customBgAccentAlgoVer)
        assertEquals(0, migratedNoMonet.accentSeedIndex) // 澎湃蓝

        // Orphaned custom-BG with Monet ON and default backup normalizes cleanly to ACCENT_SEED_WALLPAPER (-1)
        val legacyMonetWallpaper = legacyNoMonet.copy(
            monet = true,
            customBgPrevAccentSeedIndex = 0,
        )
        val migratedMonet = AppearancePreferences.reconcileCustomBgStorage(legacyMonetWallpaper, hasUserBgFileOnDisk = false)
        assertFalse(migratedMonet.customBgEnabled)
        assertEquals(AppearancePreferences.ACCENT_SEED_WALLPAPER, migratedMonet.accentSeedIndex)

        // Orphaned custom-BG with saved non-zero curated preset (e.g. 琥珀金=2) restores exact curated preset
        val legacyCuratedBackup = legacyNoMonet.copy(
            monet = false,
            customBgPrevAccentSeedIndex = 2,
        )
        val migratedCurated = AppearancePreferences.reconcileCustomBgStorage(legacyCuratedBackup, hasUserBgFileOnDisk = false)
        assertFalse(migratedCurated.customBgEnabled)
        assertEquals(2, migratedCurated.accentSeedIndex)

        // Real user-picked filesDir/custom_bg.webp on disk is 100% preserved!
        val preservedUser = AppearancePreferences.reconcileCustomBgStorage(legacyNoMonet, hasUserBgFileOnDisk = true)
        assertTrue(preservedUser.customBgEnabled)
        assertEquals(AppearancePreferences.ACCENT_SEED_CUSTOM_BG, preservedUser.accentSeedIndex)
        assertEquals(0xFF6E8ACF.toInt(), preservedUser.customBgAccentArgb)

        // 4. Toggleable「提取主色」saves & restores prior (monet, accentSeedIndex) cleanly!
        val start = AppearancePreferences(
            monet = true,
            accentSeedIndex = 3,
            customBgEnabled = true,
            customBgAccentArgb = 0xFF7CC4FA.toInt(),
        )
        val extracted = AppearancePreferences.toggleCustomBgAccentExtraction(start)
        assertTrue(extracted.usesCustomBgSeed)
        assertEquals(AppearancePreferences.ACCENT_SEED_CUSTOM_BG, extracted.accentSeedIndex)
        assertEquals(3, extracted.customBgPrevAccentSeedIndex)
        assertTrue(extracted.customBgPrevMonet)

        // Clicking「已取主色 · 点击还原」a second time restores exact prior state!
        val restored = AppearancePreferences.toggleCustomBgAccentExtraction(extracted)
        assertFalse(restored.usesCustomBgSeed)
        assertEquals(3, restored.accentSeedIndex)
        assertTrue(restored.monet)

        // Disabling custom BG while extracted also restores saved wallpaper Monet seed!
        val fromWallpaper = AppearancePreferences(
            monet = true,
            accentSeedIndex = AppearancePreferences.ACCENT_SEED_WALLPAPER,
            customBgEnabled = true,
            customBgAccentArgb = 0xFF7CC4FA.toInt(),
        )
        val extractedFromWallpaper = AppearancePreferences.toggleCustomBgAccentExtraction(fromWallpaper)
        assertTrue(extractedFromWallpaper.usesCustomBgSeed)
        val disabledRestore = AppearancePreferences.restoreAccentAfterCustomBgDisabled(extractedFromWallpaper)
        assertEquals(AppearancePreferences.ACCENT_SEED_WALLPAPER, disabledRestore.accentSeedIndex)
        assertTrue(disabledRestore.monet)

        // 5. 4-detent labeled blur slider mapping (0/6/14/24 dp detents + smooth intermediates)
        assertEquals(0, AppearancePreferences.blurSliderPositionToDp(0f))
        assertEquals(6, AppearancePreferences.blurSliderPositionToDp(1f))
        assertEquals(14, AppearancePreferences.blurSliderPositionToDp(2f))
        assertEquals(24, AppearancePreferences.blurSliderPositionToDp(3f))
        assertEquals(3, AppearancePreferences.blurSliderPositionToDp(0.5f))
        assertEquals(10, AppearancePreferences.blurSliderPositionToDp(1.5f))
        assertEquals(19, AppearancePreferences.blurSliderPositionToDp(2.5f))
        assertEquals(0f, AppearancePreferences.blurDpToSliderPosition(0), 1e-4f)
        assertEquals(1f, AppearancePreferences.blurDpToSliderPosition(6), 1e-4f)
        assertEquals(2f, AppearancePreferences.blurDpToSliderPosition(14), 1e-4f)
        assertEquals(3f, AppearancePreferences.blurDpToSliderPosition(24), 1e-4f)
        assertEquals("关闭 · 原图", AppearancePreferences.blurDpDisplayLabel(0))
        assertEquals("轻柔 · 6 dp", AppearancePreferences.blurDpDisplayLabel(6))
        assertEquals("标准 · 14 dp", AppearancePreferences.blurDpDisplayLabel(14))
        assertEquals("朦胧 · 24 dp", AppearancePreferences.blurDpDisplayLabel(24))
    }

    @Test
    fun r4CropperMatrixBoundsAndOutputSizing() {
        // Default wallpaper (1440x2123) into Redmi K80 Ultra viewport aspect (1280x2772 -> frame 400x866.25)
        val imgW = 1440
        val imgH = 2123
        val frameW = 400f
        val frameH = 866.25f

        val minScale = CropTransformMath.minCoverScale(imgW.toFloat(), imgH.toFloat(), frameW, frameH)
        assertTrue(imgW * minScale >= frameW - 0.01f)
        assertTrue(imgH * minScale >= frameH - 0.01f)

        // Default centered crop stays strictly inside source image with matching aspect ratio
        val defaultCrop = CropTransformMath.computeSourceCropRect(CropTransformState(), imgW, imgH, frameW, frameH)
        assertTrue(defaultCrop.left >= 0f && defaultCrop.top >= 0f)
        assertTrue(defaultCrop.left + defaultCrop.width <= imgW + 0.01f)
        assertTrue(defaultCrop.top + defaultCrop.height <= imgH + 0.01f)
        assertEquals(frameW / frameH, defaultCrop.width / defaultCrop.height, 0.01f)

        // Extreme pinch zoom & pan clamp strictly without black-bar exposure
        val extreme = CropTransformMath.applyTransformGesture(
            current = CropTransformState(zoom = 2.0f, offsetX = 50f, offsetY = -30f),
            centroidRelX = 120f,
            centroidRelY = -200f,
            panX = 99_999f,
            panY = -99_999f,
            zoomChange = 50f,
            imgW = imgW.toFloat(),
            imgH = imgH.toFloat(),
            frameW = frameW,
            frameH = frameH,
        )
        assertEquals(CropTransformMath.MAX_ZOOM, extreme.zoom, 1e-4f)
        val extremeCrop = CropTransformMath.computeSourceCropRect(extreme, imgW, imgH, frameW, frameH)
        assertTrue(extremeCrop.left >= 0f && extremeCrop.top >= 0f)
        assertTrue(extremeCrop.left + extremeCrop.width <= imgW + 0.01f)
        assertTrue(extremeCrop.top + extremeCrop.height <= imgH + 0.01f)

        // Output dimensions preserve aspect and stay <= MAX_SHORT_EDGE x MAX_LONG_EDGE
        val (outW, outH) = CropTransformMath.computeCropOutputSize(defaultCrop.width, defaultCrop.height, 1280, 2772)
        assertTrue(outW <= CustomBackgroundManager.MAX_SHORT_EDGE && outH <= CustomBackgroundManager.MAX_LONG_EDGE)
        assertEquals(defaultCrop.width / defaultCrop.height, outW.toFloat() / outH.toFloat(), 0.02f)
    }

    @Test
    fun r4EdgeDockFastScrollerMathAndSidePersistence() {
        // Bidirectional fraction <-> list index on 260 apps
        assertEquals(0f, FastScrollerMath.fractionFromList(0, 0, 120, 12, 260, canScrollForward = true), 1e-5f)
        assertEquals(1f, FastScrollerMath.fractionFromList(248, 0, 120, 12, 260, canScrollForward = false), 1e-5f)
        val midFrac = FastScrollerMath.fractionFromList(124, 60, 120, 12, 260, canScrollForward = true)
        assertTrue("Expected mid fraction near 0.50, got $midFrac", midFrac in 0.48f..0.52f)

        val (topIdx, topOff) = FastScrollerMath.scrollTargetFromFraction(0f, 260, 12, 120f)
        assertEquals(0, topIdx)
        assertEquals(0, topOff)
        val (botIdx, _) = FastScrollerMath.scrollTargetFromFraction(1f, 260, 12, 120f)
        assertTrue(botIdx in 245..259)

        // Gesture disambiguation: inward horizontal drag swaps side; outward/vertical stays scrub
        assertTrue(FastScrollerMath.isSideSwapGesture(dx = -60f, dy = 10f, dockedRight = true))
        assertFalse(FastScrollerMath.isSideSwapGesture(dx = 60f, dy = 10f, dockedRight = true))
        assertTrue(FastScrollerMath.isSideSwapGesture(dx = 60f, dy = 10f, dockedRight = false))
        assertFalse(FastScrollerMath.isSideSwapGesture(dx = -20f, dy = 80f, dockedRight = true))

        // Commit threshold (38% cross span OR >= 650 px/s inward fling)
        assertTrue(FastScrollerMath.shouldCommitSideSwap(-400f, dockedRight = true, crossWidthPx = 1000f, velocityXPxPerSec = 0f))
        assertFalse(FastScrollerMath.shouldCommitSideSwap(-200f, dockedRight = true, crossWidthPx = 1000f, velocityXPxPerSec = -100f))
        assertTrue(FastScrollerMath.shouldCommitSideSwap(-120f, dockedRight = true, crossWidthPx = 1000f, velocityXPxPerSec = -800f))
        assertTrue(FastScrollerMath.shouldCommitSideSwap(400f, dockedRight = false, crossWidthPx = 1000f, velocityXPxPerSec = 0f))

        // Section badge glyph & persisted side sanitization
        assertEquals("Q", FastScrollerMath.sectionBadgeForLabel("qqmusic"))
        assertEquals("网", FastScrollerMath.sectionBadgeForLabel("网易云音乐"))
        assertEquals("#", FastScrollerMath.sectionBadgeForLabel("123 Music"))
        assertEquals(AppearancePreferences.FAST_SCROLLER_LEFT, AppearancePreferences.sanitizeFastScrollerSide("left"))
        assertEquals(AppearancePreferences.FAST_SCROLLER_RIGHT, AppearancePreferences.sanitizeFastScrollerSide("right"))
        assertEquals(AppearancePreferences.FAST_SCROLLER_RIGHT, AppearancePreferences.sanitizeFastScrollerSide("unexpected"))
    }

    @Test
    fun r4TapSyncWarmCarrierInstantBeatZeroAndSampleAccuracy() {
        val click = TapSyncAudioEngineMath.generateHanningClickPcm()
        assertEquals(TapSyncAudioEngineMath.CLICK_SAMPLES, click.size)
        assertEquals("Zero start endpoint prevents pop", 0, click.first().toInt())
        assertEquals("Zero end endpoint prevents pop", 0, click.last().toInt())
        val peak = click.maxOf { abs(it.toInt()) }
        assertTrue("Expected crisp audible click peak > 10000, got $peak", peak > 10_000)

        val renderer = TapSyncPcmStreamRenderer(click)
        val chunk = ShortArray(TapSyncAudioEngineMath.CHUNK_SAMPLES)

        // Pre-warm silence chunks produce exact zero samples while keeping AudioTrack hot
        repeat(10) {
            assertEquals(-1, renderer.renderChunk(chunk, running = false))
            assertTrue(chunk.all { it.toInt() == 0 })
        }

        // Instant Beat #1: the VERY FIRST 10 ms chunk upon `running = true` fires at offset 0!
        renderer.reset()
        val beat0Offset = renderer.renderChunk(chunk, running = true)
        assertEquals("Beat #0 MUST fire immediately on chunk 0 (< 10 ms)!", 0, beat0Offset)
        assertTrue("Chunk 0 must carry non-zero click energy", chunk.any { it.toInt() != 0 })

        // Verify Beat #1 fires at exact chunk 60 (60 * 480 = 28,800 samples = exact 600.000 ms!)
        var beat1Chunk = -1
        for (c in 1..120) {
            val off = renderer.renderChunk(chunk, running = true)
            if (off >= 0 && beat1Chunk < 0) {
                beat1Chunk = c
                assertEquals(0, off)
            }
        }
        assertEquals(60, beat1Chunk)

        // AudioTimestamp phase alignment & fallback projection
        val tsOrigin = TapSyncAudioEngineMath.estimateBeatOriginElapsedMs(
            nowElapsedMs = 50_000L,
            totalWrittenFrames = 5_280L,
            beatStartFrame = 4_800L,
            tsFramePosition = 3_840L, // 960 frames (20 ms) before beatStartFrame
            tsNanoTime = 1_000_000_000L,
            nowNanoTime = 1_000_000_000L,
        )
        assertEquals(50_020L, tsOrigin)

        val fallbackOrigin = TapSyncAudioEngineMath.estimateBeatOriginElapsedMs(
            nowElapsedMs = 50_000L,
            totalWrittenFrames = 4_800L,
            beatStartFrame = 4_800L,
            tsFramePosition = null,
            tsNanoTime = null,
            nowNanoTime = 1_000_000_000L,
            fallbackPipelineLatencyMs = 20L,
        )
        assertEquals(50_020L, fallbackOrigin)
    }

    @Test
    fun r4RouteDrawerRetentionAndCoolApkSupporters() {
        // Bug 6 state retention: closing drawer preserves previous key during shrinkVertically exit
        var lastKey: String? = null
        fun step(current: String?): String? {
            if (current != null) lastKey = current
            return retainedDisplayValue(current, lastKey)
        }
        assertEquals("speaker", step("speaker"))
        assertEquals("bluetooth", step("bluetooth"))
        assertEquals("bluetooth", step(null)) // MUST NOT return null on Frame 1 of exit!

        // Item 10 CoolApk Supporters exact roster & strict profile URL validation
        assertEquals(3, CoolApkSupporters.size)
        val expected = mapOf(
            "叶MiManchi" to "https://www.coolapk.com/u/31719171",
            "三月未来可七" to "https://www.coolapk.com/u/22949572",
            "凡a心" to "https://www.coolapk.com/u/12028269",
        )
        val urlRegex = Regex("^https://www\\.coolapk\\.com/u/[0-9]+$")
        for (supporter in CoolApkSupporters) {
            assertEquals(expected[supporter.name], supporter.coolapkUrl)
            assertTrue(urlRegex.matches(supporter.coolapkUrl))
        }
    }

    @Test
    fun r5ExternalLinkPlannerRoutesCoolApkAndNativeAppsFirstWithCleanFallbacks() {
        // 1. CoolApk UID extraction across canonical, mobile, bare, trailing-slash, query, and coolmarket:// forms
        assertEquals("31719171", ExternalLinkPlanner.extractCoolApkUserUid("https://www.coolapk.com/u/31719171"))
        assertEquals("22949572", ExternalLinkPlanner.extractCoolApkUserUid("https://coolapk.com/u/22949572/"))
        assertEquals("12028269", ExternalLinkPlanner.extractCoolApkUserUid("https://m.coolapk.com/u/12028269?from=share"))
        assertEquals("21330825", ExternalLinkPlanner.extractCoolApkUserUid("coolmarket://u/21330825"))
        assertEquals("31719171", ExternalLinkPlanner.extractCoolApkUserUid("coolmarket://www.coolapk.com/u/31719171"))
        assertNull(ExternalLinkPlanner.extractCoolApkUserUid("https://www.coolapk.com/u/not_a_uid"))
        assertNull(ExternalLinkPlanner.extractCoolApkUserUid("https://www.coolapk.com/feed/12345"))
        assertNull(ExternalLinkPlanner.extractCoolApkUserUid("https://evilcoolapk.com/u/31719171"))
        assertNull(ExternalLinkPlanner.extractCoolApkUserUid("http://www.coolapk.com/u/31719171"))

        // 2. Native CoolApk deep-link URI construction
        assertEquals("coolmarket://u/31719171", ExternalLinkPlanner.buildCoolApkUserDeepLink("31719171"))
        assertNull(ExternalLinkPlanner.buildCoolApkUserDeepLink(""))
        assertNull(ExternalLinkPlanner.buildCoolApkUserDeepLink("31719171/extra"))

        // 3. Exact CoolApk user profile fallback chain ordering (native coolmarket:// -> explicit pkg HTTPS -> non-browser -> browser)
        val coolapkChain = ExternalLinkPlanner.buildLaunchChain("https://www.coolapk.com/u/31719171")
        assertEquals(
            listOf(
                ExternalLinkTarget(uri = "coolmarket://u/31719171", packageName = ExternalLinkPlanner.COOLAPK_PACKAGE, requireNonBrowser = false),
                ExternalLinkTarget(uri = "coolmarket://u/31719171", packageName = null, requireNonBrowser = false),
                ExternalLinkTarget(uri = "https://www.coolapk.com/u/31719171", packageName = ExternalLinkPlanner.COOLAPK_PACKAGE, requireNonBrowser = false),
                ExternalLinkTarget(uri = "https://www.coolapk.com/u/31719171", packageName = null, requireNonBrowser = true),
                ExternalLinkTarget(uri = "https://www.coolapk.com/u/31719171", packageName = null, requireNonBrowser = false),
            ),
            coolapkChain,
        )
        // Every supporter + author @bb_bomb routes straight to coolmarket://u/<uid> first!
        for (supporter in CoolApkSupporters) {
            val first = ExternalLinkPlanner.buildLaunchChain(supporter.coolapkUrl).first()
            assertEquals(ExternalLinkPlanner.COOLAPK_PACKAGE, first.packageName)
            assertTrue(first.uri.startsWith("coolmarket://u/"))
        }
        val authorFirst = ExternalLinkPlanner.buildLaunchChain("https://www.coolapk.com/u/21330825").first()
        assertEquals(ExternalLinkTarget("coolmarket://u/21330825", ExternalLinkPlanner.COOLAPK_PACKAGE), authorFirst)

        // 4. Non-user CoolApk HTTPS URLs still target com.coolapk.market before browser fallback
        val coolapkFeedChain = ExternalLinkPlanner.buildLaunchChain("https://www.coolapk.com/feed/54321")
        assertEquals(
            listOf(
                ExternalLinkTarget(uri = "https://www.coolapk.com/feed/54321", packageName = ExternalLinkPlanner.COOLAPK_PACKAGE),
                ExternalLinkTarget(uri = "https://www.coolapk.com/feed/54321", requireNonBrowser = true),
                ExternalLinkTarget(uri = "https://www.coolapk.com/feed/54321"),
            ),
            coolapkFeedChain,
        )

        // 5. GitHub & all other HTTPS links try FLAG_ACTIVITY_REQUIRE_NON_BROWSER first, then browser fallback
        val githubChain = ExternalLinkPlanner.buildLaunchChain("https://github.com/bbbomb0/A2HHook")
        assertEquals(
            listOf(
                ExternalLinkTarget(uri = "https://github.com/bbbomb0/A2HHook", requireNonBrowser = true),
                ExternalLinkTarget(uri = "https://github.com/bbbomb0/A2HHook", requireNonBrowser = false),
            ),
            githubChain,
        )
        for (component in ThirdPartyComponents) {
            val chain = ExternalLinkPlanner.buildLaunchChain(component.repoUrl)
            assertEquals(2, chain.size)
            assertTrue(chain[0].requireNonBrowser)
            assertFalse(chain[1].requireNonBrowser)
        }

        // 6. QQ group mqqapi:// targets MobileQQ first, then generic mqqapi handler (e.g. TIM)
        val qqUrl = "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=778505328&card_type=group&source=qrcode"
        assertEquals(
            listOf(
                ExternalLinkTarget(uri = qqUrl, packageName = ExternalLinkPlanner.QQ_PACKAGE),
                ExternalLinkTarget(uri = qqUrl, packageName = null),
            ),
            ExternalLinkPlanner.buildLaunchChain(qqUrl),
        )

        // 7. Fallback executor stops at first succeeding target and falls all the way to browser when CoolApk is absent
        val triedInstalled = mutableListOf<ExternalLinkTarget>()
        val hitInstalled = ExternalLinkPlanner.selectFirstAvailable(coolapkChain) { target ->
            triedInstalled += target
            target.packageName == ExternalLinkPlanner.COOLAPK_PACKAGE
        }
        assertEquals(coolapkChain[0], hitInstalled)
        assertEquals(1, triedInstalled.size)

        val triedUninstalled = mutableListOf<ExternalLinkTarget>()
        val hitBrowser = ExternalLinkPlanner.selectFirstAvailable(coolapkChain) { target ->
            triedUninstalled += target
            target.packageName == null && !target.requireNonBrowser && target.uri.startsWith("https://")
        }
        assertEquals(coolapkChain.last(), hitBrowser)
        assertEquals(coolapkChain.size, triedUninstalled.size)

        // 8. Disallowed / malformed / cleartext URLs strictly blocked
        assertTrue(ExternalLinkPlanner.buildLaunchChain("").isEmpty())
        assertTrue(ExternalLinkPlanner.buildLaunchChain("not a url").isEmpty())
        assertTrue(ExternalLinkPlanner.buildLaunchChain("http://www.coolapk.com/u/31719171").isEmpty())
        assertTrue(ExternalLinkPlanner.buildLaunchChain("javascript:alert(1)").isEmpty())
        assertTrue(ExternalLinkPlanner.buildLaunchChain("file:///etc/passwd").isEmpty())
        assertTrue(ExternalLinkPlanner.buildLaunchChain("intent://www.coolapk.com/u/31719171").isEmpty())
        assertTrue(ExternalLinkPlanner.buildLaunchChain("https:///missing-host").isEmpty())
    }

    @Test
    fun r6TrueOkLchExtractionAlgoV2MigrationAndSliderContrastAllEightStates() {
        // 1. Standard linear-sRGB OkLCH round-trip fidelity on default wallpaper mean sky-blue (#8799C5)
        val periwinkle = Color(0xFF8799C5)
        val lch = TrueOkLch.fromColor(periwinkle)
        assertTrue("Expected TrueOkLch L ≈ 0.685, got ${lch.l}", lch.l in 0.66f..0.71f)
        assertTrue("Expected TrueOkLch C ≈ 0.068, got ${lch.c}", lch.c in 0.055f..0.085f)
        assertTrue("Expected TrueOkLch H ≈ 267°, got ${lch.h}", lch.h in 255f..278f)
        val roundTrip = lch.toColor()
        assertEquals(periwinkle.red, roundTrip.red, 0.01f)
        assertEquals(periwinkle.green, roundTrip.green, 0.01f)
        assertEquals(periwinkle.blue, roundTrip.blue, 0.01f)

        // 2. Dominant extraction from #8799C5 stays faithful airy periwinkle/sky-blue (NEVER crushed dark navy #263B87!)
        val skyPixels = IntArray(32 * 32) { 0xFF8799C5.toInt() }
        val extractedColor = Color(CustomBackgroundManager.extractDominantAccentArgb(skyPixels, 32, 32))
        val extractedLch = TrueOkLch.fromColor(extractedColor)
        assertTrue("Extracted sky-blue must NOT be crushed dark (L=${extractedLch.l})", extractedLch.l >= 0.56f)
        assertTrue("Extracted sky-blue sRGB luminance must stay crisp (>= 0.16), got ${extractedColor.luminance()}", extractedColor.luminance() >= 0.16f)
        assertTrue("Extracted hue must remain sky-blue (250..280°), got ${extractedLch.h}", extractedLch.h in 250f..280f)

        // 3. Curated Light/Dark synthesis from extracted wallpaper stays vibrant (NEVER near-black #14266E!)
        val bgPreset = curatedPresetFromSeedColor(extractedColor)
        val bgLight = curatedLightColorScheme(bgPreset)
        val bgDark = curatedDarkColorScheme(bgPreset)
        assertTrue("Extracted Light primary must NOT be near-black (lum=${bgLight.primary.luminance()})", bgLight.primary.luminance() >= 0.09f)
        assertTrue("Extracted Light primary/card WCAG AA", wcagContrastRatio(bgLight.primary, bgLight.surfaceContainer) >= 4.5f)
        assertTrue("Extracted Light slider dots WCAG AA (图三 fix!)", wcagContrastRatio(bgLight.sliderKeyPointForeground, bgLight.primary) >= 4.5f)
        assertTrue("Extracted Dark slider dots WCAG AA", wcagContrastRatio(bgDark.sliderKeyPointForeground, bgDark.primary) >= 4.5f)

        // 4. All 8 states (图一..图八 + Dark pastel Monet): sliderKeyPointForeground passes >= 4.5:1 over primary
        val rawLightMonet = curatedLightColorScheme(CuratedAccentPresets[0])
        val rawDarkPastelMonet = curatedDarkColorScheme(CuratedAccentPresets[0]).copy(
            primary = Color(0xFFB5CCFF), // Bright pastel Monet Dark primary where white dots fail!
            onPrimary = Color(0xFF0A1F47),
        )
        val monLight = harmonizeMonetScheme(rawLightMonet, isDark = false)
        val monDark = harmonizeMonetScheme(rawDarkPastelMonet, isDark = true)
        assertTrue("Monet Light slider dots WCAG AA", wcagContrastRatio(monLight.sliderKeyPointForeground, monLight.primary) >= 4.5f)
        assertTrue("Pastel Monet Dark slider dots WCAG AA", wcagContrastRatio(monDark.sliderKeyPointForeground, monDark.primary) >= 4.5f)
        assertTrue(
            "Helper handles mismatched low-contrast onPrimary",
            wcagContrastRatio(resolveSliderKeyPointForeground(Color(0xFFB5CCFF), Color.White, isDark = true), Color(0xFFB5CCFF)) >= 4.5f,
        )

        // 5. Auto-migration flag `custom_bg_accent_algo_ver = 2` triggers exactly once for legacy `#263B87` caches
        val legacyCache = AppearancePreferences(
            customBgEnabled = true,
            customBgAccentArgb = 0xFF263B87.toInt(),
            customBgAccentAlgoVer = 0,
        )
        assertTrue(AppearancePreferences.needsCustomBgAccentReextract(legacyCache))
        val migratedCache = legacyCache.copy(
            customBgAccentArgb = extractedColor.toArgbIntForTest(),
            customBgAccentAlgoVer = AppearancePreferences.CURRENT_CUSTOM_BG_ACCENT_ALGO_VER,
        )
        assertFalse(AppearancePreferences.needsCustomBgAccentReextract(migratedCache))
        assertTrue(AppearancePreferences.needsCustomBgAccentReextract(migratedCache.copy(customBgAccentArgb = 0)))
        assertFalse(AppearancePreferences.needsCustomBgAccentReextract(legacyCache.copy(customBgEnabled = false)))

        // 6. Clicking「已取主色 · 点击还原」restores ONLY accentSeedIndex and NEVER clobbers user's Monet toggle!
        val startOff = AppearancePreferences(
            monet = false,
            accentSeedIndex = 2,
            customBgEnabled = true,
            customBgAccentArgb = 0xFF6485D8.toInt(),
        )
        val extractedThenToggledMonetOn = AppearancePreferences.toggleCustomBgAccentExtraction(startOff).copy(monet = true)
        val restoredKeepMonetOn = AppearancePreferences.toggleCustomBgAccentExtraction(extractedThenToggledMonetOn)
        assertEquals(2, restoredKeepMonetOn.accentSeedIndex)
        assertTrue("Monet toggled ON while extracted MUST NOT be clobbered on restore!", restoredKeepMonetOn.monet)

        val startWallpaperMonet = AppearancePreferences(
            monet = true,
            accentSeedIndex = AppearancePreferences.ACCENT_SEED_WALLPAPER,
            customBgEnabled = true,
            customBgAccentArgb = 0xFF6485D8.toInt(),
        )
        val extractedThenToggledMonetOff = AppearancePreferences.toggleCustomBgAccentExtraction(startWallpaperMonet).copy(monet = false)
        val restoredSafeSeed = AppearancePreferences.toggleCustomBgAccentExtraction(extractedThenToggledMonetOff)
        assertFalse("Monet toggled OFF while extracted MUST stay OFF on restore!", restoredSafeSeed.monet)
        assertEquals("Wallpaper -1 backup normalizes cleanly to 0 when monet=false", 0, restoredSafeSeed.accentSeedIndex)
    }

    @Test
    fun r6EdgeDockFastScrollerAbsoluteXAndBottomReach260() {
        val leftX = 6f
        val rightX = 1130f
        val span = rightX - leftX

        // 1. Left-docked inward drag cancel (20%) NEVER snaps to 1.0f (right edge) and springs back to 0.0f
        val leftCancelNorm = FastScrollerMath.computeSideSwapNorm(anchorXPx = leftX, dxFromDownPx = 220f, leftDockXPx = leftX, rightDockXPx = rightX)
        assertEquals(220f / span, leftCancelNorm, 1e-4f)
        assertFalse(FastScrollerMath.shouldCommitSideSwap(dragX = 220f, dockedRight = false, crossWidthPx = span, velocityXPxPerSec = 50f))

        // 2. Left-docked inward drag commit (45%) starts spring smoothly from 0.45f -> 1.0f (zero teleport!)
        val leftCommitNorm = FastScrollerMath.computeSideSwapNorm(anchorXPx = leftX, dxFromDownPx = 506f, leftDockXPx = leftX, rightDockXPx = rightX)
        assertEquals(506f / span, leftCommitNorm, 1e-4f)
        assertTrue(FastScrollerMath.shouldCommitSideSwap(dragX = 506f, dockedRight = false, crossWidthPx = span, velocityXPxPerSec = 0f))

        // 3. Right-docked inward drag symmetry (20% cancel & 45% commit)
        val rightCancelNorm = FastScrollerMath.computeSideSwapNorm(anchorXPx = rightX, dxFromDownPx = -220f, leftDockXPx = leftX, rightDockXPx = rightX)
        assertEquals(1f - 220f / span, rightCancelNorm, 1e-4f)
        assertFalse(FastScrollerMath.shouldCommitSideSwap(dragX = -220f, dockedRight = true, crossWidthPx = span, velocityXPxPerSec = -50f))

        val rightCommitNorm = FastScrollerMath.computeSideSwapNorm(anchorXPx = rightX, dxFromDownPx = -506f, leftDockXPx = leftX, rightDockXPx = rightX)
        assertEquals(1f - 506f / span, rightCommitNorm, 1e-4f)
        assertTrue(FastScrollerMath.shouldCommitSideSwap(dragX = -506f, dockedRight = true, crossWidthPx = span, velocityXPxPerSec = 0f))

        // 4. Net-viewport effectiveVisibleRows (Redmi K80 Ultra: 2772px - 614px top - 374px bottom = 1784px -> ~8.92 rows!)
        val effRows = FastScrollerMath.effectiveVisibleRows(
            viewportHeightPx = 2772,
            beforeContentPaddingPx = 614,
            afterContentPaddingPx = 374,
            avgRowHeightPx = 200f,
        )
        assertEquals(8.92f, effRows, 0.02f)

        // 5. Reaching bottom (#260 app = index 265 of 266 items) at fraction >= 0.999f!
        val (endIdx, endOff) = FastScrollerMath.scrollTargetFromFraction(
            fraction = 1.0f,
            totalItemCount = 266,
            effectiveVisibleRows = effRows,
            avgRowHeightPx = 200f,
        )
        assertEquals("Fraction 1.0 MUST scroll all the way to last item #260 (index 265)!", 265, endIdx)
        assertTrue("Bottom offset pushes last row cleanly flush above bottomBar", endOff > 0)

        val (snapIdx, _) = FastScrollerMath.scrollTargetFromFraction(
            fraction = FastScrollerMath.BOTTOM_SNAP_FRACTION,
            totalItemCount = 266,
            effectiveVisibleRows = effRows,
            avgRowHeightPx = 200f,
        )
        assertEquals(265, snapIdx)

        // 6. Floating bubble reaches exact `1 / 260` at top and `260 / 260` at bottom!
        assertEquals(0, FastScrollerMath.bubbleListIndexForFraction(0f, 266))
        assertEquals(265, FastScrollerMath.bubbleListIndexForFraction(1f, 266))
        assertEquals(133, FastScrollerMath.bubbleListIndexForFraction(0.5f, 266))
    }

    @Test
    fun r6PredictiveBackPolicyCoversAllOverlayStates() {
        // Root tab / closed overlay (`canPop = false`): neither guard nor preview intercepts system home back!
        for (pred in listOf(false, true)) {
            for (rm in listOf(false, true)) {
                assertFalse(PredictiveBackPolicy.shouldGuardWithoutPreview(canPop = false, predictiveEnabled = pred, reduceMotion = rm))
                assertFalse(PredictiveBackPolicy.shouldUsePredictivePreview(canPop = false, predictiveEnabled = pred, reduceMotion = rm))
            }
        }
        // Predictive Back OFF -> NonPredictiveBackGuard active (ZERO preview animation on +, 关于, 赞赏支持, 开源许可, 蓝牙对拍, 回滚确认, 裁剪器!)
        assertTrue(PredictiveBackPolicy.shouldGuardWithoutPreview(canPop = true, predictiveEnabled = false, reduceMotion = false))
        assertFalse(PredictiveBackPolicy.shouldUsePredictivePreview(canPop = true, predictiveEnabled = false, reduceMotion = false))

        // Reduce Motion ON -> also guarded with ZERO preview animation even if predictiveBack == true
        assertTrue(PredictiveBackPolicy.shouldGuardWithoutPreview(canPop = true, predictiveEnabled = true, reduceMotion = true))
        assertFalse(PredictiveBackPolicy.shouldUsePredictivePreview(canPop = true, predictiveEnabled = true, reduceMotion = true))

        // Predictive Back ON && Reduce Motion OFF -> yields to native full predictive back animation!
        assertFalse(PredictiveBackPolicy.shouldGuardWithoutPreview(canPop = true, predictiveEnabled = true, reduceMotion = false))
        assertTrue(PredictiveBackPolicy.shouldUsePredictivePreview(canPop = true, predictiveEnabled = true, reduceMotion = false))
    }

    @Test
    fun tactileEngineFiresRippleAndInteractiveHapticsDuringMusicPlayback() {
        val tactileFile = java.io.File("src/main/java/io/github/bbbomb0/a2hhook/ui/haptics/TactileEngine.kt")
        val src = tactileFile.readText(StandardCharsets.UTF_8)
        assertFalse("Ripple & UI haptics must NOT be suppressed during active music", src.contains("musicHapticsActive"))
        assertFalse(src.contains("shouldPlayAmbientCue"))
        assertTrue(src.contains("fun shockwavePulse(energy: Float)"))
        assertTrue(src.contains("fun primitiveTest(primitive: TactilePrimitive)"))
        assertTrue(src.contains("fun resonanceSweep(): Boolean"))
        val appFile = java.io.File("src/main/java/io/github/bbbomb0/a2hhook/A2hApp.kt")
        val appSrc = appFile.readText(StandardCharsets.UTF_8)
        assertFalse(appSrc.contains("musicHapticsActive"))
    }

    @Test
    fun r7FastScrollerSyncsTopAppBarCollapseAndContentOffset() {
        val limit = -156f
        val avgRow = 180f
        val barState = TopAppBarState(
            initialHeightOffsetLimit = limit,
            initialHeightOffset = 0f,
            initialContentOffset = 0f,
        )

        fun applySync(index: Int, offsetPx: Int, fraction: Float = Float.NaN) {
            val synced = FastScrollerMath.syncTopAppBarForFastScroll(
                listIndex = index,
                listOffsetPx = offsetPx,
                heightOffsetLimit = barState.heightOffsetLimit,
                avgRowHeightPx = avgRow,
                fraction = fraction,
            )
            barState.heightOffset = synced.heightOffset
            barState.contentOffset = synced.contentOffset
        }

        // 1. At top (0, 0) -> fully expanded, zero overlap
        applySync(index = 0, offsetPx = 0, fraction = 0f)
        assertEquals(0f, barState.heightOffset, 1e-4f)
        assertEquals(0f, barState.contentOffset, 1e-4f)
        assertEquals(0f, barState.collapsedFraction, 1e-4f)
        assertEquals(0f, barState.overlappedFraction, 1e-4f)

        // 2. Partial scroll (halfway through TopAppBar collapse span) -> 50% collapsed
        applySync(index = 0, offsetPx = 78, fraction = 0.004f)
        assertEquals(-78f, barState.heightOffset, 1e-4f)
        assertEquals(-78f, barState.contentOffset, 1e-4f)
        assertEquals(0.5f, barState.collapsedFraction, 1e-4f)

        // 3. Mid-list scrub (e.g. H 86 / 260 -> index 92) -> 100% collapsed & BlurredTopBar active
        applySync(index = 92, offsetPx = 40, fraction = 0.34f)
        assertEquals(limit, barState.heightOffset, 1e-4f)
        assertEquals(-(92f * avgRow + 40f), barState.contentOffset, 1e-3f)
        assertEquals(1f, barState.collapsedFraction, 1e-4f)
        assertEquals(1f, barState.overlappedFraction, 1e-4f)

        // 4. Bottom scrub (260 / 260 -> index 265) -> 100% collapsed & full contentOffset
        applySync(index = 265, offsetPx = 720, fraction = 1.0f)
        assertEquals(limit, barState.heightOffset, 1e-4f)
        assertEquals(-(265f * avgRow + 720f), barState.contentOffset, 1e-2f)
        assertEquals(1f, barState.collapsedFraction, 1e-4f)
        assertEquals(1f, barState.overlappedFraction, 1e-4f)

        // 5. Return to top (fraction <= TOP_SNAP_FRACTION or index=0, offset=0) -> cleanly re-expanded
        val (snapTopIdx, snapTopOff) = FastScrollerMath.scrollTargetFromFraction(
            fraction = 0.0008f,
            totalItemCount = 266,
            effectiveVisibleRows = 8.92f,
            avgRowHeightPx = avgRow,
        )
        assertEquals(0, snapTopIdx)
        assertEquals(0, snapTopOff)
        applySync(index = snapTopIdx, offsetPx = snapTopOff, fraction = 0.0008f)
        assertEquals(0f, barState.heightOffset, 1e-4f)
        assertEquals(0f, barState.contentOffset, 1e-4f)
        assertEquals(0f, barState.collapsedFraction, 1e-4f)
        assertEquals(0f, barState.overlappedFraction, 1e-4f)

        // 6. Uninitialized / zero heightOffsetLimit guard (must never produce -Float.MAX_VALUE or NaN!)
        val uninit = FastScrollerMath.syncTopAppBarForFastScroll(
            listIndex = 40,
            listOffsetPx = 0,
            heightOffsetLimit = -Float.MAX_VALUE,
            avgRowHeightPx = avgRow,
            fraction = 0.2f,
        )
        assertEquals(0f, uninit.heightOffset, 1e-4f)
        assertEquals(-40f * avgRow, uninit.contentOffset, 1e-3f)
    }

    private fun Color.toArgbIntForTest(): Int {
        val a = (alpha * 255f + 0.5f).toInt().coerceIn(0, 255)
        val r = (red * 255f + 0.5f).toInt().coerceIn(0, 255)
        val g = (green * 255f + 0.5f).toInt().coerceIn(0, 255)
        val b = (blue * 255f + 0.5f).toInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private class FakeShellProcess : Process() {
        private val alive = AtomicBoolean(true)
        private val stdinIn = PipedInputStream(4096)
        private val stdinOut = PipedOutputStream(stdinIn)
        private val stdoutIn = PipedInputStream(4096)
        private val stdoutOut = PipedOutputStream(stdoutIn)
        private val stderrIn = PipedInputStream(4096)
        private val stderrOut = PipedOutputStream(stderrIn)

        init {
            Thread({
                val tokRegex = Regex("""'(__A2H_EOC_[^']+__)'""")
                try {
                    BufferedReader(stdinIn.reader(StandardCharsets.UTF_8)).use { r ->
                        while (alive.get()) {
                            val line = r.readLine() ?: break
                            if (line.trim() == "exit") break
                            val tok = tokRegex.find(line)?.groupValues?.get(1) ?: continue
                            stdoutOut.write("OK\n\n$tok:0\n".toByteArray(StandardCharsets.UTF_8))
                            stdoutOut.flush()
                            stderrOut.write("\n$tok\n".toByteArray(StandardCharsets.UTF_8))
                            stderrOut.flush()
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    alive.set(false)
                    runCatching { stdoutOut.close() }
                    runCatching { stderrOut.close() }
                    runCatching { stdinIn.close() }
                }
            }, "fake-v3-shell").apply {
                isDaemon = true
                start()
            }
        }

        override fun getOutputStream(): OutputStream = stdinOut
        override fun getInputStream(): InputStream = stdoutIn
        override fun getErrorStream(): InputStream = stderrIn
        override fun isAlive(): Boolean = alive.get()
        override fun waitFor(): Int = 0
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = !alive.get()
        override fun exitValue(): Int = 0
        override fun destroy() {
            alive.set(false)
            runCatching { stdinOut.close() }
            runCatching { stdoutOut.close() }
            runCatching { stderrOut.close() }
        }
    }
}
