package ua.sasha.ainodeserver;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import android.os.StatFs;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.Collections;

public class MetricsCollector {

    public static JSONObject collect(Context ctx, int llmPort) {
        JSONObject j = new JSONObject();
        try {
            j.put("device_model", Build.MANUFACTURER + " " + Build.MODEL);
            j.put("android_version", Build.VERSION.RELEASE);
            j.put("uptime_secs", SystemClock.elapsedRealtime() / 1000L);

            IntentFilter ifilter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
            Intent bat = ctx.registerReceiver(null, ifilter);
            int level = -1, scale = 100, status = -1, plugged = 0, tempTenth = 0, voltageMv = 0, health = -1;
            if (bat != null) {
                level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                status = bat.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                plugged = bat.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                tempTenth = bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
                voltageMv = bat.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0);
                health = bat.getIntExtra(BatteryManager.EXTRA_HEALTH, -1);
            }
            int pct = (level >= 0 && scale > 0) ? Math.round((level * 100f) / scale) : -1;
            boolean charging = (status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL || plugged != 0);

            int currentMa = 0;
            try {
                BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
                if (bm != null) {
                    int ua = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                    if (ua != Integer.MIN_VALUE) currentMa = Math.abs(ua) > 10000 ? ua / 1000 : ua;
                }
            } catch (Throwable ignored) {}

            j.put("battery_pct", pct);
            j.put("battery_charging", charging);
            j.put("battery_status", batteryStatusStr(status));
            j.put("battery_plugged", pluggedStr(plugged));
            j.put("battery_temp_c", Math.round(tempTenth) / 10.0);
            j.put("battery_voltage_mv", voltageMv);
            j.put("battery_current_ma", currentMa);
            j.put("battery_health", healthStr(health));

            j.put("cpu_temp_c", readCpuTempC());
            String thermal = "ok";
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                    if (pm != null) thermal = thermalStatusStr(pm.getCurrentThermalStatus());
                } catch (Throwable ignored) {}
            }
            j.put("thermal_status", thermal);

            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                long availMb = mi.availMem / (1024L * 1024L);
                long totalMb = mi.totalMem / (1024L * 1024L);
                double usedPct = totalMb > 0 ? Math.round(((totalMb - availMb) * 1000.0) / totalMb) / 10.0 : 0.0;
                j.put("ram_avail_mb", availMb);
                j.put("ram_total_mb", totalMb);
                j.put("ram_used_pct", usedPct);
            }

            try {
                StatFs sf = new StatFs(Environment.getDataDirectory().getPath());
                double freeGb = Math.round((sf.getAvailableBytes() / (1024.0 * 1024.0 * 1024.0)) * 10.0) / 10.0;
                double totalGb = Math.round((sf.getTotalBytes() / (1024.0 * 1024.0 * 1024.0)) * 10.0) / 10.0;
                j.put("storage_free_gb", freeGb);
                j.put("storage_total_gb", totalGb);
            } catch (Throwable ignored) {}

            int rssi = -127;
            try {
                WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    WifiInfo wi = wm.getConnectionInfo();
                    if (wi != null) rssi = wi.getRssi();
                }
            } catch (Throwable ignored) {}
            j.put("wifi_rssi_dbm", rssi);
            j.put("ip_address", getLocalIpv4());

            long t0 = SystemClock.elapsedRealtime();
            boolean alive = checkPort("127.0.0.1", llmPort, 350);
            j.put("llm_port", llmPort);
            j.put("llm_alive", alive);
            j.put("llm_latency_ms", alive ? (SystemClock.elapsedRealtime() - t0) : -1);
            j.put("llm_backend", NodeServerService.ACTIVE_BACKEND);
        } catch (Throwable ignored) {}
        return j;
    }

    private static double readCpuTempC() {
        double maxC = 0.0;
        for (int i = 0; i < 30; i++) {
            File f = new File("/sys/class/thermal/thermal_zone" + i + "/temp");
            if (!f.exists() || !f.canRead()) continue;
            try (BufferedReader br = new BufferedReader(new FileReader(f))) {
                String line = br.readLine();
                if (line == null) continue;
                double v = Double.parseDouble(line.trim());
                if (v > 1000.0) v /= 1000.0;
                else if (v > 150.0) v /= 10.0;
                if (v > 15.0 && v < 115.0 && v > maxC) maxC = v;
            } catch (Throwable ignored) {}
        }
        return Math.round(maxC * 10.0) / 10.0;
    }

    private static boolean checkPort(String host, int port, int timeoutMs) {
        if (port <= 0) return false;
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    public static String getLocalIpv4() {
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Throwable ignored) {}
        return "127.0.0.1";
    }

    private static String batteryStatusStr(int s) {
        switch (s) {
            case BatteryManager.BATTERY_STATUS_CHARGING: return "charging";
            case BatteryManager.BATTERY_STATUS_DISCHARGING: return "discharging";
            case BatteryManager.BATTERY_STATUS_FULL: return "full";
            case BatteryManager.BATTERY_STATUS_NOT_CHARGING: return "not_charging";
            default: return "unknown";
        }
    }

    private static String pluggedStr(int p) {
        switch (p) {
            case BatteryManager.BATTERY_PLUGGED_AC: return "ac";
            case BatteryManager.BATTERY_PLUGGED_USB: return "usb";
            case BatteryManager.BATTERY_PLUGGED_WIRELESS: return "wireless";
            default: return "unplugged";
        }
    }

    private static String healthStr(int h) {
        switch (h) {
            case BatteryManager.BATTERY_HEALTH_GOOD: return "good";
            case BatteryManager.BATTERY_HEALTH_OVERHEAT: return "overheat";
            case BatteryManager.BATTERY_HEALTH_DEAD: return "dead";
            case BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE: return "over_voltage";
            case BatteryManager.BATTERY_HEALTH_COLD: return "cold";
            default: return "unknown";
        }
    }

    private static String thermalStatusStr(int t) {
        switch (t) {
            case 0: return "none";
            case 1: return "light";
            case 2: return "moderate";
            case 3: return "severe";
            case 4: return "critical";
            case 5: return "emergency";
            case 6: return "shutdown";
            default: return "ok";
        }
    }
}
