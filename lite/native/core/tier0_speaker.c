#include "a2h/hal_ctx.h"
#include "a2h/util.h"

#define ELF_PF_X 1u
#define ELF_PF_W 2u
#define ELF_PF_R 4u

/* Fallback: locate is_A2H_app from updateA2HMode() SSO unpack + BL if .dynsym missed */
static bool find_is_a2h_via_update(const a2h_elf_view_t *elf,
                                   uint64_t *out_va, uint64_t *out_size) {
    uint64_t upd_va = 0, upd_sz = 0;
    if (!a2h_elf_find_sym(elf, "_ZN7android22AudioALSAStreamManager13updateA2HModeEv",
                          &upd_va, &upd_sz)) {
        return false;
    }
    if (upd_sz < 64u || upd_sz > 4096u) return false;
    size_t foff = 0;
    if (!a2h_elf_va_to_off(elf, upd_va, (size_t)upd_sz, &foff)) return false;

    const uint8_t *code = elf->data + foff;
    size_t n_insns = (size_t)upd_sz / 4u;
    for (size_t i = 0; i + 3u < n_insns; i++) {
        uint32_t w0 = a2h_rd32_le(code + i * 4u);
        uint32_t w1 = a2h_rd32_le(code + (i + 1u) * 4u);
        uint32_t w2 = a2h_rd32_le(code + (i + 2u) * 4u);
        /* Match: tst wR, #1 ; csel x0, xA, xB, eq ; bl target */
        bool is_tst1 = ((w0 & 0xfffffc1fu) == 0x7200001fu);
        bool is_csel = ((w1 & 0xffe0fc1fu) == 0x9a800000u);
        bool is_bl   = ((w2 & 0xfc000000u) == 0x94000000u);
        if (!is_tst1 || !is_csel || !is_bl) continue;

        int64_t disp = a2h_sext(w2 & 0x03ffffffu, 26u) * 4;
        uint64_t target = (uint64_t)((int64_t)(upd_va + (i + 2u) * 4u) + disp);
        /* Check if target is a PLT stub (adrp x16; ldr x17,[x16,#off]; add x16; br x17) */
        size_t p_off = 0;
        if (a2h_elf_va_to_off(elf, target, 16u, &p_off) && elf->rela_plt_size > 0) {
            uint32_t p0 = a2h_rd32_le(elf->data + p_off);
            uint32_t p1 = a2h_rd32_le(elf->data + p_off + 4u);
            uint32_t p3 = a2h_rd32_le(elf->data + p_off + 12u);
            if ((p0 & 0x9f00001fu) == 0x90000010u &&
                (p1 & 0xffc003ffu) == 0xf9400211u &&
                p3 == 0xd61f0220u) {
                uint64_t imm21 = (((uint64_t)(p0 >> 5) & 0x7ffffULL) << 2) | ((p0 >> 29) & 3u);
                int64_t pg_delta = a2h_sext(imm21, 21u) * 4096LL;
                uint64_t got_va = (uint64_t)((int64_t)(target & ~0xfffULL) + pg_delta)
                                + (uint64_t)(((p1 >> 10) & 0xfffu) * 8u);
                for (uint64_t ro = 0; ro + elf->rela_plt_entsize <= elf->rela_plt_size;
                     ro += elf->rela_plt_entsize) {
                    const uint8_t *rel = elf->data + elf->rela_plt_off + ro;
                    uint64_t r_offset = a2h_rd64_le(rel);
                    uint64_t r_info   = a2h_rd64_le(rel + 8u);
                    if (r_offset == got_va) {
                        uint64_t sym_idx = r_info >> 32;
                        uint64_t sym_off = sym_idx * elf->dynsym_entsize;
                        if (sym_off + elf->dynsym_entsize <= elf->dynsym_size) {
                            const uint8_t *sym = elf->data + elf->dynsym_off + sym_off;
                            uint16_t shndx = a2h_rd16_le(sym + 6u);
                            uint64_t sval  = a2h_rd64_le(sym + 8u);
                            uint64_t ssz   = a2h_rd64_le(sym + 16u);
                            if (shndx != 0 && ssz >= 0x70u) {
                                *out_va   = sval;
                                *out_size = ssz;
                                return true;
                            }
                        }
                    }
                }
            }
        }
        /* Direct call target fallback */
        size_t d_off = 0;
        if (a2h_elf_va_to_off(elf, target, 0xa0u, &d_off)) {
            uint32_t first = a2h_rd32_le(elf->data + d_off);
            if ((first & 0xff00001fu) == 0xb4000000u) {
                for (uint32_t sz = 0x70u; sz <= 0x100u; sz += 4u) {
                    if (a2h_rd32_le(elf->data + d_off + sz - 4u) == 0xd65f03c0u) {
                        *out_va = target;
                        *out_size = sz;
                        return true;
                    }
                }
            }
        }
    }
    return false;
}

