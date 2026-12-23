package com.ekartauto.helper;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.util.Base64;
import android.util.Log;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Real-time Gemini Live Talk engine (models/gemini-live-1 over v1beta BidiGenerateContent WS).
 * - Continuous 16kHz PCM mic streaming with built-in server VAD (hands-free multi-turn!)
 * - Hardware AcousticEchoCanceler + NoiseSuppressor so speaker playback doesn't echo into mic
 * - Immediate 24kHz PCM AudioTrack streaming playback (<1s latency) + barge-in interruption flush
 * - Live Telugu/English transcriptions + live tool/function execution
 */
public class LiveTalkManager {
    private static final String TAG = "EkartLiveAI";
    private static final String HOST = "generativelanguage.googleapis.com";
    private static final String WS_PATH_PREFIX =
            "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=";
    private static final String LIVE_MODEL = "models/gemini-live-1";

    public interface Callbacks {
        void onStateChanged(String state, String statusText, boolean isActive);
        void onUserTranscript(String text, boolean isFinal);
        void onAiTranscript(String text, boolean isTurnDone);
        String onToolCall(String name, JSONObject args);
        void onError(String message);
    }

    private static LiveTalkManager sharedInstance;

    public static synchronized LiveTalkManager getShared(Context ctx) {
        if (sharedInstance == null) {
            sharedInstance = new LiveTalkManager(ctx.getApplicationContext(), null);
        }
        return sharedInstance;
    }

    private final Context appCtx;
    private volatile Callbacks cb;
    private GeminiLiveClient client;

    private AudioRecord audioRecord;
    private AcousticEchoCanceler echoCanceler;
    private NoiseSuppressor noiseSuppressor;
    private AutomaticGainControl gainControl;
    private AudioTrack audioTrack;
    private Thread micThread;
    private Thread playThread;
    private final LinkedBlockingQueue<byte[]> audioQueue = new LinkedBlockingQueue<>(400);
    private final ExecutorService toolExec = Executors.newSingleThreadExecutor();
    private final Set<String> cancelledToolIds = Collections.synchronizedSet(new HashSet<>());
    private final StringBuilder turnUserSb = new StringBuilder();
    private final StringBuilder turnAiSb = new StringBuilder();

    private volatile boolean active = false;
    private volatile boolean setupDone = false;
    private volatile boolean micMuted = false;
    private volatile boolean modelSpeaking = false;
    private volatile boolean toolCallInFlight = false;
    private volatile long lastAudioPlayedAt = 0L;
    private volatile int reconnectAttempts = 0;
    private volatile String lastApiKey = "";
    private volatile String pendingInitialTextTurn = "";
    private volatile String lastState = "IDLE";
    private volatile String lastStatusText = "Tap 'Start Gemini Live Talk' — continuous Telugu voice conversation!";
    private int prevAudioMode = AudioManager.MODE_NORMAL;
    private boolean prevSpeakerOn = false;
    private boolean audioRoutingActive = false;

    public LiveTalkManager(Context ctx, Callbacks cb) {
        this.appCtx = ctx.getApplicationContext();
        this.cb = cb;
    }

    public void setCallbacks(Callbacks cb) {
        this.cb = cb;
    }

    public String getLastState() {
        return lastState;
    }

    public String getLastStatusText() {
        return lastStatusText;
    }

    private void notifyState(String state, String statusText, boolean isActive) {
        lastState = state;
        lastStatusText = statusText;
        Callbacks c = cb;
        if (c != null) c.onStateChanged(state, statusText, isActive);
        EkartAccessibilityService.requestRefreshUi();
    }

    private void notifyError(String message) {
        lastState = "ERROR";
        lastStatusText = "Live Error: " + message;
        new PrefsStore(appCtx).appendLog("LiveAI ERR: " + message);
        Callbacks c = cb;
        if (c != null) c.onError(message);
        EkartAccessibilityService.requestRefreshUi();
    }

    public boolean isActive() {
        return active;
    }

    public boolean isMuted() {
        return micMuted;
    }

