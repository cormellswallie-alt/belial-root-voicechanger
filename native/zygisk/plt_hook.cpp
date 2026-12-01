#include "plt_hook.h"

#include <cstdio>
#include <cstring>
#include <elf.h>
#include <link.h>
#include <set>
#include <sys/mman.h>
#include <sys/sysmacros.h>
#include <unistd.h>

namespace belial {

namespace {
bool shouldSkipLibrary(const std::string& path) {
    if (path.empty() || path[0] != '/') return true;
    if (path.find(".so") == std::string::npos) return true;
    if (path.find("belial") != std::string::npos) return true;
    if (path.find("libc.so") != std::string::npos) return true;
    if (path.find("libm.so") != std::string::npos) return true;
    if (path.find("libdl.so") != std::string::npos) return true;
    if (path.find("linker64") != std::string::npos) return true;
    if (path.find("libonnxruntime") != std::string::npos) return true;
    return false;
}

bool patchSlot(void** slot, void* newFunc, void** outOrig) {
    if (!slot || *slot == newFunc) return false;
    long pageSize = ::sysconf(_SC_PAGESIZE);
    if (pageSize <= 0) pageSize = 4096;
    uintptr_t pageAddr = reinterpret_cast<uintptr_t>(slot) & ~static_cast<uintptr_t>(pageSize - 1);

    if (::mprotect(reinterpret_cast<void*>(pageAddr), static_cast<size_t>(pageSize),
                   PROT_READ | PROT_WRITE) != 0) {
        return false;
    }
    if (outOrig && !*outOrig) {
        *outOrig = *slot;
    }
    *slot = newFunc;
    __builtin___clear_cache(reinterpret_cast<char*>(slot),
                            reinterpret_cast<char*>(slot) + sizeof(void*));
    return true;
}

#if defined(__LP64__)
int patchDynamicTable(uintptr_t loadBias, const Elf64_Dyn* dyn,
                      const char* targetSym, void* newFunc, void** outOrig) {
    const Elf64_Sym* symtab = nullptr;
    const char* strtab = nullptr;
    const Elf64_Rela* jmprel = nullptr;
    size_t jmprelSize = 0;
    const Elf64_Rela* rela = nullptr;
    size_t relaSize = 0;

    for (const Elf64_Dyn* d = dyn; d && d->d_tag != DT_NULL; ++d) {
        switch (d->d_tag) {
            case DT_SYMTAB: symtab = reinterpret_cast<const Elf64_Sym*>(loadBias + d->d_un.d_ptr); break;
            case DT_STRTAB: strtab = reinterpret_cast<const char*>(loadBias + d->d_un.d_ptr); break;
            case DT_JMPREL: jmprel = reinterpret_cast<const Elf64_Rela*>(loadBias + d->d_un.d_ptr); break;
            case DT_PLTRELSZ: jmprelSize = d->d_un.d_val; break;
            case DT_RELA: rela = reinterpret_cast<const Elf64_Rela*>(loadBias + d->d_un.d_ptr); break;
            case DT_RELASZ: relaSize = d->d_un.d_val; break;
            default: break;
        }
    }
    if (!symtab || !strtab) return 0;

    int patched = 0;
    auto scanRela = [&](const Elf64_Rela* table, size_t bytes) {
        if (!table || bytes == 0) return;
        size_t count = bytes / sizeof(Elf64_Rela);
        for (size_t i = 0; i < count; ++i) {
            uint32_t symIdx = ELF64_R_SYM(table[i].r_info);
            if (symIdx == 0) continue;
            const char* name = strtab + symtab[symIdx].st_name;
            if (name && std::strcmp(name, targetSym) == 0) {
                void** slot = reinterpret_cast<void**>(loadBias + table[i].r_offset);
                if (patchSlot(slot, newFunc, outOrig)) {
                    ++patched;
                }
            }
        }
    };

    scanRela(jmprel, jmprelSize);
    scanRela(rela, relaSize);
    return patched;
}
#endif
} // namespace

std::vector<MappedElf> listLoadedLibraries() {
    std::vector<MappedElf> out;
    FILE* f = std::fopen("/proc/self/maps", "r");
    if (!f) return out;

    std::set<std::pair<dev_t, ino_t>> seen;
    char line[1024];
    while (std::fgets(line, sizeof(line), f)) {
        unsigned long start = 0, end = 0, offset = 0;
        unsigned int devMaj = 0, devMin = 0;
        unsigned long inode = 0;
        char perms[8] = {0};
        char path[512] = {0};
        int n = std::sscanf(line, "%lx-%lx %7s %lx %x:%x %lu %511[^\n]",
                            &start, &end, perms, &offset, &devMaj, &devMin, &inode, path);
        if (n < 8 || inode == 0) continue;
        std::string sPath(path);
        if (shouldSkipLibrary(sPath)) continue;
        dev_t dev = makedev(devMaj, devMin);
        auto key = std::make_pair(dev, static_cast<ino_t>(inode));
        if (seen.insert(key).second) {
            out.push_back(MappedElf{dev, static_cast<ino_t>(inode), static_cast<uintptr_t>(start), sPath});
        }
    }
    std::fclose(f);
    return out;
}

int patchElfSymbolInLoadedLibs(const char* symbolName, void* newFunc, void** outOrigFunc) {
#if defined(__LP64__) && (defined(__ANDROID__) || defined(__linux__))
    struct Ctx {
        const char* sym;
        void* newFn;
        void** origFn;
        int total;
    } ctx{symbolName, newFunc, outOrigFunc, 0};

    ::dl_iterate_phdr([](dl_phdr_info* info, size_t, void* data) -> int {
        auto* c = static_cast<Ctx*>(data);
        if (!info || !info->dlpi_name || shouldSkipLibrary(info->dlpi_name)) return 0;
        for (int i = 0; i < info->dlpi_phnum; ++i) {
            if (info->dlpi_phdr[i].p_type == PT_DYNAMIC) {
                const Elf64_Dyn* dyn = reinterpret_cast<const Elf64_Dyn*>(
                    info->dlpi_addr + info->dlpi_phdr[i].p_vaddr);
                c->total += patchDynamicTable(info->dlpi_addr, dyn, c->sym, c->newFn, c->origFn);
                break;
            }
        }
        return 0;
    }, &ctx);
    return ctx.total;
#else
    (void)symbolName; (void)newFunc; (void)outOrigFunc;
    return 0;
#endif
}

} // namespace belial
