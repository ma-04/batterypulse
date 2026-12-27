package io.github.batterypulse.capture;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Starts a due auto capture, and sets the alarm again after a reboot or app update. */
public class AutoCaptureReceiver extends BroadcastReceiver {

    static final String ACTION_DUE = "io.github.batterypulse.AUTO_CAPTURE_DUE";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (ACTION_DUE.equals(intent.getAction())) {
            AutoCapture.onDue(context);
        } else if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
            AutoCapture.arm(context);
        }
    }
}
