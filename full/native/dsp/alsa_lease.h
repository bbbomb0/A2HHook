/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_ALSA_LEASE_H
#define A2H_ALSA_LEASE_H

#include "dsp_core.h"

#ifndef A2H_FREESTANDING
#include <sound/asound.h>
#include <sys/types.h>

#ifdef __cplusplus
extern "C" {
#endif

#define A2H_MAX_COMPETING_SWITCHES 32u

typedef struct {
    int  ctl_fd;
    int  lock_fd;
    int  hb_write_fd;       /* parent -> guardian heartbeat ('H' / 'F') */
    int  vibe_fd;           /* POLLPRI fd for vibe_state sysfs */
    pid_t guardian_pid;
    uint64_t guardian_start;

    bool lease_held;
    bool source_active;
    a2h_sink_kind_t active_mode; /* TDM_A2H_SLOT23 or TDM_PCM_SLOT2 */

    char runtime_dir[256];
    char lock_path[320];
    char pcm_path[64];
    int  pcm_card;
    int  pcm_device;

    /* Resolved dynamic ALSA element IDs & enum indices */
    struct snd_ctl_elem_id id_haptics_source;
    unsigned enum_source_off;
    unsigned enum_source_pcm;
    unsigned enum_source_a2h;

    struct snd_ctl_elem_id id_asp_a2h_slot;
    unsigned enum_a2h_slot_0;
    unsigned enum_a2h_slot_2;

    struct snd_ctl_elem_id id_asp_pcm_slot;
    unsigned enum_pcm_slot_2;

    struct snd_ctl_elem_id id_carriers[2]; /* I2SOUT4_CH3 DL3_CH1, I2SOUT4_CH4 DL3_CH2 */
    bool carrier_locked[2];

    struct snd_ctl_elem_id id_competing[A2H_MAX_COMPETING_SWITCHES];
    long competing_baseline[A2H_MAX_COMPETING_SWITCHES];
    uint32_t competing_count;
    bool competing_locked;

    struct snd_ctl_elem_id id_cs35l43[A2H_CS35L43_CHECK_COUNT];
    bool cs35l43_known;
    a2h_cs35l43_verdict_t last_iso;

    bool source_locked;
    bool a2h_slot_locked;
    bool pcm_slot_locked;

    uint64_t last_hb_ms;
    uint32_t event_resnapshots;
    double   lra_f0_hz;
    bool     dsp_bypass;

    /* G1: track whether fallback_asp_pcm actually activated Haptics Source=PCM */
    bool     pcm_fallback_ever_activated;

    /* G2: dynamic Afe_ISR_Handle IRQ steering + original smp_affinity_list restore */
    int      afe_irq_num;
    bool     afe_irq_steered;
    char     afe_irq_orig_affinity[32];

    a2h_dsp_lease_record_t record;
} a2h_alsa_lease_t;

/* Utility helpers */
uint64_t a2h_mono_ns(void);
uint64_t a2h_mono_ms(void);
bool a2h_read_boot_id(char out[37]);
bool a2h_read_proc_starttime(pid_t pid, uint64_t *out_start);
bool a2h_proc_is_alive_with_start(pid_t pid, uint64_t expected_start);

/* G2: Best-effort MT6991 zero-XRUN RT tuning (SCHED_FIFO:3, CPU 4-6, uclamp=256, mlockall) */
void a2h_apply_rt_tuning(void);
/* G1: Notify HAL VibratorHalSocketServer STOP after fallback_asp_pcm release */
bool a2h_pcm_handoff_notify_stop(void);

/* Dynamic hardware discovery */
bool a2h_discover_dl3_pcm(char *out_path, size_t cap, int *out_card, int *out_dev);
double a2h_read_lra_f0_hz(void);
int a2h_open_vibe_state_fd(void);
int a2h_read_vibe_state(int fd);

/* Pure read-only probe (zero ALSA mutations!) */
a2h_probe_status_t a2h_alsa_probe_readonly(const char *runtime_dir,
                                           a2h_sink_kind_t target_kind,
                                           a2h_sink_probe_info_t *out_probe,
                                           a2h_dsp_l3_telemetry_t *out_l3);

/* Lease acquisition, activation, event check, rollback, release */
int a2h_alsa_lease_acquire(a2h_alsa_lease_t *l,
                           const char *runtime_dir,
                           a2h_sink_kind_t mode,
                           const uint8_t owner_token[16],
                           uint64_t generation,
                           a2h_probe_status_t *out_probe_status,
                           char *err_buf,
                           size_t err_cap);

int a2h_alsa_lease_activate_source(a2h_alsa_lease_t *l, bool enable);
int a2h_alsa_lease_check_events(a2h_alsa_lease_t *l);
int a2h_alsa_lease_heartbeat(a2h_alsa_lease_t *l);
int a2h_alsa_lease_release(a2h_alsa_lease_t *l);
int a2h_alsa_lease_recover_owned(a2h_alsa_lease_t *l);
void a2h_alsa_lease_fill_l3(a2h_alsa_lease_t *l, a2h_dsp_l3_telemetry_t *out);

#ifdef __cplusplus
}
#endif

#endif /* !A2H_FREESTANDING */
#endif /* A2H_ALSA_LEASE_H */
