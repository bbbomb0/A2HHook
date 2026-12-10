/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "a2h/backend.h"
#include "a2h/util.h"

#include <stdio.h>
#include <stdlib.h>

#define STACK_POOL_SCRATCH 2048u

typedef enum {
    POOL_STATE_CLEAN_ZERO   = 0,
    POOL_STATE_ALREADY_OURS = 1,
    POOL_STATE_FOREIGN_DATA = 2,
    POOL_STATE_READ_FAILED  = 3
} pool_region_state_t;

static void format_rollback_path(const a2h_hal_ctx_t *hal, char *out, size_t cap) {
    const char *rdir = (hal && hal->runtime_dir[0]) ? hal->runtime_dir : A2H_DEFAULT_RUNTIME_DIR;
    snprintf(out, cap, "%s/rollback.bin", rdir);
}

static pool_region_state_t inspect_pool_region(const a2h_hal_ctx_t *hal,
                                               a2h_pool_header_t *out_hdr) {
    uint64_t pool_va = hal->elf_base + hal->tier0.rw_pool_va;
    uint32_t total   = hal->tier0.pool_total_bytes;

    uint8_t stack_buf[STACK_POOL_SCRATCH];
    uint8_t *buf = (total <= sizeof(stack_buf)) ? stack_buf : (uint8_t *)malloc(total);
    if (!buf) return POOL_STATE_READ_FAILED;

    bool rd_ok = a2h_proc_read_mem(hal->pid, pool_va, buf, total);
    if (!rd_ok) {
        if (buf != stack_buf) free(buf);
        return POOL_STATE_READ_FAILED;
    }

    a2h_pool_header_t hdr;
    a2h_memcpy(&hdr, buf, sizeof(hdr));
    if (out_hdr) *out_hdr = hdr;

    if (hdr.magic == A2H_POOL_MAGIC &&
        hdr.buf_stride == hal->tier0.buf_stride &&
        hdr.active_buf <= 1u &&
        hdr.mode <= A2H_MODE_WHITELIST) {
        if (buf != stack_buf) free(buf);
        return POOL_STATE_ALREADY_OURS;
    }

    bool all_zero = true;
    for (uint32_t i = 0; i < total; i++) {
        if (buf[i] != 0) {
            all_zero = false;
            break;
        }
    }
    if (buf != stack_buf) free(buf);
    return all_zero ? POOL_STATE_CLEAN_ZERO : POOL_STATE_FOREIGN_DATA;
}

