/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "a2h/backend.h"
#include "a2h/config.h"
#include "a2h/hal_ctx.h"
#include "a2h/ipc.h"
#include "a2h/json.h"
#include "a2h/state.h"
#include "a2h/util.h"

#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

#define RESP_BUF_CAP    131072u
#define WATCH_LINE_CAP  73728u
#define COMMIT_MAX_CAP  32760u

static void print_usage(void) {
    fprintf(stderr,
            "Usage: a2hctl <command> [options]\n"
            "Commands:\n"
            "  status [--json]\n"
            "  watch\n"
            "  commit --stdin\n"
            "  set-mode <global|whitelist|off>\n"
            "  toggle-mode\n"
            "  toggle-bg\n"
            "  apply [--force]\n"
            "  reprobe\n"
            "  rollback\n"
            "  probe [--json]\n"
            "  dsp-test [--sink <auto|tdm_a2h|tdm_pcm|input_ff>] [--duration-ms <100..1500>] [--json]\n"
            "  diag [--export <path>]\n"
            "  logs [--lines N] [--raw]\n"
            "  shutdown\n"
            "  version [--json]\n"
            "  --migrate-v1 [--config-dir <dir>]\n"
            "  --migrate-v2 [--config-dir <dir>]\n");
}

static bool extract_response(const char *line, size_t len, bool *ok_out, int *code_out,
                             const char **data_ptr, size_t *data_len,
                             char *err_code, size_t ec_cap, char *err_msg, size_t em_cap) {
    a2h_jscan_t js;
    a2h_jscan_init(&js, line, len);
    if (!a2h_jscan_expect(&js, '{')) return false;
    *ok_out = false;
    *code_out = A2H_RC_IO;
    *data_ptr = NULL;
    *data_len = 0;

    if (!a2h_jscan_expect(&js, '}')) {
        for (;;) {
            char key[32];
            if (!a2h_jscan_string(&js, key, sizeof(key), NULL) || !a2h_jscan_expect(&js, ':')) return false;
            if (strcmp(key, "ok") == 0) {
                if (!a2h_jscan_bool(&js, ok_out)) return false;
            } else if (strcmp(key, "code") == 0) {
                int64_t v = 0;
                if (!a2h_jscan_i64(&js, &v)) return false;
                *code_out = (int)v;
            } else if (strcmp(key, "data") == 0) {
                if (!a2h_jscan_capture_raw(&js, data_ptr, data_len)) return false;
            } else if (strcmp(key, "error") == 0) {
                if (!a2h_jscan_string(&js, err_code, ec_cap, NULL)) return false;
            } else if (strcmp(key, "message") == 0) {
                if (!a2h_jscan_string(&js, err_msg, em_cap, NULL)) return false;
            } else {
                if (!a2h_jscan_skip_value(&js, 1)) return false;
            }
            if (a2h_jscan_expect(&js, ',')) continue;
            if (!a2h_jscan_expect(&js, '}')) return false;
            break;
        }
    }
    return true;
}

static int rpc_call(const char *sock_path, const char *req_json, char *resp_buf, size_t resp_cap,
                    size_t *resp_len) {
    int fd = a2h_ipc_connect(sock_path, 3000);
    if (fd < 0) return A2H_RC_UNAVAILABLE;

    size_t rlen = strlen(req_json);
    int wrc = a2h_ipc_write_all(fd, req_json, rlen, 3000);
    if (wrc != A2H_RC_OK) {
        close(fd);
        return A2H_RC_UNAVAILABLE;
    }

    int rrc = a2h_ipc_read_line(fd, resp_buf, resp_cap, resp_len, A2H_IPC_TIMEOUT_MS);
    close(fd);
    return rrc;
}

