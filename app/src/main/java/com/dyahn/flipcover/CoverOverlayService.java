package com.dyahn.flipcover;

import android.accessibilityservice.AccessibilityService;
import android.animation.ValueAnimator;
import android.app.ActivityOptions;
import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraManager;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class CoverOverlayService extends AccessibilityService {
    private static final String TAG = "FlipCoverService";
    private static volatile CoverOverlayService instance;

    private static final String[] MOOD_QUOTES = new String[]{
            "기분 좋아요 ✦",
            "반가워요 ♥",
            "무슨 얘기 할까요?",
            "여기에 있어요 ✦",
            "오늘도 화이팅!"
    };

    private final Handler handler = new Handler(Looper.getMainLooper());
    private DisplayManager displayManager;
    private Display coverDisplay;
    private Context coverDisplayCtx;
    private Context coverWindowCtx;
    private WindowManager coverWm;
    private AppWidgetManager appWidgetManager;
    private AppWidgetHost widgetHost;
    private GeminiLiveClient liveClient;
    private FreeHybridVoiceClient hybridClient;

    private View deckRoot;
    private View pillRoot;
    private View floatingControls;
    private TextView volumeHudView;
    private CoverVisionOverlay visionOverlay;
    private View visionOverlayView;
    private boolean yieldedToSystemOverlay = false;
    private long lastCamInterceptMs = 0L;
    private long lastWakeInterceptMs = 0L;
    private volatile boolean rearCameraBusyExternal = false;
    private volatile boolean pendingVisionAfterCamRelease = false;
    private CameraManager cameraManager;
    private AudioManager audioManager;
    private SensorManager sensorManager;
    private Sensor accelerometer;
    private boolean sensorRegistered = false;
    private long lastShakeMs = 0L;
    private boolean wasFaceDown = false;
    private long incomingMsgBannerUntilMs = 0L;
    private String incomingMsgBannerText = "";

    private final SensorEventListener motionListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (event == null || event.values == null || event.values.length < 3) return;
            float x = event.values[0], y = event.values[1], z = event.values[2];
            double mag = Math.sqrt(x * x + y * y + z * z);

            // 1. Shake detection -> adorable dizzy @_@ reaction!
            long now = System.currentTimeMillis();
            if (mag > 16.5 && now - lastShakeMs > 2600L && !isAnyVoiceActive()) {
                lastShakeMs = now;
                if (liveAvatarView != null) {
                    liveAvatarView.triggerDizzyShake();
                }
                showTemporaryMood(liveStatusView != null ? liveStatusView : robotBadgeView,
                        "으악 어지러워요! @_@", 0xFFFFAE6B, liveStatusView == null);
                try {
                    Vibrator vib = getSystemService(Vibrator.class);
                    if (vib != null && vib.hasVibrator()) {
                        vib.vibrate(VibrationEffect.createOneShot(40L, VibrationEffect.DEFAULT_AMPLITUDE));
                    }
                } catch (Exception ignored) {}
            }

            // 2. Face-down sleep mode (cover screen flipped onto desk)
            boolean faceDown = (z < -8.2f && Math.abs(x) < 3.5f && Math.abs(y) < 3.5f);
            if (faceDown && !wasFaceDown) {
                wasFaceDown = true;
                if (isAnyVoiceActive()) stopAllVoiceSessions();
                if (liveAvatarView != null) liveAvatarView.setFaceDownSleep(true);
            } else if (!faceDown && wasFaceDown && z > -4.0f) {
                wasFaceDown = false;
                if (liveAvatarView != null) liveAvatarView.setFaceDownSleep(false);
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    };

    private void registerMotionSensor() {
        if (sensorRegistered || sensorManager == null || accelerometer == null) return;
        try {
            sensorManager.registerListener(motionListener, accelerometer, SensorManager.SENSOR_DELAY_UI);
            sensorRegistered = true;
        } catch (Exception ignored) {}
    }

    private void unregisterMotionSensor() {
        if (!sensorRegistered || sensorManager == null) return;
        try {
            sensorManager.unregisterListener(motionListener);
        } catch (Exception ignored) {}
        sensorRegistered = false;
    }

    private final AudioManager.AudioRecordingCallback audioRecordingCallback =
            new AudioManager.AudioRecordingCallback() {
                @Override
                public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) {
                    if (configs == null || configs.isEmpty()) return;
                    if (!WidgetStore.isVoiceWakeIntercept(CoverOverlayService.this)) return;
                    if (isAnyVoiceActive() || (visionOverlay != null && visionOverlay.isOpen())) return;
                    if (!isFoldedForWakeIntercept()) return;
                    // Ignore phone calls!
                    if (audioManager != null) {
                        int mode = audioManager.getMode();
                        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
                                || mode == AudioManager.MODE_RINGTONE) {
                            return;
                        }
                    }
                    long now = System.currentTimeMillis();
                    if (now - lastWakeInterceptMs < 3500L) return;
                    Log.i(TAG, "External mic recording detected while folded (Hey Google / Bixby DSP) -> intercepting to FlipCharm!");
                    handler.postDelayed(() -> {
                        if (!isAnyVoiceActive() && (visionOverlay == null || !visionOverlay.isOpen())
                                && isFoldedForWakeIntercept()) {
                            interceptVoiceWakeToCharm();
                        }
                    }, 90L);
                }
            };

    private boolean isFoldedForWakeIntercept() {
        if (coverDisplay != null && coverDisplay.getState() == Display.STATE_ON) {
            return true;
        }
        if (displayManager != null) {
            Display mainDisp = displayManager.getDisplay(Display.DEFAULT_DISPLAY);
            if (mainDisp != null && mainDisp.getState() != Display.STATE_ON) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("deprecation")
    private void interceptVoiceWakeToCharm() {
        long now = System.currentTimeMillis();
        if (now - lastWakeInterceptMs < 3500L) return;
        lastWakeInterceptMs = now;
        if (isAnyVoiceActive()) return;

        Log.i(TAG, "Intercepting Hey Google / Bixby DSP wake -> launching FlipCharm Gemini Live!");
        // 1. Wake up cover display immediately even if screen was completely OFF
        try {
            PowerManager pm = getSystemService(PowerManager.class);
            if (pm != null) {
                PowerManager.WakeLock wl = pm.newWakeLock(
                        PowerManager.FULL_WAKE_LOCK
                                | PowerManager.ACQUIRE_CAUSES_WAKEUP
                                | PowerManager.ON_AFTER_RELEASE,
                        "FlipCharm:VoiceWake");
                wl.acquire(6000L);
            }
        } catch (Exception ignored) {}

        // 2. Suppress Google Assistant / Bixby overlay so it releases the mic immediately
        performGlobalAction(GLOBAL_ACTION_BACK);
        handler.postDelayed(() -> performGlobalAction(GLOBAL_ACTION_HOME), 80L);

        // 3. Gentle haptic confirmation + cheerful avatar bounce
        try {
            Vibrator vib = getSystemService(Vibrator.class);
            if (vib != null && vib.hasVibrator()) {
                vib.vibrate(VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE));
            }
        } catch (Exception ignored) {}

        if (deckRoot == null) {
            userCollapsedThisWake = false;
            showDeck();
        } else {
            yieldedToSystemOverlay = false;
            deckRoot.setVisibility(View.VISIBLE);
            resumeAllAnimations();
        }
        scrollToPage(0);
        if (liveAvatarView != null) {
            liveAvatarView.triggerPetHappiness();
        }
        updateLiveStatusUi(GeminiLiveClient.State.CONNECTING, "불렀어요? 연결 중 ✦");

        // 4. Launch hands-free Gemini Live right after Google/Bixby releases the mic (~340ms)
        handler.postDelayed(() -> {
            if (!isAnyVoiceActive()) {
                toggleHandsFreeGeminiLive();
            }
        }, 340L);
    }

    private final CameraManager.AvailabilityCallback cameraAvailCallback =
            new CameraManager.AvailabilityCallback() {
                @Override
                public void onCameraUnavailable(String cameraId) {
                    if (!"0".equals(cameraId)) return;
                    if (visionOverlay != null && visionOverlay.isOpen()) return;
                    rearCameraBusyExternal = true;
                    Log.i(TAG, "Camera 0 claimed externally; checking folded cover state...");
                    handler.postDelayed(() -> {
                        if (!rearCameraBusyExternal) return;
                        if (visionOverlay != null && visionOverlay.isOpen()) return;
                        if (isCoverScreenActive()) {
                            handleExternalCoverCameraDetected();
                        }
                    }, 120L);
                }

                @Override
                public void onCameraAvailable(String cameraId) {
                    if (!"0".equals(cameraId)) return;
                    rearCameraBusyExternal = false;
                    if (pendingVisionAfterCamRelease) {
                        pendingVisionAfterCamRelease = false;
                        Log.i(TAG, "Camera 0 released by Samsung Camera -> opening FlipCharm AI Vision!");
                        handler.postDelayed(() -> {
                            if (isCoverScreenActive() && (visionOverlay == null || !visionOverlay.isOpen())) {
                                openVisionCamera();
                            }
                        }, 80L);
                    } else if (yieldedToSystemOverlay && deckRoot != null) {
                        yieldedToSystemOverlay = false;
                        deckRoot.setVisibility(View.VISIBLE);
                        resumeAllAnimations();
                        updateClockText();
                    }
                }
            };

    private void handleExternalCoverCameraDetected() {
        long now = System.currentTimeMillis();
        if (WidgetStore.isPowerDoubleVision(this)) {
            if (now - lastCamInterceptMs < 1800L) return;
            lastCamInterceptMs = now;
            Log.i(TAG, "Power double-click cover camera intercepted -> switching to FlipCharm AI Vision!");
            pendingVisionAfterCamRelease = true;
            VoiceSessionService.start(this, true);
            // Dismiss Samsung Quick Shot Cover Camera cleanly so Camera 0 is released immediately
            performGlobalAction(GLOBAL_ACTION_HOME);
            handler.postDelayed(() -> {
                if (pendingVisionAfterCamRelease) {
                    performGlobalAction(GLOBAL_ACTION_BACK);
                }
            }, 140L);
            // Safety fallback in case camera already became available before callback
            handler.postDelayed(() -> {
                if (pendingVisionAfterCamRelease) {
                    pendingVisionAfterCamRelease = false;
                    if (isCoverScreenActive() && (visionOverlay == null || !visionOverlay.isOpen())) {
                        openVisionCamera();
                    }
                }
            }, 650L);
        } else if (deckRoot != null) {
            closeVisionCamera(false);
            yieldedToSystemOverlay = true;
            pauseAllAnimations();
            deckRoot.setVisibility(View.GONE);
        }
    }
    private HorizontalScrollView pagerScroll;
    private LinearLayout dotsContainer;
    private TextView clockView;
    private TextView pageTitleView;
    private CharmAvatarView liveAvatarView;
    private CharmOverlayViews.CharmMicButton liveMicButton;
    private TextView deskMicPill;
    private TextView liveStatusView;
    private TextView userBubbleView;
    private TextView robotBadgeView;
    private TextView connBadgeView;
    private TextView connBadgeChatView;
    private TextView chatTimerChipView;
    private TextView coverWeatherView;
    private TextView idleAlertView;
    private View idleDashboardBox;
    private View activeChatBox;
    private final Runnable returnToIdleTask = () -> {
        if (!isVoiceCurrentlyBusy() && idleDashboardBox != null && activeChatBox != null) {
            activeChatBox.setVisibility(View.GONE);
            idleDashboardBox.setVisibility(View.VISIBLE);
            if (userBubbleView != null) {
                userBubbleView.setText("");
                userBubbleView.setVisibility(View.GONE);
            }
            updateClockText();
        }
    };

    private final List<TextView> charmClockViews = new ArrayList<>();
    private final List<TextView> charmDateViews = new ArrayList<>();
    private final List<TextView> charmStatusViews = new ArrayList<>();
    private final List<String> pageTitles = new ArrayList<>();
    private final List<ValueAnimator> activeAnimators = new ArrayList<>();
    private final List<CharmOverlayViews.CharmHaloView> haloViews = new ArrayList<>();
    private final List<CharmOverlayViews.CharmSparkleOverlay> sparkleViews = new ArrayList<>();
    private final List<CharmOverlayViews.CharmMicButton> micButtons = new ArrayList<>();

    private int coverWidth = 512;
    private int coverHeight = 260;
    private int currentPage = 0;
    private int totalPages = 0;
    private int moodIndex = 0;
    private boolean userCollapsedThisWake = false;
    private long lastExternalLaunchMs = 0L;
    private long deckShownAtMs = 0L;
    private long lastAvatarTapMs = 0L;
    private long pendingMuseAutoVoiceUntilMs = 0L;
    private String pendingAutoVoicePkg = "";

    private boolean volUpDown = false;
    private boolean volUpConsumed = false;
    private boolean volUpPttStarted = false;
    private long lastVolUpShortTapMs = 0L;
    private final Runnable volUpSingleTapTask = () -> adjustMediaVolume(AudioManager.ADJUST_RAISE);

    private boolean volDownDown = false;
    private boolean volDownConsumed = false;
    private final Runnable volDownLongPressTask = () -> {
        if (volDownDown && isCoverScreenActive()) {
            volDownConsumed = true;
            String action = WidgetStore.getVolDownAction(this);
            if (WidgetStore.VOLDOWN_LIVE_CALL.equals(action)) {
                toggleHandsFreeGeminiLive();
            } else if (WidgetStore.VOLDOWN_CYCLE_SKIN.equals(action)) {
                int nextSkin = (WidgetStore.getAvatarSkin(this) + 1) % CharmAvatarView.SKIN_COUNT;
                WidgetStore.setAvatarSkin(this, nextSkin);
                showDeck();
            }
        }
    };

    private void toggleHandsFreeGeminiLive() {
        if (liveClient != null && liveClient.isActive()) {
            stopAllVoiceSessions();
            return;
        }
        if (hybridClient != null && hybridClient.isActive()) {
            hybridClient.stop();
        }
        if (deckRoot == null) {
            userCollapsedThisWake = false;
            showDeck();
        } else {
            yieldedToSystemOverlay = false;
            deckRoot.setVisibility(View.VISIBLE);
            resumeAllAnimations();
        }
        scrollToPage(0);
        try { VoiceSessionService.start(this, false); } catch (Exception ignored) {}
        if (liveClient != null) {
            liveClient.start();
        }
    }
    private final Runnable volUpLongPressTask = () -> {
        if (volUpDown && isCoverScreenActive()) {
            volUpConsumed = true;
            // If AI Vision Camera is open, snapshot frame + start PTT voice question about it!
            if (visionOverlay != null && visionOverlay.isOpen()) {
                Bitmap frame = visionOverlay.captureCurrentFrame();
                visionOverlay.playShutterFlash(true);
                closeVisionCamera(true);
                if (frame != null) {
                    volUpPttStarted = true;
                    beginVisionPushToTalk(frame);
                    return;
                }
            }
            if (deckRoot == null) {
                userCollapsedThisWake = false;
                showDeck();
            } else {
                yieldedToSystemOverlay = false;
                deckRoot.setVisibility(View.VISIBLE);
                resumeAllAnimations();
            }
            scrollToPage(0);
            if (WidgetStore.isPushToTalk(this)
                    && WidgetStore.getVoiceMode(this) != WidgetStore.VOICE_MODE_MUSE_AUTO) {
                volUpPttStarted = true;
                beginPushToTalk();
            } else {
                toggleLiveVoiceSession();
            }
        }
    };

    private final Runnable dimFloatingControlsTask = () -> {
        if (floatingControls != null) {
            floatingControls.animate().alpha(0.68f).setDuration(350L).start();
        }
    };

    private final Runnable hideVolumeHudTask = () -> {
        if (volumeHudView != null) {
            volumeHudView.animate().alpha(0f).setDuration(250L)
                    .withEndAction(() -> {
                        if (volumeHudView != null) volumeHudView.setVisibility(View.GONE);
                    }).start();
        }
    };

    private void adjustMediaVolume(int direction) {
        AudioManager am = getSystemService(AudioManager.class);
        if (am == null) return;
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0);
        int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        int pct = Math.round((cur * 100f) / max);
        showVolumeHud(pct);
    }

    private void showVolumeHud(int pct) {
        if (volumeHudView == null) return;
        handler.removeCallbacks(hideVolumeHudTask);
        int bars = Math.round(pct / 10f);
        StringBuilder barStr = new StringBuilder();
        for (int i = 0; i < 10; i++) barStr.append(i < bars ? "▮" : "▯");
        volumeHudView.setText((pct == 0 ? "🔇 " : "🔊 ") + barStr + " " + pct + "%");
        volumeHudView.setVisibility(View.VISIBLE);
        volumeHudView.setAlpha(1f);
        handler.postDelayed(hideVolumeHudTask, 1500L);
    }

    private final Runnable clockTicker = new Runnable() {
        @Override
        public void run() {
            updateClockText();
            if (deckRoot != null) {
                long delay = CharmAlarmTools.hasActiveTimer(CoverOverlayService.this) ? 1000L : 15000L;
                handler.postDelayed(this, delay);
            }
        }
    };

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override
        public void onDisplayAdded(int displayId) {
            if (coverDisplay == null) initCoverDisplay();
        }

        @Override
        public void onDisplayRemoved(int displayId) {}

        @Override
        public void onDisplayChanged(int displayId) {
            if (coverDisplay == null) initCoverDisplay();
            if (coverDisplay == null || displayId != coverDisplay.getDisplayId()) return;
            int state = coverDisplay.getState();
            if (state == Display.STATE_ON) {
                long now = System.currentTimeMillis();
                if (WidgetStore.isAutoShow(CoverOverlayService.this)
                        && !userCollapsedThisWake
                        && (now - lastExternalLaunchMs > 2000L)) {
                    if (deckRoot != null) {
                        // 0ms instant wake: already attached, just unhide & resume 60fps animations!
                        deckRoot.setVisibility(View.VISIBLE);
                        resumeAllAnimations();
                        updateClockText();
                    } else {
                        showDeck();
                    }
                } else if (deckRoot == null && pillRoot == null) {
                    showPill();
                }
            } else if (state == Display.STATE_OFF
                    || state == Display.STATE_DOZE
                    || state == Display.STATE_DOZE_SUSPEND) {
                userCollapsedThisWake = false;
                yieldedToSystemOverlay = false;
                closeVisionCamera(false);
                if (!isAnyVoiceActive()) {
                    hidePill();
                    if (deckRoot != null) {
                        // NEVER hide to INVISIBLE — keeps Samsung clock & cover widgets blocked 100% on wake!
                        pauseAllAnimations();
                        deckRoot.setVisibility(View.VISIBLE);
                    }
                }
            }
        }
    };

    private final BroadcastReceiver timeBatteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent != null ? intent.getAction() : null;
            if (Intent.ACTION_SCREEN_ON.equals(action)) {
                if (coverDisplay == null) initCoverDisplay();
                if (isCoverScreenActive()
                        && WidgetStore.isAutoShow(CoverOverlayService.this)
                        && !userCollapsedThisWake) {
                    if (deckRoot != null) {
                        deckRoot.setVisibility(View.VISIBLE);
                        resumeAllAnimations();
                        updateClockText();
                    } else {
                        showDeck();
                    }
                }
            } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                userCollapsedThisWake = false;
                if (!isAnyVoiceActive() && deckRoot != null) {
                    pauseAllAnimations();
                }
            } else if (Intent.ACTION_POWER_CONNECTED.equals(action)) {
                updateClockText();
                if (liveAvatarView != null && isCoverScreenActive()) {
                    liveAvatarView.triggerChargingHappy();
                    for (CharmOverlayViews.CharmSparkleOverlay sp : sparkleViews) sp.burst(120f, 120f);
                    showTemporaryMood(liveStatusView != null ? liveStatusView : robotBadgeView,
                            "⚡ 냠냠 에너지 충전 중!", 0xFFFFE066, liveStatusView == null);
                }
            } else {
                updateClockText();
            }
        }
    };

    public static CoverOverlayService getInstance() {
        return instance;
    }

    public static void refreshIfRunning() {
        CoverOverlayService svc = instance;
        if (svc != null) {
            svc.handler.post(svc::rebuildDeckIfVisible);
        }
    }

    public static void forceShowOnCover() {
        CoverOverlayService svc = instance;
        if (svc != null) {
            svc.handler.post(() -> {
                svc.userCollapsedThisWake = false;
                svc.yieldedToSystemOverlay = false;
                svc.showDeck();
            });
        }
    }

    public static void toggleVisionCameraFromTrigger() {
        CoverOverlayService svc = instance;
        if (svc != null) {
            svc.handler.post(svc::toggleVisionCamera);
        }
    }

    public static boolean isVisionOpenStatic() {
        CoverOverlayService svc = instance;
        return svc != null && svc.visionOverlay != null && svc.visionOverlay.isOpen();
    }

    public static void clearConversationMemory() {
        CoverOverlayService svc = instance;
        if (svc != null && svc.hybridClient != null) {
            svc.hybridClient.clearMemory();
        }
    }

    public static void triggerMorningCall(String label) {
        CoverOverlayService svc = instance;
        if (svc != null) {
            svc.handler.post(() -> svc.runMorningCallOnCover(label));
        }
    }

    public static void refreshClockOverlay() {
        CoverOverlayService svc = instance;
        if (svc != null) {
            svc.handler.post(() -> {
                svc.updateClockText();
                svc.handler.removeCallbacks(svc.clockTicker);
                if (svc.deckRoot != null) {
                    long delay = CharmAlarmTools.hasActiveTimer(svc) ? 1000L : 15000L;
                    svc.handler.postDelayed(svc.clockTicker, delay);
                }
            });
        }
    }

    public static void onIncomingMessagePreview(String appName, String sender, String text) {
        CoverOverlayService svc = instance;
        if (svc == null) return;
        svc.handler.post(() -> {
            String snippet = text.length() > 24 ? (text.substring(0, 23) + "…") : text;
            svc.incomingMsgBannerText = "💬 " + sender + ": " + snippet;
            svc.incomingMsgBannerUntilMs = System.currentTimeMillis() + 7000L;
            if (!svc.isAnyVoiceActive()) {
                if (svc.liveAvatarView != null) svc.liveAvatarView.triggerPetHappiness();
                svc.updateClockText();
                svc.handler.postDelayed(svc::updateClockText, 7200L);
            }
            try {
                Vibrator vib = svc.getSystemService(Vibrator.class);
                if (vib != null && vib.hasVibrator()) {
                    vib.vibrate(VibrationEffect.createOneShot(35L, VibrationEffect.DEFAULT_AMPLITUDE));
                }
            } catch (Exception ignored) {}
        });
    }

    public static void onMusicStateChanged(boolean playing, String trackLabel) {
        CoverOverlayService svc = instance;
        if (svc == null) return;
        svc.handler.post(() -> {
            if (svc.liveAvatarView != null) {
                svc.liveAvatarView.setMusicDancing(playing);
            }
            if (!svc.isAnyVoiceActive()) {
                svc.updateClockText();
            }
        });
    }

    private void runMorningCallOnCover(String label) {
        Log.i(TAG, "Running AI Morning Call on cover: " + label);
        closeVisionCamera(false);
        userCollapsedThisWake = false;
        yieldedToSystemOverlay = false;
        if (deckRoot == null) {
            showDeck();
        } else {
            deckRoot.setVisibility(View.VISIBLE);
            resumeAllAnimations();
        }
        scrollToPage(0);

        // Gentle cheerful wake-up vibration pattern
        try {
            Vibrator vib = getSystemService(Vibrator.class);
            if (vib != null && vib.hasVibrator()) {
                vib.vibrate(VibrationEffect.createWaveform(new long[]{0, 180, 140, 180, 140, 260}, -1));
            }
        } catch (Exception ignored) {}

        // Cheerful character jump + sparkles!
        if (liveAvatarView != null) {
            liveAvatarView.triggerSuperJump();
        }
        for (CharmOverlayViews.CharmSparkleOverlay sp : sparkleViews) {
            sp.burst(120f, 120f);
        }

        try { VoiceSessionService.start(this, false); } catch (Exception ignored) {}
        if (liveClient != null && !WidgetStore.getGeminiApiKey(this).trim().isEmpty()) {
            liveClient.startMorningCall(label);
        } else if (hybridClient != null) {
            hybridClient.start();
        }
    }

    public static void startVoiceFromMain() {
        CoverOverlayService svc = instance;
        if (svc != null) {
            svc.handler.post(() -> {
                svc.userCollapsedThisWake = false;
                if (svc.deckRoot == null) svc.showDeck();
                svc.scrollToPage(0);
                if (!svc.isAnyVoiceActive()) {
                    svc.toggleLiveVoiceSession();
                }
            });
        }
    }

    public String getCoverDisplaySummary() {
        if (coverDisplay == null) return "커버 디스플레이 미감지";
        return "Display #" + coverDisplay.getDisplayId() + " · " + coverWidth + "×" + coverHeight + " px";
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        displayManager = getSystemService(DisplayManager.class);
        appWidgetManager = AppWidgetManager.getInstance(this);
        initCoverDisplay();

        GeminiLiveClient.Callback voiceCb = new GeminiLiveClient.Callback() {
            @Override
            public void onStateChanged(GeminiLiveClient.State st, String statusText) {
                boolean busy = (st != GeminiLiveClient.State.IDLE && st != GeminiLiveClient.State.ERROR);
                boolean running = isAnyVoiceActive();
                if (!running) {
                    try { VoiceSessionService.stop(CoverOverlayService.this); } catch (Exception ignored) {}
                }
                if (liveAvatarView != null) {
                    liveAvatarView.setSessionState(st);
                }
                if (liveMicButton != null) {
                    liveMicButton.setLiveActive(busy);
                }
                updateDeskMicPillVisual(st);
                updateLiveStatusUi(st, statusText);
            }

            @Override
            public void onAudioLevels(float userLevel, float aiLevel) {
                if (liveAvatarView != null) {
                    liveAvatarView.setAudioLevels(userLevel, aiLevel);
                }
                if (liveMicButton != null) {
                    liveMicButton.setAudioEnergy(Math.max(userLevel, aiLevel));
                }
            }
        };
        liveClient = new GeminiLiveClient(this, voiceCb);
        hybridClient = new FreeHybridVoiceClient(this, voiceCb);

        if (displayManager != null) {
            displayManager.registerDisplayListener(displayListener, handler);
        }
        cameraManager = getSystemService(CameraManager.class);
        if (cameraManager != null) {
            try {
                cameraManager.registerAvailabilityCallback(cameraAvailCallback, handler);
            } catch (Exception e) {
                Log.w(TAG, "registerAvailabilityCallback warning", e);
            }
        }
        audioManager = getSystemService(AudioManager.class);
        if (audioManager != null) {
            try {
                audioManager.registerAudioRecordingCallback(audioRecordingCallback, handler);
            } catch (Exception e) {
                Log.w(TAG, "registerAudioRecordingCallback warning", e);
            }
        }
        sensorManager = getSystemService(SensorManager.class);
        if (sensorManager != null) {
            accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        }

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_TIME_TICK);
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(Intent.ACTION_POWER_CONNECTED);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(timeBatteryReceiver, filter);

        if (WidgetStore.isAutoShow(this)) {
            showDeck();
        }
        Log.i(TAG, "CoverOverlayService connected: " + getCoverDisplaySummary());
    }

    private boolean isAnyVoiceActive() {
        return (liveClient != null && liveClient.isActive())
                || (hybridClient != null && hybridClient.isActive());
    }

    private boolean isVoiceCurrentlyBusy() {
        GeminiLiveClient.State st = getActiveVoiceState();
        return st != GeminiLiveClient.State.IDLE && st != GeminiLiveClient.State.ERROR;
    }

    private GeminiLiveClient.State getActiveVoiceState() {
        if (hybridClient != null && hybridClient.isActive()) return hybridClient.getState();
        if (liveClient != null && liveClient.isActive()) return liveClient.getState();
        return GeminiLiveClient.State.IDLE;
    }

    private void stopAllVoiceSessions() {
        if (liveClient != null && liveClient.isActive()) liveClient.stop();
        if (hybridClient != null && hybridClient.isActive()) hybridClient.stop();
        try { VoiceSessionService.stop(this); } catch (Exception ignored) {}
    }

    private void beginPushToTalk() {
        int mode = WidgetStore.getVoiceMode(this);
        if (mode == WidgetStore.VOICE_MODE_MUSE_AUTO) {
            launchMuseWithAutoVoice();
            return;
        }
        try { VoiceSessionService.start(this); } catch (Exception e) {
            Log.w(TAG, "VoiceSessionService start warning", e);
        }
        if (liveMicButton != null) liveMicButton.setPttHolding(true);
        if (deskMicPill != null) {
            deskMicPill.setText("🎙 듣는 중... (떼면 전송)");
            styleDeskMicPill(deskMicPill, 0xFF154E3A, 0xFF56F5B0);
        }
        if (mode == WidgetStore.VOICE_MODE_GEMINI_LIVE) {
            if (liveClient != null) liveClient.startPushToTalk();
        } else {
            if (hybridClient != null) hybridClient.startPushToTalk();
        }
    }

    private void endPushToTalk() {
        if (liveMicButton != null) liveMicButton.setPttHolding(false);
        if (deskMicPill != null) {
            deskMicPill.setText("🎙 생각하는 중...");
            styleDeskMicPill(deskMicPill, 0xFF282E4C, 0xFFFFD166);
        }
        int mode = WidgetStore.getVoiceMode(this);
        if (mode == WidgetStore.VOICE_MODE_GEMINI_LIVE) {
            if (liveClient != null) liveClient.finishPushToTalk();
        } else if (mode == WidgetStore.VOICE_MODE_GEMINI_HYBRID
                || mode == WidgetStore.VOICE_MODE_GROQ_HYBRID) {
            if (hybridClient != null) hybridClient.finishPushToTalk();
        }
    }

    private void toggleVisionCamera() {
        if (visionOverlay != null && visionOverlay.isOpen()) {
            closeVisionCamera(false);
            return;
        }
        openVisionCamera();
    }

    private void openVisionCamera() {
        if (coverWm == null) initCoverDisplay();
        if (coverWm == null || coverWindowCtx == null) return;
        if (liveClient != null && liveClient.isActive()) liveClient.stop();
        if (hybridClient != null && hybridClient.isActive()) hybridClient.stop();
        userCollapsedThisWake = false;
        yieldedToSystemOverlay = false;
        if (deckRoot == null) {
            showDeck();
        } else {
            deckRoot.setVisibility(View.VISIBLE);
            resumeAllAnimations();
        }
        scrollToPage(0);
        if (!(deckRoot instanceof FrameLayout)) return;

        VoiceSessionService.start(this, true);

        closeVisionCamera(true);
        CoverVisionOverlay overlay = new CoverVisionOverlay(this, coverWindowCtx, coverWidth, coverHeight,
                new CoverVisionOverlay.Callback() {
                    @Override
                    public void onTapCapture(Bitmap capturedFrame) {
                        closeVisionCamera(true);
                        handleTapVisionCapture(capturedFrame);
                    }

                    @Override
                    public void onCloseRequested() {
                        closeVisionCamera(false);
                    }

                    @Override
                    public void onCameraError(String message) {
                        closeVisionCamera(false);
                        updateLiveStatusUi(GeminiLiveClient.State.ERROR, message);
                    }
                });
        View v = overlay.buildView();
        ((FrameLayout) deckRoot).addView(v, new FrameLayout.LayoutParams(coverWidth, coverHeight));
        visionOverlay = overlay;
        visionOverlayView = v;
        if (volumeHudView != null) volumeHudView.bringToFront();
    }

    private void closeVisionCamera(boolean keepForegroundService) {
        if (visionOverlay != null) {
            visionOverlay.release();
            visionOverlay = null;
        }
        if (visionOverlayView != null && deckRoot instanceof FrameLayout) {
            try { ((FrameLayout) deckRoot).removeView(visionOverlayView); } catch (Exception ignored) {}
        }
        visionOverlayView = null;
        if (!keepForegroundService && !isAnyVoiceActive()) {
            try { VoiceSessionService.stop(this); } catch (Exception ignored) {}
        }
    }

    private void handleTapVisionCapture(Bitmap bmp) {
        if (bmp == null) return;
        updateLiveStatusUi(GeminiLiveClient.State.THINKING, "사진 분석 중...");
        try { VoiceSessionService.start(this, false); } catch (Exception ignored) {}
        new Thread(() -> {
            ChatHistoryStore.SavedImage saved = ChatHistoryStore.saveVisionBitmap(this, bmp);
            try { bmp.recycle(); } catch (Exception ignored) {}
            if (saved == null) {
                handler.post(() -> updateLiveStatusUi(GeminiLiveClient.State.ERROR, "사진 저장 실패"));
                return;
            }
            handler.post(() -> {
                int mode = WidgetStore.getVoiceMode(this);
                if (mode == WidgetStore.VOICE_MODE_GEMINI_LIVE && liveClient != null) {
                    liveClient.sendVisionImage(saved.jpegBytes, saved.path,
                            "이 사진에 보이는 것을 핵심만 자연스럽게 한국어로 1~2문장으로 설명해 줘.");
                } else if (hybridClient != null) {
                    hybridClient.askWithVisionImage(saved.jpegBytes, saved.path, null);
                }
            });
        }, "FlipCharm-SaveVision").start();
    }

    private void beginVisionPushToTalk(Bitmap bmp) {
        if (bmp == null) {
            beginPushToTalk();
            return;
        }
        try { VoiceSessionService.start(this, false); } catch (Exception ignored) {}
        if (liveMicButton != null) liveMicButton.setPttHolding(true);
        updateLiveStatusUi(GeminiLiveClient.State.LISTENING, "사진 캡처됨 · 질문하세요!");
        new Thread(() -> {
            ChatHistoryStore.SavedImage saved = ChatHistoryStore.saveVisionBitmap(this, bmp);
            try { bmp.recycle(); } catch (Exception ignored) {}
            handler.post(() -> {
                if (saved == null) {
                    beginPushToTalk();
                    return;
                }
                int mode = WidgetStore.getVoiceMode(this);
                if (mode == WidgetStore.VOICE_MODE_GEMINI_LIVE && liveClient != null) {
                    liveClient.startPushToTalk();
                    liveClient.sendVisionImage(saved.jpegBytes, saved.path, null);
                } else if (hybridClient != null) {
                    hybridClient.startPushToTalkWithImage(saved.jpegBytes, saved.path);
                }
            });
        }, "FlipCharm-SaveVisionPtt").start();
    }

    private void styleDeskMicPill(TextView pill, int fillColor, int strokeColor) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fillColor);
        bg.setStroke(2, strokeColor);
        bg.setCornerRadius(19f);
        pill.setBackground(bg);
    }

    private void updateDeskMicPillVisual(GeminiLiveClient.State st) {
        if (deskMicPill == null) return;
        if (st == GeminiLiveClient.State.LISTENING || st == GeminiLiveClient.State.DEMO_MIC) {
            deskMicPill.setText("🎙 듣는 중... (떼면 전송)");
            styleDeskMicPill(deskMicPill, 0xFF154E3A, 0xFF56F5B0);
        } else if (st == GeminiLiveClient.State.THINKING || st == GeminiLiveClient.State.CONNECTING) {
            deskMicPill.setText("🎙 생각하는 중...");
            styleDeskMicPill(deskMicPill, 0xFF282E4C, 0xFFFFD166);
        } else if (st == GeminiLiveClient.State.SPEAKING) {
            deskMicPill.setText("🔊 말하는 중... (누르면 중단)");
            styleDeskMicPill(deskMicPill, 0xFF2C1E52, 0xFFD2A4FF);
        } else {
            boolean ptt = WidgetStore.isPushToTalk(this);
            deskMicPill.setText(ptt ? "🎙 꾹 눌러 말하기" : "🎙 눌러서 대화");
            styleDeskMicPill(deskMicPill, 0xFF152042, 0xFF5E82FF);
        }
    }

    private void bindDeskMicPill(TextView pill) {
        updateDeskMicPillVisual(getActiveVoiceState());
        pill.setOnTouchListener((v, ev) -> {
            boolean usePtt = WidgetStore.isPushToTalk(this)
                    && WidgetStore.getVoiceMode(this) != WidgetStore.VOICE_MODE_MUSE_AUTO;
            if (!usePtt) {
                if (ev.getAction() == MotionEvent.ACTION_UP) {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    toggleLiveVoiceSession();
                }
                return true;
            }
            int action = ev.getAction();
            if (action == MotionEvent.ACTION_DOWN) {
                if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                beginPushToTalk();
                return true;
            } else if (action == MotionEvent.ACTION_MOVE) {
                if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(false);
                endPushToTalk();
                return true;
            }
            return true;
        });
    }

    private void bindMicButton(CharmOverlayViews.CharmMicButton micBtn) {
        boolean ptt = WidgetStore.isPushToTalk(this)
                && WidgetStore.getVoiceMode(this) != WidgetStore.VOICE_MODE_MUSE_AUTO;
        micBtn.setPttMode(ptt);
        micBtn.setLiveActive(isAnyVoiceActive());
        micBtn.setOnTouchListener((v, ev) -> {
            wakeFloatingControls();
            boolean usePtt = WidgetStore.isPushToTalk(this)
                    && WidgetStore.getVoiceMode(this) != WidgetStore.VOICE_MODE_MUSE_AUTO;
            if (!usePtt) {
                if (ev.getAction() == MotionEvent.ACTION_UP) {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    toggleLiveVoiceSession();
                }
                return true;
            }
            int action = ev.getAction();
            if (action == MotionEvent.ACTION_DOWN) {
                if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                beginPushToTalk();
                return true;
            } else if (action == MotionEvent.ACTION_MOVE) {
                if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(false);
                endPushToTalk();
                return true;
            }
            return true;
        });
    }

    private void toggleLiveVoiceSession() {
        if (isAnyVoiceActive()) {
            stopAllVoiceSessions();
            return;
        }
        int mode = WidgetStore.getVoiceMode(this);
        if (mode == WidgetStore.VOICE_MODE_MUSE_AUTO) {
            launchMuseWithAutoVoice();
            return;
        }
        try { VoiceSessionService.start(this); } catch (Exception e) {
            Log.w(TAG, "VoiceSessionService start warning", e);
        }
        if (mode == WidgetStore.VOICE_MODE_GEMINI_LIVE) {
            if (liveClient != null) liveClient.start();
        } else {
            if (hybridClient != null) hybridClient.start();
        }
    }

    private void launchMuseWithAutoVoice() {
        launchExternalVoiceAppOnCover("com.facebook.aura");
    }

    private void launchExternalVoiceAppOnCover(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        stopAllVoiceSessions();
        closeVisionCamera(false);
        pendingAutoVoicePkg = pkg;
        pendingMuseAutoVoiceUntilMs = System.currentTimeMillis() + 7000L;

        Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
        if (launch == null) {
            Log.w(TAG, "No launch intent for " + pkg);
            return;
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);

        lastExternalLaunchMs = System.currentTimeMillis();
        userCollapsedThisWake = true;
        hideDeck();
        showPill();

        try {
            if (coverDisplay != null) {
                ActivityOptions opts = ActivityOptions.makeBasic();
                opts.setLaunchDisplayId(coverDisplay.getDisplayId());
                startActivity(launch, opts.toBundle());
            } else {
                startActivity(launch);
            }
            Log.i(TAG, "Launched external voice app on cover: " + pkg);
        } catch (Exception e) {
            Log.e(TAG, "Failed to launch external voice app " + pkg, e);
            return;
        }

        long[] delays = new long[]{900L, 1700L, 2700L, 4000L};
        for (long d : delays) {
            handler.postDelayed(this::tryClickExternalVoiceButton, d);
        }
    }

    private void tryClickExternalVoiceButton() {
        if (pendingMuseAutoVoiceUntilMs <= 0L || pendingAutoVoicePkg.isEmpty()) return;
        if (System.currentTimeMillis() > pendingMuseAutoVoiceUntilMs) {
            pendingMuseAutoVoiceUntilMs = 0L;
            pendingAutoVoicePkg = "";
            return;
        }
        final String targetPkg = pendingAutoVoicePkg;
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            AccessibilityNodeInfo appRoot = null;
            if (windows != null) {
                for (AccessibilityWindowInfo w : windows) {
                    AccessibilityNodeInfo r = w.getRoot();
                    if (r != null && targetPkg.equals(String.valueOf(r.getPackageName()))) {
                        if (coverDisplay != null && w.getDisplayId() == coverDisplay.getDisplayId()) {
                            appRoot = r;
                            break;
                        }
                        if (appRoot == null) appRoot = r;
                    }
                }
            }
            if (appRoot == null) {
                AccessibilityNodeInfo active = getRootInActiveWindow();
                if (active != null && targetPkg.equals(String.valueOf(active.getPackageName()))) {
                    appRoot = active;
                }
            }
            if (appRoot == null) return;

            AccessibilityNodeInfo target = findExternalVoiceNode(appRoot, true);
            if (target == null) target = findExternalVoiceNode(appRoot, false);
            if (target != null) {
                AccessibilityNodeInfo clickable = findClickableAncestor(target);
                if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    Log.i(TAG, "Auto-clicked voice/call button in " + targetPkg);
                    pendingMuseAutoVoiceUntilMs = 0L;
                    pendingAutoVoicePkg = "";
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "tryClickExternalVoiceButton warning", e);
        }
    }

    private AccessibilityNodeInfo findExternalVoiceNode(AccessibilityNodeInfo node, boolean primaryCallOnly) {
        if (node == null) return null;
        String desc = node.getContentDescription() != null ? node.getContentDescription().toString() : "";
        String text = node.getText() != null ? node.getText().toString() : "";
        String combined = (desc + " " + text).trim().toLowerCase(Locale.ROOT);

        if (!combined.isEmpty()
                && !combined.contains("종료")
                && !combined.contains("취소")
                && !combined.contains("중단")
                && !combined.contains("끄기")
                && !combined.contains("내역")
                && !combined.contains("요약")
                && !combined.contains("설정")
                && !combined.contains("end")
                && !combined.contains("stop")
                && !combined.contains("cancel")
                && !combined.contains("hang up")
                && !combined.contains("mute")
                && !combined.contains("history")
                && !combined.contains("summary")
                && !combined.contains("settings")) {
            if (primaryCallOnly) {
                if (combined.contains("voice call")
                        || combined.contains("live call")
                        || combined.contains("live avatar")
                        || combined.contains("start call")
                        || combined.contains("talk to")
                        || combined.equals("call")
                        || combined.startsWith("call ")
                        || combined.equals("live")
                        || combined.contains("라이브")
                        || combined.contains("통화")
                        || combined.contains("대화 시작")) {
                    return node;
                }
            } else {
                if (combined.equals("voice")
                        || combined.contains("voice mode")
                        || combined.contains("start voice")
                        || combined.equals("talk")
                        || combined.contains("음성")
                        || combined.contains("마이크")
                        || combined.contains("mic")
                        || combined.contains("받아쓰기")) {
                    return node;
                }
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo found = findExternalVoiceNode(node.getChild(i), primaryCallOnly);
            if (found != null) return found;
        }
        return null;
    }

    private AccessibilityNodeInfo findClickableAncestor(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = node;
        for (int depth = 0; depth < 6 && cur != null; depth++) {
            if (cur.isClickable()) return cur;
            cur = cur.getParent();
        }
        return node;
    }

    private void updateLiveStatusUi(GeminiLiveClient.State st, String text) {
        int color = 0xFF8AB4FF;
        if (st == GeminiLiveClient.State.SPEAKING) color = 0xFFD2A4FF;
        else if (st == GeminiLiveClient.State.LISTENING || st == GeminiLiveClient.State.DEMO_MIC)
            color = 0xFF56F5B0;
        else if (st == GeminiLiveClient.State.THINKING || st == GeminiLiveClient.State.CONNECTING)
            color = 0xFFFFD166;
        else if (st == GeminiLiveClient.State.ERROR) color = 0xFFFF7A8A;

        if (liveStatusView != null) {
            boolean isListeningPlaceholder = (text == null || text.isEmpty()
                    || text.startsWith("듣고 있어요")
                    || text.startsWith("듣는 중")
                    || text.startsWith("말씀해 주세요")
                    || text.startsWith("누른 채")
                    || text.startsWith("다시 말씀해"));
            if (st == GeminiLiveClient.State.CONNECTING) {
                if (userBubbleView != null) {
                    userBubbleView.setText("");
                    userBubbleView.setVisibility(View.GONE);
                }
                liveStatusView.setText(text != null && !text.isEmpty() ? text : "연결 중...");
                liveStatusView.setTextColor(color);
            } else if (st == GeminiLiveClient.State.LISTENING || st == GeminiLiveClient.State.DEMO_MIC) {
                if (!isListeningPlaceholder && userBubbleView != null) {
                    userBubbleView.setText(text);
                    userBubbleView.setVisibility(View.VISIBLE);
                    liveStatusView.setText("듣는 중... ✦");
                    liveStatusView.setTextColor(0xFF8AA8D6);
                } else {
                    liveStatusView.setText(text != null && !text.isEmpty() ? text : "듣고 있어요 ✦");
                    liveStatusView.setTextColor(color);
                }
            } else if (text != null && !text.isEmpty()) {
                liveStatusView.setText(text);
                liveStatusView.setTextColor(color);
            } else if (activeChatBox == null || activeChatBox.getVisibility() != View.VISIBLE) {
                if (userBubbleView != null) {
                    userBubbleView.setText("");
                    userBubbleView.setVisibility(View.GONE);
                }
                liveStatusView.setTextColor(0xFF8AB4FF);
                updateClockText();
            }
        }
        if (robotBadgeView != null) {
            if (text != null && !text.isEmpty()) {
                robotBadgeView.setText(text);
                robotBadgeView.setTextColor(color);
            } else {
                robotBadgeView.setText("");
            }
        }
        boolean showChat = (st != GeminiLiveClient.State.IDLE)
                || (text != null && !text.isEmpty());
        if (idleDashboardBox != null && activeChatBox != null) {
            handler.removeCallbacks(returnToIdleTask);
            if (showChat) {
                idleDashboardBox.setVisibility(View.GONE);
                activeChatBox.setVisibility(View.VISIBLE);
            } else if (activeChatBox.getVisibility() == View.VISIBLE) {
                // Keep the finished Q&A bubbles visible for 2.8s so the user can read them before returning to idle
                handler.postDelayed(returnToIdleTask, 2800L);
            } else {
                idleDashboardBox.setVisibility(View.VISIBLE);
                activeChatBox.setVisibility(View.GONE);
            }
        }
        updateConnBadgeUi(st, text);
    }

    private String getShortEngineTag() {
        int m = WidgetStore.getVoiceMode(this);
        if (m == WidgetStore.VOICE_MODE_GEMINI_LIVE) return "LIVE";
        if (m == WidgetStore.VOICE_MODE_GROQ_HYBRID) return "GROQ";
        return "FLASH";
    }

    private void updateConnBadgeUi(GeminiLiveClient.State st, String statusText) {
        if (connBadgeView == null && connBadgeChatView == null) return;
        String engine = getShortEngineTag();
        String label;
        int textColor;
        int bgColor;
        int strokeColor;

        if (statusText != null && statusText.contains("MAC 에이전트")) {
            label = "🖥 MAC 작업중";
            textColor = 0xFF7CE8FF;
            bgColor = 0xCC0D2338;
            strokeColor = 0xFF38BDF8;
        } else if (statusText != null && statusText.contains("GROQ 브레인")) {
            label = "⚡ GROQ 추론중";
            textColor = 0xFF6EF2D6;
            bgColor = 0xCC0D2E2A;
            strokeColor = 0xFF3CE8C0;
        } else if (statusText != null && statusText.contains("FLASH 검색")) {
            label = "⚡ FLASH 검색중";
            textColor = 0xFFFFE07D;
            bgColor = 0xCC30260C;
            strokeColor = 0xFFFFD166;
        } else if (st == GeminiLiveClient.State.CONNECTING) {
            label = "● " + engine + " 연결중";
            textColor = 0xFFFFD166;
            bgColor = 0xCC2B220B;
            strokeColor = 0xAAFFD166;
        } else if (st == GeminiLiveClient.State.LISTENING || st == GeminiLiveClient.State.DEMO_MIC) {
            label = "● " + engine + " 연결됨";
            textColor = 0xFF56F5B0;
            bgColor = 0xCC0D2E20;
            strokeColor = 0xAA56F5B0;
        } else if (st == GeminiLiveClient.State.THINKING) {
            label = "● " + engine + " 생각중";
            textColor = 0xFFFFD166;
            bgColor = 0xCC2B220B;
            strokeColor = 0xAAFFD166;
        } else if (st == GeminiLiveClient.State.SPEAKING) {
            label = "● " + engine + " 말하는중";
            textColor = 0xFFD2A4FF;
            bgColor = 0xCC231638;
            strokeColor = 0xAAD2A4FF;
        } else if (st == GeminiLiveClient.State.ERROR) {
            label = "● " + engine + " 끊김";
            textColor = 0xFFFF7A8A;
            bgColor = 0xCC331118;
            strokeColor = 0xAAFF7A8A;
        } else {
            label = "○ " + engine + " 대기";
            textColor = 0xFFA5B8DC;
            bgColor = 0xB3121724;
            strokeColor = 0x665B739E;
        }

        TextView[] badges = new TextView[]{connBadgeView, connBadgeChatView};
        for (TextView b : badges) {
            if (b == null) continue;
            b.setText(label);
            b.setTextColor(textColor);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(14f);
            bg.setColor(bgColor);
            bg.setStroke(1, strokeColor);
            b.setBackground(bg);
        }
    }

    private void cycleVoiceEngineOnCover() {
        if (liveClient != null) liveClient.stop();
        if (hybridClient != null) hybridClient.stop();
        int cur = WidgetStore.getVoiceMode(this);
        int next;
        String name;
        if (cur == WidgetStore.VOICE_MODE_GEMINI_LIVE) {
            next = WidgetStore.VOICE_MODE_GEMINI_HYBRID;
            name = "Gemini Flash";
        } else if (cur == WidgetStore.VOICE_MODE_GEMINI_HYBRID) {
            next = WidgetStore.VOICE_MODE_GROQ_HYBRID;
            name = "Groq 초고속";
        } else {
            next = WidgetStore.VOICE_MODE_GEMINI_LIVE;
            name = "Gemini Live";
        }
        WidgetStore.setVoiceMode(this, next);
        try {
            Vibrator vib = getSystemService(Vibrator.class);
            if (vib != null && vib.hasVibrator()) {
                vib.vibrate(VibrationEffect.createOneShot(32L, VibrationEffect.DEFAULT_AMPLITUDE));
            }
        } catch (Exception ignored) {}
        updateConnBadgeUi(GeminiLiveClient.State.IDLE, "");
        updateDeskMicPillVisual(GeminiLiveClient.State.IDLE);
        showTemporaryMood(liveStatusView != null ? liveStatusView : robotBadgeView,
                "🧠 모델 전환: " + name, 0xFF7CE8FF, liveStatusView == null);
    }

    private void initCoverDisplay() {
        if (displayManager == null) return;
        Display candidate = null;

        try {
            Display[] builtin = displayManager.getDisplays(
                    "com.samsung.android.hardware.display.category.BUILTIN");
            for (Display d : builtin) {
                if (d.getDisplayId() != Display.DEFAULT_DISPLAY && d.getDisplayId() > 0) {
                    candidate = d;
                    if (d.getDisplayId() == 1) break;
                }
            }
        } catch (Exception ignored) {}

        if (candidate == null) {
            try {
                Display[] pres = displayManager.getDisplays(
                        DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
                for (Display d : pres) {
                    if (d.getDisplayId() != Display.DEFAULT_DISPLAY && d.getDisplayId() > 0) {
                        candidate = d;
                        if (d.getDisplayId() == 1) break;
                    }
                }
            } catch (Exception ignored) {}
        }

        if (candidate == null) {
            try {
                Display d1 = displayManager.getDisplay(1);
                if (d1 != null && d1.getDisplayId() == 1) candidate = d1;
            } catch (Exception ignored) {}
        }

        if (candidate == null) {
            for (Display d : displayManager.getDisplays()) {
                if (d.getDisplayId() != Display.DEFAULT_DISPLAY && d.getDisplayId() > 0) {
                    candidate = d;
                    break;
                }
            }
        }

        if (candidate == null) {
            Log.w(TAG, "No secondary cover display found");
            return;
        }
        coverDisplay = candidate;
        Point size = new Point();
        coverDisplay.getRealSize(size);
        if (size.x > 0 && size.y > 0) {
            coverWidth = size.x;
            coverHeight = size.y;
        }
        coverDisplayCtx = createDisplayContext(coverDisplay);
        coverWindowCtx = createWindowContext(
                coverDisplay,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                null);
        coverWm = coverWindowCtx.getSystemService(WindowManager.class);

        if (widgetHost != null) {
            try { widgetHost.stopListening(); } catch (Exception ignored) {}
        }
        widgetHost = new AppWidgetHost(coverDisplayCtx, WidgetStore.HOST_ID);
        try {
            widgetHost.startListening();
        } catch (Exception e) {
            Log.e(TAG, "widgetHost.startListening failed", e);
        }
    }

    private boolean isCoverScreenActive() {
        return coverDisplay != null && coverDisplay.getState() == Display.STATE_ON;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null) return;
        String pkg = pkgCs.toString();

        if (pendingMuseAutoVoiceUntilMs > 0L && !pendingAutoVoicePkg.isEmpty() && pendingAutoVoicePkg.equals(pkg)) {
            handler.postDelayed(this::tryClickExternalVoiceButton, 300L);
        }

        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            // Muse Charm Mode: Samsung Cover Quick Shot runs FoldableDummyActivity on Display 0 + Camera on Display 1!
            if (pkg.equals("com.sec.android.app.camera")) {
                handler.postDelayed(() -> {
                    if (isCoverScreenActive() && (visionOverlay == null || !visionOverlay.isOpen())) {
                        handleExternalCoverCameraDetected();
                    }
                }, 130L);
                return;
            }
            // Hey Google / Bixby DSP wake intercept while folded -> suppress Google/Bixby & launch FlipCharm!
            boolean isSystemAssistant = pkg.equals("com.samsung.android.bixby.agent")
                    || pkg.equals("com.samsung.android.bixby.wakeup")
                    || pkg.equals("com.google.android.googlequicksearchbox")
                    || pkg.equals("com.google.android.apps.bard");
            if (isSystemAssistant && isFoldedForWakeIntercept()) {
                if (WidgetStore.isVoiceWakeIntercept(this)) {
                    interceptVoiceWakeToCharm();
                    return;
                }
                if (deckRoot != null && isCoverScreenActive()) {
                    closeVisionCamera(false);
                    yieldedToSystemOverlay = true;
                    pauseAllAnimations();
                    deckRoot.setVisibility(View.GONE);
                    return;
                }
            }
            if (yieldedToSystemOverlay
                    && deckRoot != null
                    && isCoverScreenActive()
                    && pkg.equals("com.android.systemui")) {
                yieldedToSystemOverlay = false;
                deckRoot.setVisibility(View.VISIBLE);
                resumeAllAnimations();
                updateClockText();
                return;
            }
        }

        // Only auto-collapse when user is on a hosted widget page (currentPage > 0) AND an external app
        // actually opens on Display #1 — NEVER collapse Page 0 (Live AI Charm) from Display 0 events!
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && deckRoot != null
                && currentPage > 0
                && (System.currentTimeMillis() - deckShownAtMs > 1200L)
                && isCoverScreenActive()
                && !isAnyVoiceActive()
                && !pkg.equals(getPackageName())
                && !pkg.equals("com.android.systemui")
                && !pkg.equals("android")
                && !pkg.equals("com.sec.android.app.launcher")
                && !pkg.equals("com.samsung.android.sidegesturepad")
                && !pkg.equals("com.samsung.android.honeyboard")) {
            if (isPackageForegroundOnCover(pkg)) {
                lastExternalLaunchMs = System.currentTimeMillis();
                userCollapsedThisWake = true;
                hideDeck();
                showPill();
            }
        }
    }

    private boolean isPackageForegroundOnCover(String pkg) {
        if (coverDisplay == null) return false;
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows == null) return false;
            for (AccessibilityWindowInfo w : windows) {
                if (w.getDisplayId() == coverDisplay.getDisplayId()) {
                    AccessibilityNodeInfo root = w.getRoot();
                    if (root != null && pkg.equals(String.valueOf(root.getPackageName()))) {
                        return true;
                    }
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    @Override
    public void onInterrupt() {}

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event == null || !isCoverScreenActive() || deckRoot == null) return false;
        int code = event.getKeyCode();
        int action = event.getAction();

        // Volume Down: short tap = Volume Down -1 with OLED HUD; long press (>= 350ms) = 100% lockscreen-safe action!
        if (code == KeyEvent.KEYCODE_VOLUME_DOWN) {
            String volDownAction = WidgetStore.getVolDownAction(this);
            if (WidgetStore.VOLDOWN_OFF.equals(volDownAction)) {
                if (action == KeyEvent.ACTION_DOWN) {
                    handler.post(() -> adjustMediaVolume(AudioManager.ADJUST_LOWER));
                }
                return true;
            }
            if (action == KeyEvent.ACTION_DOWN) {
                if (!volDownDown) {
                    volDownDown = true;
                    volDownConsumed = false;
                    handler.postDelayed(volDownLongPressTask, 350L);
                }
                return true;
            } else if (action == KeyEvent.ACTION_UP) {
                handler.removeCallbacks(volDownLongPressTask);
                boolean wasLong = volDownConsumed;
                volDownDown = false;
                volDownConsumed = false;
                if (!wasLong) {
                    handler.post(() -> adjustMediaVolume(AudioManager.ADJUST_LOWER));
                }
                return true;
            }
            return true;
        }

        if (code != KeyEvent.KEYCODE_VOLUME_UP) return false;

        boolean volTrigger = WidgetStore.isVolumeTrigger(this);
        if (!volTrigger) {
            if (action == KeyEvent.ACTION_DOWN) {
                handler.post(() -> adjustMediaVolume(AudioManager.ADJUST_RAISE));
            }
            return true;
        }

        boolean pttHardware = WidgetStore.isPushToTalk(this)
                && WidgetStore.getVoiceMode(this) != WidgetStore.VOICE_MODE_MUSE_AUTO;

        if (pttHardware) {
            // Short tap (< 250ms) = Volume Up +1 with OLED HUD; Hold (>= 250ms) = Hardware Push-to-Talk!
            if (action == KeyEvent.ACTION_DOWN) {
                if (!volUpDown) {
                    volUpDown = true;
                    volUpPttStarted = false;
                    handler.postDelayed(volUpLongPressTask, 250L);
                }
                return true;
            } else if (action == KeyEvent.ACTION_UP) {
                handler.removeCallbacks(volUpLongPressTask);
                boolean startedPtt = volUpPttStarted;
                volUpDown = false;
                volUpPttStarted = false;
                if (startedPtt) {
                    handler.post(this::endPushToTalk);
                } else {
                    long now = System.currentTimeMillis();
                    if (now - lastVolUpShortTapMs < 360L) {
                        lastVolUpShortTapMs = 0L;
                        handler.removeCallbacks(volUpSingleTapTask);
                        handler.post(this::cycleVoiceEngineOnCover);
                    } else {
                        lastVolUpShortTapMs = now;
                        handler.removeCallbacks(volUpSingleTapTask);
                        handler.postDelayed(volUpSingleTapTask, 320L);
                    }
                }
                return true;
            }
            return true;
        }

        // Hands-free mode: Short tap = Volume Up +1; Double tap = Switch AI Engine; Long press (>= 420ms) = Toggle continuous voice
        if (action == KeyEvent.ACTION_DOWN) {
            if (!volUpDown) {
                volUpDown = true;
                volUpConsumed = false;
                volUpPttStarted = false;
                handler.postDelayed(volUpLongPressTask, 420L);
            }
            return true;
        } else if (action == KeyEvent.ACTION_UP) {
            handler.removeCallbacks(volUpLongPressTask);
            boolean wasLong = volUpConsumed;
            volUpDown = false;
            volUpConsumed = false;
            volUpPttStarted = false;
            if (!wasLong) {
                long now = System.currentTimeMillis();
                if (now - lastVolUpShortTapMs < 360L) {
                    lastVolUpShortTapMs = 0L;
                    handler.removeCallbacks(volUpSingleTapTask);
                    handler.post(this::cycleVoiceEngineOnCover);
                } else {
                    lastVolUpShortTapMs = now;
                    handler.removeCallbacks(volUpSingleTapTask);
                    handler.postDelayed(volUpSingleTapTask, 320L);
                }
            }
            return true;
        }
        return true;
    }

    private void rebuildDeckIfVisible() {
        if (deckRoot != null) {
            showDeck();
        }
    }

    private void wakeFloatingControls() {
        if (floatingControls == null) return;
        handler.removeCallbacks(dimFloatingControlsTask);
        floatingControls.animate().alpha(0.92f).setDuration(150L).start();
        handler.postDelayed(dimFloatingControlsTask, 2800L);
    }

    private void showDeck() {
        if (coverWm == null) initCoverDisplay();
        if (coverWm == null || coverDisplayCtx == null) return;

        hidePill();
        hideDeck();

        Point size = new Point();
        coverDisplay.getRealSize(size);
        if (size.x > 0 && size.y > 0) {
            coverWidth = size.x;
            coverHeight = size.y;
        }

        List<WidgetStore.WidgetItem> widgets = WidgetStore.getWidgets(this);
        boolean liveCharmHome = WidgetStore.isLiveCharmHome(this);
        boolean fullscreen = liveCharmHome
                || WidgetStore.isFullscreen(this)
                || (!widgets.isEmpty() && widgets.get(0).squareMode);
        int topBarH = fullscreen ? 0 : 28;
        int canvasH = coverHeight - topBarH;

        FrameLayout root = new FrameLayout(coverWindowCtx);
        root.setBackgroundColor(Color.BLACK);
        root.setClickable(true);
        root.setFocusable(false);
        // Absorb any stray touches/swipes so Samsung cover widgets underneath NEVER trigger!
        root.setOnTouchListener((v, ev) -> {
            wakeFloatingControls();
            return true;
        });

        LinearLayout vertical = new LinearLayout(coverWindowCtx);
        vertical.setOrientation(LinearLayout.VERTICAL);
        root.addView(vertical, new FrameLayout.LayoutParams(coverWidth, coverHeight));

        if (!fullscreen) {
            vertical.addView(buildTopBar(topBarH), new LinearLayout.LayoutParams(coverWidth, topBarH));
        }

        LinearLayout pagesRow = new LinearLayout(coverWindowCtx);
        pagesRow.setOrientation(LinearLayout.HORIZONTAL);
        pageTitles.clear();

        // PAGE 0: True Living 60fps Voice AI Charm (Plush / OLED Robot dual skin!)
        if (liveCharmHome) {
            View liveCharmPage = buildTrueLiveCharmPage(coverWidth, canvasH);
            pagesRow.addView(liveCharmPage, new LinearLayout.LayoutParams(coverWidth, canvasH));
            pageTitles.add("AI 참");
        }

        // PAGE 1+: Unlimited hosted Android widgets
        for (WidgetStore.WidgetItem item : widgets) {
            View page = buildWidgetPage(item, coverWidth, canvasH);
            pagesRow.addView(page, new LinearLayout.LayoutParams(coverWidth, canvasH));
            pageTitles.add(item.label);
        }

        if (WidgetStore.isQuickAppsPage(this) || (!liveCharmHome && widgets.isEmpty())) {
            View quickPage = buildQuickAppsPage(coverWidth, canvasH);
            pagesRow.addView(quickPage, new LinearLayout.LayoutParams(coverWidth, canvasH));
            pageTitles.add("빠른 실행");
        }

        totalPages = pagesRow.getChildCount();
        if (currentPage >= totalPages) currentPage = 0;

        pagerScroll = new HorizontalScrollView(coverWindowCtx) {
            @Override
            public boolean onInterceptTouchEvent(MotionEvent ev) {
                // On Page 0 (Live AI Charm), block HorizontalScrollView from stealing pet/rub/swipe gestures!
                // Users switch pages cleanly via the top-right < > buttons.
                if (currentPage == 0 && WidgetStore.isLiveCharmHome(CoverOverlayService.this)) {
                    return false;
                }
                return super.onInterceptTouchEvent(ev);
            }

            private float downX;
            @Override
            public boolean onTouchEvent(MotionEvent ev) {
                wakeFloatingControls();
                if (currentPage == 0 && WidgetStore.isLiveCharmHome(CoverOverlayService.this)) {
                    return true;
                }
                boolean handled = super.onTouchEvent(ev);
                if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                    downX = ev.getX();
                } else if (ev.getAction() == MotionEvent.ACTION_UP
                        || ev.getAction() == MotionEvent.ACTION_CANCEL) {
                    float dx = ev.getX() - downX;
                    int scrollX = getScrollX();
                    int target = Math.round((float) scrollX / coverWidth);
                    if (Math.abs(dx) > coverWidth * 0.18f) {
                        target = dx < 0 ? currentPage + 1 : currentPage - 1;
                    }
                    scrollToPage(target);
                }
                return handled;
            }
        };
        pagerScroll.setHorizontalScrollBarEnabled(false);
        pagerScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        pagerScroll.addView(pagesRow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, canvasH));
        vertical.addView(pagerScroll, new LinearLayout.LayoutParams(coverWidth, canvasH));

        if (fullscreen && !liveCharmHome) {
            LinearLayout floating = new LinearLayout(coverWindowCtx);
            floating.setOrientation(LinearLayout.HORIZONTAL);
            floating.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xCC141B2E);
            bg.setStroke(1, 0x667B9BFF);
            bg.setCornerRadius(14f);
            floating.setBackground(bg);
            floating.setPadding(6, 2, 6, 2);

            if (totalPages > 1) {
                floating.addView(makeBarButton("‹", v -> {
                    wakeFloatingControls();
                    scrollToPage(currentPage - 1);
                }));
                floating.addView(makeBarButton("›", v -> {
                    wakeFloatingControls();
                    scrollToPage(currentPage + 1);
                }));
            }

            FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, 26, Gravity.TOP | Gravity.END);
            flp.setMargins(0, 6, 8, 0);
            root.addView(floating, flp);
            floatingControls = floating;
            handler.postDelayed(dimFloatingControlsTask, 2800L);
        }

        // Sleek OLED mini Volume HUD (top-center, hidden until user clicks Vol+ / Vol-)
        TextView volHud = new TextView(coverWindowCtx);
        volHud.setTextColor(Color.WHITE);
        volHud.setTextSize(TypedValue.COMPLEX_UNIT_PX, 12f);
        volHud.setTypeface(Typeface.DEFAULT_BOLD);
        volHud.setGravity(Gravity.CENTER);
        GradientDrawable volBg = new GradientDrawable();
        volBg.setColor(0xDD11182C);
        volBg.setStroke(1, 0xFF6C8CFF);
        volBg.setCornerRadius(14f);
        volHud.setBackground(volBg);
        volHud.setPadding(12, 4, 12, 4);
        volHud.setVisibility(View.GONE);
        FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        vlp.setMargins(0, 6, 0, 0);
        root.addView(volHud, vlp);
        volumeHudView = volHud;

        @SuppressWarnings("deprecation")
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                coverWidth,
                coverHeight,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                flags,
                PixelFormat.OPAQUE);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 0;
        lp.y = 0;

        try {
            coverWm.addView(root, lp);
            deckRoot = root;
            deckShownAtMs = System.currentTimeMillis();
            updateClockText();
            updatePageIndicators();
            pagerScroll.post(() -> pagerScroll.scrollTo(currentPage * coverWidth, 0));
            handler.removeCallbacks(clockTicker);
            handler.postDelayed(clockTicker, 15000L);
        } catch (Exception e) {
            Log.e(TAG, "Failed to attach cover deck overlay", e);
        }
    }

    /**
     * PAGE 0: True Standalone Realtime Voice AI Charm (Gemini Live API + 60fps Blinking/Lip-Sync Avatar).
     */
    private View buildTrueLiveCharmPage(int wPx, int hPx) {
        int skin = WidgetStore.getAvatarSkin(this);
        FrameLayout pageRoot = new FrameLayout(coverWindowCtx);
        pageRoot.setBackgroundColor(Color.BLACK);

        CharmAvatarView avatar = new CharmAvatarView(coverWindowCtx);
        avatar.setSkin(skin);
        avatar.setAccessory(CharmMemoryStore.getAccessory(this));
        avatar.setMusicDancing(CharmNotificationService.isMusicPlaying());
        avatar.setSessionState(getActiveVoiceState());
        avatar.start();
        liveAvatarView = avatar;
        if (isCoverScreenActive()) registerMotionSensor();

        CharmOverlayViews.CharmSparkleOverlay sparkles = new CharmOverlayViews.CharmSparkleOverlay(coverWindowCtx);
        sparkleViews.add(sparkles);

        if (CharmAvatarView.isFullWidthSkin(skin)) {
            // FULL 512x260 AMOLED FACE (Neon Bot & Pixel Tamagotchi) — NO mic button, big clock & live transcript!
            pageRoot.addView(avatar, new FrameLayout.LayoutParams(wPx, hPx));
            pageRoot.addView(sparkles, new FrameLayout.LayoutParams(wPx, hPx));

            TextView smallClock = new TextView(coverWindowCtx);
            smallClock.setTextColor(0xF2FFFFFF);
            smallClock.setTextSize(TypedValue.COMPLEX_UNIT_PX, 28f);
            smallClock.setTypeface(Typeface.DEFAULT_BOLD);
            smallClock.setPadding(14, 8, 10, 4);
            smallClock.setShadowLayer(4f, 0f, 1f, Color.BLACK);
            pageRoot.addView(smallClock, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.START));
            charmClockViews.add(smallClock);

            // Top-right Live Connection & Active Engine Badge (tap to switch AI model!)
            TextView cBadge = new TextView(coverWindowCtx);
            cBadge.setTextSize(TypedValue.COMPLEX_UNIT_PX, 15f);
            cBadge.setTypeface(Typeface.DEFAULT_BOLD);
            cBadge.setPadding(11, 5, 11, 5);
            cBadge.setOnClickListener(v -> cycleVoiceEngineOnCover());
            FrameLayout.LayoutParams cblp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.END);
            cblp.setMargins(0, 8, 10, 0);
            pageRoot.addView(cBadge, cblp);
            connBadgeView = cBadge;
            connBadgeChatView = null;
            chatTimerChipView = null;
            userBubbleView = null;
            coverWeatherView = null;
            idleAlertView = null;
            idleDashboardBox = null;
            activeChatBox = null;
            updateConnBadgeUi(getActiveVoiceState(), "");

            // Bottom live transcript caption pill (large, clean, auto-wraps up to 2 lines)
            TextView badge = new TextView(coverWindowCtx);
            badge.setText(isAnyVoiceActive() ? "듣고 있어요..." : "");
            badge.setTextColor(0xFF9AC0FF);
            badge.setTextSize(TypedValue.COMPLEX_UNIT_PX, 20f);
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            badge.setGravity(Gravity.START | Gravity.BOTTOM);
            badge.setMaxLines(2);
            badge.setEllipsize(TextUtils.TruncateAt.END);
            badge.setPadding(14, 4, 14, 10);
            badge.setShadowLayer(4f, 0f, 1f, Color.BLACK);
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                    wPx, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.START);
            pageRoot.addView(badge, blp);
            robotBadgeView = badge;
            deskMicPill = null;
            liveMicButton = null;

            // Attach rich Tamagotchi gestures + Hold Character for Push-to-Talk!
            attachCharmGestures(avatar, avatar, sparkles, robotBadgeView, true);
            return pageRoot;
        }

        // 2-COLUMN DUAL-MODE Z FLIP COVER LAYOUT:
        // Left (IDLE)  = HUGE Clock (64px) + Bold Date/Battery (20px) + Live Weather (19px) + Engine Pill (15px)
        // Left (VOICE) = Full-height Live Chat Transcript Window (21px, up to 6 lines!) + Compact Header
        // Right        = Big 232x232 3D Character (Press & Hold = Push-to-Talk!)
        LinearLayout row = new LinearLayout(coverWindowCtx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(12, 0, 0, 0);

        FrameLayout leftContainer = new FrameLayout(coverWindowCtx);
        leftContainer.setPadding(0, 8, 0, 8);

        // --- STATE A: IDLE BIG DASHBOARD (Unified OLED Bubble Design System) ---
        LinearLayout idleBox = new LinearLayout(coverWindowCtx);
        idleBox.setOrientation(LinearLayout.VERTICAL);
        idleBox.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        idleBox.setPadding(2, 0, 4, 0);

        // Row 1: Big Clock (56px) + Compact Engine/Conn Pill
        LinearLayout topClockRow = new LinearLayout(coverWindowCtx);
        topClockRow.setOrientation(LinearLayout.HORIZONTAL);
        topClockRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView bigTime = new TextView(coverWindowCtx);
        bigTime.setTextColor(Color.WHITE);
        bigTime.setTextSize(TypedValue.COMPLEX_UNIT_PX, 56f);
        bigTime.setTypeface(Typeface.DEFAULT_BOLD);
        bigTime.setIncludeFontPadding(false);
        topClockRow.addView(bigTime);
        charmClockViews.add(bigTime);

        TextView cBadge = new TextView(coverWindowCtx);
        cBadge.setTextSize(TypedValue.COMPLEX_UNIT_PX, 12.5f);
        cBadge.setTypeface(Typeface.DEFAULT_BOLD);
        cBadge.setPadding(9, 4, 9, 4);
        cBadge.setSingleLine(true);
        cBadge.setOnClickListener(v -> cycleVoiceEngineOnCover());
        connBadgeView = cBadge;
        LinearLayout.LayoutParams cBadgeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cBadgeLp.setMargins(8, 0, 0, 0);
        topClockRow.addView(cBadge, cBadgeLp);
        idleBox.addView(topClockRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Row 2: Bold Date + Battery (18.5px)
        TextView dateTv = new TextView(coverWindowCtx);
        dateTv.setTextColor(0xFFD6E4FF);
        dateTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 18.5f);
        dateTv.setTypeface(Typeface.DEFAULT_BOLD);
        dateTv.setSingleLine(true);
        dateTv.setEllipsize(TextUtils.TruncateAt.END);
        dateTv.setPadding(2, 4, 0, 2);
        idleBox.addView(dateTv);
        charmDateViews.add(dateTv);

        // Row 3: Live Weather (17.5px)
        TextView weatherTv = new TextView(coverWindowCtx);
        weatherTv.setTextColor(0xFFA8E6FF);
        weatherTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 17.5f);
        weatherTv.setTypeface(Typeface.DEFAULT_BOLD);
        weatherTv.setSingleLine(true);
        weatherTv.setEllipsize(TextUtils.TruncateAt.END);
        weatherTv.setPadding(2, 1, 0, 8);
        String cachedW = CharmWeatherTools.getCachedCoverWeather();
        weatherTv.setText(cachedW.isEmpty() ? "🌤 날씨 불러오는 중" : cachedW);
        coverWeatherView = weatherTv;
        idleBox.addView(weatherTv);

        // Row 4: Unified Chat-Bubble Style Alert Slot (Timer / Morning Call / KakaoTalk / Music / Mood)
        TextView alertTv = new TextView(coverWindowCtx);
        alertTv.setTextColor(0xFFEAF6FF);
        alertTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 16.5f);
        alertTv.setTypeface(Typeface.DEFAULT_BOLD);
        alertTv.setMaxLines(2);
        alertTv.setLineSpacing(2f, 1f);
        alertTv.setEllipsize(TextUtils.TruncateAt.END);
        alertTv.setPadding(12, 7, 12, 7);
        alertTv.setVisibility(View.GONE);
        idleAlertView = alertTv;
        LinearLayout.LayoutParams alertLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alertLp.setMargins(0, 2, 6, 0);
        idleBox.addView(alertTv, alertLp);

        leftContainer.addView(idleBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        idleDashboardBox = idleBox;

        // --- STATE B: ACTIVE LIVE CHAT WINDOW ---
        LinearLayout chatBox = new LinearLayout(coverWindowCtx);
        chatBox.setOrientation(LinearLayout.VERTICAL);
        chatBox.setGravity(Gravity.TOP | Gravity.START);
        chatBox.setPadding(2, 2, 6, 2);

        LinearLayout chatHeader = new LinearLayout(coverWindowCtx);
        chatHeader.setOrientation(LinearLayout.HORIZONTAL);
        chatHeader.setGravity(Gravity.CENTER_VERTICAL);
        chatHeader.setPadding(0, 0, 0, 8);

        TextView miniClock = new TextView(coverWindowCtx);
        miniClock.setTextColor(0xFFB8C8E8);
        miniClock.setTextSize(TypedValue.COMPLEX_UNIT_PX, 15.5f);
        miniClock.setTypeface(Typeface.DEFAULT_BOLD);
        miniClock.setPadding(0, 0, 6, 0);
        chatHeader.addView(miniClock);
        charmClockViews.add(miniClock);

        TextView chatBadge = new TextView(coverWindowCtx);
        chatBadge.setTextSize(TypedValue.COMPLEX_UNIT_PX, 13f);
        chatBadge.setTypeface(Typeface.DEFAULT_BOLD);
        chatBadge.setPadding(9, 4, 9, 4);
        chatBadge.setSingleLine(true);
        chatBadge.setOnClickListener(v -> cycleVoiceEngineOnCover());
        connBadgeChatView = chatBadge;
        chatHeader.addView(chatBadge);

        TextView cTimer = new TextView(coverWindowCtx);
        cTimer.setTextColor(0xFF56E8FF);
        cTimer.setTextSize(TypedValue.COMPLEX_UNIT_PX, 12.5f);
        cTimer.setTypeface(Typeface.DEFAULT_BOLD);
        cTimer.setSingleLine(true);
        cTimer.setPadding(6, 0, 0, 0);
        cTimer.setVisibility(View.GONE);
        chatTimerChipView = cTimer;
        chatHeader.addView(cTimer);

        chatBox.addView(chatHeader, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // User Question Bubble (right-aligned, sleek blue OLED pill — stays visible while AI replies!)
        TextView uBubble = new TextView(coverWindowCtx);
        uBubble.setTextColor(0xFFEAF4FF);
        uBubble.setTextSize(TypedValue.COMPLEX_UNIT_PX, 15.5f);
        uBubble.setTypeface(Typeface.DEFAULT_BOLD);
        uBubble.setGravity(Gravity.START);
        uBubble.setMaxLines(2);
        uBubble.setLineSpacing(2f, 1f);
        uBubble.setEllipsize(TextUtils.TruncateAt.START);
        GradientDrawable userBubbleBg = new GradientDrawable();
        userBubbleBg.setCornerRadii(new float[]{16f, 16f, 4f, 4f, 16f, 16f, 16f, 16f});
        userBubbleBg.setColor(0xFF17365E);
        userBubbleBg.setStroke(1, 0xFF3E78C9);
        uBubble.setBackground(userBubbleBg);
        uBubble.setPadding(11, 6, 11, 6);
        uBubble.setVisibility(View.GONE);
        LinearLayout.LayoutParams ublp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ublp.gravity = Gravity.END;
        ublp.setMargins(18, 0, 0, 6);
        chatBox.addView(uBubble, ublp);
        userBubbleView = uBubble;

        // AI Reply Bubble (left-aligned, dark lavender OLED bubble with tail-style top-left corner!)
        TextView statusTv = new TextView(coverWindowCtx);
        statusTv.setTextColor(0xFFEAF2FF);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 18.5f);
        statusTv.setTypeface(Typeface.DEFAULT_BOLD);
        statusTv.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        statusTv.setMaxLines(5);
        statusTv.setLineSpacing(3f, 1f);
        statusTv.setEllipsize(TextUtils.TruncateAt.END);
        GradientDrawable chatBubbleBg = new GradientDrawable();
        chatBubbleBg.setCornerRadii(new float[]{4f, 4f, 16f, 16f, 16f, 16f, 16f, 16f});
        chatBubbleBg.setColor(0xFF1A152C);
        chatBubbleBg.setStroke(1, 0xFF54428A);
        statusTv.setBackground(chatBubbleBg);
        statusTv.setPadding(11, 8, 11, 8);
        LinearLayout.LayoutParams ablp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        ablp.setMargins(0, 0, 8, 0);
        chatBox.addView(statusTv, ablp);
        charmStatusViews.add(statusTv);
        liveStatusView = statusTv;
        deskMicPill = null;
        liveMicButton = null;

        leftContainer.addView(chatBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        activeChatBox = chatBox;

        boolean initiallyActive = isAnyVoiceActive();
        idleBox.setVisibility(initiallyActive ? View.GONE : View.VISIBLE);
        chatBox.setVisibility(initiallyActive ? View.VISIBLE : View.GONE);

        updateConnBadgeUi(getActiveVoiceState(), "");
        CharmWeatherTools.refreshCoverWeatherAsync("서울", brief -> handler.post(() -> {
            if (coverWeatherView != null && brief != null && !brief.isEmpty()) {
                coverWeatherView.setText(brief);
            }
        }));

        row.addView(leftContainer, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        // Right: Full-height 60fps Blinking & Lip-Syncing Borderless 3D Charm Avatar (Hold = Push-to-Talk!)
        int boxSz = hPx;
        FrameLayout rightWrap = new FrameLayout(coverWindowCtx);
        rightWrap.setClipChildren(false);
        rightWrap.addView(avatar, new FrameLayout.LayoutParams(boxSz, boxSz, Gravity.CENTER));
        rightWrap.addView(sparkles, new FrameLayout.LayoutParams(boxSz, boxSz, Gravity.CENTER));
        attachCharmGestures(sparkles, avatar, sparkles, statusTv, false);
        row.addView(rightWrap, new LinearLayout.LayoutParams(boxSz, boxSz));

        pageRoot.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        return pageRoot;
    }

    private void styleIdleAlertBubble(String text, int textColor, int bgColor, int strokeColor) {
        if (idleAlertView == null) return;
        if (text == null || text.isEmpty()) {
            idleAlertView.setText("");
            idleAlertView.setVisibility(View.GONE);
            return;
        }
        idleAlertView.setText(text);
        idleAlertView.setTextColor(textColor);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadii(new float[]{4f, 4f, 16f, 16f, 16f, 16f, 16f, 16f});
        bg.setColor(bgColor);
        bg.setStroke(1, strokeColor);
        idleAlertView.setBackground(bg);
        idleAlertView.setVisibility(View.VISIBLE);
    }

    private void showTemporaryMood(TextView statusTv, String msg, int color, boolean isRobotBadge) {
        if (isVoiceCurrentlyBusy()) return;
        if (!isRobotBadge && idleAlertView != null) {
            // Keep the big idle clock/weather dashboard 100% steady — show unified lavender bubble!
            styleIdleAlertBubble(msg, color, 0xFF1F1630, 0xFF6B4FA8);
            handler.postDelayed(() -> {
                if (!isVoiceCurrentlyBusy()) {
                    updateClockText();
                }
            }, 2000L);
            return;
        }
        if (statusTv == null) return;
        statusTv.setText(msg);
        statusTv.setTextColor(color);
        handler.postDelayed(() -> {
            if (!isVoiceCurrentlyBusy()) {
                if (isRobotBadge) {
                    statusTv.setText("");
                } else {
                    statusTv.setTextColor(0xFF9AC0FF);
                    updateClockText();
                }
            }
        }, 2000L);
    }

    /**
     * 6 Playful Tamagotchi/Charm Touch Gestures:
     *  - Single tap: happy hop + sparkle burst
     *  - Double tap: joyful 360 spin-jump + heart explosion
     *  - Rub left/right: purring pet lean + continuous floating hearts
     *  - Swipe up: super high stretch-jump
     *  - Swipe down: cozy nap mode (Zzz) / swipe or tap to wake!
     *  - Long press: chubby squish tickle + wiggle!
     */
    private void attachCharmGestures(View touchTarget,
                                     CharmAvatarView avatar,
                                     CharmOverlayViews.CharmSparkleOverlay sparkles,
                                     TextView statusTv,
                                     boolean isRobotBadge) {
        final float[] downPos = {0f, 0f};
        final float[] lastRubX = {0f};
        final float[] rubAccum = {0f};
        final long[] lastRubBurst = {0L};
        final boolean[] charHoldPttActive = {false};
        final boolean[] twoFingerTriggered = {false};

        final Runnable fastHoldPttTask = () -> {
            if (twoFingerTriggered[0]) return;
            charHoldPttActive[0] = true;
            touchTarget.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            avatar.triggerSquishTickle();
            sparkles.burst(downPos[0], downPos[1]);
            beginPushToTalk();
        };

        final Runnable twoFingerHandsFreeTask = () -> {
            twoFingerTriggered[0] = true;
            if (charHoldPttActive[0]) {
                charHoldPttActive[0] = false;
            }
            try {
                Vibrator vib = getSystemService(Vibrator.class);
                if (vib != null && vib.hasVibrator()) {
                    vib.vibrate(VibrationEffect.createWaveform(new long[]{0, 35, 55, 45}, -1));
                }
            } catch (Exception ignored) {}
            avatar.triggerDoubleTapSpin();
            sparkles.burst(downPos[0], downPos[1]);
            toggleHandsFreeGeminiLive();
        };

        GestureDetector gd = new GestureDetector(coverWindowCtx, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (charHoldPttActive[0] || twoFingerTriggered[0]) return true;
                touchTarget.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                boolean wasSleeping = avatar.isSleeping();
                avatar.triggerPetHappiness();
                CharmMemoryStore.addXp(CoverOverlayService.this, 3);
                sparkles.burst(e.getX(), e.getY());
                String msg = wasSleeping ? "깜짝이야! 깼어요 ✦" : MOOD_QUOTES[moodIndex++ % MOOD_QUOTES.length];
                showTemporaryMood(statusTv, msg, 0xFFFFB4D8, isRobotBadge);
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (charHoldPttActive[0] || twoFingerTriggered[0]) return true;
                handler.removeCallbacks(fastHoldPttTask);
                touchTarget.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                avatar.triggerDoubleTapSpin();
                sparkles.burst(e.getX(), e.getY());
                sparkles.burst(e.getX() - 32f, e.getY() - 18f);
                sparkles.burst(e.getX() + 32f, e.getY() - 18f);
                showTemporaryMood(statusTv, "신나요! 빙그르르 ♥", 0xFFFF86C8, isRobotBadge);
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (charHoldPttActive[0] || twoFingerTriggered[0] || e1 == null || e2 == null) return false;
                float dy = e2.getY() - e1.getY();
                float dx = e2.getX() - e1.getX();
                if (Math.abs(dy) > Math.abs(dx) * 1.15f && Math.abs(dy) > 36f) {
                    handler.removeCallbacks(fastHoldPttTask);
                    touchTarget.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    if (dy < 0) {
                        // Swipe UP -> Super Jump!
                        avatar.triggerSuperJump();
                        sparkles.burst(e2.getX(), e2.getY());
                        showTemporaryMood(statusTv, "점프! 우와아 ✦", 0xFF7CE8FF, isRobotBadge);
                    } else {
                        // Swipe DOWN -> Nap Zzz toggle!
                        avatar.triggerSleepyToggle();
                        showTemporaryMood(statusTv,
                                avatar.isSleeping() ? "졸려요... Zzz" : "잘 잤어요! ✦",
                                0xFFA7C4FF, isRobotBadge);
                    }
                    return true;
                }
                return false;
            }
        });
        gd.setIsLongpressEnabled(false);

        touchTarget.setOnTouchListener((v, ev) -> {
            wakeFloatingControls();
            if (v.getParent() != null) {
                v.getParent().requestDisallowInterceptTouchEvent(true);
            }

            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                downPos[0] = ev.getX();
                downPos[1] = ev.getY();
                lastRubX[0] = ev.getX();
                rubAccum[0] = 0f;
                charHoldPttActive[0] = false;
                twoFingerTriggered[0] = false;
                handler.removeCallbacks(fastHoldPttTask);
                handler.removeCallbacks(twoFingerHandsFreeTask);
                handler.postDelayed(fastHoldPttTask, 220L);
                gd.onTouchEvent(ev);
            } else if (act == MotionEvent.ACTION_POINTER_DOWN) {
                if (ev.getPointerCount() >= 2 && !twoFingerTriggered[0]) {
                    // 2 fingers placed on character -> cancel 1-finger PTT & arm 0.32s Hands-Free toggle!
                    handler.removeCallbacks(fastHoldPttTask);
                    handler.removeCallbacks(twoFingerHandsFreeTask);
                    handler.postDelayed(twoFingerHandsFreeTask, 320L);
                }
            } else if (act == MotionEvent.ACTION_POINTER_UP) {
                if (ev.getPointerCount() <= 2) {
                    handler.removeCallbacks(twoFingerHandsFreeTask);
                }
            } else if (act == MotionEvent.ACTION_MOVE) {
                if (charHoldPttActive[0] || twoFingerTriggered[0] || ev.getPointerCount() >= 2) return true;
                float dist = (float) Math.hypot(ev.getX() - downPos[0], ev.getY() - downPos[1]);
                if (dist > 26f) {
                    handler.removeCallbacks(fastHoldPttTask);
                }
                gd.onTouchEvent(ev);
                float dx = ev.getX() - lastRubX[0];
                lastRubX[0] = ev.getX();
                rubAccum[0] += Math.abs(dx);
                if (rubAccum[0] > 38f) {
                    float norm = (ev.getX() / Math.max(1f, v.getWidth()) - 0.5f) * 2f;
                    avatar.onPetRub(norm);
                    long now = System.currentTimeMillis();
                    if (now - lastRubBurst[0] > 260L) {
                        lastRubBurst[0] = now;
                        sparkles.burst(ev.getX(), ev.getY());
                        showTemporaryMood(statusTv, "쓰담쓰담 좋아요 ♥", 0xFFFF9AD2, isRobotBadge);
                    }
                }
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                handler.removeCallbacks(fastHoldPttTask);
                handler.removeCallbacks(twoFingerHandsFreeTask);
                if (twoFingerTriggered[0]) {
                    twoFingerTriggered[0] = false;
                    return true;
                }
                if (charHoldPttActive[0]) {
                    charHoldPttActive[0] = false;
                    endPushToTalk();
                    return true;
                }
                gd.onTouchEvent(ev);
            }
            return true;
        });
    }

    private View buildTopBar(int heightPx) {
        LinearLayout bar = new LinearLayout(coverWindowCtx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xFF0A0C12);
        bar.setPadding(8, 0, 6, 0);

        clockView = new TextView(coverWindowCtx);
        clockView.setTextColor(0xFFE6ECFF);
        clockView.setTextSize(TypedValue.COMPLEX_UNIT_PX, 13f);
        clockView.setTypeface(Typeface.DEFAULT_BOLD);
        bar.addView(clockView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        pageTitleView = new TextView(coverWindowCtx);
        pageTitleView.setTextColor(0xFF8E9BB8);
        pageTitleView.setTextSize(TypedValue.COMPLEX_UNIT_PX, 12f);
        pageTitleView.setSingleLine(true);
        pageTitleView.setEllipsize(TextUtils.TruncateAt.END);
        pageTitleView.setPadding(10, 0, 6, 0);
        bar.addView(pageTitleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        dotsContainer = new LinearLayout(coverWindowCtx);
        dotsContainer.setOrientation(LinearLayout.HORIZONTAL);
        dotsContainer.setGravity(Gravity.CENTER_VERTICAL);
        dotsContainer.setPadding(4, 0, 4, 0);
        bar.addView(dotsContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        bar.addView(makeBarButton("‹", v -> scrollToPage(currentPage - 1)));
        bar.addView(makeBarButton("›", v -> scrollToPage(currentPage + 1)));
        bar.addView(makeBarButton("✕", v -> {
            userCollapsedThisWake = true;
            hideDeck();
            showPill();
        }));

        return bar;
    }

    private TextView makeBarButton(String label, View.OnClickListener listener) {
        TextView btn = new TextView(coverWindowCtx);
        btn.setText(label);
        btn.setTextColor(0xFFF2F6FF);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_PX, 15f);
        btn.setGravity(Gravity.CENTER);
        btn.setMinWidth(28);
        btn.setPadding(5, 0, 5, 0);
        btn.setOnClickListener(listener);
        return btn;
    }

    private View buildWidgetPage(WidgetStore.WidgetItem item, int wPx, int hPx) {
        FrameLayout container = new FrameLayout(coverWindowCtx);
        container.setBackgroundColor(Color.BLACK);
        container.setClipChildren(true);

        AppWidgetProviderInfo info = appWidgetManager != null
                ? appWidgetManager.getAppWidgetInfo(item.appWidgetId)
                : null;

        if (info == null || widgetHost == null) {
            TextView err = new TextView(coverWindowCtx);
            err.setText("위젯을 불러올 수 없습니다 (" + item.label + ")");
            err.setTextColor(0xFF9AA4BD);
            err.setTextSize(TypedValue.COMPLEX_UNIT_PX, 13f);
            err.setGravity(Gravity.CENTER);
            container.addView(err, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return container;
        }

        try {
            AppWidgetHostView hostView = widgetHost.createView(coverDisplayCtx, item.appWidgetId, info);
            hostView.setAppWidget(item.appWidgetId, info);

            float scale = Math.max(0.50f, Math.min(1.60f, item.scale));
            int targetW = item.squareMode ? Math.min(wPx, hPx) : wPx;
            int targetH = hPx;
            int logicalW = Math.round(targetW / scale);
            int logicalH = Math.round(targetH / scale);

            float density = coverDisplayCtx.getResources().getDisplayMetrics().density;
            int wDp = Math.max(60, Math.round(logicalW / density));
            int hDp = Math.max(40, Math.round(logicalH / density));

            Bundle opts = new Bundle();
            opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, wDp);
            opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, wDp);
            opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, hDp);
            opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, hDp);
            hostView.updateAppWidgetOptions(opts);
            hostView.updateAppWidgetSize(opts, wDp, hDp, wDp, hDp);

            if (item.squareMode) {
                int boxSz = Math.min(hPx - 8, 244);
                final float r = boxSz * 0.24f;
                FrameLayout clipped = new FrameLayout(coverWindowCtx);
                clipped.setBackgroundColor(Color.WHITE);
                clipped.setClipToOutline(true);
                clipped.setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r);
                    }
                });
                hostView.setScaleX(scale);
                hostView.setScaleY(scale);
                clipped.addView(hostView, new FrameLayout.LayoutParams(logicalW, logicalH, Gravity.CENTER));
                container.addView(clipped, new FrameLayout.LayoutParams(boxSz, boxSz, Gravity.CENTER));
            } else {
                hostView.setScaleX(scale);
                hostView.setScaleY(scale);
                container.addView(hostView, new FrameLayout.LayoutParams(logicalW, logicalH, Gravity.CENTER));
            }
        } catch (Exception e) {
            Log.e(TAG, "Error creating widget view " + item.label, e);
        }

        return container;
    }

    private View buildQuickAppsPage(int wPx, int hPx) {
        LinearLayout page = new LinearLayout(coverWindowCtx);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER);
        page.setBackgroundColor(Color.BLACK);
        page.setPadding(12, 8, 12, 8);

        List<String> apps = WidgetStore.getInstalledQuickApps(this);
        LinearLayout row = new LinearLayout(coverWindowCtx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);

        PackageManager pm = getPackageManager();
        for (String pkg : apps) {
            LinearLayout card = new LinearLayout(coverWindowCtx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xFF13192B);
            bg.setStroke(1, 0xFF2B3554);
            bg.setCornerRadius(20f);
            card.setBackground(bg);
            card.setPadding(12, 12, 12, 12);

            ImageView iv = new ImageView(coverWindowCtx);
            String label = pkg;
            try {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                Drawable icon = pm.getApplicationIcon(ai);
                iv.setImageDrawable(icon);
                label = pm.getApplicationLabel(ai).toString();
            } catch (Exception ignored) {}
            card.addView(iv, new LinearLayout.LayoutParams(54, 54));

            TextView tv = new TextView(coverWindowCtx);
            tv.setText(label);
            tv.setTextColor(Color.WHITE);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 13f);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, 8, 0, 0);
            card.addView(tv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            final String targetPkg = pkg;
            card.setOnClickListener(v -> launchAppOnCover(targetPkg));

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, hPx - 44, 1f);
            clp.setMargins(6, 4, 6, 4);
            row.addView(card, clp);
        }

        page.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return page;
    }

    private void launchAppOnCover(String packageName) {
        Intent launch = getPackageManager().getLaunchIntentForPackage(packageName);
        if (launch == null) return;
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);

        lastExternalLaunchMs = System.currentTimeMillis();
        userCollapsedThisWake = true;
        hideDeck();
        showPill();

        try {
            if (coverDisplay != null) {
                ActivityOptions opts = ActivityOptions.makeBasic();
                opts.setLaunchDisplayId(coverDisplay.getDisplayId());
                startActivity(launch, opts.toBundle());
            } else {
                startActivity(launch);
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to launch " + packageName + " on cover", e);
        }
    }

    private void scrollToPage(int target) {
        if (pagerScroll == null || totalPages <= 0) return;
        int clamped = Math.max(0, Math.min(totalPages - 1, target));
        currentPage = clamped;
        pagerScroll.smoothScrollTo(currentPage * coverWidth, 0);
        updatePageIndicators();
    }

    private void updatePageIndicators() {
        if (pageTitleView != null && currentPage >= 0 && currentPage < pageTitles.size()) {
            pageTitleView.setText(pageTitles.get(currentPage));
        }
        if (dotsContainer == null) return;
        dotsContainer.removeAllViews();
        for (int i = 0; i < totalPages; i++) {
            View dot = new View(coverWindowCtx);
            GradientDrawable gd = new GradientDrawable();
            gd.setShape(GradientDrawable.OVAL);
            gd.setColor(i == currentPage ? 0xFF6C8CFF : 0xFF3E4760);
            dot.setBackground(gd);
            int sz = i == currentPage ? 8 : 6;
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(sz, sz);
            dlp.setMargins(3, 0, 3, 0);
            dotsContainer.addView(dot, dlp);
        }
    }

    private void updateClockText() {
        Date now = new Date();
        String time = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(now);
        String date = new SimpleDateFormat("M.d (E)", Locale.KOREAN).format(now);
        BatteryManager bm = getSystemService(BatteryManager.class);
        int pct = bm != null ? bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) : -1;
        String dateWithBatt = pct >= 0 ? (date + " · ⚡" + pct + "%") : date;

        if (clockView != null) {
            clockView.setText(pct >= 0 ? (time + " · " + pct + "%") : time);
        }
        for (TextView tv : charmClockViews) tv.setText(time);
        for (TextView tv : charmDateViews) tv.setText(dateWithBatt);
        String activeTimerNow = CharmAlarmTools.getActiveTimerSummary(this);
        String mcNow = CharmAlarmTools.getScheduledMorningCallSummary(this);
        boolean hasBannerNow = incomingMsgBannerUntilMs > System.currentTimeMillis() && !incomingMsgBannerText.isEmpty();
        boolean playingMusicNow = CharmNotificationService.isMusicPlaying();
        String trackNow = CharmNotificationService.getCurrentTrackLabel();

        if (chatTimerChipView != null) {
            if (!activeTimerNow.isEmpty()) {
                chatTimerChipView.setText(activeTimerNow);
                chatTimerChipView.setVisibility(View.VISIBLE);
            } else {
                chatTimerChipView.setText("");
                chatTimerChipView.setVisibility(View.GONE);
            }
        }
        // Always keep idle alert bubble (especially 1-second live timer countdown!) updated even during 60s warm PTT!
        if (idleAlertView != null) {
            if (hasBannerNow) {
                idleAlertView.setTextSize(TypedValue.COMPLEX_UNIT_PX, 16f);
                styleIdleAlertBubble(incomingMsgBannerText, 0xFFFFEB99, 0xFF2B2410, 0xFFC7A83B);
            } else if (!activeTimerNow.isEmpty()) {
                idleAlertView.setTextSize(TypedValue.COMPLEX_UNIT_PX, 18.5f);
                styleIdleAlertBubble(activeTimerNow, 0xFF6CEEFF, 0xFF0E2533, 0xFF2FA4D6);
            } else if (!mcNow.isEmpty()) {
                idleAlertView.setTextSize(TypedValue.COMPLEX_UNIT_PX, 16.5f);
                styleIdleAlertBubble(mcNow, 0xFFFFDA75, 0xFF2B200E, 0xFFC99432);
            } else if (playingMusicNow && !trackNow.isEmpty()) {
                idleAlertView.setTextSize(TypedValue.COMPLEX_UNIT_PX, 16f);
                styleIdleAlertBubble("♪ " + trackNow, 0xFF9AD4FF, 0xFF141E36, 0xFF4772B8);
            } else {
                styleIdleAlertBubble("", 0, 0, 0);
            }
        }
        if (!isVoiceCurrentlyBusy() && (activeChatBox == null || activeChatBox.getVisibility() != View.VISIBLE)) {
            for (TextView tv : charmStatusViews) {
                if (hasBannerNow) {
                    tv.setTextColor(0xFFFFE57F);
                    tv.setText(incomingMsgBannerText);
                } else if (!activeTimerNow.isEmpty()) {
                    tv.setTextColor(0xFF56E8FF);
                    tv.setText(activeTimerNow);
                } else if (!mcNow.isEmpty()) {
                    tv.setTextColor(0xFFFFD166);
                    tv.setText(mcNow);
                } else if (playingMusicNow && !trackNow.isEmpty()) {
                    tv.setTextColor(0xFF7CE8FF);
                    tv.setText("♪ " + trackNow);
                } else {
                    tv.setTextColor(0xFF8AA4D6);
                    tv.setText("캐릭 꾹 눌러 말하기 ✦");
                }
            }
        }
    }

    private void showPill() {
        if (coverWm == null || coverWindowCtx == null || pillRoot != null) return;

        TextView pill = new TextView(coverWindowCtx);
        pill.setText("◀");
        pill.setTextColor(0xDDFFFFFF);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_PX, 12f);
        pill.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xAA161E38);
        bg.setStroke(1, 0xCC6C8CFF);
        bg.setCornerRadii(new float[]{14f, 14f, 0f, 0f, 0f, 0f, 14f, 14f});
        pill.setBackground(bg);
        pill.setOnClickListener(v -> {
            userCollapsedThisWake = false;
            showDeck();
        });

        @SuppressWarnings("deprecation")
        int pillFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                24,
                64,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                pillFlags,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;

        try {
            coverWm.addView(pill, lp);
            pillRoot = pill;
        } catch (Exception e) {
            Log.e(TAG, "Failed to attach edge pill", e);
        }
    }

    private void pauseAllAnimations() {
        unregisterMotionSensor();
        handler.removeCallbacks(clockTicker);
        for (ValueAnimator a : activeAnimators) {
            try { if (a.isRunning()) a.pause(); } catch (Exception ignored) {}
        }
        if (liveAvatarView != null) liveAvatarView.stop();
        for (CharmOverlayViews.CharmHaloView h : haloViews) h.stop();
        for (CharmOverlayViews.CharmMicButton m : micButtons) m.stop();
    }

    private void resumeAllAnimations() {
        registerMotionSensor();
        for (ValueAnimator a : activeAnimators) {
            try { if (a.isPaused()) a.resume(); } catch (Exception ignored) {}
        }
        if (liveAvatarView != null) liveAvatarView.start();
        for (CharmOverlayViews.CharmHaloView h : haloViews) h.start();
        for (CharmOverlayViews.CharmMicButton m : micButtons) m.start();
        handler.removeCallbacks(clockTicker);
        handler.postDelayed(clockTicker, 15000L);
    }

    private void stopAllAnimations() {
        for (ValueAnimator a : activeAnimators) {
            try { a.cancel(); } catch (Exception ignored) {}
        }
        activeAnimators.clear();
        if (liveAvatarView != null) {
            liveAvatarView.stop();
            liveAvatarView = null;
        }
        for (CharmOverlayViews.CharmHaloView h : haloViews) h.stop();
        haloViews.clear();
        for (CharmOverlayViews.CharmSparkleOverlay s : sparkleViews) s.stop();
        sparkleViews.clear();
        for (CharmOverlayViews.CharmMicButton m : micButtons) m.stop();
        micButtons.clear();
        liveMicButton = null;
        deskMicPill = null;
        liveStatusView = null;
        robotBadgeView = null;
    }

    private void hideDeck() {
        handler.removeCallbacks(clockTicker);
        handler.removeCallbacks(dimFloatingControlsTask);
        handler.removeCallbacks(hideVolumeHudTask);
        closeVisionCamera(false);
        stopAllAnimations();
        charmClockViews.clear();
        charmDateViews.clear();
        charmStatusViews.clear();
        if (deckRoot != null && coverWm != null) {
            try { coverWm.removeViewImmediate(deckRoot); } catch (Exception ignored) {}
        }
        deckRoot = null;
        floatingControls = null;
        volumeHudView = null;
        pagerScroll = null;
        dotsContainer = null;
        clockView = null;
        pageTitleView = null;
    }

    private void hidePill() {
        if (pillRoot != null && coverWm != null) {
            try { coverWm.removeViewImmediate(pillRoot); } catch (Exception ignored) {}
        }
        pillRoot = null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        instance = null;
        if (liveClient != null) liveClient.stop();
        if (hybridClient != null) hybridClient.release();
        try { VoiceSessionService.stop(this); } catch (Exception ignored) {}
        handler.removeCallbacksAndMessages(null);
        hideDeck();
        hidePill();
        if (displayManager != null) {
            try { displayManager.unregisterDisplayListener(displayListener); } catch (Exception ignored) {}
        }
        if (cameraManager != null) {
            try { cameraManager.unregisterAvailabilityCallback(cameraAvailCallback); } catch (Exception ignored) {}
        }
        if (audioManager != null) {
            try { audioManager.unregisterAudioRecordingCallback(audioRecordingCallback); } catch (Exception ignored) {}
        }
        unregisterMotionSensor();
        try { unregisterReceiver(timeBatteryReceiver); } catch (Exception ignored) {}
        if (widgetHost != null) {
            try { widgetHost.stopListening(); } catch (Exception ignored) {}
        }
    }
}
