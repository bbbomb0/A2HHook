// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bbbomb0.a2hhook.R
import io.github.bbbomb0.a2hhook.data.AppearancePreferences
import io.github.bbbomb0.a2hhook.data.GlassIntensity
import io.github.bbbomb0.a2hhook.ui.components.AcousticPressableCard
import io.github.bbbomb0.a2hhook.ui.components.SoftTonalBadge
import io.github.bbbomb0.a2hhook.ui.components.acousticCardColors
import io.github.bbbomb0.a2hhook.ui.components.acousticCardRim
import io.github.bbbomb0.a2hhook.ui.components.rippleFpsTierCaption
import io.github.bbbomb0.a2hhook.ui.components.tactileClickable
import io.github.bbbomb0.a2hhook.ui.glass.LocalReduceMotion
import io.github.bbbomb0.a2hhook.ui.haptics.LocalTactileEngine
import io.github.bbbomb0.a2hhook.ui.theme.AcousticMotion
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import io.github.bbbomb0.a2hhook.ui.theme.CuratedAccentPresets
import io.github.bbbomb0.a2hhook.ui.theme.SwatchColorPreview
import io.github.bbbomb0.a2hhook.ui.theme.rememberSwatchColorPreview
import io.github.bbbomb0.a2hhook.ui.theme.resolveAccentSeedLabel
import io.github.bbbomb0.a2hhook.ui.theme.tabular
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SliderDefaults
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.Check
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

private val themeModeValues = listOf("system", "light", "dark")
private val themeModeLabels = listOf("跟随系统", "浅色", "深色")
private val paletteStyleValues = listOf("tonal", "vibrant", "neutral", "expressive")
private val paletteStyleLabels = listOf("柔和均衡", "鲜活饱满", "自然中性", "灵动表现")
private val glassIntensityLabels = GlassIntensity.entries.map { it.label }

private val customBgScrimKeyPoints = listOf(0f, 0.25f, 0.36f, 0.65f, 0.85f)
private val customBgCardKeyPoints = listOf(0.55f, 0.72f, 0.82f, 0.96f)
private val customBgBlurKeyPoints = listOf(0f, 1f, 2f, 3f)

