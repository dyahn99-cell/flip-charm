package com.dyahn.flipcover;

import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * $0 Free Hybrid Voice Engine for FlipCover AI Charm:
 * Android built-in Korean STT (SpeechRecognizer)
 * -> Auto-detected Free LLM (Gemini Flash Free / Groq Free / Built-in Offline Mini-Charm when no key)
 * -> Android/Samsung built-in Korean TTS synthesized to WAV PCM & streamed via AudioTrack
 *    for millisecond-accurate 60fps avatar lip-sync!
 */
public final class FreeHybridVoiceClient {
    private static final String TAG = "FreeHybridVoice";

    private static final class Turn {
        final String role; // "user" or "assistant"
        final String text;
        Turn(String role, String text) {
            this.role = role;
            this.text = text;
        }
    }

    private final Context ctx;
    private final GeminiLiveClient.Callback callback;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Turn> history = new ArrayList<>();

    private volatile boolean active = false;
    private volatile boolean pttMode = false;
    private volatile boolean pttHeld = false;
    private volatile boolean ttsReady = false;
    private volatile GeminiLiveClient.State currentState = GeminiLiveClient.State.IDLE;

    private SpeechRecognizer recognizer;
    private TextToSpeech tts;
    private AudioTrack audioTrack;
    private int consecutiveTimeouts = 0;
    private int utteranceCounter = 0;
    private File currentWavFile;
    private volatile byte[] pendingVisionJpeg = null;
    private volatile String pendingVisionImagePath = "";

    public void clearMemory() {
        synchronized (history) {
            history.clear();
        }
    }

    public void startPushToTalkWithImage(byte[] jpegBytes, String imagePath) {
        pendingVisionJpeg = jpegBytes;
        pendingVisionImagePath = imagePath != null ? imagePath : "";
        startPushToTalk();
    }

    public void askWithVisionImage(byte[] jpegBytes, String imagePath, String question) {
        if (jpegBytes == null || jpegBytes.length == 0) return;
        pttMode = true;
        pttHeld = false;
        active = true;
        consecutiveTimeouts = 0;
        if (tts == null) initTts();
        final String displayQ = (question != null && !question.trim().isEmpty())
                ? question.trim() : "📷 이 사진에 보이는 게 뭐야?";
        final String llmPrompt = (question != null && !question.trim().isEmpty())
                ? question.trim() : "이 사진에 보이는 것을 핵심만 자연스럽게 한국어로 1~2문장으로 설명해 줘.";
        final String imgPath = imagePath != null ? imagePath : "";
        mainHandler.post(() -> {
            destroyRecognizer();
            stopPlayback();
            if (tts != null) {
                try { tts.stop(); } catch (Exception ignored) {}
            }
            setState(GeminiLiveClient.State.THINKING, "사진 분석 중...");
            postLevels(0f, 0f);
        });
        fetchVisionReplyAsync(jpegBytes, imgPath, displayQ, llmPrompt);
    }

    public FreeHybridVoiceClient(Context ctx, GeminiLiveClient.Callback callback) {
        this.ctx = ctx.getApplicationContext();
        this.callback = callback;
        initTts();
    }

    private void initTts() {
        mainHandler.post(() -> {
            try {
                tts = new TextToSpeech(ctx, status -> {
                    if (status == TextToSpeech.SUCCESS && tts != null) {
                        int res = tts.setLanguage(Locale.KOREAN);
                        tts.setSpeechRate(1.06f);
                        tts.setPitch(1.05f);
                        ttsReady = (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED);
                        Log.i(TAG, "TTS initialized, koreanReady=" + ttsReady);
                    }
                });
            } catch (Exception e) {
                Log.e(TAG, "TTS init error", e);
            }
        });
    }

    public boolean isActive() {
        return active;
    }

    public GeminiLiveClient.State getState() {
        return currentState;
    }

    public void start() {
        if (active) return;
        pttMode = false;
        pttHeld = false;
        active = true;
        consecutiveTimeouts = 0;
        if (tts == null) initTts();
        mainHandler.post(this::beginListening);
    }

    public void startPushToTalk() {
        // Interrupt any ongoing TTS/recognition immediately and start listening while button is held
        pttMode = true;
        pttHeld = true;
        active = true;
        consecutiveTimeouts = 0;
        if (tts == null) initTts();
        mainHandler.post(() -> {
            stopPlayback();
            if (tts != null) {
                try { tts.stop(); } catch (Exception ignored) {}
            }
            beginListening();
        });
    }

    public void finishPushToTalk() {
        pttHeld = false;
        if (!active || !pttMode) return;
        mainHandler.post(() -> {
            if (recognizer != null && currentState == GeminiLiveClient.State.LISTENING) {
                try {
                    recognizer.stopListening();
                    postLevels(0f, 0f);
                    setState(GeminiLiveClient.State.THINKING, "인식 중...");
                } catch (Exception ignored) {}
            }
        });
    }

    public void stop() {
        active = false;
        pttHeld = false;
        pendingVisionJpeg = null;
        pendingVisionImagePath = "";
        mainHandler.post(() -> {
            destroyRecognizer();
            stopPlayback();
            if (tts != null) {
                try { tts.stop(); } catch (Exception ignored) {}
            }
            postLevels(0f, 0f);
            setState(GeminiLiveClient.State.IDLE, "");
        });
    }

