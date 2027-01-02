package com.tech.gbhw.models;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;
import org.json.JSONArray;
import org.json.JSONObject;

public final class WatchTinyAsrEngine {
    private static final String TAG = "GBHW_WatchTinyASR";
    private static final int SAMPLE_RATE = 16000;
    private static final int CHUNK_SAMPLES = 1600; // 100ms
    private static final long IDLE_UNLOAD_MS = 90_000L; // auto-free RAM after 90s idle

    private static final Object MODEL_LOCK = new Object();
    private static long cachedModelsPtr = 0;
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static final Runnable unloadRunnable = new Runnable() {
        @Override
        public void run() {
            synchronized (MODEL_LOCK) {
                if (cachedModelsPtr != 0) {
                    Log.i(TAG, "Auto-unloading TinyASR from RAM after idle timeout");
                    TinyAsrNative.nativeFreeModels(cachedModelsPtr);
                    cachedModelsPtr = 0;
                }
            }
        }
    };

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean listening = new AtomicBoolean(false);
    private volatile AudioRecord audioRecord;

    private static void ensureExtracted(Context ctx, String assetName, File outFile) throws Exception {
        if (outFile.exists() && outFile.length() > 100_000) {
            return;
        }
        File dir = outFile.getParentFile();
        if (dir != null && !dir.exists()) dir.mkdirs();
        File tmp = new File(dir, outFile.getName() + ".tmp");
        Log.i(TAG, "Extracting asset " + assetName + " -> " + outFile.getAbsolutePath());
        try (InputStream raw = ctx.getAssets().open(assetName);
             GZIPInputStream gz = new GZIPInputStream(raw);
             FileOutputStream fos = new FileOutputStream(tmp)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = gz.read(buf)) > 0) {
                fos.write(buf, 0, n);
            }
        }
        if (outFile.exists()) outFile.delete();
        if (!tmp.renameTo(outFile)) {
            throw new RuntimeException("Failed to rename " + tmp + " -> " + outFile);
        }
        Log.i(TAG, "Extracted " + outFile.getName() + " (" + (outFile.length() / 1024) + " KB)");
    }

    private static long getOrLoadModels(Context ctx) throws Exception {
        mainHandler.removeCallbacks(unloadRunnable);
        synchronized (MODEL_LOCK) {
            if (cachedModelsPtr != 0) {
                return cachedModelsPtr;
            }
            File dir = new File(ctx.getApplicationContext().getFilesDir(), "tinyasr");
            File asrFile = new File(dir, "en-ru-uk.tzf");
            File vadFile = new File(dir, "silero_vad.onnx");
            ensureExtracted(ctx, "tinyasr/en-ru-uk.tzf.gz", asrFile);
            ensureExtracted(ctx, "tinyasr/silero_vad.onnx.gz", vadFile);

            TinyAsrNative.ensureLoaded();
            Log.i(TAG, "Loading Watch TinyASR...");
            long ptr = TinyAsrNative.nativeLoadFile(asrFile.getAbsolutePath(), vadFile.getAbsolutePath(), 2);
            if (ptr != 0) {
                cachedModelsPtr = ptr;
                Log.i(TAG, "Watch TinyASR loaded OK");
            }
            return ptr;
        }
    }

    private static void scheduleIdleUnload() {
        mainHandler.removeCallbacks(unloadRunnable);
        mainHandler.postDelayed(unloadRunnable, IDLE_UNLOAD_MS);
    }

    public void start(final Context ctx, final String langTag, final WatchTinyAsrCallback cb) {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        listening.set(true);
        new Thread(new Runnable() {
            @Override
            public void run() {
                runSession(ctx, langTag, cb);
            }
        }, "gbhw-watch-tinyasr").start();
    }

    private void runSession(Context ctx, String langTag, WatchTinyAsrCallback cb) {
        String shortLang = "ru";
        if (langTag != null && langTag.toLowerCase().startsWith("en")) {
            shortLang = "en";
        }
        long sessionPtr = 0;
        AudioRecord rec = null;
        PowerManager.WakeLock wakeLock = null;
        final LinkedBlockingQueue<float[]> audioQueue = new LinkedBlockingQueue<>(300); // up to 30s buffer!
        final AtomicBoolean captureDone = new AtomicBoolean(false);
        Thread captureThread = null;

        try {
            try {
                PowerManager pm = (PowerManager) ctx.getApplicationContext().getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(
                            PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP,
                            "gbhw:watch_voice");
                    wakeLock.setReferenceCounted(false);
                    wakeLock.acquire(10 * 60 * 1000L);
                }
            } catch (Throwable wlErr) {
                Log.w(TAG, "WakeLock acquire failed: " + wlErr.getMessage());
            }

            ProcessingRingView.setSpinning(true);
            cb.onStartRecognition();
            long modelsPtr = getOrLoadModels(ctx);
            if (modelsPtr == 0) {
                cb.onStartFailure();
                return;
            }
            sessionPtr = TinyAsrNative.nativeSessionNewEx(modelsPtr, shortLang, 0, 0);
            if (sessionPtr == 0) {
                sessionPtr = TinyAsrNative.nativeSessionNewEx(modelsPtr, "ru", 0, 0);
            }
            if (sessionPtr == 0) {
                cb.onStartFailure();
                return;
            }

            int minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(minBuf * 4, SAMPLE_RATE * 2); // 1 full second hardware buffer
            rec = new AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize);
            audioRecord = rec;
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord init failed");
                cb.onStartFailure();
                return;
            }

            cb.onListening();
            ProcessingRingView.setSpinning(false);
            rec.startRecording();

            final AudioRecord finalRec = rec;
            captureThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
                    short[] pcm = new short[CHUNK_SAMPLES];
                    try {
                        while (running.get() && listening.get()) {
                            int read = finalRec.read(pcm, 0, pcm.length);
                            if (read <= 0) continue;
                            float[] floats = new float[read];
                            for (int i = 0; i < read; i++) {
                                floats[i] = pcm[i] / 32768.0f;
                            }
                            audioQueue.offer(floats);
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        captureDone.set(true);
                    }
                }
            }, "gbhw-watch-audio");
            captureThread.start();

            String effectiveLang = (langTag == null ? "ru-RU" : langTag);
            long lastVoiceMs = 0L;
            while (running.get() && (!captureDone.get() || !audioQueue.isEmpty())) {
                float[] chunk = audioQueue.poll(50, TimeUnit.MILLISECONDS);
                if (chunk == null) {
                    if (lastVoiceMs > 0 && System.currentTimeMillis() - lastVoiceMs > 400) {
                        ProcessingRingView.setSpinning(false);
                        lastVoiceMs = 0L;
                    }
                    continue;
                }
                if (hasVoiceEnergy(chunk) || audioQueue.size() >= 2) {
                    lastVoiceMs = System.currentTimeMillis();
                    ProcessingRingView.setSpinning(true);
                } else if (lastVoiceMs > 0 && System.currentTimeMillis() - lastVoiceMs > 500) {
                    ProcessingRingView.setSpinning(false);
                    lastVoiceMs = 0L;
                }
                long t0 = System.currentTimeMillis();
                String json = TinyAsrNative.nativeSessionPush(sessionPtr, chunk, chunk.length);
                long dt = System.currentTimeMillis() - t0;
                if (dt > 150) {
                    lastVoiceMs = System.currentTimeMillis();
                    ProcessingRingView.setSpinning(true);
                }
                if (running.get() && json != null && !json.isEmpty()) {
                    handleEvents(json, effectiveLang, cb);
                }
            }

            if (running.get()) {
                ProcessingRingView.setSpinning(true);
                String finalJson = TinyAsrNative.nativeSessionFinish(sessionPtr);
                if (running.get() && finalJson != null && !finalJson.isEmpty()) {
                    handleEvents(finalJson, effectiveLang, cb);
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "Watch TinyASR error", t);
            if (running.get()) {
                cb.onStartFailure();
            }
        } finally {
            ProcessingRingView.setSpinning(false);
            listening.set(false);
            if (rec != null) {
                try { rec.stop(); } catch (Throwable ignored) {}
                try { rec.release(); } catch (Throwable ignored) {}
            }
            audioRecord = null;
            if (captureThread != null) {
                try { captureThread.join(500); } catch (Throwable ignored) {}
            }
            if (sessionPtr != 0) {
                TinyAsrNative.nativeSessionFree(sessionPtr);
            }
            if (wakeLock != null && wakeLock.isHeld()) {
                try { wakeLock.release(); } catch (Throwable ignored) {}
            }
            scheduleIdleUnload();
            if (running.compareAndSet(true, false)) {
                cb.onStopRecognition();
            }
        }
    }

    private static boolean hasVoiceEnergy(float[] samples) {
        double sumSq = 0.0;
        for (int i = 0; i < samples.length; i += 4) {
            float s = samples[i];
            sumSq += s * s;
        }
        double rms = Math.sqrt(sumSq / (samples.length / 4.0 + 1.0));
        return rms > 0.015;
    }

    private static void handleEvents(String json, String langTag, WatchTinyAsrCallback cb) {
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject ev = arr.optJSONObject(i);
                if (ev == null) continue;
                String type = ev.optString("type", "");
                if ("commit".equals(type)) {
                    String text = joinWords(ev.optJSONArray("words"));
                    if (!text.isEmpty()) {
                        Log.i(TAG, "Watch commit: " + text);
                        cb.onText(true, text + " ", langTag);
                    }
                } else if ("partial".equals(type)) {
                    String open = joinWords(ev.optJSONArray("open"));
                    String tail = joinWords(ev.optJSONArray("tail"));
                    String combined = (open.isEmpty() ? tail : (tail.isEmpty() ? open : open + " " + tail)).trim();
                    if (!combined.isEmpty()) {
                        cb.onText(false, combined, langTag);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Event parse err: " + t.getMessage());
        }
    }

    private static String joinWords(JSONArray words) {
        if (words == null || words.length() == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < words.length(); i++) {
            JSONObject w = words.optJSONObject(i);
            if (w == null) continue;
            String t = w.optString("text", "");
            if (t.isEmpty()) continue;
            boolean join = w.optBoolean("join", false);
            if (sb.length() > 0 && !join) sb.append(' ');
            sb.append(t);
        }
        return sb.toString().trim();
    }

    public void stopListening() {
        listening.set(false);
    }

    public void stopRecognition() {
        listening.set(false);
        running.set(false);
        AudioRecord rec = audioRecord;
        if (rec != null) {
            try { rec.stop(); } catch (Throwable ignored) {}
        }
    }

    public void shutdown() {
        stopRecognition();
    }
}
