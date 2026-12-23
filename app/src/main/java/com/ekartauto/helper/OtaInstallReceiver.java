package com.ekartauto.helper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

/**
 * Receives PackageInstaller commit results and opens Android's native Update prompt.
 */
public class OtaInstallReceiver extends BroadcastReceiver {
    public interface StatusListener {
        void onInstallStatus(boolean success, String message);
    }

    private static volatile StatusListener listener;

    public static void setListener(StatusListener l) {
        listener = l;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1);
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    context.startActivity(confirm);
                } catch (Exception e) {
                    notifyListener(false, "Cannot open installer: " + e.getMessage());
                }
            }
            return;
        }

        if (status == PackageInstaller.STATUS_SUCCESS) {
            Toast.makeText(context, "Ekart Fast Helper updated!", Toast.LENGTH_SHORT).show();
            notifyListener(true, "Update installed successfully");
        } else {
            String err = (msg != null && !msg.isEmpty()) ? msg : ("Install status " + status);
            notifyListener(false, err);
        }
    }

    private void notifyListener(boolean ok, String msg) {
        StatusListener l = listener;
        if (l != null) {
            l.onInstallStatus(ok, msg);
        }
    }
}
