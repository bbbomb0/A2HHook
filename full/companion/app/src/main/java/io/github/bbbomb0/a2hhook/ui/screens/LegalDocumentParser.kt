// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.ui.screens

import androidx.compose.runtime.Immutable

enum class SpdxTone {
    GPL,
    APACHE,
    PERMISSIVE,
    KERNEL,
}

@Immutable
data class ThirdPartyComponent(
    val id: String,
    val name: String,
    val versionChip: String,
    val spdx: String,
    val spdxTone: SpdxTone,
    val attribution: String,
    val summary: String,
    val noticeDetail: String,
    val repoUrl: String,
    val repoLabel: String,
    val linkedTabIndex: Int? = null, // 1=GPL-3.0, 2=Apache, 3=MIT, 4=Lucide
)

/**
 * 11 canonical structured attribution records synchronized 1:1 with `assets/THIRD_PARTY_NOTICES.txt`,
 * `module/THIRD_PARTY_NOTICES.md`, and KSUWebUI (`webroot/index.html`).
 */
val ThirdPartyComponents: List<ThirdPartyComponent> = listOf(
    ThirdPartyComponent(
        id = "a2hhook",
        name = "A2H 音乐触感 (A2HHook)",
        versionChip = "v3.0.0 · 3000",
        spdx = "GPL-3.0-or-later",
        spdxTone = SpdxTone.GPL,
        attribution = "Copyright © 2026 @bb_bomb",
        summary = "混合双路径声场触感引擎、音频策略守护进程、原生伴侣应用与模块 WebUI 原创代码。",
        noticeDetail = "本项目原创代码按 GNU General Public License v3.0 or later 分发。完整许可证全文见内置 GPL-3.0 标签页；支持从 v2 原地无损升级。",
        repoUrl = "https://github.com/bbbomb0/A2HHook",
        repoLabel = "github.com/bbbomb0/A2HHook",
        linkedTabIndex = 1,
    ),
    ThirdPartyComponent(
        id = "miuix",
        name = "Miuix",
        versionChip = "0.9.4 · 39c40f99",
        spdx = "Apache-2.0",
        spdxTone = SpdxTone.APACHE,
        attribution = "compose-miuix-ui contributors",
        summary = "HyperOS 风格 Jetpack Compose 组件库（ui / preference / blur / nav / shader / squircle / core）。",
        noticeDetail = "固定版本 0.9.4（源码提交 39c40f99844227b853f0049a0933b1f3ae6c00ba），提供原生毛玻璃渲染管线、预测性返回导航与 Monet Spec2025 色彩系统。",
        repoUrl = "https://github.com/compose-miuix-ui/miuix",
        repoLabel = "github.com/compose-miuix-ui/miuix",
        linkedTabIndex = 2,
    ),
    ThirdPartyComponent(
        id = "materialkolor",
        name = "MaterialKolor (material-color-utilities)",
        versionChip = "5.0.1",
        spdx = "MIT · Apache-2.0",
        spdxTone = SpdxTone.PERMISSIVE,
        attribution = "Copyright © Jordon de Hoog · Google LLC",
        summary = "miuix-ui-android 传递运行时依赖，提供 HCT / Material You 动态色彩生成算法。",
        noticeDetail = "组件坐标 com.materialkolor:material-color-utilities-android:5.0.1（MIT License，Copyright (c) Jordon de Hoog），内含基于 Google material-color-utilities（Apache-2.0）移植的色彩工具；完整 MIT 条款见 MIT 标签页。",
        repoUrl = "https://github.com/jordond/MaterialKolor",
        repoLabel = "github.com/jordond/MaterialKolor",
        linkedTabIndex = 3,
    ),
    ThirdPartyComponent(
        id = "kernelsu_ui",
        name = "KernelSU UI 液态玻璃与 WebUI 参考",
        versionChip = "10efe664 / 28db74f6",
        spdx = "GPL-3.0-or-later",
        spdxTone = SpdxTone.GPL,
        attribution = "KernelSU contributors (tiann/KernelSU)",
        summary = "悬浮液态玻璃底栏分层架构、手势阻尼与离线 WebUI 虚拟样式接口（仅用户态 UI 部分）。",
        noticeDetail = "改编自 tiann/KernelSU 用户态提交 10efe6648aa52e0497bbd686f940832ad05848cf 与 ksud 28db74f6f4692e97006ce9ebd8b19b9cc614b5b7；严格仅参考用户态 GPL-3.0-or-later 代码，不含任何 KernelSU 内核代码或品牌素材。",
        repoUrl = "https://github.com/tiann/KernelSU",
        repoLabel = "github.com/tiann/KernelSU",
        linkedTabIndex = 1,
    ),
    ThirdPartyComponent(
        id = "mikuray",
        name = "MikuRay 2D 弹性阻尼交互参考",
        versionChip = "master (BlurBottomStatus)",
        spdx = "GPL-3.0-or-later",
        spdxTone = SpdxTone.GPL,
        attribution = "HatsuneMikuUwU & MikuRay contributors",
        summary = "悬浮液态玻璃底栏 2D 橡皮筋弹性拖拽与过冲回弹物理交互设计参考。",
        noticeDetail = "参考 HatsuneMikuUwU/MikuRay（基于 2dust/v2rayNG，GPL-3.0-or-later）中 BlurBottomStatusController 的 2D 弹性拉伸交互理念，以独立 Compose 与 CSS/JS 干净实现双曲阻尼与泊松形变物理模型。",
        repoUrl = "https://github.com/HatsuneMikuUwU/MikuRay",
        repoLabel = "github.com/HatsuneMikuUwU/MikuRay",
        linkedTabIndex = 1,
    ),
    ThirdPartyComponent(
        id = "android_liquid_glass",
        name = "Kyant0 / AndroidLiquidGlass",
        versionChip = "Lens · Vibrancy · InnerShadow",
        spdx = "Apache-2.0",
        spdxTone = SpdxTone.APACHE,
        attribution = "Kyant0 & compose-miuix-ui contributors",
        summary = "AGSL 圆角胶囊折射透镜、色散、InnerShadow、CombinedBackdrop 与色彩增强光学着色素线。",
        noticeDetail = "本地 Lens.kt / Vibrancy.kt / CombinedBackdrop.kt / InnerShadow.kt 经固定 Miuix Example 适配移植，按 Apache-2.0 §4(b)/(c) 完整保留上游版权声明与修改记录。",
        repoUrl = "https://github.com/Kyant0/AndroidLiquidGlass",
        repoLabel = "github.com/Kyant0/AndroidLiquidGlass",
        linkedTabIndex = 2,
    ),
    ThirdPartyComponent(
        id = "magisk_installer",
        name = "Magisk Module Installer (update-binary)",
        versionChip = "v20.4+ template",
        spdx = "GPL-3.0-or-later",
        spdxTone = SpdxTone.GPL,
        attribution = "John Wu (topjohnwu) & Magisk contributors",
        summary = "模块刷入包内置标准 Magisk 模块安装引导脚本（META-INF/com/google/android/update-binary）。",
        noticeDetail = "沿用 topjohnwu/Magisk 标准模块安装器引导模板，调用 /data/adb/magisk/util_functions.sh 完成 Magisk / KernelSU 通用刷入流程。",
        repoUrl = "https://github.com/topjohnwu/Magisk",
        repoLabel = "github.com/topjohnwu/Magisk",
        linkedTabIndex = 1,
    ),
    ThirdPartyComponent(
        id = "androidx",
        name = "AndroidX Compose / Activity / Lifecycle / NavigationEvent",
        versionChip = "BOM 2026.09.00 · 1.13.0 · 2.11.0 · 1.1.2",
        spdx = "Apache-2.0",
        spdxTone = SpdxTone.APACHE,
        attribution = "The Android Open Source Project · JetBrains s.r.o.",
        summary = "声明式 UI 运行时、边到边适配、预测性返回导航事件与生命周期感知状态流。",
        noticeDetail = "离线固定依赖：Compose BOM 2026.09.00（含 Graphics-Path）、Activity Compose 1.13.0、Core KTX 1.18.0、Lifecycle 2.11.0、NavigationEvent 1.1.2、Collection 1.5.0、Concurrent-Futures 1.1.0 与 JetBrains Compose 1.12.0。",
        repoUrl = "https://android.googlesource.com/platform/frameworks/support",
        repoLabel = "android.googlesource.com/…/support",
        linkedTabIndex = 2,
    ),
    ThirdPartyComponent(
        id = "kotlin",
        name = "Kotlin / kotlinx / Poko / Gradle Wrapper",
        versionChip = "2.4.20 · 1.11.0 · 1.9.0 · 0.5.1 · 9.7.1",
        spdx = "Apache-2.0",
        spdxTone = SpdxTone.APACHE,
        attribution = "JetBrains s.r.o. · Drew Hamilton · Gradle Inc.",
        summary = "Kotlin 运行时、kotlinx.serialization、kotlinx.coroutines、不可变集合、Poko 注解与 Gradle Wrapper。",
        noticeDetail = "离线固定依赖：Kotlin 2.4.20、kotlinx.serialization 1.11.0、kotlinx.coroutines 1.9.0、kotlinx.collections.immutable 0.5.1、JetBrains Annotations 23.0.0、Poko Annotations 0.23.1 与 Gradle Wrapper 9.7.1（全部 Apache-2.0）。",
        repoUrl = "https://github.com/JetBrains/kotlin",
        repoLabel = "github.com/JetBrains/kotlin",
        linkedTabIndex = 2,
    ),
    ThirdPartyComponent(
        id = "lucide",
        name = "Lucide Icons (含 Feather 衍生)",
        versionChip = "be09619c / 53fab88f",
        spdx = "ISC · MIT",
        spdxTone = SpdxTone.PERMISSIVE,
        attribution = "Lucide Icons Contributors · Copyright © 2013-present Cole Bemis",
        summary = "全套离线矢量图标，已转换为 Android VectorDrawable 与 WebUI 内联 SVG。",
        noticeDetail = "上游快照 be09619c1c1124ad09c19fc3e87ee3b939409bbd（核心图标）与 53fab88ff9d1b48f4704b5b5b560d6b4d560bf4c（蓝牙/路由图标）；完整 ISC 及 115 个 Feather 衍生图标的 MIT 许可见 Lucide 标签页。",
        repoUrl = "https://github.com/lucide-icons/lucide",
        repoLabel = "github.com/lucide-icons/lucide",
        linkedTabIndex = 4,
    ),
    ThirdPartyComponent(
        id = "aosp_alsa",
        name = "AOSP / Bionic NDK / CS40L26 / Linux ALSA UAPI",
        versionChip = "Android & Linux Mainline UAPI",
        spdx = "Apache-2.0 / BSD / GPL-2.0",
        spdxTone = SpdxTone.KERNEL,
        attribution = "AOSP · Linux Kernel Contributors · Cirrus Logic",
        summary = "公开 UAPI 头文件与硬件寄存器/控制项语义参考，支撑纯用户态 ALSA TDM 隔离。",
        noticeDetail = "Linux ALSA UAPI 遵循 GPL-2.0-only WITH Linux-syscall-note，Android NDK Bionic 遵循 BSD-2/3-Clause 与 Apache-2.0，AOSP 遵循 Apache-2.0。仅引用公开硬件接口语义，零内核模块与私有闭源固件复制。",
        repoUrl = "https://source.android.com",
        repoLabel = "source.android.com",
        linkedTabIndex = null,
    ),
)

