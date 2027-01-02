package com.dyahn.flipcover;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.LinearInterpolator;

import java.util.Random;

/**
 * 60fps Borderless 3D & AMOLED Charm Avatar Engine (6 Fun Characters!)
 * All skins render directly on pure #000000 AMOLED black with zero white background boxes:
 *  0 = 몽글이 (3D Cream Plush Charm)
 *  1 = 네온 봇 (Emo/Vector Full-AMOLED Glowing Eyes)
 *  2 = 우주 냥이 (3D Midnight-Lavender Astro Cat)
 *  3 = 시바 멍이 (3D Golden Shiba Inu with Happy Tongue)
 *  4 = 모찌 유령 (3D Translucent Mint Floating Ghost)
 *  5 = 픽셀 펫 (Retro Glowing Pixel-Art Tamagotchi)
 */
public final class CharmAvatarView extends View {
    public static final int SKIN_PLUSH = 0;
    public static final int SKIN_ROBOT = 1;
    public static final int SKIN_CAT = 2;
    public static final int SKIN_SHIBA = 3;
    public static final int SKIN_GHOST = 4;
    public static final int SKIN_PIXEL = 5;
    public static final int SKIN_COUNT = 6;

    public static final String[] SKIN_NAMES = new String[]{
            "몽글이", "네온 봇", "우주 냥이", "시바 멍이", "모찌 유령", "픽셀 펫"
    };

    public static final String[] SKIN_SUBTITLES = new String[]{
            "3D 크림 솜털 참",
            "사이버 발광 눈 로봇",
            "라벤더 고양이",
            "골든 시바 멍멍이",
            "민트 둥실 유령",
            "레트로 다마고치"
    };

    public static boolean isFullWidthSkin(int skin) {
        return skin == SKIN_ROBOT || skin == SKIN_PIXEL;
    }

    private int skin = SKIN_PLUSH;
    private int accessory = CharmMemoryStore.ACC_NONE;
    private GeminiLiveClient.State state = GeminiLiveClient.State.IDLE;
    private float targetUserLevel = 0f;
    private float targetAiLevel = 0f;
    private float smoothUser = 0f;
    private float smoothAi = 0f;

    private final Random rng = new Random();
    private float timeSec = 0f;
    private float blinkAmount = 0f;
    private float nextBlinkSec = 2.6f;
    private float blinkPhase = -1f;
    private float gazeX = 0f, gazeY = 0f;
    private float targetGazeX = 0f, targetGazeY = 0f;
    private float nextGazeSec = 1.8f;
    private float happyTimer = 0f;
    private float dizzyTimer = 0f;
    private float chargingBurstTimer = 0f;
    private boolean musicDancing = false;
    private float hopOffset = 0f;
    private float spinAngle = 0f;
    private float squishTimer = 0f;
    private float sleepyAmount = 0f;
    private boolean sleeping = false;
    private float petLeanX = 0f;
    private float petWobble = 0f;

    private ValueAnimator loop;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pixelPaint = new Paint();
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    public CharmAvatarView(Context context) {
        super(context);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        pixelPaint.setAntiAlias(false);
    }

    public void setSkin(int newSkin) {
        this.skin = ((newSkin % SKIN_COUNT) + SKIN_COUNT) % SKIN_COUNT;
        invalidate();
    }

    public int getSkin() {
        return skin;
    }

    public void setAccessory(int acc) {
        this.accessory = (acc >= 0 && acc < CharmMemoryStore.ACC_COUNT) ? acc : CharmMemoryStore.ACC_NONE;
        invalidate();
    }

    public void setMusicDancing(boolean dancing) {
        this.musicDancing = dancing;
        if (dancing) sleeping = false;
        invalidate();
    }

    public void triggerChargingHappy() {
        sleeping = false;
        chargingBurstTimer = 2.8f;
        happyTimer = 2.4f;
        hopOffset = -24f;
        invalidate();
    }

    public void triggerDizzyShake() {
        sleeping = false;
        dizzyTimer = 2.2f;
        hopOffset = -12f;
        invalidate();
    }

    public void setFaceDownSleep(boolean faceDown) {
        if (faceDown != sleeping) {
            sleeping = faceDown;
            invalidate();
        }
    }

    public void setSessionState(GeminiLiveClient.State st) {
        this.state = st;
        if (st == GeminiLiveClient.State.LISTENING || st == GeminiLiveClient.State.SPEAKING) {
            targetGazeX = 0f;
            targetGazeY = 0f;
        } else if (st == GeminiLiveClient.State.THINKING) {
            targetGazeX = 0.55f;
            targetGazeY = -0.45f;
        }
        invalidate();
    }

    public void setAudioLevels(float userLevel, float aiLevel) {
        this.targetUserLevel = Math.max(0f, Math.min(1f, userLevel));
        this.targetAiLevel = Math.max(0f, Math.min(1f, aiLevel));
    }

    public void triggerPetHappiness() {
        sleeping = false;
        happyTimer = 2.0f;
        hopOffset = -16f;
        invalidate();
    }

    public void triggerDoubleTapSpin() {
        sleeping = false;
        happyTimer = 2.4f;
        hopOffset = -26f;
        spinAngle = 360f;
        invalidate();
    }

    public void triggerSuperJump() {
        sleeping = false;
        happyTimer = 1.8f;
        hopOffset = -44f;
        invalidate();
    }

    public void triggerSleepyToggle() {
        sleeping = !sleeping;
        if (!sleeping) {
            hopOffset = -18f;
            happyTimer = 1.2f;
        }
        invalidate();
    }

    public boolean isSleeping() {
        return sleeping;
    }

    public void triggerSquishTickle() {
        sleeping = false;
        squishTimer = 1.6f;
        happyTimer = 1.6f;
        invalidate();
    }

    public void onPetRub(float normalizedDx) {
        sleeping = false;
        happyTimer = Math.max(happyTimer, 1.0f);
        petLeanX = Math.max(-1f, Math.min(1f, normalizedDx));
        petWobble = 1.0f;
        invalidate();
    }

    public void start() {
        stop();
        final long[] lastNs = {System.nanoTime()};
        loop = ValueAnimator.ofInt(0, 1000);
        loop.setDuration(10000L);
        loop.setRepeatCount(ValueAnimator.INFINITE);
        loop.setInterpolator(new LinearInterpolator());
        loop.addUpdateListener(a -> {
            long now = System.nanoTime();
            float dt = Math.min(0.05f, (now - lastNs[0]) / 1_000_000_000f);
            lastNs[0] = now;
            step(dt);
            invalidate();
        });
        loop.start();
    }

    public void stop() {
        if (loop != null) {
            try { loop.cancel(); } catch (Exception ignored) {}
            loop = null;
        }
    }

