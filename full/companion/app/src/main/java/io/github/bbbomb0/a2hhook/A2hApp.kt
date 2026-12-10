// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook

import android.app.Activity
import android.view.WindowInsetsController
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.bbbomb0.a2hhook.data.A2hUiState
import io.github.bbbomb0.a2hhook.data.AppearancePreferences
import io.github.bbbomb0.a2hhook.data.CustomBackgroundManager
import io.github.bbbomb0.a2hhook.data.GlassIntensity
import io.github.bbbomb0.a2hhook.data.InstalledAppInfo
import io.github.bbbomb0.a2hhook.data.LocalAppCatalogEpoch
import io.github.bbbomb0.a2hhook.data.MainTab
import io.github.bbbomb0.a2hhook.data.RepositoryFeedbackEvent
import io.github.bbbomb0.a2hhook.data.TabNavigationMath
import io.github.bbbomb0.a2hhook.ui.components.CustomBgCropperOverlay
import io.github.bbbomb0.a2hhook.ui.components.LiveSyncPill
import io.github.bbbomb0.a2hhook.ui.components.PredictiveBackContainer
import io.github.bbbomb0.a2hhook.ui.components.tactileClickable
import io.github.bbbomb0.a2hhook.ui.glass.BlurredTopBar
import io.github.bbbomb0.a2hhook.ui.glass.FloatingBottomBar
import io.github.bbbomb0.a2hhook.ui.glass.FloatingBottomBarItem
import io.github.bbbomb0.a2hhook.ui.glass.LocalGlassIntensity
import io.github.bbbomb0.a2hhook.ui.glass.LocalReduceMotion
import io.github.bbbomb0.a2hhook.ui.glass.LocalShaderEpoch
import io.github.bbbomb0.a2hhook.ui.glass.rememberChromeBackdrop
import io.github.bbbomb0.a2hhook.ui.glass.rememberCombinedBackdrop
import io.github.bbbomb0.a2hhook.ui.haptics.LocalTactileEngine
import io.github.bbbomb0.a2hhook.ui.haptics.TactileEngine
import io.github.bbbomb0.a2hhook.ui.screens.AboutBottomSheet
import io.github.bbbomb0.a2hhook.ui.screens.AppsScreen
import io.github.bbbomb0.a2hhook.ui.screens.ConsoleScreen
import io.github.bbbomb0.a2hhook.ui.screens.DiagnosticsScreen
import io.github.bbbomb0.a2hhook.ui.screens.OpenSourceLicensePage
import io.github.bbbomb0.a2hhook.ui.screens.SettingsScreen
import io.github.bbbomb0.a2hhook.ui.theme.AcousticMotion
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import io.github.bbbomb0.a2hhook.ui.theme.HyperAcousticTheme
import io.github.bbbomb0.a2hhook.ui.theme.ImmediateNavTransition
import io.github.bbbomb0.a2hhook.ui.theme.OrdinaryNavTransition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.anim.folmeSpring
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.rememberTopAppBarState
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.Search
import top.yukonga.miuix.kmp.icon.basic.SearchCleanup
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.rememberNavBackStack
import top.yukonga.miuix.kmp.nav.transition.NavTransitions
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.absoluteValue

@Serializable
private sealed interface AppRoute : NavKey {
    @Serializable data object Main : AppRoute
    @Serializable data object Licenses : AppRoute
}

internal val LEGACY_FULL_SUFFIX_REGEX = Regex("-full$", RegexOption.IGNORE_CASE)

internal fun cleanDisplayVersion(raw: String): String =
    raw.trim().removePrefix("v").removePrefix("V")
        .replace(LEGACY_FULL_SUFFIX_REGEX, "")
        .ifBlank { "3.0.0" }

private fun MainTab.dockTitle(): String = when (this) {
    MainTab.HOME -> "首页"
    MainTab.APPS -> "应用"
    MainTab.DIAGNOSTICS -> "诊断"
    MainTab.SETTINGS -> "设置"
}

private fun MainTab.dockIcon(): Int = when (this) {
    MainTab.HOME -> R.drawable.ic_waves
    MainTab.APPS -> R.drawable.ic_layout_grid
    MainTab.DIAGNOSTICS -> R.drawable.ic_activity
    MainTab.SETTINGS -> R.drawable.ic_settings
}

/**
 * Zero-recomposition layout-phase dynamic top spacing (mirrors Miuix `IconPage`/`SuperSearchBar`)
 * so the pinned Apps search bar rides smoothly beneath the collapsing `TopAppBar` without clipping!
 */
private fun Modifier.deferredTopInset(inset: () -> Dp): Modifier = layout { measurable, constraints ->
    val insetPx = inset().roundToPx().coerceAtLeast(0)
    val placeable = measurable.measure(constraints.offset(vertical = -insetPx))
    layout(placeable.width, placeable.height + insetPx) {
        placeable.placeRelative(0, insetPx)
    }
}

