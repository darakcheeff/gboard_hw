package com.tech.gbhw.models;

public final class TinyAsrNative {
    private static volatile boolean loaded = false;

    public static synchronized void ensureLoaded() {
        if (!loaded) {
            System.loadLibrary("tinyasr_jni");
            loaded = true;
        }
    }

    public static native long nativeLoadFile(String asrPath, String vadPath, int threads);
    public static native void nativeFreeModels(long modelsPtr);
    public static native long nativeSessionNew(long modelsPtr, String lang);
    public static native long nativeSessionNewEx(long modelsPtr, String lang, int beam, int lowCpu);
    public static native String nativeSessionPush(long sessionPtr, float[] pcm, int count);
    public static native String nativeSessionFinish(long sessionPtr);
    public static native void nativeSessionFree(long sessionPtr);
}