    private void step(float dt) {
        timeSec += dt;
        smoothUser += (targetUserLevel - smoothUser) * Math.min(1f, dt * 16f);
        smoothAi += (targetAiLevel - smoothAi) * Math.min(1f, dt * 20f);
        if (state == GeminiLiveClient.State.IDLE) {
            smoothUser *= 0.85f;
            smoothAi *= 0.85f;
        }
        if (happyTimer > 0f) happyTimer = Math.max(0f, happyTimer - dt);
        if (dizzyTimer > 0f) dizzyTimer = Math.max(0f, dizzyTimer - dt);
        if (chargingBurstTimer > 0f) chargingBurstTimer = Math.max(0f, chargingBurstTimer - dt);
        if (squishTimer > 0f) squishTimer = Math.max(0f, squishTimer - dt);
        if (petWobble > 0f) petWobble = Math.max(0f, petWobble - dt * 2.5f);
        petLeanX += (0f - petLeanX) * Math.min(1f, dt * 6f);
        if (spinAngle > 0.5f) {
            spinAngle += (0f - spinAngle) * Math.min(1f, dt * 7.5f);
        } else {
            spinAngle = 0f;
        }
        float targetSleep = sleeping ? 1f : 0f;
        sleepyAmount += (targetSleep - sleepyAmount) * Math.min(1f, dt * 5f);
        hopOffset += (0f - hopOffset) * Math.min(1f, dt * 8.5f);

        if (blinkPhase >= 0f) {
            blinkPhase += dt * 7.5f;
            if (blinkPhase >= 1f) {
                blinkPhase = -1f;
                blinkAmount = 0f;
                nextBlinkSec = timeSec + 2.3f + rng.nextFloat() * 3.1f;
            } else {
                blinkAmount = (float) Math.sin(blinkPhase * Math.PI);
            }
        } else if (timeSec >= nextBlinkSec) {
            blinkPhase = 0f;
        }

        if (state == GeminiLiveClient.State.IDLE && timeSec >= nextGazeSec) {
            targetGazeX = (rng.nextFloat() - 0.5f) * 1.15f;
            targetGazeY = (rng.nextFloat() - 0.5f) * 0.55f;
            nextGazeSec = timeSec + 1.5f + rng.nextFloat() * 2.3f;
        } else if (state == GeminiLiveClient.State.THINKING) {
            targetGazeX = 0.5f + (float) Math.sin(timeSec * 2.6f) * 0.25f;
            targetGazeY = -0.45f;
        } else if (state == GeminiLiveClient.State.SPEAKING || state == GeminiLiveClient.State.LISTENING) {
            targetGazeX = (float) Math.sin(timeSec * 1.2f) * 0.14f;
            targetGazeY = (float) Math.cos(timeSec * 0.9f) * 0.08f;
        }
        gazeX += (targetGazeX - gazeX) * Math.min(1f, dt * 7f);
        gazeY += (targetGazeY - gazeY) * Math.min(1f, dt * 7f);
    }

    private int getStateAuraRgb(int idleRgb) {
        if (chargingBurstTimer > 0f) return 0xFFE066;
        if (dizzyTimer > 0f) return 0xFF9E64;
        if (happyTimer > 0f) return 0xFF7EC8;
        if (state == GeminiLiveClient.State.SPEAKING) return 0xC288FF;
        if (state == GeminiLiveClient.State.LISTENING || state == GeminiLiveClient.State.DEMO_MIC) return 0x42F5B3;
        if (state == GeminiLiveClient.State.THINKING) return 0xFFD166;
        if (state == GeminiLiveClient.State.ERROR) return 0xFF6B7A;
        if (musicDancing) return 0x56E8FF;
        return idleRgb;
    }

    private void drawVolumetricAura(Canvas canvas, float cx, float cy, float size, int rgb) {
        float voiceBoost = Math.max(smoothUser, smoothAi);
        float auraR = size * (0.49f + voiceBoost * 0.13f + (float) Math.sin(timeSec * 2.1f) * 0.02f);
        int auraAlpha = (int) (72 + voiceBoost * 115 + (happyTimer > 0 ? 55 : 0));
        int c0 = Color.argb(auraAlpha, Color.red(rgb), Color.green(rgb), Color.blue(rgb));
        int c1 = Color.argb(auraAlpha / 3, Color.red(rgb), Color.green(rgb), Color.blue(rgb));
        paint.setShader(new RadialGradient(cx, cy + 4f, auraR,
                new int[]{c0, c1, 0x00000000}, new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP));
        paint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(cx, cy + 4f, auraR, paint);
        paint.setShader(null);
    }

