package com.ekartauto.helper;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fast AccessibilityNodeInfo inspection and gesture helpers for Ekart UI.
 */
public class UiNodeHelper {
    private static final Pattern RUNSHEET_ID_RE = Pattern.compile("Runsheet\\s*-\\s*(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PENDING_COUNT_RE = Pattern.compile("^(\\d+)$");
    private static final Pattern RESCHED_DATE_RE = Pattern.compile(
            "\\b(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\\b.*\\b\\d{1,2}\\b"
                    + "|\\b(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun)\\b.*\\b\\d{1,2}\\b",
            Pattern.CASE_INSENSITIVE);

    public static class CustomerCard {
        public final AccessibilityNodeInfo node;
        public final String rawDesc;
        public final String stableKey;
        public final String shortName;
        public final boolean isRfr;
        public final boolean isCompleted;
        public final Rect bounds;

        public CustomerCard(AccessibilityNodeInfo node, String rawDesc, String stableKey,
                            String shortName, boolean isRfr, boolean isCompleted, Rect bounds) {
            this.node = node;
            this.rawDesc = rawDesc;
            this.stableKey = stableKey;
            this.shortName = shortName;
            this.isRfr = isRfr;
            this.isCompleted = isCompleted;
            this.bounds = bounds;
        }
    }

    public static class RunsheetCard {
        public final String sheetId;
        public final int pendingCount;
        public final AccessibilityNodeInfo continueNode;
        public final Rect continueBounds;

        public RunsheetCard(String sheetId, int pendingCount,
                            AccessibilityNodeInfo continueNode, Rect continueBounds) {
            this.sheetId = sheetId;
            this.pendingCount = pendingCount;
            this.continueNode = continueNode;
            this.continueBounds = continueBounds;
        }
    }

    public static void collectAllNodes(AccessibilityNodeInfo root, List<AccessibilityNodeInfo> out) {
        if (root == null) return;
        out.add(root);
        int count = root.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = root.getChild(i);
            if (child != null) {
                collectAllNodes(child, out);
            }
        }
    }

    public static Set<String> collectTexts(List<AccessibilityNodeInfo> nodes) {
        Set<String> set = new HashSet<>();
        for (AccessibilityNodeInfo n : nodes) {
            CharSequence t = n.getText();
            if (t != null && t.length() > 0) {
                set.add(t.toString().trim());
            }
            CharSequence d = n.getContentDescription();
            if (d != null && d.length() > 0 && d.length() < 60) {
                set.add(d.toString().trim());
            }
        }
        return set;
    }

    public static String str(CharSequence cs) {
        return cs == null ? "" : cs.toString().trim();
    }

    public static AccessibilityNodeInfo findByExactText(List<AccessibilityNodeInfo> nodes, String text) {
        for (AccessibilityNodeInfo n : nodes) {
            if (text.equals(str(n.getText()))) return n;
        }
        return null;
    }

    public static AccessibilityNodeInfo findByDesc(List<AccessibilityNodeInfo> nodes, String desc) {
        for (AccessibilityNodeInfo n : nodes) {
            if (desc.equals(str(n.getContentDescription()))) return n;
        }
        return null;
    }

    public static AccessibilityNodeInfo findByViewIdSuffix(List<AccessibilityNodeInfo> nodes, String suffix) {
        for (AccessibilityNodeInfo n : nodes) {
            String rid = n.getViewIdResourceName();
            if (rid != null && (rid.equals(suffix) || rid.endsWith(":id/" + suffix))) {
                return n;
            }
        }
        return null;
    }

    public static List<AccessibilityNodeInfo> findAllByViewIdSuffix(List<AccessibilityNodeInfo> nodes, String suffix) {
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        for (AccessibilityNodeInfo n : nodes) {
            String rid = n.getViewIdResourceName();
            if (rid != null && (rid.equals(suffix) || rid.endsWith(":id/" + suffix))) {
                out.add(n);
            }
        }
        return out;
    }

    public static AccessibilityNodeInfo findClickableParent(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = node;
        for (int depth = 0; depth < 6 && cur != null; depth++) {
            if (cur.isClickable()) return cur;
            cur = cur.getParent();
        }
        return null;
    }

    /**
     * Finds the Start delivery / Start delivery attempt clickable container on Shipments screen.
     */
    public static AccessibilityNodeInfo findStartDeliveryButton(List<AccessibilityNodeInfo> nodes) {
        for (AccessibilityNodeInfo n : nodes) {
            String t = str(n.getText());
            if (t.startsWith("Start delivery")) {
                AccessibilityNodeInfo p = findClickableParent(n);
                return p != null ? p : n;
            }
        }
        return null;
    }

    /**
     * Checks whether a specific shipment X button on Shipments detail screen already has a
     * "Request for reschedule" / "Rescheduled" / "Completed" / "Delivered" status label below it.
     */
    public static boolean isShipmentAlreadyRescheduledOrDone(List<AccessibilityNodeInfo> nodes, AccessibilityNodeInfo xBtn) {
        if (xBtn == null) return false;
        Rect xb = new Rect();
        xBtn.getBoundsInScreen(xb);
        Rect tb = new Rect();
        for (AccessibilityNodeInfo n : nodes) {
            String t = str(n.getText()).toLowerCase(Locale.US);
            if (t.isEmpty()) continue;
            if (t.equals("request for reschedule") || t.contains("rescheduled")
                    || t.contains("shipment has been returned") || t.equals("delivered")
                    || t.equals("completed") || t.equals("cancelled")) {
                n.getBoundsInScreen(tb);
                if (tb.top >= xb.top - 40 && tb.top <= xb.bottom + 260) {
                    return true;
                }
            }
        }
        return false;
    }

