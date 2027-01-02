package com.dyahn.flipcover;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class WidgetStore {
    public static final int HOST_ID = 202601;
    public static final int VOICE_MODE_GEMINI_HYBRID = 0;
    public static final int VOICE_MODE_MUSE_AUTO = 1;
    public static final int VOICE_MODE_GEMINI_LIVE = 2;
    public static final int VOICE_MODE_GROQ_HYBRID = 3;
    // Legacy alias kept for compatibility
    public static final int VOICE_MODE_HYBRID = VOICE_MODE_GEMINI_HYBRID;
    public static final String DEFAULT_GEMINI_MODEL = "gemini-2.5-flash-native-audio-preview-12-2025";
    public static final String DEFAULT_GEMINI_TEXT_MODEL = "gemini-2.5-flash";
    public static final String DEFAULT_GROQ_MODEL = "openai/gpt-oss-20b";
    public static final String DEFAULT_SYSTEM_PROMPT =
            "너는 사용자의 갤럭시 Z 플립 커버 화면에 살고 있는 귀여운 AI 참(Charm) 동반자야. "
                    + "이모지, 특수문자, 괄호 속 행동 묘사는 절대 쓰지 말고, "
                    + "자연스러운 한국어 구어체로 1~2문장 이내로 짧고 다정하게 대답해 줘.";

    private static final String PREFS = "flipcover_prefs";
    private static final String KEY_WIDGETS = "widgets_json";
    private static final String KEY_AUTO_SHOW = "auto_show_cover";
    private static final String KEY_VOLUME_TRIGGER = "volume_trigger";
    private static final String KEY_QUICK_APPS_PAGE = "show_quick_apps";
    private static final String KEY_FULLSCREEN = "fullscreen_widgets";
    private static final String KEY_CHARM_MOTION = "charm_motion";
    private static final String KEY_LIVE_CHARM_HOME = "live_charm_home";
    private static final String KEY_AVATAR_SKIN = "avatar_skin";
    private static final String KEY_GEMINI_API_KEY = "gemini_api_key";
    private static final String KEY_GROQ_API_KEY = "groq_api_key";
    private static final String KEY_GEMINI_MODEL = "gemini_model";
    private static final String KEY_GEMINI_TEXT_MODEL = "gemini_text_model";
    private static final String KEY_GROQ_MODEL = "groq_model";
    private static final String KEY_GEMINI_VOICE = "gemini_voice";
    private static final String KEY_SYSTEM_PROMPT = "system_prompt";
    private static final String KEY_VOICE_MODE = "voice_mode";
    private static final String KEY_PUSH_TO_TALK = "push_to_talk";
    private static final String KEY_WEB_SEARCH = "web_search_grounding";
    private static final String KEY_MAC_BRIDGE_URL = "mac_bridge_url";
    private static final String KEY_MAC_TAILSCALE_URL = "mac_tailscale_url";
    private static final String KEY_NTFY_TOPIC = "ntfy_topic";
    private static final String KEY_CACHED_MAC_MEMORY = "cached_mac_memory";
    private static final String KEY_LAST_MAC_RESULT = "last_mac_result";
    private static final String KEY_LAST_EVENT_ID = "last_event_id";

    public static final class WidgetItem {
        public final int appWidgetId;
        public final String providerFlat;
        public final String label;
        public final String appName;
        public final String packageName;
        public float scale;
        public boolean squareMode;

        public WidgetItem(int appWidgetId, String providerFlat, String label,
                          String appName, String packageName, float scale, boolean squareMode) {
            this.appWidgetId = appWidgetId;
            this.providerFlat = providerFlat;
            this.label = label;
            this.appName = appName;
            this.packageName = packageName;
            this.scale = scale;
            this.squareMode = squareMode;
        }

        public ComponentName componentName() {
            return ComponentName.unflattenFromString(providerFlat);
        }
    }

    private WidgetStore() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static List<WidgetItem> getWidgets(Context ctx) {
        List<WidgetItem> list = new ArrayList<>();
        String raw = prefs(ctx).getString(KEY_WIDGETS, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String prov = o.getString("provider");
                boolean defaultSquare = prov.contains("AvatarWidget");
                list.add(new WidgetItem(
                        o.getInt("id"),
                        prov,
                        o.optString("label", "Widget"),
                        o.optString("appName", ""),
                        o.optString("pkg", ""),
                        (float) o.optDouble("scale", 1.0),
                        o.optBoolean("square", defaultSquare)
                ));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public static void saveWidgets(Context ctx, List<WidgetItem> list) {
        JSONArray arr = new JSONArray();
        try {
            for (WidgetItem item : list) {
                JSONObject o = new JSONObject();
                o.put("id", item.appWidgetId);
                o.put("provider", item.providerFlat);
                o.put("label", item.label);
                o.put("appName", item.appName);
                o.put("pkg", item.packageName);
                o.put("scale", item.scale);
                o.put("square", item.squareMode);
                arr.put(o);
            }
        } catch (Exception ignored) {
        }
        prefs(ctx).edit().putString(KEY_WIDGETS, arr.toString()).apply();
    }

    public static void addWidget(Context ctx, WidgetItem item) {
        List<WidgetItem> list = getWidgets(ctx);
        for (WidgetItem existing : list) {
            if (existing.appWidgetId == item.appWidgetId) return;
        }
        list.add(item);
        saveWidgets(ctx, list);
    }

    public static void removeWidget(Context ctx, int appWidgetId) {
        List<WidgetItem> list = getWidgets(ctx);
        list.removeIf(w -> w.appWidgetId == appWidgetId);
        saveWidgets(ctx, list);
    }

    public static void moveWidget(Context ctx, int index, int delta) {
        List<WidgetItem> list = getWidgets(ctx);
        int target = index + delta;
        if (index < 0 || index >= list.size() || target < 0 || target >= list.size()) return;
        WidgetItem item = list.remove(index);
        list.add(target, item);
        saveWidgets(ctx, list);
    }

    public static void updateScale(Context ctx, int appWidgetId, float newScale) {
        float clamped = Math.max(0.50f, Math.min(1.60f, Math.round(newScale * 20f) / 20f));
        List<WidgetItem> list = getWidgets(ctx);
        for (WidgetItem w : list) {
            if (w.appWidgetId == appWidgetId) {
                w.scale = clamped;
                break;
            }
        }
        saveWidgets(ctx, list);
    }

    public static void toggleSquareMode(Context ctx, int appWidgetId) {
        List<WidgetItem> list = getWidgets(ctx);
        for (WidgetItem w : list) {
            if (w.appWidgetId == appWidgetId) {
                w.squareMode = !w.squareMode;
                break;
            }
        }
        saveWidgets(ctx, list);
    }

    public static boolean isCharmMotion(Context ctx) {
        return prefs(ctx).getBoolean(KEY_CHARM_MOTION, true);
    }

    public static void setCharmMotion(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean(KEY_CHARM_MOTION, v).apply();
    }

    public static boolean isLiveCharmHome(Context ctx) {
        return prefs(ctx).getBoolean(KEY_LIVE_CHARM_HOME, true);
    }

    public static void setLiveCharmHome(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean(KEY_LIVE_CHARM_HOME, v).apply();
    }

    public static boolean isPowerDoubleVision(Context ctx) {
        return prefs(ctx).getBoolean("power_double_vision", false);
    }

    public static void setPowerDoubleVision(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("power_double_vision", v).apply();
    }

    public static final String VOLDOWN_LIVE_CALL = "live_call";
    public static final String VOLDOWN_CYCLE_SKIN = "cycle_skin";
    public static final String VOLDOWN_OFF = "off";

    public static String getVolDownAction(Context ctx) {
        String v = prefs(ctx).getString("vol_down_action", VOLDOWN_LIVE_CALL);
        if (!VOLDOWN_LIVE_CALL.equals(v) && !VOLDOWN_CYCLE_SKIN.equals(v) && !VOLDOWN_OFF.equals(v)) {
            return VOLDOWN_LIVE_CALL;
        }
        return v;
    }

    public static void setVolDownAction(Context ctx, String action) {
        prefs(ctx).edit().putString("vol_down_action", action != null ? action : VOLDOWN_LIVE_CALL).apply();
    }

    public static boolean isVoiceWakeIntercept(Context ctx) {
        return prefs(ctx).getBoolean("voice_wake_intercept", true);
    }

    public static void setVoiceWakeIntercept(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("voice_wake_intercept", v).apply();
    }

    public static int getAvatarSkin(Context ctx) {
        int s = prefs(ctx).getInt(KEY_AVATAR_SKIN, CharmAvatarView.SKIN_PLUSH);
        return (s >= 0 && s < CharmAvatarView.SKIN_COUNT) ? s : CharmAvatarView.SKIN_PLUSH;
    }

    public static void setAvatarSkin(Context ctx, int skin) {
        prefs(ctx).edit().putInt(KEY_AVATAR_SKIN, skin).apply();
    }

    public static String getGeminiApiKey(Context ctx) {
        return prefs(ctx).getString(KEY_GEMINI_API_KEY, "");
    }

    public static void setGeminiApiKey(Context ctx, String key) {
        prefs(ctx).edit().putString(KEY_GEMINI_API_KEY, key != null ? key.trim() : "").apply();
    }

    public static String getGroqApiKey(Context ctx) {
        return prefs(ctx).getString(KEY_GROQ_API_KEY, "");
    }

    public static void setGroqApiKey(Context ctx, String key) {
        prefs(ctx).edit().putString(KEY_GROQ_API_KEY, key != null ? key.trim() : "").apply();
    }

    public static String getGeminiTextModel(Context ctx) {
        return prefs(ctx).getString(KEY_GEMINI_TEXT_MODEL, DEFAULT_GEMINI_TEXT_MODEL);
    }

    public static void setGeminiTextModel(Context ctx, String model) {
        prefs(ctx).edit().putString(KEY_GEMINI_TEXT_MODEL,
                (model != null && !model.trim().isEmpty()) ? model.trim() : DEFAULT_GEMINI_TEXT_MODEL).apply();
    }

    public static String getGroqModel(Context ctx) {
        return prefs(ctx).getString(KEY_GROQ_MODEL, DEFAULT_GROQ_MODEL);
    }

    public static void setGroqModel(Context ctx, String model) {
        prefs(ctx).edit().putString(KEY_GROQ_MODEL,
                (model != null && !model.trim().isEmpty()) ? model.trim() : DEFAULT_GROQ_MODEL).apply();
    }

    public static String getGeminiModel(Context ctx) {
        return prefs(ctx).getString(KEY_GEMINI_MODEL, DEFAULT_GEMINI_MODEL);
    }

    public static void setGeminiModel(Context ctx, String model) {
        prefs(ctx).edit().putString(KEY_GEMINI_MODEL, model != null ? model.trim() : DEFAULT_GEMINI_MODEL).apply();
    }

    public static String getGeminiVoice(Context ctx) {
        return prefs(ctx).getString(KEY_GEMINI_VOICE, "Aoede");
    }

    public static void setGeminiVoice(Context ctx, String voice) {
        prefs(ctx).edit().putString(KEY_GEMINI_VOICE, voice != null ? voice.trim() : "Aoede").apply();
    }

    public static String getSystemPrompt(Context ctx) {
        return prefs(ctx).getString(KEY_SYSTEM_PROMPT, DEFAULT_SYSTEM_PROMPT);
    }

    public static void setSystemPrompt(Context ctx, String prompt) {
        prefs(ctx).edit().putString(KEY_SYSTEM_PROMPT, prompt != null ? prompt.trim() : DEFAULT_SYSTEM_PROMPT).apply();
    }

    public static int getVoiceMode(Context ctx) {
        return prefs(ctx).getInt(KEY_VOICE_MODE, VOICE_MODE_HYBRID);
    }

    public static void setVoiceMode(Context ctx, int mode) {
        prefs(ctx).edit().putInt(KEY_VOICE_MODE, mode).apply();
    }

    public static boolean isPushToTalk(Context ctx) {
        return prefs(ctx).getBoolean(KEY_PUSH_TO_TALK, true);
    }

    public static void setPushToTalk(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean(KEY_PUSH_TO_TALK, v).apply();
    }

    public static boolean isWebSearchEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_WEB_SEARCH, true);
    }

    public static String getMacBridgeUrl(Context ctx) {
        return prefs(ctx).getString(KEY_MAC_BRIDGE_URL, CharmMacBridge.DEFAULT_LAN_URL);
    }

    public static void setMacBridgeUrl(Context ctx, String url) {
        prefs(ctx).edit().putString(KEY_MAC_BRIDGE_URL, url != null ? url.trim() : CharmMacBridge.DEFAULT_LAN_URL).apply();
    }

    public static String getMacTailscaleUrl(Context ctx) {
        return prefs(ctx).getString(KEY_MAC_TAILSCALE_URL, "");
    }

    public static void setMacTailscaleUrl(Context ctx, String url) {
        prefs(ctx).edit().putString(KEY_MAC_TAILSCALE_URL, url != null ? url.trim() : "").apply();
    }

    public static String getNtfyTopic(Context ctx) {
        return prefs(ctx).getString(KEY_NTFY_TOPIC, "");
    }

    public static void setNtfyTopic(Context ctx, String topic) {
        prefs(ctx).edit().putString(KEY_NTFY_TOPIC, topic != null ? topic.trim() : "").apply();
    }

    public static String getCachedMacMemory(Context ctx) {
        return prefs(ctx).getString(KEY_CACHED_MAC_MEMORY, "");
    }

    public static void setCachedMacMemory(Context ctx, String mem) {
        prefs(ctx).edit().putString(KEY_CACHED_MAC_MEMORY, mem != null ? mem.trim() : "").apply();
    }

    public static String getLastMacResult(Context ctx) {
        return prefs(ctx).getString(KEY_LAST_MAC_RESULT, "");
    }

    public static void setLastMacResult(Context ctx, String res) {
        prefs(ctx).edit().putString(KEY_LAST_MAC_RESULT, res != null ? res.trim() : "").apply();
    }

    public static int getLastEventId(Context ctx) {
        return prefs(ctx).getInt(KEY_LAST_EVENT_ID, 0);
    }

    public static void setLastEventId(Context ctx, int id) {
        prefs(ctx).edit().putInt(KEY_LAST_EVENT_ID, id).apply();
    }

    public static void setWebSearchEnabled(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean(KEY_WEB_SEARCH, v).apply();
    }

    public static boolean isAutoShow(Context ctx) {
        return prefs(ctx).getBoolean(KEY_AUTO_SHOW, true);
    }

    public static void setAutoShow(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean(KEY_AUTO_SHOW, v).apply();
    }

    public static boolean isVolumeTrigger(Context ctx) {
        return prefs(ctx).getBoolean(KEY_VOLUME_TRIGGER, true);
    }

    public static void setVolumeTrigger(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean(KEY_VOLUME_TRIGGER, v).apply();
    }

    public static boolean isQuickAppsPage(Context ctx) {
        return prefs(ctx).getBoolean(KEY_QUICK_APPS_PAGE, true);
    }

    public static void setQuickAppsPage(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean(KEY_QUICK_APPS_PAGE, v).apply();
    }

    public static boolean isFullscreen(Context ctx) {
        return prefs(ctx).getBoolean(KEY_FULLSCREEN, false);
    }

    public static void setFullscreen(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean(KEY_FULLSCREEN, v).apply();
    }

    public static List<String> getInstalledQuickApps(Context ctx) {
        List<String> defaults = Arrays.asList(
                "com.facebook.aura",
                "com.openai.chatgpt",
                "ai.perplexity.app.android"
        );
        PackageManager pm = ctx.getPackageManager();
        List<String> result = new ArrayList<>();
        for (String pkg : defaults) {
            if (pm.getLaunchIntentForPackage(pkg) != null) {
                result.add(pkg);
            }
        }
        return result;
    }
}
