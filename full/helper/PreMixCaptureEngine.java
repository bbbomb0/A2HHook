// SPDX-License-Identifier: GPL-3.0-or-later
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.AudioRecord;
import android.media.AudioTimestamp;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import android.util.Pair;
import org.json.JSONObject;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Privileged per-UID pre-mix capture engine (CONTRACT_V3_FULL §4 & §8 G2/G3).
 *
 * Invariants:
 * - 16 kHz / MONO / PCM_16BIT compliant with AudioMix.allowPrivilegedPlaybackCapture(true).
 * - Single AudioMix (USAGE_MEDIA + USAGE_GAME + max 18 RULE_MATCH_UIDs = 20 criterion cap).
 * - Manual AudioRecord (REMOTE_SUBMIX + addr=<reg> + FLAG_MUTE_HAPTIC), NEVER createAudioRecordSink().
 * - CaptureClock drops first 3 unstable timestamps (1 baseline + 3 rate-consistent advances <= 5 ms).
 * - 460 ms Scope Generation ACK + single background worker a2h-scope-update + 5 ms non-blocking drain.
 * - AirPods / BT pause-resume renewCapture (old.stop+release -> detachMixes -> attachMixes -> new AudioRecord),
 *   triggered by MediaSourceEpoch ONLY from onPlaybackConfigChanged (NEVER from MusicGain.read()!),
 *   plus bounded 1x/30s auto-rearm when raw_zero_windows >= 20 on active Bluetooth playback.
 * - Capture thread runs SCHED_OTHER + nice=-19 (safe for ART GC safepoints!).
 * - Zero requestAudioFocus(), zero system volume mutation, zero disk PCM!
 */
final class PreMixCaptureEngine {
    static final int MAX_UIDS_PER_MIX = 18;
    static final int SILENCE_DITHER_LSB = 1; /* Treats 0 and +-1 LSB OpenSL ES dither (~-90..-102 dBFS) as silent */
    private static final int FLAG_MUTE_HAPTIC = 0x800;
    private static final long FRAME_NS_16K = 62_500L;
    private static final long SCOPE_ACK_TIMEOUT_NS = 4_000_000_000L;
    private static final long SCOPE_UPDATE_DEADLINE_NS = 6_000_000_000L;

    interface StatusSink {
        void onCaptureStatus(String jsonLine);
    }

    /* Strictly driven by onPlaybackConfigChanged() — NEVER by MusicGain.read()! */
    static final class MediaSourceEpoch {
        private final LinkedHashSet<Integer> known = new LinkedHashSet<>();
        private Set<Integer> active = new HashSet<>();
        volatile long generation = 0L;

        synchronized void observe(Set<Integer> next) {
            if (next.size() > 512) return;
            boolean resumed = false;
            boolean continued = false;
            for (int id : next) {
                if (id <= 0) continue;
                continued |= active.contains(id);
                resumed |= known.contains(id) && !active.contains(id);
            }
            if (resumed && !continued) {
                generation++;
            }
            known.addAll(next);
            active = new HashSet<>(next);
            Iterator<Integer> it = known.iterator();
            while (known.size() > 512 && it.hasNext()) {
                int id = it.next();
                if (!active.contains(id)) it.remove();
            }
        }

        synchronized void reset() {
            known.clear();
            active.clear();
        }
    }

    /* Drops first 3 unstable AudioRecord timestamps before locking hardware epoch */
    static final class CaptureClock {
        long frame = -1L;
        long nanos = -1L;
        long pendingFrame = -1L;
        long pendingNanos = -1L;
        long originFrame = -1L;
        long originNs = -1L;
        int stable = 0;

