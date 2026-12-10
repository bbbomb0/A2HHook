// SPDX-License-Identifier: GPL-3.0-or-later
// Upstream Copyright (c) Kyant0 (AndroidLiquidGlass, Apache-2.0) & compose-miuix-ui contributors (Apache-2.0).
// Adapted from tiann/KernelSU (10efe6648aa52e0497bbd686f940832ad05848cf, GPL-3.0-or-later).
// Modified 2026 by @bb_bomb (A2HHook).

package io.github.bbbomb0.a2hhook.ui.glass

import top.yukonga.miuix.kmp.blur.BackdropEffectScope
import top.yukonga.miuix.kmp.blur.colorControls

fun BackdropEffectScope.vibrancy(saturation: Float = 1.40f) {
    colorControls(
        brightness = 0f,
        contrast = 1f,
        saturation = saturation,
    )
}
