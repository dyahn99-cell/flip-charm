package com.dyahn.flipcover;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * Crash-proof microphone + camera foreground service for Android 15.
 * Guarantees startForeground() ALWAYS runs before stopSelf() so
 * ForegroundServiceDidNotStartInTimeException can never occur.
 */
public final class VoiceSessionService extends Service {
    private static final String TAG = "VoiceSessionService";
    private static final String CHANNEL_ID = "flipcover_voice";
    private static final String EXTRA_WITH_CAMERA = "with_camera";
    private static final int NOTIF_ID = 3001;

    private static volatile boolean startedForeground = false;
    private static volatile boolean pendingStop = false;

    public static void start(Context ctx) {
        start(ctx, false);
    }

    public static void start(Context ctx, boolean withCamera) {
        pendingStop = false;
        Intent i = new Intent(ctx, VoiceSessionService.class);
        i.putExtra(EXTRA_WITH_CAMERA, withCamera);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Exception e) {
            Log.w(TAG, "startForegroundService warning", e);
        }
    }

    public static void stop(Context ctx) {
        if (!startedForeground) {
            // Defer stop until onStartCommand completes startForeground()!
            pendingStop = true;
            return;
        }
        pendingStop = false;
        try {
            ctx.stopService(new Intent(ctx, VoiceSessionService.class));
        } catch (Exception ignored) {}
    }

    private Notification buildNotification(boolean withCamera) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "FlipCharm 실시간 음성·비전", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle(withCamera ? "FlipCharm AI 비전 카메라" : "FlipCharm AI 참 대화 중")
                .setContentText(withCamera
                        ? "커버 화면에서 AI 비전 카메라가 실행 중입니다."
                        : "커버 화면에서 실시간 음성 대화가 활성화되어 있습니다.")
                .setSmallIcon(R.drawable.ic_launcher)
                .setOngoing(true)
                .build();
    }

    private void promoteForeground(boolean withCamera) {
        Notification notif = buildNotification(withCamera);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            int micType = (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                    ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : 0;
            int camType = (withCamera && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                    ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA : 0;
            int wanted = micType | camType;
            try {
                if (wanted != 0) {
                    startForeground(NOTIF_ID, notif, wanted);
                } else {
                    startForeground(NOTIF_ID, notif);
                }
                startedForeground = true;
                return;
            } catch (Exception e) {
                Log.w(TAG, "startForeground(" + wanted + ") fallback to mic-only: " + e.getMessage());
            }
            try {
                if (micType != 0) {
                    startForeground(NOTIF_ID, notif, micType);
                } else {
                    startForeground(NOTIF_ID, notif);
                }
                startedForeground = true;
                return;
            } catch (Exception e2) {
                Log.e(TAG, "startForeground fallback failed", e2);
            }
        }
        try {
            startForeground(NOTIF_ID, notif);
            startedForeground = true;
        } catch (Exception e) {
            Log.e(TAG, "startForeground base failed", e);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        promoteForeground(false);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        boolean withCamera = intent != null && intent.getBooleanExtra(EXTRA_WITH_CAMERA, false);
        promoteForeground(withCamera);
        if (pendingStop) {
            pendingStop = false;
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        startedForeground = false;
        pendingStop = false;
        super.onDestroy();
        try { stopForeground(STOP_FOREGROUND_REMOVE); } catch (Exception ignored) {}
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
