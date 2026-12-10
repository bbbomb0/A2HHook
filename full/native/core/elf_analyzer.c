/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "a2h/hal_ctx.h"
#include "a2h/sha256.h"
#include "a2h/util.h"

#ifndef A2H_FREESTANDING
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif
#endif

void a2h_sha256_hex(const uint8_t *data, size_t len, char out_hex[65]) {
    uint8_t digest[32];
    a2h_sha256_raw(data, len, digest);
    a2h_bytes_to_hex(digest, 32u, out_hex);
}

/* ---- ELF64 AArch64 Constants ---- */
#define ELF_PT_LOAD         1u
#define ELF_PT_NOTE         4u
#define ELF_PF_X            1u
#define ELF_SHT_RELA        4u
#define ELF_SHT_NOTE        7u
#define ELF_SHT_DYNSYM      11u
#define ELF_EM_AARCH64      183u
#define ELF_NT_GNU_BUILD_ID 3u

static void parse_gnu_build_id_region(const uint8_t *buf, size_t len, char out_hex[65]) {
    size_t off = 0;
    while (off + 12u <= len) {
        uint32_t namesz = a2h_rd32_le(buf + off);
        uint32_t descsz = a2h_rd32_le(buf + off + 4u);
        uint32_t ntype  = a2h_rd32_le(buf + off + 8u);
        size_t name_off = off + 12u;
        size_t name_al  = (size_t)a2h_align_up(namesz, 4u);
        size_t desc_off = name_off + name_al;
        size_t desc_al  = (size_t)a2h_align_up(descsz, 4u);
        if (name_off > len || name_al > len - name_off ||
            desc_off > len || desc_al > len - desc_off) {
            break;
        }
        if (ntype == ELF_NT_GNU_BUILD_ID && namesz == 4u &&
            a2h_memcmp(buf + name_off, "GNU\0", 4u) == 0 &&
            descsz > 0 && descsz <= 32u) {
            a2h_bytes_to_hex(buf + desc_off, descsz, out_hex);
            return;
        }
        off = desc_off + desc_al;
    }
}

