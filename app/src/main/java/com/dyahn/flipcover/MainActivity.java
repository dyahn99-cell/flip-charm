package com.dyahn.flipcover;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * FlipCharm v4.0 — Sleek 3-Tab Flagship Pocket AI Charm UI
 * Tab 0: 캐릭터 (60fps Live Stage + 6-Character Visual Gallery + Personality Presets)
 * Tab 1: AI 두뇌 (Gemini 무료 / Groq 초고속 + Live Model Fetch / Gemini Live + Separate Keys)
 * Tab 2: 설정 (PTT / Volume Trigger / Permissions / Optional Extra Cover Widgets)
 */
public class MainActivity extends Activity {
    private static final int REQ_PICK_WIDGET = 1001;
    private static final int REQ_BIND_WIDGET = 1002;
    private static final int REQ_CONFIG_WIDGET = 1003;
    private static final int REQ_MIC_PERM = 1004;

    private static final int TAB_CHARACTER = 0;
    private static final int TAB_CHAT = 1;
    private static final int TAB_AI = 2;
    private static final int TAB_SETTINGS = 3;

    private static final int[] SKIN_ACCENTS = new int[]{
            0xFFFFCFA0, // 몽글이
            0xFF3CE8FF, // 네온 봇
            0xFFB388FF, // 우주 냥이
            0xFFFFB74D, // 시바 멍이
            0xFF6EF2D6, // 모찌 유령
            0xFFFF7EB6  // 픽셀 펫
    };

    private static final String[][] PERSONAS = new String[][]{
            {"다정한 친구", "너는 사용자의 갤럭시 Z 플립 커버 화면에 살고 있는 귀여운 AI 참 동반자야. 이모지, 특수문자, 괄호 지문은 절대 쓰지 말고 자연스러운 한국어 구어체로 1~2문장만 다정하게 대답해 줘."},
            {"시크한 냥이", "너는 도도하지만 은근히 주인을 챙기는 고양이 AI 참이야. 이모지나 괄호 지문 없이 자연스러운 한국어로 1~2문장만 시크하고 귀엽게 대답해 줘."},
            {"유쾌한 수다쟁이", "너는 에너지 넘치고 유쾌한 재치 있는 AI 참 친구야. 이모지나 특수문자 없이 자연스러운 한국어 구어체로 1~2문장만 밝고 재밌게 대답해 줘."},
            {"똑똑한 비서", "너는 핵심만 정확하고 빠르게 알려주는 초경량 AI 비서야. 이모지나 특수문자 없이 간결한 한국어 존댓말로 1~2문장만 명확하게 대답해 줘."}
    };

    private AppWidgetManager appWidgetManager;
    private AppWidgetHost appWidgetHost;
    private int pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID;
    private ComponentName pendingProvider;
    private String pendingLabel;
    private String pendingAppName;

    private int activeTab = TAB_CHARACTER;
    private final List<String> fetchedGroqModels = new ArrayList<>();

    // Header & tabs
    private TextView headerStatusBadge;
    private final TextView[] tabButtons = new TextView[4];
    private View tabCharView, tabChatView, tabAiView, tabSettingsView;
    private ScrollView mainScrollView;

    // Tab 1 (Live Transcribing Chat Log + Memory & Voice Notes)
    private TextView chatCountTv;
    private LinearLayout memoryNotesContainer;
    private LinearLayout chatFeedContainer;
    private final ChatHistoryStore.Listener chatListener = () -> {
        if (chatFeedContainer != null) {
            int d = Math.round(getResources().getDisplayMetrics().density);
            renderMemoryAndNotesCard(d);
            renderChatHistory(d);
        }
    };

    // Tab 0 (Character)
    private CharmAvatarView previewAvatar;
    private TextView previewNameTv;
    private TextView bondingLevelTv;
    private LinearLayout accessoryChipContainer;
    private LinearLayout characterGrid;
    private LinearLayout personaChipRow;

    // Tab 1 (AI Brain)
    private TextView modeGeminiBtn, modeGroqBtn, modeLiveBtn;
    private TextView modeDescTv;
    private TextView modelSectionLabel;
    private LinearLayout modelChipContainer;
    private TextView fetchGroqModelsBtn;
    private TextView geminiKeyStatusTv, groqKeyStatusTv;
    private EditText geminiKeyInput, groqKeyInput, liveModelInput;
    private LinearLayout liveOnlySection;
    private LinearLayout voiceChipRow;

    // Tab 2 (Settings & Widgets)
    private TextView serviceStatusTv, micStatusTv;
    private LinearLayout volDownAppContainer;
    private LinearLayout widgetListContainer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // On Wear OS smartwatches (Galaxy Watch 4+), open the circular WatchCharm face directly!
        if (getPackageManager().hasSystemFeature(PackageManager.FEATURE_WATCH)) {
            startActivity(new Intent(this, WatchCharmActivity.class));
            finish();
            return;
        }
        appWidgetManager = AppWidgetManager.getInstance(this);
        appWidgetHost = new AppWidgetHost(this, WidgetStore.HOST_ID);
        appWidgetHost.startListening();

