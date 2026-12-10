/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef A2H_IPC_H
#define A2H_IPC_H

#include "a2h/types.h"

#define A2H_SOCK_NAME            "ctl.sock"
#define A2H_MAX_IPC_MSG          (128u * 1024u)
#define A2H_IPC_TIMEOUT_MS       12000
#define A2H_IPC_REPLY_TIMEOUT_MS 500

#ifndef A2H_FREESTANDING
int     a2h_ipc_listen(const char *sock_path);
int     a2h_ipc_accept_root(int listen_fd);
int     a2h_ipc_connect(const char *sock_path, int timeout_ms);
int     a2h_ipc_write_all(int fd, const void *buf, size_t len, int timeout_ms);
int     a2h_ipc_read_line(int fd, char *buf, size_t cap, size_t *out_len, int timeout_ms);
int64_t a2h_now_epoch_ms(void);
int64_t a2h_now_mono_ms(void);
void    a2h_detect_module_dir(char *out, size_t cap);
#endif

#endif /* A2H_IPC_H */
