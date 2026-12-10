// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.screens

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bbbomb0.a2hhook.A2HBgTileService
import io.github.bbbomb0.a2hhook.A2HTileService
import io.github.bbbomb0.a2hhook.BuildConfig
import io.github.bbbomb0.a2hhook.R
import io.github.bbbomb0.a2hhook.cleanDisplayVersion
import io.github.bbbomb0.a2hhook.data.A2hUiState
import io.github.bbbomb0.a2hhook.data.AppearancePreferences
import io.github.bbbomb0.a2hhook.data.DspConfig
import io.github.bbbomb0.a2hhook.data.DspSinkPolicies
import io.github.bbbomb0.a2hhook.data.MainTab
import io.github.bbbomb0.a2hhook.data.RoutesConfig
import io.github.bbbomb0.a2hhook.data.TapSyncMath
import io.github.bbbomb0.a2hhook.ui.components.AcousticSectionTitle
import io.github.bbbomb0.a2hhook.ui.components.SoftTonalBadge
import io.github.bbbomb0.a2hhook.ui.components.TopBannersAnchor
import io.github.bbbomb0.a2hhook.ui.components.acousticCardColors
import io.github.bbbomb0.a2hhook.ui.components.acousticCardRim
import io.github.bbbomb0.a2hhook.ui.glass.LocalReduceMotion
import io.github.bbbomb0.a2hhook.ui.haptics.LocalTactileEngine
import top.yukonga.miuix.kmp.anim.folmeSpring
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SliderDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import java.util.Locale
import kotlin.math.roundToInt

private val sinkPolicyValues = DspSinkPolicies.all.map { it.first }
private val sinkPolicyLabels = DspSinkPolicies.all.map { it.second }

// Magnetic slider keypoint landmarks (LC3/AAC/LDAC, USB, 1.00x unity gain)
private val btLatencyKeyPoints = listOf(0f, 25f, 160f, 240f, 500f)
private val usbLatencyKeyPoints = listOf(0f, 20f, 60f, 120f, 200f)
private val gainScaleKeyPoints = listOf(0.25f, 0.5f, 1.0f, 1.5f, 2.0f)

