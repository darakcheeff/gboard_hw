package com.tech.gbhw.models;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Log;
import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

public final class TinyAsrEngine implements CustomSpeechEngine {
    private static final String TAG = "GBHW_TinyASR";
    private static final int SAMPLE_RATE = 16000;
    private static final int CHUNK_SAMPLES = 1600; // 100ms

    private static final Object MODEL_LOCK = new Object();
    private static long cachedModelsPtr = 0;
    private static String cachedAsrPath = null;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean listening = new AtomicBoolean(false);
    private volatile AudioRecord audioRecord;
    private volatile Thread workerThread;

    private static long getOrLoadModels(File asrFile, File vadFile) {
        synchronized (MODEL_LOCK) {
            String path = asrFile.getAbsolutePath();
            if (cachedModelsPtr != 0 && path.equals(cachedAsrPath)) {
                return cachedModelsPtr;
            }
            TinyAsrNative.ensureLoaded();
            if (cachedModelsPtr != 0) {
                TinyAsrNative.nativeFreeModels(cachedModelsPtr);
                cachedModelsPtr = 0;
            }
            Log.i(TAG, "Loading TinyASR model: " + path);
            long ptr = TinyAsrNative.nativeLoadFile(path, vadFile.getAbsolutePath(), 2);
            if (ptr != 0) {
                cachedModelsPtr = ptr;
                cachedAsrPath = path;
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
        workerThread = new Thread(new Runnable() {
            @Override
            public void run() {
                runSession(context, languageTag, callback);
            }
        }, "gbhw-tinyasr");
        workerThread.start();
    }

    private void runSession(Context ctx, String langTag, CustomSpeechCallback cb) {
        File dir = ModelPrefs.getModelDir(ctx, "tinyasr");
        File asrFile = findTzfFile(dir);
        File vadFile = new File(dir, "silero_vad.onnx");
        if (asrFile == null || !asrFile.exists() || !vadFile.exists()) {
            Log.e(TAG, "Missing TinyASR files in " + dir.getAbsolutePath());
            running.set(false);
            cb.onStartFailure();
            return;
        }

        String shortLang = extractShortLang(langTag);
        long sessionPtr = 0;
        AudioRecord rec = null;
        try {
            cb.onStartRecognition();
            long modelsPtr = getOrLoadModels(asrFile, vadFile);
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
            int bufSize = Math.max(minBuf * 2, SAMPLE_RATE * 2 / 4);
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

            short[] pcm = new short[CHUNK_SAMPLES];
            float[] floats = new float[CHUNK_SAMPLES];
            boolean notifiedRecognizing = false;

            while (running.get() && listening.get()) {
                int read = rec.read(pcm, 0, pcm.length);
                if (read <= 0) continue;

                long sum = 0;
                for (int i = 0; i < read; i++) {
                    floats[i] = pcm[i] / 32768.0f;
                    sum += Math.abs(pcm[i]);
                }
                int avg = (int) (sum / read);
                cb.onAudioLevel(Math.min(100, (avg * 100) / 4000));

                String eventsJson = TinyAsrNative.nativeSessionPush(sessionPtr, floats, read);
                if (eventsJson != null && !eventsJson.isEmpty()) {
                    if (handleEvents(eventsJson, langTag, cb, !notifiedRecognizing)) {
                        notifiedRecognizing = true;
                    }
                }
            }

            String finalJson = TinyAsrNative.nativeSessionFinish(sessionPtr);
            if (finalJson != null && !finalJson.isEmpty()) {
                handleEvents(finalJson, langTag, cb, !notifiedRecognizing);
            }
        } catch (Throwable t) {
            Log.e(TAG, "TinyASR session error", t);
            if (running.get()) {
                cb.onStartFailure();
            }
        } finally {
            if (rec != null) {
                try { rec.stop(); } catch (Throwable ignored) {}
                try { rec.release(); } catch (Throwable ignored) {}
            }
            audioRecord = null;
            if (sessionPtr != 0) {
                TinyAsrNative.nativeSessionFree(sessionPtr);
            }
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

    private static File findTzfFile(File dir) {
        File preferred = new File(dir, "en-ru-uk.tzf");
        if (preferred.exists()) return preferred;
        File[] files = dir.listFiles();
        if (files == null) return null;
        for (File f : files) {
            if (f.getName().toLowerCase().endsWith(".tzf")) return f;
        }
        return null;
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
