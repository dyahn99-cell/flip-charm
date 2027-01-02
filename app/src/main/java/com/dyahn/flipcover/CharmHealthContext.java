package com.dyahn.flipcover;

import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;

/**
 * Lightweight, zero-battery-drain Watch health context reader (steps + heart rate).
 * Samples once briefly when WatchCharm opens and unregisters immediately.
 */
public final class CharmHealthContext {
    private static volatile int lastSteps = -1;
    private static volatile int lastHeartRate = -1;
    private static volatile long lastSampleMs = 0L;

    private CharmHealthContext() {}

    public static void refreshAsync(Context ctx) {
        if (ctx == null) return;
        if (!ctx.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WATCH)) return;
        long now = System.currentTimeMillis();
        if (now - lastSampleMs < 60_000L) return;
        lastSampleMs = now;

        final SensorManager sm = (SensorManager) ctx.getApplicationContext().getSystemService(Context.SENSOR_SERVICE);
        if (sm == null) return;

        Sensor stepSensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
        Sensor hrSensor = sm.getDefaultSensor(Sensor.TYPE_HEART_RATE);
        if (stepSensor == null && hrSensor == null) return;

        final SensorEventListener listener = new SensorEventListener() {
            @Override
            public void onSensorChanged(SensorEvent event) {
                if (event == null || event.values == null || event.values.length == 0) return;
                if (event.sensor.getType() == Sensor.TYPE_STEP_COUNTER) {
                    int v = Math.round(event.values[0]);
                    if (v >= 0) lastSteps = v;
                } else if (event.sensor.getType() == Sensor.TYPE_HEART_RATE) {
                    int hr = Math.round(event.values[0]);
                    if (hr > 35 && hr < 220) lastHeartRate = hr;
                }
            }

            @Override
            public void onAccuracyChanged(Sensor sensor, int accuracy) {}
        };

        try {
            if (stepSensor != null) sm.registerListener(listener, stepSensor, SensorManager.SENSOR_DELAY_NORMAL);
            if (hrSensor != null) sm.registerListener(listener, hrSensor, SensorManager.SENSOR_DELAY_NORMAL);
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                try { sm.unregisterListener(listener); } catch (Exception ignored) {}
            }, 3500L);
        } catch (Exception ignored) {}
    }

    public static String getPromptSnippet() {
        if (lastSteps < 0 && lastHeartRate < 0) return "";
        StringBuilder sb = new StringBuilder(" [워치 컨디션: ");
        boolean needComma = false;
        if (lastSteps >= 0) {
            sb.append("누적 걸음 ").append(lastSteps).append("보");
            needComma = true;
        }
        if (lastHeartRate > 0) {
            if (needComma) sb.append(", ");
            sb.append("최근 심박 ").append(lastHeartRate).append("bpm");
        }
        sb.append("]");
        return sb.toString();
    }
}
