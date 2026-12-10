// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bbbomb0.a2hhook.BuildConfig
import io.github.bbbomb0.a2hhook.R
import io.github.bbbomb0.a2hhook.data.AppearancePreferences
import io.github.bbbomb0.a2hhook.data.GlassIntensity
import io.github.bbbomb0.a2hhook.ui.glass.BlurredTopBar
import io.github.bbbomb0.a2hhook.ui.glass.LocalReduceMotion
import io.github.bbbomb0.a2hhook.ui.glass.rememberChromeBackdrop
import io.github.bbbomb0.a2hhook.ui.haptics.LocalTactileEngine
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import io.github.bbbomb0.a2hhook.ui.theme.HyperAccentSeeds
import io.github.bbbomb0.a2hhook.ui.theme.ImmediateNavTransition
import io.github.bbbomb0.a2hhook.ui.theme.OrdinaryNavMotion
import io.github.bbbomb0.a2hhook.ui.theme.tabular
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.anim.folmeSpring
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.Check
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.rememberNavBackStack
import top.yukonga.miuix.kmp.nav.transition.NavMotion
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.nav.transition.navGraphicsTransition
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private val themeModeValues = listOf("system", "light", "dark")
private val themeModeLabels = listOf("跟随系统", "浅色模式", "深色模式")
private val paletteStyleValues = listOf("tonal", "vibrant", "neutral")
private val paletteStyleLabels = listOf("柔和均衡", "鲜活饱满", "自然中性")
private val glassIntensityLabels = GlassIntensity.entries.map { it.label }

/**
 * Authentic HyperOS subpage shell with collapsing Miuix `TopAppBar` + `MiuixScrollBehavior` + `progressiveTextureBlur`.
 */
@Composable
fun DetailScaffold(
    title: String,
    subtitle: String = "",
    onBack: () -> Unit,
    content: @Composable (PaddingValues, ScrollBehavior) -> Unit,
) {
    val tactile = LocalTactileEngine.current
    val backdrop = rememberChromeBackdrop()
    val blurActive = backdrop != null
    val scrollBehavior = MiuixScrollBehavior()
    val barColor = if (blurActive) Color.Transparent else MiuixTheme.colorScheme.surface

    Scaffold(
        containerColor = MiuixTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            BlurredTopBar(
                backdrop = backdrop,
                scrollBehavior = scrollBehavior,
            ) {
                TopAppBar(
                    title = title,
                    largeTitle = title,
                    subtitle = subtitle,
                    color = barColor,
                    scrollBehavior = scrollBehavior,
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                tactile?.tabSwitch()
                                onBack()
                            },
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_arrow_left),
                                contentDescription = "返回",
                                tint = MiuixTheme.colorScheme.onSurface,
                            )
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier),
        ) {
            content(innerPadding, scrollBehavior)
        }
    }
}

/**
 * Pure HyperOS System Settings Appearance Page:
 * - Native `SmallTitle` outside borderless `Card` (`12.dp` horizontal gutter, zero dividers)
 * - Native `OverlayDropdownPreference` + `SwitchPreference`
 * - Smooth conditional `AnimatedVisibility` inside the SAME `Card` (Monet swatches/style & Glass intensity)
 * - HARD RULE: NO decorative preview box!
 */