bool a2h_elf_parse(a2h_elf_view_t *view, const uint8_t *data, size_t size) {
    if (!view || !data || size < 64u) return false;
    a2h_memset(view, 0, sizeof(*view));
    view->data = data;
    view->size = size;

    /* ELF64 little-endian AArch64 check */
    if (data[0] != 0x7fu || data[1] != 'E' || data[2] != 'L' || data[3] != 'F') return false;
    if (data[4] != 2u || data[5] != 1u) return false; /* ELFCLASS64, ELFDATA2LSB */
    uint16_t e_machine = a2h_rd16_le(data + 18u);
    if (e_machine != ELF_EM_AARCH64) return false;

    uint64_t e_phoff     = a2h_rd64_le(data + 32u);
    uint64_t e_shoff     = a2h_rd64_le(data + 40u);
    uint16_t e_phentsize = a2h_rd16_le(data + 54u);
    uint16_t e_phnum     = a2h_rd16_le(data + 56u);
    uint16_t e_shentsize = a2h_rd16_le(data + 58u);
    uint16_t e_shnum     = a2h_rd16_le(data + 60u);

    if (e_phentsize < 56u || e_phnum == 0 || e_phoff > size ||
        (uint64_t)e_phnum * (uint64_t)e_phentsize > size - e_phoff) {
        return false;
    }

    for (uint16_t i = 0; i < e_phnum; i++) {
        const uint8_t *ph = data + e_phoff + (size_t)i * e_phentsize;
        uint32_t p_type   = a2h_rd32_le(ph + 0u);
        uint32_t p_flags  = a2h_rd32_le(ph + 4u);
        uint64_t p_offset = a2h_rd64_le(ph + 8u);
        uint64_t p_vaddr  = a2h_rd64_le(ph + 16u);
        uint64_t p_filesz = a2h_rd64_le(ph + 32u);
        uint64_t p_memsz  = a2h_rd64_le(ph + 40u);
        uint64_t p_align  = a2h_rd64_le(ph + 48u);

        if (p_type == ELF_PT_LOAD) {
            if (p_offset > size || p_filesz > size - p_offset || p_memsz < p_filesz) {
                return false;
            }
            if (view->load_count < A2H_ELF_MAX_LOADS) {
                a2h_elf_seg_t *seg = &view->loads[view->load_count++];
                seg->vaddr  = p_vaddr;
                seg->offset = p_offset;
                seg->filesz = p_filesz;
                seg->memsz  = p_memsz;
                seg->flags  = p_flags;
                seg->align  = p_align;
            }
        } else if (p_type == ELF_PT_NOTE && view->build_id[0] == '\0') {
            if (p_offset <= size && p_filesz <= size - p_offset) {
                parse_gnu_build_id_region(data + p_offset, (size_t)p_filesz, view->build_id);
            }
        }
    }

    if (view->load_count == 0) return false;

    /* Parse section headers for .dynsym, .dynstr, .rela.plt, .rela.dyn, and fallback .note */
    if (e_shoff != 0 && e_shentsize >= 64u && e_shnum > 0 &&
        e_shoff <= size && (uint64_t)e_shnum * (uint64_t)e_shentsize <= size - e_shoff) {
        uint32_t dynsym_link = 0;
        for (uint16_t i = 0; i < e_shnum; i++) {
            const uint8_t *sh = data + e_shoff + (size_t)i * e_shentsize;
            uint32_t sh_type    = a2h_rd32_le(sh + 4u);
            uint64_t sh_offset  = a2h_rd64_le(sh + 24u);
            uint64_t sh_size    = a2h_rd64_le(sh + 32u);
            uint32_t sh_link    = a2h_rd32_le(sh + 40u);
            uint64_t sh_entsize = a2h_rd64_le(sh + 56u);

            if (sh_offset > size || sh_size > size - sh_offset) continue;

            if (sh_type == ELF_SHT_DYNSYM && sh_entsize >= 24u) {
                view->dynsym_off     = sh_offset;
                view->dynsym_size    = sh_size;
                view->dynsym_entsize = sh_entsize;
                dynsym_link          = sh_link;
            } else if (sh_type == ELF_SHT_NOTE && view->build_id[0] == '\0') {
                parse_gnu_build_id_region(data + sh_offset, (size_t)sh_size, view->build_id);
            } else if (sh_type == ELF_SHT_RELA && sh_entsize >= 24u && sh_size >= 24u) {
                uint64_t r_info = a2h_rd64_le(data + sh_offset + 8u);
                if ((r_info & 0xffffffffULL) == 1026ULL) { /* R_AARCH64_JUMP_SLOT -> .rela.plt */
                    view->rela_plt_off     = sh_offset;
                    view->rela_plt_size    = sh_size;
                    view->rela_plt_entsize = sh_entsize;
                } else if (view->rela_dyn_size == 0) {
                    view->rela_dyn_off     = sh_offset;
                    view->rela_dyn_size    = sh_size;
                    view->rela_dyn_entsize = sh_entsize;
                }
            }
        }
        if (view->dynsym_size > 0 && dynsym_link < e_shnum) {
            const uint8_t *str_sh = data + e_shoff + (size_t)dynsym_link * e_shentsize;
            uint64_t s_off  = a2h_rd64_le(str_sh + 24u);
            uint64_t s_size = a2h_rd64_le(str_sh + 32u);
            if (s_off <= size && s_size <= size - s_off) {
                view->dynstr_off  = s_off;
                view->dynstr_size = s_size;
            }
        }
    }

    a2h_sha256_hex(data, size, view->sha256);
    return true;
}

static bool rela_table_hits_range(const a2h_elf_view_t *view,
                                  uint64_t off, uint64_t sz, uint64_t entsize,
                                  uint64_t start_va, uint64_t end_va) {
    if (sz == 0 || entsize < 24u) return false;
    for (uint64_t ro = 0; ro + entsize <= sz; ro += entsize) {
        uint64_t r_offset = a2h_rd64_le(view->data + off + ro);
        if (r_offset >= start_va && r_offset < end_va) return true;
    }
    return false;
}

bool a2h_elf_has_rela_in_range(const a2h_elf_view_t *view, uint64_t start_va, uint64_t end_va) {
    if (!view || end_va <= start_va) return false;
    if (rela_table_hits_range(view, view->rela_plt_off, view->rela_plt_size,
                              view->rela_plt_entsize, start_va, end_va)) {
        return true;
    }
    if (rela_table_hits_range(view, view->rela_dyn_off, view->rela_dyn_size,
                              view->rela_dyn_entsize, start_va, end_va)) {
        return true;
    }
    return false;
}