    public static String getDetailCustomerName(List<AccessibilityNodeInfo> nodes) {
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : nodes) {
            String cls = str(n.getClassName());
            if (!cls.endsWith("TextView")) continue;
            String t = str(n.getText());
            if (t.isEmpty() || "Shipments".equals(t) || "SOS".equals(t) || "⋮".equals(t)) continue;
            n.getBoundsInScreen(r);
            if (r.top >= 200 && r.top <= 520) {
                return t;
            }
        }
        return "Customer";
    }

    public static boolean hasLocationBlock(Set<String> texts) {
        for (String t : texts) {
            String low = t.toLowerCase(Locale.US);
            if (low.contains("far from") || low.contains("you seem away")
                    || low.contains("meters away") || low.contains("blocking action")
                    || low.contains("away from customer")) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasErrorText(Set<String> texts) {
        // Normal Consent "No Response Received" modal says "Please wait for customer's response and try again"
        if (texts.contains("No Response Received") || texts.contains("No response received yet")) {
            return false;
        }
        for (String t : texts) {
            String low = t.toLowerCase(Locale.US);
            if (low.contains("customer's response") || low.contains("customer’s response")) {
                return false;
            }
        }
        for (String t : texts) {
            String low = t.toLowerCase(Locale.US);
            if (low.contains("something went wrong") || low.contains("unable to")
                    || low.contains("try again") || low.contains("failed to")
                    || low.contains("network error") || low.contains("not allowed")) {
                return true;
            }
        }
        return false;
    }

    public static boolean isLoading(Set<String> texts) {
        return texts.contains("Please wait...");
    }

    public static boolean isRunsheetsScreen(Set<String> texts) {
        if (texts.contains("Jobsheet") || texts.contains("Pending Shipments") || texts.contains("Shipments")) {
            return false;
        }
        if (texts.contains("Runsheets")) return true;
        for (String t : texts) {
            if (t.startsWith("Active Runsheets") || t.startsWith("Picksheets")) {
                return true;
            }
            if (RUNSHEET_ID_RE.matcher(t).find() && texts.contains("CONTINUE")) {
                return true;
            }
        }
        return false;
    }

    public static AccessibilityNodeInfo findActiveRunsheetsToggle(List<AccessibilityNodeInfo> nodes) {
        for (AccessibilityNodeInfo n : nodes) {
            String t = str(n.getText());
            String d = str(n.getContentDescription());
            if (t.startsWith("Active Runsheets") || d.startsWith("Active Runsheets")) {
                AccessibilityNodeInfo p = findClickableParent(n);
                return p != null ? p : n;
            }
        }
        return null;
    }

    public static boolean isJobsheetScreen(Set<String> texts) {
        return texts.contains("Jobsheet") && texts.contains("Pending Shipments");
    }

    public static boolean isShipmentsDetailScreen(Set<String> texts) {
        if (!texts.contains("Shipments")) return false;
        if (texts.contains("Reject All")) return true;
        for (String t : texts) {
            if (t.startsWith("Call 1") || t.startsWith("Start delivery")) return true;
        }
        return false;
    }

    public static boolean isRescheduleDateScreen(Set<String> texts) {
        return texts.contains("Reschedule");
    }

    public static boolean isConsentScreen(Set<String> texts) {
        return texts.contains("Consent") || texts.contains("Verify Response");
    }

    /**
     * Collects selectable date tiles inside the Reschedule date modal (scoped to the modal
     * container so underlying Shipments window nodes are never matched by mistake).
     */
    public static List<AccessibilityNodeInfo> findRescheduleDateNodes(List<AccessibilityNodeInfo> nodes, int screenH) {
        List<AccessibilityNodeInfo> searchScope = nodes;
        AccessibilityNodeInfo anchor = findByViewIdSuffix(nodes, "l10n_Set-modal-action");
        if (anchor == null) anchor = findByExactText(nodes, "Reschedule");
        if (anchor != null) {
            AccessibilityNodeInfo cur = anchor;
            AccessibilityNodeInfo modalRoot = null;
            for (int up = 0; up < 5 && cur != null; up++) {
                String cls = str(cur.getClassName());
                if (cls.endsWith("ScrollView")) {
                    modalRoot = cur;
                    break;
                }
                List<AccessibilityNodeInfo> sub = new ArrayList<>();
                collectAllNodes(cur, sub);
                Set<String> subTexts = collectTexts(sub);
                if (subTexts.contains("Reschedule") && (subTexts.contains("Set") || subTexts.contains("Cancel"))) {
                    modalRoot = cur;
                    break;
                }
                cur = cur.getParent();
            }
            if (modalRoot != null) {
                List<AccessibilityNodeInfo> scoped = new ArrayList<>();
                collectAllNodes(modalRoot, scoped);
                if (!scoped.isEmpty()) searchScope = scoped;
            }
        }

        List<AccessibilityNodeInfo> out = new ArrayList<>();
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : searchScope) {
            if (!n.isClickable() || !n.isEnabled()) continue;
            String rid = str(n.getViewIdResourceName());
            if (rid.contains("modal-action")) continue;
            String desc = str(n.getContentDescription());
            boolean matchesDate = !desc.isEmpty() && RESCHED_DATE_RE.matcher(desc).find();
            if (!matchesDate && n.getChildCount() > 0 && n.getChildCount() <= 6) {
                StringBuilder childJoined = new StringBuilder();
                for (int c = 0; c < n.getChildCount(); c++) {
                    AccessibilityNodeInfo ch = n.getChild(c);
                    if (ch == null) continue;
                    String ct = str(ch.getText());
                    if (!ct.isEmpty()) childJoined.append(ct).append(' ');
                }
                matchesDate = RESCHED_DATE_RE.matcher(childJoined.toString().trim()).find();
            }
            if (!matchesDate) continue;
            n.getBoundsInScreen(r);
            if (r.width() > 40 && r.height() > 40 && r.bottom > 0 && r.top < screenH) {
                out.add(n);
            }
        }
        return out;
    }

    /**
     * Picks the first selectable date tile inside the Reschedule date modal.
     */
    public static AccessibilityNodeInfo findRescheduleDateNode(List<AccessibilityNodeInfo> nodes, int screenH) {
        List<AccessibilityNodeInfo> list = findRescheduleDateNodes(nodes, screenH);
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * Extracts visible Runsheet cards and their CONTINUE button + Pending count.
     */
    public static List<RunsheetCard> extractRunsheetCards(AccessibilityNodeInfo root) {
        List<RunsheetCard> result = new ArrayList<>();
        if (root == null) return result;
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        collectAllNodes(root, all);

        List<AccessibilityNodeInfo> sheetTitleNodes = new ArrayList<>();
        for (AccessibilityNodeInfo n : all) {
            String t = str(n.getText());
            if (RUNSHEET_ID_RE.matcher(t).find()) {
                sheetTitleNodes.add(n);
            }
        }

        for (AccessibilityNodeInfo titleNode : sheetTitleNodes) {
            Matcher m = RUNSHEET_ID_RE.matcher(str(titleNode.getText()));
            if (!m.find()) continue;
            String sheetId = m.group(1);

            AccessibilityNodeInfo card = titleNode;
            AccessibilityNodeInfo continueBtn = null;
            int pendingCount = -1;

            for (int up = 0; up < 6 && card != null; up++) {
                List<AccessibilityNodeInfo> sub = new ArrayList<>();
                collectAllNodes(card, sub);

                for (int i = 0; i < sub.size(); i++) {
                    AccessibilityNodeInfo sn = sub.get(i);
                    String st = str(sn.getText());
                    String sd = str(sn.getContentDescription());
                    if ("CONTINUE".equals(st) || "CONTINUE".equals(sd)) {
                        AccessibilityNodeInfo cp = findClickableParent(sn);
                        continueBtn = cp != null ? cp : sn;
                    }
                    if ("Pending".equals(st)) {
                        AccessibilityNodeInfo pGroup = sn.getParent();
                        if (pGroup != null) {
                            for (int c = 0; c < pGroup.getChildCount(); c++) {
                                AccessibilityNodeInfo sib = pGroup.getChild(c);
                                if (sib == null) continue;
                                String sibTxt = str(sib.getText());
                                if (PENDING_COUNT_RE.matcher(sibTxt).matches()) {
                                    try {
                                        pendingCount = Integer.parseInt(sibTxt);
                                    } catch (NumberFormatException ignored) {}
                                    break;
                                }
                            }
                        }
                        if (pendingCount < 0 && i > 0) {
                            String prevText = str(sub.get(i - 1).getText());
                            if (PENDING_COUNT_RE.matcher(prevText).matches()) {
                                try {
                                    pendingCount = Integer.parseInt(prevText);
                                } catch (NumberFormatException ignored) {}
                            }
                        }
                    }
                }
                if (continueBtn != null || pendingCount >= 0) {
                    int titleMatches = 0;
                    for (AccessibilityNodeInfo sn : sub) {
                        if (RUNSHEET_ID_RE.matcher(str(sn.getText())).find()) titleMatches++;
                    }
                    if (titleMatches <= 1 && continueBtn != null) {
                        break;
                    }
                    if (titleMatches > 1) {
                        continueBtn = null;
                        break;
                    }
                }
                card = card.getParent();
            }

            if (continueBtn != null) {
                Rect b = new Rect();
                continueBtn.getBoundsInScreen(b);
                result.add(new RunsheetCard(sheetId, pendingCount, continueBtn, b));
            }
        }
        return result;
    }

    public static AccessibilityNodeInfo findMainScrollView(AccessibilityNodeInfo root, int screenHeight) {
        if (root == null) return null;
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        collectAllNodes(root, all);
        Rect r = new Rect();
        AccessibilityNodeInfo best = null;
        int bestHeight = 0;
        for (AccessibilityNodeInfo n : all) {
            String cls = str(n.getClassName());
            if (!cls.endsWith("ScrollView") && !cls.endsWith("RecyclerView")) continue;
            n.getBoundsInScreen(r);
            int h = r.height();
            if (r.width() >= 600 && h >= screenHeight / 3 && h > bestHeight) {
                best = n;
                bestHeight = h;
            }
        }
        return best;
    }

    public static List<CustomerCard> extractCustomerCards(AccessibilityNodeInfo root, int screenWidth, int screenHeight) {
        List<CustomerCard> cards = new ArrayList<>();
        AccessibilityNodeInfo scroll = findMainScrollView(root, screenHeight);
        if (scroll == null) return cards;

        Rect sb = new Rect();
        scroll.getBoundsInScreen(sb);
        int topY = sb.top;
        // Stay cleanly above bottom floating "+ Flyer/UID" and "+ Shipment" buttons
        int botY = sb.bottom - 110;

        List<AccessibilityNodeInfo> sub = new ArrayList<>();
        collectAllNodes(scroll, sub);
        Rect r = new Rect();
        int minCardWidth = (int) (screenWidth * 0.72f);

        for (AccessibilityNodeInfo n : sub) {
            if (!n.isClickable()) continue;
            String desc = str(n.getContentDescription());
            if (desc.isEmpty()) continue;
            n.getBoundsInScreen(r);
            if (r.width() < minCardWidth) continue;

            int visTop = Math.max(r.top, topY);
            int visBot = Math.min(r.bottom, botY);
            if (visBot - visTop < 110) continue;

            boolean isRfr = desc.startsWith("RFR,") || desc.contains(", RFR,");
            String descUpper = desc.toUpperCase(Locale.US);
            boolean isCompleted = descUpper.startsWith("COMPLETED,") || descUpper.contains(", COMPLETED,")
                    || descUpper.startsWith("DELIVERED,") || descUpper.contains(", DELIVERED,")
                    || descUpper.startsWith("RESCHEDULED,") || descUpper.contains(", RESCHEDULED,");
            String shortName = extractShortName(desc);
            String stableKey = normalizeCardSignature(desc);
            cards.add(new CustomerCard(n, desc, stableKey, shortName, isRfr, isCompleted, new Rect(r.left, visTop, r.right, visBot)));
        }
        return cards;
    }

    public static String extractShortName(String desc) {
        String[] parts = desc.split(",");
        for (String raw : parts) {
            String p = raw.trim();
            if (p.isEmpty()) continue;
            if ("I'm Available".equals(p) || "Priority".equals(p)
                    || "FAILED".equals(p) || "RFR".equals(p) || "COMPLETED".equals(p)
                    || p.startsWith("(")) {
                continue;
            }
            return p;
        }
        return desc.length() > 28 ? desc.substring(0, 28) : desc;
    }

    public static String normalizeCardSignature(String desc) {
        String[] parts = desc.split(",");
        List<String> kept = new ArrayList<>();
        for (String raw : parts) {
            String p = raw.trim();
            if (p.isEmpty()) continue;
            if ("I'm Available".equals(p) || "Priority".equals(p)
                    || "FAILED".equals(p) || "RFR".equals(p)
                    || p.startsWith("(") || p.matches("\\d+")
                    || p.startsWith("Delivery -") || p.startsWith("Replacement -")
                    || p.startsWith("Pickup -")) {
                continue;
            }
            kept.add(p.toLowerCase(Locale.US));
            if (kept.size() >= 3) break;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < kept.size(); i++) {
            if (i > 0) sb.append('|');
            sb.append(kept.get(i));
        }
        return sb.length() > 0 ? sb.toString() : desc.toLowerCase(Locale.US);
    }

    public static AccessibilityNodeInfo findHeaderBackButton(List<AccessibilityNodeInfo> nodes, int screenH) {
        Rect r = new Rect();
        int minTop = (int) (screenH * 0.03f);
        int maxBot = (int) (screenH * 0.13f);
        for (AccessibilityNodeInfo n : nodes) {
            if (!n.isClickable()) continue;
            n.getBoundsInScreen(r);
            if (r.left >= 0 && r.left <= 100 && r.right <= 220
                    && r.top >= minTop && r.bottom <= maxBot
                    && r.width() >= 30 && r.height() >= 30) {
                return n;
            }
        }
        return null;
    }

    public static void clickRectOrNode(AccessibilityService svc, AccessibilityNodeInfo node, Rect visibleBounds) {
        if (visibleBounds != null && visibleBounds.width() > 10 && visibleBounds.height() > 10) {
            int screenW = svc.getResources().getDisplayMetrics().widthPixels;
            float tapX = (visibleBounds.width() > screenW * 0.60f)
                    ? (visibleBounds.left + visibleBounds.width() * 0.25f)
                    : visibleBounds.centerX();
            tapX = Math.max(15f, Math.min(screenW - 15f, tapX));
            float tapY = visibleBounds.centerY();
            tapPoint(svc, tapX, tapY);
            return;
        }
        clickNodeOrGesture(svc, node);
    }

    /**
     * Uses real Accessibility touch gesture first because React Native ViewGroups often return true
     * for ACTION_CLICK without triggering onPress. For wide elements (>60% screen), taps on the left
     * third so right-docked floating HUDs never intercept the tap.
     */
    public static void clickNodeOrGesture(AccessibilityService svc, AccessibilityNodeInfo node) {
        if (node == null) return;
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        int screenW = svc.getResources().getDisplayMetrics().widthPixels;
        int screenH = svc.getResources().getDisplayMetrics().heightPixels;
        if (r.width() > 10 && r.height() > 10 && r.bottom > 0 && r.top < screenH) {
            int visTop = Math.max(r.top, 20);
            int visBot = Math.min(r.bottom, screenH - 20);
            if (visBot > visTop) {
                float tapX = (r.width() > screenW * 0.60f)
                        ? (r.left + r.width() * 0.25f)
                        : r.centerX();
                tapX = Math.max(15f, Math.min(screenW - 15f, tapX));
                float tapY = (visTop + visBot) / 2f;
                tapPoint(svc, tapX, tapY);
                return;
            }
        }
        if (node.isClickable()) {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
    }

    public static void tapPoint(AccessibilityService svc, float x, float y) {
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(p, 0, 45);
        GestureDescription gd = new GestureDescription.Builder().addStroke(stroke).build();
        svc.dispatchGesture(gd, null, null);
    }

    /**
     * Dispatches a single straight-line touch gesture from (x1, y1) to (x2, y2).
     */
    public static void swipeLine(AccessibilityService svc, float x1, float y1, float x2, float y2, long durationMs) {
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(p, 0, durationMs);
        GestureDescription gd = new GestureDescription.Builder().addStroke(stroke).build();
        svc.dispatchGesture(gd, null, null);
    }

    /**
     * Performs a slow, gentle single-stroke vertical drag so Android does NOT fling,
     * keeping card-by-card overlap and ensuring zero customers are scrolled past.
     */
    public static void swipeVertical(AccessibilityService svc, float x, float yStart, float yEnd, long durationMs) {
        swipeLine(svc, x, yStart, x, yEnd, durationMs);
    }

    public static String compactScreenSummary(List<AccessibilityNodeInfo> nodes) {
        return describeScreenForAgent(EkartAccessibilityService.EKART_PACKAGE, nodes, 2400);
    }

    private static boolean isDangerousLabel(String s) {
        if (s == null) return false;
        String low = s.trim().toLowerCase(Locale.US);
        return low.equals("sos") || low.equals("reject all")
                || low.contains("erase all data") || low.contains("factory reset");
    }

    private static String shortViewId(AccessibilityNodeInfo n) {
        String rid = n.getViewIdResourceName();
        if (rid == null || rid.isEmpty()) return "";
        int slash = rid.lastIndexOf('/');
        return slash >= 0 ? rid.substring(slash + 1) : rid;
    }

    public static List<AccessibilityNodeInfo> collectAgentNodes(List<AccessibilityNodeInfo> allNodes, int screenH) {
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        if (allNodes == null) return out;
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : allNodes) {
            if (n == null || !n.isVisibleToUser()) continue;
            String t = str(n.getText());
            String d = str(n.getContentDescription());
            String hint = android.os.Build.VERSION.SDK_INT >= 26 ? str(n.getHintText()) : "";
            boolean editable = n.isEditable();
            boolean clickable = n.isClickable();
            String vid = shortViewId(n);
            if (t.isEmpty() && d.isEmpty() && hint.isEmpty() && !editable && !(clickable && !vid.isEmpty())) {
                continue;
            }
            n.getBoundsInScreen(r);
            if (r.width() <= 2 || r.height() <= 2 || r.bottom <= 0 || (screenH > 0 && r.top >= screenH)) {
                continue;
            }
            out.add(n);
            if (out.size() >= 120) break;
        }
        return out;
    }

    public static String describeScreenForAgent(String pkg, List<AccessibilityNodeInfo> nodes, int screenH) {
        return describeScreenForAgent(pkg, "", nodes, screenH);
    }

    public static String describeScreenForAgent(String appLabel, String pkg, List<AccessibilityNodeInfo> nodes, int screenH) {
        StringBuilder sb = new StringBuilder();
        if (appLabel != null && !appLabel.isEmpty()) {
            sb.append("App=").append(appLabel).append(" (").append(pkg).append(")\n");
        } else {
            sb.append("Package=").append(pkg).append('\n');
        }
        List<AccessibilityNodeInfo> visible = collectAgentNodes(nodes, screenH);
        Rect r = new Rect();
        for (int i = 0; i < visible.size(); i++) {
            AccessibilityNodeInfo n = visible.get(i);
            String t = str(n.getText());
            String d = str(n.getContentDescription());
            String hint = android.os.Build.VERSION.SDK_INT >= 26 ? str(n.getHintText()) : "";
            String vid = shortViewId(n);
            n.getBoundsInScreen(r);
            int yPct = screenH > 0 ? Math.max(0, Math.min(100, (r.centerY() * 100) / screenH)) : 0;
            boolean clickable = n.isClickable() || findClickableParent(n) != null;
            sb.append('[').append(i).append("] ");
            if (!t.isEmpty()) sb.append("text=\"").append(t.replace("\"", "'")).append("\" ");
            if (!d.isEmpty() && !d.equals(t)) sb.append("desc=\"").append(d.replace("\"", "'")).append("\" ");
            if (!hint.isEmpty() && !hint.equals(t)) sb.append("hint=\"").append(hint.replace("\"", "'")).append("\" ");
            if (t.isEmpty() && d.isEmpty() && !vid.isEmpty()) sb.append("id=\"").append(vid).append("\" ");
            if (n.isEditable()) {
                sb.append("[INPUT]");
            } else if (clickable) {
                sb.append("[CLICK]");
            } else {
                sb.append("[TEXT]");
            }
            if (n.isChecked()) sb.append(" [CHECKED]");
            if (n.isSelected()) sb.append(" [SELECTED]");
            if (!n.isEnabled()) sb.append(" [DISABLED]");
            sb.append(" y=").append(yPct).append("%\n");
        }
        if (visible.isEmpty()) {
            sb.append("(No readable UI nodes found on current screen)\n");
        } else {
            List<String> grouped = extractListRowsForScan(null, visible, 1080, screenH > 0 ? screenH : 2400);
            if (!grouped.isEmpty()) {
                sb.append("GROUPED_ROWS:\n");
                for (int i = 0; i < Math.min(grouped.size(), 35); i++) {
                    sb.append("R").append(i + 1).append(": ").append(grouped.get(i)).append('\n');
                }
            }
        }
        return sb.toString();
    }

    /**
     * Finds a safe visible UI element matching a natural voice query (#index, exact text/desc/hint, partial, or viewId).
     */
    public static AccessibilityNodeInfo findNodeByQuery(List<AccessibilityNodeInfo> nodes, String query) {
        return findNodeByQuery(nodes, query, 2400);
    }

    public static AccessibilityNodeInfo findNodeByQuery(List<AccessibilityNodeInfo> nodes, String query, int screenH) {
        if (query == null) return null;
        String q = query.trim();
        if (q.isEmpty()) return null;
        if (isDangerousLabel(q)) return null;

        if (q.startsWith("#")) {
            try {
                int idx = Integer.parseInt(q.substring(1).trim());
                List<AccessibilityNodeInfo> indexed = collectAgentNodes(nodes, screenH);
                if (idx >= 0 && idx < indexed.size()) {
                    AccessibilityNodeInfo target = indexed.get(idx);
                    if (isDangerousLabel(str(target.getText())) || isDangerousLabel(str(target.getContentDescription()))) {
                        return null;
                    }
                    AccessibilityNodeInfo p = findClickableParent(target);
                    return target.isClickable() || target.isEditable() ? target : (p != null ? p : target);
                }
            } catch (NumberFormatException ignored) {}
        }

        String qLow = q.toLowerCase(Locale.US);
        AccessibilityNodeInfo partialClickable = null;
        AccessibilityNodeInfo partialAny = null;
        AccessibilityNodeInfo idMatch = null;
        for (AccessibilityNodeInfo n : nodes) {
            if (n == null || !n.isEnabled() || !n.isVisibleToUser()) continue;
            String t = str(n.getText()).toLowerCase(Locale.US);
            String d = str(n.getContentDescription()).toLowerCase(Locale.US);
            String h = (android.os.Build.VERSION.SDK_INT >= 26 ? str(n.getHintText()) : "").toLowerCase(Locale.US);
            String vid = shortViewId(n).toLowerCase(Locale.US);
            if (isDangerousLabel(t) || isDangerousLabel(d)) continue;

            boolean exact = t.equals(qLow) || d.equals(qLow) || h.equals(qLow);
            if (exact) {
                AccessibilityNodeInfo p = findClickableParent(n);
                return (n.isClickable() || n.isEditable()) ? n : (p != null ? p : n);
            }
            boolean partial = (!t.isEmpty() && t.contains(qLow))
                    || (!d.isEmpty() && d.contains(qLow))
                    || (!h.isEmpty() && h.contains(qLow));
            if (partial) {
                AccessibilityNodeInfo p = findClickableParent(n);
                if (n.isClickable() || n.isEditable() || p != null) {
                    if (partialClickable == null) partialClickable = (n.isClickable() || n.isEditable()) ? n : p;
                } else if (partialAny == null) {
                    partialAny = n;
                }
            }
            if (idMatch == null && !vid.isEmpty() && vid.contains(qLow)) {
                AccessibilityNodeInfo p = findClickableParent(n);
                if (n.isClickable() || n.isEditable() || p != null) {
                    idMatch = (n.isClickable() || n.isEditable()) ? n : p;
                }
            }
        }
        if (partialClickable != null) return partialClickable;
        if (idMatch != null) return idMatch;
        return partialAny;
    }

    public static AccessibilityNodeInfo findInputNodeForAi(List<AccessibilityNodeInfo> nodes, String fieldHint) {
        String qLow = fieldHint == null ? "" : fieldHint.trim().toLowerCase(Locale.US);
        AccessibilityNodeInfo focused = null;
        AccessibilityNodeInfo firstEditable = null;
        for (AccessibilityNodeInfo n : nodes) {
            if (n == null || !n.isEnabled() || !n.isVisibleToUser() || !n.isEditable()) continue;
            if (!qLow.isEmpty()) {
                String t = str(n.getText()).toLowerCase(Locale.US);
                String d = str(n.getContentDescription()).toLowerCase(Locale.US);
                String h = (android.os.Build.VERSION.SDK_INT >= 26 ? str(n.getHintText()) : "").toLowerCase(Locale.US);
                String vid = shortViewId(n).toLowerCase(Locale.US);
                if (t.contains(qLow) || d.contains(qLow) || h.contains(qLow) || vid.contains(qLow)) {
                    return n;
                }
            }
            if (n.isFocused() && focused == null) focused = n;
            if (firstEditable == null) firstEditable = n;
        }
        return focused != null ? focused : firstEditable;
    }

    public static boolean setTextOnNode(AccessibilityService svc, AccessibilityNodeInfo node, String text) {
        if (node == null) return false;
        clickNodeOrGesture(svc, node);
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text != null ? text : "");
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
    }

    public static AccessibilityNodeInfo findBestScrollableNode(List<AccessibilityNodeInfo> nodes, int screenH) {
        if (nodes == null) return null;
        AccessibilityNodeInfo bestTall = null;
        long bestTallArea = 0L;
        AccessibilityNodeInfo bestAny = null;
        long bestAnyArea = 0L;
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : nodes) {
            if (n == null || !n.isScrollable() || !n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            if (r.width() <= 40 || r.height() <= 80) continue;
            long area = (long) r.width() * r.height();
            if (r.height() >= screenH * 0.22f && r.height() >= r.width() * 0.50f) {
                if (area > bestTallArea) {
                    bestTallArea = area;
                    bestTall = n;
                }
            }
            if (area > bestAnyArea) {
                bestAnyArea = area;
                bestAny = n;
            }
        }
        return bestTall != null ? bestTall : bestAny;
    }

    public static class RowScanItem {
        public final String text;
        public final Rect rowBounds;
        public final Rect amountBounds;
        public final Rect idBounds;
        public final Double amount;
        public final String txnId;

        public RowScanItem(String text, Rect rowBounds, Rect amountBounds, Rect idBounds, Double amount, String txnId) {
            this.text = text;
            this.rowBounds = rowBounds;
            this.amountBounds = amountBounds;
            this.idBounds = idBounds;
            this.amount = amount;
            this.txnId = txnId != null ? txnId : "";
        }
    }

    public static List<String> extractListRowsForScan(
            AccessibilityNodeInfo root, List<AccessibilityNodeInfo> allNodes, int screenW, int screenH) {
        List<RowScanItem> items = extractVisualRowItems(root, allNodes, screenW, screenH);
        if (items.isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<>(items.size());
        for (RowScanItem it : items) out.add(it.text);
        return out;
    }

    public static List<RowScanItem> extractVisualRowItems(
            AccessibilityNodeInfo root, List<AccessibilityNodeInfo> allNodes, int screenW, int screenH) {
        List<AccessibilityNodeInfo> nodes = allNodes;
        if (nodes == null && root != null) {
            nodes = new ArrayList<>();
            collectAllNodes(root, nodes);
        }
        if (nodes == null || nodes.isEmpty()) return Collections.emptyList();

        AccessibilityNodeInfo scroll = findBestScrollableNode(nodes, screenH);
        Rect clip = new Rect(0, (int) (screenH * 0.06f), screenW > 0 ? screenW : 1080, (int) (screenH * 0.94f));
        if (scroll != null) {
            Rect sb = new Rect();
            scroll.getBoundsInScreen(sb);
            if (sb.height() > 100) {
                clip.top = Math.max(clip.top, sb.top);
                clip.bottom = Math.min(clip.bottom, sb.bottom);
            }
        }

        List<RowScanItem> containerItems = new ArrayList<>();
        if (scroll != null) {
            AccessibilityNodeInfo listHost = scroll;
            for (int depth = 0; depth < 6 && listHost != null && listHost.getChildCount() == 1; depth++) {
                listHost = listHost.getChild(0);
            }
            if (listHost != null && listHost.getChildCount() >= 2) {
                collectContainerRowItems(listHost, clip, screenH, containerItems, 0);
            }
        }
        if (containerItems.size() >= 2) {
            return containerItems;
        }

        // Visual Y-band fallback for WebViews / flat Compose hierarchies / Detail screens
        List<AccessibilityNodeInfo> leaves = new ArrayList<>();
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : nodes) {
            if (n == null || !n.isVisibleToUser()) continue;
            if (n.getChildCount() > 0 && str(n.getText()).isEmpty() && str(n.getContentDescription()).isEmpty()) continue;
            String t = str(n.getText());
            String d = str(n.getContentDescription());
            if (t.isEmpty() && d.isEmpty()) continue;
            n.getBoundsInScreen(r);
            if (r.width() <= 2 || r.height() <= 2) continue;
            int cy = r.centerY();
            if (cy < clip.top || cy > clip.bottom) continue;
            leaves.add(n);
        }
        Collections.sort(leaves, (a, b) -> {
            Rect ra = new Rect();
            Rect rb = new Rect();
            a.getBoundsInScreen(ra);
            b.getBoundsInScreen(rb);
            int dy = Integer.compare(ra.top, rb.top);
            return dy != 0 ? dy : Integer.compare(ra.left, rb.left);
        });

        List<RowScanItem> bandItems = new ArrayList<>();
        List<AccessibilityNodeInfo> bandNodes = new ArrayList<>();
        int bandTop = -9999;
        for (AccessibilityNodeInfo n : leaves) {
            n.getBoundsInScreen(r);
            if (bandTop == -9999 || Math.abs(r.top - bandTop) <= 68) {
                if (bandTop == -9999) bandTop = r.top;
                bandNodes.add(n);
            } else {
                RowScanItem built = buildRowItemFromLeaves(bandNodes, null);
                if (built != null) bandItems.add(built);
                bandNodes.clear();
                bandNodes.add(n);
                bandTop = r.top;
            }
        }
        if (!bandNodes.isEmpty()) {
            RowScanItem built = buildRowItemFromLeaves(bandNodes, null);
            if (built != null) bandItems.add(built);
        }
        return bandItems;
    }

    private static void collectContainerRowItems(
            AccessibilityNodeInfo host, Rect clip, int screenH, List<RowScanItem> out, int depth) {
        if (host == null || depth > 4) return;
        Rect r = new Rect();
        int count = host.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo ch = host.getChild(i);
            if (ch == null || !ch.isVisibleToUser()) continue;
            ch.getBoundsInScreen(r);
            if (r.bottom <= clip.top || r.top >= clip.bottom || r.height() <= 8) continue;
            if ((r.height() > screenH * 0.48f || countCurrencyHits(ch) >= 2) && ch.getChildCount() >= 2 && depth < 4) {
                collectContainerRowItems(ch, clip, screenH, out, depth + 1);
                continue;
            }
            List<AccessibilityNodeInfo> leaves = new ArrayList<>();
            collectTextNodesInSubtree(ch, clip, leaves);
            Rect rowRect = new Rect(r);
            rowRect.top = Math.max(rowRect.top, clip.top);
            rowRect.bottom = Math.min(rowRect.bottom, clip.bottom);
            RowScanItem item = buildRowItemFromLeaves(leaves, rowRect);
            if (item != null) out.add(item);
        }
    }

    private static void collectTextNodesInSubtree(AccessibilityNodeInfo node, Rect clip, List<AccessibilityNodeInfo> out) {
        if (node == null || !node.isVisibleToUser()) return;
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (r.bottom <= clip.top || r.top >= clip.bottom) return;
        if (!str(node.getText()).isEmpty() || !str(node.getContentDescription()).isEmpty()) {
            out.add(node);
        }
        int c = node.getChildCount();
        for (int i = 0; i < c; i++) {
            collectTextNodesInSubtree(node.getChild(i), clip, out);
        }
    }

    private static RowScanItem buildRowItemFromLeaves(List<AccessibilityNodeInfo> nodes, Rect explicitRowBounds) {
        if (nodes == null || nodes.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        String lastAdded = "";
        Rect union = explicitRowBounds != null ? new Rect(explicitRowBounds) : new Rect();
        Rect amtRect = null;
        Rect idRect = null;
        Double foundAmt = null;
        String foundId = "";

        Rect r = new Rect();
        for (AccessibilityNodeInfo n : nodes) {
            String t = str(n.getText());
            String d = str(n.getContentDescription());
            String txt = !t.isEmpty() ? t : d;
            if (txt.isEmpty()) continue;
            n.getBoundsInScreen(r);
            if (explicitRowBounds == null && r.width() > 0 && r.height() > 0) {
                if (union.isEmpty()) union.set(r);
                else union.union(r);
            }
            if (!txt.equals(lastAdded)) {
                if (sb.length() > 0) sb.append(" | ");
                sb.append(txt);
                lastAdded = txt;
            }
            if (amtRect == null && PAT_CURRENCY.matcher(txt).find()) {
                Double a = extractAmountRupees(txt);
                if (a != null) {
                    foundAmt = a;
                    amtRect = new Rect(r);
                }
            } else if (amtRect == null && PAT_DECIMAL_AMT.matcher(txt).find()) {
                Double a = extractAmountRupees(txt);
                if (a != null) {
                    foundAmt = a;
                    amtRect = new Rect(r);
                }
            }
            if (foundId.isEmpty()) {
                String tid = extractTransactionId(txt);
                if (!tid.isEmpty()) {
                    foundId = tid;
                    idRect = new Rect(r);
                }
            }
        }
        String rowText = sb.toString().trim();
        if (rowText.isEmpty()) return null;
        if (foundAmt == null) foundAmt = extractAmountRupees(rowText);
        if (foundId.isEmpty()) foundId = extractTransactionId(rowText);
        return new RowScanItem(rowText, union, amtRect, idRect, foundAmt, foundId);
    }

    private static int countCurrencyHits(AccessibilityNodeInfo node) {
        if (node == null || !node.isVisibleToUser()) return 0;
        int hits = 0;
        String t = str(node.getText());
        if (!t.isEmpty() && PAT_CURRENCY.matcher(t).find()) hits++;
        int c = node.getChildCount();
        for (int i = 0; i < c; i++) {
            hits += countCurrencyHits(node.getChild(i));
            if (hits >= 2) return hits;
        }
        return hits;
    }

    private static void collectTextNodesUnused() {}

    private static final String[] MONTH_ABBR = {
            "jan", "feb", "mar", "apr", "may", "jun",
            "jul", "aug", "sep", "oct", "nov", "dec"
    };
    private static final Pattern PAT_CURRENCY = Pattern.compile(
            "(?i)(?:([+\\-\u2212])\\s*)?(?:\\u20B9|rs\\.?|inr)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)");
    private static final Pattern PAT_DECIMAL_AMT = Pattern.compile(
            "(?:^|\\||\\s)([+\\-\u2212]?\\s*[0-9]{1,3}(?:,[0-9]{2,3})+(?:\\.[0-9]{1,2})?|[+\\-\u2212]\\s*[0-9]+(?:\\.[0-9]{1,2})?|[0-9]{1,5}\\.[0-9]{2})(?=\\s|\\||$)");
    private static final Pattern PAT_DATE_DMY = Pattern.compile(
            "\\b(\\d{1,2})[/-](\\d{1,2})(?:[/-](\\d{2,4}))?\\b");
    private static final Pattern PAT_DATE_YMD = Pattern.compile(
            "\\b(20\\d{2})[/-](\\d{1,2})[/-](\\d{1,2})\\b");
    private static final Pattern PAT_DATE_WORD_DM = Pattern.compile(
            "(?i)\\b(\\d{1,2})(?:st|nd|rd|th)?\\s+(jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\\b(?:[,\\s]+(20\\d{2}))?");
    private static final Pattern PAT_DATE_WORD_MD = Pattern.compile(
            "(?i)\\b(jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\\s+(\\d{1,2})(?:st|nd|rd|th)?\\b(?:[,\\s]+(20\\d{2}))?");

    private static int monthIndex(String mStr) {
        if (mStr == null) return -1;
        String low = mStr.toLowerCase(Locale.US);
        for (int i = 0; i < MONTH_ABBR.length; i++) {
            if (low.startsWith(MONTH_ABBR[i])) return i + 1;
        }
        return -1;
    }

    public static String normalizeTargetDateKey(String dateFilter) {
        if (dateFilter == null || dateFilter.trim().isEmpty()) return "";
        String q = dateFilter.trim().toLowerCase(Locale.US);
        Calendar cal = Calendar.getInstance();
        if (q.contains("today") || q.contains("eroju") || q.contains("ఈరోజు")) {
            return String.format(Locale.US, "%04d-%02d-%02d",
                    cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
        }
        if (q.contains("yesterday") || q.contains("ninna") || q.contains("నిన్న")) {
            cal.add(Calendar.DAY_OF_MONTH, -1);
            return String.format(Locale.US, "%04d-%02d-%02d",
                    cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
        }
        String detected = detectDateKeyInText(dateFilter);
        if (!detected.isEmpty()) return detected;
        // Fallback if user only gave a day number like "22" or "22 tariku"
        Matcher dm = Pattern.compile("\\b(\\d{1,2})\\b").matcher(q);
        if (dm.find()) {
            int day = Integer.parseInt(dm.group(1));
            if (day >= 1 && day <= 31) {
                return String.format(Locale.US, "%04d-%02d-%02d",
                        cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, day);
            }
        }
        return "";
    }

    public static String detectDateKeyInText(String text) {
        if (text == null || text.trim().isEmpty()) return "";
        String low = text.toLowerCase(Locale.US);
        Calendar cal = Calendar.getInstance();
        int curYear = cal.get(Calendar.YEAR);
        if (low.contains("today") || low.contains("ఈరోజు")) {
            return String.format(Locale.US, "%04d-%02d-%02d",
                    curYear, cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
        }
        if (low.contains("yesterday") || low.contains("నిన్న")) {
            cal.add(Calendar.DAY_OF_MONTH, -1);
            return String.format(Locale.US, "%04d-%02d-%02d",
                    cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
        }
        Matcher ym = PAT_DATE_YMD.matcher(text);
        if (ym.find()) {
            int y = Integer.parseInt(ym.group(1));
            int m = Integer.parseInt(ym.group(2));
            int d = Integer.parseInt(ym.group(3));
            if (m >= 1 && m <= 12 && d >= 1 && d <= 31) {
                return String.format(Locale.US, "%04d-%02d-%02d", y, m, d);
            }
        }
        Matcher wm = PAT_DATE_WORD_DM.matcher(text);
        if (wm.find()) {
            int d = Integer.parseInt(wm.group(1));
            int m = monthIndex(wm.group(2));
            int y = wm.group(3) != null ? Integer.parseInt(wm.group(3)) : curYear;
            if (m >= 1 && m <= 12 && d >= 1 && d <= 31) {
                return String.format(Locale.US, "%04d-%02d-%02d", y, m, d);
            }
        }
        Matcher wmd = PAT_DATE_WORD_MD.matcher(text);
        if (wmd.find()) {
            int m = monthIndex(wmd.group(1));
            int d = Integer.parseInt(wmd.group(2));
            int y = wmd.group(3) != null ? Integer.parseInt(wmd.group(3)) : curYear;
            if (m >= 1 && m <= 12 && d >= 1 && d <= 31) {
                return String.format(Locale.US, "%04d-%02d-%02d", y, m, d);
            }
        }
        Matcher dmy = PAT_DATE_DMY.matcher(text);
        if (dmy.find()) {
            int d = Integer.parseInt(dmy.group(1));
            int m = Integer.parseInt(dmy.group(2));
            int y = curYear;
            if (dmy.group(3) != null) {
                int rawY = Integer.parseInt(dmy.group(3));
                y = rawY < 100 ? (2000 + rawY) : rawY;
            }
            if (m >= 1 && m <= 12 && d >= 1 && d <= 31) {
                return String.format(Locale.US, "%04d-%02d-%02d", y, m, d);
            }
        }
        return "";
    }

    public static Double extractAmountRupees(String rowText) {
        if (rowText == null || rowText.isEmpty()) return null;
        Matcher cm = PAT_CURRENCY.matcher(rowText);
        if (cm.find()) {
            try {
                double val = Double.parseDouble(cm.group(2).replace(",", ""));
                if (val > 0 && val <= 10000000.0) return val;
            } catch (Exception ignored) {}
        }
        Matcher dm = PAT_DECIMAL_AMT.matcher(rowText);
        if (dm.find()) {
            try {
                String num = dm.group(1).replaceAll("[+\\-\u2212\\s,]", "");
                double val = Double.parseDouble(num);
                if (val > 0 && val <= 10000000.0) return val;
            } catch (Exception ignored) {}
        }
        // Fallback: standalone 2..6 digit integer cell when currency glyph wasn't exposed
        String[] cells = rowText.split("\\s*\\|\\s*");
        for (String cell : cells) {
            String c = cell.trim().replace(",", "");
            if (c.matches("\\d{2,6}")) {
                try {
                    double val = Double.parseDouble(c);
                    if (val >= 10 && val <= 500000 && !(val >= 2020 && val <= 2035)) {
                        return val;
                    }
                } catch (Exception ignored) {}
            }
        }
        return null;
    }

    private static final Pattern PAT_LABELED_ID = Pattern.compile(
            "(?i)(?:UTR|TXN(?:\\s*ID)?|Transaction\\s*(?:ID|No\\.?)|Order\\s*(?:ID|No\\.?)|UPI\\s*Ref(?:\\s*No\\.?)?|Ref(?:\\s*No\\.?)?|AWB|Tracking)\\s*[:#\\-]?\\s*([A-Z0-9\\-]{6,28})");
    private static final Pattern PAT_TOKEN_ID = Pattern.compile(
            "\\b(?:T\\d{14,24}|CIC[A-Z0-9]{10,}|FMPP\\d{5,}|FMPC\\d{5,}|OD\\d{10,}|UPI[A-Z0-9]{8,}|\\d{12}|[A-Z]{2,5}\\d{8,20})\\b");

    public static String extractTransactionId(String text) {
        if (text == null || text.isEmpty()) return "";
        Matcher lm = PAT_LABELED_ID.matcher(text);
        if (lm.find()) {
            return lm.group(1).trim();
        }
        Matcher tm = PAT_TOKEN_ID.matcher(text);
        while (tm.find()) {
            String tok = tm.group(0).trim();
            // Skip plain 10-digit Indian phone numbers or timestamps
            if (tok.matches("[6-9]\\d{9}")) continue;
            return tok;
        }
        return "";
    }

    public static boolean matchesAmountCondition(double amt, double exactAmt, double minAmt, double maxAmt) {
        if (exactAmt > 0) {
            return Math.abs(amt - exactAmt) < 0.01;
        }
        if (minAmt > 0 && amt < minAmt - 0.001) return false;
        if (maxAmt > 0 && amt > maxAmt + 0.001) return false;
        return true;
    }

    /**
     * Local phonetic + Levenshtein fuzzy area matcher.
     * Handles common Indian address typos like "ravindhra nagar", "ravinda nagar", "old diary form", "ravindranagar".
     */
    public static boolean fuzzyAreaMatch(String cardDesc, String areaQuery) {
        if (areaQuery == null || areaQuery.trim().isEmpty()) return true;
        if (cardDesc == null || cardDesc.trim().isEmpty()) return false;

        String cardNorm = phoneticNorm(cardDesc);
        String cardNoSpace = cardNorm.replace(" ", "");
        String[] cardTokens = cardNorm.split("\\s+");

        String[] phrases = areaQuery.split(",");
        for (String rawPhrase : phrases) {
            String pNorm = phoneticNorm(rawPhrase);
            if (pNorm.isEmpty()) continue;
            String pNoSpace = pNorm.replace(" ", "");
            if (cardNorm.contains(pNorm) || (pNoSpace.length() >= 4 && cardNoSpace.contains(pNoSpace))) {
                return true;
            }
            String[] qTokens = pNorm.split("\\s+");
            boolean allMatched = true;
            int checked = 0;
            for (String qt : qTokens) {
                if (qt.length() < 2) continue;
                checked++;
                boolean tokenHit = false;
                int maxDist = qt.length() >= 7 ? 2 : (qt.length() >= 4 ? 1 : 0);
                for (String ct : cardTokens) {
                    if (ct.isEmpty()) continue;
                    if (ct.contains(qt) || (qt.length() >= 4 && ct.startsWith(qt.substring(0, 4)) && Math.abs(ct.length() - qt.length()) <= 2)) {
                        tokenHit = true;
                        break;
                    }
                    if (maxDist > 0 && Math.abs(ct.length() - qt.length()) <= maxDist && editDistance(qt, ct) <= maxDist) {
                        tokenHit = true;
                        break;
                    }
                }
                if (!tokenHit) {
                    allMatched = false;
                    break;
                }
            }
            if (checked > 0 && allMatched) return true;
        }
        return false;
    }

    private static String phoneticNorm(String s) {
        String low = s.toLowerCase(Locale.US)
                .replaceAll("[^a-z0-9\\s]", " ")
                .replaceAll("\\s+", " ")
                .trim();
        low = low.replace("diary", "dairy")
                .replace("ngr", "nagar")
                .replace("dh", "d")
                .replace("th", "t")
                .replace("bh", "b")
                .replace("ph", "f")
                .replace("gh", "g")
                .replace("kh", "k")
                .replace("sh", "s")
                .replace("aa", "a")
                .replace("ee", "i")
                .replace("oo", "u");
        // Collapse repeated adjacent letters (e.g. "nn" -> "n")
        StringBuilder sb = new StringBuilder();
        char prev = 0;
        for (int i = 0; i < low.length(); i++) {
            char ch = low.charAt(i);
            if (ch != prev || ch == ' ') {
                sb.append(ch);
            }
            prev = ch;
        }
        return sb.toString();
    }

    private static int editDistance(String a, String b) {
        int n = a.length();
        int m = b.length();
        int[] prev = new int[m + 1];
        int[] curr = new int[m + 1];
        for (int j = 0; j <= m; j++) prev[j] = j;
        for (int i = 1; i <= n; i++) {
            curr[0] = i;
            for (int j = 1; j <= m; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return prev[m];
    }
}
