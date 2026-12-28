package dev.local.altinvpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.quicksettings.TileService;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class AltinApi {
    public static final String BASE_URL = "http://127.0.0.1:9099";
    public static final ExecutorService EXEC = Executors.newSingleThreadExecutor();

    private static volatile Boolean lastKnownRunning = null;
    private static volatile Boolean lastNotifiedRunning = null;
    private static volatile long lastNotifiedMs = 0L;

    private AltinApi() {}

    public static Boolean getLastKnownRunning() {
        return lastKnownRunning;
    }

    public static void setLastKnownRunning(Boolean running) {
        lastKnownRunning = running;
    }

    /**
     * Ultra-fast localhost status check (< 2ms, zero su!).
     * Returns Boolean.TRUE (running), Boolean.FALSE (stopped), or null (daemon offline).
     */
    public static Boolean getRunning() {
        String body = request("GET", "/api/status", 500, 1200);
        Boolean res = parseRunning(body);
        lastKnownRunning = res;
        return res;
    }

    /**
     * Toggles VPN via altin-daemon and returns the real post-toggle running state.
     */
    public static Boolean toggle(Context ctx) {
        String body = request("POST", "/api/toggle", 800, 10000);
        Boolean res = parseRunning(body);
        lastKnownRunning = res;
        AltinTileService.pushStateIfActive(res);
        requestTileRefresh(ctx);
        return res;
    }

    public static void requestTileRefresh(Context ctx) {
        try {
            TileService.requestListeningState(ctx, new ComponentName(ctx, AltinTileService.class));
        } catch (Exception ignored) {}
    }

    public static synchronized void showStateNotification(Context ctx, Boolean running, String reason) {
        long now = SystemClock.elapsedRealtime();
        if (running != null && running.equals(lastNotifiedRunning) && (now - lastNotifiedMs) < 1600L) {
            return;
        }
        lastNotifiedRunning = running;
        lastNotifiedMs = now;

        String text;
        if (running == null) {
            text = ctx.getString(R.string.status_offline);
        } else {
            String base = ctx.getString(running ? R.string.status_on : R.string.status_off);
            String rText = formatReason(ctx, reason);
            text = (rText != null && !rText.isEmpty()) ? (base + " · " + rText) : base;
        }
        showTransientNotification(ctx, text);
    }

    private static String formatReason(Context ctx, String reason) {
        if (reason == null) return "";
        switch (reason) {
            case "cellular": return ctx.getString(R.string.reason_cellular);
            case "wifi_proxy": return ctx.getString(R.string.reason_wifi_proxy);
            case "wifi_bypass_mac": return ctx.getString(R.string.reason_wifi_bypass_mac);
            case "wifi_bypass_ssid": return ctx.getString(R.string.reason_wifi_bypass_ssid);
            case "wifi_auto_off": return ctx.getString(R.string.reason_wifi_auto_off);
            case "cellular_auto_off": return ctx.getString(R.string.reason_cellular_auto_off);
            case "manual_on": return ctx.getString(R.string.reason_manual_on);
            case "manual_off": return ctx.getString(R.string.reason_manual_off);
            case "no_network": return ctx.getString(R.string.reason_no_network);
            default: return "";
        }
    }

    public static void showTransientNotification(Context ctx, String text) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String chId = "altin_toggle_hud";
            NotificationChannel ch = new NotificationChannel(chId, "Altin", NotificationManager.IMPORTANCE_HIGH);
            ch.setSound(null, null);
            ch.enableVibration(false);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);

            nm.cancel(77);
            Notification n = new Notification.Builder(ctx, chId)
                    .setSmallIcon(R.drawable.ic_altin_tile)
                    .setContentTitle(ctx.getString(R.string.app_name))
                    .setContentText(text)
                    .setTimeoutAfter(2200)
                    .setAutoCancel(true)
                    .build();
            nm.notify(77, n);

            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                try { nm.cancel(77); } catch (Exception ignored) {}
            }, 2400);
        } catch (Exception ignored) {}
    }

    public static Boolean parseRunning(String json) {
        if (json == null || json.isEmpty()) return null;
        if (json.contains("\"running\":true")) return Boolean.TRUE;
        if (json.contains("\"running\":false")) return Boolean.FALSE;
        return null;
    }

    private static String request(String method, String path, int connectMs, int readMs) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(BASE_URL + path);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setUseCaches(false);
            if ("POST".equals(method)) {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(0);
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
