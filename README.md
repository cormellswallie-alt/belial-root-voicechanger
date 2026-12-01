# 贝利亚 Root 变声器 (Belial Root Voice Changer) v5.0

一款支持 **LSPosed / Xposed 全局麦克风劫持** + **Root (`su`) 兼容同步** + **实时麦克风耳返试听** + **全局悬浮球** 的 Android 实时变声器。

内置 **三音质引擎**：
- **✨ 清爽高保真模式**：WSOLA 归一化互相关基音对齐 + 三次 Hermite 插值 + QQ/微信 Silk 防爆音限幅。
- **📢 暴走对线模式 (v5.0 新增)**：强力动态响度压榨大幅提升音量 + 230Hz 低切与 2.35kHz 人声穿透激励 + 廉价电麦电流底噪/说话破麦颗粒感，大声带噪同时基本听清每一句话。
- **💥 炸麦狂暴模式**：过零八度方波分频 + 38Hz 恶魔环调 + 非对称电子管过载与三抽头混响。

以及 4 种快捷预设：
1. **📢 01. 暴走电麦 / 原声对线（本音不变调 · 超大声带噪清晰）**
2. **😈 02. 贝利亚音（暗黑银河魔神 · 核心主推）**
3. **💋 03. 御姐音（磁性成熟女神）**
4. **🍌 04. 搞怪娃娃 / 小黄人音（娱乐整活）**

---

## ✨ v5.0 核心升级与审查修复

- **新增「📢 暴走对线模式」(`STYLE_DUIXIAN` / `MODE_DUIXIAN`)**：
  - 既支持**本音直出对线**（0 移频、100% 保留咬字清晰度），也支持叠加在贝利亚/御姐/小黄人音色上。
  - 230Hz 高通去浑浊 + 1.15kHz/2.35kHz 中频人声穿透激励 + 4.8kHz 抗刺耳低通 + 动态 AGC 响度压榨 + 砖墙最大化限幅（峰值 `-0.3 dBFS`）+ 50Hz/150Hz 电流底噪与说话触发破麦噪点。
- **彻底修复 Android 11–15 SELinux 跨进程配置隔离**：
  - 启用 LSPosed **New XSharedPreferences**（`xposedsharedprefs=true`、`xposedminversion=93`、`MODE_WORLD_READABLE` 自动回退），目标 App 内零延迟实时同步开关、模式、风格与强度。
  - 规范 `xposedscope` 为 `@array/xposed_scope` 标准资源数组。
- **消除 Root 属性并发写竞态**：
  - `VoiceConfigManager` 使用单线程串行执行器 + 最新快照合并（Coalescing）同步 `SystemProperties` 与 `/data/local/tmp/belial_voice_cfg.prop`，移除旧版伪 HAL 开关覆盖 `persist.belial.voice.enabled` 的竞态 Bug。
- **完善 AudioRecord Hook 与 DSP 稳定性**：
  - 通过 `XposedBridge.hookAllMethods` 拦截全部 `startRecording` 重载并在重置前同步采样率/声道，同时在 `release()` 时释放引擎缓存。
  - 修复 `resetState()` 遗漏炸麦状态、修复炸麦模式双声道处理及采样率窗口缩放、强化 Biquad 奈奎斯特频率钳位（适配 8kHz/16kHz/44.1kHz/48kHz）。
- **GitHub Actions 自动构建签名 APK**：
  - 支持标准 Android SDK (`javac` + `d8` + `aapt2` + `zipalign` + `apksigner`) 全自动编译、校验与发布。

---

## 🛠️ 编译构建方法

### 1. GitHub Actions 云端自动构建
推送代码至 `main` 或打 `v*` 标签会自动触发 [`.github/workflows/build.yml`](.github/workflows/build.yml) 编译签名 `BelialRootVoiceChanger_v5.0.apk` 并上传构建产物。

### 2. 本地命令行构建
在装有 Android SDK (`ANDROID_HOME`) 或独立工具链 (`TOOLS_DIR`) 的 Linux 环境下：

```bash
chmod +x build.sh
./build.sh
```