bool a2h_tier0_analyze(const a2h_elf_view_t *elf, size_t page_size, a2h_tier0_plan_t *out) {
    if (!elf || !out) return false;
    a2h_memset(out, 0, sizeof(*out));
    if (page_size == 0 || (page_size & (page_size - 1u)) != 0) page_size = 4096u;

    /* 1. Locate is_A2H_app in .dynsym (or fallback via updateA2HMode) */
    uint64_t fn_va = 0, fn_sz = 0;
    if (!a2h_elf_find_sym(elf, "is_A2H_app", &fn_va, &fn_sz)) {
        if (!find_is_a2h_via_update(elf, &fn_va, &fn_sz)) {
            a2h_strlcpy(out->fail_reason, "is_A2H_app symbol not found", sizeof(out->fail_reason));
            return false;
        }
    }

    if (fn_sz < 0x70u || fn_sz > A2H_MAX_STOCK_FUNC_SZ || (fn_sz & 3u) != 0 || (fn_va & 3u) != 0) {
        a2h_strlcpy(out->fail_reason, "is_A2H_app size or alignment invalid", sizeof(out->fail_reason));
        return false;
    }

    size_t fn_off = 0;
    if (!a2h_elf_va_to_off(elf, fn_va, (size_t)fn_sz, &fn_off)) {
        a2h_strlcpy(out->fail_reason, "is_A2H_app not file-backed", sizeof(out->fail_reason));
        return false;
    }

    const uint8_t *code = elf->data + fn_off;
    uint32_t n_insns = (uint32_t)(fn_sz / 4u);

    /* 2. Structural prologue/epilogue verification */
    uint32_t first_insn = a2h_rd32_le(code);
    uint32_t last_insn  = a2h_rd32_le(code + fn_sz - 4u);
    if ((first_insn & 0xff00001fu) != 0xb4000000u) {
        a2h_strlcpy(out->fail_reason, "is_A2H_app insn[0] is not cbz x0", sizeof(out->fail_reason));
        return false;
    }
    if (last_insn != 0xd65f03c0u) {
        a2h_strlcpy(out->fail_reason, "is_A2H_app last insn is not ret", sizeof(out->fail_reason));
        return false;
    }

    /* 3. Walk instructions: verify >=3 BLs to same strcmp@PLT & anchor .rodata strings */
    uint64_t reg_page[32];
    bool     reg_has_page[32];
    a2h_memset(reg_page, 0, sizeof(reg_page));
    a2h_memset(reg_has_page, 0, sizeof(reg_has_page));

    uint64_t strcmp_target = 0;
    uint32_t bl_count = 0;
    bool saw_netease = false;
    bool saw_miui    = false;
    uint32_t anchor_hits = 0;

    for (uint32_t i = 0; i < n_insns; i++) {
        uint64_t pc = fn_va + (uint64_t)i * 4u;
        uint32_t w  = a2h_rd32_le(code + (size_t)i * 4u);

        if ((w & 0x9f000000u) == 0x90000000u) {
            /* ADRP xD, imm (always 4KB page granularity per ARM64 ISA) */
            uint32_t rd = w & 31u;
            uint64_t imm21 = (((uint64_t)(w >> 5) & 0x7ffffULL) << 2) | ((w >> 29) & 3u);
            int64_t delta = a2h_sext(imm21, 21u) * 4096LL;
            if (rd < 31u) {
                reg_page[rd] = (uint64_t)((int64_t)(pc & ~0xfffULL) + delta);
                reg_has_page[rd] = true;
            }
        } else if ((w & 0xff800000u) == 0x91000000u) {
            /* ADD (immediate) 64-bit */
            uint32_t rd = w & 31u;
            uint32_t rn = (w >> 5) & 31u;
            uint32_t imm12 = (w >> 10) & 0xfffu;
            uint32_t sh = (w >> 22) & 1u;
            if (rn < 31u && reg_has_page[rn]) {
                uint64_t str_va = reg_page[rn] + (sh ? ((uint64_t)imm12 << 12) : (uint64_t)imm12);
                char sbuf[96];
                if (a2h_elf_read_cstr(elf, str_va, sbuf, sizeof(sbuf))) {
                    if (a2h_strcmp(sbuf, "com.netease.cloudmusic") == 0) {
                        if (!saw_netease) anchor_hits++;
                        saw_netease = true;
                    } else if (a2h_strcmp(sbuf, "com.miui.player") == 0) {
                        if (!saw_miui) anchor_hits++;
                        saw_miui = true;
                    } else if (a2h_strcmp(sbuf, "com.tencent.qqmusic") == 0 ||
                               a2h_strcmp(sbuf, "com.kugou.android") == 0 ||
                               a2h_strcmp(sbuf, "cn.kuwo.player") == 0 ||
                               a2h_strcmp(sbuf, "com.luna.music") == 0) {
                        anchor_hits++;
                    }
                }
            }
            if (rd < 31u) reg_has_page[rd] = false;
        } else if ((w & 0xfc000000u) == 0x94000000u) {
            /* BL target */
            int64_t disp = a2h_sext(w & 0x03ffffffu, 26u) * 4;
            uint64_t target = (uint64_t)((int64_t)pc + disp);
            if (!a2h_elf_is_va_exec(elf, target)) {
                a2h_strlcpy(out->fail_reason, "BL target outside executable PT_LOAD", sizeof(out->fail_reason));
                return false;
            }
            if (bl_count == 0) {
                strcmp_target = target;
            } else if (target != strcmp_target) {
                a2h_strlcpy(out->fail_reason, "is_A2H_app contains divergent BL targets", sizeof(out->fail_reason));
                return false;
            }
            bl_count++;
            for (int r = 0; r < 18; r++) reg_has_page[r] = false;
        }
    }

    if (bl_count < 3u) {
        a2h_strlcpy(out->fail_reason, "is_A2H_app has fewer than 3 strcmp BL calls", sizeof(out->fail_reason));
        return false;
    }
    if (!saw_netease || !saw_miui) {
        a2h_strlcpy(out->fail_reason, "is_A2H_app missing required anchor package strings", sizeof(out->fail_reason));
        return false;
    }

    /* 4. RW .bss tail cave calculation from final RW (non-X) PT_LOAD */
    const a2h_elf_seg_t *rw_seg = NULL;
    for (uint32_t i = 0; i < elf->load_count; i++) {
        const a2h_elf_seg_t *s = &elf->loads[i];
        if ((s->flags & (ELF_PF_R | ELF_PF_W)) == (ELF_PF_R | ELF_PF_W) &&
            !(s->flags & ELF_PF_X)) {
            rw_seg = s;
        }
    }
    if (!rw_seg) {
        a2h_strlcpy(out->fail_reason, "no RW non-exec PT_LOAD segment found", sizeof(out->fail_reason));
        return false;
    }

    uint64_t bss_end    = rw_seg->vaddr + rw_seg->memsz;
    uint64_t cave_start = a2h_align_up(bss_end, 16u);
    uint64_t page_end   = a2h_align_up(bss_end, (uint64_t)page_size);
    if (page_end <= cave_start || (page_end - cave_start) < A2H_MIN_CAVE_AVAIL) {
        a2h_strlcpy(out->fail_reason, "RW .bss tail cave < 512 bytes", sizeof(out->fail_reason));
        return false;
    }
    uint32_t cave_avail = (uint32_t)(page_end - cave_start);
    uint32_t pool_total = (cave_avail >= A2H_TARGET_POOL_TOTAL)
                        ? A2H_TARGET_POOL_TOTAL
                        : (cave_avail & ~15u);
    /* Align per-buffer stride down to 16B so buf[0] (+16) and buf[1] (+16+stride) are 16B-aligned:
     * for pool_total=1280 -> ((1280-16)/2)&~15 = 624 B per buffer (16 + 2*624 = 1264 B <= 1280 B) */
    uint32_t buf_stride = ((pool_total - (uint32_t)sizeof(a2h_pool_header_t)) / 2u) & ~15u;
    if (buf_stride < 128u) {
        a2h_strlcpy(out->fail_reason, "computed buf_stride too small", sizeof(out->fail_reason));
        return false;
    }

    /* 5. Verify ADRP (+-4 GiB) and BL (+-128 MiB) reachability */
    uint64_t adrp_pc_page = (fn_va + 0x14u) & ~0xfffULL;
    uint64_t pool_page    = cave_start & ~0xfffULL;
    int64_t  page_diff    = (int64_t)(pool_page - adrp_pc_page) >> 12;
    if (page_diff < -(1LL << 20) || page_diff >= (1LL << 20)) {
        a2h_strlcpy(out->fail_reason, "RW pool outside ADRP +-4GiB range", sizeof(out->fail_reason));
        return false;
    }
    int64_t bl_diff = (int64_t)strcmp_target - (int64_t)(fn_va + 0x54u);
    if (bl_diff < -(1LL << 27) || bl_diff >= (1LL << 27) || (bl_diff & 3) != 0) {
        a2h_strlcpy(out->fail_reason, "strcmp@PLT outside BL +-128MiB range", sizeof(out->fail_reason));
        return false;
    }

    out->valid                 = true;
    out->is_a2h_app_va         = fn_va;
    out->is_a2h_app_size       = (uint32_t)fn_sz;
    out->strcmp_plt_va         = strcmp_target;
    out->rw_seg_vaddr          = rw_seg->vaddr;
    out->rw_seg_memsz          = rw_seg->memsz;
    out->rw_pool_va            = cave_start;
    out->rw_tail_bytes         = cave_avail;
    out->pool_total_bytes      = (uint32_t)sizeof(a2h_pool_header_t) + buf_stride * 2u;
    out->buf_stride            = buf_stride;
    out->strcmp_call_count     = bl_count;
    out->matched_anchor_strings = anchor_hits;
    a2h_memcpy(out->stock_code, code, (size_t)fn_sz);
    out->fail_reason[0]        = '\0';
    return true;
}