        boolean update(long f, long t, long now) {
            if (f < 0 || t <= 0 || t > now + 5_000_000L || now - t > 500_000_000L) {
                throw new IllegalStateException("capture timestamp age");
            }
            if (frame < 0) {
                if (f == pendingFrame && t == pendingNanos) return false;
                boolean advance = pendingFrame >= 0
                        && f > pendingFrame
                        && t > pendingNanos
                        && Math.abs((t - pendingNanos) - (f - pendingFrame) * FRAME_NS_16K) <= 5_000_000L;
                stable = advance ? (stable + 1) : 0;
                pendingFrame = f;
                pendingNanos = t;
                if (stable < 3) return false;
                originFrame = f;
                originNs = t;
            } else {
                if (f < frame || t < nanos) {
                    throw new IllegalStateException("capture timestamp regression");
                }
                if (f == frame) return false;
                if (Math.abs((t - originNs) - (f - originFrame) * FRAME_NS_16K) > 50_000_000L) {
                    throw new IllegalStateException("capture timestamp discontinuity");
                }
            }
            frame = f;
            nanos = t;
            return true;
        }

        boolean isStable() {
            return frame >= 0;
        }

        long convertedNanos(long inputFrame) {
            if (frame < 0 || inputFrame < 0) return 0L;
            return originNs + (inputFrame - originFrame) * FRAME_NS_16K;
        }
    }

    /* Compile-only stub superclass android.media.AudioManager$VolumeGroupCallback is deleted before D8 */
    static final class VolumeEvents extends android.media.AudioManager$VolumeGroupCallback {
        private final Runnable onChanged;
        VolumeEvents(Runnable onChanged) {
            this.onChanged = onChanged;
        }
        @Override
        public void onAudioVolumeGroupChanged(int group, int flags) {
            onChanged.run();
        }
    }

    private static final class ScopeUpdateJob {
        final long scopeGen;
        final Set<Integer> uids;
        final long begunNs;
        volatile long fenceNs = 0L;
        volatile Exception failure = null;
        volatile boolean done = false;
        final Thread thread;

        ScopeUpdateJob(long scopeGen, Set<Integer> uids, AudioManager audio,
                       Class<?> policyClass, Object registeredPolicy, Object audioMix) {
            this.scopeGen = scopeGen;
            this.uids = uids;
            this.begunNs = System.nanoTime();
            this.thread = new Thread(() -> {
                try {
                    if (audio.getMode() != AudioManager.MODE_NORMAL) {
                        throw new IllegalStateException("scope update blocked by audio mode");
                    }
                    Object newRule = buildMixingRule(uids);
                    List<Object> changes = Collections.<Object>singletonList(Pair.create(audioMix, newRule));
                    int rc = (Integer) policyClass.getMethod("updateMixingRules", List.class)
                            .invoke(registeredPolicy, changes);
                    if (rc != AudioRecord.SUCCESS) {
                        throw new IllegalStateException("updateMixingRules rc=" + rc);
                    }
                    fenceNs = System.nanoTime();
                } catch (Exception e) {
                    failure = e;
                } finally {
                    done = true;
                }
            }, "a2h-scope-update");
            this.thread.setDaemon(true);
            this.thread.start();
        }
    }

    private final Context ctx;
    private final AudioManager audio;
    private final A2fpPipeWriter pipeWriter;
    private final StatusSink statusSink;
    private final HandlerThread volThread;
    private final Handler volHandler;

    private final MediaSourceEpoch sourceEpoch = new MediaSourceEpoch();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile boolean stopFlag = false;
    private volatile boolean btRouteActive = false;
    private volatile boolean playbackActive = false;
    private volatile int currentGainQ16 = 65535;
    private volatile Set<Integer> currentUids = Collections.emptySet();
    private volatile long activeScopeGen = 0L;

    /* Pending control signals from stdin thread -> capture loop */
    private final Object ctlLock = new Object();
    private long requestedScopeGen = 0L;
    private Set<Integer> requestedScopeUids = null;
    private long ackedScopeGen = 0L;
    private boolean manualRearmRequested = false;

    private Thread captureThread = null;
    private VolumeEvents volumeEvents = null;
    private boolean volRegistered = false;
    private volatile long rawZeroWindows = 0L;
    private volatile long consecZeroWindows = 0L;
    private volatile boolean clockStable = false;

    private final Method mCfgUid;
    private final Method mCfgActive;
    private final Method mCfgDevices;
    private final Method mCfgDevice;