    public void setMuted(boolean muted) {
        this.micMuted = muted;
        if (active) {
            notifyState(muted ? "MUTED" : "LISTENING",
                    muted ? "🔇 Mic Muted (Tap to unmute)" : "🎙️ Live Talk Active — Speak in Telugu anytime",
                    true);
        }
    }

    public synchronized void start(final String apiKey, final String liveStateSummary) {
        if (active) return;
        if (apiKey == null || apiKey.trim().isEmpty()) {
            notifyError("Please configure your Gemini API key in Settings first.");
            return;
        }
        reconnectAttempts = 0;
        lastApiKey = apiKey.trim();
        connectInternal(lastApiKey, liveStateSummary);
    }

    private synchronized void connectInternal(final String apiKey, final String liveStateSummary) {
        JarvisWakeService.pauseForLiveTalk();
        active = true;
        setupDone = false;
        micMuted = false;
        modelSpeaking = false;
        toolCallInFlight = false;
        cancelledToolIds.clear();
        notifyState("CONNECTING", reconnectAttempts > 0 ? "Reconnecting Live AI..." : "Connecting to Gemini Live...", true);
        if (EkartAccessibilityService.isServiceConnected()) {
            EkartAccessibilityService.requestShowOverlay();
        }

        initAudioPlayback();

        String path = WS_PATH_PREFIX + apiKey;
        client = new GeminiLiveClient(HOST, 443, path, new GeminiLiveClient.Listener() {
            @Override
            public void onOpen() {
                sendSetup(liveStateSummary);
            }

            @Override
            public void onMessage(String jsonText) {
                handleServerJson(jsonText);
            }

            @Override
            public void onClosed(int code, String reason) {
                Log.i(TAG, "Live WS closed: " + code + " " + reason);
                new PrefsStore(appCtx).appendLog("LiveWS closed [" + code + "] " + (reason != null ? reason : ""));
                boolean wasActive = active;
                boolean wasSetupDone = setupDone;
                stopInternal(false);
                boolean transientDrop = (code == 1006 || code == 1011 || code == 1012 || code == 1001);
                if (wasActive && wasSetupDone && transientDrop && reconnectAttempts < 1 && !lastApiKey.isEmpty()) {
                    reconnectAttempts++;
                    new Thread(() -> {
                        try { Thread.sleep(850L); } catch (InterruptedException ignored) {}
                        if (!active) {
                            connectInternal(lastApiKey, VoiceToolExecutor.buildLiveContextSummary(appCtx));
                        }
                    }, "LiveReconnect").start();
                    return;
                }
                if (wasActive && code != 1000) {
                    String extra = (reason != null && !reason.isEmpty()) ? (" (" + reason + ")") : "";
                    notifyError("Live session closed [" + code + "]" + extra);
                } else {
                    notifyState("IDLE", "Tap Start Live Talk to speak in Telugu", false);
                }
            }

            @Override
            public void onError(String error) {
                Log.e(TAG, "Live WS error: " + error);
                stopInternal(false);
                notifyError(error);
            }
        });
        client.connectAsync();
    }

    public void setPendingInitialTextTurn(String text) {
        this.pendingInitialTextTurn = text == null ? "" : text.trim();
    }

    public void sendTextTurn(String text) {
        GeminiLiveClient c = client;
        if (!active || !setupDone || c == null || !c.isOpen()) return;
        try {
            JSONObject msg = new JSONObject().put("realtimeInput",
                    new JSONObject().put("text", text));
            c.sendText(msg.toString());
        } catch (Exception ignored) {}
    }

    public synchronized void stop() {
        reconnectAttempts = 99;
        stopInternal(true);
        notifyState("IDLE", "Live Talk stopped · Tap Start Live Talk anytime", false);
    }

