package ua.sasha.ainodeserver;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

public class NodeServerService extends Service {
    public static final int METRICS_PORT = 8790;
    public static final String ACTION_START_LLM = "ua.sasha.ainodeserver.START_LLM";
    public static final String ACTION_STOP_LLM = "ua.sasha.ainodeserver.STOP_LLM";

    public static final String MODE_SYSVK_GPU = "sysvk_gpu";
    public static final String MODE_TURNIP_GPU = "turnip_gpu";
    public static final String MODE_CPU_I8MM = "cpu_i8mm";
    public static final String MODE_CPU_V82 = "cpu_v82";

    public static volatile boolean RUNNING = false;
    public static volatile boolean LLM_RUNNING = false;
    public static volatile String ACTIVE_BACKEND = "stopped";

    private static final CopyOnWriteArrayList<String> LOGS = new CopyOnWriteArrayList<>();

    private ServerSocket metricsSocket;
    private Thread metricsThread;
    private volatile Process llmProc;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    public static String getDefaultBackendMode() {
        return Build.VERSION.SDK_INT >= 31 ? MODE_SYSVK_GPU : MODE_CPU_V82;
    }

    public static int getDefaultThreads() {
        return Build.VERSION.SDK_INT >= 31 ? 6 : 4;
    }

    public static void appendLog(String line) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        LOGS.add("[" + ts + "] " + line);
        while (LOGS.size() > 160) {
            LOGS.remove(0);
        }
    }

    public static String getLogsText() {
        StringBuilder sb = new StringBuilder();
        for (String l : LOGS) sb.append(l).append('\n');
        return sb.toString();
    }

    public static File ensureTurnipIcd(Context ctx) {
        File icd = new File(ctx.getFilesDir(), "turnip_icd.json");
        String libDir = ctx.getApplicationInfo().nativeLibraryDir;
        String json = "{\n"
                + "  \"file_format_version\": \"1.0.0\",\n"
                + "  \"ICD\": {\n"
                + "    \"library_path\": \"" + libDir + "/libvulkan_freedreno.so\",\n"
                + "    \"api_version\": \"1.3.296\"\n"
                + "  }\n"
                + "}\n";
        try (FileOutputStream fos = new FileOutputStream(icd)) {
            fos.write(json.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable e) {
            appendLog("ICD write err: " + e.getMessage());
        }
        return icd;
    }

    private static String runProbeBinary(Context ctx, File bin, boolean useTurnip) {
        if (!bin.exists()) return "(бинарник отсутствует: " + bin.getName() + ")";
        String libDir = ctx.getApplicationInfo().nativeLibraryDir;
        StringBuilder out = new StringBuilder();
        try {
            ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath(), "--list-devices");
            Map<String, String> env = pb.environment();
            env.put("LD_LIBRARY_PATH", libDir);
            if (useTurnip) {
                File icd = ensureTurnipIcd(ctx);
                env.put("VK_ICD_FILENAMES", icd.getAbsolutePath());
                env.put("VK_DRIVER_FILES", icd.getAbsolutePath());
                env.put("VK_LOADER_DEBUG", "error,warn");
                env.put("TU_DEBUG", "noconform");
                env.put("MESA_SHADER_CACHE_DIR", ctx.getCacheDir().getAbsolutePath());
                env.put("XDG_CACHE_HOME", ctx.getCacheDir().getAbsolutePath());
            }
            pb.redirectErrorStream(true);
            Process p = pb.start();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String l;
                while ((l = br.readLine()) != null) {
                    out.append(l).append('\n');
                }
            }
            p.waitFor();
        } catch (Throwable e) {
            out.append("Ошибка запуска: ").append(e.getMessage());
        }
        return out.toString().trim();
    }

    public static String probeGpuDevices(Context ctx) {
        String libDir = ctx.getApplicationInfo().nativeLibraryDir;
        StringBuilder res = new StringBuilder();
        if (Build.VERSION.SDK_INT >= 31) {
            res.append("[1] System Vulkan 1.3 (Adreno 7xx/8xx + i8mm):\n");
            res.append(runProbeBinary(ctx, new File(libDir, "libllama_server_sysvk.so"), false)).append("\n\n");
        }
        res.append("[2] Mesa Turnip Vulkan 1.3 (KGSL):\n");
        res.append(runProbeBinary(ctx, new File(libDir, "libllama_server_turnip.so"), true));
        return res.toString().trim();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        RUNNING = true;
        startForegroundNotif("Сервис активен · метрики :" + METRICS_PORT);
        acquireLocks();
        startMetricsServer();
        appendLog("Сервис запущен (метрики :" + METRICS_PORT + ")");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_START_LLM.equals(intent.getAction())) {
            new Thread(this::startLlmProcess).start();
        } else if (intent != null && ACTION_STOP_LLM.equals(intent.getAction())) {
            new Thread(this::stopLlmProcess).start();
        } else {
            SharedPreferences sp = getSharedPreferences("node_llm_cfg", MODE_PRIVATE);
            if (sp.getBoolean("auto_start_llm", false) && !LLM_RUNNING) {
                new Thread(this::startLlmProcess).start();
            }
        }
        return START_STICKY;
    }

    private void startForegroundNotif(String text) {
        String chId = "ai_node_llm_srv";
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(chId, "AI Node LLM Server", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, chId)
                : new Notification.Builder(this);
        Notification n = nb
                .setContentTitle("AI Node LLM Server")
                .setContentText(text)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        startForeground(102, n);
    }

    private void acquireLocks() {
        SharedPreferences sp = getSharedPreferences("node_llm_cfg", MODE_PRIVATE);
        if (!sp.getBoolean("keep_awake", true)) return;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && (wakeLock == null || !wakeLock.isHeld())) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AINodeLLM::WakeLock");
                wakeLock.acquire();
            }
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null && (wifiLock == null || !wifiLock.isHeld())) {
                int mode = Build.VERSION.SDK_INT >= 29
                        ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                        : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                wifiLock = wm.createWifiLock(mode, "AINodeLLM::WifiLock");
                wifiLock.acquire();
            }
        } catch (Throwable ignored) {}
    }

    private synchronized void stopLlmProcess() {
        Process p = llmProc;
        llmProc = null;
        LLM_RUNNING = false;
        ACTIVE_BACKEND = "stopped";
        if (p != null) {
            try {
                p.destroy();
                Thread.sleep(300);
                if (p.isAlive()) p.destroyForcibly();
            } catch (Throwable ignored) {}
            appendLog("LLM сервер остановлен");
        }
        startForegroundNotif("LLM остановлен · метрики :" + METRICS_PORT);
    }

    private synchronized void startLlmProcess() {
        stopLlmProcess();
        SharedPreferences sp = getSharedPreferences("node_llm_cfg", MODE_PRIVATE);
        String modelPath = sp.getString("model_path", "").trim();
        int port = sp.getInt("llm_port", 8080);
        int ctxSize = sp.getInt("ctx_size", 4096);
        int threads = sp.getInt("threads", getDefaultThreads());
        String backendMode = sp.getString("backend_mode", getDefaultBackendMode());
        boolean useMtp = sp.getBoolean("use_mtp", false);
        String extraArgs = sp.getString("extra_args", "").trim();

        if (modelPath.isEmpty() || !new File(modelPath).exists()) {
            appendLog("ОШИБКА: модель не выбрана или файл не найден: " + modelPath);
            return;
        }
        String libDir = getApplicationInfo().nativeLibraryDir;
        launchBinary(libDir, modelPath, port, ctxSize, threads, backendMode, useMtp, extraArgs, true);
    }

    private static List<String> splitArgs(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    cur.append(c);
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (Character.isWhitespace(c)) {
                if (cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private void launchBinary(String libDir, String modelPath, int port, int ctxSize,
                              int threads, String backendMode, boolean useMtp,
                              String extraArgs, boolean allowCpuFallback) {
        boolean isSysVkBin = MODE_SYSVK_GPU.equals(backendMode) || MODE_CPU_I8MM.equals(backendMode);
        boolean useGpu = MODE_SYSVK_GPU.equals(backendMode) || MODE_TURNIP_GPU.equals(backendMode);
        boolean isTurnip = MODE_TURNIP_GPU.equals(backendMode);

        File bin = new File(libDir, isSysVkBin ? "libllama_server_sysvk.so" : "libllama_server_turnip.so");
        if (!bin.exists()) {
            appendLog("ОШИБКА: " + bin.getName() + " отсутствует в " + libDir);
            return;
        }

        List<String> cmd = new ArrayList<>();
        cmd.add(bin.getAbsolutePath());
        cmd.add("-m"); cmd.add(modelPath);
        cmd.add("--host"); cmd.add("0.0.0.0");
        cmd.add("--port"); cmd.add(String.valueOf(port));
        cmd.add("-c"); cmd.add(String.valueOf(ctxSize));
        cmd.add("-t"); cmd.add(String.valueOf(threads));
        cmd.add("-ngl"); cmd.add(useGpu ? "99" : "0");
        cmd.add("--flash-attn"); cmd.add("auto");

        List<String> extra = splitArgs(extraArgs);
        if (!extra.contains("-np") && !extra.contains("--parallel")) {
            cmd.add("-np");
            cmd.add("1");
        }
        if (isTurnip) {
            if (!extra.contains("-b") && !extra.contains("--batch-size")) {
                cmd.add("-b");
                cmd.add("256");
            }
            if (!extra.contains("-ub") && !extra.contains("--ubatch-size")) {
                cmd.add("-ub");
                cmd.add("128");
            }
        }
        boolean hasCustomSpec = extra.contains("--spec-type");
        if (useMtp && !hasCustomSpec) {
            cmd.add("--spec-type");
            cmd.add("draft-mtp");
        }
        cmd.addAll(extra);

        appendLog("Запуск llama-server (" + backendMode
                + (useMtp ? " + MTP" : "") + ") порт :" + port + ", ctx=" + ctxSize + ", t=" + threads
                + (extra.isEmpty() ? "" : ", extra=" + extraArgs));
        long startMs = System.currentTimeMillis();

        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            Map<String, String> env = pb.environment();
            env.put("LD_LIBRARY_PATH", libDir);
            if (isTurnip) {
                File icd = ensureTurnipIcd(this);
                env.put("VK_ICD_FILENAMES", icd.getAbsolutePath());
                env.put("VK_DRIVER_FILES", icd.getAbsolutePath());
                env.put("TU_DEBUG", "noconform");
                env.put("GGML_VK_MAX_NODES_PER_SUBMIT", "10");
                env.put("MESA_SHADER_CACHE_DIR", getCacheDir().getAbsolutePath());
                env.put("XDG_CACHE_HOME", getCacheDir().getAbsolutePath());
            }
            pb.redirectErrorStream(true);
            Process p = pb.start();
            llmProc = p;
            LLM_RUNNING = true;
            ACTIVE_BACKEND = backendMode;
            startForegroundNotif("LLM :" + port + " (" + backendMode + (useMtp ? "+MTP" : "") + ") · метрики :" + METRICS_PORT);

            new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String l;
                    while ((l = br.readLine()) != null) {
                        appendLog(l);
                    }
                } catch (Throwable ignored) {}
                int code = -1;
                try { code = p.waitFor(); } catch (Throwable ignored) {}
                long aliveMs = System.currentTimeMillis() - startMs;
                if (llmProc == p) {
                    llmProc = null;
                    LLM_RUNNING = false;
                    ACTIVE_BACKEND = "stopped";
                    appendLog("llama-server завершился с кодом " + code + " (работал " + (aliveMs / 1000) + "с)");
                    if (useGpu && allowCpuFallback && aliveMs < 15000L && code != 0) {
                        String fallbackMode = isSysVkBin ? MODE_CPU_I8MM : MODE_CPU_V82;
                        appendLog("GPU (" + backendMode + ") не стартовал — авто-откат на " + fallbackMode + "...");
                        launchBinary(libDir, modelPath, port, ctxSize, threads, fallbackMode, useMtp, extraArgs, false);
                    } else {
                        startForegroundNotif("LLM остановлен · метрики :" + METRICS_PORT);
                    }
                }
            }, "LlmLogReader").start();
        } catch (Throwable e) {
            LLM_RUNNING = false;
            ACTIVE_BACKEND = "stopped";
            appendLog("Ошибка старта llama-server: " + e.getMessage());
        }
    }

    private void startMetricsServer() {
        metricsThread = new Thread(() -> {
            try {
                metricsSocket = new ServerSocket(METRICS_PORT);
                while (RUNNING && !metricsSocket.isClosed()) {
                    Socket c = metricsSocket.accept();
                    new Thread(() -> handleMetricsClient(c)).start();
                }
            } catch (Throwable ignored) {}
        }, "MetricsHttp");
        metricsThread.start();
    }

    private void handleMetricsClient(Socket s) {
        try {
            s.setSoTimeout(3000);
            BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream()));
            String reqLine = br.readLine();
            if (reqLine == null) { s.close(); return; }
            String path = "/";
            String[] parts = reqLine.split(" ");
            if (parts.length >= 2) path = parts[1];

            SharedPreferences sp = getSharedPreferences("node_llm_cfg", MODE_PRIVATE);
            int llmPort = sp.getInt("llm_port", 8080);
            JSONObject m = MetricsCollector.collect(this, llmPort);

            String body;
            String ct;
            if (path.startsWith("/metrics")) {
                body = m.toString(2);
                ct = "application/json; charset=utf-8";
            } else {
                body = "<!doctype html><html><head><meta charset='utf-8'><meta http-equiv='refresh' content='5'>"
                        + "<title>AI Node LLM Server</title>"
                        + "<style>body{background:#0b1120;color:#e2e8f0;font-family:monospace;padding:20px;}"
                        + "pre{background:#111827;padding:14px;border-radius:10px;border:1px solid #334155;}</style></head>"
                        + "<body><h2>AI Node LLM Server (" + ACTIVE_BACKEND + ")</h2><pre>" + m.toString(2) + "</pre></body></html>";
                ct = "text/html; charset=utf-8";
            }

            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            String hdr = "HTTP/1.1 200 OK\r\nContent-Type: " + ct + "\r\nAccess-Control-Allow-Origin: *\r\n"
                    + "Content-Length: " + bytes.length + "\r\nConnection: close\r\n\r\n";
            OutputStream os = s.getOutputStream();
            os.write(hdr.getBytes(StandardCharsets.UTF_8));
            os.write(bytes);
            os.flush();
            s.close();
        } catch (Throwable ignored) {
            try { s.close(); } catch (Throwable ignored2) {}
        }
    }

    @Override
    public void onDestroy() {
        RUNNING = false;
        stopLlmProcess();
        try { if (metricsSocket != null) metricsSocket.close(); } catch (Throwable ignored) {}
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Throwable ignored) {}
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (Throwable ignored) {}
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
