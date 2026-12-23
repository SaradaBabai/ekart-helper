package com.ekartauto.helper;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

/**
 * Shared Live AI tool executor supporting both consolidated 6-tool live actions
 * and legacy tool names across all apps and Ekart Logistics automation.
 */
public class VoiceToolExecutor {
    public interface UiHooks {
        void onPrefsUpdated(String badgeLabel);
        void onCheckUpdatesRequested();
    }

    private static volatile UiHooks uiHooks;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public static void setUiHooks(UiHooks hooks) {
        uiHooks = hooks;
    }

    public static String buildLiveContextSummary(Context ctx) {
        PrefsStore prefs = new PrefsStore(ctx);
        String screenNow = EkartAccessibilityService.isServiceConnected()
                ? EkartAccessibilityService.captureCurrentScreenForAi()
                : "Accessibility service NOT connected (user must enable Ekart Fast Helper Service in Accessibility Settings).";
        if (screenNow.length() > 1800) {
            screenNow = screenNow.substring(0, 1800) + "\n...(truncated; call read_screen for full view)";
        }
        String mem = prefs.getAiMemoriesText();
        String recap = prefs.getAiConversationRecap();
        return "ServiceConnected=" + EkartAccessibilityService.isServiceConnected()
                + ", ServiceAwake=" + EkartAccessibilityService.isServiceAwake()
                + ", Mode=" + (prefs.isRescheduleMode() ? "Reschedule (Mode 2)" : "Start Delivery (Mode 1)")
                + ", AreaFilter=\"" + prefs.getAreaFilter() + "\""
                + ", SheetFilter=\"" + prefs.getSheetFilter() + "\""
                + ", CompletedCount=" + prefs.getClickedCount()
                + ", AlreadyDoneCount=" + prefs.getAlreadyCount()
                + ", SkippedCount=" + prefs.getSkippedCount()
                + "\nSAVED_USER_MEMORIES:\n" + (mem.isEmpty() ? "None" : mem)
                + "\nRECENT_CONVERSATION_RECAP:\n" + (recap.isEmpty() ? "None" : recap)
                + "\nSkippedList:\n" + (prefs.getSkippedCustomersText().isEmpty() ? "None" : prefs.getSkippedCustomersText())
                + "\nLIVE_SCREEN_NOW:\n" + screenNow;
    }