static int run_dsp_cli_direct(const char *module_dir, const char *runtime_dir,
                              const char *mode_flag, const char *sink, int duration_ms,
                              char *out, size_t cap) {
    char dsp_bin[320];
    snprintf(dsp_bin, sizeof(dsp_bin), "%s/bin/a2h_dsp", module_dir);
    if (access(dsp_bin, X_OK) != 0) return A2H_RC_UNAVAILABLE;

    int pfd[2] = { -1, -1 };
    if (pipe2(pfd, O_CLOEXEC) != 0) return A2H_RC_IO;
    pid_t pid = fork();
    if (pid < 0) {
        close(pfd[0]); close(pfd[1]);
        return A2H_RC_IO;
    }
    if (pid == 0) {
        close(pfd[0]);
        dup2(pfd[1], 1);
        close(pfd[1]);
        int devnull = open("/dev/null", O_RDWR | O_CLOEXEC);
        if (devnull >= 0) {
            dup2(devnull, 0);
            dup2(devnull, 2);
            if (devnull > 2) close(devnull);
        }
        if (strcmp(mode_flag, "--dsp-test") == 0) {
            char dur[16];
            snprintf(dur, sizeof(dur), "%d", duration_ms);
            execl(dsp_bin, "a2h_dsp", "--dsp-test",
                  "--sink", sink ? sink : "auto",
                  "--duration-ms", dur,
                  "--runtime-dir", runtime_dir, (char *)NULL);
        } else {
            execl(dsp_bin, "a2h_dsp", "--probe-only",
                  "--runtime-dir", runtime_dir, (char *)NULL);
        }
        _exit(127);
    }
    close(pfd[1]);
    size_t len = 0;
    while (len + 1u < cap) {
        ssize_t r = read(pfd[0], out + len, cap - 1u - len);
        if (r < 0 && errno == EINTR) continue;
        if (r <= 0) break;
        len += (size_t)r;
    }
    close(pfd[0]);
    out[len] = '\0';
    char *nl = strchr(out, '\n');
    if (nl) *nl = '\0';
    int st = 0;
    (void)waitpid(pid, &st, 0);
    return (WIFEXITED(st) && WEXITSTATUS(st) == 0) ? A2H_RC_OK
         : (WIFEXITED(st) ? WEXITSTATUS(st) : A2H_RC_IO);
}

static int do_direct_probe(const char *module_dir, const char *runtime_dir, char *out, size_t cap) {
    a2h_hal_ctx_t hal;
    a2h_memset(&hal, 0, sizeof(hal));
    a2h_strlcpy(hal.module_dir, module_dir, sizeof(hal.module_dir));
    a2h_hal_discover_live(&hal, runtime_dir);
    a2h_route_status_t routes[A2H_ROUTE_COUNT];
    a2h_memset(routes, 0, sizeof(routes));
    a2h_probe_all_routes(&hal, routes);

    char dsp_pr[4096];
    dsp_pr[0] = '\0';
    (void)run_dsp_cli_direct(module_dir, runtime_dir, "--probe-only", NULL, 0, dsp_pr, sizeof(dsp_pr));

    int rc = a2h_probe_to_json(&hal, routes, dsp_pr[0] == '{' ? dsp_pr : NULL, out, cap, NULL);
    a2h_alsa_cache_close();
    return rc;
}

static int do_direct_diag(const char *module_dir, const char *runtime_dir, char *out, size_t cap) {
    char st_path[300], log_path[300];
    snprintf(st_path, sizeof(st_path), "%s/state.json", runtime_dir);
    snprintf(log_path, sizeof(log_path), "%s/a2h_v2.log", module_dir);

    char *st_buf = (char *)calloc(1, 65536);
    char *pr_buf = (char *)calloc(1, 16384);
    char *lg_buf = (char *)calloc(1, 24576);
    if (!st_buf || !pr_buf || !lg_buf) {
        free(st_buf); free(pr_buf); free(lg_buf);
        return A2H_RC_IO;
    }

    FILE *sf = fopen(st_path, "re");
    if (sf) {
        size_t n = fread(st_buf, 1, 65535, sf);
        fclose(sf);
        while (n > 0 && (st_buf[n - 1u] == '\n' || st_buf[n - 1u] == '\r')) st_buf[--n] = '\0';
    }

    (void)do_direct_probe(module_dir, runtime_dir, pr_buf, 16384);
    a2h_logs_read_tail_json(log_path, 200, lg_buf, 24576);
    int rc = a2h_diag_format_json(st_buf, pr_buf, lg_buf, out, cap);

    free(st_buf);
    free(pr_buf);
    free(lg_buf);
    return rc;
}