enum class LegalBlockKind {
    TITLE,
    SECTION_HEADING,
    SUB_CLAUSE,
    DISCLAIMER,
    COLLAPSIBLE_LIST,
    CODE_BOILERPLATE,
    DIVIDER,
    PROSE,
}

@Immutable
data class LegalBlock(
    val kind: LegalBlockKind,
    val text: String,
    val secondaryText: String = "",
    val label: String = "",
    val items: List<String> = emptyList(),
)

private val NUMBERED_HEADING_REGEX = Regex("""^\d+\.\s+[A-Z][\w\s,/'’"-]{1,64}\.?$""")
private val SUB_CLAUSE_REGEX = Regex("""^(\([a-z0-9]+\)|[a-z]\)|\*|-)\s+.*$""")
private val METADATA_KV_REGEX = Regex("""^(Component|Upstream|Note):\s+.*$""")
private val SECTION_KEYWORDS = setOf(
    "preamble",
    "terms and conditions",
    "terms and conditions for use, reproduction, and distribution",
    "end of terms and conditions",
    "isc license",
    "mit license",
    "the mit license (mit) (for the icons listed above)",
    "upstream snapshots:",
)

/**
 * Losslessly reflows ASCII 72–78 column hard-wrapped legal texts (`GPL-3.0`, `Apache-2.0`, `MIT`, `Lucide`)
 * into readable typographic blocks WITHOUT altering any word, spelling, punctuation, or letter case.
 */
