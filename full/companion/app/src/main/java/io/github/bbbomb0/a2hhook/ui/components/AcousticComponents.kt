// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bbbomb0.a2hhook.LEGACY_FULL_SUFFIX_REGEX
import io.github.bbbomb0.a2hhook.R
import io.github.bbbomb0.a2hhook.data.A2hModes
import io.github.bbbomb0.a2hhook.data.A2hUiState
import io.github.bbbomb0.a2hhook.data.AppCatalog
import io.github.bbbomb0.a2hhook.data.BannerNotice
import io.github.bbbomb0.a2hhook.data.BannerTone
import io.github.bbbomb0.a2hhook.data.ConnectionStatus
import io.github.bbbomb0.a2hhook.data.HardwareBadgeTone
import io.github.bbbomb0.a2hhook.data.IsolationTriState
import io.github.bbbomb0.a2hhook.data.LocalAppCatalogEpoch
import io.github.bbbomb0.a2hhook.data.MainTab
import io.github.bbbomb0.a2hhook.data.StagedUpgradeState
import io.github.bbbomb0.a2hhook.data.SyncStates
import io.github.bbbomb0.a2hhook.data.TelemetryHonesty
import io.github.bbbomb0.a2hhook.ui.glass.LocalReduceMotion
import io.github.bbbomb0.a2hhook.ui.haptics.LocalTactileEngine
import io.github.bbbomb0.a2hhook.ui.theme.AcousticMotion
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import io.github.bbbomb0.a2hhook.ui.theme.tabular
import top.yukonga.miuix.kmp.anim.folmeSpring
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardColors
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import kotlin.math.roundToInt

/**
 * Subtle HyperOS tactile press scale for chips and tonal action buttons.
 * Respects `LocalReduceMotion` (no-op when disabled) and costs zero CPU while idle.
 */
fun Modifier.tactileClickable(
    enabled: Boolean = true,
    role: Role? = Role.Button,
    pressedScale: Float = 0.96f,
    onClick: () -> Unit,
): Modifier = composed {
    val reduceMotion = LocalReduceMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reduceMotion) pressedScale else 1f,
        animationSpec = if (reduceMotion) snap() else folmeSpring(damping = 0.72f, response = 0.22f),
        label = "tactile_press_scale",
    )
    this
        .graphicsLayer {
            if (scale != 1f) {
                scaleX = scale
                scaleY = scale
            }
        }
        .clickable(
            enabled = enabled,
            interactionSource = interaction,
            indication = null,
            role = role,
            onClick = onClick,
        )
}

@Composable
fun isolationColors(state: IsolationTriState): Pair<Color, Color> {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    return when (state) {
        IsolationTriState.PASS -> semantic.successContainer to semantic.success
        IsolationTriState.STANDBY -> semantic.chipNeutralBg to scheme.onSurfaceVariantSummary
        IsolationTriState.FAIL -> semantic.errorContainer to semantic.error
    }
}

@Composable
fun hardwareToneColor(tone: HardwareBadgeTone): Color {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    return when (tone) {
        HardwareBadgeTone.LIVE -> semantic.success
        HardwareBadgeTone.NEUTRAL -> scheme.onSurfaceVariantSummary
        HardwareBadgeTone.WARNING -> semantic.warning
        HardwareBadgeTone.ERROR -> semantic.error
    }
}

@Composable
fun ExpandableChevron(
    expanded: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = MiuixTheme.colorScheme.onSurfaceVariantActions,
    contentDescription: String? = null,
) {
    val reduceMotion = LocalReduceMotion.current
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = if (reduceMotion) snap() else folmeSpring(damping = 0.82f, response = 0.28f),
        label = "expandable_chevron_rotation",
    )
    Box(
        modifier = modifier.size(20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = MiuixIcons.Basic.ArrowRight,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier
                .size(width = 10.dp, height = 16.dp)
                .graphicsLayer { rotationZ = rotation },
        )
    }
}

