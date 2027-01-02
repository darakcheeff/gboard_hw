package com.tech.gbhw.models;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

public final class ModelPrefs {
    public static final String PREFS_NAME = "gbhw_voice_models";

    public static final String ENGINE_NEWS3 = "news3";
    public static final String ENGINE_S3 = "s3";
    public static final String ENGINE_GEMINI_LIVE = "gemini_live";
    public static final String ENGINE_TINYASR = "tinyasr";
    public static final String ENGINE_GIGAAM = "gigaam";
    public static final String ENGINE_NONE = "none";

    public static final String KEY_PRIMARY_ENGINE = "primary_engine";
    public static final String KEY_OFFLINE_ENGINE = "offline_engine";
    public static final String KEY_GEMINI_API_KEY = "gemini_api_key";
    public static final String KEY_GEMINI_BASE_URL = "gemini_base_url";
    public static final String KEY_GEMINI_MODEL = "gemini_model";
    public static final String KEY_GEMINI_MODELS_CACHE = "gemini_models_cache";

    public static final String DEFAULT_GEMINI_BASE_URL = "https://generativelanguage.googleapis.com";
    public static final String DEFAULT_GEMINI_MODEL = "models/gemini-2.0-flash-live-001";

    private ModelPrefs() {}

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static String getPrimaryEngine(Context ctx) {
        return prefs(ctx).getString(KEY_PRIMARY_ENGINE, ENGINE_NEWS3);
    }

    public static void setPrimaryEngine(Context ctx, String engine) {
        prefs(ctx).edit().putString(KEY_PRIMARY_ENGINE, engine).apply();
    }

    public static String getOfflineEngine(Context ctx) {
        return prefs(ctx).getString(KEY_OFFLINE_ENGINE, ENGINE_TINYASR);
    }

    public static void setOfflineEngine(Context ctx, String engine) {
        prefs(ctx).edit().putString(KEY_OFFLINE_ENGINE, engine).apply();
    }

    public static String getGeminiApiKey(Context ctx) {
        return prefs(ctx).getString(KEY_GEMINI_API_KEY, "").trim();
    }

    public static void setGeminiApiKey(Context ctx, String key) {
        prefs(ctx).edit().putString(KEY_GEMINI_API_KEY, key == null ? "" : key.trim()).apply();
    }

    public static String getGeminiBaseUrl(Context ctx) {
        String url = prefs(ctx).getString(KEY_GEMINI_BASE_URL, DEFAULT_GEMINI_BASE_URL).trim();
        if (url.isEmpty()) return DEFAULT_GEMINI_BASE_URL;
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    public static void setGeminiBaseUrl(Context ctx, String url) {
        prefs(ctx).edit().putString(KEY_GEMINI_BASE_URL, url == null ? "" : url.trim()).apply();
    }

    public static String getGeminiModel(Context ctx) {
        String m = prefs(ctx).getString(KEY_GEMINI_MODEL, "").trim();
        return m.isEmpty() ? DEFAULT_GEMINI_MODEL : m;
    }

    public static void setGeminiModel(Context ctx, String model) {
        prefs(ctx).edit().putString(KEY_GEMINI_MODEL, model == null ? "" : model.trim()).apply();
    }

    public static List<String> getCachedGeminiModels(Context ctx) {
        String raw = prefs(ctx).getString(KEY_GEMINI_MODELS_CACHE, "");
        List<String> list = new ArrayList<>();
        if (raw != null && !raw.isEmpty()) {
            for (String line : raw.split("\n")) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty()) {
                    list.add(trimmed);
                }
            }
        }
        return list;
    }

    public static void setCachedGeminiModels(Context ctx, List<String> models) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < models.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(models.get(i));
        }
        prefs(ctx).edit().putString(KEY_GEMINI_MODELS_CACHE, sb.toString()).apply();
    }

    public static File getModelsRootDir(Context ctx) {
        File ext = ctx.getApplicationContext().getExternalFilesDir("models");
        if (ext != null) {
            if (!ext.exists()) ext.mkdirs();
            return ext;
        }
        File internal = new File(ctx.getApplicationContext().getFilesDir(), "models");
        if (!internal.exists()) internal.mkdirs();
        return internal;
    }

    public static File getModelDir(Context ctx, String subDir) {
        File dir = new File(getModelsRootDir(ctx), subDir);
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static boolean isCloudEngine(String engine) {
        return ENGINE_NEWS3.equals(engine)
                || ENGINE_S3.equals(engine)
                || ENGINE_GEMINI_LIVE.equals(engine);
    }

    public static boolean isCustomEngine(String engine) {
        return ENGINE_GEMINI_LIVE.equals(engine)
                || ENGINE_TINYASR.equals(engine)
                || ENGINE_GIGAAM.equals(engine);
    }
}
