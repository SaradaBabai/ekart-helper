package com.ekartauto.helper;

import android.Manifest;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;
import java.util.Locale;

/**
 * Ekart Fast Helper Cockpit (v2.28):
 * - Page 1 (Cockpit): Service control, Mode switcher, Live KPIs, Skipped list
 * - Page 2 (AI Voice): Dedicated Telugu/English Gemini Voice & Chat Assistant with executable actions
 * - Page 3 (Settings): Area/Sheet filters, Engine toggles, Gemini API vault, OTA Updates & Console
 * - Custom sleek Update & Install modal with progress bar and Play Protect guidance
 */
public class MainActivity extends Activity {
    private static final int REQ_RECORD_AUDIO = 2001;
    private static final int REQ_JARVIS_WAKE = 2002;

    private PrefsStore prefs;
    private Handler uiHandler;

    // 3-tab navigation
    private int currentTab = 0;
    private ScrollView cockpitPage;
    private LinearLayout aiPage;
    private ScrollView settingsPage;
    private LinearLayout navTab0, navTab1, navTab2;
    private TextView navLbl0, navLbl1, navLbl2;

    // Cockpit views
    private TextView statusBadge;
    private TextView serviceHintText;
    private Button servicePowerBtn;
    private Button accBtn;
    private Button batteryBtn;
    private Button launchBtn;

    private LinearLayout modeStartTab;
    private TextView modeStartTag;
    private TextView modeStartTitle;
    private LinearLayout modeReschedTab;
    private TextView modeReschedTag;
    private TextView modeReschedTitle;
    private TextView modeDescText;

    private TextView kpiDoneVal;
    private TextView kpiOldVal;
    private TextView kpiSkipVal;
    private TextView memorySummaryText;

    private TextView skippedTitleText;
    private TextView skippedListText;
    private Button copySkippedBtn;

    // Settings views
    private EditText areaFilterInput;
    private TextView areaStatusText;
    private EditText sheetFilterInput;
    private TextView sheetFilterStatusText;

    private TextView aiKeyStatusText;
    private TextView aiTestResultText;
    private Button toggleAiKeyBtn;
    private Button testAiKeyBtn;
    private LinearLayout aiKeyContainer;
    private EditText geminiKeyInput;

    private TextView otaStatusText;
    private Button checkOtaBtn;
    private OtaUpdater.UpdateInfo pendingOtaInstallInfo;

    // Custom Update/Install Dialog views
    private Dialog updateDialog;
    private ProgressBar updateProgressBar;
    private TextView updateProgressText;
    private TextView updateStepText;
    private Button updateInstallBtn;

    private TextView logsText;

    // AI Voice & Chat views
    private ScrollView chatScroll;
    private LinearLayout chatList;
    private TextView voiceStateText;
    private EditText chatInput;
    private Button liveTalkBtn;
    private Button muteLiveBtn;
    private Button sendChatBtn;
    private Button aiAccWarnBtn;
    private Switch jarvisWakeSwitch;

    private LiveTalkManager liveTalk;
    private TextView activeUserBubbleTv;
    private TextView activeAiBubbleTv;
    private final StringBuilder activeUserSb = new StringBuilder();
    private final StringBuilder activeAiSb = new StringBuilder();

    private TextToSpeech deviceTts;
    private boolean deviceTtsReady = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new PrefsStore(this);
        uiHandler = new Handler(Looper.getMainLooper());
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        styleSystemBars();
        initDeviceTts();
        buildUi();
        initLiveTalk();
        handleIntentExtras(getIntent());
        if (prefs.isJarvisWakeEnabled()
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                && !LiveTalkManager.getShared(this).isActive()) {
            JarvisWakeService.startWakeService(this);
        }
        if (!prefs.getUpdateUrl().isEmpty()) {
            checkUpdatesNow(true);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntentExtras(intent);
    }

    private void handleIntentExtras(Intent intent) {
        if (intent == null) return;
        int tab = intent.getIntExtra("open_tab", -1);
        if (tab >= 0 && tab <= 2) {
            selectTab(tab);
        }
        if (intent.getBooleanExtra("auto_listen", false)) {
            selectTab(1);
            uiHandler.postDelayed(() -> {
                if (liveTalk != null && !liveTalk.isActive()) {
                    toggleLiveTalk();
                }
            }, 250L);
        }
    }

