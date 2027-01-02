package com.tech.gbhw.models;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

public final class ModelsSettingsActivity extends Activity {

    private static final String[] PRIMARY_IDS = {
            ModelPrefs.ENGINE_NEWS3,
            ModelPrefs.ENGINE_S3,
            ModelPrefs.ENGINE_GEMINI_LIVE,
            ModelPrefs.ENGINE_TINYASR,
            ModelPrefs.ENGINE_GIGAAM
    };
    private static final String[] PRIMARY_LABELS = {
            "Google NewS3 (gRPC, облако)",
            "Google S3 Classic (HTTP, облако)",
            "Gemini Live (AI Studio, облако)",
            "Telegram TinyASR (локально, офлайн)",
            "Сбер GigaAM (локально, офлайн)"
    };

    private static final String[] OFFLINE_IDS = {
            ModelPrefs.ENGINE_TINYASR,
            ModelPrefs.ENGINE_GIGAAM,
            ModelPrefs.ENGINE_NONE
    };
    private static final String[] OFFLINE_LABELS = {
            "Telegram TinyASR",
            "Сбер GigaAM",
            "Отключён"
    };

    private EditText etApiKey;
    private EditText etBaseUrl;
    private Spinner spGeminiModels;
    private TextView tvGeminiStatus;
    private TextView tvLocalStatus;
    private List<String> geminiModels = new ArrayList<>();
    private ArrayAdapter<String> geminiAdapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Модели распознавания речи");