static int write_export_path(const char *path, const char *data, size_t len) {
    const char *slash = strrchr(path, '/');
    if (slash && slash > path) {
        char dir[256];
        size_t dlen = (size_t)(slash - path);
        if (dlen < sizeof(dir)) {
            a2h_memcpy(dir, path, dlen);
            dir[dlen] = '\0';
            return a2h_write_file_atomic(dir, slash + 1, data, len, 0644);
        }
    }
    return a2h_write_file_atomic(".", path, data, len, 0644);
}

typedef struct {
    char module_dir[256];
    char runtime_dir[256];
    char sock_path[300];
    char log_path[300];
    char state_path[300];
} a2hctl_paths_t;

static void init_ctl_paths(a2hctl_paths_t *p) {
    a2h_detect_module_dir(p->module_dir, sizeof(p->module_dir));
    a2h_strlcpy(p->runtime_dir, A2H_DEFAULT_RUNTIME_DIR, sizeof(p->runtime_dir));

    const char *env_mod = getenv("A2H_MODULE_DIR");
    const char *env_run = getenv("A2H_RUNTIME_DIR");
    if (env_mod && env_mod[0]) a2h_strlcpy(p->module_dir, env_mod, sizeof(p->module_dir));
    if (env_run && env_run[0]) a2h_strlcpy(p->runtime_dir, env_run, sizeof(p->runtime_dir));

    snprintf(p->sock_path, sizeof(p->sock_path), "%s/%s", p->runtime_dir, A2H_SOCK_NAME);
    snprintf(p->log_path, sizeof(p->log_path), "%s/a2h_v2.log", p->module_dir);
    snprintf(p->state_path, sizeof(p->state_path), "%s/state.json", p->runtime_dir);
}

static int print_rpc_response(const char *resp, size_t resp_len) {
    bool ok = false;
    int code = A2H_RC_IO;
    const char *dp = NULL;
    size_t dlen = 0;
    char ec[64] = {0}, em[192] = {0};
    if (!extract_response(resp, resp_len, &ok, &code, &dp, &dlen, ec, sizeof(ec), em, sizeof(em))) {
        return A2H_RC_IO;
    }

    if (dp && dlen > 0) {
        fwrite(dp, 1, dlen, stdout);
        fputc('\n', stdout);
    } else if (!ok) {
        char ebuf[384];
        a2h_jbuf_t jb;
        a2h_jbuf_init(&jb, ebuf, sizeof(ebuf));
        a2h_jbuf_ch(&jb, '{');
        a2h_jbuf_key(&jb, "ok", false);     a2h_jbuf_bool(&jb, false);
        a2h_jbuf_key(&jb, "code", true);    a2h_jbuf_i64(&jb, code);
        a2h_jbuf_key(&jb, "error", true);   a2h_jbuf_str(&jb, ec);
        a2h_jbuf_key(&jb, "message", true); a2h_jbuf_str(&jb, em);
        a2h_jbuf_ch(&jb, '}');
        puts(ebuf);
    }

    return ok ? A2H_RC_OK : code;
}

static int cmd_version(void) {
    char vbuf[256];
    if (a2h_version_to_json(vbuf, sizeof(vbuf), NULL) != A2H_RC_OK) return A2H_RC_IO;
    puts(vbuf);
    return A2H_RC_OK;
}

