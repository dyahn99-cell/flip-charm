package com.dyahn.flipcover;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * FlipCharm v8.0 Personal Companion Store:
 *  - Long-term Memories (facts about user remembered across all sessions)
 *  - Quick Voice Notes / Todos (Plaud-style dictated notes & reminders)
 *  - Tamagotchi Bonding XP, Level (1..10), and Unlocked OLED Accessories
 */
public final class CharmMemoryStore {
    private static final String PREFS = "flipcharm_memory_v8";
    private static final String KEY_MEMORIES = "memories_json";
    private static final String KEY_NOTES = "notes_json";
    private static final String KEY_XP = "bonding_xp";
    private static final String KEY_ACCESSORY = "selected_accessory";

    public static final int ACC_NONE = 0;
    public static final int ACC_RIBBON = 1;
    public static final int ACC_SUNGLASSES = 2;
    public static final int ACC_HEADPHONES = 3;
    public static final int ACC_CROWN = 4;
    public static final int ACC_BERET = 5;
    public static final int ACC_COUNT = 6;

    public static final String[] ACC_NAMES = new String[]{
            "없음", "핑크 리본", "선글라스", "헤드폰", "황금 왕관", "베레모"
    };
    public static final int[] ACC_UNLOCK_LEVEL = new int[]{
            1, 1, 1, 2, 3, 4
    };

    public static final class NoteItem {
        public final long id;
        public final String text;
        public final long ts;
        public NoteItem(long id, String text, long ts) {
            this.id = id;
            this.text = text;
            this.ts = ts;
        }
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ===== BONDING XP & LEVEL =====
    public static int getXp(Context ctx) {
        return prefs(ctx).getInt(KEY_XP, 0);
    }

    public static int getLevel(Context ctx) {
        int xp = getXp(ctx);
        // Lv.1=0, Lv.2=40, Lv.3=100, Lv.4=180, Lv.5=280 ... capped at Lv.10
        int[] thresholds = new int[]{0, 40, 100, 180, 280, 400, 550, 720, 920, 1150};
        int lv = 1;
        for (int i = 0; i < thresholds.length; i++) {
            if (xp >= thresholds[i]) lv = i + 1;
        }
        return lv;
    }

    public static int addXp(Context ctx, int delta) {
        int next = Math.max(0, getXp(ctx) + delta);
        prefs(ctx).edit().putInt(KEY_XP, next).apply();
        return next;
    }

    public static int getAccessory(Context ctx) {
        int acc = prefs(ctx).getInt(KEY_ACCESSORY, ACC_NONE);
        return (acc >= 0 && acc < ACC_COUNT) ? acc : ACC_NONE;
    }

    public static void setAccessory(Context ctx, int acc) {
        if (acc >= 0 && acc < ACC_COUNT) {
            prefs(ctx).edit().putInt(KEY_ACCESSORY, acc).apply();
        }
    }

    // ===== LONG-TERM MEMORIES =====
    public static synchronized List<String> getMemories(Context ctx) {
        List<String> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs(ctx).getString(KEY_MEMORIES, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "").trim();
                if (!s.isEmpty()) out.add(s);
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static synchronized String addMemory(Context ctx, String fact) {
        if (fact == null || fact.trim().isEmpty()) return "저장할 기억 내용이 비어 있습니다.";
        String clean = fact.trim();
        List<String> list = getMemories(ctx);
        for (String existing : list) {
            if (existing.equalsIgnoreCase(clean)) {
                return "이미 기억하고 있어요: " + clean;
            }
        }
        list.add(clean);
        while (list.size() > 30) list.remove(0);
        JSONArray arr = new JSONArray();
        for (String s : list) arr.put(s);
        prefs(ctx).edit().putString(KEY_MEMORIES, arr.toString()).apply();
        addXp(ctx, 12);
        return "오래 기억해 둘게요: " + clean;
    }

    public static synchronized void removeMemoryAt(Context ctx, int index) {
        List<String> list = getMemories(ctx);
        if (index < 0 || index >= list.size()) return;
        list.remove(index);
        JSONArray arr = new JSONArray();
        for (String s : list) arr.put(s);
        prefs(ctx).edit().putString(KEY_MEMORIES, arr.toString()).apply();
    }

    public static String buildMemoryPromptBlock(Context ctx) {
        List<String> mems = getMemories(ctx);
        if (mems.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(" [사용자에 대해 기억하고 있는 정보: ");
        for (int i = 0; i < mems.size(); i++) {
            if (i > 0) sb.append(" / ");
            sb.append(mems.get(i));
        }
        sb.append("]");
        return sb.toString();
    }

    // ===== VOICE NOTES / TODOS =====
    public static synchronized List<NoteItem> getNotes(Context ctx) {
        List<NoteItem> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs(ctx).getString(KEY_NOTES, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                out.add(new NoteItem(
                        o.optLong("id", i + 1),
                        o.optString("text", ""),
                        o.optLong("ts", 0L)
                ));
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static synchronized String addNote(Context ctx, String noteText) {
        if (noteText == null || noteText.trim().isEmpty()) return "메모할 내용이 비어 있어요.";
        String clean = noteText.trim();
        List<NoteItem> list = getNotes(ctx);
        long now = System.currentTimeMillis();
        list.add(0, new NoteItem(now, clean, now));
        while (list.size() > 50) list.remove(list.size() - 1);
        persistNotes(ctx, list);
        addXp(ctx, 8);
        return "메모장에 적어 뒀어요: " + clean;
    }

    public static synchronized void deleteNote(Context ctx, long id) {
        List<NoteItem> list = getNotes(ctx);
        List<NoteItem> kept = new ArrayList<>();
        for (NoteItem n : list) {
            if (n.id != id) kept.add(n);
        }
        persistNotes(ctx, kept);
    }

    public static String getNotesSummaryForVoice(Context ctx) {
        List<NoteItem> notes = getNotes(ctx);
        if (notes.isEmpty()) return "저장된 메모가 아직 없어요.";
        StringBuilder sb = new StringBuilder("최근 메모 " + Math.min(notes.size(), 5) + "개: ");
        SimpleDateFormat fmt = new SimpleDateFormat("M/d", Locale.KOREAN);
        for (int i = 0; i < Math.min(notes.size(), 5); i++) {
            NoteItem n = notes.get(i);
            if (i > 0) sb.append("; ");
            sb.append((i + 1)).append("번(").append(fmt.format(new Date(n.ts))).append(") ").append(n.text);
        }
        return sb.toString();
    }

    private static void persistNotes(Context ctx, List<NoteItem> list) {
        JSONArray arr = new JSONArray();
        try {
            for (NoteItem n : list) {
                JSONObject o = new JSONObject();
                o.put("id", n.id);
                o.put("text", n.text);
                o.put("ts", n.ts);
                arr.put(o);
            }
        } catch (Exception ignored) {}
        prefs(ctx).edit().putString(KEY_NOTES, arr.toString()).apply();
    }
}
