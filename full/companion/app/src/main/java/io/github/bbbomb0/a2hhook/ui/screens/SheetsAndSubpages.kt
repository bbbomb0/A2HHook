// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bbbomb0.a2hhook.BuildConfig
import io.github.bbbomb0.a2hhook.R
import io.github.bbbomb0.a2hhook.cleanDisplayVersion
import io.github.bbbomb0.a2hhook.data.AppearancePreferences
import io.github.bbbomb0.a2hhook.ui.components.AcousticPressableCard
import io.github.bbbomb0.a2hhook.ui.components.ExpandableBody
import io.github.bbbomb0.a2hhook.ui.components.ExpandableChevron
import io.github.bbbomb0.a2hhook.ui.components.NonPredictiveBackGuard
import io.github.bbbomb0.a2hhook.ui.components.PredictiveBackPolicy
import io.github.bbbomb0.a2hhook.ui.components.SoftTonalBadge
import io.github.bbbomb0.a2hhook.ui.components.acousticCardRim
import io.github.bbbomb0.a2hhook.ui.components.tactileClickable
import io.github.bbbomb0.a2hhook.ui.glass.BlurredTopBar
import io.github.bbbomb0.a2hhook.ui.glass.LocalReduceMotion
import io.github.bbbomb0.a2hhook.ui.glass.rememberChromeBackdrop
import io.github.bbbomb0.a2hhook.ui.haptics.LocalTactileEngine
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import io.github.bbbomb0.a2hhook.ui.theme.ImmediateNavTransition
import io.github.bbbomb0.a2hhook.ui.theme.OrdinaryNavMotion
import io.github.bbbomb0.a2hhook.ui.theme.monoTabular
import io.github.bbbomb0.a2hhook.ui.theme.tabular
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.rememberNavBackStack
import top.yukonga.miuix.kmp.nav.transition.NavMotion
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.nav.transition.navGraphicsTransition
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@Composable
fun DetailScaffold(
    title: String,
    subtitle: String = "",
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (PaddingValues, ScrollBehavior) -> Unit,
) {
    val tactile = LocalTactileEngine.current
    val backdrop = rememberChromeBackdrop()
    val blurActive = backdrop != null
    val scrollBehavior = MiuixScrollBehavior()
    val barColor = if (blurActive) Color.Transparent else MiuixTheme.colorScheme.surface

    Scaffold(
        modifier = modifier,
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

internal data class CoolApkSupporter(
    val name: String,
    val coolapkUrl: String,
)

internal val CoolApkSupporters: List<CoolApkSupporter> = listOf(
    CoolApkSupporter(name = "叶MiManchi", coolapkUrl = "https://www.coolapk.com/u/31719171"),
    CoolApkSupporter(name = "三月未来可七", coolapkUrl = "https://www.coolapk.com/u/22949572"),
    CoolApkSupporter(name = "凡a心", coolapkUrl = "https://www.coolapk.com/u/12028269"),
)

@Serializable
private sealed interface AboutRoute : NavKey {
    @Serializable data object Overview : AboutRoute
    @Serializable data object Support : AboutRoute
    @Serializable data class Payment(val index: Int) : AboutRoute
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AboutBottomSheet(
    show: Boolean,
    preferences: AppearancePreferences,
    onOpenLink: (String) -> Unit,
    onOpenLicenses: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val semantic = AcousticTheme.colors
    val tactile = LocalTactileEngine.current
    val reduceMotion = LocalReduceMotion.current
    val stack = rememberNavBackStack<AboutRoute>(AboutRoute.Overview)
    val names = listOf("微信支付", "微信赞赏", "支付宝")
    val icons = listOf(R.drawable.payment_wechat_pay, R.drawable.payment_wechat_reward, R.drawable.payment_alipay)
    val codes = listOf(R.drawable.donate_wechat_pay, R.drawable.donate_wechat, R.drawable.donate_alipay)
    val heightLimit = (LocalConfiguration.current.screenHeightDp * 0.76f).dp
    val displayVersion = remember { cleanDisplayVersion(BuildConfig.VERSION_NAME) }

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
        else -> "关于 A2HHook"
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
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .acousticCardRim(20.dp),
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
                                        text = "A2H 音乐触感",
                                        color = scheme.onSurface,
                                        fontSize = 22.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "外放原厂直通 · 蓝牙/USB/后台隔离起振",
                                        color = scheme.onSurfaceVariantSummary,
                                        fontSize = 13.sp,
                                        textAlign = TextAlign.Center,
                                    )
                                    Text(
                                        text = "v$displayVersion (${BuildConfig.VERSION_CODE})",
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

                        item("supporters") {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .acousticCardRim(20.dp),
                                cornerRadius = 20.dp,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            Brush.horizontalGradient(
                                                listOf(
                                                    scheme.primary.copy(alpha = if (semantic.isDark) 0.12f else 0.07f),
                                                    scheme.tertiaryContainer.copy(alpha = if (semantic.isDark) 0.16f else 0.22f),
                                                    Color.Transparent,
                                                ),
                                            ),
                                        )
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .squircleSurface(
                                                    color = scheme.tertiaryContainer,
                                                    cornerRadius = 11.dp,
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_heart),
                                                contentDescription = null,
                                                tint = scheme.primary,
                                                modifier = Modifier.size(17.dp),
                                            )
                                        }
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(1.dp),
                                        ) {
                                            Text(
                                                text = "特别鸣谢 · 支持者",
                                                color = scheme.onSurface,
                                                style = MiuixTheme.textStyles.body2.copy(
                                                    fontSize = 14.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                ),
                                            )
                                            Text(
                                                text = "感谢在酷安发电支持的小伙伴 · 点击访问主页",
                                                color = scheme.onSurfaceVariantSummary,
                                                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.5.sp),
                                            )
                                        }
                                    }

                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        CoolApkSupporters.forEach { supporter ->
                                            Row(
                                                modifier = Modifier
                                                    .tactileClickable(pressedScale = 0.94f) {
                                                        tactile?.tabSwitch()
                                                        onOpenLink(supporter.coolapkUrl)
                                                    }
                                                    .clip(CircleShape)
                                                    .background(semantic.nestedWell)
                                                    .border(
                                                        width = 0.5.dp,
                                                        color = scheme.dividerLine,
                                                        shape = CircleShape,
                                                    )
                                                    .padding(horizontal = 11.dp, vertical = 7.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Image(
                                                    painter = painterResource(R.drawable.coolapk),
                                                    contentDescription = null,
                                                    modifier = Modifier
                                                        .size(15.dp)
                                                        .clip(CircleShape),
                                                )
                                                Text(
                                                    text = supporter.name,
                                                    color = scheme.onSurface,
                                                    style = MiuixTheme.textStyles.footnote1.copy(
                                                        fontSize = 12.5.sp,
                                                        fontWeight = FontWeight.Medium,
                                                    ),
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        item("author_and_licenses") {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .acousticCardRim(20.dp),
                                cornerRadius = 20.dp,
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
                                    summary = "${ThirdPartyComponents.size} 项组件署名 · GPL-3.0 · Apache-2.0 · MIT · Lucide",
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
                                text = "支持 v2 无损升级 · 通话零采集 · 音频不落盘",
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
                        cornerRadius = 20.dp,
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
                        cornerRadius = 20.dp,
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
        // Placed AFTER NavDisplay inside OverlayBottomSheet so LIFO priority suppresses BOTH
        // BottomSheetContentLayout AND nested NavDisplay predictive-back animations when OFF!
        NonPredictiveBackGuard(
            enabled = PredictiveBackPolicy.shouldGuardWithoutPreview(
                canPop = show,
                predictiveEnabled = preferences.predictiveBack,
                reduceMotion = reduceMotion,
            ),
            onBack = ::back,
        )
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
    AcousticPressableCard(
        modifier = modifier,
        cornerRadius = 16.dp,
        showIndication = true,
        withRim = false,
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

internal data class LicenseTabSpec(
    val title: String,
    val assetName: String,
    val spdxSummary: String,
)

internal val LicenseTabs = listOf(
    LicenseTabSpec("组件署名", "THIRD_PARTY_NOTICES.txt", "${ThirdPartyComponents.size} 项开源组件与硬件参考声明"),
    LicenseTabSpec("GPL-3.0", "LICENSE.txt", "GNU General Public License v3.0"),
    LicenseTabSpec("Apache", "Apache-2.0.txt", "Apache License, Version 2.0"),
    LicenseTabSpec("MIT", "MIT-MaterialKolor.txt", "MIT License (MaterialKolor)"),
    LicenseTabSpec("Lucide", "Lucide.txt", "ISC + MIT (115 Feather derived)"),
)

private data class LoadedLegalDoc(
    val rawText: String = "",
    val blocks: List<LegalBlock> = emptyList(),
    val verbatimChunks: List<String> = emptyList(),
    val loaded: Boolean = false,
)

private fun copyToClipboard(context: Context, label: String, text: String, toastMsg: String) {
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, toastMsg, Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun spdxBadgeColors(tone: SpdxTone): Pair<Color, Color> {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    return when (tone) {
        SpdxTone.GPL -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        SpdxTone.APACHE -> semantic.successContainer to semantic.success
        SpdxTone.PERMISSIVE -> semantic.infoContainer to semantic.info
        SpdxTone.KERNEL -> semantic.warningContainer to semantic.warning
    }
}

/**
 * Open-Source Licenses screen:
 * - Tab 0 (`组件署名`): 11 native Miuix attribution cards with SPDX pill, version chip, attribution,
 *   expandable notice details, copy link, one-tap repo jump, and pure-FOSS trademark & test-dependency notice.
 * - Tabs 1–4 (`GPL-3.0`, `Apache`, `MIT`, `Lucide`): Virtualized `LazyColumn` legal reader with lossless
 *   72-col soft-newline reflow, collapsible 115-icon Feather grid, copy action, and verbatim monospace toggle.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OpenSourceLicensePage(
    predictiveBackEnabled: Boolean,
    onOpenLink: (String) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MiuixTheme.colorScheme
    val semantic = AcousticTheme.colors
    val tactile = LocalTactileEngine.current
    val reduceMotion = LocalReduceMotion.current
    val displayVersion = remember { cleanDisplayVersion(BuildConfig.VERSION_NAME) }

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var verbatimMono by rememberSaveable { mutableStateOf(false) }
    var expandedComponentId by rememberSaveable { mutableStateOf<String?>(null) }
    var featherExpanded by rememberSaveable { mutableStateOf(false) }

    val listState = rememberLazyListState()
    LaunchedEffect(selectedTab) {
        listState.scrollToItem(0)
    }

    val activeSpec = LicenseTabs.getOrElse(selectedTab) { LicenseTabs.first() }

    val legalDoc by produceState(initialValue = LoadedLegalDoc(), selectedTab) {
        if (selectedTab == 0) {
            value = LoadedLegalDoc(loaded = true)
            return@produceState
        }
        value = LoadedLegalDoc(loaded = false)
        value = withContext(Dispatchers.IO) {
            val raw = runCatching {
                context.assets.open(activeSpec.assetName).bufferedReader().use { it.readText() }
            }.getOrDefault("无法读取许可文档 ${activeSpec.assetName}")
            LoadedLegalDoc(
                rawText = raw,
                blocks = parseLegalDocument(raw),
                verbatimChunks = parseVerbatimChunks(raw, linesPerChunk = 24),
                loaded = true,
            )
        }
    }

    // When predictiveBack == ON: yields to root NavDisplay native HyperOS peel-reveal back gesture!
    // When predictiveBack == OFF (or reduceMotion): LIFO guard absorbs edge swipe with ZERO preview animation.
    DetailScaffold(
        title = "开源许可",
        subtitle = "A2HHook v$displayVersion",
        onBack = onBack,
    ) { padding, scrollBehavior ->
        NonPredictiveBackGuard(
            enabled = PredictiveBackPolicy.shouldGuardWithoutPreview(
                canPop = true,
                predictiveEnabled = predictiveBackEnabled,
                reduceMotion = reduceMotion,
            ),
            onBack = onBack,
        )
        Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.TopCenter,
            ) {
                SelectionContainer {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .widthIn(max = 680.dp)
                            .fillMaxSize()
                            .navigationBarsPadding()
                            .scrollEndHaptic()
                            .overScrollVertical()
                            .nestedScroll(scrollBehavior.nestedScrollConnection),
                        contentPadding = PaddingValues(
                            top = padding.calculateTopPadding() + 4.dp,
                            bottom = padding.calculateBottomPadding() + 36.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        item(key = "license_tabs") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                            ) {
                                TabRowWithContour(
                                    tabs = LicenseTabs.map { it.title },
                                    selectedTabIndex = selectedTab,
                                    onTabSelected = { idx ->
                                        tactile?.tabSwitch()
                                        selectedTab = idx
                                    },
                                )
                            }
                        }

                        if (selectedTab == 0) {
                            // Project license summary banner card
                            item(key = "notices_intro") {
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                                        .acousticCardRim(20.dp),
                                    cornerRadius = 20.dp,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .squircleSurface(
                                                    color = scheme.tertiaryContainer,
                                                    cornerRadius = 12.dp,
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_file_text),
                                                contentDescription = null,
                                                tint = scheme.onTertiaryContainer,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = "开放源代码与第三方署名",
                                                color = scheme.onSurface,
                                                style = MiuixTheme.textStyles.body2.copy(
                                                    fontSize = 15.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                ),
                                            )
                                            Text(
                                                text = "原创代码按 GPL-3.0-or-later 开源，内置全部许可全文，100% 离线可读。",
                                                color = scheme.onSurfaceVariantSummary,
                                                style = MiuixTheme.textStyles.footnote1.copy(lineHeight = 17.sp),
                                            )
                                        }
                                    }
                                }
                            }

                            item(key = "notices_section_title") {
                                SmallTitle(text = "组件署名 · ${ThirdPartyComponents.size} 项")
                            }

                            items(
                                items = ThirdPartyComponents,
                                key = { "comp_${it.id}" },
                            ) { component ->
                                val isExpanded = expandedComponentId == component.id
                                val (spdxBg, spdxFg) = spdxBadgeColors(component.spdxTone)

                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                                        .acousticCardRim(20.dp),
                                    cornerRadius = 20.dp,
                                    pressFeedbackType = PressFeedbackType.None,
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(role = Role.Button) {
                                                tactile?.tabSwitch()
                                                expandedComponentId = if (isExpanded) null else component.id
                                            }
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        // Row 1: Component Name + SPDX badge
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = component.name,
                                                color = scheme.onSurface,
                                                style = MiuixTheme.textStyles.body2.copy(
                                                    fontSize = 15.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                ),
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            SoftTonalBadge(
                                                text = component.spdx,
                                                containerColor = spdxBg,
                                                contentColor = spdxFg,
                                            )
                                        }

                                        // Row 2: Monospace version chip + copyright attribution
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(5.dp),
                                            itemVerticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .squircleSurface(
                                                        color = semantic.nestedWell,
                                                        cornerRadius = 7.dp,
                                                    )
                                                    .padding(horizontal = 7.dp, vertical = 3.dp),
                                            ) {
                                                Text(
                                                    text = component.versionChip,
                                                    color = scheme.onSurfaceVariantSummary,
                                                    style = MiuixTheme.textStyles.footnote1.monoTabular().copy(
                                                        fontSize = 10.5.sp,
                                                        fontWeight = FontWeight.Medium,
                                                    ),
                                                )
                                            }
                                            Text(
                                                text = component.attribution,
                                                color = scheme.onSurfaceVariantActions,
                                                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.5.sp),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }

                                        // Row 3: Concise Chinese description + expand indicator
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.Bottom,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = component.summary,
                                                color = scheme.onSurfaceVariantSummary,
                                                style = MiuixTheme.textStyles.footnote1.copy(
                                                    fontSize = 12.5.sp,
                                                    lineHeight = 18.sp,
                                                ),
                                                modifier = Modifier.weight(1f),
                                            )
                                            ExpandableChevron(
                                                expanded = isExpanded,
                                                contentDescription = if (isExpanded) "收起详情" else "展开详情",
                                            )
                                        }
                                    }

                                    ExpandableBody(visible = isExpanded, showDivider = true) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp, vertical = 12.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Text(
                                                text = component.noticeDetail,
                                                color = scheme.onSurfaceVariantSummary,
                                                style = MiuixTheme.textStyles.footnote1.copy(
                                                    fontSize = 12.sp,
                                                    lineHeight = 18.5.sp,
                                                ),
                                            )
                                            Text(
                                                text = component.repoUrl,
                                                color = scheme.primary,
                                                style = MiuixTheme.textStyles.footnote1.monoTabular().copy(fontSize = 11.sp),
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                LicenseActionChip(
                                                    label = "打开仓库",
                                                    iconRes = R.drawable.ic_github,
                                                    containerColor = scheme.tertiaryContainer,
                                                    contentColor = scheme.onTertiaryContainer,
                                                    onClick = {
                                                        tactile?.tabSwitch()
                                                        onOpenLink(component.repoUrl)
                                                    },
                                                )
                                                LicenseActionChip(
                                                    label = "复制链接",
                                                    iconRes = R.drawable.ic_copy,
                                                    containerColor = semantic.nestedWell,
                                                    contentColor = scheme.onSurface,
                                                    onClick = {
                                                        tactile?.tabSwitch()
                                                        copyToClipboard(
                                                            context = context,
                                                            label = component.name,
                                                            text = component.repoUrl,
                                                            toastMsg = "已复制 ${component.name} 链接",
                                                        )
                                                    },
                                                )
                                                component.linkedTabIndex?.let { tabIdx ->
                                                    LicenseActionChip(
                                                        label = "阅读 ${LicenseTabs[tabIdx].title}",
                                                        iconRes = R.drawable.ic_file_text,
                                                        containerColor = semantic.nestedWell,
                                                        contentColor = scheme.onSurface,
                                                        onClick = {
                                                            tactile?.tabSwitch()
                                                            selectedTab = tabIdx
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            item(key = "assets_trademarks_title") {
                                Spacer(Modifier.height(4.dp))
                                SmallTitle(text = "商标与测试依赖声明")
                            }

                            item(key = "assets_trademarks_card") {
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp)
                                        .acousticCardRim(20.dp),
                                    cornerRadius = 20.dp,
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(7.dp),
                                    ) {
                                        ComplianceBullet("100% 纯开源分发：本模块 ZIP 与伴侣 APK 不内置任何非开源壁纸或专有二进制依赖；自定义背景图仅由用户在设备本地相册自选并保存于应用私有目录。")
                                        ComplianceBullet("JUnit 4.13.2（EPL-1.0）与 Hamcrest Core 1.3（BSD-3-Clause）仅用于主机 JVM 单元测试（testImplementation），零字节进入 APK 或模块包。")
                                        ComplianceBullet("GitHub、QQ、酷安（CoolApk）、微信支付、支付宝图标归各自权利人所有（仅作指示性链接展示），赞赏收款码为作者个人静态图片，均不包含在 GPL-3.0-or-later 许可内。")
                                    }
                                }
                            }

                            item(key = "compliance_title") {
                                Spacer(Modifier.height(4.dp))
                                SmallTitle(text = "合规与架构说明")
                            }

                            item(key = "compliance_card") {
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp)
                                        .acousticCardRim(20.dp),
                                    cornerRadius = 20.dp,
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(7.dp),
                                    ) {
                                        ComplianceBullet("纯用户态双路径架构（Path 1 原厂直通 + Path 2 隔离 TDM Slot 2-3）。")
                                        ComplianceBullet("默认构建不含 Dobby、Zygisk 注入库或闭源研究库，无 system/vendor 挂载覆盖。")
                                        ComplianceBullet("100% 离线构建与运行，零遥测上报；通话/语音硬阻断零采集，PCM 绝不落盘。")
                                    }
                                }
                            }
                        } else {
                            // Virtualized legal document viewer (GPL-3.0 / Apache-2.0 / Lucide)
                            item(key = "legal_toolbar") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 16.dp, end = 12.dp, top = 2.dp, bottom = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = activeSpec.assetName,
                                            color = scheme.onBackgroundVariant,
                                            style = MiuixTheme.textStyles.footnote1.monoTabular().copy(
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = activeSpec.spdxSummary,
                                            color = scheme.onSurfaceVariantActions,
                                            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 11.sp),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .tactileClickable(pressedScale = 0.94f) {
                                                tactile?.tabSwitch()
                                                verbatimMono = !verbatimMono
                                            }
                                            .clip(CircleShape)
                                            .background(if (verbatimMono) scheme.tertiaryContainer else scheme.surfaceContainer)
                                            .padding(horizontal = 11.dp, vertical = 6.dp),
                                    ) {
                                        Text(
                                            text = if (verbatimMono) "排版阅读" else "原文等宽",
                                            color = if (verbatimMono) scheme.onTertiaryContainer else scheme.onSurfaceVariantSummary,
                                            style = MiuixTheme.textStyles.footnote1.copy(
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .tactileClickable(enabled = legalDoc.rawText.isNotEmpty(), pressedScale = 0.92f) {
                                                tactile?.tabSwitch()
                                                copyToClipboard(
                                                    context = context,
                                                    label = activeSpec.assetName,
                                                    text = legalDoc.rawText,
                                                    toastMsg = "已复制 ${activeSpec.title} 全文",
                                                )
                                            }
                                            .clip(CircleShape)
                                            .background(scheme.surfaceContainer),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_copy),
                                            contentDescription = "复制全文",
                                            tint = scheme.onSurfaceVariantSummary,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }
                            }

                            if (!legalDoc.loaded) {
                                item(key = "legal_loading") {
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp)
                                            .acousticCardRim(20.dp),
                                        cornerRadius = 20.dp,
                                    ) {
                                        Text(
                                            text = "正在加载许可全文…",
                                            color = scheme.onSurfaceVariantSummary,
                                            style = MiuixTheme.textStyles.body2,
                                            modifier = Modifier.padding(20.dp),
                                        )
                                    }
                                }
                            } else if (verbatimMono) {
                                val chunks = legalDoc.verbatimChunks
                                val lastIdx = chunks.lastIndex
                                itemsIndexed(
                                    items = chunks,
                                    key = { idx, _ -> "mono_${selectedTab}_$idx" },
                                    contentType = { _, _ -> "mono_chunk" },
                                ) { idx, chunk ->
                                    val shape = RoundedCornerShape(
                                        topStart = if (idx == 0) 20.dp else 0.dp,
                                        topEnd = if (idx == 0) 20.dp else 0.dp,
                                        bottomStart = if (idx == lastIdx) 20.dp else 0.dp,
                                        bottomEnd = if (idx == lastIdx) 20.dp else 0.dp,
                                    )
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp)
                                            .clip(shape)
                                            .background(scheme.surfaceContainer)
                                            .horizontalScroll(rememberScrollState())
                                            .padding(
                                                start = 14.dp,
                                                end = 14.dp,
                                                top = if (idx == 0) 16.dp else 0.dp,
                                                bottom = if (idx == lastIdx) 16.dp else 0.dp,
                                            ),
                                    ) {
                                        Text(
                                            text = chunk,
                                            color = scheme.onSurfaceVariantSummary,
                                            style = MiuixTheme.textStyles.footnote1.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 10.5.sp,
                                                lineHeight = 16.sp,
                                            ),
                                            softWrap = false,
                                        )
                                    }
                                }
                            } else {
                                val blocks = legalDoc.blocks
                                val lastIdx = blocks.lastIndex
                                itemsIndexed(
                                    items = blocks,
                                    key = { idx, block -> "blk_${selectedTab}_${idx}_${block.kind.ordinal}" },
                                    contentType = { _, block -> block.kind },
                                ) { idx, block ->
                                    val shape = RoundedCornerShape(
                                        topStart = if (idx == 0) 20.dp else 0.dp,
                                        topEnd = if (idx == 0) 20.dp else 0.dp,
                                        bottomStart = if (idx == lastIdx) 20.dp else 0.dp,
                                        bottomEnd = if (idx == lastIdx) 20.dp else 0.dp,
                                    )
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp)
                                            .clip(shape)
                                            .background(scheme.surfaceContainer)
                                            .padding(
                                                start = 16.dp,
                                                end = 16.dp,
                                                top = when {
                                                    idx == 0 -> 20.dp
                                                    block.kind == LegalBlockKind.SECTION_HEADING -> 16.dp
                                                    block.kind == LegalBlockKind.TITLE -> 14.dp
                                                    else -> 5.dp
                                                },
                                                bottom = when {
                                                    idx == lastIdx -> 20.dp
                                                    block.kind == LegalBlockKind.TITLE -> 10.dp
                                                    block.kind == LegalBlockKind.SECTION_HEADING -> 4.dp
                                                    else -> 6.dp
                                                },
                                            ),
                                    ) {
                                        LegalBlockContent(
                                            block = block,
                                            listExpanded = featherExpanded,
                                            onToggleList = {
                                                tactile?.tabSwitch()
                                                featherExpanded = !featherExpanded
                                            },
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LegalBlockContent(
    block: LegalBlock,
    listExpanded: Boolean,
    onToggleList: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val semantic = AcousticTheme.colors

    when (block.kind) {
        LegalBlockKind.TITLE -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = block.text,
                    color = scheme.onSurface,
                    style = MiuixTheme.textStyles.headline1.copy(
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 22.sp,
                    ),
                    textAlign = TextAlign.Center,
                )
                if (block.secondaryText.isNotEmpty()) {
                    Text(
                        text = block.secondaryText,
                        color = scheme.onSurfaceVariantSummary,
                        style = MiuixTheme.textStyles.footnote1.copy(
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                        ),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        LegalBlockKind.SECTION_HEADING -> {
            Text(
                text = block.text,
                color = scheme.onSurface,
                style = MiuixTheme.textStyles.body2.copy(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 20.sp,
                ),
            )
        }
        LegalBlockKind.SUB_CLAUSE -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = block.label,
                    color = scheme.primary,
                    style = MiuixTheme.textStyles.footnote1.monoTabular().copy(
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 20.5.sp,
                    ),
                )
                Text(
                    text = block.text,
                    color = scheme.onSurfaceVariantSummary,
                    style = MiuixTheme.textStyles.body2.copy(
                        fontSize = 13.sp,
                        lineHeight = 20.5.sp,
                    ),
                    modifier = Modifier.weight(1f),
                )
            }
        }
        LegalBlockKind.DISCLAIMER -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .squircleSurface(color = semantic.nestedWell, cornerRadius = 12.dp)
                    .padding(horizontal = 13.dp, vertical = 11.dp),
            ) {
                Text(
                    text = block.text,
                    color = scheme.onSurfaceVariantSummary,
                    style = MiuixTheme.textStyles.footnote1.copy(
                        fontSize = 11.8.sp,
                        lineHeight = 18.5.sp,
                    ),
                )
            }
        }
        LegalBlockKind.CODE_BOILERPLATE -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .squircleSurface(color = semantic.nestedWell, cornerRadius = 11.dp)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = block.text,
                    color = scheme.onSurfaceVariantSummary,
                    style = MiuixTheme.textStyles.footnote1.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 17.sp,
                    ),
                    softWrap = false,
                )
            }
        }
        LegalBlockKind.COLLAPSIBLE_LIST -> {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .squircleSurface(color = semantic.nestedWell, cornerRadius = 12.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClick = onToggleList)
                        .padding(horizontal = 13.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = block.label,
                        color = scheme.onSurface,
                        style = MiuixTheme.textStyles.footnote1.copy(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    ExpandableChevron(
                        expanded = listExpanded,
                        contentDescription = if (listExpanded) "收起图标列表" else "展开图标列表",
                    )
                }
                ExpandableBody(visible = listExpanded, showDivider = true, dividerHorizontalPadding = 12.dp) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        block.items.forEach { iconName ->
                            Box(
                                modifier = Modifier
                                    .squircleSurface(color = scheme.surfaceContainer, cornerRadius = 6.dp)
                                    .padding(horizontal = 6.dp, vertical = 2.5.dp),
                            ) {
                                Text(
                                    text = iconName,
                                    color = scheme.onSurfaceVariantSummary,
                                    style = MiuixTheme.textStyles.footnote1.monoTabular().copy(fontSize = 10.5.sp),
                                )
                            }
                        }
                    }
                }
            }
        }
        LegalBlockKind.DIVIDER -> {
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                thickness = 0.75.dp,
                color = scheme.dividerLine,
            )
        }
        LegalBlockKind.PROSE -> {
            Text(
                text = block.text,
                color = scheme.onSurfaceVariantSummary,
                style = MiuixTheme.textStyles.body2.copy(
                    fontSize = 13.sp,
                    lineHeight = 20.5.sp,
                ),
            )
        }
    }
}

@Composable
private fun LicenseActionChip(
    label: String,
    iconRes: Int,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .tactileClickable(pressedScale = 0.94f, onClick = onClick)
            .clip(CircleShape)
            .background(containerColor)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(13.dp),
        )
        Text(
            text = label,
            color = contentColor,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun ComplianceBullet(text: String) {
    val scheme = MiuixTheme.colorScheme
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 7.dp)
                .size(5.dp)
                .clip(CircleShape)
                .background(scheme.primary),
        )
        Text(
            text = text,
            color = scheme.onSurfaceVariantSummary,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 12.5.sp,
                lineHeight = 18.5.sp,
            ),
            modifier = Modifier.weight(1f),
        )
    }
}
