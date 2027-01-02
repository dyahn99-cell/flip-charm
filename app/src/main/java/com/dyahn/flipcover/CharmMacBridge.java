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
 * Bidirectional bridge between WatchCharm / FlipCharm and MacBook Antigravity Agent.
 * Auto-fallback order:
 *   1. USB reverse tunnel (127.0.0.1:8765)
 *   2. Home LAN Wi-Fi (172.30.1.91:8765)
 *   3. Tailscale remote VPN (100.x.x.x:8765) — works anywhere outside the house!
 */
public final class CharmMacBridge {
    private static final String TAG = "CharmMacBridge";
    public static final String DEFAULT_LAN_URL = "http://172.30.1.91:8765";
    private static final String USB_LOCAL_URL = "http://127.0.0.1:8765";

    public static String resolveActiveBaseUrl(Context ctx) {
        if (probeAndSync(ctx, USB_LOCAL_URL, 700)) return USB_LOCAL_URL;
        String lan = WidgetStore.getMacBridgeUrl(ctx);
        if (lan != null && !lan.trim().isEmpty() && probeAndSync(ctx, lan.trim(), 1000)) {
            return lan.trim();
        }
        String ts = WidgetStore.getMacTailscaleUrl(ctx);
        if (ts != null && !ts.trim().isEmpty() && probeAndSync(ctx, ts.trim(), 1800)) {
            return ts.trim();
        }
        return null;
    }