@Composable
fun ThemeSettingsPage(
    preferences: AppearancePreferences,
    onUpdate: ((AppearancePreferences) -> AppearancePreferences) -> Unit,
    onBack: () -> Unit,
) {
    val tactile = LocalTactileEngine.current
    val reduceMotion = LocalReduceMotion.current
    val scheme = MiuixTheme.colorScheme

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

    DetailScaffold(
        title = "外观与触感",
        onBack = onBack,
    ) { padding, scrollBehavior ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .scrollEndHaptic()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 36.dp,
            ),
        ) {
            item(key = "appearance_title") {
                SmallTitle(text = "色彩与外观")
            }

            item(key = "appearance_card") {
                val themeIndex = themeModeValues.indexOf(preferences.theme).coerceAtLeast(0)
                val styleIndex = paletteStyleValues.indexOf(preferences.paletteStyle).coerceAtLeast(0)
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    cornerRadius = 16.dp,
                ) {
                    OverlayDropdownPreference(
                        title = "主题模式",
                        items = themeModeLabels,
                        selectedIndex = themeIndex,
                        onSelectedIndexChange = { idx ->
                            val next = themeModeValues.getOrElse(idx) { "system" }
                            tactile?.tabSwitch()
                            onUpdate { it.copy(theme = next) }
                        },
                    )
                    SwitchPreference(
                        title = "Monet 动态取色",
                        summary = "自动取色自壁纸，或挑选喜欢的主题色；关闭则使用澎湃蓝",
                        checked = preferences.monet,
                        onCheckedChange = { checked ->
                            tactile?.appToggle(checked)
                            onUpdate { it.copy(monet = checked) }
                        },
                    )
                    AnimatedVisibility(
                        visible = preferences.monet,
                        enter = enterSpec,
                        exit = exitSpec,
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            // Accent Swatch Picker Row (跟随壁纸 + 6 curated HyperOS/Acoustic hues)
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
                                        text = "主题强调色",
                                        color = scheme.onSurface,
                                        style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                                    )
                                    Text(
                                        text = HyperAccentSeeds.getOrNull(preferences.accentSeedIndex)?.first ?: "跟随壁纸",
                                        color = scheme.onSurfaceVariantSummary,
                                        style = MiuixTheme.textStyles.footnote1,
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    HyperAccentSeeds.forEachIndexed { index, (name, seedColor) ->
                                        val isSelected = preferences.accentSeedIndex == index
                                        AccentSwatchDot(
                                            label = name,
                                            seedColor = seedColor,
                                            selected = isSelected,
                                            onClick = {
                                                tactile?.tabSwitch()
                                                onUpdate { it.copy(accentSeedIndex = index) }
                                            },
                                        )
                                    }
                                }
                            }

                            OverlayDropdownPreference(
                                title = "配色风格",
                                summary = if (preferences.accentSeedIndex == 0) {
                                    "自选上方主题色后生效 · 当前跟随系统壁纸"
                                } else {
                                    "调整自选主题色的明暗与色彩饱和度"
                                },
                                items = paletteStyleLabels,
                                selectedIndex = styleIndex,
                                onSelectedIndexChange = { idx ->
                                    val next = paletteStyleValues.getOrElse(idx) { "tonal" }
                                    tactile?.tabSwitch()
                                    onUpdate { it.copy(paletteStyle = next) }
                                },
                            )
                        }
                    }
                }
            }

            item(key = "material_title") {
                Spacer(Modifier.height(12.dp))
                SmallTitle(text = "材质与动效")
            }

            item(key = "material_card") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    cornerRadius = 16.dp,
                ) {
                    SwitchPreference(
                        title = "减少动态效果",
                        summary = "关闭声场实时波纹与液态玻璃折射，更省电安静",
                        checked = preferences.reduceMotion,
                        onCheckedChange = { checked ->
                            tactile?.appToggle(checked)
                            onUpdate { it.copy(reduceMotion = checked) }
                        },
                    )
                    AnimatedVisibility(
                        visible = !preferences.reduceMotion,
                        enter = enterSpec,
                        exit = exitSpec,
                    ) {
                        OverlayDropdownPreference(
                            title = "液态玻璃质感",
                            items = glassIntensityLabels,
                            selectedIndex = preferences.glassIntensity.ordinal,
                            onSelectedIndexChange = { idx ->
                                val next = GlassIntensity.entries.getOrElse(idx) { GlassIntensity.STANDARD }
                                tactile?.tabSwitch()
                                onUpdate { it.copy(glassIntensity = next) }
                            },
                        )
                    }
                    SwitchPreference(
                        title = "预测性返回手势",
                        summary = "侧滑返回时保留系统原生的跟手缩放过渡",
                        checked = preferences.predictiveBack,
                        onCheckedChange = { checked ->
                            tactile?.appToggle(checked)
                            onUpdate { it.copy(predictiveBack = checked) }
                        },
                    )
                }
            }

            item(key = "tactile_title") {
                Spacer(Modifier.height(12.dp))
                SmallTitle(text = "触感体验")
            }

            item(key = "tactile_card") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    cornerRadius = 16.dp,
                ) {
                    SwitchPreference(
                        title = "应用内触感反馈",
                        summary = "点按开关、展开面板和轻触声场时提供线性马达回弹",
                        checked = preferences.hapticsEnabled,
                        onCheckedChange = { checked ->
                            tactile?.enabled = checked
                            if (checked) {
                                tactile?.appToggle(true)
                            }
                            onUpdate { it.copy(hapticsEnabled = checked) }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun AccentSwatchDot(
    label: String,
    seedColor: Color?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val ringColor = if (selected) scheme.onSurface else Color.Transparent
    val bgModifier = if (seedColor != null) {
        Modifier.background(seedColor, CircleShape)
    } else {
        Modifier.background(
            brush = Brush.sweepGradient(
                listOf(
                    Color(0xFF3482FF),
                    Color(0xFF22B563),
                    Color(0xFFFF9800),
                    Color(0xFFE91E63),
                    Color(0xFF7C4DFF),
                    Color(0xFF3482FF),
                ),
            ),
            shape = CircleShape,
        )
    }

    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .border(width = 2.dp, color = ringColor, shape = CircleShape)
            .padding(3.dp)
            .clip(CircleShape)
            .then(bgModifier)
            .semantics {
                role = Role.RadioButton
                this.selected = selected
            }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                imageVector = MiuixIcons.Basic.Check,
                contentDescription = "$label 已选中",
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        } else if (seedColor == null) {
            Icon(
                painter = painterResource(R.drawable.ic_palette),
                contentDescription = label,
                tint = Color.White,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@Serializable
private sealed interface AboutRoute : NavKey {
    @Serializable data object Overview : AboutRoute
    @Serializable data object Support : AboutRoute
    @Serializable data class Payment(val index: Int) : AboutRoute
}

@Composable
fun AboutBottomSheet(
    show: Boolean,
    preferences: AppearancePreferences,
    onOpenLink: (String) -> Unit,
    onOpenLicenses: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current
    val stack = rememberNavBackStack<AboutRoute>(AboutRoute.Overview)
    val names = listOf("微信支付", "微信赞赏", "支付宝")
    val icons = listOf(R.drawable.payment_wechat_pay, R.drawable.payment_wechat_reward, R.drawable.payment_alipay)
    val codes = listOf(R.drawable.donate_wechat_pay, R.drawable.donate_wechat, R.drawable.donate_alipay)
    val heightLimit = (LocalConfiguration.current.screenHeightDp * 0.76f).dp

    val transition = remember(preferences.reduceMotion, preferences.predictiveBack) {
        if (preferences.reduceMotion) {
            ImmediateNavTransition
        } else {
            navGraphicsTransition(
                opaqueDepth = 2f,
                motion = if (preferences.predictiveBack) NavMotion.Default else OrdinaryNavMotion,
            ) { scope ->
                val depth = scope.relativeDepth
                if (depth <= 0f) {
                    translationY = (-depth).coerceIn(0f, 1f) * scope.layoutSize.height
                } else {
                    val covered = depth.coerceIn(0f, 1f)
                    scaleX = 1f - 0.04f * covered
                    scaleY = scaleX
                    translationY = -12.dp.toPx() * covered
                    alpha = 1f - 0.08f * covered
                }
            }
        }
    }

    LaunchedEffect(show) {
        if (show) {
            while (stack.size > 1) stack.removeLastOrNull()
        }
    }

    fun back() {
        tactile?.tabSwitch()
        if (stack.size > 1) stack.removeLastOrNull() else onDismiss()
    }

    val title = when (val top = stack.lastOrNull()) {
        AboutRoute.Support -> "请作者喝杯咖啡"
        is AboutRoute.Payment -> names[top.index]
        else -> "关于 A2HHook Lite"
    }

    OverlayBottomSheet(
        show = show,
        title = title,
        startAction = {
            IconButton(onClick = ::back, modifier = Modifier.size(44.dp)) {
                Icon(
                    painter = painterResource(if (stack.size == 1) R.drawable.ic_x else R.drawable.ic_arrow_left),
                    contentDescription = if (stack.size == 1) "关闭关于" else "返回",
                    tint = scheme.onSurface,
                )
            }
        },
        onDismissRequest = onDismiss,
    ) {
        NavDisplay(
            backStack = stack,
            onBack = { if (stack.size > 1) stack.removeLastOrNull() },
            transition = transition,
            effects = NavDisplayEffects.None,
            modifier = Modifier
                .height(heightLimit)
                .fillMaxWidth()
                .padding(top = 8.dp),
        ) {
            entry<AboutRoute.Overview> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item("project") {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 20.dp,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Image(
                                    painter = painterResource(R.drawable.ic_launcher),
                                    contentDescription = null,
                                    modifier = Modifier.size(width = 84.dp, height = 74.dp),
                                )
                                Text(
                                    text = "A2HHook Lite",
                                    color = scheme.onSurface,
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "为 REDMI K80 至尊版打造的轻量原厂音乐触感伴侣",
                                    color = scheme.onSurfaceVariantSummary,
                                    fontSize = 13.sp,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    text = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                                    color = scheme.onTertiaryContainer,
                                    style = MiuixTheme.textStyles.footnote1.tabular().copy(fontWeight = FontWeight.SemiBold),
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(scheme.tertiaryContainer)
                                        .padding(horizontal = 14.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }

                    item("links") {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            AboutActionButton("项目地址", R.drawable.ic_github, Modifier.weight(1f)) {
                                tactile?.tabSwitch()
                                onOpenLink("https://github.com/bbbomb0/A2HHook")
                            }
                            AboutActionButton("交流 QQ 群", R.drawable.ic_qq, Modifier.weight(1f)) {
                                tactile?.tabSwitch()
                                onOpenLink("mqqapi://card/show_pslcard?src_type=internal&version=1&uin=778505328&card_type=group&source=qrcode")
                            }
                        }
                    }

                    item("support") {
                        AboutActionButton("赞赏支持", R.drawable.ic_heart, Modifier.fillMaxWidth(), primary = true) {
                            tactile?.tabSwitch()
                            stack.add(AboutRoute.Support)
                        }
                    }

                    item("author_and_licenses") {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 16.dp,
                        ) {
                            BasicComponent(
                                title = "作者",
                                summary = "酷安 @bb_bomb",
                                startAction = {
                                    Image(
                                        painter = painterResource(R.drawable.coolapk),
                                        contentDescription = null,
                                        modifier = Modifier.padding(end = 14.dp).size(26.dp),
                                    )
                                },
                                endActions = {
                                    Text(
                                        text = "© 2026",
                                        color = scheme.onSurfaceVariantActions,
                                        style = MiuixTheme.textStyles.footnote1.tabular(),
                                    )
                                },
                                onClick = {
                                    tactile?.tabSwitch()
                                    onOpenLink("https://www.coolapk.com/u/21330825")
                                },
                            )
                            ArrowPreference(
                                title = "开源许可",
                                summary = "GPL-3.0-or-later · 第三方组件与图标署名",
                                startAction = {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_file_text),
                                        contentDescription = null,
                                        tint = scheme.primary,
                                        modifier = Modifier.padding(end = 14.dp).size(21.dp),
                                    )
                                },
                                onClick = {
                                    tactile?.tabSwitch()
                                    onOpenLicenses()
                                },
                            )
                        }
                    }

                    item("footer") {
                        Text(
                            text = "无侵入直连原厂 CS40L26 线性马达 · 轻量专注，随声共振",
                            style = MiuixTheme.textStyles.footnote1,
                            color = scheme.onSurfaceVariantSummary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(4.dp),
                        )
                    }
                }
            }

            entry<AboutRoute.Support>(swipeDismiss = NavSwipeDirection.TopToBottom) {
                Card(
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 16.dp,
                ) {
                    Column(Modifier.padding(vertical = 8.dp)) {
                        names.forEachIndexed { index, name ->
                            ArrowPreference(
                                title = name,
                                startAction = {
                                    Image(
                                        painter = painterResource(icons[index]),
                                        contentDescription = null,
                                        modifier = Modifier.padding(end = 12.dp).size(34.dp),
                                    )
                                },
                                onClick = {
                                    tactile?.tabSwitch()
                                    stack.add(AboutRoute.Payment(index))
                                },
                            )
                        }
                        Text(
                            text = "感谢每一份支持 · 所有收款码均为本地离线图片",
                            style = MiuixTheme.textStyles.footnote1,
                            color = scheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        )
                    }
                }
            }

            entry<AboutRoute.Payment>(swipeDismiss = NavSwipeDirection.TopToBottom) { route ->
                Card(
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 16.dp,
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Image(
                            painter = painterResource(codes[route.index]),
                            contentDescription = "${names[route.index]}支持码",
                            modifier = Modifier.fillMaxWidth().weight(1f),
                        )
                        Text(
                            text = "打开对应 App 扫码即可 · 完全自愿支持",
                            style = MiuixTheme.textStyles.footnote1,
                            color = scheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
        BackHandler(enabled = show && !preferences.predictiveBack) { back() }
    }
}

@Composable
private fun AboutActionButton(
    label: String,
    iconRes: Int,
    modifier: Modifier,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val contentColor = if (primary) scheme.onPrimary else scheme.onSurface
    val bgColor = if (primary) scheme.primary else scheme.surfaceContainer
    Card(
        modifier = modifier,
        cornerRadius = 16.dp,
        pressFeedbackType = PressFeedbackType.Sink,
        showIndication = true,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(bgColor)
                .defaultMinSize(minHeight = 50.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(painterResource(iconRes), null, tint = contentColor, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(label, color = contentColor, style = MiuixTheme.textStyles.button)
        }
    }
}

@Immutable
private data class LicenseBlock(
    val heading: Int = 0,
    val text: String = "",
    val cells: List<Pair<String, String>> = emptyList(),
)

private val licenseDocuments = linkedMapOf(
    "组件与署名" to "THIRD_PARTY_NOTICES.txt",
    "项目 GPL" to "LICENSE.txt",
    "Apache 2.0" to "Apache-2.0.txt",
    "图标许可" to "Lucide.txt",
)

private fun parseLicenseBlocks(text: String, markdown: Boolean): List<LicenseBlock> {
    if (!markdown) {
        return text.split(Regex("\n\\s*\n"))
            .filter(String::isNotBlank)
            .map { LicenseBlock(text = it.trim()) }
    }
    val lines = text.lines()
    val result = mutableListOf<LicenseBlock>()
    var at = 0
    while (at < lines.size) {
        val line = lines[at].trim()
        when {
            line.isBlank() -> at++
            line.startsWith("#") -> {
                result += LicenseBlock(
                    heading = line.takeWhile { it == '#' }.length,
                    text = line.trimStart('#', ' '),
                )
                at++
            }
            line.startsWith('|') && at + 1 < lines.size && lines[at + 1].contains("---") -> {
                val headers = line.trim('|').split('|').map(String::trim)
                at += 2
                while (at < lines.size && lines[at].trim().startsWith('|')) {
                    val values = lines[at].trim().trim('|').split('|').map(String::trim)
                    result += LicenseBlock(cells = headers.zip(values))
                    at++
                }
            }
            else -> {
                val paragraph = mutableListOf<String>()
                while (at < lines.size && lines[at].isNotBlank() && !lines[at].trimStart().startsWith('#')) {
                    paragraph += lines[at++].trim()
                }
                result += LicenseBlock(text = paragraph.joinToString("\n"))
            }
        }
    }
    return result
}

@Composable
private fun noticeAnnotatedText(source: String): AnnotatedString {
    val accent = MiuixTheme.colorScheme.primary
    return remember(source, accent) {
        buildAnnotatedString {
            val pattern = Regex("\\[([^]]+)]\\((https://[^)]+)\\)|https://[^\\s；，|]+|\\*\\*([^*]+)\\*\\*|`([^`]+)`")
            var offset = 0
            for (match in pattern.findAll(source)) {
                append(source.substring(offset, match.range.first))
                when {
                    match.groupValues[1].isNotEmpty() -> withLink(LinkAnnotation.Url(match.groupValues[2])) {
                        withStyle(SpanStyle(color = accent)) { append(match.groupValues[1]) }
                    }
                    match.value.startsWith("https://") -> withLink(LinkAnnotation.Url(match.value.trimEnd('.', '；'))) {
                        withStyle(SpanStyle(color = accent)) { append(match.value) }
                    }
                    match.groupValues[3].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                        append(match.groupValues[3])
                    }
                    else -> append(match.groupValues[4])
                }
                offset = match.range.last + 1
            }
            append(source.substring(offset))
        }
    }
}

@Composable
fun OpenSourceLicensePage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current
    var selected by rememberSaveable { mutableStateOf(licenseDocuments.keys.first()) }
    val blocks by produceState<List<LicenseBlock>>(emptyList(), selected) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open(licenseDocuments.getValue(selected)).bufferedReader().use {
                    parseLicenseBlocks(it.readText(), selected == "组件与署名")
                }
            }.getOrDefault(emptyList())
        }
    }

    DetailScaffold(
        title = "开源许可",
        subtitle = selected,
        onBack = onBack,
    ) { padding, scrollBehavior ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .scrollEndHaptic()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 32.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item("doc_tabs") {
                Row(
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    licenseDocuments.keys.forEach { title ->
                        val isSelected = title == selected
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (isSelected) scheme.tertiaryContainer else scheme.surfaceContainer)
                                .clickable(role = Role.Tab) {
                                    tactile?.tabSwitch()
                                    selected = title
                                }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = title,
                                color = if (isSelected) scheme.onTertiaryContainer else scheme.onSurfaceVariantSummary,
                                style = MiuixTheme.textStyles.footnote1.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                            )
                        }
                    }
                }
            }
            items(blocks) { block ->
                when {
                    block.cells.isNotEmpty() -> Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        cornerRadius = 16.dp,
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            block.cells.forEachIndexed { index, (label, value) ->
                                if (index != 0) {
                                    Text(
                                        text = label,
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = scheme.onSurfaceVariantSummary,
                                    )
                                }
                                Text(
                                    text = noticeAnnotatedText(value),
                                    color = scheme.onSurface,
                                    style = if (index == 0) MiuixTheme.textStyles.title4 else MiuixTheme.textStyles.body2,
                                )
                            }
                        }
                    }
                    block.heading != 0 -> Text(
                        text = noticeAnnotatedText(block.text),
                        color = scheme.onSurface,
                        style = if (block.heading == 1) MiuixTheme.textStyles.title3 else MiuixTheme.textStyles.headline1,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    )
                    else -> Text(
                        text = noticeAnnotatedText(block.text),
                        color = scheme.onSurfaceVariantSummary,
                        style = MiuixTheme.textStyles.body2,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}