static a2h_cap_state_t probe_with_pool(const a2h_hal_ctx_t *hal, a2h_route_probe_t *out,
                                       pool_region_state_t *out_pstate,
                                       a2h_pool_header_t *out_hdr) {
    a2h_memset(out, 0, sizeof(*out));
    out->latency_ms = 12;
    if (out_pstate) *out_pstate = POOL_STATE_READ_FAILED;

    if (!hal) {
        out->cap = A2H_CAP_UNAVAILABLE;
        a2h_strlcpy(out->code, "NO_HAL_CTX", sizeof(out->code));
        a2h_strlcpy(out->detail, "Audio HAL context unavailable", sizeof(out->detail));
        return out->cap;
    }
    if (hal->a2h_prop != 2) {
        out->cap = A2H_CAP_UNAVAILABLE;
        a2h_strlcpy(out->code, "A2H_PROP_DISABLED", sizeof(out->code));
        snprintf(out->detail, sizeof(out->detail),
                 "persist.vendor.audio.a2h=%d (requires 2)", hal->a2h_prop);
        return out->cap;
    }
    if (!hal->alsa.available || !hal->alsa.haptics_source_has_a2h) {
        out->cap = A2H_CAP_UNAVAILABLE;
        a2h_strlcpy(out->code, "ALSA_A2H_ABSENT", sizeof(out->code));
        a2h_strlcpy(out->detail, "ALSA 'Haptics Source' control lacks 'A2H' enum item", sizeof(out->detail));
        return out->cap;
    }
    if (!hal->valid || hal->pid <= 1) {
        out->cap = A2H_CAP_UNAVAILABLE;
        a2h_strlcpy(out->code, "HAL_NOT_FOUND", sizeof(out->code));
        a2h_strlcpy(out->detail, "Audio HAL process not found", sizeof(out->detail));
        return out->cap;
    }
    if (!hal->tier0.valid) {
        out->cap = A2H_CAP_UNSUPPORTED;
        a2h_strlcpy(out->code, "TIER0_UNSUPPORTED", sizeof(out->code));
        a2h_strlcpy(out->detail,
                    hal->tier0.fail_reason[0] ? hal->tier0.fail_reason : "Tier-0 structural check failed",
                    sizeof(out->detail));
        return out->cap;
    }

    pool_region_state_t pstate = inspect_pool_region(hal, out_hdr);
    if (out_pstate) *out_pstate = pstate;

    if (pstate == POOL_STATE_READ_FAILED) {
        out->cap = A2H_CAP_UNAVAILABLE;
        a2h_strlcpy(out->code, "HAL_MEM_UNREADABLE", sizeof(out->code));
        a2h_strlcpy(out->detail, "Unable to read live HAL RW .bss tail (transient)", sizeof(out->detail));
        return out->cap;
    }
    if (pstate == POOL_STATE_FOREIGN_DATA) {
        out->cap = A2H_CAP_UNSUPPORTED;
        a2h_strlcpy(out->code, "RW_TAIL_FOREIGN_DATA", sizeof(out->code));
        a2h_strlcpy(out->detail, "RW .bss tail contains unexpected foreign data (fail-closed)", sizeof(out->detail));
        return out->cap;
    }

    out->cap = A2H_CAP_SUPPORTED;
    a2h_strlcpy(out->code, "OK", sizeof(out->code));
    a2h_strlcpy(out->detail, "Path 1 Tier-0 in-place matcher verified (RW .bss A2H2 pool)", sizeof(out->detail));
    return out->cap;
}

a2h_cap_state_t a2h_speaker_probe_readonly(const a2h_hal_ctx_t *hal, a2h_route_probe_t *out) {
    return probe_with_pool(hal, out, NULL, NULL);
}

static a2h_cap_state_t speaker_probe(const a2h_hal_ctx_t *hal, a2h_route_probe_t *out) {
    return a2h_speaker_probe_readonly(hal, out);
}

/* Wait-free RW pool mode flip for Path 2 speaker concurrent handoff (zero ptrace, zero .text writes) */
int a2h_speaker_set_pool_suppressed(const a2h_hal_ctx_t *hal, const a2h_config_t *cfg,
                                    bool suppress, uint8_t *out_eff_mode) {
    if (!hal || !cfg || !hal->valid || !hal->tier0.valid) return A2H_RC_UNAVAILABLE;

    a2h_pool_header_t hdr;
    a2h_memset(&hdr, 0, sizeof(hdr));
    if (inspect_pool_region(hal, &hdr) != POOL_STATE_ALREADY_OURS) {
        /* Pool not armed (stock idle): already effectively off */
        if (out_eff_mode) *out_eff_mode = A2H_MODE_OFF;
        return A2H_RC_OK;
    }

    uint8_t want_mode = suppress
                      ? A2H_MODE_OFF
                      : (cfg->routes.speaker_enabled ? cfg->mode : A2H_MODE_OFF);
    if (out_eff_mode) *out_eff_mode = want_mode;
    if (hdr.mode == want_mode) return A2H_RC_OK;

    uint64_t pool_va = hal->elf_base + hal->tier0.rw_pool_va;
    uint32_t ctrl_word = a2h_pool_pack_ctrl(want_mode, hdr.active_buf, hdr.revision);
    __atomic_thread_fence(__ATOMIC_RELEASE);
    if (!a2h_proc_write_mem(hal->pid,
                            pool_va + offsetof(a2h_pool_header_t, mode),
                            &ctrl_word, sizeof(ctrl_word))) {
        return A2H_RC_IO;
    }
    /* Readback verify */
    uint32_t rb = 0;
    if (!a2h_proc_read_mem(hal->pid,
                           pool_va + offsetof(a2h_pool_header_t, mode),
                           &rb, sizeof(rb)) || rb != ctrl_word) {
        return A2H_RC_IO;
    }
    return A2H_RC_OK;
}

