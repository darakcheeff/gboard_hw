package com.tech.gbhw.models;

public interface CustomSpeechCallback {
    void onStartRecognition();
    void onMicOpen();
    void onListening();
    void onRecognizing();
    void onAudioLevel(int level);
    void onText(boolean isFinal, String text, String langTag);
    void onStopListening();
    void onStopRecognition();
    void onStartFailure();
}