    private void sendSetup(String liveStateSummary) {
        try {
            String sys = "Your name is Jarvis — a helpful Telugu/English Voice & Screen Assistant inside Ekart Fast Helper on the user's phone. When user calls you 'Jarvis', respond promptly and warmly!\n"
                    + "Speak concisely and warmly in natural Telugu (1-3 sentences) and understand Telugu, Tenglish, and English.\n"
                    + "RULES:\n"
                    + "1. Screen inspect: Call read_screen(detail='full') when user asks what is on screen or before tapping.\n"
                    + "2. Touch / Type / Scroll / Nav: Call screen_action(action, target).\n"
                    + "3. Open apps / URLs / Dial: Call open_app_or_link(kind, target) — e.g. app='Ekart','WhatsApp','PhonePe','Maps','YouTube','Phone'.\n"
                    + "4. Payments / Amounts / Highlight / Date Totals: ALWAYS call scan_payments_or_highlight(mode='calculate_total' or 'find_and_highlight', date_filter, exact_amount, min_amount, max_amount, find_all)! It scrolls automatically, avoids double-counting, extracts Rupee totals + Transaction IDs, and draws visual highlight boxes on screen.\n"
                    + "5. Ekart batch mode: Call ekart_batch(command, value) for start_delivery_all, reschedule_all, set_area, set_sheet, retry_skipped, pause, sleep, status.\n"
                    + "6. Memory: When user asks to remember anything ('gurthu pettuko'), call memory_tool(action='save', note=...).\n"
                    + "7. Safety: Never auto-bypass CAPTCHAs, Play Protect dialogs, system permissions, or tap 'SOS' / 'Reject All'.\n\n"
                    + "CURRENT LIVE CONTEXT:\n" + liveStateSummary;

            JSONArray fnDecls = new JSONArray();
            fnDecls.put(toolDecl("read_screen",
                    "Reads all visible UI items, grouped rows, text, and buttons on the current phone screen.",
                    new JSONObject().put("detail", new JSONObject()
                            .put("type", "string")
                            .put("description", "Use 'full' for complete screen text.")),
                    new JSONArray()));
            fnDecls.put(toolDecl("screen_action",
                    "Interacts with current screen: tap a target/index, tap_xy coordinates, type text into an input box, scroll_down, scroll_up, back, home, recents, or notifications. Always returns the updated screen.",
                    new JSONObject()
                            .put("action", new JSONObject().put("type", "string").put("enum", new JSONArray()
                                    .put("tap").put("tap_xy").put("type")
                                    .put("scroll_down").put("scroll_up").put("scroll_left").put("scroll_right")
                                    .put("back").put("home").put("recents").put("notifications")))
                            .put("target", new JSONObject().put("type", "string").put("description", "Text, label, '#index', or text to type."))
                            .put("field_hint", new JSONObject().put("type", "string"))
                            .put("x_percent", new JSONObject().put("type", "integer"))
                            .put("y_percent", new JSONObject().put("type", "integer"))
                            .put("submit", new JSONObject().put("type", "boolean")),
                    new JSONArray().put("action")));
            fnDecls.put(toolDecl("scan_payments_or_highlight",
                    "Auto-scrolls payment/order lists, calculates date/amount totals, OR finds & visually highlights matching cards, amounts, and Transaction IDs on screen.",
                    new JSONObject()
                            .put("mode", new JSONObject().put("type", "string").put("enum", new JSONArray()
                                    .put("calculate_total").put("find_and_highlight").put("clear_highlights")))
                            .put("date_filter", new JSONObject().put("type", "string").put("description", "e.g. 'today', 'yesterday', '22 Dec', '22/12', or ''"))
                            .put("keyword_filter", new JSONObject().put("type", "string"))
                            .put("exact_amount", new JSONObject().put("type", "number"))
                            .put("min_amount", new JSONObject().put("type", "number"))
                            .put("max_amount", new JSONObject().put("type", "number"))
                            .put("find_all", new JSONObject().put("type", "boolean"))
                            .put("max_scrolls", new JSONObject().put("type", "integer")),
                    new JSONArray().put("mode")));
            fnDecls.put(toolDecl("open_app_or_link",
                    "Opens any installed Android app by name (Ekart, WhatsApp, PhonePe, Maps, Chrome, YouTube, Phone, Settings), opens a URL, or opens the phone dialer.",
                    new JSONObject()
                            .put("kind", new JSONObject().put("type", "string").put("enum", new JSONArray()
                                    .put("app").put("url").put("dial")))
                            .put("target", new JSONObject().put("type", "string")),
                    new JSONArray().put("kind").put("target")));
            fnDecls.put(toolDecl("ekart_batch",
                    "Controls Ekart Fast Helper batch automation, mode, filters, status, and OTA updates.",
                    new JSONObject()
                            .put("command", new JSONObject().put("type", "string").put("enum", new JSONArray()
                                    .put("status").put("start_delivery_all").put("reschedule_all")
                                    .put("switch_mode_start").put("switch_mode_reschedule")
                                    .put("set_area").put("set_sheet").put("retry_skipped")
                                    .put("pause").put("sleep").put("check_updates")))
                            .put("value", new JSONObject().put("type", "string")),
                    new JSONArray().put("command")));
            fnDecls.put(toolDecl("memory_tool",
                    "Saves permanent user notes/rules, lists memories, or forgets matching memories.",
                    new JSONObject()
                            .put("action", new JSONObject().put("type", "string").put("enum", new JSONArray()
                                    .put("save").put("forget").put("list")))
                            .put("note", new JSONObject().put("type", "string")),
                    new JSONArray().put("action")));

            JSONObject setup = new JSONObject()
                    .put("model", LIVE_MODEL)
                    .put("generationConfig", new JSONObject()
                            .put("responseModalities", new JSONArray().put("AUDIO"))
                            .put("speechConfig", new JSONObject().put("voiceConfig",
                                    new JSONObject().put("prebuiltVoiceConfig",
                                            new JSONObject().put("voiceName", "Fola")))))
                    .put("inputAudioTranscription", new JSONObject())
                    .put("outputAudioTranscription", new JSONObject())
                    .put("systemInstruction", new JSONObject().put("parts",
                            new JSONArray().put(new JSONObject().put("text", sys))))
                    .put("tools", new JSONArray().put(new JSONObject().put("functionDeclarations", fnDecls)));

            JSONObject payload = new JSONObject().put("setup", setup);
            client.sendText(payload.toString());
        } catch (Exception e) {
            notifyError("Setup failed: " + e.getMessage());
            stop();
        }
    }

