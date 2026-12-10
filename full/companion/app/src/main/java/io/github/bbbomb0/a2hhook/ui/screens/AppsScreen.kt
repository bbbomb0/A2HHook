// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bbbomb0.a2hhook.R
import io.github.bbbomb0.a2hhook.data.A2hModes
import io.github.bbbomb0.a2hhook.data.A2hUiState
import io.github.bbbomb0.a2hhook.data.InstalledAppInfo
import io.github.bbbomb0.a2hhook.data.MainTab
import io.github.bbbomb0.a2hhook.data.PoolBudget
import io.github.bbbomb0.a2hhook.data.WhitelistEntry
import io.github.bbbomb0.a2hhook.ui.components.AcousticPressableCard
import io.github.bbbomb0.a2hhook.ui.components.AcousticSectionTitle
import io.github.bbbomb0.a2hhook.ui.components.AppIconBadge
import io.github.bbbomb0.a2hhook.ui.components.EdgeDockFastScroller
import io.github.bbbomb0.a2hhook.ui.components.ExpandableBody
import io.github.bbbomb0.a2hhook.ui.components.ExpandableChevron
import io.github.bbbomb0.a2hhook.ui.components.FastScrollerMath
import io.github.bbbomb0.a2hhook.ui.components.NonPredictiveBackGuard
import io.github.bbbomb0.a2hhook.ui.components.PredictiveBackPolicy
import io.github.bbbomb0.a2hhook.ui.components.SoftTonalBadge
import io.github.bbbomb0.a2hhook.ui.components.TopBannersAnchor
import io.github.bbbomb0.a2hhook.ui.components.acousticCardColors
import io.github.bbbomb0.a2hhook.ui.components.acousticCardRim
import io.github.bbbomb0.a2hhook.ui.components.tactileClickable
import io.github.bbbomb0.a2hhook.ui.glass.LocalReduceMotion
import io.github.bbbomb0.a2hhook.ui.haptics.LocalTactileEngine
import io.github.bbbomb0.a2hhook.ui.theme.AcousticMotion
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import io.github.bbbomb0.a2hhook.ui.theme.monoTabular
import io.github.bbbomb0.a2hhook.ui.theme.tabular
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.Search
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import java.util.Locale

enum class AppFilterChip(val label: String) {
    ALL("全部"),
    ENABLED("已选"),
    MEDIA("影音"),
    GAME("游戏"),
    SYSTEM("系统"),
}

@Immutable
private data class AppDisplayRow(
    val packageName: String,
    val label: String,
    val labelLower: String,
    val packageLower: String,
    val byteCost: Int,
    val isEnabled: Boolean,
    val inWhitelist: Boolean,
    val isInstalled: Boolean,
    val isMedia: Boolean,
    val isGame: Boolean,
    val isSystem: Boolean,
    val isOfficial: Boolean,
)

