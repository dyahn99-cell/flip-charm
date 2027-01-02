package com.dyahn.flipcover;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Proactive Push Watcher (Phase 1):
 * Listens to ntfy.sh/<topic>/json (works anywhere outside home Wi-Fi!) AND Mac bridge /events,
 * posting native Wear OS / Android heads-up notifications with [승인] / [중단] action buttons.
 */
public final class CharmPushWatcher {
    private static final String TAG = "CharmPushWatcher";
    private static final String CHANNEL_ID = "flipcharm_proactive";
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static int nextNotifId = 7100;

    private CharmPushWatcher() {}

    public static void ensureStarted(Context ctx) {
        if (!RUNNING.compareAndSet(false, true)) return;
        final Context appCtx = ctx.getApplicationContext();
        ensureChannel(appCtx);

        // Thread 1: ntfy.sh streaming JSON listener (works remotely on LTE/any Wi-Fi!)
        new Thread(() -> runNtfyLoop(appCtx), "FlipCharm-Ntfy").start();
    }

    /** Quick one-shot check of Mac bridge /events (called when WatchCharm opens). */
    public static void pollBridgeEventsOnce(Context ctx) {
        final Context appCtx = ctx.getApplicationContext();
        ensureChannel(appCtx);
        new Thread(() -> {
            try {
                int since = WidgetStore.getLastEventId(appCtx);
                JSONArray events = CharmMacBridge.fetchEventsSince(appCtx, since);
                if (events == null) return;
                for (int i = 0; i < events.length(); i++) {
                    JSONObject ev = events.optJSONObject(i);
                    if (ev != null) {
                        postProactiveNotification(appCtx,
                                ev.optString("title", "맥북 알림"),
                                ev.optString("message", ""),
                                ev.optBoolean("requireApproval", false),
                                ev.optString("requestId", ""));
                    }
                }
            } catch (Exception ignored) {}
        }, "FlipCharm-EventPoll").start();
    }

    private static void runNtfyLoop(Context ctx) {
        while (RUNNING.get()) {
            String topic = WidgetStore.getNtfyTopic(ctx);
            if (topic == null || topic.isEmpty()) {
                // Try syncing topic from Mac bridge
                CharmMacBridge.resolveActiveBaseUrl(ctx);
                topic = WidgetStore.getNtfyTopic(ctx);
            }
            if (topic == null || topic.isEmpty()) {
                sleepQuietly(15000L);
                continue;
            }
            HttpURLConnection conn = null;
            try {
                URL url = new URL("https://ntfy.sh/" + topic + "/json?since=now");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(0); // Streaming connection
                if (conn.getResponseCode() != 200) {
                    sleepQuietly(15000L);
                    continue;
                }
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while (RUNNING.get() && (line = br.readLine()) != null) {
                        line = line.trim();
                        if (line.isEmpty()) continue;
                        try {
                            JSONObject wrapper = new JSONObject(line);
                            if (!"message".equals(wrapper.optString("event"))) continue;
                            String rawMsg = wrapper.optString("message", "").trim();
                            if (rawMsg.startsWith("{")) {
                                JSONObject ev = new JSONObject(rawMsg);
                                postProactiveNotification(ctx,
                                        ev.optString("title", "맥북 알림"),
                                        ev.optString("message", ""),
                                        ev.optBoolean("requireApproval", false),
                                        ev.optString("requestId", ""));
                            } else {
                                postProactiveNotification(ctx,
                                        wrapper.optString("title", "FlipCharm 알림"),
                                        rawMsg, false, "");
                            }
                        } catch (Exception e) {
                            Log.w(TAG, "ntfy parse error", e);
                        }
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "ntfy stream reconnect: " + e.getMessage());
                sleepQuietly(10000L);
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
    }

    public static void postProactiveNotification(Context ctx, String title, String message,
                                                 boolean requireApproval, String requestId) {
        ensureChannel(ctx);
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return;

        int notifId = nextNotifId++;
        if (message != null && !message.isEmpty()) {
            WidgetStore.setLastMacResult(ctx, title + ": " + message);
        }

        Intent openIntent = new Intent(ctx, WatchCharmActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(ctx, notifId, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder nb = new Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title != null && !title.isEmpty() ? title : "FlipCharm 맥북 알림")
                .setContentText(message != null ? message : "")
                .setStyle(new Notification.BigTextStyle().bigText(message != null ? message : ""))
                .setContentIntent(openPi)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_MESSAGE);

        if (requireApproval) {
            Intent appIntent = new Intent(ctx, CharmApprovalReceiver.class);
            appIntent.setAction(CharmApprovalReceiver.ACTION_APPROVE);
            appIntent.putExtra(CharmApprovalReceiver.EXTRA_REQUEST_ID, requestId);
            appIntent.putExtra(CharmApprovalReceiver.EXTRA_NOTIF_ID, notifId);
            PendingIntent appPi = PendingIntent.getBroadcast(ctx, notifId * 2, appIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Intent rejIntent = new Intent(ctx, CharmApprovalReceiver.class);
            rejIntent.setAction(CharmApprovalReceiver.ACTION_REJECT);
            rejIntent.putExtra(CharmApprovalReceiver.EXTRA_REQUEST_ID, requestId);
            rejIntent.putExtra(CharmApprovalReceiver.EXTRA_NOTIF_ID, notifId);
            PendingIntent rejPi = PendingIntent.getBroadcast(ctx, notifId * 2 + 1, rejIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            nb.addAction(new Notification.Action.Builder(null, "✓ 승인", appPi).build());
            nb.addAction(new Notification.Action.Builder(null, "✕ 중단", rejPi).build());
        }

        nm.notify(notifId, nb.build());
        try {
            Vibrator vib = ctx.getSystemService(Vibrator.class);
            if (vib != null && vib.hasVibrator()) {
                vib.vibrate(VibrationEffect.createWaveform(new long[]{0, 60, 80, 90}, -1));
            }
        } catch (Exception ignored) {}
    }

    private static void ensureChannel(Context ctx) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = ctx.getSystemService(NotificationManager.class);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "맥북 에이전트 완료·승인 알림", NotificationManager.IMPORTANCE_HIGH);
                ch.enableVibration(true);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private static void sleepQuietly(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }
}
