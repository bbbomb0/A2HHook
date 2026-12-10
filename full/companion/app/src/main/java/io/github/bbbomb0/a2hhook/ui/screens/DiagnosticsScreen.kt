// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bbbomb0.a2hhook.R
import io.github.bbbomb0.a2hhook.data.A2hUiState
import io.github.bbbomb0.a2hhook.data.HardwareBadgeTone
import io.github.bbbomb0.a2hhook.data.IsolationTriState
import io.github.bbbomb0.a2hhook.data.MainTab
import io.github.bbbomb0.a2hhook.data.TelemetryHonesty
import io.github.bbbomb0.a2hhook.ui.components.AcousticSectionTitle
import io.github.bbbomb0.a2hhook.ui.components.ExpandableCardSection
import io.github.bbbomb0.a2hhook.ui.components.ExpandableChevron
import io.github.bbbomb0.a2hhook.ui.components.NonPredictiveBackGuard
import io.github.bbbomb0.a2hhook.ui.components.PredictiveBackPolicy
import io.github.bbbomb0.a2hhook.ui.components.SoftTonalBadge
import io.github.bbbomb0.a2hhook.ui.components.TopBannersAnchor
import io.github.bbbomb0.a2hhook.ui.components.acousticCardColors
import io.github.bbbomb0.a2hhook.ui.components.acousticCardRim
import io.github.bbbomb0.a2hhook.ui.components.isolationColors
import io.github.bbbomb0.a2hhook.ui.components.tactileClickable
import io.github.bbbomb0.a2hhook.ui.glass.LocalReduceMotion
import io.github.bbbomb0.a2hhook.ui.haptics.LocalTactileEngine
import io.github.bbbomb0.a2hhook.ui.haptics.TactileDriverTier
import io.github.bbbomb0.a2hhook.ui.haptics.TactilePrimitive
import io.github.bbbomb0.a2hhook.ui.theme.AcousticMotion
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import io.github.bbbomb0.a2hhook.ui.theme.monoTabular
import io.github.bbbomb0.a2hhook.ui.theme.tabular
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import java.util.Locale

