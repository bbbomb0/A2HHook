// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook

import android.app.Activity
import android.view.WindowInsetsController
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.bbbomb0.a2hhook.data.A2hModes
import io.github.bbbomb0.a2hhook.data.A2hUiState
import io.github.bbbomb0.a2hhook.data.AppearancePreferences
import io.github.bbbomb0.a2hhook.data.ConnectionStatus
import io.github.bbbomb0.a2hhook.data.GlassIntensity
import io.github.bbbomb0.a2hhook.data.InstalledAppInfo
import io.github.bbbomb0.a2hhook.data.LocalAppCatalogEpoch
import io.github.bbbomb0.a2hhook.data.RepositoryFeedbackEvent
import io.github.bbbomb0.a2hhook.data.SyncStates
import io.github.bbbomb0.a2hhook.ui.components.LiveSyncPill
import io.github.bbbomb0.a2hhook.ui.glass.BlurredTopBar
import io.github.bbbomb0.a2hhook.ui.glass.FloatingBottomBar
import io.github.bbbomb0.a2hhook.ui.glass.FloatingBottomBarItem
import io.github.bbbomb0.a2hhook.ui.glass.LocalGlassIntensity
import io.github.bbbomb0.a2hhook.ui.glass.LocalReduceMotion
import io.github.bbbomb0.a2hhook.ui.glass.rememberChromeBackdrop
import io.github.bbbomb0.a2hhook.ui.haptics.LocalTactileEngine
import io.github.bbbomb0.a2hhook.ui.haptics.TactileEngine
import io.github.bbbomb0.a2hhook.ui.screens.AboutBottomSheet
import io.github.bbbomb0.a2hhook.ui.screens.AppsScreen
import io.github.bbbomb0.a2hhook.ui.screens.ConsoleScreen
import io.github.bbbomb0.a2hhook.ui.screens.LabScreen
import io.github.bbbomb0.a2hhook.ui.screens.OpenSourceLicensePage
import io.github.bbbomb0.a2hhook.ui.screens.ThemeSettingsPage
import io.github.bbbomb0.a2hhook.ui.theme.AcousticMotion
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import io.github.bbbomb0.a2hhook.ui.theme.HyperAcousticTheme
import io.github.bbbomb0.a2hhook.ui.theme.ImmediateNavTransition
import io.github.bbbomb0.a2hhook.ui.theme.OrdinaryNavTransition
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.basic.FloatingNavigationBar
import top.yukonga.miuix.kmp.basic.FloatingNavigationBarItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.rememberNavBackStack
import top.yukonga.miuix.kmp.nav.transition.NavTransitions
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Serializable
private sealed interface AppRoute : NavKey {
    @Serializable data object Main : AppRoute
    @Serializable data object Theme : AppRoute
    @Serializable data object Licenses : AppRoute
}

private val tabTitles = listOf("控制台", "应用", "实验室")
private val tabIcons = listOf(R.drawable.ic_waves, R.drawable.ic_layout_grid, R.drawable.ic_activity)

