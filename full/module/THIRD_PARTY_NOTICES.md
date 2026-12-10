# 第三方组件与开源署名 (A2H 音乐触感 / A2HHook v3.0.0)

A2H 音乐触感 (A2HHook) 原创代码按 **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)** 分发；完整条款见 `LICENSE`。

| # | 组件 | 固定版本 / 来源 | 许可证 / 归属 |
| :-: | --- | --- | --- |
| 1 | A2H 音乐触感 (A2HHook) | v3.0.0 (`versionCode 3000`)；混合双路径声场触感引擎、伴侣应用与模块 WebUI 原创代码；`https://github.com/bbbomb0/A2HHook` | `GPL-3.0-or-later`，Copyright (c) 2026 @bb_bomb |
| 2 | Miuix (`ui / preference / blur / nav / shader / squircle / core`) | `0.9.4`，源码提交 `39c40f99844227b853f0049a0933b1f3ae6c00ba`；`https://github.com/compose-miuix-ui/miuix` | `Apache-2.0`，compose-miuix-ui contributors |
| 3 | MaterialKolor (`material-color-utilities`) | `5.0.1`（`miuix-ui-android` 传递运行时依赖，内含 Google `material-color-utilities` 动态配色算法）；`https://github.com/jordond/MaterialKolor` | `MIT` + `Apache-2.0`，Copyright (c) Jordon de Hoog；Google LLC（见 `licenses/MIT-MaterialKolor.txt`） |
| 4 | KernelSU UI 液态玻璃与 WebUI 参考 | 提交 `10efe6648aa52e0497bbd686f940832ad05848cf` / `ksud 28db74f6f4692e97006ce9ebd8b19b9cc614b5b7`；悬浮液态玻璃底栏分层架构与离线 WebUI 虚拟样式接口（仅用户态 UI 部分）；`https://github.com/tiann/KernelSU` | `GPL-3.0-or-later`，KernelSU contributors |
| 5 | MikuRay 2D 弹性阻尼交互参考 | `master`（`BlurBottomStatusController` 2D 橡皮筋弹性拖拽与过冲回弹物理设计参考）；`https://github.com/HatsuneMikuUwU/MikuRay` | `GPL-3.0-or-later`，HatsuneMikuUwU & MikuRay contributors（基于 `2dust/v2rayNG`） |
| 6 | Kyant0 / AndroidLiquidGlass | `Lens` / `Vibrancy` / `CombinedBackdrop` / `InnerShadow` 光学着色管线参考（经 Miuix Example 适配）；`https://github.com/Kyant0/AndroidLiquidGlass` | `Apache-2.0`，Kyant0 & compose-miuix-ui contributors |
| 7 | Magisk Module Installer (`update-binary`) | `META-INF/com/google/android/update-binary`（Magisk v20.4+ 模块安装引导脚本）；`https://github.com/topjohnwu/Magisk` | `GPL-3.0-or-later`，John Wu (topjohnwu) & Magisk contributors |
| 8 | AndroidX Compose & Compose Multiplatform | Compose BOM `2026.09.00`、`Activity 1.13.0`、`Core-KTX 1.18.0`、`Lifecycle 2.11.0`、`NavigationEvent 1.1.2`、`Collection 1.5.0`、`Concurrent-Futures 1.1.0`、`Graphics-Path`、JetBrains Compose `1.12.0`；`https://android.googlesource.com/platform/frameworks/support` | `Apache-2.0`，The Android Open Source Project；JetBrains s.r.o. |
| 9 | Kotlin / kotlinx / Poko / Gradle Wrapper | Kotlin `2.4.20`、`kotlinx.serialization 1.11.0`、`kotlinx.coroutines 1.9.0`、`kotlinx.collections.immutable 0.5.1`、`JetBrains Annotations 23.0.0`、`Poko Annotations 0.23.1`、Gradle Wrapper `9.7.1`；`https://github.com/JetBrains/kotlin` | `Apache-2.0`，JetBrains s.r.o.；Drew Hamilton；Gradle Inc. |
| 10 | Lucide Icons（含 115 个 Feather 衍生图标） | 上游快照 `be09619c1c1124ad09c19fc3e87ee3b939409bbd` / `53fab88ff9d1b48f4704b5b5b560d6b4d560bf4c`；`https://github.com/lucide-icons/lucide` | `ISC` + `MIT`（Copyright (c) 2026 Lucide Icons and Contributors；Copyright (c) 2013-present Cole Bemis），见 `licenses/Lucide.txt` |
| 11 | AOSP HapticGenerator / Android NDK Bionic / Cirrus CS40L26 & CS35L43 / Linux ALSA UAPI | Android / Linux mainline UAPI 头文件与公开硬件寄存器/控制项接口语义；`https://source.android.com` | `Apache-2.0` / `BSD-2/3-Clause` / `GPL-2.0-only WITH Linux-syscall-note`，AOSP；Linux Kernel Contributors；Cirrus Logic |

完整许可证原文随模块放置于 `LICENSE`、`licenses/Apache-2.0.txt`、`licenses/MIT-MaterialKolor.txt` 与 `licenses/Lucide.txt`（伴侣应用内置于 `assets/` 同名文件），100% 离线可查。

## 商标与测试依赖声明
- **100% 纯开源分发**：本模块 ZIP 与伴侣 APK 不内置任何非开源壁纸或专有二进制依赖；自定义背景图仅由用户在设备本地相册自选并保存于应用私有目录。
- **仅用于开发与主机单元测试的依赖（不进入分发包）**：**JUnit `4.13.2`**（`EPL-1.0`）与 **Hamcrest Core `1.3`**（`BSD-3-Clause`）仅在 `companion/app/build.gradle.kts` 中以 `testImplementation` 声明用于主机 JVM 单元测试，**绝不编译或打包进入 `a2h_companion.apk` 或模块 ZIP**，与 `GPL-3.0-or-later` 无链接冲突。
- **第三方品牌标识与个人赞赏码**：伴侣应用中用于跳转与标识的 GitHub、QQ、酷安（CoolApk）、微信支付、支付宝图标均属于各自权利人的注册商标（仅作指示性链接展示），赞赏收款码为作者个人静态图片，均不包含在 `GPL-3.0-or-later` 许可范围内。

## 架构与隐私合规说明
- 纯用户态双路径架构（Path 1 扬声器原厂直通 + Path 2 匿名 pipefs 隔离 TDM Slot 2-3 硬件 DSP），不修改 `system/` 或 `vendor/` 分区，不含 `system/` 或 `vendor/` 挂载目录。
- 默认构建不含 Dobby、Zygisk 注入库或闭源研究库；原生 C 代码中的 SHA-256（FIPS 180-4）与 Butterworth 双二阶滤波均为独立干净实现。
- 伴侣应用与模块复用相同包名（`io.github.bbbomb0.a2hhook`）与只读签名密钥库，支持原地无损覆盖升级并保留既有 `config.json` 与 `webui_prefs.json`。
- 伴侣应用与模块 WebUI 100% 离线运行，零外部 CDN，零遥测上报，通话/语音场景硬阻断零采集，音频 PCM 绝不落盘。
