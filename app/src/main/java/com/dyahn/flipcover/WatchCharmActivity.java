package com.dyahn.flipcover;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * WatchCharm — Rock-solid Scrollable Chat History + Living Knitted Bear on Galaxy Watch 4.
 * Committed turns render strictly from ChatHistoryStore (zero duplicates, zero ordering bugs),
 * with ONE single live streaming pill at the bottom for the in-progress turn.
 */
public class WatchCharmActivity extends Activity {
    private static final int REQ_AUDIO = 2001;
    public static final String EXTRA_LAUNCH_MODE = "launch_mode";
    public static final String MODE_MAC_TASK = "mac_task";
    public static final String MODE_QUICK_CAPTURE = "quick_capture";
    public static final String MODE_LATEST_RESULT = "latest_result";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private GeminiLiveClient liveClient;
    private FreeHybridVoiceClient hybridClient;

    private AuraGlowView auraView;
    private ImageView bearImageView;
    private ScrollView chatScrollView;
    private LinearLayout committedContainer;
    private TextView livePillTv;
    private View settingsOverlay;
    private long sessionStartTs = 0L;
    private int screenSize = 450;

    private static final String[][] PERSONAS = new String[][]{
            {"다정한 친구", "너는 사용자의 손목 위 워치에 살고 있는 귀여운 AI 참 동반자야. 이모지, 특수문자, 괄호 지문은 절대 쓰지 말고 자연스러운 한국어 구어체로 1~2문장만 다정하게 대답해 줘."},
            {"시크한 냥이", "너는 도도하지만 은근히 주인을 챙기는 고양이 AI 참이야. 이모지나 괄호 지문 없이 자연스러운 한국어로 1~2문장만 시크하고 귀엽게 대답해 줘."},
            {"유쾌한 수다쟁이", "너는 에너지 넘치고 유쾌한 재치 있는 AI 참 친구야. 이모지나 특수문자 없이 자연스러운 한국어 구어체로 1~2문장만 밝고 재밌게 대답해 줘."},
            {"똑똑한 비서", "너는 핵심만 정확하고 빠르게 알려주는 초경량 AI 비서야. 이모지나 특수문자 없이 간결한 한국어 존댓말로 1~2문장만 명확하게 대답해 줘."}
    };

    private ValueAnimator breathAnim;
    private float liveEnergy = 0f;
    private boolean autoStartedThisLaunch = false;
    private long lastRotaryHapticMs = 0L;

    private final ChatHistoryStore.Listener historyListener = this::renderCommittedHistory;