bool a2h_elf_va_to_off(const a2h_elf_view_t *view, uint64_t va, size_t len, size_t *out_off) {
    if (!view || !out_off) return false;
    for (uint32_t i = 0; i < view->load_count; i++) {
        const a2h_elf_seg_t *s = &view->loads[i];
        if (va >= s->vaddr && va - s->vaddr <= s->filesz) {
            uint64_t rel = va - s->vaddr;
            if ((uint64_t)len <= s->filesz - rel) {
                uint64_t foff = s->offset + rel;
                if (foff <= view->size && (uint64_t)len <= view->size - foff) {
                    *out_off = (size_t)foff;
                    return true;
                }
            }
        }
    }
    return false;
}

bool a2h_elf_is_va_exec(const a2h_elf_view_t *view, uint64_t va) {
    if (!view) return false;
    for (uint32_t i = 0; i < view->load_count; i++) {
        const a2h_elf_seg_t *s = &view->loads[i];
        if ((s->flags & ELF_PF_X) && va >= s->vaddr && va < s->vaddr + s->filesz) {
            return true;
        }
    }
    return false;
}

bool a2h_elf_find_sym(const a2h_elf_view_t *view, const char *name,
                      uint64_t *out_va, uint64_t *out_size) {
    if (!view || !name || view->dynsym_size == 0 || view->dynstr_size == 0 ||
        view->dynsym_entsize < 24u) {
        return false;
    }
    const uint8_t *strtab = view->data + view->dynstr_off;
    size_t strsz = (size_t)view->dynstr_size;
    size_t nlen = a2h_strlen(name);

    for (uint64_t off = 0; off + view->dynsym_entsize <= view->dynsym_size;
         off += view->dynsym_entsize) {
        const uint8_t *sym = view->data + view->dynsym_off + off;
        uint32_t st_name  = a2h_rd32_le(sym + 0u);
        uint16_t st_shndx = a2h_rd16_le(sym + 6u);
        uint64_t st_value = a2h_rd64_le(sym + 8u);
        uint64_t st_size  = a2h_rd64_le(sym + 16u);

        if (st_shndx == 0 || st_name >= strsz) continue;
        if (st_name + nlen < strsz &&
            a2h_memcmp(strtab + st_name, name, nlen) == 0 &&
            strtab[st_name + nlen] == '\0') {
            if (out_va)   *out_va = st_value;
            if (out_size) *out_size = st_size;
            return true;
        }
    }
    return false;
}

bool a2h_elf_read_cstr(const a2h_elf_view_t *view, uint64_t va, char *out, size_t cap) {
    if (!view || !out || cap < 2u) return false;
    size_t foff = 0;
    if (!a2h_elf_va_to_off(view, va, 1u, &foff)) return false;
    size_t max_scan = view->size - foff;
    if (max_scan > cap - 1u) max_scan = cap - 1u;
    for (size_t i = 0; i < max_scan; i++) {
        uint8_t c = view->data[foff + i];
        out[i] = (char)c;
        if (c == 0) return true;
        if (c < 0x09u || (c > 0x0du && c < 0x20u) || c >= 0x7fu) return false;
    }
    out[max_scan] = '\0';
    return false;
}

#ifndef A2H_FREESTANDING

int32_t a2h_get_a2h_prop(void) {
#ifdef __ANDROID__
    char val[PROP_VALUE_MAX] = {0};
    int len = __system_property_get("persist.vendor.audio.a2h", val);
    if (len <= 0) return 0;
    return (int32_t)strtol(val, NULL, 10);
#else
    return 0;
#endif
}

static bool read_proc_starttime(int32_t pid, uint64_t *out_ticks) {
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/stat", pid);
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    char buf[1024];
    ssize_t n = read(fd, buf, sizeof(buf) - 1u);
    close(fd);
    if (n <= 0) return false;
    buf[n] = '\0';
    char *rp = strrchr(buf, ')');
    if (!rp || rp[1] != ' ') return false;
    char *p = rp + 2;
    /* Field 3 is state; field 22 is starttime (index 19 after ') ') */
    for (int field = 0; field < 19; field++) {
        p = strchr(p, ' ');
        if (!p) return false;
        while (*p == ' ') p++;
    }
    char *end = NULL;
    unsigned long long ticks = strtoull(p, &end, 10);
    if (!end || end == p || ticks == 0) return false;
    *out_ticks = (uint64_t)ticks;
    return true;
}