static int cmd_migrate(const a2hctl_paths_t *p, int argc, char **argv) {
    char cfg_dir[300];
    snprintf(cfg_dir, sizeof(cfg_dir), "%s/config", p->module_dir);
    for (int i = 2; i < argc; i++) {
        if (strcmp(argv[i], "--config-dir") == 0 && i + 1 < argc) {
            a2h_strlcpy(cfg_dir, argv[++i], sizeof(cfg_dir));
        } else {
            return A2H_RC_INVALID;
        }
    }
    a2h_config_t cfg;
    bool migrated = false;
    int mrc = a2h_config_load_or_migrate(cfg_dir, &cfg, &migrated);
    if (mrc != A2H_RC_OK) return mrc;
    printf("{\"migrated\":%s,\"schema\":%u,\"revision\":%llu,\"mode\":\"%s\",\"whitelist_count\":%u}\n",
           migrated ? "true" : "false",
           cfg.schema,
           (unsigned long long)cfg.revision,
           a2h_mode_str(cfg.mode),
           cfg.whitelist_count);
    return A2H_RC_OK;
}

static int cmd_watch(const a2hctl_paths_t *p) {
    signal(SIGPIPE, SIG_IGN);
    int fd = a2h_ipc_connect(p->sock_path, 3000);
    if (fd < 0) return A2H_RC_UNAVAILABLE;
    const char *req = "{\"cmd\":\"watch\"}\n";
    if (a2h_ipc_write_all(fd, req, strlen(req), 3000) != A2H_RC_OK) {
        close(fd);
        return A2H_RC_UNAVAILABLE;
    }
    char *line = (char *)malloc(WATCH_LINE_CAP);
    if (!line) { close(fd); return A2H_RC_IO; }

    struct stat in_st;
    bool watch_in = (fstat(STDIN_FILENO, &in_st) == 0 &&
                     (S_ISFIFO(in_st.st_mode) || S_ISSOCK(in_st.st_mode)));
    if (watch_in) {
        int fl = fcntl(STDIN_FILENO, F_GETFL, 0);
        if (fl >= 0) (void)fcntl(STDIN_FILENO, F_SETFL, fl | O_NONBLOCK);
    }

    for (;;) {
        struct pollfd pfds[3];
        nfds_t nfds = 0;
        pfds[nfds++] = (struct pollfd){ .fd = fd, .events = POLLIN, .revents = 0 };
        pfds[nfds++] = (struct pollfd){ .fd = STDOUT_FILENO, .events = 0, .revents = 0 };
        int idx_in = -1;
        if (watch_in) {
            idx_in = (int)nfds;
            pfds[nfds++] = (struct pollfd){ .fd = STDIN_FILENO, .events = POLLIN, .revents = 0 };
        }

        int pr = poll(pfds, nfds, -1);
        if (pr < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (pfds[1].revents & (POLLERR | POLLHUP | POLLNVAL)) break;
        if (idx_in >= 0) {
            if (pfds[idx_in].revents & (POLLERR | POLLHUP | POLLNVAL)) break;
            if (pfds[idx_in].revents & POLLIN) {
                char discard[64];
                ssize_t sr = read(STDIN_FILENO, discard, sizeof(discard));
                if (sr == 0 || (sr < 0 && errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR)) {
                    break;
                }
            }
        }
        if ((pfds[0].revents & (POLLERR | POLLHUP | POLLNVAL)) &&
            !(pfds[0].revents & POLLIN)) {
            break;
        }
        if (pfds[0].revents & POLLIN) {
            size_t llen = 0;
            int rrc = a2h_ipc_read_line(fd, line, WATCH_LINE_CAP, &llen, 2000);
            if (rrc != A2H_RC_OK) break;
            bool ok = false; int code = 0;
            const char *dp = NULL; size_t dlen = 0;
            char ec[64] = {0}, em[192] = {0};
            if (extract_response(line, llen, &ok, &code, &dp, &dlen, ec, sizeof(ec), em, sizeof(em)) && dp) {
                if (fwrite(dp, 1, dlen, stdout) != dlen ||
                    fputc('\n', stdout) == EOF ||
                    fflush(stdout) != 0) {
                    break;
                }
            }
        }
    }
    free(line);
    close(fd);
    return A2H_RC_OK;
}

static int cmd_status(const a2hctl_paths_t *p, char *resp) {
    size_t resp_len = 0;
    int rc = rpc_call(p->sock_path, "{\"cmd\":\"status\"}\n", resp, RESP_BUF_CAP, &resp_len);
    if (rc != A2H_RC_OK) {
        FILE *fp = fopen(p->state_path, "re");
        if (fp) {
            size_t n = fread(resp, 1, RESP_BUF_CAP - 1u, fp);
            fclose(fp);
            while (n > 0 && (resp[n - 1u] == '\n' || resp[n - 1u] == '\r')) n--;
            resp[n] = '\0';
            if (n > 0) {
                puts(resp);
                return A2H_RC_OK;
            }
        }
        return A2H_RC_UNAVAILABLE;
    }
    return print_rpc_response(resp, resp_len);
}

static int cmd_probe(const a2hctl_paths_t *p, char *resp) {
    size_t resp_len = 0;
    int rc = rpc_call(p->sock_path, "{\"cmd\":\"probe\"}\n", resp, RESP_BUF_CAP, &resp_len);
    if (rc != A2H_RC_OK) {
        int drc = do_direct_probe(p->module_dir, p->runtime_dir, resp, RESP_BUF_CAP);
        if (drc == A2H_RC_OK) puts(resp);
        return drc;
    }
    return print_rpc_response(resp, resp_len);
}

static int cmd_dsp_test(const a2hctl_paths_t *p, int argc, char **argv, char *resp) {
    const char *sink = "auto";
    int duration_ms = 300;
    for (int i = 2; i < argc; i++) {
        if (strcmp(argv[i], "--sink") == 0 && i + 1 < argc) {
            sink = argv[++i];
            if (strcmp(sink, "auto") != 0 && strcmp(sink, "tdm_a2h") != 0 &&
                strcmp(sink, "tdm_pcm") != 0 && strcmp(sink, "input_ff") != 0) {
                return A2H_RC_INVALID;
            }
        } else if (strcmp(argv[i], "--duration-ms") == 0 && i + 1 < argc) {
            duration_ms = atoi(argv[++i]);
            if (duration_ms < 100 || duration_ms > 1500) return A2H_RC_INVALID;
        } else if (strcmp(argv[i], "--json") == 0) {
            /* Output is always JSON; accept flag for CLI consistency */
        } else {
            return A2H_RC_INVALID;
        }
    }
    char req[160];
    snprintf(req, sizeof(req), "{\"cmd\":\"dsp_test\",\"sink\":\"%s\",\"duration_ms\":%d}\n",
             sink, duration_ms);
    size_t resp_len = 0;
    int rc = rpc_call(p->sock_path, req, resp, RESP_BUF_CAP, &resp_len);
    if (rc != A2H_RC_OK) {
        /* Offline fallback: invoke a2h_dsp --dsp-test directly */
        int drc = run_dsp_cli_direct(p->module_dir, p->runtime_dir, "--dsp-test",
                                     sink, duration_ms, resp, RESP_BUF_CAP);
        if (resp[0]) puts(resp);
        return drc;
    }
    return print_rpc_response(resp, resp_len);
}

static int cmd_diag(const a2hctl_paths_t *p, int argc, char **argv, char *resp) {
    const char *export_path = NULL;
    for (int i = 2; i < argc; i++) {
        if (strcmp(argv[i], "--export") == 0 && i + 1 < argc) {
            export_path = argv[++i];
        } else {
            return A2H_RC_INVALID;
        }
    }
    size_t resp_len = 0;
    int rc = rpc_call(p->sock_path, "{\"cmd\":\"diag\"}\n", resp, RESP_BUF_CAP, &resp_len);
    if (rc != A2H_RC_OK) {
        int drc = do_direct_diag(p->module_dir, p->runtime_dir, resp, RESP_BUF_CAP - 1u);
        if (drc != A2H_RC_OK) return drc;
        if (export_path) {
            size_t l = strlen(resp);
            resp[l] = '\n';
            return write_export_path(export_path, resp, l + 1u);
        }
        puts(resp);
        return A2H_RC_OK;
    }
    bool ok = false; int code = 0;
    const char *dp = NULL; size_t dlen = 0;
    char ec[64] = {0}, em[192] = {0};
    if (!extract_response(resp, resp_len, &ok, &code, &dp, &dlen, ec, sizeof(ec), em, sizeof(em))) {
        return A2H_RC_IO;
    }
    if (dp) {
        if (export_path) {
            char *out_copy = (char *)malloc(dlen + 2u);
            if (!out_copy) return A2H_RC_IO;
            memcpy(out_copy, dp, dlen);
            out_copy[dlen] = '\n';
            int wrc = write_export_path(export_path, out_copy, dlen + 1u);
            free(out_copy);
            return wrc;
        }
        fwrite(dp, 1, dlen, stdout);
        fputc('\n', stdout);
    }
    return ok ? A2H_RC_OK : code;
}

static int cmd_logs(const a2hctl_paths_t *p, int argc, char **argv, char *resp) {
    int lines = 120;
    bool raw = false;
    for (int i = 2; i < argc; i++) {
        if (strcmp(argv[i], "--lines") == 0 && i + 1 < argc) {
            lines = atoi(argv[++i]);
            if (lines <= 0 || lines > 500) return A2H_RC_INVALID;
        } else if (strcmp(argv[i], "--raw") == 0) {
            raw = true;
        } else {
            return A2H_RC_INVALID;
        }
    }
    if (raw) {
        a2h_logs_dump_tail_raw(p->log_path, lines);
        return A2H_RC_OK;
    }
    char req[128];
    snprintf(req, sizeof(req), "{\"cmd\":\"logs\",\"lines\":%d}\n", lines);
    size_t resp_len = 0;
    int rc = rpc_call(p->sock_path, req, resp, RESP_BUF_CAP, &resp_len);
    if (rc != A2H_RC_OK) {
        a2h_logs_read_tail_json(p->log_path, lines, resp, RESP_BUF_CAP);
        puts(resp);
        return A2H_RC_OK;
    }
    return print_rpc_response(resp, resp_len);
}

static int cmd_commit(const a2hctl_paths_t *p, int argc, char **argv, char *resp) {
    bool use_stdin = false;
    for (int i = 2; i < argc; i++) {
        if (strcmp(argv[i], "--stdin") == 0) use_stdin = true;
        else return A2H_RC_INVALID;
    }
    if (!use_stdin) return A2H_RC_INVALID;
    char *payload = (char *)malloc(COMMIT_MAX_CAP + 2u);
    if (!payload) return A2H_RC_IO;
    size_t plen = 0;
    while (plen <= COMMIT_MAX_CAP) {
        size_t r = fread(payload + plen, 1, (COMMIT_MAX_CAP + 1u) - plen, stdin);
        if (r == 0) break;
        plen += r;
    }
    if (plen == 0 || plen > COMMIT_MAX_CAP) {
        free(payload);
        return A2H_RC_INVALID;
    }
    payload[plen] = '\0';
    for (size_t i = 0; i < plen; i++) {
        if (payload[i] == '\n' || payload[i] == '\r') payload[i] = ' ';
    }
    while (plen > 0 && (payload[plen - 1u] == ' ' || payload[plen - 1u] == '\t')) {
        payload[--plen] = '\0';
    }
    if (plen == 0) { free(payload); return A2H_RC_INVALID; }
    char *req = (char *)malloc(plen + 64u);
    if (!req) { free(payload); return A2H_RC_IO; }
    snprintf(req, plen + 64u, "{\"cmd\":\"commit\",\"payload\":%s}\n", payload);
    free(payload);
    size_t resp_len = 0;
    int rc = rpc_call(p->sock_path, req, resp, RESP_BUF_CAP, &resp_len);
    free(req);
    if (rc != A2H_RC_OK) return rc;
    return print_rpc_response(resp, resp_len);
}

static int cmd_set_mode(const a2hctl_paths_t *p, int argc, char **argv, char *resp) {
    if (argc != 3 || (strcmp(argv[2], "global") != 0 &&
                      strcmp(argv[2], "whitelist") != 0 &&
                      strcmp(argv[2], "off") != 0)) {
        return A2H_RC_INVALID;
    }
    char req[128];
    snprintf(req, sizeof(req), "{\"cmd\":\"set_mode\",\"mode\":\"%s\"}\n", argv[2]);
    size_t resp_len = 0;
    int rc = rpc_call(p->sock_path, req, resp, RESP_BUF_CAP, &resp_len);
    if (rc != A2H_RC_OK) return rc;
    return print_rpc_response(resp, resp_len);
}

static int cmd_apply(const a2hctl_paths_t *p, int argc, char **argv, char *resp) {
    bool force = false;
    for (int i = 2; i < argc; i++) {
        if (strcmp(argv[i], "--force") == 0) force = true;
        else return A2H_RC_INVALID;
    }
    char req[64];
    snprintf(req, sizeof(req), "{\"cmd\":\"apply\",\"force\":%s}\n", force ? "true" : "false");
    size_t resp_len = 0;
    int rc = rpc_call(p->sock_path, req, resp, RESP_BUF_CAP, &resp_len);
    if (rc != A2H_RC_OK) return rc;
    return print_rpc_response(resp, resp_len);
}

static int cmd_simple_rpc(const a2hctl_paths_t *p, const char *req_json, char *resp) {
    size_t resp_len = 0;
    int rc = rpc_call(p->sock_path, req_json, resp, RESP_BUF_CAP, &resp_len);
    if (rc != A2H_RC_OK) return rc;
    return print_rpc_response(resp, resp_len);
}

int main(int argc, char **argv) {
    if (argc < 2) {
        print_usage();
        return A2H_RC_INVALID;
    }

    a2hctl_paths_t paths;
    init_ctl_paths(&paths);
    const char *cmd = argv[1];

    if (strcmp(cmd, "version") == 0 || strcmp(cmd, "--version") == 0) return cmd_version();
    if (strcmp(cmd, "--migrate-v1") == 0 || strcmp(cmd, "--migrate-v2") == 0) return cmd_migrate(&paths, argc, argv);
    if (strcmp(cmd, "watch") == 0) return cmd_watch(&paths);

    char *resp = (char *)malloc(RESP_BUF_CAP);
    if (!resp) return A2H_RC_IO;

    int rc;
    if (strcmp(cmd, "status") == 0)           rc = cmd_status(&paths, resp);
    else if (strcmp(cmd, "probe") == 0)       rc = cmd_probe(&paths, resp);
    else if (strcmp(cmd, "dsp-test") == 0)    rc = cmd_dsp_test(&paths, argc, argv, resp);
    else if (strcmp(cmd, "diag") == 0)        rc = cmd_diag(&paths, argc, argv, resp);
    else if (strcmp(cmd, "logs") == 0)        rc = cmd_logs(&paths, argc, argv, resp);
    else if (strcmp(cmd, "commit") == 0)      rc = cmd_commit(&paths, argc, argv, resp);
    else if (strcmp(cmd, "set-mode") == 0)    rc = cmd_set_mode(&paths, argc, argv, resp);
    else if (strcmp(cmd, "toggle-mode") == 0) rc = cmd_simple_rpc(&paths, "{\"cmd\":\"toggle_mode\"}\n", resp);
    else if (strcmp(cmd, "toggle-bg") == 0)   rc = cmd_simple_rpc(&paths, "{\"cmd\":\"toggle_bg\"}\n", resp);
    else if (strcmp(cmd, "apply") == 0)       rc = cmd_apply(&paths, argc, argv, resp);
    else if (strcmp(cmd, "reprobe") == 0)     rc = cmd_simple_rpc(&paths, "{\"cmd\":\"reprobe\"}\n", resp);
    else if (strcmp(cmd, "rollback") == 0)    rc = cmd_simple_rpc(&paths, "{\"cmd\":\"rollback\"}\n", resp);
    else if (strcmp(cmd, "shutdown") == 0)    rc = cmd_simple_rpc(&paths, "{\"cmd\":\"shutdown\"}\n", resp);
    else {
        print_usage();
        rc = A2H_RC_INVALID;
    }

    free(resp);
    return rc;
}
