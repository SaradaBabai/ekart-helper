package com.ekartauto.helper;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Low-overhead Foreground Wake Service that listens continuously for "Jarvis"
 * and hands off the microphone immediately to LiveTalkManager when triggered.
 */
public class JarvisWakeService extends Service {
    private static final String TAG = "JarvisWake";
    private static final String CHANNEL_ID = "jarvis_wake_channel";
    private static final int NOTIF_ID = 7071;
    private static final String ACTION_STOP = "com.ekartauto.helper.ACTION_STOP_JARVIS";
    private static final Pattern WAKE_PAT = Pattern.compile(
            "(?i)\\b(jarvis|jarves|jarvish|jarwis|charvis|jorvis|jarvus|jerves)\\b|\\u0C1C\\u0C30\\u0C4D\\u0C35\\u0C3F\\u0C38\\u0C4D");

    private static volatile JarvisWakeService instance;

    private Handler handler;
    private SpeechRecognizer recognizer;
    private PrefsStore prefs;
    private volatile boolean pausedForLive = false;
    private volatile boolean triggeredNow = false;
    private int backoffMs = 350;

    public static boolean isRunning() {
        return instance != null;
    }

    public static void startWakeService(Context ctx) {
        if (ctx == null) return;
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        Intent i = new Intent(ctx.getApplicationContext(), JarvisWakeService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.getApplicationContext().startForegroundService(i);
            } else {
                ctx.getApplicationContext().startService(i);
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to start JarvisWakeService: " + e.getMessage());
        }
    }

    public static void stopWakeService(Context ctx) {
        if (ctx == null) return;
        try {
            ctx.getApplicationContext().stopService(new Intent(ctx.getApplicationContext(), JarvisWakeService.class));
        } catch (Exception ignored) {}
    }

    public static void pauseForLiveTalk() {
        JarvisWakeService svc = instance;
        if (svc == null) return;
        svc.pausedForLive = true;
        svc.handler.post(svc::destroyRecognizer);
    }

    public static void resumeIfEnabled(final Context ctx) {
        if (ctx == null) return;
        PrefsStore p = new PrefsStore(ctx);
        if (!p.isJarvisWakeEnabled()) return;
        JarvisWakeService svc = instance;
        if (svc != null) {
            svc.pausedForLive = false;
            svc.triggeredNow = false;
            svc.handler.removeCallbacks(svc.listenTick);
            svc.handler.postDelayed(svc.listenTick, 700L);
        } else {
            startWakeService(ctx);
        }
    }

