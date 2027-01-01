package com.dyahn.flipcover;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Persistent local chat log for FlipCharm conversations (voice & AI vision).
 * Automatically transcribes every turn from Gemini Free, Groq Fast, and Gemini Live,
 * stores optional vision JPEG thumbnails, and supports single-item or full deletion.
 */
public final class ChatHistoryStore {
    private static final String TAG = "ChatHistoryStore";
    private static final String PREFS = "flipcharm_chat_history";
    private static final String KEY_MESSAGES = "messages_json";
    private static final int MAX_MESSAGES = 200;

    public static final String ROLE_USER = "user";
    public static final String ROLE_ASSISTANT = "assistant";

    public static final class ChatMessage {
        public final long id;
        public final String role;
        public final String text;
        public final String imagePath;
        public final String engine;
        public final long timestamp;

        public ChatMessage(long id, String role, String text, String imagePath, String engine, long timestamp) {
            this.id = id;
            this.role = role;
            this.text = text;
            this.imagePath = imagePath != null ? imagePath : "";
            this.engine = engine != null ? engine : "";
            this.timestamp = timestamp;
        }
    }

    public interface Listener {
        void onHistoryChanged();
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static long lastId = 0L;

    public static void addListener(Listener l) {
        if (l != null && !LISTENERS.contains(l)) LISTENERS.add(l);
    }

    public static void removeListener(Listener l) {
        LISTENERS.remove(l);
    }

    private static void notifyListeners() {
        MAIN.post(() -> {
            for (Listener l : LISTENERS) {
                try { l.onHistoryChanged(); } catch (Exception ignored) {}
            }
        });
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * Save a captured vision bitmap to app-private storage and return its path + JPEG bytes.
     */
    public static final class SavedImage {
        public final String path;
        public final byte[] jpegBytes;
        SavedImage(String path, byte[] jpegBytes) {
            this.path = path;
            this.jpegBytes = jpegBytes;
        }
    }

    public static SavedImage saveVisionBitmap(Context ctx, Bitmap bmp) {
        if (bmp == null) return null;
        try {
            int maxDim = 768;
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            Bitmap scaled = bmp;
            if (w > maxDim || h > maxDim) {
                float ratio = Math.min((float) maxDim / w, (float) maxDim / h);
                scaled = Bitmap.createScaledBitmap(bmp,
                        Math.max(1, Math.round(w * ratio)),
                        Math.max(1, Math.round(h * ratio)),
                        true);
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, baos);
            if (scaled != bmp) scaled.recycle();
            byte[] jpeg = baos.toByteArray();

            File dir = new File(ctx.getApplicationContext().getFilesDir(), "vision");
            if (!dir.exists()) dir.mkdirs();
            File out = new File(dir, "vis_" + System.currentTimeMillis() + ".jpg");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(jpeg);
            }
            return new SavedImage(out.getAbsolutePath(), jpeg);
        } catch (Exception e) {
            Log.e(TAG, "saveVisionBitmap failed", e);
            return null;
        }
    }

    public static synchronized void addMessage(Context ctx, String role, String text, String imagePath, String engine) {
        String cleanText = text != null ? text.trim() : "";
        String cleanImg = imagePath != null ? imagePath.trim() : "";
        if (cleanText.isEmpty() && cleanImg.isEmpty()) return;

        long now = System.currentTimeMillis();
        long id = Math.max(now, lastId + 1);
        lastId = id;

        List<ChatMessage> list = getMessages(ctx);
        list.add(new ChatMessage(id, role, cleanText, cleanImg, engine, now));

        // Trim oldest messages & delete orphaned thumbnails
        while (list.size() > MAX_MESSAGES) {
            ChatMessage removed = list.remove(0);
            deleteImageFile(removed.imagePath);
        }
        persist(ctx, list);
        notifyListeners();
    }

    public static synchronized List<ChatMessage> getMessages(Context ctx) {
        List<ChatMessage> out = new ArrayList<>();
        String raw = prefs(ctx).getString(KEY_MESSAGES, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                out.add(new ChatMessage(
                        o.optLong("id", i + 1),
                        o.optString("role", ROLE_USER),
                        o.optString("text", ""),
                        o.optString("img", ""),
                        o.optString("eng", ""),
                        o.optLong("ts", 0L)
                ));
            }
        } catch (Exception e) {
            Log.w(TAG, "Parse chat history warning", e);
        }
        return out;
    }

    public static synchronized void deleteMessage(Context ctx, long id) {
        List<ChatMessage> list = getMessages(ctx);
        List<ChatMessage> kept = new ArrayList<>(list.size());
        for (ChatMessage m : list) {
            if (m.id == id) {
                deleteImageFile(m.imagePath);
            } else {
                kept.add(m);
            }
        }
        persist(ctx, kept);
        notifyListeners();
    }

    public static synchronized void clearAll(Context ctx) {
        List<ChatMessage> list = getMessages(ctx);
        for (ChatMessage m : list) {
            deleteImageFile(m.imagePath);
        }
        // Clean any leftover files in vision folder
        try {
            File dir = new File(ctx.getApplicationContext().getFilesDir(), "vision");
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) {
                    try { f.delete(); } catch (Exception ignored) {}
                }
            }
        } catch (Exception ignored) {}
        prefs(ctx).edit().putString(KEY_MESSAGES, "[]").apply();
        notifyListeners();
    }

    private static void persist(Context ctx, List<ChatMessage> list) {
        JSONArray arr = new JSONArray();
        try {
            for (ChatMessage m : list) {
                JSONObject o = new JSONObject();
                o.put("id", m.id);
                o.put("role", m.role);
                o.put("text", m.text);
                o.put("img", m.imagePath);
                o.put("eng", m.engine);
                o.put("ts", m.timestamp);
                arr.put(o);
            }
        } catch (Exception ignored) {}
        prefs(ctx).edit().putString(KEY_MESSAGES, arr.toString()).apply();
    }

    private static void deleteImageFile(String path) {
        if (path == null || path.isEmpty()) return;
        try {
            File f = new File(path);
            if (f.exists()) f.delete();
        } catch (Exception ignored) {}
    }
}
