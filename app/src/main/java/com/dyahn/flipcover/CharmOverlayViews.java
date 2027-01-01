package com.dyahn.flipcover;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.SweepGradient;
import android.view.View;
import android.view.animation.LinearInterpolator;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

/**
 * Custom 60fps AMOLED hardware-grade Charm UI components for Galaxy Z Flip 3 (512x260).
 */
public final class CharmOverlayViews {
    private CharmOverlayViews() {}

    /**
     * Animated rotating aurora halo around the centered squircle Charm frame.
     */
    public static final class CharmHaloView extends View {
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Matrix gradMatrix = new Matrix();
        private SweepGradient gradient;
        private float angle = 0f;
        private float excitement = 0f;
        private ValueAnimator animator;

        public CharmHaloView(Context context) {
            super(context);
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(4.5f);
            glowPaint.setStyle(Paint.Style.STROKE);
            glowPaint.setStrokeWidth(11f);
            glowPaint.setAlpha(65);
        }

        public void start() {
            stop();
            animator = ValueAnimator.ofFloat(0f, 360f);
            animator.setDuration(6000L);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.setInterpolator(new LinearInterpolator());
            animator.addUpdateListener(a -> {
                angle = (float) a.getAnimatedValue();
                if (excitement > 0f) {
                    excitement = Math.max(0f, excitement - 0.018f);
                }
                invalidate();
            });
            animator.start();
        }

        public void pulseExcitement() {
            excitement = 1.0f;
            invalidate();
        }

        public void stop() {
            if (animator != null) {
                try { animator.cancel(); } catch (Exception ignored) {}
                animator = null;
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            int[] colors = new int[]{
                    0xFF4F8BFF,
                    0xFF9B6BFF,
                    0xFF36D7E8,
                    0xFFFF8EC4,
                    0xFF4F8BFF
            };
            gradient = new SweepGradient(w / 2f, h / 2f, colors, null);
            ringPaint.setShader(gradient);
            glowPaint.setShader(gradient);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (gradient == null) return;
            float w = getWidth();
            float h = getHeight();
            gradMatrix.setRotate(angle + excitement * 90f, w / 2f, h / 2f);
            gradient.setLocalMatrix(gradMatrix);

            float pad = 7f;
            rect.set(pad, pad, w - pad, h - pad);
            float radius = Math.min(w, h) * 0.24f;

            glowPaint.setAlpha((int) (55 + excitement * 120));
            ringPaint.setStrokeWidth(4f + excitement * 3f);
            canvas.drawRoundRect(rect, radius, radius, glowPaint);
            canvas.drawRoundRect(rect, radius, radius, ringPaint);
        }
    }

    /**
     * Floating sparkles & hearts overlay triggered when petting/tapping the Charm avatar.
     */
    public static final class CharmSparkleOverlay extends View {
        private static final class Particle {
            float x, y, vx, vy, life, maxLife, size;
            int color;
            boolean heart;
        }

        private final List<Particle> particles = new ArrayList<>();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Random rng = new Random();
        private ValueAnimator ticker;

        public CharmSparkleOverlay(Context context) {
            super(context);
            paint.setTextAlign(Paint.Align.CENTER);
        }

        public void burst(float cx, float cy) {
            int[] palette = new int[]{0xFFFF8EC4, 0xFF7CC4FF, 0xFFFFE07D, 0xFFB592FF, 0xFF6EF2D6};
            for (int i = 0; i < 9; i++) {
                Particle p = new Particle();
                p.x = cx + (rng.nextFloat() - 0.5f) * 56f;
                p.y = cy + (rng.nextFloat() - 0.5f) * 36f;
                p.vx = (rng.nextFloat() - 0.5f) * 2.8f;
                p.vy = -1.8f - rng.nextFloat() * 2.6f;
                p.life = 0f;
                p.maxLife = 34f + rng.nextFloat() * 20f;
                p.size = 13f + rng.nextFloat() * 10f;
                p.color = palette[rng.nextInt(palette.length)];
                p.heart = rng.nextBoolean();
                particles.add(p);
            }
            ensureRunning();
        }

        private void ensureRunning() {
            if (ticker != null && ticker.isRunning()) return;
            ticker = ValueAnimator.ofInt(0, 100);
            ticker.setDuration(1000L);
            ticker.setRepeatCount(ValueAnimator.INFINITE);
            ticker.addUpdateListener(a -> {
                Iterator<Particle> it = particles.iterator();
                while (it.hasNext()) {
                    Particle p = it.next();
                    p.x += p.vx;
                    p.y += p.vy;
                    p.vy *= 0.98f;
                    p.life += 1f;
                    if (p.life >= p.maxLife) it.remove();
                }
                invalidate();
                if (particles.isEmpty()) {
                    stop();
                }
            });
            ticker.start();
        }

        public void stop() {
            if (ticker != null) {
                try { ticker.cancel(); } catch (Exception ignored) {}
                ticker = null;
            }
            particles.clear();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            for (Particle p : particles) {
                float progress = p.life / p.maxLife;
                int alpha = (int) (255 * Math.max(0f, 1f - progress * progress));
                paint.setColor(p.color);
                paint.setAlpha(alpha);
                paint.setTextSize(p.size);
                canvas.drawText(p.heart ? "♥" : "✦", p.x, p.y, paint);
            }
        }
    }

    /**
     * Crisp hardware-grade vector Microphone & pulsing audio ring button (zero blurry emoji).
     */
    public static final class CharmMicButton extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pulsePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokeIconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arcRect = new RectF();
        private final RectF micRect = new RectF();
        private float phase = 0f;
        private boolean liveActive = false;
        private boolean pttMode = true;
        private boolean pttHolding = false;
        private float audioEnergy = 0f;
        private ValueAnimator animator;