/* ---- AArch64 In-Place Matcher Codegen (124 B when stride<=4095, 128 B otherwise) ---- */
static uint32_t enc_cbz64(uint32_t rt, int32_t insn_delta) {
    return 0xb4000000u | (((uint32_t)insn_delta & 0x7ffffu) << 5) | (rt & 31u);
}
static uint32_t enc_cbz32(uint32_t rt, int32_t insn_delta) {
    return 0x34000000u | (((uint32_t)insn_delta & 0x7ffffu) << 5) | (rt & 31u);
}
static uint32_t enc_cbnz32(uint32_t rt, int32_t insn_delta) {
    return 0x35000000u | (((uint32_t)insn_delta & 0x7ffffu) << 5) | (rt & 31u);
}
static uint32_t enc_tbz32(uint32_t rt, uint32_t bit, int32_t insn_delta) {
    return 0x36000000u | ((bit & 31u) << 19) | (((uint32_t)insn_delta & 0x3fffu) << 5) | (rt & 31u);
}
static uint32_t enc_b_cond(uint32_t cond, int32_t insn_delta) {
    return 0x54000000u | (((uint32_t)insn_delta & 0x7ffffu) << 5) | (cond & 15u);
}
static uint32_t enc_b(int32_t insn_delta) {
    return 0x14000000u | ((uint32_t)insn_delta & 0x03ffffffu);
}
static uint32_t enc_bl(int32_t insn_delta) {
    return 0x94000000u | ((uint32_t)insn_delta & 0x03ffffffu);
}
static uint32_t enc_adrp(uint32_t rd, uint64_t pc_va, uint64_t target_va, bool *ok) {
    /* ARM64 ISA: ADRP always uses 4KB (0x1000) page granularity */
    int64_t pdelta = ((int64_t)(target_va & ~0xfffULL) - (int64_t)(pc_va & ~0xfffULL)) >> 12;
    if (pdelta < -(1LL << 20) || pdelta >= (1LL << 20)) {
        *ok = false;
        return 0;
    }
    uint32_t immlo = (uint32_t)(pdelta & 3LL);
    uint32_t immhi = (uint32_t)((pdelta >> 2) & 0x7ffffLL);
    return 0x90000000u | (immlo << 29) | (immhi << 5) | (rd & 31u);
}
static uint32_t enc_add64_imm(uint32_t rd, uint32_t rn, uint32_t imm12) {
    return 0x91000000u | ((imm12 & 0xfffu) << 10) | ((rn & 31u) << 5) | (rd & 31u);
}