@Composable
fun ExpandableBody(
    visible: Boolean,
    modifier: Modifier = Modifier,
    showDivider: Boolean = true,
    dividerHorizontalPadding: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduceMotion = LocalReduceMotion.current
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = if (reduceMotion) {
            EnterTransition.None
        } else {
            expandVertically(
                animationSpec = folmeSpring(damping = 0.94f, response = 0.34f),
                expandFrom = Alignment.Top,
            ) + fadeIn(animationSpec = tween(160))
        },
        exit = if (reduceMotion) {
            ExitTransition.None
        } else {
            shrinkVertically(
                animationSpec = folmeSpring(damping = 0.96f, response = 0.26f),
                shrinkTowards = Alignment.Top,
            ) + fadeOut(animationSpec = tween(110))
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (showDivider) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = dividerHorizontalPadding),
                    thickness = 0.75.dp,
                    color = MiuixTheme.colorScheme.dividerLine,
                )
            }
            content()
        }
    }
}

/**
 * Unified frosted card surface colors: opaque elevated surface normally, gently translucent
 * when a custom background image is active so wallpaper & bokeh glow through cleanly while
 * modal dialogs/dropdowns stay 100% opaque.
 */
@Composable
fun acousticCardColors(
    color: Color = AcousticTheme.colors.cardSurface,
): CardColors = CardDefaults.defaultColors(color = color)

/**
 * Precision `0.5.dp` card rim:
 * - True OLED Dark (`#000000` -> `#16171B`): subtle top-lit vertical specular bevel (`White@14% -> White@3%`)
 *   for flagship physical elevation depth without harsh boxes.
 * - Pure Light (`#F4F5F8` -> `#FFFFFF`): whisper-light `Black@4.5%` hairline keeping porcelain cards crisp.
 * - Active custom wallpaper: stronger translucent frost rim preserving card separation over vivid photos.
 */
fun Modifier.acousticCardRim(
    cornerRadius: Dp = 20.dp,
): Modifier = composed {
    val semantic = AcousticTheme.colors
    val rim = semantic.cardHairline
    if (rim.alpha <= 0.001f) {
        this
    } else if (semantic.isDark) {
        val topAlpha = if (semantic.customBgActive) 0.24f else 0.13f
        val midAlpha = if (semantic.customBgActive) 0.13f else 0.055f
        val botAlpha = if (semantic.customBgActive) 0.08f else 0.025f
        val brush = remember(semantic.customBgActive) {
            Brush.verticalGradient(
                0.0f to Color.White.copy(alpha = topAlpha),
                0.42f to Color.White.copy(alpha = midAlpha),
                1.0f to Color.White.copy(alpha = botAlpha),
            )
        }
        this.border(width = 0.5.dp, brush = brush, shape = RoundedCornerShape(cornerRadius))
    } else {
        this.border(width = 0.5.dp, color = rim, shape = RoundedCornerShape(cornerRadius))
    }
}

/**
 * Retains the last non-null selection/model during an `AnimatedVisibility` exit transition so
 * `shrinkVertically + fadeOut` always animates smoothly instead of snapping to 0 dp on Frame 1.
 */
internal fun <T> retainedDisplayValue(current: T?, previous: T?): T? = current ?: previous

/**
 * Unified pressable card that applies press scale OUTSIDE `.acousticCardRim(...)`, card fill,
 * ripple indication, and content inside ONE single `graphicsLayer` — permanently eliminating
 * frozen detached card borders during press (Bug 7).
 */
