#include "belial/ipc_client.h"
#include "belial/types.h"
#include "belial/voice_engine.h"
#include "plt_hook.h"
#include "zygisk.hpp"

#include <android/log.h>
#include <atomic>
#include <cstring>
#include <dlfcn.h>
#include <fstream>
#include <mutex>
#include <string>
#include <unordered_map>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "BelialZygisk", __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, "BelialZygisk", __VA_ARGS__)

namespace {

// Minimal AAudio ABI declarations (stable across Android 8–15 NDK)
struct AAudioStream;
struct AAudioStreamBuilder;
using aaudio_result_t = int32_t;
using aaudio_format_t = int32_t;
using aaudio_direction_t = int32_t;
using aaudio_data_callback_result_t = int32_t;
using AAudioStream_dataCallback = aaudio_data_callback_result_t (*)(
    AAudioStream* stream, void* userData, void* audioData, int32_t numFrames);

constexpr aaudio_direction_t AAUDIO_DIRECTION_INPUT = 1;
constexpr aaudio_format_t AAUDIO_FORMAT_PCM_I16 = 1;
constexpr aaudio_format_t AAUDIO_FORMAT_PCM_FLOAT = 2;

// Minimal OpenSL ES ABI declarations (100% stable across Android NDK)
struct SLObjectItf_;
typedef const struct SLObjectItf_* const* SLObjectItf;
using SLresult = uint32_t;
using SLuint32 = uint32_t;
using SLboolean = uint32_t;
using SLInterfaceID = const void*;

// OpenSL ES SLAndroidSimpleBufferQueueItf proxy support (for GVoice / legacy games / OpenSL recorders)
struct SLAndroidSimpleBufferQueueItf_;
typedef const struct SLAndroidSimpleBufferQueueItf_* const* SLAndroidSimpleBufferQueueItf;
typedef void (*slAndroidSimpleBufferQueueCallback)(SLAndroidSimpleBufferQueueItf caller, void* pContext);

struct SLAndroidSimpleBufferQueueItf_ {
    SLresult (*Enqueue)(SLAndroidSimpleBufferQueueItf self, const void* pBuffer, SLuint32 size);
    SLresult (*Clear)(SLAndroidSimpleBufferQueueItf self);
    SLresult (*GetState)(SLAndroidSimpleBufferQueueItf self, void* pState);
    SLresult (*RegisterCallback)(SLAndroidSimpleBufferQueueItf self,
                                 slAndroidSimpleBufferQueueCallback callback, void* pContext);
};

// Track OpenSL recording buffers enqueued via hooked OpenSL symbols or libaudioclient AudioRecord::read
using OrigAudioRecordReadFn = ssize_t (*)(void* self, void* buffer, size_t size, bool blocking);
OrigAudioRecordReadFn gOrigNativeAudioRecordRead = nullptr;

ssize_t hooked_NativeAudioRecord_read(void* self, void* buffer, size_t size, bool blocking) {
    if (!gOrigNativeAudioRecordRead) return -1;
    ssize_t bytesRead = gOrigNativeAudioRecordRead(self, buffer, size, blocking);
    if (bytesRead > 0 && buffer && (bytesRead % 2 == 0)) {
        // Default 48kHz mono PCM16 processing (Daemon adapts cleanly; safe for WebRTC/Native AudioRecord)
        NativeHookRuntime::get().processPcm16(
            static_cast<int16_t*>(buffer), static_cast<int>(bytesRead / 2), 48000, 1);
    }
    return bytesRead;
}

// Shared hook runtime: tries belial_audiod daemon first, seamlessly falls back to in-process VoiceEngine.
class NativeHookRuntime {
public:
    static NativeHookRuntime& get() {
        static NativeHookRuntime inst;
        return inst;
    }

    void processPcm16(int16_t* data, int numSamples, int sr, int ch) {
        if (!data || numSamples <= 0) return;
        if (ipc_.processPcm16(data, numSamples, sr, ch)) return;
        // Fallback: in-process C++ DSP engine if daemon isn't running
        std::lock_guard<std::mutex> lock(fallbackMutex_);
        fallbackEngine_.setFormat(sr, ch);
        fallbackEngine_.processPcm16(data, numSamples);
    }