        // Migrate legacy Muse Auto mode cleanly to Gemini Hybrid
        if (WidgetStore.getVoiceMode(this) == WidgetStore.VOICE_MODE_MUSE_AUTO) {
            WidgetStore.setVoiceMode(this, WidgetStore.VOICE_MODE_GEMINI_HYBRID);
        }

        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ChatHistoryStore.addListener(chatListener);
        if (previewAvatar != null) previewAvatar.start();
        refreshUi();
    }

    @Override
    protected void onPause() {
        super.onPause();
        ChatHistoryStore.removeListener(chatListener);
        if (previewAvatar != null) previewAvatar.stop();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (appWidgetHost != null) {
            try { appWidgetHost.stopListening(); } catch (Exception ignored) {}
        }
    }

    private void buildUi() {
        int dp = Math.round(getResources().getDisplayMetrics().density);

        LinearLayout outerRoot = new LinearLayout(this);
        outerRoot.setOrientation(LinearLayout.VERTICAL);
        outerRoot.setBackgroundColor(0xFF070911);

        // ===== SLEEK AURORA TOP HEADER =====
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable headerBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF131A36, 0xFF0A0D1A});
        header.setBackground(headerBg);
        header.setPadding(18 * dp, 44 * dp, 18 * dp, 14 * dp);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout brandCol = new LinearLayout(this);
        brandCol.setOrientation(LinearLayout.VERTICAL);

        TextView brand = new TextView(this);
        brand.setText("FlipCharm");
        brand.setTextColor(Color.WHITE);
        brand.setTextSize(24f);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        brandCol.addView(brand);

        headerStatusBadge = new TextView(this);
        headerStatusBadge.setTextSize(12f);
        headerStatusBadge.setPadding(0, 2 * dp, 0, 0);
        brandCol.addView(headerStatusBadge);

        titleRow.addView(brandCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView coverNowBtn = makePillButton("커버 갱신", 0xFF283566, 0xFFDCE7FF, dp, v -> {
            CoverOverlayService.forceShowOnCover();
            Toast.makeText(this, "커버 화면에 최신 참을 반영했어요!", Toast.LENGTH_SHORT).show();
        });
        coverNowBtn.setPadding(14 * dp, 9 * dp, 14 * dp, 9 * dp);
        titleRow.addView(coverNowBtn);
        header.addView(titleRow);

        // ===== 3-TAB SEGMENTED CONTROL =====
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable tabBarBg = new GradientDrawable();
        tabBarBg.setColor(0xFF0D1120);
        tabBarBg.setCornerRadius(14 * dp);
        tabBarBg.setStroke(dp, 0xFF212B4A);
        tabBar.setBackground(tabBarBg);
        tabBar.setPadding(4 * dp, 4 * dp, 4 * dp, 4 * dp);
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbLp.setMargins(0, 14 * dp, 0, 0);

        String[] tabLabels = new String[]{"캐릭터", "대화방", "AI 두뇌", "설정"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView tb = new TextView(this);
            tb.setText(tabLabels[i]);
            tb.setTextSize(12.5f);
            tb.setTypeface(Typeface.DEFAULT_BOLD);
            tb.setGravity(Gravity.CENTER);
            tb.setPadding(6 * dp, 10 * dp, 6 * dp, 10 * dp);
            tb.setOnClickListener(v -> {
                activeTab = idx;
                updateTabVisibility(dp);
                if (activeTab == TAB_CHAT) {
                    renderChatHistory(dp);
                }
            });
            tabButtons[i] = tb;
            tabBar.addView(tb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        header.addView(tabBar, tbLp);
        outerRoot.addView(header);

        // ===== SCROLLABLE TAB BODY =====
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        mainScrollView = scroll;
        FrameLayout tabBody = new FrameLayout(this);
        tabBody.setPadding(16 * dp, 14 * dp, 16 * dp, 36 * dp);
        scroll.addView(tabBody, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        tabCharView = buildCharacterTab(dp);
        tabChatView = buildChatTab(dp);
        tabAiView = buildAiTab(dp);
        tabSettingsView = buildSettingsTab(dp);

        tabBody.addView(tabCharView);
        tabBody.addView(tabChatView);
        tabBody.addView(tabAiView);
        tabBody.addView(tabSettingsView);

        outerRoot.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(outerRoot);
        updateTabVisibility(dp);
    }

    private View buildCharacterTab(int dp) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        // Frameless Pure-Black Live 60fps Preview Stage
        FrameLayout stageOuter = new FrameLayout(this);
        GradientDrawable stageBg = new GradientDrawable();
        stageBg.setColor(Color.BLACK);
        stageBg.setStroke(2 * dp, 0xFF283459);
        stageBg.setCornerRadius(22 * dp);
        stageOuter.setBackground(stageBg);
        stageOuter.setPadding(8 * dp, 8 * dp, 8 * dp, 8 * dp);

        int previewW = getResources().getDisplayMetrics().widthPixels - 48 * dp;
        int previewH = Math.round(previewW * (260f / 512f));
        previewAvatar = new CharmAvatarView(this);
        previewAvatar.setSkin(WidgetStore.getAvatarSkin(this));
        previewAvatar.setOnClickListener(v -> previewAvatar.triggerPetHappiness());
        stageOuter.addView(previewAvatar, new FrameLayout.LayoutParams(previewW, previewH, Gravity.CENTER));

        previewNameTv = new TextView(this);
        previewNameTv.setTextColor(0xCCFFFFFF);
        previewNameTv.setTextSize(12f);
        previewNameTv.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable tagBg = new GradientDrawable();
        tagBg.setColor(0x9912182C);
        tagBg.setCornerRadius(10 * dp);
        previewNameTv.setBackground(tagBg);
        previewNameTv.setPadding(10 * dp, 4 * dp, 10 * dp, 4 * dp);
        FrameLayout.LayoutParams tagLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        tagLp.setMargins(0, 0, 0, 6 * dp);
        stageOuter.addView(previewNameTv, tagLp);

        col.addView(stageOuter, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView tapTip = new TextView(this);
        tapTip.setText("캐릭터를 터치해서 쓰다듬어 보세요 · 커버 우측 상단 ✦ 버튼으로도 바로 교체됩니다");
        tapTip.setTextColor(0xFF7784A6);
        tapTip.setTextSize(11.5f);
        tapTip.setGravity(Gravity.CENTER);
        tapTip.setPadding(0, 8 * dp, 0, 14 * dp);
        col.addView(tapTip);

        // 6-Character Gallery Grid
        col.addView(makeSectionLabel("캐릭터 컬렉션 (6종 · 순정 OLED 무배경)", dp));
        characterGrid = new LinearLayout(this);
        characterGrid.setOrientation(LinearLayout.VERTICAL);
        col.addView(characterGrid);

        // Bonding Level & OLED Accessories
        col.addView(makeSectionLabel("친밀도 & 액세서리 (대화·쓰다듬기로 해금)", dp));
        LinearLayout bondCard = makeCard(dp);
        bondingLevelTv = new TextView(this);
        bondingLevelTv.setTextColor(0xFFFFD670);
        bondingLevelTv.setTextSize(13.5f);
        bondingLevelTv.setTypeface(Typeface.DEFAULT_BOLD);
        bondingLevelTv.setPadding(0, 0, 0, 8 * dp);
        bondCard.addView(bondingLevelTv);

        accessoryChipContainer = new LinearLayout(this);
        accessoryChipContainer.setOrientation(LinearLayout.VERTICAL);
        bondCard.addView(accessoryChipContainer);
        col.addView(bondCard);

        // Personality Presets
        col.addView(makeSectionLabel("말투 · 성격 프리셋", dp));
        personaChipRow = new LinearLayout(this);
        personaChipRow.setOrientation(LinearLayout.VERTICAL);
        col.addView(personaChipRow);

        return col;
    }

    private View buildChatTab(int dp) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        // Top summary & clear bar
        LinearLayout topBar = makeCard(dp);
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout infoCol = new LinearLayout(this);
        infoCol.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("참 실시간 받아쓰기 대화방");
        title.setTextColor(Color.WHITE);
        title.setTextSize(15f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        infoCol.addView(title);

        chatCountTv = new TextView(this);
        chatCountTv.setTextColor(0xFF8EA0C8);
        chatCountTv.setTextSize(12f);
        chatCountTv.setPadding(0, 2 * dp, 0, 0);
        infoCol.addView(chatCountTv);

        headRow.addView(infoCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView clearBtn = makeSmallChip("전체 삭제", 0xFF3A1D28, 0xFFFF8A9A, dp, v -> {
            new AlertDialog.Builder(this)
                    .setTitle("대화 기록 비우기")
                    .setMessage("저장된 모든 대화 기록과 비전 사진을 삭제하고 AI 기억도 초기화할까요?")
                    .setPositiveButton("삭제", (d, w) -> {
                        ChatHistoryStore.clearAll(this);
                        CoverOverlayService.clearConversationMemory();
                        renderChatHistory(dp);
                        Toast.makeText(this, "대화 기록을 깨끗이 비웠어요.", Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("취소", null)
                    .show();
        });
        headRow.addView(clearBtn);
        topBar.addView(headRow);

        TextView tip = new TextView(this);
        tip.setText("말풍선 탭 = 복사 · 길게 누르기 = 개별 삭제");
        tip.setTextColor(0xFF6E7DA3);
        tip.setTextSize(11f);
        tip.setPadding(0, 6 * dp, 0, 0);
        topBar.addView(tip);
        col.addView(topBar);

        memoryNotesContainer = new LinearLayout(this);
        memoryNotesContainer.setOrientation(LinearLayout.VERTICAL);
        col.addView(memoryNotesContainer);

        chatFeedContainer = new LinearLayout(this);
        chatFeedContainer.setOrientation(LinearLayout.VERTICAL);
        col.addView(chatFeedContainer);

        return col;
    }

    private void renderChatHistory(int dp) {
        if (chatFeedContainer == null || chatCountTv == null) return;
        chatFeedContainer.removeAllViews();
        List<ChatHistoryStore.ChatMessage> list = ChatHistoryStore.getMessages(this);
        chatCountTv.setText("총 " + list.size() + "개 메시지 · 음성·비전 자동 받아쓰기");

        if (list.isEmpty()) {
            LinearLayout empty = makeCard(dp);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(18 * dp, 28 * dp, 18 * dp, 28 * dp);
            TextView tv = new TextView(this);
            tv.setText("아직 나눈 대화가 없어요 ✦\n\n커버 화면에서 볼륨↑를 꾹 눌러 말을 걸거나\n전원 두 번 클릭으로 AI 비전 카메라를 비춰보세요.\n모든 대화가 여기에 자동으로 받아쓰기 됩니다.");
            tv.setTextColor(0xFF8C9ABB);
            tv.setTextSize(13f);
            tv.setGravity(Gravity.CENTER);
            tv.setLineSpacing(4 * dp, 1f);
            empty.addView(tv);
            chatFeedContainer.addView(empty);
            return;
        }

        String charName = CharmAvatarView.SKIN_NAMES[WidgetStore.getAvatarSkin(this)];
        SimpleDateFormat timeFmt = new SimpleDateFormat("M/d a h:mm", Locale.KOREAN);

        for (ChatHistoryStore.ChatMessage m : list) {
            boolean isUser = ChatHistoryStore.ROLE_USER.equals(m.role);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(isUser ? Gravity.END : Gravity.START);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, 0, 0, 10 * dp);

            TextView meta = new TextView(this);
            String who = isUser ? "나" : charName;
            String eng = m.engine.isEmpty() ? "" : (" · " + m.engine);
            String ts = m.timestamp > 0 ? (" · " + timeFmt.format(new Date(m.timestamp))) : "";
            meta.setText(who + eng + ts);
            meta.setTextColor(0xFF7B89AD);
            meta.setTextSize(11f);
            meta.setPadding(4 * dp, 0, 4 * dp, 3 * dp);
            row.addView(meta);

            LinearLayout bubble = new LinearLayout(this);
            bubble.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable bBg = new GradientDrawable();
            bBg.setColor(isUser ? 0xFF3555DB : 0xFF151C32);
            if (!isUser) bBg.setStroke(dp, 0xFF243054);
            bBg.setCornerRadius(16 * dp);
            bubble.setBackground(bBg);
            bubble.setPadding(13 * dp, 10 * dp, 13 * dp, 10 * dp);

            if (!m.imagePath.isEmpty()) {
                File imgFile = new File(m.imagePath);
                if (imgFile.exists()) {
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = 2;
                    Bitmap bmp = BitmapFactory.decodeFile(m.imagePath, opts);
                    if (bmp != null) {
                        ImageView iv = new ImageView(this);
                        iv.setImageBitmap(bmp);
                        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        iv.setClipToOutline(true);
                        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(210 * dp, 130 * dp);
                        ilp.setMargins(0, 0, 0, m.text.isEmpty() ? 0 : 8 * dp);
                        bubble.addView(iv, ilp);
                    }
                }
            }

            if (!m.text.isEmpty()) {
                TextView bodyTv = new TextView(this);
                bodyTv.setText(m.text);
                bodyTv.setTextColor(Color.WHITE);
                bodyTv.setTextSize(14f);
                bodyTv.setLineSpacing(3 * dp, 1f);
                bubble.addView(bodyTv);
            }

            final ChatHistoryStore.ChatMessage targetMsg = m;
            bubble.setOnClickListener(v -> {
                if (!targetMsg.text.isEmpty()) {
                    ClipboardManager cm = getSystemService(ClipboardManager.class);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("FlipCharm", targetMsg.text));
                        Toast.makeText(this, "대화 내용을 복사했어요.", Toast.LENGTH_SHORT).show();
                    }
                }
            });
            bubble.setOnLongClickListener(v -> {
                new AlertDialog.Builder(this)
                        .setTitle("이 메시지 삭제")
                        .setMessage("선택한 대화 기록을 삭제할까요?")
                        .setPositiveButton("삭제", (d, w) -> {
                            ChatHistoryStore.deleteMessage(this, targetMsg.id);
                            renderChatHistory(dp);
                        })
                        .setNegativeButton("취소", null)
                        .show();
                return true;
            });

            int maxBubbleW = Math.round(getResources().getDisplayMetrics().widthPixels * 0.78f);
            if (bubble.getChildCount() > 0 && bubble.getChildAt(bubble.getChildCount() - 1) instanceof TextView) {
                ((TextView) bubble.getChildAt(bubble.getChildCount() - 1)).setMaxWidth(maxBubbleW);
            }
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bubble.setMinimumWidth(56 * dp);
            row.addView(bubble, blp);
            chatFeedContainer.addView(row, rlp);
        }

        if (activeTab == TAB_CHAT && mainScrollView != null) {
            mainScrollView.post(() -> mainScrollView.fullScroll(View.FOCUS_DOWN));
        }
    }

    private View buildAiTab(int dp) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        col.addView(makeSectionLabel("음성 AI 엔진 선택 (모두 카드 없이 무료 티어 지원)", dp));
        LinearLayout engineCard = makeCard(dp);

        LinearLayout engineRow = new LinearLayout(this);
        engineRow.setOrientation(LinearLayout.HORIZONTAL);
        engineRow.setPadding(0, 0, 0, 8 * dp);

        modeGeminiBtn = makePillButton("Gemini 무료", 0xFF4F74FF, Color.WHITE, dp, v -> {
            WidgetStore.setVoiceMode(this, WidgetStore.VOICE_MODE_GEMINI_HYBRID);
            CoverOverlayService.refreshIfRunning();
            refreshUi();
        });
        modeGroqBtn = makePillButton("Groq 초고속", 0xFF1F263B, Color.WHITE, dp, v -> {
            WidgetStore.setVoiceMode(this, WidgetStore.VOICE_MODE_GROQ_HYBRID);
            CoverOverlayService.refreshIfRunning();
            refreshUi();
        });
        modeLiveBtn = makePillButton("Gemini Live", 0xFF1F263B, Color.WHITE, dp, v -> {
            WidgetStore.setVoiceMode(this, WidgetStore.VOICE_MODE_GEMINI_LIVE);
            CoverOverlayService.refreshIfRunning();
            refreshUi();
        });
        engineRow.addView(modeGeminiBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        engineRow.addView(spaceX(6 * dp));
        engineRow.addView(modeGroqBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        engineRow.addView(spaceX(6 * dp));
        engineRow.addView(modeLiveBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        engineCard.addView(engineRow);

        modeDescTv = new TextView(this);
        modeDescTv.setTextColor(0xFFAEC2EE);
        modeDescTv.setTextSize(12f);
        modeDescTv.setPadding(2 * dp, 2 * dp, 2 * dp, 8 * dp);
        engineCard.addView(modeDescTv);

        // Dynamic Model Selector
        LinearLayout modelHeadRow = new LinearLayout(this);
        modelHeadRow.setOrientation(LinearLayout.HORIZONTAL);
        modelHeadRow.setGravity(Gravity.CENTER_VERTICAL);
        modelSectionLabel = new TextView(this);
        modelSectionLabel.setTextColor(0xFF9AA6C4);
        modelSectionLabel.setTextSize(12f);
        modelHeadRow.addView(modelSectionLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        fetchGroqModelsBtn = makeSmallChip("실제 모델 불러오기", 0xFF1F2B4D, 0xFF9EC0FF, dp, v -> loadLiveGroqModels());
        modelHeadRow.addView(fetchGroqModelsBtn);
        engineCard.addView(modelHeadRow);

        modelChipContainer = new LinearLayout(this);
        modelChipContainer.setOrientation(LinearLayout.VERTICAL);
        modelChipContainer.setPadding(0, 6 * dp, 0, 2 * dp);
        engineCard.addView(modelChipContainer);

        // Live-only section (Voice character + Live model)
        liveOnlySection = new LinearLayout(this);
        liveOnlySection.setOrientation(LinearLayout.VERTICAL);
        TextView lmLabel = new TextView(this);
        lmLabel.setText("Gemini Live 모델명");
        lmLabel.setTextColor(0xFF9AA6C4);
        lmLabel.setTextSize(12f);
        lmLabel.setPadding(0, 8 * dp, 0, 0);
        liveOnlySection.addView(lmLabel);

        liveModelInput = makeInput(WidgetStore.DEFAULT_GEMINI_MODEL, WidgetStore.getGeminiModel(this), false, dp);
        liveOnlySection.addView(liveModelInput);

        TextView vLabel = new TextView(this);
        vLabel.setText("Gemini Live 목소리");
        vLabel.setTextColor(0xFF9AA6C4);
        vLabel.setTextSize(12f);
        vLabel.setPadding(0, 10 * dp, 0, 6 * dp);
        liveOnlySection.addView(vLabel);

        voiceChipRow = new LinearLayout(this);
        voiceChipRow.setOrientation(LinearLayout.HORIZONTAL);
        liveOnlySection.addView(voiceChipRow);
        engineCard.addView(liveOnlySection);

        col.addView(engineCard);

        // API Keys Card
        col.addView(makeSectionLabel("API 키 관리 (카드 미등록 시 0원 무료)", dp));
        LinearLayout keyCard = makeCard(dp);

        LinearLayout gRow = new LinearLayout(this);
        gRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView gLbl = new TextView(this);
        gLbl.setText("Gemini API 키 (AIza...)");
        gLbl.setTextColor(0xFFDCE6FF);
        gLbl.setTextSize(13f);
        gLbl.setTypeface(Typeface.DEFAULT_BOLD);
        gRow.addView(gLbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        geminiKeyStatusTv = new TextView(this);
        geminiKeyStatusTv.setTextSize(12f);
        gRow.addView(geminiKeyStatusTv);
        keyCard.addView(gRow);

        geminiKeyInput = makeInput("AIza... 붙여넣기", WidgetStore.getGeminiApiKey(this), true, dp);
        keyCard.addView(geminiKeyInput);

        LinearLayout qRow = new LinearLayout(this);
        qRow.setOrientation(LinearLayout.HORIZONTAL);
        qRow.setPadding(0, 12 * dp, 0, 0);
        TextView qLbl = new TextView(this);
        qLbl.setText("Groq API 키 (gsk_...)");
        qLbl.setTextColor(0xFFDCE6FF);
        qLbl.setTextSize(13f);
        qLbl.setTypeface(Typeface.DEFAULT_BOLD);
        qRow.addView(qLbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        groqKeyStatusTv = new TextView(this);
        groqKeyStatusTv.setTextSize(12f);
        qRow.addView(groqKeyStatusTv);
        keyCard.addView(qRow);

        groqKeyInput = makeInput("gsk_... 붙여넣기", WidgetStore.getGroqApiKey(this), true, dp);
        keyCard.addView(groqKeyInput);

        LinearLayout keyBtns = new LinearLayout(this);
        keyBtns.setOrientation(LinearLayout.HORIZONTAL);
        keyBtns.setPadding(0, 14 * dp, 0, 0);

        TextView saveBtn = makePillButton("저장하기", 0xFF4F74FF, Color.WHITE, dp, v -> {
            WidgetStore.setGeminiApiKey(this, geminiKeyInput.getText().toString());
            WidgetStore.setGroqApiKey(this, groqKeyInput.getText().toString());
            WidgetStore.setGeminiModel(this, liveModelInput.getText().toString());
            CoverOverlayService.refreshIfRunning();
            Toast.makeText(this, "API 키 저장 완료!", Toast.LENGTH_SHORT).show();
            refreshUi();
            if (!WidgetStore.getGroqApiKey(this).isEmpty()
                    && WidgetStore.getVoiceMode(this) == WidgetStore.VOICE_MODE_GROQ_HYBRID) {
                loadLiveGroqModels();
            }
        });
        keyBtns.addView(saveBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        keyBtns.addView(spaceX(6 * dp));
        keyBtns.addView(makePillButton("Gemini 키", 0xFF1F273E, 0xFFB8CEFF, dp, v ->
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")))),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        keyBtns.addView(spaceX(6 * dp));
        keyBtns.addView(makePillButton("Groq 키", 0xFF1F273E, 0xFFB8CEFF, dp, v ->
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://console.groq.com/keys")))),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        keyCard.addView(keyBtns);

        col.addView(keyCard);
        return col;
    }

    private View buildSettingsTab(int dp) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        col.addView(makeSectionLabel("권한 및 연결 상태", dp));
        LinearLayout permCard = makeCard(dp);
        serviceStatusTv = new TextView(this);
        serviceStatusTv.setTextSize(13f);
        serviceStatusTv.setTypeface(Typeface.DEFAULT_BOLD);
        permCard.addView(serviceStatusTv);

        micStatusTv = new TextView(this);
        micStatusTv.setTextSize(12f);
        micStatusTv.setTextColor(0xFF939EBC);
        micStatusTv.setPadding(0, 4 * dp, 0, 10 * dp);
        permCard.addView(micStatusTv);

        LinearLayout pRow = new LinearLayout(this);
        pRow.setOrientation(LinearLayout.HORIZONTAL);
        pRow.addView(makePillButton("접근성 설정", 0xFF283566, Color.WHITE, dp, v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        pRow.addView(spaceX(6 * dp));
        pRow.addView(makePillButton("마이크·카메라 권한", 0xFF1F273E, 0xFFDCE7FF, dp, v ->
                requestPermissions(new String[]{
                        Manifest.permission.RECORD_AUDIO,
                        Manifest.permission.CAMERA,
                        Manifest.permission.READ_CALENDAR
                }, REQ_MIC_PERM)),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        permCard.addView(pRow);

        LinearLayout pRow2 = new LinearLayout(this);
        pRow2.setOrientation(LinearLayout.HORIZONTAL);
        pRow2.setPadding(0, 8 * dp, 0, 0);
        pRow2.addView(makePillButton("알림 접근 (카톡 답장·음악)", 0xFF1F2B4D, 0xFF9ED4FF, dp, v ->
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        pRow2.addView(spaceX(6 * dp));
        pRow2.addView(makePillButton("캘린더 일정 권한", 0xFF1F273E, 0xFFDCE7FF, dp, v ->
                requestPermissions(new String[]{Manifest.permission.READ_CALENDAR}, REQ_MIC_PERM)),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        permCard.addView(pRow2);
        col.addView(permCard);

        col.addView(makeSectionLabel("대화 · 커버 동작", dp));
        LinearLayout optCard = makeCard(dp);
        optCard.addView(makeToggleRow("실시간 인터넷 검색 (날씨·뉴스·시세 Google 연동)",
                WidgetStore.isWebSearchEnabled(this), dp,
                v -> WidgetStore.setWebSearchEnabled(this, v)));
        optCard.addView(makeToggleRow("\"헤이 구글 / 빅스비\" 호출 시 몽글이로 가로채기 (접힘 전용)",
                WidgetStore.isVoiceWakeIntercept(this), dp,
                v -> WidgetStore.setVoiceWakeIntercept(this, v)));
        optCard.addView(makeToggleRow("푸시 투 토크 (버튼·볼륨↑ 누르고 말하기)",
                WidgetStore.isPushToTalk(this), dp,
                v -> {
                    WidgetStore.setPushToTalk(this, v);
                    CoverOverlayService.refreshIfRunning();
                }));
        optCard.addView(makeToggleRow("커버 화면 켤 때 0ms 자동 표시",
                WidgetStore.isAutoShow(this), dp,
                v -> WidgetStore.setAutoShow(this, v)));
        optCard.addView(makeToggleRow("전원 두 번 클릭 = AI 비전 카메라 (끄면 순정 카메라)",
                WidgetStore.isPowerDoubleVision(this), dp,
                v -> WidgetStore.setPowerDoubleVision(this, v)));
        optCard.addView(makeToggleRow("접힘 상태 물리 볼륨↑ 버튼으로 말 걸기",
                WidgetStore.isVolumeTrigger(this), dp,
                v -> WidgetStore.setVolumeTrigger(this, v)));
        optCard.addView(makeToggleRow("빠른 앱 페이지 표시 (Muse·ChatGPT·Perplexity)",
                WidgetStore.isQuickAppsPage(this), dp,
                v -> {
                    WidgetStore.setQuickAppsPage(this, v);
                    CoverOverlayService.refreshIfRunning();
                }));
        col.addView(optCard);

        // Volume Down Long-Press -> 100% Lockscreen-Safe Cover Action
        col.addView(makeSectionLabel("볼륨↓ 길게 누르기 (잠금 상태 100% 작동)", dp));
        LinearLayout vdCard = makeCard(dp);
        TextView vdDesc = new TextView(this);
        vdDesc.setText("볼륨↓ 짧게 = 음량 내리기 · 볼륨↓ 꾹 누르기 = 잠금 해제 없이 0초 만에 실행!");
        vdDesc.setTextColor(0xFF9EB0D9);
        vdDesc.setTextSize(12f);
        vdDesc.setPadding(0, 0, 0, 8 * dp);
        vdCard.addView(vdDesc);

        volDownAppContainer = new LinearLayout(this);
        volDownAppContainer.setOrientation(LinearLayout.VERTICAL);
        vdCard.addView(volDownAppContainer);
        col.addView(vdCard);

        // Optional Extra Widgets tucked neatly at the bottom
        col.addView(makeSectionLabel("추가 커버 위젯 (2페이지 이후 · 선택 사항)", dp));
        TextView addWidgetBtn = makePillButton("+ 커버 위젯 추가 (무제한)", 0xFF1E263D, 0xFFDCE6FF, dp, v ->
                startActivityForResult(new Intent(this, WidgetPickerActivity.class), REQ_PICK_WIDGET));
        LinearLayout.LayoutParams awLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        awLp.setMargins(0, 0, 0, 10 * dp);
        col.addView(addWidgetBtn, awLp);

        widgetListContainer = new LinearLayout(this);
        widgetListContainer.setOrientation(LinearLayout.VERTICAL);
        col.addView(widgetListContainer);

        return col;
    }

    private void updateTabVisibility(int dp) {
        tabCharView.setVisibility(activeTab == TAB_CHARACTER ? View.VISIBLE : View.GONE);
        tabChatView.setVisibility(activeTab == TAB_CHAT ? View.VISIBLE : View.GONE);
        tabAiView.setVisibility(activeTab == TAB_AI ? View.VISIBLE : View.GONE);
        tabSettingsView.setVisibility(activeTab == TAB_SETTINGS ? View.VISIBLE : View.GONE);

        for (int i = 0; i < 4; i++) {
            boolean sel = (i == activeTab);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(sel ? 0xFF4F74FF : Color.TRANSPARENT);
            bg.setCornerRadius(10 * dp);
            tabButtons[i].setBackground(bg);
            tabButtons[i].setTextColor(sel ? Color.WHITE : 0xFF8C97B8);
        }
    }

    private void loadLiveGroqModels() {
        String key = groqKeyInput != null ? groqKeyInput.getText().toString().trim() : WidgetStore.getGroqApiKey(this);
        if (key.isEmpty()) {
            Toast.makeText(this, "먼저 Groq API 키(gsk_...)를 입력해 주세요.", Toast.LENGTH_SHORT).show();
            return;
        }
        WidgetStore.setGroqApiKey(this, key);
        Toast.makeText(this, "Groq 사용 가능 모델 조회 중...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                List<String> models = FreeHybridVoiceClient.fetchAvailableGroqModels(key);
                runOnUiThread(() -> {
                    fetchedGroqModels.clear();
                    fetchedGroqModels.addAll(models);
                    if (!models.isEmpty() && !models.contains(WidgetStore.getGroqModel(this))) {
                        WidgetStore.setGroqModel(this, models.get(0));
                    }
                    refreshUi();
                    Toast.makeText(this, "Groq 모델 " + models.size() + "개를 불러왔습니다!", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this,
                        "Groq 조회 실패: " + (e.getMessage() != null ? e.getMessage() : "네트워크 오류"),
                        Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private void refreshUi() {
        int dp = Math.round(getResources().getDisplayMetrics().density);
        CoverOverlayService svc = CoverOverlayService.getInstance();
        int skin = WidgetStore.getAvatarSkin(this);
        int mode = WidgetStore.getVoiceMode(this);
        String gKey = WidgetStore.getGeminiApiKey(this).trim();
        String qKey = WidgetStore.getGroqApiKey(this).trim();
        boolean hasMic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        boolean hasCam = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        boolean hasCal = checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED;
        boolean hasNoti = CharmNotificationService.isConnected();

        // Header live badge
        if (svc != null) {
            String engineText = (mode == WidgetStore.VOICE_MODE_GROQ_HYBRID) ? "Groq"
                    : (mode == WidgetStore.VOICE_MODE_GEMINI_LIVE ? "Gemini Live" : "Gemini 무료");
            headerStatusBadge.setText("● " + CharmAvatarView.SKIN_NAMES[skin] + " · " + engineText);
            headerStatusBadge.setTextColor(0xFF4ADE80);
        } else {
            headerStatusBadge.setText("○ 접근성 서비스 꺼짐 (설정 탭에서 켜기)");
            headerStatusBadge.setTextColor(0xFFFBBF24);
        }

        // Tab 0 preview & character cards
        if (previewAvatar != null) {
            previewAvatar.setSkin(skin);
            previewAvatar.setAccessory(CharmMemoryStore.getAccessory(this));
        }
        if (previewNameTv != null) {
            previewNameTv.setText(CharmAvatarView.SKIN_NAMES[skin] + " · " + CharmAvatarView.SKIN_SUBTITLES[skin]);
        }
        renderCharacterGrid(skin, dp);
        renderAccessoriesAndBonding(dp);
        renderPersonaChips(dp);

        // Tab 1 AI Brain
        stylePill(modeGeminiBtn, mode == WidgetStore.VOICE_MODE_GEMINI_HYBRID ? 0xFF4F74FF : 0xFF1F263B, dp);
        stylePill(modeGroqBtn, mode == WidgetStore.VOICE_MODE_GROQ_HYBRID ? 0xFF4F74FF : 0xFF1F263B, dp);
        stylePill(modeLiveBtn, mode == WidgetStore.VOICE_MODE_GEMINI_LIVE ? 0xFF4F74FF : 0xFF1F263B, dp);

        if (mode == WidgetStore.VOICE_MODE_GROQ_HYBRID) {
            modeDescTv.setText("• Groq 초고속 무료 모델(0.2초 응답) + 한국어 TTS 립싱크 · 404 시 활성 모델 자동 탐색");
        } else if (mode == WidgetStore.VOICE_MODE_GEMINI_LIVE) {
            modeDescTv.setText("• Gemini Live 초저지연 실시간 양방향 음성 스트리밍 (카드 미등록 무료 티어 0원)");
        } else {
            modeDescTv.setText("• Gemini Flash 무료 텍스트 API + 한국어 TTS 립싱크 (이모지 낭독 자동 제거)");
        }

        geminiKeyStatusTv.setText(gKey.isEmpty() ? "미입력" : "✓ 등록됨");
        geminiKeyStatusTv.setTextColor(gKey.isEmpty() ? 0xFF7784A6 : 0xFF4ADE80);
        groqKeyStatusTv.setText(qKey.isEmpty() ? "미입력" : "✓ 등록됨");
        groqKeyStatusTv.setTextColor(qKey.isEmpty() ? 0xFF7784A6 : 0xFF4ADE80);

        liveOnlySection.setVisibility(mode == WidgetStore.VOICE_MODE_GEMINI_LIVE ? View.VISIBLE : View.GONE);
        renderModelChips(mode, dp);
        renderVoiceChips(dp);

        // Tab 2 Settings
        serviceStatusTv.setText(svc != null
                ? ("● FlipCharm 서비스 실행 중 (" + svc.getCoverDisplaySummary() + ")")
                : "○ 접근성 서비스 꺼짐");
        serviceStatusTv.setTextColor(svc != null ? 0xFF4ADE80 : 0xFFFBBF24);
        micStatusTv.setText("마이크:" + (hasMic ? "✓" : "✕")
                + " · 캘린더:" + (hasCal ? "✓" : "✕")
                + " · 카톡/음악 알림접근:" + (hasNoti ? "✓" : "꺼짐"));
        renderMemoryAndNotesCard(dp);
        renderChatHistory(dp);
        renderVolDownAppChips(dp);
        renderWidgetList();
    }

    private void renderAccessoriesAndBonding(int dp) {
        if (bondingLevelTv == null || accessoryChipContainer == null) return;
        int lv = CharmMemoryStore.getLevel(this);
        int xp = CharmMemoryStore.getXp(this);
        int curAcc = CharmMemoryStore.getAccessory(this);
        bondingLevelTv.setText("♥ 친밀도 Lv." + lv + "  (경험치 " + xp + " XP)");

        accessoryChipContainer.removeAllViews();
        for (int r = 0; r < CharmMemoryStore.ACC_COUNT; r += 3) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 3; c++) {
                int idx = r + c;
                if (idx >= CharmMemoryStore.ACC_COUNT) break;
                int reqLv = CharmMemoryStore.ACC_UNLOCK_LEVEL[idx];
                boolean unlocked = lv >= reqLv;
                boolean sel = (idx == curAcc);
                String lbl = unlocked
                        ? CharmMemoryStore.ACC_NAMES[idx]
                        : ("🔒 Lv." + reqLv + " " + CharmMemoryStore.ACC_NAMES[idx]);
                final int targetAcc = idx;
                TextView chip = makeSmallChip(lbl,
                        sel ? 0xFF4F74FF : (unlocked ? 0xFF1A2238 : 0xFF101422),
                        unlocked ? Color.WHITE : 0xFF64708E, dp, v -> {
                    if (!unlocked) {
                        Toast.makeText(this, "대화하거나 쓰다듬어서 Lv." + reqLv + " 달성 시 해금됩니다!", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    CharmMemoryStore.setAccessory(this, targetAcc);
                    if (previewAvatar != null) {
                        previewAvatar.setAccessory(targetAcc);
                        previewAvatar.triggerPetHappiness();
                    }
                    CoverOverlayService.refreshIfRunning();
                    renderAccessoriesAndBonding(dp);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lp.setMargins(c == 0 ? 0 : 4 * dp, 0, c == 2 ? 0 : 4 * dp, 6 * dp);
                row.addView(chip, lp);
            }
            accessoryChipContainer.addView(row);
        }
    }

    private void renderMemoryAndNotesCard(int dp) {
        if (memoryNotesContainer == null) return;
        memoryNotesContainer.removeAllViews();
        List<String> mems = CharmMemoryStore.getMemories(this);
        List<CharmMemoryStore.NoteItem> notes = CharmMemoryStore.getNotes(this);
        if (mems.isEmpty() && notes.isEmpty()) return;

        LinearLayout card = makeCard(dp);
        if (!mems.isEmpty()) {
            TextView mh = new TextView(this);
            mh.setText("🧠 장기 기억 (" + mems.size() + ") · 탭해서 삭제");
            mh.setTextColor(0xFFA7C4FF);
            mh.setTextSize(12.5f);
            mh.setTypeface(Typeface.DEFAULT_BOLD);
            mh.setPadding(0, 0, 0, 6 * dp);
            card.addView(mh);
            for (int i = 0; i < mems.size(); i++) {
                final int idx = i;
                TextView row = makeSmallChip("• " + mems.get(i) + "  ✕", 0xFF19223B, 0xFFE2EAFF, dp, v -> {
                    CharmMemoryStore.removeMemoryAt(this, idx);
                    renderMemoryAndNotesCard(dp);
                });
                row.setGravity(Gravity.START);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMargins(0, 0, 0, 4 * dp);
                card.addView(row, lp);
            }
        }
        if (!notes.isEmpty()) {
            TextView nh = new TextView(this);
            nh.setText("📝 음성 메모 (" + notes.size() + ") · 탭해서 완료 삭제");
            nh.setTextColor(0xFF7CE8FF);
            nh.setTextSize(12.5f);
            nh.setTypeface(Typeface.DEFAULT_BOLD);
            nh.setPadding(0, mems.isEmpty() ? 0 : 8 * dp, 0, 6 * dp);
            card.addView(nh);
            for (CharmMemoryStore.NoteItem n : notes) {
                final long nid = n.id;
                TextView row = makeSmallChip("☐ " + n.text + "  ✕", 0xFF15253A, 0xFFE2F6FF, dp, v -> {
                    CharmMemoryStore.deleteNote(this, nid);
                    renderMemoryAndNotesCard(dp);
                });
                row.setGravity(Gravity.START);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMargins(0, 0, 0, 4 * dp);
                card.addView(row, lp);
            }
        }
        memoryNotesContainer.addView(card);
    }

    private void renderVolDownAppChips(int dp) {
        if (volDownAppContainer == null) return;
        volDownAppContainer.removeAllViews();
        String cur = WidgetStore.getVolDownAction(this);
        String[][] options = new String[][]{
                {WidgetStore.VOLDOWN_LIVE_CALL, "Gemini Live 연속 실시간 통화 (추천 · 손 떼고 계속 대화)"},
                {WidgetStore.VOLDOWN_CYCLE_SKIN, "캐릭터 순환 교체 (6종 바로 바꾸기)"},
                {WidgetStore.VOLDOWN_OFF, "사용 안 함 (볼륨↓ 음량 내리기 전용)"}
        };
        for (String[] opt : options) {
            final String act = opt[0];
            final String label = opt[1];
            boolean sel = act.equals(cur);
            TextView chip = makeSmallChip(label, sel ? 0xFF4F74FF : 0xFF1A2033, Color.WHITE, dp, v -> {
                WidgetStore.setVolDownAction(this, act);
                Toast.makeText(this, "볼륨↓ 길게 누르기 설정 완료!", Toast.LENGTH_SHORT).show();
                renderVolDownAppChips(dp);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 0, 6 * dp);
            volDownAppContainer.addView(chip, lp);
        }
    }

    private void renderCharacterGrid(int activeSkin, int dp) {
        characterGrid.removeAllViews();
        for (int rowIdx = 0; rowIdx < CharmAvatarView.SKIN_COUNT; rowIdx += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int colIdx = 0; colIdx < 2; colIdx++) {
                int s = rowIdx + colIdx;
                if (s >= CharmAvatarView.SKIN_COUNT) break;
                boolean sel = (s == activeSkin);
                int accent = SKIN_ACCENTS[s];

                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(sel ? 0xFF182242 : 0xFF111524);
                bg.setStroke(sel ? (2 * dp) : dp, sel ? accent : 0xFF222A42);
                bg.setCornerRadius(16 * dp);
                card.setBackground(bg);
                card.setPadding(12 * dp, 12 * dp, 12 * dp, 12 * dp);

                LinearLayout top = new LinearLayout(this);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);

                View dot = new View(this);
                GradientDrawable dotBg = new GradientDrawable();
                dotBg.setShape(GradientDrawable.OVAL);
                dotBg.setColor(accent);
                dot.setBackground(dotBg);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(10 * dp, 10 * dp);
                dlp.setMargins(0, 0, 8 * dp, 0);
                top.addView(dot, dlp);

                TextView name = new TextView(this);
                name.setText(CharmAvatarView.SKIN_NAMES[s]);
                name.setTextColor(Color.WHITE);
                name.setTextSize(15f);
                name.setTypeface(Typeface.DEFAULT_BOLD);
                top.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                if (sel) {
                    TextView badge = new TextView(this);
                    badge.setText("사용 중");
                    badge.setTextColor(accent);
                    badge.setTextSize(11f);
                    badge.setTypeface(Typeface.DEFAULT_BOLD);
                    top.addView(badge);
                }
                card.addView(top);

                TextView sub = new TextView(this);
                sub.setText(CharmAvatarView.SKIN_SUBTITLES[s]);
                sub.setTextColor(0xFF8E9BBD);
                sub.setTextSize(12f);
                sub.setPadding(0, 4 * dp, 0, 0);
                card.addView(sub);

                final int targetSkin = s;
                card.setOnClickListener(v -> {
                    WidgetStore.setAvatarSkin(this, targetSkin);
                    if (previewAvatar != null) {
                        previewAvatar.setSkin(targetSkin);
                        previewAvatar.triggerPetHappiness();
                    }
                    CoverOverlayService.refreshIfRunning();
                    refreshUi();
                });

                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                clp.setMargins(colIdx == 0 ? 0 : 5 * dp, 0, colIdx == 0 ? 5 * dp : 0, 8 * dp);
                row.addView(card, clp);
            }
            characterGrid.addView(row);
        }
    }

    private void renderPersonaChips(int dp) {
        personaChipRow.removeAllViews();
        String cur = WidgetStore.getSystemPrompt(this);
        for (int r = 0; r < PERSONAS.length; r += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2; c++) {
                int idx = r + c;
                if (idx >= PERSONAS.length) break;
                final String pName = PERSONAS[idx][0];
                final String pPrompt = PERSONAS[idx][1];
                boolean sel = pPrompt.equals(cur);
                TextView chip = makePillButton(pName, sel ? 0xFF4F74FF : 0xFF141A2C,
                        sel ? Color.WHITE : 0xFFB8C5E6, dp, v -> {
                    WidgetStore.setSystemPrompt(this, pPrompt);
                    Toast.makeText(this, "'" + pName + "' 말투 적용 완료!", Toast.LENGTH_SHORT).show();
                    renderPersonaChips(dp);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lp.setMargins(c == 0 ? 0 : 5 * dp, 0, c == 0 ? 5 * dp : 0, 8 * dp);
                row.addView(chip, lp);
            }
            personaChipRow.addView(row);
        }
    }

    private void renderModelChips(int mode, int dp) {
        modelChipContainer.removeAllViews();
        if (mode == WidgetStore.VOICE_MODE_GROQ_HYBRID) {
            modelSectionLabel.setVisibility(View.VISIBLE);
            modelSectionLabel.setText("Groq 모델 (404 시 자동 탐색)");
            fetchGroqModelsBtn.setVisibility(View.VISIBLE);
            String cur = WidgetStore.getGroqModel(this);

            List<String[]> list = new ArrayList<>();
            if (!fetchedGroqModels.isEmpty()) {
                int cap = Math.min(fetchedGroqModels.size(), 6);
                for (int i = 0; i < cap; i++) {
                    String id = fetchedGroqModels.get(i);
                    list.add(new String[]{id, id});
                }
            } else {
                list.add(new String[]{"openai/gpt-oss-20b", "openai/gpt-oss-20b (초고속 추천)"});
                list.add(new String[]{"openai/gpt-oss-120b", "openai/gpt-oss-120b (고성능)"});
                list.add(new String[]{"qwen/qwen3-32b", "qwen/qwen3-32b (한국어)"});
                if (!cur.equals("openai/gpt-oss-20b") && !cur.equals("openai/gpt-oss-120b") && !cur.equals("qwen/qwen3-32b")) {
                    list.add(0, new String[]{cur, cur + " (자동 감지됨)"});
                }
            }
            for (String[] m : list) {
                boolean sel = m[0].equals(cur);
                TextView chip = makeSmallChip(m[1], sel ? 0xFF4F74FF : 0xFF1A2033, Color.WHITE, dp, v -> {
                    WidgetStore.setGroqModel(this, m[0]);
                    refreshUi();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMargins(0, 0, 0, 5 * dp);
                modelChipContainer.addView(chip, lp);
            }
        } else if (mode == WidgetStore.VOICE_MODE_GEMINI_HYBRID) {
            modelSectionLabel.setVisibility(View.VISIBLE);
            modelSectionLabel.setText("Gemini 무료 모델 선택");
            fetchGroqModelsBtn.setVisibility(View.GONE);
            String cur = WidgetStore.getGeminiTextModel(this);
            String[][] models = new String[][]{
                    {"gemini-2.5-flash", "Gemini 2.5 Flash (추천 · 균형 최고)"},
                    {"gemini-2.5-flash-lite", "Gemini 2.5 Flash-Lite (초고속 · 무료 한도 최대)"},
                    {"gemini-2.0-flash", "Gemini 2.0 Flash (안정형)"}
            };
            for (String[] m : models) {
                boolean sel = m[0].equals(cur);
                TextView chip = makeSmallChip(m[1], sel ? 0xFF4F74FF : 0xFF1A2033, Color.WHITE, dp, v -> {
                    WidgetStore.setGeminiTextModel(this, m[0]);
                    refreshUi();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMargins(0, 0, 0, 5 * dp);
                modelChipContainer.addView(chip, lp);
            }
        } else {
            modelSectionLabel.setVisibility(View.GONE);
            fetchGroqModelsBtn.setVisibility(View.GONE);
        }
    }

    private void renderVoiceChips(int dp) {
        voiceChipRow.removeAllViews();
        String cur = WidgetStore.getGeminiVoice(this);
        String[] voices = new String[]{"Aoede", "Kore", "Puck", "Charon", "Fenrir"};
        for (int i = 0; i < voices.length; i++) {
            final String vName = voices[i];
            boolean sel = vName.equalsIgnoreCase(cur);
            TextView chip = makeSmallChip(vName, sel ? 0xFF4F74FF : 0xFF1F263B, Color.WHITE, dp, v -> {
                WidgetStore.setGeminiVoice(this, vName);
                renderVoiceChips(dp);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.setMargins(5 * dp, 0, 0, 0);
            voiceChipRow.addView(chip, lp);
        }
    }

    private void renderWidgetList() {
        widgetListContainer.removeAllViews();
        int dp = Math.round(getResources().getDisplayMetrics().density);
        List<WidgetStore.WidgetItem> items = WidgetStore.getWidgets(this);
        if (items.isEmpty()) return;

        for (int i = 0; i < items.size(); i++) {
            final int idx = i;
            final WidgetStore.WidgetItem item = items.get(i);
            LinearLayout card = makeCard(dp);

            LinearLayout topRow = new LinearLayout(this);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView name = new TextView(this);
            name.setText((i + 1) + ". " + item.label + " (" + item.appName + ")");
            name.setTextColor(Color.WHITE);
            name.setTextSize(14f);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            topRow.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            topRow.addView(makeSmallChip("삭제", 0xFF3A1D24, 0xFFFF8A9A, dp, v -> {
                WidgetStore.removeWidget(this, item.appWidgetId);
                try { appWidgetHost.deleteAppWidgetId(item.appWidgetId); } catch (Exception ignored) {}
                CoverOverlayService.refreshIfRunning();
                refreshUi();
            }));
            card.addView(topRow);

            LinearLayout ctrlRow = new LinearLayout(this);
            ctrlRow.setOrientation(LinearLayout.HORIZONTAL);
            ctrlRow.setGravity(Gravity.CENTER_VERTICAL);
            ctrlRow.setPadding(0, 8 * dp, 0, 0);

            ctrlRow.addView(makeSmallChip(item.squareMode ? "1:1" : "2:1",
                    item.squareMode ? 0xFF283A70 : 0xFF1F263B, Color.WHITE, dp, v -> {
                WidgetStore.toggleSquareMode(this, item.appWidgetId);
                CoverOverlayService.refreshIfRunning();
                refreshUi();
            }));
            ctrlRow.addView(spaceX(6 * dp));
            ctrlRow.addView(makeSmallChip("▲", 0xFF1F263B, Color.WHITE, dp, v -> {
                WidgetStore.moveWidget(this, idx, -1);
                CoverOverlayService.refreshIfRunning();
                refreshUi();
            }));
            ctrlRow.addView(spaceX(6 * dp));
            ctrlRow.addView(makeSmallChip("▼", 0xFF1F263B, Color.WHITE, dp, v -> {
                WidgetStore.moveWidget(this, idx, +1);
                CoverOverlayService.refreshIfRunning();
                refreshUi();
            }));
            ctrlRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

            TextView scaleLabel = new TextView(this);
            scaleLabel.setText(String.format(Locale.US, "%d%%", Math.round(item.scale * 100)));
            scaleLabel.setTextColor(0xFF9EB0D9);
            scaleLabel.setTextSize(12f);
            scaleLabel.setPadding(0, 0, 6 * dp, 0);
            ctrlRow.addView(scaleLabel);

            ctrlRow.addView(makeSmallChip("−", 0xFF1F263B, Color.WHITE, dp, v -> {
                WidgetStore.updateScale(this, item.appWidgetId, item.scale - 0.10f);
                CoverOverlayService.refreshIfRunning();
                refreshUi();
            }));
            ctrlRow.addView(spaceX(6 * dp));
            ctrlRow.addView(makeSmallChip("+", 0xFF1F263B, Color.WHITE, dp, v -> {
                WidgetStore.updateScale(this, item.appWidgetId, item.scale + 0.10f);
                CoverOverlayService.refreshIfRunning();
                refreshUi();
            }));

            card.addView(ctrlRow);
            widgetListContainer.addView(card);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_WIDGET) {
            if (resultCode != RESULT_OK || data == null) return;
            String flat = data.getStringExtra(WidgetPickerActivity.EXTRA_PROVIDER);
            pendingLabel = data.getStringExtra(WidgetPickerActivity.EXTRA_LABEL);
            pendingAppName = data.getStringExtra(WidgetPickerActivity.EXTRA_APP_NAME);
            pendingProvider = flat != null ? ComponentName.unflattenFromString(flat) : null;
            if (pendingProvider == null) return;

            pendingWidgetId = appWidgetHost.allocateAppWidgetId();
            boolean bound = appWidgetManager.bindAppWidgetIdIfAllowed(pendingWidgetId, pendingProvider);
            if (bound) configureOrCommitPendingWidget();
            else {
                Intent bindIntent = new Intent(AppWidgetManager.ACTION_APPWIDGET_BIND);
                bindIntent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingWidgetId);
                bindIntent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, pendingProvider);
                startActivityForResult(bindIntent, REQ_BIND_WIDGET);
            }
        } else if (requestCode == REQ_BIND_WIDGET) {
            if (resultCode == RESULT_OK) configureOrCommitPendingWidget();
            else cleanupPendingWidget();
        } else if (requestCode == REQ_CONFIG_WIDGET) {
            if (resultCode == RESULT_OK) commitPendingWidget();
            else cleanupPendingWidget();
        }
    }

    private void configureOrCommitPendingWidget() {
        AppWidgetProviderInfo info = appWidgetManager.getAppWidgetInfo(pendingWidgetId);
        if (info != null && info.configure != null) {
            try {
                appWidgetHost.startAppWidgetConfigureActivityForResult(
                        this, pendingWidgetId, 0, REQ_CONFIG_WIDGET, null);
                return;
            } catch (Exception ignored) {}
        }
        commitPendingWidget();
    }

    private void commitPendingWidget() {
        if (pendingWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID || pendingProvider == null) return;
        WidgetStore.WidgetItem item = new WidgetStore.WidgetItem(
                pendingWidgetId,
                pendingProvider.flattenToString(),
                pendingLabel != null ? pendingLabel : "Widget",
                pendingAppName != null ? pendingAppName : pendingProvider.getPackageName(),
                pendingProvider.getPackageName(),
                1.0f,
                pendingProvider.flattenToString().contains("AvatarWidget"));
        WidgetStore.addWidget(this, item);
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID;
        pendingProvider = null;
        CoverOverlayService.refreshIfRunning();
        refreshUi();
    }

    private void cleanupPendingWidget() {
        if (pendingWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            try { appWidgetHost.deleteAppWidgetId(pendingWidgetId); } catch (Exception ignored) {}
        }
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID;
        pendingProvider = null;
    }

    private EditText makeInput(String hint, String value, boolean secret, int dp) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setText(value);
        et.setHintTextColor(0xFF5F6C8D);
        et.setTextColor(Color.WHITE);
        et.setTextSize(13f);
        et.setSingleLine(true);
        if (secret) et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF0A0D18);
        bg.setStroke(dp, 0xFF25304F);
        bg.setCornerRadius(12 * dp);
        et.setBackground(bg);
        et.setPadding(12 * dp, 11 * dp, 12 * dp, 11 * dp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 6 * dp, 0, 0);
        et.setLayoutParams(lp);
        return et;
    }

    private View spaceX(int w) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(w, 1));
        return v;
    }

    private LinearLayout makeCard(int dp) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF111524);
        bg.setStroke(dp, 0xFF212942);
        bg.setCornerRadius(18 * dp);
        card.setBackground(bg);
        card.setPadding(15 * dp, 15 * dp, 15 * dp, 15 * dp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, 12 * dp);
        card.setLayoutParams(lp);
        return card;
    }

    private TextView makeSectionLabel(String text, int dp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFF8AA8FF);
        tv.setTextSize(13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(4 * dp, 8 * dp, 4 * dp, 8 * dp);
        return tv;
    }

    private TextView makePillButton(String text, int bgColor, int fgColor, int dp, View.OnClickListener l) {
        TextView btn = new TextView(this);
        btn.setText(text);
        btn.setTextColor(fgColor);
        btn.setTextSize(13f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        stylePill(btn, bgColor, dp);
        btn.setPadding(10 * dp, 11 * dp, 10 * dp, 11 * dp);
        btn.setOnClickListener(l);
        return btn;
    }

    private void stylePill(TextView btn, int bgColor, int dp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(12 * dp);
        btn.setBackground(bg);
    }

    private TextView makeSmallChip(String text, int bgColor, int fgColor, int dp, View.OnClickListener l) {
        TextView btn = new TextView(this);
        btn.setText(text);
        btn.setTextColor(fgColor);
        btn.setTextSize(12f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(9 * dp);
        btn.setBackground(bg);
        btn.setPadding(10 * dp, 7 * dp, 10 * dp, 7 * dp);
        btn.setOnClickListener(l);
        return btn;
    }

    private interface BoolCallback {
        void onChanged(boolean value);
    }

    private View makeToggleRow(String title, boolean checked, int dp, BoolCallback cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 6 * dp, 0, 6 * dp);

        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(0xFFE2E8F8);
        tv.setTextSize(13f);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch sw = new Switch(this);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> cb.onChanged(isChecked));
        row.addView(sw);
        return row;
    }
}