    private static boolean probeAndSync(Context ctx, String baseUrl, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(baseUrl + "/ping").openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            if (conn.getResponseCode() != 200) return false;
            String resp = readAll(conn);
            JSONObject obj = new JSONObject(resp);
            String tsUrl = obj.optString("tailscaleUrl", "").trim();
            if (!tsUrl.isEmpty()) {
                WidgetStore.setMacTailscaleUrl(ctx, tsUrl);
            }
            String topic = obj.optString("ntfyTopic", "").trim();
            if (!topic.isEmpty()) {
                WidgetStore.setNtfyTopic(ctx, topic);
            }
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static String askAntigravity(Context ctx, String task) {
        String base = resolveActiveBaseUrl(ctx);
        if (base == null) {
            return "맥북 Antigravity 브릿지에 연결할 수 없습니다. 집 와이파이 또는 Tailscale VPN 연결을 확인해 주세요.";
        }
        try {
            JSONObject body = new JSONObject();
            body.put("prompt", task != null ? task : "");
            body.put("wait_sec", 18);
            String resp = postJson(base + "/ask", body.toString(), 25000);
            if (resp == null || resp.isEmpty()) {
                return "맥북 Antigravity 응답이 비어 있습니다.";
            }
            JSONObject obj = new JSONObject(resp);
            String reply = obj.optString("reply", "");
            if (!reply.isEmpty()) {
                WidgetStore.setLastMacResult(ctx, reply);
                return reply;
            }
            return "맥북 Antigravity에 작업을 전달했습니다.";
        } catch (Exception e) {
            Log.e(TAG, "askAntigravity failed", e);
            return "맥북 Antigravity 호출 중 오류가 발생했습니다: " + e.getMessage();
        }
    }

    public static String checkStatus(Context ctx) {
        String base = resolveActiveBaseUrl(ctx);
        if (base == null) {
            return "맥북 Antigravity 브릿지가 현재 연결되어 있지 않습니다.";
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(base + "/status").openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(5000);
            String resp = readAll(conn);
            JSONObject obj = new JSONObject(resp);
            String summary = obj.optString("summary", "");
            if (!summary.isEmpty()) {
                WidgetStore.setLastMacResult(ctx, summary);
                return summary;
            }
            return "맥북 작업 상태를 확인했습니다.";
        } catch (Exception e) {
            Log.e(TAG, "checkStatus failed", e);
            return "맥북 작업 상태 확인 중 오류가 발생했습니다.";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static String syncMemo(Context ctx, String text) {
        String base = resolveActiveBaseUrl(ctx);
        if (base == null) {
            return "맥북이 연결되어 있지 않아 기기 메모장에만 저장할게요.";
        }
        try {
            JSONObject body = new JSONObject().put("text", text != null ? text : "");
            String resp = postJson(base + "/memo", body.toString(), 4000);
            JSONObject obj = new JSONObject(resp);
            return obj.optString("reply", "맥북 메모장에 저장했습니다.");
        } catch (Exception e) {
            Log.e(TAG, "syncMemo failed", e);
            return "맥북 메모 동기화 중 오류가 발생했습니다.";
        }
    }

    /** Phase 2: One-tap / voice structured note capture -> Markdown + action items on MacBook. */
    public static String captureStructuredNote(Context ctx, String title, String content,
                                               String actionItemsCsv, String category) {
        String base = resolveActiveBaseUrl(ctx);
        if (base == null) {
            CharmMemoryStore.addNote(ctx, (title != null ? title + ": " : "") + (content != null ? content : ""));
            return "맥북이 연결되어 있지 않아 기기 메모에 먼저 저장했어요.";
        }
        try {
            JSONObject body = new JSONObject();
            body.put("title", title != null ? title : "음성 노트");
            body.put("content", content != null ? content : "");
            body.put("action_items", actionItemsCsv != null ? actionItemsCsv : "");
            body.put("category", category != null && !category.isEmpty() ? category : "idea");
            String resp = postJson(base + "/capture", body.toString(), 5000);
            JSONObject obj = new JSONObject(resp);
            refreshActiveMemoryAsync(ctx);
            return obj.optString("reply", "맥북 노트에 깔끔하게 정리해 저장했어요.");
        } catch (Exception e) {
            Log.e(TAG, "captureStructuredNote failed", e);
            return "맥북 노트 저장 중 오류가 발생했습니다.";
        }
    }

    /** Phase 2: Non-blocking refresh of Active Memory & latest Mac result for prompt + Wear Tile. */
    public static void refreshActiveMemoryAsync(Context ctx) {
        final Context appCtx = ctx.getApplicationContext();
        new Thread(() -> {
            String base = resolveActiveBaseUrl(appCtx);
            if (base == null) return;
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(base + "/memory").openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(2000);
                conn.setReadTimeout(3000);
                if (conn.getResponseCode() != 200) return;
                JSONObject obj = new JSONObject(readAll(conn));
                String briefing = obj.optString("briefing", "");
                if (!briefing.isEmpty()) {
                    WidgetStore.setCachedMacMemory(appCtx, briefing);
                }
                String latest = obj.optString("latestResult", "");
                if (!latest.isEmpty()) {
                    WidgetStore.setLastMacResult(appCtx, latest);
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }, "FlipCharm-MemSync").start();
    }

    /** Returns human-readable connection badge for Watch settings UI. */
    public static String getConnectionStatusLabel(Context ctx) {
        if (probeAndSync(ctx, USB_LOCAL_URL, 600)) return "🟢 맥북 연결됨 (USB)";
        String lan = WidgetStore.getMacBridgeUrl(ctx);
        if (lan != null && !lan.trim().isEmpty() && probeAndSync(ctx, lan.trim(), 900)) {
            return "🟢 맥북 연결됨 (집 Wi-Fi)";
        }
        String ts = WidgetStore.getMacTailscaleUrl(ctx);
        if (ts != null && !ts.trim().isEmpty() && probeAndSync(ctx, ts.trim(), 1500)) {
            return "🟢 맥북 연결됨 (Tailscale)";
        }
        return "🔴 맥북 오프라인";
    }

    /** Triggers an immediate Morning Digest / test push from Mac bridge. */
    public static String triggerDigestPush(Context ctx) {
        String base = resolveActiveBaseUrl(ctx);
        if (base == null) {
            CharmPushWatcher.postProactiveNotification(ctx,
                    "✦ FlipCharm 로컬 알림 테스트",
                    "맥북은 현재 오프라인이지만 워치 알림은 정상 동작합니다!",
                    false, "");
            return "로컬 알림 전송됨";
        }
        try {
            String resp = postJson(base + "/digest", "{}", 5000);
            JSONObject obj = new JSONObject(resp);
            String msg = obj.optString("message", "브리핑을 전송했습니다.");
            CharmPushWatcher.postProactiveNotification(ctx, "☀️ FlipCharm 브리핑", msg, false, "");
            return "맥북 브리핑 푸시 완료!";
        } catch (Exception e) {
            return "브리핑 요청 실패";
        }
    }

    /** Phase 1: Human-in-the-loop approval callback from Watch notification action button. */
    public static boolean sendApproval(Context ctx, String requestId, String decision) {
        String base = resolveActiveBaseUrl(ctx);
        if (base == null) return false;
        try {
            JSONObject body = new JSONObject();
            body.put("request_id", requestId != null ? requestId : "");
            body.put("decision", decision != null ? decision : "approved");
            postJson(base + "/approve", body.toString(), 4000);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "sendApproval failed", e);
            return false;
        }
    }

    public static JSONArray fetchEventsSince(Context ctx, int sinceId) {
        String base = resolveActiveBaseUrl(ctx);
        if (base == null) return null;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(base + "/events?since=" + sinceId).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(2000);
            conn.setReadTimeout(3000);
            if (conn.getResponseCode() != 200) return null;
            JSONObject obj = new JSONObject(readAll(conn));
            int latestId = obj.optInt("latestId", sinceId);
            if (latestId > sinceId) {
                WidgetStore.setLastEventId(ctx, latestId);
            }
            return obj.optJSONArray("events");
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String postJson(String urlStr, String json, int readTimeoutMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(json.getBytes(StandardCharsets.UTF_8));
            }
            return readAll(conn);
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
