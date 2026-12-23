package com.ekartauto.helper;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Event-driven Accessibility engine for Ekart Logistics with two separate modes:
 * 1) Start Delivery Only (fast tap across Runsheets & Jobsheets)
 * 2) Request for Reschedule (separate mode, skips errors & already-completed items)
 */
public class EkartAccessibilityService extends AccessibilityService {
    private static final String TAG = "EkartHelper";
    public static final String EKART_PACKAGE = "com.ekart.logistics.app";

    private static EkartAccessibilityService instance;

    private PrefsStore prefs;
    private Handler handler;
    private WindowManager windowManager;

    private View overlayView;
    private LinearLayout expandedPanel;
    private LinearLayout miniBubble;
    private TextView miniLabel;
    private WindowManager.LayoutParams overlayParams;
    private GradientDrawable overlayBg;
    private TextView modeLabel;
    private TextView statusLabel;
    private TextView statsLabel;
    private Button hudMicBtn;
    private Button toggleRunBtn;
    private Button switchModeBtn;
    private HighlightOverlayView highlightView;
    private boolean highlightVisible = false;
    private final Runnable autoClearHighlights = this::clearHighlightOverlay;

    private volatile boolean isAutoRunning = false;
    private volatile boolean aiScanCancelled = false;
    private boolean overlayVisible = false;
    private boolean isMinimized = false;
    private long nextAllowedTickAt = 0L;

    // Runtime state tracking
    private String currentSheetId = "";
    private int sheetsProcessedThisRun = 0;
    private boolean enteredFromRunsheets = false;
    private boolean expandedRunsheetsOnce = false;
    private long exitingDetailAt = 0L;
    private long lastBackTapAt = 0L;

    private String currentCustomerKey = null;
    private String currentCustomerName = null;
    private int openRetriesForCard = 0;

    // Mode 1 (Start Delivery) detail state
    private boolean waitingStartResult = false;
    private long startClickTimeMs = 0L;
    private boolean retappedStartOnce = false;

    // Mode 2 (Reschedule) sub-step state
    private int reschedStep = 0; // 0=idle/findX, 1=waitMenu, 2=waitConfirm, 3=waitDate, 4=waitSetResult, 5=waitVerifyResult, 6=backFromConsent
    private long reschedStepStartedAt = 0L;
    private int reschedProcessedInCustomer = 0;
    private boolean reschedDateSelected = false;
    private int reschedDateAttempt = 0;
    private long reschedDateModalEnteredAt = 0L;
    private long reschedLastSetTapAt = 0L;
    private boolean reschedBottomConfirmTapped = false;
    private long exitingConsentAt = 0L;

    private String lastJobsheetSig = null;
    private int staleJobsheetScrolls = 0;
    private boolean jobsheetScrollingUp = false;

    private String lastRunsheetSig = null;
    private int staleRunsheetScrolls = 0;
    private boolean runsheetScrollingUp = false;
    private int emptyRunsheetTicks = 0;

