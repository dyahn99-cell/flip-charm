package com.dyahn.flipcover;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Full-duplex Gemini Live API voice engine (16kHz PCM mic in -> 24kHz PCM speaker out)
 * with Acoustic Echo Cancellation, real-time RMS metering for 60fps lip-sync,
 * automatic model fallback, and local mic-reactive demo mode when no API key is set yet.
 */
public final class GeminiLiveClient {
    private static final String TAG = "GeminiLiveClient";
    private static final int MIC_RATE = 16000;
    private static final int PLAY_RATE = 24000;

    public enum State {
        IDLE,
        CONNECTING,
        LISTENING,
        THINKING,
        SPEAKING,
        DEMO_MIC,
        ERROR
    }

    public interface Callback {
        void onStateChanged(State state, String statusText);
        void onAudioLevels(float userLevel, float aiLevel);
    }

    private final Context ctx;
    private final Callback callback;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile boolean active = false;
    private volatile boolean setupDone = false;
    private volatile boolean pttMode = false;
    private volatile boolean micGateOpen = true;
    private volatile int silenceTailChunks = 0;
    private volatile State currentState = State.IDLE;
    private volatile long lastAiAudioMs = 0L;
    private volatile long lastUserSpeechMs = 0L;
    private volatile long lastActivityMs = 0L;
    private volatile boolean pendingEndAfterTurn = false;
    private static final long HANDS_FREE_SILENCE_TIMEOUT_MS = 20000L;

    private final Runnable idleCloseTask = () -> {
        if (active && pttMode && !micGateOpen && currentState == State.IDLE) {
            Log.i(TAG, "Closing idle warm Gemini Live session after 60s");
            stop();
        }
    };

    private final Runnable handsFreeTimeoutChecker = new Runnable() {
        @Override
        public void run() {
            if (!active || pttMode) return;
            long silentFor = System.currentTimeMillis() - lastActivityMs;
            if (currentState == State.LISTENING && silentFor >= HANDS_FREE_SILENCE_TIMEOUT_MS) {
                Log.i(TAG, "Auto-ending hands-free Gemini Live after " + (silentFor / 1000L) + "s silence");
                stopInternal(State.IDLE, "조용해서 먼저 쉴게요 ✦");
                mainHandler.postDelayed(() -> {
                    if (!active) callback.onStateChanged(State.IDLE, "");
                }, 2200L);
                return;
            }
            mainHandler.postDelayed(this, 3000L);
        }
    };

    private SimpleWebSocket ws;
    private AudioRecord audioRecord;
    private AcousticEchoCanceler aec;
    private AudioTrack audioTrack;
    private final LinkedBlockingQueue<byte[]> playQueue = new LinkedBlockingQueue<>(240);
    private volatile boolean needJitterPrebuffer = true;

    private List<String> modelChain;
    private int modelTryIndex = 0;
    private String apiKey;
    private String voiceName;
    private String systemPrompt;

    // Live audio transcription buffers -> auto-saved to ChatHistoryStore
    private final StringBuilder pendingUserTranscript = new StringBuilder();
    private final StringBuilder pendingAiTranscript = new StringBuilder();
    private volatile byte[] queuedVisionJpeg = null;
    private volatile String queuedVisionPrompt = null;
    private volatile String pendingVisionImagePath = "";
    private volatile String pendingMorningCallPrompt = null;
    private volatile boolean tryAffectiveDialog = true;
    private volatile String resumptionHandle = null;
    private volatile long resumptionSavedAtMs = 0L;

    public void startMorningCall(String label) {
        stop();
        String nowStr = new SimpleDateFormat("a h시 m분", Locale.KOREAN).format(new Date());
        String note = (label != null && !label.trim().isEmpty()) ? label.trim() : "알람";
        boolean isMc = note.contains("모닝콜") || note.contains("기상");
        boolean isTimer = note.contains("타이머");
        if (isTimer) {
            pendingMorningCallPrompt = "예약된 '" + note
                    + "' 카운트다운이 지금 막 끝났어! 주인에게 타이머가 끝났다고 1~2문장으로 바로 알려 줘.";
        } else if (isMc) {
            String todaySched = CharmCalendarTools.getBriefTodayScheduleOrEmpty(ctx);
            pendingMorningCallPrompt = "지금은 " + nowStr + "이야! 예약된 '" + note
                    + "' 모닝콜 시각이 되었어. 지금 당장 주인을 활기차게 깨워주고, 현재 시각"
                    + (!todaySched.isEmpty() ? ("과 오늘 일정(" + todaySched + ")") : "")
                    + "이랑 간단한 응원 한마디까지 2~3문장으로 자연스럽게 말해 줘.";
            CharmMemoryStore.addXp(ctx, 25);
        } else {
            pendingMorningCallPrompt = "지금은 " + nowStr + "이야! 예약된 '" + note
                    + "' 알람 시간이 되었어. 주인에게 예약한 알람 시간이 됐다고 자연스럽게 1~2문장으로 알려 줘.";
        }
        startInternal(false);
    }

