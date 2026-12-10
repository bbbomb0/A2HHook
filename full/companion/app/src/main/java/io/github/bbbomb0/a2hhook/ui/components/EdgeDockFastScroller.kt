// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.components

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bbbomb0.a2hhook.ui.glass.LocalReduceMotion
import io.github.bbbomb0.a2hhook.ui.haptics.LocalTactileEngine
import io.github.bbbomb0.a2hhook.ui.theme.AcousticMotion
import io.github.bbbomb0.a2hhook.ui.theme.AcousticTheme
import io.github.bbbomb0.a2hhook.ui.theme.tabular
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.anim.folmeSpring
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBarState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure-JVM testable bidirectional `LazyListState` <-> thumb synchronization, stationary absolute-X
 * side-swap geometry, gesture disambiguation, and floating badge math for [EdgeDockFastScroller].
 */
object FastScrollerMath {
    const val MIN_ITEMS_TO_SHOW = 16
    const val SIDE_SWAP_COMMIT_FRACTION = 0.38f
    const val SIDE_SWAP_FLING_VELOCITY_PX_S = 650f
    const val TOP_SNAP_FRACTION = 0.001f
    const val BOTTOM_SNAP_FRACTION = 0.999f

    /** Target `TopAppBarState` offsets computed from a programmatic fast-scroll position. */
    data class TopAppBarSyncTarget(
        val heightOffset: Float,
        val contentOffset: Float,
    )

    /**
     * Synchronizes collapsible `TopAppBarState.heightOffset` and `contentOffset` when
     * `EdgeDockFastScroller` drives `LazyListState.scrollToItem(...)` directly (which bypasses
     * `Modifier.nestedScroll`).
     *
     * - At top (`fraction <= TOP_SNAP_FRACTION` or `listIndex <= 0 && listOffsetPx <= 0`),
     *   returns `(0f, 0f)` so the large title expands cleanly and `BlurredTopBar` clears.
     * - While scrubbing downward, collapses `heightOffset` smoothly from `0f` to `heightOffsetLimit`
     *   over `abs(heightOffsetLimit)` and updates `contentOffset` to `-scrolledPx`.
     */
    fun syncTopAppBarForFastScroll(
        listIndex: Int,
        listOffsetPx: Int,
        heightOffsetLimit: Float,
        avgRowHeightPx: Float = 160f,
        fraction: Float = Float.NaN,
    ): TopAppBarSyncTarget {
        val safeLimit = if (heightOffsetLimit.isFinite() && heightOffsetLimit < 0f && heightOffsetLimit > -1e6f) {
            heightOffsetLimit
        } else {
            0f
        }
        val atTopByFraction = fraction.isFinite() && fraction <= TOP_SNAP_FRACTION
        val safeIdx = listIndex.coerceAtLeast(0)
        val safeOff = listOffsetPx.coerceAtLeast(0)
        if (atTopByFraction || (safeIdx == 0 && safeOff == 0)) {
            return TopAppBarSyncTarget(heightOffset = 0f, contentOffset = 0f)
        }
        val safeRowPx = if (avgRowHeightPx.isFinite()) avgRowHeightPx.coerceAtLeast(1f) else 160f
        val scrolledPx = (safeIdx.toFloat() * safeRowPx + safeOff.toFloat()).coerceAtLeast(0f)
        val nextHeightOffset = if (safeLimit < 0f) {
            (-scrolledPx).coerceIn(safeLimit, 0f)
        } else {
            0f
        }
        return TopAppBarSyncTarget(
            heightOffset = nextHeightOffset,
            contentOffset = -scrolledPx,
        )
    }

    /**
     * Computes net visible rows strictly inside the unoccluded viewport (excluding top/bottom
     * `contentPadding` chrome such as `TopAppBar`, `SearchBar`, and `FloatingBottomBar`).
     */
    fun effectiveVisibleRows(
        viewportHeightPx: Int,
        beforeContentPaddingPx: Int,
        afterContentPaddingPx: Int,
        avgRowHeightPx: Float,
    ): Float {
        val usableViewportPx = (viewportHeightPx - beforeContentPaddingPx - afterContentPaddingPx)
            .coerceAtLeast(1)
        val safeRowPx = avgRowHeightPx.coerceAtLeast(1f)
        return (usableViewportPx.toFloat() / safeRowPx).coerceAtLeast(1f)
    }

    fun fractionFromList(
        firstVisibleIndex: Int,
        firstVisibleOffsetPx: Int,
        firstItemSizePx: Int,
        visibleItemCount: Int,
        totalItemCount: Int,
        canScrollForward: Boolean,
    ): Float = fractionFromList(
        firstVisibleIndex = firstVisibleIndex,
        firstVisibleOffsetPx = firstVisibleOffsetPx,
        firstItemSizePx = firstItemSizePx,
        effectiveVisibleRows = visibleItemCount.toFloat(),
        totalItemCount = totalItemCount,
        canScrollForward = canScrollForward,
    )

