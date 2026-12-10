// SPDX-License-Identifier: GPL-3.0-or-later
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * B15 NativeEvidenceLease (G3):
 * Bounded (450 ms / 512 KiB) dumpsys -t 1 media.audio_policy parser scanning ALL Outputs
 * (including SPATIALIZER, PRIMARY, DEEP_BUFFER, FAST, DIRECT, USB).
 * ONLY invoked when bg==off && audio_mode==0 && framework reports >=2 active media UIDs,
 * with at most 2 bounded rechecks (250 ms & 600 ms) — ZERO steady-state polling!
 */
final class NativeEvidenceLease {
    static final long MAX_AGE_MS = 900L;
    static final long MIN_QUERY_INTERVAL_MS = 200L;
    static final long RECHECK_FIRST_MS = 250L;
    static final long RECHECK_SECOND_MS = 600L;
    private static final long CMD_TIMEOUT_MS = 450L;
    private static final int MAX_BYTES = 512 * 1024;

    private static final Pattern PAT_UID = Pattern.compile("\\buid\\s*[:=]?\\s*(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_USAGE = Pattern.compile("\\busage\\s*[:=]?\\s*([A-Z0-9_]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_REFCOUNT = Pattern.compile("\\bRefcount\\s*[:=]?\\s*(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_OUTPUT_ENTRY = Pattern.compile("^\\d+\\.\\s+Port ID:\\s*\\d+;\\s*I/O handle:", Pattern.CASE_INSENSITIVE);

    private long lastQueryMs = 0L;
    private long validUntilMs = 0L;
    private Set<Integer> cachedActiveUids = Collections.emptySet();
    private int recheckCount = 0;

    void reset() {
        recheckCount = 0;
        validUntilMs = 0L;
        cachedActiveUids = Collections.emptySet();
    }

    long nextRecheckDelayMs() {
        if (recheckCount == 0) {
            recheckCount = 1;
            return RECHECK_FIRST_MS;
        }
        if (recheckCount == 1) {
            recheckCount = 2;
            return RECHECK_SECOND_MS - RECHECK_FIRST_MS;
        }
        return -1L;
    }

    /**
     * Queries native audio_policy active media/game UIDs across ALL outputs.
     * Returns null if query failed or rate-limited without valid cache.
     */
    Set<Integer> queryActiveMediaUids() {
        long now = SystemClock.elapsedRealtime();
        if (now <= validUntilMs && !cachedActiveUids.isEmpty()) {
            return cachedActiveUids;
        }
        if (now - lastQueryMs < MIN_QUERY_INTERVAL_MS) {
            return (now <= validUntilMs) ? cachedActiveUids : null;
        }
        lastQueryMs = now;

        String dump = runBoundedCommand("/system/bin/dumpsys", "-t", "1", "media.audio_policy");
        if (dump == null || dump.isEmpty()) {
            return null;
        }

        Set<Integer> uids = parseActiveMediaUids(dump);
        cachedActiveUids = Collections.unmodifiableSet(uids);
        validUntilMs = SystemClock.elapsedRealtime() + MAX_AGE_MS;
        return cachedActiveUids;
    }

    private static boolean isAllowedMediaUsage(String usage) {
        if (usage == null || usage.isEmpty()) return true;
        return "AUDIO_USAGE_MEDIA".equals(usage) || "USAGE_MEDIA".equals(usage) || "1".equals(usage)
                || "AUDIO_USAGE_GAME".equals(usage) || "USAGE_GAME".equals(usage) || "14".equals(usage)
                || "AUDIO_USAGE_UNKNOWN".equals(usage) || "USAGE_UNKNOWN".equals(usage) || "0".equals(usage);
    }

    private static void commitClient(Set<Integer> out, boolean hasClient, int uid,
                                     boolean active, boolean internalMuted, int refcount,
                                     String usage) {
        if (!hasClient || uid < 10000 || !active || internalMuted) return;
        if (refcount == 0) return;
        if (!isAllowedMediaUsage(usage)) return;
        out.add(uid);
    }

    static Set<Integer> parseActiveMediaUids(String text) {
        Set<Integer> activeUids = new HashSet<>();
        if (text == null || text.isEmpty()) return activeUids;
        boolean inOutputs = false;
        boolean inClients = false;

        boolean hasClient = false;
        int curUid = -1;
        boolean curActive = false;
        boolean curMuted = false;
        int curRefcount = -1;
        String curUsage = null;

        String[] lines = text.split("\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.startsWith("Outputs (")) {
                commitClient(activeUids, hasClient, curUid, curActive, curMuted, curRefcount, curUsage);
                hasClient = false;
                inOutputs = true;
                inClients = false;
                continue;
            }
            if (inOutputs && line.startsWith("Inputs (")) {
                commitClient(activeUids, hasClient, curUid, curActive, curMuted, curRefcount, curUsage);
                hasClient = false;
                break;
            }
            if (!inOutputs) continue;

            if (line.startsWith("- AudioTrack clients") || line.startsWith("AudioTrack clients")) {
                commitClient(activeUids, hasClient, curUid, curActive, curMuted, curRefcount, curUsage);
                hasClient = false;
                inClients = true;
                continue;
            }
            if (inClients && (line.startsWith("- AudioTrack active")
                    || line.startsWith("- Volume Activities")
                    || line.startsWith("Volume Activities")
                    || line.startsWith("- Effect")
                    || line.startsWith("- Output ")
                    || line.startsWith("- Devices")
                    || line.startsWith("AudioPatch")
                    || PAT_OUTPUT_ENTRY.matcher(line).find())) {
                commitClient(activeUids, hasClient, curUid, curActive, curMuted, curRefcount, curUsage);
                hasClient = false;
                inClients = false;
                continue;
            }
            if (!inClients || line.isEmpty()) continue;

            if (line.contains("Port ID:") || line.contains("state=ACTIVE") || line.contains("state=INACTIVE")) {
                commitClient(activeUids, hasClient, curUid, curActive, curMuted, curRefcount, curUsage);
                hasClient = true;
                curUid = -1;
                curActive = false;
                curMuted = false;
                curRefcount = -1;
                curUsage = null;
            }
            if (!hasClient) continue;

            if (line.contains("State: Active") || line.contains("state=ACTIVE")) {
                curActive = true;
            } else if (line.contains("State: Inactive") || line.contains("state=INACTIVE")) {
                curActive = false;
            }
            if (line.contains("InternalMute: Yes") || line.contains("Muted: Yes")) {
                curMuted = true;
            }
            Matcher rm = PAT_REFCOUNT.matcher(line);
            if (rm.find()) {
                try {
                    curRefcount = Integer.parseInt(rm.group(1));
                } catch (NumberFormatException ignored) {
                }
            }
            Matcher um = PAT_USAGE.matcher(line);
            if (um.find()) {
                curUsage = um.group(1);
            }
            if (curUid < 0) {
                Matcher uidM = PAT_UID.matcher(line);
                if (uidM.find()) {
                    try {
                        curUid = Integer.parseInt(uidM.group(1));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        commitClient(activeUids, hasClient, curUid, curActive, curMuted, curRefcount, curUsage);
        return activeUids;
    }

    static String runBoundedCommand(String... argv) {
        return runBoundedCommand(CMD_TIMEOUT_MS, MAX_BYTES, argv);
    }

    static String runBoundedCommand(long timeoutMs, int maxBytes, String... argv) {
        Process p = null;
        try {
            p = new ProcessBuilder(argv).redirectErrorStream(false).start();
            InputStream is = p.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[4096];
            int total = 0;
            long deadline = SystemClock.elapsedRealtime() + timeoutMs;
            while (total < maxBytes && SystemClock.elapsedRealtime() < deadline) {
                if (is.available() > 0) {
                    int n = is.read(buf, 0, Math.min(buf.length, maxBytes - total));
                    if (n < 0) break;
                    baos.write(buf, 0, n);
                    total += n;
                } else {
                    if (!p.isAlive()) {
                        while (total < maxBytes) {
                            int n = is.read(buf, 0, Math.min(buf.length, maxBytes - total));
                            if (n <= 0) break;
                            baos.write(buf, 0, n);
                            total += n;
                        }
                        break;
                    }
                    Thread.sleep(5);
                }
            }
            p.waitFor(50, TimeUnit.MILLISECONDS);
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (p != null) {
                try { p.getInputStream().close(); } catch (Throwable ignored) {}
                try { p.getErrorStream().close(); } catch (Throwable ignored) {}
                try { p.getOutputStream().close(); } catch (Throwable ignored) {}
                try { p.destroyForcibly(); } catch (Throwable ignored) {}
            }
        }
    }
}