@Composable
fun A2hCompanionApp(
    viewModel: A2hViewModel,
    onExportDiag: () -> Unit,
    onOpenLink: (String) -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val view = LocalView.current
    val tactileEngine = remember(context) {
        TactileEngine(context).apply { enabled = preferences.hapticsEnabled }
    }
    LaunchedEffect(preferences.hapticsEnabled) {
        tactileEngine.enabled = preferences.hapticsEnabled
    }
    LaunchedEffect(viewModel, tactileEngine, view) {
        viewModel.feedback.collect { event ->
            when (event) {
                RepositoryFeedbackEvent.VERIFIED_LOCK_IN -> tactileEngine.verifiedLockIn()
                RepositoryFeedbackEvent.CAPACITY_REJECT -> tactileEngine.reject(view)
                RepositoryFeedbackEvent.ERROR_REJECT -> tactileEngine.reject(view)
            }
        }
    }

    var paletteEpoch by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        paletteEpoch++
        // Re-query installed apps on ON_RESUME (handles HyperOS InstalledPermissionDialog grant)
        viewModel.refreshInstalledApps()
        onPauseOrDispose { }
    }

    val stack = rememberNavBackStack<AppRoute>(AppRoute.Main)
    val pager = rememberPagerState(pageCount = { tabTitles.size })

    HyperAcousticTheme(preferences = preferences, paletteEpoch = paletteEpoch) {
        val semantic = AcousticTheme.colors
        val lightSystemBars = !semantic.isDark

        LaunchedEffect(view, lightSystemBars) {
            val activity = view.context as? Activity
            val flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            activity?.window?.insetsController?.setSystemBarsAppearance(
                if (lightSystemBars) flags else 0,
                flags,
            )
        }

        val composeHaptics = remember(tactileEngine) { tactileEngine.asComposeHapticFeedback() }

        CompositionLocalProvider(
            LocalGlassIntensity provides preferences.glassIntensity,
            LocalReduceMotion provides preferences.reduceMotion,
            LocalAppCatalogEpoch provides paletteEpoch,
            LocalTactileEngine provides tactileEngine,
            LocalHapticFeedback provides composeHaptics,
        ) {
            NavDisplay(
                backStack = stack,
                onBack = { if (stack.size > 1) stack.removeLastOrNull() },
                transition = when {
                    preferences.reduceMotion -> ImmediateNavTransition
                    !preferences.predictiveBack -> OrdinaryNavTransition
                    else -> NavTransitions.MiuixDefault
                },
                modifier = Modifier
                    .fillMaxSize()
                    .background(MiuixTheme.colorScheme.surface),
            ) {
                entry<AppRoute.Main> {
                    MainTabsShell(
                        uiState = uiState,
                        preferences = preferences,
                        installedApps = installedApps,
                        pager = pager,
                        viewModel = viewModel,
                        onExportDiag = onExportDiag,
                        onOpenLink = onOpenLink,
                        onOpenTheme = { stack.add(AppRoute.Theme) },
                        onOpenLicenses = { stack.add(AppRoute.Licenses) },
                    )
                }
                entry<AppRoute.Theme> {
                    ThemeSettingsPage(
                        preferences = preferences,
                        onUpdate = viewModel::updatePreferences,
                        onBack = { stack.removeLastOrNull() },
                    )
                }
                entry<AppRoute.Licenses> {
                    OpenSourceLicensePage(onBack = { stack.removeLastOrNull() })
                }
            }
            BackHandler(enabled = !preferences.predictiveBack && stack.size > 1) {
                stack.removeLastOrNull()
            }
        }
    }
}

