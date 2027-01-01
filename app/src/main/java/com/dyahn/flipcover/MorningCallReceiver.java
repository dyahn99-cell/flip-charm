package com.dyahn.flipcover;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.util.Log;

/**
 * Fires at the exact scheduled AI Morning Call time, wakes the Flip 3 cover screen,
 * and launches the live AI character morning wake-up greeting!
 */
public final class MorningCallReceiver extends BroadcastReceiver {
    private static final String TAG = "MorningCallReceiver";
    public static final String EXTRA_LABEL = "morning_call_label";
    public static final String EXTRA_IS_TIMER = "is_timer";

    @Override
    @SuppressWarnings("deprecation")
    public void onReceive(Context context, Intent intent) {
        boolean isTimer = intent != null && intent.getBooleanExtra(EXTRA_IS_TIMER, false);
        String label = intent != null ? intent.getStringExtra(EXTRA_LABEL) : null;
        if (label == null || label.trim().isEmpty()) label = isTimer ? "타이머" : "알람";
        Log.i(TAG, "Charm Alarm/Timer triggered! isTimer=" + isTimer + " label=" + label);

        if (isTimer) {
            CharmAlarmTools.clearStoredTimer(context);
            if (!label.contains("타이머")) label = label + " 타이머";
        } else {
            CharmAlarmTools.clearStoredMorningCall(context);
        }

        try {
            PowerManager pm = context.getSystemService(PowerManager.class);
            if (pm != null) {
                PowerManager.WakeLock wl = pm.newWakeLock(
                        PowerManager.FULL_WAKE_LOCK
                                | PowerManager.ACQUIRE_CAUSES_WAKEUP
                                | PowerManager.ON_AFTER_RELEASE,
                        "FlipCharm:MorningCallWake");
                wl.acquire(12000L);
            }
        } catch (Exception e) {
            Log.w(TAG, "WakeLock warning", e);
        }

        CoverOverlayService.triggerMorningCall(label);
    }
}
