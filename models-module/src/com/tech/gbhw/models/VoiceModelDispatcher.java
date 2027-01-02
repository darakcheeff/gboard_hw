package com.tech.gbhw.models;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.util.Log;

public final class VoiceModelDispatcher {
    private static final String TAG = "GBHW_VoiceDispatch";

    private VoiceModelDispatcher() {}

    public static boolean isNetworkConnected(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getApplicationContext()
                    .getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            NetworkInfo info = cm.getActiveNetworkInfo();
            return info != null && info.isConnected();
        } catch (Throwable t) {
            return true;
        }
    }

    public static String resolveActiveEngine(Context ctx) {
        if (ModelPrefs.isUseGeminiLive(ctx)
                && !ModelPrefs.getGeminiApiKey(ctx).isEmpty()
                && isNetworkConnected(ctx)) {
            Log.i(TAG, "Resolved active engine: gemini_live");
            return ModelPrefs.ENGINE_GEMINI_LIVE;
        }
        String local = ModelPrefs.getLocalEngine(ctx);
        if (ModelPrefs.ENGINE_GIGAAM.equals(local) && !ModelPrefs.isGigaAmDownloaded(ctx)) {
            Log.i(TAG, "GigaAM not downloaded; falling back to built-in tinyasr");
            return ModelPrefs.ENGINE_TINYASR;
        }
        Log.i(TAG, "Resolved active engine: " + local);
        return local;
    }

    // All voice recognition is now handled by our modular engines (S3 / NewS3 disabled).
    public static boolean shouldUseCustomEngine(Context ctx) {
        return true;
    }

    public static boolean shouldUseNewS3(Context ctx) {
        return false;
    }

    public static boolean shouldUseClassicS3(Context ctx) {
        return false;
    }
}
