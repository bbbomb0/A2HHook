/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "a2h/ipc.h"
#include "a2h/util.h"

#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <poll.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

int64_t a2h_now_epoch_ms(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_REALTIME, &ts) != 0) return 0;
    return (int64_t)ts.tv_sec * 1000LL + (int64_t)(ts.tv_nsec / 1000000L);
}

int64_t a2h_now_mono_ms(void) {
#ifdef __linux__
    return (int64_t)a2h_monotonic_ms();
#else
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
    return (int64_t)ts.tv_sec * 1000LL + (int64_t)(ts.tv_nsec / 1000000L);
#endif
}

void a2h_detect_module_dir(char *out, size_t cap) {
    char self[PATH_MAX];
    ssize_t n = readlink("/proc/self/exe", self, sizeof(self) - 1u);
    if (n > 0) {
        self[n] = '\0';
        char *slash = strrchr(self, '/');
        if (slash) {
            *slash = '\0';
            slash = strrchr(self, '/');
            if (slash && strcmp(slash, "/bin") == 0) {
                *slash = '\0';
                if (self[0] == '/') {
                    a2h_strlcpy(out, self, cap);
                    return;
                }
            }
        }
    }
    a2h_strlcpy(out, A2H_DEFAULT_MODULE_DIR, cap);
}

int a2h_ipc_listen(const char *sock_path) {
    if (!sock_path) return -1;
    struct sockaddr_un addr;
    a2h_memset(&addr, 0, sizeof(addr));
    if (strlen(sock_path) >= sizeof(addr.sun_path)) return -1;

    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;

    unlink(sock_path);
    addr.sun_family = AF_UNIX;
    a2h_strlcpy(addr.sun_path, sock_path, sizeof(addr.sun_path));

    mode_t old_umask = umask(0177);
    int brc = bind(fd, (struct sockaddr *)&addr, sizeof(addr));
    umask(old_umask);
    if (brc != 0) {
        close(fd);
        return -1;
    }
    if (chmod(sock_path, 0600) != 0 || listen(fd, 16) != 0) {
        close(fd);
        unlink(sock_path);
        return -1;
    }
    return fd;
}

int a2h_ipc_accept_root(int listen_fd) {
    int cfd = accept4(listen_fd, NULL, NULL, SOCK_NONBLOCK | SOCK_CLOEXEC);
    if (cfd < 0) return -1;

    struct ucred cred;
    socklen_t clen = sizeof(cred);
    if (getsockopt(cfd, SOL_SOCKET, SO_PEERCRED, &cred, &clen) != 0 || cred.uid != 0) {
        close(cfd);
        errno = EACCES;
        return -1;
    }
    return cfd;
}

int a2h_ipc_connect(const char *sock_path, int timeout_ms) {
    if (!sock_path) return -1;
    struct sockaddr_un addr;
    a2h_memset(&addr, 0, sizeof(addr));
    if (strlen(sock_path) >= sizeof(addr.sun_path)) return -1;

    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;

    addr.sun_family = AF_UNIX;
    a2h_strlcpy(addr.sun_path, sock_path, sizeof(addr.sun_path));

    int r = connect(fd, (struct sockaddr *)&addr, sizeof(addr));
    if (r < 0) {
        if (errno != EINPROGRESS && errno != EAGAIN) {
            close(fd);
            return -1;
        }
        struct pollfd pfd = { .fd = fd, .events = POLLOUT };
        int pr = poll(&pfd, 1, timeout_ms);
        if (pr <= 0) {
            close(fd);
            return -1;
        }
        int so_err = 0;
        socklen_t elen = sizeof(so_err);
        if (getsockopt(fd, SOL_SOCKET, SO_ERROR, &so_err, &elen) != 0 || so_err != 0) {
            close(fd);
            return -1;
        }
    }
    return fd;
}

int a2h_ipc_write_all(int fd, const void *buf, size_t len, int timeout_ms) {
    const uint8_t *p = (const uint8_t *)buf;
    size_t sent = 0;
    int64_t deadline = a2h_now_mono_ms() + timeout_ms;
    while (sent < len) {
        ssize_t w = send(fd, p + sent, len - sent, MSG_NOSIGNAL);
        if (w > 0) {
            sent += (size_t)w;
            continue;
        }
        if (w < 0 && errno == EINTR) continue;
        if (w < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
            int rem = (int)(deadline - a2h_now_mono_ms());
            if (rem <= 0) return A2H_RC_UNAVAILABLE;
            struct pollfd pfd = { .fd = fd, .events = POLLOUT };
            int pr = poll(&pfd, 1, rem);
            if (pr <= 0) return A2H_RC_UNAVAILABLE;
            continue;
        }
        return A2H_RC_IO;
    }
    return A2H_RC_OK;
}

int a2h_ipc_read_line(int fd, char *buf, size_t cap, size_t *out_len, int timeout_ms) {
    if (!buf || cap < 2u) return A2H_RC_INVALID;
    size_t n = 0;
    int64_t deadline = (timeout_ms >= 0) ? (a2h_now_mono_ms() + timeout_ms) : 0;

    for (;;) {
        if (n + 1u >= cap) return A2H_RC_IO;
        size_t avail = cap - 1u - n;
        ssize_t peeked = recv(fd, buf + n, avail, MSG_PEEK);
        if (peeked > 0) {
            char *nl = (char *)memchr(buf + n, '\n', (size_t)peeked);
            size_t to_consume = nl ? (size_t)(nl - (buf + n)) + 1u : (size_t)peeked;
            size_t got = 0;
            while (got < to_consume) {
                ssize_t r = recv(fd, buf + n + got, to_consume - got, 0);
                if (r < 0 && errno == EINTR) continue;
                if (r <= 0) return A2H_RC_IO;
                got += (size_t)r;
            }
            if (nl) {
                size_t line_len = n + to_consume - 1u;
                while (line_len > 0 && buf[line_len - 1u] == '\r') line_len--;
                buf[line_len] = '\0';
                if (out_len) *out_len = line_len;
                return A2H_RC_OK;
            }
            n += got;
            continue;
        }
        if (peeked == 0) {
            if (n > 0) {
                while (n > 0 && buf[n - 1u] == '\r') n--;
                buf[n] = '\0';
                if (out_len) *out_len = n;
                return A2H_RC_OK;
            }
            return A2H_RC_UNAVAILABLE;
        }
        if (errno == EINTR) continue;
        if (errno == EAGAIN || errno == EWOULDBLOCK) {
            int wait_ms = -1;
            if (timeout_ms >= 0) {
                wait_ms = (int)(deadline - a2h_now_mono_ms());
                if (wait_ms <= 0) return A2H_RC_UNAVAILABLE;
            }
            struct pollfd pfd = { .fd = fd, .events = POLLIN };
            int pr = poll(&pfd, 1, wait_ms);
            if (pr < 0 && errno == EINTR) continue;
            if (pr <= 0) return A2H_RC_UNAVAILABLE;
            continue;
        }
        return A2H_RC_IO;
    }
}