@Composable
internal fun SettingsAppearanceSection(
    preferences: AppearancePreferences,
    paletteEpoch: Int,
    enterSpec: EnterTransition,
    exitSpec: ExitTransition,
    onUpdatePreferences: ((AppearancePreferences) -> AppearancePreferences) -> Unit,
    onToggleCustomBgAccent: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val semantic = AcousticTheme.colors
    val tactile = LocalTactileEngine.current
    val reduceMotion = LocalReduceMotion.current

    val themeIndex = themeModeValues.indexOf(preferences.theme).coerceAtLeast(0)
    val styleIndex = paletteStyleValues.indexOf(preferences.paletteStyle).coerceAtLeast(0)
    val activeAccentLabel = resolveAccentSeedLabel(preferences)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .acousticCardRim(20.dp),
        cornerRadius = 20.dp,
        colors = acousticCardColors(),
    ) {
        // Strictly UI-only preference (a2h_v2_prefs) — NEVER writes audio config.json!
        SwitchPreference(
            title = "底栏显示「诊断」",
            summary = "极客体检台，默认藏起来更清爽",
            startAction = {
                Icon(
                    painter = painterResource(R.drawable.ic_activity),
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.padding(end = 10.dp).size(20.dp),
                )
            },
            checked = preferences.showDiagnostics,
            onCheckedChange = { checked ->
                tactile?.appToggle(checked)
                onUpdatePreferences { it.copy(showDiagnostics = checked) }
            },
        )
        OverlayDropdownPreference(
            title = "主题",
            items = themeModeLabels,
            selectedIndex = themeIndex,
            onSelectedIndexChange = { idx ->
                val next = themeModeValues.getOrElse(idx) { "system" }
                tactile?.tabSwitch()
                onUpdatePreferences { it.copy(theme = next) }
            },
        )
        SwitchPreference(
            title = "Monet 动态取色",
            summary = if (preferences.monet) "已开启 · 种子色与界面配色 1:1 实时同步" else "默认关闭 · WCAG-AA 精选 OLED 主题",
            checked = preferences.monet,
            onCheckedChange = { checked ->
                tactile?.appToggle(checked)
                onUpdatePreferences { cur ->
                    val nextSeed = if (!checked && cur.accentSeedIndex == AppearancePreferences.ACCENT_SEED_WALLPAPER) {
                        0
                    } else {
                        cur.accentSeedIndex
                    }
                    cur.copy(monet = checked, accentSeedIndex = nextSeed)
                }
            },
        )

        // Exact 1:1 preview swatches: Wallpaper (-1), Custom BG (-2), and 6 Curated Seeds (0..5)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (preferences.monet) "取色种子" else "主题配色",
                    color = scheme.onSurface,
                    style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                )
                SoftTonalBadge(
                    text = activeAccentLabel,
                    containerColor = scheme.tertiaryContainer,
                    contentColor = scheme.onTertiaryContainer,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (preferences.monet) {
                    val wallpaperPreview = rememberSwatchColorPreview(
                        monet = true,
                        seedColor = null,
                        curatedPreset = null,
                        paletteStyleKey = preferences.paletteStyle,
                        isDark = semantic.isDark,
                        paletteEpoch = paletteEpoch,
                    )
                    AccentSwatchDot(
                        label = "跟随壁纸",
                        preview = wallpaperPreview,
                        selected = preferences.usesWallpaperSeed,
                        badgeIconRes = R.drawable.ic_palette,
                        rainbowHalo = true,
                        onClick = {
                            tactile?.tabSwitch()
                            onUpdatePreferences {
                                it.copy(accentSeedIndex = AppearancePreferences.ACCENT_SEED_WALLPAPER)
                            }
                        },
                    )
                }
                if (preferences.hasCustomBgAccent) {
                    val bgSeedColor = remember(preferences.customBgAccentArgb) {
                        Color(preferences.customBgAccentArgb)
                    }
                    val bgPreview = rememberSwatchColorPreview(
                        monet = preferences.monet,
                        seedColor = bgSeedColor,
                        curatedPreset = null,
                        paletteStyleKey = preferences.paletteStyle,
                        isDark = semantic.isDark,
                        paletteEpoch = paletteEpoch,
                    )
                    AccentSwatchDot(
                        label = "背景取色",
                        preview = bgPreview,
                        selected = preferences.usesCustomBgSeed,
                        badgeIconRes = R.drawable.ic_sparkles,
                        rainbowHalo = false,
                        onClick = {
                            tactile?.tabSwitch()
                            onToggleCustomBgAccent()
                        },
                    )
                }
                CuratedAccentPresets.forEachIndexed { presetIdx, preset ->
                    val preview = rememberSwatchColorPreview(
                        monet = preferences.monet,
                        seedColor = preset.seedColor,
                        curatedPreset = preset,
                        paletteStyleKey = preferences.paletteStyle,
                        isDark = semantic.isDark,
                        paletteEpoch = paletteEpoch,
                    )
                    val isSelected = !preferences.usesWallpaperSeed &&
                        !preferences.usesCustomBgSeed &&
                        preferences.effectiveCuratedPresetIndex == presetIdx
                    AccentSwatchDot(
                        label = preset.label,
                        preview = preview,
                        selected = isSelected,
                        onClick = {
                            tactile?.tabSwitch()
                            onUpdatePreferences { it.copy(accentSeedIndex = presetIdx) }
                        },
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = preferences.monet,
            enter = enterSpec,
            exit = exitSpec,
        ) {
            OverlayDropdownPreference(
                title = "配色风格",
                summary = if (preferences.usesWallpaperSeed) {
                    "跟随系统壁纸方案，选定种子可自定风格"
                } else {
                    "Material You HCT 明暗与饱和度"
                },
                items = paletteStyleLabels,
                selectedIndex = styleIndex,
                onSelectedIndexChange = { idx ->
                    val next = paletteStyleValues.getOrElse(idx) { "tonal" }
                    tactile?.tabSwitch()
                    onUpdatePreferences { it.copy(paletteStyle = next) }
                },
            )
        }

        // Unified 6-tier high-refresh acoustic engine controls (ambient waves + tap ripples!)
        SwitchPreference(
            title = "涟漪动画",
            summary = when {
                preferences.reduceMotion -> "已随「减少动态效果」暂停 · 0 Hz 静态"
                preferences.rippleEnabled -> "声场背景与触控涟漪共用帧率 · ${preferences.rippleFps} FPS"
                else -> "已关闭 · 0 Hz 静态声场更省电"
            },
            checked = preferences.rippleEnabled && !preferences.reduceMotion,
            enabled = !preferences.reduceMotion,
            onCheckedChange = { checked ->
                tactile?.appToggle(checked)
                onUpdatePreferences { it.copy(rippleEnabled = checked) }
            },
        )
        AnimatedVisibility(
            visible = preferences.rippleEnabled && !preferences.reduceMotion,
            enter = enterSpec,
            exit = exitSpec,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "涟漪帧率",
                        color = scheme.onSurface,
                        style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                    )
                    SoftTonalBadge(
                        text = rippleFpsTierCaption(preferences.rippleFps),
                        containerColor = scheme.tertiaryContainer,
                        contentColor = scheme.onTertiaryContainer,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppearancePreferences.RIPPLE_FPS_TIERS.forEach { fps ->
                        val isSelected = preferences.rippleFps == fps
                        val pillBg by animateColorAsState(
                            targetValue = if (isSelected) scheme.primary else semantic.nestedWell,
                            animationSpec = if (reduceMotion) snap() else AcousticMotion.fastEffects(),
                            label = "fps_bg_$fps",
                        )
                        val pillFg by animateColorAsState(
                            targetValue = if (isSelected) scheme.onPrimary else scheme.onSurfaceVariantSummary,
                            animationSpec = if (reduceMotion) snap() else AcousticMotion.fastEffects(),
                            label = "fps_fg_$fps",
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .semantics {
                                    role = Role.RadioButton
                                    selected = isSelected
                                }
                                .tactileClickable(role = Role.RadioButton, pressedScale = 0.93f) {
                                    tactile?.tabSwitch()
                                    onUpdatePreferences { it.copy(rippleFps = fps) }
                                }
                                .clip(CircleShape)
                                .background(pillBg)
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "$fps",
                                color = pillFg,
                                style = MiuixTheme.textStyles.footnote1.tabular().copy(
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                ),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
        SwitchPreference(
            title = "减少动态效果",
            summary = "关掉波纹和玻璃折射，佛系省电",
            checked = preferences.reduceMotion,
            onCheckedChange = { checked ->
                tactile?.appToggle(checked)
                onUpdatePreferences { it.copy(reduceMotion = checked) }
            },
        )
        AnimatedVisibility(
            visible = !preferences.reduceMotion,
            enter = enterSpec,
            exit = exitSpec,
        ) {
            OverlayDropdownPreference(
                title = "液态玻璃",
                items = glassIntensityLabels,
                selectedIndex = preferences.glassIntensity.ordinal,
                onSelectedIndexChange = { idx ->
                    val next = GlassIntensity.entries.getOrElse(idx) { GlassIntensity.STANDARD }
                    tactile?.tabSwitch()
                    onUpdatePreferences { it.copy(glassIntensity = next) }
                },
            )
        }
        SwitchPreference(
            title = "应用内触感",
            summary = "点开关和声场时给点小回弹",
            checked = preferences.hapticsEnabled,
            onCheckedChange = { checked ->
                tactile?.enabled = checked
                if (checked) tactile?.appToggle(true)
                onUpdatePreferences { it.copy(hapticsEnabled = checked) }
            },
        )
    }
}

@Composable
internal fun SettingsBackgroundWallpaperSection(
    preferences: AppearancePreferences,
    paletteEpoch: Int,
    hasSavedCustomBg: Boolean,
    customBgBitmap: ImageBitmap?,
    enterSpec: EnterTransition,
    exitSpec: ExitTransition,
    onPreviewPreferences: ((AppearancePreferences) -> AppearancePreferences) -> Unit,
    onUpdatePreferences: ((AppearancePreferences) -> AppearancePreferences) -> Unit,
    onSetCustomBgEnabled: (Boolean) -> Unit,
    onToggleCustomBgAccent: () -> Unit,
    onPickBackgroundImage: () -> Unit,
    onOpenBgCropper: () -> Unit,
    onClearBackgroundImage: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val semantic = AcousticTheme.colors
    val tactile = LocalTactileEngine.current
    val reduceMotion = LocalReduceMotion.current

    var bgBlurSliderPos by remember(preferences.customBgBlurDp) {
        mutableFloatStateOf(AppearancePreferences.blurDpToSliderPosition(preferences.customBgBlurDp))
    }
    var bgScrimSlider by remember(preferences.customBgScrimAlpha) {
        mutableFloatStateOf(preferences.customBgScrimAlpha)
    }
    var bgCardAlphaSlider by remember(preferences.customBgCardAlpha) {
        mutableFloatStateOf(preferences.customBgCardAlpha)
    }

    val hasCustomBg = preferences.customBgEnabled && customBgBitmap != null
    val hasAnyUserPhoto = hasSavedCustomBg || hasCustomBg
    val liveBlurDp = AppearancePreferences.blurSliderPositionToDp(bgBlurSliderPos)

    if (!hasAnyUserPhoto) {
        // Sleek, airy, minimal single-row invitation when no custom background is set
        AcousticPressableCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            cornerRadius = 20.dp,
            colors = acousticCardColors(),
            showIndication = true,
            onClick = {
                tactile?.tabSwitch()
                onPickBackgroundImage()
            },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .squircleSurface(
                            color = scheme.tertiaryContainer,
                            cornerRadius = 11.dp,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_palette),
                        contentDescription = null,
                        tint = scheme.onTertiaryContainer,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "自定义背景图",
                        color = scheme.onSurface,
                        style = MiuixTheme.textStyles.body2.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "从本地相册选图 · 支持裁切与主色提取",
                        color = scheme.onSurfaceVariantSummary,
                        style = MiuixTheme.textStyles.footnote1,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(scheme.tertiaryContainer)
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "选择背景图片",
                        color = scheme.onTertiaryContainer,
                        style = MiuixTheme.textStyles.footnote1.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    } else {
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
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (!hasCustomBg) {
                                Modifier.clickable(role = Role.Button) {
                                    tactile?.tabSwitch()
                                    onPickBackgroundImage()
                                }
                            } else {
                                Modifier
                            },
                        ),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .squircleSurface(
                                    color = if (hasCustomBg) scheme.tertiaryContainer else semantic.nestedWell,
                                    cornerRadius = 11.dp,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_palette),
                                contentDescription = null,
                                tint = if (hasCustomBg) scheme.onTertiaryContainer else scheme.onSurfaceVariantSummary,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "自定义背景图",
                                color = scheme.onSurface,
                                style = MiuixTheme.textStyles.body2.copy(
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (hasCustomBg) {
                                    "相册背景生效中 · 顶栏与底栏实时折射"
                                } else {
                                    "已暂关 · 打开开关恢复，点此可换图"
                                },
                                color = scheme.onSurfaceVariantSummary,
                                style = MiuixTheme.textStyles.footnote1,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Switch(
                        checked = preferences.customBgEnabled,
                        onCheckedChange = { checked ->
                            tactile?.appToggle(checked)
                            onSetCustomBgEnabled(checked)
                        },
                    )
                }

                AnimatedVisibility(
                    visible = hasCustomBg,
                    enter = enterSpec,
                    exit = exitSpec,
                ) {
                    val activeBitmap = customBgBitmap ?: return@AnimatedVisibility
                    val bgAccentPreview = if (preferences.customBgAccentArgb != 0) {
                        val bgSeedColor = remember(preferences.customBgAccentArgb) {
                            Color(preferences.customBgAccentArgb)
                        }
                        rememberSwatchColorPreview(
                            monet = preferences.monet,
                            seedColor = bgSeedColor,
                            curatedPreset = null,
                            paletteStyleKey = preferences.paletteStyle,
                            isDark = semantic.isDark,
                            paletteEpoch = paletteEpoch,
                        )
                    } else {
                        null
                    }
                    val scrimPreviewColor = if (semantic.isDark) Color.Black else scheme.surface

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // Live preview thumbnail reflecting blur + scrim + translucent frosted card
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(132.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .border(
                                    width = 0.75.dp,
                                    color = if (semantic.isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f),
                                    shape = RoundedCornerShape(16.dp),
                                ),
                        ) {
                            Image(
                                bitmap = activeBitmap,
                                contentDescription = "当前自定义背景预览",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(
                                        if (liveBlurDp > 0) {
                                            Modifier.blur(
                                                radius = (liveBlurDp * 0.65f).dp,
                                                edgeTreatment = BlurredEdgeTreatment.Rectangle,
                                            )
                                        } else {
                                            Modifier
                                        },
                                    ),
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(scrimPreviewColor.copy(alpha = bgScrimSlider)),
                            )
                            // Mini frosted card sample floating inside thumbnail
                            Row(
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(10.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(scheme.surfaceContainer.copy(alpha = bgCardAlphaSlider))
                                    .border(
                                        width = 0.5.dp,
                                        color = if (semantic.isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.08f),
                                        shape = RoundedCornerShape(12.dp),
                                    )
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (bgAccentPreview != null) {
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(bgAccentPreview.primary),
                                    )
                                }
                                Text(
                                    text = "卡片通透 ${(bgCardAlphaSlider * 100f).roundToInt()}% · 遮罩 ${(bgScrimSlider * 100f).roundToInt()}%",
                                    color = scheme.onSurface,
                                    style = MiuixTheme.textStyles.footnote1.tabular().copy(
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                )
                            }
                        }

                        // Primary actions: Replace Image / Re-Crop Viewport
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .tactileClickable {
                                        tactile?.tabSwitch()
                                        onPickBackgroundImage()
                                    }
                                    .squircleSurface(color = scheme.tertiaryContainer, cornerRadius = 12.dp)
                                    .padding(vertical = 10.dp, horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_palette),
                                    contentDescription = null,
                                    tint = scheme.onTertiaryContainer,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = "更换图片",
                                    color = scheme.onTertiaryContainer,
                                    style = MiuixTheme.textStyles.footnote1.copy(
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    maxLines = 1,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .tactileClickable {
                                        tactile?.tabSwitch()
                                        onOpenBgCropper()
                                    }
                                    .squircleSurface(color = semantic.nestedWell, cornerRadius = 12.dp)
                                    .padding(vertical = 10.dp, horizontal = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "裁剪区域",
                                    color = scheme.onSurface,
                                    style = MiuixTheme.textStyles.footnote1.copy(
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    maxLines = 1,
                                )
                            }
                        }

                        // Secondary actions: Reversible Extract-Accent Toggle + Clear Background
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (preferences.hasCustomBgAccent && bgAccentPreview != null) {
                                val extractBg by animateColorAsState(
                                    targetValue = if (preferences.usesCustomBgSeed) scheme.primary else semantic.nestedWell,
                                    animationSpec = if (reduceMotion) snap() else AcousticMotion.fastEffects(),
                                    label = "extract_bg",
                                )
                                val extractFg by animateColorAsState(
                                    targetValue = if (preferences.usesCustomBgSeed) scheme.onPrimary else scheme.onSurface,
                                    animationSpec = if (reduceMotion) snap() else AcousticMotion.fastEffects(),
                                    label = "extract_fg",
                                )
                                Row(
                                    modifier = Modifier
                                        .weight(1.36f)
                                        .tactileClickable {
                                            tactile?.modeSwitch()
                                            onToggleCustomBgAccent()
                                        }
                                        .squircleSurface(
                                            color = extractBg,
                                            cornerRadius = 12.dp,
                                        )
                                        .padding(vertical = 10.dp, horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(11.dp)
                                            .clip(CircleShape)
                                            .background(bgAccentPreview.primary)
                                            .border(
                                                width = 0.75.dp,
                                                color = if (preferences.usesCustomBgSeed) scheme.onPrimary.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.78f),
                                                shape = CircleShape,
                                            ),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = if (preferences.usesCustomBgSeed) "已取主色 · 点击还原" else "提取主色",
                                        color = extractFg,
                                        style = MiuixTheme.textStyles.footnote1.copy(
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .weight(if (preferences.hasCustomBgAccent && bgAccentPreview != null) 0.84f else 1f)
                                    .tactileClickable {
                                        tactile?.appToggle(false)
                                        onClearBackgroundImage()
                                    }
                                    .squircleSurface(color = semantic.errorContainer, cornerRadius = 12.dp)
                                    .padding(vertical = 10.dp, horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_trash_2),
                                    contentDescription = null,
                                    tint = semantic.error,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "清除背景图",
                                    color = semantic.error,
                                    style = MiuixTheme.textStyles.footnote1.copy(
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        // 4-Detent Labeled Blur Slider (关闭 0dp · 轻柔 6dp · 标准 14dp · 朦胧 24dp + smooth scrubbing!)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "背景模糊度",
                                    color = scheme.onSurface,
                                    style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                                )
                                SoftTonalBadge(
                                    text = AppearancePreferences.blurDpDisplayLabel(liveBlurDp),
                                    containerColor = scheme.tertiaryContainer,
                                    contentColor = scheme.onTertiaryContainer,
                                )
                            }
                            Slider(
                                value = bgBlurSliderPos,
                                onValueChange = { pos ->
                                    bgBlurSliderPos = pos
                                    val nextDp = AppearancePreferences.blurSliderPositionToDp(pos)
                                    onPreviewPreferences { it.copy(customBgBlurDp = nextDp) }
                                },
                                onValueChangeFinished = {
                                    val commitDp = AppearancePreferences.blurSliderPositionToDp(bgBlurSliderPos)
                                    onUpdatePreferences { it.copy(customBgBlurDp = commitDp) }
                                },
                                valueRange = 0f..3f,
                                showKeyPoints = true,
                                keyPoints = customBgBlurKeyPoints,
                                magnetThreshold = 0.08f,
                                hapticEffect = SliderDefaults.SliderHapticEffect.Step,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AppearancePreferences.CUSTOM_BG_BLUR_TIERS.forEachIndexed { tierIdx, tierDp ->
                                    val label = AppearancePreferences.CUSTOM_BG_BLUR_LABELS[tierIdx]
                                    val isExactTier = liveBlurDp == tierDp
                                    Box(
                                        modifier = Modifier
                                            .tactileClickable(role = Role.RadioButton, pressedScale = 0.92f) {
                                                tactile?.tabSwitch()
                                                bgBlurSliderPos = tierIdx.toFloat()
                                                onUpdatePreferences { it.copy(customBgBlurDp = tierDp) }
                                            }
                                            .clip(CircleShape)
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = label,
                                            color = if (isExactTier) scheme.primary else scheme.onSurfaceVariantSummary,
                                            style = MiuixTheme.textStyles.footnote1.copy(
                                                fontSize = 11.5.sp,
                                                fontWeight = if (isExactTier) FontWeight.SemiBold else FontWeight.Normal,
                                            ),
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }

                        // Background scrim / contrast dimmer slider (0%..85% — zero 120 Hz disk write storm!)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "遮罩压暗",
                                    color = scheme.onSurface,
                                    style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                                )
                                SoftTonalBadge(
                                    text = "${(bgScrimSlider * 100f).roundToInt()}%",
                                    containerColor = scheme.tertiaryContainer,
                                    contentColor = scheme.onTertiaryContainer,
                                )
                            }
                            Slider(
                                value = bgScrimSlider,
                                onValueChange = { next ->
                                    bgScrimSlider = next
                                    onPreviewPreferences { it.copy(customBgScrimAlpha = next) }
                                },
                                onValueChangeFinished = {
                                    val committed = bgScrimSlider
                                    onUpdatePreferences { it.copy(customBgScrimAlpha = committed) }
                                },
                                valueRange = AppearancePreferences.MIN_CUSTOM_BG_SCRIM_ALPHA..AppearancePreferences.MAX_CUSTOM_BG_SCRIM_ALPHA,
                                showKeyPoints = true,
                                keyPoints = customBgScrimKeyPoints,
                                magnetThreshold = 0.02f,
                                hapticEffect = SliderDefaults.SliderHapticEffect.Step,
                            )
                        }

                        // Card frosted translucency slider (45%..96% — zero 120 Hz disk write storm!)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "卡片不透明度",
                                    color = scheme.onSurface,
                                    style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                                )
                                SoftTonalBadge(
                                    text = "${(bgCardAlphaSlider * 100f).roundToInt()}%",
                                    containerColor = scheme.tertiaryContainer,
                                    contentColor = scheme.onTertiaryContainer,
                                )
                            }
                            Slider(
                                value = bgCardAlphaSlider,
                                onValueChange = { next ->
                                    bgCardAlphaSlider = next
                                    onPreviewPreferences { it.copy(customBgCardAlpha = next) }
                                },
                                onValueChangeFinished = {
                                    val committed = bgCardAlphaSlider
                                    onUpdatePreferences { it.copy(customBgCardAlpha = committed) }
                                },
                                valueRange = AppearancePreferences.MIN_CUSTOM_BG_CARD_ALPHA..AppearancePreferences.MAX_CUSTOM_BG_CARD_ALPHA,
                                showKeyPoints = true,
                                keyPoints = customBgCardKeyPoints,
                                magnetThreshold = 0.02f,
                                hapticEffect = SliderDefaults.SliderHapticEffect.Step,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Dual-tone 1:1 true-preview accent swatch disc:
 * Renders the EXACT `primary` (upper-left arc) + `secondaryContainer` (lower-right arc) derived
 * from the identical `resolveMonetColorScheme` / `curatedColorScheme` function applied on click!
 */
@Composable
private fun AccentSwatchDot(
    label: String,
    preview: SwatchColorPreview,
    selected: Boolean,
    onClick: () -> Unit,
    badgeIconRes: Int? = null,
    rainbowHalo: Boolean = false,
) {
    val scheme = MiuixTheme.colorScheme
    val ringModifier = when {
        selected -> Modifier.border(width = 2.dp, color = scheme.onSurface, shape = CircleShape)
        rainbowHalo -> Modifier.border(
            width = 1.75.dp,
            brush = Brush.sweepGradient(
                listOf(
                    Color(0xFF256EF0),
                    Color(0xFF0D7D74),
                    Color(0xFFD98A1A),
                    Color(0xFFC92A4F),
                    Color(0xFF6648D6),
                    Color(0xFF256EF0),
                ),
            ),
            shape = CircleShape,
        )
        else -> Modifier.border(width = 1.dp, color = scheme.dividerLine.copy(alpha = 0.6f), shape = CircleShape)
    }

    Box(
        modifier = Modifier
            .size(42.dp)
            .semantics {
                role = Role.RadioButton
                this.selected = selected
            }
            .tactileClickable(role = Role.RadioButton, pressedScale = 0.90f, onClick = onClick)
            .clip(CircleShape)
            .then(ringModifier)
            .padding(3.5.dp)
            .clip(CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(color = preview.primary)
            drawArc(
                color = preview.secondaryContainer,
                startAngle = 315f,
                sweepAngle = 180f,
                useCenter = true,
            )
            // Solid primary badge core guarantees crisp >= 4.5:1 icon legibility over diagonal light splits
            if (selected || badgeIconRes != null) {
                val coreRadius = size.minDimension * 0.34f
                drawCircle(color = preview.primary, radius = coreRadius)
            }
        }
        if (selected) {
            Icon(
                imageVector = MiuixIcons.Basic.Check,
                contentDescription = "$label 已选中",
                tint = preview.onPrimary,
                modifier = Modifier.size(15.dp),
            )
        } else if (badgeIconRes != null) {
            Icon(
                painter = painterResource(badgeIconRes),
                contentDescription = label,
                tint = preview.onPrimary,
                modifier = Modifier.size(13.dp),
            )
        }
    }
}