    fun fractionFromList(
        firstVisibleIndex: Int,
        firstVisibleOffsetPx: Int,
        firstItemSizePx: Int,
        effectiveVisibleRows: Float,
        totalItemCount: Int,
        canScrollForward: Boolean,
    ): Float {
        if (totalItemCount <= 1 || effectiveVisibleRows >= totalItemCount.toFloat()) return 0f
        if (firstVisibleIndex <= 0 && firstVisibleOffsetPx <= 0) return 0f
        if (!canScrollForward) return 1f
        val scrollableSpan = (totalItemCount.toFloat() - effectiveVisibleRows.coerceAtLeast(1f))
            .coerceAtLeast(1f)
        val partial = if (firstItemSizePx > 0) {
            (firstVisibleOffsetPx.toFloat() / firstItemSizePx.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        return ((firstVisibleIndex.toFloat() + partial) / scrollableSpan).coerceIn(0f, 1f)
    }

    /** Returns `(targetItemIndex, targetItemScrollOffsetPx)` for a normalized scrub fraction `0f..1f`. */
    fun scrollTargetFromFraction(
        fraction: Float,
        totalItemCount: Int,
        visibleItemCount: Int,
        avgRowHeightPx: Float,
    ): Pair<Int, Int> = scrollTargetFromFraction(
        fraction = fraction,
        totalItemCount = totalItemCount,
        effectiveVisibleRows = visibleItemCount.toFloat(),
        avgRowHeightPx = avgRowHeightPx,
    )

    /**
     * Returns `(targetItemIndex, targetItemScrollOffsetPx)` using net [effectiveVisibleRows].
     * At `fraction >= 0.999f`, forces the very last row (`totalItemCount - 1`) to align cleanly
     * flush above `afterContentPadding` (never stopping rows short of the last app!).
     */
    fun scrollTargetFromFraction(
        fraction: Float,
        totalItemCount: Int,
        effectiveVisibleRows: Float,
        avgRowHeightPx: Float,
    ): Pair<Int, Int> {
        if (totalItemCount <= 1) return 0 to 0
        val f = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
        if (f <= TOP_SNAP_FRACTION) return 0 to 0
        if (f >= BOTTOM_SNAP_FRACTION) {
            // Compose LazyListMeasure lays out the last item and clamps backwards to flush bottom
            // alignment right above afterContentPadding (FloatingBottomBar), even if last row is expanded.
            val bottomOffset = (avgRowHeightPx.coerceAtLeast(0f) * 4f).roundToInt().coerceIn(0, 16_384)
            return (totalItemCount - 1) to bottomOffset
        }
        val maxScrollable = (totalItemCount.toFloat() - effectiveVisibleRows.coerceAtLeast(1f))
            .coerceAtLeast(1f)
        val exact = f * maxScrollable
        val index = exact.toInt().coerceIn(0, totalItemCount - 1)
        val offsetPx = if (index >= totalItemCount - 1) {
            0
        } else {
            ((exact - index) * avgRowHeightPx.coerceAtLeast(0f)).roundToInt().coerceAtLeast(0)
        }
        return index to offsetPx
    }

    /**
     * Maps normalized scrub fraction `0f..1f` linearly across the full list (`0..totalItemCount - 1`)
     * so the floating scrub bubble cleanly reaches the very last item (e.g. `260 / 260`).
     */
    fun bubbleListIndexForFraction(fraction: Float, totalItemCount: Int): Int {
        if (totalItemCount <= 1) return 0
        val f = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
        return (f * (totalItemCount - 1).toFloat()).roundToInt().coerceIn(0, totalItemCount - 1)
    }

    /**
     * Computes absolute normalized X (`0f..1f`) during a horizontal side-swap drag in stationary
     * container coordinates — completely immune to stale `dockedRight` closures or self-offset jitter.
     */
    fun computeSideSwapNorm(
        anchorXPx: Float,
        dxFromDownPx: Float,
        leftDockXPx: Float,
        rightDockXPx: Float,
    ): Float {
        val span = (rightDockXPx - leftDockXPx).coerceAtLeast(1f)
        val clampedX = (anchorXPx + dxFromDownPx).coerceIn(leftDockXPx, rightDockXPx)
        return ((clampedX - leftDockXPx) / span).coerceIn(0f, 1f)
    }

    /** Disambiguates inward horizontal side-swap drag from vertical list scrub. */
    fun isSideSwapGesture(dx: Float, dy: Float, dockedRight: Boolean): Boolean {
        val movingInward = if (dockedRight) dx < 0f else dx > 0f
        return movingInward && abs(dx) > abs(dy) * 1.35f
    }

    /** Returns true when horizontal side-swap should commit docking to the opposite screen edge. */
    fun shouldCommitSideSwap(
        dragX: Float,
        dockedRight: Boolean,
        crossWidthPx: Float,
        velocityXPxPerSec: Float,
    ): Boolean {
        val movingInward = if (dockedRight) dragX < 0f else dragX > 0f
        if (!movingInward) return false
        val safeCross = crossWidthPx.coerceAtLeast(1f)
        val progress = (abs(dragX) / safeCross).coerceIn(0f, 1f)
        val inwardVelocity = if (dockedRight) -velocityXPxPerSec else velocityXPxPerSec
        return progress >= SIDE_SWAP_COMMIT_FRACTION || inwardVelocity >= SIDE_SWAP_FLING_VELOCITY_PX_S
    }

    /** Extracts a crisp 1-character index badge for the floating scrub bubble (A-Z, CJK, or `#`). */
    fun sectionBadgeForLabel(label: String): String {
        val trimmed = label.trim()
        if (trimmed.isEmpty()) return "#"
        val ch = trimmed[0]
        return when {
            ch in 'a'..'z' -> ch.uppercaseChar().toString()
            ch in 'A'..'Z' -> ch.toString()
            ch.isDigit() -> "#"
            else -> ch.toString()
        }
    }
}

private enum class FastScrollerDragMode {
    NONE,
    VERTICAL_SCRUB,
    SIDE_SWAP,
}

private data class ScrubDispatch(
    val index: Int,
    val offsetPx: Int,
    val avgRowHeightPx: Float,
    val fraction: Float,
)

/**
 * Left/Right Edge-Dockable Draggable Fast-Scroller Pill for `AppsScreen` (260+ apps):
 * - Single authoritative absolute-X `Animatable` (`dockXAnim`, `0f..1f`) eliminates left/right
 *   coordinate flips, release snap-back flashes, and stale `dockedRight` closures.
 * - Stationary gesture host freezes its touch anchor during active gestures so pointer coordinates
 *   and `VelocityTracker` never experience self-offset feedback jitter while leaving 100% of the
 *   rest of the screen untouched for `LazyColumn` and `HorizontalPager`.
 * - Frozen `dropGhostOnLeft` captured at `SIDE_SWAP` start eliminates the old-edge blue ghost flash.
 * - Net-viewport `effectiveVisibleRows` + `Channel.CONFLATED` scroll dispatch delivers 144 Hz
 *   zero-pileup scrubbing all the way to the very last app cleanly above `FloatingBottomBar`.
 */
@Composable
fun EdgeDockFastScroller(
    listState: LazyListState,
    scrollBehavior: ScrollBehavior,
    contentPadding: PaddingValues,
    dockedRight: Boolean,
    onDockedSideChange: (dockedRight: Boolean) -> Unit,
    bubbleLabelForListIndex: (listIndex: Int) -> Pair<String, String>,
    modifier: Modifier = Modifier,
    topAppBarState: TopAppBarState = scrollBehavior.state,
) {
    val semantic = AcousticTheme.colors
    val scheme = MiuixTheme.colorScheme
    val tactile = LocalTactileEngine.current
    val reduceMotion = LocalReduceMotion.current
    val density = LocalDensity.current
    val viewConfig = LocalViewConfiguration.current
    val scope = rememberCoroutineScope()

    val isVisible by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            info.totalItemsCount >= FastScrollerMath.MIN_ITEMS_TO_SHOW &&
                (listState.canScrollForward || listState.canScrollBackward)
        }
    }
    if (!isVisible) return

