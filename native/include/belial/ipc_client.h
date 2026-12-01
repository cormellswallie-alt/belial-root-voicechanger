#pragma once

#include "belial/types.h"

#include <mutex>
#include <string>

namespace belial {

// Default abstract Unix domain socket name (works smoothly across Android mount namespaces & SELinux with policy).
constexpr const char* kDefaultDaemonSocket = "@belial_audiod_v6";

// Low-latency persistent Unix Domain Socket IPC client shared by Zygisk hooks, LSPosed JNI, and App UI.
class DaemonIpcClient {
public:
    explicit DaemonIpcClient(std::string socketPath = kDefaultDaemonSocket);
    ~DaemonIpcClient();

    void setSocketPath(const std::string& path);
    bool isConnected() const { return fd_ >= 0; }
    bool ping();

    bool setConfig(const VoiceConfig& cfg);
    bool getConfig(VoiceConfig& outCfg);
    bool getTelemetry(TelemetrySnapshot& outTel);

    bool processPcm16(int16_t* samples, int numSamples, int sampleRate, int channels);
    bool processFloat(float* samples, int numSamples, int sampleRate, int channels);

    bool triggerSfx(int sfxId, float gain = 1.0f);
    bool stopAllSfx();
    bool loadCustomSfx(int slotId, const float* samples, int count, int sampleRate);
    bool loadBgmPcm16(const int16_t* samples, int count, int sampleRate);
    bool setBgmControl(bool playing, bool restart);
    bool loadAiModel(const std::string& modelPath, const std::string& encoderPath, bool useNnapi);
    bool unloadAiModel();
    bool resetState();

private:
    bool ensureConnected();
    void disconnect();
    bool sendAll(const void* buf, size_t len);
    bool recvAll(void* buf, size_t len);
    bool transact(IpcHeader& req, const void* reqPayload, void* respPayload, size_t maxRespBytes, size_t* actualResp = nullptr);

    std::string socketPath_;
    int fd_ = -1;
    int64_t lastConnectFailMs_ = 0;
    mutable std::mutex mutex_;
};

} // namespace belial
