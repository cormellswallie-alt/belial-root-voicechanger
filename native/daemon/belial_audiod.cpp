#include "belial/ipc_client.h"
#include "belial/types.h"
#include "belial/voice_engine.h"

#include <atomic>
#include <cerrno>
#include <csignal>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <mutex>
#include <sched.h>
#include <string>
#include <sys/resource.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <thread>
#include <unistd.h>
#include <vector>

namespace {

std::atomic<bool> gRunning{true};
int gListenFd = -1;

void onSignal(int) {
    gRunning.store(false);
    if (gListenFd >= 0) {
        ::shutdown(gListenFd, SHUT_RDWR);
        ::close(gListenFd);
        gListenFd = -1;
    }
}

bool recvAll(int fd, void* buf, size_t len) {
    uint8_t* p = static_cast<uint8_t*>(buf);
    size_t got = 0;
    while (got < len) {
        ssize_t n = ::recv(fd, p + got, len - got, 0);
        if (n <= 0) {
            if (n < 0 && errno == EINTR) continue;
            return false;
        }
        got += static_cast<size_t>(n);
    }
    return true;
}

bool sendAll(int fd, const void* buf, size_t len) {
    const uint8_t* p = static_cast<const uint8_t*>(buf);
    size_t sent = 0;
    while (sent < len) {
        ssize_t n = ::send(fd, p + sent, len - sent, MSG_NOSIGNAL);
        if (n <= 0) {
            if (n < 0 && errno == EINTR) continue;
            return false;
        }
        sent += static_cast<size_t>(n);
    }
    return true;
}

void elevateAudioPriority() {
    ::setpriority(PRIO_PROCESS, 0, -16);
    sched_param sp{};
    sp.sched_priority = 2;
    ::sched_setscheduler(0, SCHED_FIFO, &sp);
}

class DaemonServer {
public:
    DaemonServer() : engine_(48000, 1) {}

    void handleClient(int fd) {
        std::vector<uint8_t> payload;
        while (gRunning.load()) {
            belial::IpcHeader req{};
            if (!recvAll(fd, &req, sizeof(req))) break;
            if (req.magic != belial::kProtocolMagic) break;

            // Cap single packet at 32 MB (large enough for BGM PCM track upload, prevents OOM abuse)
            if (req.payloadBytes > 32u * 1024u * 1024u) break;

            if (req.payloadBytes > 0) {
                payload.resize(req.payloadBytes);
                if (!recvAll(fd, payload.data(), req.payloadBytes)) break;
            } else {
                payload.clear();
            }

            belial::IpcHeader resp{};
            resp.magic = belial::kProtocolMagic;
            resp.opcode = req.opcode;
            resp.status = 0;

            const void* respData = nullptr;
            size_t respBytes = 0;
            belial::VoiceConfig cfgSnap{};
            belial::TelemetrySnapshot telSnap{};

            auto op = static_cast<belial::IpcOpcode>(req.opcode);
            switch (op) {
                case belial::IpcOpcode::PING:
                    break;

                case belial::IpcOpcode::SET_CONFIG:
                    if (payload.size() == sizeof(belial::VoiceConfig)) {
                        belial::VoiceConfig cfg{};
                        std::memcpy(&cfg, payload.data(), sizeof(cfg));
                        std::lock_guard<std::mutex> lock(engineMutex_);
                        engine_.setConfig(cfg);
                    } else {
                        resp.status = -1;
                    }
                    break;

                case belial::IpcOpcode::GET_CONFIG: {
                    std::lock_guard<std::mutex> lock(engineMutex_);
                    cfgSnap = engine_.getConfig();
                    respData = &cfgSnap;
                    respBytes = sizeof(cfgSnap);
                    break;
                }

                case belial::IpcOpcode::GET_TELEMETRY: {
                    telSnap = engine_.getTelemetry();
                    respData = &telSnap;
                    respBytes = sizeof(telSnap);
                    break;
                }

                case belial::IpcOpcode::PROCESS_PCM16: {
                    if (!payload.empty() && (payload.size() % sizeof(int16_t) == 0)) {
                        int numSamples = static_cast<int>(payload.size() / sizeof(int16_t));
                        std::lock_guard<std::mutex> lock(engineMutex_);
                        engine_.setFormat(req.param1 > 0 ? req.param1 : 48000,
                                          req.param2 >= 2 ? 2 : 1);
                        engine_.processPcm16(reinterpret_cast<int16_t*>(payload.data()), numSamples);
                        respData = payload.data();
                        respBytes = payload.size();
                    } else {
                        resp.status = -1;
                    }
                    break;
                }

                case belial::IpcOpcode::PROCESS_FLOAT: {
                    if (!payload.empty() && (payload.size() % sizeof(float) == 0)) {
                        int numSamples = static_cast<int>(payload.size() / sizeof(float));
                        std::lock_guard<std::mutex> lock(engineMutex_);
                        engine_.setFormat(req.param1 > 0 ? req.param1 : 48000,
                                          req.param2 >= 2 ? 2 : 1);
                        engine_.processFloat(reinterpret_cast<float*>(payload.data()), numSamples);
                        respData = payload.data();
                        respBytes = payload.size();
                    } else {
                        resp.status = -1;
                    }
                    break;
                }

                case belial::IpcOpcode::TRIGGER_SFX: {
                    float gain = (req.param2 > 0) ? (static_cast<float>(req.param2) / 1000.0f) : 1.0f;
                    engine_.triggerSfx(req.param1, gain);
                    break;
                }

                case belial::IpcOpcode::STOP_ALL_SFX:
                    engine_.stopAllSfx();
                    break;

                case belial::IpcOpcode::LOAD_CUSTOM_SFX: {
                    if (!payload.empty() && (payload.size() % sizeof(float) == 0)) {
                        int count = static_cast<int>(payload.size() / sizeof(float));
                        bool ok = engine_.loadCustomSfx(req.param1,
                                                        reinterpret_cast<const float*>(payload.data()),
                                                        count,
                                                        req.param2 > 0 ? req.param2 : 48000);
                        resp.status = ok ? 0 : -1;
                    } else {
                        resp.status = -1;
                    }
                    break;
                }

                case belial::IpcOpcode::LOAD_BGM_PCM16: {
                    if (!payload.empty() && (payload.size() % sizeof(int16_t) == 0)) {
                        int count = static_cast<int>(payload.size() / sizeof(int16_t));
                        const int16_t* src = reinterpret_cast<const int16_t*>(payload.data());
                        std::vector<float> flt(count);
                        for (int i = 0; i < count; ++i) flt[i] = src[i] / 32768.0f;
                        bool ok = engine_.loadBgmTrack(flt.data(), count, req.param1 > 0 ? req.param1 : 48000);
                        resp.status = ok ? 0 : -1;
                    } else {
                        resp.status = -1;
                    }
                    break;
                }

                case belial::IpcOpcode::BGM_CONTROL:
                    engine_.setBgmPlaying(req.param1 != 0, req.param2 != 0);
                    break;

                case belial::IpcOpcode::LOAD_AI_MODEL: {
                    if (payload.size() == belial::kMaxPathLen * 2) {
                        std::string mPath(reinterpret_cast<const char*>(payload.data()),
                                          strnlen(reinterpret_cast<const char*>(payload.data()), belial::kMaxPathLen));
                        std::string ePath(reinterpret_cast<const char*>(payload.data() + belial::kMaxPathLen),
                                          strnlen(reinterpret_cast<const char*>(payload.data() + belial::kMaxPathLen),
                                                  belial::kMaxPathLen));
                        bool ok = engine_.loadAiModel(mPath, ePath, req.param1 != 0);
                        resp.status = ok ? 0 : -1;
                    } else {
                        resp.status = -1;
                    }
                    break;
                }

                case belial::IpcOpcode::UNLOAD_AI_MODEL:
                    engine_.unloadAiModel();
                    break;

                case belial::IpcOpcode::RESET_STATE: {
                    std::lock_guard<std::mutex> lock(engineMutex_);
                    engine_.reset();
                    break;
                }

                default:
                    resp.status = -2;
                    break;
            }

            resp.payloadBytes = static_cast<uint32_t>(respBytes);
            if (!sendAll(fd, &resp, sizeof(resp))) break;
            if (respBytes > 0 && respData && !sendAll(fd, respData, respBytes)) break;
        }
        ::close(fd);
    }

private:
    belial::VoiceEngine engine_;
    std::mutex engineMutex_;
};

} // namespace