    private final Runnable listenTick = new Runnable() {
        @Override
        public void run() {
            if (instance != JarvisWakeService.this) return;
            if (!prefs.isJarvisWakeEnabled()) {
                stopSelf();
                return;
            }
            if (pausedForLive || LiveTalkManager.getShared(JarvisWakeService.this).isActive()) {
                handler.postDelayed(this, 1200L);
                return;
            }
            startWakeListening();
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        handler = new Handler(Looper.getMainLooper());
        prefs = new PrefsStore(this);
        ensureChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            prefs.setJarvisWakeEnabled(false);
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopSelf();
            return START_NOT_STICKY;
        }
        Notification notif = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(NOTIF_ID, notif);
            }
        } catch (Exception e) {
            Log.e(TAG, "startForeground failed: " + e.getMessage());
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            prefs.setJarvisWakeEnabled(false);
            Toast.makeText(this, "Speech recognition not available for Jarvis Wake", Toast.LENGTH_LONG).show();
            stopSelf();
            return START_NOT_STICKY;
        }

        pausedForLive = LiveTalkManager.getShared(this).isActive();
        handler.removeCallbacks(listenTick);
        handler.postDelayed(listenTick, 250L);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        destroyRecognizer();
        if (instance == this) instance = null;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "Jarvis Voice Wake Standby", NotificationManager.IMPORTANCE_LOW);
                ch.setSound(null, null);
                ch.enableVibration(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private Notification buildNotification() {
        Intent openMain = new Intent(this, MainActivity.class);
        openMain.putExtra("open_tab", 1);
        PendingIntent openPi = PendingIntent.getActivity(this, 11, openMain,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stopInt = new Intent(this, JarvisWakeService.class);
        stopInt.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 12, stopInt,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setContentTitle("🤖 Jarvis Standby Active")
                .setContentText("Say \"Jarvis\" anytime to start Live Voice & Screen Control")
                .setSmallIcon(R.drawable.app_logo)
                .setOngoing(true)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(0, "Turn OFF", stopPi).build());
        return b.build();
    }

    private void startWakeListening() {
        if (pausedForLive || LiveTalkManager.getShared(this).isActive()) return;
        triggeredNow = false;
        try {
            if (recognizer == null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(this);
                recognizer.setRecognitionListener(wakeListener);
            }
            Intent ri = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            ri.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            ri.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN");
            ri.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            ri.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
            ri.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
            ri.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 60000L);
            ri.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L);
            ri.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L);
            recognizer.startListening(ri);
        } catch (Exception e) {
            Log.e(TAG, "startWakeListening err: " + e.getMessage());
            destroyRecognizer();
            scheduleNextListen(1200L);
        }
    }

    private void destroyRecognizer() {
        if (recognizer != null) {
            try { recognizer.cancel(); } catch (Exception ignored) {}
            try { recognizer.destroy(); } catch (Exception ignored) {}
            recognizer = null;
        }
    }

    private void scheduleNextListen(long delayMs) {
        handler.removeCallbacks(listenTick);
        handler.postDelayed(listenTick, delayMs);
    }

    private final RecognitionListener wakeListener = new RecognitionListener() {
        @Override public void onReadyForSpeech(Bundle params) { backoffMs = 350; }
        @Override public void onBeginningOfSpeech() {}
        @Override public void onRmsChanged(float rmsdB) {}
        @Override public void onBufferReceived(byte[] buffer) {}
        @Override public void onEndOfSpeech() {}

        @Override
        public void onError(int error) {
            if (triggeredNow || pausedForLive) return;
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                prefs.setJarvisWakeEnabled(false);
                stopSelf();
                return;
            }
            if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                    || error == SpeechRecognizer.ERROR_CLIENT
                    || error == SpeechRecognizer.ERROR_AUDIO) {
                destroyRecognizer();
                backoffMs = Math.min(3000, backoffMs + 500);
                scheduleNextListen(backoffMs);
            } else {
                // NO_MATCH or SPEECH_TIMEOUT -> normal quiet standby restart
                scheduleNextListen(350L);
            }
        }

        @Override
        public void onResults(Bundle results) {
            if (triggeredNow || pausedForLive) return;
            if (!checkWakeBundle(results, true)) {
                scheduleNextListen(300L);
            }
        }

        @Override
        public void onPartialResults(Bundle partialResults) {
            if (triggeredNow || pausedForLive) return;
            checkWakeBundle(partialResults, false);
        }

        @Override public void onEvent(int eventType, Bundle params) {}
    };

    private boolean checkWakeBundle(Bundle b, boolean isFinal) {
        if (b == null) return false;
        ArrayList<String> list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (list == null) return false;
        for (String cand : list) {
            if (cand == null) continue;
            Matcher m = WAKE_PAT.matcher(cand);
            if (m.find()) {
                String trailing = cand.substring(m.end()).trim();
                // Wait for final if user is still mid-command? Trigger immediately if just "Jarvis" or final!
                if (!isFinal && trailing.length() > 0 && trailing.length() < 12) {
                    return false; // Let user finish short command on final result (~400ms)
                }
                onJarvisTriggered(trailing);
                return true;
            }
        }
        return false;
    }

    private void onJarvisTriggered(String trailingCommand) {
        if (triggeredNow) return;
        triggeredNow = true;
        pausedForLive = true;
        handler.removeCallbacks(listenTick);
        destroyRecognizer();

        prefs.appendLog("Jarvis Wake Triggered" + (trailingCommand.isEmpty() ? "" : (": " + trailingCommand)));

        // Pleasant wake chime
        try {
            ToneGenerator tg = new ToneGenerator(AudioManager.STREAM_MUSIC, 75);
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 150);
            handler.postDelayed(tg::release, 350L);
        } catch (Exception ignored) {}

        String key = prefs.getGeminiKey();
        if (key.isEmpty()) {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            i.putExtra("open_tab", 2);
            startActivity(i);
            Toast.makeText(this, "Enter Gemini API Key in Settings for Jarvis!", Toast.LENGTH_LONG).show();
            return;
        }

        if (EkartAccessibilityService.isServiceConnected()) {
            EkartAccessibilityService.requestShowOverlay();
        }
        LiveTalkManager live = LiveTalkManager.getShared(this);
        if (!trailingCommand.isEmpty()) {
            live.setPendingInitialTextTurn(trailingCommand);
        }
        if (!live.isActive()) {
            live.start(key, VoiceToolExecutor.buildLiveContextSummary(this));
        } else if (!trailingCommand.isEmpty()) {
            live.sendTextTurn(trailingCommand);
        }
    }
}
