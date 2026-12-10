// SPDX-License-Identifier: GPL-3.0-or-later
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.FileObserver;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.os.Vibrator;
import android.provider.Settings;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Event-driven root Java bridge & privileged pre-mix capture helper for A2H 音乐触感 (A2HHook v3.0.0).
 * Preserves main class name `AudioWatchEvents` for seamless Lite -> v3 upgrade continuity.
 *
 * Invoked by a2hd:
 *   CLASSPATH=/data/adb/modules/a2h_hook/bin/helper.dex \
 *     /system/bin/app_process /system/bin AudioWatchEvents watch --stdin-ctl [--pcm-fd 3]
 *   or: AudioWatchEvents trigger
 */
public final class AudioWatchEvents {
    private static final String SETTING_HAPTIC_MEDIA = "haptic_media_feedback";
    private static final long DEBOUNCE_MS = 80L;
    private static final long FALLBACK_SETTING_TTL_MS = 15000L;
    private static final int FLAG_MUTE_HAPTIC = 0x800;
    private static final int FLAG_NO_SYSTEM_CAPTURE = 0x1000;
    private static final int ALLOW_CAPTURE_BY_NONE = 3;

    private static final long[] ROUTE_PENDING_RETRY_MS = {80L, 180L, 350L, 700L, 1200L};
    static final long[] BOOT_READY_BACKOFF_MS = {150L, 300L, 500L, 800L, 1000L};
    static final long BOOT_READY_MAX_WAIT_MS = 15_000L;
    private static final long[] CALLBACK_ATTACH_BACKOFF_MS = {200L, 500L};
    private static final long BT_DUMP_TIMEOUT_MS = 1200L;
    private static final int BT_DUMP_MAX_BYTES = 1024 * 1024;

    interface ReadinessProbe {
        boolean isReady();
    }

    interface BackoffSleeper {
        void sleepMs(long ms) throws InterruptedException;
    }