@Composable
private fun MainTabsShell(
    uiState: A2hUiState,
    preferences: AppearancePreferences,
    installedApps: List<InstalledAppInfo>,
    pager: PagerState,
    viewModel: A2hViewModel,
    onExportDiag: () -> Unit,
    onOpenLink: (String) -> Unit,
    onOpenTheme: () -> Unit,
    onOpenLicenses: () -> Unit,
) {
    val tactile = LocalTactileEngine.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val activity = LocalActivity.current

    val backdrop = rememberChromeBackdrop()
    val plainBackdrop = rememberLayerBackdrop()

    var showAbout by rememberSaveable { mutableStateOf(false) }
    var showAppsAddDialog by rememberSaveable { mutableStateOf(false) }
    var appsSearchQuery by rememberSaveable { mutableStateOf("") }

    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val dockBottomMargin = if (bottomInset > 0.dp) 10.dp + bottomInset else 24.dp
    val bottomDockClearance = 64.dp + dockBottomMargin + 24.dp

    var requestedPage by remember { mutableStateOf<Int?>(null) }
    var navRequestId by remember { mutableLongStateOf(0L) }
    val pagerDragged by pager.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(pagerDragged) { if (pagerDragged) requestedPage = null }
    val selectedPage = requestedPage ?: pager.targetPage
    val isConsoleVisible by remember(pager) {
        derivedStateOf {
            pager.currentPage == 0 ||
                pager.targetPage == 0 ||
                (pager.currentPage == 1 && pager.currentPageOffsetFraction < -0.001f)
        }
    }

    LaunchedEffect(selectedPage, installedApps.size) {
        if (selectedPage == 1 && installedApps.size <= 15) {
            viewModel.refreshInstalledApps(force = true)
        }
    }

    val selectTab: (Int) -> Unit = { index ->
        if (index in tabTitles.indices) {
            focus.clearFocus()
            keyboard?.hide()
            tactile?.tabSwitch()
            requestedPage = index
            val req = ++navRequestId
            scope.launch {
                try {
                    if (preferences.reduceMotion) {
                        pager.scrollToPage(index)
                    } else {
                        pager.animateScrollToPage(index, animationSpec = AcousticMotion.defaultSpatial())
                    }
                } finally {
                    if (navRequestId == req) requestedPage = null
                }
            }
        }
    }

    BackHandler(enabled = !showAbout && !showAppsAddDialog && selectedPage == 1 && appsSearchQuery.isNotEmpty()) {
        appsSearchQuery = ""
        focus.clearFocus()
        keyboard?.hide()
    }

    BackHandler(
        enabled = !showAbout && !showAppsAddDialog &&
            !(selectedPage == 1 && appsSearchQuery.isNotEmpty()) &&
            (!preferences.predictiveBack || selectedPage != 0),
    ) {
        if (selectedPage != 0) selectTab(0) else activity?.finish()
    }

    Scaffold(
        containerColor = MiuixTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            HorizontalPager(
                state = pager,
                key = { it },
                beyondViewportPageCount = 1,
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
                    .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier),
            ) { page ->
                val pageBackdrop = rememberChromeBackdrop()
                val blurActive = pageBackdrop != null
                val scrollBehavior = MiuixScrollBehavior()
                val barColor = if (blurActive) Color.Transparent else MiuixTheme.colorScheme.surface

                val topTitle = when (page) {
                    0 -> "A2HHook Lite"
                    1 -> "应用名单"
                    else -> "实验室"
                }
                val topSubtitle = buildTopBarSubtitle(page = page, uiState = uiState)

                Scaffold(
                    containerColor = MiuixTheme.colorScheme.surface,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    topBar = {
                        BlurredTopBar(
                            backdrop = pageBackdrop,
                            scrollBehavior = scrollBehavior,
                        ) {
                            TopAppBar(
                                title = topTitle,
                                largeTitle = topTitle,
                                subtitle = topSubtitle,
                                color = barColor,
                                scrollBehavior = scrollBehavior,
                                actions = {
                                    LiveSyncPill(
                                        uiState = uiState,
                                        isActivePage = page == selectedPage,
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    if (page == 1) {
                                        IconButton(
                                            onClick = {
                                                tactile?.tabSwitch()
                                                showAppsAddDialog = true
                                            },
                                            modifier = Modifier.size(38.dp),
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_plus),
                                                contentDescription = "手动添加包名",
                                                tint = MiuixTheme.colorScheme.onSurface,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            tactile?.tabSwitch()
                                            onOpenTheme()
                                        },
                                        modifier = Modifier.size(38.dp),
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_palette),
                                            contentDescription = "外观与触感",
                                            tint = MiuixTheme.colorScheme.onSurface,
                                            modifier = Modifier.size(19.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            tactile?.tabSwitch()
                                            showAbout = true
                                        },
                                        modifier = Modifier.size(38.dp),
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_info),
                                            contentDescription = "关于 A2HHook Lite",
                                            tint = MiuixTheme.colorScheme.onSurface,
                                            modifier = Modifier.size(19.dp),
                                        )
                                    }
                                },
                            )
                        }
                    },
                ) { innerPadding ->
                    val contentPadding = PaddingValues(
                        top = innerPadding.calculateTopPadding(),
                        bottom = bottomDockClearance,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (pageBackdrop != null) Modifier.layerBackdrop(pageBackdrop) else Modifier),
                    ) {
                        when (page) {
                            0 -> ConsoleScreen(
                                uiState = uiState,
                                isActivePage = isConsoleVisible,
                                contentPadding = contentPadding,
                                scrollBehavior = scrollBehavior,
                                onSelectMode = viewModel.repository::setMode,
                                onToggleRoute = viewModel.repository::setRouteEnabled,
                                onNavigateToApps = { selectTab(1) },
                                onReconnect = viewModel.repository::reconnectNow,
                                onReprobe = viewModel.repository::reprobe,
                                onDismissBanner = viewModel.repository::dismissBanner,
                            )
                            1 -> AppsScreen(
                                uiState = uiState,
                                installedApps = installedApps,
                                searchQuery = appsSearchQuery,
                                onSearchQueryChange = { appsSearchQuery = it },
                                showAddDialog = showAppsAddDialog,
                                onShowAddDialogChange = { showAppsAddDialog = it },
                                contentPadding = contentPadding,
                                scrollBehavior = scrollBehavior,
                                onSelectMode = viewModel.repository::setMode,
                                onTogglePackage = viewModel.repository::togglePackage,
                                onAddPackage = viewModel.repository::addPackage,
                                onRemovePackage = viewModel.repository::removePackage,
                                onRestoreDefaults = viewModel.repository::restoreOfficialDefaults,
                                onDismissBanner = viewModel.repository::dismissBanner,
                            )
                            else -> LabScreen(
                                uiState = uiState,
                                contentPadding = contentPadding,
                                scrollBehavior = scrollBehavior,
                                onReprobe = viewModel.repository::reprobe,
                                onRollback = viewModel.repository::rollback,
                                onSetLogging = viewModel.repository::setLoggingEnabled,
                                onExportDiag = onExportDiag,
                                onRefreshLogs = { viewModel.repository.refreshLogs(160) },
                                onOpenTheme = onOpenTheme,
                                onOpenAbout = { showAbout = true },
                                onDismissBanner = viewModel.repository::dismissBanner,
                            )
                        }
                    }
                }
            }

            // Floating 3-Tab Liquid Glass Dock
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 36.dp, end = 36.dp, bottom = dockBottomMargin)
                    .widthIn(max = 360.dp)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                if (preferences.reduceMotion) {
                    FloatingNavigationBar {
                        Row {
                            tabTitles.forEachIndexed { index, title ->
                                FloatingNavigationBarItem(
                                    selected = selectedPage == index,
                                    onClick = { selectTab(index) },
                                    icon = ImageVector.vectorResource(tabIcons[index]),
                                    label = title,
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 56.dp),
                                )
                            }
                        }
                    }
                } else {
                    FloatingBottomBar(
                        selectedIndex = selectedPage,
                        onSelected = selectTab,
                        backdrop = backdrop ?: plainBackdrop,
                        tabsCount = tabTitles.size,
                        isBlurEnabled = backdrop != null,
                        subtleGlass = preferences.glassIntensity == GlassIntensity.SUBTLE,
                    ) { activate ->
                        tabTitles.forEachIndexed { index, title ->
                            FloatingBottomBarItem(
                                selected = selectedPage == index,
                                onClick = { activate(index) },
                                modifier = Modifier.defaultMinSize(minWidth = 88.dp),
                            ) {
                                Icon(
                                    painter = painterResource(tabIcons[index]),
                                    contentDescription = null,
                                    modifier = Modifier.size(22.dp),
                                )
                                Text(
                                    text = title,
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Visible,
                                )
                            }
                        }
                    }
                }
            }
        }

        AboutBottomSheet(
            show = showAbout,
            preferences = preferences,
            onOpenLink = onOpenLink,
            onOpenLicenses = {
                showAbout = false
                onOpenLicenses()
            },
            onDismiss = { showAbout = false },
        )
    }
}