static bool emit_matcher_impl(uint64_t func_va, uint32_t func_size,
                              uint64_t pool_va, uint32_t buf_stride,
                              uint64_t strcmp_plt_va, bool atomic_ctrl_word,
                              uint8_t *out_code, uint32_t *out_core_bytes) {
    if (!out_code || (func_va & 3u) != 0 || (strcmp_plt_va & 3u) != 0 || (func_size & 3u) != 0) {
        return false;
    }
    bool dynamic_stride = (buf_stride > 4095u);
    uint32_t core_insns = dynamic_stride ? 32u : 31u;
    uint32_t core_bytes = core_insns * 4u;
    if (func_size < core_bytes || func_size > A2H_MAX_STOCK_FUNC_SZ) {
        return false;
    }

    /* Compute exact instruction indices for labels (identical layout size: 124B / 128B) */
    int32_t i_adrp      = 5;
    int32_t i_loop      = dynamic_stride ? 17 : 16;
    int32_t i_bl        = i_loop + 4;
    int32_t i_skip      = i_loop + 6;
    int32_t i_ret1_pop  = i_loop + 9;
    int32_t i_ret0_pop  = i_loop + 11;
    int32_t i_pop       = i_loop + 12;
    int32_t i_ret0      = i_loop + 14;

    bool ok = true;
    uint32_t insns[32];
    int32_t k = 0;

    /* +0x00 */ insns[k] = enc_cbz64(0, i_ret0 - k); k++;                    /* cbz x0, .Lret0 */
    /* +0x04 */ insns[k++] = 0xa9be7bfdu;                                     /* stp x29, x30, [sp, #-0x20]! */
    /* +0x08 */ insns[k++] = 0xa90153f3u;                                     /* stp x19, x20, [sp, #0x10] */
    /* +0x0c */ insns[k++] = 0x910003fdu;                                     /* mov x29, sp */
    /* +0x10 */ insns[k++] = 0xaa0003f3u;                                     /* mov x19, x0 */
    /* +0x14 */ insns[k++] = enc_adrp(20, func_va + (uint64_t)i_adrp * 4u, pool_va, &ok);
    /* +0x18 */ insns[k++] = enc_add64_imm(20, 20, (uint32_t)(pool_va & 0xfffu));
    if (atomic_ctrl_word) {
        /* Single aligned 32-bit atomic load of (mode | active_buf<<8 | rev<<16) + acquire barrier */
        /* +0x1c */ insns[k++] = 0xb9400689u;                                 /* ldr w9, [x20, #4] */
        /* +0x20 */ insns[k++] = 0xd50339bfu;                                 /* dmb ishld */
        /* +0x24 */ insns[k++] = 0x53001d28u;                                 /* uxtb w8, w9 */
        /* +0x28 */ insns[k] = enc_cbz32(8, i_ret0_pop - k); k++;             /* cbz w8, .Lret0_pop */
        /* +0x2c */ insns[k++] = 0x7100051fu;                                 /* cmp w8, #1 */
        /* +0x30 */ insns[k] = enc_b_cond(0, i_ret1_pop - k); k++;            /* b.eq .Lret1_pop */
        if (dynamic_stride) {
                    insns[k++] = 0xb9400a8au;                                 /* ldr w10, [x20, #8] */
        }
        /* +0x34 */ insns[k++] = 0x91004294u;                                 /* add x20, x20, #16 */
        /* +0x38 */ insns[k] = enc_tbz32(9, 8u, i_loop - k); k++;             /* tbz w9, #8, .Lloop */
    } else {
        /* Legacy v2.0.0 matcher layout (kept solely for byte-exact live-upgrade recognition) */
        /* +0x1c */ insns[k++] = 0x39401288u;                                 /* ldrb w8, [x20, #4] */
        /* +0x20 */ insns[k] = enc_cbz32(8, i_ret0_pop - k); k++;             /* cbz w8, .Lret0_pop */
        /* +0x24 */ insns[k++] = 0x7100051fu;                                 /* cmp w8, #1 */
        /* +0x28 */ insns[k] = enc_b_cond(0, i_ret1_pop - k); k++;            /* b.eq .Lret1_pop */
        /* +0x2c */ insns[k++] = 0x39401689u;                                 /* ldrb w9, [x20, #5] */
        /* +0x30 */ insns[k++] = 0xd50339bfu;                                 /* dmb ishld */
        if (dynamic_stride) {
                    insns[k++] = 0xb9400a8au;                                 /* ldr w10, [x20, #8] */
        }
        /* +0x34 */ insns[k++] = 0x91004294u;                                 /* add x20, x20, #16 */
        /* +0x38 */ insns[k] = enc_cbz32(9, i_loop - k); k++;                 /* cbz w9, .Lloop */
    }
    if (dynamic_stride) {
                insns[k++] = 0x8b0a0294u;                                     /* add x20, x20, x10 */
    } else {
                insns[k++] = enc_add64_imm(20, 20, buf_stride);               /* add x20, x20, #buf_stride */
    }
    /* .Lloop: */
    /* +0x40 */ insns[k++] = 0x39400288u;                                     /* ldrb w8, [x20] */
    /* +0x44 */ insns[k] = enc_cbz32(8, i_ret0_pop - k); k++;                 /* cbz w8, .Lret0_pop */
    /* +0x48 */ insns[k++] = 0xaa1303e0u;                                     /* mov x0, x19 */
    /* +0x4c */ insns[k++] = 0xaa1403e1u;                                     /* mov x1, x20 */
    /* +0x50 */ {
        int64_t bl_bytes = (int64_t)strcmp_plt_va - (int64_t)(func_va + (uint64_t)i_bl * 4u);
        if (bl_bytes < -(1LL << 27) || bl_bytes >= (1LL << 27) || (bl_bytes & 3) != 0) ok = false;
        insns[k++] = enc_bl((int32_t)(bl_bytes >> 2));                        /* bl strcmp@PLT */
    }
    /* +0x54 */ insns[k] = enc_cbz32(0, i_ret1_pop - k); k++;                 /* cbz w0, .Lret1_pop */
    /* .Lskip: */
    /* +0x58 */ insns[k++] = 0x38401688u;                                     /* ldrb w8, [x20], #1 */
    /* +0x5c */ insns[k] = enc_cbnz32(8, i_skip - k); k++;                    /* cbnz w8, .Lskip */
    /* +0x60 */ insns[k] = enc_b(i_loop - k); k++;                            /* b .Lloop */
    /* .Lret1_pop: */
    /* +0x64 */ insns[k++] = 0x52800020u;                                     /* mov w0, #1 */
    /* +0x68 */ insns[k] = enc_b(i_pop - k); k++;                             /* b .Lpop */
    /* .Lret0_pop: */
    /* +0x6c */ insns[k++] = 0x52800000u;                                     /* mov w0, #0 */
    /* .Lpop: */
    /* +0x70 */ insns[k++] = 0xa94153f3u;                                     /* ldp x19, x20, [sp, #0x10] */
    /* +0x74 */ insns[k++] = 0xa8c27bfdu;                                     /* ldp x29, x30, [sp], #0x20 */
    /* .Lret0: */
    /* +0x78 */ insns[k++] = 0xd65f03c0u;                                     /* ret */

    if (!ok || (uint32_t)k != core_insns) return false;

    for (uint32_t i = 0; i < core_insns; i++) {
        a2h_wr32_le(out_code + i * 4u, insns[i]);
    }
    /* Pad remainder of is_A2H_app cleanly with NOP (0xd503201f) */
    for (uint32_t off = core_bytes; off < func_size; off += 4u) {
        a2h_wr32_le(out_code + off, 0xd503201fu);
    }
    if (out_core_bytes) *out_core_bytes = core_bytes;
    return true;
}

bool a2h_tier0_emit_matcher(uint64_t func_va, uint32_t func_size,
                            uint64_t pool_va, uint32_t buf_stride,
                            uint64_t strcmp_plt_va,
                            uint8_t *out_code, uint32_t *out_core_bytes) {
    return emit_matcher_impl(func_va, func_size, pool_va, buf_stride,
                             strcmp_plt_va, true, out_code, out_core_bytes);
}

bool a2h_tier0_emit_matcher_legacy_v2(uint64_t func_va, uint32_t func_size,
                                      uint64_t pool_va, uint32_t buf_stride,
                                      uint64_t strcmp_plt_va,
                                      uint8_t *out_code) {
    return emit_matcher_impl(func_va, func_size, pool_va, buf_stride,
                             strcmp_plt_va, false, out_code, NULL);
}