    public static String executeTool(Context ctx, String name, JSONObject args) {
        Context appCtx = ctx.getApplicationContext();
        PrefsStore prefs = new PrefsStore(appCtx);
        String badge = name;
        String result;
        if (args == null) args = new JSONObject();

        prefs.appendLog("LiveTool -> " + name);

        switch (name) {
            // ---------- 1. READ SCREEN ----------
            case "read_screen":
            case "read_current_screen":
                return EkartAccessibilityService.captureCurrentScreenForAi();

            // ---------- 2. SCREEN ACTION (tap, tap_xy, type, scroll, nav) ----------
            case "screen_action": {
                String action = args.optString("action", "tap").trim().toLowerCase(java.util.Locale.US);
                String target = args.optString("target", "").trim();
                String fieldHint = args.optString("field_hint", "").trim();
                boolean submit = args.optBoolean("submit", false);
                switch (action) {
                    case "tap":
                        if (target.isEmpty()) return "Error: target text or #index is required for tap.";
                        result = EkartAccessibilityService.tapTargetOnScreenForAi(target);
                        badge = "Tap: " + target;
                        break;
                    case "tap_xy": {
                        int xPct = args.optInt("x_percent", 50);
                        int yPct = args.optInt("y_percent", 50);
                        result = EkartAccessibilityService.tapCoordinatesOnScreenForAi(xPct, yPct);
                        badge = "Tap (" + xPct + "%," + yPct + "%)";
                        break;
                    }
                    case "type":
                        if (target.isEmpty()) return "Error: target text to type is empty.";
                        result = EkartAccessibilityService.typeTextOnScreenForAi(target, fieldHint, submit);
                        badge = "Type: " + (target.length() > 16 ? target.substring(0, 16) + "…" : target);
                        break;
                    case "scroll_down":
                        result = EkartAccessibilityService.scrollScreenForAi("down");
                        badge = "Scroll down";
                        break;
                    case "scroll_up":
                        result = EkartAccessibilityService.scrollScreenForAi("up");
                        badge = "Scroll up";
                        break;
                    case "scroll_left":
                        result = EkartAccessibilityService.scrollScreenForAi("left");
                        badge = "Scroll left";
                        break;
                    case "scroll_right":
                        result = EkartAccessibilityService.scrollScreenForAi("right");
                        badge = "Scroll right";
                        break;
                    case "back":
                    case "home":
                    case "recents":
                    case "notifications":
                        result = EkartAccessibilityService.globalActionForAi(action);
                        badge = "Nav: " + action;
                        break;
                    default:
                        return "Unknown screen_action: " + action;
                }
                break;
            }

            // ---------- 3. PAYMENT SCANNER / HIGHLIGHTER ----------
            case "scan_payments_or_highlight": {
                String mode = args.optString("mode", "calculate_total").trim().toLowerCase(java.util.Locale.US);
                if ("clear_highlights".equals(mode)) {
                    result = EkartAccessibilityService.clearHighlightsForAi();
                    badge = "Cleared Highlights";
                    break;
                }
                String dateFilter = args.optString("date_filter", "").trim();
                String kwFilter = args.optString("keyword_filter", "").trim();
                int maxScrolls = args.optInt("max_scrolls", "find_and_highlight".equals(mode) ? 14 : 20);
                if ("find_and_highlight".equals(mode)) {
                    double exactAmt = args.optDouble("exact_amount", -1);
                    double minAmt = args.optDouble("min_amount", -1);
                    double maxAmt = args.optDouble("max_amount", -1);
                    boolean findAll = args.optBoolean("find_all", exactAmt <= 0);
                    result = EkartAccessibilityService.findAndHighlightAmountsForAi(
                            exactAmt, minAmt, maxAmt, dateFilter, kwFilter, findAll, maxScrolls);
                    badge = exactAmt > 0 ? ("Highlight ₹" + (long) exactAmt) : "Highlighted Matches";
                } else {
                    String dir = args.optString("scroll_direction", "down").trim();
                    result = EkartAccessibilityService.scanAndCalculateListForAi(dateFilter, kwFilter, maxScrolls, dir);
                    badge = dateFilter.isEmpty() ? "Calculated List" : ("Calculated " + dateFilter);
                }
                break;
            }

            // ---------- 4. LAUNCH APP / URL / DIALER ----------
            case "open_app_or_link": {
                String kind = args.optString("kind", "app").trim().toLowerCase(java.util.Locale.US);
                String target = args.optString("target", "").trim();
                if (target.isEmpty()) return "Error: target is empty.";
                if ("url".equals(kind)) {
                    return openUrlInternal(appCtx, target);
                } else if ("dial".equals(kind)) {
                    return dialNumberInternal(appCtx, target);
                } else {
                    result = EkartAccessibilityService.openAppByNameForAi(appCtx, target);
                    badge = "Open: " + target;
                }
                break;
            }

            // ---------- 5. EKART BATCH AUTOMATION ----------
            case "ekart_batch": {
                String cmd = args.optString("command", "status").trim().toLowerCase(java.util.Locale.US);
                String val = args.optString("value", "").trim();
                switch (cmd) {
                    case "status":
                        return buildLiveContextSummary(appCtx);
                    case "switch_mode_start":
                        prefs.setMode(PrefsStore.MODE_START_DELIVERY);
                        EkartAccessibilityService.requestRefreshUi();
                        badge = "Mode=Start Delivery";
                        result = "Switched to Start Delivery mode (Mode 1).";
                        break;
                    case "switch_mode_reschedule":
                        prefs.setMode(PrefsStore.MODE_RESCHEDULE);
                        EkartAccessibilityService.requestRefreshUi();
                        badge = "Mode=Reschedule";
                        result = "Switched to Reschedule mode (Mode 2).";
                        break;
                    case "set_area":
                        prefs.setAreaFilter(val);
                        EkartAccessibilityService.requestRefreshUi();
                        badge = val.isEmpty() ? "Area Cleared" : ("Area=" + val);
                        result = val.isEmpty() ? "Area filter cleared (all areas)." : ("Area filter set to: " + val);
                        break;
                    case "set_sheet":
                        prefs.setSheetFilter(val);
                        EkartAccessibilityService.requestRefreshUi();
                        badge = val.isEmpty() ? "All Sheets" : ("Sheet=" + val);
                        result = val.isEmpty() ? "Runsheet filter cleared." : ("Target runsheet set to: " + val);
                        break;
                    case "retry_skipped":
                        prefs.clearSkippedForRetry();
                        EkartAccessibilityService.requestRetrySkipped();
                        badge = "Retry Skipped Ready";
                        result = "Skipped list cleared for retry; completed orders remain skipped.";
                        break;
                    case "start_delivery_all":
                        prefs.setMode(PrefsStore.MODE_START_DELIVERY);
                        if (!EkartAccessibilityService.isServiceConnected()) {
                            return "Accessibility service is not connected. Ask user to enable Ekart Fast Helper Service first.";
                        }
                        EkartAccessibilityService.requestShowOverlayAndStart();
                        launchEkartApp(appCtx);
                        badge = "Starting Delivery All";
                        result = "Switched to Start Delivery mode, launched Ekart, and started automation.";
                        break;
                    case "reschedule_all":
                        prefs.setMode(PrefsStore.MODE_RESCHEDULE);
                        if (!EkartAccessibilityService.isServiceConnected()) {
                            return "Accessibility service is not connected. Ask user to enable Ekart Fast Helper Service first.";
                        }
                        EkartAccessibilityService.requestShowOverlayAndStart();
                        launchEkartApp(appCtx);
                        badge = "Starting Reschedule All";
                        result = "Switched to Reschedule mode, launched Ekart, and started automation.";
                        break;
                    case "pause":
                        EkartAccessibilityService.requestPauseAutomation();
                        badge = "Paused";
                        result = "Automation paused.";
                        break;
                    case "sleep":
                        EkartAccessibilityService.requestPowerOff();
                        badge = "Service Sleep";
                        result = "Accessibility service placed into sleep mode.";
                        break;
                    case "check_updates":
                        badge = "Checking Updates";
                        MAIN.post(() -> {
                            UiHooks h = uiHooks;
                            if (h != null) h.onCheckUpdatesRequested();
                        });
                        result = "Checking for latest app updates.";
                        break;
                    default:
                        return "Unknown ekart_batch command: " + cmd;
                }
                break;
            }

            // ---------- 6. PERSISTENT MEMORY ----------
            case "memory_tool": {
                String action = args.optString("action", "list").trim().toLowerCase(java.util.Locale.US);
                String note = args.optString("note", "").trim();
                if ("save".equals(action)) {
                    if (note.isEmpty()) return "Error: note is empty.";
                    prefs.addAiMemory(note);
                    badge = "Remembered: " + (note.length() > 20 ? note.substring(0, 20) + "…" : note);
                    result = "Saved permanently to AI memory: " + note;
                } else if ("forget".equals(action)) {
                    int removed = prefs.removeAiMemory(note);
                    badge = "Memory Updated";
                    result = removed > 0
                            ? ("Forgot " + removed + " saved memory item(s).")
                            : "No matching saved memory found.";
                } else {
                    String mem = prefs.getAiMemoriesText();
                    String recap = prefs.getAiConversationRecap();
                    return "SAVED_USER_MEMORIES:\n" + (mem.isEmpty() ? "None" : mem)
                            + "\nRECENT_CONVERSATION:\n" + (recap.isEmpty() ? "None" : recap);
                }
                break;
            }

            // ---------- LEGACY TOOL ALIASES (Backwards Compatible) ----------
            case "get_live_status":
                return buildLiveContextSummary(appCtx);
            case "tap_screen_target":
                result = EkartAccessibilityService.tapTargetOnScreenForAi(args.optString("target", "").trim());
                badge = "Tap: " + args.optString("target", "");
                break;
            case "tap_position":
                result = EkartAccessibilityService.tapCoordinatesOnScreenForAi(
                        args.optInt("x_percent", 50), args.optInt("y_percent", 50));
                badge = "Tap XY";
                break;
            case "type_text":
                result = EkartAccessibilityService.typeTextOnScreenForAi(
                        args.optString("text", ""), args.optString("field_hint", ""), args.optBoolean("submit", false));
                badge = "Typed text";
                break;
            case "scroll_screen":
                result = EkartAccessibilityService.scrollScreenForAi(args.optString("direction", "down"));
                badge = "Scrolled";
                break;
            case "scan_and_calculate":
                result = EkartAccessibilityService.scanAndCalculateListForAi(
                        args.optString("date_filter", ""), args.optString("keyword_filter", ""),
                        args.optInt("max_scrolls", 20), args.optString("scroll_direction", "down"));
                badge = "Calculated";
                break;
            case "find_and_highlight_amounts":
                result = EkartAccessibilityService.findAndHighlightAmountsForAi(
                        args.optDouble("exact_amount", -1), args.optDouble("min_amount", -1),
                        args.optDouble("max_amount", -1), args.optString("date_filter", ""),
                        args.optString("keyword_filter", ""), args.optBoolean("find_all", true),
                        args.optInt("max_scrolls", 14));
                badge = "Highlighted";
                break;
            case "clear_highlights":
                result = EkartAccessibilityService.clearHighlightsForAi();
                badge = "Cleared Highlights";
                break;
            case "navigate_system":
                result = EkartAccessibilityService.globalActionForAi(args.optString("action", "back"));
                badge = "Nav";
                break;
            case "press_back":
                result = EkartAccessibilityService.globalActionForAi("back");
                badge = "Back";
                break;
            case "open_app":
                result = EkartAccessibilityService.openAppByNameForAi(appCtx, args.optString("app_name", ""));
                badge = "Open App";
                break;
            case "open_ekart":
                if (EkartAccessibilityService.isServiceConnected()) EkartAccessibilityService.requestShowOverlay();
                result = EkartAccessibilityService.openAppByNameForAi(appCtx, "Ekart");
                badge = "Opened Ekart";
                break;
            case "open_url":
                return openUrlInternal(appCtx, args.optString("url", ""));
            case "dial_number":
                return dialNumberInternal(appCtx, args.optString("phone_number", ""));
            case "remember_note":
                prefs.addAiMemory(args.optString("note", ""));
                result = "Saved to memory.";
                badge = "Remembered";
                break;
            case "forget_note":
                result = "Removed " + prefs.removeAiMemory(args.optString("query", "")) + " item(s).";
                badge = "Forgot";
                break;
            case "get_memories":
                return "SAVED_USER_MEMORIES:\n" + prefs.getAiMemoriesText();
            case "start_automation":
                if (!EkartAccessibilityService.isServiceConnected()) return "Accessibility service is not connected.";
                EkartAccessibilityService.requestShowOverlayAndStart();
                launchEkartApp(appCtx);
                result = "Started Ekart automation.";
                badge = "Starting Ekart";
                break;
            case "pause_automation":
                EkartAccessibilityService.requestPauseAutomation();
                result = "Paused.";
                badge = "Paused";
                break;
            case "sleep_service":
                EkartAccessibilityService.requestPowerOff();
                result = "Sleeping.";
                badge = "Sleep";
                break;
            default:
                return "Unknown tool: " + name;
        }

        final String finalBadge = "✓ " + badge;
        MAIN.post(() -> {
            UiHooks h = uiHooks;
            if (h != null) h.onPrefsUpdated(finalBadge);
        });
        return result;
    }

