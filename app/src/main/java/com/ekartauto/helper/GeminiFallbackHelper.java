package com.ekartauto.helper;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Gemini API helper for:
 * 1) Mode-aware unknown screen recovery (Start Delivery vs Reschedule)
 * 2) Batch fuzzy/smart address matching for misspelled area names
 * 3) Live API key validation test
 */
public class GeminiFallbackHelper {
    private static final String[] CANDIDATE_MODELS = {
            "gemini-3.5-flash-lite",
            "gemini-flash-lite-latest",
            "gemini-3.8-flash",
            "gemini-flash-latest"
    };
    private static volatile String activeModel = CANDIDATE_MODELS[0];

    public interface Callback {
        void onResult(String action, String targetText, String reason);
    }

    public interface AreaMatchCallback {
        void onResult(boolean ok, Set<Integer> matchedIndices, String errorMsg);
    }

    public interface TestCallback {
        void onResult(boolean ok, String message);
    }

    public static class VoiceAction {
        public final String type;
        public final String value;

        public VoiceAction(String type, String value) {
            this.type = type;
            this.value = value;
        }
    }

    public interface VoiceCommandCallback {
        void onResult(boolean ok, String transcript, String replyTe, List<VoiceAction> actions, String errorMsg);
    }

    public interface TtsCallback {
        void onResult(boolean ok, byte[] audioBytes, String mimeType, String errorMsg);
    }

    private static String callGeminiJson(String apiKey, String prompt, int timeoutMs) throws Exception {
        JSONArray parts = new JSONArray().put(new JSONObject().put("text", prompt));
        return callGeminiPartsJson(apiKey, parts, timeoutMs);
    }

    private static String callGeminiPartsJson(String apiKey, JSONArray parts, int timeoutMs) throws Exception {
        Exception lastErr = null;
        // Try activeModel first, then fall back through CANDIDATE_MODELS if 404 model-not-found
        String[] order = new String[CANDIDATE_MODELS.length];
        order[0] = activeModel;
        int idx = 1;
        for (String m : CANDIDATE_MODELS) {
            if (!m.equals(activeModel) && idx < order.length) {
                order[idx++] = m;
            }
        }
        for (String model : order) {
            if (model == null) continue;
            try {
                String res = callGeminiModel(apiKey, model, parts, timeoutMs);
                activeModel = model;
                return res;
            } catch (ModelNotFoundException e) {
                lastErr = e;
            }
        }
        throw lastErr != null ? lastErr : new RuntimeException("No compatible Gemini model found");
    }

    private static class ModelNotFoundException extends RuntimeException {
        ModelNotFoundException(String msg) { super(msg); }
    }

    private static String callGeminiModel(String apiKey, String model, JSONArray parts, int timeoutMs) throws Exception {
        String endpoint = "https://generativelanguage.googleapis.com/v1beta/models/"
                + model + ":generateContent?key=" + apiKey.trim();

        JSONObject content = new JSONObject().put("parts", parts);
        JSONObject genCfg = new JSONObject()
                .put("temperature", 0.2)
                .put("responseMimeType", "application/json");
        JSONObject body = new JSONObject()
                .put("contents", new JSONArray().put(content))
                .put("generationConfig", genCfg);

        HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(timeoutMs);
        conn.setDoOutput(true);

        try (OutputStream os = conn.getOutputStream()) {
            os.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }

        int code = conn.getResponseCode();
        BufferedReader br = new BufferedReader(new InputStreamReader(
                code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(),
                StandardCharsets.UTF_8));
        StringBuilder resp = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) resp.append(line);
        br.close();

        if (code == 404) {
            throw new ModelNotFoundException("HTTP 404: " + resp.toString());
        }
        if (code < 200 || code >= 300) {
            throw new RuntimeException("HTTP " + code + ": " + resp.toString());
        }

