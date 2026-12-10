# 更新日志 (Changelog)

## v3.0.0 — A2H 音乐触感（全功能混合双路径版）

**发布标签**：`v3.0.0`（`versionCode=3000`）｜**源码目录**：[`full/`](full/)｜**发布包**：`a2h_hook_v3.0.0.zip`（`2,239,996` 字节 / `2.14 MB`）

### 核心架构与新特性

- **混合双路径声场触感架构（Hybrid 2-Path Engine）**：
  - **Path 1（扬声器原厂直通）**：保留零延迟、零额外重采样的原厂 CS40L26A 音乐触感体验；动态解析映射 HAL 符号与语义布局，支持 K80 Ultra (`dali`) 全系 HyperOS 2 / 3 / 4（Android 15–17）15/15 固件，零硬编码偏移。
  - **Path 2（隔离 TDM Slot 2-3 硬件 DSP，`a2h_dsp`）**：面向**后台并发播放、蓝牙耳机、USB-C 有线/DAC、耳机与全路由音频**，通过匿名 `pipefs` 实时音频流送入纯 C 宿主 DSP（Butterworth 双二阶低通/带通滤波、自适应包络与零落盘 PCM 管线），直驱 `DL3 -> I2SOUT4_CH3/CH4 -> CS40L26A ASP A2H Slot 2`。
  - **12 控项 `CS35L43` 扬声器硬隔离**：DSP 激活期间锁定上下扬声器功放 12 项关键路由/静音控制项，确保耳机/蓝牙模式下仅线性马达发振、绝不串音至外放扬声器，退出时原子完整还原 ALSA 路由与 IRQ 状态。
  - **1.9 ms 内核无缝 ASP 恢复与 `dsp_lease.lock` Non-Adoption 安全锁**：通话/语音/录音场景硬阻断零采集；与系统震动服务协同，防止并发冲突与僵尸租约。
- **原生 Miuix 伴侣应用 & 离线 WebUI 体验对齐**：
  - 全新 Jetpack Compose + Miuix `0.9.4` 伴侣应用（包名 `io.github.bbbomb0.a2hhook`），支持浅色/深色/跟随系统、自定义壁纸与液态玻璃底栏、实时双路径状态监控、10 槽白名单/全局模式切换、蓝牙/USB/并发路由与 DSP 细粒度调节、快捷设置（QS）磁贴与 100% 离线开源协议查验。
  - 模块内置离线 `webroot/index.html` 与伴侣应用功能对齐，KernelSU / ReSukiSU / Magisk 管理器内开箱即用，零外部 CDN、零遥测。
- **无损原地覆盖升级（`v2.0.0-lite` -> `v3.0.0`）**：
  - 共享模块 ID（`a2h_hook`）、伴侣包名（`io.github.bbbomb0.a2hhook`）与同一签名证书；从 `v2.0.0-lite` 直接覆盖刷入 `v3.0.0` 自动保留既有 `config.json`、白名单、偏好设置与 Root 授权。
  - 新增 `hotinstall.sh` 支持无重启热更新部署与安全回滚脚本 `scripts/ROLLBACK.sh`。
- **100% 纯开源与合规构建**：
  - 零专有厂商 `.so`、零内置非开源壁纸、零 Dobby/Zygisk 注入库；完整收录 `LICENSE`（`GPL-3.0-or-later`）、`THIRD_PARTY_NOTICES.md`（11 项第三方组件署名）及 `licenses/` 许可证原文。

---

## v2.0.0-lite — A2HHook Lite（轻量动态 HAL 原厂版）

**同步发布于**：`v3.0.0` Release（`versionCode=2000`）｜**源码目录**：[`lite/`](lite/)｜**发布包**：`a2h_hook_v2.0.0-lite.zip`（`2,361,802` 字节 / `2.25 MB`）

### 核心特性

- **纯动态 HAL 适配架构（Tier-0 / Tier-1）**：完全移除固定 ROM profile 与硬编码偏移，基于运行期映射 HAL 的 ELF 符号与指令语义动态定位，完整覆盖 Redmi K80 Ultra (`dali`) / MT6991 / CS40L26A 扬声器原厂音乐触感通路。
- **轻量化守护与零常驻 DSP 开销**：仅包含 `a2hd`、`a2hctl` 与 `helper.dex`，不引入 `a2h_dsp` 音频采集与 TDM 路由模块，适合仅需**外放扬声器原厂音乐触感**且追求极简运行占用的用户。
- **现代 Miuix 伴侣应用 + 离线 WebUI + QS 磁贴**：与 `v3.0.0` 共享同源 Miuix 伴侣设计语言、同一签名与同一模块 ID，随时可直接刷入 `a2h_hook_v3.0.0.zip` 无损升级至全功能混合双路径版。

---

## 历史版本摘要（v1.5.x）

> 历史 `v1.5.1` – `v1.5.9.5` 完整源码与逐版提交记录永久保留于 Git 历史与对应历史 Tag（如 [`v1.5.9.5`](https://github.com/bbbomb0/A2HHook/releases/tag/v1.5.9.5)）。

- **v1.5.9.5**（`2026-09-26`）：修复游戏/媒体 UID 原子发布 AAudio session 权限；新增 Magisk v20.4+ `META-INF` 标准 recovery 安装入口；统一“后台音乐触感”正向语义与 QS 磁贴；伴生 APK 改为安全覆盖升级不误删。
- **v1.5.9**：适配 HyperOS 4.0.0.7 Beta（Android 17）inline path；全面移除内置 ROM profile 固定偏移，转向纯 ELF/语义定位；新增 WebUI 日志开关与 Root Bridge SELinux 兼容修复。
- **v1.5.8**：新增播放中全局/白名单即时重算与 `service.sh`/watcher 双层单例锁，解决并发重复触发器问题。
- **v1.5.7 / v1.5.7-fix**：离线 Miuix 风格 WebUI、沉浸式安全区、事件驱动任意普通应用音轨 watcher 与 AudioPolicy 租约回调修复。
- **v1.5.6 / v1.5.6-fix**：项目原创代码正式切换为 `GPL-3.0-or-later` 开源许可；引入控制中心 `TileService` 伴生 APK、32 位游戏输出 flags 与同包名流交接状态机。