static bool read_proc_name(int32_t pid, char *out, size_t cap) {
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/cmdline", pid);
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd >= 0) {
        char buf[256];
        ssize_t n = read(fd, buf, sizeof(buf) - 1u);
        close(fd);
        if (n > 0) {
            buf[n] = '\0';
            const char *base = strrchr(buf, '/');
            a2h_strlcpy(out, base ? base + 1 : buf, cap);
            if (out[0] != '\0') return true;
        }
    }
    snprintf(path, sizeof(path), "/proc/%d/comm", pid);
    fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    char buf[128];
    ssize_t n = read(fd, buf, sizeof(buf) - 1u);
    close(fd);
    if (n <= 0) return false;
    buf[n] = '\0';
    while (n > 0 && (buf[n - 1] == '\n' || buf[n - 1] == '\r')) buf[--n] = '\0';
    a2h_strlcpy(out, buf, cap);
    return out[0] != '\0';
}

bool a2h_hal_pid_alive_same(int32_t pid, uint64_t starttime_ticks) {
    if (pid <= 1) return false;
    uint64_t cur_ticks = 0;
    if (!read_proc_starttime(pid, &cur_ticks)) return false;
    return cur_ticks == starttime_ticks;
}

static bool parse_maps_for_audio_hal(int32_t pid, uint64_t *out_base,
                                     uint64_t *out_inode, uint64_t *out_dev,
                                     char *out_path, size_t path_cap) {
    char maps_path[64];
    snprintf(maps_path, sizeof(maps_path), "/proc/%d/maps", pid);
    FILE *fp = fopen(maps_path, "re");
    if (!fp) return false;

    char line[512];
    bool found_base = false;
    bool has_exec = false;
    bool has_rw = false;
    uint64_t base = 0, inode = 0, dev = 0;
    char matched_path[256] = {0};

    while (fgets(line, sizeof(line), fp)) {
        if (!strstr(line, "/audio.primary.") || !strstr(line, ".so")) continue;
        unsigned long long start = 0, end = 0, offset = 0, ino = 0;
        unsigned int dev_maj = 0, dev_min = 0;
        char perms[8] = {0};
        char path[256] = {0};
        int matched = sscanf(line, "%llx-%llx %7s %llx %x:%x %llu %255s",
                             &start, &end, perms, &offset, &dev_maj, &dev_min, &ino, path);
        if (matched < 8) continue;
        if (strstr(path, "(deleted)")) continue;

        if (!found_base) {
            if (offset != 0) continue;
            base  = (uint64_t)start;
            inode = (uint64_t)ino;
            dev   = ((uint64_t)dev_maj << 32) | (uint64_t)dev_min;
            a2h_strlcpy(matched_path, path, sizeof(matched_path));
            found_base = true;
        } else if (strcmp(path, matched_path) != 0) {
            continue;
        }

        if (perms[2] == 'x') has_exec = true;
        if (perms[1] == 'w') has_rw   = true;
        if (found_base && has_exec && has_rw) break;
    }
    fclose(fp);

    /* Require base + executable + writable mappings so we never attach mid-dlopen() */
    if (!found_base || !has_exec || !has_rw) return false;

    *out_base  = base;
    *out_inode = inode;
    *out_dev   = dev;
    a2h_strlcpy(out_path, matched_path, path_cap);
    return true;
}

typedef struct {
    bool                valid;
    dev_t               st_dev;
    ino_t               st_ino;
    off_t               st_size;
    struct timespec     st_mtim;
    size_t              page_size;
    int32_t             last_hal_pid;
    char                elf_sha256[65];
    char                build_id[65];
    a2h_tier0_plan_t    tier0;
    a2h_tier1_offsets_t tier1;
} a2h_elf_cache_t;

static a2h_elf_cache_t g_elf_cache;

void a2h_elf_cache_invalidate(void) {
    a2h_memset(&g_elf_cache, 0, sizeof(g_elf_cache));
}