    PreMixCaptureEngine(Context ctx, AudioManager audio, A2fpPipeWriter pipeWriter, StatusSink statusSink) {
        this.ctx = ctx;
        this.audio = audio;
        this.pipeWriter = pipeWriter;
        this.statusSink = statusSink;
        Method uidM = null, actM = null, devsM = null, devM = null;
        try { uidM = AudioPlaybackConfiguration.class.getMethod("getClientUid"); } catch (Throwable ignored) {}
        try { actM = AudioPlaybackConfiguration.class.getMethod("isActive"); } catch (Throwable ignored) {}
        try { devsM = AudioPlaybackConfiguration.class.getMethod("getAudioDeviceInfos"); } catch (Throwable ignored) {}
        try { devM = AudioPlaybackConfiguration.class.getMethod("getAudioDeviceInfo"); } catch (Throwable ignored) {}
        this.mCfgUid = uidM;
        this.mCfgActive = actM;
        this.mCfgDevices = devsM;
        this.mCfgDevice = devM;
        this.volThread = new HandlerThread("a2h-vol-gain");
        this.volThread.start();
        this.volHandler = new Handler(this.volThread.getLooper());
        registerVolumeObserver();
    }

    private void registerVolumeObserver() {
        try {
            volumeEvents = new VolumeEvents(() -> volHandler.post(this::refreshGainQ16));
            Executor exec = volHandler::post;
            AudioManager.class.getMethod("registerVolumeGroupCallback", Executor.class,
                    volumeEvents.getClass().getSuperclass()).invoke(audio, exec, volumeEvents);
            volRegistered = true;
        } catch (Throwable ignored) {
            volRegistered = false;
        }
        volHandler.post(this::refreshGainQ16);
    }

    /** Called ONLY from AudioWatchEvents onPlaybackConfigChanged / initial snapshot (NEVER MusicGain.read!). */
    void onPlaybackObservation(Set<Integer> activeAuthorizedPiids, boolean isBtRoute, boolean isPlaying) {
        this.btRouteActive = isBtRoute;
        this.playbackActive = isPlaying;
        if (running.get()) {
            sourceEpoch.observe(activeAuthorizedPiids);
            volHandler.post(this::refreshGainQ16);
        }
    }