@Composable
fun AppsScreen(
    uiState: A2hUiState,
    installedApps: List<InstalledAppInfo>,
    searchQuery: String,
    showAddDialog: Boolean,
    onShowAddDialogChange: (Boolean) -> Unit,
    predictiveBackEnabled: Boolean,
    fastScrollerDockedRight: Boolean,
    onFastScrollerSideChange: (dockedRight: Boolean) -> Unit,
    listState: LazyListState,
    contentPadding: PaddingValues,
    scrollBehavior: ScrollBehavior,
    onSelectMode: (String) -> Unit,
    onTogglePackage: (String, Boolean) -> Unit,
    onAddPackage: (String) -> String?,
    onRemovePackage: (String) -> Unit,
    onRestoreDefaults: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current
    val reduceMotion = LocalReduceMotion.current
    val context = LocalContext.current
    val view = LocalView.current
    val locked = uiState.isPreRebootLocked

    var selectedFilter by rememberSaveable { mutableStateOf(AppFilterChip.ALL) }
    var capacityExpanded by rememberSaveable { mutableStateOf(false) }
    var recExpanded by rememberSaveable { mutableStateOf(true) }
    var expandedPkg by rememberSaveable { mutableStateOf<String?>(null) }

    val whitelist = uiState.sync.effectiveWhitelist
    val whitelistMap = remember(whitelist) { whitelist.associateBy { it.packageName } }
    val installedMap = remember(installedApps) { installedApps.associateBy { it.packageName } }

    // Smart recommended installed music/video & game apps not yet enabled
    val recommendedApps = remember(installedApps, whitelistMap) {
        installedApps.filter { app ->
            val enabled = whitelistMap[app.packageName]?.enabled == true
            val visibleSystem = !app.isSystem || app.isOfficial
            !enabled && visibleSystem && (
                PoolBudget.recommendedMediaPackages.containsKey(app.packageName) ||
                    PoolBudget.recommendedGamePackages.containsKey(app.packageName) ||
                    app.isMedia ||
                    app.isGame
                )
        }.sortedWith(
            compareByDescending<InstalledAppInfo> {
                PoolBudget.recommendedMediaPackages.containsKey(it.packageName) ||
                    PoolBudget.recommendedGamePackages.containsKey(it.packageName)
            }.thenByDescending { it.isMedia }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }
        ).take(16)
    }

    val baseSortedRows = remember(installedApps, whitelist, installedMap) {
        val all = ArrayList<AppDisplayRow>(installedApps.size + whitelist.size)
        val seen = HashSet<String>(whitelist.size * 2)
        for (entry in whitelist) {
            seen.add(entry.packageName)
            val installed = installedMap[entry.packageName]
            val resolvedLabel = installed?.label
                ?: PoolBudget.officialNameMap[entry.packageName]
                ?: PoolBudget.recommendedMediaPackages[entry.packageName]
                ?: PoolBudget.recommendedGamePackages[entry.packageName]
                ?: entry.packageName
            all += AppDisplayRow(
                packageName = entry.packageName,
                label = resolvedLabel,
                labelLower = installed?.labelLower ?: resolvedLabel.lowercase(Locale.ROOT),
                packageLower = installed?.packageLower ?: entry.packageName.lowercase(Locale.ROOT),
                byteCost = installed?.byteCost ?: PoolBudget.entryBytes(entry.packageName),
                isEnabled = entry.enabled,
                inWhitelist = true,
                isInstalled = installed != null,
                isMedia = installed?.isMedia ?: PoolBudget.recommendedMediaPackages.containsKey(entry.packageName),
                isGame = installed?.isGame ?: PoolBudget.recommendedGamePackages.containsKey(entry.packageName),
                isSystem = installed?.isSystem ?: false,
                isOfficial = PoolBudget.officialNameMap.containsKey(entry.packageName),
            )
        }
        for (app in installedApps) {
            if (!seen.contains(app.packageName)) {
                all += AppDisplayRow(
                    packageName = app.packageName,
                    label = app.label,
                    labelLower = app.labelLower,
                    packageLower = app.packageLower,
                    byteCost = app.byteCost,
                    isEnabled = false,
                    inWhitelist = false,
                    isInstalled = true,
                    isMedia = app.isMedia,
                    isGame = app.isGame,
                    isSystem = app.isSystem,
                    isOfficial = app.isOfficial,
                )
            }
        }
        all.sortWith(
            compareByDescending<AppDisplayRow> { it.isEnabled }
                .thenByDescending { it.inWhitelist }
                .thenByDescending { it.isOfficial }
                .thenByDescending { it.isMedia }
                .thenByDescending { it.isGame }
                .thenBy { it.isSystem }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }
        )
        all
    }

    val mergedRows = remember(baseSortedRows, selectedFilter, searchQuery) {
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        baseSortedRows.filter { row ->
            val matchesFilter = when (selectedFilter) {
                AppFilterChip.ALL -> !row.isSystem || row.inWhitelist || row.isEnabled || row.isOfficial
                AppFilterChip.ENABLED -> row.isEnabled
                AppFilterChip.MEDIA -> (row.isMedia || row.isOfficial) && (!row.isSystem || row.isOfficial || row.inWhitelist)
                AppFilterChip.GAME -> row.isGame && (!row.isSystem || row.inWhitelist)
                AppFilterChip.SYSTEM -> row.isSystem
            }
            if (!matchesFilter) return@filter false
            q.isEmpty() || row.labelLower.contains(q) || row.packageLower.contains(q)
        }
    }

    val bytesUsed = uiState.sync.effectiveBytesUsed
    val bytesMax = uiState.sync.effectiveBytesMax
    val activeCount = uiState.sync.effectiveActiveCount
    val remainingBytes = (bytesMax - 1 - bytesUsed).coerceAtLeast(0)
    val estimatedMoreApps = remainingBytes / 22
    val capacitySummary = when {
        estimatedMoreApps > 0 -> "已选 $activeCount 款 · 还能塞约 $estimatedMoreApps 款"
        remainingBytes >= 10 -> "已选 $activeCount 款 · 快挤满啦"
        else -> "已选 $activeCount 款 · 名单满员"
    }
    val fillRatio = PoolBudget.usageFraction(bytesUsed, bytesMax)
    val animatedFill by animateFloatAsState(
        targetValue = fillRatio,
        animationSpec = AcousticMotion.defaultSpatial(),
        label = "pool_fill",
    )
    val meterColor by animateColorAsState(
        targetValue = when {
            fillRatio >= 0.92f -> semantic.error
            fillRatio >= 0.76f -> semantic.warning
            else -> scheme.primary
        },
        animationSpec = AcousticMotion.defaultEffects(),
        label = "pool_color",
    )
    val meterContainerColor by animateColorAsState(
        targetValue = when {
            fillRatio >= 0.92f -> semantic.errorContainer
            fillRatio >= 0.76f -> semantic.warningContainer
            else -> scheme.tertiaryContainer
        },
        animationSpec = AcousticMotion.defaultEffects(),
        label = "pool_container_color",
    )

    val showRecommendedStrip = recommendedApps.isNotEmpty() && searchQuery.isBlank() && selectedFilter != AppFilterChip.SYSTEM
    val headerItemsBeforeRows = if (showRecommendedStrip) 6 else 5

    Box(modifier = Modifier.fillMaxSize()) {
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
                currentTab = MainTab.APPS,
                onDismissBanner = onDismissBanner,
            )
        }

        // Global Mode Clarity Pill
        item(key = "global_clarity_banner") {
            AnimatedVisibility(
                visible = uiState.sync.effectiveMode == A2hModes.GLOBAL,
                enter = if (reduceMotion) EnterTransition.None else expandVertically() + fadeIn(),
                exit = if (reduceMotion) ExitTransition.None else shrinkVertically() + fadeOut(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                        .squircleSurface(color = scheme.tertiaryContainer, cornerRadius = 16.dp)
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_waves),
                        contentDescription = null,
                        tint = scheme.onTertiaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "现在是全局开蹦，名单先替你存着，切回白名单立马生效。",
                        color = scheme.onSurface,
                        style = MiuixTheme.textStyles.footnote1,
                        modifier = Modifier.weight(1f),
                    )
                    if (!locked) {
                        Text(
                            text = "切白名单",
                            color = scheme.onTertiaryContainer,
                            style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .tactileClickable {
                                    tactile?.modeSwitch()
                                    onSelectMode(A2hModes.WHITELIST)
                                }
                                .clip(CircleShape)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }

        // RW .bss Pool Capacity Card
        item(key = "pool_capacity") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                    .acousticCardRim(20.dp),
                cornerRadius = 20.dp,
                colors = acousticCardColors(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) {
                            tactile?.tabSwitch()
                            capacityExpanded = !capacityExpanded
                        }
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = capacitySummary,
                            color = scheme.onSurface,
                            style = MiuixTheme.textStyles.body2.tabular().copy(fontWeight = FontWeight.Medium),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        SoftTonalBadge(
                            text = "$bytesUsed / $bytesMax B",
                            containerColor = meterContainerColor,
                            contentColor = meterColor,
                        )
                        Spacer(Modifier.width(4.dp))
                        ExpandableChevron(
                            expanded = capacityExpanded,
                            contentDescription = if (capacityExpanded) "收起容量" else "展开容量",
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape)
                            .background(semantic.nestedWell),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(animatedFill.coerceAtLeast(if (activeCount > 0) 0.02f else 0f))
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .background(meterColor),
                        )
                    }
                }

                ExpandableBody(visible = capacityExpanded, showDivider = true) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "共享池上限 $bytesMax B（剩 $remainingBytes B），支持不定长包名，最多 ${PoolBudget.MAX_WHITELIST_ENTRIES} 款。",
                            color = scheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.footnote1.tabular(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .tactileClickable(enabled = !locked) {
                                        tactile?.tabSwitch()
                                        onShowAddDialogChange(true)
                                    }
                                    .squircleSurface(color = scheme.tertiaryContainer, cornerRadius = 12.dp)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_plus),
                                    contentDescription = null,
                                    tint = scheme.onTertiaryContainer,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "手动加包名",
                                    color = scheme.onTertiaryContainer,
                                    style = MiuixTheme.textStyles.footnote1.copy(
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    maxLines = 1,
                                )
                            }

                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .tactileClickable(enabled = !locked) {
                                        tactile?.modeSwitch()
                                        onRestoreDefaults()
                                    }
                                    .squircleSurface(color = semantic.nestedWell, cornerRadius = 12.dp)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_list_restart),
                                    contentDescription = null,
                                    tint = semantic.success,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "恢复官方 6 款",
                                    color = scheme.onSurface,
                                    style = MiuixTheme.textStyles.footnote1.copy(
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 5 Filter Chips (全部 / 已选 / 影音 / 游戏 / 系统) — search bar lives pinned in TopAppBar.bottomContent!
        item(key = "filter_chips") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppFilterChip.entries.forEach { chip ->
                    val isSelected = selectedFilter == chip
                    val chipBg by animateColorAsState(
                        targetValue = if (isSelected) scheme.tertiaryContainer else semantic.cardSurface,
                        animationSpec = AcousticMotion.fastEffects(),
                        label = "chip_bg_${chip.name}",
                    )
                    val chipFg by animateColorAsState(
                        targetValue = if (isSelected) scheme.onTertiaryContainer else scheme.onSurfaceVariantSummary,
                        animationSpec = AcousticMotion.fastEffects(),
                        label = "chip_fg_${chip.name}",
                    )
                    val chipBorder by animateColorAsState(
                        targetValue = if (isSelected) scheme.primary.copy(alpha = 0.28f) else semantic.cardHairline,
                        animationSpec = AcousticMotion.fastEffects(),
                        label = "chip_border_${chip.name}",
                    )
                    val countSuffix = if (chip == AppFilterChip.ENABLED) " ($activeCount)" else ""
                    Box(
                        modifier = Modifier
                            .tactileClickable(role = Role.Tab, pressedScale = 0.94f) {
                                tactile?.tabSwitch()
                                selectedFilter = chip
                            }
                            .clip(CircleShape)
                            .background(chipBg)
                            .then(
                                if (chipBorder.alpha > 0.001f) {
                                    Modifier.border(width = 0.5.dp, color = chipBorder, shape = CircleShape)
                                } else {
                                    Modifier
                                },
                            )
                            .padding(horizontal = 13.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = chip.label + countSuffix,
                            color = chipFg,
                            style = MiuixTheme.textStyles.footnote1.tabular().copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                        )
                    }
                }
            }
        }

        // Smart Recommended Media & Game Strip
        if (showRecommendedStrip) {
            item(key = "recommended_strip") {
                Column(modifier = Modifier.padding(bottom = 8.dp)) {
                    AcousticSectionTitle(
                        text = "猜你想加 · ${recommendedApps.size} 款",
                        onClick = {
                            tactile?.tabSwitch()
                            recExpanded = !recExpanded
                        },
                        trailing = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = if (recExpanded) "收起" else "展开",
                                    color = if (semantic.customBgActive) scheme.onSurface.copy(alpha = 0.85f) else scheme.onSurfaceVariantActions,
                                    style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
                                )
                                ExpandableChevron(
                                    expanded = recExpanded,
                                    tint = if (semantic.customBgActive) scheme.onSurface.copy(alpha = 0.78f) else scheme.onSurfaceVariantActions,
                                    contentDescription = if (recExpanded) "收起推荐" else "展开推荐",
                                )
                            }
                        },
                    )

                    ExpandableBody(visible = recExpanded, showDivider = false) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(recommendedApps, key = { "rec_${it.packageName}" }) { app ->
                                AcousticPressableCard(
                                    cornerRadius = 16.dp,
                                    colors = acousticCardColors(),
                                    showIndication = !locked,
                                    fillMaxWidth = false,
                                    onClick = if (!locked) {
                                        {
                                            val candidate = whitelist.filterNot { it.packageName == app.packageName } +
                                                WhitelistEntry(app.packageName, true)
                                            if (!PoolBudget.canFit(candidate, bytesMax)) {
                                                tactile?.reject(view)
                                            } else {
                                                tactile?.appToggle(true)
                                            }
                                            onTogglePackage(app.packageName, true)
                                        }
                                    } else {
                                        null
                                    },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        AppIconBadge(
                                            packageName = app.packageName,
                                            size = 34.dp,
                                            cornerRadius = 9.dp,
                                        )
                                        Column {
                                            Text(
                                                text = app.label,
                                                color = scheme.onSurface,
                                                style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = if (app.isGame && !app.isMedia) "+ 游戏" else "+ 加入",
                                                color = scheme.primary,
                                                style = MiuixTheme.textStyles.footnote1.copy(
                                                    fontSize = 11.5.sp,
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
            }
        }

        item(key = "list_header") {
            AcousticSectionTitle(text = "应用 · ${mergedRows.size} 款")
        }

        if (mergedRows.isEmpty()) {
            item(key = "empty_state") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .acousticCardRim(20.dp),
                    cornerRadius = 20.dp,
                    colors = acousticCardColors(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Basic.Search,
                            contentDescription = null,
                            tint = scheme.onSurfaceVariantActions,
                            modifier = Modifier.size(26.dp),
                        )
                        Text(
                            text = "啥也没搜到",
                            color = scheme.onSurface,
                            style = MiuixTheme.textStyles.headline1,
                        )
                        Text(
                            text = "换个词或标签，或者右上角 + 手动填包名",
                            color = scheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.footnote1,
                        )
                    }
                }
            }
        } else {
            val totalCount = mergedRows.size
            itemsIndexed(
                items = mergedRows,
                key = { _, row -> row.packageName },
                contentType = { _, _ -> "app_row" },
            ) { index, row ->
                val isFirst = index == 0
                val isLast = index == totalCount - 1
                val isPending = row.packageName in uiState.sync.pendingPackages
                val isRecentlyVerified = row.packageName in uiState.recentlyVerifiedPackages && !isPending
                val isExpanded = expandedPkg == row.packageName

                val topCorner = if (isFirst) 20.dp else 0.dp
                val bottomCorner = if (isLast) 20.dp else 0.dp

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .clip(
                            RoundedCornerShape(
                                topStart = topCorner,
                                topEnd = topCorner,
                                bottomStart = bottomCorner,
                                bottomEnd = bottomCorner,
                            ),
                        )
                        .background(semantic.cardSurface),
                ) {
                    if (!isFirst) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 68.dp, end = 16.dp),
                            thickness = 0.75.dp,
                            color = scheme.dividerLine,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) {
                                tactile?.tabSwitch()
                                expandedPkg = if (isExpanded) null else row.packageName
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AppIconBadge(
                            packageName = row.packageName,
                            size = 40.dp,
                            cornerRadius = 11.dp,
                        )

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = row.label,
                                    color = if (row.isInstalled) scheme.onSurface else scheme.onSurfaceVariantSummary,
                                    style = MiuixTheme.textStyles.body2.copy(
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                val tag = when {
                                    isPending -> Triple("同步中", semantic.warningContainer, semantic.warning)
                                    isRecentlyVerified -> Triple("稳了", semantic.successContainer, semantic.success)
                                    !row.isInstalled -> Triple("未装", semantic.chipNeutralBg, scheme.onSurfaceVariantSummary)
                                    row.isOfficial -> Triple("官方", scheme.tertiaryContainer, scheme.onTertiaryContainer)
                                    row.isGame && !row.isMedia -> Triple("游戏", scheme.tertiaryContainer, scheme.onTertiaryContainer)
                                    row.isSystem -> Triple("系统", semantic.chipNeutralBg, scheme.onSurfaceVariantSummary)
                                    else -> null
                                }
                                if (tag != null) {
                                    SoftTonalBadge(
                                        text = tag.first,
                                        containerColor = tag.second,
                                        contentColor = tag.third,
                                    )
                                }
                            }
                            Text(
                                text = "${row.packageName} · ${row.byteCost} B",
                                color = scheme.onSurfaceVariantSummary,
                                style = MiuixTheme.textStyles.footnote1.monoTabular().copy(fontSize = 11.sp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Switch(
                            checked = row.isEnabled,
                            enabled = !locked,
                            onCheckedChange = { checked ->
                                if (checked) {
                                    val candidate = whitelist.filterNot { it.packageName == row.packageName } +
                                        WhitelistEntry(row.packageName, true)
                                    if (!PoolBudget.canFit(candidate, bytesMax)) {
                                        tactile?.reject(view)
                                    } else {
                                        tactile?.appToggle(true)
                                    }
                                } else {
                                    tactile?.appToggle(false)
                                }
                                onTogglePackage(row.packageName, checked)
                            },
                        )
                    }

                    ExpandableBody(visible = isExpanded, showDivider = true) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .tactileClickable {
                                        tactile?.tabSwitch()
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cm?.setPrimaryClip(ClipData.newPlainText("Package", row.packageName))
                                        Toast.makeText(context, "已复制 ${row.packageName}", Toast.LENGTH_SHORT).show()
                                    }
                                    .squircleSurface(color = semantic.nestedWell, cornerRadius = 10.dp)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_copy),
                                    contentDescription = null,
                                    tint = scheme.onSurfaceVariantSummary,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = "复制包名",
                                    color = scheme.onSurface,
                                    style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
                                )
                            }

                            if (row.inWhitelist && !locked) {
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .tactileClickable {
                                            tactile?.appToggle(false)
                                            expandedPkg = null
                                            onRemovePackage(row.packageName)
                                        }
                                        .squircleSurface(color = semantic.errorContainer, cornerRadius = 10.dp)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_trash_2),
                                        contentDescription = null,
                                        tint = semantic.error,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = "移出名单",
                                        color = semantic.error,
                                        style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        }

        // Left/Right Edge-Dockable Draggable Fast-Scroller Pill (260+ apps!)
        EdgeDockFastScroller(
            listState = listState,
            scrollBehavior = scrollBehavior,
            topAppBarState = scrollBehavior.state,
            contentPadding = contentPadding,
            dockedRight = fastScrollerDockedRight,
            onDockedSideChange = onFastScrollerSideChange,
            bubbleLabelForListIndex = { listIdx ->
                if (mergedRows.isEmpty() || listIdx < headerItemsBeforeRows) {
                    "置顶" to "1 / ${mergedRows.size.coerceAtLeast(1)}"
                } else {
                    val appIdx = (listIdx - headerItemsBeforeRows).coerceIn(0, mergedRows.lastIndex)
                    val row = mergedRows[appIdx]
                    val glyph = if (row.isEnabled && selectedFilter != AppFilterChip.ENABLED) {
                        "已选"
                    } else {
                        FastScrollerMath.sectionBadgeForLabel(row.label)
                    }
                    glyph to "${appIdx + 1} / ${mergedRows.size}"
                }
            },
        )
    }

    // Manual Package Entry Dialog: native Miuix predictive back when ON, LIFO NonPredictiveBackGuard when OFF
    val textFieldState = rememberTextFieldState()
    var addError by remember { mutableStateOf<String?>(null) }

    OverlayDialog(
        show = showAddDialog,
        title = "手动加包名",
        summary = "适合未装或没图标的播放器与游戏组件",
        onDismissRequest = {
            onShowAddDialogChange(false)
        },
        onDismissFinished = {
            addError = null
        },
    ) {
        NonPredictiveBackGuard(
            enabled = PredictiveBackPolicy.shouldGuardWithoutPreview(
                canPop = showAddDialog,
                predictiveEnabled = predictiveBackEnabled,
                reduceMotion = reduceMotion,
            ),
            onBack = {
                onShowAddDialogChange(false)
            },
        )
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextField(
                state = textFieldState,
                label = "如 com.spotify.music",
                modifier = Modifier.fillMaxWidth(),
            )
            addError?.let { errText ->
                Text(
                    text = errText,
                    color = semantic.error,
                    style = MiuixTheme.textStyles.footnote1,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    text = "取消",
                    onClick = {
                        tactile?.tabSwitch()
                        onShowAddDialogChange(false)
                    },
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        val err = onAddPackage(textFieldState.text.toString())
                        if (err != null) {
                            tactile?.reject(view)
                            addError = err
                        } else {
                            tactile?.appToggle(true)
                            addError = null
                            textFieldState.edit { replace(0, length, "") }
                            onShowAddDialogChange(false)
                        }
                    },
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("加入", color = scheme.onPrimary)
                }
            }
        }
    }
}
