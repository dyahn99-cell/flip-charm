package com.dyahn.flipcover;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;
import android.util.Size;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.Collections;

/**
 * Muse Charm-style 1.9" OLED AI Vision Camera Viewfinder for Galaxy Z Flip 3 cover screen.
 * Uses rear main Camera2 directly inside the cover overlay:
 *  - Tap preview / shutter -> instant capture & AI visual explanation
 *  - Hold Volume Up while open -> capture + Push-to-Talk voice question about the photo
 *  - Auto-closes after 45s idle to protect battery & thermals
 */
public final class CoverVisionOverlay {
    private static final String TAG = "CoverVisionOverlay";

    public interface Callback {
        void onTapCapture(Bitmap capturedFrame);
        void onCloseRequested();
        void onCameraError(String message);
    }

    private final Context appCtx;
    private final Context windowCtx;
    private final int widthPx;
    private final int heightPx;
    private final Callback callback;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private FrameLayout rootView;
    private TextureView textureView;
    private View flashView;
    private TextView statusPill;

    private HandlerThread camThread;
    private Handler camHandler;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private Size previewSize = new Size(640, 480);
    private int sensorOrientation = 90;
    private volatile boolean open = false;
    private volatile boolean capturing = false;
    private volatile boolean retriedInUse = false;

    private final Runnable autoCloseTask;

    public CoverVisionOverlay(Context appCtx, Context windowCtx, int widthPx, int heightPx, Callback callback) {
        this.appCtx = appCtx.getApplicationContext();
        this.windowCtx = windowCtx;
        this.widthPx = widthPx;
        this.heightPx = heightPx;
        this.callback = callback;
        this.autoCloseTask = () -> {
            if (open) {
                Log.i(TAG, "Auto-closing idle vision viewfinder after 45s");
                this.callback.onCloseRequested();
            }
        };
    }

    public boolean isOpen() {
        return open;
    }