    private static JSONObject toolDecl(String name, String desc, JSONObject props, JSONArray req) throws Exception {
        JSONObject schema = new JSONObject()
                .put("type", "object")
                .put("properties", props);
        if (req != null && req.length() > 0) {
            schema.put("required", req);
        }
        return new JSONObject()
                .put("name", name)
                .put("description", desc)
                .put("parameters", schema);
    }

    private void handleServerJson(String jsonText) {
        try {
            JSONObject msg = new JSONObject(jsonText);

            if (msg.has("setupComplete")) {
                setupDone = true;
                reconnectAttempts = 0;
                startMicStreaming();
                notifyState("LISTENING", "🎙️ Jarvis Live Active — Speak in Telugu anytime!", true);
                String pending = pendingInitialTextTurn;
                pendingInitialTextTurn = "";
                if (pending != null && !pending.isEmpty()) {
                    sendTextTurn(pending);
                }
                return;
            }

            if (msg.has("toolCallCancellation")) {
                JSONObject tcc = msg.optJSONObject("toolCallCancellation");
                JSONArray ids = tcc != null ? tcc.optJSONArray("ids") : null;
                if (ids != null) {
                    for (int i = 0; i < ids.length(); i++) {
                        String cid = ids.optString(i, "");
                        if (!cid.isEmpty()) cancelledToolIds.add(cid);
                    }
                }
                EkartAccessibilityService.cancelAiScan();
                return;
            }

            if (msg.has("toolCall")) {
                final JSONObject tc = msg.getJSONObject("toolCall");
                final JSONArray calls = tc.optJSONArray("functionCalls");
                if (calls != null) {
                    toolCallInFlight = true;
                    toolExec.submit(() -> {
                        try {
                            JSONArray responses = new JSONArray();
                            for (int i = 0; i < calls.length(); i++) {
                                if (!active) break;
                                JSONObject fc = calls.optJSONObject(i);
                                if (fc == null) continue;
                                String id = fc.optString("id", "");
                                String name = fc.optString("name", "");
                                if (!id.isEmpty() && cancelledToolIds.remove(id)) {
                                    continue;
                                }
                                JSONObject args = fc.optJSONObject("args");
                                if (args == null) args = new JSONObject();

                                String resText;
                                try {
                                    resText = VoiceToolExecutor.executeTool(appCtx, name, args);
                                    Callbacks c = cb;
                                    if (c != null) {
                                        c.onToolCall(name, args);
                                    }
                                } catch (Exception e) {
                                    resText = "Error: " + e.getMessage();
                                    new PrefsStore(appCtx).appendLog("LiveTool ERR [" + name + "]: " + e.getMessage());
                                }
                                if (!id.isEmpty() && cancelledToolIds.remove(id)) {
                                    continue;
                                }
                                responses.put(new JSONObject()
                                        .put("id", id)
                                        .put("name", name)
                                        .put("response", new JSONObject().put("result", resText)));
                            }
                            GeminiLiveClient cur = client;
                            if (active && cur != null && cur.isOpen() && responses.length() > 0) {
                                cur.sendText(new JSONObject().put("toolResponse",
                                        new JSONObject().put("functionResponses", responses)).toString());
                            }
                        } catch (Exception e) {
                            Log.e(TAG, "Tool exec failed: " + e.getMessage());
                            new PrefsStore(appCtx).appendLog("LiveTool EX: " + e.getMessage());
                        } finally {
                            toolCallInFlight = false;
                        }
                    });
                }
                return;
            }

            JSONObject sc = msg.optJSONObject("serverContent");
            if (sc == null) return;

            if (sc.optBoolean("interrupted", false)) {
                modelSpeaking = false;
                EkartAccessibilityService.cancelAiScan();
                flushAudioPlayback();
                notifyState("LISTENING", "🎙️ Listening...", true);
            }

            Callbacks c = cb;
            JSONObject inTr = sc.optJSONObject("inputTranscription");
            if (inTr != null) {
                String t = inTr.optString("text", "");
                if (!t.isEmpty()) {
                    synchronized (turnUserSb) { turnUserSb.append(t); }
                    if (c != null) c.onUserTranscript(t, true);
                }
            }
            JSONObject interimTr = sc.optJSONObject("interimInputTranscription");
            if (interimTr != null) {
                String t = interimTr.optString("text", "");
                if (!t.isEmpty() && c != null) c.onUserTranscript(t, false);
            }

            JSONObject outTr = sc.optJSONObject("outputTranscription");
            if (outTr != null) {
                String t = outTr.optString("text", "");
                if (!t.isEmpty()) {
                    flushPendingUserTurnToPrefs();
                    synchronized (turnAiSb) { turnAiSb.append(t); }
                    if (c != null) c.onAiTranscript(t, false);
                }
            }

            JSONObject mt = sc.optJSONObject("modelTurn");
            if (mt != null) {
                JSONArray parts = mt.optJSONArray("parts");
                if (parts != null) {
                    for (int i = 0; i < parts.length(); i++) {
                        JSONObject p = parts.optJSONObject(i);
                        if (p == null) continue;
                        JSONObject inline = p.optJSONObject("inlineData");
                        if (inline != null) {
                            String b64 = inline.optString("data", "");
                            if (!b64.isEmpty()) {
                                if (!modelSpeaking) {
                                    modelSpeaking = true;
                                    flushPendingUserTurnToPrefs();
                                    notifyState("SPEAKING", "🔊 Gemini Speaking (Speak anytime to interrupt)", true);
                                }
                                byte[] pcm24k = Base64.decode(b64, Base64.DEFAULT);
                                playPcm24k(pcm24k);
                            }
                        }
                    }
                }
            }

            if (sc.optBoolean("turnComplete", false)) {
                modelSpeaking = false;
                flushPendingUserTurnToPrefs();
                flushPendingAiTurnToPrefs();
                if (c != null) c.onAiTranscript("", true);
                if (active) {
                    notifyState(micMuted ? "MUTED" : "LISTENING",
                            micMuted ? "🔇 Mic Muted" : "🎙️ Listening — Speak in Telugu...", true);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Parse error: " + e.getMessage());
        }
    }

    private void initAudioPlayback() {
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                prevAudioMode = am.getMode();
                prevSpeakerOn = am.isSpeakerphoneOn();
                // Use MODE_NORMAL + USAGE_MEDIA so Android routes through main stereo/Dolby speakers
                // (never earpiece), while Bluetooth/wired headsets still work automatically.
                am.setMode(AudioManager.MODE_NORMAL);
                if (android.os.Build.VERSION.SDK_INT >= 31) {
                    try { am.clearCommunicationDevice(); } catch (Exception ignored) {}
                }
                audioRoutingActive = true;
            }
            int minBuf = AudioTrack.getMinBufferSize(
                    24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(minBuf * 2, 16384);
            audioTrack = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(24000)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setBufferSizeInBytes(bufSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            audioTrack.play();
            audioQueue.clear();
            playThread = new Thread(() -> {
                while (active) {
                    try {
                        byte[] pcm = audioQueue.poll(150, TimeUnit.MILLISECONDS);
                        if (pcm != null && pcm.length > 0 && audioTrack != null && active) {
                            lastAudioPlayedAt = System.currentTimeMillis();
                            audioTrack.write(pcm, 0, pcm.length);
                            lastAudioPlayedAt = System.currentTimeMillis();
                        }
                    } catch (InterruptedException ignored) {
                        break;
                    } catch (Exception ignored) {}
                }
            }, "LiveAudioPlay");
            playThread.start();
        } catch (Exception e) {
            Log.e(TAG, "AudioTrack init failed", e);
        }
    }

    private void playPcm24k(byte[] pcm) {
        if (active && pcm != null && pcm.length > 0) {
            audioQueue.offer(pcm);
        }
    }

    private void flushAudioPlayback() {
        audioQueue.clear();
        if (audioTrack != null) {
            try {
                audioTrack.pause();
                audioTrack.flush();
                audioTrack.play();
            } catch (Exception ignored) {}
        }
    }

    private void flushPendingUserTurnToPrefs() {
        String txt;
        synchronized (turnUserSb) {
            txt = turnUserSb.toString().trim();
            turnUserSb.setLength(0);
        }
        if (!txt.isEmpty()) {
            new PrefsStore(appCtx).appendAiConversationTurn("User", txt);
        }
    }

    private void flushPendingAiTurnToPrefs() {
        String txt;
        synchronized (turnAiSb) {
            txt = turnAiSb.toString().trim();
            turnAiSb.setLength(0);
        }
        if (!txt.isEmpty()) {
            new PrefsStore(appCtx).appendAiConversationTurn("AI", txt);
        }
    }

    private static int calcRms16(byte[] pcm, int len) {
        if (pcm == null || len < 2) return 0;
        long sum = 0;
        int samples = len / 2;
        for (int i = 0; i + 1 < len; i += 2) {
            short s = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            sum += (long) s * s;
        }
        return samples > 0 ? (int) Math.sqrt((double) sum / samples) : 0;
    }

    private void startMicStreaming() {
        int minBuf = AudioRecord.getMinBufferSize(
                16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int recBuf = Math.max(minBuf * 2, 6400);
        try {
            // VOICE_RECOGNITION uses primary bottom mic without muffled call-mode DSP on HyperOS/Android
            audioRecord = new AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    16000,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    recBuf
            );
            if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                audioRecord.release();
                audioRecord = new AudioRecord(
                        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                        16000,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        recBuf
                );
            }
            if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                audioRecord.release();
                audioRecord = new AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        16000,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        recBuf
                );
            }
            if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                notifyError("Could not initialize microphone");
                stop();
                return;
            }

