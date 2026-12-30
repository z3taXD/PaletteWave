# PaletteWave

[English](#english) | [简体中文](#简体中文)

<p align="center">
  <img src="docs/preview.png" alt="PaletteWave real-time Fluid Cloud spectrum preview" width="380" />
</p>

---

## 简体中文

**PaletteWave** 是一个专为 **ColorOS 流体云（Fluid Cloud）** 打造的轻量级 **LSPosed / Vector（libxposed API 101/102）** 模块，将音乐播放时胶囊右侧原本固定的预设动效替换为类似 **iPhone 灵动岛** 的实时音频频谱与专辑封面着色效果。

> [!IMPORTANT]
> **兼容性与测试范围说明**：目前本模块**仅在作者自用机型与系统环境上完成实机验证**（**OPPO Find X9s Pro `PME110` · ColorOS 17.0.2 / Android 17 · Vector libxposed API 102**）。
> 其他 OPPO / 一加 / 真我机型及 ColorOS 15 / 16 / 其他 17 小版本**尚未实测，需要自行测试**。如遇到未生效、样式异常、未捕获到音频或闪退等问题，欢迎直接提交 **[Issue](https://github.com/z3taXD/PaletteWave/issues/new/choose)** 反馈！
>
> **非常欢迎大家提出任何使用反馈、体验意见与功能改进建议**（无论是外观样式、动效曲线、更多 ColorOS 版本适配还是新点子，都欢迎在 [Issues](https://github.com/z3taXD/PaletteWave/issues) 中交流或提交 PR）。

- **纯 Kotlin 实现，零 `.so` 原生库**：Release APK 约 145 KB，无 ABI 兼容与热重载链接烦恼。

### 已验证环境

| 机型 | 系统版本 | `SystemUI` / `SystemUIPlugin` | 框架 | 验证结果 |
| :--- | :--- | :--- | :--- | :--- |
| OPPO Find X9s Pro (`PME110`) | ColorOS 17.0.2 (Android 17 / API 37) | `179902` / `17000002` | Vector (libxposed API 102) | ✅ 通过（`pcm-f32-priv` 48 kHz Float32） |
| 其他 ColorOS 15 / 16 / 17 机型 | — | — | LSPosed / Vector (API 101/102) | 🧪 未实测，欢迎自测并反馈 Issue |

### 核心特性

- **三种外观风格实时切换**（修改即时生效，无需重启 SystemUI）：
  - **iOS 灵动岛风格**：6 柱 QuartzCore 连续圆角 + 振幅动态加粗 + 80 ms 实时缓动 / 900 ms 暂停收敛 + 基于 HSP 亮度自适应与 3-pass 高斯模糊的专辑封面 `BitmapShader` 着色遮罩。
  - **混合渐变风格**：iOS 6 柱动态几何 + 专辑封面提取主色竖向渐变。
  - **ColorOS 原生风格**：完全对齐原版 `voice_print_dark` 6 柱位置（72×72 画布），替换为真实音频频谱与封面取色。
- **四级实时音频采集自动降级**：
  1. **48 kHz Mono Float32 特权 PCM 环回**：按播放应用 UID + `USAGE_MEDIA` 隔离，不改变原声输出路由，甚至静音时仍可精确驱动频谱（由 `system` 作用域的局部线程放行支持）。
  2. **48 kHz Mono PCM_16BIT 环回**：不依赖 `system_server` 放行即可直接运行完整 48 kHz Apple 6 频段 FFT。
  3. **全局混音 `Visualizer(0)` 回退**：在自动模式下若检测到播放器声明 `ALLOW_CAPTURE_BY_NONE` 导致 PCM 全零，自动切换至全局混音（内置 8-bit 量化底噪门限），也可在设置页手动指定。
  4. **BouncyBars 兜底动效**：全部采集通道受限时平滑过渡。
- **低功耗与保护机制**：
  - 全部 Hook 启用 `ExceptionMode.PROTECTIVE`，异常不导致系统界面崩溃；支持 API 102 热重载（`autoHotReload=true`）。
  - 直接拦截 `LottieDrawable.draw(Canvas)` 并暂停原版 Lottie 计时，息屏、暂停或胶囊隐藏时自动释放 `AudioPolicy` 与帧回调。

### 安装与使用

1. 前往 **[Releases](https://github.com/z3taXD/PaletteWave/releases)** 下载最新 APK 并安装（要求 **Android 13+** 且 LSPosed / Vector 支持 **libxposed API 101/102**，不支持仅含传统 API 93 的旧版框架）。
2. 打开 **LSPosed / Vector 管理器**，启用 **PaletteWave**（模块已启用 `staticScope=true`，会自动锁定 `com.android.systemui` 与 `system` 作用域）。
3. 重启手机（或软重启系统界面）。
4. 播放音乐并返回桌面即可看到实时频谱；点击桌面图标或从模块管理器进入设置页可实时调整风格、高度、采集模式与刷新率上限。

### 问题反馈与排查

如在其他机型或系统版本上遇到问题，请直接提交 **[Issue](https://github.com/z3taXD/PaletteWave/issues/new/choose)**，并尽量附上：
1. 手机型号、ColorOS / Android 版本、LSPosed / Vector 版本；
2. 打开 PaletteWave 设置页顶部显示的 `SystemUI` 与 `SystemUIPlugin` 版本号；
3. 播放音乐时的日志输出（`adb logcat -s PaletteWave` 及模块管理器中的模块日志）。

正常工作时会看到类似日志：

```text
Capture started uid=10400 tier=pcm-f32-priv 48000Hz mono
Spectrum live backend=pcm-f32-priv uid=10400
```

### 本地构建

需要 JDK 21 与 Android SDK（`platforms;android-36`、`build-tools;36.0.0`）：

```bash
./gradlew testDebugUnitTest assembleRelease
```

---

## English

**PaletteWave** is a lightweight **LSPosed / Vector (libxposed API 101/102)** module that replaces the canned music wave animation in **ColorOS Fluid Cloud** with a real-time, **iOS Dynamic Island-style** audio spectrum and blurred album-art shader.

> [!IMPORTANT]
> **Compatibility Notice**: This module has **only been tested on the author's own device and ROM** (**OPPO Find X9s Pro `PME110` · ColorOS 17.0.2 / Android 17 · Vector libxposed API 102**).
> Other OPPO / OnePlus / realme devices and ColorOS versions are **untested — please test at your own discretion**, and feel free to open an **[Issue](https://github.com/z3taXD/PaletteWave/issues/new/choose)** with your device/OS info and `adb logcat -s PaletteWave` logs if you run into any problem!
>
> **Feedback, suggestions, and improvement ideas are always welcome** — whether it's visual tuning, animation curves, broader ColorOS compatibility, or new features, feel free to share them in [Issues](https://github.com/z3taXD/PaletteWave/issues) or open a PR.

- **Pure Kotlin, zero native `.so` libraries** (~145 KB minified APK).

### Highlights

- **Three live-switchable styles** (apply immediately without restarting SystemUI):
  - **iOS Dynamic Island**: 6 bars with QuartzCore continuous corners, dynamic amplitude thickening, 80 ms ease-out / 900 ms pause collapse, and HSP-adjusted blurred album-art `BitmapShader`.
  - **Hybrid Gradient**: iOS 6-bar geometry paired with a dominant album-art vertical gradient.
  - **ColorOS Native**: Original `voice_print_dark` 6-bar positions driven by real audio levels and optional cover tinting.
- **Multi-tier audio capture with automatic fallback**:
  1. UID-isolated 48 kHz mono Float32 privileged `AudioPolicy` loopback (`ROUTE_FLAG_RENDER | ROUTE_FLAG_LOOP_BACK`)
  2. 48 kHz mono `PCM_16BIT` `AudioPolicy` loopback
  3. Global output-mix `Visualizer(0)` fallback (handles `ALLOW_CAPTURE_BY_NONE` apps automatically in Auto mode)
  4. Smooth BouncyBars fallback animation if audio capture is unavailable
- **Safe & power-aware**: `ExceptionMode.PROTECTIVE`, `staticScope=true`, `autoHotReload=true`, stock Lottie animation paused while active, and automatic capture teardown on pause / screen-off.

### Build

```bash
./gradlew testDebugUnitTest assembleRelease
```

---

## 致谢与协议 / Credits & License

本项目基于 **GNU General Public License v3.0 (GPL-3.0)** 开源，详见 [LICENSE](LICENSE) 与 [NOTICE](NOTICE)。

特别感谢以下开源项目带来的技术参考与启发：
- [leset0ng/hyperwave](https://github.com/leset0ng/hyperwave)（Apache-2.0）— Apple 6 频段 DSP 映射、QuartzCore 连续圆角曲线、BouncyBars 兜底轨迹及 48 kHz Float32 环回放行机制
- [mansur54321/LarpOnePlus](https://github.com/mansur54321/LarpOnePlus)（GPL-3.0）— ColorOS 17 `SystemUIPlugin` 插件加载定位、Visualizer 回退与封面主色提取思路