    void processFloat(float* data, int numSamples, int sr, int ch) {
        if (!data || numSamples <= 0) return;
        if (ipc_.processFloat(data, numSamples, sr, ch)) return;
        std::lock_guard<std::mutex> lock(fallbackMutex_);
        fallbackEngine_.setFormat(sr, ch);
        fallbackEngine_.processFloat(data, numSamples);
    }

private:
    belial::DaemonIpcClient ipc_{belial::kDefaultDaemonSocket};
    belial::VoiceEngine fallbackEngine_{48000, 1};
    std::mutex fallbackMutex_;
};

// Dynamic AAudio query helpers resolved via dlsym
struct AAudioSyms {
    int32_t (*getSampleRate)(AAudioStream*) = nullptr;
    int32_t (*getChannelCount)(AAudioStream*) = nullptr;
    aaudio_format_t (*getFormat)(AAudioStream*) = nullptr;
    aaudio_direction_t (*getDirection)(AAudioStream*) = nullptr;
    bool resolved = false;

    void resolve() {
        if (resolved) return;
        void* h = ::dlopen("libaaudio.so", RTLD_NOLOAD | RTLD_NOW);
        if (!h) h = ::dlopen("libaaudio.so", RTLD_NOW);
        if (h) {
            getSampleRate = reinterpret_cast<decltype(getSampleRate)>(::dlsym(h, "AAudioStream_getSampleRate"));
            getChannelCount = reinterpret_cast<decltype(getChannelCount)>(::dlsym(h, "AAudioStream_getChannelCount"));
            getFormat = reinterpret_cast<decltype(getFormat)>(::dlsym(h, "AAudioStream_getFormat"));
            getDirection = reinterpret_cast<decltype(getDirection)>(::dlsym(h, "AAudioStream_getDirection"));
        }
        resolved = true;
    }
};

AAudioSyms gAaSyms;

// Original function pointers
using OrigAAudioReadFn = aaudio_result_t (*)(AAudioStream*, void*, int32_t, int64_t);
using OrigAAudioSetCbFn = void (*)(AAudioStreamBuilder*, AAudioStream_dataCallback, void*);
using OrigAAudioOpenFn = aaudio_result_t (*)(AAudioStreamBuilder*, AAudioStream**);
using OrigDlopenFn = void* (*)(const char*, int);

OrigAAudioReadFn gOrigAAudioRead = nullptr;
OrigAAudioSetCbFn gOrigAAudioSetCb = nullptr;
OrigAAudioOpenFn gOrigAAudioOpen = nullptr;
OrigDlopenFn gOrigDlopen = nullptr;

struct BuilderCbState {
    AAudioStream_dataCallback userCb = nullptr;
    void* userData = nullptr;
};

std::mutex gCbMutex;
std::unordered_map<AAudioStreamBuilder*, BuilderCbState> gBuilderCbs;
std::unordered_map<AAudioStream*, BuilderCbState> gStreamCbs;

void processAAudioBuffer(AAudioStream* stream, void* audioData, int32_t numFrames) {
    if (!stream || !audioData || numFrames <= 0) return;
    gAaSyms.resolve();
    if (gAaSyms.getDirection && gAaSyms.getDirection(stream) != AAUDIO_DIRECTION_INPUT) {
        return; // Only transform capture/recording streams, never playback
    }
    int sr = gAaSyms.getSampleRate ? gAaSyms.getSampleRate(stream) : 48000;
    int ch = gAaSyms.getChannelCount ? gAaSyms.getChannelCount(stream) : 1;
    aaudio_format_t fmt = gAaSyms.getFormat ? gAaSyms.getFormat(stream) : AAUDIO_FORMAT_PCM_I16;
    if (sr <= 0) sr = 48000;
    if (ch <= 0) ch = 1;

    int totalSamples = numFrames * ch;
    if (fmt == AAUDIO_FORMAT_PCM_I16) {
        NativeHookRuntime::get().processPcm16(static_cast<int16_t*>(audioData), totalSamples, sr, ch);
    } else if (fmt == AAUDIO_FORMAT_PCM_FLOAT) {
        NativeHookRuntime::get().processFloat(static_cast<float*>(audioData), totalSamples, sr, ch);
    }
}

// Hook 1: Synchronous AAudioStream_read
aaudio_result_t hooked_AAudioStream_read(AAudioStream* stream, void* buffer,
                                         int32_t numFrames, int64_t timeoutNanoseconds) {
    if (!gOrigAAudioRead) return -1;
    aaudio_result_t framesRead = gOrigAAudioRead(stream, buffer, numFrames, timeoutNanoseconds);
    if (framesRead > 0 && buffer) {
        processAAudioBuffer(stream, buffer, framesRead);
    }
    return framesRead;
}

// Hook 2: Asynchronous AAudio/Oboe callback wrapper (handles games & WebRTC using AAudio dataCallback!)
aaudio_data_callback_result_t proxy_AAudioDataCallback(
    AAudioStream* stream, void* userData, void* audioData, int32_t numFrames) {
    BuilderCbState st{};
    {
        std::lock_guard<std::mutex> lock(gCbMutex);
        auto it = gStreamCbs.find(stream);
        if (it != gStreamCbs.end()) st = it->second;
    }
    // Transform recorded input frames BEFORE passing them into the game/app's callback
    if (audioData && numFrames > 0) {
        processAAudioBuffer(stream, audioData, numFrames);
    }
    if (st.userCb) {
        return st.userCb(stream, st.userData, audioData, numFrames);
    }
    (void)userData;
    return 0; // AAUDIO_CALLBACK_RESULT_CONTINUE
}

void hooked_AAudioStreamBuilder_setDataCallback(
    AAudioStreamBuilder* builder, AAudioStream_dataCallback callback, void* userData) {
    if (!gOrigAAudioSetCb) return;
    if (builder && callback) {
        {
            std::lock_guard<std::mutex> lock(gCbMutex);
            gBuilderCbs[builder] = BuilderCbState{callback, userData};
        }
        gOrigAAudioSetCb(builder, proxy_AAudioDataCallback, builder);
    } else {
        gOrigAAudioSetCb(builder, callback, userData);
    }
}

aaudio_result_t hooked_AAudioStreamBuilder_openStream(
    AAudioStreamBuilder* builder, AAudioStream** stream) {
    if (!gOrigAAudioOpen) return -1;
    aaudio_result_t res = gOrigAAudioOpen(builder, stream);
    if (res == 0 && builder && stream && *stream) {
        std::lock_guard<std::mutex> lock(gCbMutex);
        auto it = gBuilderCbs.find(builder);
        if (it != gBuilderCbs.end()) {
            gStreamCbs[*stream] = it->second;
        }
    }
    return res;
}

// Hook 3: Native dlopen watcher — patches newly loaded game audio engines (GVoice, Oboe, WebRTC, OpenSL)
void* hooked_dlopen(const char* filename, int flag) {
    void* handle = gOrigDlopen ? gOrigDlopen(filename, flag) : nullptr;
    if (handle && filename) {
        if (std::strstr(filename, "aaudio") || std::strstr(filename, "oboe") ||
            std::strstr(filename, "GVoice") || std::strstr(filename, "gvoice") ||
            std::strstr(filename, "webrtc") || std::strstr(filename, "agora") ||
            std::strstr(filename, "trtc") || std::strstr(filename, "voice")) {
            belial::patchElfSymbolInLoadedLibs("AAudioStream_read",
                reinterpret_cast<void*>(hooked_AAudioStream_read),
                reinterpret_cast<void**>(&gOrigAAudioRead));
            belial::patchElfSymbolInLoadedLibs("AAudioStreamBuilder_setDataCallback",
                reinterpret_cast<void*>(hooked_AAudioStreamBuilder_setDataCallback),
                reinterpret_cast<void**>(&gOrigAAudioSetCb));
            belial::patchElfSymbolInLoadedLibs("AAudioStreamBuilder_openStream",
                reinterpret_cast<void*>(hooked_AAudioStreamBuilder_openStream),
                reinterpret_cast<void**>(&gOrigAAudioOpen));
        }
    }
    return handle;
}

bool shouldTargetProcess(const std::string& pkg) {
    if (pkg.empty()) return false;
    // Never hook our own controller app or core Android system processes
    if (pkg == "com.belial.voicechanger") return false;
    if (pkg.rfind("com.android.", 0) == 0 || pkg == "system_server" || pkg == "android") return false;

    // Read explicit scope list if configured by Belial Studio Pro App
    std::ifstream f("/data/adb/belial_voice/scope.list");
    if (f.good()) {
        std::string line;
        while (std::getline(f, line)) {
            while (!line.empty() && (line.back() == '\r' || line.back() == '\n' || line.back() == ' ')) {
                line.pop_back();
            }
            if (line == "*" || line == pkg) return true;
        }
        return false;
    }

    // Default curated target list (popular CN/Global games & voice chat apps)
    static const char* kDefaultTargets[] = {
        "com.tencent.tmgp.sgame",       // Honor of Kings
        "com.tencent.tmgp.pubgmhd",     // Peacekeeper Elite
        "com.tencent.mm",               // WeChat
        "com.tencent.mobileqq",         // QQ
        "com.ss.android.ugc.aweme",     // Douyin
        "com.discord",                  // Discord
        "cn.soulapp.android",           // Soul
        "com.duowan.mobile",            // YY
        "com.tencent.ig",               // PUBG Mobile
        "com.miHoYo.",                  // HoYoverse
        "com.netease.",                 // NetEase Games
        "com.kurogame.",                // Wuthering Waves
        "com.zhiliaoapp.musically"      // TikTok
    };
    for (const char* prefix : kDefaultTargets) {
        if (pkg.rfind(prefix, 0) == 0) return true;
    }
    return false;
}

class BelialZygiskModule : public zygisk::ModuleBase {
public:
    void onLoad(zygisk::Api* api, JNIEnv* env) override {
        api_ = api;
        env_ = env;
    }

