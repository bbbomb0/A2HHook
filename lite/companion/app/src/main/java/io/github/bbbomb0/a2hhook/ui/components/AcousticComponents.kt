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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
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
import io.github.bbbomb0.a2hhook.R
import io.github.bbbomb0.a2hhook.data.A2hModes
import io.github.bbbomb0.a2hhook.data.A2hUiState
import io.github.bbbomb0.a2hhook.data.AppCatalog
import io.github.bbbomb0.a2hhook.data.BannerNotice
import io.github.bbbomb0.a2hhook.data.BannerTone
import io.github.bbbomb0.a2hhook.data.ConnectionStatus
import io.github.bbbomb0.a2hhook.data.LocalAppCatalogEpoch
import io.github.bbbomb0.a2hhook.data.SyncStates
import io.github.bbbomb0.a2hhook.ui.glass.LocalReduceMotion
import io.github.bbbomb0.a2hhook.ui.haptics.LocalTactileEngine
import io.github.bbbomb0.a2hhook.ui.theme.AcousticMotion
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import io.github.bbbomb0.a2hhook.ui.theme.tabular
import top.yukonga.miuix.kmp.anim.folmeSpring
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import kotlin.math.roundToInt

/**
 * Native Miuix rotating chevron (`0° -> 90°`) driven by Folme spring (or instant under reduceMotion).
 */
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

/**
 * Unified Folme-spring expand/collapse container matching DESIGN_V2_MIUIX Section 4.1.
 * Respects `LocalReduceMotion` with instant visibility transitions.
 */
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
 * Reusable borderless HyperOS Miuix Card with smooth inline expand/collapse disclosure.
 * Uses native Miuix `Card` (`16.dp` squircle, zero border) and Folme-spring body reveal.
 */
@Composable
fun ExpandableCardSection(
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 16.dp,
    header: @Composable (expanded: Boolean, onHeaderClick: () -> Unit) -> Unit,
    expandedContent: @Composable ColumnScope.() -> Unit,
) {
    val tactile = LocalTactileEngine.current
    val handleToggle: () -> Unit = {
        tactile?.tabSwitch()
        onToggle()
    }
    Card(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = cornerRadius,
        pressFeedbackType = PressFeedbackType.None,
    ) {
        header(expanded, handleToggle)
        ExpandableBody(visible = expanded, showDivider = true) {
            expandedContent()
        }
    }
}

/**
 * Borderless HyperOS soft tonal badge pill (zero outline border).
 */
@Composable
fun SoftTonalBadge(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    showDot: Boolean = false,
    dotAlpha: Float = 1f,
) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(containerColor)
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
                    .background(contentColor),
            )
        }
        Text(
            text = text,
            color = contentColor,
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
 * Compact borderless live engine sync pill for collapsing TopAppBar actions.
 */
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

    val (dotColor, bgColor, label, pulsing) = when {
        uiState.connection == ConnectionStatus.CONNECTING && snap == null ->
            Quad(semantic.warning, semantic.warningContainer, "连接中", true)
        uiState.connection != ConnectionStatus.CONNECTED && snap == null ->
            Quad(semantic.error, semantic.errorContainer, "未连接", false)
        uiState.sync.isApplying ->
            Quad(semantic.warning, semantic.warningContainer, "同步中", true)
        snap?.syncState == SyncStates.UNSUPPORTED ->
            Quad(semantic.error, semantic.errorContainer, "未适配", false)
        snap?.syncState == SyncStates.ERROR ->
            Quad(semantic.error, semantic.errorContainer, "异常", false)
        snap?.syncState == SyncStates.READY_IDLE ->
            Quad(scheme.onSurfaceVariantSummary, semantic.chipNeutralBg, "已暂停", false)
        snap?.syncState == SyncStates.VERIFIED_ACTIVE -> {
            val rev = snap.verifiedRevision.takeIf { it > 0 } ?: snap.desiredRevision
            val isLive = snap.playback.playing || snap.hardware.hapticsSource.equals("A2H", ignoreCase = true)
            if (isLive) {
                Quad(semantic.success, semantic.successContainer, "共振 #$rev", true)
            } else {
                Quad(scheme.onTertiaryContainer, scheme.tertiaryContainer, "#$rev", false)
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
                animation = tween(durationMillis = 850),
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
            .padding(horizontal = 9.dp, vertical = 5.dp),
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

/**
 * Borderless HyperOS 3-Way Spring Segmented Mode Control (`全局` | `白名单` | `暂停`).
 * Uses `nestedWell` trough + elevated neutral thumb + primary active text/icon (zero borders!).
 */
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
    val thumbColor = if (semantic.isDark) Color(0xFF36363A) else scheme.surfaceContainer

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(46.dp)
            .squircleSurface(color = troughColor, cornerRadius = 15.dp)
            .padding(4.dp),
    ) {
        val density = LocalDensity.current
        val segmentWidth = maxWidth / options.size
        val segmentWidthPx = with(density) { segmentWidth.toPx() }

        // Borderless elevated neutral thumb sliding with Folme spring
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
                        Modifier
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
                        .clickable(
                            enabled = enabled,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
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
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current
    val reduceMotion = LocalReduceMotion.current

    AnimatedVisibility(
        visible = banner != null,
        enter = if (reduceMotion) EnterTransition.None else expandVertically() + fadeIn(),
        exit = if (reduceMotion) ExitTransition.None else shrinkVertically() + fadeOut(),
        modifier = modifier,
    ) {
        if (banner != null) {
            val (accent, containerBg) = when (banner.tone) {
                BannerTone.INFO -> scheme.onTertiaryContainer to scheme.tertiaryContainer
                BannerTone.SUCCESS -> semantic.success to semantic.successContainer
                BannerTone.WARNING -> semantic.warning to semantic.warningContainer
                BannerTone.ERROR -> semantic.error to semantic.errorContainer
            }
            @DrawableRes val iconRes = when (banner.tone) {
                BannerTone.SUCCESS -> R.drawable.ic_circle_check
                BannerTone.WARNING, BannerTone.ERROR -> R.drawable.ic_circle_alert
                BannerTone.INFO -> R.drawable.ic_info
            }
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
                        text = banner.title,
                        color = scheme.onSurface,
                        style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                    )
                    if (banner.detail.isNotBlank()) {
                        Text(
                            text = banner.detail,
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

    if (icon != null) {
        Image(
            bitmap = icon!!,
            contentDescription = null,
            modifier = modifier
                .size(size)
                .clip(RoundedCornerShape(cornerRadius)),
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
