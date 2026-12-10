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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bbbomb0.a2hhook.R
import io.github.bbbomb0.a2hhook.data.A2hModes
import io.github.bbbomb0.a2hhook.data.A2hUiState
import io.github.bbbomb0.a2hhook.data.InstalledAppInfo
import io.github.bbbomb0.a2hhook.data.PoolBudget
import io.github.bbbomb0.a2hhook.data.WhitelistEntry
import io.github.bbbomb0.a2hhook.ui.components.AppIconBadge
import io.github.bbbomb0.a2hhook.ui.components.ExpandableBody
import io.github.bbbomb0.a2hhook.ui.components.ExpandableChevron
import io.github.bbbomb0.a2hhook.ui.components.SoftTonalBadge
import io.github.bbbomb0.a2hhook.ui.components.StatusNoticeBanner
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
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.Search
import top.yukonga.miuix.kmp.icon.basic.SearchCleanup
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import java.util.Locale

enum class AppFilterChip(val label: String) {
    ALL("全部"),
    ENABLED("已启用"),
    MEDIA("音乐与影音"),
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
    val isSystem: Boolean,
    val isOfficial: Boolean,
)

@Composable
fun AppsScreen(
    uiState: A2hUiState,
    installedApps: List<InstalledAppInfo>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    showAddDialog: Boolean,
    onShowAddDialogChange: (Boolean) -> Unit,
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
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    var selectedFilter by rememberSaveable { mutableStateOf(AppFilterChip.ALL) }
    var showSystemApps by rememberSaveable { mutableStateOf(false) } // HARD GUARDRAIL: default OFF
    var systemDrawerExpanded by rememberSaveable { mutableStateOf(false) }
    var capacityExpanded by rememberSaveable { mutableStateOf(false) }
    var recExpanded by rememberSaveable { mutableStateOf(true) }
    var expandedPkg by rememberSaveable { mutableStateOf<String?>(null) }
    var searchFocused by remember { mutableStateOf(false) }

    val whitelist = uiState.sync.effectiveWhitelist
    val whitelistMap = remember(whitelist) { whitelist.associateBy { it.packageName } }
    val enabledPackages = remember(whitelist) {
        whitelist.asSequence().filter { it.enabled }.map { it.packageName }.toSet()
    }
    val installedMap = remember(installedApps) { installedApps.associateBy { it.packageName } }

    // Recommended installed media apps not currently enabled (respects showSystemApps toggle, keeps official apps)
    val recommendedMedia = remember(installedApps, whitelistMap, showSystemApps) {
        installedApps.filter { app ->
            val enabled = whitelistMap[app.packageName]?.enabled == true
            val visibleSystem = showSystemApps || !app.isSystem || app.isOfficial
            !enabled && visibleSystem && (PoolBudget.recommendedMediaPackages.containsKey(app.packageName) || app.isMedia)
        }.sortedWith(
            compareByDescending<InstalledAppInfo> { PoolBudget.recommendedMediaPackages.containsKey(it.packageName) }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }
        ).take(14)
    }

    // Stage 1: Merge + sort ONLY when installedApps or whitelist change (never re-sorts on search typing!)
    val baseSortedRows = remember(installedApps, whitelist, installedMap) {
        val all = ArrayList<AppDisplayRow>(installedApps.size + whitelist.size)
        val seen = HashSet<String>(whitelist.size * 2)
        for (entry in whitelist) {
            seen.add(entry.packageName)
            val installed = installedMap[entry.packageName]
            val resolvedLabel = installed?.label
                ?: PoolBudget.officialNameMap[entry.packageName]
                ?: PoolBudget.recommendedMediaPackages[entry.packageName]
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
                .thenBy { it.isSystem }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }
        )
        all
    }

    // Stage 2: Zero-sort, zero-lowercase single linear pass on search/filter/system toggle
    val mergedRows = remember(baseSortedRows, selectedFilter, showSystemApps, searchQuery) {
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        baseSortedRows.filter { row ->
            val allowedBySystemToggle = showSystemApps || !row.isSystem || row.inWhitelist || row.isEnabled || row.isOfficial
            if (!allowedBySystemToggle) return@filter false
            val matchesFilter = when (selectedFilter) {
                AppFilterChip.ALL -> true
                AppFilterChip.ENABLED -> row.isEnabled
                AppFilterChip.MEDIA -> row.isMedia || row.isOfficial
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
        estimatedMoreApps > 0 -> "已选 $activeCount 款 · 还可添加约 $estimatedMoreApps 款"
        remainingBytes >= 10 -> "已选 $activeCount 款 · 共享池空间接近上限"
        else -> "已选 $activeCount 款 · 名单空间已满"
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
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        if (uiState.banner != null) {
            item(key = "apps_banner") {
                StatusNoticeBanner(
                    banner = uiState.banner,
                    onDismiss = onDismissBanner,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                )
            }
        }

        // Global Mode Clarity Pill (borderless soft tertiaryContainer)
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
                        text = "当前为全局模式，所有外放应用均会触发；以下名单已为你保留，切回白名单即刻生效。",
                        color = scheme.onSurface,
                        style = MiuixTheme.textStyles.footnote1,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "切回白名单",
                        color = scheme.onTertiaryContainer,
                        style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(role = Role.Button) {
                                tactile?.modeSwitch()
                                onSelectMode(A2hModes.WHITELIST)
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
            }
        }

        // Collapsible Card 1: 音乐触感名单与容量 (Header always visible; details collapsed by default)
        item(key = "pool_capacity") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                cornerRadius = 16.dp,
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
                            contentDescription = if (capacityExpanded) "收起容量详情" else "展开容量详情",
                        )
                    }

                    // Slim 6dp animated capsule capacity bar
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
                            text = "双缓冲共享池上限 $bytesMax B（含 1 B 结尾哨兵），当前剩余 $remainingBytes B，最多 ${PoolBudget.MAX_WHITELIST_ENTRIES} 款应用。",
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
                                    .squircleSurface(color = scheme.tertiaryContainer, cornerRadius = 12.dp)
                                    .clickable(role = Role.Button) {
                                        tactile?.tabSwitch()
                                        onShowAddDialogChange(true)
                                    }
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
                                    .squircleSurface(color = semantic.nestedWell, cornerRadius = 12.dp)
                                    .clickable(role = Role.Button) {
                                        tactile?.modeSwitch()
                                        onRestoreDefaults()
                                    }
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

        // Search Capsule + Crisp Borderless Filter Chips + Expandable System-Apps Drawer
        item(key = "search_and_filters") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                InputField(
                    query = searchQuery,
                    onQueryChange = onSearchQueryChange,
                    expanded = searchFocused,
                    onExpandedChange = { searchFocused = it },
                    onSearch = {
                        focus.clearFocus()
                        keyboard?.hide()
                        searchFocused = false
                    },
                    label = "搜索应用名称或包名",
                    leadingIcon = {
                        Icon(
                            imageVector = MiuixIcons.Basic.Search,
                            contentDescription = "搜索",
                            tint = scheme.onSurfaceVariantActions,
                            modifier = Modifier
                                .padding(start = 14.dp, end = 8.dp)
                                .size(19.dp),
                        )
                    },
                    trailingIcon = if (searchQuery.isNotEmpty()) {
                        {
                            IconButton(
                                onClick = {
                                    tactile?.tabSwitch()
                                    onSearchQueryChange("")
                                },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    imageVector = MiuixIcons.Basic.SearchCleanup,
                                    contentDescription = "清除搜索",
                                    tint = scheme.onSurfaceVariantActions,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppFilterChip.entries.forEach { chip ->
                        val isSelected = selectedFilter == chip
                        val chipBg by animateColorAsState(
                            targetValue = if (isSelected) scheme.tertiaryContainer else scheme.surfaceContainer,
                            animationSpec = AcousticMotion.fastEffects(),
                            label = "chip_bg_${chip.name}",
                        )
                        val chipFg by animateColorAsState(
                            targetValue = if (isSelected) scheme.onTertiaryContainer else scheme.onSurfaceVariantSummary,
                            animationSpec = AcousticMotion.fastEffects(),
                            label = "chip_fg_${chip.name}",
                        )
                        val countSuffix = if (chip == AppFilterChip.ENABLED) " ($activeCount)" else ""
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(chipBg)
                                .clickable(role = Role.Tab) {
                                    tactile?.tabSwitch()
                                    selectedFilter = chip
                                }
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

                    // Expandable System-Apps filter pill
                    val sysPillHighlighted = showSystemApps || systemDrawerExpanded
                    val sysPillBg by animateColorAsState(
                        targetValue = if (sysPillHighlighted) scheme.tertiaryContainer else scheme.surfaceContainer,
                        animationSpec = AcousticMotion.fastEffects(),
                        label = "sys_pill_bg",
                    )
                    val sysPillFg by animateColorAsState(
                        targetValue = if (sysPillHighlighted) scheme.onTertiaryContainer else scheme.onSurfaceVariantSummary,
                        animationSpec = AcousticMotion.fastEffects(),
                        label = "sys_pill_fg",
                    )
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(sysPillBg)
                            .clickable(role = Role.Button) {
                                tactile?.tabSwitch()
                                systemDrawerExpanded = !systemDrawerExpanded
                            }
                            .padding(start = 13.dp, end = 9.dp, top = 7.dp, bottom = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = if (showSystemApps) "系统应用 · 开" else "系统应用 · 关",
                            color = sysPillFg,
                            style = MiuixTheme.textStyles.footnote1.copy(
                                fontWeight = if (sysPillHighlighted) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                        )
                        ExpandableChevron(
                            expanded = systemDrawerExpanded,
                            tint = sysPillFg,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }

                // Smooth inline reveal for native SwitchPreference "显示系统应用" (DEFAULT OFF)
                ExpandableBody(visible = systemDrawerExpanded, showDivider = false) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                        cornerRadius = 16.dp,
                    ) {
                        SwitchPreference(
                            title = "显示系统应用",
                            summary = if (showSystemApps) {
                                "已展示全部系统应用（带「系统」标签）"
                            } else {
                                "默认隐藏系统应用，已自动保留小米音乐与已选项目"
                            },
                            checked = showSystemApps,
                            onCheckedChange = { checked ->
                                tactile?.appToggle(checked)
                                showSystemApps = checked
                            },
                        )
                    }
                }
            }
        }

        // Collapsible Section: 发现宝藏影音应用 (expanded by default when search blank; user can collapse & remember)
        if (recommendedMedia.isNotEmpty() && searchQuery.isBlank()) {
            item(key = "recommended_strip") {
                Column(modifier = Modifier.padding(bottom = 8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) {
                                tactile?.tabSwitch()
                                recExpanded = !recExpanded
                            }
                            .padding(start = 28.dp, end = 20.dp, top = 6.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "发现宝藏影音应用 · ${recommendedMedia.size} 款可加",
                            color = scheme.onBackgroundVariant,
                            style = MiuixTheme.textStyles.subtitle.tabular(),
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = if (recExpanded) "收起" else "展开",
                                color = scheme.onSurfaceVariantActions,
                                style = MiuixTheme.textStyles.footnote1,
                            )
                            ExpandableChevron(
                                expanded = recExpanded,
                                contentDescription = if (recExpanded) "收起推荐应用" else "展开推荐应用",
                            )
                        }
                    }

                    ExpandableBody(visible = recExpanded, showDivider = false) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(recommendedMedia, key = { "rec_${it.packageName}" }) { app ->
                                Card(
                                    cornerRadius = 16.dp,
                                    pressFeedbackType = PressFeedbackType.Sink,
                                    showIndication = true,
                                    onClick = {
                                        val candidate = whitelist.filterNot { it.packageName == app.packageName } +
                                            WhitelistEntry(app.packageName, true)
                                        if (!PoolBudget.canFit(candidate, bytesMax)) {
                                            tactile?.reject(view)
                                        } else {
                                            tactile?.appToggle(true)
                                        }
                                        onTogglePackage(app.packageName, true)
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
                                                text = "+ 加入",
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

        // Main App List SmallTitle
        item(key = "list_header") {
            SmallTitle(text = "应用列表 · ${mergedRows.size} 款")
        }

        if (mergedRows.isEmpty()) {
            item(key = "empty_state") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    cornerRadius = 16.dp,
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
                            text = "未找到匹配的应用",
                            color = scheme.onSurface,
                            style = MiuixTheme.textStyles.headline1,
                        )
                        Text(
                            text = if (!showSystemApps) {
                                "可换个关键词、展开上方「系统应用」开关，或点击右上角 + 手动加包名"
                            } else {
                                "可换个关键词，或点击右上角 + 手动加包名"
                            },
                            color = scheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.footnote1,
                        )
                    }
                }
            }
        } else {
            // 100% O(viewport) LazyColumn virtualization with seamless grouped borderless 16dp Card silhouette!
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

                GroupedLazyAppRow(
                    row = row,
                    isFirst = isFirst,
                    isLast = isLast,
                    isExpanded = isExpanded,
                    isPending = isPending,
                    isRecentlyVerified = isRecentlyVerified,
                    showSystemBadge = row.isSystem && (showSystemApps || !row.isOfficial),
                    onRowClick = {
                        tactile?.tabSwitch()
                        expandedPkg = if (isExpanded) null else row.packageName
                    },
                    onToggle = { checked ->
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
                    onCopyPackage = {
                        tactile?.tabSwitch()
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("Package Name", row.packageName))
                        Toast.makeText(context, "已复制 ${row.packageName}", Toast.LENGTH_SHORT).show()
                    },
                    onRemove = {
                        tactile?.appToggle(false)
                        if (expandedPkg == row.packageName) expandedPkg = null
                        onRemovePackage(row.packageName)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .animateItem(
                            fadeInSpec = AcousticMotion.fastEffects(),
                            placementSpec = AcousticMotion.defaultSpatial(),
                            fadeOutSpec = AcousticMotion.fastEffects(),
                        ),
                )
            }
        }
    }

    // Manual Package Name Input Dialog
    ManualAddPackageDialog(
        show = showAddDialog,
        bytesUsed = bytesUsed,
        bytesMax = bytesMax,
        enabledPackages = enabledPackages,
        onDismiss = {
            tactile?.tabSwitch()
            onShowAddDialogChange(false)
        },
        onConfirm = { pkg ->
            val err = onAddPackage(pkg)
            if (err == null) {
                tactile?.appToggle(true)
                onShowAddDialogChange(false)
            } else {
                tactile?.reject(view)
            }
            err
        },
    )
}

