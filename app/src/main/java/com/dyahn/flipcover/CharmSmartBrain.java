package com.dyahn.flipcover;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Multi-Model Specialist Brain delegated by Gemini Live via `ask_smart_brain`:
 *  - mode="search": Gemini 2.5 Flash + official Google Search Grounding (news, stocks, local facts, latest info)
 *  - mode="deep"  : Groq high-reasoning model (e.g. openai/gpt-oss-120b) if Groq key is set, else Gemini 2.5 Flash
 */
public final class CharmSmartBrain {
    private static final String TAG = "CharmSmartBrain";

    public static String ask(Context ctx, String question, String mode) {
        if (question == null || question.trim().isEmpty()) {
            return "질문 내용이 비어 있습니다.";
        }
        String q = question.trim();
        boolean preferDeep = "deep".equalsIgnoreCase(mode);
        String groqKey = WidgetStore.getGroqApiKey(ctx).trim();
        String geminiKey = WidgetStore.getGeminiApiKey(ctx).trim();

        if (preferDeep && !groqKey.isEmpty()) {
            String groqAns = callGroq(ctx, groqKey, q);
            if (groqAns != null && !groqAns.isEmpty()) return groqAns;
        }
        if (!geminiKey.isEmpty()) {
            String gemAns = callGeminiFlashGrounded(ctx, geminiKey, q, !preferDeep);
            if (gemAns != null && !gemAns.isEmpty()) return gemAns;
        }
        if (!groqKey.isEmpty()) {
            String groqAns = callGroq(ctx, groqKey, q);
            if (groqAns != null && !groqAns.isEmpty()) return groqAns;
        }
        return "추가 브레인 호출에 실패했습니다. API 키나 네트워크 상태를 확인해 주세요.";
    }

    private static String callGeminiFlashGrounded(Context ctx, String apiKey, String question, boolean useSearch) {
        HttpURLConnection conn = null;
        try {
            String model = WidgetStore.getGeminiTextModel(ctx).trim();
            if (model.isEmpty()) model = "gemini-2.5-flash";
            String urlStr = "https://generativelanguage.googleapis.com/v1beta/models/"
                    + model + ":generateContent?key=" + apiKey;

            JSONObject body = new JSONObject();
            JSONObject sys = new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text",
                    "너는 실시간 음성 AI를 보조하는 초정확 리서치 브레인이야. "
                            + "마크다운, 이모지, 불릿 기호 없이 자연스러운 한국어 2~3문장으로 핵심 사실과 수치를 정확히 정리해 줘.")));
            body.put("system_instruction", sys);
            body.put("contents", new JSONArray().put(new JSONObject()
                    .put("role", "user")
                    .put("parts", new JSONArray().put(new JSONObject().put("text", question)))));
            if (useSearch) {
                body.put("tools", new JSONArray().put(new JSONObject().put("google_search", new JSONObject())));
            }

            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");

            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                Log.w(TAG, "Gemini Flash HTTP " + code);
                return null;
            }
            String resp = readAll(conn);
            JSONObject root = new JSONObject(resp);
            JSONArray cands = root.optJSONArray("candidates");
            if (cands == null || cands.length() == 0) return null;
            JSONObject content = cands.getJSONObject(0).optJSONObject("content");
            if (content == null) return null;
            JSONArray parts = content.optJSONArray("parts");
            if (parts == null) return null;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                String t = parts.getJSONObject(i).optString("text", "");
                if (!t.isEmpty()) sb.append(t);
            }
            return sb.toString().trim();
        } catch (Exception e) {
            Log.e(TAG, "callGeminiFlashGrounded error", e);
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String callGroq(Context ctx, String apiKey, String question) {
        HttpURLConnection conn = null;
        try {
            String model = WidgetStore.getGroqModel(ctx).trim();
            if (model.isEmpty()) model = "openai/gpt-oss-120b";

            JSONObject body = new JSONObject();
            body.put("model", model);
            body.put("temperature", 0.4);
            body.put("max_tokens", 320);
            JSONArray msgs = new JSONArray();
            msgs.put(new JSONObject().put("role", "system").put("content",
                    "너는 실시간 음성 AI를 보조하는 초고성능 추론 브레인이야. "
                            + "마크다운, 이모지, 기호 없이 자연스러운 한국어 2~3문장으로 핵심만 정확히 답해 줘."));
            msgs.put(new JSONObject().put("role", "user").put("content", question));
            body.put("messages", msgs);

            conn = (HttpURLConnection) new URL("https://api.groq.com/openai/v1/chat/completions").openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("Authorization", "Bearer " + apiKey);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                Log.w(TAG, "Groq HTTP " + code);
                return null;
            }
            String resp = readAll(conn);
            JSONObject root = new JSONObject(resp);
            JSONArray choices = root.optJSONArray("choices");
            if (choices == null || choices.length() == 0) return null;
            JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
            return msg != null ? msg.optString("content", "").trim() : null;
        } catch (Exception e) {
            Log.e(TAG, "callGroq error", e);
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readAll(HttpURLConnection conn) throws Exception {
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            return sb.toString();
        }
    }
}