private enum class LogFilter(val label: String) {
    ALL("全部"),
    ERROR("错误"),
    WARN("警告"),
    HAL("HAL/ALSA"),
    DSP("DSP/PCM"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsScreen(
    uiState: A2hUiState,
    predictiveBackEnabled: Boolean,
    listState: LazyListState,
    contentPadding: PaddingValues,
    scrollBehavior: ScrollBehavior,
    onRunDspTest: () -> Unit,
    onReprobe: () -> Unit,
    onRollback: () -> Unit,
    onSetLogging: (Boolean) -> Unit,
    onExportDiag: () -> Unit,
    onRefreshLogs: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current
    val reduceMotion = LocalReduceMotion.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snap = uiState.snapshot
    val locked = uiState.isPreRebootLocked

    // 4-Layer Honest Diagnostic Accordion state (preserved across tab switches)
    var l1Expanded by rememberSaveable { mutableStateOf(false) }
    var l2Expanded by rememberSaveable { mutableStateOf(true) }
    var l3Expanded by rememberSaveable { mutableStateOf(true) }
    var l4Expanded by rememberSaveable { mutableStateOf(true) }
    var lraExpanded by rememberSaveable { mutableStateOf(true) }
    var logsExpanded by rememberSaveable { mutableStateOf(false) }

    var showRollbackDialog by rememberSaveable { mutableStateOf(false) }
    var logFilter by rememberSaveable { mutableStateOf(LogFilter.ALL) }
    val sweepProgress = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        if (uiState.logs.isEmpty()) onRefreshLogs()
    }

    val filteredLogs = remember(uiState.logs, logFilter) {
        when (logFilter) {
            LogFilter.ALL -> uiState.logs
            LogFilter.ERROR -> uiState.logs.filter { line ->
                val l = line.lowercase(Locale.ROOT)
                l.contains("error") || l.contains("fail") || l.contains("rc=78") || l.contains("unsupported")
            }
            LogFilter.WARN -> uiState.logs.filter { line ->
                val l = line.lowercase(Locale.ROOT)
                l.contains("warn") || l.contains("retry") || l.contains("conflict") || l.contains("rollback") || l.contains("fallback")
            }
            LogFilter.HAL -> uiState.logs.filter { line ->
                val l = line.lowercase(Locale.ROOT)
                l.contains("hal") || l.contains("tier") || l.contains("is_a2h_app") || l.contains("pool") || l.contains("alsa") || l.contains("cs35l43")
            }
            LogFilter.DSP -> uiState.logs.filter { line ->
                val l = line.lowercase(Locale.ROOT)
                l.contains("dsp") || l.contains("pcm") || l.contains("tdm") || l.contains("lease") || l.contains("xrun") || l.contains("a2fp")
            }
        }
    }

    val coloredLogText = remember(filteredLogs, uiState.logsLoading, semantic.error, semantic.warning, scheme.primary, scheme.onSurfaceVariantSummary) {
        if (filteredLogs.isEmpty()) {
            buildAnnotatedString {
                withStyle(SpanStyle(color = scheme.onSurfaceVariantSummary)) {
                    append(if (uiState.logsLoading) "翻日志中…" else "风平浪静，暂无匹配日志。")
                }
            }
        } else {
            buildAnnotatedString {
                filteredLogs.forEachIndexed { idx, line ->
                    val lower = line.lowercase(Locale.ROOT)
                    val color = when {
                        lower.contains("error") || lower.contains("fail") || lower.contains("unsupported") -> semantic.error
                        lower.contains("warn") || lower.contains("retry") || lower.contains("rollback") || lower.contains("fallback") -> semantic.warning
                        lower.contains("hal") || lower.contains("tier") || lower.contains("alsa") || lower.contains("dsp") -> scheme.primary
                        else -> scheme.onSurfaceVariantSummary
                    }
                    withStyle(SpanStyle(color = color)) {
                        append(line)
                    }
                    if (idx < filteredLogs.lastIndex) append('\n')
                }
            }
        }
    }

    val l1 = snap?.diagnostics?.l1Hal
    val l2 = snap?.diagnostics?.l2Policy
    val l3 = snap?.diagnostics?.l3AlsaLease
    val l4 = snap?.diagnostics?.l4PcmLive
    val isStockLive = TelemetryHonesty.isSpeakerStockA2hLive(snap)
    val isPath2Live = TelemetryHonesty.isPath2Live(snap)

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .scrollEndHaptic()
            .overScrollVertical()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        contentPadding = PaddingValues(
            top = contentPadding.calculateTopPadding() + 4.dp,
            bottom = contentPadding.calculateBottomPadding(),
        ),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        // Permanent index-0 sentinel prevents dynamic banners from overlapping expanded TopAppBar title
        item(key = "top_banners_anchor") {
            TopBannersAnchor(
                staged = uiState.stagedUpgrade,
                banner = uiState.banner,
                currentTab = MainTab.DIAGNOSTICS,
                onDismissBanner = onDismissBanner,
            )
        }

        // Section 1: 4-Layer Honest Diagnostic Accordion
        item(key = "diag_4layer_title") {
            AcousticSectionTitle(text = "四层体检（不掺水）")
        }

        // L1 — HAL Patch & RW .bss Pool
        item(key = "diag_l1_card") {
            val hal = snap?.hal
            val summary = when {
                hal == null -> "等引擎回报中"
                hal.pid > 0 -> "PID ${hal.pid} · ${l1?.poolMagic?.ifBlank { "A2H2" } ?: "A2H2"} · ${if (hal.tier1OffsetsOk) "Tier-0+1" else "Tier-0"}"
                else -> "未见 Audio HAL"
            }
            val (badge, bg, fg) = when {
                hal == null -> Triple("未知", semantic.chipNeutralBg, scheme.onSurfaceVariantSummary)
                l1?.stockSuppressedForPath2 == true -> Triple("Path2 让路", scheme.tertiaryContainer, scheme.onTertiaryContainer)
                hal.tier1OffsetsOk -> Triple("Tier-0+1", semantic.successContainer, semantic.success)
                hal.isA2hAppVa.isNotBlank() -> Triple("Tier-0", scheme.tertiaryContainer, scheme.onTertiaryContainer)
                else -> Triple("未解析", semantic.warningContainer, semantic.warning)
            }

            ExpandableCardSection(
                expanded = l1Expanded,
                onToggle = { l1Expanded = !l1Expanded },
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                header = { expanded, onHeaderClick ->
                    BasicComponent(
                        title = "L1 · HAL 与共享池",
                        summary = summary,
                        startAction = {
                            DiagIconBox(R.drawable.ic_cpu, scheme.tertiaryContainer, scheme.onTertiaryContainer)
                        },
                        endActions = {
                            SoftTonalBadge(text = badge, containerColor = bg, contentColor = fg)
                            Spacer(Modifier.width(6.dp))
                            ExpandableChevron(expanded = expanded)
                        },
                        onClick = onHeaderClick,
                    )
                },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TelemetryRow("HAL 进程", hal?.process?.ifBlank { "—" } ?: "—")
                    TelemetryRow("PID / 页大小", if (hal != null && hal.pid > 0) "${hal.pid} · ${hal.pageSize} B" else "—", mono = true)
                    TelemetryRow("Build-ID", hal?.buildId?.take(24)?.ifBlank { "—" } ?: "—", mono = true)
                    TelemetryRow("is_A2H_app / 池", if (hal != null && hal.isA2hAppVa.isNotBlank()) "${hal.isA2hAppVa} · ${hal.rwPoolVa} (${hal.rwTailBytes} B)" else "—", mono = true)
                    TelemetryRow("魔数 / 有效模式", if (l1 != null) "${l1.poolMagic.ifBlank { "A2H2" }} · ${l1.poolModeEffective.ifBlank { snap.config.mode }}" else "—", mono = true)
                    TelemetryRow("原厂池抑止", if (l1?.stockSuppressedForPath2 == true) "已抑止（让路 TDM）" else "未抑止（直通就绪）")
                    TelemetryRow("池占用", "${uiState.sync.effectiveBytesUsed} / ${uiState.sync.effectiveBytesMax} B (${uiState.sync.effectiveActiveCount} 款)", mono = true)
                    TelemetryRow(
                        "回滚备份 / 自愈",
                        if (hal != null) {
                            "${if (l1?.rollbackVerifiedAgainstDisk == true) "磁盘一致" else if (hal.rollbackArmed) "ARB2 就绪" else "未武装"} · 自愈 ${hal.restartsRecovered} 次"
                        } else "—",
                    )

                    val offsets = hal?.structOffsets?.asDisplayPairs().orEmpty()
                    if (offsets.isNotEmpty()) {
                        HorizontalDivider(thickness = 0.75.dp, color = scheme.dividerLine, modifier = Modifier.padding(vertical = 2.dp))
                        Text(
                            text = "Tier-1 偏移 (${offsets.size})",
                            color = scheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            offsets.forEach { (name, off) ->
                                Row(
                                    modifier = Modifier
                                        .squircleSurface(color = semantic.nestedWell, cornerRadius = 9.dp)
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Text(name, color = scheme.onSurfaceVariantSummary, style = MiuixTheme.textStyles.footnote1.copy(fontSize = 10.5.sp))
                                    Text(off, color = scheme.primary, style = MiuixTheme.textStyles.footnote1.monoTabular().copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold))
                                }
                            }
                        }
                    }
                }
            }
        }

        // L2 — Policy & Concurrent UID Arbiter (short Chinese pill prevents header wrapping!)
        item(key = "diag_l2_card") {
            val l2Badge = TelemetryHonesty.resolveL2PolicyBadge(
                l2 = l2,
                isStockLive = isStockLive,
                isPath2Live = isPath2Live,
            )
            val badge = l2Badge.label
            val (bg, fg) = when (l2Badge.tone) {
                HardwareBadgeTone.LIVE -> semantic.successContainer to semantic.success
                HardwareBadgeTone.WARNING -> semantic.warningContainer to semantic.warning
                HardwareBadgeTone.ERROR -> semantic.errorContainer to semantic.error
                HardwareBadgeTone.NEUTRAL -> semantic.chipNeutralBg to scheme.onSurfaceVariantSummary
            }

            ExpandableCardSection(
                expanded = l2Expanded,
                onToggle = { l2Expanded = !l2Expanded },
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                header = { expanded, onHeaderClick ->
                    BasicComponent(
                        title = "L2 · 策略与 UID 裁决",
                        summary = if (l2 != null) {
                            "放行 ${l2.authorizedUids.size} · 屏蔽 ${l2.blockedUids.size} · #${l2.scopeGeneration}"
                        } else "等策略回报中",
                        startAction = {
                            DiagIconBox(R.drawable.ic_layers, bg, fg)
                        },
                        endActions = {
                            SoftTonalBadge(text = badge, containerColor = bg, contentColor = fg, showDot = l2?.captureState == "capturing")
                            Spacer(Modifier.width(6.dp))
                            ExpandableChevron(expanded = expanded)
                        },
                        onClick = onHeaderClick,
                    )
                },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TelemetryRow("当前路径", l2?.activePath?.ifBlank { "none" } ?: "—", mono = true)
                    TelemetryRow("当前路由", if (snap != null) routeDisplayName(snap.playback.activeRoute) else "—")
                    if (snap?.playback?.usbHiresDirect == true) {
                        TelemetryRow("USB Hi-Res 直通", "已侦测（只读避让）")
                    }
                    TelemetryRow("门控原因", l2?.blockReason?.ifBlank { "无" } ?: "—", mono = true)
                    TelemetryRow("通话保护", if (l2?.callBlocked == true) "已硬阻断（零采集）" else "正常")
                    TelemetryRow("采集格式", if (l2 != null) "${l2.captureState} · ${l2.captureRateHz} Hz / ${l2.captureChannels}ch" else "—", mono = true)
                    TelemetryRow("CaptureClock", if (l2?.captureClockStable == true) "已锁定" else "待机")
                    TelemetryRow("零帧 / MUTE_HAPTIC", if (l2 != null) "zero=${l2.rawZeroWindows} · ignored=${l2.muteHapticIgnoredCount}" else "—", mono = true)
                    TelemetryRow(
                        "放行 UID",
                        l2?.authorizedUids?.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "无",
                        mono = true,
                    )
                    TelemetryRow(
                        "屏蔽 UID",
                        l2?.blockedUids?.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "无",
                        mono = true,
                    )
                }
            }
        }

        // L3 — ALSA Hardware, 12/12 CS35L43 SmartPA Isolation & Lease (Honest Tri-State: PASS / STANDBY / FAIL)
        item(key = "diag_l3_card") {
            val hw = snap?.hardware
            val isoState = l3?.resolveIsolationState() ?: IsolationTriState.STANDBY
            val (isoBg, isoFg) = isolationColors(isoState)
            val isoTileValue = when {
                l3 == null -> "—"
                isoState == IsolationTriState.PASS -> "${l3.cs35l43ChecksPassed}/${l3.cs35l43ChecksTotal}"
                isoState == IsolationTriState.STANDBY -> "未占通道"
                else -> "${l3.cs35l43ChecksPassed}/${l3.cs35l43ChecksTotal} 异常"
            }
            val (badge, bg, fg) = when {
                l3 == null -> Triple("未知", semantic.chipNeutralBg, scheme.onSurfaceVariantSummary)
                l3.busyForeign -> Triple("外部占用", semantic.warningContainer, semantic.warning)
                isoState == IsolationTriState.PASS -> Triple("${l3.cs35l43ChecksPassed}/${l3.cs35l43ChecksTotal} 零串音", isoBg, isoFg)
                isoState == IsolationTriState.FAIL -> Triple("${l3.cs35l43ChecksPassed}/${l3.cs35l43ChecksTotal} 异常", isoBg, isoFg)
                else -> Triple("未占通道", isoBg, isoFg)
            }
            val srcText = l3?.hapticsSource?.ifBlank { hw?.hapticsSource ?: "—" } ?: "—"
            val srcIsLive = srcText.equals("A2H", true) && (isPath2Live || isStockLive)

            ExpandableCardSection(
                expanded = l3Expanded,
                onToggle = { l3Expanded = !l3Expanded },
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                header = { expanded, onHeaderClick ->
                    BasicComponent(
                        title = "L3 · ALSA 硬件与隔离",
                        summary = if (l3 != null) {
                            "Source=$srcText · ASP ${l3.aspA2hSlot}/${l3.aspPcmSlot} · Lease=${l3.leaseOwner}"
                        } else "CS40L26A + 双 CS35L43 隔离",
                        startAction = {
                            DiagIconBox(R.drawable.ic_waves, bg, fg)
                        },
                        endActions = {
                            SoftTonalBadge(text = badge, containerColor = bg, contentColor = fg, showDot = l3?.leaseHeld == true)
                            Spacer(Modifier.width(6.dp))
                            ExpandableChevron(expanded = expanded)
                        },
                        onClick = onHeaderClick,
                    )
                },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        HardwareMetricTile(
                            label = "Haptics Source",
                            value = srcText,
                            accent = if (srcIsLive) semantic.success else scheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        HardwareMetricTile(
                            label = "扬声器隔离",
                            value = isoTileValue,
                            accent = isoFg,
                            modifier = Modifier.weight(1f),
                        )
                        HardwareMetricTile(
                            label = "LRA f0",
                            value = if (hw != null && hw.lraF0Hz > 0f) String.format(Locale.US, "%.1f Hz", hw.lraF0Hz) else "—",
                            accent = scheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    TelemetryRow("DSP / Guardian", if (l3 != null) "${l3.dspPid} / ${l3.guardianPid} (${if (l3.dspConnected) "在线" else "离线"})" else "—", mono = true)
                    TelemetryRow("租约 (A2DL)", if (l3 != null) "${l3.leaseOwner} · gen=${l3.leaseGeneration} · foreign=${l3.busyForeign}" else "—", mono = true)
                    TelemetryRow("ASP / DL3", if (l3 != null) "A2H=${l3.aspA2hSlot} PCM=${l3.aspPcmSlot} · CH3=${if (l3.dl3Ch3On) "On" else "Off"} CH4=${if (l3.dl3Ch4On) "On" else "Off"}" else "—", mono = true)
                    TelemetryRow("Bypass / DVL / SVC", if (hw != null) "${if (hw.dspBypass) "On" else "Off"} · ${if (hw.dvlAlgoEnable) "开" else "关"} · ${if (hw.svcAlgoEnable) "开" else "关"}" else "—", mono = true)
                    if (l3 != null && isoState == IsolationTriState.FAIL && l3.cs35l43FailedControl.isNotBlank()) {
                        TelemetryRow("异常控件", l3.cs35l43FailedControl, mono = true)
                    }
                }
            }
        }

        // L4 — Live PCM Frames, Clocks & Real Sink (STOPPED is ALWAYS neutral, never green!)
        item(key = "diag_l4_card") {
            val pcmBadge = TelemetryHonesty.resolveHardwarePcmBadge(snap)
            val isRunning = l4?.pcmState.equals("RUNNING", ignoreCase = true)
            val badgeLabel = when {
                l4 == null -> "未知"
                l4.fallbackActive && isRunning -> "旁路回退"
                else -> pcmBadge.label
            }
            val (bg, fg) = when (pcmBadge.tone) {
                HardwareBadgeTone.LIVE -> semantic.successContainer to semantic.success
                HardwareBadgeTone.WARNING -> semantic.warningContainer to semantic.warning
                HardwareBadgeTone.ERROR -> semantic.errorContainer to semantic.error
                HardwareBadgeTone.NEUTRAL -> semantic.chipNeutralBg to scheme.onSurfaceVariantSummary
            }

            ExpandableCardSection(
                expanded = l4Expanded,
                onToggle = { l4Expanded = !l4Expanded },
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                header = { expanded, onHeaderClick ->
                    BasicComponent(
                        title = "L4 · PCM 帧与真输出",
                        summary = if (l4 != null) {
                            "${l4.activeSink} · XRUN=${l4.xrunCount} · ${l4.delayCompMs}ms"
                        } else "帧指针与延迟线遥测",
                        startAction = {
                            DiagIconBox(R.drawable.ic_activity, bg, fg)
                        },
                        endActions = {
                            SoftTonalBadge(
                                text = badgeLabel,
                                containerColor = bg,
                                contentColor = fg,
                                showDot = pcmBadge.tone == HardwareBadgeTone.LIVE,
                            )
                            Spacer(Modifier.width(6.dp))
                            ExpandableChevron(expanded = expanded)
                        },
                        onClick = onHeaderClick,
                    )
                },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TelemetryRow(
                        "真实输出",
                        activeSinkDisplayLabel(
                            activeSink = l4?.activeSink.orEmpty(),
                            fallback = l4?.fallbackActive == true,
                            stockLive = isStockLive,
                        ),
                    )
                    if (l4?.fallbackActive == true) {
                        TelemetryRow("回退原因", l4.fallbackReason.ifBlank { "TDM A2H 暂不可用" })
                    }
                    TelemetryRow("PCM / 状态", if (l4 != null) "${l4.pcmDevice.ifBlank { "—" }} · ${l4.pcmState}" else "—", mono = true)
                    TelemetryRow("appl / hw", if (l4 != null) "${l4.applPtr} / ${l4.hwPtr}" else "—", mono = true)
                    TelemetryRow("提交 / 已播 / 队列", if (l4 != null) "${l4.submittedFrames} / ${l4.playedFrames} / ${l4.queuedFrames} f" else "—", mono = true)
                    TelemetryRow("XRUN / 延迟 / vibe", if (l4 != null) "${l4.xrunCount} · ${l4.delayCompMs}ms · vibe=${l4.vibeState}" else "—", mono = true)
                }
            }
        }

        // Section 2: LRA Tactile & TDM DSP Self-Test Bench
        item(key = "lra_title") {
            AcousticSectionTitle(text = "马达验货台")
        }

        item(key = "lra_bench_card") {
            val sweepDurationMs = tactile?.sweepDurationMs ?: 370
            val engineShortLabel = when (tactile?.driverTier) {
                TactileDriverTier.PWLE_ENVELOPE -> "PWLE 包络"
                TactileDriverTier.COMPOSITION_PRIMITIVES -> "LRA 原语"
                TactileDriverTier.AMPLITUDE_WAVEFORM -> "振幅波形"
                TactileDriverTier.PREDEFINED_EFFECTS, null -> "系统预置"
            }
            val benchDesc = when (tactile?.driverTier) {
                TactileDriverTier.PWLE_ENVELOPE ->
                    "系统已开 PWLE，直接跑 4 点连续扫频。"
                TactileDriverTier.COMPOSITION_PRIMITIVES ->
                    "系统没开 PWLE，已切到多原语序列实测。"
                TactileDriverTier.AMPLITUDE_WAVEFORM ->
                    "ROM 未开放 PWLE/原语，用多段波形验马达；真 TDM 链路请点下方硬件自测。"
                TactileDriverTier.PREDEFINED_EFFECTS, null ->
                    "用系统预置振感检验马达响应。"
            }

            ExpandableCardSection(
                expanded = lraExpanded,
                onToggle = { lraExpanded = !lraExpanded },
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                header = { expanded, onHeaderClick ->
                    BasicComponent(
                        title = "手感与 TDM 自检",
                        startAction = {
                            DiagIconBox(R.drawable.ic_vibrate, scheme.tertiaryContainer, scheme.onTertiaryContainer)
                        },
                        endActions = {
                            SoftTonalBadge(
                                text = engineShortLabel,
                                containerColor = scheme.tertiaryContainer,
                                contentColor = scheme.onTertiaryContainer,
                            )
                            Spacer(Modifier.width(6.dp))
                            ExpandableChevron(expanded = expanded)
                        },
                        onClick = onHeaderClick,
                    )
                },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = benchDesc,
                        color = scheme.onSurfaceVariantSummary,
                        style = MiuixTheme.textStyles.footnote1,
                    )

                    // Local LRA Resonance Sweep CTA
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .tactileClickable {
                                tactile?.resonanceSweep()
                                scope.launch {
                                    sweepProgress.snapTo(0f)
                                    sweepProgress.animateTo(1f, tween(sweepDurationMs, easing = LinearEasing))
                                    sweepProgress.snapTo(0f)
                                }
                            }
                            .squircleSurface(color = scheme.tertiaryContainer, cornerRadius = 14.dp)
                            .clip(RoundedCornerShape(14.dp)),
                    ) {
                        if (sweepProgress.value > 0f) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(sweepProgress.value)
                                    .fillMaxHeight()
                                    .background(scheme.primary.copy(alpha = 0.22f)),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_zap),
                                contentDescription = null,
                                tint = scheme.onTertiaryContainer,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(
                                text = if (sweepProgress.value > 0f) "正在抖动扫频…" else "本地扫频试振 · $sweepDurationMs ms",
                                color = scheme.onTertiaryContainer,
                                style = MiuixTheme.textStyles.button.tabular().copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }

                    // Discrete TICK / CLICK / THUD buttons
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TactilePrimitive.entries.forEach { primitive ->
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .tactileClickable(pressedScale = 0.93f) { tactile?.primitiveTest(primitive) }
                                    .squircleSurface(color = semantic.nestedWell, cornerRadius = 12.dp)
                                    .padding(vertical = 10.dp, horizontal = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = primitive.label,
                                    color = scheme.onSurface,
                                    style = MiuixTheme.textStyles.footnote1.monoTabular().copy(fontWeight = FontWeight.SemiBold),
                                )
                                Text(
                                    text = primitive.desc,
                                    color = scheme.onSurfaceVariantSummary,
                                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 10.5.sp),
                                )
                            }
                        }
                    }

                    HorizontalDivider(thickness = 0.75.dp, color = scheme.dividerLine)

                    // Real TDM DSP Hardware Sink Self-Test (`a2hctl dsp-test`)
                    // IMPORTANT: Do NOT trigger in-app haptic feedback before running `dsp-test` —
                    // firing CS40L26 (`vibe_state=1`) races with TDM write_pcm (`-ECANCELED` / errno=125)!
                    Button(
                        onClick = onRunDspTest,
                        enabled = !locked && uiState.busyAction == null,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = if (uiState.busyAction == "dsp_test") {
                                "正在实测 TDM 链路…"
                            } else {
                                "TDM 硬件链路自测"
                            },
                            color = scheme.onPrimary,
                        )
                    }

                    val lastTest = uiState.lastDspTest
                    if (lastTest != null) {
                        val testContainer = when {
                            lastTest.ok && !lastTest.fallbackActive -> semantic.successContainer
                            lastTest.ok -> semantic.warningContainer
                            else -> semantic.errorContainer
                        }
                        val testAccent = when {
                            lastTest.ok && !lastTest.fallbackActive -> semantic.success
                            lastTest.ok -> semantic.warning
                            else -> semantic.error
                        }
                        val sinkText = lastTest.activeSink.takeIf { it.isNotBlank() && it != "none" } ?: "—"
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .squircleSurface(
                                    color = testContainer,
                                    cornerRadius = 12.dp,
                                )
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "上次结果：${if (lastTest.ok) "通过" else "未通过"} · $sinkText",
                                color = if (lastTest.ok) scheme.onSurface else testAccent,
                                style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildString {
                                    append("f0=${String.format(Locale.US, "%.1f", lastTest.f0Hz)}Hz")
                                    append(" · vibe=${lastTest.vibeStatePeak}")
                                    if (lastTest.writeErrno != 0) append(" · err=${lastTest.writeErrno}")
                                    append(" · 还原=${if (lastTest.alsaRestored) "✓" else "✗"}")
                                },
                                color = scheme.onSurfaceVariantSummary,
                                style = MiuixTheme.textStyles.footnote1.monoTabular().copy(fontSize = 11.sp),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "appl=${lastTest.applPtr} · hw=${lastTest.hwPtr}",
                                color = scheme.onSurfaceVariantSummary,
                                style = MiuixTheme.textStyles.footnote1.monoTabular().copy(fontSize = 11.sp),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!lastTest.ok) {
                                Text(
                                    text = TelemetryHonesty.formatDspTestFailureReason(
                                        parsed = lastTest,
                                        apiMessage = null,
                                        stderr = "",
                                        exitCode = 1,
                                    ),
                                    color = scheme.onSurfaceVariantSummary,
                                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.sp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Section 3: Safe Engine Maintenance & Structured Logs
        item(key = "maintenance_title") {
            AcousticSectionTitle(text = "维护与日志")
        }

        item(key = "safe_actions_card") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                    .acousticCardRim(20.dp),
                cornerRadius = 20.dp,
                colors = acousticCardColors(),
            ) {
                BasicComponent(
                    title = if (uiState.busyAction == "reprobe") "重新体检中…" else "重新探测并同步",
                    summary = "刷新 HAL 符号、ALSA 隔离与 DSP 链路",
                    startAction = {
                        Icon(
                            painter = painterResource(R.drawable.ic_refresh_cw),
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.padding(end = 6.dp).size(21.dp),
                        )
                    },
                    enabled = !locked && uiState.busyAction == null,
                    onClick = {
                        tactile?.modeSwitch()
                        onReprobe()
                    },
                )
                BasicComponent(
                    title = if (uiState.busyAction == "rollback") "正在回滚原厂…" else "安全回滚至原厂",
                    titleColor = BasicComponentDefaults.titleColor(color = semantic.error),
                    summary = "释放租约并写回 160 B 原厂指令，不断音",
                    startAction = {
                        Icon(
                            painter = painterResource(R.drawable.ic_rotate_ccw),
                            contentDescription = null,
                            tint = semantic.error,
                            modifier = Modifier.padding(end = 6.dp).size(21.dp),
                        )
                    },
                    enabled = !locked && uiState.busyAction == null,
                    onClick = {
                        tactile?.tabSwitch()
                        showRollbackDialog = true
                    },
                )
                SwitchPreference(
                    title = "记录诊断日志",
                    summary = "a2h_v2.log 自动轮转（上限 256 KB）",
                    startAction = {
                        Icon(
                            painter = painterResource(R.drawable.ic_file_text),
                            contentDescription = null,
                            tint = semantic.success,
                            modifier = Modifier.padding(end = 6.dp).size(21.dp),
                        )
                    },
                    checked = snap?.config?.logging ?: true,
                    enabled = !locked,
                    onCheckedChange = { checked ->
                        tactile?.appToggle(checked)
                        onSetLogging(checked)
                    },
                )
                ArrowPreference(
                    title = "导出诊断包",
                    summary = "含 L1–L4 遥测、probe 与近 200 行日志",
                    startAction = {
                        Icon(
                            painter = painterResource(R.drawable.ic_download),
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.padding(end = 6.dp).size(21.dp),
                        )
                    },
                    onClick = {
                        tactile?.tabSwitch()
                        onExportDiag()
                    },
                )
            }
        }

        // Collapsible Structured Monospace Log Viewer
        item(key = "logs_card") {
            ExpandableCardSection(
                expanded = logsExpanded,
                onToggle = {
                    val next = !logsExpanded
                    logsExpanded = next
                    if (next && uiState.logs.isEmpty()) onRefreshLogs()
                },
                modifier = Modifier.padding(horizontal = 12.dp),
                header = { expanded, onHeaderClick ->
                    BasicComponent(
                        title = "实时日志",
                        summary = when {
                            uiState.logsLoading && uiState.logs.isEmpty() -> "翻日志中…"
                            uiState.logs.isEmpty() -> "点此展开读取"
                            expanded -> "${filteredLogs.size} / ${uiState.logs.size} 行"
                            else -> "${uiState.logs.size} 行 · 点此展开"
                        },
                        startAction = {
                            DiagIconBox(R.drawable.ic_file_text, semantic.nestedWell, scheme.onSurfaceVariantSummary)
                        },
                        endActions = {
                            IconButton(
                                onClick = {
                                    tactile?.tabSwitch()
                                    onRefreshLogs()
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_refresh_cw),
                                    contentDescription = "刷新日志",
                                    tint = scheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    tactile?.tabSwitch()
                                    val text = filteredLogs.joinToString("\n")
                                    if (text.isNotEmpty()) {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cm?.setPrimaryClip(ClipData.newPlainText("A2HHook Logs", text))
                                        Toast.makeText(context, "已复制 ${filteredLogs.size} 行", Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(context, "暂无日志可复制", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_copy),
                                    contentDescription = "复制日志",
                                    tint = scheme.onSurfaceVariantActions,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            ExpandableChevron(expanded = expanded)
                        },
                        onClick = onHeaderClick,
                    )
                },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        LogFilter.entries.forEach { f ->
                            val selected = f == logFilter
                            val bg by animateColorAsState(
                                targetValue = if (selected) scheme.tertiaryContainer else semantic.nestedWell,
                                animationSpec = AcousticMotion.fastEffects(),
                                label = "log_filter_${f.name}",
                            )
                            val fg by animateColorAsState(
                                targetValue = if (selected) scheme.onTertiaryContainer else scheme.onSurfaceVariantSummary,
                                animationSpec = AcousticMotion.fastEffects(),
                                label = "log_filter_fg_${f.name}",
                            )
                            Box(
                                modifier = Modifier
                                    .tactileClickable(role = Role.Tab, pressedScale = 0.94f) {
                                        tactile?.tabSwitch()
                                        logFilter = f
                                    }
                                    .clip(CircleShape)
                                    .background(bg)
                                    .padding(horizontal = 11.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = f.label,
                                    color = fg,
                                    style = MiuixTheme.textStyles.footnote1.copy(
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 260.dp)
                            .squircleSurface(color = semantic.nestedWell, cornerRadius = 12.dp)
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp),
                    ) {
                        Text(
                            text = coloredLogText,
                            style = MiuixTheme.textStyles.footnote1.monoTabular().copy(
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                            ),
                        )
                    }
                }
            }
        }
    }

    // Rollback double-confirmation dialog (native Miuix predictive back when ON, silent LIFO guard when OFF)
    OverlayDialog(
        show = showRollbackDialog,
        title = "确认安全回滚至原厂？",
        summary = "将立即停止 Path 2 DSP 并还原所有 ALSA 控件、写回 160 B 原厂 is_A2H_app 指令、清零共享池，并将模式切为「暂停」。不会重启音频服务。",
        onDismissRequest = { showRollbackDialog = false },
    ) {
        NonPredictiveBackGuard(
            enabled = PredictiveBackPolicy.shouldGuardWithoutPreview(
                canPop = showRollbackDialog,
                predictiveEnabled = predictiveBackEnabled,
                reduceMotion = reduceMotion,
            ),
            onBack = { showRollbackDialog = false },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TextButton(
                text = "取消",
                onClick = {
                    tactile?.tabSwitch()
                    showRollbackDialog = false
                },
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    tactile?.heavyClick()
                    showRollbackDialog = false
                    onRollback()
                },
                colors = ButtonDefaults.buttonColors(color = semantic.error),
                modifier = Modifier.weight(1f),
            ) {
                Text("确认回滚", color = scheme.onError)
            }
        }
    }
}

@Composable
private fun DiagIconBox(iconRes: Int, bg: Color, tint: Color) {
    Box(
        modifier = Modifier
            .padding(end = 6.dp)
            .size(38.dp)
            .squircleSurface(color = bg, cornerRadius = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(19.dp),
        )
    }
}

@Composable
private fun TelemetryRow(
    label: String,
    value: String,
    mono: Boolean = false,
) {
    val scheme = MiuixTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = scheme.onSurfaceVariantSummary,
            style = MiuixTheme.textStyles.footnote1,
            modifier = Modifier.padding(end = 12.dp),
        )
        Text(
            text = value,
            color = scheme.onSurface,
            style = if (mono) {
                MiuixTheme.textStyles.footnote1.monoTabular().copy(fontWeight = FontWeight.Medium)
            } else {
                MiuixTheme.textStyles.footnote1.tabular().copy(fontWeight = FontWeight.Medium)
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HardwareMetricTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    Column(
        modifier = modifier
            .squircleSurface(color = semantic.nestedWell, cornerRadius = 12.dp)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = label,
            color = scheme.onSurfaceVariantSummary,
            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 10.5.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            color = accent,
            style = MiuixTheme.textStyles.body2.monoTabular().copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