fun parseLegalDocument(raw: String): List<LegalBlock> {
    val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
    val rawParagraphs = normalized.split(Regex("\n[ \t]*\n"))
    val out = ArrayList<LegalBlock>(rawParagraphs.size)

    var inBoilerplate = false
    for (paragraph in rawParagraphs) {
        val lines = paragraph.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) continue
        val trimmedSingle = lines.joinToString("\n") { it.trim() }

        // Horizontal divider (`---`)
        if (lines.size == 1 && lines[0].trim().let { it.length >= 3 && it.all { ch -> ch == '-' || ch == '=' } }) {
            out += LegalBlock(LegalBlockKind.DIVIDER, "")
            continue
        }

        // Boilerplate copyright template sections at bottom of GPL-3.0 / Apache-2.0
        val lowerJoined = trimmedSingle.lowercase()
        if (trimmedSingle.startsWith("<one line to give") ||
            trimmedSingle.startsWith("Copyright [yyyy]") ||
            (trimmedSingle.startsWith("show w") || trimmedSingle.startsWith("show c")) ||
            trimmedSingle.startsWith("Gnomovision version") ||
            lowerJoined.startsWith("copyright (c) <year>") ||
            (inBoilerplate && lines.first().startsWith("    ") && lines.size <= 10 &&
                (trimmedSingle.contains("<name of author>") || trimmedSingle.contains("Licensed under the Apache License") ||
                    trimmedSingle.contains("You should have received a copy") || trimmedSingle.contains("This program comes with ABSOLUTELY NO WARRANTY")))
        ) {
            inBoilerplate = true
            out += LegalBlock(LegalBlockKind.CODE_BOILERPLATE, dedentLines(lines))
            continue
        }
        if (inBoilerplate && !lines.first().startsWith("    ")) {
            inBoilerplate = false
        }

        // Centered header blocks (leading >= 8 spaces on all lines, e.g. GNU GENERAL PUBLIC LICENSE)
        if (lines.all { leadingSpaces(it) >= 8 } && lines.size <= 4) {
            val first = lines.first().trim()
            val firstLower = first.lowercase()
            if (lines.size == 1 && (firstLower == "preamble" || firstLower.startsWith("terms and conditions") || firstLower.startsWith("end of terms") || firstLower.startsWith("how to apply"))) {
                out += LegalBlock(LegalBlockKind.SECTION_HEADING, first)
            } else {
                out += LegalBlock(
                    kind = LegalBlockKind.TITLE,
                    text = first,
                    secondaryText = lines.drop(1).joinToString("\n") { it.trim() },
                )
            }
            continue
        }

        // Metadata / bulleted upstream snapshot lines
        if (lines.size >= 2 && lines.first().trim().endsWith(":") && lines.drop(1).all { it.trimStart().startsWith("- ") }) {
            out += LegalBlock(LegalBlockKind.SECTION_HEADING, lines.first().trim().removeSuffix(":"))
            lines.drop(1).forEach { bullet ->
                val clean = bullet.trim().removePrefix("- ").trim()
                out += LegalBlock(LegalBlockKind.SUB_CLAUSE, text = clean, label = "•")
            }
            continue
        }

        // Structured header metadata lines (e.g. Component: / Upstream: / Note: in MIT-MaterialKolor.txt)
        if (lines.size >= 2 && METADATA_KV_REGEX.matches(lines.first().trim())) {
            lines.forEach { line ->
                val trimmed = line.trim()
                val colonIdx = trimmed.indexOf(':')
                if (METADATA_KV_REGEX.matches(trimmed) && colonIdx in 1..12) {
                    val key = trimmed.substring(0, colonIdx + 1)
                    val value = trimmed.substring(colonIdx + 1).trimStart()
                    out += LegalBlock(LegalBlockKind.SUB_CLAUSE, text = value, label = key)
                } else {
                    out += LegalBlock(LegalBlockKind.PROSE, trimmed)
                }
            }
            continue
        }

        // Single-line / short section headings
        val reflowed = joinSoftNewlines(lines)
        val reflowedLower = reflowed.lowercase()
        val isAllCapsShort = lines.size <= 2 && reflowed.length <= 72 &&
            reflowed.any { it.isLetter() } && reflowed.none { it.isLowerCase() }
        val isAppendixHeading = lines.size <= 2 && reflowed.startsWith("APPENDIX:", ignoreCase = true)
        val isHowToApply = lines.size <= 2 && reflowedLower.startsWith("how to apply these terms")
        if (reflowedLower in SECTION_KEYWORDS ||
            isAppendixHeading ||
            isHowToApply ||
            (lines.size == 1 && NUMBERED_HEADING_REGEX.matches(reflowed)) ||
            (isAllCapsShort && !reflowed.endsWith('.'))
        ) {
            out += LegalBlock(LegalBlockKind.SECTION_HEADING, reflowed)
            continue
        }

        // Collapsible comma-separated icon wall (e.g. Lucide 115 Feather-derived icons)
        val commaCount = reflowed.count { it == ',' }
        if (commaCount >= 20 && !reflowed.contains('.')) {
            val iconNames = reflowed.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            out += LegalBlock(
                kind = LegalBlockKind.COLLAPSIBLE_LIST,
                text = reflowed,
                label = "查看全部 ${iconNames.size} 个 Feather 衍生图标名称",
                items = iconNames,
            )
            continue
        }

        // Long ALL-CAPS warranty/liability disclaimer block (ISC / MIT / Apache)
        val letterCount = reflowed.count { it.isLetter() }
        val lowerCount = reflowed.count { it.isLowerCase() }
        if (reflowed.length >= 80 && letterCount >= 40 && lowerCount == 0) {
            out += LegalBlock(LegalBlockKind.DISCLAIMER, reflowed)
            continue
        }

        // Sub-clauses: `(a) ...`, `a) ...`, `* ...`, `- ...`
        val firstTrimmed = lines.first().trim()
        if (SUB_CLAUSE_REGEX.matches(firstTrimmed)) {
            val spaceIdx = reflowed.indexOf(' ')
            if (spaceIdx in 1..6) {
                val marker = reflowed.substring(0, spaceIdx)
                val body = reflowed.substring(spaceIdx + 1).trimStart()
                out += LegalBlock(LegalBlockKind.SUB_CLAUSE, text = body, label = marker)
                continue
            }
        }

        // Default verbatim-word prose with soft ASCII newlines joined into single spaces
        out += LegalBlock(LegalBlockKind.PROSE, reflowed)
    }

    return out
}

/** Splits raw license text into virtualized line chunks for zero-jank verbatim monospace viewing. */
fun parseVerbatimChunks(raw: String, linesPerChunk: Int = 24): List<String> {
    val lines = raw.replace("\r\n", "\n").replace('\r', '\n').lines()
    if (lines.isEmpty()) return emptyList()
    return lines.chunked(linesPerChunk.coerceAtLeast(1)).map { it.joinToString("\n") }
}

private fun leadingSpaces(line: String): Int {
    var count = 0
    for (ch in line) {
        if (ch == ' ') count++ else if (ch == '\t') count += 4 else break
    }
    return count
}

private fun joinSoftNewlines(lines: List<String>): String =
    lines.joinToString(" ") { it.trim() }

private fun dedentLines(lines: List<String>): String {
    val minIndent = lines.minOfOrNull { line ->
        var c = 0
        for (ch in line) if (ch == ' ') c++ else break
        c
    } ?: 0
    return lines.joinToString("\n") { line ->
        if (line.length >= minIndent) line.substring(minIndent) else line.trimStart()
    }
}