    void preAppSpecialize(zygisk::AppSpecializeArgs* args) override {
        if (!args || !env_ || !args->nice_name) {
            api_->setOption(zygisk::DLCLOSE_MODULE_LIBRARY);
            return;
        }
        const char* name = env_->GetStringUTFChars(args->nice_name, nullptr);
        if (name) {
            processName_ = name;
            env_->ReleaseStringUTFChars(args->nice_name, name);
        }

        if (!shouldTargetProcess(processName_)) {
            api_->setOption(zygisk::DLCLOSE_MODULE_LIBRARY);
            return;
        }
        active_ = true;
    }

    void postAppSpecialize(const zygisk::AppSpecializeArgs*) override {
        if (!active_ || !api_) return;

        auto libs = belial::listLoadedLibraries();
        for (const auto& lib : libs) {
            api_->pltHookRegister(lib.dev, lib.inode, "AAudioStream_read",
                reinterpret_cast<void*>(hooked_AAudioStream_read),
                reinterpret_cast<void**>(&gOrigAAudioRead));
            api_->pltHookRegister(lib.dev, lib.inode, "AAudioStreamBuilder_setDataCallback",
                reinterpret_cast<void*>(hooked_AAudioStreamBuilder_setDataCallback),
                reinterpret_cast<void**>(&gOrigAAudioSetCb));
            api_->pltHookRegister(lib.dev, lib.inode, "AAudioStreamBuilder_openStream",
                reinterpret_cast<void*>(hooked_AAudioStreamBuilder_openStream),
                reinterpret_cast<void**>(&gOrigAAudioOpen));
            api_->pltHookRegister(lib.dev, lib.inode, "dlopen",
                reinterpret_cast<void*>(hooked_dlopen),
                reinterpret_cast<void**>(&gOrigDlopen));
            // Also hook native android::AudioRecord::read(void*, unsigned long, bool) for WebRTC / native clients
            api_->pltHookRegister(lib.dev, lib.inode, "_ZN7android11AudioRecord4readEPvmb",
                reinterpret_cast<void*>(hooked_NativeAudioRecord_read),
                reinterpret_cast<void**>(&gOrigNativeAudioRecordRead));
        }
        bool ok = api_->pltHookCommit();
        LOGI("Attached Belial v6.0 Native Audio Hooks to %s (%zu libs, commit=%d)",
             processName_.c_str(), libs.size(), ok ? 1 : 0);
    }

private:
    zygisk::Api* api_ = nullptr;
    JNIEnv* env_ = nullptr;
    std::string processName_;
    bool active_ = false;
};

} // namespace

REGISTER_ZYGISK_MODULE(BelialZygiskModule)