            int sid = audioRecord.getAudioSessionId();
            boolean aecOn = false;
            try {
                if (AcousticEchoCanceler.isAvailable()) {
                    echoCanceler = AcousticEchoCanceler.create(sid);
                    if (echoCanceler != null) {
                        echoCanceler.setEnabled(true);
                        aecOn = echoCanceler.getEnabled();
                    }
                }
                if (NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = NoiseSuppressor.create(sid);
                    if (noiseSuppressor != null) noiseSuppressor.setEnabled(true);
                }
                if (AutomaticGainControl.isAvailable()) {
                    gainControl = AutomaticGainControl.create(sid);
                    if (gainControl != null) gainControl.setEnabled(true);
                }
            } catch (Exception ignored) {}
            final boolean hardwareAec = aecOn;

            audioRecord.startRecording();
            micThread = new Thread(() -> {
                byte[] chunk = new byte[1280]; // 40ms low-latency frame at 16kHz 16-bit mono
                byte[] silence = new byte[1280];
                while (active && setupDone && audioRecord != null) {
                    int n = audioRecord.read(chunk, 0, chunk.length);
                    if (n <= 0) continue;
                    if (toolCallInFlight) continue;
                    boolean speakerActive = modelSpeaking
                            || !audioQueue.isEmpty()
                            || (System.currentTimeMillis() - lastAudioPlayedAt < 380L);
                    boolean loudBargeIn = !hardwareAec && speakerActive && calcRms16(chunk, n) >= 1350;
                    boolean suppressForEcho = micMuted || (!hardwareAec && speakerActive && !loudBargeIn);
                    byte[] toSend;
                    int sendLen;
                    if (suppressForEcho) {
                        toSend = silence;
                        sendLen = Math.min(n, silence.length);
                    } else {
                        toSend = chunk;
                        sendLen = n;
                    }
                    try {
                        String b64 = Base64.encodeToString(toSend, 0, sendLen, Base64.NO_WRAP);
                        JSONObject msg = new JSONObject().put("realtimeInput",
                                new JSONObject().put("audio", new JSONObject()
                                        .put("data", b64)
                                        .put("mimeType", "audio/pcm;rate=16000")));
                        if (client != null && client.isOpen()) {
                            client.sendText(msg.toString());
                        }
                    } catch (Exception ignored) {}
                }
            }, "LiveMicStream");
            micThread.start();
        } catch (SecurityException se) {
            notifyError("Microphone permission denied");
            stop();
        } catch (Exception e) {
            notifyError("Mic start failed: " + e.getMessage());
            stop();
        }
    }

    private synchronized void stopInternal(boolean closeSocket) {
        active = false;
        setupDone = false;
        modelSpeaking = false;
        toolCallInFlight = false;
        cancelledToolIds.clear();
        EkartAccessibilityService.cancelAiScan();

        if (audioRecord != null) {
            try { audioRecord.stop(); } catch (Exception ignored) {}
            try { audioRecord.release(); } catch (Exception ignored) {}
            audioRecord = null;
        }
        if (echoCanceler != null) {
            try { echoCanceler.release(); } catch (Exception ignored) {}
            echoCanceler = null;
        }
        if (noiseSuppressor != null) {
            try { noiseSuppressor.release(); } catch (Exception ignored) {}
            noiseSuppressor = null;
        }
        if (gainControl != null) {
            try { gainControl.release(); } catch (Exception ignored) {}
            gainControl = null;
        }
        flushPendingUserTurnToPrefs();
        flushPendingAiTurnToPrefs();
        if (micThread != null) {
            try { micThread.join(300L); } catch (InterruptedException ignored) {}
            micThread = null;
        }
        audioQueue.clear();
        if (playThread != null) {
            playThread.interrupt();
            try { playThread.join(250L); } catch (InterruptedException ignored) {}
            playThread = null;
        }
        if (audioTrack != null) {
            try { audioTrack.pause(); } catch (Exception ignored) {}
            try { audioTrack.flush(); } catch (Exception ignored) {}
            try { audioTrack.release(); } catch (Exception ignored) {}
            audioTrack = null;
        }
        if (audioRoutingActive) {
            try {
                AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    am.setSpeakerphoneOn(prevSpeakerOn);
                    am.setMode(prevAudioMode);
                }
            } catch (Exception ignored) {}
            audioRoutingActive = false;
        }
        if (closeSocket && client != null) {
            client.close();
        }
        client = null;
        JarvisWakeService.resumeIfEnabled(appCtx);
    }
}