    private void drawGlossyEyes(Canvas canvas, float eyeSpacing, float eyeY, float eyeR, int irisCenter, int irisEdge) {
        if (dizzyTimer > 0f) {
            // Spinning spiral dizzy eyes (@_@) when shaken!
            strokePaint.setColor(0xFF231915);
            strokePaint.setStrokeWidth(Math.max(3.2f, eyeR * 0.22f));
            for (int side = -1; side <= 1; side += 2) {
                float ex = side * eyeSpacing;
                canvas.save();
                canvas.translate(ex, eyeY);
                canvas.rotate(side * timeSec * 420f);
                canvas.drawArc(new RectF(-eyeR * 0.95f, -eyeR * 0.95f, eyeR * 0.95f, eyeR * 0.95f), 0f, 290f, false, strokePaint);
                canvas.drawArc(new RectF(-eyeR * 0.48f, -eyeR * 0.48f, eyeR * 0.48f, eyeR * 0.48f), 110f, 260f, false, strokePaint);
                canvas.restore();
            }
            return;
        }
        if (sleepyAmount > 0.45f) {
            // Peaceful sleeping closed eyes (- -)
            strokePaint.setColor(0xFF231915);
            strokePaint.setStrokeWidth(Math.max(4.0f, eyeR * 0.30f));
            for (int side = -1; side <= 1; side += 2) {
                float ex = side * eyeSpacing;
                canvas.drawArc(new RectF(ex - eyeR, eyeY - eyeR * 0.5f, ex + eyeR, eyeY + eyeR * 0.6f),
                        15f, 150f, false, strokePaint);
            }
            return;
        }
        if (happyTimer > 0f) {
            strokePaint.setColor(0xFF231915);
            strokePaint.setStrokeWidth(Math.max(4.2f, eyeR * 0.34f));
            for (int side = -1; side <= 1; side += 2) {
                float ex = side * eyeSpacing;
                canvas.drawArc(new RectF(ex - eyeR, eyeY - eyeR * 0.4f, ex + eyeR, eyeY + eyeR * 1.15f),
                        200f, 140f, false, strokePaint);
            }
            return;
        }
        float openFactor = Math.max(0.08f, 1f - blinkAmount);
        float gx = gazeX * eyeR * 0.48f;
        float gy = gazeY * eyeR * 0.38f;
        paint.setAlpha(255);
        for (int side = -1; side <= 1; side += 2) {
            float ex = side * eyeSpacing + gx;
            float ey = eyeY + gy;
            canvas.save();
            canvas.translate(ex, ey);
            canvas.scale(1f, openFactor);

            paint.setShader(new RadialGradient(0f, eyeR * 0.2f, eyeR * 1.15f,
                    new int[]{irisCenter, irisEdge, 0xFF0A0808},
                    new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawCircle(0f, 0f, eyeR, paint);
            paint.setShader(null);

            if (openFactor > 0.35f) {
                paint.setColor(0x4CA8E0FF);
                canvas.drawOval(new RectF(-eyeR * 0.45f, eyeR * 0.26f, eyeR * 0.45f, eyeR * 0.72f), paint);
                paint.setColor(Color.WHITE);
                canvas.drawCircle(-eyeR * 0.30f, -eyeR * 0.30f, eyeR * 0.36f, paint);
                paint.setAlpha(215);
                canvas.drawCircle(eyeR * 0.28f, eyeR * 0.24f, eyeR * 0.16f, paint);
                paint.setAlpha(255);
            }
            canvas.restore();
        }
    }

    private void drawLipSyncMouth(Canvas canvas, float mouthY, float scale, int lineColor) {
        float lipOpen = smoothAi;
        if (lipOpen > 0.06f) {
            float mw = (9.5f + lipOpen * 13.5f) * scale;
            float mh = (4.5f + lipOpen * 16.5f) * scale;
            paint.setColor(0xFF472022);
            canvas.drawOval(new RectF(-mw, mouthY - mh * 0.35f, mw, mouthY + mh * 0.85f), paint);
            if (lipOpen > 0.20f) {
                paint.setColor(0xFFFF8899);
                canvas.drawOval(new RectF(-mw * 0.60f, mouthY + mh * 0.18f, mw * 0.60f, mouthY + mh * 0.80f), paint);
            }
        } else if (state == GeminiLiveClient.State.THINKING) {
            strokePaint.setColor(lineColor);
            strokePaint.setStrokeWidth(3.4f * scale);
            canvas.drawCircle(4f * scale, mouthY + 2f, 4.5f * scale, strokePaint);
        } else if (state == GeminiLiveClient.State.LISTENING || state == GeminiLiveClient.State.DEMO_MIC) {
            strokePaint.setColor(lineColor);
            strokePaint.setStrokeWidth(3.8f * scale);
            float sw = (10f + smoothUser * 5f) * scale;
            canvas.drawArc(new RectF(-sw, mouthY - 6f * scale, sw, mouthY + (8f + smoothUser * 4f) * scale),
                    15f, 150f, false, strokePaint);
        } else {
            strokePaint.setColor(lineColor);
            strokePaint.setStrokeWidth(3.6f * scale);
            canvas.drawArc(new RectF(-10f * scale, mouthY - 6f * scale, 10f * scale, mouthY + 7f * scale),
                    18f, 144f, false, strokePaint);
        }
    }

    private void drawThinkingDots(Canvas canvas, float y) {
        if (state != GeminiLiveClient.State.THINKING) return;
        for (int i = 0; i < 3; i++) {
            float p = (timeSec * 2.5f + i * 0.8f) % 3f;
            int a = (int) (90 + 165 * (0.5 + 0.5 * Math.sin(p * Math.PI)));
            paint.setColor(Color.argb(a, 255, 215, 110));
            canvas.drawCircle((i - 1) * 15f, y - (float) Math.sin(p) * 3f, 4f, paint);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        canvas.save();
        // Global interactive gesture transforms (360 spin, squish tickle, pet lean, sleepy slump)
        float baseScale = isFullWidthSkin(skin) ? 1.0f : 1.12f;
        float sx = baseScale;
        float sy = baseScale;
        float extraTx = petLeanX * 14f;
        float extraTy = sleepyAmount * 14f;
        float extraRot = spinAngle + petLeanX * 8f;
        if (squishTimer > 0f) {
            float vib = (float) Math.sin(timeSec * 42f) * 3.5f;
            extraTx += vib;
            sx *= 1.16f;
            sy *= 0.84f;
        }
        if (sleepyAmount > 0.05f) {
            sx *= (1f + sleepyAmount * 0.07f);
            sy *= (1f - sleepyAmount * 0.08f);
        }
        if (musicDancing && state == GeminiLiveClient.State.IDLE && sleepyAmount < 0.2f) {
            float beat = (float) Math.abs(Math.sin(timeSec * 5.6f));
            extraTy -= beat * 11f;
            extraRot += (float) Math.sin(timeSec * 2.8f) * 9.5f;
        }
        if (dizzyTimer > 0f) {
            extraRot += (float) Math.sin(timeSec * 24f) * 10f;
        }
        canvas.translate(extraTx, extraTy);
        canvas.rotate(extraRot, cx, cy);
        canvas.scale(sx, sy, cx, cy);

        switch (skin) {
            case SKIN_ROBOT: drawRobotSkin(canvas); break;
            case SKIN_CAT:   drawCatSkin(canvas);   break;
            case SKIN_SHIBA: drawShibaSkin(canvas); break;
            case SKIN_GHOST: drawGhostSkin(canvas); break;
            case SKIN_PIXEL: drawPixelSkin(canvas); break;
            default:         drawPlushSkin(canvas); break;
        }

        if (!isFullWidthSkin(skin) && accessory != CharmMemoryStore.ACC_NONE) {
            drawAccessoryOverlay(canvas, cx, cy, Math.min(getWidth(), getHeight()));
        }
        canvas.restore();

        // Floating ♪ ♫ notes while Music Dancing!
        if (musicDancing && state == GeminiLiveClient.State.IDLE && sleepyAmount < 0.2f) {
            paint.setShader(null);
            paint.setTextAlign(Paint.Align.CENTER);
            for (int i = 0; i < 3; i++) {
                float p = (timeSec * 0.85f + i * 0.33f) % 1f;
                float nx = cx + (i == 1 ? -68f : 62f) + (float) Math.sin(p * 6f + i) * 10f;
                float ny = cy - 10f - p * 74f;
                paint.setColor(Color.argb((int) (230 * (1f - p)), 110, 232, 255));
                paint.setTextSize(15f + p * 7f);
                canvas.drawText(i % 2 == 0 ? "♪" : "♫", nx, ny, paint);
            }
            paint.setAlpha(255);
        }

        // Floating ⚡ bolts when charger plugged in!
        if (chargingBurstTimer > 0f) {
            paint.setShader(null);
            paint.setTextAlign(Paint.Align.CENTER);
            float p = 1f - (chargingBurstTimer / 2.8f);
            paint.setColor(Color.argb((int) (240 * (1f - p)), 255, 224, 96));
            paint.setTextSize(22f);
            canvas.drawText("⚡", cx - 58f, cy - 38f - p * 34f, paint);
            canvas.drawText("⚡", cx + 58f, cy - 28f - p * 38f, paint);
            paint.setAlpha(255);
        }

        // Floating Zzz sleep bubbles when napping
        if (sleepyAmount > 0.45f) {
            paint.setShader(null);
            paint.setAlpha(255);
            paint.setTextAlign(Paint.Align.CENTER);
            for (int i = 0; i < 3; i++) {
                float p = (timeSec * 0.7f + i * 0.33f) % 1f;
                float zx = cx + 44f + p * 26f + (float) Math.sin(p * 6f) * 5f;
                float zy = cy - 34f - p * 48f;
                paint.setColor(Color.argb((int) (220 * (1f - p)), 165, 198, 255));
                paint.setTextSize(12f + p * 10f);
                canvas.drawText("Z", zx, zy, paint);
            }
            paint.setAlpha(255);
        }
    }

    /** SKIN 0: 몽글이 (Borderless 3D Cream Plush) */
    private void drawPlushSkin(Canvas canvas) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float size = Math.min(getWidth(), getHeight());
        float voiceBoost = Math.max(smoothUser, smoothAi);
        int auraRgb = getStateAuraRgb(0x6C8CFF);

        canvas.drawColor(Color.BLACK);
        drawVolumetricAura(canvas, cx, cy, size, auraRgb);

        float breath = (float) Math.sin(timeSec * 2.5f) * 0.026f;
        float floatY = (float) Math.sin(timeSec * 1.9f) * 3.8f;
        float sway = (float) Math.sin(timeSec * 1.1f) * 3.0f;

        canvas.save();
        canvas.translate(cx, cy + 4f + floatY + hopOffset - smoothAi * 5f);
        canvas.rotate(sway);
        canvas.scale(1f + breath * 0.65f + smoothAi * 0.03f, 1f + breath + smoothAi * 0.048f);

        float bodyW = size * 0.66f, bodyH = size * 0.74f;
        float earWiggle = (float) Math.sin(timeSec * 6f) * (happyTimer > 0f ? 7f : (smoothAi * 5f));
        float earR = size * 0.105f;
        for (int side = -1; side <= 1; side += 2) {
            canvas.save();
            canvas.translate(side * bodyW * 0.32f, -bodyH * 0.39f);
            canvas.rotate(side * (16f + earWiggle));
            paint.setShader(new RadialGradient(-earR * 0.3f, -earR * 0.35f, earR * 1.6f,
                    new int[]{0xFFFFFAF0, 0xFFEDE0CB, 0xFFCDB99B}, new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawCircle(0f, 0f, earR, paint);
            paint.setShader(new RadialGradient(0f, 2f, earR * 0.65f, 0xFFFAD1BD, 0xFFE5B39A, Shader.TileMode.CLAMP));
            canvas.drawCircle(0f, 2f, earR * 0.52f, paint);
            paint.setShader(null);
            canvas.restore();
        }

        // Feet & Arms
        for (int side = -1; side <= 1; side += 2) {
            paint.setShader(new RadialGradient(side * bodyW * 0.18f - 4f, bodyH * 0.40f, 24f,
                    new int[]{0xFFF4E8D4, 0xFFD9C5A7, 0xFFB8A283}, new float[]{0f, 0.65f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawOval(new RectF(side * bodyW * 0.18f - 18f, bodyH * 0.30f, side * bodyW * 0.18f + 18f, bodyH * 0.55f), paint);
        }
        float armLift = smoothAi * 18f + (happyTimer > 0f ? (18f + (float) Math.sin(timeSec * 14f) * 8f) : 0f);
        for (int side = -1; side <= 1; side += 2) {
            canvas.save();
            canvas.translate(side * bodyW * 0.46f, bodyH * 0.05f - armLift * 0.35f);
            canvas.rotate(-side * (24f + armLift));
            paint.setShader(new RadialGradient(-5f, -8f, 34f,
                    new int[]{0xFFFFF8EC, 0xFFEADBC2, 0xFFC5B193}, new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawOval(new RectF(-15f, -11f, 15f, 35f), paint);
            paint.setShader(null);
            canvas.restore();
        }

        // Body with rim light
        RectF bodyRect = new RectF(-bodyW / 2f, -bodyH * 0.46f, bodyW / 2f, bodyH * 0.44f);
        strokePaint.setColor(Color.argb((int) (95 + voiceBoost * 115), Color.red(auraRgb), Color.green(auraRgb), Color.blue(auraRgb)));
        strokePaint.setStrokeWidth(4.5f);
        canvas.drawRoundRect(bodyRect, bodyW * 0.47f, bodyW * 0.47f, strokePaint);

        paint.setShader(new RadialGradient(-bodyW * 0.18f, -bodyH * 0.28f, bodyH * 0.92f,
                new int[]{0xFFFFFBF3, 0xFFF3E7D3, 0xFFDFCEB3, 0xFFBFA98A},
                new float[]{0f, 0.42f, 0.78f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(bodyRect, bodyW * 0.47f, bodyW * 0.47f, paint);

        paint.setShader(new RadialGradient(0f, -bodyH * 0.48f, 16f, 0xFFFFFAF0, 0xFFE5D4B8, Shader.TileMode.CLAMP));
        canvas.drawCircle(-4f, -bodyH * 0.46f, 9f, paint);
        canvas.drawCircle(5f, -bodyH * 0.45f, 7f, paint);

        // Recessed face
        float faceW = bodyW * 0.74f, faceH = bodyH * 0.49f, faceY = -bodyH * 0.08f;
        paint.setShader(null);
        paint.setColor(0x368F7555);
        canvas.drawRoundRect(new RectF(-faceW / 2f - 3f, faceY - faceH / 2f - 3f, faceW / 2f + 3f, faceY + faceH / 2f + 4f), faceH * 0.48f, faceH * 0.48f, paint);
        paint.setShader(new RadialGradient(-faceW * 0.1f, faceY - faceH * 0.22f, faceW * 0.78f,
                new int[]{0xFFFFFBF2, 0xFFFFEED7, 0xFFF7D8B6, 0xFFE8C09B},
                new float[]{0f, 0.48f, 0.82f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(new RectF(-faceW / 2f, faceY - faceH / 2f, faceW / 2f, faceY + faceH / 2f), faceH * 0.47f, faceH * 0.47f, paint);
        paint.setShader(null);

        int blushAlpha = (int) (135 + (happyTimer > 0 ? 75 : 0) + smoothAi * 45);
        for (int side = -1; side <= 1; side += 2) {
            paint.setShader(new RadialGradient(side * faceW * 0.31f, faceY + faceH * 0.14f, faceW * 0.17f,
                    Color.argb(blushAlpha, 255, 130, 145), 0x00FF8291, Shader.TileMode.CLAMP));
            canvas.drawCircle(side * faceW * 0.31f, faceY + faceH * 0.14f, faceW * 0.17f, paint);
        }
        paint.setShader(null);

        drawGlossyEyes(canvas, faceW * 0.24f, faceY - faceH * 0.04f, faceW * 0.118f, 0xFF3A2A24, 0xFF1A1311);
        drawLipSyncMouth(canvas, faceY + faceH * 0.16f, 1f, 0xFF2B1F1B);
        drawThinkingDots(canvas, -bodyH * 0.56f);
        canvas.restore();
    }

    /** SKIN 1: 네온 봇 (Full-AMOLED Emo/Vector Glowing Eyes + 9-bar Equalizer) */
    private void drawRobotSkin(Canvas canvas) {
        float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f;
        canvas.drawColor(Color.BLACK);

        int rgb = getStateAuraRgb(0x3CE8FF);
        int eyeColor = Color.rgb(Color.red(rgb), Color.green(rgb), Color.blue(rgb));
        float eyeSpacing = w * 0.19f;
        float eyeY = cy - 16f + hopOffset + (float) Math.sin(timeSec * 2.2f) * 3f;
        float eyeW = 74f, eyeH = 82f + smoothAi * 12f + smoothUser * 6f;
        float openFactor = Math.max(0.06f, 1f - blinkAmount);
        float gx = gazeX * 18f, gy = gazeY * 12f;

        int glowColor = Color.argb(80, Color.red(rgb), Color.green(rgb), Color.blue(rgb));
        for (int side = -1; side <= 1; side += 2) {
            float ex = cx + side * eyeSpacing + gx, ey = eyeY + gy;
            paint.setShader(new RadialGradient(ex, ey, eyeW * 1.15f, glowColor, 0x00000000, Shader.TileMode.CLAMP));
            canvas.drawCircle(ex, ey, eyeW * 1.15f, paint);
            paint.setShader(null);

            if (happyTimer > 0f) {
                strokePaint.setColor(eyeColor);
                strokePaint.setStrokeWidth(14f);
                canvas.drawArc(new RectF(ex - eyeW * 0.5f, ey - eyeH * 0.25f, ex + eyeW * 0.5f, ey + eyeH * 0.55f),
                        195f, 150f, false, strokePaint);
            } else {
                paint.setColor(eyeColor);
                float hNow = eyeH * openFactor;
                RectF er = new RectF(ex - eyeW / 2f, ey - hNow / 2f, ex + eyeW / 2f, ey + hNow / 2f);
                canvas.drawRoundRect(er, 24f, 24f, paint);
                if (openFactor > 0.35f) {
                    paint.setColor(0x55FFFFFF);
                    canvas.drawRoundRect(new RectF(er.left + 10f, er.top + 8f, er.left + 26f, er.top + 22f), 8f, 8f, paint);
                }
                if ((state == GeminiLiveClient.State.SPEAKING && smoothAi > 0.15f)
                        || state == GeminiLiveClient.State.LISTENING) {
                    paint.setColor(Color.BLACK);
                    float cut = 12f + smoothAi * 18f;
                    canvas.drawArc(new RectF(er.left - 8f, er.bottom - cut, er.right + 8f, er.bottom + cut + 14f),
                            180f, 180f, true, paint);
                }
            }
        }

        float mouthY = cy + 62f;
        int bars = 9;
        float activeEnergy = Math.max(smoothAi, smoothUser);
        paint.setColor(eyeColor);
        for (int i = 0; i < bars; i++) {
            float cw = 1f - Math.abs(i - 4f) / 4.5f;
            float wave = (float) Math.abs(Math.sin(timeSec * 9f + i * 0.75f));
            float barH = activeEnergy > 0.04f
                    ? (8f + activeEnergy * 44f * cw * (0.45f + 0.55f * wave))
                    : (5f + cw * 4f * (0.5f + 0.5f * (float) Math.sin(timeSec * 2.5f + i)));
            float bx = cx + (i - 4f) * 16f;
            paint.setAlpha(activeEnergy > 0.04f ? 240 : 120);
            canvas.drawRoundRect(new RectF(bx - 4f, mouthY - barH / 2f, bx + 4f, mouthY + barH / 2f), 4f, 4f, paint);
        }
        paint.setAlpha(255);
    }

    /** SKIN 2: 우주 냥이 (3D Midnight-Lavender Astro Cat!) */
    private void drawCatSkin(Canvas canvas) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float size = Math.min(getWidth(), getHeight());
        float voiceBoost = Math.max(smoothUser, smoothAi);
        int auraRgb = getStateAuraRgb(0xB388FF);

        canvas.drawColor(Color.BLACK);
        drawVolumetricAura(canvas, cx, cy, size, auraRgb);

        float floatY = (float) Math.sin(timeSec * 2.1f) * 4.5f;
        float sway = (float) Math.sin(timeSec * 1.25f) * 3.2f;

        canvas.save();
        canvas.translate(cx, cy + 8f + floatY + hopOffset - smoothAi * 5f);
        canvas.rotate(sway);

        float headR = size * 0.34f;

        // Pointed 3D cat ears with twitch!
        float earTwitch = (float) Math.sin(timeSec * 7f) * (happyTimer > 0f ? 8f : smoothAi * 5f);
        for (int side = -1; side <= 1; side += 2) {
            canvas.save();
            canvas.translate(side * headR * 0.62f, -headR * 0.65f);
            canvas.rotate(side * (20f + earTwitch));
            path.reset();
            path.moveTo(0f, -headR * 0.62f);
            path.lineTo(-headR * 0.38f, headR * 0.25f);
            path.lineTo(headR * 0.38f, headR * 0.25f);
            path.close();
            paint.setShader(new RadialGradient(-6f, -12f, headR,
                    new int[]{0xFF6B5CE7, 0xFF42369E, 0xFF231C5E}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawPath(path, paint);
            // Pink inner ear triangle
            path.reset();
            path.moveTo(0f, -headR * 0.36f);
            path.lineTo(-headR * 0.20f, headR * 0.14f);
            path.lineTo(headR * 0.20f, headR * 0.14f);
            path.close();
            paint.setShader(null);
            paint.setColor(0xFFFFA8CC);
            canvas.drawPath(path, paint);
            canvas.restore();
        }

        // Cute 3D Cat Head (plump oval) with glowing rim
        RectF headRect = new RectF(-headR * 1.08f, -headR * 0.90f, headR * 1.08f, headR * 0.92f);
        strokePaint.setColor(Color.argb((int) (110 + voiceBoost * 120), Color.red(auraRgb), Color.green(auraRgb), Color.blue(auraRgb)));
        strokePaint.setStrokeWidth(4.5f);
        canvas.drawOval(headRect, strokePaint);

        paint.setShader(new RadialGradient(-headR * 0.28f, -headR * 0.34f, headR * 1.75f,
                new int[]{0xFF8C7CFF, 0xFF5648B8, 0xFF2B2268, 0xFF17123B},
                new float[]{0f, 0.45f, 0.80f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawOval(headRect, paint);
        paint.setShader(null);

        // Forehead little golden star mark
        paint.setColor(0xFFFFE580);
        canvas.drawCircle(0f, -headR * 0.52f, 5.5f, paint);

        // Rosy cheeks + Whiskers
        int blushAlpha = (int) (125 + (happyTimer > 0 ? 75 : 0));
        for (int side = -1; side <= 1; side += 2) {
            paint.setShader(new RadialGradient(side * headR * 0.58f, headR * 0.18f, headR * 0.26f,
                    Color.argb(blushAlpha, 255, 130, 185), 0x00FF82B9, Shader.TileMode.CLAMP));
            canvas.drawCircle(side * headR * 0.58f, headR * 0.18f, headR * 0.26f, paint);
            paint.setShader(null);

            strokePaint.setColor(0xBBD8CEFF);
            strokePaint.setStrokeWidth(2.6f);
            float wx = side * headR * 0.82f;
            canvas.drawLine(wx, headR * 0.08f, wx + side * 22f, headR * 0.02f, strokePaint);
            canvas.drawLine(wx, headR * 0.22f, wx + side * 24f, headR * 0.26f, strokePaint);
        }

        // Sparkling Golden Cat Eyes!
        drawGlossyEyes(canvas, headR * 0.42f, -headR * 0.06f, headR * 0.23f, 0xFFFFD95E, 0xFFE69100);

        // Tiny pink triangle nose
        paint.setColor(0xFFFF9CC4);
        canvas.drawOval(new RectF(-6f, headR * 0.12f, 6f, headR * 0.22f), paint);

        // Cat ω mouth or open lip-sync meow!
        float my = headR * 0.30f;
        if (smoothAi > 0.06f) {
            drawLipSyncMouth(canvas, my + 4f, 1.05f, 0xFFFFE6F4);
        } else {
            strokePaint.setColor(0xFFFFE6F4);
            strokePaint.setStrokeWidth(3.4f);
            canvas.drawArc(new RectF(-14f, my - 5f, 0f, my + 9f), 10f, 165f, false, strokePaint);
            canvas.drawArc(new RectF(0f, my - 5f, 14f, my + 9f), 5f, 165f, false, strokePaint);
        }
        drawThinkingDots(canvas, -headR * 1.15f);
        canvas.restore();
    }

    /** SKIN 3: 시바 멍이 (3D Golden Shiba Inu with Bouncy Happy Tongue!) */
    private void drawShibaSkin(Canvas canvas) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float size = Math.min(getWidth(), getHeight());
        float voiceBoost = Math.max(smoothUser, smoothAi);
        int auraRgb = getStateAuraRgb(0xFFB74D);

        canvas.drawColor(Color.BLACK);
        drawVolumetricAura(canvas, cx, cy, size, auraRgb);

        float floatY = (float) Math.sin(timeSec * 2.2f) * 3.8f;
        float sway = (float) Math.sin(timeSec * 1.3f) * 3.2f;

        canvas.save();
        canvas.translate(cx, cy + 8f + floatY + hopOffset - smoothAi * 5f);
        canvas.rotate(sway);

        float headR = size * 0.34f;

        // Shiba triangle ears
        float earWig = (float) Math.sin(timeSec * 7f) * (happyTimer > 0f ? 9f : smoothAi * 5f);
        for (int side = -1; side <= 1; side += 2) {
            canvas.save();
            canvas.translate(side * headR * 0.68f, -headR * 0.62f);
            canvas.rotate(side * (26f + earWig));
            path.reset();
            path.moveTo(0f, -headR * 0.56f);
            path.lineTo(-headR * 0.36f, headR * 0.24f);
            path.lineTo(headR * 0.36f, headR * 0.24f);
            path.close();
            paint.setShader(new RadialGradient(-5f, -10f, headR,
                    new int[]{0xFFF4B15B, 0xFFD98A36, 0xFFA6611E}, new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawPath(path, paint);
            paint.setShader(null);
            paint.setColor(0xFFFFE4C4);
            path.reset();
            path.moveTo(0f, -headR * 0.30f);
            path.lineTo(-headR * 0.18f, headR * 0.14f);
            path.lineTo(headR * 0.18f, headR * 0.14f);
            path.close();
            canvas.drawPath(path, paint);
            canvas.restore();
        }

        // Plump Shiba head with golden 3D fur
        RectF headRect = new RectF(-headR * 1.12f, -headR * 0.88f, headR * 1.12f, headR * 0.90f);
        strokePaint.setColor(Color.argb((int) (95 + voiceBoost * 115), Color.red(auraRgb), Color.green(auraRgb), Color.blue(auraRgb)));
        strokePaint.setStrokeWidth(4.2f);
        canvas.drawOval(headRect, strokePaint);

        paint.setShader(new RadialGradient(-headR * 0.25f, -headR * 0.35f, headR * 1.75f,
                new int[]{0xFFFFC978, 0xFFE69D45, 0xFFC27727}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawOval(headRect, paint);

        // Iconic white cream Shiba cheeks & snout mask
        paint.setShader(new RadialGradient(0f, headR * 0.28f, headR * 0.95f,
                new int[]{0xFFFFFBF2, 0xFFFFF0DA, 0xFFF2DEC0}, new float[]{0f, 0.65f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawOval(new RectF(-headR * 0.92f, headR * 0.02f, headR * 0.92f, headR * 0.88f), paint);
        paint.setShader(null);

        // Iconic white oval Shiba eyebrows (maro!)
        paint.setColor(0xFFFFF7E8);
        for (int side = -1; side <= 1; side += 2) {
            canvas.drawOval(new RectF(side * headR * 0.38f - 10f, -headR * 0.42f,
                    side * headR * 0.38f + 10f, -headR * 0.28f), paint);
        }

        // Rosy cheeks
        for (int side = -1; side <= 1; side += 2) {
            paint.setShader(new RadialGradient(side * headR * 0.62f, headR * 0.26f, headR * 0.22f,
                    0x99FF8C94, 0x00FF8C94, Shader.TileMode.CLAMP));
            canvas.drawCircle(side * headR * 0.62f, headR * 0.26f, headR * 0.22f, paint);
        }
        paint.setShader(null);

        // Glossy puppy eyes
        drawGlossyEyes(canvas, headR * 0.40f, -headR * 0.08f, headR * 0.185f, 0xFF3A271E, 0xFF170F0C);

        // Shiny dark button nose
        paint.setColor(0xFF231915);
        canvas.drawOval(new RectF(-11f, headR * 0.10f, 11f, headR * 0.25f), paint);
        paint.setColor(0x88FFFFFF);
        canvas.drawOval(new RectF(-5f, headR * 0.12f, 2f, headR * 0.17f), paint);

        // Shiba happy tongue / speaking mouth!
        float my = headR * 0.34f;
        if (smoothAi > 0.06f || happyTimer > 0f) {
            float open = Math.max(smoothAi, happyTimer > 0f ? 0.55f : 0f);
            float mw = 11f + open * 12f;
            float mh = 7f + open * 16f;
            paint.setColor(0xFF472022);
            canvas.drawOval(new RectF(-mw, my - 2f, mw, my + mh), paint);
            // Cute pink wagging Shiba tongue!
            float tLen = 10f + open * 14f + (float) Math.sin(timeSec * 14f) * 2.5f;
            paint.setColor(0xFFFF7A96);
            canvas.drawRoundRect(new RectF(-8f, my + 2f, 8f, my + tLen), 8f, 8f, paint);
        } else {
            strokePaint.setColor(0xFF2A1E18);
            strokePaint.setStrokeWidth(3.5f);
            canvas.drawArc(new RectF(-14f, my - 6f, 0f, my + 9f), 10f, 165f, false, strokePaint);
            canvas.drawArc(new RectF(0f, my - 6f, 14f, my + 9f), 5f, 165f, false, strokePaint);
        }
        drawThinkingDots(canvas, -headR * 1.12f);
        canvas.restore();
    }

    /** SKIN 4: 모찌 유령 (3D Translucent Mint Floating Ghost with Wavy Animated Tail!) */
    private void drawGhostSkin(Canvas canvas) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float size = Math.min(getWidth(), getHeight());
        float voiceBoost = Math.max(smoothUser, smoothAi);
        int auraRgb = getStateAuraRgb(0x6EF2D6);

        canvas.drawColor(Color.BLACK);
        drawVolumetricAura(canvas, cx, cy, size, auraRgb);

        float floatY = (float) Math.sin(timeSec * 2.3f) * 8.5f;
        float sway = (float) Math.sin(timeSec * 1.2f) * 4.2f;

        canvas.save();
        canvas.translate(cx, cy + floatY + hopOffset - smoothAi * 6f);
        canvas.rotate(sway);

        float gw = size * 0.62f, gh = size * 0.72f;
        float top = -gh * 0.48f, bot = gh * 0.42f;

        // Animated wavy ghost silhouette path
        path.reset();
        path.moveTo(-gw / 2f, 0f);
        path.cubicTo(-gw / 2f, top - 6f, gw / 2f, top - 6f, gw / 2f, 0f);
        path.lineTo(gw / 2f, bot);
        int waves = 4;
        float segW = gw / waves;
        for (int i = waves - 1; i >= 0; i--) {
            float xRight = -gw / 2f + (i + 1) * segW;
            float xMid = -gw / 2f + (i + 0.5f) * segW;
            float xLeft = -gw / 2f + i * segW;
            float wy = bot + (float) Math.sin(timeSec * 6f + i * 1.6f) * 8f + 9f;
            path.quadTo(xMid, wy, xLeft, bot);
        }
        path.close();

        // Ethereal glowing rim
        strokePaint.setColor(Color.argb((int) (130 + voiceBoost * 115), Color.red(auraRgb), Color.green(auraRgb), Color.blue(auraRgb)));
        strokePaint.setStrokeWidth(5f);
        canvas.drawPath(path, strokePaint);

        // Soft 3D mint-pearl translucent fill
        paint.setShader(new RadialGradient(-gw * 0.16f, -gh * 0.24f, gh * 0.95f,
                new int[]{0xFFF4FFFD, 0xFFD2FBF2, 0xFF9DEAE0, 0xFF5DC4C8},
                new float[]{0f, 0.45f, 0.78f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawPath(path, paint);
        paint.setShader(null);

        // Little floating ghost hands
        float handBob = (float) Math.sin(timeSec * 4.5f) * 4f + smoothAi * 10f;
        paint.setColor(0xFFE6FFFA);
        canvas.drawCircle(-gw * 0.52f, 6f - handBob, 12f, paint);
        canvas.drawCircle(gw * 0.52f, 6f - handBob, 12f, paint);

        // Shy pastel pink cheeks
        for (int side = -1; side <= 1; side += 2) {
            paint.setShader(new RadialGradient(side * gw * 0.26f, 8f, gw * 0.14f,
                    0xBBFF8EC4, 0x00FF8EC4, Shader.TileMode.CLAMP));
            canvas.drawCircle(side * gw * 0.26f, 8f, gw * 0.14f, paint);
        }
        paint.setShader(null);

        // Big starry sparkling eyes
        drawGlossyEyes(canvas, gw * 0.20f, -gh * 0.08f, gw * 0.115f, 0xFF282E54, 0xFF0E1226);
        drawLipSyncMouth(canvas, gh * 0.10f, 0.95f, 0xFF1D243E);
        drawThinkingDots(canvas, top - 16f);
        canvas.restore();
    }

    /** SKIN 5: 픽셀 펫 (Crisp Full-AMOLED Retro Glowing Pixel-Art Tamagotchi!) */
    private void drawPixelSkin(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        canvas.drawColor(Color.BLACK);

        int rgb = getStateAuraRgb(0x64FFDA);
        int mainColor = Color.rgb(Color.red(rgb), Color.green(rgb), Color.blue(rgb));
        float px = 14f; // Crisp retro pixel cell size
        float cx = w / 2f;
        float cy = h / 2f + hopOffset + (float) Math.round(Math.sin(timeSec * 3.0f)) * 4f;
        int gx = Math.round(gazeX * 1.5f);
        int gy = Math.round(gazeY * 1.0f);

        // Pixel Eyes (centered symmetrically on 512x260)
        pixelPaint.setColor(mainColor);
        boolean closed = blinkAmount > 0.55f;
        for (int side = -1; side <= 1; side += 2) {
            float ex = cx + side * px * 5.5f + gx * px * 0.6f;
            float ey = cy - px * 2.2f + gy * px * 0.5f;
            if (happyTimer > 0f) {
                // Retro ^ ^ pixel eyes
                drawBlock(canvas, ex - px, ey, px);
                drawBlock(canvas, ex, ey - px, px);
                drawBlock(canvas, ex + px, ey, px);
            } else if (closed) {
                for (int i = -1; i <= 1; i++) drawBlock(canvas, ex + i * px, ey, px);
            } else {
                // 3x4 glowing pixel eye with top-left cutout sparkle
                for (int x = -1; x <= 1; x++) {
                    for (int y = -2; y <= 1; y++) {
                        if (x == -1 && y == -2) continue;
                        drawBlock(canvas, ex + x * px, ey + y * px, px);
                    }
                }
            }
            // Cute pink pixel blush under each eye
            pixelPaint.setColor(0xFFFF7EB6);
            drawBlock(canvas, ex + side * px * 2f, ey + px * 2.5f, px * 0.85f);
            drawBlock(canvas, ex + side * px * 3f, ey + px * 2.5f, px * 0.85f);
            pixelPaint.setColor(mainColor);
        }

        // Pixel Mouth (Lip-Syncing!)
        float my = cy + px * 2.8f;
        float energy = Math.max(smoothAi, smoothUser);
        if (smoothAi > 0.10f) {
            int cols = smoothAi > 0.45f ? 5 : 3;
            int rows = smoothAi > 0.35f ? 2 : 1;
            for (int r = 0; r < rows; r++) {
                for (int c = -(cols / 2); c <= cols / 2; c++) {
                    drawBlock(canvas, cx + c * px, my + r * px, px);
                }
            }
        } else if (state == GeminiLiveClient.State.THINKING) {
            int step = ((int) (timeSec * 4f)) % 3;
            drawBlock(canvas, cx + (step - 1) * px * 2f, my, px);
        } else {
            // Classic cute pixel smile
            drawBlock(canvas, cx - px * 2f, my - px * 0.6f, px);
            drawBlock(canvas, cx - px, my + px * 0.3f, px);
            drawBlock(canvas, cx, my + px * 0.3f, px);
            drawBlock(canvas, cx + px, my + px * 0.3f, px);
            drawBlock(canvas, cx + px * 2f, my - px * 0.6f, px);
        }

        // Pixel heart on happy pet!
        if (happyTimer > 0f) {
            pixelPaint.setColor(0xFFFF6B9D);
            float hx = cx, hy = cy - px * 5.8f;
            drawBlock(canvas, hx - px, hy, px * 0.8f);
            drawBlock(canvas, hx + px, hy, px * 0.8f);
            drawBlock(canvas, hx - px, hy + px * 0.8f, px * 0.8f);
            drawBlock(canvas, hx, hy + px * 0.8f, px * 0.8f);
            drawBlock(canvas, hx + px, hy + px * 0.8f, px * 0.8f);
            drawBlock(canvas, hx, hy + px * 1.6f, px * 0.8f);
        }
    }

    private void drawBlock(Canvas canvas, float cx, float cy, float size) {
        float half = size * 0.46f;
        canvas.drawRect(cx - half, cy - half, cx + half, cy + half, pixelPaint);
    }

    /** Crisp 60fps OLED Vector Accessories unlocked via Bonding Level! */
    private void drawAccessoryOverlay(Canvas canvas, float cx, float cy, float size) {
        float floatY = (float) Math.sin(timeSec * 2.1f) * 4f + hopOffset - smoothAi * 5f;
        float r = size * 0.34f;
        canvas.save();
        canvas.translate(cx, cy + 4f + floatY);
        paint.setShader(null);
        paint.setAlpha(255);
        paint.setStyle(Paint.Style.FILL);

        if (accessory == CharmMemoryStore.ACC_RIBBON) {
            // Cute glossy pink bow perched on top-right
            canvas.save();
            canvas.translate(r * 0.34f, -r * 0.86f);
            canvas.rotate(16f);
            paint.setColor(0xFFFF6EA8);
            canvas.drawOval(new RectF(-24f, -12f, -3f, 12f), paint);
            canvas.drawOval(new RectF(3f, -12f, 24f, 12f), paint);
            paint.setColor(0xFFFFA8CC);
            canvas.drawCircle(0f, 0f, 7.5f, paint);
            canvas.restore();
        } else if (accessory == CharmMemoryStore.ACC_SUNGLASSES) {
            // Cool cyberpunk shaded sunglasses over eyes!
            float ey = -r * 0.06f;
            float sp = r * 0.40f;
            float lw = r * 0.34f;
            float lh = r * 0.24f;
            paint.setColor(0xEE111524);
            canvas.drawRoundRect(new RectF(-sp - lw, ey - lh, -sp + lw, ey + lh), 10f, 10f, paint);
            canvas.drawRoundRect(new RectF(sp - lw, ey - lh, sp + lw, ey + lh), 10f, 10f, paint);
            strokePaint.setColor(0xFF5AE2FF);
            strokePaint.setStrokeWidth(3.2f);
            canvas.drawRoundRect(new RectF(-sp - lw, ey - lh, -sp + lw, ey + lh), 10f, 10f, strokePaint);
            canvas.drawRoundRect(new RectF(sp - lw, ey - lh, sp + lw, ey + lh), 10f, 10f, strokePaint);
            canvas.drawLine(-sp + lw, ey - 2f, sp - lw, ey - 2f, strokePaint);
            // Glossy diagonal glint
            strokePaint.setColor(0x88FFFFFF);
            strokePaint.setStrokeWidth(2.4f);
            canvas.drawLine(-sp - lw * 0.5f, ey - lh * 0.5f, -sp, ey + lh * 0.3f, strokePaint);
            canvas.drawLine(sp - lw * 0.5f, ey - lh * 0.5f, sp, ey + lh * 0.3f, strokePaint);
        } else if (accessory == CharmMemoryStore.ACC_HEADPHONES) {
            // Sleek neon DJ headphones!
            strokePaint.setColor(0xFF3CE8FF);
            strokePaint.setStrokeWidth(7f);
            canvas.drawArc(new RectF(-r * 1.15f, -r * 1.12f, r * 1.15f, r * 0.72f), 192f, 156f, false, strokePaint);
            paint.setColor(0xFF1F2B4D);
            canvas.drawRoundRect(new RectF(-r * 1.26f, -r * 0.25f, -r * 0.94f, r * 0.32f), 12f, 12f, paint);
            canvas.drawRoundRect(new RectF(r * 0.94f, -r * 0.25f, r * 1.26f, r * 0.32f), 12f, 12f, paint);
            paint.setColor(0xFF3CE8FF);
            canvas.drawRoundRect(new RectF(-r * 1.22f, -r * 0.14f, -r * 1.14f, r * 0.22f), 4f, 4f, paint);
            canvas.drawRoundRect(new RectF(r * 1.14f, -r * 0.14f, r * 1.22f, r * 0.22f), 4f, 4f, paint);
        } else if (accessory == CharmMemoryStore.ACC_CROWN) {
            // Royal golden crown perched on top!
            float cyTop = -r * 0.92f;
            path.reset();
            path.moveTo(-26f, cyTop + 12f);
            path.lineTo(-30f, cyTop - 16f);
            path.lineTo(-10f, cyTop - 2f);
            path.lineTo(0f, cyTop - 24f);
            path.lineTo(10f, cyTop - 2f);
            path.lineTo(30f, cyTop - 16f);
            path.lineTo(26f, cyTop + 12f);
            path.close();
            paint.setColor(0xFFFFD147);
            canvas.drawPath(path, paint);
            paint.setColor(0xFFFF5E8A);
            canvas.drawCircle(0f, cyTop + 2f, 4.5f, paint);
            paint.setColor(0xFF56E8FF);
            canvas.drawCircle(-15f, cyTop + 3f, 3.5f, paint);
            canvas.drawCircle(15f, cyTop + 3f, 3.5f, paint);
        } else if (accessory == CharmMemoryStore.ACC_BERET) {
            // Cozy crimson artist beret!
            canvas.save();
            canvas.translate(-8f, -r * 0.92f);
            canvas.rotate(-12f);
            paint.setColor(0xFFD94A68);
            canvas.drawOval(new RectF(-36f, -15f, 36f, 15f), paint);
            paint.setColor(0xFF9E2B45);
            canvas.drawRoundRect(new RectF(-2f, -23f, 4f, -11f), 3f, 3f, paint);
            canvas.restore();
        }

        canvas.restore();
    }
}
