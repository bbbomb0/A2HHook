// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.components

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Pure-JVM testable policy for toggleable predictive back gestures across all overlays, dialogs,
 * bottom sheets, and subpages.
 */
object PredictiveBackPolicy {
    /** True when back gestures must intercept silently with ZERO predictive preview animation. */
    fun shouldGuardWithoutPreview(
        canPop: Boolean,
        predictiveEnabled: Boolean,
        reduceMotion: Boolean,
    ): Boolean = canPop && (!predictiveEnabled || reduceMotion)

    /** True when live finger-following predictive back preview animations should run. */
    fun shouldUsePredictivePreview(
        canPop: Boolean,
        predictiveEnabled: Boolean,
        reduceMotion: Boolean,
    ): Boolean = canPop && predictiveEnabled && !reduceMotion
}

/**
 * High-priority LIFO back interceptor built on `androidx.navigationevent.compose.NavigationBackHandler`
 * (the exact same `LocalNavigationEventDispatcherOwner` used internally by Miuix `OverlayDialog`,
 * `OverlayBottomSheet`, and `NavDisplay`).
 *
 * Place INSIDE a dialog/sheet/subpage content block (and AFTER any nested `NavDisplay`) so that when
 * `enabled == true` (i.e. user turned OFF「预测性返回手势」or enabled「减少动态效果」), it sits on top
 * of the LIFO dispatcher stack:
 * - During edge-swipe (`onBackStarted` / `onBackProgressed`): absorbs progress silently so Miuix's
 *   internal `DialogContentLayout`, `BottomSheetContentLayout`, and `NavDisplay` play **ZERO**
 *   shrink/scale/slide/dim preview animation.
 * - On release (`onBackCompleted`): hides IME, clears focus, and invokes [onBack] cleanly.
 * - When `enabled == false`: yields 100% to Miuix's native full predictive-back animations.
 */
@Composable
fun NonPredictiveBackGuard(
    enabled: Boolean,
    onBack: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val currentOnBack by rememberUpdatedState(onBack)
    val navState = rememberNavigationEventState(currentInfo = NavigationEventInfo.None)
    NavigationBackHandler(
        state = navState,
        isBackEnabled = enabled,
        onBackCancelled = {},
        onBackCompleted = {
            focusManager.clearFocus()
            keyboard?.hide()
            currentOnBack()
        },
    )
}

/**
 * Toggleable AndroidX `PredictiveBackHandler` container for non-Miuix-overlay surfaces
 * (`MainTabsShell` and `CustomBgCropperOverlay`):
 *
 * - When `canPop == false`: BOTH handlers are disabled so Android 16/17 native system
 *   back-to-home animation passes straight through untouched.
 * - When `canPop == true && predictiveEnabled && !reduceMotion`: tracks live swipe `progress`
 *   and `swipeEdge`, rendering smooth scale/translation/alpha preview and springing back on cancel.
 * - When `canPop == true && (!predictiveEnabled || reduceMotion)`: delegates to [NonPredictiveBackGuard]
 *   on the unified `LocalNavigationEventDispatcherOwner` LIFO stack (zero preview animation, normal back on release).
 */
@Composable
fun PredictiveBackContainer(
    canPop: Boolean,
    predictiveEnabled: Boolean,
    reduceMotion: Boolean,
    onPop: () -> Unit,
    content: @Composable (Modifier) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val currentOnPop by rememberUpdatedState(onPop)
    val progress = remember { Animatable(0f) }
    var swipeEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }

    val usePredictive = PredictiveBackPolicy.shouldUsePredictivePreview(
        canPop = canPop,
        predictiveEnabled = predictiveEnabled,
        reduceMotion = reduceMotion,
    )
    val guardWithoutPreview = PredictiveBackPolicy.shouldGuardWithoutPreview(
        canPop = canPop,
        predictiveEnabled = predictiveEnabled,
        reduceMotion = reduceMotion,
    )

    NonPredictiveBackGuard(
        enabled = guardWithoutPreview,
        onBack = { currentOnPop() },
    )

    PredictiveBackHandler(enabled = usePredictive) { backEvents ->
        try {
            backEvents.collect { event ->
                swipeEdge = event.swipeEdge
                progress.snapTo(event.progress.coerceIn(0f, 1f))
            }
            focusManager.clearFocus()
            keyboard?.hide()
            currentOnPop()
            scope.launch { progress.snapTo(0f) }
        } catch (e: CancellationException) {
            scope.launch {
                progress.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
            }
            throw e
        }
    }

    val p = progress.value
    val previewModifier = if (p > 0.0005f) {
        Modifier.graphicsLayer {
            val scale = 1f - 0.075f * p
            scaleX = scale
            scaleY = scale
            val dir = if (swipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
            translationX = dir * (size.width * 0.055f * p)
            alpha = 1f - 0.10f * p
        }
    } else {
        Modifier
    }

    content(previewModifier)
}