@Composable
private fun GroupedLazyAppRow(
    row: AppDisplayRow,
    isFirst: Boolean,
    isLast: Boolean,
    isExpanded: Boolean,
    isPending: Boolean,
    isRecentlyVerified: Boolean,
    showSystemBadge: Boolean,
    onRowClick: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onCopyPackage: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val topRadius: Dp = if (isFirst) 16.dp else 0.dp
    val bottomRadius: Dp = if (isLast) 16.dp else 0.dp

    Column(
        modifier = modifier.squircleSurface(
            color = scheme.surfaceContainer,
            topStart = topRadius,
            topEnd = topRadius,
            bottomEnd = bottomRadius,
            bottomStart = bottomRadius,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onRowClick)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppIconBadge(packageName = row.packageName, size = 40.dp, cornerRadius = 10.dp)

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
                        color = scheme.onSurface,
                        style = MiuixTheme.textStyles.headline1.copy(
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    when {
                        isPending -> InlineRowTag("同步中", semantic.warningContainer, semantic.warning)
                        isRecentlyVerified -> InlineRowTag("✓ 已生效", semantic.successContainer, semantic.success)
                        row.isOfficial -> InlineRowTag("官方", scheme.tertiaryContainer, scheme.onTertiaryContainer)
                    }
                    if (showSystemBadge) {
                        InlineRowTag("系统", semantic.chipNeutralBg, scheme.onSurfaceVariantSummary)
                    } else if (!row.isInstalled) {
                        InlineRowTag("未安装", semantic.chipNeutralBg, scheme.onSurfaceVariantSummary)
                    }
                }

                Text(
                    text = row.packageName,
                    color = scheme.onSurfaceVariantSummary,
                    style = MiuixTheme.textStyles.footnote1.monoTabular().copy(fontSize = 11.5.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Native Miuix Switch toggles immediately without expanding details
            Switch(
                checked = row.isEnabled,
                onCheckedChange = onToggle,
            )
        }

        // Single-open inline detail strip (recessed nestedWell inside row)
        ExpandableBody(visible = isExpanded, showDivider = false) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                    .squircleSurface(color = semantic.nestedWell, cornerRadius = 12.dp)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "包名: ${row.packageName} · 池占用 ${row.byteCost} B · ${if (row.isInstalled) "已安装" else "未安装"}",
                    color = scheme.onSurfaceVariantSummary,
                    style = MiuixTheme.textStyles.footnote1.monoTabular().copy(fontSize = 11.5.sp),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(scheme.surfaceContainer)
                            .clickable(role = Role.Button, onClick = onCopyPackage)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_copy),
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "复制包名",
                            color = scheme.onSurface,
                            style = MiuixTheme.textStyles.footnote1.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                        )
                    }

                    if (!row.isOfficial && row.inWhitelist) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(semantic.errorContainer)
                                .clickable(role = Role.Button, onClick = onRemove)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_trash_2),
                                contentDescription = null,
                                tint = semantic.error,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = "移出名单",
                                color = semantic.error,
                                style = MiuixTheme.textStyles.footnote1.copy(
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                            )
                        }
                    }
                }
            }
        }

        if (!isLast) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 68.dp, end = 16.dp),
                thickness = 0.75.dp,
                color = scheme.dividerLine,
            )
        }
    }
}

