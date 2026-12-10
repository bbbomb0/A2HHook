// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.screens

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bbbomb0.a2hhook.R
import io.github.bbbomb0.a2hhook.data.A2hModes
import io.github.bbbomb0.a2hhook.data.A2hUiState
import io.github.bbbomb0.a2hhook.data.ConnectionStatus
import io.github.bbbomb0.a2hhook.data.RouteCapabilities
import io.github.bbbomb0.a2hhook.data.RouteStatus
import io.github.bbbomb0.a2hhook.data.SyncStates
import io.github.bbbomb0.a2hhook.ui.components.ExpandableCardSection
import io.github.bbbomb0.a2hhook.ui.components.ExpandableChevron
import io.github.bbbomb0.a2hhook.ui.components.ResonanceFieldBox
import io.github.bbbomb0.a2hhook.ui.components.ResonanceVisualMode
import io.github.bbbomb0.a2hhook.ui.components.SegmentedModeSwitch
import io.github.bbbomb0.a2hhook.ui.components.SoftTonalBadge
import io.github.bbbomb0.a2hhook.ui.components.StatusNoticeBanner
import io.github.bbbomb0.a2hhook.ui.glass.LocalReduceMotion
import io.github.bbbomb0.a2hhook.ui.haptics.LocalTactileEngine
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import io.github.bbbomb0.a2hhook.ui.theme.monoTabular
import io.github.bbbomb0.a2hhook.ui.theme.tabular
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@Composable
fun ConsoleScreen(
    uiState: A2hUiState,
    isActivePage: Boolean,
    contentPadding: PaddingValues,
    scrollBehavior: ScrollBehavior,
    onSelectMode: (String) -> Unit,
    onToggleRoute: (routeKey: String, enabled: Boolean) -> Unit,
    onNavigateToApps: () -> Unit,
    onReconnect: () -> Unit,
    onReprobe: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val reduceMotion = LocalReduceMotion.current
    val tactile = LocalTactileEngine.current
    val snap = uiState.snapshot

    var speakerExpanded by rememberSaveable { mutableStateOf(false) }
    var roadmapExpanded by rememberSaveable { mutableStateOf(false) }

    val visualMode = when {
        uiState.connection != ConnectionStatus.CONNECTED && snap == null ->
            if (uiState.connection == ConnectionStatus.CONNECTING) ResonanceVisualMode.APPLYING
            else ResonanceVisualMode.ERROR
        uiState.sync.isApplying -> ResonanceVisualMode.APPLYING
        snap?.syncState == SyncStates.UNSUPPORTED || snap?.syncState == SyncStates.ERROR -> ResonanceVisualMode.ERROR
        uiState.sync.effectiveMode == A2hModes.OFF || snap?.syncState == SyncStates.READY_IDLE -> ResonanceVisualMode.IDLE
        uiState.sync.effectiveMode == A2hModes.GLOBAL -> ResonanceVisualMode.GLOBAL
        else -> ResonanceVisualMode.WHITELIST
    }

    val isA2hHardwareActive = snap?.hardware?.hapticsSource.equals("A2H", ignoreCase = true)
    val isPlaying = snap?.playback?.playing == true
    val isActivelyResonating = visualMode != ResonanceVisualMode.IDLE &&
        visualMode != ResonanceVisualMode.ERROR &&
        (isA2hHardwareActive || isPlaying)

    val acousticEnergy = when {
        visualMode == ResonanceVisualMode.IDLE || visualMode == ResonanceVisualMode.ERROR -> 0.08f
        isA2hHardwareActive && isPlaying -> 1.0f
        isA2hHardwareActive -> 0.84f
        isPlaying -> 0.68f
        visualMode == ResonanceVisualMode.APPLYING -> 0.55f
        else -> 0.30f
    }

    val heroChipText = when {
        uiState.connection == ConnectionStatus.CONNECTING && snap == null -> "正在唤醒"
        visualMode == ResonanceVisualMode.ERROR -> "需要检查"
        visualMode == ResonanceVisualMode.APPLYING -> "正在同步"
        visualMode == ResonanceVisualMode.IDLE -> "已暂停"
        isActivelyResonating -> "随声共振中"
        else -> "原厂马达就绪"
    }

    val headline = when {
        uiState.connection == ConnectionStatus.CONNECTING && snap == null -> "正在唤醒触感引擎…"
        uiState.connection != ConnectionStatus.CONNECTED && snap == null -> "暂时未连接引擎"
        snap?.syncState == SyncStates.UNSUPPORTED -> "当前系统暂未适配"
        snap?.syncState == SyncStates.ERROR -> "同步出现小状况"
        uiState.sync.isApplying -> "正在同步最新配置…"
        uiState.sync.effectiveMode == A2hModes.GLOBAL && isActivelyResonating -> "正在随声共振"
        uiState.sync.effectiveMode == A2hModes.GLOBAL -> "全员开震 · 外放就绪"
        uiState.sync.effectiveMode == A2hModes.WHITELIST && isActivelyResonating -> "名单随声共振中"
        uiState.sync.effectiveMode == A2hModes.WHITELIST -> "白名单模式 · 精准共振"
        else -> "触感已暂停"
    }

    val heroSubtitle = when {
        snap == null -> uiState.connectionDetail.ifBlank { "轻点上方声场，先体验线性马达回弹" }
        snap.syncState == SyncStates.UNSUPPORTED || snap.syncState == SyncStates.ERROR ->
            "已保持系统原厂逻辑，可在实验室查看详细诊断"
        uiState.sync.isApplying -> "正在写入双缓冲共享池并校验生效"
        uiState.sync.effectiveMode == A2hModes.OFF -> "已交还系统原厂控制，随时一键唤醒"
        isActivelyResonating -> "CS40L26 正在随声律动 · 轻点声场叠加波纹"
        else -> "外放音量越大，马达律动越饱满"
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
            item(key = "banner") {
                StatusNoticeBanner(
                    banner = uiState.banner,
                    onDismiss = onDismissBanner,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }

        if (uiState.connection != ConnectionStatus.CONNECTED &&
            uiState.connection != ConnectionStatus.CONNECTING &&
            snap == null
        ) {
            item(key = "connection_recovery") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    cornerRadius = 16.dp,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_circle_alert),
                                contentDescription = null,
                                tint = semantic.error,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "暂时未连上后台引擎",
                                color = scheme.onSurface,
                                style = MiuixTheme.textStyles.headline1.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                        Text(
                            text = uiState.connectionDetail,
                            color = scheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.body2,
                        )
                        Button(
                            onClick = {
                                tactile?.tabSwitch()
                                onReconnect()
                            },
                            colors = ButtonDefaults.buttonColorsPrimary(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("重新连接引擎", color = scheme.onPrimary)
                        }
                    }
                }
            }
        }

        // System HyperOS Media Haptics check banner (actionable hint if disabled in system settings)
        if (snap != null && !snap.hardware.systemHapticMediaEnabled) {
            item(key = "sys_haptics_hint") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    cornerRadius = 16.dp,
                    colors = CardDefaults.defaultColors(color = semantic.warningContainer),
                    pressFeedbackType = PressFeedbackType.Sink,
                    showIndication = true,
                    onClick = {
                        tactile?.tabSwitch()
                        onReprobe()
                    },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_circle_alert),
                            contentDescription = null,
                            tint = semantic.warning,
                            modifier = Modifier.size(19.dp),
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "系统「音乐触感」总开关未开启",
                                color = scheme.onSurface,
                                style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                            )
                            Text(
                                text = "前往 系统设置 → 声音与触感 开启，回来轻点此处刷新",
                                color = scheme.onSurfaceVariantSummary,
                                style = MiuixTheme.textStyles.footnote1,
                            )
                        }
                    }
                }
            }
        }

        // Hero Resonance Card (borderless 24dp squircle on surfaceContainer)
        item(key = "hero_resonance") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                cornerRadius = 24.dp,
            ) {
                ResonanceFieldBox(
                    mode = visualMode,
                    targetEnergy = acousticEnergy,
                    reduceMotion = reduceMotion,
                    isActivePage = isActivePage,
                    onTapPulse = { energy -> tactile?.shockwavePulse(energy) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(184.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 20.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val (pillBg, pillFg) = when (visualMode) {
                                ResonanceVisualMode.GLOBAL ->
                                    if (isActivelyResonating) semantic.successContainer to semantic.success
                                    else scheme.tertiaryContainer to scheme.onTertiaryContainer
                                ResonanceVisualMode.WHITELIST ->
                                    if (isActivelyResonating) semantic.successContainer to semantic.success
                                    else scheme.tertiaryContainer to scheme.onTertiaryContainer
                                ResonanceVisualMode.APPLYING -> semantic.warningContainer to semantic.warning
                                ResonanceVisualMode.ERROR -> semantic.errorContainer to semantic.error
                                ResonanceVisualMode.IDLE -> semantic.chipNeutralBg to scheme.onSurfaceVariantSummary
                            }
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(pillBg.copy(alpha = if (semantic.isDark) 0.90f else 0.92f))
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_sparkles),
                                    contentDescription = null,
                                    tint = pillFg,
                                    modifier = Modifier.size(12.dp),
                                )
                                Text(
                                    text = heroChipText,
                                    color = pillFg,
                                    style = MiuixTheme.textStyles.footnote1.copy(
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                )
                            }

                            Text(
                                text = "轻点声场试触感",
                                color = scheme.onSurfaceVariantSummary,
                                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.5.sp),
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(
                                text = headline,
                                color = scheme.onSurface,
                                style = MiuixTheme.textStyles.title2.copy(
                                    fontSize = 23.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = heroSubtitle,
                                color = scheme.onSurfaceVariantSummary,
                                style = MiuixTheme.textStyles.body2.copy(fontSize = 13.sp),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (snap?.lastError != null &&
                                (snap.syncState == SyncStates.UNSUPPORTED || snap.syncState == SyncStates.ERROR)
                            ) {
                                Text(
                                    text = "${snap.lastError.code}: ${snap.lastError.message}",
                                    color = semantic.error,
                                    style = MiuixTheme.textStyles.footnote1.monoTabular(),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                // Borderless Segmented Mode Tray
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SegmentedModeSwitch(
                        selectedMode = uiState.sync.effectiveMode,
                        enabled = snap != null || uiState.connection == ConnectionStatus.CONNECTED,
                        onSelectMode = { mode ->
                            tactile?.modeSwitch()
                            onSelectMode(mode)
                        },
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val modeHint = when (uiState.sync.effectiveMode) {
                            A2hModes.GLOBAL -> "外放全场景生效 · 音量越大，律动越饱满"
                            A2hModes.WHITELIST -> "已选 ${uiState.sync.effectiveActiveCount} 款应用 · 仅名单内应用触发触感"
                            else -> "已交还系统原厂控制 · 随时一键唤醒"
                        }
                        Text(
                            text = modeHint,
                            color = scheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.footnote1.tabular(),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (snap?.syncState == SyncStates.UNSUPPORTED || snap?.syncState == SyncStates.ERROR) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "重新探测",
                                color = scheme.onTertiaryContainer,
                                style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(scheme.tertiaryContainer)
                                    .clickable(role = Role.Button) {
                                        tactile?.tabSwitch()
                                        onReprobe()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }

        // Section Label strictly outside Card (28dp Miuix inset)
        item(key = "routes_title") {
            SmallTitle(text = "触感通路")
        }

        // Collapsible Card 1: 扬声器原厂触感 (DEFAULT: COLLAPSED; inline details replace modal sheet!)
        item(key = "speaker_accordion") {
            val speakerRoute = snap?.routes?.speaker ?: RouteStatus(capability = RouteCapabilities.SUPPORTED)
            val isVerifiedActive = speakerRoute.verified && uiState.sync.effectiveMode != A2hModes.OFF
            val isUnsupported = speakerRoute.capability == RouteCapabilities.UNSUPPORTED ||
                snap?.syncState == SyncStates.UNSUPPORTED
            val latencyMs = speakerRoute.latencyMs.takeIf { it > 0 } ?: 12

            val (iconBg, iconTint) = when {
                isUnsupported -> semantic.errorContainer to semantic.error
                isA2hHardwareActive -> semantic.successContainer to semantic.success
                isVerifiedActive -> scheme.tertiaryContainer to scheme.onTertiaryContainer
                else -> semantic.chipNeutralBg to scheme.onSurfaceVariantSummary
            }
            val (badgeText, badgeBg, badgeFg) = when {
                isUnsupported -> Triple("未适配", semantic.errorContainer, semantic.error)
                uiState.sync.effectiveMode == A2hModes.OFF -> Triple("已暂停", semantic.chipNeutralBg, scheme.onSurfaceVariantSummary)
                isA2hHardwareActive -> Triple("共振中", semantic.successContainer, semantic.success)
                speakerRoute.verified -> Triple("已就绪", scheme.tertiaryContainer, scheme.onTertiaryContainer)
                else -> Triple("待命", semantic.chipNeutralBg, scheme.onSurfaceVariantSummary)
            }
            val summaryLine = if (isA2hHardwareActive) {
                "原厂直驱 · 延迟 ~$latencyMs ms · 共振中"
            } else {
                "原厂直驱 · 延迟 ~$latencyMs ms"
            }
            val backendDisplayName = when (val raw = speakerRoute.backend.trim()) {
                "", "mtk_stock_a2h_tier0" -> "Tier-0 原厂直驱"
                else -> raw
            }
            val playbackLabel = when {
                snap == null -> "等待连接"
                isA2hHardwareActive -> "扬声器共振中"
                snap.playback.playing -> "${routeDisplayName(snap.playback.activeRoute)}播放中"
                else -> "${routeDisplayName(snap.playback.activeRoute)}待机"
            }

            ExpandableCardSection(
                expanded = speakerExpanded,
                onToggle = { speakerExpanded = !speakerExpanded },
                modifier = Modifier.padding(horizontal = 12.dp),
                header = { expanded, onHeaderClick ->
                    BasicComponent(
                        title = "扬声器原厂触感",
                        summary = summaryLine,
                        startAction = {
                            Box(
                                modifier = Modifier
                                    .padding(end = 14.dp)
                                    .size(40.dp)
                                    .squircleSurface(color = iconBg, cornerRadius = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_speaker),
                                    contentDescription = null,
                                    tint = iconTint,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        },
                        endActions = {
                            SoftTonalBadge(
                                text = badgeText,
                                containerColor = badgeBg,
                                contentColor = badgeFg,
                                showDot = isA2hHardwareActive,
                            )
                            Spacer(Modifier.width(6.dp))
                            ExpandableChevron(
                                expanded = expanded,
                                contentDescription = if (expanded) "收起扬声器详情" else "展开扬声器详情",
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
                    // 4-cell nestedWell telemetry grid
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SpeakerDetailCell(
                                label = "CS40L26 触感源",
                                value = snap?.hardware?.hapticsSource?.ifBlank { "Off" } ?: "—",
                                valueColor = if (isA2hHardwareActive) semantic.success else scheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            SpeakerDetailCell(
                                label = "当前路由",
                                value = playbackLabel,
                                valueColor = if (isA2hHardwareActive || isPlaying) scheme.primary else scheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SpeakerDetailCell(
                                label = "端到端延迟",
                                value = "~$latencyMs ms",
                                valueColor = scheme.onSurface,
                                mono = true,
                                modifier = Modifier.weight(1f),
                            )
                            SpeakerDetailCell(
                                label = "驱动后端",
                                value = backendDisplayName,
                                valueColor = scheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    Text(
                        text = "直连原厂 CS40L26 通路，不额外唤醒后台解码，外放音量越大震感越饱满。",
                        color = scheme.onSurfaceVariantSummary,
                        style = MiuixTheme.textStyles.footnote1,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        InlineActionButton(
                            text = "重新校验",
                            iconRes = R.drawable.ic_refresh_cw,
                            containerColor = scheme.tertiaryContainer,
                            contentColor = scheme.onTertiaryContainer,
                            onClick = {
                                tactile?.modeSwitch()
                                onReprobe()
                            },
                            modifier = Modifier.weight(1f),
                        )
                        InlineActionButton(
                            text = "管理应用名单",
                            iconRes = R.drawable.ic_layout_grid,
                            containerColor = semantic.nestedWell,
                            contentColor = scheme.onSurface,
                            onClick = { onNavigateToApps() },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // Future-proof live toggles if a future Full A2HHook engine unlocks extra routes dynamically
        val extraRoutes = snap?.routes?.let { routes ->
            listOf(
                Triple("background", "后台音乐触感", routes.background to snap.config.routes.background.enabled),
                Triple("bluetooth", "蓝牙音乐触感", routes.bluetooth to snap.config.routes.bluetooth.enabled),
                Triple("usb", "USB 设备触感", routes.usb to snap.config.routes.usb.enabled),
            ).filter { (_, _, pair) -> RouteCapabilities.isActionable(pair.first.capability) }
        }.orEmpty()

        if (extraRoutes.isNotEmpty()) {
            item(key = "extra_unlocked_routes") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    cornerRadius = 16.dp,
                ) {
                    extraRoutes.forEach { (key, title, pair) ->
                        SwitchPreference(
                            title = title,
                            summary = pair.first.detail.ifBlank { "完整版路由已就绪" },
                            checked = pair.second,
                            onCheckedChange = { checked ->
                                tactile?.appToggle(checked)
                                onToggleRoute(key, checked)
                            },
                        )
                    }
                }
            }
        }

        // Collapsible Card 2: A2HHook 完整版路线图 (DEFAULT: COLLAPSED; inline accordion replaces modal sheet!)
        item(key = "roadmap_accordion") {
            val tier1Ready = snap?.hal?.tier1OffsetsOk == true
            val offsetsRange = snap?.hal?.structOffsets?.let { off ->
                if (off.a2hSupport.isNotBlank() && off.appMapSize.isNotBlank()) {
                    "${off.a2hSupport}..${off.appMapSize}"
                } else null
            }

            ExpandableCardSection(
                expanded = roadmapExpanded,
                onToggle = { roadmapExpanded = !roadmapExpanded },
                modifier = Modifier.padding(horizontal = 12.dp),
                header = { expanded, onHeaderClick ->
                    BasicComponent(
                        title = "完整版路线图",
                        summary = "后台 / 蓝牙 / USB 多路由扩展规划",
                        startAction = {
                            Box(
                                modifier = Modifier
                                    .padding(end = 14.dp)
                                    .size(40.dp)
                                    .squircleSurface(color = scheme.tertiaryContainer, cornerRadius = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_sparkles),
                                    contentDescription = null,
                                    tint = scheme.onTertiaryContainer,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                        },
                        endActions = {
                            SoftTonalBadge(
                                text = if (tier1Ready) "Tier-1 就绪" else "规划中",
                                containerColor = if (tier1Ready) semantic.successContainer else semantic.chipNeutralBg,
                                contentColor = if (tier1Ready) semantic.success else scheme.onSurfaceVariantSummary,
                            )
                            Spacer(Modifier.width(6.dp))
                            ExpandableChevron(
                                expanded = expanded,
                                contentDescription = if (expanded) "收起完整版路线图" else "展开完整版路线图",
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
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RoadmapTile(
                        iconRes = R.drawable.ic_layers,
                        title = "后台音乐触感",
                        badge = when {
                            tier1Ready && offsetsRange != null -> "Phase 2 · 偏移 $offsetsRange"
                            tier1Ready -> "Phase 2 · 偏移已探明"
                            else -> "Phase 2 · 规划中"
                        },
                        badgeHighlighted = tier1Ready,
                        description = "放宽单音源与前台限制，息屏或切后台听歌依然稳定跟震，静音自动休眠。",
                    )
                    RoadmapTile(
                        iconRes = R.drawable.ic_route_bluetooth,
                        title = "蓝牙音乐触感",
                        badge = "Phase 3 · 侧链 DSP · ${snap?.config?.routes?.bluetooth?.latencyOffsetMs ?: 180} ms",
                        badgeHighlighted = false,
                        description = "独立侧链 DSP 提取低频节奏，自动补偿蓝牙编解码延迟，戴耳机也能对拍。",
                    )
                    RoadmapTile(
                        iconRes = R.drawable.ic_usb,
                        title = "USB 设备触感",
                        badge = "Phase 4 · 位精确旁路 · ~${snap?.config?.routes?.usb?.latencyOffsetMs ?: 25} ms",
                        badgeHighlighted = false,
                        description = "面向小尾巴 / USB DAC 的只读零修改分流，不破坏 Hi-Res 直通，低延迟驱动马达。",
                    )
                }
            }
        }
    }
}

@Composable
private fun SpeakerDetailCell(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
    mono: Boolean = false,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    Column(
        modifier = modifier
            .squircleSurface(color = semantic.nestedWell, cornerRadius = 12.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = label,
            color = scheme.onSurfaceVariantSummary,
            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            color = valueColor,
            style = if (mono) {
                MiuixTheme.textStyles.body2.monoTabular().copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            } else {
                MiuixTheme.textStyles.body2.tabular().copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun InlineActionButton(
    text: String,
    @DrawableRes iconRes: Int,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .squircleSurface(color = containerColor, cornerRadius = 12.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            color = contentColor,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun RoadmapTile(
    @DrawableRes iconRes: Int,
    title: String,
    badge: String,
    badgeHighlighted: Boolean,
    description: String,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val iconTint = if (badgeHighlighted) semantic.success else scheme.primary
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .squircleSurface(color = semantic.nestedWell, cornerRadius = 12.dp)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = title,
                    color = scheme.onSurface,
                    style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = badge,
                color = if (badgeHighlighted) semantic.success else scheme.onSurfaceVariantSummary,
                style = MiuixTheme.textStyles.footnote1.monoTabular().copy(
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
                softWrap = false,
            )
        }
        Text(
            text = description,
            color = scheme.onSurfaceVariantSummary,
            style = MiuixTheme.textStyles.footnote1,
        )
    }
}

private fun routeDisplayName(route: String): String = when (route) {
    "speaker" -> "扬声器"
    "bluetooth_a2dp", "bluetooth_ble", "bluetooth_sco" -> "蓝牙"
    "usb" -> "USB 音频"
    "wired" -> "有线耳机"
    "earpiece" -> "听筒"
    else -> "扬声器"
}