    private static String openUrlInternal(Context appCtx, String rawUrl) {
        String url = rawUrl == null ? "" : rawUrl.trim();
        if (url.isEmpty()) return "Error: url is empty.";
        if (!url.startsWith("http://") && !url.startsWith("https://") && !url.startsWith("geo:")) {
            url = "https://" + url;
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
            sleepQuiet(750L);
            String res = "Opened " + url + "\n\nUPDATED SCREEN:\n" + EkartAccessibilityService.captureCurrentScreenForAi();
            notifyBadge("✓ Opened URL");
            return res;
        } catch (Exception e) {
            return "Could not open URL (" + rawUrl + "): " + e.getMessage();
        }
    }

    private static String dialNumberInternal(Context appCtx, String num) {
        String n = num == null ? "" : num.trim();
        if (n.isEmpty()) return "Error: phone_number is empty.";
        try {
            Intent i = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(n)));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
            sleepQuiet(650L);
            String res = "Opened dialer for " + n + "\n\nUPDATED SCREEN:\n" + EkartAccessibilityService.captureCurrentScreenForAi();
            notifyBadge("✓ Dial: " + n);
            return res;
        } catch (Exception e) {
            return "Could not open dialer: " + e.getMessage();
        }
    }

    private static void notifyBadge(String badge) {
        MAIN.post(() -> {
            UiHooks h = uiHooks;
            if (h != null) h.onPrefsUpdated(badge);
        });
    }

    static void sleepQuiet(long ms) {
        if (Looper.myLooper() == Looper.getMainLooper()) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void launchEkartApp(Context ctx) {
        try {
            Intent ekart = ctx.getPackageManager().getLaunchIntentForPackage(EkartAccessibilityService.EKART_PACKAGE);
            if (ekart != null) {
                ekart.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(ekart);
            }
        } catch (Exception ignored) {}
    }
}
