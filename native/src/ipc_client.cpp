#include "belial/ipc_client.h"

#include <chrono>
#include <cerrno>
#include <cstring>
#include <sys/socket.h>
#include <sys/time.h>
#include <sys/un.h>
#include <unistd.h>
#include <vector>

namespace belial {

namespace {
int64_t nowMs() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
               std::chrono::steady_clock::now().time_since_epoch())
        .count();
}
} // namespace

DaemonIpcClient::DaemonIpcClient(std::string socketPath) : socketPath_(std::move(socketPath)) {}

DaemonIpcClient::~DaemonIpcClient() {
    disconnect();
}

void DaemonIpcClient::setSocketPath(const std::string& path) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (path != socketPath_) {
        disconnect();
        socketPath_ = path;
        lastConnectFailMs_ = 0;
    }
}

void DaemonIpcClient::disconnect() {
    if (fd_ >= 0) {
        ::close(fd_);
        fd_ = -1;
    }
}

bool DaemonIpcClient::ensureConnected() {
    if (fd_ >= 0) return true;

    // Backoff 600ms after a failed connect so audio callbacks never stall trying to reach a stopped daemon
    int64_t now = nowMs();
    if (lastConnectFailMs_ > 0 && (now - lastConnectFailMs_) < 600) {
        return false;
    }

    int s = ::socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (s < 0) {
        lastConnectFailMs_ = now;
        return false;
    }

    // Tight timeouts so audio thread never hangs even if daemon stalls
    timeval tv{};
    tv.tv_sec = 0;
    tv.tv_usec = 80000; // 80ms
    ::setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    ::setsockopt(s, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));

    sockaddr_un addr{};
    addr.sun_family = AF_UNIX;
    socklen_t addrLen = 0;
    if (!socketPath_.empty() && socketPath_[0] == '@') {
        addr.sun_path[0] = '\0';
        size_t nameLen = std::min(socketPath_.size() - 1, sizeof(addr.sun_path) - 2);
        std::memcpy(addr.sun_path + 1, socketPath_.data() + 1, nameLen);
        addrLen = static_cast<socklen_t>(offsetof(sockaddr_un, sun_path) + 1 + nameLen);
    } else {
        std::strncpy(addr.sun_path, socketPath_.c_str(), sizeof(addr.sun_path) - 1);
        addrLen = static_cast<socklen_t>(offsetof(sockaddr_un, sun_path) + std::strlen(addr.sun_path) + 1);
    }

    if (::connect(s, reinterpret_cast<sockaddr*>(&addr), addrLen) != 0) {
        ::close(s);
        lastConnectFailMs_ = now;
        return false;
    }

    fd_ = s;
    lastConnectFailMs_ = 0;
    return true;
}

bool DaemonIpcClient::sendAll(const void* buf, size_t len) {
    const uint8_t* p = static_cast<const uint8_t*>(buf);
    size_t sent = 0;
    while (sent < len) {
        ssize_t n = ::send(fd_, p + sent, len - sent, MSG_NOSIGNAL);
        if (n <= 0) {
            if (n < 0 && errno == EINTR) continue;
            return false;
        }
        sent += static_cast<size_t>(n);
    }
    return true;
}

bool DaemonIpcClient::recvAll(void* buf, size_t len) {
    uint8_t* p = static_cast<uint8_t*>(buf);
    size_t got = 0;
    while (got < len) {
        ssize_t n = ::recv(fd_, p + got, len - got, 0);
        if (n <= 0) {
            if (n < 0 && errno == EINTR) continue;
            return false;
        }
        got += static_cast<size_t>(n);
    }
    return true;
}

bool DaemonIpcClient::transact(IpcHeader& req, const void* reqPayload,
                               void* respPayload, size_t maxRespBytes, size_t* actualResp) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!ensureConnected()) return false;

    req.magic = kProtocolMagic;
    if (!sendAll(&req, sizeof(req)) ||
        (req.payloadBytes > 0 && reqPayload && !sendAll(reqPayload, req.payloadBytes))) {
        disconnect();
        return false;
    }

    IpcHeader resp{};
    if (!recvAll(&resp, sizeof(resp)) || resp.magic != kProtocolMagic) {
        disconnect();
        return false;
    }

    if (resp.payloadBytes > 0) {
        if (respPayload && resp.payloadBytes <= maxRespBytes) {
            if (!recvAll(respPayload, resp.payloadBytes)) {
                disconnect();
                return false;
            }
        } else {
            // Drain unexpected payload to keep stream framed
            std::vector<uint8_t> drain(resp.payloadBytes);
            if (!recvAll(drain.data(), drain.size())) {
                disconnect();
                return false;
            }
            return false;
        }
    }

    if (actualResp) *actualResp = resp.payloadBytes;
    return resp.status == 0;
}

bool DaemonIpcClient::ping() {
    IpcHeader req{};
    req.opcode = static_cast<uint32_t>(IpcOpcode::PING);
    return transact(req, nullptr, nullptr, 0);
}