        JSONObject root = new JSONObject(resp.toString());
        return root.getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
                .trim();
    }

    public static void testApiKeyAsync(final String apiKey, final TestCallback callback) {
        new Thread(() -> {
            try {
                if (apiKey == null || apiKey.trim().isEmpty()) {
                    callback.onResult(false, "Please enter an API key first");
                    return;
                }
                String raw = callGeminiJson(
                        apiKey,
                        "Reply with JSON {\"ok\":true,\"status\":\"ready\"}",
                        6000);
                JSONObject obj = new JSONObject(raw);
                if (obj.optBoolean("ok", false) || raw.contains("ready")) {
                    callback.onResult(true, "✓ API Key Valid (" + activeModel + ")");
                } else {
                    callback.onResult(true, "✓ Connected (" + activeModel + ")");
                }
            } catch (Exception e) {
                String msg = e.getMessage() == null ? "Connection failed" : e.getMessage();
                if (msg.length() > 110) msg = msg.substring(0, 110) + "...";
                callback.onResult(false, "✗ Failed: " + msg);
            }
        }).start();
    }

    public static void analyzeUnknownScreenAsync(
            final String apiKey,
            final String mode,
            final String screenSummary,
            final Callback callback) {
        new Thread(() -> {
            try {
                if (apiKey == null || apiKey.trim().isEmpty()) {
                    callback.onResult("pause", "", "No Gemini API key configured");
                    return;
                }
                String modeLabel = PrefsStore.MODE_RESCHEDULE.equals(mode)
                        ? "Request for Reschedule"
                        : "Start Delivery Only";

                String prompt = "You are a safety-conscious UI helper for an Ekart delivery app automation currently in '" + modeLabel + "' mode.\n"
                        + "An unexpected screen or popup appeared. Choose the safest recovery action.\n"
                        + "STRICT RULES:\n"
                        + "- NEVER choose 'SOS', 'Reject All', 'Call', or any destructive/cancel-order button.\n"
                        + "- NEVER try to bypass location/GPS warnings; if it's a distance/location block, return action='back'.\n"
                        + "- In 'Start Delivery Only' mode, NEVER tap 'Request for reschedule' or shipment reject 'X'.\n"
                        + "- Allowed actions: 'click_text' (safe dismiss/continue like OK, Okay, CONTINUE, Got it, Close), 'back', or 'pause'.\n"
                        + "Return ONLY compact JSON: {\"action\":\"...\",\"target\":\"exact button text if click_text\",\"reason\":\"short\"}\n\n"
                        + "Visible screen elements:\n" + screenSummary;

                String txt = callGeminiJson(apiKey, prompt, 7000);
                JSONObject decision = new JSONObject(txt);
                String action = decision.optString("action", "pause");
                String target = decision.optString("target", "");
                String reason = decision.optString("reason", "");
                callback.onResult(action, target, reason);
            } catch (Exception e) {
                callback.onResult("pause", "", "AI err: " + e.getMessage());
            }
        }).start();
    }

    /**
     * Evaluates a batch of customer address strings against the user's area filter query,
     * catching misspellings, phonetic variants, and abbreviations.
     */
    public static void matchAreaAddressesBatchAsync(
            final String apiKey,
            final String areaQuery,
            final List<String> addresses,
            final AreaMatchCallback callback) {
        new Thread(() -> {
            try {
                if (apiKey == null || apiKey.trim().isEmpty() || addresses == null || addresses.isEmpty()) {
                    callback.onResult(false, new HashSet<>(), "No key/addresses");
                    return;
                }
                StringBuilder listSb = new StringBuilder();
                for (int i = 0; i < addresses.size(); i++) {
                    listSb.append(i).append(": ").append(addresses.get(i)).append('\n');
                }
                String prompt = "You match Indian delivery addresses against an area filter keyword.\n"
                        + "Target area keywords: \"" + areaQuery + "\"\n"
                        + "Match addresses that belong to or mention this area, INCLUDING spelling mistakes, phonetic variations "
                        + "(e.g. 'ravindhra nagar' / 'ravinda nagar' for 'Ravindra nagar', 'old diary form' for 'Old dairy farm'), "
                        + "or common abbreviations (e.g. 'ngr' for 'nagar'). Do NOT match clearly different areas.\n"
                        + "Return ONLY JSON: {\"matched_indices\":[0, 2]}\n\n"
                        + "Addresses:\n" + listSb.toString();

                String txt = callGeminiJson(apiKey, prompt, 7000);
                JSONObject obj = new JSONObject(txt);
                JSONArray arr = obj.optJSONArray("matched_indices");
                Set<Integer> matched = new HashSet<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        matched.add(arr.optInt(i, -1));
                    }
                }
                callback.onResult(true, matched, "");
            } catch (Exception e) {
                callback.onResult(false, new HashSet<>(), e.getMessage());
            }
        }).start();
    }

    /**
     * Understands Telugu / Tenglish / English voice (WAV) or typed chat commands and returns
     * both a natural conversational Telugu reply and executable automation actions.
     */
    public static void sendVoiceOrTextCommandAsync(
            final String apiKey,
            final byte[] audioWav,
            final String userText,
            final String liveContext,
            final VoiceCommandCallback callback) {
        new Thread(() -> {
            try {
                if (apiKey == null || apiKey.trim().isEmpty()) {
                    callback.onResult(false, "", "", new java.util.ArrayList<>(), "Gemini API Key required in Settings");
                    return;
                }
                String sysPrompt = "You are 'Ekart AI Voice Assistant' inside the Ekart Fast Helper Android app.\n"
                        + "The user is an Ekart delivery field executive speaking or typing in Telugu, Tenglish, or English.\n"
                        + "Listen to their audio (or read their text) carefully, understand what they want, and respond in warm, natural spoken Telugu (using clear Telugu script or natural Telugu phrasing easy to pronounce aloud).\n"
                        + "Also return a list of safe app actions to execute their request if asked.\n\n"
                        + "AVAILABLE ACTIONS:\n"
                        + "- set_mode: value='start_delivery' OR 'reschedule'\n"
                        + "- set_area_filter: value='<area keywords>'\n"
                        + "- clear_area_filter: value=''\n"
                        + "- set_sheet_filter: value='<sheet id(s)>'\n"
                        + "- clear_sheet_filter: value=''\n"
                        + "- retry_skipped: value=''\n"
                        + "- start_automation: value='' (launches Ekart & starts automation immediately)\n"
                        + "- pause_automation: value=''\n"
                        + "- wake_service: value=''\n"
                        + "- sleep_service: value=''\n"
                        + "- check_updates: value=''\n"
                        + "- none: value='' (for pure status reports, questions, or conversation)\n\n"
                        + "LIVE APP STATE:\n" + liveContext + "\n\n"
                        + "Return ONLY JSON:\n"
                        + "{\"transcript\":\"what user said\",\"reply_te\":\"spoken Telugu reply\",\"actions\":[{\"type\":\"...\",\"value\":\"...\"}]}";

                JSONArray parts = new JSONArray();
                parts.put(new JSONObject().put("text", sysPrompt));
                if (audioWav != null && audioWav.length > 0) {
                    String b64 = Base64.encodeToString(audioWav, Base64.NO_WRAP);
                    parts.put(new JSONObject().put("inlineData", new JSONObject()
                            .put("mimeType", "audio/wav")
                            .put("data", b64)));
                }
                if (userText != null && !userText.trim().isEmpty()) {
                    parts.put(new JSONObject().put("text", "User message: " + userText.trim()));
                }

                String raw = callGeminiPartsJson(apiKey, parts, 22000);
                JSONObject obj = new JSONObject(raw);
                String transcript = obj.optString("transcript", userText != null ? userText : "");
                String replyTe = obj.optString("reply_te", "");
                JSONArray arr = obj.optJSONArray("actions");
                java.util.List<VoiceAction> actions = new java.util.ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject a = arr.optJSONObject(i);
                        if (a == null) continue;
                        String t = a.optString("type", "").trim();
                        String v = a.optString("value", "").trim();
                        if (!t.isEmpty() && !"none".equals(t)) {
                            actions.add(new VoiceAction(t, v));
                        }
                    }
                }
                callback.onResult(true, transcript, replyTe, actions, "");
            } catch (Exception e) {
                String msg = e.getMessage() == null ? "Voice AI failed" : e.getMessage();
                if (msg.length() > 120) msg = msg.substring(0, 120) + "...";
                callback.onResult(false, "", "", new java.util.ArrayList<>(), msg);
            }
        }).start();
    }

    /**
     * Generates natural Telugu speech audio using Gemini 3.8 Flash TTS Interactions API.
     */
    public static void synthesizeTeluguSpeechAsync(
            final String apiKey,
            final String textToSpeak,
            final TtsCallback callback) {
        new Thread(() -> {
            if (apiKey == null || apiKey.trim().isEmpty() || textToSpeak == null || textToSpeak.trim().isEmpty()) {
                callback.onResult(false, null, "", "Empty text or key");
                return;
            }
            String[] ttsModels = {"gemini-3.8-flash-tts", "gemini-3.8-flash-lite-tts"};
            Exception lastErr = null;
            for (String m : ttsModels) {
                HttpURLConnection conn = null;
                try {
                    JSONObject ann = new JSONObject()
                            .put("type", "speech_metadata")
                            .put("style", "warm, clear, helpful conversational Telugu assistant");
                    JSONObject contentItem = new JSONObject()
                            .put("type", "text")
                            .put("text", textToSpeak.trim())
                            .put("annotations", new JSONArray().put(ann));
                    JSONObject inputObj = new JSONObject()
                            .put("type", "user_input")
                            .put("content", new JSONArray().put(contentItem));
                    JSONObject body = new JSONObject()
                            .put("model", m)
                            .put("input", new JSONArray().put(inputObj))
                            .put("response_format", new JSONObject().put("type", "audio"))
                            .put("generation_config", new JSONObject().put("speech_config",
                                    new JSONArray().put(new JSONObject().put("voice", "Kore"))));

                    conn = (HttpURLConnection) new URL("https://generativelanguage.googleapis.com/v1beta/interactions").openConnection();
                    conn.setRequestMethod("POST");
                    conn.setRequestProperty("x-goog-api-key", apiKey.trim());
                    conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                    conn.setConnectTimeout(6000);
                    conn.setReadTimeout(18000);
                    conn.setDoOutput(true);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(body.toString().getBytes(StandardCharsets.UTF_8));
                    }

                    int code = conn.getResponseCode();
                    BufferedReader br = new BufferedReader(new InputStreamReader(
                            code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(),
                            StandardCharsets.UTF_8));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                    br.close();

                    if (code < 200 || code >= 300) {
                        lastErr = new RuntimeException("HTTP " + code);
                        continue;
                    }
                    JSONObject resp = new JSONObject(sb.toString());
                    JSONArray steps = resp.optJSONArray("steps");
                    String b64Audio = "";
                    String mime = "audio/wav";
                    if (steps != null) {
                        for (int s = steps.length() - 1; s >= 0; s--) {
                            JSONObject step = steps.optJSONObject(s);
                            if (step == null) continue;
                            JSONArray contents = step.optJSONArray("content");
                            if (contents == null) continue;
                            for (int c = contents.length() - 1; c >= 0; c--) {
                                JSONObject ci = contents.optJSONObject(c);
                                if (ci != null && "audio".equals(ci.optString("type"))) {
                                    b64Audio = ci.optString("data", "");
                                    mime = ci.optString("mime_type", "audio/wav");
                                    break;
                                }
                            }
                            if (!b64Audio.isEmpty()) break;
                        }
                    }
                    if (!b64Audio.isEmpty()) {
                        byte[] decoded = Base64.decode(b64Audio, Base64.DEFAULT);
                        callback.onResult(true, decoded, mime, "");
                        return;
                    }
                } catch (Exception e) {
                    lastErr = e;
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
            callback.onResult(false, null, "", lastErr != null ? lastErr.getMessage() : "TTS failed");
        }).start();
    }
}