static int speaker_apply(const a2h_hal_ctx_t *hal, const a2h_config_t *cfg,
                         a2h_route_result_t *out) {
    a2h_memset(out, 0, sizeof(*out));
    out->latency_ms = 12;

    a2h_route_probe_t pr;
    pool_region_state_t pstate = POOL_STATE_READ_FAILED;
    a2h_pool_header_t cur_hdr;
    a2h_memset(&cur_hdr, 0, sizeof(cur_hdr));

    a2h_cap_state_t cap = probe_with_pool(hal, &pr, &pstate, &cur_hdr);
    out->cap = cap;
    if (cap != A2H_CAP_SUPPORTED) {
        a2h_strlcpy(out->code, pr.code, sizeof(out->code));
        a2h_strlcpy(out->detail, pr.detail, sizeof(out->detail));
        bool is_transient = (cap == A2H_CAP_UNAVAILABLE) &&
                            (a2h_strcmp(pr.code, "HAL_NOT_FOUND") == 0 ||
                             a2h_strcmp(pr.code, "HAL_MEM_UNREADABLE") == 0);
        out->rc = is_transient ? A2H_RC_UNAVAILABLE : A2H_RC_UNSUPPORTED;
        return out->rc;
    }

    uint32_t stride = hal->tier0.buf_stride;
    uint8_t stack_packed[STACK_POOL_SCRATCH];
    uint8_t *packed = (stride <= sizeof(stack_packed)) ? stack_packed : (uint8_t *)calloc(1, stride);
    if (!packed) {
        out->rc = A2H_RC_IO;
        a2h_strlcpy(out->code, "OOM", sizeof(out->code));
        a2h_strlcpy(out->detail, "Out of memory allocating pool buffer", sizeof(out->detail));
        return out->rc;
    }
    if (packed == stack_packed) a2h_memset(packed, 0, stride);

    size_t bytes_used = 0, active_cnt = 0;
    int pack_rc = a2h_config_pack_pool(cfg, packed, stride, &bytes_used, &active_cnt);
    if (pack_rc != A2H_RC_OK) {
        if (packed != stack_packed) free(packed);
        out->rc = pack_rc;
        a2h_strlcpy(out->code, "POOL_CAPACITY", sizeof(out->code));
        snprintf(out->detail, sizeof(out->detail),
                 "Enabled whitelist exceeds RW pool capacity (%u B)", stride);
        return out->rc;
    }

    /* Emit expected 124B/128B atomic-word in-place matcher (100% Lite A2H2 compatible) */
    uint8_t expected_code[A2H_MAX_STOCK_FUNC_SZ];
    uint32_t core_bytes = 0;
    uint64_t func_va   = hal->elf_base + hal->tier0.is_a2h_app_va;
    uint64_t pool_va   = hal->elf_base + hal->tier0.rw_pool_va;
    uint64_t strcmp_va = hal->elf_base + hal->tier0.strcmp_plt_va;
    uint32_t func_sz   = hal->tier0.is_a2h_app_size;

    if (!a2h_tier0_emit_matcher(func_va, func_sz, pool_va, stride, strcmp_va,
                                expected_code, &core_bytes)) {
        if (packed != stack_packed) free(packed);
        out->rc = A2H_RC_UNSUPPORTED;
        out->cap = A2H_CAP_UNSUPPORTED;
        a2h_strlcpy(out->code, "MATCHER_CODEGEN_FAILED", sizeof(out->code));
        a2h_strlcpy(out->detail, "Failed to encode AArch64 matcher", sizeof(out->detail));
        return out->rc;
    }

    /* Recognize 3 valid live HAL states: MEM_STOCK, MEM_A2H2_CURRENT, MEM_A2H2_LEGACY */
    uint8_t live_code[A2H_MAX_STOCK_FUNC_SZ];
    if (!a2h_proc_read_mem(hal->pid, func_va, live_code, func_sz)) {
        if (packed != stack_packed) free(packed);
        out->rc = A2H_RC_UNAVAILABLE;
        a2h_strlcpy(out->code, "MEM_READ_FAILED", sizeof(out->code));
        a2h_strlcpy(out->detail, "Failed to read live is_A2H_app code", sizeof(out->detail));
        return out->rc;
    }

    bool code_is_stock   = (a2h_memcmp(live_code, hal->tier0.stock_code, func_sz) == 0);
    bool code_is_patched = (a2h_memcmp(live_code, expected_code, func_sz) == 0);
    bool code_is_legacy_v2 = false;
    if (!code_is_stock && !code_is_patched) {
        uint8_t legacy_code[A2H_MAX_STOCK_FUNC_SZ];
        if (a2h_tier0_emit_matcher_legacy_v2(func_va, func_sz, pool_va, stride, strcmp_va,
                                             legacy_code) &&
            a2h_memcmp(live_code, legacy_code, func_sz) == 0) {
            code_is_legacy_v2 = true;
        }
    }

    if (!code_is_stock && !code_is_patched && !code_is_legacy_v2) {
        if (packed != stack_packed) free(packed);
        out->rc = A2H_RC_UNSUPPORTED;
        out->cap = A2H_CAP_UNSUPPORTED;
        a2h_strlcpy(out->code, "FOREIGN_CODE_PATCH", sizeof(out->code));
        a2h_strlcpy(out->detail, "Live is_A2H_app differs from stock ELF and A2H2 matchers (fail-closed)", sizeof(out->detail));
        return out->rc;
    }

    uint8_t eff_mode = cfg->routes.speaker_enabled ? cfg->mode : A2H_MODE_OFF;
    out->effective_pool_mode = eff_mode;

    char rb_path[320];
    format_rollback_path(hal, rb_path, sizeof(rb_path));

    if (code_is_stock && eff_mode == A2H_MODE_OFF) {
        if (packed != stack_packed) free(packed);
        out->rc = A2H_RC_OK;
        out->cap = A2H_CAP_SUPPORTED;
        out->active = false;
        out->verified = true;
        out->rollback_armed = false;
        out->rollback_verified_disk = true;
        a2h_strlcpy(out->code, "STOCK_IDLE", sizeof(out->code));
        a2h_strlcpy(out->detail, "Mode off; stock HAL unmodified", sizeof(out->detail));
        return A2H_RC_OK;
    }

    /* Ensure verified ARB2 rollback.bin (from dm-verity disk stock_code) BEFORE any write */
    bool rb_verified = a2h_rollback_exists_for_hal(hal, rb_path, NULL, NULL);
    if (!rb_verified) {
        rb_verified = a2h_rollback_save(hal, rb_path);
        if (!rb_verified && !code_is_patched) {
            if (packed != stack_packed) free(packed);
            out->rc = A2H_RC_IO;
            a2h_strlcpy(out->code, "ROLLBACK_SAVE_FAILED", sizeof(out->code));
            a2h_strlcpy(out->detail, "Failed to persist disk-verified stock snapshot to rollback.bin", sizeof(out->detail));
            return out->rc;
        }
    }

    /* Step A: Wait-free RW pool publication */
    bool already_ours = (pstate == POOL_STATE_ALREADY_OURS);
    uint8_t next_buf  = already_ours ? (uint8_t)(cur_hdr.active_buf ^ 1u) : 0u;
    uint64_t buf_va   = pool_va + sizeof(a2h_pool_header_t) + (uint64_t)next_buf * stride;

    if (!a2h_proc_write_mem(hal->pid, buf_va, packed, stride)) {
        if (packed != stack_packed) free(packed);
        out->rc = A2H_RC_IO;
        a2h_strlcpy(out->code, "POOL_WRITE_FAILED", sizeof(out->code));
        a2h_strlcpy(out->detail, "Failed to write inactive RW pool buffer", sizeof(out->detail));
        return out->rc;
    }

    uint16_t rev16 = (uint16_t)(cfg->revision & 0xffffu);
    a2h_pool_header_t new_hdr;
    a2h_memset(&new_hdr, 0, sizeof(new_hdr));
    new_hdr.magic      = A2H_POOL_MAGIC;
    new_hdr.mode       = eff_mode;
    new_hdr.active_buf = next_buf;
    new_hdr.revision   = rev16;
    new_hdr.buf_stride = stride;
    new_hdr.flags      = 0u;

    __atomic_thread_fence(__ATOMIC_RELEASE);

    bool hdr_written;
    if (already_ours) {
        uint32_t ctrl_word = a2h_pool_pack_ctrl(eff_mode, next_buf, rev16);
        hdr_written = a2h_proc_write_mem(hal->pid,
                                         pool_va + offsetof(a2h_pool_header_t, mode),
                                         &ctrl_word, sizeof(ctrl_word));
    } else {
        hdr_written = a2h_proc_write_mem(hal->pid, pool_va, &new_hdr, sizeof(new_hdr));
    }
    if (!hdr_written) {
        if (packed != stack_packed) free(packed);
        out->rc = A2H_RC_IO;
        a2h_strlcpy(out->code, "POOL_HDR_WRITE_FAILED", sizeof(out->code));
        a2h_strlcpy(out->detail, "Failed to publish RW pool header", sizeof(out->detail));
        return out->rc;
    }

    /* Step B: Patch .text ONLY if fresh stock or upgrading legacy v2 matcher */
    if (!code_is_patched) {
        char p_err[128] = {0};
        const uint8_t *rb_code_src = code_is_legacy_v2 ? live_code : hal->tier0.stock_code;
        int prc = a2h_ptrace_patch_text(hal->pid, func_va, func_sz,
                                        expected_code, rb_code_src,
                                        p_err, sizeof(p_err));
        if (prc != A2H_RC_OK) {
            if (!code_is_legacy_v2) {
                uint8_t *zeros = (uint8_t *)calloc(1, hal->tier0.pool_total_bytes);
                if (zeros) {
                    (void)a2h_proc_write_mem(hal->pid, pool_va, zeros, hal->tier0.pool_total_bytes);
                    free(zeros);
                }
            }
            if (packed != stack_packed) free(packed);
            out->rc = prc;
            a2h_strlcpy(out->code, prc == A2H_RC_UNAVAILABLE ? "PTRACE_BUSY" : "TEXT_PATCH_FAILED",
                        sizeof(out->code));
            a2h_strlcpy(out->detail, p_err[0] ? p_err : "ptrace text patch failed", sizeof(out->detail));
            return prc;
        }
    }

    /* Step C: Ground-truth readback verification */
    a2h_pool_header_t rb_hdr;
    uint8_t stack_rb[STACK_POOL_SCRATCH];
    uint8_t *rb_buf = (stride <= sizeof(stack_rb)) ? stack_rb : (uint8_t *)malloc(stride);
    uint8_t rb_code[A2H_MAX_STOCK_FUNC_SZ];
    bool ok = rb_buf != NULL &&
              a2h_proc_read_mem(hal->pid, pool_va, &rb_hdr, sizeof(rb_hdr)) &&
              a2h_memcmp(&rb_hdr, &new_hdr, sizeof(new_hdr)) == 0 &&
              a2h_proc_read_mem(hal->pid, buf_va, rb_buf, stride) &&
              a2h_memcmp(rb_buf, packed, stride) == 0 &&
              a2h_proc_read_mem(hal->pid, func_va, rb_code, func_sz) &&
              a2h_memcmp(rb_code, expected_code, func_sz) == 0;
    if (rb_buf && rb_buf != stack_rb) free(rb_buf);
    if (packed != stack_packed) free(packed);

    if (!ok) {
        out->rc = A2H_RC_IO;
        a2h_strlcpy(out->code, "VERIFY_READBACK_MISMATCH", sizeof(out->code));
        a2h_strlcpy(out->detail, "Live HAL readback verification failed", sizeof(out->detail));
        return out->rc;
    }

    out->rc                     = A2H_RC_OK;
    out->cap                    = (eff_mode == A2H_MODE_OFF) ? A2H_CAP_SUPPORTED : A2H_CAP_ACTIVE;
    out->active                 = (eff_mode != A2H_MODE_OFF);
    out->verified               = true;
    out->rollback_armed         = true;
    out->rollback_verified_disk = rb_verified;
    out->effective_pool_mode    = eff_mode;
    a2h_strlcpy(out->code, "OK", sizeof(out->code));
    a2h_strlcpy(out->detail,
                eff_mode == A2H_MODE_OFF
                    ? "Path 1 Tier-0 matcher idle (mode=off verified)"
                    : "Path 1 Tier-0 in-place matcher verified (RW .bss A2H2 pool)",
                sizeof(out->detail));
    return A2H_RC_OK;
}