    private android.media.AudioDeviceInfo resolveCfgDeviceInfo(AudioPlaybackConfiguration cfg) {
        if (mCfgDevices != null) {
            try {
                Object listObj = mCfgDevices.invoke(cfg);
                if (listObj instanceof List<?>) {
                    for (Object item : (List<?>) listObj) {
                        if (item instanceof android.media.AudioDeviceInfo) {
                            return (android.media.AudioDeviceInfo) item;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (mCfgDevice != null) {
            try {
                Object devObj = mCfgDevice.invoke(cfg);
                if (devObj instanceof android.media.AudioDeviceInfo) {
                    return (android.media.AudioDeviceInfo) devObj;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    void refreshGainQ16() {
        try {
            if (audio.isStreamMute(AudioManager.STREAM_MUSIC)) {
                currentGainQ16 = 0;
                return;
            }
            int idx = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            Set<Integer> uids = currentUids;
            double minGain = 1.0;
            boolean found = false;
            List<AudioPlaybackConfiguration> list = audio.getActivePlaybackConfigurations();
            if (list != null && mCfgUid != null && mCfgActive != null) {
                for (AudioPlaybackConfiguration cfg : list) {
                    if (cfg == null) continue;
                    Object actObj = mCfgActive.invoke(cfg);
                    if (!(actObj instanceof Boolean) || !((Boolean) actObj)) continue;
                    AudioAttributes attrs = cfg.getAudioAttributes();
                    if (attrs == null) continue;
                    int usage = attrs.getUsage();
                    int uid = (Integer) mCfgUid.invoke(cfg);
                    if (usage != AudioAttributes.USAGE_MEDIA && usage != AudioAttributes.USAGE_GAME
                            && !(usage == AudioAttributes.USAGE_UNKNOWN && uid >= 10000)) {
                        continue;
                    }
                    if (!uids.isEmpty() && !uids.contains(uid)) continue;
                    android.media.AudioDeviceInfo adi = resolveCfgDeviceInfo(cfg);
                    if (adi == null) continue;
                    int devType = adi.getType();
                    float db = audio.getStreamVolumeDb(AudioManager.STREAM_MUSIC, idx, devType);
                    if (db == Float.NEGATIVE_INFINITY) {
                        minGain = 0.0;
                        found = true;
                    } else if (Float.isFinite(db) && db <= 0.0f) {
                        minGain = Math.min(minGain, Math.pow(10.0, db / 20.0));
                        found = true;
                    }
                }
            }
            if (!found) {
                int maxIdx = Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                minGain = (double) idx / (double) maxIdx;
            }
            int q16 = (int) Math.round(Math.max(0.0, Math.min(1.0, minGain)) * 65535.0);
            currentGainQ16 = q16;
        } catch (Throwable ignored) {
        }
    }

    synchronized void startCapture(long scopeGen, Set<Integer> uids) {
        if (pipeWriter == null || uids == null || uids.isEmpty()) return;
        Set<Integer> bounded = boundUids(uids);
        if (running.get()) {
            requestScopeUpdate(scopeGen, bounded);
            return;
        }
        stopFlag = false;
        activeScopeGen = scopeGen;
        currentUids = bounded;
        rawZeroWindows = 0L;
        consecZeroWindows = 0L;
        clockStable = false;
        sourceEpoch.reset();
        synchronized (ctlLock) {
            requestedScopeGen = 0L;
            requestedScopeUids = null;
            ackedScopeGen = 0L;
            manualRearmRequested = false;
        }
        running.set(true);
        volHandler.post(this::refreshGainQ16);

        captureThread = new Thread(() -> runCaptureLoop(scopeGen, bounded), "a2h-premix-cap");
        captureThread.setDaemon(true);
        captureThread.start();
    }

    void requestScopeUpdate(long scopeGen, Set<Integer> uids) {
        if (!running.get() || uids == null || uids.isEmpty()) return;
        Set<Integer> bounded = boundUids(uids);
        synchronized (ctlLock) {
            requestedScopeGen = scopeGen;
            requestedScopeUids = bounded;
            ctlLock.notifyAll();
        }
    }

    void onScopeAck(long scopeGen) {
        synchronized (ctlLock) {
            ackedScopeGen = scopeGen;
            ctlLock.notifyAll();
        }
    }

    void requestRearm() {
        synchronized (ctlLock) {
            manualRearmRequested = true;
            ctlLock.notifyAll();
        }
    }

    synchronized void stopCapture() {
        stopFlag = true;
        synchronized (ctlLock) {
            ctlLock.notifyAll();
        }
        Thread t = captureThread;
        captureThread = null;
        if (t != null) {
            try {
                t.join(7000L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        } else {
            resetIdleCounters();
            emitStatus("idle", "stopped");
        }
        running.set(false);
    }

    static long effectiveZeroCountForState(String state, long count) {
        return "idle".equals(state) ? 0L : Math.max(0L, count);
    }

    private void resetIdleCounters() {
        clockStable = false;
        rawZeroWindows = 0L;
        consecZeroWindows = 0L;
    }

    void shutdown() {
        stopCapture();
        if (volRegistered && volumeEvents != null) {
            try {
                AudioManager.class.getMethod("unregisterVolumeGroupCallback",
                        volumeEvents.getClass().getSuperclass()).invoke(audio, volumeEvents);
            } catch (Throwable ignored) {
            }
            volRegistered = false;
        }
        volThread.quitSafely();
    }

    static boolean isWindowSilent(short[] buf, int count) {
        if (buf == null || count <= 0) return true;
        int n = Math.min(count, buf.length);
        for (int i = 0; i < n; i++) {
            int v = buf[i];
            if (v > SILENCE_DITHER_LSB || v < -SILENCE_DITHER_LSB) {
                return false;
            }
        }
        return true;
    }

    private static Set<Integer> boundUids(Set<Integer> uids) {
        LinkedHashSet<Integer> out = new LinkedHashSet<>();
        for (int u : uids) {
            if (u >= 10000) {
                out.add(u);
                if (out.size() >= MAX_UIDS_PER_MIX) break;
            }
        }
        return Collections.unmodifiableSet(out);
    }

    private static Object buildMixingRule(Set<Integer> uids) throws Exception {
        Class<?> ruleCls = Class.forName("android.media.audiopolicy.AudioMixingRule");
        Class<?> rbCls = Class.forName("android.media.audiopolicy.AudioMixingRule$Builder");
        Object builder = rbCls.getConstructor().newInstance();
        int uidRule = ruleCls.getField("RULE_MATCH_UID").getInt(null);
        int usageRule = ruleCls.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null);
        Method addMixRule = rbCls.getMethod("addMixRule", int.class, Object.class);
        Method addRule = rbCls.getMethod("addRule", AudioAttributes.class, int.class);

        int added = 0;
        for (int uid : uids) {
            if (added >= MAX_UIDS_PER_MIX) break;
            addMixRule.invoke(builder, uidRule, Integer.valueOf(uid));
            added++;
        }
        addRule.invoke(builder, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build(), usageRule);
        addRule.invoke(builder, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build(), usageRule);
        if (added + 3 <= 20) {
            try {
                addRule.invoke(builder, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_UNKNOWN).build(), usageRule);
            } catch (Throwable ignored) {
                /* Keep MEDIA + GAME rules if OEM AudioMixingRule rejects USAGE_UNKNOWN */
            }
        }
        rbCls.getMethod("allowPrivilegedPlaybackCapture", boolean.class).invoke(builder, true);
        return rbCls.getMethod("build").invoke(builder);
    }

    /* Manual AudioRecord with REMOTE_SUBMIX + addr=<reg> + FLAG_MUTE_HAPTIC (NEVER createAudioRecordSink!) */
    private AudioRecord createManualAudioRecord(Object mixed, AudioFormat format) throws Exception {
        String reg = (String) mixed.getClass().getMethod("getRegistration").invoke(mixed);
        if (reg == null || reg.isEmpty()) {
            throw new IllegalStateException("AudioMix registration unavailable");
        }
        AudioAttributes.Builder ab = new AudioAttributes.Builder();
        AudioAttributes.Builder.class.getMethod("setInternalCapturePreset", int.class)
                .invoke(ab, MediaRecorder.AudioSource.REMOTE_SUBMIX);
        AudioAttributes.Builder.class.getMethod("addTag", String.class)
                .invoke(ab, "addr=" + reg);
        ab.setFlags(FLAG_MUTE_HAPTIC);
        AudioAttributes attrs = ab.build();

        int minBuf = AudioRecord.getMinBufferSize(
                format.getSampleRate(), AudioFormat.CHANNEL_IN_STEREO, format.getEncoding());
        if (minBuf <= 0) minBuf = 4096;

        /* Try 4-arg hidden constructor first (B18 proven), fallback to AudioRecord.Builder.setContext(ctx) for API 37 */
        AudioRecord rec = null;
        try {
            Constructor<AudioRecord> ctor = AudioRecord.class.getConstructor(
                    AudioAttributes.class, AudioFormat.class, int.class, int.class);
            rec = ctor.newInstance(attrs, format, minBuf, AudioManager.AUDIO_SESSION_ID_GENERATE);
        } catch (Throwable firstErr) {
            AudioRecord.Builder b = new AudioRecord.Builder();
            AudioRecord.Builder.class.getMethod("setAudioAttributes", AudioAttributes.class).invoke(b, attrs);
            b.setAudioFormat(format).setBufferSizeInBytes(minBuf);
            try {
                AudioRecord.Builder.class.getMethod("setContext", Context.class).invoke(b, ctx);
            } catch (Throwable ignored) {
            }
            rec = b.build();
        }
        if (rec == null || rec.getState() != AudioRecord.STATE_INITIALIZED) {
            if (rec != null) rec.release();
            throw new IllegalStateException("AudioRecord failed to initialize");
        }
        return rec;
    }

    private AudioRecord renewCapture(AudioRecord old, Class<?> policyCls, Object registered,
                                     Object mixed, AudioFormat format) throws Exception {
        if (old != null) {
            try { old.stop(); } catch (Throwable ignored) {}
            try { old.release(); } catch (Throwable ignored) {}
        }
        List<Object> only = Collections.singletonList(mixed);
        int detached = (Integer) policyCls.getMethod("detachMixes", List.class).invoke(registered, only);
        if (detached != 0) throw new IllegalStateException("detachMixes rc=" + detached);
        int attached = (Integer) policyCls.getMethod("attachMixes", List.class).invoke(registered, only);
        if (attached != 0) throw new IllegalStateException("attachMixes rc=" + attached);
        AudioRecord fresh = createManualAudioRecord(mixed, format);
        fresh.startRecording();
        if (fresh.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
            fresh.release();
            throw new IllegalStateException("fresh AudioRecord not recording");
        }
        return fresh;
    }

    private void emitStatus(String state, String detail) {
        if (statusSink == null) return;
        boolean isIdle = "idle".equals(state);
        if (isIdle) {
            resetIdleCounters();
        }
        try {
            JSONObject obj = new JSONObject();
            obj.put("event", "capture_status");
            obj.put("capture_state", state);
            obj.put("scope_generation", activeScopeGen);
            obj.put("capture_rate_hz", 16000);
            obj.put("capture_channels", 1);
            obj.put("capture_clock_stable", !isIdle && clockStable);
            obj.put("raw_zero_windows", effectiveZeroCountForState(state, rawZeroWindows));
            obj.put("consec_zero_windows", effectiveZeroCountForState(state, consecZeroWindows));
            obj.put("detail", detail == null ? "" : detail);
            statusSink.onCaptureStatus(obj.toString());
        } catch (Throwable ignored) {
        }
    }

    private void runCaptureLoop(long initialScopeGen, Set<Integer> initialUids) {
        /* G2: Keep SCHED_OTHER (safe for ART GC safepoints!) + nice=-19 */
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        } catch (Throwable ignored) {
        }

        Class<?> policyCls = null;
        Object registeredPolicy = null;
        Object mixed = null;
        AudioRecord record = null;
        boolean policyRegistered = false;
        ScopeUpdateJob scopeJob = null;

        try {
            Object rules = buildMixingRule(initialUids);
            Class<?> mixCls = Class.forName("android.media.audiopolicy.AudioMix");
            Class<?> mbCls = Class.forName("android.media.audiopolicy.AudioMix$Builder");
            Class<?> ruleCls = Class.forName("android.media.audiopolicy.AudioMixingRule");
            Object mb = mbCls.getConstructor(ruleCls).newInstance(rules);
            int routeFlags = mixCls.getField("ROUTE_FLAG_LOOP_BACK_RENDER").getInt(null);
            mbCls.getMethod("setRouteFlags", int.class).invoke(mb, routeFlags);
            AudioFormat format = new AudioFormat.Builder()
                    .setSampleRate(16000)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build();
            mbCls.getMethod("setFormat", AudioFormat.class).invoke(mb, format);
            mixed = mbCls.getMethod("build").invoke(mb);

            policyCls = Class.forName("android.media.audiopolicy.AudioPolicy");
            Class<?> pbCls = Class.forName("android.media.audiopolicy.AudioPolicy$Builder");
            Object pb = pbCls.getConstructor(Context.class).newInstance(ctx);
            pbCls.getMethod("addMix", mixCls).invoke(pb, mixed);
            registeredPolicy = pbCls.getMethod("build").invoke(pb);

            int regRc = (Integer) AudioManager.class.getMethod("registerAudioPolicy", policyCls)
                    .invoke(audio, registeredPolicy);
            if (regRc != 0) {
                emitStatus("error", "registerAudioPolicy rc=" + regRc);
                return;
            }
            policyRegistered = true;

            record = createManualAudioRecord(mixed, format);
            record.startRecording();
            emitStatus("capturing", "started");

            short[] buf = new short[480];
            CaptureClock clock = new CaptureClock();
            AudioTimestamp ts = new AudioTimestamp();
            long recordFrames = 0L;
            long tapEpoch = sourceEpoch.generation;
            long clockRepairWindowNs = 0L;
            int clockRepairs = 0;

            /* Pending scope handover state */
            long pendingScopeGen = 0L;
            Set<Integer> pendingScopeUids = null;
            long pendingScopeSentNs = 0L;

            /* Bounded BT auto-rearm (max 1x / 30s if consec_zero >= 20 windows while playing) */
            consecZeroWindows = 0L;
            long lastAutoRearmMs = 0L;
            long lastStatusEmitMs = SystemClock.elapsedRealtime();

            while (!stopFlag) {
                /* 1. Complete in-flight scope update worker */
                if (scopeJob != null && scopeJob.done) {
                    if (scopeJob.failure != null) {
                        throw scopeJob.failure;
                    }
                    activeScopeGen = scopeJob.scopeGen;
                    currentUids = scopeJob.uids;
                    long fenceNs = scopeJob.fenceNs;
                    scopeJob = null;
                    pendingScopeGen = 0L;
                    pendingScopeUids = null;
                    clock = new CaptureClock();
                    clockStable = false;
                    ts = new AudioTimestamp();
                    pipeWriter.writeControl(A2fpPipeWriter.KIND_SCOPE_DONE, activeScopeGen,
                            recordFrames, fenceNs, System.nanoTime());
                    volHandler.post(this::refreshGainQ16);
                    emitStatus("capturing", "scope_updated");
                }

                /* 2. Check new scope update request -> 5-step Scope Generation ACK protocol */
                long reqGen;
                Set<Integer> reqUids;
                long ackGen;
                boolean reqRearm;
                synchronized (ctlLock) {
                    reqGen = requestedScopeGen;
                    reqUids = requestedScopeUids;
                    ackGen = ackedScopeGen;
                    reqRearm = manualRearmRequested;
                    manualRearmRequested = false;
                }

                if (scopeJob == null && pendingScopeGen == 0L && reqGen != 0L
                        && reqGen != activeScopeGen && reqUids != null && !reqUids.isEmpty()) {
                    pendingScopeGen = reqGen;
                    pendingScopeUids = reqUids;
                    pendingScopeSentNs = System.nanoTime();
                    pipeWriter.writeControl(A2fpPipeWriter.KIND_SCOPE_MARK, pendingScopeGen,
                            recordFrames, 0L, pendingScopeSentNs);
                    emitStatus("scope_handover", "scope_mark_sent");
                }

                if (pendingScopeGen != 0L && scopeJob == null) {
                    if (ackGen >= pendingScopeGen) {
                        scopeJob = new ScopeUpdateJob(pendingScopeGen, pendingScopeUids,
                                audio, policyCls, registeredPolicy, mixed);
                    } else if (System.nanoTime() - pendingScopeSentNs > SCOPE_ACK_TIMEOUT_NS) {
                        /* Fallback: proceed cleanly if a2hd ack timed out */
                        scopeJob = new ScopeUpdateJob(pendingScopeGen, pendingScopeUids,
                                audio, policyCls, registeredPolicy, mixed);
                    }
                }

                /* Bounded 5 ms non-blocking drain during scope handover (max 6000 ms) */
                if (pendingScopeGen != 0L || scopeJob != null) {
                    int drained = record.read(buf, 0, buf.length, AudioRecord.READ_NON_BLOCKING);
                    if (drained > 0) recordFrames += drained;
                    if (scopeJob != null && System.nanoTime() - scopeJob.begunNs > SCOPE_UPDATE_DEADLINE_NS) {
                        throw new IllegalStateException("scope update 6000ms deadline exceeded");
                    }
                    Thread.sleep(5);
                    continue;
                }

                /* 3. AirPods / BT pause-resume renewCapture (manual, MediaSourceEpoch, or bounded BT self-heal) */
                long curEpoch = sourceEpoch.generation;
                boolean epochRearm = (curEpoch != tapEpoch);
                boolean btZeroRearm = false;
                if (btRouteActive && playbackActive && consecZeroWindows >= 20L) {
                    long nowMs = SystemClock.elapsedRealtime();
                    if (nowMs - lastAutoRearmMs >= 30_000L) {
                        btZeroRearm = true;
                        lastAutoRearmMs = nowMs;
                        consecZeroWindows = 0L;
                    }
                }
                if ((reqRearm || epochRearm || btZeroRearm) && audio.getMode() == AudioManager.MODE_NORMAL) {
                    pipeWriter.writeControl(A2fpPipeWriter.KIND_BOUNDARY, activeScopeGen,
                            recordFrames, 0L, System.nanoTime());
                    AudioRecord prior = record;
                    record = null;
                    record = renewCapture(prior, policyCls, registeredPolicy, mixed, format);
                    recordFrames = 0L;
                    clock = new CaptureClock();
                    clockStable = false;
                    ts = new AudioTimestamp();
                    tapEpoch = curEpoch;
                    consecZeroWindows = 0L;
                    emitStatus("capturing", btZeroRearm ? "bt_auto_rearm" : "rearmed");
                    continue;
                }

                /* 4. Non-blocking read from REMOTE_SUBMIX */
                int got = record.read(buf, 0, buf.length, AudioRecord.READ_NON_BLOCKING);
                if (got < 0) {
                    throw new IllegalStateException("AudioRecord.read error=" + got);
                }
                if (got == 0) {
                    Thread.sleep(5);
                    continue;
                }

                long inputBegin = recordFrames;
                recordFrames += got;

                boolean allZero = isWindowSilent(buf, got);
                if (allZero && playbackActive) {
                    rawZeroWindows++;
                    consecZeroWindows++;
                } else if (!allZero) {
                    consecZeroWindows = 0L;
                }

                /* 5. Real hardware AudioTimestamp gating (drop first 3 unstable timestamps!) */
                long nowNs = System.nanoTime();
                if (record.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                    try {
                        clock.update(ts.framePosition, ts.nanoTime, nowNs);
                    } catch (IllegalStateException fault) {
                        if (nowNs - clockRepairWindowNs > 30_000_000_000L) {
                            clockRepairWindowNs = nowNs;
                            clockRepairs = 0;
                        }
                        if (++clockRepairs > 3) {
                            throw fault;
                        }
                        pipeWriter.writeControl(A2fpPipeWriter.KIND_BOUNDARY, activeScopeGen,
                                recordFrames, 0L, nowNs);
                        clock = new CaptureClock();
                        clockStable = false;
                        emitStatus("clock_reset", fault.getMessage());
                        continue;
                    }
                }

                if (clock.isStable()) {
                    clockStable = true;
                    int flags = A2fpPipeWriter.FLAG_CLOCK_STABLE | (allZero ? A2fpPipeWriter.FLAG_RAW_ZERO : 0);
                    pipeWriter.writePcmMono16k(buf, 0, got, currentGainQ16, flags,
                            activeScopeGen, inputBegin, clock.convertedNanos(inputBegin), nowNs);
                }

                long nowMs = SystemClock.elapsedRealtime();
                if (nowMs - lastStatusEmitMs >= 1000L) {
                    lastStatusEmitMs = nowMs;
                    emitStatus("capturing", allZero && playbackActive ? "raw_zero_detected" : "streaming");
                }
            }

            try {
                pipeWriter.writeControl(A2fpPipeWriter.KIND_EOF, activeScopeGen,
                        recordFrames, 0L, System.nanoTime());
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            emitStatus("error", t.getClass().getSimpleName() + ":" + t.getMessage());
        } finally {
            if (scopeJob != null) {
                try { scopeJob.thread.join(6000L); } catch (InterruptedException ignored) {}
            }
            if (record != null) {
                try { record.stop(); } catch (Throwable ignored) {}
                try { record.release(); } catch (Throwable ignored) {}
            }
            if (policyRegistered && registeredPolicy != null && (scopeJob == null || scopeJob.done)) {
                try {
                    AudioManager.class.getMethod("unregisterAudioPolicy", policyCls)
                            .invoke(audio, registeredPolicy);
                } catch (Throwable ignored) {
                }
            }
            running.set(false);
            resetIdleCounters();
            emitStatus("idle", "stopped");
        }
    }
}
