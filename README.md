# 🎙️ Belial Studio Pro v6.0 — Android Root 专业声卡 & 端侧 AI 双核变声器

面向 **Android 13–15（arm64-v8a）+ Magisk / KernelSU / APatch + Zygisk / LSPosed** 打造的旗舰级实时变声器与移动端专业声卡工作台。

## ✨ 核心架构与黑科技

```text
Mic Input (Java AudioRecord / Native AAudio Sync & Callback / Oboe / Native AudioRecord)
  │
  ├── [Zygisk v4 Native Hook] ──► Unix Socket IPC ──► [belial_audiod (SCHED_FIFO Root Daemon)]
  └── [LSPosed Java Hook]     ──► Tier1 Daemon / Tier2 In-Process libbelial_engine.so / Tier3 Java
                                                              │
       ┌──────────────────────────────────────────────────────┘
       ▼
  [RNNoise 风格频谱降噪 + 谱平坦度 VAD 防穿帮门限]
       ▼
  [双核变声引擎：⚡ C++ 倒谱共振峰解耦声码器 + AutoTune  <──无缝切换──>  🧠 ONNX Runtime 流式 AI (RVC v2 / DDSP-SVC / Generic)]
       ▼
  [专业声卡机架：3段参数 EQ → OTT 双向压限 → 🔥暴走对线 2.0(怒吼动态触发) / 整活特效 → 4通道 FDN 空间混响]
       ▼
  [音效板多轨注入 (8内置 + 4自定义) + BGM 伴奏 Sidechain 智能闪避 → -0.3dBFS 砖墙压限]
       ▼
  Processed Output + 60fps 32-Band FFT / VU / Shout / Ducking 实时遥测
```

### 🔥 主要特性
1. **双件套全系统通吃**：
   - **单装 APK（LSPosed 模式）**：无需刷模块也可通过模块自带 `libbelial_engine.so` 直接跑满血 C++17 声码器与 ONNX AI。
   - **搭配 Zygisk 模块 ZIP（完全体）**：刷入 Magisk / KernelSU / APatch 后自动拉起高优先级 `belial_audiod` 守护进程，通过 ARM64 PLT/GOT 动态劫持 `AAudioStream_read`、`AAudioStreamBuilder_setDataCallback`（Oboe/游戏异步回调）、`dlopen` 延迟加载语音引擎（GVoice/WebRTC/Agora）与 Native `AudioRecord`，游戏/社交 100% 通吃。
2. **专业 C++17 声码器（<20ms 零感延迟）**：
   - **音高（Pitch）与共振峰（Formant）实倒谱解耦**：男变御姐/萝莉甜美自然，彻底告别尖锐花栗鼠。
   - **实时 YIN 基频追踪 + AutoTune 电音修音**：支持半音阶、C 大调、A 小调、五声音阶。
   - **RNNoise 风格 24-Band Bark 频谱降噪 + VAD 门限**：实测稳态噪声压制 >40dB，杜绝键盘/风扇底噪与无人声电音穿帮。
3. **端侧 ONNX Runtime AI 神经变声**：
   - 官方 `libonnxruntime.so`（ARM64）直连推理，自动识别 **RVC v2**（支持挂载独立 ContentVec/HuBERT `.onnx` 编码器）、**DDSP-SVC** 与 **通用流式 PCM `.onnx`**，支持 OLA 无缝重叠相加与任意采样率自动重采样。
   - 内置 2 个通过 ONNX Runtime 实测验证的轻量神经音色示范模型，开箱即用。
4. **暴走对线 2.0 & 整活娱乐全家桶**：
   - **暴走对线 2.0**：正常说话字字清晰、响度暴增 +22dB；一提高嗓门自动触发动态怒吼过载，叠加网吧老麦电流嘶嘶与微爆裂，压迫感拉满。
   - **音效板 & BGM 智能闪避**：内置 8 款高能整活音效 + 4 个自定义音频导入槽位（支持 MP3/WAV/M4A/FLAC 自动解码）；导入 BGM 伴奏后支持主播级 Sidechain 闪避（开口说话伴奏自动压低，停顿自动回升）。
   - **暗黑专业声卡控制台 & 游戏悬浮 HUD 2.0**：实时 32 段 FFT 频谱仪、IN/OUT 双 VU 表、怒吼能量条、游戏内一键切音色/切对线/发音效包/闭麦。

## 📦 安装与使用
1. 从 [GitHub Releases](https://github.com/cormellswallie-alt/belial-root-voicechanger/releases) 下载最新版本：
   - `BelialRootVoiceChanger_v6.0.apk`
   - `BelialRootVoiceChanger_v6.0_Zygisk.zip`
2. 安装 APK 并在 **LSPosed** 中启用模块及目标应用作用域。
3. （强烈推荐）在 **Magisk / KernelSU / APatch** 中刷入 `BelialRootVoiceChanger_v6.0_Zygisk.zip` 并重启手机。
4. 打开 App，可在「⚙️ 系统」页一键查看守护进程与 Zygisk 状态、自定义 Native 劫持包名列表，戴上耳机点「🎧 实时耳返」即可试听并微调！

## 🧪 本地 / CI 自动化验证
每次推送由 GitHub Actions 自动执行完整验证：
1. 使用真实 Python `onnxruntime` 验证内置 `.onnx` 模型张量形状与数值精度；
2. `g++ -fsanitize=address,undefined -Werror` 编译运行 C++17 引擎单元测试与 `belial_audiod` 实时 Socket IPC 闭环压测；
3. Gradle + Android NDK CMake 编译 `arm64-v8a` APK + 运行 JVM 单元测试 + 交叉编译 `belial_audiod` 与 `libbelial_zygisk.so`；
4. 自动执行 `apksigner verify`、`dexdump`（校验零 Xposed Stub 泄露）和 `readelf`（校验 AArch64 ELF 二进制）。