@Composable
fun AcousticPressableCard(
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    colors: CardColors = acousticCardColors(),
    pressedScale: Float = 0.96f,
    showIndication: Boolean = onClick != null,
    fillMaxWidth: Boolean = true,
    withRim: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduceMotion = LocalReduceMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && onClick != null && !reduceMotion) pressedScale else 1f,
        animationSpec = if (reduceMotion) snap() else folmeSpring(damping = 0.72f, response = 0.22f),
        label = "pressable_card_scale",
    )
    val indication = if (showIndication && onClick != null) LocalIndication.current else null
    val clickableMod = if (onClick != null) {
        Modifier.clickable(
            interactionSource = interaction,
            indication = indication,
            role = Role.Button,
            onClick = onClick,
        )
    } else {
        Modifier
    }

    Card(
        modifier = modifier
            .graphicsLayer {
                if (scale != 1f) {
                    scaleX = scale
                    scaleY = scale
                }
            }
            .then(if (withRim) Modifier.acousticCardRim(cornerRadius) else Modifier),
        cornerRadius = cornerRadius,
        colors = colors,
        pressFeedbackType = PressFeedbackType.None,
    ) {
        Column(
            modifier = (if (fillMaxWidth) Modifier.fillMaxWidth() else Modifier).then(clickableMod),
            content = content,
        )
    }
}

/**
 * Luminance-aware section header:
 * - Solid canvas: native Miuix `SmallTitle` for clean minimal breathing room.
 * - Active custom background: subtle frosted micro-pill guaranteeing >= 6:1 legibility over
 *   both dark anime stripes AND bright pastel wallpaper regions!
 */
