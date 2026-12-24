package ua.sasha.ainodeserver;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputType;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int REQ_STORAGE_PERM = 201;
    private static final int REQ_PICK_GGUF = 202;

    private static final String[] BACKEND_CODES = new String[]{
            NodeServerService.MODE_SYSVK_GPU,
            NodeServerService.MODE_TURNIP_GPU,
            NodeServerService.MODE_CPU_I8MM,
            NodeServerService.MODE_CPU_V82
    };

    private static final String[] BACKEND_LABELS = new String[]{
            "GPU: Системный Vulkan 1.3 + i8mm (Ace 2 Pro / S25)",
            "GPU: Mesa Turnip Vulkan 1.3 (Adreno 6xx/7xx)",
            "CPU: ARMv9 i8mm + dotprod (SD 8 Gen 2 / Elite)",
            "CPU: ARMv8.2 dotprod (SD 865 / RM510B)"
    };

    private TextView urlView;
    private TextView statusView;
    private TextView modelPathView;
    private TextView logView;
    private Spinner modelSpinner;
    private Spinner backendSpinner;
    private EditText portInput;
    private EditText ctxInput;
    private EditText threadsInput;
    private EditText extraArgsInput;
    private CheckBox mtpCheck;
    private CheckBox autoStartCheck;
    private CheckBox wakeCheck;

    private final List<String> foundModelPaths = new ArrayList<>();
    private final List<String> foundModelLabels = new ArrayList<>();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            updateMetrics();
            logView.setText(NodeServerService.getLogsText());
            handler.postDelayed(this, 2500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SharedPreferences sp = getSharedPreferences("node_llm_cfg", MODE_PRIVATE);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.parseColor("#0B1120"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(32, 42, 32, 48);

        TextView title = new TextView(this);
        title.setText("⚡ AI Node LLM Server v1.2 (Universal)");
        title.setTextColor(Color.parseColor("#38BDF8"));
        title.setTextSize(20);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        urlView = new TextView(this);
        urlView.setTextColor(Color.parseColor("#4ADE80"));
        urlView.setTextSize(13);
        urlView.setPadding(0, 8, 0, 14);
        root.addView(urlView);

        statusView = new TextView(this);
        statusView.setBackgroundColor(Color.parseColor("#111827"));
        statusView.setTextColor(Color.parseColor("#E2E8F0"));
        statusView.setTypeface(Typeface.MONOSPACE);
        statusView.setTextSize(12);
        statusView.setPadding(20, 18, 20, 18);
        root.addView(statusView);

        // --- Model selector (MTP / Internal / SD + SAF picker) ---
        TextView mLbl = new TextView(this);
        mLbl.setText("Модель .gguf (папка MTP: /sdcard/AINodeModels или любая в памяти):");
        mLbl.setTextColor(Color.parseColor("#94A3B8"));
        mLbl.setPadding(0, 20, 0, 6);
        root.addView(mLbl);

        modelPathView = new TextView(this);
        modelPathView.setBackgroundColor(Color.parseColor("#1E293B"));
        modelPathView.setTextColor(Color.parseColor("#FDE68A"));
        modelPathView.setTypeface(Typeface.MONOSPACE);
        modelPathView.setTextSize(12);
        modelPathView.setPadding(16, 14, 16, 14);
        String savedModel = sp.getString("model_path", "");
        modelPathView.setText(savedModel.isEmpty() ? "(не выбрана — нажми Сканировать или Выбрать)" : savedModel);
        root.addView(modelPathView);

        modelSpinner = new Spinner(this);
        modelSpinner.setBackgroundColor(Color.parseColor("#1E293B"));
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        spLp.topMargin = 10;
        modelSpinner.setLayoutParams(spLp);
        root.addView(modelSpinner);

        LinearLayout modelBtns = new LinearLayout(this);
        modelBtns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams mbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mbLp.topMargin = 10;
        modelBtns.setLayoutParams(mbLp);

        Button scanBtn = makeBtn("🔍 Сканировать память", "#334155", Color.WHITE);
        scanBtn.setOnClickListener(v -> {
            ensureStoragePermission();
            scanGgufModels();
        });
        modelBtns.addView(scanBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button pickBtn = makeBtn("📂 Проводник (.gguf)", "#334155", Color.WHITE);
        pickBtn.setOnClickListener(v -> openFilePicker());
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        pbLp.leftMargin = 10;
        modelBtns.addView(pickBtn, pbLp);
        root.addView(modelBtns);

        Button useSelectedBtn = makeBtn("✓ Применить выбранную модель из списка", "#0F766E", Color.WHITE);
        useSelectedBtn.setOnClickListener(v -> {
            int pos = modelSpinner.getSelectedItemPosition();
            if (pos >= 0 && pos < foundModelPaths.size()) {
                String path = foundModelPaths.get(pos);
                sp.edit().putString("model_path", path).apply();
                modelPathView.setText(path);
                Toast.makeText(this, "Выбрана: " + new File(path).getName(), Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "Сначала нажми «Сканировать память»", Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(useSelectedBtn, marginTop(10));

        // --- Backend selector ---
        TextView bLbl = new TextView(this);
        bLbl.setText("Ускоритель / режим запуска:");
        bLbl.setTextColor(Color.parseColor("#94A3B8"));
        bLbl.setTextSize(12);
        bLbl.setPadding(0, 18, 0, 6);
        root.addView(bLbl);

        backendSpinner = new Spinner(this);
        backendSpinner.setBackgroundColor(Color.parseColor("#1E293B"));
        ArrayAdapter<String> bAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, BACKEND_LABELS);
        backendSpinner.setAdapter(bAdapter);
        String savedBackend = sp.getString("backend_mode", NodeServerService.getDefaultBackendMode());
        int bIdx = 0;
        for (int i = 0; i < BACKEND_CODES.length; i++) {
            if (BACKEND_CODES[i].equals(savedBackend)) { bIdx = i; break; }
        }
        backendSpinner.setSelection(bIdx);
        root.addView(backendSpinner);

        // --- Server parameters ---
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, 14, 0, 6);

        portInput = makeNumInput(String.valueOf(sp.getInt("llm_port", 8080)), "Порт (8080)");
        ctxInput = makeNumInput(String.valueOf(sp.getInt("ctx_size", 4096)), "Контекст");
        threadsInput = makeNumInput(String.valueOf(sp.getInt("threads", NodeServerService.getDefaultThreads())), "Потоки");

        row.addView(labeledBox("Порт LLM", portInput), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams m1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        m1.leftMargin = 10;
        row.addView(labeledBox("Контекст", ctxInput), m1);
        LinearLayout.LayoutParams m2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        m2.leftMargin = 10;
        row.addView(labeledBox("Потоки CPU", threadsInput), m2);
        root.addView(row);

        extraArgsInput = makeTextInput(sp.getString("extra_args", ""), "Напр.: -ctk q8_0 -ctv q8_0 --spec-draft-n-max 2");
        LinearLayout extraBox = labeledBox("Доп. флаги llama-server (необязательно)", extraArgsInput);
        root.addView(extraBox, marginTop(8));

        mtpCheck = makeCheck("Спекулятивное декодирование MTP (--spec-type draft-mtp)", sp.getBoolean("use_mtp", false));
        autoStartCheck = makeCheck("Автозапуск LLM при старте устройства", sp.getBoolean("auto_start_llm", false));
        wakeCheck = makeCheck("Держать CPU + Wi-Fi активными (WakeLock)", sp.getBoolean("keep_awake", true));
        root.addView(mtpCheck);
        root.addView(autoStartCheck);
        root.addView(wakeCheck);

        // --- Control buttons ---
        LinearLayout ctrl = new LinearLayout(this);
        ctrl.setOrientation(LinearLayout.HORIZONTAL);
        Button startBtn = makeBtn("▶ Запустить LLM", "#16A34A", Color.WHITE);
        startBtn.setOnClickListener(v -> {
            saveSettings(sp);
            Intent i = new Intent(this, NodeServerService.class);
            i.setAction(NodeServerService.ACTION_START_LLM);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        });
        ctrl.addView(startBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button stopBtn = makeBtn("⏹ Стоп LLM", "#DC2626", Color.WHITE);
        stopBtn.setOnClickListener(v -> {
            Intent i = new Intent(this, NodeServerService.class);
            i.setAction(NodeServerService.ACTION_STOP_LLM);
            startService(i);
        });
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        stLp.leftMargin = 10;
        ctrl.addView(stopBtn, stLp);
        root.addView(ctrl, marginTop(14));

        Button probeBtn = makeBtn("🧪 Проверить GPU (System Vulkan + Turnip)", "#2563EB", Color.WHITE);
        probeBtn.setOnClickListener(v -> {
            NodeServerService.appendLog("Запускаю проверку GPU...");
            new Thread(() -> {
                String res = NodeServerService.probeGpuDevices(this);
                NodeServerService.appendLog("=== GPU PROBE ===\n" + res);
                handler.post(() -> {
                    logView.setText(NodeServerService.getLogsText());
                    Toast.makeText(this, "Результат проверки в логе ниже", Toast.LENGTH_SHORT).show();
                });
            }).start();
        });
        root.addView(probeBtn, marginTop(10));

        LinearLayout utilRow = new LinearLayout(this);
        utilRow.setOrientation(LinearLayout.HORIZONTAL);
        Button nightBtn = makeBtn("🌙 Ночной экран", "#1E1B4B", Color.parseColor("#E0E7FF"));
        nightBtn.setOnClickListener(v -> startActivity(new Intent(this, NightScreenActivity.class)));
        utilRow.addView(nightBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button dozeBtn = makeBtn("🔋 Откл. Doze", "#334155", Color.WHITE);
        dozeBtn.setOnClickListener(v -> {
            try {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Throwable e) {
                Toast.makeText(this, "Открой настройки батареи вручную", Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        dLp.leftMargin = 10;
        utilRow.addView(dozeBtn, dLp);
        root.addView(utilRow, marginTop(10));

        TextView logLbl = new TextView(this);
        logLbl.setText("Лог llama-server / GPU:");
        logLbl.setTextColor(Color.parseColor("#94A3B8"));
        logLbl.setPadding(0, 18, 0, 6);
        root.addView(logLbl);

        logView = new TextView(this);
        logView.setBackgroundColor(Color.parseColor("#020617"));
        logView.setTextColor(Color.parseColor("#94A3B8"));
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextSize(11);
        logView.setPadding(16, 16, 16, 16);
        logView.setMinLines(10);
        root.addView(logView);

        sv.addView(root);
        setContentView(sv);

        ensureStoragePermission();
        prepareMtpFolder();
        startBaseService();
        scanGgufModels();
    }

    private void ensureStoragePermission() {
        if (Build.VERSION.SDK_INT >= 30) {
            if (!Environment.isExternalStorageManager()) {
                try {
                    Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                    i.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                    Toast.makeText(this, "Разреши доступ ко всем файлам для .gguf", Toast.LENGTH_LONG).show();
                } catch (Throwable e) {
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                    } catch (Throwable ignored) {}
                }
            }
        } else if (Build.VERSION.SDK_INT >= 23) {
            if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                }, REQ_STORAGE_PERM);
            }
        }
    }

    private void prepareMtpFolder() {
        try {
            File dir = new File(Environment.getExternalStorageDirectory(), "AINodeModels");
            if (!dir.exists()) dir.mkdirs();
            File readme = new File(dir, "PUT_GGUF_MODELS_HERE.txt");
            if (!readme.exists()) {
                try (FileOutputStream fos = new FileOutputStream(readme)) {
                    fos.write("Copy .gguf models here via USB MTP.\n".getBytes());
                }
            }
            MediaScannerConnection.scanFile(this, new String[]{readme.getAbsolutePath()}, null, null);
        } catch (Throwable ignored) {}
    }

    private void scanGgufModels() {
        foundModelPaths.clear();
        foundModelLabels.clear();

        List<File> roots = new ArrayList<>();
        File ext = Environment.getExternalStorageDirectory();
        roots.add(new File(ext, "AINodeModels"));
        roots.add(new File(ext, "Download"));
        roots.add(new File(ext, "Models"));
        roots.add(new File(ext, "Documents"));
        roots.add(new File(ext, "PocketPal"));
        roots.add(getExternalFilesDir(null));
        roots.add(getFilesDir());

        File storageRoot = new File("/storage");
        File[] vols = storageRoot.listFiles();
        if (vols != null) {
            for (File v : vols) {
                if (v.isDirectory() && !v.getName().equals("self") && !v.getName().equals("emulated")) {
                    roots.add(v);
                }
            }
        }

        for (File r : roots) {
            if (r != null && r.exists() && r.isDirectory()) {
                walkGguf(r, 0);
            }
        }

        if (foundModelLabels.isEmpty()) {
            foundModelLabels.add("(не найдено .gguf — скопируй в /sdcard/AINodeModels по MTP)");
        }
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, foundModelLabels);
        modelSpinner.setAdapter(ad);
        Toast.makeText(this, "Найдено моделей .gguf: " + foundModelPaths.size(), Toast.LENGTH_SHORT).show();
    }

    private void walkGguf(File dir, int depth) {
        if (depth > 3) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                if (!f.getName().startsWith(".")) walkGguf(f, depth + 1);
            } else if (f.getName().toLowerCase(Locale.US).endsWith(".gguf")) {
                String abs = f.getAbsolutePath();
                if (!foundModelPaths.contains(abs)) {
                    double gb = f.length() / (1024.0 * 1024.0 * 1024.0);
                    foundModelPaths.add(abs);
                    foundModelLabels.add(String.format(Locale.US, "%s (%.2f ГБ)", f.getName(), gb));
                }
            }
        }
    }

    private void openFilePicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, REQ_PICK_GGUF);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK_GGUF && res == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            String direct = resolveDirectPath(uri);
            if (direct != null && new File(direct).exists()) {
                getSharedPreferences("node_llm_cfg", MODE_PRIVATE).edit().putString("model_path", direct).apply();
                modelPathView.setText(direct);
                Toast.makeText(this, "Выбрана напрямую: " + new File(direct).getName(), Toast.LENGTH_SHORT).show();
            } else {
                copyUriToLocal(uri);
            }
        }
    }

    private String resolveDirectPath(Uri uri) {
        try {
            if ("file".equalsIgnoreCase(uri.getScheme())) return uri.getPath();
            if (DocumentsContract.isDocumentUri(this, uri)) {
                String docId = DocumentsContract.getDocumentId(uri);
                String[] split = docId.split(":");
                if (split.length >= 2) {
                    if ("primary".equalsIgnoreCase(split[0])) {
                        return Environment.getExternalStorageDirectory() + "/" + split[1];
                    } else {
                        return "/storage/" + split[0] + "/" + split[1];
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private void copyUriToLocal(Uri uri) {
        String name = "model.gguf";
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = c.getString(idx);
            }
        } catch (Throwable ignored) {}
        final String fileName = name;
        Toast.makeText(this, "Копирую " + fileName + " в папку приложения...", Toast.LENGTH_LONG).show();
        new Thread(() -> {
            File dst = new File(getFilesDir(), fileName);
            try (InputStream is = getContentResolver().openInputStream(uri);
                 FileOutputStream fos = new FileOutputStream(dst)) {
                byte[] buf = new byte[1024 * 1024];
                int n;
                while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
                getSharedPreferences("node_llm_cfg", MODE_PRIVATE).edit().putString("model_path", dst.getAbsolutePath()).apply();
                handler.post(() -> {
                    modelPathView.setText(dst.getAbsolutePath());
                    Toast.makeText(this, "Готово: " + fileName, Toast.LENGTH_SHORT).show();
                });
            } catch (Throwable e) {
                handler.post(() -> Toast.makeText(this, "Ошибка копирования: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private void saveSettings(SharedPreferences sp) {
        int port = parseInt(portInput.getText().toString(), 8080);
        int ctx = parseInt(ctxInput.getText().toString(), 4096);
        int thr = parseInt(threadsInput.getText().toString(), NodeServerService.getDefaultThreads());
        String extra = extraArgsInput.getText().toString().trim();
        int bPos = backendSpinner.getSelectedItemPosition();
        String bCode = (bPos >= 0 && bPos < BACKEND_CODES.length) ? BACKEND_CODES[bPos] : NodeServerService.getDefaultBackendMode();
        sp.edit()
                .putInt("llm_port", port)
                .putInt("ctx_size", ctx)
                .putInt("threads", thr)
                .putString("extra_args", extra)
                .putString("backend_mode", bCode)
                .putBoolean("use_mtp", mtpCheck.isChecked())
                .putBoolean("auto_start_llm", autoStartCheck.isChecked())
                .putBoolean("keep_awake", wakeCheck.isChecked())
                .apply();
    }

    private void startBaseService() {
        Intent svc = new Intent(this, NodeServerService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
        else startService(svc);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresher);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refresher);
    }

    private void updateMetrics() {
        SharedPreferences sp = getSharedPreferences("node_llm_cfg", MODE_PRIVATE);
        int llmPort = sp.getInt("llm_port", 8080);
        new Thread(() -> {
            JSONObject m = MetricsCollector.collect(this, llmPort);
            String ip = m.optString("ip_address", "127.0.0.1");
            String text =
                    "Модель:   " + m.optString("device_model") + " (Android " + m.optString("android_version") + ")\n" +
                    "Батарея:  " + m.optInt("battery_pct") + "% (" + m.optString("battery_status") + ") · " + m.optDouble("battery_temp_c") + " °C\n" +
                    "CPU:      " + m.optDouble("cpu_temp_c") + " °C · RAM: " + m.optLong("ram_avail_mb") + "/" + m.optLong("ram_total_mb") + " МБ (" + m.optDouble("ram_used_pct") + "%)\n" +
                    "Wi-Fi:    " + m.optInt("wifi_rssi_dbm") + " dBm · Бэкенд: " + NodeServerService.ACTIVE_BACKEND + "\n" +
                    "LLM :" + llmPort + ": " + (m.optBoolean("llm_alive") ? "ONLINE (" + m.optLong("llm_latency_ms") + " мс)" : "OFFLINE");
            handler.post(() -> {
                urlView.setText("LLM API: http://" + ip + ":" + llmPort + "/v1  |  Metrics: :" + NodeServerService.METRICS_PORT + "/metrics");
                statusView.setText(text);
            });
        }).start();
    }

    private Button makeBtn(String txt, String bgHex, int fg) {
        Button b = new Button(this);
        b.setText(txt);
        b.setBackgroundColor(Color.parseColor(bgHex));
        b.setTextColor(fg);
        b.setAllCaps(false);
        return b;
    }

    private CheckBox makeCheck(String txt, boolean checked) {
        CheckBox c = new CheckBox(this);
        c.setText(txt);
        c.setTextColor(Color.parseColor("#E2E8F0"));
        c.setChecked(checked);
        c.setPadding(0, 8, 0, 4);
        return c;
    }

    private EditText makeNumInput(String val, String hint) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setText(val);
        e.setHint(hint);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(Color.parseColor("#64748B"));
        e.setBackgroundColor(Color.parseColor("#1E293B"));
        e.setPadding(16, 12, 16, 12);
        return e;
    }

    private EditText makeTextInput(String val, String hint) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setText(val);
        e.setHint(hint);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(Color.parseColor("#64748B"));
        e.setBackgroundColor(Color.parseColor("#1E293B"));
        e.setTypeface(Typeface.MONOSPACE);
        e.setTextSize(12);
        e.setSingleLine(true);
        e.setPadding(16, 12, 16, 12);
        return e;
    }

    private LinearLayout labeledBox(String label, EditText inp) {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.parseColor("#94A3B8"));
        tv.setTextSize(11);
        ll.addView(tv);
        ll.addView(inp);
        return ll;
    }

    private LinearLayout.LayoutParams marginTop(int dp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp;
        return lp;
    }

    private int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Throwable e) { return def; }
    }
}