    var dragMode by remember { mutableStateOf(FastScrollerDragMode.NONE) }
    var isPressed by remember { mutableStateOf(false) }
    var isIdle by remember { mutableStateOf(true) }
    var wakeToken by remember { mutableIntStateOf(0) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }
    var scrubbedListIndex by remember { mutableIntStateOf(0) }
    var showDropGhost by remember { mutableStateOf(false) }
    var dropGhostOnLeft by remember { mutableStateOf(false) }
    var crossedSwapLine by remember { mutableStateOf(false) }
    var lastTapUptimeMs by remember { mutableLongStateOf(0L) }
    var lastDetentBucket by remember { mutableIntStateOf(-1) }
    var lastTickUptimeMs by remember { mutableLongStateOf(0L) }
    var bubbleWidthPx by remember { mutableIntStateOf(0) }

    // Stationary gesture anchor: frozen from pointer down until release so pointerInput never
    // shifts underneath the finger while still scoping hit-testing strictly to the 48x68 dp thumb!
    var gestureActive by remember { mutableStateOf(false) }
    var gestureAnchorX by remember { mutableFloatStateOf(0f) }
    var gestureAnchorY by remember { mutableFloatStateOf(0f) }
    val placedTouchPos = remember { FloatArray(2) }
    val releaseVelocityNormRef = remember { FloatArray(1) }

    val latestDockedRight by rememberUpdatedState(dockedRight)
    val latestOnDockedSideChange by rememberUpdatedState(onDockedSideChange)
    val latestTactile by rememberUpdatedState(tactile)
    val latestReduceMotion by rememberUpdatedState(reduceMotion)
    val latestTopAppBarState by rememberUpdatedState(topAppBarState)

    // Single conflated scroll dispatcher: zero coroutine pileup at 120/144 Hz touch sampling,
    // keeping TopAppBarState.heightOffset & contentOffset in exact lockstep with scrollToItem!
    val scrubChannel = remember { Channel<ScrubDispatch>(Channel.CONFLATED) }
    LaunchedEffect(listState) {
        for (dispatch in scrubChannel) {
            listState.scrollToItem(dispatch.index, dispatch.offsetPx)
            val topState = latestTopAppBarState
            val synced = FastScrollerMath.syncTopAppBarForFastScroll(
                listIndex = dispatch.index,
                listOffsetPx = dispatch.offsetPx,
                heightOffsetLimit = topState.heightOffsetLimit,
                avgRowHeightPx = dispatch.avgRowHeightPx,
                fraction = dispatch.fraction,
            )
            topState.heightOffset = synced.heightOffset
            topState.contentOffset = synced.contentOffset
        }
    }

