package com.tech.gbhw.models;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Base64;
import android.util.Log;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.json.JSONArray;
import org.json.JSONObject;

public final class GeminiLiveEngine implements CustomSpeechEngine {
    private static final String TAG = "GBHW_GeminiLive";
    private static final int SAMPLE_RATE = 16000;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean listening = new AtomicBoolean(false);
    private final Object writeLock = new Object();

    private volatile Socket socket;
    private volatile OutputStream out;
    private volatile AudioRecord audioRecord;
    private volatile Thread workerThread;
    private volatile Thread audioThread;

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
        }, "gbhw-gemini-live");
        workerThread.start();
    }

    private void runSession(Context ctx, String langTag, CustomSpeechCallback cb) {
        String apiKey = ModelPrefs.getGeminiApiKey(ctx);
        if (apiKey.isEmpty()) {
            Log.e(TAG, "Gemini API key is empty");
            running.set(false);
            cb.onStartFailure();
            return;
        }

        String baseUrl = ModelPrefs.getGeminiBaseUrl(ctx);
        String model = ModelPrefs.getGeminiModel(ctx);
        if (ModelPrefs.getCachedGeminiModels(ctx).isEmpty()) {
            GeminiModelFetcher.FetchResult fetched = GeminiModelFetcher.fetchLiveModels(ctx, apiKey, baseUrl);
            if (fetched.models != null && !fetched.models.isEmpty()) {
                model = fetched.models.get(0);
                ModelPrefs.setGeminiModel(ctx, model);
            }
        }
        if (!model.startsWith("models/")) {
            model = "models/" + model;
        }

        try {
            cb.onStartRecognition();
            connectWebSocket(baseUrl, apiKey);
            sendSetup(model, langTag);

            InputStream in = new BufferedInputStream(socket.getInputStream());
            // Wait for setupComplete
            String setupResp = readWsMessage(in);
            Log.i(TAG, "Setup response: " + (setupResp != null ? setupResp : "null"));
            if (setupResp == null) {
                throw new IOException("Server closed WebSocket right after setup");
            }

            cb.onMicOpen();
            cb.onListening();
            startAudioLoop(cb);

            StringBuilder inputTranscript = new StringBuilder();
            StringBuilder modelText = new StringBuilder();
            boolean firstChunk = true;
            int msgCount = 0;
            while (running.get()) {
                String msg = readWsMessage(in);
                if (msg == null) break;
                msgCount++;
                if (msgCount <= 10) {
                    String preview = msg.length() > 240 ? msg.substring(0, 240) + "..." : msg;
                    Log.i(TAG, "WS recv #" + msgCount + ": " + preview);
                }
                try {
                    JSONObject root = new JSONObject(msg);
                    JSONObject serverContent = root.optJSONObject("serverContent");
                    if (serverContent != null) {
                        JSONObject inTr = serverContent.optJSONObject("inputTranscription");
                        if (inTr != null) {
                            String t = inTr.optString("text", "");
                            if (!t.isEmpty()) {
                                if (firstChunk) {
                                    cb.onRecognizing();
                                    firstChunk = false;
                                }
                                inputTranscript.append(t);
                                Log.i(TAG, "GeminiLive inputTranscription: " + inputTranscript.toString());
                                cb.onText(false, inputTranscript.toString(), langTag);
                            }
                        }

                        if (inputTranscript.length() == 0) {
                            JSONObject modelTurn = serverContent.optJSONObject("modelTurn");
                            if (modelTurn != null) {
                                JSONArray parts = modelTurn.optJSONArray("parts");
                                if (parts != null) {
                                    for (int i = 0; i < parts.length(); i++) {
                                        JSONObject part = parts.optJSONObject(i);
                                        if (part == null) continue;
                                        String t = part.optString("text", "");
                                        if (!t.isEmpty()) {
                                            if (firstChunk) {
                                                cb.onRecognizing();
                                                firstChunk = false;
                                            }
                                            modelText.append(t);
                                            cb.onText(false, modelText.toString(), langTag);
                                        }
                                    }
                                }
                            }
                        }

                        if (serverContent.optBoolean("turnComplete", false)
                                || serverContent.optBoolean("generationComplete", false)) {
                            String finalText = (inputTranscript.length() > 0
                                    ? inputTranscript.toString() : modelText.toString()).trim();
                            if (!finalText.isEmpty()) {
                                Log.i(TAG, "GeminiLive commit: " + finalText);
                                cb.onText(true, finalText + " ", langTag);
                            }
                            inputTranscript.setLength(0);
                            modelText.setLength(0);
                            firstChunk = true;
                        }
                    }
                } catch (Throwable parseErr) {
                    Log.w(TAG, "Parse error: " + parseErr.getMessage());
                }
            }
            String leftover = (inputTranscript.length() > 0
                    ? inputTranscript.toString() : modelText.toString()).trim();
            if (!leftover.isEmpty()) {
                cb.onText(true, leftover, langTag);
            }
        } catch (Throwable t) {
            Log.e(TAG, "Gemini Live session error", t);
            if (running.get()) {
                cb.onStartFailure();
            }
        } finally {
            closeResources();
            if (running.compareAndSet(true, false)) {
                cb.onStopRecognition();
            }
        }
    }

    private void connectWebSocket(String baseUrl, String apiKey) throws Exception {
        URI uri = URI.create(baseUrl);
        String scheme = uri.getScheme() == null ? "https" : uri.getScheme().toLowerCase();
        boolean useTls = "https".equals(scheme) || "wss".equals(scheme);
        String host = uri.getHost();
        int port = uri.getPort();
        if (port <= 0) port = useTls ? 443 : 80;
        String basePath = uri.getRawPath();
        if (basePath == null) basePath = "";
        while (basePath.endsWith("/")) {
            basePath = basePath.substring(0, basePath.length() - 1);
        }

        String wsPath = basePath
                + "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key="
                + URLEncoder.encode(apiKey, "UTF-8");

        Socket s;
        if (useTls) {
            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            SSLSocket ssl = (SSLSocket) factory.createSocket(host, port);
            ssl.setSoTimeout(30000);
            ssl.startHandshake();
            s = ssl;
        } else {
            s = new Socket(host, port);
            s.setSoTimeout(30000);
        }
        this.socket = s;
        this.out = s.getOutputStream();

        byte[] keyBytes = new byte[16];
        new SecureRandom().nextBytes(keyBytes);
        String wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP);

        String hostHeader = ((useTls && port == 443) || (!useTls && port == 80)) ? host : (host + ":" + port);
        String req = "GET " + wsPath + " HTTP/1.1\r\n"
                + "Host: " + hostHeader + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + wsKey + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n\r\n";
        out.write(req.getBytes("UTF-8"));
        out.flush();

        InputStream rawIn = s.getInputStream();
        String statusLine = readHeaderLine(rawIn);
        if (statusLine == null || !statusLine.contains("101")) {
            throw new IOException("WebSocket upgrade failed: " + statusLine);
        }
        String line;
        while ((line = readHeaderLine(rawIn)) != null && !line.isEmpty()) {
            // consume response headers
        }
        s.setSoTimeout(0);
    }

    private void sendSetup(String model, String langTag) throws Exception {
        JSONObject setup = new JSONObject();
        setup.put("model", model);

        JSONObject genConfig = new JSONObject();
        JSONArray modalities = new JSONArray();
        modalities.put("AUDIO");
        genConfig.put("responseModalities", modalities);
        setup.put("generationConfig", genConfig);

        // Enable native verbatim user speech transcription on all Gemini Live models
        setup.put("inputAudioTranscription", new JSONObject());

        JSONObject sysInst = new JSONObject();
        JSONArray parts = new JSONArray();
        JSONObject part = new JSONObject();
        part.put("text", "Stay completely silent. Do not speak or reply.");
        parts.put(part);
        sysInst.put("parts", parts);
        setup.put("systemInstruction", sysInst);

        JSONObject root = new JSONObject();
        root.put("setup", setup);
        Log.i(TAG, "Sending setup for model=" + model + " (AUDIO + inputAudioTranscription)");
        sendWsText(root.toString());
    }

    private void startAudioLoop(final CustomSpeechCallback cb) {
        audioThread = new Thread(new Runnable() {
            @Override
            public void run() {
                int minBuf = AudioRecord.getMinBufferSize(
                        SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                int bufSize = Math.max(minBuf * 2, SAMPLE_RATE * 2 / 5); // >= 200ms
                AudioRecord rec = null;
                try {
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
                    rec.startRecording();
                    byte[] pcm = new byte[3200]; // 100ms at 16kHz 16-bit mono
                    int sentChunks = 0;
                    while (running.get() && listening.get()) {
                        int read = rec.read(pcm, 0, pcm.length);
                        if (read > 0) {
                            cb.onAudioLevel(computeLevel(pcm, read));
                            String b64 = Base64.encodeToString(pcm, 0, read, Base64.NO_WRAP);
                            JSONObject audioObj = new JSONObject();
                            audioObj.put("mimeType", "audio/pcm;rate=16000");
                            audioObj.put("data", b64);
                            JSONObject rt = new JSONObject();
                            rt.put("audio", audioObj);
                            JSONObject msg = new JSONObject();
                            msg.put("realtimeInput", rt);
                            sendWsText(msg.toString());
                            sentChunks++;
                            if (sentChunks == 1) {
                                Log.i(TAG, "Started streaming PCM audio chunks (realtimeInput.audio)");
                            }
                        }
                    }
                } catch (Throwable t) {
                    if (running.get()) {
                        Log.w(TAG, "Audio loop ended: " + t.getMessage());
                    }
                } finally {
                    if (rec != null) {
                        try { rec.stop(); } catch (Throwable ignored) {}
                        try { rec.release(); } catch (Throwable ignored) {}
                    }
                }
            }
        }, "gbhw-gemini-audio");
        audioThread.start();
    }

    private static int computeLevel(byte[] pcm, int len) {
        long sum = 0;
        int samples = len / 2;
        for (int i = 0; i + 1 < len; i += 2) {
            short s = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            sum += Math.abs(s);
        }
        if (samples == 0) return 0;
        int avg = (int) (sum / samples);
        int level = (int) (Math.min(100, (avg * 100) / 4000));
        return Math.max(0, level);
    }

    private void sendWsText(String text) throws IOException {
        sendWsFrame(0x1, text.getBytes("UTF-8"));
    }

    private void sendWsFrame(int opcode, byte[] payload) throws IOException {
        OutputStream os = this.out;
        if (os == null) return;
        synchronized (writeLock) {
            ByteArrayOutputStream frame = new ByteArrayOutputStream(payload.length + 14);
            frame.write(0x80 | (opcode & 0x0F));
            int len = payload.length;
            if (len <= 125) {
                frame.write(0x80 | len);
            } else if (len <= 65535) {
                frame.write(0x80 | 126);
                frame.write((len >> 8) & 0xFF);
                frame.write(len & 0xFF);
            } else {
                frame.write(0x80 | 127);
                for (int i = 7; i >= 0; i--) {
                    frame.write((int) (((long) len >> (8 * i)) & 0xFF));
                }
            }
            byte[] mask = new byte[4];
            new SecureRandom().nextBytes(mask);
            frame.write(mask);
            for (int i = 0; i < payload.length; i++) {
                frame.write(payload[i] ^ mask[i & 3]);
            }
            os.write(frame.toByteArray());
            os.flush();
        }
    }

    private String readWsMessage(InputStream in) throws IOException {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        while (true) {
            int b0 = in.read();
            if (b0 < 0) return null;
            int b1 = in.read();
            if (b1 < 0) return null;
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0F;
            boolean masked = (b1 & 0x80) != 0;
            long payloadLen = b1 & 0x7F;
            if (payloadLen == 126) {
                int h = in.read();
                int l = in.read();
                if (h < 0 || l < 0) return null;
                payloadLen = ((h & 0xFF) << 8) | (l & 0xFF);
            } else if (payloadLen == 127) {
                payloadLen = 0;
                for (int i = 0; i < 8; i++) {
                    int b = in.read();
                    if (b < 0) return null;
                    payloadLen = (payloadLen << 8) | (b & 0xFF);
                }
            }
            byte[] mask = null;
            if (masked) {
                mask = new byte[4];
                readFully(in, mask);
            }
            byte[] data = new byte[(int) payloadLen];
            readFully(in, data);
            if (masked && mask != null) {
                for (int i = 0; i < data.length; i++) {
                    data[i] ^= mask[i & 3];
                }
            }
            if (opcode == 0x8) { // close
                int closeCode = -1;
                String reason = "";
                if (data.length >= 2) {
                    closeCode = ((data[0] & 0xFF) << 8) | (data[1] & 0xFF);
                    if (data.length > 2) {
                        reason = new String(data, 2, data.length - 2, "UTF-8");
                    }
                }
                Log.w(TAG, "WebSocket closed by server: code=" + closeCode + " reason=" + reason);
                return null;
            } else if (opcode == 0x9) { // ping -> pong
                sendWsFrame(0xA, data);
                continue;
            } else if (opcode == 0xA) { // pong
                continue;
            }
            message.write(data);
            if (fin) {
                return message.toString("UTF-8");
            }
        }
    }

    private static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) throw new IOException("Unexpected EOF");
            off += n;
        }
    }

    private static String readHeaderLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int prev = -1;
        while (true) {
            int c = in.read();
            if (c < 0) return baos.size() == 0 ? null : baos.toString("UTF-8");
            if (c == '\n') {
                byte[] bytes = baos.toByteArray();
                int end = bytes.length;
                if (end > 0 && bytes[end - 1] == '\r') end--;
                return new String(bytes, 0, end, "UTF-8");
            }
            baos.write(c);
            prev = c;
        }
    }

    @Override
    public void stopListening() {
        listening.set(false);
    }

    @Override
    public void stopRecognition() {
        listening.set(false);
        running.set(false);
        closeResources();
    }

    @Override
    public void shutdown() {
        stopRecognition();
    }

    private void closeResources() {
        AudioRecord rec = audioRecord;
        audioRecord = null;
        if (rec != null) {
            try { rec.stop(); } catch (Throwable ignored) {}
            try { rec.release(); } catch (Throwable ignored) {}
        }
        Socket s = socket;
        socket = null;
        out = null;
        if (s != null) {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }
}
