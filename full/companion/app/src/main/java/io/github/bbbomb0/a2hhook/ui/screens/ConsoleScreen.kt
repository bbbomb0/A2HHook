// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.screens

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
import io.github.bbbomb0.a2hhook.data.ActivePaths
import io.github.bbbomb0.a2hhook.data.ActiveSinks
import io.github.bbbomb0.a2hhook.data.ConnectionStatus
import io.github.bbbomb0.a2hhook.data.InstalledAppInfo
import io.github.bbbomb0.a2hhook.data.IsolationTriState
import io.github.bbbomb0.a2hhook.data.MainTab
import io.github.bbbomb0.a2hhook.data.PlaybackStreamInfo
import io.github.bbbomb0.a2hhook.data.PoolBudget
import io.github.bbbomb0.a2hhook.data.RoutesConfig
import io.github.bbbomb0.a2hhook.data.StateSnapshot
import io.github.bbbomb0.a2hhook.data.SyncStates
import io.github.bbbomb0.a2hhook.data.TapSyncMath
import io.github.bbbomb0.a2hhook.data.TelemetryHonesty
import io.github.bbbomb0.a2hhook.ui.components.AcousticPressableCard
import io.github.bbbomb0.a2hhook.ui.components.AcousticSectionTitle
import io.github.bbbomb0.a2hhook.ui.components.AppIconBadge
import io.github.bbbomb0.a2hhook.ui.components.ExpandableCardSection
import io.github.bbbomb0.a2hhook.ui.components.ExpandableChevron
import io.github.bbbomb0.a2hhook.ui.components.ResonanceFieldBox
import io.github.bbbomb0.a2hhook.ui.components.ResonanceVisualMode
import io.github.bbbomb0.a2hhook.ui.components.SegmentedModeSwitch
import io.github.bbbomb0.a2hhook.ui.components.SoftTonalBadge
import io.github.bbbomb0.a2hhook.ui.components.TopBannersAnchor
import io.github.bbbomb0.a2hhook.ui.components.acousticCardColors
import io.github.bbbomb0.a2hhook.ui.components.acousticCardRim
import io.github.bbbomb0.a2hhook.ui.components.hardwareToneColor
import io.github.bbbomb0.a2hhook.ui.components.isolationColors
import io.github.bbbomb0.a2hhook.ui.components.retainedDisplayValue
import io.github.bbbomb0.a2hhook.ui.components.tactileClickable
import io.github.bbbomb0.a2hhook.ui.glass.LocalReduceMotion
import io.github.bbbomb0.a2hhook.ui.haptics.LocalTactileEngine
import io.github.bbbomb0.a2hhook.ui.theme.AcousticMotion
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import io.github.bbbomb0.a2hhook.ui.theme.monoTabular
import io.github.bbbomb0.a2hhook.ui.theme.tabular
import top.yukonga.miuix.kmp.anim.folmeSpring
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@Composable
fun ConsoleScreen(
    uiState: A2hUiState,
    installedApps: List<InstalledAppInfo>,
    effectiveRippleFps: Int,
    isActivePage: Boolean,
    playbackCardExpanded: Boolean,
    onTogglePlaybackCard: (Boolean) -> Unit,
    listState: LazyListState,
    contentPadding: PaddingValues,
    scrollBehavior: ScrollBehavior,
    onSelectMode: (String) -> Unit,
    onToggleRoute: (routeKey: String, enabled: Boolean) -> Unit,
    onNavigateToApps: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onReconnect: () -> Unit,
    onReprobe: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val reduceMotion = LocalReduceMotion.current
    val snap = uiState.snapshot
    val locked = uiState.isPreRebootLocked
    val routesCfg = uiState.sync.effectiveRoutes

    var expandedRouteKey by rememberSaveable { mutableStateOf<String?>(null) }
    var lastExpandedRouteKey by rememberSaveable { mutableStateOf<String?>(null) }
    if (expandedRouteKey != null) {
        lastExpandedRouteKey = expandedRouteKey
    }

    val l2 = snap?.diagnostics?.l2Policy
    val l4 = snap?.diagnostics?.l4PcmLive
    val activeRoute = snap?.playback?.activeRoute.orEmpty()

    val visualMode = when {
        uiState.connection != ConnectionStatus.CONNECTED && snap == null ->
            if (uiState.connection == ConnectionStatus.CONNECTING) ResonanceVisualMode.APPLYING
            else ResonanceVisualMode.ERROR
        uiState.sync.isApplying -> ResonanceVisualMode.APPLYING
        snap?.syncState == SyncStates.UNSUPPORTED || snap?.syncState == SyncStates.ERROR -> ResonanceVisualMode.ERROR
        l2?.callBlocked == true -> ResonanceVisualMode.IDLE
        uiState.sync.effectiveMode == A2hModes.OFF || snap?.syncState == SyncStates.READY_IDLE -> ResonanceVisualMode.IDLE
        uiState.sync.effectiveMode == A2hModes.GLOBAL -> ResonanceVisualMode.GLOBAL
        else -> ResonanceVisualMode.WHITELIST
    }

    val isStockLive = TelemetryHonesty.isSpeakerStockA2hLive(snap)
    val isPath2Live = TelemetryHonesty.isPath2Live(snap)
    val isFallbackActive = l4?.fallbackActive == true
    val isPlaying = snap?.playback?.playing == true
    val isActivelyResonating = visualMode != ResonanceVisualMode.IDLE &&
        visualMode != ResonanceVisualMode.ERROR &&
        (isStockLive || isPath2Live)

    val acousticEnergy = when {
        visualMode == ResonanceVisualMode.IDLE || visualMode == ResonanceVisualMode.ERROR -> 0.08f
        (isStockLive || (isPath2Live && !isFallbackActive)) && isPlaying -> 1.0f
        isStockLive || (isPath2Live && !isFallbackActive) -> 0.84f
        isFallbackActive && isPlaying -> 0.72f
        isPlaying -> 0.48f
        visualMode == ResonanceVisualMode.APPLYING -> 0.52f
        else -> 0.26f
    }

    val activePathInfo = resolveActivePathDisplay(uiState)

    val heroChipText = when {
        locked -> "待重启"
        uiState.connection == ConnectionStatus.CONNECTING && snap == null -> "唤醒中"
        visualMode == ResonanceVisualMode.ERROR -> "出状况"
        visualMode == ResonanceVisualMode.APPLYING -> "同步中"
        l2?.callBlocked == true -> "通话护体"
        visualMode == ResonanceVisualMode.IDLE -> "已暂停"
        isFallbackActive -> "备用顶班"
        isPath2Live -> "隔离起振"
        isStockLive -> "正在嗨"
        else -> "随时待命"
    }

    val headline = when {
        uiState.connection == ConnectionStatus.CONNECTING && snap == null -> "正在喊醒马达…"
        uiState.connection != ConnectionStatus.CONNECTED && snap == null -> "和引擎失联了"
        snap?.syncState == SyncStates.UNSUPPORTED -> "系统暂未适配"
        snap?.syncState == SyncStates.ERROR -> "引擎有点小脾气"
        uiState.sync.isApplying -> "快马加鞭同步中…"
        l2?.callBlocked == true -> "通话护体 · 绝不偷听"
        uiState.sync.effectiveMode == A2hModes.OFF -> "马达摸鱼中"
        isFallbackActive -> "备用通路顶班中"
        isPath2Live -> "隔离通道开振中"
        uiState.sync.effectiveMode == A2hModes.GLOBAL && isStockLive -> "全场一起抖"
        uiState.sync.effectiveMode == A2hModes.GLOBAL -> "全场就绪 · 放歌就振"
        uiState.sync.effectiveMode == A2hModes.WHITELIST && isStockLive -> "白名单开蹦中"
        else -> "精准点名 · 只振爱听的"
    }

    val heroSubtitle = when {
        locked -> "当前为旧版运行中 · 重启即可生效 v3"
        snap == null -> uiState.connectionDetail.ifBlank { "先戳戳波纹过把瘾" }
        l2?.callBlocked == true -> "零语音采集，安心煲电话粥"
        snap.syncState == SyncStates.UNSUPPORTED || snap.syncState == SyncStates.ERROR ->
            "已退回原厂保平安，可去设置打开「诊断」细看"
        uiState.sync.isApplying -> "马上写好并验明正身"
        uiState.sync.effectiveMode == A2hModes.OFF -> "已还给系统管，点上面一键叫醒"
        isFallbackActive -> l4.fallbackReason.ifBlank { "主通路暂忙，备用方案先顶上" }
        isActivelyResonating -> "CS40L26A 跟着鼓点冲 · 点波纹可加戏"
        else -> "外放、后台、蓝牙、USB 全都能振"
    }

    val labelByPkg = remember(installedApps) { installedApps.associate { it.packageName to it.label } }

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
                currentTab = MainTab.HOME,
                onDismissBanner = onDismissBanner,
            )
        }

        if (uiState.connection != ConnectionStatus.CONNECTED &&
            uiState.connection != ConnectionStatus.CONNECTING &&
            snap == null
        ) {
            item(key = "connection_recovery") {
                ConsoleConnectionRecoveryCard(
                    connectionDetail = uiState.connectionDetail,
                    onReconnect = onReconnect,
                )
            }
        }

        if (snap != null && !snap.hardware.systemHapticMediaEnabled) {
            item(key = "sys_haptics_hint") {
                ConsoleSysHapticsHintCard(
                    locked = locked,
                    onReprobe = onReprobe,
                )
            }
        }

        // 1. Hero Resonance Card
        item(key = "hero_resonance") {
            ConsoleStatusHeroCard(
                visualMode = visualMode,
                acousticEnergy = acousticEnergy,
                effectiveRippleFps = effectiveRippleFps,
                isActivePage = isActivePage,
                isActivelyResonating = isActivelyResonating,
                isFallbackActive = isFallbackActive,
                callBlocked = l2?.callBlocked == true,
                locked = locked,
                snap = snap,
                connection = uiState.connection,
                effectiveMode = uiState.sync.effectiveMode,
                effectiveActiveCount = uiState.sync.effectiveActiveCount,
                heroChipText = heroChipText,
                headline = headline,
                heroSubtitle = heroSubtitle,
                onSelectMode = onSelectMode,
                onReprobe = onReprobe,
            )
        }

        // 2. Collapsible Live Playback & Concurrent Stream Matrix Card (Item 5)
        item(key = "stream_matrix_title") {
            AcousticSectionTitle(text = "正在放啥")
        }

        item(key = "stream_matrix_card") {
            ConsoleActiveStreamsSection(
                snap = snap,
                activeRoute = activeRoute,
                isPlaying = isPlaying,
                isStockLive = isStockLive,
                isFallbackActive = isFallbackActive,
                isActivePage = isActivePage,
                activePathInfo = activePathInfo,
                labelByPkg = labelByPkg,
                playbackCardExpanded = playbackCardExpanded,
                onTogglePlaybackCard = onTogglePlaybackCard,
            )
        }

        // 3. 2x2 Real Interactive 4-Route Matrix
        item(key = "routes_title") {
            AcousticSectionTitle(text = "听歌通路")
        }

        item(key = "routes_grid_row1") {
            ConsolePrimaryRoutesRow(
                snap = snap,
                routesCfg = routesCfg,
                activeRoute = activeRoute,
                isStockLive = isStockLive,
                isPath2Live = isPath2Live,
                locked = locked,
                expandedRouteKey = expandedRouteKey,
                onToggleRoute = onToggleRoute,
                onToggleExpand = { key ->
                    expandedRouteKey = if (expandedRouteKey == key) null else key
                },
            )
        }

        item(key = "routes_grid_row2") {
            ConsolePeripheralRoutesRow(
                snap = snap,
                routesCfg = routesCfg,
                activeRoute = activeRoute,
                isPath2Live = isPath2Live,
                locked = locked,
                expandedRouteKey = expandedRouteKey,
                onToggleRoute = onToggleRoute,
                onToggleExpand = { key ->
                    expandedRouteKey = if (expandedRouteKey == key) null else key
                },
            )
        }

        // Sleek inline route detail drawer with true animated enter + exit + crossfade (Bug 6 fix!)
        item(key = "route_detail_drawer") {
            AnimatedVisibility(
                visible = expandedRouteKey != null,
                enter = if (reduceMotion) EnterTransition.None else expandVertically(folmeSpring(0.92f, 0.32f), Alignment.Top) + fadeIn(tween(180)),
                exit = if (reduceMotion) ExitTransition.None else shrinkVertically(folmeSpring(0.95f, 0.24f), Alignment.Top) + fadeOut(tween(130)),
            ) {
                val displayKey = retainedDisplayValue(expandedRouteKey, lastExpandedRouteKey) ?: return@AnimatedVisibility
                AnimatedContent(
                    targetState = displayKey,
                    transitionSpec = {
                        if (reduceMotion) {
                            EnterTransition.None togetherWith ExitTransition.None
                        } else {
                            fadeIn(tween(160)) togetherWith fadeOut(tween(100))
                        }
                    },
                    label = "route_detail_crossfade",
                ) { key ->
                    RouteDetailDrawerCard(
                        routeKey = key,
                        uiState = uiState,
                        onClose = { expandedRouteKey = null },
                        onOpenApps = onNavigateToApps,
                        onOpenSettings = onNavigateToSettings,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ConsoleConnectionRecoveryCard(
    connectionDetail: String,
    onReconnect: () -> Unit,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
            .acousticCardRim(20.dp),
        cornerRadius = 20.dp,
        colors = acousticCardColors(),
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
                    modifier = Modifier.size(19.dp),
                )
                Text(
                    text = "暂时连不上后台引擎",
                    color = scheme.onSurface,
                    style = MiuixTheme.textStyles.headline1.copy(fontWeight = FontWeight.SemiBold),
                )
            }
            Text(
                text = connectionDetail,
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
                Text("重新敲门", color = scheme.onPrimary)
            }
        }
    }
}

