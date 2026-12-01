#pragma once

#include <cstdint>
#include <string>
#include <sys/types.h>
#include <vector>

namespace belial {

struct MappedElf {
    dev_t dev = 0;
    ino_t inode = 0;
    uintptr_t base = 0;
    std::string path;
};

// Enumerate loaded executable/shared ELF libraries in the current process (/proc/self/maps).
// Skips our own Zygisk library and core libc/linker binaries.
std::vector<MappedElf> listLoadedLibraries();

// Dynamic in-process ELF64 GOT/PLT symbol hook (for libraries loaded via dlopen AFTER Zygisk postAppSpecialize,
// such as game engines loading libaaudio.so / libOpenSLES.so / libGVoice.so lazily).
int patchElfSymbolInLoadedLibs(const char* symbolName, void* newFunc, void** outOrigFunc);

} // namespace belial
