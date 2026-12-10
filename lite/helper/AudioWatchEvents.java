import android.content.Context;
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
import android.provider.Settings;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Event-driven root Java bridge for A2HHook Lite v2.0 (zero idle polling).
 * Invoked via:
 *   CLASSPATH=/data/adb/modules/a2h_hook/bin/helper.dex \
 *     /system/bin/app_process /system/bin AudioWatchEvents <watch [--stdin-ctl]|trigger>
 */
public final class AudioWatchEvents {
    private static final String SETTING_HAPTIC_MEDIA = "haptic_media_feedback";
    private static final long DEBOUNCE_MS = 100L;
    private static final long FALLBACK_SETTING_TTL_MS = 15000L;

    public static void main(String[] args) {
        try {
            if (args == null || args.length < 1) {
                System.err.println("Usage: AudioWatchEvents <watch [--stdin-ctl]|trigger>");
                System.exit(2);
                return;
            }
            if ("trigger".equals(args[0])) {
                runTrigger();
                System.exit(0);
            } else if ("watch".equals(args[0])) {
                boolean stdinCtl = args.length >= 2 && "--stdin-ctl".equals(args[1]);
                runWatch(stdinCtl);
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
                try { p.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    /**
     * Reads Settings.System.haptic_media_feedback reliably from root app_process.
     * On Android 17 / HyperOS 4, ContextImpl.acquireProvider() throws SecurityException
     * for standalone root app_process without an app record; `/system/bin/cmd settings`
     * invokes the native `settings` binder service directly without a second JVM.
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
        Context ctx = obtainSystemContext();
        if (!queryHapticMediaEnabled(ctx)) {
            return;
        }
        AudioManager audio = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        applyMediaHapticTrigger(audio);
    }

    private static boolean isMediaUsage(int usage) {
        return usage == AudioAttributes.USAGE_MEDIA
            || usage == AudioAttributes.USAGE_GAME
            || usage == AudioAttributes.USAGE_UNKNOWN
            || usage == AudioAttributes.USAGE_ASSISTANT;
    }

    private static String mapDeviceTypeToRoute(int type, int audioMode) {
        switch (type) {
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER:
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE:
                return "speaker";
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                return "bluetooth_a2dp";
            case AudioDeviceInfo.TYPE_BLE_HEADSET:
                return (audioMode == AudioManager.MODE_IN_CALL
                     || audioMode == AudioManager.MODE_IN_COMMUNICATION)
                     ? "bluetooth_sco" : "bluetooth_ble";
            case AudioDeviceInfo.TYPE_BLE_SPEAKER:
            case AudioDeviceInfo.TYPE_BLE_BROADCAST:
                return "bluetooth_ble";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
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

    private static final class SnapshotState {
        String lastKey = null;
        boolean hapticEnabled = false;
        long lastHapticCheckMs = 0L;
    }

    private static String buildSnapshotJsonIfChanged(Context ctx, AudioManager audio,
                                                     Method isActiveMethod, Method getDeviceMethod,
                                                     SnapshotState state, boolean refreshHaptic,
                                                     boolean forceEmit) {
        int audioMode = 0;
        try {
            audioMode = audio.getMode();
        } catch (Throwable ignored) {
        }

        int activePlayers = 0;
        String activeRoute = null;

        try {
            List<AudioPlaybackConfiguration> configs = audio.getActivePlaybackConfigurations();
            if (configs != null) {
                for (AudioPlaybackConfiguration cfg : configs) {
                    if (cfg == null) continue;
                    boolean active = true;
                    if (isActiveMethod != null) {
                        try {
                            Object res = isActiveMethod.invoke(cfg);
                            if (res instanceof Boolean) active = (Boolean) res;
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!active) continue;

                    AudioAttributes attrs = cfg.getAudioAttributes();
                    if (attrs != null && !isMediaUsage(attrs.getUsage())) continue;

                    activePlayers++;
                    if (activeRoute == null && getDeviceMethod != null) {
                        try {
                            Object devObj = getDeviceMethod.invoke(cfg);
                            if (devObj instanceof AudioDeviceInfo) {
                                activeRoute = mapDeviceTypeToRoute(((AudioDeviceInfo) devObj).getType(), audioMode);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        boolean playing = activePlayers > 0;
        if (activeRoute == null) {
            activeRoute = inferIdleRoute(audio, audioMode);
        }

        if (refreshHaptic) {
            state.hapticEnabled = queryHapticMediaEnabled(ctx);
            state.lastHapticCheckMs = SystemClock.elapsedRealtime();
        }

        /* Suppress duplicate no-op emissions (e.g. non-media UI click callbacks) */
        String key = activeRoute + "|" + audioMode + "|" + playing + "|" + activePlayers + "|" + state.hapticEnabled;
        if (!forceEmit && key.equals(state.lastKey)) {
            return null;
        }
        state.lastKey = key;

        JSONObject obj = new JSONObject();
        try {
            obj.put("event", "playback");
            obj.put("route", activeRoute);
            obj.put("audio_mode", audioMode);
            obj.put("playing", playing);
            obj.put("active_players", activePlayers);
            obj.put("observed_at_ms", System.currentTimeMillis());
            obj.put("haptic_media_enabled", state.hapticEnabled);
        } catch (Throwable ignored) {
        }
        return obj.toString();
    }

    private static void runWatch(boolean stdinCtl) throws Exception {
        final Context ctx = obtainSystemContext();
        final AudioManager audio = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (audio == null) {
            throw new IllegalStateException("AudioManager service unavailable");
        }

        Method isActiveMethod = null;
        Method getDeviceMethod = null;
        try {
            isActiveMethod = AudioPlaybackConfiguration.class.getMethod("isActive");
        } catch (Throwable ignored) {
        }
        try {
            getDeviceMethod = AudioPlaybackConfiguration.class.getMethod("getAudioDeviceInfo");
        } catch (Throwable ignored) {
        }
        final Method fIsActive = isActiveMethod;
        final Method fGetDevice = getDeviceMethod;

        final HandlerThread worker = new HandlerThread("a2h-watch");
        worker.start();
        final Handler handler = new Handler(worker.getLooper());
        final CountDownLatch stopLatch = new CountDownLatch(1);
        final AtomicBoolean emitPending = new AtomicBoolean(false);
        final AtomicBoolean hapticDirty = new AtomicBoolean(true);
        final AtomicBoolean obsActive = new AtomicBoolean(false);
        final SnapshotState snapState = new SnapshotState();

        final Runnable emitTask = new Runnable() {
            @Override
            public void run() {
                emitPending.set(false);
                boolean needHaptic = hapticDirty.getAndSet(false);
                if (!needHaptic && !obsActive.get()) {
                    long age = SystemClock.elapsedRealtime() - snapState.lastHapticCheckMs;
                    if (age >= FALLBACK_SETTING_TTL_MS) needHaptic = true;
                }
                boolean first = (snapState.lastKey == null);
                String line = buildSnapshotJsonIfChanged(
                        ctx, audio, fIsActive, fGetDevice, snapState, needHaptic, first);
                if (line != null) {
                    System.out.println(line);
                    System.out.flush();
                    if (System.out.checkError()) {
                        stopLatch.countDown();
                    }
                }
            }
        };

        final Runnable scheduleDebounced = new Runnable() {
            @Override
            public void run() {
                if (emitPending.compareAndSet(false, true)) {
                    handler.postDelayed(emitTask, DEBOUNCE_MS);
                }
            }
        };

        IBinder audioBinder = null;
        IBinder.DeathRecipient deathRecipient = null;
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            audioBinder = (IBinder) sm.getMethod("getService", String.class).invoke(null, "audio");
            if (audioBinder != null) {
                deathRecipient = new IBinder.DeathRecipient() {
                    @Override
                    public void binderDied() {
                        stopLatch.countDown();
                    }
                };
                audioBinder.linkToDeath(deathRecipient, 0);
            }
        } catch (Throwable ignored) {
            audioBinder = null;
            deathRecipient = null;
        }

        AudioManager.AudioPlaybackCallback pbCb = new AudioManager.AudioPlaybackCallback() {
            @Override
            public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                scheduleDebounced.run();
            }
        };

        AudioManager.OnModeChangedListener modeCb = new AudioManager.OnModeChangedListener() {
            @Override
            public void onModeChanged(int mode) {
                scheduleDebounced.run();
            }
        };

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

        /* Optional blocking stdin control pipe from a2hd: zero-fork trigger + instant orphan exit on EOF */
        if (stdinCtl) {
            Thread ctlThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                        String cmd;
                        while ((cmd = br.readLine()) != null) {
                            if ("trigger".equals(cmd.trim())) {
                                handler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        boolean enabled = queryHapticMediaEnabled(ctx);
                                        snapState.hapticEnabled = enabled;
                                        snapState.lastHapticCheckMs = SystemClock.elapsedRealtime();
                                        hapticDirty.set(false);
                                        if (enabled) {
                                            applyMediaHapticTrigger(audio);
                                        }
                                        String line = buildSnapshotJsonIfChanged(
                                                ctx, audio, fIsActive, fGetDevice, snapState, false, false);
                                        if (line != null) {
                                            System.out.println(line);
                                            System.out.flush();
                                            if (System.out.checkError()) {
                                                stopLatch.countDown();
                                            }
                                        }
                                    }
                                });
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        /* Parent a2hd closed stdin or exited -> terminate cleanly with zero orphans */
                        stopLatch.countDown();
                    }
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
            audio.registerAudioPlaybackCallback(pbCb, handler);
            pbRegistered = true;
            audio.addOnModeChangedListener(handler::post, modeCb);
            modeRegistered = true;
            audio.registerAudioDeviceCallback(devCb, handler);
            devRegistered = true;
            if (settingsFileObs != null) {
                try {
                    settingsFileObs.startWatching();
                    obsRegistered = true;
                    obsActive.set(true);
                } catch (Throwable ignored) {
                }
            }

            /* Immediate initial snapshot (queries haptic_media_feedback once) */
            handler.post(emitTask);
            stopLatch.await();
        } finally {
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
        }
    }
}
