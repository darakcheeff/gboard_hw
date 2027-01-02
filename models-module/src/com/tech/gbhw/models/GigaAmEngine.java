package com.tech.gbhw.models;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.SileroVadModelConfig;
import com.k2fsa.sherpa.onnx.SpeechSegment;
import com.k2fsa.sherpa.onnx.Vad;
import com.k2fsa.sherpa.onnx.VadModelConfig;
import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

public final class GigaAmEngine implements CustomSpeechEngine {
    private static final String TAG = "GBHW_GigaAM";
    private static final int SAMPLE_RATE = 16000;
    private static final int VAD_WINDOW = 512;

    private static final Object MODEL_LOCK = new Object();
    private static OfflineRecognizer cachedRecognizer;
    private static String cachedModelPath;
    private static final long IDLE_UNLOAD_MS = 120_000L; // auto-free ~350MB RAM after 2 min idle
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static final Runnable unloadRunnable = new Runnable() {
        @Override
        public void run() {
            unloadNow();
        }
    };

    public static void unloadNow() {
        mainHandler.removeCallbacks(unloadRunnable);
        synchronized (MODEL_LOCK) {
            if (cachedRecognizer != null) {
                Log.i(TAG, "Unloading GigaAM-v3 from RAM");
                try { cachedRecognizer.release(); } catch (Throwable ignored) {}
                cachedRecognizer = null;
                cachedModelPath = null;
            }
        }
    }

    private static void scheduleIdleUnload() {
        mainHandler.removeCallbacks(unloadRunnable);
        mainHandler.postDelayed(unloadRunnable, IDLE_UNLOAD_MS);
    }

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean listening = new AtomicBoolean(false);
    private volatile AudioRecord audioRecord;
    private volatile Thread workerThread;

    private static OfflineRecognizer getOrLoadRecognizer(File modelFile, File tokensFile) {
        mainHandler.removeCallbacks(unloadRunnable);
        synchronized (MODEL_LOCK) {
            String path = modelFile.getAbsolutePath();
            if (cachedRecognizer != null && path.equals(cachedModelPath)) {
                return cachedRecognizer;
            }
            if (cachedRecognizer != null) {
                try { cachedRecognizer.release(); } catch (Throwable ignored) {}
                cachedRecognizer = null;
            }
            Log.i(TAG, "Loading GigaAM-v3 model: " + path);
            OfflineNemoEncDecCtcModelConfig nemo = OfflineNemoEncDecCtcModelConfig.builder()
                    .setModel(path)
                    .build();
            OfflineModelConfig modelConfig = OfflineModelConfig.builder()
                    .setNemo(nemo)
                    .setTokens(tokensFile.getAbsolutePath())
                    .setNumThreads(4)
                    .setProvider("cpu")
                    .setDebug(false)
                    .build();
            FeatureConfig feat = FeatureConfig.builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setFeatureDim(64)
                    .build();
            OfflineRecognizerConfig config = OfflineRecognizerConfig.builder()
                    .setFeatureConfig(feat)
                    .setOfflineModelConfig(modelConfig)
                    .setDecodingMethod("greedy_search")
                    .build();
            cachedRecognizer = new OfflineRecognizer(config);
            cachedModelPath = path;
            Log.i(TAG, "GigaAM-v3 loaded successfully");
            return cachedRecognizer;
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
        }, "gbhw-gigaam");
        workerThread.start();
    }

    private void runSession(Context ctx, String langTag, CustomSpeechCallback cb) {
        File dir = ModelPrefs.getModelDir(ctx, "gigaam");
        File modelFile = findFile(dir, "gigaam_v3_e2e_ctc_int8.onnx", ".onnx", "vad");
        File tokensFile = new File(dir, "tokens.txt");
        File vadFile = new File(dir, "silero_vad.onnx");

        if (modelFile == null || !modelFile.exists() || !tokensFile.exists() || !vadFile.exists()) {
            Log.e(TAG, "Missing GigaAM files in " + dir.getAbsolutePath());
            running.set(false);
            cb.onStartFailure();
            return;
        }

        Vad vad = null;
        AudioRecord rec = null;
        try {
            cb.onStartRecognition();
            OfflineRecognizer recognizer = getOrLoadRecognizer(modelFile, tokensFile);

            SileroVadModelConfig silero = SileroVadModelConfig.builder()
                    .setModel(vadFile.getAbsolutePath())
                    .setThreshold(0.5f)
                    .setMinSilenceDuration(0.45f)
                    .setMinSpeechDuration(0.25f)
                    .setWindowSize(VAD_WINDOW)
                    .setMaxSpeechDuration(20.0f)
                    .build();
            VadModelConfig vadCfg = VadModelConfig.builder()
                    .setSileroVadModelConfig(silero)
                    .setSampleRate(SAMPLE_RATE)
                    .setNumThreads(1)
                    .setProvider("cpu")
                    .setDebug(false)
                    .build();
            vad = new Vad(vadCfg);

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

            short[] pcm = new short[VAD_WINDOW];
            float[] floats = new float[VAD_WINDOW];
            boolean speechNotified = false;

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

                if (read == VAD_WINDOW) {
                    vad.acceptWaveform(floats);
                } else {
                    float[] slice = new float[read];
                    System.arraycopy(floats, 0, slice, 0, read);
                    vad.acceptWaveform(slice);
                }

                if (!speechNotified && vad.isSpeechDetected()) {
                    speechNotified = true;
                    cb.onRecognizing();
                }

                while (!vad.empty()) {
                    SpeechSegment seg = vad.front();
                    vad.pop();
                    decodeAndEmit(recognizer, seg.getSamples(), langTag, cb);
                    speechNotified = false;
                }
            }

            // Flush any trailing speech when user stops speaking
            vad.flush();
            while (!vad.empty()) {
                SpeechSegment seg = vad.front();
                vad.pop();
                decodeAndEmit(recognizer, seg.getSamples(), langTag, cb);
            }
        } catch (Throwable t) {
            Log.e(TAG, "GigaAM session error", t);
            if (running.get()) {
                cb.onStartFailure();
            }
        } finally {
            if (rec != null) {
                try { rec.stop(); } catch (Throwable ignored) {}
                try { rec.release(); } catch (Throwable ignored) {}
            }
            audioRecord = null;
            if (vad != null) {
                try { vad.release(); } catch (Throwable ignored) {}
            }
            scheduleIdleUnload();
            if (running.compareAndSet(true, false)) {
                cb.onStopRecognition();
            }
        }
    }

    private static void decodeAndEmit(OfflineRecognizer recognizer, float[] samples, String langTag, CustomSpeechCallback cb) {
        if (samples == null || samples.length < 800) return;
        OfflineStream stream = recognizer.createStream();
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE);
            recognizer.decode(stream);
            OfflineRecognizerResult res = recognizer.getResult(stream);
            if (res != null && res.getText() != null) {
                String text = res.getText().trim();
                if (!text.isEmpty()) {
                    Log.i(TAG, "GigaAM decoded: " + text);
                    cb.onText(true, text + " ", langTag);
                }
            }
        } finally {
            stream.release();
        }
    }

    private static File findFile(File dir, String preferred, String ext, String excludeSubstr) {
        File p = new File(dir, preferred);
        if (p.exists()) return p;
        File[] files = dir.listFiles();
        if (files == null) return null;
        for (File f : files) {
            String n = f.getName().toLowerCase();
            if (n.endsWith(ext) && (excludeSubstr == null || !n.contains(excludeSubstr))) {
                return f;
            }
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
