#include "a2h/hal_ctx.h"
#include "a2h/util.h"

/* Helper: decode ADRP+ADD string reference at index i (looking back up to 4 insns for ADRP) */
static bool decode_str_ref_at(const a2h_elf_view_t *elf, const uint8_t *code,
                              uint64_t fn_va, size_t idx, char *out, size_t cap) {
    uint32_t w = a2h_rd32_le(code + idx * 4u);
    if ((w & 0xff800000u) != 0x91000000u) return false; /* ADD Xd, Xn, #imm12 */
    uint32_t rn    = (w >> 5) & 31u;
    uint32_t imm12 = (w >> 10) & 0xfffu;
    uint32_t sh    = (w >> 22) & 1u;
    if (rn == 31u) return false;

    size_t back_limit = (idx < 6u) ? idx : 6u;
    for (size_t d = 1u; d <= back_limit; d++) {
        size_t j = idx - d;
        uint32_t pw = a2h_rd32_le(code + j * 4u);
        if ((pw & 0x9f000000u) == 0x90000000u && (pw & 31u) == rn) {
            uint64_t pc = fn_va + (uint64_t)j * 4u;
            uint64_t imm21 = (((uint64_t)(pw >> 5) & 0x7ffffULL) << 2) | ((pw >> 29) & 3u);
            int64_t pdelta = a2h_sext(imm21, 21u) * 4096LL;
            uint64_t va = (uint64_t)((int64_t)(pc & ~0xfffULL) + pdelta)
                        + (sh ? ((uint64_t)imm12 << 12) : (uint64_t)imm12);
            return a2h_elf_read_cstr(elf, va, out, cap);
        }
    }
    return false;
}

