package com.ekartauto.helper;

import android.Manifest;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings Tile ("Jarvis AI") to toggle Gemini Live Voice over any app in 1 tap.
 */
public class JarvisTileService extends TileService {
    @Override
    public void onStartListening() {
        super.onStartListening();
        syncTileState();
    }

    @Override
    public void onClick() {
        super.onClick();
        PrefsStore prefs = new PrefsStore(this);
        boolean hasMic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        String key = prefs.getGeminiKey();
        if (!hasMic || key.isEmpty()) {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            i.putExtra("open_tab", key.isEmpty() ? 2 : 1);
            i.putExtra("auto_listen", !key.isEmpty());
            if (Build.VERSION.SDK_INT >= 34) {
                PendingIntent pi = PendingIntent.getActivity(this, 71, i,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                startActivityAndCollapse(pi);
            } else {
                startActivityAndCollapse(i);
            }
            return;
        }
        LiveTalkManager live = LiveTalkManager.getShared(this);
        if (live.isActive()) {
            live.stop();
        } else {
            if (EkartAccessibilityService.isServiceConnected()) {
                EkartAccessibilityService.requestShowOverlay();
            }
            live.start(key, VoiceToolExecutor.buildLiveContextSummary(this));
        }
        syncTileState();
    }

    private void syncTileState() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean on = LiveTalkManager.getShared(this).isActive();
        tile.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel(on ? "Jarvis Active" : "Jarvis AI");
        tile.updateTile();
    }
}