    public View buildView() {
        open = true;
        capturing = false;

        FrameLayout root = new FrameLayout(windowCtx);
        root.setBackgroundColor(Color.BLACK);
        root.setClickable(true);

        TextureView tv = new TextureView(windowCtx);
        tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                openCamera(surface);
            }
            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
                applyPreviewTransform(width, height);
            }
            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                closeCameraOnly();
                return true;
            }
            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
        });
        root.addView(tv, new FrameLayout.LayoutParams(widthPx, heightPx));
        textureView = tv;

        // Minimalist cyan viewfinder corner brackets
        View reticle = new ReticleView(windowCtx);
        root.addView(reticle, new FrameLayout.LayoutParams(widthPx, heightPx));

        // Shutter white/cyan flash layer
        View flash = new View(windowCtx);
        flash.setBackgroundColor(Color.WHITE);
        flash.setAlpha(0f);
        root.addView(flash, new FrameLayout.LayoutParams(widthPx, heightPx));
        flashView = flash;

        // Top-left live guide pill
        TextView pill = new TextView(windowCtx);
        pill.setText("👁 AI 비전 · 탭=설명 · 볼륨↑=질문");
        pill.setTextColor(Color.WHITE);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_PX, 11.5f);
        pill.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(0xAA0C1324);
        pillBg.setStroke(1, 0xCC4AD8FF);
        pillBg.setCornerRadius(12f);
        pill.setBackground(pillBg);
        pill.setPadding(10, 4, 10, 4);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        plp.setMargins(8, 8, 0, 0);
        root.addView(pill, plp);
        statusPill = pill;

        // Top-right close button
        TextView closeBtn = new TextView(windowCtx);
        closeBtn.setText("✕");
        closeBtn.setTextColor(Color.WHITE);
        closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_PX, 15f);
        closeBtn.setGravity(Gravity.CENTER);
        GradientDrawable cBg = new GradientDrawable();
        cBg.setColor(0xAA101628);
        cBg.setCornerRadius(14f);
        closeBtn.setBackground(cBg);
        closeBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            callback.onCloseRequested();
        });
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(34, 28, Gravity.TOP | Gravity.END);
        clp.setMargins(0, 8, 8, 0);
        root.addView(closeBtn, clp);

        // Bottom-center shutter pill
        TextView shutter = new TextView(windowCtx);
        shutter.setText("📷 찰칵 · 이게 뭐야?");
        shutter.setTextColor(Color.WHITE);
        shutter.setTextSize(TypedValue.COMPLEX_UNIT_PX, 12f);
        shutter.setTypeface(Typeface.DEFAULT_BOLD);
        shutter.setGravity(Gravity.CENTER);
        GradientDrawable sBg = new GradientDrawable();
        sBg.setColor(0xCC2952FF);
        sBg.setStroke(2, 0xFF7BE8FF);
        sBg.setCornerRadius(18f);
        shutter.setBackground(sBg);
        shutter.setPadding(16, 6, 16, 6);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        slp.setMargins(0, 0, 0, 10);
        root.addView(shutter, slp);

        View.OnClickListener captureClick = v -> {
            if (capturing) return;
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            Bitmap bmp = captureCurrentFrame();
            if (bmp != null) {
                capturing = true;
                playShutterFlash(false);
                mainHandler.postDelayed(() -> callback.onTapCapture(bmp), 130L);
            }
        };
        tv.setOnClickListener(captureClick);
        shutter.setOnClickListener(captureClick);

        rootView = root;
        mainHandler.removeCallbacks(autoCloseTask);
        mainHandler.postDelayed(autoCloseTask, 45000L);
        return root;
    }

    /**
     * Captures the current viewfinder frame immediately (used for both tap-capture & Vol+ PTT vision).
     */
    public Bitmap captureCurrentFrame() {
        if (!open || textureView == null || !textureView.isAvailable()) return null;
        try {
            Bitmap raw = textureView.getBitmap(widthPx, heightPx);
            if (raw == null) return null;
            Matrix rot = new Matrix();
            rot.postRotate(180f);
            Bitmap upright = Bitmap.createBitmap(raw, 0, 0, raw.getWidth(), raw.getHeight(), rot, true);
            if (upright != raw) raw.recycle();
            return upright;
        } catch (Exception e) {
            Log.e(TAG, "captureCurrentFrame failed", e);
            return null;
        }
    }

    public void playShutterFlash(boolean isVoiceMode) {
        if (statusPill != null) {
            statusPill.setText(isVoiceMode ? "📸 캡처됨 · 질문하세요!" : "📸 찰칵 · AI 분석 중...");
        }
        if (flashView != null) {
            flashView.setBackgroundColor(isVoiceMode ? 0xFF42F59E : Color.WHITE);
            flashView.setAlpha(0.75f);
            flashView.animate().alpha(0f).setDuration(220L).start();
        }
    }

    public void release() {
        open = false;
        capturing = false;
        mainHandler.removeCallbacks(autoCloseTask);
        closeCameraOnly();
        rootView = null;
        textureView = null;
        flashView = null;
        statusPill = null;
    }

    private void openCamera(SurfaceTexture st) {
        if (!open) return;
        if (appCtx.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            mainHandler.post(() -> callback.onCameraError("카메라 권한 필요"));
            return;
        }

        try {
            CameraManager cm = appCtx.getSystemService(CameraManager.class);
            if (cm == null) {
                mainHandler.post(() -> callback.onCameraError("카메라 서비스 없음"));
                return;
            }
            String rearId = null;
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics cc = cm.getCameraCharacteristics(id);
                Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    rearId = id;
                    Integer ori = cc.get(CameraCharacteristics.SENSOR_ORIENTATION);
                    sensorOrientation = (ori != null) ? ori : 90;
                    StreamConfigurationMap map = cc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                    if (map != null) {
                        Size[] sizes = map.getOutputSizes(SurfaceTexture.class);
                        previewSize = pickBestSize(sizes);
                    }
                    break;
                }
            }
            if (rearId == null) {
                mainHandler.post(() -> callback.onCameraError("후면 카메라 미감지"));
                return;
            }

            if (camThread == null) {
                camThread = new HandlerThread("FlipCharm-Camera2");
                camThread.start();
                camHandler = new Handler(camThread.getLooper());
            }

            st.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            mainHandler.post(() -> applyPreviewTransform(widthPx, heightPx));

            final String targetId = rearId;
            cm.openCamera(targetId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    if (!open) {
                        try { camera.close(); } catch (Exception ignored) {}
                        return;
                    }
                    cameraDevice = camera;
                    startPreviewSession(camera, st);
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    try { camera.close(); } catch (Exception ignored) {}
                    cameraDevice = null;
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    Log.e(TAG, "CameraDevice onError=" + error);
                    try { camera.close(); } catch (Exception ignored) {}
                    cameraDevice = null;
                    if ((error == ERROR_CAMERA_IN_USE || error == ERROR_MAX_CAMERAS_IN_USE) && open && !retriedInUse) {
                        retriedInUse = true;
                        mainHandler.postDelayed(() -> {
                            if (open && textureView != null && textureView.isAvailable()) {
                                openCamera(textureView.getSurfaceTexture());
                            }
                        }, 320L);
                        return;
                    }
                    mainHandler.post(() -> callback.onCameraError("카메라 열기 실패 (" + error + ")"));
                }
            }, camHandler);
        } catch (Exception e) {
            Log.e(TAG, "openCamera exception", e);
            mainHandler.post(() -> callback.onCameraError("카메라 오류"));
        }
    }

    private void startPreviewSession(CameraDevice camera, SurfaceTexture st) {
        try {
            Surface surface = new Surface(st);
            CaptureRequest.Builder req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            req.addTarget(surface);
            req.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            req.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);

            camera.createCaptureSession(Collections.singletonList(surface),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession session) {
                            if (!open || cameraDevice == null) {
                                try { session.close(); } catch (Exception ignored) {}
                                return;
                            }
                            captureSession = session;
                            try {
                                session.setRepeatingRequest(req.build(), null, camHandler);
                            } catch (Exception e) {
                                Log.e(TAG, "setRepeatingRequest failed", e);
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession session) {
                            mainHandler.post(() -> callback.onCameraError("프리뷰 구성 실패"));
                        }
                    }, camHandler);
        } catch (Exception e) {
            Log.e(TAG, "startPreviewSession failed", e);
        }
    }

    private void applyPreviewTransform(int viewW, int viewH) {
        if (textureView == null || viewW <= 0 || viewH <= 0) return;
        // On Z Flip 3 cover display (512x260 landscape), rear camera buffer is already naturally landscape
        // (e.g. 640x360 or 640x480). Center-crop fill smoothly without stretching!
        float bufW = previewSize.getWidth();
        float bufH = previewSize.getHeight();
        float viewRatio = (float) viewW / viewH;
        float bufRatio = bufW / bufH;

        float scaleX = 1f;
        float scaleY = 1f;
        if (bufRatio > viewRatio) {
            scaleX = bufRatio / viewRatio;
        } else {
            scaleY = viewRatio / bufRatio;
        }
        Matrix m = new Matrix();
        m.setScale(scaleX, scaleY, viewW * 0.5f, viewH * 0.5f);
        m.postRotate(180f, viewW * 0.5f, viewH * 0.5f);
        textureView.setTransform(m);
    }

    private static Size pickBestSize(Size[] sizes) {
        if (sizes == null || sizes.length == 0) return new Size(640, 480);
        Size best = sizes[0];
        float targetRatio = 512f / 260f; // ~1.97 landscape
        float bestScore = Float.MAX_VALUE;
        for (Size s : sizes) {
            int w = s.getWidth();
            int h = s.getHeight();
            if (w < 480 || w > 1280 || h < 240) continue;
            float ratioDiff = Math.abs(((float) w / h) - targetRatio);
            float sizeDiff = Math.abs(w - 720f) / 720f;
            float score = ratioDiff * 2.5f + sizeDiff;
            if (score < bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    private void closeCameraOnly() {
        try {
            if (captureSession != null) {
                captureSession.close();
                captureSession = null;
            }
        } catch (Exception ignored) {}
        try {
            if (cameraDevice != null) {
                cameraDevice.close();
                cameraDevice = null;
            }
        } catch (Exception ignored) {}
        if (camThread != null) {
            try { camThread.quitSafely(); } catch (Exception ignored) {}
            camThread = null;
            camHandler = null;
        }
    }

    /** Crisp glowing corner brackets for the Muse Charm viewfinder feel. */
    private static final class ReticleView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        ReticleView(Context ctx) {
            super(ctx);
            paint.setColor(0xBB6AE8FF);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3f);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            float padX = 28f;
            float padY = 44f;
            float len = 20f;
            // Top-left
            canvas.drawLine(padX, padY, padX + len, padY, paint);
            canvas.drawLine(padX, padY, padX, padY + len, paint);
            // Top-right
            canvas.drawLine(w - padX, padY, w - padX - len, padY, paint);
            canvas.drawLine(w - padX, padY, w - padX, padY + len, paint);
            // Bottom-left
            canvas.drawLine(padX, h - padY, padX + len, h - padY, paint);
            canvas.drawLine(padX, h - padY, padX, h - padY - len, paint);
            // Bottom-right
            canvas.drawLine(w - padX, h - padY, w - padX - len, h - padY, paint);
            canvas.drawLine(w - padX, h - padY, w - padX, h - padY - len, paint);
        }
    }
}