    private final Runnable autoCloseTask = () -> {
        if (!isVoiceBusy() && !isFinishing()) {
            finish();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sessionStartTs = System.currentTimeMillis() - 1000L;
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
        }

        GeminiLiveClient.Callback cb = new GeminiLiveClient.Callback() {
            @Override
            public void onStateChanged(GeminiLiveClient.State st, String statusText) {
                boolean busy = (st != GeminiLiveClient.State.IDLE && st != GeminiLiveClient.State.ERROR);
                if (busy) {
                    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                } else {
                    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                }
                if (auraView != null) auraView.setState(st);
                updateLivePill(st, statusText);
            }

            @Override
            public void onAudioLevels(float userLevel, float aiLevel) {
                liveEnergy = Math.max(userLevel, aiLevel);
                if (auraView != null) auraView.setEnergy(liveEnergy);
            }
        };

        liveClient = new GeminiLiveClient(this, cb);
        hybridClient = new FreeHybridVoiceClient(this, cb);

        // Start Phase 1 proactive ntfy push watcher + sync Active Memory + Watch health context
        CharmPushWatcher.ensureStarted(this);
        CharmPushWatcher.pollBridgeEventsOnce(this);
        CharmMacBridge.refreshActiveMemoryAsync(this);
        CharmHealthContext.refreshAsync(this);

        buildChatWatchUi();
        handleLaunchModeIntent(getIntent());
        renderCommittedHistory();
    }

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleLaunchModeIntent(intent);
    }

    private void handleLaunchModeIntent(android.content.Intent intent) {
        if (intent == null) return;
        String mode = intent.getStringExtra(EXTRA_LAUNCH_MODE);
        if (MODE_MAC_TASK.equals(mode)) {
            ChatHistoryStore.addMessage(this, ChatHistoryStore.ROLE_ASSISTANT,
                    "맥북에 어떤 작업을 시킬까요? 바로 말씀해 주세요!", "", "Mac Bridge");
        } else if (MODE_QUICK_CAPTURE.equals(mode)) {
            ChatHistoryStore.addMessage(this, ChatHistoryStore.ROLE_ASSISTANT,
                    "아이디어나 회의 내용을 말씀해 주시면 맥북 노트로 구조화해 정리할게요!", "", "Capture");
        } else if (MODE_LATEST_RESULT.equals(mode)) {
            String latest = WidgetStore.getLastMacResult(this);
            ChatHistoryStore.addMessage(this, ChatHistoryStore.ROLE_ASSISTANT,
                    (latest != null && !latest.isEmpty()) ? latest : "맥북 최근 작업 결과를 확인 중이에요...",
                    "", "Mac Bridge");
            new Thread(() -> {
                String fresh = CharmMacBridge.checkStatus(this);
                if (fresh != null && !fresh.isEmpty()) {
                    ChatHistoryStore.addMessage(this, ChatHistoryStore.ROLE_ASSISTANT, fresh, "", "Mac Bridge");
                }
            }, "FlipCharm-TileStatus").start();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        ChatHistoryStore.addListener(historyListener);
        renderCommittedHistory();
        startBreathAnimation();
        if (!autoStartedThisLaunch
                && !isVoiceBusy()
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            autoStartedThisLaunch = true;
            handler.postDelayed(() -> {
                if (!isFinishing() && !isVoiceBusy()) {
                    vibrateShort();
                    toggleHandsFree();
                }
            }, 160L);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        ChatHistoryStore.removeListener(historyListener);
        autoStartedThisLaunch = false;
        stopBreathAnimation();
        handler.removeCallbacks(autoCloseTask);
        if (liveClient != null && liveClient.isActive()) liveClient.stop();
        if (hybridClient != null && hybridClient.isActive()) hybridClient.stop();
        try { VoiceSessionService.stop(this); } catch (Exception ignored) {}
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ChatHistoryStore.removeListener(historyListener);
        stopBreathAnimation();
        handler.removeCallbacksAndMessages(null);
        if (liveClient != null) liveClient.stop();
        if (hybridClient != null) hybridClient.release();
        try { VoiceSessionService.stop(this); } catch (Exception ignored) {}
    }

    private void buildChatWatchUi() {
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        screenSize = Math.min(screenW, screenH);
        int sideSafe = Math.round(screenSize * 0.11f);
        int topSafe = Math.round(screenSize * 0.09f);
        int bearHeight = Math.round(screenSize * 0.36f);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // 1. Soft breathing sage-mint aura at bottom behind the knitted bear
        auraView = new AuraGlowView(this);
        root.addView(auraView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 2. Upper Scrollable Chat Feed = Committed History + ONE single Live Streaming Pill
        chatScrollView = new ScrollView(this);
        chatScrollView.setVerticalScrollBarEnabled(false);
        chatScrollView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        chatScrollView.setFillViewport(true);

        LinearLayout scrollContent = new LinearLayout(this);
        scrollContent.setOrientation(LinearLayout.VERTICAL);
        scrollContent.setGravity(Gravity.BOTTOM);
        scrollContent.setPadding(sideSafe, topSafe, sideSafe, 8);

        committedContainer = new LinearLayout(this);
        committedContainer.setOrientation(LinearLayout.VERTICAL);
        scrollContent.addView(committedContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        livePillTv = new TextView(this);
        livePillTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, screenSize * 0.035f);
        livePillTv.setTypeface(Typeface.DEFAULT_BOLD);
        livePillTv.setLineSpacing(3f, 1f);
        livePillTv.setMaxWidth(Math.round(screenSize * 0.66f));
        livePillTv.setPadding(14, 8, 14, 8);
        livePillTv.setVisibility(View.GONE);
        LinearLayout.LayoutParams liveLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        liveLp.bottomMargin = 6;
        scrollContent.addView(livePillTv, liveLp);

        chatScrollView.addView(scrollContent, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams scrollLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, screenH - bearHeight + 10, Gravity.TOP);
        root.addView(chatScrollView, scrollLp);

        // 3. Lower Living Knitted Bear (tap bear = stop & return to WatchFace; double-tap = switch AI engine)
        int bearSize = Math.round(screenSize * 0.42f);
        bearImageView = new ImageView(this);
        bearImageView.setImageResource(R.drawable.knit_bear_face);
        bearImageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        FrameLayout.LayoutParams bearLp = new FrameLayout.LayoutParams(
                bearSize, bearSize, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bearLp.bottomMargin = -Math.round(screenSize * 0.04f);
        root.addView(bearImageView, bearLp);

        GestureDetector bearGd = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                vibrateShort();
                if (isVoiceBusy()) {
                    liveClient.stop();
                    hybridClient.stop();
                    try { VoiceSessionService.stop(WatchCharmActivity.this); } catch (Exception ignored) {}
                    finish();
                } else {
                    toggleHandsFree();
                }
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                cycleEngine();
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                vibrateShort();
                openWatchSettingsOverlay(root);
            }
        });
        gd_enableLongPress(bearGd);
        bearImageView.setOnTouchListener((v, ev) -> {
            bearGd.onTouchEvent(ev);
            return true;
        });

        setContentView(root);
    }

    private void gd_enableLongPress(GestureDetector gd) {
        gd.setIsLongpressEnabled(true);
    }

    private void openWatchSettingsOverlay(FrameLayout root) {
        if (settingsOverlay != null) {
            root.removeView(settingsOverlay);
            settingsOverlay = null;
            return;
        }
        liveClient.stop();
        hybridClient.stop();

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xF2080B0E);
        sv.setVerticalScrollBarEnabled(false);

        int padH = Math.round(screenSize * 0.13f);
        int padV = Math.round(screenSize * 0.12f);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(padH, padV, padH, padV);

        TextView title = new TextView(this);
        title.setText("말투 · AI · 맥북 설정");
        title.setTextColor(0xFFA8DCD0);
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, screenSize * 0.040f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, 0, 0, 8);
        box.addView(title);

        // Live MacBook Bridge Connection Status Pill (USB / LAN Wi-Fi / Tailscale)
        TextView macStatusPill = makeWatchSettingPill("🔄 맥북 연결 확인 중…", false);
        macStatusPill.setTextSize(TypedValue.COMPLEX_UNIT_PX, screenSize * 0.032f);
        box.addView(macStatusPill);
        new Thread(() -> {
            String status = CharmMacBridge.getConnectionStatusLabel(this);
            handler.post(() -> macStatusPill.setText(status));
        }, "FlipCharm-MacProbe").start();

        // Instant Proactive Briefing / Push Test Button
        TextView pushTestBtn = makeWatchSettingPill("🔔 브리핑 푸시 테스트", false);
        pushTestBtn.setTextColor(0xFFA8DCD0);
        pushTestBtn.setOnClickListener(v -> {
            vibrateShort();
            pushTestBtn.setText("전송 중…");
            new Thread(() -> {
                String res = CharmMacBridge.triggerDigestPush(this);
                handler.post(() -> pushTestBtn.setText("✓ " + res));
            }, "FlipCharm-PushTest").start();
        });
        box.addView(pushTestBtn);

        String curPrompt = WidgetStore.getSystemPrompt(this);
        for (String[] p : PERSONAS) {
            boolean selected = curPrompt.equals(p[1]);
            TextView btn = makeWatchSettingPill(p[0], selected);
            btn.setOnClickListener(v -> {
                WidgetStore.setSystemPrompt(this, p[1]);
                vibrateShort();
                closeWatchSettingsAndResume(root, "말투: " + p[0]);
            });
            box.addView(btn);
        }

        TextView engTitle = new TextView(this);
        engTitle.setText("AI 엔진");
        engTitle.setTextColor(0xFFB7C6CE);
        engTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, screenSize * 0.034f);
        engTitle.setTypeface(Typeface.DEFAULT_BOLD);
        engTitle.setPadding(0, 10, 0, 6);
        box.addView(engTitle);

        int curMode = WidgetStore.getVoiceMode(this);
        Object[][] engines = new Object[][]{
                {"Gemini Live (추천)", WidgetStore.VOICE_MODE_GEMINI_LIVE},
                {"Gemini Flash", WidgetStore.VOICE_MODE_GEMINI_HYBRID},
                {"Groq 초고속", WidgetStore.VOICE_MODE_GROQ_HYBRID}
        };
        for (Object[] e : engines) {
            String label = (String) e[0];
            int modeVal = (Integer) e[1];
            TextView btn = makeWatchSettingPill(label, curMode == modeVal);
            btn.setOnClickListener(v -> {
                WidgetStore.setVoiceMode(this, modeVal);
                vibrateShort();
                closeWatchSettingsAndResume(root, "엔진: " + label);
            });
            box.addView(btn);
        }

        TextView closeBtn = makeWatchSettingPill("닫기", false);
        closeBtn.setTextColor(0xFFB7C6CE);
        closeBtn.setOnClickListener(v -> closeWatchSettingsAndResume(root, null));
        box.addView(closeBtn);

        sv.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        settingsOverlay = sv;
        root.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private TextView makeWatchSettingPill(String label, boolean selected) {
        TextView tv = new TextView(this);
        tv.setText(selected ? ("✓ " + label) : label);
        tv.setTextColor(selected ? 0xFF063C32 : 0xFFF0F3F5);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, screenSize * 0.036f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(14, 10, 14, 10);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(24f);
        bg.setColor(selected ? 0xFFA8DCD0 : 0xFF19232B);
        tv.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = 8;
        tv.setLayoutParams(lp);
        return tv;
    }

    private void closeWatchSettingsAndResume(FrameLayout root, String notice) {
        if (settingsOverlay != null) {
            root.removeView(settingsOverlay);
            settingsOverlay = null;
        }
        if (notice != null && livePillTv != null) {
            livePillTv.setText(notice);
            styleBubble(livePillTv, false, true);
            livePillTv.setVisibility(View.VISIBLE);
        }
        handler.postDelayed(this::toggleHandsFree, 300L);
    }

    private void styleBubble(TextView tv, boolean isUser, boolean isTransient) {
        GradientDrawable bg = new GradientDrawable();
        if (isUser) {
            tv.setTextColor(0xFFE6FAF4);
            bg.setCornerRadii(new float[]{22f, 22f, 6f, 6f, 22f, 22f, 22f, 22f});
            bg.setColor(isTransient ? 0xFF19302C : 0xFF213C37);
        } else {
            tv.setTextColor(isTransient ? 0xFFCFD8E0 : 0xFF181E26);
            bg.setCornerRadii(new float[]{6f, 6f, 22f, 22f, 22f, 22f, 22f, 22f});
            bg.setColor(isTransient ? 0xFF19232B : 0xFFF5F2EC);
        }
        tv.setBackground(bg);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) tv.getLayoutParams();
        if (lp != null) {
            lp.gravity = isUser ? Gravity.END : Gravity.START;
            tv.setLayoutParams(lp);
        }
    }

    private void renderCommittedHistory() {
        if (committedContainer == null) return;
        List<ChatHistoryStore.ChatMessage> all = ChatHistoryStore.getMessages(this);
        List<ChatHistoryStore.ChatMessage> recent = new ArrayList<>();
        for (ChatHistoryStore.ChatMessage m : all) {
            if (m.timestamp >= sessionStartTs && m.text != null && !m.text.trim().isEmpty()) {
                recent.add(m);
            }
        }
        int start = Math.max(0, recent.size() - 10);
        committedContainer.removeAllViews();
        for (int i = start; i < recent.size(); i++) {
            ChatHistoryStore.ChatMessage m = recent.get(i);
            boolean isUser = ChatHistoryStore.ROLE_USER.equals(m.role);
            TextView tv = new TextView(this);
            tv.setText(m.text);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, screenSize * 0.035f);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setLineSpacing(3f, 1f);
            tv.setMaxWidth(Math.round(screenSize * 0.66f));
            tv.setPadding(14, 8, 14, 8);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = isUser ? Gravity.END : Gravity.START;
            lp.bottomMargin = 7;
            tv.setLayoutParams(lp);
            styleBubble(tv, isUser, false);
            committedContainer.addView(tv);
        }
        scrollToBottom();
    }

    private void updateLivePill(GeminiLiveClient.State st, String text) {
        if (livePillTv == null) return;
        handler.removeCallbacks(autoCloseTask);

        if (st == GeminiLiveClient.State.IDLE) {
            if (text != null && !text.isEmpty()) {
                livePillTv.setText(text);
                styleBubble(livePillTv, false, true);
                livePillTv.setVisibility(View.VISIBLE);
                scrollToBottom();
            } else {
                livePillTv.setVisibility(View.GONE);
            }
            handler.postDelayed(autoCloseTask, 2600L);
            return;
        }

        boolean isPlaceholder = (text == null || text.isEmpty()
                || text.startsWith("듣고 있어요")
                || text.startsWith("듣는 중")
                || text.startsWith("말씀해 주세요")
                || text.startsWith("누른 채")
                || text.startsWith("말하는 중"));

        if (st == GeminiLiveClient.State.CONNECTING) {
            livePillTv.setText("연결 중…");
            styleBubble(livePillTv, false, true);
            livePillTv.setVisibility(View.VISIBLE);
        } else if (st == GeminiLiveClient.State.LISTENING || st == GeminiLiveClient.State.DEMO_MIC) {
            if (!isPlaceholder) {
                livePillTv.setText(text);
                styleBubble(livePillTv, true, true);
                livePillTv.setVisibility(View.VISIBLE);
            } else if (committedContainer.getChildCount() == 0) {
                livePillTv.setText("무슨 얘기 할까요?");
                styleBubble(livePillTv, false, true);
                livePillTv.setVisibility(View.VISIBLE);
            } else {
                livePillTv.setText("듣고 있어요…");
                styleBubble(livePillTv, false, true);
                livePillTv.setVisibility(View.VISIBLE);
            }
        } else if (st == GeminiLiveClient.State.THINKING) {
            livePillTv.setText(text != null && !text.isEmpty() ? text : "생각하는 중…");
            styleBubble(livePillTv, false, true);
            livePillTv.setVisibility(View.VISIBLE);
        } else if (st == GeminiLiveClient.State.SPEAKING) {
            if (!isPlaceholder) {
                livePillTv.setText(text);
                styleBubble(livePillTv, false, false);
                livePillTv.setVisibility(View.VISIBLE);
            }
        } else if (text != null && !text.isEmpty()) {
            livePillTv.setText(text);
            styleBubble(livePillTv, false, true);
            livePillTv.setVisibility(View.VISIBLE);
        }
        scrollToBottom();
    }

    private void scrollToBottom() {
        if (chatScrollView != null) {
            chatScrollView.post(() -> chatScrollView.fullScroll(View.FOCUS_DOWN));
        }
    }

    private void startBreathAnimation() {
        stopBreathAnimation();
        breathAnim = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2.0));
        breathAnim.setDuration(2600L);
        breathAnim.setRepeatCount(ValueAnimator.INFINITE);
        breathAnim.setInterpolator(new LinearInterpolator());
        breathAnim.addUpdateListener(anim -> {
            float rad = (float) anim.getAnimatedValue();
            float breath = (float) Math.sin(rad);
            if (bearImageView != null) {
                float bounce = breath * 3.5f - liveEnergy * 9f;
                float scale = 1.0f + breath * 0.015f + liveEnergy * 0.04f;
                bearImageView.setTranslationY(bounce);
                bearImageView.setScaleX(scale);
                bearImageView.setScaleY(scale);
            }
            if (auraView != null) {
                auraView.setPulse(0.5f + 0.5f * breath);
            }
        });
        breathAnim.start();
    }

    private void stopBreathAnimation() {
        if (breathAnim != null) {
            breathAnim.cancel();
            breathAnim = null;
        }
    }

    private void toggleHandsFree() {
        if (isVoiceBusy()) {
            liveClient.stop();
            hybridClient.stop();
            try { VoiceSessionService.stop(this); } catch (Exception ignored) {}
            return;
        }
        handler.removeCallbacks(autoCloseTask);
        try { VoiceSessionService.start(this, false); } catch (Exception ignored) {}
        int mode = WidgetStore.getVoiceMode(this);
        if (mode == WidgetStore.VOICE_MODE_GEMINI_LIVE) {
            if (hybridClient.isActive()) hybridClient.stop();
            liveClient.start();
        } else {
            if (liveClient.isActive()) liveClient.stop();
            hybridClient.start();
        }
    }

    private boolean isVoiceBusy() {
        GeminiLiveClient.State st = getVoiceState();
        return st != GeminiLiveClient.State.IDLE && st != GeminiLiveClient.State.ERROR;
    }

    private GeminiLiveClient.State getVoiceState() {
        if (hybridClient != null && hybridClient.isActive()) return hybridClient.getState();
        if (liveClient != null && liveClient.isActive()) return liveClient.getState();
        return GeminiLiveClient.State.IDLE;
    }

    private void cycleEngine() {
        liveClient.stop();
        hybridClient.stop();
        int cur = WidgetStore.getVoiceMode(this);
        int next = (cur == WidgetStore.VOICE_MODE_GEMINI_LIVE)
                ? WidgetStore.VOICE_MODE_GEMINI_HYBRID
                : (cur == WidgetStore.VOICE_MODE_GEMINI_HYBRID
                ? WidgetStore.VOICE_MODE_GROQ_HYBRID : WidgetStore.VOICE_MODE_GEMINI_LIVE);
        WidgetStore.setVoiceMode(this, next);
        vibrateShort();
        String label = (next == WidgetStore.VOICE_MODE_GEMINI_LIVE) ? "Gemini Live"
                : (next == WidgetStore.VOICE_MODE_GROQ_HYBRID ? "Groq 초고속" : "Gemini Flash");
        livePillTv.setText("🧠 " + label + " 모드");
        styleBubble(livePillTv, false, true);
        livePillTv.setVisibility(View.VISIBLE);
        handler.postDelayed(this::toggleHandsFree, 450L);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent ev) {
        if (ev != null
                && ev.getAction() == MotionEvent.ACTION_SCROLL
                && ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            float raw = -ev.getAxisValue(MotionEvent.AXIS_SCROLL);
            if (Math.abs(raw) > 0.001f) {
                float factor = ViewConfiguration.get(this).getScaledVerticalScrollFactor();
                int dy = Math.round(raw * Math.max(factor, 72f));
                if (dy == 0) dy = raw > 0 ? 48 : -48;
                ScrollView target = (settingsOverlay instanceof ScrollView)
                        ? (ScrollView) settingsOverlay
                        : chatScrollView;
                if (target != null) {
                    target.smoothScrollBy(0, dy);
                }
                vibrateDetentTick();
                return true;
            }
        }
        return super.dispatchGenericMotionEvent(ev);
    }

    private void vibrateDetentTick() {
        long now = System.currentTimeMillis();
        if (now - lastRotaryHapticMs < 45L) return;
        lastRotaryHapticMs = now;
        try {
            Vibrator vib = getSystemService(Vibrator.class);
            if (vib != null && vib.hasVibrator()) {
                vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK));
            }
        } catch (Exception ignored) {}
    }

    private void vibrateShort() {
        try {
            Vibrator vib = getSystemService(Vibrator.class);
            if (vib != null && vib.hasVibrator()) {
                vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK));
            }
        } catch (Exception ignored) {}
    }

    /** Soft breathing radial OLED aura behind the knitted bear */
    private static final class AuraGlowView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private GeminiLiveClient.State state = GeminiLiveClient.State.CONNECTING;
        private float pulse = 0.5f;
        private float energy = 0f;

        AuraGlowView(Context ctx) { super(ctx); }

        void setState(GeminiLiveClient.State st) { this.state = st; invalidate(); }
        void setPulse(float p) { this.pulse = p; invalidate(); }
        void setEnergy(float e) { this.energy = energy * 0.6f + e * 0.4f; invalidate(); }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            int baseColor = 0xFFA8DCD0;
            if (state == GeminiLiveClient.State.THINKING || state == GeminiLiveClient.State.CONNECTING)
                baseColor = 0xFFF2D694;
            else if (state == GeminiLiveClient.State.SPEAKING)
                baseColor = 0xFFF5E6D3;
            else if (state == GeminiLiveClient.State.ERROR)
                baseColor = 0xFFF29B9B;

            int alpha = Math.min(105, Math.round(32 + pulse * 24 + energy * 64));
            int centerColor = (alpha << 24) | (baseColor & 0x00FFFFFF);
            float cx = w / 2f;
            float cy = h * 0.84f;
            float radius = w * (0.34f + pulse * 0.03f + energy * 0.07f);
            paint.setShader(new RadialGradient(cx, cy, radius,
                    new int[]{centerColor, 0x00000000}, null, Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, radius, paint);
        }
    }
}