@Composable
fun AcousticSectionTitle(
    text: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme

    if (!semantic.customBgActive && trailing == null && onClick == null) {
        SmallTitle(text = text, modifier = modifier)
        return
    }

    val pillFill = scheme.surfaceContainer.copy(
        alpha = (semantic.cardSurface.alpha * 0.96f).coerceIn(0.70f, 0.92f),
    )
    val rimColor = semantic.cardHairline

    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(
                start = if (semantic.customBgActive) 14.dp else 28.dp,
                end = if (semantic.customBgActive) 14.dp else 20.dp,
                top = if (semantic.customBgActive) 10.dp else 8.dp,
                bottom = 6.dp,
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (semantic.customBgActive) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(pillFill)
                    .then(
                        if (rimColor.alpha > 0.001f) {
                            Modifier.border(width = 0.5.dp, color = rimColor, shape = CircleShape)
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 11.dp, vertical = 4.dp),
            ) {
                Text(
                    text = text,
                    color = scheme.onSurface.copy(alpha = 0.90f),
                    style = MiuixTheme.textStyles.footnote1.tabular().copy(
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Text(
                text = text,
                color = scheme.onBackgroundVariant,
                style = MiuixTheme.textStyles.subtitle.tabular(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (trailing != null) {
            if (semantic.customBgActive) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(pillFill)
                        .then(
                            if (rimColor.alpha > 0.001f) {
                                Modifier.border(width = 0.5.dp, color = rimColor, shape = CircleShape)
                            } else {
                                Modifier
                            },
                        )
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                ) {
                    trailing()
                }
            } else {
                trailing()
            }
        }
    }
}

@Composable
fun ExpandableCardSection(
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    header: @Composable (expanded: Boolean, onHeaderClick: () -> Unit) -> Unit,
    expandedContent: @Composable ColumnScope.() -> Unit,
) {
    val tactile = LocalTactileEngine.current
    val handleToggle: () -> Unit = {
        tactile?.tabSwitch()
        onToggle()
    }
    Card(
        modifier = modifier
            .fillMaxWidth()
            .acousticCardRim(cornerRadius),
        cornerRadius = cornerRadius,
        colors = acousticCardColors(),
        pressFeedbackType = PressFeedbackType.None,
    ) {
        header(expanded, handleToggle)
        ExpandableBody(visible = expanded, showDivider = true) {
            expandedContent()
        }
    }
}

@Composable
fun SoftTonalBadge(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    showDot: Boolean = false,
    dotAlpha: Float = 1f,
) {
    val animatedBg by animateColorAsState(
        targetValue = containerColor,
        animationSpec = AcousticMotion.fastEffects(),
        label = "badge_bg",
    )
    val animatedFg by animateColorAsState(
        targetValue = contentColor,
        animationSpec = AcousticMotion.fastEffects(),
        label = "badge_fg",
    )
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(animatedBg)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (showDot) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .graphicsLayer { alpha = dotAlpha }
                    .clip(CircleShape)
                    .background(animatedFg),
            )
        }
        Text(
            text = text,
            color = animatedFg,
            style = MiuixTheme.textStyles.footnote1.tabular().copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Prominent top banner displayed during the KernelSU/Magisk pre-reboot staging window
 * (`CONTRACT_V3_FULL` Section 2.3 Stage B). Non-dismissible while Lite v2 is still live.
 */
@Composable
fun PreRebootStagedBanner(
    staged: StagedUpgradeState,
    modifier: Modifier = Modifier,
) {
    if (!staged.isPreRebootStaged) return
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val runningLabel = staged.runningDaemonVersion
        .replace(LEGACY_FULL_SUFFIX_REGEX, "")
        .ifBlank { "v2" }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(color = semantic.warningContainer, cornerRadius = 16.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_shield_alert),
            contentDescription = null,
            tint = semantic.warning,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(19.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = "v3 更新已暂存，重启手机生效",
                color = scheme.onSurface,
                style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
            )
            Text(
                text = "当前仍是旧版 ($runningLabel) 当班，已锁只读防改坏配置。",
                color = scheme.onSurfaceVariantSummary,
                style = MiuixTheme.textStyles.footnote1,
            )
        }
    }
}

/**
 * Permanent index-0 `LazyColumn` sentinel (`item(key = "top_banners_anchor")`) so dynamically
 * shown banners ALWAYS expand downward below `contentPadding.top` and NEVER overlap the
 * expanded `TopAppBar` large title (`design_and_research_r2.md` §6.1).
 */
@Composable
fun TopBannersAnchor(
    staged: StagedUpgradeState,
    banner: BannerNotice?,
    currentTab: MainTab,
    onDismissBanner: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visibleBanner = banner?.takeIf { it.isVisibleOn(currentTab) }
    val showStaged = staged.isPreRebootStaged
    Column(modifier = modifier.fillMaxWidth()) {
        if (showStaged) {
            PreRebootStagedBanner(
                staged = staged,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            )
        }
        StatusNoticeBanner(
            banner = visibleBanner,
            onDismiss = onDismissBanner,
            bottomSpacing = 12.dp,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

@Composable
fun LiveSyncPill(
    uiState: A2hUiState,
    isActivePage: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val reduceMotion = LocalReduceMotion.current
    val snap = uiState.snapshot

    val isLive = TelemetryHonesty.isPath2Live(snap) || TelemetryHonesty.isSpeakerStockA2hLive(snap)

    val (dotColor, bgColor, label, pulsing) = when {
        uiState.isPreRebootLocked ->
            Quad(semantic.warning, semantic.warningContainer, "待重启", false)
        uiState.connection == ConnectionStatus.CONNECTING && snap == null ->
            Quad(semantic.warning, semantic.warningContainer, "连引擎", true)
        uiState.connection != ConnectionStatus.CONNECTED && snap == null ->
            Quad(semantic.error, semantic.errorContainer, "失联", false)
        uiState.sync.isApplying ->
            Quad(semantic.warning, semantic.warningContainer, "同步中", true)
        snap?.syncState == SyncStates.UNSUPPORTED ->
            Quad(semantic.error, semantic.errorContainer, "未适配", false)
        snap?.syncState == SyncStates.ERROR ->
            Quad(semantic.error, semantic.errorContainer, "开小差", false)
        snap?.diagnostics?.l2Policy?.callBlocked == true ->
            Quad(semantic.warning, semantic.warningContainer, "通话护体", false)
        snap?.syncState == SyncStates.READY_IDLE || uiState.sync.effectiveMode == A2hModes.OFF ->
            Quad(scheme.onSurfaceVariantSummary, semantic.chipNeutralBg, "摸鱼中", false)
        snap?.syncState == SyncStates.VERIFIED_ACTIVE -> {
            val rev = snap.verifiedRevision.takeIf { it > 0 } ?: snap.desiredRevision
            when {
                snap.diagnostics.l4PcmLive.fallbackActive ->
                    Quad(semantic.warning, semantic.warningContainer, "备用 $rev", true)
                isLive ->
                    Quad(semantic.success, semantic.successContainer, "起振 $rev", true)
                else ->
                    Quad(scheme.onTertiaryContainer, scheme.tertiaryContainer, "就绪 $rev", false)
            }
        }
        else -> Quad(scheme.onSurfaceVariantSummary, semantic.chipNeutralBg, "待命", false)
    }

    val pulseAlpha = if (pulsing && isActivePage && !reduceMotion) {
        val transition = rememberInfiniteTransition(label = "sync_pill_pulse")
        val a by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 950),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "dot_alpha",
        )
        a
    } else {
        1f
    }

    val animatedBg by animateColorAsState(
        targetValue = bgColor,
        animationSpec = AcousticMotion.defaultEffects(),
        label = "pill_bg",
    )
    val animatedFg by animateColorAsState(
        targetValue = dotColor,
        animationSpec = AcousticMotion.defaultEffects(),
        label = "pill_fg",
    )

    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(animatedBg)
            .then(
                if (semantic.customBgActive && semantic.cardHairline.alpha > 0.001f) {
                    Modifier.border(width = 0.5.dp, color = semantic.cardHairline, shape = CircleShape)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.5.dp)
                .graphicsLayer { alpha = pulseAlpha }
                .clip(CircleShape)
                .background(animatedFg),
        )
        Text(
            text = label,
            color = animatedFg,
            style = MiuixTheme.textStyles.footnote1.tabular().copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.5.sp,
            ),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

@Composable
fun SegmentedModeSwitch(
    selectedMode: String,
    enabled: Boolean,
    onSelectMode: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val reduceMotion = LocalReduceMotion.current
    val options = remember {
        listOf(
            Triple(A2hModes.GLOBAL, "全局", R.drawable.ic_waves),
            Triple(A2hModes.WHITELIST, "白名单", R.drawable.ic_layout_grid),
            Triple(A2hModes.OFF, "暂停", R.drawable.ic_vibrate),
        )
    }
    val selectedIndex = options.indexOfFirst { it.first == selectedMode }.coerceAtLeast(0)

    val animatedIndex by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = if (reduceMotion) snap() else folmeSpring(damping = 0.78f, response = 0.28f),
        label = "mode_pill_index",
    )

    val troughColor = semantic.nestedWell
    val thumbColor = if (semantic.isDark) scheme.surfaceContainerHighest else scheme.background

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(46.dp)
            .squircleSurface(color = troughColor, cornerRadius = 15.dp)
            .padding(4.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.56f },
    ) {
        val density = LocalDensity.current
        val segmentWidth = maxWidth / options.size
        val segmentWidthPx = with(density) { segmentWidth.toPx() }

        Box(
            modifier = Modifier
                .offset { IntOffset((animatedIndex * segmentWidthPx).roundToInt(), 0) }
                .width(segmentWidth)
                .fillMaxHeight()
                .then(
                    if (!semantic.isDark) {
                        Modifier.shadow(
                            elevation = 2.dp,
                            shape = RoundedCornerShape(11.dp),
                            ambientColor = Color.Black.copy(alpha = 0.08f),
                            spotColor = Color.Black.copy(alpha = 0.08f),
                        )
                    } else {
                        Modifier.border(
                            width = 0.5.dp,
                            brush = Brush.verticalGradient(
                                0.0f to Color.White.copy(alpha = 0.16f),
                                0.55f to Color.White.copy(alpha = 0.05f),
                                1.0f to Color.Transparent,
                            ),
                            shape = RoundedCornerShape(11.dp),
                        )
                    },
                )
                .squircleSurface(color = thumbColor, cornerRadius = 11.dp),
        )

        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEach { (mode, label, iconRes) ->
                val isSelected = mode == selectedMode
                val textColor by animateColorAsState(
                    targetValue = when {
                        !isSelected -> scheme.onSurfaceVariantSummary
                        mode == A2hModes.OFF -> scheme.onSurface
                        else -> scheme.primary
                    },
                    animationSpec = AcousticMotion.fastEffects(),
                    label = "seg_text_$mode",
                )
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .semantics {
                            role = Role.Tab
                            selected = isSelected
                        }
                        .tactileClickable(
                            enabled = enabled,
                            role = Role.Tab,
                            pressedScale = 0.95f,
                            onClick = { onSelectMode(mode) },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = label,
                        color = textColor,
                        style = MiuixTheme.textStyles.button.copy(
                            fontSize = 13.5.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

@Composable
fun StatusNoticeBanner(
    banner: BannerNotice?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    bottomSpacing: Dp = 0.dp,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current
    val reduceMotion = LocalReduceMotion.current

    var lastBanner by remember { mutableStateOf<BannerNotice?>(null) }
    if (banner != null) {
        lastBanner = banner
    }

    AnimatedVisibility(
        visible = banner != null,
        enter = if (reduceMotion) EnterTransition.None else expandVertically(folmeSpring(0.92f, 0.30f)) + fadeIn(),
        exit = if (reduceMotion) ExitTransition.None else shrinkVertically(folmeSpring(0.95f, 0.24f)) + fadeOut(),
        modifier = modifier,
    ) {
        val displayBanner = retainedDisplayValue(banner, lastBanner)
        if (displayBanner != null) {
            val (accent, containerBg) = when (displayBanner.tone) {
                BannerTone.INFO -> scheme.onTertiaryContainer to scheme.tertiaryContainer
                BannerTone.SUCCESS -> semantic.success to semantic.successContainer
                BannerTone.WARNING -> semantic.warning to semantic.warningContainer
                BannerTone.ERROR -> semantic.error to semantic.errorContainer
            }
            @DrawableRes val iconRes = when (displayBanner.tone) {
                BannerTone.SUCCESS -> R.drawable.ic_circle_check
                BannerTone.WARNING, BannerTone.ERROR -> R.drawable.ic_circle_alert
                BannerTone.INFO -> R.drawable.ic_info
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .squircleSurface(color = containerBg, cornerRadius = 16.dp)
                        .padding(start = 14.dp, top = 11.dp, bottom = 11.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(19.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = displayBanner.title,
                            color = scheme.onSurface,
                            style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                        )
                        if (displayBanner.detail.isNotBlank()) {
                            Text(
                                text = displayBanner.detail,
                                color = scheme.onSurfaceVariantSummary,
                                style = MiuixTheme.textStyles.footnote1,
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            tactile?.tabSwitch()
                            onDismiss()
                        },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_x),
                            contentDescription = "关闭提示",
                            tint = scheme.onSurfaceVariantActions,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                if (bottomSpacing > 0.dp) {
                    Spacer(Modifier.height(bottomSpacing))
                }
            }
        }
    }
}

@Composable
fun AppIconBadge(
    packageName: String,
    size: Dp = 40.dp,
    cornerRadius: Dp = 11.dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current.applicationContext
    val epoch = LocalAppCatalogEpoch.current
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val targetPx = with(LocalDensity.current) { size.roundToPx().coerceIn(72, 144) }
    val cached = remember(packageName, targetPx, epoch) {
        AppCatalog.getCachedIcon(packageName, targetPx)
    }
    val icon by produceState<ImageBitmap?>(initialValue = cached, packageName, targetPx, epoch) {
        if (value == null) {
            value = AppCatalog.loadAppIcon(context, packageName, targetPx)
        }
    }

    val loadedIcon = icon
    if (loadedIcon != null) {
        val iconShape = RoundedCornerShape(cornerRadius)
        Image(
            bitmap = loadedIcon,
            contentDescription = null,
            modifier = modifier
                .size(size)
                .clip(iconShape)
                .border(
                    width = 0.5.dp,
                    color = if (semantic.isDark) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.06f),
                    shape = iconShape,
                ),
        )
    } else {
        Box(
            modifier = modifier
                .size(size)
                .squircleSurface(
                    color = semantic.nestedWell,
                    cornerRadius = cornerRadius,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_music_2),
                contentDescription = null,
                tint = scheme.onSurfaceVariantActions,
                modifier = Modifier.size(size * 0.48f),
            )
        }
    }
}
