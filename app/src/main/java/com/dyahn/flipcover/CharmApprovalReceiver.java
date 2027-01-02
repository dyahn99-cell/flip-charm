package com.dyahn.flipcover;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

/**
 * Handles interactive [승인] / [중단] action button clicks from Watch 4 / Z Flip proactive notifications.
 */
public class CharmApprovalReceiver extends BroadcastReceiver {
    public static final String ACTION_APPROVE = "com.dyahn.flipcover.ACTION_APPROVE";
    public static final String ACTION_REJECT = "com.dyahn.flipcover.ACTION_REJECT";
    public static final String EXTRA_REQUEST_ID = "request_id";
    public static final String EXTRA_NOTIF_ID = "notif_id";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        String reqId = intent.getStringExtra(EXTRA_REQUEST_ID);
        int notifId = intent.getIntExtra(EXTRA_NOTIF_ID, 0);
        boolean isApprove = ACTION_APPROVE.equals(action);
        String decision = isApprove ? "approved" : "rejected";

        if (notifId != 0) {
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (nm != null) nm.cancel(notifId);
        }

        final Context appCtx = context.getApplicationContext();
        final PendingResult pr = goAsync();
        new Thread(() -> {
            try {
                boolean ok = CharmMacBridge.sendApproval(appCtx, reqId, decision);
                String msg = ok
                        ? (isApprove ? "맥북 작업 승인 완료!" : "맥북 작업 중단 요청됨")
                        : "맥북 연결 실패 (승인 전송 못함)";
                new Handler(Looper.getMainLooper()).post(() ->
                        Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show());
            } finally {
                pr.finish();
            }
        }, "FlipCharm-Approve").start();
    }
}