@Composable
private fun InlineRowTag(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Text(
        text = text,
        color = contentColor,
        style = MiuixTheme.textStyles.footnote1.copy(
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
        ),
        maxLines = 1,
        softWrap = false,
        modifier = Modifier
            .squircleSurface(color = containerColor, cornerRadius = 6.dp)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun ManualAddPackageDialog(
    show: Boolean,
    bytesUsed: Int,
    bytesMax: Int,
    enabledPackages: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (String) -> String?,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val fieldState = rememberTextFieldState()
    var errorText by remember(show) { mutableStateOf<String?>(null) }

    OverlayDialog(
        show = show,
        title = "手动添加应用包名",
        summary = "适合没有桌面图标的播放器，或想提前加入名单的自用影音应用",
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val candidate = fieldState.text.toString().trim()
            val alreadyEnabled = candidate in enabledPackages
            val cost = if (candidate.isNotEmpty() && !alreadyEnabled) PoolBudget.entryBytes(candidate) else 0
            TextField(
                state = fieldState,
                label = "例如 com.spotify.music",
                useLabelAsPlaceholder = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = when {
                    candidate.isEmpty() -> "当前名单占用：$bytesUsed / $bytesMax B"
                    alreadyEnabled -> "该应用已在启用名单中（当前 $bytesUsed / $bytesMax B）"
                    else -> "加入后预计占用：${bytesUsed + cost} / $bytesMax B（本项 +$cost B）"
                },
                color = if (bytesUsed + cost + 1 > bytesMax) semantic.error else scheme.onSurfaceVariantSummary,
                style = MiuixTheme.textStyles.footnote1.tabular(),
            )
            if (errorText != null) {
                Text(
                    text = errorText!!,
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
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        errorText = onConfirm(fieldState.text.toString().trim())
                    },
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("加入名单", color = scheme.onPrimary)
                }
            }
        }
    }
}
