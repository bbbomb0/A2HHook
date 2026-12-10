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
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import io.github.bbbomb0.a2hhook.BuildConfig
import io.github.bbbomb0.a2hhook.R
import io.github.bbbomb0.a2hhook.data.A2hUiState
import io.github.bbbomb0.a2hhook.ui.components.ExpandableCardSection
import io.github.bbbomb0.a2hhook.ui.components.ExpandableChevron
import io.github.bbbomb0.a2hhook.ui.components.SoftTonalBadge
import io.github.bbbomb0.a2hhook.ui.components.StatusNoticeBanner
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
import top.yukonga.miuix.kmp.basic.SmallTitle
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
    HAL("HAL"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LabScreen(
    uiState: A2hUiState,
    contentPadding: PaddingValues,
    scrollBehavior: ScrollBehavior,
    onReprobe: () -> Unit,
    onRollback: () -> Unit,
    onSetLogging: (Boolean) -> Unit,
    onExportDiag: () -> Unit,
    onRefreshLogs: () -> Unit,
    onOpenTheme: () -> Unit,
    onOpenAbout: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snap = uiState.snapshot

    // 4 calm collapsible diagnostic cards with preserved tab-switch expansion states
    var halExpanded by rememberSaveable { mutableStateOf(false) }       // DEFAULT COLLAPSED
    var hwExpanded by rememberSaveable { mutableStateOf(true) }         // DEFAULT EXPANDED (compact)
    var lraExpanded by rememberSaveable { mutableStateOf(true) }        // DEFAULT EXPANDED
    var logsExpanded by rememberSaveable { mutableStateOf(false) }      // DEFAULT COLLAPSED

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
                l.contains("warn") || l.contains("retry") || l.contains("conflict") || l.contains("rollback")
            }
            LogFilter.HAL -> uiState.logs.filter { line ->
                val l = line.lowercase(Locale.ROOT)
                l.contains("hal") || l.contains("tier") || l.contains("is_a2h_app") || l.contains("pool") || l.contains("alsa")
            }
        }
    }

    val coloredLogText = remember(filteredLogs, uiState.logsLoading, semantic.error, semantic.warning, scheme.primary, scheme.onSurfaceVariantSummary) {
        if (filteredLogs.isEmpty()) {
            buildAnnotatedString {
                withStyle(SpanStyle(color = scheme.onSurfaceVariantSummary)) {
                    append(if (uiState.logsLoading) "正在读取 a2h_v2.log…" else "暂无匹配的日志记录。")
                }
            }
        } else {
            buildAnnotatedString {
                filteredLogs.forEachIndexed { idx, line ->
                    val lower = line.lowercase(Locale.ROOT)
                    val color = when {
                        lower.contains("error") || lower.contains("fail") || lower.contains("unsupported") -> semantic.error
                        lower.contains("warn") || lower.contains("retry") || lower.contains("rollback") -> semantic.warning
                        lower.contains("hal") || lower.contains("tier") || lower.contains("alsa") -> scheme.primary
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

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .scrollEndHaptic()
            .overScrollVertical()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        contentPadding = PaddingValues(
            top = contentPadding.calculateTopPadding() + 4.dp,
            bottom = contentPadding.calculateBottomPadding(),
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (uiState.banner != null) {
            item(key = "lab_banner") {
                StatusNoticeBanner(
                    banner = uiState.banner,
                    onDismiss = onDismissBanner,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }

        // Section 1: 实时遥测
        item(key = "telemetry_title") {
            SmallTitle(text = "实时遥测")
        }

        // Collapsible Card 1: HAL 与动态偏移 (DEFAULT COLLAPSED)
        item(key = "hal_telemetry_card") {
            val hal = snap?.hal
            val collapsedSummary = when {
                hal == null -> "等待后台引擎遥测"
                hal.pid > 0 -> {
                    val tierText = if (hal.tier1OffsetsOk) "Tier-0/1 正常" else "Tier-0 正常"
                    val rbText = if (hal.rollbackArmed) "160B 回滚就绪" else "回滚未武装"
                    "PID ${hal.pid} · $tierText · $rbText"
                }
                else -> "未检测到 Audio HAL 进程"
            }
            val (tierBadge, tierBg, tierFg) = when {
                hal == null -> Triple("未知", semantic.chipNeutralBg, scheme.onSurfaceVariantSummary)
                hal.tier1OffsetsOk -> Triple("Tier-0+1", semantic.successContainer, semantic.success)
                hal.isA2hAppVa.isNotBlank() -> Triple("Tier-0", scheme.tertiaryContainer, scheme.onTertiaryContainer)
                else -> Triple("未解析", semantic.warningContainer, semantic.warning)
            }

            ExpandableCardSection(
                expanded = halExpanded,
                onToggle = { halExpanded = !halExpanded },
                modifier = Modifier.padding(horizontal = 12.dp),
                header = { expanded, onHeaderClick ->
                    BasicComponent(
                        title = "HAL 与动态偏移",
                        summary = collapsedSummary,
                        startAction = {
                            Box(
                                modifier = Modifier
                                    .padding(end = 6.dp)
                                    .size(38.dp)
                                    .squircleSurface(color = scheme.tertiaryContainer, cornerRadius = 11.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_cpu),
                                    contentDescription = null,
                                    tint = scheme.onTertiaryContainer,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                        },
                        endActions = {
                            SoftTonalBadge(text = tierBadge, containerColor = tierBg, contentColor = tierFg)
                            Spacer(Modifier.width(6.dp))
                            ExpandableChevron(
                                expanded = expanded,
                                contentDescription = if (expanded) "收起 HAL 遥测" else "展开 HAL 遥测",
                            )
                        },
                        onClick = onHeaderClick,
                    )
                },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    TelemetryRow("HAL 进程", hal?.process?.ifBlank { "—" } ?: "—")
                    TelemetryRow(
                        "PID / 页大小",
                        if (hal != null && hal.pid > 0) "${hal.pid} · ${hal.pageSize} B" else "—",
                        mono = true,
                    )
                    TelemetryRow("Build-ID", hal?.buildId?.take(24)?.ifBlank { "—" } ?: "—", mono = true)
                    TelemetryRow("ELF SHA-256", hal?.elfSha256?.take(16)?.ifBlank { "—" } ?: "—", mono = true)
                    TelemetryRow(
                        "is_A2H_app / RW 池",
                        if (hal != null && hal.isA2hAppVa.isNotBlank()) {
                            "${hal.isA2hAppVa} · ${hal.rwPoolVa} (${hal.rwTailBytes} B)"
                        } else "—",
                        mono = true,
                    )
                    TelemetryRow(
                        "白名单池占用",
                        if (snap != null) {
                            "${uiState.sync.effectiveBytesUsed} / ${uiState.sync.effectiveBytesMax} B · ${uiState.sync.effectiveActiveCount} 款"
                        } else "—",
                        mono = true,
                    )
                    TelemetryRow(
                        "回滚保护 / 崩溃自愈",
                        if (hal != null) {
                            "${if (hal.rollbackArmed) "160 B 原厂快照" else "未武装"} · 自愈 ${hal.restartsRecovered} 次"
                        } else "—",
                    )

                    val offsets = hal?.structOffsets?.asDisplayPairs().orEmpty()
                    if (offsets.isNotEmpty()) {
                        HorizontalDivider(
                            thickness = 0.75.dp,
                            color = scheme.dividerLine,
                            modifier = Modifier.padding(vertical = 2.dp),
                        )
                        Text(
                            text = "Tier-1 AudioALSAStreamManager 动态偏移 (${offsets.size} 项)",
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
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = name,
                                        color = scheme.onSurfaceVariantSummary,
                                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 10.5.sp),
                                    )
                                    Text(
                                        text = off,
                                        color = scheme.primary,
                                        style = MiuixTheme.textStyles.footnote1.monoTabular().copy(
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Collapsible Card 2: CS40L26 硬件状态 (DEFAULT EXPANDED, compact, tap header to collapse)
        item(key = "cs40l26_hw_card") {
            val hw = snap?.hardware
            val hapticsSrc = hw?.hapticsSource ?: "—"
            val srcActive = hapticsSrc.equals("A2H", ignoreCase = true)

            ExpandableCardSection(
                expanded = hwExpanded,
                onToggle = { hwExpanded = !hwExpanded },
                modifier = Modifier.padding(horizontal = 12.dp),
                header = { expanded, onHeaderClick ->
                    BasicComponent(
                        title = "CS40L26 硬件状态",
                        summary = if (hw != null) {
                            "a2h_prop=${hw.a2hProp} · ASP Slot ${hw.aspA2hSlot}"
                        } else {
                            "ALSA 硬件控制节点 (/dev/snd/controlC0)"
                        },
                        startAction = {
                            Box(
                                modifier = Modifier
                                    .padding(end = 6.dp)
                                    .size(38.dp)
                                    .squircleSurface(
                                        color = if (srcActive) semantic.successContainer else scheme.tertiaryContainer,
                                        cornerRadius = 11.dp,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_waves),
                                    contentDescription = null,
                                    tint = if (srcActive) semantic.success else scheme.onTertiaryContainer,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                        },
                        endActions = {
                            SoftTonalBadge(
                                text = if (srcActive) "A2H 激活" else "待机 $hapticsSrc",
                                containerColor = if (srcActive) semantic.successContainer else semantic.chipNeutralBg,
                                contentColor = if (srcActive) semantic.success else scheme.onSurfaceVariantSummary,
                                showDot = srcActive,
                            )
                            Spacer(Modifier.width(6.dp))
                            ExpandableChevron(
                                expanded = expanded,
                                contentDescription = if (expanded) "收起硬件状态" else "展开硬件状态",
                            )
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
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        HardwareMetricTile(
                            label = "Haptics Source",
                            value = hapticsSrc,
                            accent = if (srcActive) semantic.success else scheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        HardwareMetricTile(
                            label = "A2H Level",
                            value = hw?.a2hLevel?.toString() ?: "—",
                            accent = scheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        HardwareMetricTile(
                            label = "DVL / SVC",
                            value = if (hw != null) {
                                "${if (hw.dvlAlgoEnable) "开" else "关"} / ${if (hw.svcAlgoEnable) "开" else "关"}"
                            } else "—",
                            accent = scheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (hw != null) {
                        Text(
                            text = "a2h_prop=${hw.a2hProp} · ASP Slot ${hw.aspA2hSlot} · /dev/snd/controlC0 · A2H ${if (hw.hapticsSourceHasA2h) "✓" else "✗"}",
                            color = scheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.footnote1.monoTabular().copy(fontSize = 11.sp),
                        )
                    }
                }
            }
        }

        // Section 2: 线性马达自检
        item(key = "lra_title") {
            SmallTitle(text = "线性马达自检")
        }

        // Collapsible Card 3: LRA 手感自检台 (DEFAULT EXPANDED, tap header to collapse)
        item(key = "lra_bench_card") {
            val sweepDurationMs = tactile?.sweepDurationMs ?: 370
            val engineShortLabel = when (tactile?.driverTier) {
                TactileDriverTier.PWLE_ENVELOPE -> "PWLE 包络驱动"
                TactileDriverTier.COMPOSITION_PRIMITIVES -> "LRA 原语驱动"
                TactileDriverTier.AMPLITUDE_WAVEFORM -> "振幅波形驱动"
                TactileDriverTier.PREDEFINED_EFFECTS, null -> "系统预置驱动"
            }
            val benchDesc = when (tactile?.driverTier) {
                TactileDriverTier.PWLE_ENVELOPE ->
                    "采用 Android 16+ BasicEnvelopeBuilder 执行 4 控制点连续频率与振幅扫描。"
                TactileDriverTier.COMPOSITION_PRIMITIVES ->
                    "采用多原语序列（SLOW_RISE → THUD → CLICK）与离散脉冲校验马达瞬态。"
                TactileDriverTier.AMPLITUDE_WAVEFORM ->
                    "采用多段振幅波形与原厂预置效果，实测 X 轴线性马达启停与共鸣手感。"
                TactileDriverTier.PREDEFINED_EFFECTS, null ->
                    "通过系统预置触感效果检验 X 轴线性马达响应。"
            }

            ExpandableCardSection(
                expanded = lraExpanded,
                onToggle = { lraExpanded = !lraExpanded },
                modifier = Modifier.padding(horizontal = 12.dp),
                header = { expanded, onHeaderClick ->
                    BasicComponent(
                        title = "LRA 手感自检台",
                        startAction = {
                            Box(
                                modifier = Modifier
                                    .padding(end = 6.dp)
                                    .size(38.dp)
                                    .squircleSurface(color = scheme.tertiaryContainer, cornerRadius = 11.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_vibrate),
                                    contentDescription = null,
                                    tint = scheme.onTertiaryContainer,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                        },
                        endActions = {
                            SoftTonalBadge(
                                text = engineShortLabel,
                                containerColor = scheme.tertiaryContainer,
                                contentColor = scheme.onTertiaryContainer,
                            )
                            Spacer(Modifier.width(6.dp))
                            ExpandableChevron(
                                expanded = expanded,
                                contentDescription = if (expanded) "收起马达自检台" else "展开马达自检台",
                            )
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

                    // Borderless HyperOS primary-tinted Sweep CTA Button with animated progress fill
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .squircleSurface(color = scheme.tertiaryContainer, cornerRadius = 14.dp)
                            .clickable(role = Role.Button) {
                                tactile?.resonanceSweep()
                                scope.launch {
                                    sweepProgress.snapTo(0f)
                                    sweepProgress.animateTo(1f, tween(sweepDurationMs, easing = LinearEasing))
                                    sweepProgress.snapTo(0f)
                                }
                            },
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
                                modifier = Modifier.size(17.dp),
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(
                                text = if (sweepProgress.value > 0f) {
                                    "正在扫频共振…"
                                } else {
                                    "共振扫频自检 · $sweepDurationMs ms"
                                },
                                color = scheme.onTertiaryContainer,
                                style = MiuixTheme.textStyles.button.tabular().copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TactilePrimitive.entries.forEach { primitive ->
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .squircleSurface(color = semantic.nestedWell, cornerRadius = 12.dp)
                                    .clickable(role = Role.Button) { tactile?.primitiveTest(primitive) }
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
                }
            }
        }

        // Section 3: 安全维护与日志
        item(key = "maintenance_title") {
            SmallTitle(text = "安全维护与日志")
        }

        // Card 4: Native Miuix grouped Card — ZERO dividers between preference rows!
        item(key = "safe_actions_card") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                cornerRadius = 16.dp,
            ) {
                BasicComponent(
                    title = if (uiState.busyAction == "reprobe") "正在重新探测 HAL…" else "重新探测并应用",
                    summary = "刷新 HAL 符号解析并安全重同步",
                    startAction = {
                        Icon(
                            painter = painterResource(R.drawable.ic_refresh_cw),
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.padding(end = 6.dp).size(21.dp),
                        )
                    },
                    enabled = uiState.busyAction == null,
                    onClick = {
                        tactile?.modeSwitch()
                        onReprobe()
                    },
                )
                BasicComponent(
                    title = if (uiState.busyAction == "rollback") "正在执行安全回滚…" else "安全回滚至原厂",
                    titleColor = BasicComponentDefaults.titleColor(color = semantic.error),
                    summary = "写回 160 B 原厂指令，不重启音频服务",
                    startAction = {
                        Icon(
                            painter = painterResource(R.drawable.ic_rotate_ccw),
                            contentDescription = null,
                            tint = semantic.error,
                            modifier = Modifier.padding(end = 6.dp).size(21.dp),
                        )
                    },
                    enabled = uiState.busyAction == null,
                    onClick = {
                        tactile?.tabSwitch()
                        showRollbackDialog = true
                    },
                )
                SwitchPreference(
                    title = "记录诊断日志",
                    summary = "轮转保存于 a2h_v2.log，上限 256 KB",
                    startAction = {
                        Icon(
                            painter = painterResource(R.drawable.ic_file_text),
                            contentDescription = null,
                            tint = semantic.success,
                            modifier = Modifier.padding(end = 6.dp).size(21.dp),
                        )
                    },
                    checked = snap?.config?.logging ?: true,
                    onCheckedChange = { checked ->
                        tactile?.appToggle(checked)
                        onSetLogging(checked)
                    },
                )
                ArrowPreference(
                    title = "导出完整诊断报告",
                    summary = "保存含 HAL 偏移与日志的诊断报告",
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

        // Collapsible Card 5: 实时诊断日志 (DEFAULT COLLAPSED)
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
                        title = "实时诊断日志",
                        summary = when {
                            uiState.logsLoading && uiState.logs.isEmpty() -> "正在读取日志…"
                            uiState.logs.isEmpty() -> "点击展开读取日志"
                            expanded -> "${filteredLogs.size} / ${uiState.logs.size} 行 · 点击收起"
                            else -> "${uiState.logs.size} 行 · 点击展开查看"
                        },
                        startAction = {
                            Box(
                                modifier = Modifier
                                    .padding(end = 6.dp)
                                    .size(38.dp)
                                    .squircleSurface(color = semantic.nestedWell, cornerRadius = 11.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_file_text),
                                    contentDescription = null,
                                    tint = scheme.onSurfaceVariantSummary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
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
                                        Toast.makeText(context, "已复制 ${filteredLogs.size} 行日志", Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(context, "当前无可复制日志", Toast.LENGTH_SHORT).show()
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
                            ExpandableChevron(
                                expanded = expanded,
                                contentDescription = if (expanded) "收起实时日志" else "展开实时日志",
                            )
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
                                    .clip(CircleShape)
                                    .background(bg)
                                    .clickable(role = Role.Tab) {
                                        tactile?.tabSwitch()
                                        logFilter = f
                                    }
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
                            .heightIn(min = 120.dp, max = 240.dp)
                            .squircleSurface(color = semantic.nestedWell, cornerRadius = 12.dp)
                            .verticalScroll(rememberScrollState())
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

        // Section 4: 更多
        item(key = "more_title") {
            SmallTitle(text = "更多")
        }

        // Card 6: 外观与关于 (Native Miuix grouped Card, zero dividers)
        item(key = "more_card") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                cornerRadius = 16.dp,
            ) {
                ArrowPreference(
                    title = "外观与触感",
                    summary = "浅色/深色、Monet 取色、液态玻璃与马达反馈",
                    startAction = {
                        Icon(
                            painter = painterResource(R.drawable.ic_palette),
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.padding(end = 6.dp).size(21.dp),
                        )
                    },
                    onClick = {
                        tactile?.tabSwitch()
                        onOpenTheme()
                    },
                )
                ArrowPreference(
                    title = "关于 A2HHook Lite",
                    summary = "v${BuildConfig.VERSION_NAME} · GPL-3.0-or-later · 开源许可",
                    startAction = {
                        Icon(
                            painter = painterResource(R.drawable.ic_info),
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.padding(end = 6.dp).size(21.dp),
                        )
                    },
                    onClick = {
                        tactile?.tabSwitch()
                        onOpenAbout()
                    },
                )
            }
        }
    }

    // Rollback Confirmation Dialog
    OverlayDialog(
        show = showRollbackDialog,
        title = "确认安全回滚至原厂？",
        summary = "将安全还原补丁前备份的 160 B 原厂指令并清零共享池，模式切换为暂停。全程无需重启音频服务或手机。",
        onDismissRequest = { showRollbackDialog = false },
    ) {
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
                    showRollbackDialog = false
                    tactile?.modeSwitch()
                    onRollback()
                },
                colors = ButtonDefaults.buttonColors(
                    color = scheme.error,
                    contentColor = scheme.onError,
                ),
                modifier = Modifier.weight(1f),
            ) {
                Text("确认回滚", color = scheme.onError)
            }
        }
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
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            color = scheme.onSurface,
            style = if (mono) {
                MiuixTheme.textStyles.footnote1.monoTabular().copy(fontSize = 11.5.sp)
            } else {
                MiuixTheme.textStyles.footnote1.tabular()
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
            .padding(horizontal = 10.dp, vertical = 9.dp),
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
            style = MiuixTheme.textStyles.body2.tabular().copy(fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
