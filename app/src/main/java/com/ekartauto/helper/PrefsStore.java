package com.ekartauto.helper;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Persistent storage for separate Start Delivery & Request for Reschedule modes,
 * area filter, visited customers, skipped customers list, completed runsheets, and settings.
 */
public class PrefsStore {
    public static final String MODE_START_DELIVERY = "start_delivery";
    public static final String MODE_RESCHEDULE = "reschedule";
    public static final String DEFAULT_UPDATE_URL =
            "https://api.github.com/repos/SaradaBabai/ekart-helper/contents/update.json";

    private static final String PREF_NAME = "ekart_fast_helper_prefs";

    private static final String KEY_MODE = "active_mode";
    private static final String KEY_SCHEMA_VER = "pref_schema_ver";
    private static final String KEY_AREA_FILTER = "area_filter";
    private static final String KEY_SHEET_FILTER = "sheet_filter";
    private static final String KEY_VISITED_DATE = "visited_date";
    private static final String KEY_VISITED_START = "visited_start_customers";
    private static final String KEY_VISITED_RESCHED = "visited_resched_customers";
    private static final String KEY_SHEETS_START = "completed_sheets_start";
    private static final String KEY_SHEETS_RESCHED = "completed_sheets_resched";

    private static final String KEY_MULTI_SHEET = "multi_sheet";
    private static final String KEY_SKIP_RFR = "skip_rfr";
    private static final String KEY_TURBO_MODE = "turbo_mode";
    private static final String KEY_AI_ENABLED = "ai_enabled";
    private static final String KEY_KEEP_AWAKE = "keep_awake";
    private static final String KEY_AUTO_OFF_DONE = "auto_off_done";
    private static final String KEY_SERVICE_SLEEPING = "service_sleeping";
    private static final String KEY_VIBRATE_ALERTS = "vibrate_alerts";
    private static final String KEY_AI_VOICE_REPLY = "ai_voice_reply";
    private static final String KEY_UPDATE_URL = "ota_update_url";
    private static final String KEY_GEMINI_KEY = "gemini_api_key";

    private static final String KEY_STAT_CLICKED = "stat_clicked";
    private static final String KEY_STAT_ALREADY = "stat_already";
    private static final String KEY_STAT_SKIPPED = "stat_skipped";
    private static final String KEY_SKIPPED_LIST = "skipped_customers_list";
    private static final String KEY_LOGS = "activity_logs";
    private static final String KEY_AI_MEMORY = "ai_saved_memories";
    private static final String KEY_AI_RECENT_TURNS = "ai_recent_turns";
    private static final String KEY_JARVIS_WAKE = "jarvis_wake_enabled";

    private final SharedPreferences prefs;

    public PrefsStore(Context ctx) {
        this.prefs = ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        ensureSameDayOrKeep();
    }

    private String todayStr() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    private void ensureSameDayOrKeep() {
        String saved = prefs.getString(KEY_VISITED_DATE, "");
        String today = todayStr();
        int schemaVer = prefs.getInt(KEY_SCHEMA_VER, 0);
        if (!today.equals(saved) || schemaVer < 24) {
            prefs.edit()
                    .putInt(KEY_SCHEMA_VER, 24)
                    .putString(KEY_VISITED_DATE, today)
                    .putStringSet(KEY_VISITED_START, new HashSet<>())
                    .putStringSet(KEY_VISITED_RESCHED, new HashSet<>())
                    .putStringSet(KEY_SHEETS_START, new HashSet<>())
                    .putStringSet(KEY_SHEETS_RESCHED, new HashSet<>())
                    .putInt(KEY_STAT_CLICKED, 0)
                    .putInt(KEY_STAT_ALREADY, 0)
                    .putInt(KEY_STAT_SKIPPED, 0)
                    .putString(KEY_SKIPPED_LIST, "")
                    .apply();
        }
    }

    public String getMode() {
        return prefs.getString(KEY_MODE, MODE_START_DELIVERY);
    }

    public void setMode(String mode) {
        if (!MODE_RESCHEDULE.equals(mode)) {
            mode = MODE_START_DELIVERY;
        }
        prefs.edit().putString(KEY_MODE, mode).apply();
    }

    public boolean isRescheduleMode() {
        return MODE_RESCHEDULE.equals(getMode());
    }

    public String getAreaFilter() {
        return prefs.getString(KEY_AREA_FILTER, "").trim();
    }