@Composable
fun SettingsScreen(
    uiState: A2hUiState,
    preferences: AppearancePreferences,
    paletteEpoch: Int,
    hasSavedCustomBg: Boolean,
    customBgBitmap: ImageBitmap?,
    listState: LazyListState,
    contentPadding: PaddingValues,
    scrollBehavior: ScrollBehavior,
    onUpdateRoutes: (debounced: Boolean, (RoutesConfig) -> RoutesConfig) -> Unit,
    onUpdateDsp: (debounced: Boolean, (DspConfig) -> DspConfig) -> Unit,
    onApplyTapSync: (offsetMs: Int, deviceKey: String?) -> Unit,
    onPreviewPreferences: ((AppearancePreferences) -> AppearancePreferences) -> Unit,
    onUpdatePreferences: ((AppearancePreferences) -> AppearancePreferences) -> Unit,
    onSetCustomBgEnabled: (Boolean) -> Unit,
    onToggleCustomBgAccent: () -> Unit,
    onPickBackgroundImage: () -> Unit,
    onOpenBgCropper: () -> Unit,
    onClearBackgroundImage: () -> Unit,
    onRequestAddTile: (serviceClassName: String, label: String, iconRes: Int) -> Unit,
    onOpenAbout: () -> Unit,
    onOpenLicenses: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val reduceMotion = LocalReduceMotion.current
    val locked = uiState.isPreRebootLocked

    val routesCfg = uiState.sync.effectiveRoutes
    val dspCfg = uiState.sync.effectiveDsp
    val pb = uiState.snapshot?.playback

    var showTapSyncSheet by rememberSaveable { mutableStateOf(false) }

    val enterSpec = if (reduceMotion) {
        EnterTransition.None
    } else {
        expandVertically(
            animationSpec = folmeSpring(damping = 0.94f, response = 0.34f),
            expandFrom = Alignment.Top,
        ) + fadeIn(animationSpec = tween(160))
    }
    val exitSpec = if (reduceMotion) {
        ExitTransition.None
    } else {
        shrinkVertically(
            animationSpec = folmeSpring(damping = 0.96f, response = 0.26f),
            shrinkTowards = Alignment.Top,
        ) + fadeOut(animationSpec = tween(110))
    }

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
                currentTab = MainTab.SETTINGS,
                onDismissBanner = onDismissBanner,
            )
        }

        // Section 1: Background & Concurrency
        item(key = "route_tuning_title") {
            AcousticSectionTitle(text = "后台与并发")
        }

        item(key = "bg_tuning_card") {
            SettingsRoutePolicySection(
                keepOnScreenOff = routesCfg.background.keepOnScreenOff,
                pauseWhenSilent = routesCfg.background.pauseWhenSilent,
                locked = locked,
                onUpdateRoutes = onUpdateRoutes,
            )
        }

        // Section 2: Bluetooth Beat Sync
        item(key = "bt_tuning_title") {
            Spacer(Modifier.height(12.dp))
            AcousticSectionTitle(text = "蓝牙对拍")
        }

        item(key = "bt_tuning_card") {
            SettingsBluetoothSyncSection(
                autoCodecCompensation = routesCfg.bluetooth.autoCodecCompensation,
                latencyOffsetMs = routesCfg.bluetooth.latencyOffsetMs,
                activeCodec = pb?.btCodec?.takeIf { it.isNotBlank() },
                locked = locked,
                onUpdateRoutes = onUpdateRoutes,
                onOpenTapSync = { showTapSyncSheet = true },
            )
        }

        // Section 3: USB & Peripheral/Concurrent Haptics Gain
        item(key = "usb_dsp_title") {
            Spacer(Modifier.height(12.dp))
            AcousticSectionTitle(text = "USB 与外设振感")
        }

        item(key = "usb_dsp_card") {
            SettingsAcousticTuningSection(
                preserveHiresDirect = routesCfg.usb.preserveHiresDirect,
                usbLatencyOffsetMs = routesCfg.usb.latencyOffsetMs,
                dspCfg = dspCfg,
                locked = locked,
                onUpdateRoutes = onUpdateRoutes,
                onUpdateDsp = onUpdateDsp,
            )
        }

        // Section 4: Quick Settings Tiles (API 33+ requestAddTileService)
        item(key = "qs_tiles_title") {
            Spacer(Modifier.height(12.dp))
            AcousticSectionTitle(text = "快捷磁贴")
        }

        item(key = "qs_tiles_card") {
            SettingsQuickTilesSection(
                onRequestAddTile = onRequestAddTile,
            )
        }

        // Section 5: Appearance & UI-only Diagnostics Tab Toggle
        item(key = "appearance_title") {
            Spacer(Modifier.height(12.dp))
            AcousticSectionTitle(text = "外观与界面")
        }

        item(key = "appearance_card") {
            SettingsAppearanceSection(
                preferences = preferences,
                paletteEpoch = paletteEpoch,
                enterSpec = enterSpec,
                exitSpec = exitSpec,
                onUpdatePreferences = onUpdatePreferences,
                onToggleCustomBgAccent = onToggleCustomBgAccent,
            )
        }

        // Section 5B: 100% Offline User-Picked Custom Background Image Card (Decluttered pure-canvas default!)
        item(key = "custom_bg_card") {
            Spacer(Modifier.height(10.dp))
            SettingsBackgroundWallpaperSection(
                preferences = preferences,
                paletteEpoch = paletteEpoch,
                hasSavedCustomBg = hasSavedCustomBg,
                customBgBitmap = customBgBitmap,
                enterSpec = enterSpec,
                exitSpec = exitSpec,
                onPreviewPreferences = onPreviewPreferences,
                onUpdatePreferences = onUpdatePreferences,
                onSetCustomBgEnabled = onSetCustomBgEnabled,
                onToggleCustomBgAccent = onToggleCustomBgAccent,
                onPickBackgroundImage = onPickBackgroundImage,
                onOpenBgCropper = onOpenBgCropper,
                onClearBackgroundImage = onClearBackgroundImage,
            )
        }

        // Section 6: Interaction — Icon-labeled Predictive Back Gesture Toggle (Zero audio config side effects!)
        item(key = "interaction_title") {
            Spacer(Modifier.height(12.dp))
            AcousticSectionTitle(text = "交互")
        }

        item(key = "interaction_card") {
            SettingsInteractionSection(
                predictiveBack = preferences.predictiveBack,
                onUpdatePreferences = onUpdatePreferences,
            )
        }

        // Section 7: About & Open Source Licenses
        item(key = "about_title") {
            Spacer(Modifier.height(12.dp))
            AcousticSectionTitle(text = "关于")
        }

        item(key = "about_card") {
            SettingsSystemAndAboutSection(
                onOpenAbout = onOpenAbout,
                onOpenLicenses = onOpenLicenses,
            )
        }
    }

    // Interactive Bluetooth Tap-Sync Calibrator BottomSheet with Predictive Back
    TapSyncCalibratorSheet(
        show = showTapSyncSheet,
        currentOffsetMs = routesCfg.bluetooth.latencyOffsetMs,
        connectedBtDevice = pb?.btDevice?.takeIf { it.isNotBlank() },
        connectedBtCodec = pb?.btCodec?.takeIf { it.isNotBlank() },
        predictiveBackEnabled = preferences.predictiveBack,
        onApply = { offsetMs, devKey ->
            showTapSyncSheet = false
            onApplyTapSync(offsetMs, devKey)
        },
        onDismiss = { showTapSyncSheet = false },
    )
}

