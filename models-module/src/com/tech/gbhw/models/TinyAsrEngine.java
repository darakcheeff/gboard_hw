package com.tech.gbhw.models;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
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

public final class TinyAsrEngine implements CustomSpeechEngine {
    private static final String TAG = "GBHW_TinyASR";
    private static final int SAMPLE_RATE = 16000;
    private static final int CHUNK_SAMPLES = 1600; // 100ms
    private static final long IDLE_UNLOAD_MS = 120_000L; // auto-free RAM after 2 min idle

    private static final Object MODEL_LOCK = new Object();
    private static long cachedModelsPtr = 0;
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static final Runnable unloadRunnable = new Runnable() {
        @Override
        public void run() {
            unloadNow();
        }
    };

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean listening = new AtomicBoolean(false);
    private volatile AudioRecord audioRecord;

    public static void unloadNow() {
        mainHandler.removeCallbacks(unloadRunnable);
        synchronized (MODEL_LOCK) {
            if (cachedModelsPtr != 0) {
                Log.i(TAG, "Unloading TinyASR from RAM");
                TinyAsrNative.nativeFreeModels(cachedModelsPtr);
                cachedModelsPtr = 0;
            }
        }
    }

    private static void scheduleIdleUnload() {
        mainHandler.removeCallbacks(unloadRunnable);
        mainHandler.postDelayed(unloadRunnable, IDLE_UNLOAD_MS);
    }

    private static void ensureExtracted(Context ctx, String assetName, File outFile) throws Exception {
        if (outFile.exists() && outFile.length() > 100_000) {
            return;
        }
        File dir = outFile.getParentFile();
        if (dir != null && !dir.exists()) dir.mkdirs();
        File tmp = new File(dir, outFile.getName() + ".tmp");
        Log.i(TAG, "Extracting built-in asset " + assetName + " -> " + outFile.getAbsolutePath());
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
    }

    private static long getOrLoadModels(Context ctx) throws Exception {
        mainHandler.removeCallbacks(unloadRunnable);
        synchronized (MODEL_LOCK) {
            if (cachedModelsPtr != 0) {
                return cachedModelsPtr;
            }
            File dir = ModelPrefs.getModelDir(ctx, "tinyasr");
            File asrFile = new File(dir, "en-ru-uk.tzf");
            File vadFile = new File(dir, "silero_vad.onnx");
            ensureExtracted(ctx, "tinyasr/en-ru-uk.tzf.gz", asrFile);
            ensureExtracted(ctx, "tinyasr/silero_vad.onnx.gz", vadFile);

            TinyAsrNative.ensureLoaded();
            Log.i(TAG, "Loading TinyASR model: " + asrFile.getAbsolutePath());
            long ptr = TinyAsrNative.nativeLoadFile(asrFile.getAbsolutePath(), vadFile.getAbsolutePath(), 2);
            if (ptr != 0) {
                cachedModelsPtr = ptr;
                Log.i(TAG, "TinyASR loaded successfully");
            }
            return ptr;
        }
    }

    @Override
    public void start(final Context context, final String languageTag, final CustomSpeechCallback callback) {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        listening.set(true);
        new Thread(new Runnable() {
            @Override
            public void run() {
                runSession(context, languageTag, callback);
            }
        }, "gbhw-tinyasr").start();
    }

    private void runSession(Context ctx, String langTag, final CustomSpeechCallback cb) {
        String shortLang = extractShortLang(langTag);
        long sessionPtr = 0;
        AudioRecord rec = null;
        final LinkedBlockingQueue<float[]> audioQueue = new LinkedBlockingQueue<>(300);
        final AtomicBoolean captureDone = new AtomicBoolean(false);
        Thread captureThread = null;

        try {
            cb.onStartRecognition();
            long modelsPtr = getOrLoadModels(ctx);
            if (modelsPtr == 0) {
                cb.onStartFailure();
                return;
            }

            sessionPtr = TinyAsrNative.nativeSessionNew(modelsPtr, shortLang);
            if (sessionPtr == 0 && !"ru".equals(shortLang)) {
                sessionPtr = TinyAsrNative.nativeSessionNew(modelsPtr, "ru");
            }
            if (sessionPtr == 0) {
                Log.e(TAG, "Failed to create TinyASR session for lang=" + shortLang);
                cb.onStartFailure();
                return;
            }

            int minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(minBuf * 4, SAMPLE_RATE * 2);
            rec = new AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize);
            audioRecord = rec;
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialize");
                cb.onStartFailure();
                return;
            }