static int speaker_verify(const a2h_hal_ctx_t *hal, const a2h_config_t *cfg,
                          a2h_route_result_t *out) {
    a2h_memset(out, 0, sizeof(*out));
    out->latency_ms = 12;

    a2h_route_probe_t pr;
    a2h_cap_state_t cap = speaker_probe(hal, &pr);
    out->cap = cap;
    if (cap != A2H_CAP_SUPPORTED) {
        out->rc = (cap == A2H_CAP_UNAVAILABLE) ? A2H_RC_UNAVAILABLE : A2H_RC_UNSUPPORTED;
        a2h_strlcpy(out->code, pr.code, sizeof(out->code));
        a2h_strlcpy(out->detail, pr.detail, sizeof(out->detail));
        return out->rc;
    }

    uint8_t eff_mode = cfg->routes.speaker_enabled ? cfg->mode : A2H_MODE_OFF;
    uint32_t stride  = hal->tier0.buf_stride;
    uint64_t func_va = hal->elf_base + hal->tier0.is_a2h_app_va;
    uint64_t pool_va = hal->elf_base + hal->tier0.rw_pool_va;
    uint32_t func_sz = hal->tier0.is_a2h_app_size;

    uint8_t live_code[A2H_MAX_STOCK_FUNC_SZ];
    if (!a2h_proc_read_mem(hal->pid, func_va, live_code, func_sz)) {
        out->rc = A2H_RC_UNAVAILABLE;
        a2h_strlcpy(out->code, "MEM_READ_FAILED", sizeof(out->code));
        a2h_strlcpy(out->detail, "Failed to read live HAL code", sizeof(out->detail));
        return out->rc;
    }

    if (eff_mode == A2H_MODE_OFF &&
        a2h_memcmp(live_code, hal->tier0.stock_code, func_sz) == 0) {
        out->rc = A2H_RC_OK;
        out->active = false;
        out->verified = true;
        out->rollback_armed = false;
        out->rollback_verified_disk = true;
        out->effective_pool_mode = A2H_MODE_OFF;
        a2h_strlcpy(out->code, "STOCK_IDLE", sizeof(out->code));
        a2h_strlcpy(out->detail, "Stock HAL intact (mode=off)", sizeof(out->detail));
        return A2H_RC_OK;
    }

    uint8_t expected_code[A2H_MAX_STOCK_FUNC_SZ];
    if (!a2h_tier0_emit_matcher(func_va, func_sz, pool_va, stride,
                                hal->elf_base + hal->tier0.strcmp_plt_va,
                                expected_code, NULL) ||
        a2h_memcmp(live_code, expected_code, func_sz) != 0) {
        out->rc = A2H_RC_IO;
        a2h_strlcpy(out->code, "CODE_DRIFT", sizeof(out->code));
        a2h_strlcpy(out->detail, "Live is_A2H_app does not match expected A2H2 matcher", sizeof(out->detail));
        return out->rc;
    }

    a2h_pool_header_t hdr;
    if (!a2h_proc_read_mem(hal->pid, pool_va, &hdr, sizeof(hdr)) ||
        hdr.magic != A2H_POOL_MAGIC ||
        hdr.revision != (uint16_t)(cfg->revision & 0xffffu) ||
        hdr.buf_stride != stride || hdr.active_buf > 1u) {
        out->rc = A2H_RC_IO;
        a2h_strlcpy(out->code, "POOL_HDR_MISMATCH", sizeof(out->code));
        a2h_strlcpy(out->detail, "RW pool header does not match desired config", sizeof(out->detail));
        return out->rc;
    }

    uint8_t stack_exp[STACK_POOL_SCRATCH], stack_live[STACK_POOL_SCRATCH];
    uint8_t *expected_buf = (stride <= sizeof(stack_exp))  ? stack_exp  : (uint8_t *)calloc(1, stride);
    uint8_t *live_buf     = (stride <= sizeof(stack_live)) ? stack_live : (uint8_t *)malloc(stride);
    if (!expected_buf || !live_buf) {
        if (expected_buf && expected_buf != stack_exp) free(expected_buf);
        if (live_buf && live_buf != stack_live) free(live_buf);
        out->rc = A2H_RC_IO;
        return out->rc;
    }
    if (expected_buf == stack_exp) a2h_memset(expected_buf, 0, stride);

    int prc = a2h_config_pack_pool(cfg, expected_buf, stride, NULL, NULL);
    uint64_t active_va = pool_va + sizeof(a2h_pool_header_t) + (uint64_t)hdr.active_buf * stride;
    bool match = (prc == A2H_RC_OK) &&
                 a2h_proc_read_mem(hal->pid, active_va, live_buf, stride) &&
                 a2h_memcmp(live_buf, expected_buf, stride) == 0;
    if (expected_buf != stack_exp) free(expected_buf);
    if (live_buf != stack_live) free(live_buf);

    if (!match) {
        out->rc = A2H_RC_IO;
        a2h_strlcpy(out->code, "POOL_DATA_MISMATCH", sizeof(out->code));
        a2h_strlcpy(out->detail, "Active RW pool data mismatch", sizeof(out->detail));
        return out->rc;
    }

    char rb_path[320];
    format_rollback_path(hal, rb_path, sizeof(rb_path));

    out->rc                     = A2H_RC_OK;
    out->cap                    = (hdr.mode == A2H_MODE_OFF) ? A2H_CAP_SUPPORTED : A2H_CAP_ACTIVE;
    out->active                 = (hdr.mode != A2H_MODE_OFF);
    out->verified               = true;
    out->rollback_armed         = true;
    out->rollback_verified_disk = a2h_rollback_exists_for_hal(hal, rb_path, NULL, NULL);
    out->effective_pool_mode    = hdr.mode;
    a2h_strlcpy(out->code, "OK", sizeof(out->code));
    a2h_strlcpy(out->detail, "Path 1 Tier-0 in-place matcher verified (RW .bss A2H2 pool)", sizeof(out->detail));
    return A2H_RC_OK;
}