@Composable
private fun SettingsRoutePolicySection(
    keepOnScreenOff: Boolean,
    pauseWhenSilent: Boolean,
    locked: Boolean,
    onUpdateRoutes: (debounced: Boolean, (RoutesConfig) -> RoutesConfig) -> Unit,
) {
    val tactile = LocalTactileEngine.current

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .acousticCardRim(20.dp),
        cornerRadius = 20.dp,
        colors = acousticCardColors(),
    ) {
        SwitchPreference(
            title = "息屏保持触感",
            summary = "锁屏揣兜里也能跟着抖",
            checked = keepOnScreenOff,
            enabled = !locked,
            onCheckedChange = { checked ->
                tactile?.appToggle(checked)
                onUpdateRoutes(false) { it.copy(background = it.background.copy(keepOnScreenOff = checked)) }
            },
        )
        SwitchPreference(
            title = "静音自动歇菜",
            summary = "音量归零或没声时立刻休眠省电",
            checked = pauseWhenSilent,
            enabled = !locked,
            onCheckedChange = { checked ->
                tactile?.appToggle(checked)
                onUpdateRoutes(false) { it.copy(background = it.background.copy(pauseWhenSilent = checked)) }
            },
        )
    }
}

@Composable
private fun SettingsBluetoothSyncSection(
    autoCodecCompensation: Boolean,
    latencyOffsetMs: Int,
    activeCodec: String?,
    locked: Boolean,
    onUpdateRoutes: (debounced: Boolean, (RoutesConfig) -> RoutesConfig) -> Unit,
    onOpenTapSync: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current
    val autoDelay = TapSyncMath.defaultDelayForCodec(activeCodec)
    var btLatencySlider by remember(latencyOffsetMs) {
        mutableFloatStateOf(latencyOffsetMs.toFloat())
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .acousticCardRim(20.dp),
        cornerRadius = 20.dp,
        colors = acousticCardColors(),
    ) {
        SwitchPreference(
            title = "按编码自动对拍",
            summary = if (activeCodec != null && autoDelay != null) {
                "当前 $activeCodec · 自动补 $autoDelay ms"
            } else {
                "LC3 25 / AAC 160 / LDAC 240 ms"
            },
            checked = autoCodecCompensation,
            enabled = !locked,
            onCheckedChange = { checked ->
                tactile?.appToggle(checked)
                onUpdateRoutes(false) { it.copy(bluetooth = it.bluetooth.copy(autoCodecCompensation = checked)) }
            },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "手动延迟偏移",
                    color = scheme.onSurface,
                    style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                )
                SoftTonalBadge(
                    text = "${btLatencySlider.roundToInt()} ms",
                    containerColor = scheme.tertiaryContainer,
                    contentColor = scheme.onTertiaryContainer,
                )
            }
            Slider(
                value = btLatencySlider,
                onValueChange = { btLatencySlider = it },
                onValueChangeFinished = {
                    val target = btLatencySlider.roundToInt()
                        .coerceIn(TapSyncMath.MIN_BT_OFFSET_MS, TapSyncMath.MAX_BT_OFFSET_MS)
                    onUpdateRoutes(true) {
                        it.copy(bluetooth = it.bluetooth.copy(latencyOffsetMs = target))
                    }
                },
                valueRange = TapSyncMath.MIN_BT_OFFSET_MS.toFloat()..TapSyncMath.MAX_BT_OFFSET_MS.toFloat(),
                showKeyPoints = true,
                keyPoints = btLatencyKeyPoints,
                magnetThreshold = 0.016f,
                hapticEffect = SliderDefaults.SliderHapticEffect.Step,
                enabled = !locked,
            )
        }

        ArrowPreference(
            title = "点按节拍校准 (Tap-Sync)",
            summary = "听耳机「滴」声戳几下，自动算出延迟",
            startAction = {
                Icon(
                    painter = painterResource(R.drawable.ic_sliders),
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.padding(end = 10.dp).size(20.dp),
                )
            },
            enabled = !locked,
            onClick = {
                tactile?.tabSwitch()
                onOpenTapSync()
            },
        )
    }
}

