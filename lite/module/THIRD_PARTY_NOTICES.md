# 第三方组件与署名

A2HHook 原创代码按 GPL-3.0-or-later 分发；完整条款见 LICENSE。

| 组件 | 固定版本 / 来源 | 许可证 / 归属 |
| --- | --- | --- |
| Miuix ui / preference / blur / nav | 0.9.4，源码提交 39c40f99844227b853f0049a0933b1f3ae6c00ba；https://github.com/compose-miuix-ui/miuix | Apache-2.0，compose-miuix-ui contributors |
| 本地 Lens.kt | 同一固定 Miuix Example 的 component/liquid/Lens.kt，保留 Copyright 2026 compose-miuix-ui contributors 与 Kyant0/AndroidLiquidGlass 来源 | Apache-2.0，https://github.com/Kyant0/AndroidLiquidGlass |
| AndroidX Compose / Activity / Lifecycle | 版本见 companion/app/build.gradle.kts 与 Compose BOM 2026.09.00；https://android.googlesource.com/platform/frameworks/support | Apache-2.0，The Android Open Source Project |
| Kotlin / kotlinx.serialization | 2.4.20 / 1.11.0；https://github.com/JetBrains/kotlin 与 https://github.com/Kotlin/kotlinx.serialization | Apache-2.0，JetBrains s.r.o. and contributors |
| Gradle wrapper | 9.7.1，wrapper 文件取自固定参考项目后更新分发版本；https://github.com/gradle/gradle | Apache-2.0，Gradle Inc. |

Apache-2.0 完整文本随模块放在 licenses/Apache-2.0.txt，随原生应用放在 assets/Apache-2.0.txt。应用“关于 → 第三方许可”可离线阅读；应用中也包含本项目 GPL 全文。

默认构建不链接、分发或加载 Dobby、Zygisk 注入库及闭源研究库。基线中 Dobby 归档与头文件仅保留在 third_party/legacy_dobby/ 源码历史资料边界，受 Apache-2.0 约束，来源 https://github.com/jmpews/Dobby；不进入默认模块 ZIP。旧版自有注入实现由 Git 基线标签 v1.5.9.5 保存，当前生产构建已移除该选项。

## 2026-10-29 UI adaptation

- KSU floating bar/gesture/highlight helpers are adapted from https://github.com/tiann/KernelSU/tree/10efe6648aa52e0497bbd686f940832ad05848cf. Original upstream Apache-2.0 attributions are retained; KSU modifications are GPL-3.0-or-later. Imported files/hashes are in third_party/ksu-ui.json. Our changes keep the outer panel fixed, remove its rubber band and pressed scale, and suspend device tilt when glass is off. Optical parameters and indicator styling follow that pinned source.
- Lucide SVG icons: https://github.com/lucide-icons/lucide/tree/be09619c1c1124ad09c19fc3e87ee3b939409bbd ; ISC (with retained Feather attribution). Original SVGs, LICENSE and hashes live in third_party/lucide; converted Android vectors are in companion res/drawable. Full license is licenses/Lucide.txt and APK assets/Lucide.txt. No runtime network dependency.
- Launcher/module icon is the user-provided A2HHook/design/export/a2h-icon-512.png, copied unchanged. The previous bitmap is retired. About layout/support artwork is adapted from this project’s fixed v1.5.9.5 source, including all three support options.

Route setting icons: Bluetooth and Headphones from https://github.com/lucide-icons/lucide/tree/53fab88ff9d1b48f4704b5b5b560d6b4d560bf4c/icons . Adapted from SVG to Android VectorDrawable and inline SVG. ISC / Feather-derived MIT notices are retained in licenses/Lucide.txt.


B6 UI layout reference: tiann/KernelSU commit 28db74f6f4692e97006ce9ebd8b19b9cc614b5b7, HomeMiuix, SettingsMiuix, ColorPaletteScreenMiuix, SuperSearchBar, FloatingBottomBar and BlurExt (GPL-3.0). Miuix0.9.4 remains pinned. Header blur uses source radius25f and surface blend0.87; group/list horizontal inset12dp. No KernelSU brand assets, private app data or fonts are included. AndroidX ordinary BackHandler handles the disabled preference; enabled navigation retains Miuix predictive progress/cancel/commit.
