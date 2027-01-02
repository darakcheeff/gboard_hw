package com.tech.gbhw.models;

import android.content.Context;

public interface CustomSpeechEngine {
    void start(Context context, String languageTag, CustomSpeechCallback callback);
    void stopListening();
    void stopRecognition();
    void shutdown();

    final class Factory {
        private Factory() {}

        public static CustomSpeechEngine create(Context ctx, String engineId) {
            if (ModelPrefs.ENGINE_GEMINI_LIVE.equals(engineId)) {
                return new GeminiLiveEngine();
            }
            if (ModelPrefs.ENGINE_TINYASR.equals(engineId)) {
                return new TinyAsrEngine();
            }
            if (ModelPrefs.ENGINE_GIGAAM.equals(engineId)) {
                return new GigaAmEngine();
            }
            return new GeminiLiveEngine();
        }
    }
}