@Composable
fun A2hCompanionApp(
    viewModel: A2hViewModel,
    onExportDiag: () -> Unit,
    onPickBackgroundImage: () -> Unit,
    onOpenLink: (String) -> Unit,
    onRequestAddTile: (serviceClassName: String, label: String, iconRes: Int) -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val activeCropRequest by viewModel.activeCropRequest.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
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

    // Load offline user-picked custom background bitmap if enabled (zero bundled default wallpaper!)
    val hasSavedCustomBgFile by produceState(
        initialValue = false,
        preferences.customBgEnabled,
        preferences.customBgRevision,
    ) {
        value = withContext(Dispatchers.IO) {
            CustomBackgroundManager.hasUserCustomFile(context)
        }
    }
    val customBgBitmap by produceState<ImageBitmap?>(
        initialValue = null,
        preferences.customBgEnabled,
        preferences.customBgRevision,
    ) {
        value = if (preferences.customBgEnabled) {
            CustomBackgroundManager.loadBackgroundBitmap(context)
        } else {
            null
        }
    }
    val hasActiveCustomBg = preferences.customBgEnabled && customBgBitmap != null

    // Cropper source bitmap loaded on demand when user picks a photo or taps「裁剪区域」
    var isSavingCrop by remember { mutableStateOf(false) }
    val cropSourceState by produceState<Pair<ImageBitmap?, Boolean>>(
        initialValue = null to false,
        activeCropRequest,
    ) {
        val req = activeCropRequest
        if (req == null) {
            value = null to false
            return@produceState
        }
        value = null to true
        val bmp = if (req.pendingUri != null) {
            CustomBackgroundManager.decodeUriForCropper(context, req.pendingUri).getOrNull()
        } else {
            CustomBackgroundManager.loadCropperSourceBitmap(context)
        }
        if (bmp == null) {
            Toast.makeText(context, "无法解码所选图片，请换一张常见格式图片", Toast.LENGTH_LONG).show()
            viewModel.dismissCustomBgCropper()
            value = null to false
        } else {
            value = bmp to false
        }
    }

    // MediaTek/Mali Vulkan RuntimeShader recovery epoch bumped on ON_START & ON_RESUME
    var shaderEpoch by remember { mutableIntStateOf(0) }
    var paletteEpoch by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    shaderEpoch++
                }
                Lifecycle.Event.ON_RESUME -> {
                    shaderEpoch++
                    paletteEpoch++
                    viewModel.refreshInstalledApps()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val stack = rememberNavBackStack<AppRoute>(AppRoute.Main)

    HyperAcousticTheme(
        preferences = preferences,
        paletteEpoch = paletteEpoch,
        customBgActive = hasActiveCustomBg,
    ) {
        val semantic = AcousticTheme.colors
        val lightSystemBars = !semantic.isDark && activeCropRequest == null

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
            LocalShaderEpoch provides shaderEpoch,
            LocalAppCatalogEpoch provides paletteEpoch,
            LocalTactileEngine provides tactileEngine,
            LocalHapticFeedback provides composeHaptics,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MiuixTheme.colorScheme.surface),
            ) {
                NavDisplay(
                    backStack = stack,
                    onBack = { if (stack.size > 1) stack.removeLastOrNull() },
                    transition = when {
                        preferences.reduceMotion -> ImmediateNavTransition
                        !preferences.predictiveBack -> OrdinaryNavTransition
                        else -> NavTransitions.MiuixDefault
                    },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    entry<AppRoute.Main> {
                        MainTabsShell(
                            uiState = uiState,
                            preferences = preferences,
                            paletteEpoch = paletteEpoch,
                            hasSavedCustomBgFile = hasSavedCustomBgFile,
                            customBgBitmap = customBgBitmap,
                            installedApps = installedApps,
                            viewModel = viewModel,
                            cropperActive = activeCropRequest != null,
                            onExportDiag = onExportDiag,
                            onPickBackgroundImage = onPickBackgroundImage,
                            onOpenLink = onOpenLink,
                            onRequestAddTile = onRequestAddTile,
                            onOpenLicenses = { stack.add(AppRoute.Licenses) },
                        )
                    }
                    entry<AppRoute.Licenses> {
                        OpenSourceLicensePage(
                            predictiveBackEnabled = preferences.predictiveBack,
                            onOpenLink = onOpenLink,
                            onBack = { stack.removeLastOrNull() },
                        )
                    }
                }

                val activeReq = activeCropRequest
                if (activeReq != null) {
                    CustomBgCropperOverlay(
                        bitmap = cropSourceState.first,
                        isLoading = cropSourceState.second,
                        isSaving = isSavingCrop,
                        predictiveBackEnabled = preferences.predictiveBack,
                        onCancel = {
                            if (!isSavingCrop) viewModel.dismissCustomBgCropper()
                        },
                        onConfirm = { cropRect, viewportW, viewportH ->
                            if (isSavingCrop) return@CustomBgCropperOverlay
                            isSavingCrop = true
                            scope.launch {
                                try {
                                    viewModel.applyCustomBgCrop(
                                        pendingUri = activeReq.pendingUri,
                                        cropRect = cropRect,
                                        viewportWidthPx = viewportW,
                                        viewportHeightPx = viewportH,
                                    ).onSuccess {
                                        Toast.makeText(context, "背景区域已应用", Toast.LENGTH_SHORT).show()
                                    }.onFailure { err ->
                                        Toast.makeText(
                                            context,
                                            err.message ?: "保存裁切背景失败",
                                            Toast.LENGTH_LONG,
                                        ).show()
                                    }
                                } finally {
                                    isSavingCrop = false
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun MainTabsShell(
    uiState: A2hUiState,
    preferences: AppearancePreferences,
    paletteEpoch: Int,
    hasSavedCustomBgFile: Boolean,
    customBgBitmap: ImageBitmap?,
    installedApps: List<InstalledAppInfo>,
    viewModel: A2hViewModel,
    cropperActive: Boolean,
    onExportDiag: () -> Unit,
    onPickBackgroundImage: () -> Unit,
    onOpenLink: (String) -> Unit,
    onRequestAddTile: (serviceClassName: String, label: String, iconRes: Int) -> Unit,
    onOpenLicenses: () -> Unit,
) {
    val tactile = LocalTactileEngine.current
    val semantic = AcousticTheme.colors
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    val hasCustomBg = preferences.customBgEnabled && customBgBitmap != null
    val backdrop = rememberChromeBackdrop(drawOpaqueSurface = !hasCustomBg)
    val bgBackdrop = rememberChromeBackdrop(drawOpaqueSurface = true)
    val plainBackdrop = rememberLayerBackdrop()

    var showAbout by rememberSaveable { mutableStateOf(false) }
    var showAppsAddDialog by rememberSaveable { mutableStateOf(false) }
    var appsSearchQuery by rememberSaveable { mutableStateOf("") }
    var appsSearchFocused by rememberSaveable { mutableStateOf(false) }

    // Stable enum-backed tab list: default 3 tabs (首页 / 应用 / 设置); toggling ON reveals 诊断!
    val showDiag = preferences.showDiagnostics
    val visibleTabs = remember(showDiag) { TabNavigationMath.visibleTabs(showDiag) }
    var activeTab by rememberSaveable { mutableStateOf(MainTab.HOME) }
    val pager = rememberPagerState(
        initialPage = visibleTabs.indexOf(activeTab).coerceAtLeast(0),
        pageCount = { visibleTabs.size },
    )

    // Independent persistent scroll & top-bar states per tab so 3 <-> 4 morph NEVER resets scroll!
    val homeListState: LazyListState = rememberLazyListState()
    val appsListState: LazyListState = rememberLazyListState()
    val diagListState: LazyListState = rememberLazyListState()
    val settingsListState: LazyListState = rememberLazyListState()

    val homeTopState = rememberTopAppBarState()
    val appsTopState = rememberTopAppBarState()
    val diagTopState = rememberTopAppBarState()
    val settingsTopState = rememberTopAppBarState()

    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val dockBottomMargin = if (bottomInset > 0.dp) 8.dp + bottomInset else 28.dp
    val bottomDockClearance = 64.dp + dockBottomMargin + 28.dp

    var requestedTab by remember { mutableStateOf<MainTab?>(null) }
    var navRequestId by remember { mutableLongStateOf(0L) }
    var lastShowDiag by remember { mutableStateOf(showDiag) }
    val pagerDragged by pager.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(pagerDragged) { if (pagerDragged) requestedTab = null }

    // Synchronize activeTab when user swipes HorizontalPager (but NOT during 3 <-> 4 toggle frame!)
    LaunchedEffect(pager.settledPage, visibleTabs) {
        if (lastShowDiag == showDiag && requestedTab == null) {
            visibleTabs.getOrNull(pager.settledPage)?.let { activeTab = it }
        }
    }

    // Keep user anchored on the exact same logical tab (e.g. SETTINGS stays on SETTINGS!)
    LaunchedEffect(showDiag) {
        if (lastShowDiag != showDiag) {
            val safeTab = TabNavigationMath.resolveTabAfterVisibilityChange(activeTab, showDiag)
            activeTab = safeTab
            requestedTab = null
            val targetIdx = visibleTabs.indexOf(safeTab).coerceIn(0, visibleTabs.lastIndex)
            if (pager.currentPage != targetIdx) {
                pager.scrollToPage(targetIdx)
            }
            lastShowDiag = showDiag
        }
    }

    val currentLogicalTab: MainTab = requestedTab
        ?: if (lastShowDiag != showDiag) {
            TabNavigationMath.resolveTabAfterVisibilityChange(activeTab, showDiag)
        } else {
            visibleTabs.getOrNull(pager.targetPage) ?: activeTab
        }
    val selectedPageIndex = visibleTabs.indexOf(currentLogicalTab).coerceIn(0, visibleTabs.lastIndex)

    val isConsoleVisible by remember(pager) {
        derivedStateOf {
            pager.currentPage == 0 ||
                pager.targetPage == 0 ||
                (pager.currentPage == 1 && pager.currentPageOffsetFraction < -0.001f)
        }
    }

    LaunchedEffect(currentLogicalTab, installedApps.size) {
        if (currentLogicalTab == MainTab.APPS && installedApps.size <= 15) {
            viewModel.refreshInstalledApps(force = true)
        }
        if (currentLogicalTab != MainTab.APPS && appsSearchFocused) {
            appsSearchFocused = false
            focus.clearFocus()
            keyboard?.hide()
        }
    }

    // When search query becomes non-blank, bring matching results straight under the pinned search bar
    var prevSearchBlank by remember { mutableStateOf(true) }
    LaunchedEffect(appsSearchQuery) {
        val nowBlank = appsSearchQuery.isBlank()
        if (prevSearchBlank && !nowBlank) {
            if (preferences.reduceMotion) appsListState.scrollToItem(0)
            else appsListState.animateScrollToItem(0)
        }
        prevSearchBlank = nowBlank
    }

    fun dismissAppsSearch(clearQuery: Boolean) {
        if (clearQuery) appsSearchQuery = ""
        appsSearchFocused = false
        focus.clearFocus()
        keyboard?.hide()
    }

    fun scrollTabToTop(tab: MainTab) {
        val listState = when (tab) {
            MainTab.HOME -> homeListState
            MainTab.APPS -> appsListState
            MainTab.DIAGNOSTICS -> diagListState
            MainTab.SETTINGS -> settingsListState
        }
        val topState = when (tab) {
            MainTab.HOME -> homeTopState
            MainTab.APPS -> appsTopState
            MainTab.DIAGNOSTICS -> diagTopState
            MainTab.SETTINGS -> settingsTopState
        }
        scope.launch {
            if (preferences.reduceMotion) {
                listState.scrollToItem(0)
                topState.heightOffset = 0f
                topState.contentOffset = 0f
            } else {
                launch { listState.animateScrollToItem(0) }
                launch {
                    topState.contentOffset = 0f
                    val startOffset = topState.heightOffset
                    if (startOffset != 0f) {
                        val anim = Animatable(startOffset)
                        anim.animateTo(0f, folmeSpring(damping = 0.86f, response = 0.30f)) {
                            topState.heightOffset = value
                        }
                    }
                }
            }
        }
    }

    val selectTab: (MainTab) -> Unit = { target ->
        val index = visibleTabs.indexOf(target)
        if (index in visibleTabs.indices) {
            appsSearchFocused = false
            focus.clearFocus()
            keyboard?.hide()
            tactile?.tabSwitch()
            activeTab = target
            requestedTab = target
            val req = ++navRequestId
            scope.launch {
                try {
                    if (preferences.reduceMotion) {
                        pager.scrollToPage(index)
                    } else {
                        pager.animateScrollToPage(index, animationSpec = AcousticMotion.defaultSpatial())
                    }
                } finally {
                    if (navRequestId == req) requestedTab = null
                }
            }
        }
    }

    val selectIndex: (Int) -> Unit = { idx ->
        visibleTabs.getOrNull(idx)?.let(selectTab)
    }

    // Smooth HyperOS spring animations for 3 <-> 4 bottom bar morph (NO animateContentSize clipping!)
    val diagReveal by animateFloatAsState(
        targetValue = if (showDiag) 1f else 0f,
        animationSpec = if (preferences.reduceMotion) snap() else folmeSpring(damping = 0.80f, response = 0.34f),
        label = "diag_tab_reveal",
    )
    val dockMaxWidth by animateDpAsState(
        targetValue = if (showDiag) 376.dp else 296.dp,
        animationSpec = if (preferences.reduceMotion) snap() else folmeSpring(damping = 0.80f, response = 0.34f),
        label = "dock_max_width",
    )
    val dockHorizontalPad by animateDpAsState(
        targetValue = if (showDiag) 20.dp else 32.dp,
        animationSpec = if (preferences.reduceMotion) snap() else folmeSpring(damping = 0.80f, response = 0.34f),
        label = "dock_horiz_pad",
    )

    val hasAppsSearchToClear = !cropperActive && !showAbout && !showAppsAddDialog &&
        currentLogicalTab == MainTab.APPS && (appsSearchFocused || appsSearchQuery.isNotEmpty())
    val canReturnToHomeTab = !cropperActive && !showAbout && !showAppsAddDialog &&
        !hasAppsSearchToClear && currentLogicalTab != MainTab.HOME

    // Root tab (HOME, no search, no modal) leaves ALL back handlers disabled so Android 16/17
    // native back-to-home predictive gesture passes straight through!
    PredictiveBackContainer(
        canPop = hasAppsSearchToClear || canReturnToHomeTab,
        predictiveEnabled = preferences.predictiveBack,
        reduceMotion = preferences.reduceMotion,
        onPop = {
            if (hasAppsSearchToClear) {
                dismissAppsSearch(clearQuery = true)
            } else if (canReturnToHomeTab) {
                selectTab(MainTab.HOME)
            }
        },
    ) { backMod ->
        // Upstream KernelSU / Miuix Z-order:
        // [Z=0] CustomBackground + HorizontalPager wrapped in Box.layerBackdrop(backdrop)
        // [Z=3] bottomBar slot hosting unclipped 2D-elastic FloatingBottomBar
        // [Z=6] MiuixPopupHost (AboutBottomSheet / OverlayDialog)
        Scaffold(
            modifier = backMod,
            containerColor = if (hasCustomBg) Color.Transparent else MiuixTheme.colorScheme.surface,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = dockHorizontalPad,
                            end = dockHorizontalPad,
                            top = 12.dp,
                            bottom = dockBottomMargin,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    FloatingBottomBar(
                        modifier = Modifier
                            .widthIn(max = dockMaxWidth)
                            .fillMaxWidth(),
                        selectedIndex = selectedPageIndex,
                        onSelected = selectIndex,
                        onTabDoubleTap = { idx ->
                            visibleTabs.getOrNull(idx)?.let(::scrollTabToTop)
                        },
                        backdrop = backdrop ?: plainBackdrop,
                        tabsCount = visibleTabs.size,
                        diagReveal = diagReveal,
                        isBlurEnabled = backdrop != null && !preferences.reduceMotion,
                        subtleGlass = preferences.glassIntensity == GlassIntensity.SUBTLE,
                        reduceMotion = preferences.reduceMotion,
                    ) { activate ->
                        FloatingBottomBarItem(
                            selected = currentLogicalTab == MainTab.HOME,
                            onClick = { activate(0) },
                        ) {
                            DockTabLabel(MainTab.HOME)
                        }
                        FloatingBottomBarItem(
                            selected = currentLogicalTab == MainTab.APPS,
                            onClick = { activate(1) },
                        ) {
                            DockTabLabel(MainTab.APPS)
                        }
                        if (diagReveal > 0.004f) {
                            FloatingBottomBarItem(
                                selected = currentLogicalTab == MainTab.DIAGNOSTICS,
                                onClick = { if (showDiag) activate(2) },
                                itemWeight = diagReveal,
                                revealProgress = diagReveal,
                            ) {
                                DockTabLabel(MainTab.DIAGNOSTICS)
                            }
                        }
                        val settingsIdx = if (showDiag) 3 else 2
                        FloatingBottomBarItem(
                            selected = currentLogicalTab == MainTab.SETTINGS,
                            onClick = { activate(settingsIdx) },
                        ) {
                            DockTabLabel(MainTab.SETTINGS)
                        }
                    }
                }
            },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier),
            ) {
                // Rendered INSIDE `layerBackdrop(backdrop)` in a dedicated leaf composable so BOTH
                // Liquid Glass bottom bar AND frosted top bar refract the cached wallpaper smoothly!
                if (hasCustomBg) {
                    CachedCustomBackgroundLayer(
                        bitmap = customBgBitmap,
                        blurDp = preferences.customBgBlurDp,
                        scrimAlpha = preferences.customBgScrimAlpha,
                        isDark = semantic.isDark,
                        bgLuminance = semantic.customBgLuminance,
                        surfaceColor = MiuixTheme.colorScheme.surface,
                        bgBackdrop = bgBackdrop,
                    )
                }

                HorizontalPager(
                    state = pager,
                    key = { idx -> visibleTabs.getOrNull(idx)?.name ?: idx.toString() },
                    beyondViewportPageCount = 1,
                    modifier = Modifier
                        .fillMaxSize()
                        .imePadding(),
                ) { page ->
                    val tab = visibleTabs.getOrNull(page) ?: MainTab.HOME
                    val pageBackdrop = rememberChromeBackdrop(drawOpaqueSurface = !hasCustomBg)
                    val topBarBackdrop = if (hasCustomBg && bgBackdrop != null && pageBackdrop != null) {
                        rememberCombinedBackdrop(bgBackdrop, pageBackdrop)
                    } else {
                        pageBackdrop
                    }
                    val topBarState = when (tab) {
                        MainTab.HOME -> homeTopState
                        MainTab.APPS -> appsTopState
                        MainTab.DIAGNOSTICS -> diagTopState
                        MainTab.SETTINGS -> settingsTopState
                    }
                    val scrollBehavior = MiuixScrollBehavior(state = topBarState)
                    val barColor = if (topBarBackdrop != null || hasCustomBg) {
                        Color.Transparent
                    } else {
                        MiuixTheme.colorScheme.surface
                    }

                    val topTitle = when (tab) {
                        MainTab.HOME -> "A2HHook"
                        MainTab.APPS -> "应用"
                        MainTab.DIAGNOSTICS -> "诊断"
                        MainTab.SETTINGS -> "设置"
                    }

                    val pageTransitionMod = if (preferences.reduceMotion) {
                        Modifier
                    } else {
                        Modifier.graphicsLayer {
                            val offset = ((pager.currentPage - page) + pager.currentPageOffsetFraction)
                                .absoluteValue
                                .coerceIn(0f, 1f)
                            if (offset > 0.001f) {
                                val s = lerp(1f, 0.976f, offset)
                                scaleX = s
                                scaleY = s
                                alpha = lerp(1f, 0.86f, offset)
                            }
                        }
                    }

                    Scaffold(
                        modifier = pageTransitionMod,
                        containerColor = if (hasCustomBg) Color.Transparent else MiuixTheme.colorScheme.surface,
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        topBar = {
                            BlurredTopBar(
                                backdrop = topBarBackdrop,
                                scrollBehavior = scrollBehavior,
                            ) {
                                TopAppBar(
                                    title = topTitle,
                                    largeTitle = topTitle,
                                    subtitle = "",
                                    color = barColor,
                                    scrollBehavior = scrollBehavior,
                                    navigationIconPadding = 12.dp,
                                    navigationIcon = {
                                        LiveSyncPill(
                                            uiState = uiState,
                                            isActivePage = tab == currentLogicalTab,
                                        )
                                    },
                                    actions = {
                                        if (tab == MainTab.APPS && !uiState.isPreRebootLocked) {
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
                                                showAbout = true
                                            },
                                            modifier = Modifier.size(38.dp),
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_info),
                                                contentDescription = "关于 A2HHook",
                                                tint = MiuixTheme.colorScheme.onSurface,
                                                modifier = Modifier.size(19.dp),
                                            )
                                        }
                                    },
                                    bottomContent = {
                                        if (tab == MainTab.APPS) {
                                            AppsPinnedSearchBar(
                                                query = appsSearchQuery,
                                                focused = appsSearchFocused,
                                                hasCustomBg = hasCustomBg,
                                                customBgCardAlpha = preferences.customBgCardAlpha,
                                                scrollBehavior = scrollBehavior,
                                                onQueryChange = { appsSearchQuery = it },
                                                onFocusedChange = { appsSearchFocused = it },
                                                onSearchSubmit = { dismissAppsSearch(clearQuery = false) },
                                                onCancel = { dismissAppsSearch(clearQuery = true) },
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
                            when (tab) {
                                MainTab.HOME -> ConsoleScreen(
                                    uiState = uiState,
                                    installedApps = installedApps,
                                    effectiveRippleFps = preferences.effectiveRippleFps,
                                    isActivePage = isConsoleVisible,
                                    playbackCardExpanded = preferences.playbackCardExpanded,
                                    onTogglePlaybackCard = { expanded ->
                                        viewModel.updatePreferences { it.copy(playbackCardExpanded = expanded) }
                                    },
                                    listState = homeListState,
                                    contentPadding = contentPadding,
                                    scrollBehavior = scrollBehavior,
                                    onSelectMode = viewModel.repository::setMode,
                                    onToggleRoute = viewModel.repository::setRouteEnabled,
                                    onNavigateToApps = { selectTab(MainTab.APPS) },
                                    onNavigateToSettings = { selectTab(MainTab.SETTINGS) },
                                    onReconnect = viewModel.repository::reconnectNow,
                                    onReprobe = viewModel.repository::reprobe,
                                    onDismissBanner = viewModel.repository::dismissBanner,
                                )
                                MainTab.APPS -> AppsScreen(
                                    uiState = uiState,
                                    installedApps = installedApps,
                                    searchQuery = appsSearchQuery,
                                    showAddDialog = showAppsAddDialog,
                                    onShowAddDialogChange = { showAppsAddDialog = it },
                                    predictiveBackEnabled = preferences.predictiveBack,
                                    fastScrollerDockedRight = preferences.appsFastScrollerDockedRight,
                                    onFastScrollerSideChange = { dockedRight ->
                                        val side = if (dockedRight) {
                                            AppearancePreferences.FAST_SCROLLER_RIGHT
                                        } else {
                                            AppearancePreferences.FAST_SCROLLER_LEFT
                                        }
                                        viewModel.updatePreferences { it.copy(appsFastScrollerSide = side) }
                                    },
                                    listState = appsListState,
                                    contentPadding = contentPadding,
                                    scrollBehavior = scrollBehavior,
                                    onSelectMode = viewModel.repository::setMode,
                                    onTogglePackage = viewModel.repository::togglePackage,
                                    onAddPackage = viewModel.repository::addPackage,
                                    onRemovePackage = viewModel.repository::removePackage,
                                    onRestoreDefaults = viewModel.repository::restoreOfficialDefaults,
                                    onDismissBanner = viewModel.repository::dismissBanner,
                                )
                                MainTab.DIAGNOSTICS -> DiagnosticsScreen(
                                    uiState = uiState,
                                    predictiveBackEnabled = preferences.predictiveBack,
                                    listState = diagListState,
                                    contentPadding = contentPadding,
                                    scrollBehavior = scrollBehavior,
                                    onRunDspTest = { viewModel.repository.runDspTest() },
                                    onReprobe = viewModel.repository::reprobe,
                                    onRollback = viewModel.repository::rollback,
                                    onSetLogging = viewModel.repository::setLoggingEnabled,
                                    onExportDiag = onExportDiag,
                                    onRefreshLogs = { viewModel.repository.refreshLogs(160) },
                                    onDismissBanner = viewModel.repository::dismissBanner,
                                )
                                MainTab.SETTINGS -> SettingsScreen(
                                    uiState = uiState,
                                    preferences = preferences,
                                    paletteEpoch = paletteEpoch,
                                    hasSavedCustomBg = hasSavedCustomBgFile,
                                    customBgBitmap = customBgBitmap,
                                    listState = settingsListState,
                                    contentPadding = contentPadding,
                                    scrollBehavior = scrollBehavior,
                                    onUpdateRoutes = viewModel.repository::updateRoutes,
                                    onUpdateDsp = viewModel.repository::updateDsp,
                                    onApplyTapSync = viewModel.repository::applyBluetoothTapSyncOffset,
                                    onPreviewPreferences = viewModel::previewPreferences,
                                    onUpdatePreferences = viewModel::updatePreferences,
                                    onSetCustomBgEnabled = viewModel::setCustomBackgroundEnabled,
                                    onToggleCustomBgAccent = viewModel::toggleCustomBgAccentExtraction,
                                    onPickBackgroundImage = onPickBackgroundImage,
                                    onOpenBgCropper = { viewModel.openCustomBgCropper(pendingUri = null) },
                                    onClearBackgroundImage = viewModel::clearCustomBackground,
                                    onRequestAddTile = onRequestAddTile,
                                    onOpenAbout = { showAbout = true },
                                    onOpenLicenses = onOpenLicenses,
                                    onDismissBanner = viewModel.repository::dismissBanner,
                                )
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
}

/**
 * KernelSU-style pinned translucent Search Bar inside `TopAppBar.bottomContent` for `MainTab.APPS`.
 * - Rides smoothly upward with `MiuixScrollBehavior` via layout-phase `deferredTopInset` (0 recompositions!).
 * - Matches `cardAlpha` translucency + crisp hairline rim when custom wallpaper is active.
 * - Animated trailing「取消」button clears query + focus smoothly without Miuix auto-clear glitches.
 */
@Composable
private fun AppsPinnedSearchBar(
    query: String,
    focused: Boolean,
    hasCustomBg: Boolean,
    customBgCardAlpha: Float,
    scrollBehavior: ScrollBehavior,
    onQueryChange: (String) -> Unit,
    onFocusedChange: (Boolean) -> Unit,
    onSearchSubmit: () -> Unit,
    onCancel: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val semantic = AcousticTheme.colors
    val tactile = LocalTactileEngine.current
    val reduceMotion = LocalReduceMotion.current

    val dynamicTopGap: () -> Dp = remember(scrollBehavior) {
        { 8.dp * (1f - scrollBehavior.state.collapsedFraction.coerceIn(0f, 1f)) }
    }
    val pillFill = if (hasCustomBg) {
        val alpha = if (focused) (customBgCardAlpha + 0.08f).coerceAtMost(0.94f) else customBgCardAlpha
        scheme.surfaceContainer.copy(alpha = alpha)
    } else {
        scheme.surfaceContainerHigh
    }
    val targetRimColor = when {
        focused -> scheme.primary.copy(alpha = 0.58f)
        hasCustomBg -> semantic.cardHairline
        semantic.isDark -> Color.White.copy(alpha = 0.09f)
        else -> Color.Black.copy(alpha = 0.055f)
    }
    val rimColor by animateColorAsState(
        targetValue = targetRimColor,
        animationSpec = if (reduceMotion) snap() else AcousticMotion.fastEffects(),
        label = "search_bar_rim",
    )
    val showCancel = focused || query.isNotEmpty()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .deferredTopInset(dynamicTopGap)
            .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .clip(CircleShape)
                .background(pillFill)
                .then(
                    if (rimColor.alpha > 0.001f) {
                        Modifier.border(width = 0.5.dp, color = rimColor, shape = CircleShape)
                    } else {
                        Modifier
                    },
                ),
        ) {
            InputField(
                query = query,
                onQueryChange = onQueryChange,
                // Keep `expanded = focused || query.isNotEmpty()` so dismissing IME via Search
                // preserves the active filter query instead of Miuix InputField's auto-clear!
                expanded = focused || query.isNotEmpty(),
                onExpandedChange = { next ->
                    if (next) {
                        onFocusedChange(true)
                    } else if (query.isEmpty()) {
                        onFocusedChange(false)
                    }
                },
                onSearch = { onSearchSubmit() },
                label = "搜应用名或包名",
                color = Color.Transparent,
                leadingIcon = {
                    Icon(
                        imageVector = MiuixIcons.Basic.Search,
                        contentDescription = "搜索",
                        tint = scheme.onSurface.copy(alpha = if (semantic.isDark) 0.72f else 0.62f),
                        modifier = Modifier
                            .padding(start = 14.dp, end = 8.dp)
                            .size(18.dp),
                    )
                },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(
                            onClick = {
                                tactile?.tabSwitch()
                                onQueryChange("")
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = MiuixIcons.Basic.SearchCleanup,
                                contentDescription = "清除搜索",
                                tint = scheme.onSurface.copy(alpha = if (semantic.isDark) 0.72f else 0.62f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        AnimatedVisibility(
            visible = showCancel,
            enter = if (reduceMotion) {
                EnterTransition.None
            } else {
                expandHorizontally(folmeSpring(0.84f, 0.28f)) +
                    slideInHorizontally(folmeSpring(0.84f, 0.28f)) { it / 2 } +
                    fadeIn(tween(150))
            },
            exit = if (reduceMotion) {
                ExitTransition.None
            } else {
                shrinkHorizontally(folmeSpring(0.90f, 0.24f)) +
                    slideOutHorizontally(folmeSpring(0.90f, 0.24f)) { it / 2 } +
                    fadeOut(tween(110))
            },
        ) {
            Box(
                modifier = Modifier
                    .padding(start = 8.dp)
                    .tactileClickable(pressedScale = 0.93f) {
                        tactile?.tabSwitch()
                        onCancel()
                    }
                    .clip(CircleShape)
                    .then(
                        if (hasCustomBg) {
                            Modifier
                                .background(pillFill)
                                .border(width = 0.5.dp, color = semantic.cardHairline, shape = CircleShape)
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            ) {
                Text(
                    text = "取消",
                    color = scheme.primary,
                    style = MiuixTheme.textStyles.body2.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun CachedCustomBackgroundLayer(
    bitmap: ImageBitmap,
    blurDp: Int,
    scrimAlpha: Float,
    isDark: Boolean,
    bgLuminance: Float,
    surfaceColor: Color,
    bgBackdrop: LayerBackdrop?,
) {
    val scrimBase = if (isDark) Color.Black else surfaceColor
    val mismatch = if (isDark) {
        ((bgLuminance - 0.45f) / 0.40f).coerceIn(0f, 1f)
    } else {
        ((0.55f - bgLuminance) / 0.40f).coerceIn(0f, 1f)
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (bgBackdrop != null) Modifier.layerBackdrop(bgBackdrop) else Modifier),
    ) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (blurDp > 0) {
                        Modifier
                            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                            .blur(
                                radius = blurDp.dp,
                                edgeTreatment = BlurredEdgeTreatment.Rectangle,
                            )
                    } else {
                        Modifier
                    },
                ),
        )
        if (scrimAlpha > 0.001f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scrimBase.copy(alpha = scrimAlpha)),
            )
        }
        // Adaptive luminance-mismatch top & bottom edge vignette protects chrome contrast
        // while keeping the central wallpaper vibrant and crystal clear.
        if (mismatch > 0.01f) {
            val topEdgeAlpha = 0.18f * mismatch
            val bottomEdgeAlpha = 0.14f * mismatch
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(140.dp)
                    .background(
                        Brush.verticalGradient(
                            0.0f to scrimBase.copy(alpha = topEdgeAlpha),
                            1.0f to Color.Transparent,
                        ),
                    ),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(120.dp)
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            1.0f to scrimBase.copy(alpha = bottomEdgeAlpha),
                        ),
                    ),
            )
        }
    }
}

@Composable
private fun DockTabLabel(tab: MainTab) {
    Icon(
        painter = painterResource(tab.dockIcon()),
        contentDescription = null,
        modifier = Modifier.size(21.dp),
    )
    Text(
        text = tab.dockTitle(),
        fontSize = 11.sp,
        lineHeight = 14.sp,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
    )
}