    private void initDeviceTts() {
        try {
            deviceTts = new TextToSpeech(this, status -> {
                if (status == TextToSpeech.SUCCESS) {
                    int res = deviceTts.setLanguage(new Locale("te", "IN"));
                    if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                        deviceTts.setLanguage(new Locale("en", "IN"));
                    }
                    deviceTts.setSpeechRate(1.02f);
                    deviceTtsReady = true;
                }
            });
        } catch (Exception ignored) {}
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshDynamicViews();
        syncLiveTalkUi();
        uiHandler.removeCallbacks(refreshTick);
        uiHandler.postDelayed(refreshTick, 250L);
        uiHandler.postDelayed(refreshTick, 850L);
        uiHandler.postDelayed(refreshTick, 1700L);
        uiHandler.postDelayed(refreshTick, 2700L);
        if (pendingOtaInstallInfo != null && getPackageManager().canRequestPackageInstalls()) {
            OtaUpdater.UpdateInfo info = pendingOtaInstallInfo;
            pendingOtaInstallInfo = null;
            startOtaDownloadAndInstall(info);
        }
    }

    private final Runnable refreshTick = this::refreshDynamicViews;

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(refreshTick);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        uiHandler.removeCallbacksAndMessages(null);
        // Keep shared LiveTalkManager active so hands-free voice + screen actions keep working inside Ekart!
        if (liveTalk != null) {
            liveTalk.setCallbacks(null);
        }
        VoiceToolExecutor.setUiHooks(null);
        stopAudioPlayback();
        if (deviceTts != null) {
            try {
                deviceTts.stop();
                deviceTts.shutdown();
            } catch (Exception ignored) {}
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RECORD_AUDIO) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                toggleLiveTalk();
            } else {
                Toast.makeText(this, "Mic permission needed for Gemini Live Talk", Toast.LENGTH_LONG).show();
            }
        } else if (requestCode == REQ_JARVIS_WAKE) {
            boolean micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
            if (micOk) {
                prefs.setJarvisWakeEnabled(true);
                JarvisWakeService.startWakeService(this);
                Toast.makeText(this, "🤖 Jarvis Wake ON — Say 'Jarvis' anytime!", Toast.LENGTH_LONG).show();
            } else {
                prefs.setJarvisWakeEnabled(false);
                Toast.makeText(this, "Mic permission needed for 'Jarvis' wake word", Toast.LENGTH_LONG).show();
            }
            refreshDynamicViews();
        }
    }

    private boolean isAccessibilityEnabledInSettings() {
        String pkg = getPackageName();
        try {
            AccessibilityManager am = (AccessibilityManager) getSystemService(ACCESSIBILITY_SERVICE);
            if (am != null) {
                List<AccessibilityServiceInfo> list =
                        am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
                if (list != null) {
                    for (AccessibilityServiceInfo info : list) {
                        if (info == null) continue;
                        String id = info.getId();
                        if (id != null && id.contains(pkg)) return true;
                        if (info.getResolveInfo() != null && info.getResolveInfo().serviceInfo != null
                                && pkg.equals(info.getResolveInfo().serviceInfo.packageName)) {
                            return true;
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        try {
            int enabled = Settings.Secure.getInt(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            if (enabled == 1) {
                String val = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                if (val != null && (val.contains(pkg + "/.EkartAccessibilityService")
                        || val.contains(pkg + "/" + EkartAccessibilityService.class.getName()))) {
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    private void openAutostartOrAppInfo() {
        Intent[] candidates = new Intent[]{
                new Intent().setComponent(new ComponentName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity")),
                new Intent().setComponent(new ComponentName(
                        "com.miui.securitycenter",
                        "com.miui.appmanager.ApplicationsDetailsActivity"))
        };
        for (Intent ci : candidates) {
            try {
                ci.putExtra("package_name", getPackageName());
                startActivity(ci);
                Toast.makeText(this, "Enable Autostart for Ekart Fast Helper!", Toast.LENGTH_LONG).show();
                return;
            } catch (Exception ignored) {}
        }
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
            Toast.makeText(this, "Enable Autostart & set Battery to 'No restrictions'", Toast.LENGTH_LONG).show();
        } catch (Exception ignored) {}
    }

    private void showHyperOsPausedDialog() {
        new AlertDialog.Builder(this)
                .setTitle("HyperOS Paused Background Service")
                .setMessage("Accessibility is ALREADY ON in Settings, but HyperOS/System killed the background service.\n\n"
                        + "Quick Fix now: Toggle 'Ekart Fast Helper Service' OFF -> ON in Accessibility.\n\n"
                        + "Permanent Fix: Open Autostart & turn ON 'Autostart' + Lock this app in Recents.")
                .setPositiveButton("Toggle OFF → ON", (d, w) -> {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    Toast.makeText(this, "Toggle Ekart Fast Helper Service OFF -> ON", Toast.LENGTH_LONG).show();
                })
                .setNeutralButton("Fix Autostart", (d, w) -> openAutostartOrAppInfo())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void styleSystemBars() {
        Window w = getWindow();
        w.setStatusBarColor(Color.parseColor("#060913"));
        w.setNavigationBarColor(Color.parseColor("#080D1B"));
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private boolean isBatteryUnrestricted() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void requestIgnoreBatteryOptimizations() {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception ignored) {}
        }
    }

    // ==================== MAIN 3-PAGE LAYOUT ====================

    private void buildUi() {
        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable pageBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#0B132B"), Color.parseColor("#060913"), Color.parseColor("#05070F")});
        shell.setBackground(pageBg);

        FrameLayout contentFrame = new FrameLayout(this);
        contentFrame.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        cockpitPage = buildCockpitPage();
        aiPage = buildAiVoicePage();
        settingsPage = buildSettingsPage();

        aiPage.setVisibility(View.GONE);
        settingsPage.setVisibility(View.GONE);

        contentFrame.addView(cockpitPage);
        contentFrame.addView(aiPage);
        contentFrame.addView(settingsPage);
        shell.addView(contentFrame);

        shell.addView(buildBottomNav());
        setContentView(shell);
        selectTab(0);
    }

    private LinearLayout buildBottomNav() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(12), dp(8), dp(12), dp(10));
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(Color.parseColor("#F5080D1B"));
        barBg.setStroke(dp(1), Color.parseColor("#1B294A"));
        bar.setBackground(barBg);

        navTab0 = createNavItem("⚡", "Cockpit", 0);
        navTab1 = createNavItem("🎙️", "AI Voice", 1);
        navTab2 = createNavItem("⚙️", "Settings", 2);

        navLbl0 = (TextView) navTab0.getChildAt(1);
        navLbl1 = (TextView) navTab1.getChildAt(1);
        navLbl2 = (TextView) navTab2.getChildAt(1);

        bar.addView(navTab0);
        bar.addView(navTab1);
        bar.addView(navTab2);
        return bar;
    }

    private LinearLayout createNavItem(String icon, String label, int tabIdx) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER);
        item.setPadding(dp(8), dp(7), dp(8), dp(7));
        item.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView ic = new TextView(this);
        ic.setText(icon);
        ic.setTextSize(16f);
        ic.setGravity(Gravity.CENTER);
        item.addView(ic);

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(11f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, dp(2), 0, 0);
        item.addView(tv);

        item.setOnClickListener(v -> selectTab(tabIdx));
        return item;
    }

    private void selectTab(int tabIdx) {
        currentTab = tabIdx;
        cockpitPage.setVisibility(tabIdx == 0 ? View.VISIBLE : View.GONE);
        aiPage.setVisibility(tabIdx == 1 ? View.VISIBLE : View.GONE);
        settingsPage.setVisibility(tabIdx == 2 ? View.VISIBLE : View.GONE);

        styleNavTab(navTab0, navLbl0, tabIdx == 0, "#0EA5E9");
        styleNavTab(navTab1, navLbl1, tabIdx == 1, "#8B5CF6");
        styleNavTab(navTab2, navLbl2, tabIdx == 2, "#38BDF8");
        if (tabIdx == 1) {
            syncLiveTalkUi();
        }
    }

    private void styleNavTab(LinearLayout tab, TextView lbl, boolean active, String accentHex) {
        if (active) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#142244"));
            bg.setCornerRadius(dp(14));
            bg.setStroke(dp(1), Color.parseColor(accentHex));
            tab.setBackground(bg);
            lbl.setTextColor(Color.WHITE);
        } else {
            tab.setBackgroundColor(Color.TRANSPARENT);
            lbl.setTextColor(Color.parseColor("#64748B"));
        }
    }

    // ==================== PAGE 1: COCKPIT ====================

    private ScrollView buildCockpitPage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(18), dp(16), dp(24));
        scroll.addView(root);

        // Hero Header
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding(dp(2), 0, dp(2), dp(16));

        LinearLayout logoWrap = new LinearLayout(this);
        logoWrap.setPadding(dp(2), dp(2), dp(2), dp(2));
        GradientDrawable logoGlow = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#38BDF8"), Color.parseColor("#6366F1")});
        logoGlow.setCornerRadius(dp(16));
        logoWrap.setBackground(logoGlow);
        LinearLayout.LayoutParams lwLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        lwLp.setMargins(0, 0, dp(12), 0);
        logoWrap.setLayoutParams(lwLp);

        ImageView logoImg = new ImageView(this);
        logoImg.setImageResource(R.drawable.app_logo);
        GradientDrawable logoClip = new GradientDrawable();
        logoClip.setCornerRadius(dp(14));
        logoImg.setBackground(logoClip);
        logoImg.setClipToOutline(true);
        logoImg.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        logoWrap.addView(logoImg);
        headerRow.addView(logoWrap);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView title = new TextView(this);
        title.setText("Ekart Fast Helper");
        title.setTextColor(Color.WHITE);
        title.setTextSize(19f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        titleCol.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Field Automation Cockpit · v" + getCurrentVersionName());
        subtitle.setTextColor(Color.parseColor("#7DD3FC"));
        subtitle.setTextSize(11.5f);
        titleCol.addView(subtitle);
        headerRow.addView(titleCol);

        statusBadge = new TextView(this);
        statusBadge.setTextSize(10.5f);
        statusBadge.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        statusBadge.setPadding(dp(11), dp(6), dp(11), dp(6));
        headerRow.addView(statusBadge);
        root.addView(headerRow);

        // Command Center Hero Card
        LinearLayout heroCard = new LinearLayout(this);
        heroCard.setOrientation(LinearLayout.VERTICAL);
        heroCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        GradientDrawable heroBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#132042"), Color.parseColor("#0D152B")});
        heroBg.setCornerRadius(dp(24));
        heroBg.setStroke(dp(1), Color.parseColor("#2A4480"));
        heroCard.setBackground(heroBg);

        serviceHintText = new TextView(this);
        serviceHintText.setTextSize(12.5f);
        serviceHintText.setLineSpacing(dp(2), 1f);
        serviceHintText.setPadding(0, 0, 0, dp(14));
        heroCard.addView(serviceHintText);

        launchBtn = createGradientButton("🚀  Launch Ekart & Floating HUD", "#0EA5E9", "#4F46E5", 16);
        launchBtn.setOnClickListener(v -> launchEkartAndHud(false));
        heroCard.addView(launchBtn);

        addSpace(heroCard, dp(10));

        servicePowerBtn = createOutlineButton("⏻ Turn OFF Service (Sleep)", "#7F1D1D", "#FCA5A5", 14);
        servicePowerBtn.setTextSize(13f);
        servicePowerBtn.setOnClickListener(v -> {
            if (!EkartAccessibilityService.isServiceConnected()) {
                if (isAccessibilityEnabledInSettings()) {
                    showHyperOsPausedDialog();
                } else {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    Toast.makeText(this, "One-time setup: Turn ON 'Ekart Fast Helper Service'", Toast.LENGTH_LONG).show();
                }
                return;
            }
            if (EkartAccessibilityService.isServiceAwake()) {
                EkartAccessibilityService.requestPowerOff();
                Toast.makeText(this, "Service OFF (Sleep mode) — 1-tap ON anytime!", Toast.LENGTH_SHORT).show();
                uiHandler.postDelayed(this::refreshDynamicViews, 150L);
            } else {
                EkartAccessibilityService.requestWakeUp();
                Toast.makeText(this, "Service ON instantaneously!", Toast.LENGTH_SHORT).show();
                uiHandler.postDelayed(this::refreshDynamicViews, 150L);
            }
        });
        heroCard.addView(servicePowerBtn);

        addSpace(heroCard, dp(10));

        LinearLayout sysBtnRow = new LinearLayout(this);
        sysBtnRow.setOrientation(LinearLayout.HORIZONTAL);

        accBtn = createOutlineButton("Accessibility", "#29395A", "#CBD5E1", 14);
        accBtn.setTextSize(11.5f);
        accBtn.setPadding(dp(8), dp(10), dp(8), dp(10));
        LinearLayout.LayoutParams accLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        accLp.setMargins(0, 0, dp(6), 0);
        accBtn.setLayoutParams(accLp);
        accBtn.setOnClickListener(v -> {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            Toast.makeText(this, "Turn ON 'Ekart Fast Helper Service'", Toast.LENGTH_LONG).show();
        });
        sysBtnRow.addView(accBtn);

        Button autoBtn = createOutlineButton("Autostart", "#29395A", "#93C5FD", 14);
        autoBtn.setTextSize(11.5f);
        autoBtn.setPadding(dp(8), dp(10), dp(8), dp(10));
        LinearLayout.LayoutParams auLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        auLp.setMargins(0, 0, dp(6), 0);
        autoBtn.setLayoutParams(auLp);
        autoBtn.setOnClickListener(v -> openAutostartOrAppInfo());
        sysBtnRow.addView(autoBtn);

        batteryBtn = createOutlineButton("Battery Guard", "#29395A", "#CBD5E1", 14);
        batteryBtn.setTextSize(11.5f);
        batteryBtn.setPadding(dp(8), dp(10), dp(8), dp(10));
        batteryBtn.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        batteryBtn.setOnClickListener(v -> requestIgnoreBatteryOptimizations());
        sysBtnRow.addView(batteryBtn);

        heroCard.addView(sysBtnRow);
        root.addView(heroCard);

        addSpace(root, dp(14));

        // Execution Mode Segmented Switcher
        LinearLayout modeCard = createCard("#CC11192E", "#223254", 24);
        modeCard.addView(createSectionLabel("EXECUTION MODE"));

        LinearLayout segRow = new LinearLayout(this);
        segRow.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable segTrack = new GradientDrawable();
        segTrack.setColor(Color.parseColor("#070B16"));
        segTrack.setCornerRadius(dp(18));
        segTrack.setStroke(dp(1), Color.parseColor("#1D2D50"));
        segRow.setBackground(segTrack);
        segRow.setPadding(dp(4), dp(4), dp(4), dp(4));

        modeStartTab = new LinearLayout(this);
        modeStartTab.setOrientation(LinearLayout.VERTICAL);
        modeStartTab.setGravity(Gravity.CENTER);
        modeStartTab.setPadding(dp(8), dp(10), dp(8), dp(10));
        modeStartTab.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        modeStartTag = new TextView(this);
        modeStartTag.setText("MODE 1");
        modeStartTag.setTextSize(10f);
        modeStartTag.setTypeface(Typeface.DEFAULT_BOLD);
        modeStartTab.addView(modeStartTag);

        modeStartTitle = new TextView(this);
        modeStartTitle.setText("⚡ Start Delivery");
        modeStartTitle.setTextSize(13f);
        modeStartTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        modeStartTitle.setPadding(0, dp(2), 0, 0);
        modeStartTab.addView(modeStartTitle);

        modeStartTab.setOnClickListener(v -> {
            prefs.setMode(PrefsStore.MODE_START_DELIVERY);
            EkartAccessibilityService.requestRefreshUi();
            refreshDynamicViews();
        });
        segRow.addView(modeStartTab);

        modeReschedTab = new LinearLayout(this);
        modeReschedTab.setOrientation(LinearLayout.VERTICAL);
        modeReschedTab.setGravity(Gravity.CENTER);
        modeReschedTab.setPadding(dp(8), dp(10), dp(8), dp(10));
        modeReschedTab.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        modeReschedTag = new TextView(this);
        modeReschedTag.setText("MODE 2");
        modeReschedTag.setTextSize(10f);
        modeReschedTag.setTypeface(Typeface.DEFAULT_BOLD);
        modeReschedTab.addView(modeReschedTag);

        modeReschedTitle = new TextView(this);
        modeReschedTitle.setText("📅 Reschedule");
        modeReschedTitle.setTextSize(13f);
        modeReschedTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        modeReschedTitle.setPadding(0, dp(2), 0, 0);
        modeReschedTab.addView(modeReschedTitle);

        modeReschedTab.setOnClickListener(v -> {
            prefs.setMode(PrefsStore.MODE_RESCHEDULE);
            EkartAccessibilityService.requestRefreshUi();
            refreshDynamicViews();
        });
        segRow.addView(modeReschedTab);
        modeCard.addView(segRow);

        modeDescText = new TextView(this);
        modeDescText.setTextSize(12f);
        modeDescText.setTextColor(Color.parseColor("#94A3B8"));
        modeDescText.setPadding(dp(2), dp(10), dp(2), 0);
        modeCard.addView(modeDescText);
        root.addView(modeCard);

        addSpace(root, dp(14));

        // Live KPI Telemetry
        LinearLayout kpiSection = createCard("#CC11192E", "#223254", 24);
        LinearLayout kpiHeader = new LinearLayout(this);
        kpiHeader.setOrientation(LinearLayout.HORIZONTAL);
        kpiHeader.setGravity(Gravity.CENTER_VERTICAL);
        kpiHeader.setPadding(0, 0, 0, dp(12));

        TextView kpiTitle = createSectionLabel("TODAY'S TELEMETRY");
        kpiTitle.setPadding(0, 0, 0, 0);
        kpiTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        kpiHeader.addView(kpiTitle);

        Button resetChip = createOutlineButton("Reset", "#7F1D1D", "#FCA5A5", 10);
        resetChip.setTextSize(11f);
        resetChip.setPadding(dp(12), dp(5), dp(12), dp(5));
        resetChip.setMinHeight(0);
        resetChip.setMinimumHeight(0);
        resetChip.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Reset Today's History?")
                .setMessage("Clears remembered customers, skipped list, completed sheets, and counters.")
                .setPositiveButton("Reset", (d, w) -> {
                    prefs.clearTodayHistory();
                    EkartAccessibilityService.requestRefreshUi();
                    refreshDynamicViews();
                    Toast.makeText(this, "Telemetry reset!", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show());
        kpiHeader.addView(resetChip);
        kpiSection.addView(kpiHeader);

        LinearLayout kpiRow = new LinearLayout(this);
        kpiRow.setOrientation(LinearLayout.HORIZONTAL);
        kpiDoneVal = createKpiTile(kpiRow, "COMPLETED", "#34D399", "#09221B", "#059669", false);
        kpiOldVal = createKpiTile(kpiRow, "ALREADY OK", "#38BDF8", "#0A1E30", "#0284C7", false);
        kpiSkipVal = createKpiTile(kpiRow, "SKIPPED", "#FBBF24", "#261808", "#D97706", true);
        kpiSection.addView(kpiRow);

        memorySummaryText = new TextView(this);
        memorySummaryText.setTextColor(Color.parseColor("#94A3B8"));
        memorySummaryText.setTextSize(11f);
        memorySummaryText.setGravity(Gravity.CENTER);
        memorySummaryText.setPadding(dp(10), dp(7), dp(10), dp(7));
        GradientDrawable memBg = new GradientDrawable();
        memBg.setColor(Color.parseColor("#080D1B"));
        memBg.setCornerRadius(dp(12));
        memBg.setStroke(dp(1), Color.parseColor("#1D2C4D"));
        memorySummaryText.setBackground(memBg);
        LinearLayout.LayoutParams memLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        memLp.setMargins(0, dp(12), 0, 0);
        memorySummaryText.setLayoutParams(memLp);
        kpiSection.addView(memorySummaryText);
        root.addView(kpiSection);

        addSpace(root, dp(14));

        // Skipped Customers Report
        LinearLayout skippedCard = createCard("#CC11192E", "#223254", 24);
        LinearLayout skippedHead = new LinearLayout(this);
        skippedHead.setOrientation(LinearLayout.HORIZONTAL);
        skippedHead.setGravity(Gravity.CENTER_VERTICAL);
        skippedHead.setPadding(0, 0, 0, dp(10));

        skippedTitleText = createSectionLabel("SKIPPED CUSTOMERS");
        skippedTitleText.setPadding(0, 0, 0, 0);
        skippedTitleText.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        skippedHead.addView(skippedTitleText);

        Button retrySkippedBtn = createOutlineButton("Retry Skipped", "#059669", "#6EE7B7", 10);
        retrySkippedBtn.setTextSize(11f);
        retrySkippedBtn.setPadding(dp(10), dp(5), dp(10), dp(5));
        retrySkippedBtn.setMinHeight(0);
        retrySkippedBtn.setMinimumHeight(0);
        LinearLayout.LayoutParams rsLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rsLp.setMargins(0, 0, dp(6), 0);
        retrySkippedBtn.setLayoutParams(rsLp);
        retrySkippedBtn.setOnClickListener(v -> {
            prefs.clearSkippedForRetry();
            EkartAccessibilityService.requestRetrySkipped();
            refreshDynamicViews();
            Toast.makeText(this, "Skipped cleared! Completed customers stay skipped.", Toast.LENGTH_LONG).show();
        });
        skippedHead.addView(retrySkippedBtn);

        copySkippedBtn = createOutlineButton("Copy", "#334155", "#CBD5E1", 10);
        copySkippedBtn.setTextSize(11f);
        copySkippedBtn.setPadding(dp(12), dp(5), dp(12), dp(5));
        copySkippedBtn.setMinHeight(0);
        copySkippedBtn.setMinimumHeight(0);
        copySkippedBtn.setOnClickListener(v -> {
            String txt = prefs.getSkippedCustomersText();
            if (txt.isEmpty()) {
                Toast.makeText(this, "No skipped customers to copy", Toast.LENGTH_SHORT).show();
                return;
            }
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Skipped Customers", txt));
                Toast.makeText(this, "Skipped list copied!", Toast.LENGTH_SHORT).show();
            }
        });
        skippedHead.addView(copySkippedBtn);
        skippedCard.addView(skippedHead);

        skippedListText = new TextView(this);
        skippedListText.setTextColor(Color.parseColor("#FDE68A"));
        skippedListText.setTextSize(12f);
        skippedListText.setLineSpacing(dp(4), 1f);
        skippedCard.addView(skippedListText);
        root.addView(skippedCard);

        return scroll;
    }

    // ==================== PAGE 2: DEDICATED AI VOICE & CHAT ====================

    private LinearLayout buildAiVoicePage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(16), dp(16), dp(12));

        // Header bar
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(0, 0, 0, dp(12));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView aiTitle = new TextView(this);
        aiTitle.setText("🎙️ Ekart AI Voice Assistant");
        aiTitle.setTextColor(Color.WHITE);
        aiTitle.setTextSize(18f);
        aiTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        titleCol.addView(aiTitle);

        TextView aiSub = new TextView(this);
        aiSub.setText("Live Screen Read · Open Any App · Full Telugu Voice Control");
        aiSub.setTextColor(Color.parseColor("#A78BFA"));
        aiSub.setTextSize(11.5f);
        titleCol.addView(aiSub);
        head.addView(titleCol);

        Button memoryBtn = createOutlineButton("🧠 Memory", "#5B21B6", "#DDD6FE", 12);
        memoryBtn.setTextSize(11f);
        memoryBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        memoryBtn.setMinHeight(0);
        memoryBtn.setMinimumHeight(0);
        LinearLayout.LayoutParams mbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mbLp.setMargins(0, 0, dp(6), 0);
        memoryBtn.setLayoutParams(mbLp);
        memoryBtn.setOnClickListener(v -> showAiMemoryDialog());
        head.addView(memoryBtn);

        Button clearChatBtn = createOutlineButton("Clear", "#334155", "#CBD5E1", 12);
        clearChatBtn.setTextSize(11f);
        clearChatBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        clearChatBtn.setMinHeight(0);
        clearChatBtn.setMinimumHeight(0);
        clearChatBtn.setOnClickListener(v -> {
            chatList.removeAllViews();
            prefs.clearAiConversationRecap();
            activeUserBubbleTv = null;
            activeAiBubbleTv = null;
            activeUserSb.setLength(0);
            activeAiSb.setLength(0);
            stopAudioPlayback();
            addAiWelcomeBubble();
        });
        head.addView(clearChatBtn);
        page.addView(head);

        // Live Talk Control Bar (Hands-free continuous Gemini Live Talk)
        LinearLayout liveBar = new LinearLayout(this);
        liveBar.setOrientation(LinearLayout.HORIZONTAL);
        liveBar.setGravity(Gravity.CENTER_VERTICAL);
        liveBar.setPadding(dp(0), dp(0), dp(0), dp(10));

        liveTalkBtn = createGradientButton("🎙️  Start Gemini Live Talk", "#8B5CF6", "#4F46E5", 16);
        liveTalkBtn.setTextSize(13.5f);
        liveTalkBtn.setPadding(dp(14), dp(11), dp(14), dp(11));
        liveTalkBtn.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        liveTalkBtn.setOnClickListener(v -> toggleLiveTalk());
        liveBar.addView(liveTalkBtn);

        muteLiveBtn = createOutlineButton("🔇 Mute", "#334155", "#CBD5E1", 14);
        muteLiveBtn.setTextSize(12f);
        muteLiveBtn.setPadding(dp(12), dp(11), dp(12), dp(11));
        LinearLayout.LayoutParams mlLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mlLp.setMargins(dp(8), 0, 0, 0);
        muteLiveBtn.setLayoutParams(mlLp);
        muteLiveBtn.setVisibility(View.GONE);
        muteLiveBtn.setOnClickListener(v -> {
            if (liveTalk != null && liveTalk.isActive()) {
                boolean nextMute = !liveTalk.isMuted();
                liveTalk.setMuted(nextMute);
                muteLiveBtn.setText(nextMute ? "🔊 Unmute" : "🔇 Mute");
            }
        });
        liveBar.addView(muteLiveBtn);
        page.addView(liveBar);

        // "Hey Jarvis" Always-Ready Hands-Free Wake Row + Power Button Assistant shortcut
        LinearLayout wakeRow = new LinearLayout(this);
        wakeRow.setOrientation(LinearLayout.HORIZONTAL);
        wakeRow.setGravity(Gravity.CENTER_VERTICAL);
        wakeRow.setPadding(dp(12), dp(8), dp(10), dp(8));
        GradientDrawable wakeBg = new GradientDrawable();
        wakeBg.setColor(Color.parseColor("#11192E"));
        wakeBg.setCornerRadius(dp(14));
        wakeBg.setStroke(dp(1), Color.parseColor("#2A3B66"));
        wakeRow.setBackground(wakeBg);
        LinearLayout.LayoutParams wkLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wkLp.setMargins(0, 0, 0, dp(8));
        wakeRow.setLayoutParams(wkLp);

        LinearLayout wkTxtCol = new LinearLayout(this);
        wkTxtCol.setOrientation(LinearLayout.VERTICAL);
        wkTxtCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView wkTitle = new TextView(this);
        wkTitle.setText("🤖 \"Jarvis\" Wake Word");
        wkTitle.setTextColor(Color.WHITE);
        wkTitle.setTextSize(12.5f);
        wkTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        wkTxtCol.addView(wkTitle);
        TextView wkSub = new TextView(this);
        wkSub.setText("\"Jarvis\" ani pilavagane auto start avtundi");
        wkSub.setTextColor(Color.parseColor("#94A3B8"));
        wkSub.setTextSize(10.5f);
        wkTxtCol.addView(wkSub);
        wakeRow.addView(wkTxtCol);

        Button assistBtn = createOutlineButton("Power Btn", "#4C1D95", "#DDD6FE", 10);
        assistBtn.setTextSize(10.5f);
        assistBtn.setPadding(dp(9), dp(5), dp(9), dp(5));
        assistBtn.setMinHeight(0);
        assistBtn.setMinimumHeight(0);
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        abLp.setMargins(0, 0, dp(6), 0);
        assistBtn.setLayoutParams(abLp);
        assistBtn.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS));
                Toast.makeText(this, "Default digital assistant -> 'Ekart Fast Helper' select chey!", Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
        });
        wakeRow.addView(assistBtn);

        jarvisWakeSwitch = new Switch(this);
        jarvisWakeSwitch.setChecked(prefs.isJarvisWakeEnabled());
        jarvisWakeSwitch.setOnCheckedChangeListener((b, isChecked) -> {
            if (!b.isPressed()) return;
            if (isChecked) {
                if (prefs.getGeminiKey().isEmpty()) {
                    b.setChecked(false);
                    Toast.makeText(this, "Enter Gemini API Key in Settings first", Toast.LENGTH_LONG).show();
                    selectTab(2);
                    return;
                }
                boolean hasMic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
                boolean needNotif = android.os.Build.VERSION.SDK_INT >= 33
                        && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED;
                if (!hasMic || needNotif) {
                    b.setChecked(false);
                    if (android.os.Build.VERSION.SDK_INT >= 33) {
                        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO, "android.permission.POST_NOTIFICATIONS"}, REQ_JARVIS_WAKE);
                    } else {
                        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_JARVIS_WAKE);
                    }
                    return;
                }
                prefs.setJarvisWakeEnabled(true);
                JarvisWakeService.startWakeService(this);
                Toast.makeText(this, "🤖 Jarvis Standby ON — Say 'Jarvis' anytime!", Toast.LENGTH_SHORT).show();
            } else {
                prefs.setJarvisWakeEnabled(false);
                JarvisWakeService.stopWakeService(this);
                Toast.makeText(this, "Jarvis Standby OFF", Toast.LENGTH_SHORT).show();
            }
        });
        wakeRow.addView(jarvisWakeSwitch);
        page.addView(wakeRow);

        aiAccWarnBtn = createOutlineButton("⚠️ Accessibility Service OFF/Paused — Tap here to Enable Screen Control!", "#EA580C", "#FDBA74", 12);
        aiAccWarnBtn.setTextSize(11.5f);
        aiAccWarnBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        aiAccWarnBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams awLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        awLp.setMargins(0, 0, 0, dp(8));
        aiAccWarnBtn.setLayoutParams(awLp);
        aiAccWarnBtn.setOnClickListener(v -> {
            if (isAccessibilityEnabledInSettings()) {
                showHyperOsPausedDialog();
            } else {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                Toast.makeText(this, "Turn ON 'Ekart Fast Helper Service' in Accessibility", Toast.LENGTH_LONG).show();
            }
        });
        page.addView(aiAccWarnBtn);

        // Quick Telugu Prompt Chips
        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setPadding(0, 0, 0, dp(10));
        String[] prompts = {
                "నా స్క్రీన్ మీద ఏముంది?",
                "Ekart ఓపెన్ చెయ్",
                "ఈరోజు status చెప్పు",
                "Skipped ఎవరు?",
                "Start delivery స్టార్ట్ చెయ్"
        };
        for (String p : prompts) {
            Button chip = createOutlineButton(p, "#3B2F70", "#DDD6FE", 18);
            chip.setTextSize(11.5f);
            chip.setPadding(dp(12), dp(6), dp(12), dp(6));
            chip.setMinHeight(0);
            chip.setMinimumHeight(0);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.setMargins(0, 0, dp(8), 0);
            chip.setLayoutParams(clp);
            chip.setOnClickListener(v -> sendTextToVoiceAi(p));
            chipRow.addView(chip);
        }
        chipScroll.addView(chipRow);
        page.addView(chipScroll);

        // Chat Scroll Area
        chatScroll = new ScrollView(this);
        chatScroll.setVerticalScrollBarEnabled(false);
        chatScroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        chatList = new LinearLayout(this);
        chatList.setOrientation(LinearLayout.VERTICAL);
        chatList.setPadding(0, dp(4), 0, dp(8));
        chatScroll.addView(chatList);
        page.addView(chatScroll);

        addAiWelcomeBubble();

        // Live Voice Status Bar
        voiceStateText = new TextView(this);
        voiceStateText.setText("Tap 'Start Gemini Live Talk' — continuous Telugu voice conversation!");
        voiceStateText.setTextColor(Color.parseColor("#94A3B8"));
        voiceStateText.setTextSize(11.5f);
        voiceStateText.setGravity(Gravity.CENTER);
        voiceStateText.setPadding(dp(8), dp(6), dp(8), dp(8));
        page.addView(voiceStateText);

        // Bottom Text Chat Composer
        LinearLayout composer = new LinearLayout(this);
        composer.setOrientation(LinearLayout.HORIZONTAL);
        composer.setGravity(Gravity.CENTER_VERTICAL);
        composer.setPadding(dp(10), dp(6), dp(8), dp(6));
        GradientDrawable compBg = new GradientDrawable();
        compBg.setColor(Color.parseColor("#CC11192E"));
        compBg.setCornerRadius(dp(22));
        compBg.setStroke(dp(1), Color.parseColor("#2A3B66"));
        composer.setBackground(compBg);

        chatInput = new EditText(this);
        chatInput.setHint("తెలుగు లేదా English లో టైప్ చేయండి...");
        chatInput.setHintTextColor(Color.parseColor("#64748B"));
        chatInput.setTextColor(Color.WHITE);
        chatInput.setTextSize(13f);
        chatInput.setBackgroundColor(Color.TRANSPARENT);
        chatInput.setPadding(dp(6), dp(8), dp(6), dp(8));
        chatInput.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        composer.addView(chatInput);

        sendChatBtn = createGradientButton("Send", "#0EA5E9", "#2563EB", 16);
        sendChatBtn.setTextSize(12.5f);
        sendChatBtn.setPadding(dp(14), dp(10), dp(14), dp(10));
        sendChatBtn.setMinWidth(0);
        sendChatBtn.setMinimumWidth(0);
        sendChatBtn.setOnClickListener(v -> {
            String txt = chatInput.getText().toString().trim();
            if (txt.isEmpty()) return;
            chatInput.setText("");
            sendTextToVoiceAi(txt);
        });
        composer.addView(sendChatBtn);
        page.addView(composer);

        return page;
    }

    private void addAiWelcomeBubble() {
        appendChatBubble(false,
                "నమస్తే! ఇది real-time Gemini Live Talk.\n"
                        + "పైన '🎙️ Start Gemini Live Talk' ఒక్కసారి నొక్కితే చాలు — ఫోన్ కాల్ లాగా తెలుగులో మాట్లాడుతూ ఉండొచ్చు:\n"
                        + "• మళ్ళీ మళ్ళీ Mic నొక్కాల్సిన అవసరం లేదు!\n"
                        + "• \"రవీంద్ర నగర్ లో Start Delivery స్టార్ట్ చెయ్\"\n"
                        + "• \"ఈరోజు ఎన్ని అయ్యాయి? Skipped ఎవరు?\"",
                "Ready · Gemini Live (gemini-live-1)");
    }

    private TextView appendChatBubble(boolean isUser, String text, String metaBadge) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(isUser ? Gravity.END : Gravity.START);
        row.setPadding(0, dp(4), 0, dp(6));

        LinearLayout bubble = new LinearLayout(this);
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        if (isUser) {
            bLp.setMargins(dp(44), 0, 0, 0);
        } else {
            bLp.setMargins(0, 0, dp(36), 0);
        }
        bubble.setLayoutParams(bLp);

        if (isUser) {
            GradientDrawable uBg = new GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[]{Color.parseColor("#2563EB"), Color.parseColor("#4F46E5")});
            uBg.setCornerRadius(dp(18));
            bubble.setBackground(uBg);
        } else {
            GradientDrawable aBg = new GradientDrawable();
            aBg.setColor(Color.parseColor("#11192E"));
            aBg.setCornerRadius(dp(18));
            aBg.setStroke(dp(1), Color.parseColor("#293B66"));
            bubble.setBackground(aBg);
        }

        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(13.5f);
        tv.setLineSpacing(dp(3), 1f);
        bubble.addView(tv);

        if (metaBadge != null && !metaBadge.isEmpty()) {
            TextView mb = new TextView(this);
            mb.setText(metaBadge);
            mb.setTextColor(Color.parseColor(isUser ? "#DBEAFE" : "#34D399"));
            mb.setTextSize(10.5f);
            mb.setPadding(0, dp(5), 0, 0);
            bubble.addView(mb);
        }

        row.addView(bubble);
        chatList.addView(row);
        chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
        return tv;
    }

    private void initLiveTalk() {
        liveTalk = LiveTalkManager.getShared(this);
        VoiceToolExecutor.setUiHooks(new VoiceToolExecutor.UiHooks() {
            @Override
            public void onPrefsUpdated(String badgeLabel) {
                refreshDynamicViews();
                if (areaFilterInput != null && !areaFilterInput.getText().toString().equals(prefs.getAreaFilter())) {
                    areaFilterInput.setText(prefs.getAreaFilter());
                }
                if (sheetFilterInput != null && !sheetFilterInput.getText().toString().equals(prefs.getSheetFilter())) {
                    sheetFilterInput.setText(prefs.getSheetFilter());
                }
                if (badgeLabel != null && !badgeLabel.contains("get_live_status") && !badgeLabel.contains("read_current_screen")) {
                    appendChatBubble(false, badgeLabel, "Executed Live");
                }
            }

            @Override
            public void onCheckUpdatesRequested() {
                checkUpdatesNow(false);
            }
        });
        liveTalk.setCallbacks(new LiveTalkManager.Callbacks() {
            @Override
            public void onStateChanged(String state, String statusText, boolean isActive) {
                uiHandler.post(() -> applyLiveTalkStateUi(state, statusText, isActive));
            }

            @Override
            public void onUserTranscript(String text, boolean isFinal) {
                uiHandler.post(() -> {
                    activeAiBubbleTv = null;
                    activeAiSb.setLength(0);
                    if (activeUserBubbleTv == null) {
                        activeUserSb.setLength(0);
                        activeUserSb.append(text);
                        activeUserBubbleTv = appendChatBubble(true, "🎙️ " + activeUserSb.toString(), null);
                    } else {
                        if (isFinal) {
                            activeUserSb.append(text);
                            activeUserBubbleTv.setText("🎙️ " + activeUserSb.toString().trim());
                        } else {
                            activeUserBubbleTv.setText("🎙️ " + activeUserSb.toString() + text);
                        }
                        chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
                    }
                });
            }

            @Override
            public void onAiTranscript(String text, boolean isTurnDone) {
                uiHandler.post(() -> {
                    activeUserBubbleTv = null;
                    activeUserSb.setLength(0);
                    if (!text.isEmpty()) {
                        if (activeAiBubbleTv == null) {
                            activeAiSb.setLength(0);
                            activeAiSb.append(text);
                            activeAiBubbleTv = appendChatBubble(false, activeAiSb.toString(), null);
                        } else {
                            activeAiSb.append(text);
                            activeAiBubbleTv.setText(activeAiSb.toString().trim());
                            chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
                        }
                    }
                    if (isTurnDone) {
                        activeAiBubbleTv = null;
                        activeAiSb.setLength(0);
                    }
                });
            }

            @Override
            public String onToolCall(String name, org.json.JSONObject args) {
                return "";
            }

            @Override
            public void onError(String message) {
                uiHandler.post(() -> {
                    styleLiveTalkButtons(false);
                    voiceStateText.setText("Live Error: " + message);
                    voiceStateText.setTextColor(Color.parseColor("#F87171"));
                    appendChatBubble(false, "Live connection error: " + message, null);
                });
            }
        });
        syncLiveTalkUi();
    }

    private void syncLiveTalkUi() {
        if (liveTalk == null || voiceStateText == null) return;
        applyLiveTalkStateUi(liveTalk.getLastState(), liveTalk.getLastStatusText(), liveTalk.isActive());
        if (muteLiveBtn != null && liveTalk.isActive()) {
            muteLiveBtn.setText(liveTalk.isMuted() ? "🔊 Unmute" : "🔇 Mute");
        }
    }

    private void applyLiveTalkStateUi(String state, String statusText, boolean isActive) {
        if (voiceStateText != null) {
            voiceStateText.setText(statusText);
            if ("SPEAKING".equals(state)) {
                voiceStateText.setTextColor(Color.parseColor("#A78BFA"));
            } else if ("LISTENING".equals(state)) {
                voiceStateText.setTextColor(Color.parseColor("#34D399"));
            } else if ("CONNECTING".equals(state)) {
                voiceStateText.setTextColor(Color.parseColor("#38BDF8"));
            } else if ("MUTED".equals(state)) {
                voiceStateText.setTextColor(Color.parseColor("#FBBF24"));
            } else if ("ERROR".equals(state)) {
                voiceStateText.setTextColor(Color.parseColor("#F87171"));
            } else {
                voiceStateText.setTextColor(Color.parseColor("#94A3B8"));
            }
        }
        styleLiveTalkButtons(isActive);
    }

    private void toggleLiveTalk() {
        if (prefs.getGeminiKey().isEmpty()) {
            Toast.makeText(this, "Enter Gemini API Key in Settings tab first", Toast.LENGTH_LONG).show();
            selectTab(2);
            return;
        }
        if (liveTalk.isActive()) {
            liveTalk.stop();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
            return;
        }
        stopAudioPlayback();
        activeUserBubbleTv = null;
        activeAiBubbleTv = null;
        activeUserSb.setLength(0);
        activeAiSb.setLength(0);
        liveTalk.start(prefs.getGeminiKey(), buildLiveContextSummary());
    }

    private void styleLiveTalkButtons(boolean active) {
        if (liveTalkBtn == null) return;
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                active
                        ? new int[]{Color.parseColor("#DC2626"), Color.parseColor("#B91C1C")}
                        : new int[]{Color.parseColor("#8B5CF6"), Color.parseColor("#4F46E5")});
        gd.setCornerRadius(dp(16));
        liveTalkBtn.setText(active ? "🔴  End Live Talk" : "🎙️  Start Gemini Live Talk");
        liveTalkBtn.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), gd, null));
        if (muteLiveBtn != null) {
            muteLiveBtn.setVisibility(active ? View.VISIBLE : View.GONE);
            if (!active) muteLiveBtn.setText("🔇 Mute");
        }
    }

    private String buildLiveContextSummary() {
        return VoiceToolExecutor.buildLiveContextSummary(this);
    }

    private void showAiMemoryDialog() {
        String mem = prefs.getAiMemoriesText();
        String logs = prefs.getLogs();
        StringBuilder body = new StringBuilder();
        body.append(mem.isEmpty()
                ? "ఇంకా ఏ notes సేవ్ చేయలేదు.\n\nలైవ్ లో \"ఇది గుర్తు పెట్టుకో\" అని చెప్పండి లేదా + Add Note నొక్కండి."
                : mem);
        if (!logs.isEmpty()) {
            String[] lines = logs.split("\n");
            body.append("\n\n--- Recent Live Logs ---\n");
            for (int i = 0; i < Math.min(lines.length, 8); i++) {
                body.append(lines[i]).append('\n');
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("🧠 Saved AI Memories & Logs")
                .setMessage(body.toString().trim())
                .setPositiveButton("+ Add Note", (d, w) -> {
                    EditText input = new EditText(this);
                    input.setHint("ఉదా: రవీంద్ర నగర్ ముందు చెయ్యి / నా పేరు కిరణ్");
                    new AlertDialog.Builder(this)
                            .setTitle("Save Memory for AI")
                            .setView(input)
                            .setPositiveButton("Save", (d2, w2) -> {
                                String t = input.getText().toString().trim();
                                if (!t.isEmpty()) {
                                    prefs.addAiMemory(t);
                                    Toast.makeText(this, "Saved to AI Memory!", Toast.LENGTH_SHORT).show();
                                }
                            })
                            .setNegativeButton("Cancel", null)
                            .show();
                })
                .setNeutralButton("Clear Memories", (d, w) -> {
                    prefs.removeAiMemory("ALL");
                    Toast.makeText(this, "AI Memories cleared", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void sendTextToVoiceAi(String userText) {
        if (prefs.getGeminiKey().isEmpty()) {
            Toast.makeText(this, "Enter Gemini API Key in Settings tab first", Toast.LENGTH_LONG).show();
            selectTab(2);
            return;
        }
        appendChatBubble(true, userText, null);
        prefs.appendAiConversationTurn("User", userText);
        if (liveTalk != null && liveTalk.isActive()) {
            liveTalk.sendTextTurn(userText);
            return;
        }
        voiceStateText.setText("✨ Thinking in Telugu...");
        voiceStateText.setTextColor(Color.parseColor("#93C5FD"));
        sendChatBtn.setEnabled(false);

        GeminiFallbackHelper.sendVoiceOrTextCommandAsync(
                prefs.getGeminiKey(),
                null,
                userText,
                buildLiveContextSummary(),
                (ok, transcript, replyTe, actions, errMsg) -> uiHandler.post(() -> {
                    sendChatBtn.setEnabled(true);
                    if (!ok) {
                        voiceStateText.setText("AI Error: " + errMsg);
                        voiceStateText.setTextColor(Color.parseColor("#F87171"));
                        appendChatBubble(false, "క్షమించండి, error వచ్చింది: " + errMsg, null);
                        return;
                    }
                    String actionSummary = executeAiActions(actions);
                    String finalReply = (replyTe == null || replyTe.trim().isEmpty())
                            ? "సరే, మీరు చెప్పిన పని పూర్తి చేశాను."
                            : replyTe.trim();
                    prefs.appendAiConversationTurn("AI", finalReply);
                    appendChatBubble(false, finalReply, actionSummary);
                    refreshDynamicViews();
                    if (prefs.isAiVoiceReplyEnabled()) {
                        speakWithDeviceTts(finalReply);
                    } else {
                        voiceStateText.setText("Tap 'Start Gemini Live Talk' for hands-free Telugu chat");
                        voiceStateText.setTextColor(Color.parseColor("#34D399"));
                    }
                }));
    }

    private String executeAiActions(List<GeminiFallbackHelper.VoiceAction> actions) {
        if (actions == null || actions.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        boolean shouldStart = false;
        for (GeminiFallbackHelper.VoiceAction a : actions) {
            if (sb.length() > 0) sb.append(" · ");
            switch (a.type) {
                case "set_mode":
                    if (PrefsStore.MODE_RESCHEDULE.equalsIgnoreCase(a.value)) {
                        prefs.setMode(PrefsStore.MODE_RESCHEDULE);
                        sb.append("Mode=Reschedule");
                    } else {
                        prefs.setMode(PrefsStore.MODE_START_DELIVERY);
                        sb.append("Mode=Start Delivery");
                    }
                    EkartAccessibilityService.requestRefreshUi();
                    break;
                case "set_area_filter":
                    prefs.setAreaFilter(a.value);
                    if (areaFilterInput != null) areaFilterInput.setText(a.value);
                    EkartAccessibilityService.requestRefreshUi();
                    sb.append("Area=").append(a.value);
                    break;
                case "clear_area_filter":
                    prefs.setAreaFilter("");
                    if (areaFilterInput != null) areaFilterInput.setText("");
                    EkartAccessibilityService.requestRefreshUi();
                    sb.append("Area Cleared");
                    break;
                case "set_sheet_filter":
                    prefs.setSheetFilter(a.value);
                    if (sheetFilterInput != null) sheetFilterInput.setText(a.value);
                    EkartAccessibilityService.requestRefreshUi();
                    sb.append("Sheet=").append(a.value);
                    break;
                case "clear_sheet_filter":
                    prefs.setSheetFilter("");
                    if (sheetFilterInput != null) sheetFilterInput.setText("");
                    EkartAccessibilityService.requestRefreshUi();
                    sb.append("All Sheets");
                    break;
                case "retry_skipped":
                    prefs.clearSkippedForRetry();
                    EkartAccessibilityService.requestRetrySkipped();
                    sb.append("Retry Skipped");
                    break;
                case "wake_service":
                    EkartAccessibilityService.requestWakeUp();
                    sb.append("Service ON");
                    break;
                case "sleep_service":
                    EkartAccessibilityService.requestPowerOff();
                    sb.append("Service OFF");
                    break;
                case "pause_automation":
                    EkartAccessibilityService.requestPauseAutomation();
                    sb.append("Paused");
                    break;
                case "check_updates":
                    checkUpdatesNow(false);
                    sb.append("Checking Update");
                    break;
                case "start_automation":
                    shouldStart = true;
                    sb.append("Starting Ekart");
                    break;
                default:
                    sb.append(a.type);
                    break;
            }
        }
        if (shouldStart) {
            uiHandler.postDelayed(() -> launchEkartAndHud(true), 900L);
        }
        return sb.length() > 0 ? ("✓ " + sb.toString()) : "";
    }

    private void launchEkartAndHud(boolean autoStart) {
        if (!EkartAccessibilityService.isServiceConnected()) {
            if (isAccessibilityEnabledInSettings()) {
                showHyperOsPausedDialog();
            } else {
                Toast.makeText(this, "Enable Accessibility Service first", Toast.LENGTH_SHORT).show();
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            }
            return;
        }
        if (autoStart) {
            EkartAccessibilityService.requestShowOverlayAndStart();
        } else {
            EkartAccessibilityService.requestShowOverlay();
        }
        Intent ekart = getPackageManager().getLaunchIntentForPackage(EkartAccessibilityService.EKART_PACKAGE);
        if (ekart != null) {
            startActivity(ekart);
        } else {
            Toast.makeText(this, "Open Ekart manually — HUD is ready!", Toast.LENGTH_LONG).show();
        }
    }

    private void speakWithDeviceTts(String text) {
        if (deviceTts != null && deviceTtsReady) {
            try {
                deviceTts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ekart_ai_reply");
            } catch (Exception ignored) {}
        }
        voiceStateText.setText("Tap 'Start Gemini Live Talk' for hands-free Telugu chat");
        voiceStateText.setTextColor(Color.parseColor("#34D399"));
    }

    private void stopAudioPlayback() {
        if (deviceTts != null) {
            try { deviceTts.stop(); } catch (Exception ignored) {}
        }
    }

    // ==================== PAGE 3: SETTINGS & TOOLS ====================

    private ScrollView buildSettingsPage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(18), dp(16), dp(24));
        scroll.addView(root);

        TextView pageTitle = new TextView(this);
        pageTitle.setText("⚙️ Settings & Automation Tools");
        pageTitle.setTextColor(Color.WHITE);
        pageTitle.setTextSize(18f);
        pageTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        pageTitle.setPadding(dp(2), 0, 0, dp(14));
        root.addView(pageTitle);

        // Smart Area & Sheet Filter
        LinearLayout areaCard = createCard("#CC11192E", "#223254", 24);
        areaCard.addView(createSectionLabel("SMART AREA FILTER (FUZZY + AI)"));

        TextView areaDesc = new TextView(this);
        areaDesc.setText("Enter area keywords (e.g. Ravindra nagar). Automatically catches spelling mistakes. Leave blank for all customers.");
        areaDesc.setTextColor(Color.parseColor("#94A3B8"));
        areaDesc.setTextSize(12f);
        areaDesc.setPadding(0, 0, 0, dp(10));
        areaCard.addView(areaDesc);

        areaFilterInput = new EditText(this);
        areaFilterInput.setHint("Area keyword(s), e.g. Ravindra nagar, Old dairy farm");
        areaFilterInput.setHintTextColor(Color.parseColor("#475569"));
        areaFilterInput.setTextColor(Color.WHITE);
        areaFilterInput.setTextSize(13f);
        areaFilterInput.setPadding(dp(14), dp(11), dp(14), dp(11));
        areaFilterInput.setBackground(createInputBg());
        areaFilterInput.setText(prefs.getAreaFilter());
        areaCard.addView(areaFilterInput);

        addSpace(areaCard, dp(10));

        LinearLayout areaBtnRow = new LinearLayout(this);
        areaBtnRow.setOrientation(LinearLayout.HORIZONTAL);

        Button applyAreaBtn = createGradientButton("Apply Filter", "#0284C7", "#0369A1", 12);
        applyAreaBtn.setTextSize(12.5f);
        applyAreaBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams applyLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        applyLp.setMargins(0, 0, dp(8), 0);
        applyAreaBtn.setLayoutParams(applyLp);
        applyAreaBtn.setOnClickListener(v -> {
            prefs.setAreaFilter(areaFilterInput.getText().toString());
            EkartAccessibilityService.requestRefreshUi();
            refreshDynamicViews();
            Toast.makeText(this, prefs.getAreaFilter().isEmpty() ? "Filter cleared (All Areas)" : "Area filter saved", Toast.LENGTH_SHORT).show();
        });
        areaBtnRow.addView(applyAreaBtn);

        Button clearAreaBtn = createOutlineButton("Clear (All)", "#334155", "#CBD5E1", 12);
        clearAreaBtn.setTextSize(12.5f);
        clearAreaBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        clearAreaBtn.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        clearAreaBtn.setOnClickListener(v -> {
            areaFilterInput.setText("");
            prefs.setAreaFilter("");
            EkartAccessibilityService.requestRefreshUi();
            refreshDynamicViews();
            Toast.makeText(this, "Filter cleared (All Areas)", Toast.LENGTH_SHORT).show();
        });
        areaBtnRow.addView(clearAreaBtn);
        areaCard.addView(areaBtnRow);

        areaStatusText = new TextView(this);
        areaStatusText.setTextSize(12f);
        areaStatusText.setPadding(dp(2), dp(10), dp(2), 0);
        areaCard.addView(areaStatusText);

        addSpace(areaCard, dp(12));
        areaCard.addView(createDivider());
        addSpace(areaCard, dp(10));

        areaCard.addView(createSectionLabel("TARGET RUNSHEET ID(S) · OPTIONAL"));
        sheetFilterInput = new EditText(this);
        sheetFilterInput.setHint("Sheet ID(s), e.g. 45812, 45819 (blank = all)");
        sheetFilterInput.setHintTextColor(Color.parseColor("#475569"));
        sheetFilterInput.setTextColor(Color.WHITE);
        sheetFilterInput.setTextSize(13f);
        sheetFilterInput.setPadding(dp(14), dp(11), dp(14), dp(11));
        sheetFilterInput.setBackground(createInputBg());
        sheetFilterInput.setText(prefs.getSheetFilter());
        areaCard.addView(sheetFilterInput);

        addSpace(areaCard, dp(10));

        LinearLayout sheetBtnRow = new LinearLayout(this);
        sheetBtnRow.setOrientation(LinearLayout.HORIZONTAL);

        Button applySheetBtn = createGradientButton("Apply Sheet ID", "#0284C7", "#0369A1", 12);
        applySheetBtn.setTextSize(12.5f);
        applySheetBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams asLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        asLp.setMargins(0, 0, dp(8), 0);
        applySheetBtn.setLayoutParams(asLp);
        applySheetBtn.setOnClickListener(v -> {
            prefs.setSheetFilter(sheetFilterInput.getText().toString());
            EkartAccessibilityService.requestRefreshUi();
            refreshDynamicViews();
            Toast.makeText(this, prefs.getSheetFilter().isEmpty() ? "Sheet filter cleared (All Sheets)" : "Target sheet saved", Toast.LENGTH_SHORT).show();
        });
        sheetBtnRow.addView(applySheetBtn);

        Button clearSheetBtn = createOutlineButton("All Sheets", "#334155", "#CBD5E1", 12);
        clearSheetBtn.setTextSize(12.5f);
        clearSheetBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        clearSheetBtn.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        clearSheetBtn.setOnClickListener(v -> {
            sheetFilterInput.setText("");
            prefs.setSheetFilter("");
            EkartAccessibilityService.requestRefreshUi();
            refreshDynamicViews();
            Toast.makeText(this, "Sheet filter cleared (All Sheets)", Toast.LENGTH_SHORT).show();
        });
        sheetBtnRow.addView(clearSheetBtn);
        areaCard.addView(sheetBtnRow);

        sheetFilterStatusText = new TextView(this);
        sheetFilterStatusText.setTextSize(12f);
        sheetFilterStatusText.setPadding(dp(2), dp(8), dp(2), 0);
        areaCard.addView(sheetFilterStatusText);
        root.addView(areaCard);

        addSpace(root, dp(14));

        // Engine Preferences
        LinearLayout optCard = createCard("#CC11192E", "#223254", 24);
        optCard.addView(createSectionLabel("ENGINE PREFERENCES"));

        optCard.addView(createOptionRow(
                "Multi-Runsheet Auto-Scan",
                "Automatically open & process every pending Runsheet",
                prefs.isMultiSheetEnabled(),
                (b, checked) -> prefs.setMultiSheetEnabled(checked)
        ));
        optCard.addView(createDivider());
        optCard.addView(createOptionRow(
                "Skip RFR Cards",
                "Bypass Request-For-Reschedule flagged cards",
                prefs.isSkipRfrEnabled(),
                (b, checked) -> prefs.setSkipRfrEnabled(checked)
        ));
        optCard.addView(createDivider());
        optCard.addView(createOptionRow(
                "Turbo Speed Mode",
                "Fast event-driven taps across deliveries",
                prefs.isTurboMode(),
                (b, checked) -> prefs.setTurboMode(checked)
        ));
        optCard.addView(createDivider());
        optCard.addView(createOptionRow(
                "Keep Screen Awake While Running",
                "Prevents phone screen auto-lock during field runs",
                prefs.isKeepAwakeEnabled(),
                (b, checked) -> prefs.setKeepAwakeEnabled(checked)
        ));
        optCard.addView(createDivider());
        optCard.addView(createOptionRow(
                "Vibration Alerts (Done / Pause)",
                "Double buzz when sheet completes; long buzz if paused by error",
                prefs.isVibrateAlertsEnabled(),
                (b, checked) -> prefs.setVibrateAlertsEnabled(checked)
        ));
        optCard.addView(createDivider());
        optCard.addView(createOptionRow(
                "AI Telugu Voice Reply",
                "Speak answers aloud using Gemini TTS / Telugu voice",
                prefs.isAiVoiceReplyEnabled(),
                (b, checked) -> prefs.setAiVoiceReplyEnabled(checked)
        ));
        root.addView(optCard);

        addSpace(root, dp(14));

        // Smart AI Vault
        LinearLayout aiCard = createCard("#CC11192E", "#223254", 24);
        aiCard.addView(createSectionLabel("SMART AI VAULT (GEMINI KEY)"));

        aiCard.addView(createOptionRow(
                "Gemini AI (Voice + Misspelled Areas + Recovery)",
                "Powers Telugu AI Voice, area typos & unknown screen recovery",
                prefs.isAiEnabled(),
                (b, checked) -> prefs.setAiEnabled(checked)
        ));

        aiCard.addView(createDivider());

        LinearLayout keyHeaderRow = new LinearLayout(this);
        keyHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        keyHeaderRow.setGravity(Gravity.CENTER_VERTICAL);
        keyHeaderRow.setPadding(0, dp(10), 0, dp(2));

        aiKeyStatusText = new TextView(this);
        aiKeyStatusText.setTextSize(12.5f);
        aiKeyStatusText.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        keyHeaderRow.addView(aiKeyStatusText);

        testAiKeyBtn = createOutlineButton("Test Key", "#4C1D95", "#DDD6FE", 10);
        testAiKeyBtn.setTextSize(11.5f);
        testAiKeyBtn.setPadding(dp(11), dp(6), dp(11), dp(6));
        testAiKeyBtn.setMinHeight(0);
        testAiKeyBtn.setMinimumHeight(0);
        LinearLayout.LayoutParams tkLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tkLp.setMargins(0, 0, dp(8), 0);
        testAiKeyBtn.setLayoutParams(tkLp);
        keyHeaderRow.addView(testAiKeyBtn);

        toggleAiKeyBtn = createOutlineButton("Change ▾", "#334155", "#CBD5E1", 10);
        toggleAiKeyBtn.setTextSize(11.5f);
        toggleAiKeyBtn.setPadding(dp(11), dp(6), dp(11), dp(6));
        toggleAiKeyBtn.setMinHeight(0);
        toggleAiKeyBtn.setMinimumHeight(0);
        keyHeaderRow.addView(toggleAiKeyBtn);
        aiCard.addView(keyHeaderRow);

        aiTestResultText = new TextView(this);
        aiTestResultText.setTextSize(12f);
        aiTestResultText.setPadding(dp(2), dp(6), dp(2), dp(2));
        aiTestResultText.setVisibility(View.GONE);
        aiCard.addView(aiTestResultText);

        aiKeyContainer = new LinearLayout(this);
        aiKeyContainer.setOrientation(LinearLayout.VERTICAL);
        aiKeyContainer.setPadding(0, dp(10), 0, 0);
        aiKeyContainer.setVisibility(View.GONE);

        geminiKeyInput = new EditText(this);
        geminiKeyInput.setHint("AIzaSy... (Paste Gemini API Key)");
        geminiKeyInput.setHintTextColor(Color.parseColor("#475569"));
        geminiKeyInput.setTextColor(Color.WHITE);
        geminiKeyInput.setTextSize(13f);
        geminiKeyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        geminiKeyInput.setPadding(dp(14), dp(11), dp(14), dp(11));
        geminiKeyInput.setBackground(createInputBg());
        geminiKeyInput.setText(prefs.getGeminiKey());
        aiKeyContainer.addView(geminiKeyInput);

        addSpace(aiKeyContainer, dp(10));

        Button saveKeyBtn = createGradientButton("Save & Hide Key", "#7C3AED", "#6D28D9", 12);
        saveKeyBtn.setOnClickListener(v -> {
            prefs.setGeminiKey(geminiKeyInput.getText().toString());
            aiKeyContainer.setVisibility(View.GONE);
            toggleAiKeyBtn.setText("Change ▾");
            refreshDynamicViews();
            Toast.makeText(this, "API key saved securely", Toast.LENGTH_SHORT).show();
        });
        aiKeyContainer.addView(saveKeyBtn);
        aiCard.addView(aiKeyContainer);

        testAiKeyBtn.setOnClickListener(v -> {
            String keyToTest = aiKeyContainer.getVisibility() == View.VISIBLE
                    ? geminiKeyInput.getText().toString().trim()
                    : prefs.getGeminiKey();
            aiTestResultText.setVisibility(View.VISIBLE);
            aiTestResultText.setText("Testing Gemini connection...");
            aiTestResultText.setTextColor(Color.parseColor("#93C5FD"));
            testAiKeyBtn.setEnabled(false);
            GeminiFallbackHelper.testApiKeyAsync(keyToTest, (ok, msg) -> uiHandler.post(() -> {
                testAiKeyBtn.setEnabled(true);
                aiTestResultText.setVisibility(View.VISIBLE);
                aiTestResultText.setText(msg);
                aiTestResultText.setTextColor(Color.parseColor(ok ? "#34D399" : "#F87171"));
            }));
        });

        toggleAiKeyBtn.setOnClickListener(v -> {
            boolean show = aiKeyContainer.getVisibility() != View.VISIBLE;
            aiKeyContainer.setVisibility(show ? View.VISIBLE : View.GONE);
            toggleAiKeyBtn.setText(show ? "Hide ▴" : "Change ▾");
        });
        root.addView(aiCard);

        addSpace(root, dp(14));

        // App Updates Card (Hidden URL)
        LinearLayout otaCard = createCard("#CC11192E", "#223254", 24);
        otaCard.addView(createSectionLabel("APP UPDATES"));

        TextView otaDesc = new TextView(this);
        otaDesc.setText("Automatic over-the-air updates enabled. New versions pop up automatically when available.");
        otaDesc.setTextColor(Color.parseColor("#94A3B8"));
        otaDesc.setTextSize(12f);
        otaDesc.setPadding(0, 0, 0, dp(12));
        otaCard.addView(otaDesc);

        checkOtaBtn = createGradientButton("🔄  Check for Updates", "#0EA5E9", "#2563EB", 14);
        checkOtaBtn.setTextSize(13f);
        checkOtaBtn.setPadding(dp(14), dp(11), dp(14), dp(11));
        checkOtaBtn.setOnClickListener(v -> checkUpdatesNow(false));
        otaCard.addView(checkOtaBtn);

        otaStatusText = new TextView(this);
        otaStatusText.setText("Current: v" + getCurrentVersionName() + " (Build " + getCurrentVersionCode() + ")");
        otaStatusText.setTextColor(Color.parseColor("#64748B"));
        otaStatusText.setTextSize(11.5f);
        otaStatusText.setPadding(dp(2), dp(10), dp(2), 0);
        otaCard.addView(otaStatusText);
        root.addView(otaCard);

        addSpace(root, dp(14));

        // Activity Console
        LinearLayout logCard = createCard("#080D1A", "#1D2C4D", 24);
        LinearLayout logHead = new LinearLayout(this);
        logHead.setOrientation(LinearLayout.HORIZONTAL);
        logHead.setGravity(Gravity.CENTER_VERTICAL);
        logHead.setPadding(0, 0, 0, dp(10));

        TextView logLbl = createSectionLabel("ACTIVITY CONSOLE");
        logLbl.setPadding(0, 0, 0, 0);
        logLbl.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        logHead.addView(logLbl);

        TextView livePill = new TextView(this);
        livePill.setText("● LIVE");
        livePill.setTextColor(Color.parseColor("#34D399"));
        livePill.setTextSize(10f);
        livePill.setTypeface(Typeface.DEFAULT_BOLD);
        logHead.addView(livePill);
        logCard.addView(logHead);

        logsText = new TextView(this);
        logsText.setTextColor(Color.parseColor("#94A3B8"));
        logsText.setTextSize(11.5f);
        logsText.setTypeface(Typeface.MONOSPACE);
        logsText.setLineSpacing(dp(3), 1f);
        logCard.addView(logsText);
        root.addView(logCard);

        return scroll;
    }

    // ==================== REFRESH & OTA INSTALL SHEET ====================

    private void refreshDynamicViews() {
        boolean connected = EkartAccessibilityService.isServiceConnected();
        boolean awake = EkartAccessibilityService.isServiceAwake();
        boolean enabledInSettings = !connected && isAccessibilityEnabledInSettings();

        if (aiAccWarnBtn != null) {
            aiAccWarnBtn.setVisibility(connected ? View.GONE : View.VISIBLE);
        }
        if (jarvisWakeSwitch != null) {
            jarvisWakeSwitch.setChecked(prefs.isJarvisWakeEnabled());
        }
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(dp(20));
        if (connected && awake) {
            statusBadge.setText("● ACTIVE");
            statusBadge.setTextColor(Color.parseColor("#34D399"));
            badgeBg.setColor(Color.parseColor("#103329"));
            badgeBg.setStroke(dp(1), Color.parseColor("#059669"));
            serviceHintText.setText("Service is ON · Ready for Ekart Automation & Live Screen AI.");
            serviceHintText.setTextColor(Color.parseColor("#94A3B8"));
        } else if (connected) {
            statusBadge.setText("● OFF (SLEEP)");
            statusBadge.setTextColor(Color.parseColor("#94A3B8"));
            badgeBg.setColor(Color.parseColor("#1E293B"));
            badgeBg.setStroke(dp(1), Color.parseColor("#475569"));
            serviceHintText.setText("Service is OFF (0% idle CPU). Tap Turn ON below or Launch Ekart — no Settings needed!");
            serviceHintText.setTextColor(Color.parseColor("#CBD5E1"));
        } else if (enabledInSettings) {
            statusBadge.setText("● SYSTEM PAUSED");
            statusBadge.setTextColor(Color.parseColor("#F97316"));
            badgeBg.setColor(Color.parseColor("#2A1509"));
            badgeBg.setStroke(dp(1), Color.parseColor("#EA580C"));
            serviceHintText.setText("Accessibility IS ON, but HyperOS killed the service in background. Enable 'Autostart' + Lock in Recents!");
            serviceHintText.setTextColor(Color.parseColor("#FDBA74"));
        } else {
            statusBadge.setText("● SETUP NEEDED");
            statusBadge.setTextColor(Color.parseColor("#FBBF24"));
            badgeBg.setColor(Color.parseColor("#2B1F0A"));
            badgeBg.setStroke(dp(1), Color.parseColor("#D97706"));
            serviceHintText.setText("One-time setup: Tap below to enable 'Ekart Fast Helper Service' in Accessibility.");
            serviceHintText.setTextColor(Color.parseColor("#FCD34D"));
        }
        statusBadge.setBackground(badgeBg);

        GradientDrawable pwrBg = new GradientDrawable();
        pwrBg.setCornerRadius(dp(14));
        if (connected && awake) {
            servicePowerBtn.setText("⏻  Turn OFF Service (Sleep)");
            servicePowerBtn.setTextColor(Color.parseColor("#FCA5A5"));
            pwrBg.setColor(Color.parseColor("#1F0D14"));
            pwrBg.setStroke(dp(1), Color.parseColor("#991B1B"));
        } else if (connected) {
            servicePowerBtn.setText("⏻  Turn ON Service (Instant)");
            servicePowerBtn.setTextColor(Color.parseColor("#6EE7B7"));
            pwrBg.setColor(Color.parseColor("#0B261F"));
            pwrBg.setStroke(dp(1), Color.parseColor("#059669"));
        } else if (enabledInSettings) {
            servicePowerBtn.setText("⚡  Service Killed by Phone — Tap to Fix / Reconnect");
            servicePowerBtn.setTextColor(Color.parseColor("#FDBA74"));
            pwrBg.setColor(Color.parseColor("#2A1509"));
            pwrBg.setStroke(dp(1), Color.parseColor("#EA580C"));
        } else {
            servicePowerBtn.setText("⏻  Enable Accessibility (One-Time)");
            servicePowerBtn.setTextColor(Color.parseColor("#FCD34D"));
            pwrBg.setColor(Color.parseColor("#2B1F0A"));
            pwrBg.setStroke(dp(1), Color.parseColor("#D97706"));
        }
        servicePowerBtn.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), pwrBg, null));

        boolean batOk = isBatteryUnrestricted();
        batteryBtn.setText(batOk ? "Battery OK ✓" : "Fix Battery Kill");
        batteryBtn.setTextColor(Color.parseColor(batOk ? "#34D399" : "#FCD34D"));

        boolean isResched = prefs.isRescheduleMode();
        if (!isResched) {
            styleTab(modeStartTab, modeStartTag, modeStartTitle, true, "#0EA5E9", "#2563EB");
            styleTab(modeReschedTab, modeReschedTag, modeReschedTitle, false, "#070B16", "#070B16");
            modeDescText.setText("Only taps 'Start delivery'. Already-started customers are skipped in <60ms.");
        } else {
            styleTab(modeStartTab, modeStartTag, modeStartTitle, false, "#070B16", "#070B16");
            styleTab(modeReschedTab, modeReschedTag, modeReschedTitle, true, "#F97316", "#EA580C");
            modeDescText.setText("Runs 'Request for reschedule' flow independently; skips errors & completed cards.");
        }

        String area = prefs.getAreaFilter();
        if (area.isEmpty()) {
            areaStatusText.setText("Active: All Areas (No filter)");
            areaStatusText.setTextColor(Color.parseColor("#64748B"));
        } else {
            areaStatusText.setText("Active Filter: \"" + area + "\" (Fuzzy + AI enabled)");
            areaStatusText.setTextColor(Color.parseColor("#38BDF8"));
        }

        String sheetF = prefs.getSheetFilter();
        if (sheetF.isEmpty()) {
            sheetFilterStatusText.setText("Sheets: All Pending Runsheets");
            sheetFilterStatusText.setTextColor(Color.parseColor("#64748B"));
        } else {
            sheetFilterStatusText.setText("Target Sheet(s): \"" + sheetF + "\"");
            sheetFilterStatusText.setTextColor(Color.parseColor("#38BDF8"));
        }

        kpiDoneVal.setText(String.valueOf(prefs.getClickedCount()));
        kpiOldVal.setText(String.valueOf(prefs.getAlreadyCount()));
        kpiSkipVal.setText(String.valueOf(prefs.getSkippedCount()));

        memorySummaryText.setText(
                "Memory · Start: " + prefs.getVisitedCustomerCount(PrefsStore.MODE_START_DELIVERY)
                        + " (" + prefs.getCompletedSheetCount(PrefsStore.MODE_START_DELIVERY) + " sheets)"
                        + "   |   Resched: " + prefs.getVisitedCustomerCount(PrefsStore.MODE_RESCHEDULE)
                        + " (" + prefs.getCompletedSheetCount(PrefsStore.MODE_RESCHEDULE) + " sheets)"
        );

        String skippedTxt = prefs.getSkippedCustomersText();
        if (skippedTxt.isEmpty()) {
            skippedTitleText.setText("SKIPPED CUSTOMERS (0)");
            skippedListText.setText("No skipped customers yet.");
            skippedListText.setTextColor(Color.parseColor("#64748B"));
        } else {
            int lineCount = skippedTxt.split("\n").length;
            skippedTitleText.setText("SKIPPED CUSTOMERS (" + lineCount + ")");
            skippedListText.setText(skippedTxt);
            skippedListText.setTextColor(Color.parseColor("#FDE68A"));
        }

        boolean hasKey = !prefs.getGeminiKey().isEmpty();
        aiKeyStatusText.setText(hasKey ? "🔐 API Key: Configured" : "🔓 API Key: Not configured");
        aiKeyStatusText.setTextColor(Color.parseColor(hasKey ? "#34D399" : "#94A3B8"));

        String logs = prefs.getLogs();
        logsText.setText(logs.isEmpty() ? "Waiting for first run..." : logs);
    }

    private int getCurrentVersionCode() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return pi.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    private String getCurrentVersionName() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return pi.versionName != null ? pi.versionName : "1.0";
        } catch (Exception e) {
            return "1.0";
        }
    }

    private void checkUpdatesNow(boolean silent) {
        String url = prefs.getUpdateUrl();
        if (url.isEmpty()) return;
        if (checkOtaBtn != null) checkOtaBtn.setEnabled(false);
        if (otaStatusText != null && !silent) {
            otaStatusText.setText("Checking for updates...");
            otaStatusText.setTextColor(Color.parseColor("#93C5FD"));
        }
        int curCode = getCurrentVersionCode();
        OtaUpdater.checkForUpdateAsync(url, curCode, (ok, hasUpdate, info, msg) -> uiHandler.post(() -> {
            if (checkOtaBtn != null) checkOtaBtn.setEnabled(true);
            if (!ok) {
                if (otaStatusText != null && !silent) {
                    otaStatusText.setText("Check failed: " + msg);
                    otaStatusText.setTextColor(Color.parseColor("#F87171"));
                }
                return;
            }
            if (hasUpdate && info != null) {
                if (otaStatusText != null) {
                    otaStatusText.setText("Update ready: v" + info.versionName + " (Build " + info.versionCode + ")");
                    otaStatusText.setTextColor(Color.parseColor("#34D399"));
                }
                showCustomUpdateSheet(info);
            } else if (otaStatusText != null) {
                otaStatusText.setText("Up to date · v" + getCurrentVersionName() + " (Build " + curCode + ")");
                otaStatusText.setTextColor(Color.parseColor("#34D399"));
            }
        }));
    }

    private void showCustomUpdateSheet(OtaUpdater.UpdateInfo info) {
        if (isFinishing()) return;
        if (updateDialog != null && updateDialog.isShowing()) {
            try { updateDialog.dismiss(); } catch (Exception ignored) {}
        }

        Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(20), dp(20), dp(20), dp(20));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20), dp(20), dp(20), dp(20));
        GradientDrawable cardBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#132042"), Color.parseColor("#0B1124")});
        cardBg.setCornerRadius(dp(26));
        cardBg.setStroke(dp(1), Color.parseColor("#38BDF8"));
        card.setBackground(cardBg);

        // Top row: Logo + Title + Badge
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        ImageView uLogo = new ImageView(this);
        uLogo.setImageResource(R.drawable.app_logo);
        GradientDrawable uc = new GradientDrawable();
        uc.setCornerRadius(dp(12));
        uLogo.setBackground(uc);
        uLogo.setClipToOutline(true);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(dp(44), dp(44));
        ulp.setMargins(0, 0, dp(12), 0);
        uLogo.setLayoutParams(ulp);
        top.addView(uLogo);

        LinearLayout tCol = new LinearLayout(this);
        tCol.setOrientation(LinearLayout.VERTICAL);
        tCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView uTitle = new TextView(this);
        uTitle.setText("Software Update");
        uTitle.setTextColor(Color.WHITE);
        uTitle.setTextSize(17.5f);
        uTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tCol.addView(uTitle);

        TextView uVer = new TextView(this);
        uVer.setText("v" + getCurrentVersionName() + " → v" + info.versionName + " (Build " + info.versionCode + ")");
        uVer.setTextColor(Color.parseColor("#38BDF8"));
        uVer.setTextSize(12f);
        tCol.addView(uVer);
        top.addView(tCol);
        card.addView(top);

        addSpace(card, dp(14));

        // Notes box
        LinearLayout notesBox = createCard("#070B16", "#1D2C4D", 16);
        notesBox.setPadding(dp(14), dp(12), dp(14), dp(12));
        TextView nHdr = createSectionLabel("WHAT'S NEW");
        nHdr.setPadding(0, 0, 0, dp(6));
        notesBox.addView(nHdr);
        TextView nTxt = new TextView(this);
        nTxt.setText(info.notes);
        nTxt.setTextColor(Color.parseColor("#E2E8F0"));
        nTxt.setTextSize(12.5f);
        nTxt.setLineSpacing(dp(3), 1f);
        notesBox.addView(nTxt);
        card.addView(notesBox);

        addSpace(card, dp(14));

        // Progress UI
        updateStepText = new TextView(this);
        updateStepText.setText("Ready to download & install cleanly");
        updateStepText.setTextColor(Color.parseColor("#94A3B8"));
        updateStepText.setTextSize(12f);
        card.addView(updateStepText);

        addSpace(card, dp(6));

        updateProgressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        updateProgressBar.setMax(100);
        updateProgressBar.setProgress(0);
        updateProgressBar.setProgressTintList(ColorStateList.valueOf(Color.parseColor("#0EA5E9")));
        updateProgressBar.setProgressBackgroundTintList(ColorStateList.valueOf(Color.parseColor("#1E293B")));
        card.addView(updateProgressBar);

        updateProgressText = new TextView(this);
        updateProgressText.setText("0%");
        updateProgressText.setTextColor(Color.parseColor("#7DD3FC"));
        updateProgressText.setTextSize(11f);
        updateProgressText.setGravity(Gravity.END);
        updateProgressText.setPadding(0, dp(3), 0, 0);
        card.addView(updateProgressText);

        addSpace(card, dp(10));

        // Honest Play Protect tip
        TextView ppTip = new TextView(this);
        ppTip.setText("Tip: When Play Protect shows 'App scan recommended', tap 'Scan app' (or 'More details' → 'Install without scanning').");
        ppTip.setTextColor(Color.parseColor("#FCD34D"));
        ppTip.setTextSize(11f);
        ppTip.setPadding(dp(10), dp(8), dp(10), dp(8));
        GradientDrawable ppBg = new GradientDrawable();
        ppBg.setColor(Color.parseColor("#241908"));
        ppBg.setCornerRadius(dp(12));
        ppBg.setStroke(dp(1), Color.parseColor("#92400E"));
        ppTip.setBackground(ppBg);
        card.addView(ppTip);

        addSpace(card, dp(14));

        // Actions
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        Button laterBtn = createOutlineButton("Later", "#334155", "#CBD5E1", 14);
        laterBtn.setTextSize(13f);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        llp.setMargins(0, 0, dp(8), 0);
        laterBtn.setLayoutParams(llp);
        laterBtn.setOnClickListener(v -> dlg.dismiss());
        btnRow.addView(laterBtn);

        updateInstallBtn = createGradientButton("Install Update", "#0EA5E9", "#4F46E5", 14);
        updateInstallBtn.setTextSize(13f);
        updateInstallBtn.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.4f));
        updateInstallBtn.setOnClickListener(v -> {
            if (!getPackageManager().canRequestPackageInstalls()) {
                pendingOtaInstallInfo = info;
                try {
                    Intent permIntent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(permIntent);
                    Toast.makeText(this, "Allow 'Install unknown apps' once — update continues automatically!", Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(this, "Enable 'Install unknown apps' for this app", Toast.LENGTH_LONG).show();
                }
                return;
            }
            updateInstallBtn.setEnabled(false);
            startOtaDownloadAndInstall(info);
        });
        btnRow.addView(updateInstallBtn);
        card.addView(btnRow);

        outer.addView(card);
        dlg.setContentView(outer);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setLayout(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
        }
        updateDialog = dlg;
        dlg.show();
    }

    private void startOtaDownloadAndInstall(OtaUpdater.UpdateInfo info) {
        if (updateStepText != null) {
            updateStepText.setText("Downloading v" + info.versionName + "...");
            updateStepText.setTextColor(Color.parseColor("#38BDF8"));
        }
        if (otaStatusText != null) {
            otaStatusText.setText("Downloading v" + info.versionName + "... 0%");
            otaStatusText.setTextColor(Color.parseColor("#38BDF8"));
        }
        OtaInstallReceiver.setListener((success, message) -> uiHandler.post(() -> {
            if (otaStatusText != null) {
                otaStatusText.setText(message);
                otaStatusText.setTextColor(Color.parseColor(success ? "#34D399" : "#F87171"));
            }
            if (updateStepText != null) {
                updateStepText.setText(message);
                updateStepText.setTextColor(Color.parseColor(success ? "#34D399" : "#F87171"));
            }
            if (updateInstallBtn != null && !success) {
                updateInstallBtn.setEnabled(true);
            }
        }));
        OtaUpdater.downloadAndInstallAsync(this, info.apkUrl, new OtaUpdater.DownloadCallback() {
            @Override
            public void onProgress(int percent, long downloadedBytes, long totalBytes) {
                uiHandler.post(() -> {
                    int pct = Math.max(0, percent);
                    if (updateProgressBar != null) updateProgressBar.setProgress(pct);
                    if (updateProgressText != null) {
                        if (totalBytes > 0) {
                            updateProgressText.setText(pct + "% (" + (downloadedBytes / 1024) + " / " + (totalBytes / 1024) + " KB)");
                        } else {
                            updateProgressText.setText((downloadedBytes / 1024) + " KB");
                        }
                    }
                    if (otaStatusText != null) {
                        otaStatusText.setText("Downloading v" + info.versionName + "... " + pct + "%");
                    }
                });
            }

            @Override
            public void onDone(boolean launchedInstaller, String message) {
                uiHandler.post(() -> {
                    if (updateStepText != null) {
                        updateStepText.setText(message);
                        updateStepText.setTextColor(Color.parseColor(launchedInstaller ? "#34D399" : "#F87171"));
                    }
                    if (updateInstallBtn != null && !launchedInstaller) {
                        updateInstallBtn.setEnabled(true);
                    }
                    if (otaStatusText != null) {
                        otaStatusText.setText(message);
                        otaStatusText.setTextColor(Color.parseColor(launchedInstaller ? "#34D399" : "#F87171"));
                    }
                    if (!launchedInstaller) {
                        Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    // ==================== SHARED DESIGN HELPERS ====================

    private GradientDrawable createInputBg() {
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(Color.parseColor("#080D1B"));
        inputBg.setCornerRadius(dp(14));
        inputBg.setStroke(dp(1), Color.parseColor("#29395A"));
        return inputBg;
    }

    private void styleTab(LinearLayout tab, TextView tag, TextView title, boolean selected, String c1, String c2) {
        if (selected) {
            GradientDrawable bg = new GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[]{Color.parseColor(c1), Color.parseColor(c2)});
            bg.setCornerRadius(dp(14));
            tab.setBackground(bg);
            tag.setTextColor(Color.parseColor("#E0F2FE"));
            title.setTextColor(Color.WHITE);
        } else {
            tab.setBackgroundColor(Color.TRANSPARENT);
            tag.setTextColor(Color.parseColor("#64748B"));
            title.setTextColor(Color.parseColor("#94A3B8"));
        }
    }

    private TextView createSectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#7DD3FC"));
        tv.setTextSize(10.5f);
        tv.setLetterSpacing(0.10f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, 0, 0, dp(12));
        return tv;
    }

    private TextView createKpiTile(LinearLayout row, String label, String accentHex,
                                   String bgHex, String strokeHex, boolean isLast) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(8), dp(14), dp(8), dp(14));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(bgHex));
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), Color.parseColor(strokeHex));
        tile.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        if (!isLast) lp.setMargins(0, 0, dp(8), 0);
        tile.setLayoutParams(lp);

        TextView val = new TextView(this);
        val.setText("0");
        val.setTextColor(Color.parseColor(accentHex));
        val.setTextSize(23f);
        val.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tile.addView(val);

        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(Color.parseColor("#94A3B8"));
        lbl.setTextSize(9.5f);
        lbl.setLetterSpacing(0.06f);
        lbl.setTypeface(Typeface.DEFAULT_BOLD);
        lbl.setPadding(0, dp(3), 0, 0);
        tile.addView(lbl);

        row.addView(tile);
        return val;
    }

    private LinearLayout createOptionRow(String titleStr, String subStr, boolean initial,
                                         android.widget.CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        textCol.setPadding(0, 0, dp(12), 0);

        TextView t = new TextView(this);
        t.setText(titleStr);
        t.setTextColor(Color.WHITE);
        t.setTextSize(14f);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        textCol.addView(t);

        TextView s = new TextView(this);
        s.setText(subStr);
        s.setTextColor(Color.parseColor("#64748B"));
        s.setTextSize(11.5f);
        s.setPadding(0, dp(2), 0, 0);
        textCol.addView(s);
        row.addView(textCol);

        Switch sw = new Switch(this);
        sw.setChecked(initial);
        sw.setThumbTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{Color.parseColor("#FFFFFF"), Color.parseColor("#94A3B8")}));
        sw.setTrackTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{Color.parseColor("#0EA5E9"), Color.parseColor("#1E293B")}));
        sw.setOnCheckedChangeListener(listener);
        row.addView(sw);
        return row;
    }

    private View createDivider() {
        View v = new View(this);
        v.setBackgroundColor(Color.parseColor("#1A2644"));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1);
        lp.setMargins(0, dp(2), 0, dp(2));
        v.setLayoutParams(lp);
        return v;
    }

    private LinearLayout createCard(String bgHex, String strokeHex, int radiusDp) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(bgHex));
        bg.setCornerRadius(dp(radiusDp));
        bg.setStroke(dp(1), Color.parseColor(strokeHex));
        card.setBackground(bg);
        return card;
    }

    private Button createGradientButton(String text, String c1, String c2, int radiusDp) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setTextColor(Color.WHITE);
        btn.setAllCaps(false);
        btn.setTextSize(14f);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        btn.setPadding(dp(16), dp(13), dp(16), dp(13));
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Color.parseColor(c1), Color.parseColor(c2)});
        gd.setCornerRadius(dp(radiusDp));
        Drawable ripple = new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), gd, null);
        btn.setBackground(ripple);
        return btn;
    }

    private Button createOutlineButton(String text, String strokeHex, String textHex, int radiusDp) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setTextColor(Color.parseColor(textHex));
        btn.setAllCaps(false);
        btn.setTextSize(13f);
        btn.setPadding(dp(14), dp(11), dp(14), dp(11));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor("#0A1020"));
        gd.setCornerRadius(dp(radiusDp));
        gd.setStroke(dp(1), Color.parseColor(strokeHex));
        Drawable ripple = new RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), gd, null);
        btn.setBackground(ripple);
        return btn;
    }

    private void addSpace(LinearLayout parent, int px) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, px));
        parent.addView(v);
    }
}