    public void sendVisionImage(byte[] jpegBytes, String imagePath, String autoPromptOrNull) {
        if (jpegBytes == null || jpegBytes.length == 0) return;
        pendingVisionImagePath = imagePath != null ? imagePath : "";
        if (autoPromptOrNull != null && !autoPromptOrNull.isEmpty()) {
            // Instant tap-to-describe in Gemini Live: log user photo bubble immediately
            ChatHistoryStore.addMessage(ctx, ChatHistoryStore.ROLE_USER,
                    "📷 이 사진에 보이는 게 뭐야?", pendingVisionImagePath, "Gemini Live");
            pendingVisionImagePath = "";
        }
        if (active && setupDone && ws != null && ws.isOpen()) {
            dispatchVisionFrame(jpegBytes, autoPromptOrNull);
        } else {
            queuedVisionJpeg = jpegBytes;
            queuedVisionPrompt = autoPromptOrNull;
            if (!active) {
                startInternal(true);
            }
        }
    }

    private void dispatchVisionFrame(byte[] jpegBytes, String autoPromptOrNull) {
        final SimpleWebSocket targetWs = ws;
        if (targetWs == null || !targetWs.isOpen()) return;
        new Thread(() -> {
            try {
                String b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP);
                String mediaJson = "{\"realtimeInput\":{\"mediaChunks\":[{\"mimeType\":\"image/jpeg\",\"data\":\""
                        + b64 + "\"}]}}";
                targetWs.sendText(mediaJson);
                if (autoPromptOrNull != null && !autoPromptOrNull.isEmpty()) {
                    micGateOpen = false;
                    setState(State.THINKING, "사진 분석 중...");
                    JSONObject turn = new JSONObject()
                            .put("role", "user")
                            .put("parts", new JSONArray().put(new JSONObject().put("text", autoPromptOrNull)));
                    JSONObject cc = new JSONObject()
                            .put("turns", new JSONArray().put(turn))
                            .put("turnComplete", true);
                    targetWs.sendText(new JSONObject().put("clientContent", cc).toString());
                }
            } catch (Exception e) {
                Log.w(TAG, "dispatchVisionFrame warning", e);
            }
        }, "FlipCharm-LiveVision").start();
    }

    private synchronized void flushUserTranscript() {
        String txt = pendingUserTranscript.toString().trim();
        String img = pendingVisionImagePath;
        pendingUserTranscript.setLength(0);
        if (!txt.isEmpty() || !img.isEmpty()) {
            pendingVisionImagePath = "";
            ChatHistoryStore.addMessage(ctx, ChatHistoryStore.ROLE_USER,
                    txt.isEmpty() ? "📷 사진 질문" : txt, img, "Gemini Live");
        }
    }

    private synchronized void flushAiTranscript() {
        String txt = pendingAiTranscript.toString().trim();
        pendingAiTranscript.setLength(0);
        if (!txt.isEmpty()) {
            ChatHistoryStore.addMessage(ctx, ChatHistoryStore.ROLE_ASSISTANT, txt, "", "Gemini Live");
        }
    }

    public GeminiLiveClient(Context ctx, Callback callback) {
        this.ctx = ctx.getApplicationContext();
        this.callback = callback;
    }

    public boolean isActive() {
        return active;
    }

    public State getState() {
        return currentState;
    }

    public void start() {
        startInternal(false);
    }

    public void startPushToTalk() {
        mainHandler.removeCallbacks(idleCloseTask);
        if (active && !setupDone) {
            // Still connecting from initial press — don't spawn duplicate sockets!
            micGateOpen = true;
            return;
        }
        if (active && setupDone && ws != null && ws.isOpen()) {
            // Warm session: interrupt current AI audio & open mic gate with 0ms delay!
            pttMode = true;
            playQueue.clear();
            if (audioTrack != null) {
                try {
                    audioTrack.pause();
                    audioTrack.flush();
                    audioTrack.play();
                } catch (Exception ignored) {}
            }
            silenceTailChunks = 0;
            micGateOpen = true;
            setState(State.LISTENING, "듣는 중... (떼면 전송)");
            return;
        }
        startInternal(true);
    }

    public void finishPushToTalk() {
        if (!active || !pttMode) return;
        micGateOpen = false;
        silenceTailChunks = 4;
        setState(State.THINKING, "생각하는 중...");
        postLevels(0f, 0f);
        // Send official Gemini Live audioStreamEnd signal off main thread so Gemini replies IMMEDIATELY!
        final SimpleWebSocket targetWs = ws;
        if (targetWs != null && targetWs.isOpen() && setupDone) {
            new Thread(() -> {
                try {
                    targetWs.sendText("{\"realtimeInput\":{\"audioStreamEnd\":true}}");
                } catch (Exception ignored) {}
            }, "FlipCharm-AudioEnd").start();
        }
    }

    private void startInternal(boolean asPtt) {
        if (active) return;
        pttMode = asPtt;
        micGateOpen = true;
        silenceTailChunks = 0;
        active = true;
        setupDone = false;
        pendingEndAfterTurn = false;
        lastActivityMs = System.currentTimeMillis();
        playQueue.clear();

        apiKey = WidgetStore.getGeminiApiKey(ctx).trim();
        voiceName = WidgetStore.getGeminiVoice(ctx);
        systemPrompt = WidgetStore.getSystemPrompt(ctx);
        String preferredModel = WidgetStore.getGeminiModel(ctx).trim();
        if (preferredModel.isEmpty()) {
            preferredModel = WidgetStore.DEFAULT_GEMINI_MODEL;
        }
        modelChain = Arrays.asList(
                preferredModel,
                "gemini-live-2.5-flash-native-audio",
                "gemini-2.5-flash-native-audio-preview-09-2025",
                "gemini-2.0-flash-exp"
        );
        modelTryIndex = 0;

        if (apiKey.isEmpty()) {
            // Local mic-reactive Charm demo mode when API key isn't configured yet!
            setState(State.DEMO_MIC, "데모 모드 · API 키 입력 시 대화");
            startMicLoop(true);
            return;
        }

        setState(State.CONNECTING, "연결 중...");
        connectCurrentModel();
    }

    private void connectCurrentModel() {
        if (!active) return;
        String model = modelChain.get(Math.min(modelTryIndex, modelChain.size() - 1));
        if (!model.startsWith("models/")) {
            model = "models/" + model;
        }
        final String resolvedModel = model;
        String wsUrl = "wss://generativelanguage.googleapis.com/ws/"
                + "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
                + "?key=" + apiKey;

        Log.i(TAG, "Connecting Gemini Live with " + resolvedModel);
        ws = new SimpleWebSocket(wsUrl, new SimpleWebSocket.Listener() {
            @Override
            public void onOpen() {
                sendSetup(resolvedModel);
            }

            @Override
            public void onMessage(String text) {
                handleServerMessage(text);
            }

            @Override
            public void onClosed(int code, String reason) {
                Log.w(TAG, "WS closed: " + code + " " + reason);
                if (!active) return;
                if (!setupDone && code == 1007 && tryAffectiveDialog) {
                    // Fallback cleanly if model rejects affectiveDialog or stale resumption handle
                    tryAffectiveDialog = false;
                    resumptionHandle = null;
                    setState(State.CONNECTING, "연결 재시도 중...");
                    connectCurrentModel();
                    return;
                }
                if (!setupDone && modelTryIndex + 1 < modelChain.size()
                        && (code == 1008 || code == 1007 || (reason != null && reason.toLowerCase().contains("model")))) {
                    modelTryIndex++;
                    setState(State.CONNECTING, "모델 재시도 중...");
                    connectCurrentModel();
                    return;
                }
                stopInternal(State.ERROR, code == 1008 ? "API 키/모델 확인 필요" : "연결 종료 (" + code + ")");
            }

            @Override
            public void onError(String message) {
                Log.e(TAG, "WS error: " + message);
                if (!active) return;
                stopInternal(State.ERROR, "네트워크 오류");
            }
        });
        ws.connect();
    }

    private void sendSetup(String modelPath) {
        try {
            JSONObject voiceCfg = new JSONObject();
            JSONObject prebuilt = new JSONObject();
            prebuilt.put("voiceName", voiceName);
            voiceCfg.put("prebuiltVoiceConfig", prebuilt);

            JSONObject speechCfg = new JSONObject();
            speechCfg.put("voiceConfig", voiceCfg);

            JSONObject genCfg = new JSONObject();
            JSONArray mods = new JSONArray();
            mods.put("AUDIO");
            genCfg.put("responseModalities", mods);
            genCfg.put("speechConfig", speechCfg);
            if (tryAffectiveDialog) {
                genCfg.put("enableAffectiveDialog", true);
            }

            String nowStr = new SimpleDateFormat("yyyy년 M월 d일 EEEE a h시 m분", Locale.KOREAN).format(new Date());
            BatteryManager bm = ctx.getSystemService(BatteryManager.class);
            int pct = bm != null ? bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) : -1;
            String scheduledMc = CharmAlarmTools.getScheduledMorningCallSummary(ctx);
            String memBlock = CharmMemoryStore.buildMemoryPromptBlock(ctx);
            String fullPrompt = systemPrompt + memBlock + " [현재 시각: " + nowStr
                    + (pct >= 0 ? (", 배터리: " + pct + "%") : "")
                    + (!scheduledMc.isEmpty() ? (", 예약 알림: " + scheduledMc) : "")
                    + ". 알람·타이머·모닝콜·일정 조회·카톡/문자 읽기 및 답장·음악 제어·메모/장기 기억 저장 요청은 반드시 제공된 도구를 호출해 실행해. "
                    + "사용자가 '바이바이', '뿅', '잘 자', '그만', '종료', '끊어', '이만 갈게' 등 대화를 끝내자고 하면 end_conversation 함수를 호출하고 짧게 작별 인사만 해 줘.]";

            JSONObject sysPart = new JSONObject();
            sysPart.put("text", fullPrompt);
            JSONArray sysParts = new JSONArray();
            sysParts.put(sysPart);
            JSONObject sysInstr = new JSONObject();
            sysInstr.put("parts", sysParts);

            JSONObject setup = new JSONObject();
            setup.put("model", modelPath);
            setup.put("generationConfig", genCfg);
            setup.put("systemInstruction", sysInstr);
            setup.put("inputAudioTranscription", new JSONObject());
            setup.put("outputAudioTranscription", new JSONObject());

            // Session resumption keeps context alive across brief drops (up to 10m)
            if (resumptionHandle != null && !resumptionHandle.isEmpty()
                    && (System.currentTimeMillis() - resumptionSavedAtMs < 600_000L)) {
                setup.put("sessionResumption", new JSONObject().put("handle", resumptionHandle));
            } else {
                setup.put("sessionResumption", new JSONObject());
            }

            JSONArray toolsArr = new JSONArray();
            if (WidgetStore.isWebSearchEnabled(ctx)) {
                toolsArr.put(new JSONObject().put("googleSearch", new JSONObject()));
            }
            toolsArr.put(new JSONObject().put("functionDeclarations", buildAlarmFunctionDeclarations()));
            setup.put("tools", toolsArr);

            JSONObject root = new JSONObject();
            root.put("setup", setup);
            ws.sendText(root.toString());
        } catch (Exception e) {
            Log.e(TAG, "Failed to build setup JSON", e);
            stopInternal(State.ERROR, "설정 오류");
        }
    }

    private JSONArray buildAlarmFunctionDeclarations() throws Exception {
        JSONArray decls = new JSONArray();

        // 1. set_alarm (Samsung Clock alarm OR relative N-second alarm)
        decls.put(new JSONObject()
                .put("name", "set_alarm")
                .put("description", "사용자의 휴대폰에 알람을 설정합니다. 시각(hour, minute) 또는 N초 뒤(delay_seconds) 모두 지원합니다.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("hour", new JSONObject().put("type", "INTEGER").put("description", "24시간 기준 시 (0~23)"))
                                .put("minute", new JSONObject().put("type", "INTEGER").put("description", "분 (0~59)"))
                                .put("delay_seconds", new JSONObject().put("type", "INTEGER").put("description", "지금으로부터 N초 뒤 울리게 할 때 사용 (예: 30초 뒤=30)"))
                                .put("label", new JSONObject().put("type", "STRING").put("description", "알람 이름 또는 메모")))));

        // 2. set_timer (Samsung Clock countdown timer)
        decls.put(new JSONObject()
                .put("name", "set_timer")
                .put("description", "지정한 초(seconds)만큼 카운트다운 타이머를 시작합니다.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("seconds", new JSONObject().put("type", "INTEGER").put("description", "타이머 총 시간(초 단위, 예: 3분=180)"))
                                .put("label", new JSONObject().put("type", "STRING").put("description", "타이머 이름")))
                        .put("required", new JSONArray().put("seconds"))));

        // 3. set_morning_call (AI character voice wake-up call!)
        decls.put(new JSONObject()
                .put("name", "set_morning_call")
                .put("description", "지정한 시각 또는 N초 뒤에 캐릭터가 직접 음성으로 깨워주는 AI 모닝콜을 예약합니다.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("hour", new JSONObject().put("type", "INTEGER").put("description", "24시간 기준 시 (0~23). delay_seconds를 쓰지 않을 때 필수"))
                                .put("minute", new JSONObject().put("type", "INTEGER").put("description", "분 (0~59)"))
                                .put("delay_seconds", new JSONObject().put("type", "INTEGER").put("description", "지금으로부터 N초 뒤 예약할 때 사용 (예: 1분 뒤=60, 30초 뒤=30)"))
                                .put("label", new JSONObject().put("type", "STRING").put("description", "모닝콜 메모")))));

        // 4. cancel_morning_call / cancel_timer
        decls.put(new JSONObject()
                .put("name", "cancel_morning_call")
                .put("description", "예약된 AI 모닝콜이나 알람을 취소합니다.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject())));

        decls.put(new JSONObject()
                .put("name", "cancel_timer")
                .put("description", "실행 중인 카운트다운 타이머를 취소합니다.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject())));

        // 5. end_conversation (voice farewell auto-hangup!)
        decls.put(new JSONObject()
                .put("name", "end_conversation")
                .put("description", "사용자가 '바이바이', '뿅', '잘 자', '그만', '종료', '이만' 등 대화를 끝내자고 할 때 호출하여 세션을 깔끔하게 종료합니다.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject())));

        // 6. save_memory (Long-term personal memory)
        decls.put(new JSONObject()
                .put("name", "save_memory")
                .put("description", "사용자의 이름, 취향, 반려동물, 중요한 약속 등 오래 기억해야 할 개인 정보를 장기 기억에 저장합니다.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("fact", new JSONObject().put("type", "STRING").put("description", "간결하게 요약한 기억 내용")))
                        .put("required", new JSONArray().put("fact"))));

        // 7. save_note & get_notes (Voice quick memo / todo)
        decls.put(new JSONObject()
                .put("name", "save_note")
                .put("description", "사용자가 말로 남기는 메모나 할 일을 메모장에 저장합니다.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("text", new JSONObject().put("type", "STRING").put("description", "메모 내용")))
                        .put("required", new JSONArray().put("text"))));

        decls.put(new JSONObject()
                .put("name", "get_notes")
                .put("description", "저장된 최근 음성 메모와 할 일 목록을 읽어옵니다.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject())));

        // 8. get_schedule (Android CalendarContract)
        decls.put(new JSONObject()
                .put("name", "get_schedule")
                .put("description", "사용자의 캘린더에서 오늘(0), 내일(1), 또는 N일 뒤 일정을 조회합니다.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("days_ahead", new JSONObject().put("type", "INTEGER").put("description", "0=오늘, 1=내일, 2=모레")))));

        // 9. get_latest_message & reply_latest_message (KakaoTalk / SMS RemoteInput!)
        decls.put(new JSONObject()
                .put("name", "get_latest_message")
                .put("description", "가장 최근에 도착한 카톡이나 문자 알림의 보낸 사람과 내용을 읽어옵니다.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject())));

        decls.put(new JSONObject()
                .put("name", "reply_latest_message")
                .put("description", "가장 최근에 온 카톡이나 문자에 사용자의 답장 텍스트를 실제로 전송합니다.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("reply_text", new JSONObject().put("type", "STRING").put("description", "보낼 답장 내용")))
                        .put("required", new JSONArray().put("reply_text"))));

        // 10. control_music (MediaSession playback controls)
        decls.put(new JSONObject()
                .put("name", "control_music")
                .put("description", "현재 재생 중인 음악 앱을 제어합니다 (play, pause, next, previous).")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("action", new JSONObject().put("type", "STRING").put("description", "play, pause, next, previous 중 하나")))
                        .put("required", new JSONArray().put("action"))));

        return decls;
    }

    private void handleToolCall(JSONObject toolCall) {
        JSONArray calls = toolCall.optJSONArray("functionCalls");
        if (calls == null || calls.length() == 0) return;
        new Thread(() -> {
            try {
                JSONArray responses = new JSONArray();
                for (int i = 0; i < calls.length(); i++) {
                    JSONObject call = calls.getJSONObject(i);
                    String id = call.optString("id", "");
                    String name = call.optString("name", "");
                    JSONObject args = call.optJSONObject("args");
                    if (args == null) args = new JSONObject();

                    String result;
                    String hudBadge;
                    if ("set_alarm".equals(name)) {
                        int delaySec = args.optInt("delay_seconds", 0);
                        String lbl = args.optString("label", "알람");
                        if (delaySec > 0) {
                            result = CharmAlarmTools.scheduleMorningCallInSeconds(ctx, delaySec, lbl);
                            hudBadge = "☀️ 알람 예약됨!";
                        } else {
                            int h = args.optInt("hour", 7);
                            int m = args.optInt("minute", 0);
                            result = CharmAlarmTools.setStockAlarm(ctx, h, m, lbl);
                            hudBadge = String.format(Locale.KOREAN, "⏰ %02d:%02d 알람 등록!", h, m);
                        }
                    } else if ("set_timer".equals(name)) {
                        int sec = args.optInt("seconds", 60);
                        String lbl = args.optString("label", "타이머");
                        result = CharmAlarmTools.setStockTimer(ctx, sec, lbl);
                        hudBadge = "⏱ 타이머 시작!";
                    } else if ("set_morning_call".equals(name)) {
                        int delaySec = args.optInt("delay_seconds", 0);
                        String lbl = args.optString("label", "모닝콜");
                        if (delaySec > 0) {
                            result = CharmAlarmTools.scheduleMorningCallInSeconds(ctx, delaySec, lbl);
                            hudBadge = "☀️ 모닝콜 예약됨!";
                        } else {
                            int h = args.optInt("hour", 7);
                            int m = args.optInt("minute", 0);
                            result = CharmAlarmTools.scheduleMorningCall(ctx, h, m, lbl);
                            hudBadge = String.format(Locale.KOREAN, "☀️ %02d:%02d 모닝콜 예약!", h, m);
                        }
                    } else if ("cancel_morning_call".equals(name)) {
                        result = CharmAlarmTools.cancelMorningCall(ctx);
                        hudBadge = "⏰ 예약 취소됨";
                    } else if ("cancel_timer".equals(name)) {
                        result = CharmAlarmTools.cancelTimer(ctx);
                        hudBadge = "⏱ 타이머 취소됨";
                    } else if ("end_conversation".equals(name)) {
                        pendingEndAfterTurn = true;
                        result = "짧게 한마디 작별 인사만 하고 대화를 종료합니다.";
                        hudBadge = "👋 다음에 또 봐요!";
                    } else if ("save_memory".equals(name)) {
                        result = CharmMemoryStore.addMemory(ctx, args.optString("fact", ""));
                        hudBadge = "🧠 기억에 저장됨!";
                    } else if ("save_note".equals(name)) {
                        result = CharmMemoryStore.addNote(ctx, args.optString("text", ""));
                        hudBadge = "📝 메모 저장됨!";
                    } else if ("get_notes".equals(name)) {
                        result = CharmMemoryStore.getNotesSummaryForVoice(ctx);
                        hudBadge = "📝 메모 확인 중";
                    } else if ("get_schedule".equals(name)) {
                        result = CharmCalendarTools.getScheduleForDayOffset(ctx, args.optInt("days_ahead", 0));
                        hudBadge = "📅 일정 확인 중";
                    } else if ("get_latest_message".equals(name)) {
                        result = CharmNotificationService.getLatestMessageSummary();
                        hudBadge = "💬 메시지 확인 중";
                    } else if ("reply_latest_message".equals(name)) {
                        result = CharmNotificationService.replyToLatestMessage(ctx, args.optString("reply_text", ""));
                        hudBadge = "💬 답장 전송됨!";
                    } else if ("control_music".equals(name)) {
                        result = CharmNotificationService.controlMedia(args.optString("action", "pause"));
                        hudBadge = "🎵 음악 제어됨";
                    } else {
                        result = "지원하지 않는 도구입니다: " + name;
                        hudBadge = "";
                    }

                    if (!hudBadge.isEmpty()) {
                        setState(State.THINKING, hudBadge);
                    }
                    Log.i(TAG, "Executed tool " + name + " -> " + result);

                    JSONObject fnResp = new JSONObject()
                            .put("id", id)
                            .put("name", name)
                            .put("response", new JSONObject().put("result", result));
                    responses.put(fnResp);
                }

                JSONObject payload = new JSONObject()
                        .put("toolResponse", new JSONObject().put("functionResponses", responses));
                SimpleWebSocket targetWs = ws;
                if (targetWs != null && targetWs.isOpen()) {
                    targetWs.sendText(payload.toString());
                }
            } catch (Exception e) {
                Log.e(TAG, "handleToolCall failed", e);
            }
        }, "FlipCharm-ToolExec").start();
    }

    private void handleServerMessage(String jsonStr) {
        if (!active) return;
        try {
            JSONObject msg = new JSONObject(jsonStr);

            if (msg.has("setupComplete")) {
                setupDone = true;
                lastActivityMs = System.currentTimeMillis();
                Log.i(TAG, "Gemini Live setupComplete!");
                setState(State.LISTENING, pttMode ? "듣는 중... (떼면 전송)" : "듣고 있어요 ✦");
                startPlaybackLoop();
                startMicLoop(false);
                if (!pttMode) {
                    mainHandler.removeCallbacks(handsFreeTimeoutChecker);
                    mainHandler.postDelayed(handsFreeTimeoutChecker, 3000L);
                }
                byte[] qImg = queuedVisionJpeg;
                String qPrompt = queuedVisionPrompt;
                queuedVisionJpeg = null;
                queuedVisionPrompt = null;
                if (qImg != null) {
                    dispatchVisionFrame(qImg, qPrompt);
                }
                String mcPrompt = pendingMorningCallPrompt;
                pendingMorningCallPrompt = null;
                if (mcPrompt != null && !mcPrompt.isEmpty()) {
                    dispatchMorningCallCue(mcPrompt);
                }
                return;
            }

            if (msg.has("sessionResumptionUpdate")) {
                JSONObject sru = msg.getJSONObject("sessionResumptionUpdate");
                String h = sru.optString("newHandle", "");
                if (!h.isEmpty()) {
                    resumptionHandle = h;
                    resumptionSavedAtMs = System.currentTimeMillis();
                }
            }

            if (msg.has("toolCall")) {
                handleToolCall(msg.getJSONObject("toolCall"));
                return;
            }

            if (msg.has("serverContent")) {
                JSONObject sc = msg.getJSONObject("serverContent");
                if (sc.has("inputTranscription")) {
                    String inTxt = sc.getJSONObject("inputTranscription").optString("text", "");
                    if (!inTxt.isEmpty()) {
                        lastActivityMs = System.currentTimeMillis();
                        String liveIn;
                        synchronized (this) {
                            pendingUserTranscript.append(inTxt);
                            liveIn = pendingUserTranscript.toString().trim();
                        }
                        if (!liveIn.isEmpty()) {
                            if (isGoodbyePhrase(liveIn)) {
                                pendingEndAfterTurn = true;
                            }
                            if (liveIn.length() > 38) liveIn = "…" + liveIn.substring(liveIn.length() - 37);
                            setState(State.LISTENING, liveIn);
                        }
                    }
                }
                if (sc.has("outputTranscription")) {
                    String outTxt = sc.getJSONObject("outputTranscription").optString("text", "");
                    if (!outTxt.isEmpty()) {
                        lastActivityMs = System.currentTimeMillis();
                        flushUserTranscript();
                        String liveOut;
                        synchronized (this) {
                            pendingAiTranscript.append(outTxt);
                            liveOut = pendingAiTranscript.toString().trim();
                        }
                        if (!liveOut.isEmpty()) {
                            if (liveOut.length() > 44) liveOut = "…" + liveOut.substring(liveOut.length() - 43);
                            setState(State.SPEAKING, liveOut);
                        }
                    }
                }
                if (sc.optBoolean("interrupted", false)) {
                    flushUserTranscript();
                    flushAiTranscript();
                    playQueue.clear();
                    needJitterPrebuffer = true;
                    if (audioTrack != null) {
                        try {
                            audioTrack.pause();
                            audioTrack.flush();
                        } catch (Exception ignored) {}
                    }
                    setState(State.LISTENING, "듣고 있어요 ✦");
                    postLevels(0f, 0f);
                }

                if (sc.has("modelTurn")) {
                    JSONObject turn = sc.getJSONObject("modelTurn");
                    JSONArray parts = turn.optJSONArray("parts");
                    if (parts != null) {
                        for (int i = 0; i < parts.length(); i++) {
                            JSONObject part = parts.getJSONObject(i);
                            if (part.has("inlineData")) {
                                JSONObject inline = part.getJSONObject("inlineData");
                                String mime = inline.optString("mimeType", "");
                                String b64 = inline.optString("data", "");
                                if (mime.startsWith("audio/pcm") && !b64.isEmpty()) {
                                    byte[] pcm = Base64.decode(b64, Base64.DEFAULT);
                                    lastAiAudioMs = System.currentTimeMillis();
                                    if (currentState != State.SPEAKING) {
                                        setState(State.SPEAKING, "말하는 중...");
                                    }
                                    if (!playQueue.offer(pcm)) {
                                        playQueue.poll();
                                        playQueue.offer(pcm);
                                    }
                                }
                            }
                        }
                    }
                }

                if (sc.optBoolean("turnComplete", false)) {
                    flushUserTranscript();
                    flushAiTranscript();
                    CharmMemoryStore.addXp(ctx, 10);
                    lastActivityMs = System.currentTimeMillis();
                    needJitterPrebuffer = true;
                    if (pendingEndAfterTurn) {
                        pendingEndAfterTurn = false;
                        scheduleGracefulEndAfterPlayback();
                        return;
                    }
                    mainHandler.postDelayed(() -> {
                        if (active && System.currentTimeMillis() - lastAiAudioMs > 350L) {
                            if (pttMode && !micGateOpen) {
                                // Keep WebSocket warm for 60s so next PTT press is instant (0ms)!
                                setState(State.IDLE, "");
                                postLevels(0f, 0f);
                                mainHandler.removeCallbacks(idleCloseTask);
                                mainHandler.postDelayed(idleCloseTask, 60000L);
                            } else {
                                lastActivityMs = System.currentTimeMillis();
                                setState(State.LISTENING, "듣고 있어요 ✦");
                                postLevels(0f, 0f);
                            }
                        }
                    }, 420L);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Parse server message error", e);
        }
    }

    private void startMicLoop(boolean demoOnly) {
        new Thread(() -> {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO); } catch (Exception ignored) {}
            int minBuf = AudioRecord.getMinBufferSize(
                    MIC_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(minBuf * 2, 3200);
            try {
                audioRecord = new AudioRecord(
                        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                        MIC_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufSize);
                if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                    stopInternal(State.ERROR, "마이크 권한 필요");
                    return;
                }
                if (AcousticEchoCanceler.isAvailable()) {
                    try {
                        aec = AcousticEchoCanceler.create(audioRecord.getAudioSessionId());
                        if (aec != null) aec.setEnabled(true);
                    } catch (Exception ignored) {}
                }
                audioRecord.startRecording();

                // 80ms chunks = 2560 bytes at 16kHz 16-bit mono
                byte[] chunk = new byte[2560];
                while (active && audioRecord != null) {
                    int read = audioRecord.read(chunk, 0, chunk.length);
                    if (read <= 0) continue;

                    float rms = computeRms(chunk, read);
                    if (demoOnly) {
                        postLevels(rms, (micGateOpen && rms > 0.08f) ? rms : 0f);
                    } else {
                        if (pttMode && !micGateOpen) {
                            if (silenceTailChunks > 0 && ws != null && ws.isOpen() && setupDone) {
                                silenceTailChunks--;
                                byte[] zeros = new byte[read];
                                sendAudioChunk(zeros, read);
                            }
                            continue;
                        }
                        // Hands-free echo guard: mute mic upload while AI speaker is talking (+550ms tail)
                        // so the AI never hears its own voice and thinks you copied it!
                        if (!pttMode && (currentState == State.SPEAKING
                                || (lastAiAudioMs > 0 && System.currentTimeMillis() - lastAiAudioMs < 550L))) {
                            continue;
                        }
                        if (rms > 0.14f) {
                            lastUserSpeechMs = System.currentTimeMillis();
                            lastActivityMs = lastUserSpeechMs;
                        } else if (!pttMode && currentState == State.LISTENING
                                && lastUserSpeechMs > 0
                                && System.currentTimeMillis() - lastUserSpeechMs > 650L
                                && System.currentTimeMillis() - lastUserSpeechMs < 2200L) {
                            setState(State.THINKING, "생각하는 중...");
                        }
                        if (currentState != State.SPEAKING) {
                            postLevels(rms, 0f);
                        }
                        if (ws != null && ws.isOpen() && setupDone) {
                            sendAudioChunk(chunk, read);
                        }
                    }
                }
            } catch (SecurityException se) {
                Log.e(TAG, "RECORD_AUDIO denied", se);
                stopInternal(State.ERROR, "마이크 권한 없음");
            } catch (Exception e) {
                Log.e(TAG, "Mic loop error", e);
                if (active) stopInternal(State.ERROR, "마이크 오류");
            } finally {
                releaseMic();
            }
        }, "FlipCharm-Mic").start();
    }

    private void sendAudioChunk(byte[] data, int len) {
        try {
            String b64 = Base64.encodeToString(data, 0, len, Base64.NO_WRAP);
            String json = "{\"realtimeInput\":{\"mediaChunks\":[{\"mimeType\":\"audio/pcm;rate=16000\",\"data\":\""
                    + b64 + "\"}]}}";
            ws.sendText(json);
        } catch (Exception ignored) {}
    }

    private void startPlaybackLoop() {
        new Thread(() -> {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO); } catch (Exception ignored) {}
            int minBuf = AudioTrack.getMinBufferSize(
                    PLAY_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            // Generous 500ms buffer (~24,000 bytes at 24kHz 16-bit mono) eliminates network jitter crackle
            int bufSize = Math.max(minBuf * 4, 24000);
            needJitterPrebuffer = true;
            try {
                audioTrack = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(PLAY_RATE)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build())
                        .setBufferSizeInBytes(bufSize)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build();

                while (active) {
                    byte[] pcm = playQueue.take();
                    if (!active || pcm.length == 0) break;

                    if (needJitterPrebuffer) {
                        // Brief 150ms jitter cushion at start of each turn for smooth, crackle-free playback
                        try { Thread.sleep(150L); } catch (InterruptedException ignored) {}
                        if (!active) break;
                        needJitterPrebuffer = false;
                        if (audioTrack.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                            audioTrack.play();
                        }
                    } else if (audioTrack.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                        audioTrack.play();
                    }

                    // 40ms sub-slices (1920 bytes at 24kHz 16-bit) written in blocking mode for silky audio + lip-sync
                    int step = 1920;
                    for (int off = 0; off < pcm.length && active; off += step) {
                        int n = Math.min(step, pcm.length - off);
                        float aiRms = computeRmsSlice(pcm, off, n);
                        postLevels(0f, aiRms);
                        audioTrack.write(pcm, off, n, AudioTrack.WRITE_BLOCKING);
                    }
                    if (playQueue.isEmpty()) {
                        postLevels(0f, 0f);
                    }
                }
            } catch (InterruptedException ignored) {
            } catch (Exception e) {
                Log.e(TAG, "Playback error", e);
            } finally {
                releasePlayback();
            }
        }, "FlipCharm-Play").start();
    }

    public void stop() {
        stopInternal(State.IDLE, "");
    }

    private void dispatchMorningCallCue(String prompt) {
        final SimpleWebSocket targetWs = ws;
        if (targetWs == null || !targetWs.isOpen()) return;
        new Thread(() -> {
            try {
                setState(State.THINKING, "☀️ 모닝콜 시작!");
                JSONObject turn = new JSONObject()
                        .put("role", "user")
                        .put("parts", new JSONArray().put(new JSONObject().put("text", prompt)));
                JSONObject cc = new JSONObject()
                        .put("turns", new JSONArray().put(turn))
                        .put("turnComplete", true);
                targetWs.sendText(new JSONObject().put("clientContent", cc).toString());
            } catch (Exception e) {
                Log.w(TAG, "dispatchMorningCallCue warning", e);
            }
        }, "FlipCharm-MorningCue").start();
    }

    private static boolean isGoodbyePhrase(String text) {
        if (text == null) return false;
        String s = text.replace(" ", "").toLowerCase(Locale.ROOT);
        return s.contains("바이바이")
                || s.contains("잘자")
                || s.contains("그만하자")
                || s.contains("그만할게")
                || s.contains("대화종료")
                || s.contains("대화그만")
                || s.contains("이만끊")
                || s.contains("전화끊")
                || s.equals("그만")
                || s.equals("종료")
                || s.equals("뿅")
                || s.endsWith("뿅")
                || s.endsWith("뿅.")
                || s.endsWith("뿅!")
                || s.contains("byebye");
    }

    private void scheduleGracefulEndAfterPlayback() {
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!active) return;
                if (!playQueue.isEmpty() || (System.currentTimeMillis() - lastAiAudioMs < 650L)) {
                    mainHandler.postDelayed(this, 300L);
                    return;
                }
                Log.i(TAG, "Gracefully ending session after goodbye farewell");
                stopInternal(State.IDLE, "👋 다음에 또 봐요!");
                mainHandler.postDelayed(() -> {
                    if (!active) callback.onStateChanged(State.IDLE, "");
                }, 1800L);
            }
        }, 450L);
    }

    private void stopInternal(State endState, String msg) {
        flushUserTranscript();
        flushAiTranscript();
        queuedVisionJpeg = null;
        queuedVisionPrompt = null;
        pendingVisionImagePath = "";
        pendingMorningCallPrompt = null;
        pendingEndAfterTurn = false;
        mainHandler.removeCallbacks(idleCloseTask);
        mainHandler.removeCallbacks(handsFreeTimeoutChecker);
        active = false;
        setupDone = false;
        playQueue.clear();
        playQueue.offer(new byte[0]);
        if (ws != null) {
            try { ws.close(); } catch (Exception ignored) {}
            ws = null;
        }
        releaseMic();
        releasePlayback();
        postLevels(0f, 0f);
        setState(endState, msg);
    }

    private void releaseMic() {
        try {
            if (aec != null) { aec.release(); aec = null; }
        } catch (Exception ignored) {}
        try {
            if (audioRecord != null) {
                audioRecord.stop();
                audioRecord.release();
                audioRecord = null;
            }
        } catch (Exception ignored) {}
    }

    private void releasePlayback() {
        try {
            if (audioTrack != null) {
                audioTrack.pause();
                audioTrack.flush();
                audioTrack.release();
                audioTrack = null;
            }
        } catch (Exception ignored) {}
    }

    private static float computeRms(byte[] buf, int len) {
        return computeRmsSlice(buf, 0, len);
    }

    private static float computeRmsSlice(byte[] buf, int off, int len) {
        long sum = 0;
        int samples = len / 2;
        if (samples <= 0) return 0f;
        for (int i = off; i + 1 < off + len; i += 2) {
            short s = (short) ((buf[i] & 0xFF) | (buf[i + 1] << 8));
            sum += (long) s * s;
        }
        double rms = Math.sqrt((double) sum / samples) / 14000.0;
        return (float) Math.max(0.0, Math.min(1.0, rms));
    }

    private void setState(State st, String text) {
        currentState = st;
        mainHandler.post(() -> callback.onStateChanged(st, text));
    }

    private void postLevels(float user, float ai) {
        mainHandler.post(() -> callback.onAudioLevels(user, ai));
    }
}