    public void setAreaFilter(String filter) {
        prefs.edit().putString(KEY_AREA_FILTER, filter == null ? "" : filter.trim()).apply();
    }

    private String visitedKeyForMode(String mode) {
        return MODE_RESCHEDULE.equals(mode) ? KEY_VISITED_RESCHED : KEY_VISITED_START;
    }

    private String sheetsKeyForMode(String mode) {
        return MODE_RESCHEDULE.equals(mode) ? KEY_SHEETS_RESCHED : KEY_SHEETS_START;
    }

    public boolean isCustomerVisited(String mode, String key) {
        Set<String> set = prefs.getStringSet(visitedKeyForMode(mode), Collections.emptySet());
        return set != null && set.contains(key);
    }

    public void markCustomerVisited(String mode, String key) {
        String prefKey = visitedKeyForMode(mode);
        Set<String> existing = prefs.getStringSet(prefKey, Collections.emptySet());
        Set<String> copy = new HashSet<>(existing != null ? existing : Collections.emptySet());
        copy.add(key);
        prefs.edit().putStringSet(prefKey, copy).apply();
    }

    public int getVisitedCustomerCount(String mode) {
        Set<String> existing = prefs.getStringSet(visitedKeyForMode(mode), Collections.emptySet());
        return existing == null ? 0 : existing.size();
    }

    public boolean isSheetCompleted(String mode, String sheetId) {
        Set<String> set = prefs.getStringSet(sheetsKeyForMode(mode), Collections.emptySet());
        return set != null && set.contains(sheetId);
    }

    public void markSheetCompleted(String mode, String sheetId) {
        if (sheetId == null || sheetId.isEmpty()) return;
        String prefKey = sheetsKeyForMode(mode);
        Set<String> existing = prefs.getStringSet(prefKey, Collections.emptySet());
        Set<String> copy = new HashSet<>(existing != null ? existing : Collections.emptySet());
        copy.add(sheetId);
        prefs.edit().putStringSet(prefKey, copy).apply();
    }

    public int getCompletedSheetCount(String mode) {
        Set<String> existing = prefs.getStringSet(sheetsKeyForMode(mode), Collections.emptySet());
        return existing == null ? 0 : existing.size();
    }

    public void clearTodayHistory() {
        prefs.edit()
                .putString(KEY_VISITED_DATE, todayStr())
                .putStringSet(KEY_VISITED_START, new HashSet<>())
                .putStringSet(KEY_VISITED_RESCHED, new HashSet<>())
                .putStringSet(KEY_SHEETS_START, new HashSet<>())
                .putStringSet(KEY_SHEETS_RESCHED, new HashSet<>())
                .putInt(KEY_STAT_CLICKED, 0)
                .putInt(KEY_STAT_ALREADY, 0)
                .putInt(KEY_STAT_SKIPPED, 0)
                .putString(KEY_SKIPPED_LIST, "")
                .putString(KEY_LOGS, "")
                .apply();
    }

    public void incrementStat(String status) {
        String key;
        if ("clicked_ok".equals(status)) {
            key = KEY_STAT_CLICKED;
        } else if ("already_started".equals(status)) {
            key = KEY_STAT_ALREADY;
        } else {
            key = KEY_STAT_SKIPPED;
        }
        int cur = prefs.getInt(key, 0);
        prefs.edit().putInt(key, cur + 1).apply();
    }

    public synchronized void addSkippedCustomer(String name, String reason, String sheetId, String mode) {
        if (name == null || name.trim().isEmpty()) name = "Customer";
        String ts = new SimpleDateFormat("HH:mm", Locale.US).format(new Date());
        String modeTag = MODE_RESCHEDULE.equals(mode) ? "Resched" : "Start";
        String sheetTag = (sheetId == null || sheetId.isEmpty()) ? "" : (" · #" + sheetId);
        String entry = "[" + ts + "] " + name.trim() + " — " + reason + " (" + modeTag + sheetTag + ")";

        String existing = prefs.getString(KEY_SKIPPED_LIST, "");
        String[] lines = existing.isEmpty() ? new String[0] : existing.split("\n");
        List<String> list = new ArrayList<>();
        list.add(entry);
        for (int i = 0; i < Math.min(lines.length, 99); i++) {
            if (!lines[i].trim().isEmpty()) list.add(lines[i]);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(list.get(i));
        }
        prefs.edit().putString(KEY_SKIPPED_LIST, sb.toString()).apply();
    }

