<p align="center">
  <img src="a2h-icon-512.png" alt="A2H 音乐触感 / A2HHook" width="128" height="128">
</p>

<h1 align="center">A2H 音乐触感 · A2HHook</h1>

<p align="center">
  <strong>Redmi K80 Ultra (<code>dali</code>) 全路由硬件音乐触感引擎：混合双路径声场触感（<code>v3.0.0</code>）&amp; 轻量原厂直通版（<code>v2.0.0-lite</code>）</strong>
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0--or--later-blue.svg" alt="License: GPL-3.0-or-later"></a>
  <img src="https://img.shields.io/badge/Android-15%20%7C%2016%20%7C%2017%20(HyperOS%202%2F3%2F4)-3DDC84.svg" alt="Android 15-17 / HyperOS 2-4">
  <img src="https://img.shields.io/badge/Device-Redmi%20K80%20Ultra%20(dali)%20%7C%20MT6991%20%7C%20CS40L26A-FF6900.svg" alt="Redmi K80 Ultra dali / MT6991 / CS40L26A">
  <img src="https://img.shields.io/badge/Root-KernelSU%20%7C%20ReSukiSU%20%7C%20Magisk-8A2BE2.svg" alt="KernelSU / ReSukiSU / Magisk">
  <a href="https://github.com/bbbomb0/A2HHook/releases/tag/v3.0.0"><img src="https://img.shields.io/badge/Release-v3.0.0%20%2B%20v2.0.0--lite-brightgreen.svg" alt="Release v3.0.0 + v2.0.0-lite"></a>
</p>

---

**A2H 音乐触感（A2HHook）** 是专为 **Redmi K80 Ultra（代号 `dali`，MT6991 + Cirrus Logic CS40L26A 线性马达 + CS35L43 双扬声器）** 打造的纯用户态、100% 开源硬件音乐触感模块。