            cb.onMicOpen();
            cb.onListening();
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
                            long sum = 0;
                            for (int i = 0; i < read; i++) {
                                floats[i] = pcm[i] / 32768.0f;
                                sum += Math.abs(pcm[i]);
                            }
                            int avg = (int) (sum / read);
                            cb.onAudioLevel(Math.min(100, (avg * 100) / 4000));
                            audioQueue.offer(floats);
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        captureDone.set(true);
                    }
                }
            }, "gbhw-tinyasr-audio");
            captureThread.start();

            boolean notifiedRecognizing = false;
            while (running.get() && (!captureDone.get() || !audioQueue.isEmpty())) {
                float[] chunk = audioQueue.poll(50, TimeUnit.MILLISECONDS);
                if (chunk == null) continue;
                String eventsJson = TinyAsrNative.nativeSessionPush(sessionPtr, chunk, chunk.length);
                if (running.get() && eventsJson != null && !eventsJson.isEmpty()) {
                    if (handleEvents(eventsJson, langTag, cb, !notifiedRecognizing)) {
                        notifiedRecognizing = true;
                    }
                }
            }

            if (running.get()) {
                String finalJson = TinyAsrNative.nativeSessionFinish(sessionPtr);
                if (running.get() && finalJson != null && !finalJson.isEmpty()) {
                    handleEvents(finalJson, langTag, cb, !notifiedRecognizing);
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "TinyASR session error", t);
            if (running.get()) {
                cb.onStartFailure();
            }
        } finally {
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
            scheduleIdleUnload();
            if (running.compareAndSet(true, false)) {
                cb.onStopRecognition();
            }
        }
    }

    private static boolean handleEvents(String json, String langTag, CustomSpeechCallback cb, boolean notifyRec) {
        boolean emitted = false;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject ev = arr.optJSONObject(i);
                if (ev == null) continue;
                String type = ev.optString("type", "");
                if ("commit".equals(type)) {
                    String text = joinWords(ev.optJSONArray("words"));
                    if (!text.isEmpty()) {
                        if (notifyRec && !emitted) cb.onRecognizing();
                        emitted = true;
                        Log.i(TAG, "TinyASR commit: " + text);
                        cb.onText(true, text + " ", langTag);
                    }
                } else if ("partial".equals(type)) {
                    String open = joinWords(ev.optJSONArray("open"));
                    String tail = joinWords(ev.optJSONArray("tail"));
                    String combined = (open.isEmpty() ? tail : (tail.isEmpty() ? open : open + " " + tail)).trim();
                    if (!combined.isEmpty()) {
                        if (notifyRec && !emitted) cb.onRecognizing();
                        emitted = true;
                        cb.onText(false, combined, langTag);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to parse TinyASR events: " + t.getMessage());
        }
        return emitted;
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
            if (sb.length() > 0 && !join) {
                sb.append(' ');
            }
            sb.append(t);
        }
        return sb.toString().trim();
    }

    private static String extractShortLang(String langTag) {
        if (langTag == null || langTag.isEmpty()) return "ru";
        int idx = langTag.indexOf('-');
        if (idx < 0) idx = langTag.indexOf('_');
        String code = (idx > 0 ? langTag.substring(0, idx) : langTag).toLowerCase();
        if ("ru".equals(code) || "en".equals(code) || "uk".equals(code)) {
            return code;
        }
        return "ru";
    }

    @Override
    public void stopListening() {
        listening.set(false);
    }

    @Override
    public void stopRecognition() {
        listening.set(false);
        running.set(false);
        AudioRecord rec = audioRecord;
        if (rec != null) {
            try { rec.stop(); } catch (Throwable ignored) {}
        }
    }

    @Override
    public void shutdown() {
        stopRecognition();
    }
}
