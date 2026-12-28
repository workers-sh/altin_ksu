package dev.local.altinvpn;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class ToggleReceiver extends BroadcastReceiver {
    public static final String ACTION_TOGGLE = "dev.local.altinvpn.TOGGLE";
    public static final String ACTION_STATE_CHANGED = "dev.local.altinvpn.STATE_CHANGED";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        Context appCtx = context.getApplicationContext();

        if (ACTION_STATE_CHANGED.equals(action)) {
            boolean silent = intent.getBooleanExtra("silent", false);
            if (intent.hasExtra("running")) {
                boolean running = intent.getBooleanExtra("running", false);
                String reason = intent.getStringExtra("reason");
                AltinApi.setLastKnownRunning(running);
                AltinTileService.pushStateIfActive(running);
                AltinApi.requestTileRefresh(appCtx);
                if (!silent) {
                    AltinApi.showStateNotification(appCtx, running, reason);
                }
            } else {
                PendingResult pr = goAsync();
                AltinApi.EXEC.execute(() -> {
                    try {
                        Boolean running = AltinApi.getRunning();
                        AltinTileService.pushStateIfActive(running);
                        AltinApi.requestTileRefresh(appCtx);
                        if (!silent) {
                            AltinApi.showStateNotification(appCtx, running, null);
                        }
                    } finally {
                        pr.finish();
                    }
                });
            }
            return;
        }

        if (ACTION_TOGGLE.equals(action)) {
            PendingResult pr = goAsync();
            AltinApi.EXEC.execute(() -> {
                try {
                    Boolean running = AltinApi.toggle(appCtx);
                    String reason = running == null ? null : (running ? "manual_on" : "manual_off");
                    AltinApi.showStateNotification(appCtx, running, reason);
                } finally {
                    pr.finish();
                }
            });
        }
    }
}