    public void release() {
        stop();
        mainHandler.post(() -> {
            if (tts != null) {
                try { tts.shutdown(); } catch (Exception ignored) {}
                tts = null;
                ttsReady = false;
            }
        });
    }

    private void beginListening() {
        if (!active) return;
        destroyRecognizer();
        stopPlayback();

        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            setState(GeminiLiveClient.State.ERROR, "음성인식 엔진 없음");
            active = false;
            return;
        }

        setState(GeminiLiveClient.State.LISTENING, pttMode ? "누른 채 말하세요 ✦" : "듣고 있어요 ✦");
        postLevels(0f, 0f);

        recognizer = SpeechRecognizer.createSpeechRecognizer(ctx);
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle params) {
                if (active) setState(GeminiLiveClient.State.LISTENING, pttMode ? "듣는 중... (떼면 전송)" : "말씀해 주세요 ✦");
            }
            @Override public void onBeginningOfSpeech() {
                consecutiveTimeouts = 0;
            }
            @Override public void onRmsChanged(float rmsdB) {
                if (!active || currentState != GeminiLiveClient.State.LISTENING) return;
                float norm = Math.max(0f, Math.min(1f, (rmsdB + 1.5f) / 11.5f));
                postLevels(norm, 0f);
            }
            @Override public void onBufferReceived(byte[] buffer) {}
            @Override public void onEndOfSpeech() {
                if (active) {
                    postLevels(0f, 0f);
                    setState(GeminiLiveClient.State.THINKING, "생각하는 중...");
                }
            }
            @Override public void onError(int error) {
                if (!active) return;
                postLevels(0f, 0f);
                Log.w(TAG, "STT error=" + error);
                if (error == SpeechRecognizer.ERROR_NO_MATCH
                        || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                    if (pttMode) {
                        stop();
                        return;
                    }
                    consecutiveTimeouts++;
                    if (consecutiveTimeouts <= 1) {
                        setState(GeminiLiveClient.State.LISTENING, "다시 말씀해 주세요");
                        mainHandler.postDelayed(() -> {
                            if (active) beginListening();
                        }, 450L);
                    } else {
                        stop();
                    }
                } else if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    active = false;
                    setState(GeminiLiveClient.State.ERROR, "마이크 권한 필요");
                } else {
                    active = false;
                    setState(GeminiLiveClient.State.ERROR, "음성인식 오류 (" + error + ")");
                }
            }
            @Override public void onResults(Bundle results) {
                if (!active) return;
                ArrayList<String> list = results != null
                        ? results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) : null;
                String heard = (list != null && !list.isEmpty()) ? list.get(0).trim() : "";
                if (heard.isEmpty()) {
                    if (pttMode) {
                        stop();
                    } else {
                        mainHandler.postDelayed(() -> {
                            if (active) beginListening();
                        }, 350L);
                    }
                    return;
                }
                Log.i(TAG, "STT heard: " + heard);
                postLevels(0f, 0f);
                setState(GeminiLiveClient.State.LISTENING, heard);
                setState(GeminiLiveClient.State.THINKING, "생각하는 중...");
                fetchReplyAsync(heard);
            }
            @Override public void onPartialResults(Bundle partialResults) {
                if (!active) return;
                ArrayList<String> list = partialResults != null
                        ? partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) : null;
                if (list != null && !list.isEmpty() && !list.get(0).trim().isEmpty()) {
                    String snippet = list.get(0).trim();
                    if (snippet.length() > 38) snippet = "…" + snippet.substring(snippet.length() - 37);
                    setState(GeminiLiveClient.State.LISTENING, snippet);
                }
            }
            @Override public void onEvent(int eventType, Bundle params) {}
        });

        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR");
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ko-KR");
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        intent.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.getPackageName());
        recognizer.startListening(intent);
    }

    private void destroyRecognizer() {
        if (recognizer != null) {
            try { recognizer.cancel(); } catch (Exception ignored) {}
            try { recognizer.destroy(); } catch (Exception ignored) {}
            recognizer = null;
        }
    }

    private void fetchReplyAsync(String userText) {
        final byte[] attachedJpeg = pendingVisionJpeg;
        final String attachedPath = pendingVisionImagePath;
        pendingVisionJpeg = null;
        pendingVisionImagePath = "";
        if (attachedJpeg != null && attachedJpeg.length > 0) {
            fetchVisionReplyAsync(attachedJpeg, attachedPath, userText, userText);
            return;
        }
        new Thread(() -> {
            int mode = WidgetStore.getVoiceMode(ctx);
            String geminiKey = WidgetStore.getGeminiApiKey(ctx).trim();
            String groqKey = WidgetStore.getGroqApiKey(ctx).trim();
            String engineTag;
            if (mode == WidgetStore.VOICE_MODE_GROQ_HYBRID) {
                engineTag = "Groq";
            } else if (!geminiKey.isEmpty() && !geminiKey.startsWith("gsk_")) {
                engineTag = "Gemini 무료";
            } else if (!groqKey.isEmpty()) {
                engineTag = "Groq";
            } else {
                engineTag = "오프라인";
            }
            ChatHistoryStore.addMessage(ctx, ChatHistoryStore.ROLE_USER, userText, "", engineTag);

            // Real device action check (Alarms / Timers / Calendar / KakaoTalk / Music / Notes / Memory)
            String toolReply = tryHandleLocalCompanionTools(userText);
            if (toolReply != null) {
                if (!active) return;
                synchronized (history) {
                    history.add(new Turn("user", userText));
                    history.add(new Turn("assistant", toolReply));
                    while (history.size() > 10) history.remove(0);
                }
                CharmMemoryStore.addXp(ctx, 10);
                ChatHistoryStore.addMessage(ctx, ChatHistoryStore.ROLE_ASSISTANT, toolReply, "", "스마트 도구");
                speakWithLipSync(toolReply);
                return;
            }

            String reply;
            try {
                if (mode == WidgetStore.VOICE_MODE_GROQ_HYBRID) {
                    if (!groqKey.isEmpty()) {
                        reply = callGroqFreeApi(groqKey, userText);
                    } else if (geminiKey.startsWith("gsk_")) {
                        reply = callGroqFreeApi(geminiKey, userText);
                    } else {
                        reply = "Groq API 키를 설정에 입력해 주세요!";
                    }
                } else {
                    if (!geminiKey.isEmpty() && !geminiKey.startsWith("gsk_")) {
                        reply = callGeminiFreeRestApi(geminiKey, userText);
                    } else if (!groqKey.isEmpty()) {
                        reply = callGroqFreeApi(groqKey, userText);
                    } else {
                        reply = generateOfflineReply(userText);
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "LLM call failed", e);
                String m = e.getMessage() != null ? e.getMessage() : "";
                if (m.contains("401") || m.contains("invalid_api_key")) {
                    reply = "API 키가 올바르지 않아요. AI 두뇌 탭에서 키를 다시 확인해 주세요.";
                } else if (m.contains("429") || m.contains("rate_limit")) {
                    reply = "무료 요청 한도를 잠깐 넘겼어요. 잠시 뒤에 다시 말해 주세요.";
                } else {
                    reply = "잠깐 연결이 불안정해요. 선택한 모델이나 API 키를 확인해 주세요.";
                }
            }

            if (!active) return;

            synchronized (history) {
                history.add(new Turn("user", userText));
                history.add(new Turn("assistant", reply));
                while (history.size() > 10) {
                    history.remove(0);
                }
            }
            ChatHistoryStore.addMessage(ctx, ChatHistoryStore.ROLE_ASSISTANT, reply, "", engineTag);
            CharmMemoryStore.addXp(ctx, 10);
            speakWithLipSync(reply);
        }, "FlipCharm-LLM").start();
    }

    private String tryHandleLocalCompanionTools(String userText) {
        String alarmRes = CharmAlarmTools.tryHandleKoreanVoiceCommand(ctx, userText);
        if (alarmRes != null) return alarmRes;

        String t = userText.trim();
        // Music controls
        if (t.contains("다음 곡") || t.contains("다음곡") || t.contains("노래 넘겨")) {
            return CharmNotificationService.controlMedia("next");
        }
        if (t.contains("이전 곡") || t.contains("이전곡")) {
            return CharmNotificationService.controlMedia("previous");
        }
        if ((t.contains("노래") || t.contains("음악")) && (t.contains("멈춰") || t.contains("정지") || t.contains("꺼"))) {
            return CharmNotificationService.controlMedia("pause");
        }
        if ((t.contains("노래") || t.contains("음악")) && (t.contains("틀어") || t.contains("재생"))) {
            return CharmNotificationService.controlMedia("play");
        }
        // MacBook Antigravity Agent Bridge
        if (t.contains("맥북") && (t.contains("끝났") || t.contains("상태") || t.contains("결과"))) {
            return CharmMacBridge.checkStatus(ctx);
        }
        if ((t.contains("맥북") || t.contains("안티그래비티")) && t.contains("메모")) {
            String note = t.replaceAll("(맥북에|맥북|안티그래비티|메모해\\s*줘|메모해|저장해\\s*줘|저장해|남겨\\s*줘)", "").trim();
            if (!note.isEmpty()) {
                CharmMemoryStore.addNote(ctx, note);
                return CharmMacBridge.syncMemo(ctx, note);
            }
        }
        if (t.contains("맥북한테") || t.contains("안티그래비티한테") || t.contains("맥북에서")) {
            setState(GeminiLiveClient.State.THINKING, "🖥 MAC 에이전트 작업 중...");
            return CharmMacBridge.askAntigravity(ctx, t);
        }
        // Exact live time/date
        if (t.contains("몇 시") || t.contains("몇시") || t.contains("지금 시간") || t.contains("현재 시간")
                || t.contains("오늘 며칠") || t.contains("무슨 요일")) {
            return "지금은 "
                    + new SimpleDateFormat("M월 d일 EEEE a h시 m분", Locale.KOREAN).format(new Date())
                    + "이에요.";
        }
        // Real-time weather for any Korean/global region
        if (t.contains("날씨")) {
            int offset = t.contains("모레") ? 2 : (t.contains("내일") ? 1 : 0);
            String loc = t.replaceAll("(오늘|내일|모레|지금|현재|날씨|어때|어때요|어떻|알려줘|알려\\s*줘|좀|궁금해|어디|의|은|는|이|가|\\?|\\.|!)", " ")
                    .replaceAll("\\s+", " ")
                    .trim();
            if (loc.isEmpty()) loc = "서울";
            return CharmWeatherTools.getWeather(loc, offset);
        }
        // Calendar briefing
        if (t.contains("일정") || t.contains("스케줄")) {
            if (t.contains("내일")) return CharmCalendarTools.getScheduleForDayOffset(ctx, 1);
            if (t.contains("모레")) return CharmCalendarTools.getScheduleForDayOffset(ctx, 2);
            if (t.contains("오늘") || t.contains("뭐") || t.contains("알려")) {
                return CharmCalendarTools.getScheduleForDayOffset(ctx, 0);
            }
        }
        // KakaoTalk / SMS read & reply
        if ((t.contains("카톡") || t.contains("문자") || t.contains("메시지"))
                && (t.contains("읽어") || t.contains("왔") || t.contains("뭐"))) {
            return CharmNotificationService.getLatestMessageSummary();
        }
        if ((t.contains("답장") || t.contains("보내줘")) && t.contains("라고")) {
            int idx = t.indexOf("라고");
            String body = t.substring(0, idx).replaceAll("^(카톡|문자|답장|응|어)\\s*", "").trim();
            if (!body.isEmpty()) {
                return CharmNotificationService.replyToLatestMessage(ctx, body);
            }
        }
        // Voice notes
        if (t.contains("메모") && (t.contains("읽어") || t.contains("보여") || t.contains("뭐"))) {
            return CharmMemoryStore.getNotesSummaryForVoice(ctx);
        }
        if (t.contains("메모해") || t.contains("적어줘") || t.contains("적어 줘")) {
            String note = t.replaceAll("(메모해\\s*줘|메모해|적어\\s*줘)", "").trim();
            if (!note.isEmpty()) return CharmMemoryStore.addNote(ctx, note);
        }
        // Long-term memory
        if (t.contains("기억해") && t.length() > 6) {
            String fact = t.replaceAll("(기억해\\s*줘|기억해\\s*둬|기억해)", "").trim();
            if (!fact.isEmpty()) return CharmMemoryStore.addMemory(ctx, fact);
        }
        return null;
    }

    private void fetchVisionReplyAsync(byte[] jpegBytes, String imagePath, String displayUserText, String llmPrompt) {
        new Thread(() -> {
            ChatHistoryStore.addMessage(ctx, ChatHistoryStore.ROLE_USER, displayUserText, imagePath, "AI 비전");
            String geminiKey = WidgetStore.getGeminiApiKey(ctx).trim();
            String groqKey = WidgetStore.getGroqApiKey(ctx).trim();
            String reply;
            try {
                if (!geminiKey.isEmpty() && !geminiKey.startsWith("gsk_")) {
                    reply = callGeminiVisionApi(geminiKey, jpegBytes, llmPrompt);
                } else if (!groqKey.isEmpty()) {
                    reply = callGroqVisionApi(groqKey, jpegBytes, llmPrompt);
                } else {
                    reply = "AI 비전 카메라를 쓰려면 설정에서 무료 Gemini API 키를 입력해 주세요.";
                }
            } catch (Exception e) {
                Log.e(TAG, "Vision LLM call failed", e);
                reply = "사진을 분석하는 중 잠깐 연결이 끊겼어요. 다시 찍어 보시겠어요?";
            }
            if (!active) return;
            synchronized (history) {
                history.add(new Turn("user", "[사진 첨부] " + displayUserText));
                history.add(new Turn("assistant", reply));
                while (history.size() > 10) {
                    history.remove(0);
                }
            }
            ChatHistoryStore.addMessage(ctx, ChatHistoryStore.ROLE_ASSISTANT, reply, "", "AI 비전");
            speakWithLipSync(reply);
        }, "FlipCharm-VisionLLM").start();
    }

    private String callGeminiVisionApi(String apiKey, byte[] jpegBytes, String prompt) throws Exception {
        String selected = WidgetStore.getGeminiTextModel(ctx);
        String[] models = new String[]{selected, "gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash"};
        String b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP);
        boolean useSearch = WidgetStore.isWebSearchEnabled(ctx);
        Exception lastErr = null;
        for (String model : models) {
            try {
                return invokeGeminiVision(apiKey, model, b64, prompt, useSearch);
            } catch (Exception e) {
                Log.w(TAG, "Gemini Vision " + model + " failed: " + e.getMessage());
                if (useSearch) {
                    try {
                        return invokeGeminiVision(apiKey, model, b64, prompt, false);
                    } catch (Exception e2) {
                        lastErr = e2;
                    }
                } else {
                    lastErr = e;
                }
            }
        }
        throw lastErr != null ? lastErr : new Exception("Empty Gemini Vision response");
    }

    private String invokeGeminiVision(String apiKey, String model, String jpegB64, String prompt, boolean withSearch) throws Exception {
        String urlStr = "https://generativelanguage.googleapis.com/v1beta/models/"
                + model + ":generateContent?key=" + apiKey;
        JSONObject body = new JSONObject();
        JSONObject sysPart = new JSONObject().put("text", buildRuntimeSystemPrompt());
        body.put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(sysPart)));

        JSONArray userParts = new JSONArray();
        userParts.put(new JSONObject().put("inlineData", new JSONObject()
                .put("mimeType", "image/jpeg")
                .put("data", jpegB64)));
        userParts.put(new JSONObject().put("text", prompt));

        JSONArray contents = new JSONArray();
        contents.put(new JSONObject().put("role", "user").put("parts", userParts));
        body.put("contents", contents);

        if (withSearch) {
            body.put("tools", new JSONArray().put(new JSONObject().put("google_search", new JSONObject())));
        }
        body.put("generationConfig", new JSONObject()
                .put("maxOutputTokens", 512)
                .put("temperature", 0.6));

        String respStr = httpPostJson(urlStr, body.toString(), null);
        JSONObject resp = new JSONObject(respStr);
        JSONArray cands = resp.optJSONArray("candidates");
        if (cands != null && cands.length() > 0) {
            JSONObject content = cands.getJSONObject(0).optJSONObject("content");
            JSONArray parts = content != null ? content.optJSONArray("parts") : null;
            if (parts != null) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < parts.length(); i++) {
                    String t = parts.getJSONObject(i).optString("text", "").trim();
                    if (!t.isEmpty()) {
                        if (sb.length() > 0) sb.append(' ');
                        sb.append(t);
                    }
                }
                if (sb.length() > 0) return sb.toString();
            }
        }
        throw new Exception("Empty Gemini Vision response");
    }

    private String callGroqVisionApi(String apiKey, byte[] jpegBytes, String prompt) throws Exception {
        String b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP);
        JSONArray contentArr = new JSONArray();
        contentArr.put(new JSONObject().put("type", "text").put("text", prompt));
        contentArr.put(new JSONObject().put("type", "image_url")
                .put("image_url", new JSONObject().put("url", "data:image/jpeg;base64," + b64)));

        JSONArray messages = new JSONArray();
        messages.put(new JSONObject().put("role", "system").put("content", buildRuntimeSystemPrompt()));
        messages.put(new JSONObject().put("role", "user").put("content", contentArr));

        JSONObject body = new JSONObject()
                .put("model", "meta-llama/llama-4-scout-17b-16e-instruct")
                .put("messages", messages)
                .put("max_completion_tokens", 512)
                .put("temperature", 0.6);

        String respStr = httpPostJson("https://api.groq.com/openai/v1/chat/completions", body.toString(), "Bearer " + apiKey);
        JSONObject resp = new JSONObject(respStr);
        JSONArray choices = resp.optJSONArray("choices");
        if (choices != null && choices.length() > 0) {
            JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
            if (msg != null) {
                String text = msg.optString("content", "").trim();
                if (!text.isEmpty()) return text;
            }
        }
        throw new Exception("Empty Groq Vision response");
    }

    private String buildRuntimeSystemPrompt() {
        String nowStr = new SimpleDateFormat("yyyy년 M월 d일 EEEE a h시 m분", Locale.KOREAN).format(new Date());
        BatteryManager bm = ctx.getSystemService(BatteryManager.class);
        int pct = bm != null ? bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) : -1;
        String memBlock = CharmMemoryStore.buildMemoryPromptBlock(ctx);
        String extra = memBlock + " [현재 시각: " + nowStr + (pct >= 0 ? (", 배터리: " + pct + "%") : "") + ". 이모지나 괄호 지문 없이 자연스러운 한국어 구어체로 1~2문장만 답해.]";
        return WidgetStore.getSystemPrompt(ctx) + extra;
    }

    private String callGeminiFreeRestApi(String apiKey, String userText) throws Exception {
        String selected = WidgetStore.getGeminiTextModel(ctx);
        String[] models = new String[]{selected, "gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash"};
        boolean useSearch = WidgetStore.isWebSearchEnabled(ctx);
        Exception lastErr = null;
        for (String model : models) {
            try {
                return invokeGeminiRest(apiKey, model, userText, useSearch);
            } catch (Exception e) {
                Log.w(TAG, "Gemini model " + model + " (search=" + useSearch + ") failed: " + e.getMessage());
                if (useSearch) {
                    try {
                        return invokeGeminiRest(apiKey, model, userText, false);
                    } catch (Exception e2) {
                        lastErr = e2;
                    }
                } else {
                    lastErr = e;
                }
            }
        }
        throw lastErr != null ? lastErr : new Exception("Empty Gemini response");
    }

    private String invokeGeminiRest(String apiKey, String model, String userText, boolean withSearch) throws Exception {
        String urlStr = "https://generativelanguage.googleapis.com/v1beta/models/"
                + model + ":generateContent?key=" + apiKey;
        JSONObject body = new JSONObject();

        JSONObject sysPart = new JSONObject().put("text", buildRuntimeSystemPrompt());
        body.put("systemInstruction", new JSONObject()
                .put("parts", new JSONArray().put(sysPart)));

        JSONArray contents = new JSONArray();
        synchronized (history) {
            for (Turn t : history) {
                contents.put(new JSONObject()
                        .put("role", "assistant".equals(t.role) ? "model" : "user")
                        .put("parts", new JSONArray().put(new JSONObject().put("text", t.text))));
            }
        }
        contents.put(new JSONObject()
                .put("role", "user")
                .put("parts", new JSONArray().put(new JSONObject().put("text", userText))));
        body.put("contents", contents);

        if (withSearch) {
            body.put("tools", new JSONArray().put(new JSONObject().put("google_search", new JSONObject())));
        }

        body.put("generationConfig", new JSONObject()
                .put("maxOutputTokens", 512)
                .put("temperature", 0.7));

        String respStr = httpPostJson(urlStr, body.toString(), null);
        JSONObject resp = new JSONObject(respStr);
        JSONArray cands = resp.optJSONArray("candidates");
        if (cands != null && cands.length() > 0) {
            JSONObject content = cands.getJSONObject(0).optJSONObject("content");
            JSONArray parts = content != null ? content.optJSONArray("parts") : null;
            if (parts != null) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < parts.length(); i++) {
                    String t = parts.getJSONObject(i).optString("text", "").trim();
                    if (!t.isEmpty()) {
                        if (sb.length() > 0) sb.append(' ');
                        sb.append(t);
                    }
                }
                if (sb.length() > 0) return sb.toString();
            }
        }
        throw new Exception("Empty Gemini response");
    }

    public static List<String> fetchAvailableGroqModels(String apiKey) throws Exception {
        List<String> chatModels = new ArrayList<>();
        HttpURLConnection conn = (HttpURLConnection) new URL("https://api.groq.com/openai/v1/models").openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("Authorization", "Bearer " + apiKey);
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
        }
        conn.disconnect();
        if (code < 200 || code >= 300) {
            throw new Exception("Groq /models HTTP " + code + ": " + sb);
        }
        JSONObject obj = new JSONObject(sb.toString());
        JSONArray data = obj.optJSONArray("data");
        if (data != null) {
            for (int i = 0; i < data.length(); i++) {
                String id = data.getJSONObject(i).optString("id", "");
                String low = id.toLowerCase(Locale.ROOT);
                if (id.isEmpty()
                        || low.contains("whisper")
                        || low.contains("guard")
                        || low.contains("tts")
                        || low.contains("playai")
                        || low.contains("orpheus")
                        || low.contains("safeguard")
                        || low.contains("embed")) {
                    continue;
                }
                chatModels.add(id);
            }
        }
        return chatModels;
    }

    private String callGroqFreeApi(String apiKey, String userText) throws Exception {
        String selectedModel = WidgetStore.getGroqModel(ctx);
        try {
            return invokeGroqChat(apiKey, selectedModel, userText);
        } catch (Exception firstErr) {
            String msg = firstErr.getMessage() != null ? firstErr.getMessage() : "";
            if (msg.contains("404") || msg.contains("model_not_found") || msg.contains("decommissioned")) {
                Log.w(TAG, "Groq model " + selectedModel + " unavailable, discovering live models...");
                List<String> liveModels = fetchAvailableGroqModels(apiKey);
                if (!liveModels.isEmpty()) {
                    // Prefer fast/capable chat models
                    String picked = liveModels.get(0);
                    for (String m : liveModels) {
                        String l = m.toLowerCase(Locale.ROOT);
                        if (l.contains("gpt-oss-20b") || l.contains("qwen") || l.contains("llama-4") || l.contains("llama-3.3")) {
                            picked = m;
                            break;
                        }
                    }
                    Log.i(TAG, "Auto-selected active Groq model: " + picked);
                    WidgetStore.setGroqModel(ctx, picked);
                    return invokeGroqChat(apiKey, picked, userText);
                }
            }
            throw firstErr;
        }
    }

    private String invokeGroqChat(String apiKey, String modelId, String userText) throws Exception {
        try {
            return invokeGroqChatOnce(apiKey, modelId, userText, true);
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : "";
            if (msg.contains("400") && msg.contains("reasoning")) {
                Log.w(TAG, "Retrying Groq without reasoning_effort for " + modelId);
                return invokeGroqChatOnce(apiKey, modelId, userText, false);
            }
            throw e;
        }
    }

    private String invokeGroqChatOnce(String apiKey, String modelId, String userText, boolean withReasoningHint) throws Exception {
        String urlStr = "https://api.groq.com/openai/v1/chat/completions";
        JSONArray messages = new JSONArray();
        messages.put(new JSONObject().put("role", "system").put("content", buildRuntimeSystemPrompt()));
        synchronized (history) {
            for (Turn t : history) {
                messages.put(new JSONObject().put("role", t.role).put("content", t.text));
            }
        }
        messages.put(new JSONObject().put("role", "user").put("content", userText));

        JSONObject body = new JSONObject()
                .put("model", modelId)
                .put("messages", messages)
                .put("max_completion_tokens", 1024)
                .put("temperature", 0.7);
        if (withReasoningHint) {
            String lowModel = modelId.toLowerCase(Locale.ROOT);
            if (lowModel.contains("gpt-oss")) {
                body.put("reasoning_effort", "low");
            } else if (lowModel.contains("qwen")) {
                body.put("reasoning_effort", "none");
            }
        }

        String respStr = httpPostJson(urlStr, body.toString(), "Bearer " + apiKey);
        JSONObject resp = new JSONObject(respStr);
        JSONArray choices = resp.optJSONArray("choices");
        if (choices != null && choices.length() > 0) {
            JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
            if (msg != null) {
                String text = msg.optString("content", "").trim();
                text = text.replaceAll("(?s)<think>.*?</think>", "").trim();
                if (!text.isEmpty()) return text;
            }
        }
        Log.w(TAG, "Groq raw response had empty content: " + respStr.substring(0, Math.min(respStr.length(), 300)));
        throw new Exception("Empty Groq response");
    }

    private String httpPostJson(String urlStr, String jsonBody, String authHeader) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        if (authHeader != null) {
            conn.setRequestProperty("Authorization", authHeader);
        }
        try (OutputStream os = conn.getOutputStream()) {
            os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
        }
        conn.disconnect();
        if (code < 200 || code >= 300) {
            throw new Exception("HTTP " + code + ": " + sb);
        }
        return sb.toString();
    }

    private String generateOfflineReply(String heard) {
        String s = heard.toLowerCase(Locale.ROOT);
        if (s.contains("안녕") || s.contains("하이") || s.contains("반가")) {
            return "안녕하세요! 플립 커버에 살고 있는 AI 참이에요. 오늘 기분은 어때요?";
        }
        if (s.contains("몇 시") || s.contains("시간")) {
            String t = new SimpleDateFormat("a h시 m분", Locale.KOREAN).format(new Date());
            return "지금은 " + t + "이에요.";
        }
        if (s.contains("며칠") || s.contains("날짜") || s.contains("요일")) {
            String d = new SimpleDateFormat("M월 d일 EEEE", Locale.KOREAN).format(new Date());
            return "오늘은 " + d + "이에요.";
        }
        if (s.contains("배터리") || s.contains("충전")) {
            BatteryManager bm = ctx.getSystemService(BatteryManager.class);
            int pct = bm != null ? bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) : -1;
            return pct >= 0 ? ("현재 배터리는 " + pct + "퍼센트 남아 있어요.") : "배터리 상태를 확인하고 있어요.";
        }
        if (s.contains("이름") || s.contains("누구")) {
            return "저는 당신의 갤럭시 플립 커버 화면에 사는 AI 참이에요!";
        }
        if (s.contains("힘들") || s.contains("피곤") || s.contains("지쳐")) {
            return "오늘 정말 고생 많았어요. 잠깐 숨 돌리고 따뜻한 물 한 잔 어때요?";
        }
        if (s.contains("고마") || s.contains("감사") || s.contains("귀여")) {
            return "헤헤, 그렇게 말해 주니 기분이 정말 좋아졌어요!";
        }
        if (s.contains("그만") || s.contains("종료") || s.contains("잘 자")) {
            mainHandler.postDelayed(this::stop, 2600L);
            return "네, 언제든 다시 불러 주세요. 좋은 하루 보내세요!";
        }
        return "방금 '" + heard + "'라고 하셨네요! 설정에 무료 제미나이나 그록 키를 넣으면 어떤 질문이든 똑똑하게 대답해 드릴 수 있어요.";
    }

    private static String cleanForSpeech(String raw) {
        if (raw == null) return "";
        // Remove <think> blocks, bracketed stage directions, markdown, and ALL emojis/symbols
        String s = raw.replaceAll("(?s)<think>.*?</think>", " ")
                .replaceAll("\\([^)]*\\)", " ")
                .replaceAll("\\*[^*]*\\*", " ")
                .replaceAll("[*#_`~\\[\\]✦♥♡★☆♪♫]", " ");
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            int charCount = Character.charCount(cp);
            int type = Character.getType(cp);
            // Skip emojis (supplementary plane symbols, misc symbols, dingbats, variation selectors, ZWJ)
            if (cp > 0xFFFF
                    || type == Character.OTHER_SYMBOL
                    || cp == 0xFE0F
                    || cp == 0x200D) {
                out.append(' ');
            } else {
                out.appendCodePoint(cp);
            }
            i += charCount;
        }
        return out.toString().replaceAll("\\s+", " ").trim();
    }

    private void speakWithLipSync(String rawText) {
        if (!active) return;
        String clean = cleanForSpeech(rawText);
        if (clean.isEmpty()) {
            mainHandler.post(this::beginListening);
            return;
        }

        if (tts == null || !ttsReady) {
            setState(GeminiLiveClient.State.SPEAKING, "말하는 중...");
            mainHandler.postDelayed(() -> {
                if (active) beginListening();
            }, 1500L);
            return;
        }

        final String uid = "charm_utt_" + (++utteranceCounter);
        final File wav = new File(ctx.getCacheDir(), uid + ".wav");
        currentWavFile = wav;

        mainHandler.post(() -> {
            if (!active || tts == null) return;
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String utteranceId) {}

                @Override public void onDone(String utteranceId) {
                    if (!active || !uid.equals(utteranceId)) return;
                    if (wav.exists() && wav.length() > 64) {
                        playWavWithLipSync(wav, clean);
                    } else {
                        fallbackDirectSpeak(clean);
                    }
                }

                @Override public void onError(String utteranceId) {
                    if (!active) return;
                    fallbackDirectSpeak(clean);
                }
            });

            int res = tts.synthesizeToFile(clean, new Bundle(), wav, uid);
            if (res != TextToSpeech.SUCCESS) {
                fallbackDirectSpeak(clean);
            }
        });
    }

    private void playWavWithLipSync(File wavFile, String spokenText) {
        new Thread(() -> {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO); } catch (Exception ignored) {}
            String caption = (spokenText != null && !spokenText.isEmpty()) ? spokenText : "말하는 중...";
            setState(GeminiLiveClient.State.SPEAKING, caption);
            try (FileInputStream fis = new FileInputStream(wavFile)) {
                byte[] all = new byte[(int) wavFile.length()];
                int off = 0;
                while (off < all.length) {
                    int n = fis.read(all, off, all.length - off);
                    if (n < 0) break;
                    off += n;
                }

                // Parse standard RIFF/WAVE header to locate "fmt " and "data" chunks cleanly
                int sampleRate = 24000;
                int channels = 1;
                int dataStart = 44;
                int dataLen = Math.max(0, all.length - 44);
                if (all.length > 44 && all[0] == 'R' && all[1] == 'I' && all[2] == 'F' && all[3] == 'F') {
                    int pos = 12;
                    while (pos + 8 <= all.length) {
                        String id = new String(all, pos, 4, StandardCharsets.US_ASCII);
                        int size = leInt(all, pos + 4);
                        if ("fmt ".equals(id) && pos + 24 <= all.length) {
                            channels = leShort(all, pos + 10);
                            sampleRate = leInt(all, pos + 12);
                        } else if ("data".equals(id)) {
                            dataStart = pos + 8;
                            dataLen = Math.min(size, all.length - dataStart);
                            break;
                        }
                        if (size < 0) break;
                        pos += 8 + size + (size & 1);
                    }
                }

                int channelMask = (channels == 2)
                        ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO;
                int minBuf = AudioTrack.getMinBufferSize(sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT);
                int bufSize = Math.max(minBuf * 4, 24000);

                audioTrack = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sampleRate)
                                .setChannelMask(channelMask)
                                .build())
                        .setBufferSizeInBytes(bufSize)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build();

                // 40ms slices for silky audio & 60fps mouth lip-sync; prefill first slice before play()!
                int bytesPerFrame = 2 * Math.max(1, channels);
                int sliceBytes = Math.max(bytesPerFrame * 64, ((sampleRate * 40) / 1000) * bytesPerFrame);

                int end = dataStart + dataLen;
                boolean started = false;
                for (int p = dataStart; p < end && active && audioTrack != null; p += sliceBytes) {
                    int n = Math.min(sliceBytes, end - p);
                    float rms = computeRms(all, p, n);
                    postLevels(0f, rms);
                    audioTrack.write(all, p, n, AudioTrack.WRITE_BLOCKING);
                    if (!started) {
                        audioTrack.play();
                        started = true;
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "WAV lip-sync playback failed", e);
            } finally {
                stopPlayback();
                postLevels(0f, 0f);
                try { wavFile.delete(); } catch (Exception ignored) {}
                if (active) {
                    if (pttMode) {
                        // In Push-to-Talk mode, return cleanly to quiet IDLE after AI finishes speaking!
                        stop();
                    } else {
                        mainHandler.postDelayed(() -> {
                            if (active) beginListening();
                        }, 320L);
                    }
                }
            }
        }, "FlipCharm-TTSPlay").start();
    }

    private void fallbackDirectSpeak(String text) {
        mainHandler.post(() -> {
            if (!active || tts == null) return;
            setState(GeminiLiveClient.State.SPEAKING, (text != null && !text.isEmpty()) ? text : "말하는 중...");
            String uid = "charm_direct_" + (++utteranceCounter);
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) {
                    postLevels(0f, 0.55f);
                }
                @Override public void onDone(String id) {
                    postLevels(0f, 0f);
                    if (active) {
                        if (pttMode) stop();
                        else mainHandler.postDelayed(() -> { if (active) beginListening(); }, 320L);
                    }
                }
                @Override public void onError(String id) {
                    postLevels(0f, 0f);
                    if (active) {
                        if (pttMode) stop();
                        else mainHandler.postDelayed(() -> { if (active) beginListening(); }, 400L);
                    }
                }
            });
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, uid);
        });
    }

    private void stopPlayback() {
        if (audioTrack != null) {
            try {
                audioTrack.pause();
                audioTrack.flush();
                audioTrack.release();
            } catch (Exception ignored) {}
            audioTrack = null;
        }
        if (currentWavFile != null) {
            try { currentWavFile.delete(); } catch (Exception ignored) {}
        }
    }

    private static int leShort(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8);
    }

    private static int leInt(byte[] b, int o) {
        return (b[o] & 0xFF)
                | ((b[o + 1] & 0xFF) << 8)
                | ((b[o + 2] & 0xFF) << 16)
                | ((b[o + 3] & 0xFF) << 24);
    }

    private static float computeRms(byte[] buf, int off, int len) {
        long sum = 0;
        int samples = len / 2;
        if (samples <= 0) return 0f;
        for (int i = off; i + 1 < off + len; i += 2) {
            short s = (short) ((buf[i] & 0xFF) | (buf[i + 1] << 8));
            sum += (long) s * s;
        }
        double rms = Math.sqrt((double) sum / samples) / 11500.0;
        return (float) Math.max(0.0, Math.min(1.0, rms));
    }

    private void setState(GeminiLiveClient.State st, String text) {
        currentState = st;
        mainHandler.post(() -> callback.onStateChanged(st, text));
    }

    private void postLevels(float user, float ai) {
        mainHandler.post(() -> callback.onAudioLevels(user, ai));
    }
}