bool a2h_tier1_analyze(const a2h_elf_view_t *elf, a2h_tier1_offsets_t *out) {
    if (!elf || !out) return false;
    a2h_memset(out, 0, sizeof(*out));

    uint64_t upd_va = 0, upd_sz = 0;
    uint64_t set_va = 0, set_sz = 0;
    uint64_t allow_va = 0, allow_sz = 0;

    if (!a2h_elf_find_sym(elf, "_ZN7android22AudioALSAStreamManager13updateA2HModeEv",
                          &upd_va, &upd_sz) ||
        !a2h_elf_find_sym(elf, "_ZN7android22AudioALSAStreamManager10setA2HModeEb",
                          &set_va, &set_sz)) {
        return false;
    }

    if (upd_sz < 0x100u || upd_sz > 0x2000u || set_sz < 0x100u || set_sz > 0x2000u) {
        return false;
    }

    size_t upd_off = 0, set_off = 0;
    if (!a2h_elf_va_to_off(elf, upd_va, (size_t)upd_sz, &upd_off) ||
        !a2h_elf_va_to_off(elf, set_va, (size_t)set_sz, &set_off)) {
        return false;
    }

    out->update_a2h_va   = upd_va;
    out->update_a2h_size = (uint32_t)upd_sz;
    out->set_a2h_va      = set_va;
    out->set_a2h_size    = (uint32_t)set_sz;
    if (a2h_elf_find_sym(elf, "_ZN7android22AudioALSAStreamManager12isA2HAllowedEv",
                         &allow_va, &allow_sz)) {
        out->is_allowed_va   = allow_va;
        out->is_allowed_size = (uint32_t)allow_sz;
    }
    /* Optional singleton pointer symbol (read-only live telemetry if present) */
    uint64_t mgr_va = 0, mgr_sz = 0;
    if (a2h_elf_find_sym(elf, "_ZN7android22AudioALSAStreamManager21mAudioALSAStreamManagerE",
                         &mgr_va, &mgr_sz) && mgr_sz >= 8u) {
        out->mgr_singleton_va = mgr_va;
    }

    const uint8_t *uc = elf->data + upd_off;
    size_t un = (size_t)(upd_sz / 4u);

    bool has_support = false, has_ui = false, has_mode = false;
    bool has_vib = false, has_vib_pcm = false, has_head = false, has_size = false;
    bool has_level = false;
    uint32_t off_support = 0, off_ui = 0, off_mode = 0;
    uint32_t off_vib = 0, off_vib_pcm = 0, off_head = 0, off_size = 0, off_level = 0;

    /* Detect callee-saved register holding `this` (default x19) */
    uint32_t base_reg = 19u;
    size_t prolog_end = (un < 14u) ? un : 14u;
    for (size_t i = 0; i + 1u < prolog_end; i++) {
        uint32_t w = a2h_rd32_le(uc + i * 4u);
        uint32_t n = a2h_rd32_le(uc + (i + 1u) * 4u);
        /* 1. mA2HSupport: first ldrb wN, [x0, #imm12] followed by cbz wN */
        if (!has_support && (w & 0xffc003e0u) == 0x39400000u) {
            uint32_t rt = w & 31u;
            if ((n & 0xff00001fu) == (0x34000000u | rt)) {
                off_support = (w >> 10) & 0xfffu;
                has_support = true;
            }
        }
        /* mov xB, x0 (orr xB, xzr, x0 = 0xaa0003e0 | rd) */
        if ((w & 0xffffffe0u) == 0xaa0003e0u) {
            uint32_t rd = w & 31u;
            if (rd >= 19u && rd <= 28u) base_reg = rd;
        }
    }

    for (size_t i = 0; i < un; i++) {
        uint32_t w = a2h_rd32_le(uc + i * 4u);

        /* 2. mA2HPlayingAppMap.__p2_ (size) & __p1_ (head):
         *    ldr xR, [xB, #imm12*8] ; cmp xR, #1 ; b.ne ; ldr xR2, [xB, #imm12*8] */
        if (!has_size && i + 3u < un &&
            (w & 0xffc003e0u) == (0xf9400000u | (base_reg << 5))) {
            uint32_t rt = w & 31u;
            uint32_t w1 = a2h_rd32_le(uc + (i + 1u) * 4u);
            uint32_t w2 = a2h_rd32_le(uc + (i + 2u) * 4u);
            uint32_t w3 = a2h_rd32_le(uc + (i + 3u) * 4u);
            if (w1 == (0xf100041fu | (rt << 5)) && (w2 & 0xff00001fu) == 0x54000001u) {
                off_size = ((w >> 10) & 0xfffu) * 8u;
                has_size = true;
                if ((w3 & 0xffc003e0u) == (0xf9400000u | (base_reg << 5))) {
                    off_head = ((w3 >> 10) & 0xfffu) * 8u;
                    has_head = true;
                }
            }
        }

        /* 3. mA2HUIEnable: ldrb wR, [xB, #imm12] ; cmp wR, #0 ; cset wR2, eq */
        if (!has_ui && i + 2u < un &&
            (w & 0xffc003e0u) == (0x39400000u | (base_reg << 5))) {
            uint32_t rt = w & 31u;
            uint32_t w1 = a2h_rd32_le(uc + (i + 1u) * 4u);
            uint32_t w2 = a2h_rd32_le(uc + (i + 2u) * 4u);
            if (w1 == (0x7100001fu | (rt << 5)) && (w2 & 0xffffffe0u) == 0x1a9f17e0u) {
                off_ui = (w >> 10) & 0xfffu;
                has_ui = true;
            }
        }

        /* 4a. mVibratorStreamStatus via "PCM" strcmp branch -> strb wR, [xB, #imm12] */
        if (!has_vib_pcm && i + 4u < un) {
            char sbuf[32];
            if (decode_str_ref_at(elf, uc, upd_va, i, sbuf, sizeof(sbuf)) &&
                a2h_strcmp(sbuf, "PCM") == 0) {
                for (size_t k = i + 1u; k <= i + 4u && k < un; k++) {
                    uint32_t wk = a2h_rd32_le(uc + k * 4u);
                    if ((wk & 0xff00001fu) == 0x34000000u) { /* cbz w0, pcm_target */
                        int64_t delta = a2h_sext((wk >> 5) & 0x7ffffu, 19u);
                        int64_t tidx = (int64_t)k + delta;
                        if (tidx >= 0 && (size_t)tidx + 3u < un) {
                            for (size_t m = (size_t)tidx; m < (size_t)tidx + 4u && m < un; m++) {
                                uint32_t wm = a2h_rd32_le(uc + m * 4u);
                                if ((wm & 0xffc003e0u) == (0x39000000u | (base_reg << 5))) {
                                    off_vib_pcm = (wm >> 10) & 0xfffu;
                                    has_vib_pcm = true;
                                    break;
                                }
                            }
                        }
                        break;
                    }
                }
            }
        }

        /* 4b. mVibratorStreamStatus via ldrb wR, [xB, #imm12]; cbnz wR right before mov w1, #1 */
        if (!has_vib && i + 4u < un &&
            (w & 0xffc003e0u) == (0x39400000u | (base_reg << 5))) {
            uint32_t rt = w & 31u;
            uint32_t w1 = a2h_rd32_le(uc + (i + 1u) * 4u);
            if ((w1 & 0xff00001fu) == (0x35000000u | rt)) {
                /* Check for mov w1, #1 (0x52800021) within next 3 insns */
                for (size_t m = i + 2u; m <= i + 4u && m < un; m++) {
                    if (a2h_rd32_le(uc + m * 4u) == 0x52800021u) {
                        off_vib = (w >> 10) & 0xfffu;
                        has_vib = true;
                        break;
                    }
                }
            }
        }

        /* 5. mA2HMode: strb wzr, [xB, #imm12] on early-exit path */
        if (!has_mode && (w & 0xffc003ffu) == (0x3900001fu | (base_reg << 5))) {
            off_mode = (w >> 10) & 0xfffu;
            has_mode = true;
        }
    }

    if (has_vib && has_vib_pcm && off_vib != off_vib_pcm) {
        return false;
    }
    if (!has_vib && has_vib_pcm) {
        off_vib = off_vib_pcm;
        has_vib = true;
    }

    /* 6. mA2HLevel from setA2HMode(): ldr wR, [xB, #imm12*4] after "A2H Level" ref */
    const uint8_t *sc = elf->data + set_off;
    size_t sn = (size_t)(set_sz / 4u);
    uint32_t set_base_reg = 19u;
    for (size_t i = 0; i < 12u && i < sn; i++) {
        uint32_t w = a2h_rd32_le(sc + i * 4u);
        if ((w & 0xffffffe0u) == 0xaa0003e0u) {
            uint32_t rd = w & 31u;
            if (rd >= 19u && rd <= 28u) set_base_reg = rd;
        }
    }
    for (size_t i = 0; i < sn; i++) {
        char sbuf[32];
        if (decode_str_ref_at(elf, sc, set_va, i, sbuf, sizeof(sbuf)) &&
            a2h_strcmp(sbuf, "A2H Level") == 0) {
            for (size_t k = i + 1u; k <= i + 10u && k < sn; k++) {
                uint32_t wk = a2h_rd32_le(sc + k * 4u);
                /* ldr wR, [xB, #imm12*4] */
                if ((wk & 0xffc003e0u) == (0xb9400000u | (set_base_reg << 5))) {
                    off_level = ((wk >> 10) & 0xfffu) * 4u;
                    has_level = true;
                    break;
                }
            }
            if (has_level) break;
        }
    }

    if (!has_support || !has_ui || !has_mode || !has_vib || !has_head || !has_size || !has_level) {
        return false;
    }
    if (off_size < 0x18u) return false;
    uint32_t off_map = off_size - 0x18u;

    /* 7. Mandatory cross-check invariants (CONTRACT_V2 Section 3.3) */
    if (off_ui != off_support + 1u) return false;
    if (off_mode != off_support + 2u) return false;
    if (off_head != off_map + 0x10u) return false;
    if (off_size != off_map + 0x18u) return false;
    if (off_level < off_support + 3u || (off_level & 3u) != 0 || off_level >= off_vib) {
        return false;
    }

    out->valid           = true;
    out->a2h_support     = off_support;
    out->a2h_ui_enable   = off_ui;
    out->a2h_mode        = off_mode;
    out->a2h_level       = off_level;
    out->vibrator_status = off_vib;
    out->app_map         = off_map;
    out->app_map_head    = off_head;
    out->app_map_size    = off_size;
    return true;
}