@Composable
private fun SettingsAcousticTuningSection(
    preserveHiresDirect: Boolean,
    usbLatencyOffsetMs: Int,
    dspCfg: DspConfig,
    locked: Boolean,
    onUpdateRoutes: (debounced: Boolean, (RoutesConfig) -> RoutesConfig) -> Unit,
    onUpdateDsp: (debounced: Boolean, (DspConfig) -> DspConfig) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current
    val sinkIndex = sinkPolicyValues.indexOf(dspCfg.sinkPolicy).coerceAtLeast(0)
    var usbLatencySlider by remember(usbLatencyOffsetMs) {
        mutableFloatStateOf(usbLatencyOffsetMs.toFloat())
    }
    var gainSlider by remember(dspCfg.gainScale) {
        mutableFloatStateOf(dspCfg.gainScale)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .acousticCardRim(20.dp),
        cornerRadius = 20.dp,
        colors = acousticCardColors(),
    ) {
        SwitchPreference(
            title = "保护 USB Hi-Res 直通",
            summary = "小尾巴 / DAC 只读分流，绝不降采样",
            checked = preserveHiresDirect,
            enabled = !locked,
            onCheckedChange = { checked ->
                tactile?.appToggle(checked)
                onUpdateRoutes(false) { it.copy(usb = it.usb.copy(preserveHiresDirect = checked)) }
            },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "USB 延迟偏移",
                    color = scheme.onSurface,
                    style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                )
                SoftTonalBadge(
                    text = "${usbLatencySlider.roundToInt()} ms",
                    containerColor = scheme.tertiaryContainer,
                    contentColor = scheme.onTertiaryContainer,
                )
            }
            Slider(
                value = usbLatencySlider,
                onValueChange = { usbLatencySlider = it },
                onValueChangeFinished = {
                    val target = usbLatencySlider.roundToInt()
                        .coerceIn(TapSyncMath.MIN_USB_OFFSET_MS, TapSyncMath.MAX_USB_OFFSET_MS)
                    onUpdateRoutes(true) {
                        it.copy(usb = it.usb.copy(latencyOffsetMs = target))
                    }
                },
                valueRange = TapSyncMath.MIN_USB_OFFSET_MS.toFloat()..TapSyncMath.MAX_USB_OFFSET_MS.toFloat(),
                showKeyPoints = true,
                keyPoints = usbLatencyKeyPoints,
                magnetThreshold = 0.018f,
                hapticEffect = SliderDefaults.SliderHapticEffect.Step,
                enabled = !locked,
            )
        }

        OverlayDropdownPreference(
            title = "DSP 输出策略",
            summary = "默认优选 TDM A2H，受限时自动回退",
            items = sinkPolicyLabels,
            selectedIndex = sinkIndex,
            enabled = !locked,
            onSelectedIndexChange = { idx ->
                val next = sinkPolicyValues.getOrElse(idx) { DspSinkPolicies.AUTO }
                tactile?.tabSwitch()
                onUpdateDsp(false) { it.copy(sinkPolicy = next) }
            },
        )
        SwitchPreference(
            title = "振感跟随媒体音量",
            summary = "声大抖得狠，声小轻拍拍，不抢焦点",
            checked = dspCfg.followMediaVolume,
            enabled = !locked,
            onCheckedChange = { checked ->
                tactile?.appToggle(checked)
                onUpdateDsp(false) { it.copy(followMediaVolume = checked) }
            },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "外设/并发振感倍率",
                        color = scheme.onSurface,
                        style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                    )
                    Text(
                        text = "蓝牙·USB·并发生效，单放扬声器走原厂",
                        color = scheme.onSurfaceVariantSummary,
                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.5.sp),
                    )
                }
                SoftTonalBadge(
                    text = String.format(Locale.US, "%.2fx", gainSlider),
                    containerColor = scheme.tertiaryContainer,
                    contentColor = scheme.onTertiaryContainer,
                )
            }
            Slider(
                value = gainSlider,
                onValueChange = { gainSlider = it },
                onValueChangeFinished = {
                    val clamped = (gainSlider * 20f).roundToInt() / 20f
                    onUpdateDsp(true) { it.copy(gainScale = clamped.coerceIn(0.25f, 2.00f)) }
                },
                valueRange = 0.25f..2.00f,
                showKeyPoints = true,
                keyPoints = gainScaleKeyPoints,
                magnetThreshold = 0.02f,
                hapticEffect = SliderDefaults.SliderHapticEffect.Step,
                enabled = !locked,
            )
        }
    }
}