    /**
     * Bounded backoff wait for early-boot system_server / AudioService readiness.
     * Returns true as soon as probe reports ready, or false if aborted or maxWaitMs elapsed.
     */
    static boolean waitForServiceReady(ReadinessProbe probe,
                                       AtomicBoolean abortFlag,
                                       long maxWaitMs,
                                       long[] backoffStepsMs,
                                       BackoffSleeper sleeper) {
        if (probe == null) return false;
        if (abortFlag != null && abortFlag.get()) return false;
        if (probe.isReady()) return true;
        long elapsedMs = 0L;
        int step = 0;
        while (elapsedMs < maxWaitMs) {
            if (abortFlag != null && abortFlag.get()) return false;
            long delay = (backoffStepsMs != null && backoffStepsMs.length > 0)
                    ? backoffStepsMs[Math.min(step, backoffStepsMs.length - 1)]
                    : 250L;
            long remaining = maxWaitMs - elapsedMs;
            if (delay > remaining) delay = remaining;
            if (delay <= 0L) break;
            try {
                sleeper.sleepMs(delay);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
            elapsedMs += delay;
            step++;
            if (abortFlag != null && abortFlag.get()) return false;
            if (probe.isReady()) return true;
        }
        return probe.isReady();
    }

    private static boolean canReflectServiceManager() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            sm.getMethod("getService", String.class);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static IBinder getAliveServiceBinder(String serviceName) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Object obj = sm.getMethod("getService", String.class).invoke(null, serviceName);
            if (!(obj instanceof IBinder)) return null;
            IBinder b = (IBinder) obj;
            return (b.isBinderAlive() && b.pingBinder()) ? b : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean waitForAudioServiceReady(long maxWaitMs) {
        if (!canReflectServiceManager()) return true;
        return waitForServiceReady(
                () -> getAliveServiceBinder("audio") != null && getAliveServiceBinder("activity") != null,
                null,
                maxWaitMs,
                BOOT_READY_BACKOFF_MS,
                Thread::sleep
        );
    }

    private static final Pattern PAT_BT_CURRENT_CODEC =
            Pattern.compile("Current Codec\\s*[:=]\\s*([A-Za-z0-9_\\-]+)");
    private static final Pattern PAT_BT_CODEC_CONFIG =
            Pattern.compile("\\bm(?:Current)?CodecConfig\\s*[:=]\\s*\\{[^\\}\\n]*codecName\\s*:\\s*([A-Za-z0-9_\\-]+)");
    private static final Pattern PAT_BT_ACTIVE_DEV =
            Pattern.compile("mActiveDevice\\s*[:=]\\s*[^\\(\\n]*\\(([^\\)]+)\\)");
    private static final Pattern PAT_MAC_ONLY =
            Pattern.compile("^(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$");
    private static final Pattern PAT_ACTIVE_TRACKS =
            Pattern.compile("Tracks of which\\s+(\\d+)\\s+are active");

    public static void main(String[] args) {
        try {
            if (args == null || args.length < 1) {
                System.err.println("Usage: AudioWatchEvents <watch [--stdin-ctl] [--pcm-fd N]|trigger>");
                System.exit(2);
                return;
            }
            if ("trigger".equals(args[0])) {
                runTrigger();
                System.exit(0);
            } else if ("watch".equals(args[0])) {
                boolean stdinCtl = false;
                int pcmFd = -1;
                for (int i = 1; i < args.length; i++) {
                    if ("--stdin-ctl".equals(args[i])) {
                        stdinCtl = true;
                    } else if ("--pcm-fd".equals(args[i]) && i + 1 < args.length) {
                        pcmFd = Integer.parseInt(args[++i]);
                    }
                }
                runWatch(stdinCtl, pcmFd);
                System.exit(0);
            } else {
                System.err.println("Unknown mode: " + args[0]);
                System.exit(2);
            }
        } catch (Throwable t) {
            t.printStackTrace(System.err);
            System.exit(1);
        }
    }

    @SuppressWarnings("deprecation")
    private static Context obtainSystemContext() throws Exception {
        if (Looper.getMainLooper() == null) {
            Looper.prepareMainLooper();
        }
        Class<?> atClass = Class.forName("android.app.ActivityThread");
        Object thread = atClass.getMethod("systemMain").invoke(null);
        return (Context) atClass.getMethod("getSystemContext").invoke(thread);
    }

    private static String runSettingCmd(String... argv) {
        Process p = null;
        try {
            p = new ProcessBuilder(argv).redirectErrorStream(false).start();
            String line = null;
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                line = br.readLine();
            }
            if (!p.waitFor(2, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            if (p.exitValue() != 0 || line == null) return null;
            return line.trim();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (p != null) {
                try { p.getInputStream().close(); } catch (Throwable ignored) {}
                try { p.getErrorStream().close(); } catch (Throwable ignored) {}
                try { p.getOutputStream().close(); } catch (Throwable ignored) {}
                try {
                    if (p.isAlive()) p.destroyForcibly();
                } catch (Throwable ignored) {}
            }
        }
    }

    /**
     * Android 17 safe system switch query: `/system/bin/cmd settings get system haptic_media_feedback`
     * (NEVER relies on ContextImpl.acquireProvider() on Android 17!).
     */
    private static boolean queryHapticMediaEnabled(Context ctx) {
        String val = runSettingCmd("/system/bin/cmd", "settings", "get", "system", SETTING_HAPTIC_MEDIA);
        if (val == null || val.isEmpty() || "null".equals(val)) {
            val = runSettingCmd("/system/bin/settings", "get", "system", SETTING_HAPTIC_MEDIA);
        }
        if ("1".equals(val)) return true;
        if ("0".equals(val)) return false;
        try {
            return Settings.System.getInt(ctx.getContentResolver(), SETTING_HAPTIC_MEDIA, 0) == 1;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void applyMediaHapticTrigger(AudioManager audio) {
        if (audio == null) return;
        try {
            audio.setParameters("mediaHapticFeedback=enable");
        } catch (Throwable t) {
            t.printStackTrace(System.err);
        }
    }

    private static void runTrigger() throws Exception {
        if (!waitForAudioServiceReady(5000L)) return;
        Context ctx = obtainSystemContext();
        if (!queryHapticMediaEnabled(ctx)) return;
        AudioManager audio = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        applyMediaHapticTrigger(audio);
    }

    /* Strictly exclude system short sounds (13), notifications (5..10), alarms (4), ringtones (6), voice (2,3) */
    private static boolean isMediaOrGameUsage(int usage, int uid) {
        return usage == AudioAttributes.USAGE_MEDIA
                || usage == AudioAttributes.USAGE_GAME
                || (usage == AudioAttributes.USAGE_UNKNOWN && uid >= 10000);
    }

    private static String mapDeviceTypeToRoute(int type, int audioMode) {
        switch (type) {
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER:
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE:
                return "speaker";
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                return "bluetooth_a2dp";
            case AudioDeviceInfo.TYPE_BLE_HEADSET:
                /* G3: Disambiguate TYPE_BLE_HEADSET by audio_mode (2/3 -> hard-blocked SCO, 0 -> BLE media) */
                return (audioMode == AudioManager.MODE_IN_CALL
                        || audioMode == AudioManager.MODE_IN_COMMUNICATION)
                        ? "bluetooth_sco" : "bluetooth_ble";
            case AudioDeviceInfo.TYPE_BLE_SPEAKER:
            case AudioDeviceInfo.TYPE_BLE_BROADCAST:
                return "bluetooth_ble";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
            case AudioDeviceInfo.TYPE_TELEPHONY:
                return "bluetooth_sco";
            case AudioDeviceInfo.TYPE_USB_DEVICE:
            case AudioDeviceInfo.TYPE_USB_ACCESSORY:
            case AudioDeviceInfo.TYPE_USB_HEADSET:
                return "usb";
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                return "wired";
            case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE:
                return "earpiece";
            default:
                return "unknown";
        }
    }

    private static String inferIdleRoute(AudioManager audio, int audioMode) {
        try {
            AudioDeviceInfo[] outs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            if (outs == null || outs.length == 0) return "idle";
            boolean hasSpeaker = false;
            for (AudioDeviceInfo dev : outs) {
                int t = dev.getType();
                if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) return "bluetooth_a2dp";
                if (t == AudioDeviceInfo.TYPE_BLE_HEADSET || t == AudioDeviceInfo.TYPE_BLE_SPEAKER
                        || t == AudioDeviceInfo.TYPE_BLE_BROADCAST) {
                    return mapDeviceTypeToRoute(t, audioMode);
                }
                if (t == AudioDeviceInfo.TYPE_USB_HEADSET || t == AudioDeviceInfo.TYPE_USB_DEVICE
                        || t == AudioDeviceInfo.TYPE_USB_ACCESSORY) {
                    return "usb";
                }
                if (t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES) {
                    return "wired";
                }
                if (t == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || t == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE) {
                    hasSpeaker = true;
                }
            }
            return hasSpeaker ? "speaker" : "idle";
        } catch (Throwable ignored) {
            return "idle";
        }
    }

    static String normalizeBtCodec(String raw) {
        if (raw == null) return "";
        String u = raw.trim().toUpperCase(Locale.ROOT);
        if (u.contains("LC3")) return "LC3";
        if (u.contains("MIHC")) return "MIHC";
        if (u.contains("LHDC") && (u.contains("LL") || u.contains("LOW"))) return "LHDC_LL";
        if (u.contains("LHDC")) return "LHDC";
        if (u.contains("LDAC")) return "LDAC";
        if (u.contains("APTX") && u.contains("LL")) return "APTX_LL";
        if (u.contains("APTX") && u.contains("ADAPT")) return "APTX_ADAPTIVE";
        if (u.contains("APTX") && u.contains("HD")) return "APTX_HD";
        if (u.contains("APTX")) return "APTX";
        if (u.contains("AAC")) return "AAC";
        if (u.contains("SBC")) return "SBC";
        return "";
    }

    /**
     * Extracts the ACTUALLY NEGOTIATED Bluetooth A2DP codec from `dumpsys bluetooth_manager`.
     * NEVER matches bare `codecName:` (which hits host capability lists like LHDC_V3 first!).
     */
    static String parseBtCodecFromDump(String dump) {
        if (dump == null || dump.isEmpty()) return "";
        /* Priority 1: Authoritative negotiated stream header `Current Codec: AAC` */
        Matcher curM = PAT_BT_CURRENT_CODEC.matcher(dump);
        if (curM.find()) {
            String c = normalizeBtCodec(curM.group(1));
            if (!c.isEmpty()) return c;
        }
        /* Priority 2: Active A2dpStateMachine section `mCodecConfig: {codecName:AAC,...}` */
        String[] lines = dump.split("\n");
        boolean inActiveSm = false;
        String fallbackCfgCodec = "";
        for (String raw : lines) {
            String line = raw.trim();
            if (line.contains("A2dpStateMachine for")) {
                inActiveSm = line.contains("(Active)");
                continue;
            }
            if (inActiveSm && line.startsWith("===")) {
                inActiveSm = false;
                continue;
            }
            if (line.contains("codecsLocalCapabilities") || line.contains("codecsSelectableCapabilities")) {
                continue;
            }
            Matcher cfgM = PAT_BT_CODEC_CONFIG.matcher(line);
            if (cfgM.find()) {
                String c = normalizeBtCodec(cfgM.group(1));
                if (!c.isEmpty()) {
                    if (inActiveSm) return c;
                    if (fallbackCfgCodec.isEmpty()) fallbackCfgCodec = c;
                }
            }
        }
        return fallbackCfgCodec;
    }

    static String parseBtActiveDeviceFromDump(String dump) {
        if (dump == null || dump.isEmpty()) return "";
        Matcher dm = PAT_BT_ACTIVE_DEV.matcher(dump);
        while (dm.find()) {
            String candidate = dm.group(1).trim();
            if (candidate.isEmpty() || "null".equalsIgnoreCase(candidate)
                    || "none".equalsIgnoreCase(candidate)
                    || PAT_MAC_ONLY.matcher(candidate).matches()) {
                continue;
            }
            return candidate;
        }
        return "";
    }

    private static boolean isBtRoute(String route) {
        return "bluetooth_a2dp".equals(route) || "bluetooth_ble".equals(route);
    }

    static String effectiveBtCodecForRoute(String route, String codec) {
        return (isBtRoute(route) && codec != null) ? codec : "";
    }

    static boolean effectiveUsbDirectForRoute(String route, boolean usbDirect) {
        return "usb".equals(route) && usbDirect;
    }

    private static boolean isConcreteMediaRoute(String route) {
        return "speaker".equals(route) || "bluetooth_a2dp".equals(route)
                || "bluetooth_ble".equals(route) || "usb".equals(route) || "wired".equals(route);
    }

    private static String cleanDeviceProductName(AudioDeviceInfo adi) {
        if (adi == null) return "";
        try {
            CharSequence pn = adi.getProductName();
            if (pn == null) return "";
            String s = pn.toString().trim();
            if (s.isEmpty() || "null".equalsIgnoreCase(s)) return "";
            return s;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String findConnectedDeviceProductName(AudioManager audio, String route) {
        if (audio == null || route == null) return "";
        try {
            AudioDeviceInfo[] outs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            if (outs == null) return "";
            for (AudioDeviceInfo dev : outs) {
                if (dev == null) continue;
                int t = dev.getType();
                boolean match = false;
                if ("bluetooth_a2dp".equals(route) && t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) {
                    match = true;
                } else if ("bluetooth_ble".equals(route)
                        && (t == AudioDeviceInfo.TYPE_BLE_HEADSET
                        || t == AudioDeviceInfo.TYPE_BLE_SPEAKER
                        || t == AudioDeviceInfo.TYPE_BLE_BROADCAST)) {
                    match = true;
                } else if ("usb".equals(route)
                        && (t == AudioDeviceInfo.TYPE_USB_HEADSET
                        || t == AudioDeviceInfo.TYPE_USB_DEVICE
                        || t == AudioDeviceInfo.TYPE_USB_ACCESSORY)) {
                    match = true;
                }
                if (match) {
                    String name = cleanDeviceProductName(dev);
                    if (!name.isEmpty()) return name;
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static boolean isRoutePhysicallyConnected(AudioManager audio, String route, int audioMode) {
        if (audio == null || !isConcreteMediaRoute(route)) return false;
        try {
            AudioDeviceInfo[] outs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            if (outs == null) return false;
            for (AudioDeviceInfo dev : outs) {
                if (dev != null && route.equals(mapDeviceTypeToRoute(dev.getType(), audioMode))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static AudioDeviceInfo resolveStreamDeviceInfo(AudioPlaybackConfiguration cfg,
                                                           Method fGetDevices,
                                                           Method fGetDevice) {
        if (fGetDevices != null) {
            try {
                Object listObj = fGetDevices.invoke(cfg);
                if (listObj instanceof List<?>) {
                    for (Object item : (List<?>) listObj) {
                        if (item instanceof AudioDeviceInfo) {
                            return (AudioDeviceInfo) item;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (fGetDevice != null) {
            try {
                Object devObj = fGetDevice.invoke(cfg);
                if (devObj instanceof AudioDeviceInfo) {
                    return (AudioDeviceInfo) devObj;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    static final class BtMetadata {
        volatile String codec = "";
        volatile String deviceName = "";
        volatile BluetoothA2dp a2dpProxy = null;
        private long lastQueryMs = 0L;
        private final AtomicLong queryEpoch = new AtomicLong(0L);

        long beginQueryEpoch() {
            return queryEpoch.incrementAndGet();
        }

        void resetForNonBtRoute() {
            queryEpoch.incrementAndGet();
            codec = "";
            deviceName = "";
            lastQueryMs = 0L;
        }

        boolean applyAsyncResult(long expectedEpoch, String foundCodec, String foundName) {
            if (queryEpoch.get() != expectedEpoch) {
                return false;
            }
            String nextCodec = (foundCodec != null) ? foundCodec : "";
            String nextName = (foundName != null) ? foundName : "";
            boolean changed = !nextCodec.equals(codec) || !nextName.equals(deviceName);
            codec = nextCodec;
            deviceName = nextName;
            return changed;
        }

        @SuppressWarnings("deprecation")
        void initProxy(Context ctx) {
            try {
                BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                if (adapter == null) return;
                adapter.getProfileProxy(ctx, new BluetoothProfile.ServiceListener() {
                    @Override
                    public void onServiceConnected(int profile, BluetoothProfile proxy) {
                        if (profile == BluetoothProfile.A2DP && proxy instanceof BluetoothA2dp) {
                            a2dpProxy = (BluetoothA2dp) proxy;
                        }
                    }
                    @Override
                    public void onServiceDisconnected(int profile) {
                        if (profile == BluetoothProfile.A2DP) {
                            a2dpProxy = null;
                        }
                    }
                }, BluetoothProfile.A2DP);
            } catch (Throwable ignored) {
            }
        }

        @SuppressWarnings("deprecation")
        void closeProxy() {
            try {
                BluetoothA2dp proxy = a2dpProxy;
                a2dpProxy = null;
                if (proxy != null) {
                    BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                    if (adapter != null) {
                        adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy);
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        void refreshAsync(Handler bgHandler, String route, Runnable onUpdated) {
            if (!isBtRoute(route)) {
                resetForNonBtRoute();
                return;
            }
            if ("bluetooth_ble".equals(route)) {
                codec = "LC3";
            }
            long now = SystemClock.elapsedRealtime();
            if (lastQueryMs != 0L && now - lastQueryMs < 1500L) return;
            lastQueryMs = now;
            final long myEpoch = beginQueryEpoch();

            bgHandler.post(() -> {
                if (queryEpoch.get() != myEpoch) return;
                String foundCodec = "bluetooth_ble".equals(route) ? "LC3" : "";
                String foundName = "";
                try {
                    BluetoothA2dp proxy = a2dpProxy;
                    if (proxy != null) {
                        Method mGetActive = BluetoothA2dp.class.getMethod("getActiveDevice");
                        Object devObj = mGetActive.invoke(proxy);
                        if (devObj instanceof BluetoothDevice) {
                            BluetoothDevice dev = (BluetoothDevice) devObj;
                            try {
                                String n = dev.getName();
                                if (n != null) foundName = n.trim();
                            } catch (Throwable ignored) {}
                            try {
                                Method mStatus = BluetoothA2dp.class.getMethod("getCodecStatus", BluetoothDevice.class);
                                Object cs = mStatus.invoke(proxy, dev);
                                if (cs != null) {
                                    Object cfg = cs.getClass().getMethod("getCodecConfig").invoke(cs);
                                    if (cfg != null) {
                                        foundCodec = normalizeBtCodec(cfg.toString());
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                } catch (Throwable ignored) {
                }

                if (queryEpoch.get() != myEpoch) return;
                if (foundCodec.isEmpty() || foundName.isEmpty()) {
                    String dump = NativeEvidenceLease.runBoundedCommand(
                            BT_DUMP_TIMEOUT_MS, BT_DUMP_MAX_BYTES,
                            "/system/bin/dumpsys", "bluetooth_manager");
                    if (dump != null) {
                        if (foundCodec.isEmpty()) {
                            foundCodec = parseBtCodecFromDump(dump);
                        }
                        if (foundName.isEmpty()) {
                            foundName = parseBtActiveDeviceFromDump(dump);
                        }
                    }
                }

                if (applyAsyncResult(myEpoch, foundCodec, foundName) && onUpdated != null) {
                    onUpdated.run();
                }
            });
        }
    }

    private static final class SnapshotState {
        String lastKey = null;
        boolean hapticEnabled = false;
        long lastHapticCheckMs = 0L;
        volatile boolean vibratorActive = false;
        volatile boolean bgMode = false;
        volatile boolean usbHiresDirect = false;
        volatile String usbDeviceName = "";
        volatile int foregroundUid = -1;
        String lastResolvedRoute = null;
        int pendingRetryStep = 0;
        boolean pendingRetryScheduled = false;
        long lastUsbProbeMs = 0L;
        final AtomicLong usbProbeEpoch = new AtomicLong(0L);
        final Map<Integer, String> uidPkgCache = new HashMap<>();
        final NativeEvidenceLease nativeLease = new NativeEvidenceLease();
    }

    private static String resolvePackageForUid(Context ctx, SnapshotState state, int uid) {
        if (uid < 0) return "";
        String cached = state.uidPkgCache.get(uid);
        if (cached != null) return cached;
        String resolved = "";
        try {
            PackageManager pm = ctx.getPackageManager();
            if (pm != null) {
                String[] pkgs = pm.getPackagesForUid(uid);
                if (pkgs != null && pkgs.length > 0 && pkgs[0] != null) {
                    resolved = pkgs[0];
                }
            }
        } catch (Throwable ignored) {
        }
        if (state.uidPkgCache.size() > 512) state.uidPkgCache.clear();
        if (!resolved.isEmpty()) state.uidPkgCache.put(uid, resolved);
        return resolved;
    }

    private static int queryForegroundUid() {
        try {
            Class<?> atmCls = Class.forName("android.app.ActivityTaskManager");
            Object svc = atmCls.getMethod("getService").invoke(null);
            if (svc == null) return -1;
            Object info = svc.getClass().getMethod("getFocusedRootTaskInfo").invoke(svc);
            if (info == null) return -1;
            Object topActivity = info.getClass().getField("topActivity").get(info);
            if (topActivity == null) return -1;
            /* Also try topActivityInfo.applicationInfo.uid if present */
            try {
                Object ai = info.getClass().getField("topActivityInfo").get(info);
                if (ai != null) {
                    Object appInfo = ai.getClass().getField("applicationInfo").get(ai);
                    if (appInfo != null) {
                        return appInfo.getClass().getField("uid").getInt(appInfo);
                    }
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static boolean isThreadBlockUsbHiResDirect(boolean inBlock, boolean isUsb,
                                                       boolean standbyNo, int activeTracks,
                                                       boolean isDirectOrBitPerfect) {
        return inBlock && isUsb && standbyNo && activeTracks != 0 && isDirectOrBitPerfect;
    }

    /**
     * Strictly per-thread AudioFlinger parser for active exclusive USB Hi-Res Direct / Bit-Perfect output.
     * Ignores historical dump lines (indented / prefixed with `- `) and unrelated threads!
     */
    static boolean parseUsbHiResDirectFromFlinger(String dump) {
        if (dump == null || dump.isEmpty()) return false;
        boolean inBlock = false;
        boolean isUsb = false;
        boolean standbyNo = false;
        int activeTracks = -1;
        boolean isDirectOrBitPerfect = false;

        String[] lines = dump.split("\n");
        for (String rawLine : lines) {
            String raw = rawLine.endsWith("\r") ? rawLine.substring(0, rawLine.length() - 1) : rawLine;
            if (raw.isEmpty()) continue;

            char first = raw.charAt(0);
            if (first != ' ' && first != '\t') {
                if (isThreadBlockUsbHiResDirect(inBlock, isUsb, standbyNo, activeTracks, isDirectOrBitPerfect)) {
                    return true;
                }
                if (raw.startsWith("Output thread ")) {
                    inBlock = true;
                    isUsb = false;
                    standbyNo = false;
                    activeTracks = -1;
                    isDirectOrBitPerfect = raw.contains("(DIRECT)") || raw.contains("(BIT_PERFECT)");
                } else {
                    inBlock = false;
                }
                continue;
            }
            if (!inBlock) continue;

            String line = raw.trim();
            if (line.startsWith("Standby:")) {
                standbyNo = line.contains("no");
            } else if (line.startsWith("Output device")) {
                if (line.contains("AUDIO_DEVICE_OUT_USB") || line.contains("USB_HEADSET")
                        || line.contains("USB_DEVICE") || line.contains("USB_ACCESSORY")) {
                    isUsb = true;
                }
            } else if (line.contains("Tracks of which")) {
                Matcher tm = PAT_ACTIVE_TRACKS.matcher(line);
                if (tm.find()) {
                    try {
                        activeTracks = Integer.parseInt(tm.group(1));
                    } catch (NumberFormatException ignored) {
                    }
                }
            } else if (line.contains("BitPerfect=true")
                    || line.contains("MIXER_BEHAVIOR_BIT_PERFECT")
                    || line.contains("AUDIO_OUTPUT_FLAG_BIT_PERFECT")
                    || (line.contains("AUDIO_OUTPUT_FLAG_DIRECT")
                        && !line.contains("AUDIO_OUTPUT_FLAG_COMPRESS_OFFLOAD"))) {
                isDirectOrBitPerfect = true;
            }
        }
        return isThreadBlockUsbHiResDirect(inBlock, isUsb, standbyNo, activeTracks, isDirectOrBitPerfect);
    }

    private static void probeUsbHiResAsync(Handler bgHandler, SnapshotState state, Runnable onUpdated) {
        long now = SystemClock.elapsedRealtime();
        if (state.lastUsbProbeMs != 0L && now - state.lastUsbProbeMs < 1500L) return;
        state.lastUsbProbeMs = now;
        final long myEpoch = state.usbProbeEpoch.incrementAndGet();
        bgHandler.post(() -> {
            if (state.usbProbeEpoch.get() != myEpoch) return;
            String dump = NativeEvidenceLease.runBoundedCommand("/system/bin/dumpsys", "-t", "1", "media.audio_flinger");
            if (state.usbProbeEpoch.get() != myEpoch) return;
            boolean direct = parseUsbHiResDirectFromFlinger(dump);
            if (state.usbProbeEpoch.get() == myEpoch && direct != state.usbHiresDirect) {
                state.usbHiresDirect = direct;
                if (onUpdated != null) onUpdated.run();
            }
        });
    }

    private static synchronized void emitStdoutLine(String line) {
        if (line == null) return;
        System.out.println(line);
        System.out.flush();
    }

    private static Set<Integer> parseUidCsv(String csv) {
        LinkedHashSet<Integer> out = new LinkedHashSet<>();
        if (csv == null || csv.trim().isEmpty()) return out;
        for (String tok : csv.trim().split(",")) {
            try {
                int u = Integer.parseInt(tok.trim());
                if (u >= 10000) out.add(u);
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    private static final class PlaybackReflection {
        final Method isActive;
        final Method getDevices;
        final Method getDevice;
        final Method getAllFlags;
        final Method getDevicesForAttrs;
        final Method getUid;
        final Method getPiid;
        final Method getSession;

        private PlaybackReflection(
                Method isActive, Method getDevices, Method getDevice,
                Method getAllFlags, Method getDevicesForAttrs,
                Method getUid, Method getPiid, Method getSession) {
            this.isActive = isActive;
            this.getDevices = getDevices;
            this.getDevice = getDevice;
            this.getAllFlags = getAllFlags;
            this.getDevicesForAttrs = getDevicesForAttrs;
            this.getUid = getUid;
            this.getPiid = getPiid;
            this.getSession = getSession;
        }

        static PlaybackReflection resolve() {
            Method isActive = null, getDevices = null, getDevice = null;
            Method getAllFlags = null, getDevicesForAttrs = null;
            Method getUid = null, getPiid = null, getSession = null;
            try { isActive = AudioPlaybackConfiguration.class.getMethod("isActive"); } catch (Throwable ignored) {}
            try { getDevices = AudioPlaybackConfiguration.class.getMethod("getAudioDeviceInfos"); } catch (Throwable ignored) {}
            try { getDevice = AudioPlaybackConfiguration.class.getMethod("getAudioDeviceInfo"); } catch (Throwable ignored) {}
            try { getAllFlags = AudioAttributes.class.getMethod("getAllFlags"); } catch (Throwable ignored) {}
            try { getDevicesForAttrs = AudioManager.class.getMethod("getDevicesForAttributes", AudioAttributes.class); } catch (Throwable ignored) {}
            try { getUid = AudioPlaybackConfiguration.class.getMethod("getClientUid"); } catch (Throwable ignored) {}
            try { getPiid = AudioPlaybackConfiguration.class.getMethod("getPlayerInterfaceId"); } catch (Throwable ignored) {}
            try { getSession = AudioPlaybackConfiguration.class.getMethod("getSessionId"); } catch (Throwable ignored) {}
            return new PlaybackReflection(isActive, getDevices, getDevice, getAllFlags,
                    getDevicesForAttrs, getUid, getPiid, getSession);
        }
    }

    private static final class PlaybackPollResult {
        int audioMode = 0;
        int muteHapticIgnored = 0;
        boolean routePending = false;
        boolean sawUnboundStream = false;
        String activeRoute = null;
        String btProductName = "";
        String usbName = "";
        Set<Integer> distinctMediaUids = new LinkedHashSet<>();
        final Set<Integer> activePiids = new HashSet<>();
        List<JSONObject> streamObjs = new ArrayList<>();
    }

    private static PlaybackPollResult pollActivePlaybackAndRoutes(
            Context ctx,
            AudioManager audio,
            Handler handler,
            PlaybackReflection refl,
            SnapshotState snapState,
            AudioAttributes defaultMediaAttrs,
            Runnable[] scheduleRef) {
        PlaybackPollResult out = new PlaybackPollResult();
        try { out.audioMode = audio.getMode(); } catch (Throwable ignored) {}

        int fgUid = queryForegroundUid();
        if (fgUid >= 0) snapState.foregroundUid = fgUid;

        List<AudioPlaybackConfiguration> configs = null;
        try { configs = audio.getActivePlaybackConfigurations(); } catch (Throwable ignored) {}

        int volIdx = 0;
        try { volIdx = audio.getStreamVolume(AudioManager.STREAM_MUSIC); } catch (Throwable ignored) {}

        if (configs != null) {
            for (AudioPlaybackConfiguration cfg : configs) {
                if (cfg == null) continue;
                boolean active = true;
                if (refl.isActive != null) {
                    try {
                        Object res = refl.isActive.invoke(cfg);
                        if (res instanceof Boolean) active = (Boolean) res;
                    } catch (Throwable ignored) {}
                }
                if (!active) continue;

                int uid = -1;
                if (refl.getUid != null) {
                    try { uid = (Integer) refl.getUid.invoke(cfg); } catch (Throwable ignored) {}
                }
                AudioAttributes attrs = cfg.getAudioAttributes();
                int usage = (attrs != null) ? attrs.getUsage() : AudioAttributes.USAGE_UNKNOWN;
                int flags = (attrs != null) ? attrs.getFlags() : 0;
                int allFlags = flags;
                if (attrs != null && refl.getAllFlags != null) {
                    try {
                        Object af = refl.getAllFlags.invoke(attrs);
                        if (af instanceof Integer) allFlags = (Integer) af;
                    } catch (Throwable ignored) {}
                }
                int capturePolicy = 1;
                try {
                    if (attrs != null) capturePolicy = attrs.getAllowedCapturePolicy();
                } catch (Throwable ignored) {}

                if (!isMediaOrGameUsage(usage, uid)) continue;

                if ((allFlags & FLAG_MUTE_HAPTIC) != 0) {
                    out.muteHapticIgnored++;
                }
                boolean captureAllowed = (capturePolicy != ALLOW_CAPTURE_BY_NONE)
                        && ((allFlags & FLAG_NO_SYSTEM_CAPTURE) == 0);

                int piid = 0;
                int session = 0;
                if (refl.getPiid != null) {
                    try { piid = (Integer) refl.getPiid.invoke(cfg); } catch (Throwable ignored) {}
                }
                if (refl.getSession != null) {
                    try { session = (Integer) refl.getSession.invoke(cfg); } catch (Throwable ignored) {}
                }

                String devRoute = "";
                double gainDb = 0.0;
                AudioDeviceInfo adi = resolveStreamDeviceInfo(cfg, refl.getDevices, refl.getDevice);
                boolean boundDirectly = (adi != null);
                if (adi == null) {
                    out.sawUnboundStream = true;
                    /* Transient seek/resume device == null: resolve via @SystemApi getDevicesForAttributes */
                    if (refl.getDevicesForAttrs != null) {
                        try {
                            Object attrObj = refl.getDevicesForAttrs.invoke(audio,
                                    attrs != null ? attrs : defaultMediaAttrs);
                            if (attrObj instanceof List<?>) {
                                List<?> attrDevs = (List<?>) attrObj;
                                if (attrDevs.size() == 1 && attrDevs.get(0) instanceof AudioDeviceInfo) {
                                    AudioDeviceInfo cand = (AudioDeviceInfo) attrDevs.get(0);
                                    String candRoute = mapDeviceTypeToRoute(cand.getType(), out.audioMode);
                                    if (isConcreteMediaRoute(candRoute)) {
                                        adi = cand;
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }

                if (adi != null) {
                    devRoute = mapDeviceTypeToRoute(adi.getType(), out.audioMode);
                    if (out.activeRoute == null) out.activeRoute = devRoute;
                    if (boundDirectly && isConcreteMediaRoute(devRoute)) {
                        snapState.lastResolvedRoute = devRoute;
                    }
                    if (isBtRoute(devRoute) && out.btProductName.isEmpty()) {
                        out.btProductName = cleanDeviceProductName(adi);
                    }
                    if ("usb".equals(devRoute) && out.usbName.isEmpty()) {
                        out.usbName = cleanDeviceProductName(adi);
                    }
                    try {
                        float db = audio.getStreamVolumeDb(AudioManager.STREAM_MUSIC, volIdx, adi.getType());
                        if (Float.isFinite(db)) gainDb = db;
                    } catch (Throwable ignored) {}
                } else if (out.audioMode == AudioManager.MODE_NORMAL
                        && snapState.lastResolvedRoute != null
                        && isRoutePhysicallyConnected(audio, snapState.lastResolvedRoute, out.audioMode)) {
                    devRoute = snapState.lastResolvedRoute;
                    if (out.activeRoute == null) out.activeRoute = devRoute;
                } else {
                    /* G3: Truly unresolved route -> ROUTE_DISCOVERY_PENDING + bounded retry */
                    out.routePending = true;
                }

                if (uid >= 0) out.distinctMediaUids.add(uid);
                if (piid > 0) out.activePiids.add(piid);

                JSONObject so = new JSONObject();
                try {
                    so.put("uid", uid);
                    so.put("package", resolvePackageForUid(ctx, snapState, uid));
                    so.put("piid", piid);
                    so.put("session", session);
                    so.put("usage", usage);
                    so.put("flags", allFlags);
                    so.put("active", true);
                    so.put("foreground", uid >= 0 && uid == snapState.foregroundUid);
                    so.put("route", devRoute.isEmpty() ? (out.activeRoute == null ? "pending" : out.activeRoute) : devRoute);
                    so.put("capture_allowed", captureAllowed);
                    so.put("gain_db", Math.round(gainDb * 10.0) / 10.0);
                } catch (Throwable ignored) {}
                out.streamObjs.add(so);
            }
        }

        /* G3: B15 NativeEvidenceLease (ONLY when bg==off && mode==0 && >=2 active UIDs) */
        if (!snapState.bgMode && out.audioMode == AudioManager.MODE_NORMAL && out.distinctMediaUids.size() >= 2) {
            Set<Integer> nativeActive = snapState.nativeLease.queryActiveMediaUids();
            if (nativeActive != null && nativeActive.size() == 1) {
                /* Filter lingering stale paused stream from framework callback! */
                List<JSONObject> filtered = new ArrayList<>();
                Set<Integer> nextUids = new LinkedHashSet<>();
                for (JSONObject so : out.streamObjs) {
                    int u = so.optInt("uid", -1);
                    if (nativeActive.contains(u)) {
                        filtered.add(so);
                        nextUids.add(u);
                    }
                }
                if (!filtered.isEmpty()) {
                    out.streamObjs = filtered;
                    out.distinctMediaUids = nextUids;
                    snapState.nativeLease.reset();
                }
            } else {
                long nextMs = snapState.nativeLease.nextRecheckDelayMs();
                if (nextMs > 0) {
                    handler.postDelayed(() -> {
                        if (scheduleRef[0] != null) scheduleRef[0].run();
                    }, nextMs);
                }
            }
        } else {
            snapState.nativeLease.reset();
        }
        return out;
    }

    private static void emitWatchEventLine(
            Context ctx,
            AudioManager audio,
            Handler handler,
            Handler bgHandler,
            PlaybackReflection refl,
            SnapshotState snapState,
            BtMetadata btMeta,
            PreMixCaptureEngine captureEngine,
            AudioAttributes defaultMediaAttrs,
            AtomicBoolean emitPending,
            AtomicBoolean hapticDirty,
            AtomicBoolean obsActive,
            CountDownLatch stopLatch,
            Runnable[] scheduleRef,
            Runnable[] pendingRetryRef) {
        emitPending.set(false);
        boolean needHaptic = hapticDirty.getAndSet(false);
        if (!needHaptic && !obsActive.get()) {
            long age = SystemClock.elapsedRealtime() - snapState.lastHapticCheckMs;
            if (age >= FALLBACK_SETTING_TTL_MS) needHaptic = true;
        }
        if (needHaptic) {
            snapState.hapticEnabled = queryHapticMediaEnabled(ctx);
            snapState.lastHapticCheckMs = SystemClock.elapsedRealtime();
        }

        PlaybackPollResult poll = pollActivePlaybackAndRoutes(
                ctx, audio, handler, refl, snapState, defaultMediaAttrs, scheduleRef);

        int activePlayers = poll.streamObjs.size();
        boolean playing = activePlayers > 0;
        String activeRoute = poll.activeRoute;
        if (activeRoute == null) {
            activeRoute = playing && poll.routePending ? "pending" : inferIdleRoute(audio, poll.audioMode);
        }

        /* Bounded one-shot re-poll when an active stream lacks direct AudioDeviceInfo (zero steady-state polling) */
        if (playing && poll.sawUnboundStream) {
            if (!snapState.pendingRetryScheduled
                    && snapState.pendingRetryStep < ROUTE_PENDING_RETRY_MS.length
                    && pendingRetryRef[0] != null) {
                long delayMs = ROUTE_PENDING_RETRY_MS[snapState.pendingRetryStep++];
                snapState.pendingRetryScheduled = true;
                handler.postDelayed(pendingRetryRef[0], delayMs);
            }
        } else {
            if (pendingRetryRef[0] != null) {
                handler.removeCallbacks(pendingRetryRef[0]);
            }
            snapState.pendingRetryScheduled = false;
            snapState.pendingRetryStep = 0;
        }

        btMeta.refreshAsync(bgHandler, activeRoute, scheduleRef[0]);
        String resolvedBtCodec = effectiveBtCodecForRoute(activeRoute, btMeta.codec);
        String resolvedBtDevice = "";
        if (isBtRoute(activeRoute)) {
            resolvedBtDevice = !poll.btProductName.isEmpty()
                    ? poll.btProductName
                    : findConnectedDeviceProductName(audio, activeRoute);
            if (resolvedBtDevice.isEmpty()) {
                resolvedBtDevice = btMeta.deviceName;
            }
        }
        if ("usb".equals(activeRoute)) {
            snapState.usbDeviceName = !poll.usbName.isEmpty()
                    ? poll.usbName
                    : findConnectedDeviceProductName(audio, "usb");
            probeUsbHiResAsync(bgHandler, snapState, scheduleRef[0]);
        } else {
            snapState.usbProbeEpoch.incrementAndGet();
            snapState.lastUsbProbeMs = 0L;
            snapState.usbDeviceName = "";
            snapState.usbHiresDirect = false;
        }
        boolean resolvedUsbDirect = effectiveUsbDirectForRoute(activeRoute, snapState.usbHiresDirect);

        /* Feed PreMixCaptureEngine's MediaSourceEpoch strictly from callback/snapshot */
        if (captureEngine != null) {
            captureEngine.onPlaybackObservation(poll.activePiids, isBtRoute(activeRoute), playing);
        }

        StringBuilder keySb = new StringBuilder(128);
        keySb.append(activeRoute).append('|').append(poll.audioMode).append('|')
                .append(playing).append('|').append(activePlayers).append('|')
                .append(snapState.hapticEnabled).append('|').append(snapState.vibratorActive).append('|')
                .append(resolvedBtCodec).append('|').append(resolvedBtDevice).append('|')
                .append(snapState.usbDeviceName).append('|').append(resolvedUsbDirect).append('|')
                .append(poll.routePending).append('|').append(snapState.foregroundUid);
        for (JSONObject so : poll.streamObjs) {
            keySb.append(';').append(so.optInt("uid")).append(':')
                    .append(so.optInt("piid")).append(':').append(so.optString("route"));
        }
        String key = keySb.toString();
        boolean first = (snapState.lastKey == null);
        if (!first && key.equals(snapState.lastKey)) {
            return;
        }
        snapState.lastKey = key;

        JSONObject obj = new JSONObject();
        try {
            obj.put("event", "playback");
            obj.put("route", activeRoute);
            obj.put("route_pending", poll.routePending);
            obj.put("audio_mode", poll.audioMode);
            obj.put("playing", playing);
            obj.put("active_players", activePlayers);
            obj.put("foreground_uid", snapState.foregroundUid);
            obj.put("vibrator_active", snapState.vibratorActive);
            obj.put("bt_codec", resolvedBtCodec);
            obj.put("bt_device", resolvedBtDevice);
            obj.put("usb_device", snapState.usbDeviceName);
            obj.put("usb_hires_direct", resolvedUsbDirect);
            obj.put("mute_haptic_ignored_count", poll.muteHapticIgnored);
            obj.put("observed_at_ms", System.currentTimeMillis());
            obj.put("haptic_media_enabled", snapState.hapticEnabled);
            JSONArray arr = new JSONArray();
            for (JSONObject so : poll.streamObjs) arr.put(so);
            obj.put("streams", arr);
        } catch (Throwable ignored) {
        }
        emitStdoutLine(obj.toString());
        if (System.out.checkError()) {
            stopLatch.countDown();
        }
    }

    private static void handlePreMixCaptureTransition(
            String rawLine,
            Context ctx,
            AudioManager audio,
            Handler handler,
            SnapshotState snapState,
            AtomicBoolean hapticDirty,
            PreMixCaptureEngine captureEngine,
            Runnable emitTask) {
        String line = rawLine.trim();
        if (line.isEmpty()) return;
        String[] parts = line.split("\\s+");
        String cmd = parts[0];
        if ("trigger".equals(cmd)) {
            handler.post(() -> {
                boolean enabled = queryHapticMediaEnabled(ctx);
                snapState.hapticEnabled = enabled;
                snapState.lastHapticCheckMs = SystemClock.elapsedRealtime();
                hapticDirty.set(false);
                if (enabled) applyMediaHapticTrigger(audio);
                snapState.lastKey = null;
                emitTask.run();
            });
        } else if ("bg_mode".equals(cmd) && parts.length >= 2) {
            snapState.bgMode = "1".equals(parts[1]) || "true".equalsIgnoreCase(parts[1]);
        } else if ("capture_start".equals(cmd) && parts.length >= 3 && captureEngine != null) {
            long gen = Long.parseLong(parts[1]);
            Set<Integer> uids = parseUidCsv(parts[2]);
            captureEngine.startCapture(gen, uids);
        } else if ("capture_scope".equals(cmd) && parts.length >= 3 && captureEngine != null) {
            long gen = Long.parseLong(parts[1]);
            Set<Integer> uids = parseUidCsv(parts[2]);
            captureEngine.requestScopeUpdate(gen, uids);
        } else if ("scope_ack".equals(cmd) && parts.length >= 2 && captureEngine != null) {
            long gen = Long.parseLong(parts[1]);
            captureEngine.onScopeAck(gen);
        } else if ("capture_rearm".equals(cmd) && captureEngine != null) {
            captureEngine.requestRearm();
        } else if ("capture_stop".equals(cmd) && captureEngine != null) {
            captureEngine.stopCapture();
        }
    }

    @SuppressWarnings("deprecation")
    private static void runWatch(boolean stdinCtl, int pcmFd) throws Exception {
        if (!waitForAudioServiceReady(BOOT_READY_MAX_WAIT_MS)) {
            return;
        }
        final Context ctx = obtainSystemContext();
        final AudioManager[] audioRef = new AudioManager[1];
        waitForServiceReady(
                () -> {
                    AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                    if (am != null) {
                        audioRef[0] = am;
                        return true;
                    }
                    return false;
                },
                null,
                3000L,
                CALLBACK_ATTACH_BACKOFF_MS,
                Thread::sleep
        );
        final AudioManager audio = audioRef[0];
        if (audio == null) {
            return;
        }

        final PlaybackReflection refl = PlaybackReflection.resolve();
        final HandlerThread worker = new HandlerThread("a2h-watch");
        worker.start();
        final Handler handler = new Handler(worker.getLooper());

        final HandlerThread bgThread = new HandlerThread("a2h-meta-bg");
        bgThread.start();
        final Handler bgHandler = new Handler(bgThread.getLooper());

        final CountDownLatch stopLatch = new CountDownLatch(1);
        final AtomicBoolean emitPending = new AtomicBoolean(false);
        final AtomicBoolean hapticDirty = new AtomicBoolean(true);
        final AtomicBoolean obsActive = new AtomicBoolean(false);
        final SnapshotState snapState = new SnapshotState();
        final BtMetadata btMeta = new BtMetadata();
        btMeta.initProxy(ctx);

        final A2fpPipeWriter pipeWriter = (pcmFd >= 0) ? new A2fpPipeWriter(pcmFd) : null;
        final PreMixCaptureEngine captureEngine = (pipeWriter != null)
                ? new PreMixCaptureEngine(ctx, audio, pipeWriter, AudioWatchEvents::emitStdoutLine)
                : null;

        final Runnable[] scheduleRef = new Runnable[1];
        final Runnable[] pendingRetryRef = new Runnable[1];
        final AudioAttributes defaultMediaAttrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .build();

        final Runnable emitTask = () -> emitWatchEventLine(
                ctx, audio, handler, bgHandler, refl, snapState, btMeta, captureEngine,
                defaultMediaAttrs, emitPending, hapticDirty, obsActive, stopLatch,
                scheduleRef, pendingRetryRef);

        final Runnable scheduleDebounced = () -> {
            if (emitPending.compareAndSet(false, true)) {
                handler.postDelayed(emitTask, DEBOUNCE_MS);
            }
        };
        scheduleRef[0] = scheduleDebounced;
        pendingRetryRef[0] = () -> {
            snapState.pendingRetryScheduled = false;
            emitTask.run();
        };

        /* Audio service binder death -> clean exit for supervisor respawn */
        IBinder audioBinder = getAliveServiceBinder("audio");
        IBinder.DeathRecipient deathRecipient = null;
        if (audioBinder != null) {
            try {
                deathRecipient = stopLatch::countDown;
                audioBinder.linkToDeath(deathRecipient, 0);
            } catch (Throwable ignored) {
                /* AudioService restarted mid-attach -> clean exit for single re-attach */
                stopLatch.countDown();
                audioBinder = null;
                deathRecipient = null;
            }
        }

        AudioManager.AudioPlaybackCallback pbCb = new AudioManager.AudioPlaybackCallback() {
            @Override
            public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                scheduleDebounced.run();
            }
        };

        AudioManager.OnModeChangedListener modeCb = mode -> scheduleDebounced.run();

        AudioDeviceCallback devCb = new AudioDeviceCallback() {
            @Override
            public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
                scheduleDebounced.run();
            }
            @Override
            public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
                scheduleDebounced.run();
            }
        };

        /* System UI VibratorStateListener */
        Vibrator vibrator = null;
        Object vibeListener = null;
        try {
            vibrator = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator != null) {
                Class<?> vlCls = Class.forName("android.os.Vibrator$OnVibratorStateChangedListener");
                vibeListener = java.lang.reflect.Proxy.newProxyInstance(
                        vlCls.getClassLoader(), new Class<?>[]{vlCls},
                        (proxy, method, mArgs) -> {
                            if ("onVibratorStateChanged".equals(method.getName())
                                    && mArgs != null && mArgs.length == 1 && mArgs[0] instanceof Boolean) {
                                snapState.vibratorActive = (Boolean) mArgs[0];
                                scheduleDebounced.run();
                            }
                            return null;
                        });
                Vibrator.class.getMethod("addVibratorStateListener", java.util.concurrent.Executor.class, vlCls)
                        .invoke(vibrator, (java.util.concurrent.Executor) handler::post, vibeListener);
            }
        } catch (Throwable ignored) {
            vibeListener = null;
        }

        FileObserver settingsFileObs = null;
        try {
            settingsFileObs = new FileObserver(new File("/data/system/users/0"),
                    FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE) {
                @Override
                public void onEvent(int event, String path) {
                    if ("settings_system.xml".equals(path)) {
                        hapticDirty.set(true);
                        scheduleDebounced.run();
                    }
                }
            };
        } catch (Throwable ignored) {
            settingsFileObs = null;
        }

        /* Blocking stdin control pipe from a2hd (EOF -> instant clean shutdown, zero orphans!) */
        if (stdinCtl) {
            Thread ctlThread = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                    String rawLine;
                    while ((rawLine = br.readLine()) != null) {
                        try {
                            handlePreMixCaptureTransition(
                                    rawLine, ctx, audio, handler, snapState,
                                    hapticDirty, captureEngine, emitTask);
                        } catch (Throwable cmdErr) {
                            cmdErr.printStackTrace(System.err);
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    stopLatch.countDown();
                }
            }, "a2h-stdin-ctl");
            ctlThread.setDaemon(true);
            ctlThread.start();
        }

        boolean pbRegistered = false;
        boolean modeRegistered = false;
        boolean devRegistered = false;
        boolean obsRegistered = false;
        try {
            if (stopLatch.getCount() > 0) {
                int maxAttachAttempts = CALLBACK_ATTACH_BACKOFF_MS.length + 1;
                Throwable lastAttachErr = null;
                for (int attempt = 0; attempt < maxAttachAttempts && stopLatch.getCount() > 0; attempt++) {
                    try {
                        audio.registerAudioPlaybackCallback(pbCb, handler);
                        pbRegistered = true;
                        audio.addOnModeChangedListener(handler::post, modeCb);
                        modeRegistered = true;
                        audio.registerAudioDeviceCallback(devCb, handler);
                        devRegistered = true;
                        lastAttachErr = null;
                        break;
                    } catch (Throwable regErr) {
                        lastAttachErr = regErr;
                        if (devRegistered) {
                            try { audio.unregisterAudioDeviceCallback(devCb); } catch (Throwable ignored) {}
                            devRegistered = false;
                        }
                        if (modeRegistered) {
                            try { audio.removeOnModeChangedListener(modeCb); } catch (Throwable ignored) {}
                            modeRegistered = false;
                        }
                        if (pbRegistered) {
                            try { audio.unregisterAudioPlaybackCallback(pbCb); } catch (Throwable ignored) {}
                            pbRegistered = false;
                        }
                        if (attempt < CALLBACK_ATTACH_BACKOFF_MS.length) {
                            try {
                                Thread.sleep(CALLBACK_ATTACH_BACKOFF_MS[attempt]);
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                        }
                    }
                }
                if (lastAttachErr != null) {
                    /* AudioService still warming up -> exit cleanly for single re-attach */
                    return;
                }
                if (settingsFileObs != null) {
                    try {
                        settingsFileObs.startWatching();
                        obsRegistered = true;
                        obsActive.set(true);
                    } catch (Throwable ignored) {}
                }

                handler.post(emitTask);
                stopLatch.await();
            }
        } finally {
            if (captureEngine != null) {
                try { captureEngine.shutdown(); } catch (Throwable ignored) {}
            }
            if (pipeWriter != null) {
                try { pipeWriter.close(); } catch (Throwable ignored) {}
            }
            btMeta.closeProxy();
            if (vibrator != null && vibeListener != null) {
                try {
                    Class<?> vlCls = Class.forName("android.os.Vibrator$OnVibratorStateChangedListener");
                    Vibrator.class.getMethod("removeVibratorStateListener", vlCls).invoke(vibrator, vibeListener);
                } catch (Throwable ignored) {}
            }
            if (obsRegistered && settingsFileObs != null) {
                try { settingsFileObs.stopWatching(); } catch (Throwable ignored) {}
            }
            if (devRegistered) {
                try { audio.unregisterAudioDeviceCallback(devCb); } catch (Throwable ignored) {}
            }
            if (modeRegistered) {
                try { audio.removeOnModeChangedListener(modeCb); } catch (Throwable ignored) {}
            }
            if (pbRegistered) {
                try { audio.unregisterAudioPlaybackCallback(pbCb); } catch (Throwable ignored) {}
            }
            if (audioBinder != null && deathRecipient != null) {
                try { audioBinder.unlinkToDeath(deathRecipient, 0); } catch (Throwable ignored) {}
            }
            handler.removeCallbacksAndMessages(null);
            worker.quitSafely();
            bgThread.quitSafely();
        }
    }
}
