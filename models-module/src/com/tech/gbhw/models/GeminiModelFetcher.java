package com.tech.gbhw.models;

import android.content.Context;
import android.util.Log;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

public final class GeminiModelFetcher {
    private static final String TAG = "GBHW_GeminiFetch";

    private GeminiModelFetcher() {}

    public static final class FetchResult {
        public final List<String> models;
        public final String error;

        public FetchResult(List<String> models, String error) {
            this.models = models;
            this.error = error;
        }
    }

    public static FetchResult fetchLiveModels(Context ctx, String apiKey, String baseUrl) {
        List<String> result = new ArrayList<>();
        if (apiKey == null || apiKey.trim().isEmpty()) {
            return new FetchResult(result, "Введите API-ключ AI Studio");
        }
        String cleanBase = (baseUrl == null || baseUrl.trim().isEmpty())
                ? ModelPrefs.DEFAULT_GEMINI_BASE_URL
                : baseUrl.trim();
        while (cleanBase.endsWith("/")) {
            cleanBase = cleanBase.substring(0, cleanBase.length() - 1);
        }

        HttpURLConnection conn = null;
        try {
            String pageToken = null;
            int pageCount = 0;
            do {
                StringBuilder urlStr = new StringBuilder(cleanBase)
                        .append("/v1beta/models?pageSize=100&key=")
                        .append(URLEncoder.encode(apiKey.trim(), "UTF-8"));
                if (pageToken != null && !pageToken.isEmpty()) {
                    urlStr.append("&pageToken=").append(URLEncoder.encode(pageToken, "UTF-8"));
                }
                URL url = new URL(urlStr.toString());
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(15000);

                int code = conn.getResponseCode();
                InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
                String body = readAll(is);
                conn.disconnect();
                conn = null;

                if (code < 200 || code >= 300) {
                    Log.w(TAG, "HTTP " + code + ": " + body);
                    return new FetchResult(result, "HTTP " + code + ": " + extractErrorMessage(body));
                }

                JSONObject root = new JSONObject(body);
                JSONArray models = root.optJSONArray("models");
                if (models != null) {
                    for (int i = 0; i < models.length(); i++) {
                        JSONObject m = models.optJSONObject(i);
                        if (m == null) continue;
                        String name = m.optString("name", "");
                        JSONArray methods = m.optJSONArray("supportedGenerationMethods");
                        if (name.isEmpty() || methods == null) continue;
                        boolean supportsLive = false;
                        for (int j = 0; j < methods.length(); j++) {
                            if ("bidiGenerateContent".equals(methods.optString(j))) {
                                supportsLive = true;
                                break;
                            }
                        }
                        if (supportsLive && !result.contains(name)) {
                            result.add(name);
                        }
                    }
                }
                pageToken = root.optString("nextPageToken", "");
                pageCount++;
            } while (pageToken != null && !pageToken.isEmpty() && pageCount < 5);

            // Sort: prefer newest flash live models first
            Collections.sort(result, new Comparator<String>() {
                @Override
                public int compare(String a, String b) {
                    int scoreA = scoreModel(a);
                    int scoreB = scoreModel(b);
                    if (scoreA != scoreB) return Integer.compare(scoreB, scoreA);
                    return b.compareTo(a);
                }
            });

            if (result.isEmpty()) {
                return new FetchResult(result, "Модели с поддержкой Live API (bidiGenerateContent) не найдены");
            }
            if (ctx != null) {
                ModelPrefs.setCachedGeminiModels(ctx, result);
            }
            return new FetchResult(result, null);
        } catch (Throwable t) {
            Log.e(TAG, "Failed to fetch Gemini Live models", t);
            return new FetchResult(result, t.getClass().getSimpleName() + ": " + t.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static int scoreModel(String name) {
        String lower = name.toLowerCase();
        int score = 0;
        if (lower.contains("live")) score += 50;
        if (lower.contains("flash")) score += 30;
        if (lower.contains("2.5")) score += 40;
        else if (lower.contains("3.")) score += 60;
        else if (lower.contains("2.0")) score += 20;
        if (lower.contains("exp") || lower.contains("preview")) score += 5;
        if (lower.contains("native-audio")) score -= 10; // text modality preferred for STT
        return score;
    }

    private static String extractErrorMessage(String body) {
        try {
            JSONObject obj = new JSONObject(body);
            JSONObject err = obj.optJSONObject("error");
            if (err != null) {
                String msg = err.optString("message", "");
                if (!msg.isEmpty()) return msg;
            }
        } catch (Throwable ignored) {}
        return body.length() > 160 ? body.substring(0, 160) : body;
    }

    private static String readAll(InputStream is) throws Exception {
        if (is == null) return "";
        BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) {
            sb.append(line).append('\n');
        }
        br.close();
        return sb.toString();
    }
}