@Composable
private fun SettingsQuickTilesSection(
    onRequestAddTile: (serviceClassName: String, label: String, iconRes: Int) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .acousticCardRim(20.dp),
        cornerRadius = 20.dp,
        colors = acousticCardColors(),
    ) {
        ArrowPreference(
            title = "添加「后台触感」磁贴",
            summary = "下拉控制中心一键开关后台并发",
            startAction = {
                Icon(
                    painter = painterResource(R.drawable.ic_a2h_bg_tile),
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.padding(end = 10.dp).size(20.dp),
                )
            },
            onClick = {
                tactile?.tabSwitch()
                onRequestAddTile(
                    A2HBgTileService::class.java.name,
                    "后台触感",
                    R.drawable.ic_a2h_bg_tile,
                )
            },
        )
        ArrowPreference(
            title = "添加「音乐触感」磁贴",
            summary = "一键切换全局 / 白名单模式",
            startAction = {
                Icon(
                    painter = painterResource(R.drawable.ic_a2h_tile),
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.padding(end = 10.dp).size(20.dp),
                )
            },
            onClick = {
                tactile?.tabSwitch()
                onRequestAddTile(
                    A2HTileService::class.java.name,
                    "音乐触感",
                    R.drawable.ic_a2h_tile,
                )
            },
        )
    }
}

@Composable
private fun SettingsInteractionSection(
    predictiveBack: Boolean,
    onUpdatePreferences: ((AppearancePreferences) -> AppearancePreferences) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .acousticCardRim(20.dp),
        cornerRadius = 20.dp,
        colors = acousticCardColors(),
    ) {
        SwitchPreference(
            title = "预测性返回手势",
            summary = "返回时预览上一页",
            startAction = {
                Icon(
                    painter = painterResource(R.drawable.ic_undo_2),
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.padding(end = 10.dp).size(20.dp),
                )
            },
            checked = predictiveBack,
            onCheckedChange = { checked ->
                tactile?.appToggle(checked)
                onUpdatePreferences { it.copy(predictiveBack = checked) }
            },
        )
    }
}

@Composable
private fun SettingsSystemAndAboutSection(
    onOpenAbout: () -> Unit,
    onOpenLicenses: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .acousticCardRim(20.dp),
        cornerRadius = 20.dp,
        colors = acousticCardColors(),
    ) {
        ArrowPreference(
            title = "关于 A2HHook",
            summary = "v${cleanDisplayVersion(BuildConfig.VERSION_NAME)} (${BuildConfig.VERSION_CODE}) · 混合双路径",
            startAction = {
                Icon(
                    painter = painterResource(R.drawable.ic_info),
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.padding(end = 10.dp).size(20.dp),
                )
            },
            onClick = {
                tactile?.tabSwitch()
                onOpenAbout()
            },
        )
        ArrowPreference(
            title = "开源许可",
            summary = "GPL-3.0 · Apache-2.0 · MIT · Lucide",
            startAction = {
                Icon(
                    painter = painterResource(R.drawable.ic_file_text),
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.padding(end = 10.dp).size(20.dp),
                )
            },
            onClick = {
                tactile?.tabSwitch()
                onOpenLicenses()
            },
        )
    }
}
