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
        String primary = ModelPrefs.getPrimaryEngine(ctx);
        if (ModelPrefs.isCloudEngine(primary) && !isNetworkConnected(ctx)) {
            String offline = ModelPrefs.getOfflineEngine(ctx);
            if (!ModelPrefs.ENGINE_NONE.equals(offline)) {
                Log.i(TAG, "No network; falling back from " + primary + " to offline engine: " + offline);
                return offline;
            }
        }
        Log.i(TAG, "Resolved active engine: " + primary);
        return primary;
    }

    public static boolean shouldUseCustomEngine(Context ctx) {
        return ModelPrefs.isCustomEngine(resolveActiveEngine(ctx));
    }

    public static boolean shouldUseNewS3(Context ctx) {
        return ModelPrefs.ENGINE_NEWS3.equals(resolveActiveEngine(ctx));
    }

    public static boolean shouldUseClassicS3(Context ctx) {
        return ModelPrefs.ENGINE_S3.equals(resolveActiveEngine(ctx));
    }
}