本仓库采用统一双版本 Monorepo 结构，在同一发布标签（[`v3.0.0`](https://github.com/bbbomb0/A2HHook/releases/tag/v3.0.0)）下同时提供：

- **[`full/`](full/) — A2H 音乐触感 `v3.0.0`（推荐）**：**混合双路径架构**（Path 1 扬声器原厂直通 + Path 2 隔离 TDM Slot 2-3 硬件 DSP），完整支持**外放扬声器、后台并发播放、蓝牙耳机、USB-C 有线/DAC 全路由音乐触感**。
- **[`lite/`](lite/) — A2HHook Lite `v2.0.0-lite`**：**纯动态 HAL 原厂轻量版**，专注**外放扬声器原厂音乐触感**，不驻留 DSP 采集管线，极简低开销；支持随时原地覆盖无损升级至 `v3.0.0`。

---

## 版本对比矩阵（v3.0.0 vs v2.0.0-lite）

| 维度 | A2H 音乐触感 `v3.0.0`（[`full/`](full/)） | A2HHook Lite `v2.0.0-lite`（[`lite/`](lite/)） |
| --- | --- | --- |
| **模块版本 / `versionCode`** | `v3.0.0` / `3000` | `v2.0.0-lite` / `2000` |
| **发布包文件名** | `a2h_hook_v3.0.0.zip` | `a2h_hook_v2.0.0-lite.zip` |
| **发布包体积** | `2.14 MB`（`2,239,996` 字节，22 项） | `2.25 MB`（`2,361,802` 字节，19 项） |
| **SHA-256** | `808432b52533d9ebf6a70a376b5d76d15488b45311896103bf0bcfe3a9319ad0` | `2df288bc20157f943816c1b0006979f826be8f601eb864032cc3bc6f9445356b` |
| **核心架构** | **混合双路径**：Path 1 原厂直通 + Path 2 隔离 TDM Slot 2-3 硬件 DSP (`a2h_dsp`) | **单路径原厂直通**：纯动态 HAL 适配 (`a2hd` + `a2hctl` + `helper.dex`) |
| **支持音频路由** | 外放扬声器、**蓝牙耳机（A2DP/BLE）、USB-C 耳机/DAC、3.5mm 模拟**、后台并发 | 外放扬声器原厂通路（全局 / 10 槽自定义白名单） |
| **并发与隔离保护** | `CS35L43` 12 控项扬声器硬隔离 + `dsp_lease.lock` Non-Adoption + 通话零采集硬阻断 | 原厂 HAL 并发/后台策略控制 + 通话/非扬声器安全边界 |
| **动态 HAL 适配** | Tier-0 / Tier-1 `dali` 15/15 动态解析，零硬编码 ROM 偏移 | Tier-0 / Tier-1 `dali` 15/15 动态解析，零硬编码 ROM 偏移 |
| **伴侣应用 & WebUI** | 原生 Miuix `0.9.4` 伴侣 APK + 离线 WebUI 对齐（含 DSP / 路由 / 外观设置） | 原生 Miuix `0.9.4` 伴侣 APK + 离线 WebUI 对齐（精简原厂控制项） |
| **快捷设置（QS）磁贴** | 支持（全局/白名单切换、后台音乐触感、长按直达伴侣界面） | 支持（全局/白名单切换、后台音乐触感、长按直达伴侣界面） |
| **热更新 & 原地覆盖升级** | 支持 `hotinstall.sh` 与从 `v2.0.0-lite` **原地无损覆盖升级** | 共享同模块 ID / 包名 / 签名，可随时原地覆盖升级至 `v3.0.0` |
| **适用人群** | 追求全路由（蓝牙/USB/外放/后台并发）完整硬件音乐触感的用户 | 仅需外放扬声器原厂音乐触感、偏好极简架构的用户 |

---

## 技术深度解析

### 1. Hybrid 2-Path 混合双路径架构（`v3.0.0`）

- **Path 1 — 扬声器原厂直通**：当音频输出至内置扬声器且满足策略时，直接走系统原厂 `audio.primary.mediatek.so` -> `CS40L26A` 通路，保持最低功耗与原厂零额外延迟。
- **Path 2 — 匿名 `pipefs` + 隔离 TDM Slot 2-3 硬件 DSP（`a2h_dsp`）**：当用户佩戴**蓝牙耳机 / USB 耳机 / DAC**，或处于多应用后台并发场景时，宿主纯 C DSP 经匿名 `pipefs` 实时接收 PCM（绝不落盘），完成独立实现的 Butterworth 双二阶滤波与自适应增益包络后，通过硬件 TDM 通路直驱线性马达。

```text
[媒体音频流]
   ├─► Path 1 (外放原厂直通) ──► 动态 HAL 适配 (Tier-0/Tier-1) ──► CS40L26A 原厂 A2H
   └─► Path 2 (蓝牙/USB/并发) ──► 匿名 pipefs ──► a2h_dsp (纯 C 双二阶滤波)
                                                       │
                                                       ▼
                               DL3 ──► I2SOUT4_CH3/CH4 ──► CS40L26A ASP A2H Slot 2
                                                       │
                                       (CS35L43 12 控项扬声器硬隔离，耳机下零外放串音)
```

### 2. Tier-0 / Tier-1 动态 HAL 解析（零硬编码偏移）

- 完全摒弃脆弱的固定 ROM 偏移表与版本号硬编码，通过运行期映射 HAL 的 **ELF 符号（Tier-0）** 与 **AArch64 指令控制流/语义锚点（Tier-1）** 动态派生目标地址。
- 在 Redmi K80 Ultra (`dali`) **15/15** 跨版本归档固件（覆盖 HyperOS 2 / HyperOS 3 / HyperOS 4 / Android 15–17）上均通过静态与事务校验；任何锚点缺失、多命中或未知机器码均 **fail-closed 拒绝写入并全量回滚**。
- 纯用户态事务写入配合双写与 EL0 I-cache 同步，**不修改 `system/` 或 `vendor/` 分区**，不依赖 Dobby 或 Zygisk 注入库。

### 3. K80U TDM 硬件路由、12 控项扬声器隔离与安全租约

- **TDM Slot 2-3 精准驱动**：直通 `DL3 -> I2SOUT4_CH3/CH4 -> CS40L26A ASP A2H Slot 2`，释放 `CS40L26A` 硬件音频触感 DSP 的真实低频响应与瞬态细节。
- **12 控项 `CS35L43` 扬声器隔离**：在非外放场景启动 TDM 通路时，精确锁定左右/上下 `CS35L43` 功放 12 项关键混音与静音控项，杜绝耳机播放时扬声器漏音；停止或异常退出时原子恢复全部 ALSA 控项与 IRQ 状态。
- **1.9 ms 内核无缝 ASP 恢复**：配合低开销状态机与内核级 ASP 快速恢复路径，消除切歌、系统按键震动或短提示音打断后的卡顿与掉振。
- **`dsp_lease.lock` Non-Adoption 安全锁 & 隐私边界**：严格校验证书/PID/启动时间所有权，拒绝接管异常僵尸锁；检测到通话、语音或录音场景时硬阻断采集，100% 离线运行、零网络权限依赖、零遥测上报。

---

## 安装与原地无损升级指南

### 环境要求

- **设备**：Redmi K80 Ultra（`dali`，MT6991 + CS40L26A）
- **系统**：HyperOS 2 / HyperOS 3 / HyperOS 4（Android 15 / 16 / 17）
- **Root 管理器**：KernelSU / ReSukiSU / Magisk v20.4+

### 全新安装

1. 从 [GitHub Releases (`v3.0.0`)](https://github.com/bbbomb0/A2HHook/releases/tag/v3.0.0) 或下方蓝奏云镜像下载对应版本 ZIP（推荐 `a2h_hook_v3.0.0.zip`），核对 SHA-256。
2. 在 **KernelSU / ReSukiSU / Magisk** 模块页选择 ZIP 刷入并**重启设备**。
3. 重启后可通过以下任意方式管理：
   - **伴侣应用**：桌面启动 **A2H 音乐触感**（若首次使用，请在 Root 管理器中授予 `io.github.bbbomb0.a2hhook` Root 权限）。
   - **管理器 WebUI**：在 KernelSU / ReSukiSU 模块列表中点击本模块的 **WebUI** 图标。
   - **控制中心磁贴**：在系统控制中心添加 **A2H 全局音乐触感** / **后台音乐触感** 磁贴（点击切换，长按直达伴侣界面）。

### 从 `v2.0.0-lite` 原地无损覆盖升级至 `v3.0.0`

- `v2.0.0-lite` 与 `v3.0.0` 使用完全相同的模块 ID（`a2h_hook`）、伴侣包名（`io.github.bbbomb0.a2hhook`）和签名证书。
- **无需卸载旧版**：直接在 Root 管理器中刷入 `a2h_hook_v3.0.0.zip`（或通过 `hotinstall.sh` 热更新）并重启，即可**100% 保留**既有的 10 槽白名单、`config.json`、外观偏好与 Root 授权。

### 安全回滚与卸载

- **模块卸载**：在 Root 管理器中卸载模块并重启，`uninstall.sh` 将自动清理伴侣应用、运行时锁文件与临时状态，系统音频与马达状态完全还原。
- **应急回滚脚本**（`v3.0.0`）：如调试期间需立即恢复原厂音频控项与 HAL 状态，可执行 `full/scripts/ROLLBACK.sh`。

---

## 从源码构建（Build From Source）

### 构建依赖

- **Android NDK**：`r26d`（通过 `ANDROID_NDK_HOME` 或本地工具目录提供）
- **Android SDK**：API 35/36 Build-Tools 与 Platform-Tools（`adb`）
- **JDK**：JDK 21
- **Python**：Python 3.10+
- **签名配置（可选）**：伴侣 APK 发布签名通过外部 `signing.properties` 或环境变量 `A2H_STORE_PASSWORD` / `A2H_KEY_PASSWORD` 注入；未配置时可按 Gradle 默认调试签名构建。

### 构建 `v3.0.0`（`full/`）

```bash
cd full
# 1. 编译原生 ARM64 二进制 (a2hd, a2hctl, a2h_dsp)、helper.dex、Miuix 伴侣 APK 并打包模块 ZIP
python scripts/build.py

# 2. 运行离线主机单元测试与发布包完整性门禁
python scripts/verify_device.py host

# 3. （可选）连接已 Root 的 K80U 设备运行全套只读/功能真机校验
ANDROID_SERIAL=<your_device_serial> python scripts/verify_device.py all
```

构建产物输出至 `full/build/out/a2h_hook_v3.0.0.zip`。

### 构建 `v2.0.0-lite`（`lite/`）

```bash
cd lite
# 编译原生 ARM64 二进制 (a2hd, a2hctl)、helper.dex、Miuix 伴侣 APK 并打包模块 ZIP
python scripts/build.py

# 运行主机单元测试
python -m unittest discover -s tests
```

构建产物输出至 `lite/build/out/a2h_hook_v2.0.0-lite.zip`。

> 也可在 `full/companion/` 或 `lite/companion/` 目录下直接运行 `./gradlew :app:testDebugUnitTest` 执行伴侣应用 JVM 单元测试。

---

## 下载渠道与社区

| 渠道 | 版本 / 文件 | 链接 / 信息 |
| --- | --- | --- |
| **GitHub Release（推荐）** | `v3.0.0`（含 Full + Lite + `SHA256SUMS.txt`） | https://github.com/bbbomb0/A2HHook/releases/tag/v3.0.0 |
| **蓝奏云镜像（Full `v3.0.0`）** | `a2h_hook_v3.0.0.zip` | https://a2hhook.lanzoub.com/iTk6f4jaukla（密码：`A2H`） |
| **蓝奏云镜像（Lite `v2.0.0-lite`）** | `a2h_hook_v2.0.0-lite.zip` | https://a2hhook.lanzoub.com/i3xpo4hmqo8h（密码：`A2H`） |
| **QQ 交流群** | 反馈、实机测试与版本通知 | `778505328` |

### 发布包 SHA-256 校验值

```text
808432b52533d9ebf6a70a376b5d76d15488b45311896103bf0bcfe3a9319ad0  a2h_hook_v3.0.0.zip
2df288bc20157f943816c1b0006979f826be8f601eb864032cc3bc6f9445356b  a2h_hook_v2.0.0-lite.zip
```

---

## 致谢与开源许可

### 特别鸣谢（支持者）

衷心感谢以下社区伙伴对 A2HHook 研发、实机测试与持续迭代的大力支持：

- **叶MiManchi** — https://www.coolapk.com/u/31719171
- **三月未来可七** — https://www.coolapk.com/u/22949572
- **凡a心** — https://www.coolapk.com/u/12028269

### 开源组件与参考项目

本项目站在优秀开源社区的肩膀上，向以下项目及贡献者致敬（完整版本、提交哈希与条款见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) 与 [`licenses/`](licenses/)）：

- **[Miuix](https://github.com/compose-miuix-ui/miuix)** (`Apache-2.0`) — 原生 HyperOS 风格 Jetpack Compose UI 组件库
- **[KernelSU](https://github.com/tiann/KernelSU)** (`GPL-3.0-or-later`) — 液态玻璃底栏分层架构与离线 WebUI 虚拟接口参考
- **[MikuRay](https://github.com/HatsuneMikuUwU/MikuRay)** (`GPL-3.0-or-later`) — 2D 弹性阻尼与过冲回弹物理交互参考
- **[AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)** (`Apache-2.0`) — 液态玻璃光学着色管线参考
- **[Magisk](https://github.com/topjohnwu/Magisk)** (`GPL-3.0-or-later`) — 模块安装引导脚本 (`update-binary`)
- **[MaterialKolor](https://github.com/jordond/MaterialKolor)** (`MIT` + `Apache-2.0`) — 动态配色算法
- **[Lucide Icons](https://github.com/lucide-icons/lucide)** (`ISC` + `MIT`) — 矢量图标集

### 许可证

A2H 音乐触感（A2HHook）原创代码按 **[GNU General Public License v3.0 or later (`GPL-3.0-or-later`)](LICENSE)** 开源分发。任何再分发或衍生作品必须遵守 GPLv3+ 条款并公开对应源码；贡献合入规范见 [`CONTRIBUTING.md`](CONTRIBUTING.md)。