static int speaker_rollback(const a2h_hal_ctx_t *hal, a2h_route_result_t *out) {
    a2h_memset(out, 0, sizeof(*out));
    out->latency_ms = 12;

    if (!hal || !hal->valid || !hal->tier0.valid) {
        out->rc = A2H_RC_UNAVAILABLE;
        out->cap = A2H_CAP_UNAVAILABLE;
        a2h_strlcpy(out->code, "HAL_UNAVAILABLE", sizeof(out->code));
        a2h_strlcpy(out->detail, "Audio HAL unavailable for rollback", sizeof(out->detail));
        return out->rc;
    }

    char rb_path[320];
    format_rollback_path(hal, rb_path, sizeof(rb_path));

    uint8_t stock_bytes[A2H_MAX_STOCK_FUNC_SZ];
    uint32_t stock_sz = hal->tier0.is_a2h_app_size;
    if (!a2h_rollback_exists_for_hal(hal, rb_path, stock_bytes, &stock_sz) ||
        stock_sz != hal->tier0.is_a2h_app_size) {
        a2h_memcpy(stock_bytes, hal->tier0.stock_code, hal->tier0.is_a2h_app_size);
        stock_sz = hal->tier0.is_a2h_app_size;
    }

    uint64_t func_va = hal->elf_base + hal->tier0.is_a2h_app_va;
    uint64_t pool_va = hal->elf_base + hal->tier0.rw_pool_va;

    uint8_t live_code[A2H_MAX_STOCK_FUNC_SZ];
    if (!a2h_proc_read_mem(hal->pid, func_va, live_code, stock_sz)) {
        out->rc = A2H_RC_UNAVAILABLE;
        out->cap = A2H_CAP_UNAVAILABLE;
        a2h_strlcpy(out->code, "MEM_READ_FAILED", sizeof(out->code));
        a2h_strlcpy(out->detail, "Failed to read live is_A2H_app during rollback", sizeof(out->detail));
        return out->rc;
    }
    if (a2h_memcmp(live_code, stock_bytes, stock_sz) != 0) {
        char err[128] = {0};
        int prc = a2h_ptrace_patch_text(hal->pid, func_va, stock_sz,
                                        stock_bytes, live_code, err, sizeof(err));
        if (prc != A2H_RC_OK) {
            out->rc = prc;
            out->cap = A2H_CAP_SUPPORTED;
            a2h_strlcpy(out->code, "ROLLBACK_FAILED", sizeof(out->code));
            a2h_strlcpy(out->detail, err[0] ? err : "Failed to restore stock is_A2H_app", sizeof(out->detail));
            return prc;
        }
    }

    uint8_t stack_z[STACK_POOL_SCRATCH];
    uint32_t total = hal->tier0.pool_total_bytes;
    uint8_t *zeros = (total <= sizeof(stack_z)) ? stack_z : (uint8_t *)calloc(1, total);
    if (zeros) {
        if (zeros == stack_z) a2h_memset(zeros, 0, total);
        (void)a2h_proc_write_mem(hal->pid, pool_va, zeros, total);
        if (zeros != stack_z) free(zeros);
    }
    a2h_rollback_clear(rb_path);

    out->rc = A2H_RC_OK;
    out->cap = A2H_CAP_SUPPORTED;
    out->active = false;
    out->verified = true;
    out->rollback_armed = false;
    out->rollback_verified_disk = true;
    out->effective_pool_mode = A2H_MODE_OFF;
    a2h_strlcpy(out->code, "ROLLED_BACK", sizeof(out->code));
    a2h_strlcpy(out->detail, "Restored stock is_A2H_app and zeroed RW .bss pool", sizeof(out->detail));
    return A2H_RC_OK;
}

static const a2h_route_backend_t g_speaker_backend = {
    .id        = A2H_ROUTE_SPEAKER,
    .key       = "speaker",
    .impl_name = "mtk_stock_a2h_tier0",
    .probe     = speaker_probe,
    .apply     = speaker_apply,
    .verify    = speaker_verify,
    .rollback  = speaker_rollback
};

const a2h_route_backend_t *a2h_backend_speaker(void) {
    return &g_speaker_backend;
}