static bool load_and_analyze_elf_cached(const char *path, size_t page_size, bool bypass_cache,
                                        a2h_hal_ctx_t *ctx) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        a2h_strlcpy(ctx->tier0.fail_reason, "failed to open on-disk audio HAL ELF",
                    sizeof(ctx->tier0.fail_reason));
        return false;
    }

    struct stat st;
    if (fstat(fd, &st) != 0 || !S_ISREG(st.st_mode) ||
        st.st_size < 64 || st.st_size > 64 * 1024 * 1024) {
        close(fd);
        a2h_strlcpy(ctx->tier0.fail_reason, "invalid on-disk audio HAL ELF size",
                    sizeof(ctx->tier0.fail_reason));
        return false;
    }

    /* Fast path: stat-keyed cache avoids re-reading & re-hashing 4.45 MB ELF! */
    if (!bypass_cache && g_elf_cache.valid &&
        g_elf_cache.st_dev == st.st_dev &&
        g_elf_cache.st_ino == st.st_ino &&
        g_elf_cache.st_size == st.st_size &&
        g_elf_cache.st_mtim.tv_sec == st.st_mtim.tv_sec &&
        g_elf_cache.st_mtim.tv_nsec == st.st_mtim.tv_nsec &&
        g_elf_cache.page_size == page_size) {
        close(fd);
        a2h_strlcpy(ctx->elf_sha256, g_elf_cache.elf_sha256, sizeof(ctx->elf_sha256));
        a2h_strlcpy(ctx->build_id, g_elf_cache.build_id, sizeof(ctx->build_id));
        ctx->tier0 = g_elf_cache.tier0;
        ctx->tier1 = g_elf_cache.tier1;
        ctx->valid = true;
        return true;
    }

    size_t sz = (size_t)st.st_size;
    bool used_mmap = false;
    uint8_t *elf_buf = (uint8_t *)mmap(NULL, sz, PROT_READ, MAP_PRIVATE, fd, 0);
    if (elf_buf != MAP_FAILED) {
        used_mmap = true;
    } else {
        elf_buf = (uint8_t *)malloc(sz);
        if (!elf_buf) {
            close(fd);
            a2h_strlcpy(ctx->tier0.fail_reason, "out of memory reading audio HAL ELF",
                        sizeof(ctx->tier0.fail_reason));
            return false;
        }
        size_t got = 0;
        while (got < sz) {
            ssize_t r = read(fd, elf_buf + got, sz - got);
            if (r < 0 && errno == EINTR) continue;
            if (r <= 0) {
                free(elf_buf);
                close(fd);
                a2h_strlcpy(ctx->tier0.fail_reason, "failed to read on-disk audio HAL ELF",
                            sizeof(ctx->tier0.fail_reason));
                return false;
            }
            got += (size_t)r;
        }
    }
    close(fd);

    a2h_elf_view_t view;
    bool parsed = a2h_elf_parse(&view, elf_buf, sz);
    if (parsed) {
        a2h_strlcpy(ctx->elf_sha256, view.sha256, sizeof(ctx->elf_sha256));
        a2h_strlcpy(ctx->build_id, view.build_id, sizeof(ctx->build_id));
        a2h_tier0_analyze(&view, page_size, &ctx->tier0);
        a2h_tier1_analyze(&view, &ctx->tier1);
        ctx->valid = true;

        g_elf_cache.valid     = true;
        g_elf_cache.st_dev    = st.st_dev;
        g_elf_cache.st_ino    = st.st_ino;
        g_elf_cache.st_size   = st.st_size;
        g_elf_cache.st_mtim   = st.st_mtim;
        g_elf_cache.page_size = page_size;
        a2h_strlcpy(g_elf_cache.elf_sha256, view.sha256, sizeof(g_elf_cache.elf_sha256));
        a2h_strlcpy(g_elf_cache.build_id, view.build_id, sizeof(g_elf_cache.build_id));
        g_elf_cache.tier0 = ctx->tier0;
        g_elf_cache.tier1 = ctx->tier1;
    } else {
        a2h_strlcpy(ctx->tier0.fail_reason, "invalid ELF64 AArch64 binary",
                    sizeof(ctx->tier0.fail_reason));
    }

    if (used_mmap) munmap(elf_buf, sz);
    else free(elf_buf);
    return ctx->valid;
}