bool DaemonIpcClient::setConfig(const VoiceConfig& cfg) {
    IpcHeader req{};
    req.opcode = static_cast<uint32_t>(IpcOpcode::SET_CONFIG);
    req.payloadBytes = sizeof(VoiceConfig);
    return transact(req, &cfg, nullptr, 0);
}

bool DaemonIpcClient::getConfig(VoiceConfig& outCfg) {
    IpcHeader req{};
    req.opcode = static_cast<uint32_t>(IpcOpcode::GET_CONFIG);
    size_t got = 0;
    return transact(req, nullptr, &outCfg, sizeof(outCfg), &got) && got == sizeof(outCfg);
}

bool DaemonIpcClient::getTelemetry(TelemetrySnapshot& outTel) {
    IpcHeader req{};
    req.opcode = static_cast<uint32_t>(IpcOpcode::GET_TELEMETRY);
    size_t got = 0;
    return transact(req, nullptr, &outTel, sizeof(outTel), &got) && got == sizeof(outTel);
}

bool DaemonIpcClient::processPcm16(int16_t* samples, int numSamples, int sampleRate, int channels) {
    if (!samples || numSamples <= 0) return false;
    uint32_t bytes = static_cast<uint32_t>(numSamples) * sizeof(int16_t);
    IpcHeader req{};
    req.opcode = static_cast<uint32_t>(IpcOpcode::PROCESS_PCM16);
    req.payloadBytes = bytes;
    req.param1 = sampleRate;
    req.param2 = channels;
    size_t got = 0;
    return transact(req, samples, samples, bytes, &got) && got == bytes;
}

bool DaemonIpcClient::processFloat(float* samples, int numSamples, int sampleRate, int channels) {
    if (!samples || numSamples <= 0) return false;
    uint32_t bytes = static_cast<uint32_t>(numSamples) * sizeof(float);
    IpcHeader req{};
    req.opcode = static_cast<uint32_t>(IpcOpcode::PROCESS_FLOAT);
    req.payloadBytes = bytes;
    req.param1 = sampleRate;
    req.param2 = channels;
    size_t got = 0;
    return transact(req, samples, samples, bytes, &got) && got == bytes;
}

bool DaemonIpcClient::triggerSfx(int sfxId, float gain) {
    IpcHeader req{};
    req.opcode = static_cast<uint32_t>(IpcOpcode::TRIGGER_SFX);
    req.param1 = sfxId;
    req.param2 = static_cast<int32_t>(gain * 1000.0f);
    return transact(req, nullptr, nullptr, 0);
}

bool DaemonIpcClient::stopAllSfx() {
    IpcHeader req{};
    req.opcode = static_cast<uint32_t>(IpcOpcode::STOP_ALL_SFX);
    return transact(req, nullptr, nullptr, 0);
}

bool DaemonIpcClient::loadCustomSfx(int slotId, const float* samples, int count, int sampleRate) {
    if (!samples || count <= 0) return false;
    IpcHeader req{};
    req.opcode = static_cast<uint32_t>(IpcOpcode::LOAD_CUSTOM_SFX);
    req.payloadBytes = static_cast<uint32_t>(count) * sizeof(float);
    req.param1 = slotId;
    req.param2 = sampleRate;
    return transact(req, samples, nullptr, 0);
}

bool DaemonIpcClient::loadBgmPcm16(const int16_t* samples, int count, int sampleRate) {
    if (!samples || count <= 0) return false;
    IpcHeader req{};
    req.opcode = static_cast<uint32_t>(IpcOpcode::LOAD_BGM_PCM16);
    req.payloadBytes = static_cast<uint32_t>(count) * sizeof(int16_t);
    req.param1 = sampleRate;
    return transact(req, samples, nullptr, 0);
}

bool DaemonIpcClient::setBgmControl(bool playing, bool restart) {
    IpcHeader req{};
    req.opcode = static_cast<uint32_t>(IpcOpcode::BGM_CONTROL);
    req.param1 = playing ? 1 : 0;
    req.param2 = restart ? 1 : 0;
    return transact(req, nullptr, nullptr, 0);
}

bool DaemonIpcClient::loadAiModel(const std::string& modelPath, const std::string& encoderPath, bool useNnapi) {
    struct ModelReq {
        char model[kMaxPathLen];
        char encoder[kMaxPathLen];
    } payload{};
    std::strncpy(payload.model, modelPath.c_str(), kMaxPathLen - 1);
    std::strncpy(payload.encoder, encoderPath.c_str(), kMaxPathLen - 1);
    IpcHeader req{};
    req.opcode = static_cast<uint32_t>(IpcOpcode::LOAD_AI_MODEL);
    req.payloadBytes = sizeof(payload);
    req.param1 = useNnapi ? 1 : 0;
    return transact(req, &payload, nullptr, 0);
}

bool DaemonIpcClient::unloadAiModel() {
    IpcHeader req{};
    req.opcode = static_cast<uint32_t>(IpcOpcode::UNLOAD_AI_MODEL);
    return transact(req, nullptr, nullptr, 0);
}

bool DaemonIpcClient::resetState() {
    IpcHeader req{};
    req.opcode = static_cast<uint32_t>(IpcOpcode::RESET_STATE);
    return transact(req, nullptr, nullptr, 0);
}

} // namespace belial
