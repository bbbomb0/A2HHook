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
#include <unistd.h>

#define RESP_BUF_CAP    98304u
#define WATCH_LINE_CAP  49152u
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
            "  apply [--force]\n"
            "  reprobe\n"
            "  rollback\n"
            "  probe [--json]\n"
            "  diag [--export <path>]\n"
            "  logs [--lines N] [--raw]\n"
            "  shutdown\n"
            "  version [--json]\n"
            "  --migrate-v1 [--config-dir <dir>]\n");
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

static int do_direct_probe(const char *runtime_dir, char *out, size_t cap) {
    a2h_hal_ctx_t hal;
    a2h_hal_discover_live(&hal, runtime_dir);
    a2h_route_status_t routes[A2H_ROUTE_COUNT];
    a2h_memset(routes, 0, sizeof(routes));
    a2h_probe_all_routes(&hal, routes);
    int rc = a2h_probe_to_json(&hal, routes, out, cap, NULL);
    a2h_alsa_cache_close();
    return rc;
}

static int do_direct_diag(const char *module_dir, const char *runtime_dir, char *out, size_t cap) {
    char st_path[300], log_path[300];
    snprintf(st_path, sizeof(st_path), "%s/state.json", runtime_dir);
    snprintf(log_path, sizeof(log_path), "%s/a2h_v2.log", module_dir);

    char *st_buf = (char *)calloc(1, 32768);
    char *pr_buf = (char *)calloc(1, 10240);
    char *lg_buf = (char *)calloc(1, 24576);
    if (!st_buf || !pr_buf || !lg_buf) {
        free(st_buf); free(pr_buf); free(lg_buf);
        return A2H_RC_IO;
    }

    FILE *sf = fopen(st_path, "re");
    if (sf) {
        size_t n = fread(st_buf, 1, 32767, sf);
        fclose(sf);
        while (n > 0 && (st_buf[n - 1u] == '\n' || st_buf[n - 1u] == '\r')) st_buf[--n] = '\0';
    }

    (void)do_direct_probe(runtime_dir, pr_buf, 10240);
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

int main(int argc, char **argv) {
    if (argc < 2) {
        print_usage();
        return A2H_RC_INVALID;
    }

    char module_dir[256];
    char runtime_dir[256];
    a2h_detect_module_dir(module_dir, sizeof(module_dir));
    a2h_strlcpy(runtime_dir, A2H_DEFAULT_RUNTIME_DIR, sizeof(runtime_dir));

    const char *env_mod = getenv("A2H_MODULE_DIR");
    const char *env_run = getenv("A2H_RUNTIME_DIR");
    if (env_mod && env_mod[0]) a2h_strlcpy(module_dir, env_mod, sizeof(module_dir));
    if (env_run && env_run[0]) a2h_strlcpy(runtime_dir, env_run, sizeof(runtime_dir));

    char sock_path[300], log_path[300], state_path[300];
    snprintf(sock_path, sizeof(sock_path), "%s/%s", runtime_dir, A2H_SOCK_NAME);
    snprintf(log_path, sizeof(log_path), "%s/a2h_v2.log", module_dir);
    snprintf(state_path, sizeof(state_path), "%s/state.json", runtime_dir);

    const char *cmd = argv[1];

    /* Direct command: version [--json] */
    if (strcmp(cmd, "version") == 0) {
        char vbuf[256];
        if (a2h_version_to_json(vbuf, sizeof(vbuf), NULL) != A2H_RC_OK) return A2H_RC_IO;
        puts(vbuf);
        return A2H_RC_OK;
    }

    /* Direct command: --migrate-v1 [--config-dir <dir>] (used by customize.sh) */
    if (strcmp(cmd, "--migrate-v1") == 0) {
        char cfg_dir[300];
        snprintf(cfg_dir, sizeof(cfg_dir), "%s/config", module_dir);
        for (int i = 2; i < argc; i++) {
            if (strcmp(argv[i], "--config-dir") == 0 && i + 1 < argc) {
                a2h_strlcpy(cfg_dir, argv[++i], sizeof(cfg_dir));
            }
        }
        a2h_config_t cfg;
        bool migrated = false;
        int mrc = a2h_config_load_or_migrate(cfg_dir, &cfg, &migrated);
        if (mrc != A2H_RC_OK) return mrc;
        printf("{\"migrated\":%s,\"revision\":%llu,\"mode\":\"%s\",\"whitelist_count\":%u}\n",
               migrated ? "true" : "false",
               (unsigned long long)cfg.revision,
               a2h_mode_str(cfg.mode),
               cfg.whitelist_count);
        return A2H_RC_OK;
    }

    /* Watch streaming command (exits <1ms on stdout/stdin pipe hangup or UDS EOF) */
    if (strcmp(cmd, "watch") == 0) {
        signal(SIGPIPE, SIG_IGN);
        int fd = a2h_ipc_connect(sock_path, 3000);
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
            /* Parent closed stdout reader pipe/PTY -> exit cleanly (<1ms, works across UID boundaries) */
            if (pfds[1].revents & (POLLERR | POLLHUP | POLLNVAL)) {
                break;
            }
            /* Parent closed stdin control pipe -> exit cleanly */
            if (idx_in >= 0) {
                if (pfds[idx_in].revents & (POLLERR | POLLHUP | POLLNVAL)) {
                    break;
                }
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

    char *resp = (char *)malloc(RESP_BUF_CAP);
    if (!resp) return A2H_RC_IO;
    size_t resp_len = 0;

    if (strcmp(cmd, "status") == 0) {
        int rc = rpc_call(sock_path, "{\"cmd\":\"status\"}\n", resp, RESP_BUF_CAP, &resp_len);
        if (rc != A2H_RC_OK) {
            /* Fallback: read atomic state.json if daemon is still starting */
            FILE *fp = fopen(state_path, "re");
            if (fp) {
                size_t n = fread(resp, 1, RESP_BUF_CAP - 1u, fp);
                fclose(fp);
                while (n > 0 && (resp[n - 1u] == '\n' || resp[n - 1u] == '\r')) n--;
                resp[n] = '\0';
                if (n > 0) {
                    puts(resp);
                    free(resp);
                    return A2H_RC_OK;
                }
            }
            free(resp);
            return A2H_RC_UNAVAILABLE;
        }
    } else if (strcmp(cmd, "probe") == 0) {
        int rc = rpc_call(sock_path, "{\"cmd\":\"probe\"}\n", resp, RESP_BUF_CAP, &resp_len);
        if (rc != A2H_RC_OK) {
            int drc = do_direct_probe(runtime_dir, resp, RESP_BUF_CAP);
            if (drc == A2H_RC_OK) puts(resp);
            free(resp);
            return drc;
        }
    } else if (strcmp(cmd, "diag") == 0) {
        const char *export_path = NULL;
        for (int i = 2; i < argc; i++) {
            if (strcmp(argv[i], "--export") == 0 && i + 1 < argc) {
                export_path = argv[++i];
            } else {
                free(resp);
                return A2H_RC_INVALID;
            }
        }
        int rc = rpc_call(sock_path, "{\"cmd\":\"diag\"}\n", resp, RESP_BUF_CAP, &resp_len);
        if (rc != A2H_RC_OK) {
            int drc = do_direct_diag(module_dir, runtime_dir, resp, RESP_BUF_CAP - 1u);
            if (drc != A2H_RC_OK) { free(resp); return drc; }
            if (export_path) {
                size_t l = strlen(resp);
                resp[l] = '\n';
                int wrc = write_export_path(export_path, resp, l + 1u);
                free(resp);
                return wrc;
            }
            puts(resp);
            free(resp);
            return A2H_RC_OK;
        }
        bool ok = false; int code = 0;
        const char *dp = NULL; size_t dlen = 0;
        char ec[64] = {0}, em[192] = {0};
        if (!extract_response(resp, resp_len, &ok, &code, &dp, &dlen, ec, sizeof(ec), em, sizeof(em))) {
            free(resp);
            return A2H_RC_IO;
        }
        if (dp) {
            if (export_path) {
                char *out_copy = (char *)malloc(dlen + 2u);
                if (!out_copy) { free(resp); return A2H_RC_IO; }
                memcpy(out_copy, dp, dlen);
                out_copy[dlen] = '\n';
                int wrc = write_export_path(export_path, out_copy, dlen + 1u);
                free(out_copy);
                free(resp);
                return wrc;
            }
            fwrite(dp, 1, dlen, stdout);
            fputc('\n', stdout);
        }
        free(resp);
        return ok ? A2H_RC_OK : code;
    } else if (strcmp(cmd, "logs") == 0) {
        int lines = 120;
        bool raw = false;
        for (int i = 2; i < argc; i++) {
            if (strcmp(argv[i], "--lines") == 0 && i + 1 < argc) {
                lines = atoi(argv[++i]);
                if (lines <= 0 || lines > 500) { free(resp); return A2H_RC_INVALID; }
            } else if (strcmp(argv[i], "--raw") == 0) {
                raw = true;
            } else {
                free(resp);
                return A2H_RC_INVALID;
            }
        }
        if (raw) {
            a2h_logs_dump_tail_raw(log_path, lines);
            free(resp);
            return A2H_RC_OK;
        }
        char req[128];
        snprintf(req, sizeof(req), "{\"cmd\":\"logs\",\"lines\":%d}\n", lines);
        int rc = rpc_call(sock_path, req, resp, RESP_BUF_CAP, &resp_len);
        if (rc != A2H_RC_OK) {
            a2h_logs_read_tail_json(log_path, lines, resp, RESP_BUF_CAP);
            puts(resp);
            free(resp);
            return A2H_RC_OK;
        }
    } else if (strcmp(cmd, "commit") == 0) {
        bool use_stdin = false;
        for (int i = 2; i < argc; i++) {
            if (strcmp(argv[i], "--stdin") == 0) use_stdin = true;
            else { free(resp); return A2H_RC_INVALID; }
        }
        if (!use_stdin) { free(resp); return A2H_RC_INVALID; }
        char *payload = (char *)malloc(COMMIT_MAX_CAP + 2u);
        if (!payload) { free(resp); return A2H_RC_IO; }
        size_t plen = 0;
        while (plen <= COMMIT_MAX_CAP) {
            size_t r = fread(payload + plen, 1, (COMMIT_MAX_CAP + 1u) - plen, stdin);
            if (r == 0) break;
            plen += r;
        }
        if (plen == 0 || plen > COMMIT_MAX_CAP) {
            free(payload);
            free(resp);
            return A2H_RC_INVALID;
        }
        payload[plen] = '\0';
        /* Normalize raw CR/LF whitespace to spaces for single-line UDS framing */
        for (size_t i = 0; i < plen; i++) {
            if (payload[i] == '\n' || payload[i] == '\r') payload[i] = ' ';
        }
        while (plen > 0 && (payload[plen - 1u] == ' ' || payload[plen - 1u] == '\t')) {
            payload[--plen] = '\0';
        }
        if (plen == 0) { free(payload); free(resp); return A2H_RC_INVALID; }
        char *req = (char *)malloc(plen + 64u);
        if (!req) { free(payload); free(resp); return A2H_RC_IO; }
        snprintf(req, plen + 64u, "{\"cmd\":\"commit\",\"payload\":%s}\n", payload);
        free(payload);
        int rc = rpc_call(sock_path, req, resp, RESP_BUF_CAP, &resp_len);
        free(req);
        if (rc != A2H_RC_OK) { free(resp); return rc; }
    } else if (strcmp(cmd, "set-mode") == 0) {
        if (argc != 3 || (strcmp(argv[2], "global") != 0 &&
                          strcmp(argv[2], "whitelist") != 0 &&
                          strcmp(argv[2], "off") != 0)) {
            free(resp);
            return A2H_RC_INVALID;
        }
        char req[128];
        snprintf(req, sizeof(req), "{\"cmd\":\"set_mode\",\"mode\":\"%s\"}\n", argv[2]);
        int rc = rpc_call(sock_path, req, resp, RESP_BUF_CAP, &resp_len);
        if (rc != A2H_RC_OK) { free(resp); return rc; }
    } else if (strcmp(cmd, "toggle-mode") == 0) {
        int rc = rpc_call(sock_path, "{\"cmd\":\"toggle_mode\"}\n", resp, RESP_BUF_CAP, &resp_len);
        if (rc != A2H_RC_OK) { free(resp); return rc; }
    } else if (strcmp(cmd, "apply") == 0) {
        bool force = false;
        for (int i = 2; i < argc; i++) {
            if (strcmp(argv[i], "--force") == 0) force = true;
            else { free(resp); return A2H_RC_INVALID; }
        }
        char req[64];
        snprintf(req, sizeof(req), "{\"cmd\":\"apply\",\"force\":%s}\n", force ? "true" : "false");
        int rc = rpc_call(sock_path, req, resp, RESP_BUF_CAP, &resp_len);
        if (rc != A2H_RC_OK) { free(resp); return rc; }
    } else if (strcmp(cmd, "reprobe") == 0) {
        int rc = rpc_call(sock_path, "{\"cmd\":\"reprobe\"}\n", resp, RESP_BUF_CAP, &resp_len);
        if (rc != A2H_RC_OK) { free(resp); return rc; }
    } else if (strcmp(cmd, "rollback") == 0) {
        int rc = rpc_call(sock_path, "{\"cmd\":\"rollback\"}\n", resp, RESP_BUF_CAP, &resp_len);
        if (rc != A2H_RC_OK) { free(resp); return rc; }
    } else if (strcmp(cmd, "shutdown") == 0) {
        int rc = rpc_call(sock_path, "{\"cmd\":\"shutdown\"}\n", resp, RESP_BUF_CAP, &resp_len);
        if (rc != A2H_RC_OK) { free(resp); return rc; }
    } else {
        print_usage();
        free(resp);
        return A2H_RC_INVALID;
    }

    bool ok = false;
    int code = A2H_RC_IO;
    const char *dp = NULL;
    size_t dlen = 0;
    char ec[64] = {0}, em[192] = {0};
    if (!extract_response(resp, resp_len, &ok, &code, &dp, &dlen, ec, sizeof(ec), em, sizeof(em))) {
        free(resp);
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

    free(resp);
    return ok ? A2H_RC_OK : code;
}