bool a2h_hal_discover_live_ex(a2h_hal_ctx_t *ctx, const char *runtime_dir, bool bypass_cache) {
    if (!ctx) return false;
    char saved_mod[256];
    a2h_strlcpy(saved_mod, ctx->module_dir, sizeof(saved_mod));

    a2h_memset(ctx, 0, sizeof(*ctx));
    a2h_strlcpy(ctx->module_dir, saved_mod, sizeof(ctx->module_dir));
    ctx->a2h_prop = a2h_get_a2h_prop();
    long ps = sysconf(_SC_PAGESIZE);
    ctx->page_size = (ps > 0) ? (size_t)ps : 4096u;
    if (runtime_dir) a2h_strlcpy(ctx->runtime_dir, runtime_dir, sizeof(ctx->runtime_dir));

    /* Read ALSA telemetry independently of HAL process discovery */
    a2h_alsa_read_telemetry(&ctx->alsa);

    int32_t found_pid = -1;
    uint64_t found_base = 0, found_inode = 0, found_dev = 0;
    char found_path[256] = {0};
    char found_name[128] = {0};

    /* Fast path: check cached HAL PID first */
    if (!bypass_cache && g_elf_cache.last_hal_pid > 1) {
        int32_t lpid = g_elf_cache.last_hal_pid;
        char pname[128] = {0};
        if (read_proc_name(lpid, pname, sizeof(pname)) &&
            parse_maps_for_audio_hal(lpid, &found_base, &found_inode, &found_dev,
                                     found_path, sizeof(found_path))) {
            found_pid = lpid;
            a2h_strlcpy(found_name, pname, sizeof(found_name));
        }
    }

    if (found_pid < 0) {
        DIR *proc = opendir("/proc");
        if (!proc) return false;

        for (int pass = 0; pass < 2 && found_pid < 0; pass++) {
            rewinddir(proc);
            struct dirent *de;
            while ((de = readdir(proc)) != NULL) {
                if (!isdigit((unsigned char)de->d_name[0])) continue;
                char *endp = NULL;
                long pid_l = strtol(de->d_name, &endp, 10);
                if (!endp || *endp != '\0' || pid_l <= 1 || pid_l == getpid()) continue;
                int32_t pid = (int32_t)pid_l;

                char pname[128] = {0};
                if (!read_proc_name(pid, pname, sizeof(pname))) continue;
                bool is_preferred = (strstr(pname, "audio.service") != NULL);
                if (pass == 0 && !is_preferred) continue;
                if (pass == 1 && is_preferred) continue;

                uint64_t base = 0, inode = 0, dev = 0;
                char elf_path[256] = {0};
                if (parse_maps_for_audio_hal(pid, &base, &inode, &dev, elf_path, sizeof(elf_path))) {
                    found_pid   = pid;
                    found_base  = base;
                    found_inode = inode;
                    found_dev   = dev;
                    a2h_strlcpy(found_path, elf_path, sizeof(found_path));
                    a2h_strlcpy(found_name, pname, sizeof(found_name));
                    break;
                }
            }
        }
        closedir(proc);
    }

    if (found_pid < 0) {
        g_elf_cache.last_hal_pid = 0;
        a2h_strlcpy(ctx->tier0.fail_reason, "audio HAL process not found", sizeof(ctx->tier0.fail_reason));
        return false;
    }

    ctx->pid      = found_pid;
    ctx->elf_base = found_base;
    ctx->inode    = found_inode;
    ctx->dev      = found_dev;
    a2h_strlcpy(ctx->process_name, found_name, sizeof(ctx->process_name));
    a2h_strlcpy(ctx->target_elf, found_path, sizeof(ctx->target_elf));
    read_proc_starttime(found_pid, &ctx->starttime_ticks);
    g_elf_cache.last_hal_pid = found_pid;

    return load_and_analyze_elf_cached(found_path, ctx->page_size, bypass_cache, ctx);
}

bool a2h_hal_discover_live(a2h_hal_ctx_t *ctx, const char *runtime_dir) {
    return a2h_hal_discover_live_ex(ctx, runtime_dir, false);
}

#endif /* !A2H_FREESTANDING */