    // Clear any residual estimated contentOffset once the list settles back at exact top (0, 0).
    LaunchedEffect(
        listState.isScrollInProgress,
        dragMode,
        listState.firstVisibleItemIndex,
        listState.firstVisibleItemScrollOffset,
    ) {
        if (!listState.isScrollInProgress &&
            dragMode == FastScrollerDragMode.NONE &&
            listState.firstVisibleItemIndex == 0 &&
            listState.firstVisibleItemScrollOffset == 0
        ) {
            val topState = latestTopAppBarState
            if (topState.heightOffset == 0f && topState.contentOffset != 0f) {
                topState.contentOffset = 0f
            }
        }
    }

    val listFraction by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val visible = info.visibleItemsInfo
            val firstItemSize = visible.firstOrNull()?.size ?: 0
            val avgRow = if (visible.isNotEmpty()) {
                visible.sumOf { it.size }.toFloat() / visible.size.toFloat()
            } else {
                72f
            }
            val effectiveRows = FastScrollerMath.effectiveVisibleRows(
                viewportHeightPx = info.viewportSize.height,
                beforeContentPaddingPx = info.beforeContentPadding,
                afterContentPaddingPx = info.afterContentPadding,
                avgRowHeightPx = avgRow,
            )
            FastScrollerMath.fractionFromList(
                firstVisibleIndex = listState.firstVisibleItemIndex,
                firstVisibleOffsetPx = listState.firstVisibleItemScrollOffset,
                firstItemSizePx = firstItemSize,
                effectiveVisibleRows = effectiveRows,
                totalItemCount = info.totalItemsCount,
                canScrollForward = listState.canScrollForward,
            )
        }
    }
    val latestListFraction by rememberUpdatedState(listFraction)

    val isActiveInteraction = listState.isScrollInProgress || dragMode != FastScrollerDragMode.NONE || isPressed
    LaunchedEffect(isActiveInteraction, wakeToken) {
        if (isActiveInteraction) {
            isIdle = false
        } else {
            isIdle = false
            delay(1600L)
            isIdle = true
        }
    }

    val pillAlpha by animateFloatAsState(
        targetValue = when {
            dragMode != FastScrollerDragMode.NONE || isPressed -> 1f
            !isIdle -> 0.95f
            else -> 0.44f
        },
        animationSpec = if (reduceMotion) snap() else tween(if (isIdle) 320 else 120),
        label = "fast_scroller_alpha",
    )
    val pillVisualWidth by animateDpAsState(
        targetValue = when {
            dragMode == FastScrollerDragMode.SIDE_SWAP -> 30.dp
            dragMode == FastScrollerDragMode.VERTICAL_SCRUB || isPressed || !isIdle -> 26.dp
            else -> 16.dp
        },
        animationSpec = if (reduceMotion) snap() else folmeSpring(damping = 0.78f, response = 0.24f),
        label = "fast_scroller_width",
    )
    val pillVisualHeight by animateDpAsState(
        targetValue = when {
            dragMode == FastScrollerDragMode.SIDE_SWAP -> 56.dp
            dragMode == FastScrollerDragMode.VERTICAL_SCRUB || isPressed || !isIdle -> 54.dp
            else -> 44.dp
        },
        animationSpec = if (reduceMotion) snap() else folmeSpring(damping = 0.78f, response = 0.24f),
        label = "fast_scroller_height",
    )
    val pillScale by animateFloatAsState(
        targetValue = when (dragMode) {
            FastScrollerDragMode.SIDE_SWAP -> 1.10f
            FastScrollerDragMode.VERTICAL_SCRUB -> 1.04f
            FastScrollerDragMode.NONE -> if (isPressed) 1.03f else 1f
        },
        animationSpec = if (reduceMotion) snap() else folmeSpring(damping = 0.70f, response = 0.22f),
        label = "fast_scroller_scale",
    )

    // Single authoritative horizontal Animatable (0f = left edge, 1f = right edge)
    val dockXAnim = remember { Animatable(if (dockedRight) 1f else 0f) }
    LaunchedEffect(dockedRight, reduceMotion) {
        val target = if (dockedRight) 1f else 0f
        val initVel = releaseVelocityNormRef[0]
        releaseVelocityNormRef[0] = 0f
        if (reduceMotion) {
            dockXAnim.snapTo(target)
        } else {
            dockXAnim.animateTo(
                targetValue = target,
                animationSpec = folmeSpring(damping = 0.72f, response = 0.32f),
                initialVelocity = initVel,
            )
        }
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
    ) {
        val hitW = 48.dp
        val hitH = 68.dp
        val hitWPx = with(density) { hitW.toPx() }
        val hitHPx = with(density) { hitH.toPx() }
        val edgeMarginPx = with(density) { 2.dp.toPx() }
        val inwardThresholdPx = with(density) { 22.dp.toPx() }

        val fullWPx = constraints.maxWidth.toFloat().coerceAtLeast(hitWPx)
        val fullHPx = constraints.maxHeight.toFloat().coerceAtLeast(hitHPx)
        val trackTopPx = with(density) { (contentPadding.calculateTopPadding() + 10.dp).toPx() }
        val trackBottomPx = (fullHPx - with(density) { (contentPadding.calculateBottomPadding() + 10.dp).toPx() })
            .coerceAtLeast(trackTopPx + hitHPx)
        val usableTrackPx = (trackBottomPx - trackTopPx - hitHPx).coerceAtLeast(1f)

        val leftDockXPx = edgeMarginPx
        val rightDockXPx = (fullWPx - hitWPx - edgeMarginPx).coerceAtLeast(leftDockXPx)
        val crossSpanPx = (rightDockXPx - leftDockXPx).coerceAtLeast(1f)

        val latestTrackTopPx by rememberUpdatedState(trackTopPx)
        val latestUsableTrackPx by rememberUpdatedState(usableTrackPx)
        val latestLeftDockXPx by rememberUpdatedState(leftDockXPx)
        val latestRightDockXPx by rememberUpdatedState(rightDockXPx)
        val latestCrossSpanPx by rememberUpdatedState(crossSpanPx)
        val latestInwardThresholdPx by rememberUpdatedState(inwardThresholdPx)

        // Pure render-phase coordinate accessors (read ONLY inside .offset { ... } / pointerInput!)
        fun liveThumbXPx(): Float = leftDockXPx + dockXAnim.value * crossSpanPx
        fun liveThumbYPx(): Float {
            val frac = if (dragMode == FastScrollerDragMode.VERTICAL_SCRUB) scrubFraction else listFraction
            return (trackTopPx + frac * usableTrackPx)
                .coerceIn(trackTopPx, (trackBottomPx - hitHPx).coerceAtLeast(trackTopPx))
        }

        // Opposite-edge translucent drop-zone ghost during horizontal side-swap drag.
        // Reads ONLY frozen `dropGhostOnLeft` (never live flipped `dockedRight`), so fadeOut
        // stays cleanly on the target edge with ZERO blue flash on the old edge!
        AnimatedVisibility(
            visible = showDropGhost,
            enter = if (reduceMotion) EnterTransition.None else fadeIn(tween(120)) + scaleIn(tween(120), 0.90f),
            exit = if (reduceMotion) ExitTransition.None else fadeOut(tween(120)) + scaleOut(tween(120), 0.90f),
            modifier = Modifier.offset {
                val ghostW = 26.dp.toPx()
                val ghostH = 58.dp.toPx()
                val targetEdgeX = if (dropGhostOnLeft) {
                    edgeMarginPx + 2.dp.toPx()
                } else {
                    fullWPx - ghostW - edgeMarginPx - 2.dp.toPx()
                }
                val gy = liveThumbYPx() + (hitHPx - ghostH) * 0.5f
                IntOffset(targetEdgeX.roundToInt(), gy.roundToInt())
            },
        ) {
            Box(
                modifier = Modifier
                    .size(width = 26.dp, height = 58.dp)
                    .clip(CircleShape)
                    .background(scheme.primary.copy(alpha = if (crossedSwapLine) 0.34f else 0.16f))
                    .border(
                        width = if (crossedSwapLine) 1.5.dp else 1.dp,
                        color = scheme.primary.copy(alpha = if (crossedSwapLine) 0.90f else 0.45f),
                        shape = CircleShape,
                    ),
            )
        }

        // Floating frosted section / index bubble during vertical scrub (dynamic width measurement!)
        val showBubble = dragMode == FastScrollerDragMode.VERTICAL_SCRUB
        val (bubbleGlyph, bubbleCounter) = remember(scrubbedListIndex, showBubble, bubbleLabelForListIndex) {
            bubbleLabelForListIndex(scrubbedListIndex)
        }
        AnimatedVisibility(
            visible = showBubble,
            enter = if (reduceMotion) EnterTransition.None else fadeIn(tween(110)) + scaleIn(tween(110), 0.84f),
            exit = if (reduceMotion) ExitTransition.None else fadeOut(tween(140)) + scaleOut(tween(140), 0.88f),
            modifier = Modifier.offset {
                val bubbleHeightPx = 38.dp.toPx()
                val bubbleGapPx = 12.dp.toPx()
                val measuredBubbleW = if (bubbleWidthPx > 0) bubbleWidthPx.toFloat() else 112.dp.toPx()
                val curThumbX = liveThumbXPx()
                val curThumbY = liveThumbYPx()
                val bx = if (dockedRight) {
                    (curThumbX - bubbleGapPx - measuredBubbleW).coerceAtLeast(12.dp.toPx())
                } else {
                    (curThumbX + hitWPx + bubbleGapPx).coerceAtMost(fullWPx - measuredBubbleW - 12.dp.toPx())
                }
                val by = (curThumbY + (hitHPx - bubbleHeightPx) * 0.5f)
                    .coerceIn(trackTopPx, (trackBottomPx - bubbleHeightPx).coerceAtLeast(trackTopPx))
                IntOffset(bx.roundToInt(), by.roundToInt())
            },
        ) {
            val bubbleBg = scheme.surfaceContainer.copy(alpha = if (semantic.customBgActive) 0.92f else 0.96f)
            Row(
                modifier = Modifier
                    .onSizeChanged { bubbleWidthPx = it.width }
                    .height(38.dp)
                    .shadow(
                        elevation = 8.dp,
                        shape = CircleShape,
                        ambientColor = Color.Black.copy(alpha = 0.18f),
                        spotColor = Color.Black.copy(alpha = 0.18f),
                    )
                    .clip(CircleShape)
                    .background(bubbleBg)
                    .border(
                        width = 0.75.dp,
                        color = if (semantic.cardHairline.alpha > 0.001f) semantic.cardHairline else scheme.dividerLine,
                        shape = CircleShape,
                    )
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = bubbleGlyph,
                    color = scheme.primary,
                    style = MiuixTheme.textStyles.body2.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
                Text(
                    text = bubbleCounter,
                    color = scheme.onSurface,
                    style = MiuixTheme.textStyles.footnote1.tabular().copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 1,
                )
            }
        }

        val pillShape = when {
            dragMode == FastScrollerDragMode.SIDE_SWAP -> CircleShape
            dockedRight -> RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp, topEnd = 6.dp, bottomEnd = 6.dp)
            else -> RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp, topEnd = 18.dp, bottomEnd = 18.dp)
        }
        val pillBg = scheme.surfaceContainerHigh.copy(
            alpha = if (semantic.customBgActive) 0.88f else 0.95f,
        )
        val pillBorderColor by animateColorAsState(
            targetValue = when {
                dragMode != FastScrollerDragMode.NONE || isPressed -> scheme.primary.copy(alpha = 0.58f)
                semantic.cardHairline.alpha > 0.001f -> semantic.cardHairline
                else -> scheme.dividerLine.copy(alpha = 0.85f)
            },
            animationSpec = if (reduceMotion) snap() else AcousticMotion.fastEffects(),
            label = "fast_scroller_border",
        )
        val gripColor by animateColorAsState(
            targetValue = if (dragMode != FastScrollerDragMode.NONE || isPressed) {
                scheme.primary
            } else {
                scheme.onSurfaceVariantSummary
            },
            animationSpec = if (reduceMotion) snap() else AcousticMotion.fastEffects(),
            label = "fast_scroller_grip",
        )

        // Visual thumb pill — decoupled from pointerInput & smoothly interpolated across full width
        // using single absolute-X `dockXAnim` (zero CenterStart/CenterEnd 20dp alignment jump!).
        Box(
            modifier = Modifier
                .offset {
                    val pillW = pillVisualWidth.toPx()
                    val pillH = pillVisualHeight.toPx()
                    val pillSpanX = (fullWPx - pillW - edgeMarginPx * 2f).coerceAtLeast(0f)
                    val px = edgeMarginPx + dockXAnim.value * pillSpanX
                    val py = liveThumbYPx() + (hitHPx - pillH) * 0.5f
                    IntOffset(px.roundToInt(), py.roundToInt())
                }
                .graphicsLayer {
                    alpha = pillAlpha
                    scaleX = pillScale
                    scaleY = pillScale
                }
                .size(width = pillVisualWidth, height = pillVisualHeight)
                .shadow(
                    elevation = if (dragMode != FastScrollerDragMode.NONE) 8.dp else 4.dp,
                    shape = pillShape,
                    ambientColor = Color.Black.copy(alpha = 0.16f),
                    spotColor = Color.Black.copy(alpha = 0.16f),
                )
                .clip(pillShape)
                .background(pillBg)
                .border(width = 0.75.dp, color = pillBorderColor, shape = pillShape),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(width = 12.dp, height = 22.dp)) {
                val cx = size.width * 0.5f
                val cy = size.height * 0.5f
                val stroke = 1.6.dp.toPx()
                if (!isIdle || dragMode != FastScrollerDragMode.NONE || isPressed) {
                    val aw = 3.2.dp.toPx()
                    val ah = 2.8.dp.toPx()
                    val topY = cy - 5.2.dp.toPx()
                    drawLine(gripColor, Offset(cx - aw, topY + ah), Offset(cx, topY), stroke, StrokeCap.Round)
                    drawLine(gripColor, Offset(cx, topY), Offset(cx + aw, topY + ah), stroke, StrokeCap.Round)
                    drawLine(gripColor.copy(alpha = 0.55f), Offset(cx - 2.6.dp.toPx(), cy), Offset(cx + 2.6.dp.toPx(), cy), stroke, StrokeCap.Round)
                    val botY = cy + 5.2.dp.toPx()
                    drawLine(gripColor, Offset(cx - aw, botY - ah), Offset(cx, botY), stroke, StrokeCap.Round)
                    drawLine(gripColor, Offset(cx, botY), Offset(cx + aw, botY - ah), stroke, StrokeCap.Round)
                } else {
                    val hw = 2.6.dp.toPx()
                    val dy = 4.2.dp.toPx()
                    drawLine(gripColor, Offset(cx - hw, cy - dy), Offset(cx + hw, cy - dy), stroke, StrokeCap.Round)
                    drawLine(gripColor, Offset(cx - hw, cy), Offset(cx + hw, cy), stroke, StrokeCap.Round)
                    drawLine(gripColor, Offset(cx - hw, cy + dy), Offset(cx + hw, cy + dy), stroke, StrokeCap.Round)
                }
            }
        }

        // Ergonomic 48x68 dp stationary-during-drag touch host with strictly scoped edge-back exclusion.
        // Freezes its placement at `placedTouchPos` on pointer-down so pointer coordinates and
        // VelocityTracker stay in a 100% stationary frame throughout the entire scrub or cross-screen swap!
        Box(
            modifier = Modifier
                .offset {
                    val tx = if (gestureActive) gestureAnchorX else liveThumbXPx()
                    val ty = if (gestureActive) gestureAnchorY else liveThumbYPx()
                    placedTouchPos[0] = tx
                    placedTouchPos[1] = ty
                    IntOffset(tx.roundToInt(), ty.roundToInt())
                }
                .size(width = hitW, height = hitH)
                .systemGestureExclusion()
                .pointerInput(Unit) {
                    val slop = viewConfig.touchSlop
                    val doubleTapTimeout = viewConfig.doubleTapTimeoutMillis
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()

                        val anchorX = placedTouchPos[0]
                        val anchorY = placedTouchPos[1]
                        gestureAnchorX = anchorX
                        gestureAnchorY = anchorY
                        gestureActive = true
                        isPressed = true
                        wakeToken++

                        val velocityTracker = VelocityTracker()
                        velocityTracker.addPosition(
                            down.uptimeMillis,
                            Offset(anchorX + down.position.x, anchorY + down.position.y),
                        )

                        var mode = FastScrollerDragMode.NONE
                        var startThumbY = anchorY
                        val startDockedRight = latestDockedRight
                        var lastSideSwapNorm = if (startDockedRight) 1f else 0f
                        var prevCrossed = false

                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                                val cumDx = change.position.x - down.position.x
                                val cumDy = change.position.y - down.position.y
                                velocityTracker.addPosition(
                                    change.uptimeMillis,
                                    Offset(anchorX + change.position.x, anchorY + change.position.y),
                                )

                                if (mode == FastScrollerDragMode.NONE) {
                                    if (cumDx * cumDx + cumDy * cumDy >= slop * slop) {
                                        mode = if (FastScrollerMath.isSideSwapGesture(cumDx, cumDy, startDockedRight)) {
                                            FastScrollerDragMode.SIDE_SWAP
                                        } else {
                                            FastScrollerDragMode.VERTICAL_SCRUB
                                        }
                                        dragMode = mode
                                        if (mode == FastScrollerDragMode.VERTICAL_SCRUB) {
                                            val startFrac = latestListFraction
                                            scrubFraction = startFrac
                                            startThumbY = latestTrackTopPx + startFrac * latestUsableTrackPx
                                            scrubbedListIndex = FastScrollerMath.bubbleListIndexForFraction(
                                                fraction = startFrac,
                                                totalItemCount = listState.layoutInfo.totalItemsCount,
                                            )
                                            lastDetentBucket = scrubbedListIndex / 12
                                        } else {
                                            // Freeze target ghost side ONCE at drag entry — never read live dockedRight during fadeOut!
                                            dropGhostOnLeft = startDockedRight
                                            showDropGhost = false
                                            crossedSwapLine = false
                                        }
                                    }
                                }

                                when (mode) {
                                    FastScrollerDragMode.VERTICAL_SCRUB -> {
                                        change.consume()
                                        val curTrackTop = latestTrackTopPx
                                        val curUsableTrack = latestUsableTrackPx
                                        val nextY = (startThumbY + cumDy).coerceIn(curTrackTop, curTrackTop + curUsableTrack)
                                        val nextFrac = ((nextY - curTrackTop) / curUsableTrack).coerceIn(0f, 1f)
                                        scrubFraction = nextFrac

                                        val info = listState.layoutInfo
                                        val vis = info.visibleItemsInfo
                                        val avgRow = if (vis.isNotEmpty()) {
                                            vis.sumOf { it.size }.toFloat() / vis.size.toFloat()
                                        } else {
                                            72f
                                        }
                                        val effectiveRows = FastScrollerMath.effectiveVisibleRows(
                                            viewportHeightPx = info.viewportSize.height,
                                            beforeContentPaddingPx = info.beforeContentPadding,
                                            afterContentPaddingPx = info.afterContentPadding,
                                            avgRowHeightPx = avgRow,
                                        )
                                        val (targetIdx, targetOff) = FastScrollerMath.scrollTargetFromFraction(
                                            fraction = nextFrac,
                                            totalItemCount = info.totalItemsCount,
                                            effectiveVisibleRows = effectiveRows,
                                            avgRowHeightPx = avgRow,
                                        )
                                        val bubbleIdx = FastScrollerMath.bubbleListIndexForFraction(
                                            fraction = nextFrac,
                                            totalItemCount = info.totalItemsCount,
                                        )
                                        scrubbedListIndex = bubbleIdx
                                        scrubChannel.trySend(
                                            ScrubDispatch(
                                                index = targetIdx,
                                                offsetPx = targetOff,
                                                avgRowHeightPx = avgRow,
                                                fraction = nextFrac,
                                            ),
                                        )

                                        val bucket = bubbleIdx / 12
                                        val nowMs = SystemClock.uptimeMillis()
                                        if (bucket != lastDetentBucket && nowMs - lastTickUptimeMs >= 48L) {
                                            lastDetentBucket = bucket
                                            lastTickUptimeMs = nowMs
                                            latestTactile?.tabSwitch()
                                        }
                                    }
                                    FastScrollerDragMode.SIDE_SWAP -> {
                                        change.consume()
                                        val curLeft = latestLeftDockXPx
                                        val curRight = latestRightDockXPx
                                        val curSpan = latestCrossSpanPx
                                        val absNorm = FastScrollerMath.computeSideSwapNorm(
                                            anchorXPx = anchorX,
                                            dxFromDownPx = cumDx,
                                            leftDockXPx = curLeft,
                                            rightDockXPx = curRight,
                                        )
                                        // Drive single authoritative dockXAnim synchronously via UNDISPATCHED!
                                        lastSideSwapNorm = absNorm
                                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                            dockXAnim.snapTo(absNorm)
                                        }

                                        val dockOriginX = if (startDockedRight) curRight else curLeft
                                        val curX = curLeft + absNorm * curSpan
                                        val inwardSigned = curX - dockOriginX
                                        val movedInwardPx = if (startDockedRight) (-inwardSigned).coerceAtLeast(0f) else inwardSigned.coerceAtLeast(0f)
                                        showDropGhost = movedInwardPx > latestInwardThresholdPx

                                        val nowCrossed = movedInwardPx / curSpan >= FastScrollerMath.SIDE_SWAP_COMMIT_FRACTION
                                        if (nowCrossed != prevCrossed) {
                                            prevCrossed = nowCrossed
                                            crossedSwapLine = nowCrossed
                                            if (nowCrossed) {
                                                latestTactile?.tabSwitch()
                                            }
                                        }
                                    }
                                    FastScrollerDragMode.NONE -> {
                                        change.consume()
                                    }
                                }
                            }

                            when (mode) {
                                FastScrollerDragMode.NONE -> {
                                    // Tap or Double-Tap on pill -> Double-tap scrolls smoothly to top + expands TopAppBar!
                                    val nowMs = SystemClock.uptimeMillis()
                                    if (nowMs - lastTapUptimeMs <= doubleTapTimeout) {
                                        lastTapUptimeMs = 0L
                                        latestTactile?.modeSwitch()
                                        scope.launch {
                                            val topState = latestTopAppBarState
                                            if (latestReduceMotion) {
                                                listState.scrollToItem(0)
                                                topState.heightOffset = 0f
                                                topState.contentOffset = 0f
                                            } else {
                                                launch { listState.animateScrollToItem(0) }
                                                launch {
                                                    topState.contentOffset = 0f
                                                    val startOff = topState.heightOffset
                                                    if (startOff != 0f) {
                                                        val anim = Animatable(startOff)
                                                        anim.animateTo(0f, folmeSpring(damping = 0.86f, response = 0.30f)) {
                                                            topState.heightOffset = value
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        lastTapUptimeMs = nowMs
                                    }
                                }
                                FastScrollerDragMode.SIDE_SWAP -> {
                                    val curLeft = latestLeftDockXPx
                                    val curRight = latestRightDockXPx
                                    val curSpan = latestCrossSpanPx
                                    val vx = velocityTracker.calculateVelocity().x
                                    val dockOriginX = if (startDockedRight) curRight else curLeft
                                    val releaseX = curLeft + lastSideSwapNorm * curSpan
                                    val signedDragX = releaseX - dockOriginX
                                    val shouldSwap = FastScrollerMath.shouldCommitSideSwap(
                                        dragX = signedDragX,
                                        dockedRight = startDockedRight,
                                        crossWidthPx = curSpan,
                                        velocityXPxPerSec = vx,
                                    )
                                    val releaseVelNorm = (vx / curSpan).coerceIn(-12f, 12f)
                                    showDropGhost = false
                                    crossedSwapLine = false
                                    if (shouldSwap) {
                                        latestTactile?.modeSwitch()
                                        releaseVelocityNormRef[0] = releaseVelNorm
                                        latestOnDockedSideChange(!startDockedRight)
                                    } else {
                                        val backTarget = if (startDockedRight) 1f else 0f
                                        scope.launch {
                                            if (latestReduceMotion) {
                                                dockXAnim.snapTo(backTarget)
                                            } else {
                                                dockXAnim.animateTo(
                                                    targetValue = backTarget,
                                                    animationSpec = folmeSpring(damping = 0.72f, response = 0.30f),
                                                    initialVelocity = releaseVelNorm,
                                                )
                                            }
                                        }
                                    }
                                }
                                FastScrollerDragMode.VERTICAL_SCRUB -> {
                                    val topState = latestTopAppBarState
                                    val collapsed = topState.collapsedFraction
                                    if (collapsed > 0.01f && collapsed < 0.99f && topState.heightOffsetLimit < 0f) {
                                        val settleTarget = if (collapsed < 0.5f) 0f else topState.heightOffsetLimit
                                        scope.launch {
                                            if (latestReduceMotion) {
                                                topState.heightOffset = settleTarget
                                                if (settleTarget == 0f) topState.contentOffset = 0f
                                            } else {
                                                val anim = Animatable(topState.heightOffset)
                                                anim.animateTo(settleTarget, folmeSpring(damping = 0.86f, response = 0.28f)) {
                                                    topState.heightOffset = value
                                                }
                                                if (settleTarget == 0f) topState.contentOffset = 0f
                                            }
                                        }
                                    }
                                }
                            }
                        } finally {
                            gestureActive = false
                            isPressed = false
                            dragMode = FastScrollerDragMode.NONE
                            showDropGhost = false
                            crossedSwapLine = false
                            wakeToken++
                        }
                    }
                },
        )
    }
}