    public synchronized void clearSkippedForRetry() {
        prefs.edit()
                .putStringSet(KEY_SHEETS_START, new HashSet<>())
                .putStringSet(KEY_SHEETS_RESCHED, new HashSet<>())
                .putInt(KEY_STAT_SKIPPED, 0)
                .putString(KEY_SKIPPED_LIST, "")
                .apply();
        appendLog("Retry Skipped armed (completed customers preserved)");
    }

    public String getSkippedCustomersText() {
        return prefs.getString(KEY_SKIPPED_LIST, "");
    }

    public int getClickedCount() {
        return prefs.getInt(KEY_STAT_CLICKED, 0);
    }

    public int getAlreadyCount() {
        return prefs.getInt(KEY_STAT_ALREADY, 0);
    }

    public int getSkippedCount() {
        return prefs.getInt(KEY_STAT_SKIPPED, 0);
    }

    public boolean isMultiSheetEnabled() {
        return prefs.getBoolean(KEY_MULTI_SHEET, true);
    }

    public void setMultiSheetEnabled(boolean val) {
        prefs.edit().putBoolean(KEY_MULTI_SHEET, val).apply();
    }

    public boolean isSkipRfrEnabled() {
        return prefs.getBoolean(KEY_SKIP_RFR, true);
    }

    public void setSkipRfrEnabled(boolean val) {
        prefs.edit().putBoolean(KEY_SKIP_RFR, val).apply();
    }

    public boolean isTurboMode() {
        return prefs.getBoolean(KEY_TURBO_MODE, true);
    }

    public void setTurboMode(boolean val) {
        prefs.edit().putBoolean(KEY_TURBO_MODE, val).apply();
    }

    public boolean isAiEnabled() {
        return prefs.getBoolean(KEY_AI_ENABLED, false);
    }

    public void setAiEnabled(boolean val) {
        prefs.edit().putBoolean(KEY_AI_ENABLED, val).apply();
    }

    public boolean isKeepAwakeEnabled() {
        return prefs.getBoolean(KEY_KEEP_AWAKE, true);
    }

    public void setKeepAwakeEnabled(boolean val) {
        prefs.edit().putBoolean(KEY_KEEP_AWAKE, val).apply();
    }

    public boolean isAutoOffOnDoneEnabled() {
        return prefs.getBoolean(KEY_AUTO_OFF_DONE, false);
    }

    public void setAutoOffOnDoneEnabled(boolean val) {
        prefs.edit().putBoolean(KEY_AUTO_OFF_DONE, val).apply();
    }

    public String getSheetFilter() {
        return prefs.getString(KEY_SHEET_FILTER, "").trim();
    }

    public void setSheetFilter(String filter) {
        prefs.edit().putString(KEY_SHEET_FILTER, filter == null ? "" : filter.trim()).apply();
    }

    public boolean matchesSheetFilter(String sheetId) {
        String raw = getSheetFilter();
        if (raw.isEmpty()) return true;
        if (sheetId == null || sheetId.isEmpty()) return false;
        String[] parts = raw.split("[,\\s]+");
        for (String p : parts) {
            String tok = p.replace("#", "").trim();
            if (tok.isEmpty()) continue;
            if (sheetId.equals(tok) || sheetId.endsWith(tok)) {
                return true;
            }
        }
        return false;
    }

    public boolean isVibrateAlertsEnabled() {
        return prefs.getBoolean(KEY_VIBRATE_ALERTS, true);
    }

    public void setVibrateAlertsEnabled(boolean val) {
        prefs.edit().putBoolean(KEY_VIBRATE_ALERTS, val).apply();
    }

    public boolean isAiVoiceReplyEnabled() {
        return prefs.getBoolean(KEY_AI_VOICE_REPLY, true);
    }

    public void setAiVoiceReplyEnabled(boolean val) {
        prefs.edit().putBoolean(KEY_AI_VOICE_REPLY, val).apply();
    }

    public String getUpdateUrl() {
        String saved = prefs.getString(KEY_UPDATE_URL, "").trim();
        if (saved.isEmpty() || saved.contains("raw.githubusercontent.com/SaradaBabai/ekart-helper/main/update.json")) {
            return DEFAULT_UPDATE_URL;
        }
        return saved;
    }

    public void setUpdateUrl(String url) {
        prefs.edit().putString(KEY_UPDATE_URL, url == null ? "" : url.trim()).apply();
    }

    public boolean isServiceSleeping() {
        return prefs.getBoolean(KEY_SERVICE_SLEEPING, false);
    }

