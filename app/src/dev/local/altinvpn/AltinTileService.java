package dev.local.altinvpn;

import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

public class AltinTileService extends TileService {
    private static volatile AltinTileService activeInstance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean listening = false;
    private volatile HttpURLConnection sseConn;
    private Thread sseThread;

    public static void pushStateIfActive(Boolean running) {
        AltinTileService svc = activeInstance;
        if (svc != null && svc.listening) {
            svc.applyUi(running);
        }
    }

    @Override
    public void onStartListening() {
        super.onStartListening();
        activeInstance = this;
        listening = true;

        Boolean cached = AltinApi.getLastKnownRunning();
        if (cached != null) {
            applyUi(cached);
        }
        AltinApi.EXEC.execute(() -> applyUi(AltinApi.getRunning()));
        startSseWatcher();
    }

    @Override
    public void onStopListening() {
        listening = false;
        if (activeInstance == this) {
            activeInstance = null;
        }
        stopSseWatcher();
        super.onStopListening();
    }

    @Override
    public void onClick() {
        super.onClick();
        AltinApi.EXEC.execute(() -> {
            Boolean res = AltinApi.toggle(getApplicationContext());
            applyUi(res);
            AltinApi.showStateNotification(
                    getApplicationContext(),
                    res,
                    res == null ? null : (res ? "manual_on" : "manual_off")
            );
        });
    }

    private void startSseWatcher() {
        stopSseWatcher();
        sseThread = new Thread(() -> {
            while (listening) {
                HttpURLConnection conn = null;
                try {
                    URL url = new URL(AltinApi.BASE_URL + "/api/events");
                    conn = (HttpURLConnection) url.openConnection();
                    sseConn = conn;
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(1500);
                    conn.setReadTimeout(25000);
                    conn.setUseCaches(false);
                    if (conn.getResponseCode() == 200) {
                        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
                            String line;
                            while (listening && (line = br.readLine()) != null) {
                                if (line.startsWith("data:")) {
                                    Boolean r = AltinApi.parseRunning(line);
                                    if (r != null) {
                                        AltinApi.setLastKnownRunning(r);
                                        applyUi(r);
                                    }
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    if (conn != null) {
                        try { conn.disconnect(); } catch (Exception ignored) {}
                    }
                    if (sseConn == conn) sseConn = null;
                }
                if (listening) {
                    try { Thread.sleep(1000); } catch (InterruptedException e) { break; }
                }
            }
        }, "altin-tile-sse");
        sseThread.setDaemon(true);
        sseThread.start();
    }

    private void stopSseWatcher() {
        HttpURLConnection c = sseConn;
        sseConn = null;
        if (c != null) {
            try { c.disconnect(); } catch (Exception ignored) {}
        }
        Thread t = sseThread;
        sseThread = null;
        if (t != null) {
            t.interrupt();
        }
    }

    private void applyUi(Boolean running) {
        main.post(() -> {
            if (!listening) return;
            Tile tile = getQsTile();
            if (tile == null) return;
            tile.setLabel(getString(R.string.app_name));
            if (running == null) {
                tile.setState(Tile.STATE_UNAVAILABLE);
                tile.setSubtitle(getString(R.string.status_offline));
            } else if (running) {
                tile.setState(Tile.STATE_ACTIVE);
                tile.setSubtitle(getString(R.string.status_on));
            } else {
                tile.setState(Tile.STATE_INACTIVE);
                tile.setSubtitle(getString(R.string.status_off));
            }
            tile.updateTile();
        });
    }
}
