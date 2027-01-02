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
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

public final class ModelsSettingsActivity extends Activity {

    private static final String URL_GIGAAM_ONNX =
            "https://huggingface.co/Smirnov75/GigaAM-v3-sherpa-onnx/resolve/main/gigaam_v3_e2e_ctc_int8.onnx";
    private static final String URL_GIGAAM_TOKENS =
            "https://huggingface.co/Smirnov75/GigaAM-v3-sherpa-onnx/resolve/main/gigaam_v3_e2e_ctc_tokens.txt";

    private static final String[] LOCAL_IDS = {
            ModelPrefs.ENGINE_TINYASR,
            ModelPrefs.ENGINE_GIGAAM
    };
    private static final String[] LOCAL_LABELS = {
            "Telegram TinyASR (встроенная, потоковая)",
            "Сбер GigaAM v3 (локальная, высокая точность)"
    };

    private CheckBox cbGeminiLive;
    private EditText etApiKey;
    private EditText etBaseUrl;
    private Spinner spGeminiModels;
    private TextView tvGeminiStatus;
    private TextView tvGigaStatus;
    private Button btnGigaAction;
    private volatile boolean downloadingGiga = false;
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

        // --- Primary Local Model ---
        root.addView(sectionHeader("Локальная модель (основная, офлайн)"));
        Spinner spLocal = new Spinner(this);
        spLocal.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, LOCAL_LABELS));
        String curLocal = ModelPrefs.getLocalEngine(this);
        spLocal.setSelection(ModelPrefs.ENGINE_GIGAAM.equals(curLocal) ? 1 : 0);
        spLocal.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                String chosen = LOCAL_IDS[pos];
                if (ModelPrefs.ENGINE_GIGAAM.equals(chosen) && !ModelPrefs.isGigaAmDownloaded(ModelsSettingsActivity.this)) {
                    Toast.makeText(ModelsSettingsActivity.this,
                            "Сначала скачайте Сбер GigaAM v3 ниже (пока будет использоваться TinyASR)",
                            Toast.LENGTH_LONG).show();
                }
                ModelPrefs.setLocalEngine(ModelsSettingsActivity.this, chosen);
                if (ModelPrefs.ENGINE_TINYASR.equals(chosen)) {
                    GigaAmEngine.unloadNow();
                } else {
                    TinyAsrEngine.unloadNow();
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        root.addView(spLocal);
        root.addView(label("Модели автоматически выгружаются из ОЗУ через 2 мин после диктовки."));

        // --- Sber GigaAM v3 download manager ---
        root.addView(sectionHeader("Сбер GigaAM v3 (дополнительная модель)"));
        tvGigaStatus = label("");
        root.addView(tvGigaStatus);

        btnGigaAction = new Button(this);
        btnGigaAction.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (downloadingGiga) return;
                if (ModelPrefs.isGigaAmDownloaded(ModelsSettingsActivity.this)) {
                    deleteGigaAm();
                } else {
                    downloadGigaAmAsync();
                }
            }
        });
        root.addView(btnGigaAction);
        refreshGigaUi();

        // --- Optional Gemini Live ---
        root.addView(sectionHeader("Gemini Live (облако, опционально)"));

        cbGeminiLive = new CheckBox(this);
        cbGeminiLive.setText("Использовать Gemini Live при наличии интернета");
        cbGeminiLive.setChecked(ModelPrefs.isUseGeminiLive(this));
        cbGeminiLive.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                ModelPrefs.setUseGeminiLive(ModelsSettingsActivity.this, isChecked);
            }
        });
        root.addView(cbGeminiLive);
        root.addView(label("Если интернет отсутствует или ключ не задан, автоматически работает локальная модель."));

        root.addView(label("API-ключ Google AI Studio:"));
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

    private void refreshGigaUi() {
        if (downloadingGiga) return;
        if (ModelPrefs.isGigaAmDownloaded(this)) {
            tvGigaStatus.setText("Статус: скачана и готова к работе (~307 МБ)");
            btnGigaAction.setText("Удалить файлы Сбер GigaAM v3");
            btnGigaAction.setEnabled(true);
        } else {
            tvGigaStatus.setText("Статус: не скачана (требуется ~307 МБ свободного места)");
            btnGigaAction.setText("Скачать Сбер GigaAM v3 (~307 МБ)");
            btnGigaAction.setEnabled(true);
        }
    }

    private void deleteGigaAm() {
        GigaAmEngine.unloadNow();
        File dir = ModelPrefs.getModelDir(this, "gigaam");
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) f.delete();
        }
        refreshGigaUi();
        Toast.makeText(this, "Файлы GigaAM удалены", Toast.LENGTH_SHORT).show();
    }

    private void downloadGigaAmAsync() {
        downloadingGiga = true;
        btnGigaAction.setEnabled(false);
        tvGigaStatus.setText("Подготовка к загрузке GigaAM v3...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File dir = ModelPrefs.getModelDir(ModelsSettingsActivity.this, "gigaam");
                    // 1. Extract bundled silero_vad.onnx from APK assets
                    File vadFile = new File(dir, "silero_vad.onnx");
                    if (!vadFile.exists() || vadFile.length() < 500_000L) {
                        File tmp = new File(dir, "silero_vad.onnx.tmp");
                        try (InputStream raw = getAssets().open("tinyasr/silero_vad.onnx.gz");
                             GZIPInputStream gz = new GZIPInputStream(raw);
                             FileOutputStream fos = new FileOutputStream(tmp)) {
                            byte[] buf = new byte[65536];
                            int n;
                            while ((n = gz.read(buf)) > 0) fos.write(buf, 0, n);
                        }
                        if (vadFile.exists()) vadFile.delete();
                        tmp.renameTo(vadFile);
                    }
                    // 2. Download tokens.txt
                    downloadFile(URL_GIGAAM_TOKENS, new File(dir, "tokens.txt"), "tokens.txt");
                    // 3. Download gigaam_v3_e2e_ctc_int8.onnx
                    downloadFile(URL_GIGAAM_ONNX, new File(dir, "gigaam_v3_e2e_ctc_int8.onnx"), "GigaAM v3");

                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            downloadingGiga = false;
                            refreshGigaUi();
                            Toast.makeText(ModelsSettingsActivity.this, "Сбер GigaAM v3 загружена!", Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (final Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            downloadingGiga = false;
                            tvGigaStatus.setText("Ошибка загрузки: " + t.getMessage());
                            btnGigaAction.setEnabled(true);
                            btnGigaAction.setText("Повторить загрузку GigaAM v3");
                        }
                    });
                }
            }
        }, "gbhw-gigaam-dl").start();
    }

    private void downloadFile(String urlStr, File dest, final String label) throws Exception {
        File tmp = new File(dest.getParentFile(), dest.getName() + ".tmp");
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(30000);
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            conn.disconnect();
            throw new RuntimeException("HTTP " + code + " for " + label);
        }
        final long total = conn.getContentLengthLong();
        try (InputStream is = conn.getInputStream();
             FileOutputStream fos = new FileOutputStream(tmp)) {
            byte[] buf = new byte[65536];
            long downloaded = 0;
            long lastUi = 0;
            int n;
            while ((n = is.read(buf)) > 0) {
                fos.write(buf, 0, n);
                downloaded += n;
                long now = System.currentTimeMillis();
                if (now - lastUi > 300) {
                    lastUi = now;
                    final long dlMb = downloaded / (1024 * 1024);
                    final long totMb = total > 0 ? (total / (1024 * 1024)) : 0;
                    final int pct = total > 0 ? (int) ((downloaded * 100L) / total) : -1;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (pct >= 0) {
                                tvGigaStatus.setText("Загрузка " + label + ": " + pct + "% (" + dlMb + " / " + totMb + " МБ)");
                            } else {
                                tvGigaStatus.setText("Загрузка " + label + ": " + dlMb + " МБ...");
                            }
                        }
                    });
                }
            }
        } finally {
            conn.disconnect();
        }
        if (dest.exists()) dest.delete();
        if (!tmp.renameTo(dest)) {
            throw new RuntimeException("Не удалось сохранить " + dest.getName());
        }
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