        int pad = dp(16);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        // --- Primary Engine ---
        root.addView(sectionHeader("Основной движок"));
        Spinner spPrimary = new Spinner(this);
        spPrimary.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, PRIMARY_LABELS));
        String curPrimary = ModelPrefs.getPrimaryEngine(this);
        for (int i = 0; i < PRIMARY_IDS.length; i++) {
            if (PRIMARY_IDS[i].equals(curPrimary)) {
                spPrimary.setSelection(i);
                break;
            }
        }
        spPrimary.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                ModelPrefs.setPrimaryEngine(ModelsSettingsActivity.this, PRIMARY_IDS[pos]);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        root.addView(spPrimary);

        // --- Offline Fallback Engine ---
        root.addView(sectionHeader("Резервный офлайн-движок (без интернета)"));
        Spinner spOffline = new Spinner(this);
        spOffline.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, OFFLINE_LABELS));
        String curOffline = ModelPrefs.getOfflineEngine(this);
        for (int i = 0; i < OFFLINE_IDS.length; i++) {
            if (OFFLINE_IDS[i].equals(curOffline)) {
                spOffline.setSelection(i);
                break;
            }
        }
        spOffline.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                ModelPrefs.setOfflineEngine(ModelsSettingsActivity.this, OFFLINE_IDS[pos]);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        root.addView(spOffline);

        // --- Gemini Live section ---
        root.addView(sectionHeader("Gemini Live (Google AI Studio)"));

        root.addView(label("API-ключ AI Studio:"));
        etApiKey = new EditText(this);
        etApiKey.setHint("AIzaSy...");
        etApiKey.setSingleLine(true);
        etApiKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        etApiKey.setText(ModelPrefs.getGeminiApiKey(this));
        root.addView(etApiKey);

        root.addView(label("Base URL (для прокси, опционально):"));
        etBaseUrl = new EditText(this);
        etBaseUrl.setHint(ModelPrefs.DEFAULT_GEMINI_BASE_URL);
        etBaseUrl.setSingleLine(true);
        etBaseUrl.setText(ModelPrefs.getGeminiBaseUrl(this));
        root.addView(etBaseUrl);

        Button btnSaveAndFetch = new Button(this);
        btnSaveAndFetch.setText("Сохранить ключ и загрузить актуальные модели");
        btnSaveAndFetch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveGeminiFields();
                fetchModelsAsync();
            }
        });
        root.addView(btnSaveAndFetch);

        tvGeminiStatus = label("");
        root.addView(tvGeminiStatus);

        root.addView(label("Выбранная модель Gemini Live:"));
        spGeminiModels = new Spinner(this);
        geminiModels.addAll(ModelPrefs.getCachedGeminiModels(this));
        String savedModel = ModelPrefs.getGeminiModel(this);
        if (geminiModels.isEmpty()) {
            geminiModels.add(savedModel);
        }
        geminiAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, geminiModels);
        spGeminiModels.setAdapter(geminiAdapter);
        int selIdx = geminiModels.indexOf(savedModel);
        if (selIdx >= 0) spGeminiModels.setSelection(selIdx);
        spGeminiModels.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (pos >= 0 && pos < geminiModels.size()) {
                    ModelPrefs.setGeminiModel(ModelsSettingsActivity.this, geminiModels.get(pos));
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        root.addView(spGeminiModels);

        // --- Local Models Status ---
        root.addView(sectionHeader("Локальные модели (файлы на устройстве)"));
        tvLocalStatus = label("");
        root.addView(tvLocalStatus);
        refreshLocalStatus();

        Button btnRefresh = new Button(this);
        btnRefresh.setText("Обновить статус локальных файлов");
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshLocalStatus();
                Toast.makeText(ModelsSettingsActivity.this, "Статус обновлён", Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(btnRefresh);

        setContentView(scroll);
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveGeminiFields();
    }

    private void saveGeminiFields() {
        if (etApiKey != null) ModelPrefs.setGeminiApiKey(this, etApiKey.getText().toString());
        if (etBaseUrl != null) ModelPrefs.setGeminiBaseUrl(this, etBaseUrl.getText().toString());
    }

    private void fetchModelsAsync() {
        final String key = etApiKey.getText().toString().trim();
        final String base = etBaseUrl.getText().toString().trim();
        tvGeminiStatus.setText("Загрузка списка моделей...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final GeminiModelFetcher.FetchResult res =
                        GeminiModelFetcher.fetchLiveModels(ModelsSettingsActivity.this, key, base);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (res.error != null) {
                            tvGeminiStatus.setText("Ошибка: " + res.error);
                            return;
                        }
                        geminiModels.clear();
                        geminiModels.addAll(res.models);
                        geminiAdapter.notifyDataSetChanged();
                        if (!geminiModels.isEmpty()) {
                            String cur = ModelPrefs.getGeminiModel(ModelsSettingsActivity.this);
                            int idx = geminiModels.indexOf(cur);
                            if (idx < 0) {
                                idx = 0;
                                ModelPrefs.setGeminiModel(ModelsSettingsActivity.this, geminiModels.get(0));
                            }
                            spGeminiModels.setSelection(idx);
                            tvGeminiStatus.setText("Найдено моделей Live API: " + geminiModels.size());
                        }
                    }
                });
            }
        }).start();
    }

    private void refreshLocalStatus() {
        File root = ModelPrefs.getModelsRootDir(this);
        File tinyDir = ModelPrefs.getModelDir(this, "tinyasr");
        File gigaDir = ModelPrefs.getModelDir(this, "gigaam");
        StringBuilder sb = new StringBuilder();
        sb.append("Папка хранения:\n").append(root.getAbsolutePath()).append("\n\n");
        sb.append("• Telegram TinyASR: ").append(describeDir(tinyDir)).append("\n");
        sb.append("• Сбер GigaAM: ").append(describeDir(gigaDir));
        tvLocalStatus.setText(sb.toString());
    }

    private static String describeDir(File dir) {
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) return "не загружена";
        long total = 0;
        for (File f : files) {
            if (f.isFile()) total += f.length();
        }
        return "найдено файлов: " + files.length + " (" + (total / (1024 * 1024)) + " МБ)";
    }

    private TextView sectionHeader(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(16);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, dp(16), 0, dp(6));
        return tv;
    }

    private TextView label(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTextColor(Color.GRAY);
        tv.setPadding(0, dp(6), 0, dp(2));
        return tv;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
