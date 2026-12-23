package com.ekartauto.helper;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Handles Android Digital Assistant trigger (Power Button hold / corner swipe)
 * so the user can summon Jarvis over any app without leaving their screen.
 */
public class AssistActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PrefsStore prefs = new PrefsStore(this);
        boolean hasMic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        String key = prefs.getGeminiKey();

        if (hasMic && !key.isEmpty()) {
            LiveTalkManager live = LiveTalkManager.getShared(this);
            if (live.isActive()) {
                live.stop();
                Toast.makeText(this, "🤖 Jarvis Stopped", Toast.LENGTH_SHORT).show();
            } else {
                if (EkartAccessibilityService.isServiceConnected()) {
                    EkartAccessibilityService.requestShowOverlay();
                }
                live.start(key, VoiceToolExecutor.buildLiveContextSummary(this));
                Toast.makeText(this, "🤖 Jarvis Listening...", Toast.LENGTH_SHORT).show();
            }
        } else {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            i.putExtra("open_tab", key.isEmpty() ? 2 : 1);
            i.putExtra("auto_listen", !key.isEmpty());
            startActivity(i);
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
