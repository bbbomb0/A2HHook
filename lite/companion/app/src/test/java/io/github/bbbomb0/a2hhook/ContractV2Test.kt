// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook

import io.github.bbbomb0.a2hhook.data.A2hModes
import io.github.bbbomb0.a2hhook.data.AppearancePreferences
import io.github.bbbomb0.a2hhook.data.CommitPayload
import io.github.bbbomb0.a2hhook.data.ContractJson
import io.github.bbbomb0.a2hhook.data.GlassIntensity
import io.github.bbbomb0.a2hhook.data.OptimisticSyncState
import io.github.bbbomb0.a2hhook.data.PersistentRootShell
import io.github.bbbomb0.a2hhook.data.PoolBudget
import io.github.bbbomb0.a2hhook.data.RootAccessStatus
import io.github.bbbomb0.a2hhook.data.RootClient
import io.github.bbbomb0.a2hhook.data.RootShellFramer
import io.github.bbbomb0.a2hhook.data.RouteCapabilities
import io.github.bbbomb0.a2hhook.data.StateJsonParser
import io.github.bbbomb0.a2hhook.data.SyncStates
import io.github.bbbomb0.a2hhook.data.WhitelistEntry
import io.github.bbbomb0.a2hhook.ui.components.ResonanceRippleRingBuffer
import io.github.bbbomb0.a2hhook.ui.theme.HyperAccentSeeds
import io.github.bbbomb0.a2hhook.ui.theme.deriveHarmonicColor
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.color.api.toOkLch
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ContractV2Test {
    private val activeContractJson = """
        {
          "schema": 2,
          "daemon_version": "2.0.0-lite",
          "daemon_pid": 4102,
          "updated_at_ms": 1795805102441,
          "sync_state": "verified_active",
          "desired_revision": 91,
          "applied_revision": 91,
          "verified_revision": 91,
          "config": {
            "schema": 2,
            "revision": 91,
            "mode": "global",
            "logging": true,
            "whitelist": [
              { "package": "com.kugou.android", "enabled": true },
              { "package": "com.tencent.qqmusic", "enabled": true }
            ],
            "routes": {
              "speaker": { "enabled": true },
              "background": { "enabled": false, "keep_on_screen_off": true, "pause_when_silent": true },
              "bluetooth": { "enabled": false, "auto_codec_compensation": true, "latency_offset_ms": 180 },
              "usb": { "enabled": false, "preserve_hires_direct": true, "latency_offset_ms": 25 }
            }
          },
          "pool": {
            "active_count": 2,
            "total_count": 2,
            "bytes_used": 38,
            "bytes_max": 624,
            "double_buffered": true
          },
          "hal": {
            "process": "android.hardware.audio.service-aidl.mediatek",
            "pid": 1452,
            "target_elf": "/vendor/lib64/hw/audio.primary.mediatek.so",
            "elf_sha256": "e65ebef97c34c0dd7e1b586f683e742238d56bcfaa85715a8c6b1c630b603af8",
            "build_id": "08e78e0180a6cc58c3419b13fb955b32",
            "page_size": 4096,
            "resolver_tier": "tier0_tier1_dynamic",
            "is_a2h_app_va": "0x3e46a0",
            "rw_pool_va": "0x447af0",
            "rw_tail_bytes": 1304,
            "tier1_offsets_ok": true,
            "struct_offsets": {
              "a2h_support": "0x521",
              "a2h_ui_enable": "0x522",
              "a2h_mode": "0x523",
              "a2h_level": "0x524",
              "vibrator_status": "0x528",
              "app_map": "0x530",
              "app_map_head": "0x540",
              "app_map_size": "0x548"
            },
            "rollback_armed": true,
            "restarts_recovered": 1
          },
          "hardware": {
            "a2h_prop": 2,
            "system_haptic_media_enabled": true,
            "haptics_source": "A2H",
            "haptics_source_has_a2h": true,
            "asp_a2h_slot": "0",
            "a2h_level": 8388607,
            "dvl_algo_enable": false,
            "svc_algo_enable": true
          },
          "playback": {
            "helper_connected": true,
            "active_route": "speaker",
            "audio_mode": 0,
            "playing": true,
            "active_players": 1,
            "observed_at_ms": 1795805102000
          },
          "routes": {
            "speaker": {
              "capability": "supported",
              "active": true,
              "verified": true,
              "backend": "mtk_stock_a2h_tier0",
              "latency_ms": 12,
              "code": "OK",
              "detail": "Tier-0 in-place matcher verified (RW .bss pool)"
            },
            "background": {
              "capability": "planned",
              "active": false,
              "verified": false,
              "backend": "tier1_policy_modifier",
              "latency_ms": 12,
              "code": "PHASE_2_READY_PROBED",
              "detail": "Tier-1 dynamic offsets resolved"
            },
            "bluetooth": {
              "capability": "planned",
              "active": false,
              "verified": false,
              "backend": "sidechain_dsp_pwle",
              "latency_ms": 180,
              "code": "PHASE_3_PLANNED",
              "detail": "I2SOUT4 unclocked on A2DP/BLE"
            },
            "usb": {
              "capability": "planned",
              "active": false,
              "verified": false,
              "backend": "sidechain_dsp_pwle",
              "latency_ms": 25,
              "code": "PHASE_4_PLANNED",
              "detail": "I2SOUT4 unclocked on USB DAC"
            }
          },
          "last_error": null,
          "future_unknown_field": "must_be_ignored"
        }
    """.trimIndent()

    @Test
    fun parsesActiveStateSnapshotAndRouteMatrix() {
        val snap = StateJsonParser.parseStateSnapshot(activeContractJson)
        assertNotNull(snap)
        snap!!
        assertEquals(2, snap.schema)
        assertEquals("2.0.0-lite", snap.daemonVersion)
        assertEquals(SyncStates.VERIFIED_ACTIVE, snap.syncState)
        assertEquals(91L, snap.verifiedRevision)
        assertEquals(A2hModes.GLOBAL, snap.config.mode)
        assertEquals(2, snap.config.whitelist.size)
        assertEquals("com.kugou.android", snap.config.whitelist[0].packageName)
        assertEquals(38, snap.pool.bytesUsed)
        assertEquals(624, snap.pool.bytesMax)
        assertTrue(snap.hal.tier1OffsetsOk)
        assertEquals("0x521", snap.hal.structOffsets.a2hSupport)
        assertEquals("0x548", snap.hal.structOffsets.appMapSize)
        assertEquals(8, snap.hal.structOffsets.asDisplayPairs().size)
        assertEquals("A2H", snap.hardware.hapticsSource)
        assertTrue(snap.playback.playing)
        assertTrue(RouteCapabilities.isActionable(snap.routes.speaker.capability))
        assertFalse(RouteCapabilities.isActionable(snap.routes.background.capability))
        assertFalse(RouteCapabilities.isActionable(snap.routes.bluetooth.capability))
        assertFalse(RouteCapabilities.isActionable(snap.routes.usb.capability))
        assertNull(snap.lastError)
    }

    @Test
    fun parsesUdsWatchEnvelopeAndUnsupportedState() {
        val envelope = """
            {
              "ok": true,
              "code": 0,
              "event": "state",
              "data": {
                "schema": 2,
                "sync_state": "unsupported",
                "desired_revision": 4,
                "applied_revision": 0,
                "verified_revision": 0,
                "config": { "schema": 2, "revision": 4, "mode": "whitelist", "logging": true, "whitelist": [] },
                "routes": {
                  "speaker": { "capability": "unsupported", "active": false, "verified": false, "code": "ELF_MISMATCH" },
                  "background": { "capability": "experimental", "active": false, "verified": false }
                },
                "last_error": { "code": "HAL_DRIFT", "message": "is_A2H_app prologue mismatch" }
              }
            }
        """.trimIndent()

        val snap = StateJsonParser.parseStateSnapshot(envelope)
        assertNotNull(snap)
        snap!!
        assertEquals(SyncStates.UNSUPPORTED, snap.syncState)
        assertEquals("HAL_DRIFT", snap.lastError?.code)
        assertEquals("is_A2H_app prologue mismatch", snap.lastError?.message)
        assertFalse(RouteCapabilities.isActionable(snap.routes.speaker.capability))
        assertTrue(RouteCapabilities.isActionable(snap.routes.background.capability))
    }

    @Test
    fun parsesReadyIdleAndLogsFormats() {
        val idleJson = """
            {
              "schema": 2,
              "sync_state": "ready_idle",
              "desired_revision": 12,
              "applied_revision": 12,
              "verified_revision": 12,
              "config": { "schema": 2, "revision": 12, "mode": "off", "logging": false, "whitelist": [] },
              "last_error": null
            }
        """.trimIndent()
        val snap = StateJsonParser.parseStateSnapshot(idleJson)
        assertNotNull(snap)
        assertEquals(SyncStates.READY_IDLE, snap!!.syncState)
        assertEquals(A2hModes.OFF, snap.config.mode)

        val logsJson = """{"lines":["[INFO] a2hd started","[WARN] hal respawned"]}"""
        assertEquals(listOf("[INFO] a2hd started", "[WARN] hal respawned"), StateJsonParser.parseLogs(logsJson))

        val logsEnvelope = """{"ok":true,"code":0,"data":{"lines":["line1","line2"]}}"""
        assertEquals(listOf("line1", "line2"), StateJsonParser.parseLogs(logsEnvelope))

        val rawLogs = "lineA\n\nlineB\n"
        assertEquals(listOf("lineA", "lineB"), StateJsonParser.parseLogs(rawLogs))
    }

    @Test
    fun poolByteBudgetMatchesNativeConfigStoreExactly() {
        // Empty list: 0 bytes used, fits (0 + 1 <= 624)
        assertEquals(0, PoolBudget.bytesUsed(emptyList()))
        assertTrue(PoolBudget.canFit(emptyList(), 624))

        // Contract example: 2 apps = 18 + 20 = 38 B
        val twoApps = listOf(
            WhitelistEntry("com.kugou.android", enabled = true),   // 17 + 1 = 18
            WhitelistEntry("com.tencent.qqmusic", enabled = true), // 19 + 1 = 20
            WhitelistEntry("com.disabled.app", enabled = false),   // 0
        )
        assertEquals(38, PoolBudget.bytesUsed(twoApps))
        assertTrue(PoolBudget.canFit(twoApps, 624))

        // K80U migrated 8 apps = 18+20+23+15+16+15+23+25 = 155 B (exact match with a2hd pool.bytes_used)
        val eightMigrated = listOf(
            "com.kugou.android",
            "com.tencent.qqmusic",
            "com.netease.cloudmusic",
            "cn.kuwo.player",
            "com.miui.player",
            "com.luna.music",
            "com.kugou.android.lite",
            "com.ss.android.ugc.aweme",
        ).map { WhitelistEntry(it, enabled = true) }
        assertEquals(155, PoolBudget.bytesUsed(eightMigrated))
        assertTrue(PoolBudget.canFit(eightMigrated, 624))

        // Exact boundary: 623 bytes payload + 1 NUL sentinel = 624 B -> fits; 624 bytes payload -> overflows!
        val exact620 = (1..31).map { idx ->
            WhitelistEntry("com.app.testpkg00${"%02d".format(idx)}", enabled = true) // 19 + 1 = 20 B each
        }
        assertEquals(620, PoolBudget.bytesUsed(exact620))
        assertTrue(PoolBudget.canFit(exact620, 624))
        assertTrue(PoolBudget.canFit(exact620, 621))  // 620 + 1 == 621 -> exact fit
        assertFalse(PoolBudget.canFit(exact620, 620)) // 620 + 1 > 620 -> sentinel overflow!

        val overflow = exact620 + WhitelistEntry("com.overflow.pkg", enabled = true)
        assertFalse(PoolBudget.canFit(overflow, 624))

        // 64-entry schema ceiling
        val sixtyFour = (1..64).map { idx -> WhitelistEntry("a.b$idx", enabled = false) }
        assertTrue(PoolBudget.canFit(sixtyFour, 624))
        assertFalse(PoolBudget.canFit(sixtyFour + WhitelistEntry("a.b65", enabled = false), 624))

        assertTrue(PoolBudget.isValidPackageName("com.netease.cloudmusic"))
        assertFalse(PoolBudget.isValidPackageName("invalid_no_dot"))
        assertFalse(PoolBudget.isValidPackageName("123.starts.digit"))
        assertFalse(PoolBudget.isValidPackageName("com.bad;rm -rf /"))
    }

    @Test
    fun optimisticStateTransitionsAndCommitPayloadSerialization() {
        val initialSnap = StateJsonParser.parseStateSnapshot(activeContractJson)!!
        var state = OptimisticSyncState().onSnapshotReceived(initialSnap)
        assertTrue(state.isVerified)
        assertFalse(state.isApplying)
        assertEquals(A2hModes.GLOBAL, state.effectiveMode)

        // Optimistic mode switch -> Applying
        state = state.withOptimisticMode(A2hModes.WHITELIST)
        assertTrue(state.isApplying)
        assertFalse(state.isVerified)
        assertEquals(A2hModes.WHITELIST, state.effectiveMode)

        // Incoming stale snapshot still in GLOBAL does not clobber optimistic mode
        state = state.onSnapshotReceived(initialSnap, clearPendingMode = false)
        assertEquals(A2hModes.WHITELIST, state.effectiveMode)
        assertTrue(state.isApplying)

        // Verified new snapshot clears optimistic state
        val verifiedSnap = initialSnap.copy(
            desiredRevision = 92,
            appliedRevision = 92,
            verifiedRevision = 92,
            config = initialSnap.config.copy(revision = 92, mode = A2hModes.WHITELIST),
        )
        state = state.onSnapshotReceived(verifiedSnap, clearPendingMode = true)
        assertFalse(state.isApplying)
        assertTrue(state.isVerified)
        assertEquals(A2hModes.WHITELIST, state.effectiveMode)

        // Partial snapshot omitting pool.bytes_used falls back to local PoolBudget byte parity
        val partialSnap = initialSnap.copy(pool = initialSnap.pool.copy(bytesUsed = 0))
        val partialState = OptimisticSyncState().onSnapshotReceived(partialSnap)
        assertEquals(38, partialState.effectiveBytesUsed)

        // Optimistic whitelist edit & revert on error
        val nextList = initialSnap.config.whitelist + WhitelistEntry("com.spotify.music", true)
        state = state.withOptimisticWhitelist(nextList, touchedPackage = "com.spotify.music")
        assertTrue("com.spotify.music" in state.pendingPackages)
        assertEquals(56, state.effectiveBytesUsed)
        state = state.revertPending()
        assertTrue(state.pendingPackages.isEmpty())
        assertEquals(38, state.effectiveBytesUsed)

        // CommitPayload serializes "package" and "expected_revision" cleanly
        val payload = CommitPayload(
            expectedRevision = 92,
            mode = A2hModes.WHITELIST,
            logging = true,
            whitelist = nextList,
        )
        val encoded = ContractJson.encodeToString(CommitPayload.serializer(), payload)
        assertTrue(encoded.contains("\"expected_revision\":92"))
        assertTrue(encoded.contains("\"package\":\"com.spotify.music\""))
    }

    @Test
    fun exitCodeClassificationCoversContractV2Codes() {
        assertEquals(RootAccessStatus.GRANTED, RootClient.classifyExitStatus(0, "", "", true))
        assertEquals(RootAccessStatus.CONFLICT, RootClient.classifyExitStatus(73, "", "", true))
        assertEquals(RootAccessStatus.DAEMON_UNAVAILABLE, RootClient.classifyExitStatus(75, "", "", true))
        assertEquals(RootAccessStatus.UNSUPPORTED, RootClient.classifyExitStatus(78, "", "", true))
        assertEquals(RootAccessStatus.CAPACITY_EXCEEDED, RootClient.classifyExitStatus(79, "", "", true))
        assertEquals(RootAccessStatus.MODULE_MISSING, RootClient.classifyExitStatus(127, "", "not found", true))
        assertEquals(RootAccessStatus.DENIED, RootClient.classifyExitStatus(1, "", "Permission denied", true))
        assertEquals(RootAccessStatus.TIMEOUT, RootClient.classifyExitStatus(124, "", "", false))
    }

    @Test
    fun rootShellFramerBuildsAndParsesDelimitedStreamsLosslessly() {
        val tok = "__A2H_EOC_test_1__"
        val script = RootShellFramer.buildFramedScript(
            command = "/data/adb/modules/a2h_hook/bin/a2hctl commit --stdin",
            stdinPayload = """{"mode":"global","note":"it's OK 100% 音乐"}""",
            token = tok,
        )
        assertTrue(script.contains("printf '%s' '{\"mode\":\"global\",\"note\":\"it'\"'\"'s OK 100% 音乐\"}' | /data/adb/modules/a2h_hook/bin/a2hctl commit --stdin"))
        assertTrue(script.contains("printf '\\n%s:%d\\n' '$tok' \"\$__a2h_rc\""))
        assertTrue(script.contains("printf '\\n%s\\n' '$tok' >&2"))

        // 1. Output ending with trailing newline
        val withNl = RootShellFramer.readUntilSentinel(
            BufferedReader(StringReader("{\"schema\":2}\n\n$tok:0\n")),
            token = tok,
            expectExitCode = true,
            maxChars = 1024,
        )
        assertTrue(withNl.sentinelFound)
        assertEquals(0, withNl.exitCode)
        assertEquals("{\"schema\":2}\n", withNl.text)

        // 2. Output WITHOUT trailing newline
        val noNl = RootShellFramer.readUntilSentinel(
            BufferedReader(StringReader("{\"schema\":2}\n$tok:73\n")),
            token = tok,
            expectExitCode = true,
            maxChars = 1024,
        )
        assertTrue(noNl.sentinelFound)
        assertEquals(73, noNl.exitCode)
        assertEquals("{\"schema\":2}", noNl.text)

        // 3. Empty stdout with non-zero exit code
        val empty = RootShellFramer.readUntilSentinel(
            BufferedReader(StringReader("\n$tok:79\n")),
            token = tok,
            expectExitCode = true,
            maxChars = 1024,
        )
        assertTrue(empty.sentinelFound)
        assertEquals(79, empty.exitCode)
        assertEquals("", empty.text)

        // 4. Stderr stream sentinel without exit code
        val errRead = RootShellFramer.readUntilSentinel(
            BufferedReader(StringReader("line1\nline2\n\n$tok\n")),
            token = tok,
            expectExitCode = false,
            maxChars = 1024,
        )
        assertTrue(errRead.sentinelFound)
        assertNull(errRead.exitCode)
        assertEquals("line1\nline2\n", errRead.text)

        // 5. Truncation still drains to sentinel without desyncing subsequent commands
        val truncated = RootShellFramer.readUntilSentinel(
            BufferedReader(StringReader("0123456789ABCDEF\nextra\n$tok:0\nNEXT_CMD\n")),
            token = tok,
            expectExitCode = true,
            maxChars = 8,
        )
        assertTrue(truncated.sentinelFound)
        assertEquals(0, truncated.exitCode)
        assertEquals("01234567", truncated.text)

        // 6. EOF before sentinel detected cleanly
        val eof = RootShellFramer.readUntilSentinel(
            BufferedReader(StringReader("partial")),
            token = tok,
            expectExitCode = true,
            maxChars = 1024,
        )
        assertFalse(eof.sentinelFound)
        assertNull(eof.exitCode)
        assertEquals("partial", eof.text)
    }

    @Test
    fun persistentRootShellReusesSingleProcessAutoRespawnsAndClosesCleanly() {
        val spawnCount = AtomicInteger(0)
        val processes = mutableListOf<FakeShellProcess>()
        val shell = PersistentRootShell(processFactory = {
            val idx = spawnCount.incrementAndGet()
            val proc = FakeShellProcess(failAfterCommands = if (idx == 1) 2 else Int.MAX_VALUE)
            processes += proc
            proc
        })

        // Two sequential commands reuse the EXACT SAME worker shell (1 spawn total!)
        val r1 = shell.execute("a2hctl status --json")
        val r2 = shell.execute("a2hctl set-mode global")
        assertEquals(0, r1.exitCode)
        assertEquals(RootAccessStatus.GRANTED, r1.status)
        assertEquals("OK:a2hctl status --json", r1.stdout.trim())
        assertEquals(0, r2.exitCode)
        assertEquals("OK:a2hctl set-mode global", r2.stdout.trim())
        assertEquals(1, spawnCount.get())
        assertTrue(shell.isSessionAliveForTest())

        // 3rd command encounters a broken/dead shell pipe -> automatically respawns ONCE and succeeds!
        val r3 = shell.execute("a2hctl logs --lines 50", retryOnStalePipe = true)
        assertEquals(0, r3.exitCode)
        assertEquals("OK:a2hctl logs --lines 50", r3.stdout.trim())
        assertEquals(2, spawnCount.get())

        // Non-zero contract exit code propagates accurately without killing pooled shell
        val r4 = shell.execute("exit73")
        assertEquals(73, r4.exitCode)
        assertEquals(RootAccessStatus.CONFLICT, r4.status)
        assertEquals(2, spawnCount.get())

        // closeWhenIdle tears down active shell with zero lingering processes
        shell.closeWhenIdle()
        assertFalse(shell.isSessionAliveForTest())
        assertTrue(processes.all { !it.isAlive })
    }

    @Test
    fun persistentRootShellTimeoutDestroysHungProcess() {
        val hungProc = FakeShellProcess(hangForever = true)
        val shell = PersistentRootShell(processFactory = { hungProc })

        val result = shell.execute("a2hctl status --json", timeoutMs = 150L)
        assertEquals(124, result.exitCode)
        assertEquals(RootAccessStatus.TIMEOUT, result.status)
        assertFalse(shell.isSessionAliveForTest())
        assertFalse(hungProc.isAlive)
    }

    @Test
    fun watchKeepsStdinOpenUntilCancelAndUsesExecCommand() {
        assertEquals("exec /data/adb/modules/a2h_hook/bin/a2hctl watch", RootClient.WATCH_COMMAND)

        val stdinClosed = AtomicBoolean(false)
        val delivered = AtomicInteger(0)
        val stdinOpenDuringSnapshot = AtomicBoolean(false)
        val watchProc = object : Process() {
            private val alive = AtomicBoolean(true)
            private val outIn = PipedInputStream(8192)
            private val outOut = PipedOutputStream(outIn)
            private val errIn = PipedInputStream(1024)
            private val errOut = PipedOutputStream(errIn)
            private val inSink = object : OutputStream() {
                override fun write(b: Int) {}
                override fun close() {
                    stdinClosed.set(true)
                    alive.set(false)
                    runCatching { outOut.close() }
                    runCatching { errOut.close() }
                }
            }

            init {
                Thread({
                    val compact = activeContractJson.lines().joinToString("") { it.trim() } + "\n"
                    runCatching {
                        outOut.write(compact.toByteArray(StandardCharsets.UTF_8))
                        outOut.flush()
                    }
                    // Block until stdin is closed (simulating a2hctl watch polling STDIN_FILENO)
                    while (alive.get() && !stdinClosed.get()) {
                        try { Thread.sleep(10) } catch (_: InterruptedException) { break }
                    }
                    runCatching { outOut.close() }
                    runCatching { errOut.close() }
                }, "fake-watch").apply {
                    isDaemon = true
                    start()
                }
            }

            override fun getOutputStream(): OutputStream = inSink
            override fun getInputStream(): InputStream = outIn
            override fun getErrorStream(): InputStream = errIn
            override fun isAlive(): Boolean = alive.get()
            override fun waitFor(): Int = 0
            override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = !alive.get()
            override fun exitValue(): Int = 0
            override fun destroy() {
                // Simulate EPERM: destroy() alone cannot kill uid=0 child — only closing pipes terminates it!
            }
        }

        val client = RootClient(PersistentRootShell(), watchProcessFactory = { watchProc })
        runBlocking {
            val job = launch {
                client.watch(
                    onConnected = {},
                    onSnapshot = {
                        stdinOpenDuringSnapshot.set(!stdinClosed.get())
                        delivered.incrementAndGet()
                    },
                )
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (delivered.get() == 0 && System.nanoTime() < deadline) {
                delay(10)
            }
            assertEquals(1, delivered.get())
            assertTrue("stdin pipe must stay open while watch is streaming", stdinOpenDuringSnapshot.get())
            assertFalse("stdin pipe must not close before cancel", stdinClosed.get())

            // Cancel simulates Activity.onStop()
            job.cancel()
            job.join()
            assertTrue("stdin pipe must close immediately on cancel to self-exit a2hctl watch", stdinClosed.get())
            assertFalse("watch child must exit on pipe close even when destroy() gets EPERM", watchProc.isAlive)
        }
    }

    @Test
    fun resonanceRippleRingBufferSupportsConcurrentOverlappingTaps() {
        val ring = ResonanceRippleRingBuffer(capacity = 8, maxAgeSec = 2.45f)
        assertEquals(0, ring.activeCount())

        // No-op advance when empty
        ring.advance(0.10f)
        assertEquals(0, ring.activeCount())

        // Rapid taps allocate distinct slots without overwriting in-flight waves
        val s0 = ring.spawn(0.2f, 0.3f, 0.9f)
        ring.advance(0.15f)
        val s1 = ring.spawn(0.7f, 0.6f, 1.0f)
        ring.advance(0.15f)
        val s2 = ring.spawn(0.5f, 0.4f, 0.85f)

        assertEquals(0, s0)
        assertEquals(1, s1)
        assertEquals(2, s2)
        assertEquals(3, ring.activeCount())
        assertEquals(0.30f, ring.age(0), 1e-4f)
        assertEquals(0.15f, ring.age(1), 1e-4f)
        assertEquals(0.0f, ring.age(2), 1e-4f)

        // Fill remaining 5 slots (total 8 active)
        for (i in 3 until 8) {
            ring.advance(0.05f)
            assertEquals(i, ring.spawn(0.1f * i, 0.5f, 1.0f))
        }
        assertEquals(8, ring.activeCount())

        // 9th concurrent tap recycles the oldest slot (slot 0), leaving slots 1..7 untouched
        val recycled = ring.spawn(0.95f, 0.95f, 1.1f)
        assertEquals(0, recycled)
        assertEquals(0.0f, ring.age(0), 1e-4f)
        assertTrue(ring.age(1) > 0.35f)
        assertEquals(8, ring.activeCount())

        // Advance past maxAgeSec (2.45s) -> all ripples expire cleanly
        ring.advance(2.50f)
        assertEquals(0, ring.activeCount())
    }

    @Test
    fun appearancePreferencesDefaultsSanitizationAndMonetSeeds() {
        val defaults = AppearancePreferences()
        assertEquals("system", defaults.theme)
        assertFalse(defaults.monet)
        assertEquals(0, defaults.accentSeedIndex)
        assertEquals("tonal", defaults.paletteStyle)
        assertEquals(GlassIntensity.STANDARD, defaults.glassIntensity)
        assertFalse(defaults.reduceMotion)
        assertTrue(defaults.hapticsEnabled)
        assertTrue(defaults.predictiveBack)
        assertTrue(defaults.effectiveGlassEnabled)

        // Effective glass disabled under reduceMotion or OFF
        assertFalse(defaults.copy(reduceMotion = true).effectiveGlassEnabled)
        assertFalse(defaults.copy(glassIntensity = GlassIntensity.OFF).effectiveGlassEnabled)

        // Backward-compatible sanitization guards out-of-range persisted prefs
        assertEquals("system", AppearancePreferences.sanitizeTheme("legacy_unknown"))
        assertEquals("dark", AppearancePreferences.sanitizeTheme("dark"))
        assertEquals("light", AppearancePreferences.sanitizeTheme("light"))
        assertEquals(0, AppearancePreferences.sanitizeAccentSeedIndex(-5))
        assertEquals(AppearancePreferences.MAX_ACCENT_SEED_INDEX, AppearancePreferences.sanitizeAccentSeedIndex(99))
        assertEquals("tonal", AppearancePreferences.sanitizePaletteStyle("invalid"))
        assertEquals("vibrant", AppearancePreferences.sanitizePaletteStyle("vibrant"))
        assertEquals("neutral", AppearancePreferences.sanitizePaletteStyle("neutral"))

        // Curated 7 HyperAccentSeeds: index 0 = system wallpaper (null), 1..6 = concrete colors
        assertEquals(7, HyperAccentSeeds.size)
        assertEquals(AppearancePreferences.MAX_ACCENT_SEED_INDEX, HyperAccentSeeds.lastIndex)
        assertNull(HyperAccentSeeds[0].second)
        for (i in 1..6) {
            assertNotNull(HyperAccentSeeds[i].second)
        }
    }

    @Test
    fun oklchHarmonicColorShiftsChromaticAndPreservesMonochrome() {
        val hyperBlue = Color(0xFF3482FF)
        val shiftedLight = deriveHarmonicColor(hyperBlue, -30f, isDark = false)
        val shiftedDark = deriveHarmonicColor(hyperBlue, +28f, isDark = true)
        assertTrue("Chromatic shift should preserve chroma", shiftedLight.toOkLch().c > 15f)
        assertTrue("Dark harmonic should stay luminous", shiftedDark.toOkLch().l >= 60f)

        // Monochrome gray input must NOT inject phantom saturation
        val mono = Color(0xFF808080)
        val monoDark = deriveHarmonicColor(mono, -30f, isDark = true)
        val monoLight = deriveHarmonicColor(mono, +28f, isDark = false)
        assertTrue("Monochrome dark must stay achromatic", monoDark.toOkLch().c < 6f)
        assertTrue("Monochrome light must stay achromatic", monoLight.toOkLch().c < 6f)
    }

    /**
     * In-memory fake shell process implementing the delimited protocol of [RootShellFramer]
     * for deterministic, platform-independent JVM testing of [PersistentRootShell].
     */
    private class FakeShellProcess(
        private val failAfterCommands: Int = Int.MAX_VALUE,
        private val hangForever: Boolean = false,
    ) : Process() {
        private val alive = AtomicBoolean(true)
        private val stdinPipeIn = PipedInputStream(8192)
        private val stdinPipeOut = PipedOutputStream(stdinPipeIn)
        private val stdoutPipeIn = PipedInputStream(8192)
        private val stdoutPipeOut = PipedOutputStream(stdoutPipeIn)
        private val stderrPipeIn = PipedInputStream(8192)
        private val stderrPipeOut = PipedOutputStream(stderrPipeIn)
        private var exitVal = 0

        init {
            Thread({
                val tokenRegex = Regex("""'(__A2H_EOC_[^']+__)'""")
                val bodyRegex = Regex("""^\(\s*(.+?)\s*\);""")
                var handled = 0
                try {
                    BufferedReader(stdinPipeIn.reader(StandardCharsets.UTF_8)).use { reader ->
                        while (alive.get()) {
                            val line = reader.readLine() ?: break
                            if (line.trim() == "exit") break
                            if (hangForever) {
                                while (alive.get()) {
                                    try {
                                        Thread.sleep(25)
                                    } catch (_: InterruptedException) {
                                        break
                                    }
                                }
                                break
                            }
                            if (handled >= failAfterCommands) {
                                exitVal = 141
                                break
                            }
                            handled++
                            val tok = tokenRegex.find(line)?.groupValues?.get(1) ?: continue
                            val body = bodyRegex.find(line)?.groupValues?.get(1) ?: line
                            val rc = if (body == "exit73") 73 else 0
                            val outStr = if (rc == 0) "OK:$body\n\n$tok:0\n" else "\n$tok:$rc\n"
                            val errStr = if (rc == 0) "\n$tok\n" else "conflict\n\n$tok\n"
                            stdoutPipeOut.write(outStr.toByteArray(StandardCharsets.UTF_8))
                            stdoutPipeOut.flush()
                            stderrPipeOut.write(errStr.toByteArray(StandardCharsets.UTF_8))
                            stderrPipeOut.flush()
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    alive.set(false)
                    runCatching { stdoutPipeOut.close() }
                    runCatching { stderrPipeOut.close() }
                    runCatching { stdinPipeIn.close() }
                }
            }, "fake-root-shell").apply {
                isDaemon = true
                start()
            }
        }

        override fun getOutputStream(): OutputStream = stdinPipeOut
        override fun getInputStream(): InputStream = stdoutPipeIn
        override fun getErrorStream(): InputStream = stderrPipeIn
        override fun isAlive(): Boolean = alive.get()

        override fun waitFor(): Int {
            while (alive.get()) Thread.sleep(5)
            return exitVal
        }

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            val deadline = System.nanoTime() + unit.toNanos(timeout)
            while (alive.get() && System.nanoTime() < deadline) Thread.sleep(5)
            return !alive.get()
        }

        override fun exitValue(): Int {
            if (alive.get()) throw IllegalThreadStateException("still running")
            return exitVal
        }

        override fun destroy() {
            alive.set(false)
            runCatching { stdinPipeOut.close() }
            runCatching { stdoutPipeOut.close() }
            runCatching { stderrPipeOut.close() }
        }
    }
}
