package com.ekartauto.helper;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Pure-Android-SDK Over-The-Air (OTA) updater.
 * Reads update.json -> downloads EkartFastHelper.apk -> commits via PackageInstaller.Session.
 */
public class OtaUpdater {
    public static class UpdateInfo {
        public final int versionCode;
        public final String versionName;
        public final String apkUrl;
        public final String notes;

        public UpdateInfo(int versionCode, String versionName, String apkUrl, String notes) {
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.apkUrl = apkUrl;
            this.notes = notes;
        }
    }

    public interface CheckCallback {
        void onResult(boolean ok, boolean hasUpdate, UpdateInfo info, String message);
    }

    public interface DownloadCallback {
        void onProgress(int percent, long downloadedBytes, long totalBytes);
        void onDone(boolean launchedInstaller, String message);
    }

    public static void checkForUpdateAsync(String manifestUrl, int currentVersionCode, CheckCallback cb) {
        if (manifestUrl == null || manifestUrl.trim().isEmpty()) {
            cb.onResult(false, false, null, "No Update URL configured");
            return;
        }
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                String cleanUrl = manifestUrl.trim();
                String fetchUrl = cleanUrl + (cleanUrl.contains("?") ? "&t=" : "?t=") + System.currentTimeMillis();
                conn = openFollowingRedirects(fetchUrl, 6000, 9000, true);
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    cb.onResult(false, false, null, "HTTP " + code);
                    return;
                }
                BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();

                JSONObject json = new JSONObject(sb.toString());
                int remoteCode = json.optInt("versionCode", 0);
                String remoteName = json.optString("versionName", String.valueOf(remoteCode));
                String apkUrl = json.optString("apkUrl", "").trim();
                String notes = json.optString("notes", "Bug fixes and improvements");

                if (apkUrl.isEmpty()) {
                    cb.onResult(false, false, null, "Manifest missing apkUrl");
                    return;
                }
                UpdateInfo info = new UpdateInfo(remoteCode, remoteName, apkUrl, notes);
                boolean hasUpdate = remoteCode > currentVersionCode;
                cb.onResult(true, hasUpdate, info,
                        hasUpdate ? ("New version v" + remoteName + " available") : "Already on latest version");
            } catch (Exception e) {
                cb.onResult(false, false, null, e.getClass().getSimpleName() + ": " + e.getMessage());
            } finally {
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    public static void downloadAndInstallAsync(Context context, String apkUrl, DownloadCallback cb) {
        final Context appCtx = context.getApplicationContext();
        new Thread(() -> {
            HttpURLConnection conn = null;
            PackageInstaller.Session session = null;
            try {
                conn = openFollowingRedirects(apkUrl.trim(), 8000, 30000, false);
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    cb.onDone(false, "Download failed: HTTP " + code);
                    return;
                }
                long total = conn.getContentLengthLong();
                PackageInstaller installer = appCtx.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                        PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                params.setAppPackageName(appCtx.getPackageName());
                params.setInstallReason(PackageManager.INSTALL_REASON_USER);
                params.setInstallLocation(PackageInfo.INSTALL_LOCATION_AUTO);
                int sessionId = installer.createSession(params);
                session = installer.openSession(sessionId);

                try (InputStream in = conn.getInputStream();
                     OutputStream out = session.openWrite("ekart_update.apk", 0, total > 0 ? total : -1)) {
                    byte[] buf = new byte[32768];
                    long readSum = 0;
                    int lastPct = -1;
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        out.write(buf, 0, n);
                        readSum += n;
                        if (total > 0) {
                            int pct = (int) Math.min(99L, (readSum * 100L) / total);
                            if (pct != lastPct) {
                                lastPct = pct;
                                cb.onProgress(pct, readSum, total);
                            }
                        } else {
                            cb.onProgress(-1, readSum, -1L);
                        }
                    }
                    session.fsync(out);
                }
                cb.onProgress(100, total, total);

                Intent intent = new Intent(appCtx, OtaInstallReceiver.class);
                int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE;
                PendingIntent pending = PendingIntent.getBroadcast(appCtx, 1001, intent, flags);
                session.commit(pending.getIntentSender());
                session.close();
                session = null;
                cb.onDone(true, "Installer opened — tap Update!");
            } catch (Exception e) {
                if (session != null) {
                    try { session.abandon(); } catch (Exception ignored) {}
                }
                cb.onDone(false, e.getClass().getSimpleName() + ": " + e.getMessage());
            } finally {
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    private static HttpURLConnection openFollowingRedirects(String urlStr, int connTimeout, int readTimeout, boolean isJsonApi) throws Exception {
        String current = urlStr;
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(current).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(connTimeout);
            c.setReadTimeout(readTimeout);
            c.setRequestProperty("Cache-Control", "no-cache");
            c.setRequestProperty("User-Agent", "EkartFastHelper");
            if (isJsonApi && current.contains("api.github.com")) {
                c.setRequestProperty("Accept", "application/vnd.github.raw+json");
            }
            int code = c.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == 307 || code == 308) {
                String next = c.getHeaderField("Location");
                c.disconnect();
                if (next == null || next.isEmpty()) break;
                current = new URL(new URL(current), next).toString();
                continue;
            }
            return c;
        }
        HttpURLConnection c = (HttpURLConnection) new URL(current).openConnection();
        c.setConnectTimeout(connTimeout);
        c.setReadTimeout(readTimeout);
        c.setRequestProperty("User-Agent", "EkartFastHelper");
        if (isJsonApi && current.contains("api.github.com")) {
            c.setRequestProperty("Accept", "application/vnd.github.raw+json");
        }
        return c;
    }
}
