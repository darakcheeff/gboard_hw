package com.tech.gbhw.models;

public interface WatchTinyAsrCallback {
    void onStartRecognition();
    void onListening();
    void onText(boolean isFinal, String text, String langTag);
    void onStopRecognition();
    void onStartFailure();
}