        public void setPttMode(boolean ptt) {
            this.pttMode = ptt;
            updateColors();
            invalidate();
        }

        public void setPttHolding(boolean holding) {
            this.pttHolding = holding;
            updateColors();
            invalidate();
        }

        public void setLiveActive(boolean active) {
            this.liveActive = active;
            updateColors();
            invalidate();
        }

        private void updateColors() {
            if (pttHolding) {
                bgPaint.setColor(0xFF0E382A);
                ringPaint.setColor(0xFF42F5B3);
                pulsePaint.setColor(0xFF42F5B3);
            } else if (liveActive) {
                bgPaint.setColor(0xFF3A1222);
                ringPaint.setColor(0xFFFF5E84);
                pulsePaint.setColor(0xFFFF5E84);
            } else {
                bgPaint.setColor(0xFF121A30);
                ringPaint.setColor(0xFF6C8CFF);
                pulsePaint.setColor(0xFF6C8CFF);
            }
        }

        public void setAudioEnergy(float energy) {
            this.audioEnergy = Math.max(0f, Math.min(1f, energy));
        }

        public CharmMicButton(Context context) {
            super(context);
            bgPaint.setColor(0xFF121A30);
            bgPaint.setStyle(Paint.Style.FILL);

            ringPaint.setColor(0xFF6C8CFF);
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(2.6f);

            pulsePaint.setColor(0xFF6C8CFF);
            pulsePaint.setStyle(Paint.Style.STROKE);
            pulsePaint.setStrokeWidth(2f);

            iconPaint.setColor(Color.WHITE);
            iconPaint.setStyle(Paint.Style.FILL);

            strokeIconPaint.setColor(Color.WHITE);
            strokeIconPaint.setStyle(Paint.Style.STROKE);
            strokeIconPaint.setStrokeWidth(2.8f);
            strokeIconPaint.setStrokeCap(Paint.Cap.ROUND);

            labelPaint.setColor(0xFFD6E2FF);
            labelPaint.setTextSize(13f);
            labelPaint.setTextAlign(Paint.Align.CENTER);
            labelPaint.setFakeBoldText(true);
        }

        public void start() {
            stop();
            animator = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2.0));
            animator.setDuration(2600L);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.setInterpolator(new LinearInterpolator());
            animator.addUpdateListener(a -> {
                phase = (float) a.getAnimatedValue();
                invalidate();
            });
            animator.start();
        }

        public void stop() {
            if (animator != null) {
                try { animator.cancel(); } catch (Exception ignored) {}
                animator = null;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f - 8f;
            float baseR = Math.min(getWidth(), getHeight()) * 0.34f;

            // Subtle breathing pulse ring (amplified when holding PTT or live voice active!)
            boolean energized = pttHolding || liveActive;
            float pulseWave = (float) (0.5 + 0.5 * Math.sin(phase * (energized ? 2.4f : 1f)));
            float pulseR = baseR + 3f + pulseWave * (energized ? 11f : 6f) + audioEnergy * 9f;
            pulsePaint.setAlpha((int) ((energized ? 205 : 95) * (1f - pulseWave * 0.55f)));
            canvas.drawCircle(cx, cy, pulseR, pulsePaint);

            // Button circle (slight press scale feel when holding PTT)
            float drawR = pttHolding ? baseR * 1.07f : baseR;
            canvas.drawCircle(cx, cy, drawR, bgPaint);
            canvas.drawCircle(cx, cy, drawR, ringPaint);

            if (liveActive && !pttHolding) {
                // Crisp stop square while AI is responding
                float sq = 11f;
                canvas.drawRoundRect(new RectF(cx - sq, cy - sq, cx + sq, cy + sq), 4f, 4f, iconPaint);
            } else {
                // Vector microphone capsule
                float capW = 10f;
                float capH = 18f;
                micRect.set(cx - capW / 2f, cy - capH / 2f - 3f, cx + capW / 2f, cy + capH / 2f - 3f);
                canvas.drawRoundRect(micRect, capW / 2f, capW / 2f, iconPaint);

                // Mic cradle arc
                arcRect.set(cx - 10f, cy - 8f, cx + 10f, cy + 10f);
                canvas.drawArc(arcRect, 15f, 150f, false, strokeIconPaint);

                // Mic stem & base
                canvas.drawLine(cx, cy + 10f, cx, cy + 16f, strokeIconPaint);
                canvas.drawLine(cx - 6f, cy + 16f, cx + 6f, cy + 16f, strokeIconPaint);
            }

            // Animated tiny soundwave bars flanking icon
            float boost = energized ? (11f + audioEnergy * 18f) : 7f;
            float wave1 = 4f + (float) Math.abs(Math.sin(phase * 1.9)) * boost;
            float wave2 = 4f + (float) Math.abs(Math.cos(phase * 1.9)) * boost;
            strokeIconPaint.setAlpha(energized ? 235 : 160);
            canvas.drawLine(cx - 19f, cy - wave1 / 2f, cx - 19f, cy + wave1 / 2f, strokeIconPaint);
            canvas.drawLine(cx + 19f, cy - wave2 / 2f, cx + 19f, cy + wave2 / 2f, strokeIconPaint);
            strokeIconPaint.setAlpha(255);

            // Crisp label underneath
            String lbl = pttHolding ? "듣는 중..." : (liveActive ? "대화 종료" : (pttMode ? "꾹 눌러 말하기" : "말 걸기"));
            canvas.drawText(lbl, cx, getHeight() - 6f, labelPaint);
        }
    }
}