    public void setServiceSleeping(boolean val) {
        prefs.edit().putBoolean(KEY_SERVICE_SLEEPING, val).apply();
    }

    public String getGeminiKey() {
        return prefs.getString(KEY_GEMINI_KEY, "").trim();
    }

    public void setGeminiKey(String key) {
        prefs.edit().putString(KEY_GEMINI_KEY, key == null ? "" : key.trim()).apply();
    }

    public synchronized void appendLog(String line) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String existing = prefs.getString(KEY_LOGS, "");
        String[] lines = existing.isEmpty() ? new String[0] : existing.split("\n");
        List<String> list = new ArrayList<>();
        list.add(ts + " " + line);
        for (int i = 0; i < Math.min(lines.length, 49); i++) {
            list.add(lines[i]);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(list.get(i));
        }
        prefs.edit().putString(KEY_LOGS, sb.toString()).apply();
    }

    public String getLogs() {
        return prefs.getString(KEY_LOGS, "");
    }

    // ==================== PERSISTENT AI MEMORY & CONVERSATION RECAP ====================

    public synchronized void addAiMemory(String note) {
        if (note == null || note.trim().isEmpty()) return;
        String clean = note.trim().replaceAll("\\s+", " ");
        String ts = new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date());
        String entry = "[" + ts + "] " + clean;
        String existing = prefs.getString(KEY_AI_MEMORY, "");
        String[] lines = existing.isEmpty() ? new String[0] : existing.split("\n");
        List<String> list = new ArrayList<>();
        list.add(entry);
        String cleanLow = clean.toLowerCase(Locale.US);
        for (String line : lines) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            String body = t.replaceFirst("^\\[[^\\]]+\\]\\s*", "").trim().toLowerCase(Locale.US);
            if (!body.equals(cleanLow)) {
                list.add(t);
            }
            if (list.size() >= 40) break;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(list.get(i));
        }
        prefs.edit().putString(KEY_AI_MEMORY, sb.toString()).apply();
    }

    public synchronized int removeAiMemory(String query) {
        String existing = prefs.getString(KEY_AI_MEMORY, "");
        if (existing.isEmpty()) return 0;
        if (query == null || query.trim().isEmpty() || "ALL".equalsIgnoreCase(query.trim())) {
            int count = existing.split("\n").length;
            prefs.edit().putString(KEY_AI_MEMORY, "").apply();
            return count;
        }
        String q = query.trim().toLowerCase(Locale.US);
        String[] lines = existing.split("\n");
        StringBuilder sb = new StringBuilder();
        int removed = 0;
        for (String line : lines) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            if (t.toLowerCase(Locale.US).contains(q)) {
                removed++;
            } else {
                if (sb.length() > 0) sb.append('\n');
                sb.append(t);
            }
        }
        prefs.edit().putString(KEY_AI_MEMORY, sb.toString()).apply();
        return removed;
    }

    public String getAiMemoriesText() {
        return prefs.getString(KEY_AI_MEMORY, "").trim();
    }

    public synchronized void appendAiConversationTurn(String speaker, String text) {
        if (text == null || text.trim().isEmpty()) return;
        String clean = text.trim().replaceAll("\\s+", " ");
        if (clean.length() > 220) clean = clean.substring(0, 220) + "…";
        String entry = speaker + ": " + clean;
        String existing = prefs.getString(KEY_AI_RECENT_TURNS, "");
        String[] lines = existing.isEmpty() ? new String[0] : existing.split("\n");
        List<String> list = new ArrayList<>();
        int start = Math.max(0, lines.length - 11);
        for (int i = start; i < lines.length; i++) {
            if (!lines[i].trim().isEmpty()) list.add(lines[i].trim());
        }
        list.add(entry);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(list.get(i));
        }
        prefs.edit().putString(KEY_AI_RECENT_TURNS, sb.toString()).apply();
    }

    public String getAiConversationRecap() {
        return prefs.getString(KEY_AI_RECENT_TURNS, "").trim();
    }

    public void clearAiConversationRecap() {
        prefs.edit().putString(KEY_AI_RECENT_TURNS, "").apply();
    }

    public boolean isJarvisWakeEnabled() {
        return prefs.getBoolean(KEY_JARVIS_WAKE, false);
    }

    public void setJarvisWakeEnabled(boolean val) {
        prefs.edit().putBoolean(KEY_JARVIS_WAKE, val).apply();
    }
}