int main(int argc, char** argv) {
    std::signal(SIGINT, onSignal);
    std::signal(SIGTERM, onSignal);
    std::signal(SIGPIPE, SIG_IGN);

    std::string sockPath = belial::kDefaultDaemonSocket;
    if (const char* envSock = std::getenv("BELIAL_SOCKET_PATH"); envSock && envSock[0]) {
        sockPath = envSock;
    }
    if (argc >= 2 && argv[1] && argv[1][0]) {
        sockPath = argv[1];
    }

    elevateAudioPriority();

    int s = ::socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (s < 0) {
        std::perror("socket");
        return 1;
    }
    gListenFd = s;

    sockaddr_un addr{};
    addr.sun_family = AF_UNIX;
    socklen_t addrLen = 0;
    if (sockPath[0] == '@') {
        addr.sun_path[0] = '\0';
        size_t n = std::min(sockPath.size() - 1, sizeof(addr.sun_path) - 2);
        std::memcpy(addr.sun_path + 1, sockPath.data() + 1, n);
        addrLen = static_cast<socklen_t>(offsetof(sockaddr_un, sun_path) + 1 + n);
    } else {
        ::unlink(sockPath.c_str());
        std::strncpy(addr.sun_path, sockPath.c_str(), sizeof(addr.sun_path) - 1);
        addrLen = static_cast<socklen_t>(offsetof(sockaddr_un, sun_path) + std::strlen(addr.sun_path) + 1);
    }

    if (::bind(s, reinterpret_cast<sockaddr*>(&addr), addrLen) != 0) {
        std::perror("bind");
        ::close(s);
        return 1;
    }
    if (sockPath[0] != '@') {
        ::chmod(sockPath.c_str(), 0666);
    }

    if (::listen(s, 32) != 0) {
        std::perror("listen");
        ::close(s);
        return 1;
    }

    std::fprintf(stderr, "[belial_audiod] v6.0 Studio Pro listening on %s\n", sockPath.c_str());
    DaemonServer server;

    while (gRunning.load()) {
        int clientFd = ::accept(s, nullptr, nullptr);
        if (clientFd < 0) {
            if (errno == EINTR) continue;
            if (!gRunning.load()) break;
            continue;
        }
        std::thread([&server, clientFd]() {
            server.handleClient(clientFd);
        }).detach();
    }

    if (sockPath[0] != '@') {
        ::unlink(sockPath.c_str());
    }
    return 0;
}
