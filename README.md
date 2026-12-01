# 贝利亚 Root 变声器 (Belial Root Voice Changer) v4.0

一款支持 **Root (`su`) 权限** + **LSPosed / Xposed 全局麦克风劫持** + **实时麦克风耳返试听** + **全局悬浮球** 的 Android 实时变声器。

内置 **「✨ 清爽高保真模式 (WSOLA 相位同步零杂音)」** 与 **「💥 炸麦狂暴模式 (原版失真咆哮)」** 双引擎，以及 3 种经典变声音效：
1. **😈 01. 贝利亚音（暗黑银河魔神 · 核心主推）**
2. **💋 02. 御姐音（磁性成熟女神）**
3. **🍌 03. 搞怪娃娃 / 小黄人音（娱乐整活）**

---

## ✨ 核心特性 (v4.0 QQ/微信防炸麦专修版)

- **双音质引擎实时切换**：
  - **✨ 清爽模式 (默认推荐)**：采用 **WSOLA (Waveform Similarity Overlap-Add) 归一化互相关基音相位对齐算法** + 4点三次埃尔米特插值 + 软拐点包络噪声门 + 减法式高余量 RBJ Biquad 共振峰滤波，消除双指针相位抵消杂音与背景底噪。
  - **💥 炸麦模式 (原版咆哮)**：保留过零率八度方波分频器、38Hz 恶魔喉音环形调制、非对称电子管过载失真与三抽头深渊混响，适合开黑整活震慑全场。
- **QQ / 微信语音 (Silk v3 / Opus 16kHz) 专向防爆音**：
  - **`ThreadLocal` 可重入防双重 Hook 锁**：解决 Android `AudioRecord.read(byte[], int, int)` 内部委托调用 `read(byte[], int, int, int)` 导致同一帧音频被双重移频变声的致命炸麦问题。
  - **`silkSafeLimiter` 动态余量控制**：针对 QQ 16kHz Silk 编码器自带 `+12dB` 软件 AGC 的特性，将输出峰值严格控制在 `-6.7 dBFS (46.2%)` 安全区间内，杜绝 LPC 预测器溢出爆音。
  - **`startRecording()` 自动重置状态**：每次按下「按住说话」时自动清空环形延迟缓冲区与滤波器状态，消除语音开头爆音。
- **双通道跨进程同步 (无视 Android 11+ SELinux 隔离)**：
  - 同时通过 Root 写入 `SystemProperties` (`persist.belial.voice.*`) 与 `/data/local/tmp/belial_voice_cfg.prop` (`chcon u:object_r:shell_data_file:s0`)，目标应用零延迟同步变声开关与音效。
- **全局游戏/聊天悬浮球 + 实时麦克风耳返测试**：
  - 支持在微信、QQ、和平精英、王者荣耀、Discord 等界面悬浮球一键切音色、一键切换「✨清爽 / 💥炸麦」。

---

## 📂 工程目录结构

```text
BelialVoiceChanger/
├── src/
│   ├── com/belial/voicechanger/
│   │   ├── dsp/VoiceDspEngine.java              # WSOLA 清爽模式 + 炸麦模式双 DSP 变声引擎
│   │   ├── xposed/AudioRecordXposedHook.java    # LSPosed/Xposed AudioRecord 全局麦克风拦截
│   │   ├── root/RootShellManager.java           # Root (su) 权限控制、自动赋权与 SystemProperties 同步
│   │   ├── config/VoiceConfigManager.java       # 跨进程配置同步管理
│   │   ├── service/VoiceChangerService.java     # 前台常驻服务、全局悬浮球、实时麦克风耳返
│   │   └── ui/MainActivity.java                 # 赛博暗黑贝利亚主题控制台 UI
│   └── de/robv/android/xposed/                  # Xposed API 编译期 Stub 桩代码 (仅编译期使用，不打入 DEX)
├── apk_template/
│   ├── AndroidManifest.xml                      # 应用清单与 Xposed 模块声明
│   ├── root/assets/xposed_init                  # Xposed 入口类配置
│   └── resources/package_1/res/                 # 应用图标与字符串资源
├── build.sh                                     # 纯 Java (javac + D8 + ARSCLib + uber-apk-signer) 一键构建脚本
└── BelialRootVoiceChanger_v4.0.apk              # 已签名可直接安装的最新 Release APK
```

---

## 🛠️ 编译构建方法

本项目支持在无完整 Android Studio / Gradle 的轻量 Linux / Alpine / Termux 环境下，使用 OpenJDK + D8 + ARSCLib 直接构建签名 APK：

```bash
chmod +x build.sh
./build.sh
```
