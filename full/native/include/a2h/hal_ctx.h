/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_HAL_CTX_H
#define A2H_HAL_CTX_H

#include "a2h/types.h"

typedef struct {
    bool     valid;
    uint32_t a2h_support;
    uint32_t a2h_ui_enable;
    uint32_t a2h_mode;
    uint32_t a2h_level;
    uint32_t vibrator_status;
    uint32_t app_map;
    uint32_t app_map_head;
    uint32_t app_map_size;
    uint64_t update_a2h_va;
    uint32_t update_a2h_size;
    uint64_t set_a2h_va;
    uint32_t set_a2h_size;
    uint64_t is_allowed_va;
    uint32_t is_allowed_size;
    uint64_t mgr_singleton_va; /* optional .bss/.data symbol VA if exported */
} a2h_tier1_offsets_t;

typedef struct {
    bool     valid;
    uint64_t is_a2h_app_va;
    uint32_t is_a2h_app_size;
    uint64_t strcmp_plt_va;
    uint64_t rw_seg_vaddr;
    uint64_t rw_seg_memsz;
    uint64_t rw_pool_va;
    uint32_t rw_tail_bytes;
    uint32_t pool_total_bytes;
    uint32_t buf_stride;
    uint32_t strcmp_call_count;
    uint32_t matched_anchor_strings;
    uint8_t  stock_code[A2H_MAX_STOCK_FUNC_SZ];
    char     fail_reason[128];
} a2h_tier0_plan_t;

typedef struct {
    bool     available;
    int32_t  card_index;
    char     haptics_source[64];
    bool     haptics_source_has_a2h;
    char     asp_a2h_slot[32];
    char     asp_pcm_slot[32];
    int32_t  a2h_level;
    int32_t  a2h_delay;
    double   lra_f0_hz;
    bool     dsp_bypass;
    bool     dvl_algo_enable;
    bool     svc_algo_enable;
    bool     dl3_ch3_on;
    bool     dl3_ch4_on;
    bool     cs35l43_checked;
    bool     cs35l43_isolation_ok;
    uint32_t cs35l43_checks_passed;
    uint32_t cs35l43_checks_total;
    char     cs35l43_failed_control[40];
} a2h_alsa_telemetry_t;

typedef struct {
    bool                 valid;
    int32_t              pid;
    uint64_t             starttime_ticks;
    uint64_t             elf_base;
    uint64_t             inode;
    uint64_t             dev;
    size_t               page_size;
    char                 process_name[128];
    char                 target_elf[256];
    char                 elf_sha256[65];
    char                 build_id[65];
    int32_t              a2h_prop;

    a2h_tier0_plan_t     tier0;
    a2h_tier1_offsets_t  tier1;
    a2h_alsa_telemetry_t alsa;

    char                 runtime_dir[256];
    char                 module_dir[256];
} a2h_hal_ctx_t;

/* Pure ELF64 AArch64 view (freestanding-safe for host x64 DLL matrix testing) */
typedef struct {
    uint64_t vaddr;
    uint64_t offset;
    uint64_t filesz;
    uint64_t memsz;
    uint32_t flags;
    uint64_t align;
} a2h_elf_seg_t;

#define A2H_ELF_MAX_LOADS 16

typedef struct {
    const uint8_t *data;
    size_t         size;
    uint32_t       load_count;
    a2h_elf_seg_t  loads[A2H_ELF_MAX_LOADS];
    uint64_t       dynsym_off;
    uint64_t       dynsym_size;
    uint64_t       dynsym_entsize;
    uint64_t       dynstr_off;
    uint64_t       dynstr_size;
    uint64_t       rela_plt_off;
    uint64_t       rela_plt_size;
    uint64_t       rela_plt_entsize;
    uint64_t       rela_dyn_off;
    uint64_t       rela_dyn_size;
    uint64_t       rela_dyn_entsize;
    char           sha256[65];
    char           build_id[65];
} a2h_elf_view_t;

/* ELF analysis API (pure C17, freestanding-safe) */
bool a2h_elf_parse(a2h_elf_view_t *view, const uint8_t *data, size_t size);
bool a2h_elf_va_to_off(const a2h_elf_view_t *view, uint64_t va, size_t len, size_t *out_off);
bool a2h_elf_is_va_exec(const a2h_elf_view_t *view, uint64_t va);
bool a2h_elf_find_sym(const a2h_elf_view_t *view, const char *name,
                      uint64_t *out_va, uint64_t *out_size);
bool a2h_elf_read_cstr(const a2h_elf_view_t *view, uint64_t va, char *out, size_t cap);
bool a2h_elf_has_rela_in_range(const a2h_elf_view_t *view, uint64_t start_va, uint64_t end_va);
void a2h_sha256_hex(const uint8_t *data, size_t len, char out_hex[65]);

/* Tier-0 structural discovery & AArch64 matcher emitter (pure C17, freestanding-safe) */
bool a2h_tier0_analyze(const a2h_elf_view_t *elf, size_t page_size, a2h_tier0_plan_t *out);
bool a2h_tier0_emit_matcher(uint64_t func_va, uint32_t func_size,
                            uint64_t pool_va, uint32_t buf_stride,
                            uint64_t strcmp_plt_va,
                            uint8_t *out_code, uint32_t *out_core_bytes);
bool a2h_tier0_emit_matcher_legacy_v2(uint64_t func_va, uint32_t func_size,
                                      uint64_t pool_va, uint32_t buf_stride,
                                      uint64_t strcmp_plt_va,
                                      uint8_t *out_code);

/* Tier-1 dynamic offset extractor (pure C17, freestanding-safe) */
bool a2h_tier1_analyze(const a2h_elf_view_t *elf, a2h_tier1_offsets_t *out);

#ifndef A2H_FREESTANDING
/* Live Android device discovery (stat-cached ELF) & zero-scan ALSA telemetry */
bool    a2h_hal_discover_live(a2h_hal_ctx_t *ctx, const char *runtime_dir);
bool    a2h_hal_discover_live_ex(a2h_hal_ctx_t *ctx, const char *runtime_dir, bool bypass_cache);
void    a2h_elf_cache_invalidate(void);
bool    a2h_hal_pid_alive_same(int32_t pid, uint64_t starttime_ticks);
bool    a2h_alsa_read_telemetry(a2h_alsa_telemetry_t *out);
void    a2h_alsa_cache_invalidate(void);
void    a2h_alsa_cache_close(void);
double  a2h_read_lra_f0_hz(void);
int32_t a2h_get_a2h_prop(void);

/* Crash-safe ptrace transaction & rollback persistence (ARB2 376B Lite-compatible) */
bool a2h_proc_read_mem(int32_t pid, uint64_t addr, void *buf, size_t len);
bool a2h_proc_write_mem(int32_t pid, uint64_t addr, const void *buf, size_t len);
int  a2h_ptrace_patch_text(int32_t pid, uint64_t func_va, uint32_t func_size,
                           const uint8_t *new_code, const uint8_t *rollback_code,
                           char *err_buf, size_t err_cap);
bool a2h_rollback_save(const a2h_hal_ctx_t *hal, const char *path);
bool a2h_rollback_exists_for_hal(const a2h_hal_ctx_t *hal, const char *path,
                                 uint8_t out_stock[A2H_MAX_STOCK_FUNC_SZ],
                                 uint32_t *out_size);
void a2h_rollback_clear(const char *path);
#endif

#endif /* A2H_HAL_CTX_H */