private fun buildTopBarSubtitle(page: Int, uiState: A2hUiState): String {
    val snap = uiState.snapshot
    return when (page) {
        0 -> {
            val rev = snap?.verifiedRevision?.takeIf { it > 0 } ?: snap?.desiredRevision ?: 0L
            val isLive = snap != null && (
                snap.playback.playing ||
                    snap.hardware.hapticsSource.equals("A2H", ignoreCase = true)
                )
            when {
                uiState.connection == ConnectionStatus.CONNECTING && snap == null -> "正在连接后台引擎…"
                uiState.connection != ConnectionStatus.CONNECTED && snap == null -> "引擎未连接"
                uiState.sync.isApplying -> "正在同步配置…"
                snap?.syncState == SyncStates.UNSUPPORTED -> "当前系统暂未适配"
                snap?.syncState == SyncStates.ERROR -> "同步状态异常"
                uiState.sync.effectiveMode == A2hModes.OFF || snap?.syncState == SyncStates.READY_IDLE ->
                    "触感已暂停 · 原厂控制中"
                isLive && rev > 0L -> "随声共振中 · #$rev"
                rev > 0L -> "已生效 #$rev · CS40L26 就绪"
                else -> "CS40L26 原厂直驱就绪"
            }
        }
        1 -> "已选 ${uiState.sync.effectiveActiveCount} 款 · ${uiState.sync.effectiveBytesUsed} / ${uiState.sync.effectiveBytesMax} B"
        else -> {
            val pid = snap?.hal?.pid ?: 0
            val ver = snap?.daemonVersion?.takeIf { it.isNotBlank() } ?: BuildConfig.VERSION_NAME
            if (pid > 0) {
                val tier = if (snap?.hal?.tier1OffsetsOk == true) "Tier-0/1 正常" else "Tier-0 正常"
                "HAL PID $pid · $tier"
            } else {
                "a2hd v$ver · 等待引擎遥测"
            }
        }
    }
}