@Composable
private fun ConsoleSysHapticsHintCard(
    locked: Boolean,
    onReprobe: () -> Unit,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current

    AcousticPressableCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
        cornerRadius = 20.dp,
        colors = CardDefaults.defaultColors(color = semantic.warningContainer),
        showIndication = true,
        withRim = false,
        onClick = {
            tactile?.tabSwitch()
            if (!locked) onReprobe()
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
                    text = "系统「音乐触感」总开关没开",
                    color = scheme.onSurface,
                    style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                )
                Text(
                    text = "去 系统设置 → 声音与触感 打开，回来点我刷新",
                    color = scheme.onSurfaceVariantSummary,
                    style = MiuixTheme.textStyles.footnote1,
                )
            }
        }
    }
}

@Composable
private fun ConsoleStatusHeroCard(
    visualMode: ResonanceVisualMode,
    acousticEnergy: Float,
    effectiveRippleFps: Int,
    isActivePage: Boolean,
    isActivelyResonating: Boolean,
    isFallbackActive: Boolean,
    callBlocked: Boolean,
    locked: Boolean,
    snap: StateSnapshot?,
    connection: ConnectionStatus,
    effectiveMode: String,
    effectiveActiveCount: Int,
    heroChipText: String,
    headline: String,
    heroSubtitle: String,
    onSelectMode: (String) -> Unit,
    onReprobe: () -> Unit,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val reduceMotion = LocalReduceMotion.current
    val tactile = LocalTactileEngine.current

    val glowAlpha = if (isActivelyResonating && isActivePage && !reduceMotion) {
        val pulse = rememberInfiniteTransition(label = "hero_energy_rim")
        val a by pulse.animateFloat(
            initialValue = 0.14f,
            targetValue = 0.30f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1500),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "hero_rim_alpha",
        )
        a
    } else {
        0f
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
            .then(
                if (glowAlpha > 0.001f) {
                    Modifier.border(
                        width = 0.75.dp,
                        color = semantic.primary.copy(alpha = glowAlpha),
                        shape = RoundedCornerShape(24.dp),
                    )
                } else {
                    Modifier.acousticCardRim(24.dp)
                },
            ),
        cornerRadius = 24.dp,
        colors = acousticCardColors(),
    ) {
        ResonanceFieldBox(
            mode = visualMode,
            targetEnergy = acousticEnergy,
            effectiveFps = effectiveRippleFps,
            isActivePage = isActivePage,
            onTapPulse = { energy -> tactile?.shockwavePulse(energy) },
            modifier = Modifier
                .fillMaxWidth()
                .height(176.dp),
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
                    val (pillBg, pillFg) = when {
                        locked || isFallbackActive || callBlocked ->
                            semantic.warningContainer to semantic.warning
                        visualMode == ResonanceVisualMode.APPLYING ->
                            semantic.warningContainer to semantic.warning
                        visualMode == ResonanceVisualMode.ERROR ->
                            semantic.errorContainer to semantic.error
                        visualMode == ResonanceVisualMode.IDLE ->
                            semantic.chipNeutralBg to scheme.onSurfaceVariantSummary
                        isActivelyResonating ->
                            semantic.successContainer to semantic.success
                        else ->
                            scheme.tertiaryContainer to scheme.onTertiaryContainer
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
                        AnimatedContent(
                            targetState = heroChipText,
                            transitionSpec = {
                                if (reduceMotion) {
                                    EnterTransition.None togetherWith ExitTransition.None
                                } else {
                                    (fadeIn(tween(180)) + slideInVertically { it / 3 }) togetherWith
                                        (fadeOut(tween(120)) + slideOutVertically { -it / 3 })
                                }
                            },
                            label = "hero_chip_text",
                        ) { chipText ->
                            Text(
                                text = chipText,
                                color = pillFg,
                                style = MiuixTheme.textStyles.footnote1.copy(
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    AnimatedContent(
                        targetState = if (effectiveRippleFps > 0) "点波纹戳一戳" else "静态声场",
                        transitionSpec = {
                            if (reduceMotion) {
                                EnterTransition.None togetherWith ExitTransition.None
                            } else {
                                fadeIn(tween(180)) togetherWith fadeOut(tween(120))
                            }
                        },
                        label = "hero_ripple_hint",
                    ) { hintLabel ->
                        Text(
                            text = hintLabel,
                            color = scheme.onSurfaceVariantSummary.copy(alpha = 0.85f),
                            style = MiuixTheme.textStyles.footnote1.copy(
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    AnimatedContent(
                        targetState = headline,
                        transitionSpec = {
                            if (reduceMotion) {
                                EnterTransition.None togetherWith ExitTransition.None
                            } else {
                                (fadeIn(tween(200)) + slideInVertically { it / 5 }) togetherWith
                                    (fadeOut(tween(130)) + slideOutVertically { -it / 5 })
                            }
                        },
                        label = "hero_headline_text",
                    ) { titleText ->
                        Text(
                            text = titleText,
                            color = scheme.onSurface,
                            style = MiuixTheme.textStyles.title2.copy(
                                fontSize = 24.sp,
                                lineHeight = 30.sp,
                                letterSpacing = (-0.3).sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    AnimatedContent(
                        targetState = heroSubtitle,
                        transitionSpec = {
                            if (reduceMotion) {
                                EnterTransition.None togetherWith ExitTransition.None
                            } else {
                                fadeIn(tween(190)) togetherWith fadeOut(tween(120))
                            }
                        },
                        label = "hero_subtitle_text",
                    ) { subText ->
                        Text(
                            text = subText,
                            color = scheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.body2.copy(
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (snap?.lastError != null &&
                        (snap.syncState == SyncStates.UNSUPPORTED || snap.syncState == SyncStates.ERROR)
                    ) {
                        Text(
                            text = "${snap.lastError.code}: ${snap.lastError.message}",
                            color = semantic.error,
                            style = MiuixTheme.textStyles.footnote1.monoTabular(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        HorizontalDivider(
            thickness = 0.5.dp,
            color = scheme.dividerLine.copy(alpha = if (semantic.isDark) 0.55f else 0.45f),
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SegmentedModeSwitch(
                selectedMode = effectiveMode,
                enabled = !locked && (snap != null || connection == ConnectionStatus.CONNECTED),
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
                val modeHint = when {
                    locked -> "重启后解锁模式切换"
                    effectiveMode == A2hModes.GLOBAL -> "谁响振谁（通话和提示音除外）"
                    effectiveMode == A2hModes.WHITELIST ->
                        "已点名 $effectiveActiveCount 款，各振各的不打架"
                    else -> "已暂停，随时满血复活"
                }
                AnimatedContent(
                    targetState = modeHint,
                    transitionSpec = {
                        if (reduceMotion) {
                            EnterTransition.None togetherWith ExitTransition.None
                        } else {
                            fadeIn(tween(180)) togetherWith fadeOut(tween(110))
                        }
                    },
                    label = "hero_mode_hint",
                    modifier = Modifier.weight(1f),
                ) { hintText ->
                    Text(
                        text = hintText,
                        color = scheme.onSurfaceVariantSummary,
                        style = MiuixTheme.textStyles.footnote1.tabular(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!locked && (snap?.syncState == SyncStates.UNSUPPORTED || snap?.syncState == SyncStates.ERROR)) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "重新探测",
                        color = scheme.onTertiaryContainer,
                        style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier
                            .tactileClickable {
                                tactile?.tabSwitch()
                                onReprobe()
                            }
                            .clip(CircleShape)
                            .background(scheme.tertiaryContainer)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ConsoleActiveStreamsSection(
    snap: StateSnapshot?,
    activeRoute: String,
    isPlaying: Boolean,
    isStockLive: Boolean,
    isFallbackActive: Boolean,
    isActivePage: Boolean,
    activePathInfo: ActivePathDisplay,
    labelByPkg: Map<String, String>,
    playbackCardExpanded: Boolean,
    onTogglePlaybackCard: (Boolean) -> Unit,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val reduceMotion = LocalReduceMotion.current

    val pb = snap?.playback
    val l2 = snap?.diagnostics?.l2Policy
    val l3 = snap?.diagnostics?.l3AlsaLease
    val l4 = snap?.diagnostics?.l4PcmLive
    val activeStreams = pb?.streams?.filter { it.active }.orEmpty()
    val routeTitle = routeDisplayName(activeRoute)
    val sinkLabel = activeSinkDisplayLabel(l4?.activeSink.orEmpty(), isFallbackActive, isStockLive)
    val pcmBadge = TelemetryHonesty.resolveHardwarePcmBadge(snap)
    val isoState = l3?.resolveIsolationState() ?: IsolationTriState.STANDBY
    val (_, isoFg) = isolationColors(isoState)
    val isoLabel = when (isoState) {
        IsolationTriState.PASS -> "${l3?.cs35l43ChecksPassed ?: 12}/${l3?.cs35l43ChecksTotal ?: 12} 零串音"
        IsolationTriState.STANDBY -> "未占通道"
        IsolationTriState.FAIL -> "${l3?.cs35l43ChecksPassed ?: 0}/${l3?.cs35l43ChecksTotal ?: 12} 异常"
    }
    val collapsedSummary = if (activeStreams.isNotEmpty()) {
        val leadApp = resolveStreamAppLabel(activeStreams.first(), labelByPkg)
        "${activeStreams.size} 路 · $leadApp · ${pcmBadge.label}"
    } else {
        "0 路 · ${pcmBadge.label} · $isoLabel"
    }

    ExpandableCardSection(
        expanded = playbackCardExpanded,
        onToggle = { onTogglePlaybackCard(!playbackCardExpanded) },
        modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
        cornerRadius = 20.dp,
        header = { expanded, onHeaderClick ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onHeaderClick)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val liveDotPulse = if (activePathInfo.liveDot && isActivePage && !reduceMotion) {
                        val pulse = rememberInfiniteTransition(label = "playback_dot_pulse")
                        val a by pulse.animateFloat(
                            initialValue = 0.42f,
                            targetValue = 1.0f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(durationMillis = 950),
                                repeatMode = RepeatMode.Reverse,
                            ),
                            label = "playback_dot_alpha",
                        )
                        a
                    } else {
                        1f
                    }
                    val dotTint by animateColorAsState(
                        targetValue = activePathInfo.contentColor,
                        animationSpec = AcousticMotion.fastEffects(),
                        label = "playback_dot_color",
                    )
                    Box(
                        modifier = Modifier
                            .size(7.5.dp)
                            .graphicsLayer { alpha = liveDotPulse }
                            .clip(CircleShape)
                            .background(dotTint),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        AnimatedContent(
                            targetState = if (isPlaying) "$routeTitle · 播放中" else "$routeTitle · 待机",
                            transitionSpec = {
                                if (reduceMotion) {
                                    EnterTransition.None togetherWith ExitTransition.None
                                } else {
                                    fadeIn(tween(180)) togetherWith fadeOut(tween(110))
                                }
                            },
                            label = "playback_route_title",
                        ) { routeHeadline ->
                            Text(
                                text = routeHeadline,
                                color = scheme.onSurface,
                                style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = if (expanded) sinkLabel else collapsedSummary,
                            color = if (isFallbackActive) semantic.warning else scheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.footnote1.tabular(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                SoftTonalBadge(
                    text = activePathInfo.shortBadge,
                    containerColor = activePathInfo.containerColor,
                    contentColor = activePathInfo.contentColor,
                    showDot = activePathInfo.liveDot,
                )
                Spacer(Modifier.width(6.dp))
                ExpandableChevron(
                    expanded = expanded,
                    contentDescription = if (expanded) "收起播放详情" else "展开播放详情",
                )
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            if (isFallbackActive && l4 != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .squircleSurface(color = semantic.warningContainer, cornerRadius = 11.dp)
                        .padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_circle_alert),
                        contentDescription = null,
                        tint = semantic.warning,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = "备用顶班 (${l4.activeSink}) · ${l4.fallbackReason.ifBlank { "主通路暂未激活" }}",
                        color = scheme.onSurface,
                        style = MiuixTheme.textStyles.footnote1,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else if (l2 != null &&
                l2.blockReason.isNotBlank() &&
                l2.activePath != ActivePaths.PATH1_SPEAKER_FAST &&
                l2.activePath != ActivePaths.PATH2_ISOLATED_DSP
            ) {
                val reasonText = blockReasonDisplayText(l2.blockReason)
                if (reasonText.isNotEmpty()) {
                    Text(
                        text = reasonText,
                        color = scheme.onSurfaceVariantSummary,
                        style = MiuixTheme.textStyles.footnote1,
                        modifier = Modifier
                            .fillMaxWidth()
                            .squircleSurface(color = semantic.nestedWell, cornerRadius = 10.dp)
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MatrixMetricCell(
                    label = "音源",
                    value = "${activeStreams.size} 路",
                    valueColor = if (activeStreams.isNotEmpty()) scheme.primary else scheme.onSurfaceVariantSummary,
                    modifier = Modifier.weight(0.75f),
                )
                MatrixMetricCell(
                    label = "硬件态",
                    value = pcmBadge.label,
                    valueColor = hardwareToneColor(pcmBadge.tone),
                    mono = true,
                    modifier = Modifier.weight(1.05f),
                )
                MatrixMetricCell(
                    label = "扬声器隔离",
                    value = isoLabel,
                    valueColor = isoFg,
                    modifier = Modifier.weight(1.2f),
                )
            }

            if (activeStreams.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .squircleSurface(color = semantic.nestedWell, cornerRadius = 11.dp)
                        .padding(horizontal = 13.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = if (pb?.helperConnected == true) "静悄悄的，放首歌试试？" else "正在等音频监听器就位…",
                        color = scheme.onSurfaceVariantSummary,
                        style = MiuixTheme.textStyles.footnote1,
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .squircleSurface(color = semantic.nestedWell, cornerRadius = 12.dp)
                        .padding(vertical = 3.dp),
                ) {
                    activeStreams.forEachIndexed { idx, stream ->
                        if (idx > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                thickness = 0.75.dp,
                                color = scheme.dividerLine,
                            )
                        }
                        StreamMatrixRow(
                            stream = stream,
                            appLabel = resolveStreamAppLabel(stream, labelByPkg),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConsolePrimaryRoutesRow(
    snap: StateSnapshot?,
    routesCfg: RoutesConfig,
    activeRoute: String,
    isStockLive: Boolean,
    isPath2Live: Boolean,
    locked: Boolean,
    expandedRouteKey: String?,
    onToggleRoute: (routeKey: String, enabled: Boolean) -> Unit,
    onToggleExpand: (String) -> Unit,
) {
    val tactile = LocalTactileEngine.current
    val spkSuppressed = snap?.diagnostics?.l1Hal?.stockSuppressedForPath2 == true
    val isSpeakerPath2 = isPath2Live && !TelemetryHonesty.isExternalPeripheralRoute(activeRoute)
    val isSoloPromotedPath2 = isSpeakerPath2 && !routesCfg.background.enabled
    val bgActive = isSpeakerPath2 && routesCfg.background.enabled

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RouteMatrixTile(
            iconRes = R.drawable.ic_speaker,
            title = "扬声器原厂",
            subtitle = when {
                isSoloPromotedPath2 -> "已切独立 TDM 起振"
                spkSuppressed && TelemetryHonesty.isExternalPeripheralRoute(activeRoute) -> "外设当班已让路"
                spkSuppressed -> "并发当班已让路"
                isStockLive -> "原厂直驱起振中"
                routesCfg.speaker.enabled -> "外放原厂直驱"
                else -> "已关闭"
            },
            metaLine = if (routesCfg.speaker.enabled) "≈12ms" else null,
            badgeText = when {
                isSoloPromotedPath2 -> "独立起振"
                isStockLive -> "起振中"
                spkSuppressed -> "已让路"
                routesCfg.speaker.enabled -> "就绪"
                else -> "已关"
            },
            badgeActive = isStockLive || isSoloPromotedPath2,
            checked = routesCfg.speaker.enabled,
            switchEnabled = !locked && snap != null,
            selected = expandedRouteKey == "speaker",
            onCheckedChange = { checked ->
                tactile?.appToggle(checked)
                onToggleRoute("speaker", checked)
            },
            onCardClick = {
                tactile?.tabSwitch()
                onToggleExpand("speaker")
            },
            modifier = Modifier.weight(1f),
        )

        RouteMatrixTile(
            iconRes = R.drawable.ic_layers,
            title = "后台并发",
            subtitle = when {
                bgActive -> "白名单独立起振中"
                routesCfg.background.enabled -> "切后台/开黑稳振"
                else -> "多音源自动避让"
            },
            metaLine = if (routesCfg.background.enabled && routesCfg.background.keepOnScreenOff) "息屏保振" else null,
            badgeText = when {
                bgActive -> "隔离中"
                routesCfg.background.enabled -> "已开"
                else -> "已关"
            },
            badgeActive = bgActive,
            checked = routesCfg.background.enabled,
            switchEnabled = !locked && snap != null,
            selected = expandedRouteKey == "background",
            onCheckedChange = { checked ->
                tactile?.appToggle(checked)
                onToggleRoute("background", checked)
            },
            onCardClick = {
                tactile?.tabSwitch()
                onToggleExpand("background")
            },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ConsolePeripheralRoutesRow(
    snap: StateSnapshot?,
    routesCfg: RoutesConfig,
    activeRoute: String,
    isPath2Live: Boolean,
    locked: Boolean,
    expandedRouteKey: String?,
    onToggleRoute: (routeKey: String, enabled: Boolean) -> Unit,
    onToggleExpand: (String) -> Unit,
) {
    val tactile = LocalTactileEngine.current
    val btLive = isPath2Live && TelemetryHonesty.isBluetoothRoute(activeRoute)
    val usbLive = isPath2Live && TelemetryHonesty.isUsbRoute(activeRoute)
    val btCodec = snap?.playback?.btCodec?.takeIf { it.isNotBlank() }
    val btDelay = TapSyncMath.effectiveBluetoothDelayMs(
        config = routesCfg.bluetooth,
        activeCodec = btCodec,
        activeDevice = snap?.playback?.btDevice,
    )
    val usbDelay = TapSyncMath.effectiveUsbDelayMs(
        config = routesCfg.usb,
        activeDevice = snap?.playback?.usbDevice,
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RouteMatrixTile(
            iconRes = R.drawable.ic_route_bluetooth,
            title = "蓝牙音乐",
            subtitle = "耳机随乐对拍振动",
            metaLine = if (btCodec != null) "$btCodec · ${btDelay}ms" else "${btDelay}ms",
            badgeText = when {
                btLive -> "起振中"
                routesCfg.bluetooth.enabled -> "已开"
                else -> "已关"
            },
            badgeActive = btLive,
            checked = routesCfg.bluetooth.enabled,
            switchEnabled = !locked && snap != null,
            selected = expandedRouteKey == "bluetooth",
            onCheckedChange = { checked ->
                tactile?.appToggle(checked)
                onToggleRoute("bluetooth", checked)
            },
            onCardClick = {
                tactile?.tabSwitch()
                onToggleExpand("bluetooth")
            },
            modifier = Modifier.weight(1f),
        )

        RouteMatrixTile(
            iconRes = R.drawable.ic_usb,
            title = "USB 设备",
            subtitle = "小尾巴/DAC 随乐振",
            metaLine = "${if (routesCfg.usb.preserveHiresDirect) "Hi-Res" else "标准"} · ${usbDelay}ms",
            badgeText = when {
                usbLive -> "起振中"
                routesCfg.usb.enabled -> "已开"
                else -> "已关"
            },
            badgeActive = usbLive,
            checked = routesCfg.usb.enabled,
            switchEnabled = !locked && snap != null,
            selected = expandedRouteKey == "usb",
            onCheckedChange = { checked ->
                tactile?.appToggle(checked)
                onToggleRoute("usb", checked)
            },
            onCardClick = {
                tactile?.tabSwitch()
                onToggleExpand("usb")
            },
            modifier = Modifier.weight(1f),
        )
    }
}

private data class ActivePathDisplay(
    val shortBadge: String,
    val containerColor: Color,
    val contentColor: Color,
    val liveDot: Boolean,
)

@Composable
private fun resolveActivePathDisplay(uiState: A2hUiState): ActivePathDisplay {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val snap = uiState.snapshot
    val route = snap?.playback?.activeRoute.orEmpty()
    val l2 = snap?.diagnostics?.l2Policy
    val l4 = snap?.diagnostics?.l4PcmLive

    if (l2?.callBlocked == true || l2?.activePath == ActivePaths.BLOCKED_CALL) {
        return ActivePathDisplay("通话护体", semantic.warningContainer, semantic.warning, false)
    }
    if (l4?.fallbackActive == true) {
        val label = when (l4.activeSink) {
            ActiveSinks.FALLBACK_ASP_PCM -> "备用: PCM"
            ActiveSinks.FALLBACK_OWT_PWLE -> "备用: FF"
            else -> "备用通路"
        }
        return ActivePathDisplay(label, semantic.warningContainer, semantic.warning, true)
    }
    return when (l2?.activePath) {
        ActivePaths.PATH2_ISOLATED_DSP -> {
            val running = TelemetryHonesty.isPath2Live(snap)
            ActivePathDisplay(
                shortBadge = if (running) "Path 2 隔离" else "Path 2 待机",
                containerColor = if (running) semantic.successContainer else semantic.chipNeutralBg,
                contentColor = if (running) semantic.success else scheme.onSurfaceVariantSummary,
                liveDot = running,
            )
        }
        ActivePaths.PATH1_SPEAKER_FAST -> {
            if (TelemetryHonesty.isExternalPeripheralRoute(route)) {
                ActivePathDisplay(
                    shortBadge = TelemetryHonesty.standbyBadgeForRoute(route),
                    containerColor = semantic.chipNeutralBg,
                    contentColor = scheme.onSurfaceVariantSummary,
                    liveDot = false,
                )
            } else {
                val live = TelemetryHonesty.isSpeakerStockA2hLive(snap)
                ActivePathDisplay(
                    shortBadge = if (live) "Path 1 原厂" else "外放就绪",
                    containerColor = if (live) semantic.successContainer else scheme.tertiaryContainer,
                    contentColor = if (live) semantic.success else scheme.onTertiaryContainer,
                    liveDot = live,
                )
            }
        }
        ActivePaths.PAUSE_GATE ->
            ActivePathDisplay("暂停门控", semantic.chipNeutralBg, scheme.onSurfaceVariantSummary, false)
        ActivePaths.BLOCKED_SETTING ->
            ActivePathDisplay("系统已关", semantic.warningContainer, semantic.warning, false)
        ActivePaths.UNSUPPORTED ->
            ActivePathDisplay("暂不支持", semantic.errorContainer, semantic.error, false)
        else -> {
            if (TelemetryHonesty.isSpeakerStockA2hLive(snap)) {
                ActivePathDisplay("Path 1 原厂", semantic.successContainer, semantic.success, true)
            } else {
                ActivePathDisplay(
                    shortBadge = TelemetryHonesty.standbyBadgeForRoute(route),
                    containerColor = semantic.chipNeutralBg,
                    contentColor = scheme.onSurfaceVariantSummary,
                    liveDot = false,
                )
            }
        }
    }
}

@Composable
private fun MatrixMetricCell(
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
            .squircleSurface(color = semantic.nestedWell, cornerRadius = 11.dp)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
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
            color = valueColor,
            style = if (mono) {
                MiuixTheme.textStyles.footnote1.monoTabular().copy(fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            } else {
                MiuixTheme.textStyles.footnote1.tabular().copy(fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StreamMatrixRow(
    stream: PlaybackStreamInfo,
    appLabel: String,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AppIconBadge(
            packageName = stream.packageName,
            size = 32.dp,
            cornerRadius = 8.dp,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = appLabel,
                    color = scheme.onSurface,
                    style = MiuixTheme.textStyles.body2.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (stream.foreground) scheme.tertiaryContainer else scheme.surfaceContainer)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = if (stream.foreground) "前台" else "后台",
                        color = if (stream.foreground) scheme.onTertiaryContainer else scheme.onSurfaceVariantSummary,
                        style = MiuixTheme.textStyles.footnote1.copy(
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                }
            }
            Text(
                text = if (!stream.captureAllowed) "UID ${stream.uid} · 禁止捕获" else "UID ${stream.uid}",
                color = if (!stream.captureAllowed) semantic.warning else scheme.onSurfaceVariantSummary,
                style = MiuixTheme.textStyles.footnote1.monoTabular().copy(fontSize = 10.5.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        SoftTonalBadge(
            text = if (stream.authorized) "放行" else "屏蔽",
            containerColor = if (stream.authorized) semantic.successContainer else semantic.chipNeutralBg,
            contentColor = if (stream.authorized) semantic.success else scheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun RouteMatrixTile(
    @DrawableRes iconRes: Int,
    title: String,
    subtitle: String,
    badgeText: String,
    badgeActive: Boolean,
    checked: Boolean,
    switchEnabled: Boolean,
    selected: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onCardClick: () -> Unit,
    modifier: Modifier = Modifier,
    metaLine: String? = null,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val iconBg by animateColorAsState(
        targetValue = when {
            badgeActive -> semantic.successContainer
            checked -> scheme.tertiaryContainer
            else -> semantic.nestedWell
        },
        animationSpec = AcousticMotion.fastEffects(),
        label = "route_icon_bg",
    )
    val iconTint by animateColorAsState(
        targetValue = when {
            badgeActive -> semantic.success
            checked -> scheme.onTertiaryContainer
            else -> scheme.onSurfaceVariantSummary
        },
        animationSpec = AcousticMotion.fastEffects(),
        label = "route_icon_tint",
    )
    val tileSurfaceColor by animateColorAsState(
        targetValue = if (selected) {
            scheme.tertiaryContainer.copy(alpha = if (semantic.isDark) 0.42f else 0.62f)
        } else {
            semantic.cardSurface
        },
        animationSpec = AcousticMotion.fastEffects(),
        label = "route_tile_bg",
    )

    AcousticPressableCard(
        modifier = modifier.then(
            if (selected) {
                Modifier.border(
                    width = 1.dp,
                    color = scheme.primary.copy(alpha = if (semantic.isDark) 0.56f else 0.44f),
                    shape = RoundedCornerShape(20.dp),
                )
            } else {
                Modifier
            },
        ),
        cornerRadius = 20.dp,
        colors = CardDefaults.defaultColors(color = tileSurfaceColor),
        showIndication = true,
        withRim = !selected,
        onClick = onCardClick,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .squircleSurface(color = iconBg, cornerRadius = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Switch(
                    checked = checked,
                    onCheckedChange = onCheckedChange,
                    enabled = switchEnabled,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    color = scheme.onSurface,
                    style = MiuixTheme.textStyles.body2.copy(fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    color = scheme.onSurfaceVariantSummary,
                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.5.sp, lineHeight = 15.5.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SoftTonalBadge(
                    text = badgeText,
                    containerColor = if (badgeActive) semantic.successContainer else semantic.nestedWell,
                    contentColor = if (badgeActive) semantic.success else scheme.onSurfaceVariantSummary,
                    showDot = badgeActive,
                )
                if (metaLine != null) {
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = metaLine,
                        color = scheme.onSurfaceVariantSummary,
                        style = MiuixTheme.textStyles.footnote1.monoTabular().copy(fontSize = 10.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun RouteDetailDrawerCard(
    routeKey: String,
    uiState: A2hUiState,
    onClose: () -> Unit,
    onOpenApps: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val snap = uiState.snapshot
    val routesCfg = uiState.sync.effectiveRoutes

    val (title, body, chip) = when (routeKey) {
        "speaker" -> Triple(
            "扬声器原厂",
            "单放走系统原厂直通（约 12ms，几乎零耗电）；多音源并发时自动让路给独立隔离通道。",
            "Source: ${snap?.hardware?.hapticsSource ?: "—"}",
        )
        "background" -> Triple(
            "后台并发",
            "按应用 UID 单独抓音频，边听歌边刷抖音/打游戏也能只振白名单，互不串味。",
            "息屏:${if (routesCfg.background.keepOnScreenOff) "开" else "关"} · 静音歇:${if (routesCfg.background.pauseWhenSilent) "开" else "关"}",
        )
        "bluetooth" -> Triple(
            "蓝牙音乐",
            "自带 0–500ms 延迟对齐，戴耳机听歌手机刚好卡在鼓点上。嫌不对拍？去「设置」点几下校准。",
            "${snap?.playback?.btDevice?.ifBlank { "未连设备" } ?: "未连设备"} · ${snap?.playback?.btCodec?.ifBlank { "—" } ?: "—"} · ${routesCfg.bluetooth.latencyOffsetMs}ms",
        )
        else -> Triple(
            "USB 设备",
            "只读分流不碰原声，小尾巴 / DAC 照样跑 Hi-Res，手机顺便给你补上低频振感。",
            "${snap?.playback?.usbDevice?.ifBlank { "未连设备" } ?: "未连设备"} · ${routesCfg.usb.latencyOffsetMs}ms",
        )
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .acousticCardRim(20.dp),
        cornerRadius = 20.dp,
        colors = acousticCardColors(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    color = scheme.onSurface,
                    style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                )
                Text(
                    text = "收起",
                    color = scheme.primary,
                    style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier
                        .tactileClickable(onClick = onClose)
                        .clip(CircleShape)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            Text(
                text = body,
                color = scheme.onSurfaceVariantSummary,
                style = MiuixTheme.textStyles.footnote1,
            )
            Text(
                text = chip,
                color = scheme.primary,
                style = MiuixTheme.textStyles.footnote1.monoTabular().copy(fontSize = 11.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .tactileClickable(onClick = onOpenSettings)
                        .squircleSurface(color = scheme.tertiaryContainer, cornerRadius = 12.dp)
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "去调校",
                        color = scheme.onTertiaryContainer,
                        style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .tactileClickable(onClick = onOpenApps)
                        .squircleSurface(color = semantic.nestedWell, cornerRadius = 12.dp)
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "管名单",
                        color = scheme.onSurface,
                        style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

private fun resolveStreamAppLabel(
    stream: PlaybackStreamInfo,
    installedLabels: Map<String, String>,
): String {
    val pkg = stream.packageName
    if (pkg.isBlank()) return "UID ${stream.uid}"
    return installedLabels[pkg]
        ?: PoolBudget.officialNameMap[pkg]
        ?: PoolBudget.recommendedMediaPackages[pkg]
        ?: PoolBudget.recommendedGamePackages[pkg]
        ?: pkg
}

internal fun routeDisplayName(route: String): String = when (route) {
    "speaker" -> "扬声器"
    "bluetooth_a2dp" -> "蓝牙 A2DP"
    "bluetooth_ble" -> "蓝牙 LE Audio"
    "bluetooth_sco" -> "蓝牙通话"
    "usb" -> "USB 音频"
    "earpiece" -> "听筒"
    "wired" -> "有线音频"
    "pending" -> "识别中…"
    "idle", "" -> "空闲"
    else -> route
}

internal fun activeSinkDisplayLabel(activeSink: String, fallback: Boolean, stockLive: Boolean = false): String = when (activeSink) {
    ActiveSinks.STOCK_SPEAKER_A2H -> "原厂直通 · CS40L26A"
    ActiveSinks.TDM_A2H_SLOT23 -> "TDM 隔离 A2H · Slot 2-3"
    ActiveSinks.FALLBACK_ASP_PCM -> "备用 · ASP PCM Slot 2"
    ActiveSinks.FALLBACK_OWT_PWLE -> "备用 · Input FF/OWT"
    else -> when {
        fallback -> "备用通路"
        stockLive -> "原厂直通 · CS40L26A"
        else -> "马达待机"
    }
}

private fun blockReasonDisplayText(code: String): String = when (code) {
    "CALL_OR_VOICE_PROTECTED" -> "通话/语音保护中，零采集"
    "MODE_OFF" -> ""
    "SYSTEM_HAPTIC_DISABLED" -> "系统「音乐触感」总开关没开"
    "MULTI_SOURCE_BG_OFF" -> "多音源打架，后台并发未开已自动避让"
    "NO_AUTHORIZED_STREAM" -> "放歌的都不在白名单里，静观其变"
    "SPEAKER_ROUTE_DISABLED" -> "扬声器通路已关"
    "BLUETOOTH_ROUTE_DISABLED" -> "蓝牙音乐通路已关，打开开关就能振"
    "BLUETOOTH_IDLE" -> "蓝牙已就位，坐等放歌"
    "USB_ROUTE_DISABLED" -> "USB 设备通路已关，打开开关就能振"
    "USB_IDLE" -> "USB 已就位，坐等放歌"
    "USB_HIRES_DIRECT_PROTECTED" -> "检测到独占 Hi-Res 直通，已礼让音质"
    "ROUTE_DISCOVERY_PENDING" -> "正在重新确认输出设备…"
    "SPEAKER_PATH2_FALLBACK_STOCK_IDLE",
    "SOLO_GAME_PATH2_PROMOTED" -> "原厂未接管该音源，已自动切独立 TDM 起振"
    "ROUTE_UNSUPPORTED_ANALOG_OR_UNKNOWN" -> "模拟/未知接口暂不支持"
    else -> code
}