    private long firstLeftEkartAt = 0L;
    private long lastNotifDismissAt = 0L;
    private long loadingStartedAt = 0L;
    private long unknownStartedAt = 0L;
    private long lastEventTriggerAt = 0L;
    private String lastAiQueriedSig = "";
    private boolean aiRequestInFlight = false;
    private final Map<String, Boolean> aiAreaMatchCache = new HashMap<>();
    private final Set<String> sessionSkippedKeys = new HashSet<>();
    private boolean aiAreaInFlight = false;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isAutoRunning) return;
            try {
                runStateStep();
            } catch (Exception e) {
                Log.e(TAG, "tickRunnable error (recovered)", e);
                prefs.appendLog("Recovered tick err: " + e.getClass().getSimpleName());
                cooldown(400L);
            }
            if (isAutoRunning) {
                long minDelay = prefs.isTurboMode() ? 110L : 185L;
                long cooldownWait = nextAllowedTickAt - System.currentTimeMillis();
                long delay = Math.max(minDelay, cooldownWait);
                handler.postDelayed(this, delay);
            }
        }
    };

    public static boolean isServiceConnected() {
        return instance != null;
    }

    public static boolean isServiceAwake() {
        return instance != null && !instance.prefs.isServiceSleeping();
    }

    public static void requestPowerOff() {
        if (instance != null) {
            instance.handler.post(() -> instance.sleepService());
        }
    }

    public static void requestWakeUp() {
        if (instance != null) {
            instance.handler.post(() -> instance.wakeService());
        }
    }

    public static void requestRetrySkipped() {
        if (instance != null) {
            instance.handler.post(() -> {
                instance.sessionSkippedKeys.clear();
                instance.staleJobsheetScrolls = 0;
                instance.jobsheetScrollingUp = false;
                instance.staleRunsheetScrolls = 0;
                instance.runsheetScrollingUp = false;
                instance.updateOverlayLabels("Retry Skipped Ready");
            });
        }
    }

    public static void requestShowOverlay() {
        if (instance != null) {
            instance.handler.post(() -> {
                instance.prefs.setServiceSleeping(false);
                instance.showOverlay();
            });
        }
    }

    public static void requestShowOverlayAndStart() {
        if (instance != null) {
            instance.handler.post(() -> {
                instance.prefs.setServiceSleeping(false);
                instance.showOverlay();
                instance.handler.postDelayed(() -> {
                    if (instance != null && !instance.isAutoRunning) {
                        instance.startAutomation();
                    }
                }, 650L);
            });
        }
    }

    public static void requestPauseAutomation() {
        if (instance != null) {
            instance.handler.post(() -> {
                if (instance.isAutoRunning) {
                    instance.stopAutomation("Paused via AI Voice");
                }
            });
        }
    }

    public static void requestRefreshUi() {
        if (instance != null) {
            instance.handler.post(() -> instance.updateOverlayLabels(null));
        }
    }

    // ==================== AI SCREEN AGENT BRIDGE (UNIVERSAL) ====================

    private static String runOnServiceSync(Callable<String> task) {
        final EkartAccessibilityService svc = instance;
        if (svc == null) {
            return "Accessibility service is not connected. Enable Ekart Fast Helper Service in Accessibility settings first.";
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                return task.call();
            } catch (Exception e) {
                return "Error: " + e.getMessage();
            }
        }
        final String[] holder = new String[1];
        final CountDownLatch latch = new CountDownLatch(1);
        svc.handler.post(() -> {
            try {
                holder[0] = task.call();
            } catch (Exception e) {
                holder[0] = "Error: " + e.getMessage();
            } finally {
                latch.countDown();
            }
        });
        try {
            if (!latch.await(950L, TimeUnit.MILLISECONDS)) {
                return "Timed out reading screen. Try again.";
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Interrupted reading screen.";
        }
        return holder[0] != null ? holder[0] : "No response from screen.";
    }

    private AccessibilityNodeInfo getActiveAnyRootForAi(StringBuilder pkgOut, StringBuilder labelOut) {
        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
        } catch (Exception ignored) {}
        if (root == null) {
            try {
                List<AccessibilityWindowInfo> windows = getWindows();
                if (windows != null) {
                    AccessibilityNodeInfo fallback = null;
                    for (AccessibilityWindowInfo win : windows) {
                        if (win == null || win.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) {
                            continue;
                        }
                        AccessibilityNodeInfo wRoot = win.getRoot();
                        if (wRoot != null) {
                            if (win.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                                root = wRoot;
                                break;
                            }
                            if (fallback == null) fallback = wRoot;
                        }
                    }
                    if (root == null) root = fallback;
                }
            } catch (Exception ignored) {}
        }
        if (root != null) {
            String pkg = UiNodeHelper.str(root.getPackageName());
            if (pkgOut != null) pkgOut.append(pkg);
            if (labelOut != null) labelOut.append(resolveAppLabel(pkg));
        }
        return root;
    }

    private String resolveAppLabel(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "";
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence lbl = pm.getApplicationLabel(ai);
            if (lbl != null) return lbl.toString();
        } catch (Exception ignored) {}
        return pkg;
    }

    private static boolean isSecurityGatePackage(String pkg) {
        if (pkg == null) return false;
        String p = pkg.toLowerCase(Locale.US);
        return p.contains("permissioncontroller")
                || p.contains("packageinstaller")
                || p.equals("com.android.vending");
    }

    public static String captureCurrentScreenForAi() {
        return runOnServiceSync(() -> {
            EkartAccessibilityService svc = instance;
            if (svc == null) return "Accessibility service is not connected.";
            StringBuilder pkg = new StringBuilder();
            StringBuilder lbl = new StringBuilder();
            AccessibilityNodeInfo root = svc.getActiveAnyRootForAi(pkg, lbl);
            if (root == null) {
                return "Could not read active window right now (possibly lockscreen or transitioning).";
            }
            List<AccessibilityNodeInfo> nodes = new ArrayList<>();
            UiNodeHelper.collectAllNodes(root, nodes);
            int screenH = svc.getResources().getDisplayMetrics().heightPixels;
            String pkgStr = pkg.toString();
            String lblStr = lbl.toString();
            if (svc.getPackageName().equals(pkgStr)) {
                return "Currently inside Ekart Fast Helper app (" + pkgStr + "). Use open_app_or_link to open Ekart, PhonePe, WhatsApp, Maps, or another app first.\n"
                        + UiNodeHelper.describeScreenForAgent(lblStr, pkgStr, nodes, screenH);
            }
            String desc = UiNodeHelper.describeScreenForAgent(lblStr, pkgStr, nodes, screenH);
            if (desc.contains("(No readable UI nodes found")) {
                return "Screen " + lblStr + " (" + pkgStr + ") exposes 0 readable Accessibility text nodes (the app or screen may block screen reading / FLAG_SECURE or use custom graphics). Tell the user honestly.";
            }
            return desc;
        });
    }

    public static String captureEkartScreenForAi() {
        return captureCurrentScreenForAi();
    }

    public static String tapTargetOnScreenForAi(final String target) {
        String actionRes = runOnServiceSync(() -> {
            EkartAccessibilityService svc = instance;
            if (svc == null) return "ERR:Accessibility service is not connected.";
            StringBuilder pkg = new StringBuilder();
            StringBuilder lbl = new StringBuilder();
            AccessibilityNodeInfo root = svc.getActiveAnyRootForAi(pkg, lbl);
            if (root == null) return "ERR:Could not read active screen.";
            String pkgName = pkg.toString();
            List<AccessibilityNodeInfo> nodes = new ArrayList<>();
            UiNodeHelper.collectAllNodes(root, nodes);
            if (isSecurityGatePackage(pkgName)) {
                return "ERR:A system permission, Play Protect, or installer dialog is on screen (" + pkgName + "). Ask the user to tap it manually.";
            }
            int screenH = svc.getResources().getDisplayMetrics().heightPixels;
            AccessibilityNodeInfo hit = UiNodeHelper.findNodeByQuery(nodes, target, screenH);
            if (hit == null) {
                return "ERR:Could not find a safe clickable item matching \"" + target + "\" on " + lbl + ". Try #index from read_current_screen, tap_position, or scroll_screen.";
            }
            UiNodeHelper.clickNodeOrGesture(svc, hit);
            String hitText = UiNodeHelper.str(hit.getText());
            if (hitText.isEmpty()) hitText = UiNodeHelper.str(hit.getContentDescription());
            if (hitText.isEmpty()) hitText = target;
            return "Tapped \"" + hitText + "\" in " + lbl;
        });
        if (actionRes.startsWith("ERR:")) {
            return actionRes.substring(4);
        }
        VoiceToolExecutor.sleepQuiet(480L);
        return actionRes + ".\n\nUPDATED SCREEN:\n" + captureCurrentScreenForAi();
    }

    public static String tapTargetInEkartForAi(final String target) {
        return tapTargetOnScreenForAi(target);
    }

    public static String tapCoordinatesOnScreenForAi(final int xPct, final int yPct) {
        String actionRes = runOnServiceSync(() -> {
            EkartAccessibilityService svc = instance;
            if (svc == null) return "ERR:Accessibility service is not connected.";
            StringBuilder pkg = new StringBuilder();
            AccessibilityNodeInfo root = svc.getActiveAnyRootForAi(pkg, null);
            if (root != null && isSecurityGatePackage(pkg.toString())) {
                return "ERR:Cannot auto-tap system permission or Play Protect dialogs. Ask user to tap manually.";
            }
            int cx = Math.max(2, Math.min(98, xPct));
            int cy = Math.max(2, Math.min(98, yPct));
            DisplayMetrics dm = svc.getResources().getDisplayMetrics();
            UiNodeHelper.tapPoint(svc, dm.widthPixels * (cx / 100f), dm.heightPixels * (cy / 100f));
            return "Tapped screen at (" + cx + "%, " + cy + "%)";
        });
        if (actionRes.startsWith("ERR:")) {
            return actionRes.substring(4);
        }
        VoiceToolExecutor.sleepQuiet(480L);
        return actionRes + ".\n\nUPDATED SCREEN:\n" + captureCurrentScreenForAi();
    }

    public static String typeTextOnScreenForAi(final String text, final String fieldHint, final boolean submit) {
        String actionRes = runOnServiceSync(() -> {
            EkartAccessibilityService svc = instance;
            if (svc == null) return "ERR:Accessibility service is not connected.";
            StringBuilder pkg = new StringBuilder();
            StringBuilder lbl = new StringBuilder();
            AccessibilityNodeInfo root = svc.getActiveAnyRootForAi(pkg, lbl);
            if (root == null) return "ERR:Could not read active screen.";
            if (isSecurityGatePackage(pkg.toString())) {
                return "ERR:Cannot type into system security/installer dialog.";
            }
            List<AccessibilityNodeInfo> nodes = new ArrayList<>();
            UiNodeHelper.collectAllNodes(root, nodes);
            AccessibilityNodeInfo input = UiNodeHelper.findInputNodeForAi(nodes, fieldHint);
            if (input == null) {
                return "ERR:No editable text box found on " + lbl + ". Tap Search/input box first.";
            }
            boolean ok = UiNodeHelper.setTextOnNode(svc, input, text);
            if (!ok) {
                return "ERR:Input box found in " + lbl + " but setting text failed.";
            }
            if (submit && android.os.Build.VERSION.SDK_INT >= 30) {
                input.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
            }
            return "Typed \"" + text + "\" into " + lbl;
        });
        if (actionRes.startsWith("ERR:")) {
            return actionRes.substring(4);
        }
        VoiceToolExecutor.sleepQuiet(420L);
        return actionRes + ".\n\nUPDATED SCREEN:\n" + captureCurrentScreenForAi();
    }

    public static void cancelAiScan() {
        EkartAccessibilityService svc = instance;
        if (svc != null) {
            svc.aiScanCancelled = true;
        }
    }

    public static String scrollScreenForAi(final String direction) {
        final String d = direction != null ? direction.trim().toLowerCase(Locale.US) : "down";
        String actionRes = runOnServiceSync(() -> {
            EkartAccessibilityService svc = instance;
            if (svc == null) return "ERR:Accessibility service is not connected.";
            DisplayMetrics dm = svc.getResources().getDisplayMetrics();
            float w = dm.widthPixels;
            float h = dm.heightPixels;
            StringBuilder pkg = new StringBuilder();
            AccessibilityNodeInfo root = svc.getActiveAnyRootForAi(pkg, null);
            List<AccessibilityNodeInfo> nodes = new ArrayList<>();
            if (root != null) UiNodeHelper.collectAllNodes(root, nodes);
            AccessibilityNodeInfo scroll = UiNodeHelper.findBestScrollableNode(nodes, (int) h);
            Rect sb = new Rect((int) (w * 0.1f), (int) (h * 0.22f), (int) (w * 0.9f), (int) (h * 0.80f));
            if (scroll != null) {
                Rect r = new Rect();
                scroll.getBoundsInScreen(r);
                if (r.height() > 140) {
                    sb.top = Math.max((int) (h * 0.10f), r.top + (int) (r.height() * 0.12f));
                    sb.bottom = Math.min((int) (h * 0.90f), r.bottom - (int) (r.height() * 0.12f));
                    sb.left = r.left;
                    sb.right = r.right;
                }
            }
            float cx = sb.centerX() > 0 ? sb.centerX() : (w * 0.5f);
            if ("up".equals(d)) {
                UiNodeHelper.swipeVertical(svc, cx, sb.top, sb.bottom, 340L);
            } else if ("left".equals(d)) {
                UiNodeHelper.swipeLine(svc, w * 0.20f, h * 0.5f, w * 0.82f, h * 0.5f, 300L);
            } else if ("right".equals(d)) {
                UiNodeHelper.swipeLine(svc, w * 0.82f, h * 0.5f, w * 0.20f, h * 0.5f, 300L);
            } else {
                UiNodeHelper.swipeVertical(svc, cx, sb.bottom, sb.top, 340L);
            }
            return "Scrolled " + d;
        });
        if (actionRes.startsWith("ERR:")) {
            return actionRes.substring(4);
        }
        VoiceToolExecutor.sleepQuiet(450L);
        return actionRes + ".\n\nUPDATED SCREEN:\n" + captureCurrentScreenForAi();
    }

    public static String scanAndCalculateListForAi(
            final String dateFilter, final String keywordFilter, final int requestedMaxScrolls, final String scrollDir) {
        final EkartAccessibilityService svc = instance;
        if (svc == null) return "Accessibility service is not connected.";
        svc.aiScanCancelled = false;

        final int maxScrolls = Math.max(1, Math.min(35, requestedMaxScrolls > 0 ? requestedMaxScrolls : 20));
        final boolean scrollUp = "up".equalsIgnoreCase(scrollDir != null ? scrollDir.trim() : "");
        final String targetDateKey = UiNodeHelper.normalizeTargetDateKey(dateFilter);
        final String kw = keywordFilter == null ? "" : keywordFilter.trim().toLowerCase(Locale.US);

        final List<String> allRows = new ArrayList<>();
        final String[] appNameHolder = {""};
        final String[] stickyFirstRow = {null};
        int staleScrolls = 0;
        boolean sawTargetDate = false;
        boolean passedTargetDate = false;
        String currentSectionDate = "";

        for (int step = 0; step <= maxScrolls; step++) {
            if (svc.aiScanCancelled) {
                return "Scan stopped because user interrupted.";
            }

            final String[] sigOut = {""};
            final boolean[] scrolledAction = {false};
            final List<String> pageRows = new ArrayList<>();

            String stepErr = runOnServiceSync(() -> {
                EkartAccessibilityService s = instance;
                if (s == null) return "Accessibility service disconnected.";
                StringBuilder pkg = new StringBuilder();
                StringBuilder lbl = new StringBuilder();
                AccessibilityNodeInfo root = s.getActiveAnyRootForAi(pkg, lbl);
                if (root == null) return "Could not read active screen.";
                appNameHolder[0] = lbl.toString();

                DisplayMetrics dm = s.getResources().getDisplayMetrics();
                List<AccessibilityNodeInfo> all = new ArrayList<>();
                UiNodeHelper.collectAllNodes(root, all);
                List<String> rows = UiNodeHelper.extractListRowsForScan(root, all, dm.widthPixels, dm.heightPixels);
                pageRows.addAll(rows);

                StringBuilder sig = new StringBuilder();
                for (String r : rows) sig.append(r).append("||");
                sigOut[0] = sig.toString();
                return "";
            });

            if (stepErr != null && !stepErr.isEmpty() && !"No response from screen.".equals(stepErr)) {
                if (allRows.isEmpty()) return stepErr;
                break;
            }

            if (step == 0 && !pageRows.isEmpty()) {
                stickyFirstRow[0] = pageRows.get(0);
            }
            if (step > 0 && stickyFirstRow[0] != null && pageRows.size() > 1
                    && pageRows.get(0).equals(stickyFirstRow[0]) && !allRows.isEmpty() && allRows.get(0).equals(stickyFirstRow[0])) {
                // Skip pinned sub-header that never scrolls
                pageRows.remove(0);
            }

            int addedCount = appendRowsWithOverlap(allRows, pageRows);
            if (step > 0) {
                if (addedCount == 0) {
                    staleScrolls++;
                } else {
                    staleScrolls = 0;
                }
                if (staleScrolls >= 2) {
                    break;
                }
            }

            // Early stop if targetDateFilter was found and the newest page rows moved strictly onto a different date
            if (!targetDateKey.isEmpty() && !pageRows.isEmpty()) {
                String pageDate = currentSectionDate;
                boolean pageHasTarget = false;
                boolean pageHasOtherDate = false;
                for (String row : pageRows) {
                    String rowDate = UiNodeHelper.detectDateKeyInText(row);
                    if (!rowDate.isEmpty()) {
                        pageDate = rowDate;
                        currentSectionDate = rowDate;
                    }
                    String effective = !rowDate.isEmpty() ? rowDate : pageDate;
                    if (effective.equals(targetDateKey)) {
                        pageHasTarget = true;
                        sawTargetDate = true;
                    } else if (!effective.isEmpty() && sawTargetDate) {
                        pageHasOtherDate = true;
                    }
                }
                if (sawTargetDate && !pageHasTarget && pageHasOtherDate) {
                    passedTargetDate = true;
                    break;
                }
            }

            if (step == maxScrolls) break;

            final int attemptIdx = step;
            final int staleNow = staleScrolls;
            runOnServiceSync(() -> performScrollStep(instance, scrollUp, attemptIdx > 0 && staleNow == 1) ? "ok" : "");
            VoiceToolExecutor.sleepQuiet(540L);
        }

        // Now evaluate & sum all collected rows accurately
        String activeSectionDate = "";
        double successTotal = 0.0;
        int successCount = 0;
        double failedTotal = 0.0;
        int failedCount = 0;
        double pendingTotal = 0.0;
        int pendingCount = 0;
        List<String> matchedLines = new ArrayList<>();
        List<String> datesSeen = new ArrayList<>();

        for (String row : allRows) {
            String rowDate = UiNodeHelper.detectDateKeyInText(row);
            if (!rowDate.isEmpty()) {
                activeSectionDate = rowDate;
                if (!datesSeen.contains(rowDate)) datesSeen.add(rowDate);
            }
            String effectiveDate = !rowDate.isEmpty() ? rowDate : activeSectionDate;
            if (!targetDateKey.isEmpty() && !effectiveDate.equals(targetDateKey)) {
                continue;
            }
            String rowLow = row.toLowerCase(Locale.US);
            if (!kw.isEmpty() && !rowLow.contains(kw)) {
                continue;
            }
            Double amt = UiNodeHelper.extractAmountRupees(row);
            if (amt == null) continue;

            // Ignore obvious summary/header lines like "Total ₹..." unless user explicitly wants them
            if (rowLow.startsWith("total") && (rowLow.contains("transactions") || rowLow.contains("payments") || rowLow.contains("amount"))) {
                continue;
            }

            boolean isFailed = rowLow.contains("failed") || rowLow.contains("declined")
                    || rowLow.contains("cancelled") || rowLow.contains("canceled")
                    || rowLow.contains("reversed") || rowLow.contains("unsuccessful");
            boolean isPending = !isFailed && (rowLow.contains("pending") || rowLow.contains("processing"));

            if (isFailed) {
                failedTotal += amt;
                failedCount++;
            } else if (isPending) {
                pendingTotal += amt;
                pendingCount++;
            } else {
                successTotal += amt;
                successCount++;
            }
            String tag = isFailed ? "[FAILED]" : (isPending ? "[PENDING]" : "[OK]");
            String dateTag = effectiveDate.isEmpty() ? "" : ("(" + effectiveDate + ") ");
            matchedLines.add(tag + " " + dateTag + row + " => Rs." + String.format(Locale.US, "%.2f", amt));
        }

        StringBuilder out = new StringBuilder();
        out.append("SCAN_COMPLETE App=").append(appNameHolder[0])
                .append(" TotalRowsScanned=").append(allRows.size());
        if (!targetDateKey.isEmpty()) {
            out.append(" TargetDate=").append(targetDateKey);
            if (passedTargetDate) out.append(" (Finished entire date section)");
        }
        if (!kw.isEmpty()) out.append(" Keyword=\"").append(kw).append("\"");
        out.append('\n');
        out.append(String.format(Locale.US, "SUCCESS_COUNT=%d, SUCCESS_TOTAL_RUPEES=%.2f\n", successCount, successTotal));
        if (pendingCount > 0) {
            out.append(String.format(Locale.US, "PENDING_COUNT=%d, PENDING_TOTAL_RUPEES=%.2f\n", pendingCount, pendingTotal));
        }
        if (failedCount > 0) {
            out.append(String.format(Locale.US, "FAILED_COUNT=%d, FAILED_TOTAL_RUPEES=%.2f\n", failedCount, failedTotal));
        }
        if (!datesSeen.isEmpty()) {
            out.append("DATES_SEEN=").append(datesSeen).append('\n');
        }
        if (matchedLines.isEmpty()) {
            out.append("NO_MATCHING_AMOUNTS_FOUND. First few scanned rows:\n");
            for (int i = 0; i < Math.min(allRows.size(), 15); i++) {
                out.append("- ").append(allRows.get(i)).append('\n');
            }
        } else {
            out.append("MATCHED_ITEMS:\n");
            for (int i = 0; i < Math.min(matchedLines.size(), 60); i++) {
                out.append(i + 1).append(". ").append(matchedLines.get(i)).append('\n');
            }
            if (matchedLines.size() > 60) {
                out.append("...and ").append(matchedLines.size() - 60).append(" more items included in total above.\n");
            }
        }
        return out.toString();
    }

    private static int appendRowsWithOverlap(List<String> target, List<String> pageRows) {
        if (pageRows == null || pageRows.isEmpty()) return 0;
        int n = target.size();
        int m = pageRows.size();
        int maxOverlap = Math.min(n, m);
        int overlap = 0;
        for (int k = maxOverlap; k >= 1; k--) {
            boolean match = true;
            for (int i = 0; i < k; i++) {
                if (!target.get(n - k + i).equals(pageRows.get(i))) {
                    match = false;
                    break;
                }
            }
            if (match) {
                overlap = k;
                break;
            }
        }
        int added = 0;
        for (int i = overlap; i < m; i++) {
            target.add(pageRows.get(i));
            added++;
        }
        return added;
    }

    private static boolean performScrollStep(EkartAccessibilityService s, boolean scrollUp, boolean allowNativeFallback) {
        if (s == null) return false;
        DisplayMetrics dm = s.getResources().getDisplayMetrics();
        StringBuilder pkg = new StringBuilder();
        AccessibilityNodeInfo root = s.getActiveAnyRootForAi(pkg, null);
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        if (root != null) UiNodeHelper.collectAllNodes(root, all);
        AccessibilityNodeInfo scroll = UiNodeHelper.findBestScrollableNode(all, dm.heightPixels);
        Rect sb = new Rect((int) (dm.widthPixels * 0.1f), (int) (dm.heightPixels * 0.25f),
                (int) (dm.widthPixels * 0.9f), (int) (dm.heightPixels * 0.78f));
        if (scroll != null) {
            Rect r = new Rect();
            scroll.getBoundsInScreen(r);
            if (r.height() > 140) {
                sb.top = Math.max((int) (dm.heightPixels * 0.12f), r.top + (int) (r.height() * 0.14f));
                sb.bottom = Math.min((int) (dm.heightPixels * 0.88f), r.bottom - (int) (r.height() * 0.14f));
                sb.left = r.left;
                sb.right = r.right;
            }
        }
        if (allowNativeFallback && scroll != null) {
            boolean ok = scroll.performAction(scrollUp
                    ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            if (ok) return true;
        }
        float cx = sb.centerX() > 0 ? sb.centerX() : (dm.widthPixels * 0.5f);
        if (scrollUp) {
            UiNodeHelper.swipeVertical(s, cx, sb.top, sb.bottom, 340L);
        } else {
            UiNodeHelper.swipeVertical(s, cx, sb.bottom, sb.top, 340L);
        }
        return true;
    }

    public static String clearHighlightsForAi() {
        EkartAccessibilityService svc = instance;
        if (svc == null) return "Accessibility service is not connected.";
        svc.handler.post(svc::clearHighlightOverlay);
        return "Cleared visual highlights from screen.";
    }

    public static String findAndHighlightAmountsForAi(
            final double exactAmt, final double minAmt, final double maxAmt,
            final String dateFilter, final String keywordFilter,
            final boolean findAll, final int requestedMaxScrolls) {
        final EkartAccessibilityService svc = instance;
        if (svc == null) return "Accessibility service is not connected.";
        svc.aiScanCancelled = false;
        svc.handler.post(svc::clearHighlightOverlay);

        final int maxScrolls = Math.max(0, Math.min(30, requestedMaxScrolls >= 0 ? requestedMaxScrolls : 15));
        final String targetDateKey = UiNodeHelper.normalizeTargetDateKey(dateFilter);
        final String kw = keywordFilter == null ? "" : keywordFilter.trim().toLowerCase(Locale.US);

        final List<String> allRowTexts = new ArrayList<>();
        final List<String> matchedSummaries = new ArrayList<>();
        final String[] appNameHolder = {""};
        final String[] stickyFirstRow = {null};
        final List<UiNodeHelper.RowScanItem> visibleMatches = new ArrayList<>();
        double matchedTotal = 0.0;
        int matchedCount = 0;
        int staleScrolls = 0;
        int stepsScrolled = 0;
        String currentSectionDate = "";
        boolean sawTargetDate = false;

        for (int step = 0; step <= maxScrolls; step++) {
            if (svc.aiScanCancelled) return "Stopped by user.";

            final List<UiNodeHelper.RowScanItem> pageItems = new ArrayList<>();
            String err = runOnServiceSync(() -> {
                EkartAccessibilityService s = instance;
                if (s == null) return "Accessibility service disconnected.";
                StringBuilder pkg = new StringBuilder();
                StringBuilder lbl = new StringBuilder();
                AccessibilityNodeInfo root = s.getActiveAnyRootForAi(pkg, lbl);
                if (root == null) return "Could not read active screen.";
                appNameHolder[0] = lbl.toString();
                DisplayMetrics dm = s.getResources().getDisplayMetrics();
                List<AccessibilityNodeInfo> all = new ArrayList<>();
                UiNodeHelper.collectAllNodes(root, all);
                pageItems.addAll(UiNodeHelper.extractVisualRowItems(root, all, dm.widthPixels, dm.heightPixels));
                return "";
            });
            if (err != null && !err.isEmpty() && !"No response from screen.".equals(err)) {
                if (allRowTexts.isEmpty()) return err;
                break;
            }

            List<String> pageRowStrings = new ArrayList<>();
            for (UiNodeHelper.RowScanItem it : pageItems) pageRowStrings.add(it.text);
            if (step == 0 && !pageRowStrings.isEmpty()) stickyFirstRow[0] = pageRowStrings.get(0);
            if (step > 0 && stickyFirstRow[0] != null && pageRowStrings.size() > 1
                    && pageRowStrings.get(0).equals(stickyFirstRow[0])
                    && !allRowTexts.isEmpty() && allRowTexts.get(0).equals(stickyFirstRow[0])) {
                pageRowStrings.remove(0);
                pageItems.remove(0);
            }

            // Determine matches visible on THIS page right now
            List<UiNodeHelper.RowScanItem> pageVisibleMatches = new ArrayList<>();
            String pageSection = currentSectionDate;
            boolean pageHasTargetDate = false;
            boolean pageHasOtherDate = false;
            for (UiNodeHelper.RowScanItem it : pageItems) {
                String rd = UiNodeHelper.detectDateKeyInText(it.text);
                if (!rd.isEmpty()) pageSection = rd;
                String effDate = !rd.isEmpty() ? rd : pageSection;
                if (!targetDateKey.isEmpty()) {
                    if (effDate.equals(targetDateKey)) {
                        pageHasTargetDate = true;
                        sawTargetDate = true;
                    } else if (!effDate.isEmpty() && sawTargetDate) {
                        pageHasOtherDate = true;
                    }
                    if (!effDate.equals(targetDateKey)) continue;
                }
                String low = it.text.toLowerCase(Locale.US);
                if (!kw.isEmpty() && !low.contains(kw)) continue;
                if (it.amount == null) continue;
                if (low.startsWith("total") && (low.contains("transactions") || low.contains("payments") || low.contains("amount"))) continue;
                if (UiNodeHelper.matchesAmountCondition(it.amount, exactAmt, minAmt, maxAmt)) {
                    pageVisibleMatches.add(it);
                }
            }

            int prevCount = allRowTexts.size();
            int added = appendRowsWithOverlap(allRowTexts, pageRowStrings);
            // Collect newly added unique matching items into overall list + sum
            int newStartIdx = pageItems.size() - added;
            for (int i = Math.max(0, newStartIdx); i < pageItems.size(); i++) {
                UiNodeHelper.RowScanItem it = pageItems.get(i);
                String rd = UiNodeHelper.detectDateKeyInText(it.text);
                if (!rd.isEmpty()) currentSectionDate = rd;
                String eff = !rd.isEmpty() ? rd : currentSectionDate;
                if (!targetDateKey.isEmpty() && !eff.equals(targetDateKey)) continue;
                String low = it.text.toLowerCase(Locale.US);
                if (!kw.isEmpty() && !low.contains(kw)) continue;
                if (it.amount == null) continue;
                if (low.startsWith("total") && (low.contains("transactions") || low.contains("payments") || low.contains("amount"))) continue;
                if (UiNodeHelper.matchesAmountCondition(it.amount, exactAmt, minAmt, maxAmt)) {
                    matchedTotal += it.amount;
                    matchedCount++;
                    String idPart = it.txnId.isEmpty() ? "ID: Not shown in list (tap card to open detail)" : ("TxnID=" + it.txnId);
                    String dateTag = eff.isEmpty() ? "" : ("(" + eff + ") ");
                    matchedSummaries.add(matchedCount + ". " + dateTag + "Rs."
                            + String.format(Locale.US, "%.2f", it.amount)
                            + " | " + idPart + " | Row: " + it.text);
                }
            }

            // If searching for a particular amount (!findAll) and found visible on THIS screen, stop & highlight!
            if (!findAll && !pageVisibleMatches.isEmpty()) {
                visibleMatches.clear();
                visibleMatches.addAll(pageVisibleMatches);
                break;
            }
            if (findAll && !pageVisibleMatches.isEmpty()) {
                visibleMatches.clear();
                visibleMatches.addAll(pageVisibleMatches);
            }

            if (step > 0) {
                staleScrolls = (added == 0) ? (staleScrolls + 1) : 0;
                if (staleScrolls >= 2) break;
            }
            if (!targetDateKey.isEmpty() && sawTargetDate && !pageHasTargetDate && pageHasOtherDate) {
                break;
            }
            if (step == maxScrolls) break;

            final int stepIdx = step;
            final int staleNow = staleScrolls;
            runOnServiceSync(() -> performScrollStep(instance, false, stepIdx > 0 && staleNow == 1) ? "ok" : "");
            stepsScrolled++;
            VoiceToolExecutor.sleepQuiet(540L);
        }

        // If findAll scrolled past all matches so final screen has 0 visible highlights, scroll back up until matches are on screen!
        if (findAll && matchedCount > 0 && visibleMatches.isEmpty() && stepsScrolled > 0) {
            for (int up = 0; up < Math.min(stepsScrolled, 12); up++) {
                final boolean useFallbackUp = (up % 3 == 2);
                runOnServiceSync(() -> performScrollStep(instance, true, useFallbackUp) ? "ok" : "");
                VoiceToolExecutor.sleepQuiet(520L);
                final List<UiNodeHelper.RowScanItem> backMatches = new ArrayList<>();
                runOnServiceSync(() -> {
                    EkartAccessibilityService s = instance;
                    if (s == null) return "";
                    AccessibilityNodeInfo root = s.getActiveAnyRootForAi(null, null);
                    if (root == null) return "";
                    DisplayMetrics dm = s.getResources().getDisplayMetrics();
                    List<AccessibilityNodeInfo> all = new ArrayList<>();
                    UiNodeHelper.collectAllNodes(root, all);
                    String sec = "";
                    for (UiNodeHelper.RowScanItem it : UiNodeHelper.extractVisualRowItems(root, all, dm.widthPixels, dm.heightPixels)) {
                        String rd = UiNodeHelper.detectDateKeyInText(it.text);
                        if (!rd.isEmpty()) sec = rd;
                        String eff = !rd.isEmpty() ? rd : sec;
                        if (!targetDateKey.isEmpty() && !eff.equals(targetDateKey)) continue;
                        String low = it.text.toLowerCase(Locale.US);
                        if (!kw.isEmpty() && !low.contains(kw)) continue;
                        if (it.amount != null && UiNodeHelper.matchesAmountCondition(it.amount, exactAmt, minAmt, maxAmt)) {
                            backMatches.add(it);
                        }
                    }
                    return "";
                });
                if (!backMatches.isEmpty()) {
                    visibleMatches.addAll(backMatches);
                    break;
                }
            }
        }

        if (!visibleMatches.isEmpty()) {
            final List<UiNodeHelper.RowScanItem> toDraw = new ArrayList<>(visibleMatches);
            svc.handler.post(() -> svc.showHighlightOverlay(toDraw));
        }

        StringBuilder out = new StringBuilder();
        out.append("HIGHLIGHT_SEARCH App=").append(appNameHolder[0])
                .append(" MatchedCount=").append(matchedCount)
                .append(" HighlightedOnScreen=").append(visibleMatches.size())
                .append(String.format(Locale.US, " MatchedTotalRupees=%.2f\n", matchedTotal));
        if (matchedSummaries.isEmpty()) {
            out.append("NO_MATCHES_FOUND for the requested amount condition on ").append(appNameHolder[0]).append(".\n");
        } else {
            out.append("MATCHING_TRANSACTIONS:\n");
            for (int i = 0; i < Math.min(matchedSummaries.size(), 50); i++) {
                out.append(matchedSummaries.get(i)).append('\n');
            }
            if (matchedSummaries.size() > 50) {
                out.append("...and ").append(matchedSummaries.size() - 50).append(" more included in total.\n");
            }
            if (!visibleMatches.isEmpty()) {
                out.append("VISUAL_STATUS: Highlighted ").append(visibleMatches.size())
                        .append(" matching item(s) on screen (Cyan card box + Gold amount box + Purple ID box if visible).\n");
            }
        }
        return out.toString();
    }

    public static String scrollInEkartForAi(final String direction) {
        return scrollScreenForAi(direction);
    }

    public static String globalActionForAi(final String action) {
        final String a = action != null ? action.trim().toLowerCase(Locale.US) : "back";
        String actionRes = runOnServiceSync(() -> {
            EkartAccessibilityService svc = instance;
            if (svc == null) return "ERR:Accessibility service is not connected.";
            if ("home".equals(a)) {
                svc.performGlobalAction(GLOBAL_ACTION_HOME);
                return "Went to Home screen";
            } else if ("recents".equals(a) || "recent".equals(a)) {
                svc.performGlobalAction(GLOBAL_ACTION_RECENTS);
                return "Opened Recent apps";
            } else if ("notifications".equals(a) || "notification".equals(a)) {
                svc.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
                return "Opened Notifications shade";
            } else {
                StringBuilder pkg = new StringBuilder();
                AccessibilityNodeInfo root = svc.getActiveAnyRootForAi(pkg, null);
                if (root != null && EKART_PACKAGE.equals(pkg.toString())) {
                    List<AccessibilityNodeInfo> nodes = new ArrayList<>();
                    UiNodeHelper.collectAllNodes(root, nodes);
                    int screenH = svc.getResources().getDisplayMetrics().heightPixels;
                    AccessibilityNodeInfo backBtn = UiNodeHelper.findHeaderBackButton(nodes, screenH);
                    if (backBtn != null) {
                        UiNodeHelper.clickNodeOrGesture(svc, backBtn);
                        return "Went back";
                    }
                }
                svc.performGlobalAction(GLOBAL_ACTION_BACK);
                return "Pressed Back";
            }
        });
        if (actionRes.startsWith("ERR:")) {
            return actionRes.substring(4);
        }
        VoiceToolExecutor.sleepQuiet(480L);
        return actionRes + ".\n\nUPDATED SCREEN:\n" + captureCurrentScreenForAi();
    }

    public static String backInEkartForAi() {
        return globalActionForAi("back");
    }

    public static String openAppByNameForAi(Context ctx, String appName) {
        if (appName == null || appName.trim().isEmpty()) {
            return "App name is empty.";
        }
        String q = appName.trim().toLowerCase(Locale.US);
        if (q.equals("ekart") || q.contains("ekart logistics")) {
            if (isServiceConnected()) requestShowOverlay();
            Intent ekart = ctx.getPackageManager().getLaunchIntentForPackage(EKART_PACKAGE);
            if (ekart != null) {
                ekart.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(ekart);
                VoiceToolExecutor.sleepQuiet(780L);
                return "Opened Ekart Logistics.\n\nUPDATED SCREEN:\n" + captureCurrentScreenForAi();
            }
        }
        PackageManager pm = ctx.getPackageManager();
        Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
        mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = pm.queryIntentActivities(mainIntent, 0);
        ResolveInfo bestExact = null;
        ResolveInfo bestPartial = null;
        String qNoSpace = q.replace(" ", "");
        for (ResolveInfo ri : apps) {
            if (ri == null || ri.activityInfo == null) continue;
            CharSequence lblCs = ri.loadLabel(pm);
            String lbl = lblCs != null ? lblCs.toString().trim() : "";
            String lblLow = lbl.toLowerCase(Locale.US);
            String pkgLow = ri.activityInfo.packageName.toLowerCase(Locale.US);
            if (lblLow.equals(q) || lblLow.replace(" ", "").equals(qNoSpace)) {
                bestExact = ri;
                break;
            }
            if (bestPartial == null && (lblLow.contains(q) || q.contains(lblLow)
                    || pkgLow.contains(qNoSpace)
                    || ("maps".equals(q) && pkgLow.contains("apps.maps"))
                    || (("phone".equals(q) || "dialer".equals(q) || "call".equals(q)) && pkgLow.contains("dialer"))
                    || (("browser".equals(q) || "chrome".equals(q)) && pkgLow.contains("chrome"))
                    || ("settings".equals(q) && pkgLow.contains("settings"))
                    || ("camera".equals(q) && pkgLow.contains("camera")))) {
                bestPartial = ri;
            }
        }
        ResolveInfo chosen = bestExact != null ? bestExact : bestPartial;
        if (chosen == null) {
            return "Could not find an installed app matching \"" + appName + "\".";
        }
        String pkg = chosen.activityInfo.packageName;
        String label = chosen.loadLabel(pm).toString();
        Intent launch = pm.getLaunchIntentForPackage(pkg);
        if (launch == null) {
            launch = new Intent(Intent.ACTION_MAIN);
            launch.addCategory(Intent.CATEGORY_LAUNCHER);
            launch.setClassName(pkg, chosen.activityInfo.name);
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ctx.startActivity(launch);
            VoiceToolExecutor.sleepQuiet(780L);
            return "Opened " + label + " (" + pkg + ").\n\nUPDATED SCREEN:\n" + captureCurrentScreenForAi();
        } catch (Exception e) {
            return "Failed to open " + label + ": " + e.getMessage();
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = new PrefsStore(this);
        handler = new Handler(Looper.getMainLooper());
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        handler.postDelayed(() -> {
            if (instance == this && !prefs.isServiceSleeping()) {
                showOverlay();
            }
        }, 120L);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        stopAutomation("Service stopped");
        hideOverlay();
        if (instance == this) instance = null;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        stopAutomation("Service unbound");
        hideOverlay();
        if (instance == this) instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onInterrupt() {
        stopAutomation("Interrupted");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (!isAutoRunning || prefs.isServiceSleeping() || event == null) return;
        try {
            CharSequence pkg = event.getPackageName();
            if (pkg != null && EKART_PACKAGE.equals(pkg.toString())) {
                long now = System.currentTimeMillis();
                long minGap = prefs.isTurboMode() ? 80L : 120L;
                if (now >= nextAllowedTickAt && (now - lastEventTriggerAt) >= minGap) {
                    lastEventTriggerAt = now;
                    handler.removeCallbacks(tickRunnable);
                    handler.postDelayed(tickRunnable, 45L);
                }
            }
        } catch (Exception ignored) {}
    }

    public void wakeService() {
        prefs.setServiceSleeping(false);
        prefs.appendLog("Service ON (Instant Wake)");
        Log.i(TAG, "Service woken ON cleanly");
    }

    public void sleepService() {
        prefs.setServiceSleeping(true);
        if (isAutoRunning) {
            stopAutomation("Powered OFF");
        }
        hideOverlay();
        handler.removeCallbacksAndMessages(null);
        prefs.appendLog("Service OFF (Sleep · 0% idle CPU)");
        Log.i(TAG, "Service put to Sleep (Accessibility stays ready for 1-tap ON)");
    }

    private void resetCustomerState() {
        waitingStartResult = false;
        reschedStep = 0;
        reschedProcessedInCustomer = 0;
        reschedDateSelected = false;
        reschedDateAttempt = 0;
        reschedDateModalEnteredAt = 0L;
        reschedLastSetTapAt = 0L;
        reschedBottomConfirmTapped = false;
        exitingDetailAt = 0L;
        lastBackTapAt = 0L;
        exitingConsentAt = 0L;
    }

    private void startAutomation() {
        if (isAutoRunning) return;
        isAutoRunning = true;
        currentCustomerKey = null;
        currentCustomerName = null;
        openRetriesForCard = 0;
        resetCustomerState();
        staleJobsheetScrolls = 0;
        lastJobsheetSig = null;
        jobsheetScrollingUp = false;
        staleRunsheetScrolls = 0;
        lastRunsheetSig = null;
        runsheetScrollingUp = false;
        emptyRunsheetTicks = 0;
        sheetsProcessedThisRun = 0;
        enteredFromRunsheets = false;
        expandedRunsheetsOnce = false;
        firstLeftEkartAt = 0L;
        lastNotifDismissAt = 0L;
        loadingStartedAt = 0L;
        unknownStartedAt = 0L;
        lastAiQueriedSig = "";
        nextAllowedTickAt = 0L;
        sessionSkippedKeys.clear();

        // Auto-collapse HUD to tiny top-right pill while running so it never blocks Ekart buttons
        setHudMinimized(true);

        String modeName = prefs.isRescheduleMode() ? "Reschedule" : "Start Delivery";
        prefs.appendLog("Started (" + modeName + ")");
        Log.i(TAG, "Started (" + modeName + ")");
        updateKeepAwakeFlag();
        updateOverlayLabels("Running...");
        handler.removeCallbacks(tickRunnable);
        handler.post(tickRunnable);
    }

    private void stopAutomation(String reason) {
        if (!isAutoRunning && reason == null) return;
        isAutoRunning = false;
        aiAreaInFlight = false;
        resetCustomerState();
        handler.removeCallbacks(tickRunnable);
        setHudMinimized(false);
        updateKeepAwakeFlag();
        if (reason != null && !reason.isEmpty()) {
            prefs.appendLog(reason);
            Log.i(TAG, "Stopped: " + reason);
            if (prefs.isVibrateAlertsEnabled()) {
                if (reason.contains("Complete") || reason.contains("Done")) {
                    triggerVibration(true);
                } else if (reason.startsWith("Paused")
                        && !"Paused".equals(reason)
                        && !"Paused to switch".equals(reason)) {
                    triggerVibration(false);
                }
            }
        }
        updateOverlayLabels(reason != null ? reason : "Paused");
    }

    private void triggerVibration(boolean isCompletion) {
        try {
            Vibrator vib = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (vib == null || !vib.hasVibrator()) return;
            long[] pattern = isCompletion
                    ? new long[]{0L, 120L, 90L, 160L}
                    : new long[]{0L, 320L};
            vib.vibrate(VibrationEffect.createWaveform(pattern, -1));
        } catch (Exception ignored) {}
    }

    private void setHudMinimized(boolean min) {
        if (!overlayVisible || expandedPanel == null || miniBubble == null) return;
        isMinimized = min;
        expandedPanel.setVisibility(min ? View.GONE : View.VISIBLE);
        miniBubble.setVisibility(min ? View.VISIBLE : View.GONE);
    }

    private void navigateBackInEkart(List<AccessibilityNodeInfo> nodes) {
        if (nodes != null) {
            int screenH = getResources().getDisplayMetrics().heightPixels;
            AccessibilityNodeInfo backBtn = UiNodeHelper.findHeaderBackButton(nodes, screenH);
            if (backBtn != null) {
                UiNodeHelper.clickNodeOrGesture(this, backBtn);
                return;
            }
        }
        performGlobalAction(GLOBAL_ACTION_BACK);
    }

    private void updateKeepAwakeFlag() {
        if (!overlayVisible || overlayView == null || overlayParams == null) return;
        boolean wantAwake = isAutoRunning && prefs.isKeepAwakeEnabled();
        if (wantAwake) {
            overlayParams.flags |= WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        } else {
            overlayParams.flags &= ~WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        }
        try {
            windowManager.updateViewLayout(overlayView, overlayParams);
        } catch (Exception ignored) {}
    }

    private void cooldown(long ms) {
        nextAllowedTickAt = System.currentTimeMillis() + ms;
    }

    private void skipCurrentCustomerAndBack(String reasonLabel) {
        String mode = prefs.getMode();
        if (currentCustomerKey != null) {
            // Only skip within this run — do NOT mark incomplete/errored customers permanently completed
            sessionSkippedKeys.add(currentCustomerKey);
            prefs.incrementStat("skipped");
            prefs.addSkippedCustomer(currentCustomerName, reasonLabel, currentSheetId, mode);
            prefs.appendLog("Skip (" + reasonLabel + "): " + currentCustomerName);
            Log.i(TAG, "Skip (" + reasonLabel + "): " + currentCustomerName);
            currentCustomerKey = null;
        }
        resetCustomerState();
        AccessibilityNodeInfo root = getRootInActiveWindow();
        List<AccessibilityNodeInfo> curNodes = new ArrayList<>();
        if (root != null) UiNodeHelper.collectAllNodes(root, curNodes);
        Set<String> curTexts = UiNodeHelper.collectTexts(curNodes);
        if (!UiNodeHelper.isJobsheetScreen(curTexts) && !UiNodeHelper.isRunsheetsScreen(curTexts)) {
            exitingDetailAt = System.currentTimeMillis();
            lastBackTapAt = exitingDetailAt;
            navigateBackInEkart(curNodes);
        }
        cooldown(prefs.isTurboMode() ? 420L : 520L);
        updateOverlayLabels("Skipped (" + reasonLabel + ")");
    }

    private void runStateStep() {
        long now = System.currentTimeMillis();
        if (now < nextAllowedTickAt) return;

        AccessibilityNodeInfo root = getRootInActiveWindow();
        List<AccessibilityWindowInfo> windows = null;
        try {
            windows = getWindows();
        } catch (Exception ignored) {}

        String pkg = root != null ? UiNodeHelper.str(root.getPackageName()) : "";
        if (root == null || !EKART_PACKAGE.equals(pkg)) {
            AccessibilityNodeInfo ekartWinRoot = findEkartWindowRoot(windows);
            if (ekartWinRoot != null) {
                firstLeftEkartAt = 0L;
                // A heads-up notification or transient overlay appeared over Ekart: swipe banner aside once, or ignore it
                if (root != null && ("com.android.systemui".equals(pkg) || "com.miui.notification".equals(pkg))) {
                    Rect nr = new Rect();
                    root.getBoundsInScreen(nr);
                    DisplayMetrics dm = getResources().getDisplayMetrics();
                    if (nr.height() > 40 && nr.height() < dm.heightPixels * 0.34f
                            && nr.top < dm.heightPixels * 0.25f
                            && now - lastNotifDismissAt >= 1800L) {
                        lastNotifDismissAt = now;
                        Log.i(TAG, "Swiping aside notification (" + pkg + ") bounds=" + nr.toShortString());
                        UiNodeHelper.swipeLine(this,
                                dm.widthPixels * 0.25f, nr.centerY(),
                                dm.widthPixels * 0.92f, nr.centerY(),
                                150L);
                        cooldown(260L);
                        return;
                    }
                }
                root = ekartWinRoot;
            } else {
                if (firstLeftEkartAt == 0L) {
                    firstLeftEkartAt = now;
                } else if (now - firstLeftEkartAt > 2200L) {
                    stopAutomation("Paused (Open Ekart)");
                }
                return;
            }
        }
        firstLeftEkartAt = 0L;

        List<AccessibilityNodeInfo> activeNodes = new ArrayList<>();
        UiNodeHelper.collectAllNodes(root, activeNodes);
        Set<String> activeTexts = UiNodeHelper.collectTexts(activeNodes);

        List<AccessibilityNodeInfo> nodes = new ArrayList<>(activeNodes);
        // Also inspect any modal windows (e.g. React Native "Please wait..." or dialogs) belonging to Ekart
        if (windows != null) {
            for (AccessibilityWindowInfo win : windows) {
                if (win == null) continue;
                try {
                    AccessibilityNodeInfo wRoot = win.getRoot();
                    if (wRoot != null && wRoot != root && EKART_PACKAGE.equals(UiNodeHelper.str(wRoot.getPackageName()))) {
                        UiNodeHelper.collectAllNodes(wRoot, nodes);
                    }
                } catch (Exception ignored) {}
            }
        }
        Set<String> texts = UiNodeHelper.collectTexts(nodes);

        // 1. Wait cleanly while Ekart shows loading spinner
        if (UiNodeHelper.isLoading(texts)) {
            if (loadingStartedAt == 0L) loadingStartedAt = now;
            if (now - loadingStartedAt > 15000L) {
                loadingStartedAt = 0L;
                if (currentCustomerKey != null) {
                    skipCurrentCustomerAndBack("Load Timeout");
                } else {
                    stopAutomation("Paused: Loading timeout");
                }
            }
            return;
        }
        loadingStartedAt = 0L;

        // 2. Never spoof GPS: dismiss "You seem away!" / "far from" and skip to next customer
        if (UiNodeHelper.hasLocationBlock(texts)) {
            unknownStartedAt = 0L;
            skipCurrentCustomerAndBack("Away");
            return;
        }

        // 3. Generic app error dialog -> dismiss & skip customer so loop never stops
        if (UiNodeHelper.hasErrorText(texts)) {
            unknownStartedAt = 0L;
            AccessibilityNodeInfo errBtn = firstModalAction(nodes, texts);
            if (errBtn != null) {
                UiNodeHelper.clickNodeOrGesture(this, errBtn);
            } else {
                performGlobalAction(GLOBAL_ACTION_BACK);
            }
            if (currentCustomerKey != null) {
                String mode = prefs.getMode();
                sessionSkippedKeys.add(currentCustomerKey);
                prefs.incrementStat("error_skip");
                prefs.addSkippedCustomer(currentCustomerName, "App Error", currentSheetId, mode);
                prefs.appendLog("Skip (Error): " + currentCustomerName);
                currentCustomerKey = null;
            }
            resetCustomerState();
            cooldown(350L);
            updateOverlayLabels("Skipped (Error)");
            return;
        }

        // 4. Mode 2 specific screens: Reschedule menu / Reschedule date picker / Consent / CONTINUE modals
        if (prefs.isRescheduleMode()) {
            if (handleRescheduleSubScreens(nodes, texts, activeTexts, now)) {
                unknownStartedAt = 0L;
                return;
            }
        }

        // 5. Shipments (Customer Detail) screen (identified from active window, not background)
        if (UiNodeHelper.isShipmentsDetailScreen(activeTexts)) {
            unknownStartedAt = 0L;
            if (exitingDetailAt > 0L) {
                if (now - exitingDetailAt > 4000L) {
                    exitingDetailAt = 0L;
                } else {
                    if (now - lastBackTapAt >= 850L) {
                        lastBackTapAt = now;
                        Log.i(TAG, "Retrying back from Shipments");
                        navigateBackInEkart(nodes);
                        cooldown(350L);
                    }
                    return;
                }
            }
            if (prefs.isRescheduleMode()) {
                handleDetailReschedule(nodes, texts, now);
            } else {
                handleDetailStartDelivery(nodes, now);
            }
            return;
        }

        // 6. Jobsheet screen
        if (UiNodeHelper.isJobsheetScreen(activeTexts)) {
            unknownStartedAt = 0L;
            if (currentCustomerKey != null && prefs.isRescheduleMode() && reschedProcessedInCustomer > 0) {
                // CONTINUE modal returned straight to Jobsheet after rescheduling!
                prefs.markCustomerVisited(PrefsStore.MODE_RESCHEDULE, currentCustomerKey);
                prefs.incrementStat("clicked_ok");
                prefs.appendLog("Rescheduled: " + currentCustomerName);
                Log.i(TAG, "Rescheduled OK (returned via CONTINUE): " + currentCustomerName);
                currentCustomerKey = null;
                openRetriesForCard = 0;
            }
            resetCustomerState();
            handleJobsheetScreen(root);
            return;
        }

        // 7. Runsheets (Multiple sheets) screen
        if (UiNodeHelper.isRunsheetsScreen(activeTexts)) {
            unknownStartedAt = 0L;
            if (currentCustomerKey != null && prefs.isRescheduleMode() && reschedProcessedInCustomer > 0) {
                prefs.markCustomerVisited(PrefsStore.MODE_RESCHEDULE, currentCustomerKey);
                prefs.incrementStat("clicked_ok");
                prefs.appendLog("Rescheduled: " + currentCustomerName);
                Log.i(TAG, "Rescheduled OK (returned to Runsheets): " + currentCustomerName);
                currentCustomerKey = null;
                openRetriesForCard = 0;
            }
            resetCustomerState();
            handleRunsheetsScreen(root);
            return;
        }

        // 8. Post-action confirmation / CONTINUE modals (not Runsheets)
        AccessibilityNodeInfo modalBtn = firstModalAction(nodes, texts);
        if (modalBtn != null) {
            unknownStartedAt = 0L;
            UiNodeHelper.clickNodeOrGesture(this, modalBtn);
            cooldown(prefs.isTurboMode() ? 220L : 380L);
            return;
        }

        // 9. Unknown screen handling (Skip customer if inside customer flow, or Gemini AI fallback)
        if (unknownStartedAt == 0L) {
            unknownStartedAt = now;
            return;
        }
        if (now - unknownStartedAt > 1400L) {
            if (prefs.isAiEnabled() && !prefs.getGeminiKey().isEmpty()) {
                String sig = UiNodeHelper.compactScreenSummary(nodes);
                if (!aiRequestInFlight && !sig.equals(lastAiQueriedSig)) {
                    aiRequestInFlight = true;
                    lastAiQueriedSig = sig;
                    updateOverlayLabels("AI checking screen...");
                    GeminiFallbackHelper.analyzeUnknownScreenAsync(prefs.getGeminiKey(), prefs.getMode(), sig, (action, target, reason) ->
                            handler.post(() -> {
                                aiRequestInFlight = false;
                                if (!isAutoRunning) return;
                                prefs.appendLog("AI: " + action + " (" + reason + ")");
                                if ("back".equals(action)) {
                                    if (currentCustomerKey != null) {
                                        skipCurrentCustomerAndBack("AI Skip");
                                    } else {
                                        performGlobalAction(GLOBAL_ACTION_BACK);
                                        cooldown(350L);
                                    }
                                } else if ("click_text".equals(action) && !target.isEmpty()
                                        && !"SOS".equalsIgnoreCase(target)
                                        && !"Reject All".equalsIgnoreCase(target)) {
                                    AccessibilityNodeInfo curRoot = getRootInActiveWindow();
                                    if (curRoot != null) {
                                        List<AccessibilityNodeInfo> curNodes = new ArrayList<>();
                                        UiNodeHelper.collectAllNodes(curRoot, curNodes);
                                        AccessibilityNodeInfo btn = UiNodeHelper.findByExactText(curNodes, target);
                                        if (btn == null) btn = UiNodeHelper.findByDesc(curNodes, target);
                                        if (btn != null) {
                                            AccessibilityNodeInfo clickable = UiNodeHelper.findClickableParent(btn);
                                            UiNodeHelper.clickNodeOrGesture(this, clickable != null ? clickable : btn);
                                            cooldown(400L);
                                            return;
                                        }
                                    }
                                    if (currentCustomerKey != null) skipCurrentCustomerAndBack("AI Back");
                                    else stopAutomation("Paused: " + reason);
                                } else {
                                    if (currentCustomerKey != null) skipCurrentCustomerAndBack("Skip");
                                    else stopAutomation("Paused: " + reason);
                                }
                            }));
                    return;
                }
            } else if (now - unknownStartedAt > 2500L) {
                unknownStartedAt = 0L;
                if (currentCustomerKey != null) {
                    skipCurrentCustomerAndBack("Unknown");
                } else {
                    stopAutomation("Paused: Unknown screen");
                }
            }
        }
    }

    private AccessibilityNodeInfo firstModalAction(List<AccessibilityNodeInfo> nodes, Set<String> texts) {
        if (texts.contains("CONTINUE")) {
            AccessibilityNodeInfo c = UiNodeHelper.findByDesc(nodes, "CONTINUE");
            if (c == null) c = UiNodeHelper.findByExactText(nodes, "CONTINUE");
            if (c != null) {
                AccessibilityNodeInfo cp = UiNodeHelper.findClickableParent(c);
                return cp != null ? cp : c;
            }
        }
        String[] safeIds = {"Okay-modal-action", "l10n_Ok-modal-action"};
        for (String id : safeIds) {
            AccessibilityNodeInfo n = UiNodeHelper.findByViewIdSuffix(nodes, id);
            if (n != null) return n;
        }
        String[] safeLabels = {"Okay", "OK", "Ok", "Got it", "GOT IT", "Cancel", "Close"};
        for (String lbl : safeLabels) {
            AccessibilityNodeInfo n = UiNodeHelper.findByExactText(nodes, lbl);
            if (n != null) {
                // Exclude bottom CONFIRM button on Shipments
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                if ("Confirm".equalsIgnoreCase(lbl) && r.top > 1900) continue;
                AccessibilityNodeInfo p = UiNodeHelper.findClickableParent(n);
                return p != null ? p : n;
            }
        }
        return null;
    }

    private AccessibilityNodeInfo findEkartWindowRoot(List<AccessibilityWindowInfo> windows) {
        if (windows == null) return null;
        AccessibilityNodeInfo fallback = null;
        for (AccessibilityWindowInfo win : windows) {
            if (win == null) continue;
            try {
                AccessibilityNodeInfo wRoot = win.getRoot();
                if (wRoot != null && EKART_PACKAGE.equals(UiNodeHelper.str(wRoot.getPackageName()))) {
                    if (win.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                        return wRoot;
                    }
                    if (fallback == null) fallback = wRoot;
                }
            } catch (Exception ignored) {}
        }
        return fallback;
    }

    // ==================== MODE 1: START DELIVERY ONLY ====================

    private void handleDetailStartDelivery(List<AccessibilityNodeInfo> nodes, long now) {
        String mode = PrefsStore.MODE_START_DELIVERY;
        String name = UiNodeHelper.getDetailCustomerName(nodes);
        if (currentCustomerName == null || currentCustomerName.isEmpty()) {
            currentCustomerName = name;
        }

        AccessibilityNodeInfo startBtn = UiNodeHelper.findStartDeliveryButton(nodes);
        if (startBtn != null) {
            Rect sb = new Rect();
            startBtn.getBoundsInScreen(sb);
            Log.i(TAG, "Detail '" + name + "' startBtn enabled=" + startBtn.isEnabled()
                    + " click=" + startBtn.isClickable() + " bounds=" + sb.toShortString()
                    + " waiting=" + waitingStartResult);
        } else {
            Log.i(TAG, "Detail '" + name + "' startBtn=NULL");
        }

        if (waitingStartResult) {
            if (startBtn != null && !startBtn.isEnabled()) {
                if (currentCustomerKey != null) {
                    prefs.markCustomerVisited(mode, currentCustomerKey);
                }
                prefs.incrementStat("clicked_ok");
                prefs.appendLog("Started: " + name);
                Log.i(TAG, "Started OK: " + name);
                waitingStartResult = false;
                currentCustomerKey = null;
                exitingDetailAt = now;
                lastBackTapAt = now;
                navigateBackInEkart(nodes);
                cooldown(prefs.isTurboMode() ? 420L : 520L);
                updateOverlayLabels("Started: " + name);
                return;
            }
            long elapsed = now - startClickTimeMs;
            if (elapsed > 2600L && !retappedStartOnce && startBtn != null && startBtn.isEnabled()) {
                retappedStartOnce = true;
                Log.i(TAG, "Re-tapping Start delivery for " + name);
                UiNodeHelper.clickNodeOrGesture(this, startBtn);
                cooldown(350L);
                return;
            }
            if (elapsed > 11000L) {
                skipCurrentCustomerAndBack("Timeout");
            }
            return;
        }

        if (startBtn == null) {
            skipCurrentCustomerAndBack("No Button");
            return;
        }

        if (!startBtn.isEnabled()) {
            // Already started! Remember so we never open again, and exit immediately
            if (currentCustomerKey != null) prefs.markCustomerVisited(mode, currentCustomerKey);
            prefs.incrementStat("already_started");
            prefs.appendLog("Already done: " + name);
            Log.i(TAG, "Already done: " + name);
            currentCustomerKey = null;
            exitingDetailAt = now;
            lastBackTapAt = now;
            navigateBackInEkart(nodes);
            cooldown(prefs.isTurboMode() ? 420L : 520L);
            updateOverlayLabels("Already: " + name);
            return;
        }

        Log.i(TAG, "Tapping Start delivery for " + name);
        UiNodeHelper.clickNodeOrGesture(this, startBtn);
        waitingStartResult = true;
        startClickTimeMs = now;
        retappedStartOnce = false;
        cooldown(prefs.isTurboMode() ? 300L : 420L);
        updateOverlayLabels("Starting: " + name);
    }

    // ==================== MODE 2: REQUEST FOR RESCHEDULE ====================

    private boolean handleRescheduleSubScreens(List<AccessibilityNodeInfo> nodes, Set<String> texts, Set<String> activeTexts, long now) {
        // 0) Always handle CONTINUE ("Shipment has been returned") or Okay/OK modals FIRST
        boolean hasReturnedModal = false;
        for (String t : texts) {
            if (t.toLowerCase(Locale.US).contains("has been returned")) {
                hasReturnedModal = true;
                break;
            }
        }
        if (hasReturnedModal || (!UiNodeHelper.isRunsheetsScreen(activeTexts) && !UiNodeHelper.isJobsheetScreen(activeTexts))) {
            if (texts.contains("CONTINUE")) {
                AccessibilityNodeInfo cont = UiNodeHelper.findByDesc(nodes, "CONTINUE");
                if (cont == null) cont = UiNodeHelper.findByExactText(nodes, "CONTINUE");
                if (cont != null) {
                    AccessibilityNodeInfo cp = UiNodeHelper.findClickableParent(cont);
                    Log.i(TAG, "Mode2 tapping CONTINUE (returnedModal=" + hasReturnedModal + ")");
                    UiNodeHelper.clickNodeOrGesture(this, cp != null ? cp : cont);
                    reschedStep = 0;
                    cooldown(520L);
                    updateOverlayLabels("Continuing...");
                    return true;
                }
            }
            AccessibilityNodeInfo okBtn = UiNodeHelper.findByViewIdSuffix(nodes, "Okay-modal-action");
            if (okBtn == null) okBtn = UiNodeHelper.findByViewIdSuffix(nodes, "l10n_Ok-modal-action");
            if (okBtn == null) {
                AccessibilityNodeInfo txtOk = UiNodeHelper.findByExactText(nodes, "Okay");
                if (txtOk != null) {
                    AccessibilityNodeInfo p = UiNodeHelper.findClickableParent(txtOk);
                    okBtn = p != null ? p : txtOk;
                }
            }
            if (okBtn != null) {
                Log.i(TAG, "Mode2 tapping Okay modal");
                UiNodeHelper.clickNodeOrGesture(this, okBtn);
                reschedStep = 0;
                reschedDateSelected = false;
                reschedDateAttempt = 0;
                reschedDateModalEnteredAt = 0L;
                reschedLastSetTapAt = 0L;
                cooldown(480L);
                return true;
            }
        }

        // A) Menu sheet containing "Request for reschedule" + Confirm modal
        // Note: Do NOT exclude Shipments because getWindows() includes underlying Shipments window!
        AccessibilityNodeInfo confBtn = UiNodeHelper.findByViewIdSuffix(nodes, "l10n_Confirm-modal-action");
        AccessibilityNodeInfo reqOpt = UiNodeHelper.findByDesc(nodes, "Request for reschedule");
        if (reqOpt == null) reqOpt = UiNodeHelper.findByExactText(nodes, "Request for reschedule");

        if (reqOpt != null && (texts.contains("Item List") || confBtn != null)) {
            AccessibilityNodeInfo clickReq = UiNodeHelper.findClickableParent(reqOpt);
            if (reschedStep != 2) {
                Log.i(TAG, "Mode2 selecting 'Request for reschedule'");
                UiNodeHelper.clickNodeOrGesture(this, clickReq != null ? clickReq : reqOpt);
                reschedStep = 2;
                reschedStepStartedAt = now;
                cooldown(320L);
                updateOverlayLabels("Select Reschedule...");
                return true;
            }
            if (confBtn != null && confBtn.isEnabled()) {
                Log.i(TAG, "Mode2 tapping Confirm (l10n_Confirm-modal-action)");
                UiNodeHelper.clickNodeOrGesture(this, confBtn);
                reschedStep = 3;
                reschedDateSelected = false;
                reschedDateAttempt = 0;
                reschedDateModalEnteredAt = 0L;
                reschedLastSetTapAt = 0L;
                reschedStepStartedAt = now;
                cooldown(480L);
                updateOverlayLabels("Confirming...");
                return true;
            }
            if (now - reschedStepStartedAt > 1400L && now - reschedStepStartedAt < 2500L) {
                Log.i(TAG, "Mode2 re-selecting 'Request for reschedule'");
                UiNodeHelper.clickNodeOrGesture(this, clickReq != null ? clickReq : reqOpt);
                cooldown(320L);
                return true;
            }
            if (now - reschedStepStartedAt > 4500L) {
                skipCurrentCustomerAndBack("No Confirm");
                return true;
            }
            return true;
        }

        if (confBtn != null && confBtn.isEnabled()) {
            Log.i(TAG, "Mode2 tapping Confirm standalone");
            UiNodeHelper.clickNodeOrGesture(this, confBtn);
            reschedStep = 3;
            reschedDateSelected = false;
            reschedDateAttempt = 0;
            reschedDateModalEnteredAt = 0L;
            reschedLastSetTapAt = 0L;
            reschedStepStartedAt = now;
            cooldown(480L);
            return true;
        }

        // B) Reschedule date picker modal — NEVER tap Set before selecting a date tile!
        if (UiNodeHelper.isRescheduleDateScreen(texts)) {
            if (reschedDateModalEnteredAt == 0L) {
                reschedDateModalEnteredAt = now;
            }
            DisplayMetrics dm = getResources().getDisplayMetrics();
            List<AccessibilityNodeInfo> dateNodes = UiNodeHelper.findRescheduleDateNodes(nodes, dm.heightPixels);

            // If Ekart already marks one date tile selected, trust it
            for (AccessibilityNodeInfo dn : dateNodes) {
                if (dn.isSelected()) {
                    reschedDateSelected = true;
                    break;
                }
            }

            if (!reschedDateSelected) {
                if (dateNodes.isEmpty()) {
                    if (now - reschedDateModalEnteredAt > 3500L) {
                        skipCurrentCustomerAndBack("No Date");
                    }
                    return true;
                }
                // Let React Native Modal open animation finish before dispatching touch
                if (now - reschedDateModalEnteredAt < 240L) {
                    return true;
                }
                AccessibilityNodeInfo dateNode = dateNodes.get(reschedDateAttempt % dateNodes.size());
                Rect dr = new Rect();
                dateNode.getBoundsInScreen(dr);
                Log.i(TAG, "Mode2 selecting reschedule date [" + reschedDateAttempt + "/" + dateNodes.size()
                        + "] desc='" + dateNode.getContentDescription()
                        + "' bounds=" + dr.toShortString() + " sel=" + dateNode.isSelected());
                if (reschedDateAttempt % 2 == 1) {
                    boolean actOk = dateNode.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    Log.i(TAG, "Mode2 date ACTION_CLICK=" + actOk);
                    if (!actOk) {
                        UiNodeHelper.clickNodeOrGesture(this, dateNode);
                    }
                } else {
                    UiNodeHelper.clickNodeOrGesture(this, dateNode);
                }
                reschedDateSelected = true;
                reschedLastSetTapAt = 0L;
                cooldown(420L);
                updateOverlayLabels("Selecting date...");
                return true;
            }

            // Already tapped Set recently: wait for modal to dismiss, or retry date selection if still open
            if (reschedLastSetTapAt > 0L) {
                if (now - reschedLastSetTapAt < 950L) {
                    return true;
                }
                reschedDateAttempt++;
                Log.i(TAG, "Mode2 Reschedule modal still open after Set (attempt=" + reschedDateAttempt + ")");
                if (reschedDateAttempt >= 3 || now - reschedDateModalEnteredAt > 8000L) {
                    skipCurrentCustomerAndBack("Date Error");
                    return true;
                }
                reschedDateSelected = false;
                reschedLastSetTapAt = 0L;
                cooldown(250L);
                return true;
            }

            AccessibilityNodeInfo setBtn = UiNodeHelper.findByViewIdSuffix(nodes, "l10n_Set-modal-action");
            if (setBtn == null) setBtn = UiNodeHelper.findByExactText(nodes, "Set");
            if (setBtn != null) {
                AccessibilityNodeInfo clickSet = UiNodeHelper.findClickableParent(setBtn);
                Log.i(TAG, "Mode2 tapping Set (attempt=" + reschedDateAttempt + ")");
                UiNodeHelper.clickNodeOrGesture(this, clickSet != null ? clickSet : setBtn);
                reschedStep = 4;
                reschedLastSetTapAt = now;
                cooldown(550L);
                updateOverlayLabels("Setting date...");
                return true;
            }
            if (now - reschedDateModalEnteredAt > 6000L) {
                skipCurrentCustomerAndBack("Date Error");
            }
            return true;
        }
        reschedDateModalEnteredAt = 0L;
        reschedLastSetTapAt = 0L;

        // C) Consent / Verify Response screen (checked AFTER CONTINUE & Okay modals!)
        if (UiNodeHelper.isConsentScreen(texts)) {
            if (exitingConsentAt > 0L) {
                if (now - exitingConsentAt >= 900L) {
                    exitingConsentAt = now;
                    Log.i(TAG, "Mode2 retrying back from Consent");
                    navigateBackInEkart(nodes);
                    cooldown(450L);
                }
                return true;
            }
            AccessibilityNodeInfo vrBtn = UiNodeHelper.findByDesc(nodes, "Verify Response");
            if (vrBtn == null) vrBtn = UiNodeHelper.findByExactText(nodes, "Verify Response");
            if (reschedStep != 6 && vrBtn != null) {
                AccessibilityNodeInfo clickVr = UiNodeHelper.findClickableParent(vrBtn);
                Log.i(TAG, "Mode2 tapping Verify Response");
                UiNodeHelper.clickNodeOrGesture(this, clickVr != null ? clickVr : vrBtn);
                reschedStep = 6;
                reschedStepStartedAt = now;
                cooldown(750L);
                updateOverlayLabels("Verifying consent...");
                return true;
            }
            // Wait at least 1100ms for Okay/CONTINUE modal to settle; if still on Consent, back out cleanly once
            if (reschedStep == 6 && now - reschedStepStartedAt > 1100L) {
                Log.i(TAG, "Mode2 backing out of Consent");
                exitingConsentAt = now;
                reschedStep = 0;
                navigateBackInEkart(nodes);
                cooldown(550L);
                return true;
            }
            return true;
        }

        exitingConsentAt = 0L;
        return false;
    }

    private void handleDetailReschedule(List<AccessibilityNodeInfo> nodes, Set<String> texts, long now) {
        String mode = PrefsStore.MODE_RESCHEDULE;
        String name = UiNodeHelper.getDetailCustomerName(nodes);
        if (currentCustomerName == null || currentCustomerName.isEmpty()) {
            currentCustomerName = name;
        }

        List<AccessibilityNodeInfo> xBtns = UiNodeHelper.findAllByViewIdSuffix(nodes, "shipmentRejectButton");
        if (reschedStep >= 2) {
            // Back on Shipments detail with no sub-modal open: allow next shipment X in same customer
            reschedStep = 0;
        }
        AccessibilityNodeInfo enabledX = null;
        int alreadyDoneShipments = 0;
        for (AccessibilityNodeInfo xb : xBtns) {
            if (UiNodeHelper.isShipmentAlreadyRescheduledOrDone(nodes, xb)) {
                alreadyDoneShipments++;
                continue;
            }
            if (xb.isEnabled()) {
                enabledX = xb;
                break;
            }
        }

        if (enabledX != null && reschedProcessedInCustomer < 5 && reschedStep == 0) {
            reschedProcessedInCustomer++;
            reschedStep = 1;
            reschedStepStartedAt = now;
            Log.i(TAG, "Mode2 tapping shipment X for " + name + " (#" + reschedProcessedInCustomer + ")");
            UiNodeHelper.clickNodeOrGesture(this, enabledX);
            cooldown(420L);
            updateOverlayLabels("Resched: " + name);
            return;
        }

        // Check bottom CONFIRM button if enabled (only once per customer)
        AccessibilityNodeInfo confirmBottom = UiNodeHelper.findByDesc(nodes, "CONFIRM");
        if (confirmBottom != null && confirmBottom.isEnabled() && !reschedBottomConfirmTapped) {
            reschedBottomConfirmTapped = true;
            Log.i(TAG, "Mode2 tapping bottom CONFIRM for " + name);
            UiNodeHelper.clickNodeOrGesture(this, confirmBottom);
            cooldown(600L);
            return;
        }

        // Wait briefly if we just tapped X and Item List is still animating
        if (reschedStep == 1 && now - reschedStepStartedAt < 1200L) {
            return;
        }

        AccessibilityNodeInfo startBtn = UiNodeHelper.findStartDeliveryButton(nodes);
        boolean alreadyFinalized = (alreadyDoneShipments > 0)
                || (startBtn != null && !startBtn.isEnabled() && enabledX == null);

        // Finished or already rescheduled/completed
        if (reschedProcessedInCustomer > 0) {
            if (currentCustomerKey != null) {
                prefs.markCustomerVisited(mode, currentCustomerKey);
            }
            prefs.incrementStat("clicked_ok");
            prefs.appendLog("Rescheduled: " + name);
            Log.i(TAG, "Rescheduled OK: " + name);
            updateOverlayLabels("Resched OK: " + name);
        } else if (alreadyFinalized) {
            if (currentCustomerKey != null) {
                prefs.markCustomerVisited(mode, currentCustomerKey);
            }
            prefs.incrementStat("already_started");
            prefs.appendLog("Already Resched/Done: " + name);
            Log.i(TAG, "Already Resched/Done: " + name);
            updateOverlayLabels("Already Done: " + name);
        } else {
            // Needs Start Delivery first — keep in session skip only so it appears in Skipped Customers
            if (currentCustomerKey != null) {
                sessionSkippedKeys.add(currentCustomerKey);
            }
            prefs.incrementStat("skipped_no_x");
            prefs.addSkippedCustomer(name, "No X / Not Started", currentSheetId, mode);
            prefs.appendLog("Skip (No X): " + name);
            Log.i(TAG, "Skip (No X): " + name);
            updateOverlayLabels("Skip (No X): " + name);
        }
        currentCustomerKey = null;
        resetCustomerState();
        exitingDetailAt = now;
        lastBackTapAt = now;
        navigateBackInEkart(nodes);
        cooldown(prefs.isTurboMode() ? 420L : 520L);
    }

    // ==================== JOBSHEET & RUNSHEETS NAVIGATION ====================

    private void handleJobsheetScreen(AccessibilityNodeInfo root) {
        if (aiAreaInFlight) return;

        String mode = prefs.getMode();
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int screenW = dm.widthPixels;
        int screenH = dm.heightPixels;

        if (currentCustomerKey != null) {
            openRetriesForCard++;
            Log.i(TAG, "Still on Jobsheet after tap, retry=" + openRetriesForCard + " for " + currentCustomerName);
            if (openRetriesForCard >= 3) {
                sessionSkippedKeys.add(currentCustomerKey);
                prefs.incrementStat("unopenable");
                prefs.addSkippedCustomer(currentCustomerName, "Unopenable", currentSheetId, mode);
                prefs.appendLog("Unopenable: " + currentCustomerName);
                Log.i(TAG, "Marked Unopenable: " + currentCustomerName);
                currentCustomerKey = null;
                openRetriesForCard = 0;
            }
        }

        List<UiNodeHelper.CustomerCard> cards = UiNodeHelper.extractCustomerCards(root, screenW, screenH);
        if (cards.isEmpty()) {
            // Do not scroll during transition animations while ScrollView has 0 cards
            return;
        }
        StringBuilder sigSb = new StringBuilder();
        for (UiNodeHelper.CustomerCard c : cards) {
            sigSb.append(c.stableKey).append("@").append(c.bounds.top / 20).append(";");
        }
        String sig = sigSb.toString();

        String sheetPrefix = currentSheetId.isEmpty() ? "default" : currentSheetId;
        boolean skipRfr = prefs.isSkipRfrEnabled();
        String areaFilter = prefs.getAreaFilter();
        boolean hasAreaFilter = !areaFilter.isEmpty();
        boolean aiAreaReady = hasAreaFilter && prefs.isAiEnabled() && !prefs.getGeminiKey().isEmpty();

        UiNodeHelper.CustomerCard target = null;
        List<UiNodeHelper.CustomerCard> pendingAiBatch = new ArrayList<>();

        for (UiNodeHelper.CustomerCard c : cards) {
            String scopedKey = sheetPrefix + "|" + c.stableKey;
            boolean vis = prefs.isCustomerVisited(mode, scopedKey);
            boolean ses = sessionSkippedKeys.contains(scopedKey);
            Log.i(TAG, "JS Card: '" + c.shortName + "' y=[" + c.bounds.top + "," + c.bounds.bottom
                    + "] h=" + c.bounds.height() + " vis=" + vis + " ses=" + ses + " rfr=" + c.isRfr);
            if (vis || ses) continue;
            if (c.isCompleted) {
                prefs.markCustomerVisited(mode, scopedKey);
                continue;
            }
            if (skipRfr && c.isRfr) {
                prefs.markCustomerVisited(mode, scopedKey);
                prefs.incrementStat("already_started");
                prefs.appendLog("Already RFR: " + c.shortName);
                Log.i(TAG, "Already RFR (skip): " + c.shortName);
                continue;
            }

            if (hasAreaFilter) {
                boolean localHit = UiNodeHelper.fuzzyAreaMatch(c.rawDesc, areaFilter);
                if (!localHit) {
                    String cacheKey = areaFilter.toLowerCase(Locale.US) + "|" + c.stableKey;
                    Boolean cached = aiAreaMatchCache.get(cacheKey);
                    if (cached == null) {
                        if (aiAreaReady) {
                            pendingAiBatch.add(c);
                        }
                        continue;
                    } else if (!cached) {
                        continue;
                    }
                }
            }

            if (c.bounds.height() >= 180 || staleJobsheetScrolls >= 1) {
                target = c;
                break;
            }
        }

        if (target == null && !pendingAiBatch.isEmpty()) {
            aiAreaInFlight = true;
            updateOverlayLabels("AI matching area...");
            List<String> addrs = new ArrayList<>();
            for (UiNodeHelper.CustomerCard pc : pendingAiBatch) {
                addrs.add(pc.rawDesc);
            }
            GeminiFallbackHelper.matchAreaAddressesBatchAsync(
                    prefs.getGeminiKey(),
                    areaFilter,
                    addrs,
                    (ok, matchedIndices, errMsg) -> handler.post(() -> {
                        aiAreaInFlight = false;
                        if (!isAutoRunning) return;
                        String qLow = areaFilter.toLowerCase(Locale.US);
                        for (int i = 0; i < pendingAiBatch.size(); i++) {
                            UiNodeHelper.CustomerCard pc = pendingAiBatch.get(i);
                            boolean hit = ok && matchedIndices.contains(i);
                            aiAreaMatchCache.put(qLow + "|" + pc.stableKey, hit);
                        }
                        if (!ok && errMsg != null && !errMsg.isEmpty()) {
                            prefs.appendLog("AI area fallback off: " + errMsg);
                        }
                        handler.removeCallbacks(tickRunnable);
                        handler.post(tickRunnable);
                    })
            );
            return;
        }

        if (target != null) {
            String scopedKey = sheetPrefix + "|" + target.stableKey;
            if (!scopedKey.equals(currentCustomerKey)) {
                openRetriesForCard = 0;
            }
            currentCustomerKey = scopedKey;
            currentCustomerName = target.shortName;
            staleJobsheetScrolls = 0;
            Log.i(TAG, "Tapping card '" + target.shortName + "' at y=" + target.bounds.centerY());
            UiNodeHelper.clickRectOrNode(this, target.node, target.bounds);
            cooldown(prefs.isTurboMode() ? 360L : 480L);
            updateOverlayLabels("Opening: " + target.shortName);
            return;
        }

        if (sig.equals(lastJobsheetSig)) {
            staleJobsheetScrolls++;
        } else {
            staleJobsheetScrolls = 0;
            lastJobsheetSig = sig;
        }

        AccessibilityNodeInfo scrollView = UiNodeHelper.findMainScrollView(root, screenH);
        Rect sb = new Rect();
        int swipeYDownStart = (int) (screenH * 0.72f);
        int swipeYDownEnd = (int) (screenH * (prefs.isTurboMode() ? 0.50f : 0.52f));
        int swipeYUpStart = (int) (screenH * 0.44f);
        int swipeYUpEnd = (int) (screenH * (prefs.isTurboMode() ? 0.66f : 0.64f));
        float swipeX = screenW * 0.45f;
        if (scrollView != null) {
            scrollView.getBoundsInScreen(sb);
            swipeX = sb.centerX();
            int safeTop = Math.max(sb.top + 80, (int) (screenH * 0.25f));
            int safeBot = Math.min(sb.bottom - 140, (int) (screenH * 0.86f));
            int span = Math.max(240, (int) ((safeBot - safeTop) * (prefs.isTurboMode() ? 0.44f : 0.40f)));
            if (safeBot - safeTop > 220) {
                swipeYDownStart = safeBot - 25;
                swipeYDownEnd = Math.max(safeTop + 25, swipeYDownStart - span);
                swipeYUpStart = safeTop + 25;
                swipeYUpEnd = Math.min(safeBot - 25, swipeYUpStart + span);
            }
        }
        long swipeDur = prefs.isTurboMode() ? 640L : 780L;

        if (staleJobsheetScrolls >= 4) {
            if (!jobsheetScrollingUp) {
                jobsheetScrollingUp = true;
                staleJobsheetScrolls = 0;
                lastJobsheetSig = null;
                Log.i(TAG, "Jobsheet bottom reached -> scrolling UP to verify missed/pending cards");
                prefs.appendLog("Verifying sheet (scroll up)...");
                UiNodeHelper.swipeVertical(this, swipeX, swipeYUpStart, swipeYUpEnd, swipeDur);
                cooldown(prefs.isTurboMode() ? 820L : 960L);
                updateOverlayLabels("Verifying up...");
                return;
            }
            if (!currentSheetId.isEmpty()) {
                prefs.markSheetCompleted(mode, currentSheetId);
            }
            prefs.appendLog("Sheet finished: " + (currentSheetId.isEmpty() ? "Current" : currentSheetId));
            Log.i(TAG, "Jobsheet finished (down+up verified), enteredFromRunsheets=" + enteredFromRunsheets);
            staleJobsheetScrolls = 0;
            lastJobsheetSig = null;
            jobsheetScrollingUp = false;

            if (prefs.isMultiSheetEnabled() && enteredFromRunsheets) {
                currentSheetId = "";
                expandedRunsheetsOnce = false;
                emptyRunsheetTicks = 0;
                List<AccessibilityNodeInfo> curNodes = new ArrayList<>();
                UiNodeHelper.collectAllNodes(root, curNodes);
                navigateBackInEkart(curNodes);
                cooldown(450L);
                updateOverlayLabels("Back to Runsheets...");
            } else {
                stopAutomation("Sheet Done!");
            }
            return;
        }

        if (staleJobsheetScrolls == 2 && scrollView != null) {
            boolean actScroll = scrollView.performAction(jobsheetScrollingUp
                    ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            Log.i(TAG, "Jobsheet fallback ACTION_SCROLL (" + (jobsheetScrollingUp ? "UP" : "DOWN") + ")=" + actScroll);
            if (actScroll) {
                cooldown(prefs.isTurboMode() ? 480L : 600L);
                updateOverlayLabels(jobsheetScrollingUp ? "Verifying up..." : "Scrolling smoothly...");
                return;
            }
        }

        Log.i(TAG, "Scrolling Jobsheet " + (jobsheetScrollingUp ? "UP" : "DOWN")
                + " y=" + (jobsheetScrollingUp ? swipeYUpStart + "->" + swipeYUpEnd : swipeYDownStart + "->" + swipeYDownEnd)
                + " stale=" + staleJobsheetScrolls + " cards=" + cards.size());
        if (jobsheetScrollingUp) {
            UiNodeHelper.swipeVertical(this, swipeX, swipeYUpStart, swipeYUpEnd, swipeDur);
            cooldown(prefs.isTurboMode() ? 820L : 960L);
            updateOverlayLabels("Verifying up...");
        } else {
            UiNodeHelper.swipeVertical(this, swipeX, swipeYDownStart, swipeYDownEnd, swipeDur);
            cooldown(prefs.isTurboMode() ? 820L : 960L);
            updateOverlayLabels("Scrolling smoothly...");
        }
    }

    private void handleRunsheetsScreen(AccessibilityNodeInfo root) {
        String mode = prefs.getMode();
        if (!prefs.isMultiSheetEnabled() && sheetsProcessedThisRun >= 1) {
            stopAutomation("Done (Single Sheet)");
            return;
        }

        DisplayMetrics dm = getResources().getDisplayMetrics();
        int screenW = dm.widthPixels;
        int screenH = dm.heightPixels;

        List<UiNodeHelper.RunsheetCard> sheets = UiNodeHelper.extractRunsheetCards(root);
        Log.i(TAG, "Runsheets: cards=" + sheets.size() + " expandedOnce=" + expandedRunsheetsOnce
                + " emptyTicks=" + emptyRunsheetTicks + " stale=" + staleRunsheetScrolls);
        if (sheets.isEmpty()) {
            List<AccessibilityNodeInfo> allNodes = new ArrayList<>();
            UiNodeHelper.collectAllNodes(root, allNodes);
            if (!expandedRunsheetsOnce) {
                AccessibilityNodeInfo toggle = UiNodeHelper.findActiveRunsheetsToggle(allNodes);
                if (toggle != null) {
                    expandedRunsheetsOnce = true;
                    Log.i(TAG, "Expanding Active Runsheets/Picksheets");
                    UiNodeHelper.clickNodeOrGesture(this, toggle);
                    cooldown(500L);
                    updateOverlayLabels("Expanding sheets...");
                    return;
                }
            }
            emptyRunsheetTicks++;
            if (emptyRunsheetTicks < 6) {
                if (emptyRunsheetTicks == 3) {
                    UiNodeHelper.swipeVertical(this, screenW * 0.5f, screenH * 0.72f, screenH * 0.40f, 260L);
                }
                cooldown(450L);
                updateOverlayLabels("Loading sheets...");
                return;
            }
        } else {
            emptyRunsheetTicks = 0;
        }
        StringBuilder sigSb = new StringBuilder();
        UiNodeHelper.RunsheetCard nextSheet = null;

        for (UiNodeHelper.RunsheetCard sc : sheets) {
            sigSb.append(sc.sheetId).append("@").append(sc.continueBounds.top / 25).append(";");
            boolean eligible = prefs.isRescheduleMode() || sc.pendingCount != 0;
            if (nextSheet == null && eligible && !prefs.isSheetCompleted(mode, sc.sheetId)
                    && prefs.matchesSheetFilter(sc.sheetId)) {
                nextSheet = sc;
            }
        }

        if (nextSheet != null) {
            currentSheetId = nextSheet.sheetId;
            sheetsProcessedThisRun++;
            enteredFromRunsheets = true;
            staleRunsheetScrolls = 0;
            lastRunsheetSig = null;
            runsheetScrollingUp = false;
            emptyRunsheetTicks = 0;
            staleJobsheetScrolls = 0;
            lastJobsheetSig = null;
            jobsheetScrollingUp = false;
            prefs.appendLog("Open Sheet " + nextSheet.sheetId + " (Pending: " + nextSheet.pendingCount + ")");
            Log.i(TAG, "Opening Runsheet " + nextSheet.sheetId);
            UiNodeHelper.clickNodeOrGesture(this, nextSheet.continueNode);
            cooldown(prefs.isTurboMode() ? 420L : 550L);
            updateOverlayLabels("Sheet " + nextSheet.sheetId);
            return;
        }

        String sig = sigSb.toString();
        if (sig.equals(lastRunsheetSig)) {
            staleRunsheetScrolls++;
        } else {
            staleRunsheetScrolls = 0;
            lastRunsheetSig = sig;
        }

        if (staleRunsheetScrolls >= 3) {
            if (!runsheetScrollingUp) {
                runsheetScrollingUp = true;
                staleRunsheetScrolls = 0;
                lastRunsheetSig = null;
                Log.i(TAG, "Runsheets bottom reached -> scrolling UP to verify");
                UiNodeHelper.swipeVertical(
                        this,
                        screenW * 0.5f,
                        screenH * 0.38f,
                        screenH * 0.76f,
                        280L
                );
                cooldown(420L);
                updateOverlayLabels("Verifying sheets up...");
                return;
            }
            runsheetScrollingUp = false;
            stopAutomation("All Sheets Complete!");
            return;
        }

        if (runsheetScrollingUp) {
            UiNodeHelper.swipeVertical(
                    this,
                    screenW * 0.5f,
                    screenH * 0.38f,
                    screenH * 0.76f,
                    280L
            );
            cooldown(420L);
            updateOverlayLabels("Verifying sheets up...");
        } else {
            UiNodeHelper.swipeVertical(
                    this,
                    screenW * 0.5f,
                    screenH * 0.75f,
                    screenH * 0.35f,
                    240L
            );
            cooldown(380L);
            updateOverlayLabels("Checking sheets...");
        }
    }

    // ==================== FLOATING OVERLAY ====================

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void showOverlay() {
        if (overlayVisible && overlayView != null) {
            updateOverlayLabels(null);
            return;
        }

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);

        // --- Expanded HUD Panel ---
        expandedPanel = new LinearLayout(this);
        expandedPanel.setOrientation(LinearLayout.VERTICAL);
        expandedPanel.setPadding(dp(12), dp(10), dp(12), dp(12));

        overlayBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#F2101830"), Color.parseColor("#F2080D1B")});
        overlayBg.setCornerRadius(dp(22));
        overlayBg.setStroke(dp(1), Color.parseColor("#0EA5E9"));
        expandedPanel.setBackground(overlayBg);

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        ImageView hudLogo = new ImageView(this);
        hudLogo.setImageResource(R.drawable.app_logo);
        GradientDrawable clip = new GradientDrawable();
        clip.setCornerRadius(dp(6));
        hudLogo.setBackground(clip);
        hudLogo.setClipToOutline(true);
        LinearLayout.LayoutParams hlLp = new LinearLayout.LayoutParams(dp(20), dp(20));
        hlLp.setMargins(0, 0, dp(6), 0);
        hudLogo.setLayoutParams(hlLp);
        topRow.addView(hudLogo);

        modeLabel = new TextView(this);
        modeLabel.setTextColor(Color.parseColor("#93C5FD"));
        modeLabel.setTextSize(11.5f);
        modeLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        modeLabel.setPadding(0, 0, dp(8), 0);
        topRow.addView(modeLabel);

        switchModeBtn = createHudIconBtn("⇄", "#FCD34D");
        switchModeBtn.setOnClickListener(v -> {
            if (isAutoRunning) stopAutomation("Paused to switch");
            String next = prefs.isRescheduleMode()
                    ? PrefsStore.MODE_START_DELIVERY
                    : PrefsStore.MODE_RESCHEDULE;
            prefs.setMode(next);
            updateOverlayLabels("Switched");
        });
        topRow.addView(switchModeBtn);

        hudMicBtn = createHudIconBtn("🎙", "#38BDF8");
        hudMicBtn.setOnClickListener(v -> {
            LiveTalkManager live = LiveTalkManager.getShared(this);
            if (live.isActive()) {
                live.stop();
                updateOverlayLabels("Live Talk Stopped");
                return;
            }
            boolean hasMic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
            String key = prefs.getGeminiKey();
            if (hasMic && !key.isEmpty()) {
                live.start(key, VoiceToolExecutor.buildLiveContextSummary(this));
                updateOverlayLabels("Live AI Listening");
                return;
            }
            try {
                Intent i = new Intent(this, MainActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                i.putExtra("open_tab", 1);
                i.putExtra("auto_listen", true);
                startActivity(i);
            } catch (Exception ignored) {}
        });
        topRow.addView(hudMicBtn);

        Button minBtn = createHudIconBtn("—", "#94A3B8");
        minBtn.setOnClickListener(v -> {
            isMinimized = true;
            expandedPanel.setVisibility(View.GONE);
            miniBubble.setVisibility(View.VISIBLE);
            updateOverlayLabels(null);
        });
        topRow.addView(minBtn);

        Button closeBtn = createHudIconBtn("✕", "#CBD5E1");
        closeBtn.setOnClickListener(v -> {
            stopAutomation("HUD closed");
            hideOverlay();
        });
        topRow.addView(closeBtn);

        Button powerBtn = createHudIconBtn("⏻", "#F87171");
        powerBtn.setOnClickListener(v -> sleepService());
        topRow.addView(powerBtn);
        expandedPanel.addView(topRow);

        statusLabel = new TextView(this);
        statusLabel.setText("● Ready");
        statusLabel.setTextColor(Color.WHITE);
        statusLabel.setTextSize(11.5f);
        statusLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        statusLabel.setPadding(0, dp(6), 0, dp(2));
        expandedPanel.addView(statusLabel);

        statsLabel = new TextView(this);
        statsLabel.setTextColor(Color.parseColor("#94A3B8"));
        statsLabel.setTextSize(10.5f);
        statsLabel.setPadding(0, 0, 0, dp(8));
        expandedPanel.addView(statsLabel);

        toggleRunBtn = new Button(this);
        toggleRunBtn.setTextSize(11.5f);
        toggleRunBtn.setTextColor(Color.WHITE);
        toggleRunBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        toggleRunBtn.setAllCaps(false);
        toggleRunBtn.setPadding(dp(14), dp(7), dp(14), dp(7));
        toggleRunBtn.setMinHeight(0);
        toggleRunBtn.setMinimumHeight(0);
        toggleRunBtn.setOnClickListener(v -> {
            if (isAutoRunning) {
                stopAutomation("Paused");
            } else {
                startAutomation();
            }
        });
        expandedPanel.addView(toggleRunBtn);
        container.addView(expandedPanel);

        // --- Minimized Pill Bubble ---
        miniBubble = new LinearLayout(this);
        miniBubble.setOrientation(LinearLayout.HORIZONTAL);
        miniBubble.setGravity(Gravity.CENTER_VERTICAL);
        miniBubble.setPadding(dp(10), dp(7), dp(12), dp(7));
        GradientDrawable miniBg = new GradientDrawable();
        miniBg.setColor(Color.parseColor("#F2090F22"));
        miniBg.setCornerRadius(dp(24));
        miniBg.setStroke(dp(1), Color.parseColor("#0EA5E9"));
        miniBubble.setBackground(miniBg);
        miniBubble.setVisibility(View.GONE);

        ImageView miniLogo = new ImageView(this);
        miniLogo.setImageResource(R.drawable.app_logo);
        GradientDrawable mClip = new GradientDrawable();
        mClip.setCornerRadius(dp(10));
        miniLogo.setBackground(mClip);
        miniLogo.setClipToOutline(true);
        LinearLayout.LayoutParams mlLp = new LinearLayout.LayoutParams(dp(22), dp(22));
        mlLp.setMargins(0, 0, dp(6), 0);
        miniLogo.setLayoutParams(mlLp);
        miniBubble.addView(miniLogo);

        miniLabel = new TextView(this);
        miniLabel.setTextColor(Color.WHITE);
        miniLabel.setTextSize(11.5f);
        miniLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        miniBubble.addView(miniLabel);
        miniBubble.setOnClickListener(v -> {
            isMinimized = false;
            miniBubble.setVisibility(View.GONE);
            expandedPanel.setVisibility(View.VISIBLE);
            updateOverlayLabels(null);
        });
        container.addView(miniBubble);

        overlayParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
        );
        overlayParams.gravity = Gravity.TOP | Gravity.END;
        overlayParams.x = dp(8);
        overlayParams.y = dp(48);

        View.OnTouchListener dragListener = new View.OnTouchListener() {
            private int startX, startY;
            private float touchX, touchY;
            private boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = overlayParams.x;
                        startY = overlayParams.y;
                        touchX = event.getRawX();
                        touchY = event.getRawY();
                        moved = false;
                        return v != miniBubble;
                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - touchX;
                        float dy = event.getRawY() - touchY;
                        if (Math.abs(dx) > 8 || Math.abs(dy) > 8) moved = true;
                        overlayParams.x = startX - (int) dx;
                        overlayParams.y = startY + (int) dy;
                        try {
                            if (overlayVisible && overlayView != null) {
                                windowManager.updateViewLayout(overlayView, overlayParams);
                            }
                        } catch (Exception ignored) {}
                        return moved;
                }
                return false;
            }
        };
        expandedPanel.setOnTouchListener(dragListener);
        miniBubble.setOnTouchListener(dragListener);

        overlayView = container;
        try {
            windowManager.addView(overlayView, overlayParams);
            overlayVisible = true;
            isMinimized = false;
            updateOverlayLabels("Ready");
        } catch (Exception e) {
            Log.e(TAG, "showOverlay addView failed (retrying)", e);
            overlayView = null;
            overlayVisible = false;
            handler.postDelayed(() -> {
                if (instance == this && !overlayVisible && !prefs.isServiceSleeping()) {
                    try {
                        windowManager.addView(container, overlayParams);
                        overlayView = container;
                        overlayVisible = true;
                        isMinimized = false;
                        updateOverlayLabels("Ready");
                    } catch (Exception ignored) {}
                }
            }, 600L);
        }
    }

    private Button createHudIconBtn(String txt, String colorHex) {
        Button b = new Button(this);
        b.setText(txt);
        b.setTextColor(Color.parseColor(colorHex));
        b.setTextSize(12f);
        b.setPadding(dp(6), dp(2), dp(6), dp(2));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setBackgroundColor(Color.TRANSPARENT);
        return b;
    }

    private void hideOverlay() {
        clearHighlightOverlay();
        if (overlayVisible && overlayView != null) {
            try {
                windowManager.removeView(overlayView);
            } catch (Exception ignored) {}
            overlayView = null;
            overlayVisible = false;
        }
    }

    private void updateOverlayLabels(String statusText) {
        if (!overlayVisible || overlayView == null) return;
        boolean resched = prefs.isRescheduleMode();
        if (overlayBg != null) {
            overlayBg.setStroke(dp(1), Color.parseColor(resched ? "#EA580C" : "#2563EB"));
        }
        if (modeLabel != null) {
            modeLabel.setText(resched ? "Reschedule" : "Start Delivery");
            modeLabel.setTextColor(Color.parseColor(resched ? "#FDBA74" : "#93C5FD"));
        }
        if (statusText != null && statusLabel != null) {
            String dot = isAutoRunning ? "● " : "○ ";
            statusLabel.setText(dot + statusText);
            statusLabel.setTextColor(Color.parseColor(isAutoRunning ? "#34D399" : "#F8FAFC"));
        }
        if (statsLabel != null) {
            String sheetPart = currentSheetId.isEmpty() ? "" : ("Sheet #" + currentSheetId + "\n");
            String area = prefs.getAreaFilter();
            String areaPart = area.isEmpty() ? "" : ("Area: " + (area.length() > 16 ? area.substring(0, 16) + "…" : area) + "\n");
            statsLabel.setText(sheetPart + areaPart + "Done " + prefs.getClickedCount()
                    + " · Old " + prefs.getAlreadyCount()
                    + " · Skip " + prefs.getSkippedCount());
        }
        if (miniLabel != null) {
            boolean liveOn = LiveTalkManager.getShared(this).isActive();
            miniLabel.setText((liveOn ? "🔴 " : (isAutoRunning ? "▶ " : "⏸ ")) + prefs.getClickedCount());
        }
        if (hudMicBtn != null) {
            boolean liveOn = LiveTalkManager.getShared(this).isActive();
            hudMicBtn.setText(liveOn ? "🔴" : "🎙");
            hudMicBtn.setTextColor(Color.parseColor(liveOn ? "#F87171" : "#38BDF8"));
        }
        if (toggleRunBtn != null) {
            GradientDrawable btnBg;
            if (isAutoRunning) {
                toggleRunBtn.setText("⏸  PAUSE");
                btnBg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[]{Color.parseColor("#DC2626"), Color.parseColor("#B91C1C")});
            } else {
                toggleRunBtn.setText("▶  START");
                btnBg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[]{Color.parseColor("#16A34A"), Color.parseColor("#15803D")});
            }
            btnBg.setCornerRadius(dp(12));
            toggleRunBtn.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), btnBg, null));
        }
    }

    // ==================== VISUAL HIGHLIGHT OVERLAY (NON-TOUCHABLE POINTERS) ====================

    private void showHighlightOverlay(List<UiNodeHelper.RowScanItem> items) {
        clearHighlightOverlay();
        if (items == null || items.isEmpty() || windowManager == null) return;
        try {
            highlightView = new HighlightOverlayView(this, items);
            int flags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    flags,
                    PixelFormat.TRANSLUCENT
            );
            if (Build.VERSION.SDK_INT >= 28) {
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            windowManager.addView(highlightView, lp);
            highlightVisible = true;
            handler.removeCallbacks(autoClearHighlights);
            handler.postDelayed(autoClearHighlights, 28000L);
        } catch (Exception e) {
            Log.e(TAG, "showHighlightOverlay failed", e);
            highlightView = null;
            highlightVisible = false;
        }
    }

    private void clearHighlightOverlay() {
        handler.removeCallbacks(autoClearHighlights);
        if (highlightVisible && highlightView != null && windowManager != null) {
            try {
                windowManager.removeView(highlightView);
            } catch (Exception ignored) {}
        }
        highlightView = null;
        highlightVisible = false;
    }

    private static class HighlightOverlayView extends View {
        private final List<UiNodeHelper.RowScanItem> items;
        private final Paint rowFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rowStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint amtStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint idStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgeFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float d;

        HighlightOverlayView(Context ctx, List<UiNodeHelper.RowScanItem> items) {
            super(ctx);
            this.items = items;
            this.d = ctx.getResources().getDisplayMetrics().density;

            rowFillPaint.setStyle(Paint.Style.FILL);
            rowFillPaint.setColor(Color.parseColor("#2438BDF8"));

            rowStrokePaint.setStyle(Paint.Style.STROKE);
            rowStrokePaint.setStrokeWidth(2.6f * d);
            rowStrokePaint.setColor(Color.parseColor("#38BDF8"));

            amtStrokePaint.setStyle(Paint.Style.STROKE);
            amtStrokePaint.setStrokeWidth(3.2f * d);
            amtStrokePaint.setColor(Color.parseColor("#FBBF24"));

            idStrokePaint.setStyle(Paint.Style.STROKE);
            idStrokePaint.setStrokeWidth(3.0f * d);
            idStrokePaint.setColor(Color.parseColor("#C084FC"));

            badgeFillPaint.setStyle(Paint.Style.FILL);
            badgeTextPaint.setColor(Color.parseColor("#070B16"));
            badgeTextPaint.setTextSize(11f * d);
            badgeTextPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (items == null || items.isEmpty()) return;
            int[] loc = new int[2];
            getLocationOnScreen(loc);
            float offX = loc[0];
            float offY = loc[1];

            for (int i = 0; i < items.size(); i++) {
                UiNodeHelper.RowScanItem it = items.get(i);
                if (it.rowBounds != null && !it.rowBounds.isEmpty()) {
                    RectF rf = new RectF(
                            it.rowBounds.left - offX - 4 * d,
                            it.rowBounds.top - offY - 3 * d,
                            it.rowBounds.right - offX + 4 * d,
                            it.rowBounds.bottom - offY + 3 * d
                    );
                    canvas.drawRoundRect(rf, 12 * d, 12 * d, rowFillPaint);
                    canvas.drawRoundRect(rf, 12 * d, 12 * d, rowStrokePaint);
                }
                if (it.amountBounds != null && !it.amountBounds.isEmpty()) {
                    RectF af = new RectF(
                            it.amountBounds.left - offX - 5 * d,
                            it.amountBounds.top - offY - 3 * d,
                            it.amountBounds.right - offX + 5 * d,
                            it.amountBounds.bottom - offY + 3 * d
                    );
                    canvas.drawRoundRect(af, 8 * d, 8 * d, amtStrokePaint);
                    String lbl = "₹" + (it.amount != null
                            ? (it.amount == Math.floor(it.amount)
                                ? String.valueOf(it.amount.longValue())
                                : String.format(Locale.US, "%.2f", it.amount))
                            : "");
                    drawTag(canvas, lbl, af.left, af.top - 4 * d, "#FBBF24");
                }
                if (it.idBounds != null && !it.idBounds.isEmpty()) {
                    RectF idf = new RectF(
                            it.idBounds.left - offX - 5 * d,
                            it.idBounds.top - offY - 3 * d,
                            it.idBounds.right - offX + 5 * d,
                            it.idBounds.bottom - offY + 3 * d
                    );
                    canvas.drawRoundRect(idf, 8 * d, 8 * d, idStrokePaint);
                    drawTag(canvas, "ID: " + it.txnId, idf.left, idf.bottom + 15 * d, "#C084FC");
                } else if (it.rowBounds != null && !it.rowBounds.isEmpty() && it.amount != null) {
                    String badge = "#" + (i + 1) + (it.txnId.isEmpty() ? "" : (" · ID: " + it.txnId));
                    drawTag(canvas, badge, it.rowBounds.left - offX + 6 * d, it.rowBounds.top - offY + 13 * d, "#38BDF8");
                }
            }
        }

        private void drawTag(Canvas c, String text, float x, float baselineY, String bgHex) {
            if (text == null || text.isEmpty()) return;
            float w = badgeTextPaint.measureText(text) + 10 * d;
            float h = 15 * d;
            float left = Math.max(4 * d, Math.min(getWidth() - w - 4 * d, x));
            float top = Math.max(4 * d, baselineY - h + 3 * d);
            badgeFillPaint.setColor(Color.parseColor(bgHex));
            c.drawRoundRect(new RectF(left, top, left + w, top + h), 6 * d, 6 * d, badgeFillPaint);
            c.drawText(text, left + 5 * d, top + h - 4 * d, badgeTextPaint);
        }
    }
}
