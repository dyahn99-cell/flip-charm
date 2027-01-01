package com.dyahn.flipcover;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.AlarmClock;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Voice-invoked device tools for FlipCharm:
 *  1. setStockAlarm   -> Samsung Clock alarm (EXTRA_SKIP_UI=true)
 *  2. setStockTimer   -> Samsung Clock countdown timer (EXTRA_SKIP_UI=true)
 *  3. scheduleMorningCall / cancelMorningCall -> Exact AlarmClock wake-up with live AI character voice!
 */
public final class CharmAlarmTools {
    private static final String TAG = "CharmAlarmTools";
    private static final String PREFS = "flipcharm_alarms";
    private static final String KEY_MC_TIME = "morning_call_ms";
    private static final String KEY_MC_LABEL = "morning_call_label";
    private static final String KEY_TIMER_END = "timer_end_ms";
    private static final String KEY_TIMER_LABEL = "timer_label";
    private static final int REQ_MORNING_CALL = 7701;
    private static final int REQ_TIMER = 7703;

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String setStockAlarm(Context ctx, int hour, int minute, String label) {
        int h = Math.max(0, Math.min(23, hour));
        int m = Math.max(0, Math.min(59, minute));
        String msg = (label != null && !label.trim().isEmpty()) ? label.trim() : "FlipCharm 알람";
        try {
            Intent i = new Intent(AlarmClock.ACTION_SET_ALARM);
            i.putExtra(AlarmClock.EXTRA_HOUR, h);
            i.putExtra(AlarmClock.EXTRA_MINUTES, m);
            i.putExtra(AlarmClock.EXTRA_MESSAGE, msg);
            i.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.getApplicationContext().startActivity(i);
            String formatted = String.format(Locale.KOREAN, "%02d시 %02d분", h, m);
            Log.i(TAG, "Stock alarm set: " + formatted + " (" + msg + ")");
            return "삼성 시계 앱에 " + formatted + " '" + msg + "' 알람을 등록했습니다.";
        } catch (Exception e) {
            Log.e(TAG, "setStockAlarm failed", e);
            return "알람 등록 중 오류가 발생했습니다: " + e.getMessage();
        }
    }

    public static String setStockTimer(Context ctx, int seconds, String label) {
        int sec = Math.max(1, Math.min(86400, seconds));
        String msg = (label != null && !label.trim().isEmpty()) ? label.trim() : "타이머";
        long triggerAtMs = System.currentTimeMillis() + sec * 1000L;
        try {
            AlarmManager am = ctx.getApplicationContext().getSystemService(AlarmManager.class);
            if (am != null) {
                PendingIntent timerPi = buildTimerPendingIntent(ctx, msg);
                PendingIntent showPi = PendingIntent.getActivity(
                        ctx.getApplicationContext(),
                        REQ_TIMER + 1,
                        new Intent(ctx.getApplicationContext(), MainActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                am.setAlarmClock(new AlarmManager.AlarmClockInfo(triggerAtMs, showPi), timerPi);
            }
            prefs(ctx).edit()
                    .putLong(KEY_TIMER_END, triggerAtMs)
                    .putString(KEY_TIMER_LABEL, msg)
                    .apply();
            CoverOverlayService.refreshClockOverlay();
            String dur = formatDurationKorean(sec);
            Log.i(TAG, "Live cover timer started: " + dur + " (" + msg + ")");
            return dur + " '" + msg + "' 타이머를 시작했습니다. 커버 화면에 남은 시간을 표시해 드립니다.";
        } catch (Exception e) {
            Log.e(TAG, "setStockTimer failed", e);
            return "타이머 시작 중 오류가 발생했습니다: " + e.getMessage();
        }
    }

    public static String cancelTimer(Context ctx) {
        try {
            AlarmManager am = ctx.getApplicationContext().getSystemService(AlarmManager.class);
            if (am != null) {
                am.cancel(buildTimerPendingIntent(ctx, ""));
            }
            prefs(ctx).edit().remove(KEY_TIMER_END).remove(KEY_TIMER_LABEL).apply();
            CoverOverlayService.refreshClockOverlay();
            return "실행 중인 타이머를 취소했습니다.";
        } catch (Exception e) {
            return "타이머 취소 중 오류가 발생했습니다.";
        }
    }

    public static boolean hasActiveTimer(Context ctx) {
        return prefs(ctx).getLong(KEY_TIMER_END, 0L) > System.currentTimeMillis();
    }

    public static String getActiveTimerSummary(Context ctx) {
        long endMs = prefs(ctx).getLong(KEY_TIMER_END, 0L);
        long remMs = endMs - System.currentTimeMillis();
        if (remMs <= 0L) return "";
        long remSec = (remMs + 999L) / 1000L;
        long h = remSec / 3600L;
        long m = (remSec % 3600L) / 60L;
        long s = remSec % 60L;
        String lbl = prefs(ctx).getString(KEY_TIMER_LABEL, "타이머");
        String clock = (h > 0)
                ? String.format(Locale.US, "%d:%02d:%02d", h, m, s)
                : String.format(Locale.US, "%02d:%02d", m, s);
        return "⏱ " + clock + ("타이머".equals(lbl) ? " 타이머" : (" · " + lbl));
    }

    public static void clearStoredTimer(Context ctx) {
        prefs(ctx).edit().remove(KEY_TIMER_END).remove(KEY_TIMER_LABEL).apply();
        CoverOverlayService.refreshClockOverlay();
    }

    private static PendingIntent buildTimerPendingIntent(Context ctx, String label) {
        Intent i = new Intent(ctx.getApplicationContext(), MorningCallReceiver.class);
        i.putExtra(MorningCallReceiver.EXTRA_LABEL, label);
        i.putExtra(MorningCallReceiver.EXTRA_IS_TIMER, true);
        return PendingIntent.getBroadcast(
                ctx.getApplicationContext(),
                REQ_TIMER,
                i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    public static String scheduleMorningCall(Context ctx, int hour, int minute, String label) {
        int h = Math.max(0, Math.min(23, hour));
        int m = Math.max(0, Math.min(59, minute));
        String msg = (label != null && !label.trim().isEmpty()) ? label.trim() : "기상 모닝콜";

        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, h);
        cal.set(Calendar.MINUTE, m);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (cal.getTimeInMillis() <= System.currentTimeMillis() + 5000L) {
            cal.add(Calendar.DAY_OF_YEAR, 1);
        }
        return scheduleMorningCallAt(ctx, cal.getTimeInMillis(), msg);
    }

    public static String scheduleMorningCallInSeconds(Context ctx, int delaySeconds, String label) {
        int sec = Math.max(5, Math.min(86400, delaySeconds));
        String msg = (label != null && !label.trim().isEmpty()) ? label.trim() : "AI 모닝콜";
        long triggerAt = System.currentTimeMillis() + sec * 1000L;
        return scheduleMorningCallAt(ctx, triggerAt, msg);
    }

    private static String scheduleMorningCallAt(Context ctx, long triggerAtMs, String msg) {
        try {
            AlarmManager am = ctx.getApplicationContext().getSystemService(AlarmManager.class);
            if (am == null) return "알람 매니저를 사용할 수 없습니다.";

            PendingIntent alarmPi = buildMorningCallPendingIntent(ctx, msg);
            PendingIntent showPi = PendingIntent.getActivity(
                    ctx.getApplicationContext(),
                    REQ_MORNING_CALL + 1,
                    new Intent(ctx.getApplicationContext(), MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            AlarmManager.AlarmClockInfo info = new AlarmManager.AlarmClockInfo(triggerAtMs, showPi);
            am.setAlarmClock(info, alarmPi);

            prefs(ctx).edit()
                    .putLong(KEY_MC_TIME, triggerAtMs)
                    .putString(KEY_MC_LABEL, msg)
                    .apply();

            String whenStr = new SimpleDateFormat("M월 d일 a h시 m분 s초", Locale.KOREAN).format(new Date(triggerAtMs));
            Log.i(TAG, "Charm alarm/morning-call scheduled for " + whenStr + " (" + msg + ")");
            CoverOverlayService.refreshClockOverlay();
            boolean isMc = msg.contains("모닝콜") || msg.contains("기상");
            return whenStr + "에 " + (isMc ? "AI 모닝콜" : "알람") + "('" + msg + "')을 예약했습니다.";
        } catch (Exception e) {
            Log.e(TAG, "scheduleMorningCallAt failed", e);
            return "모닝콜 예약 중 오류가 발생했습니다: " + e.getMessage();
        }
    }

    public static String cancelMorningCall(Context ctx) {
        try {
            AlarmManager am = ctx.getApplicationContext().getSystemService(AlarmManager.class);
            if (am != null) {
                am.cancel(buildMorningCallPendingIntent(ctx, ""));
            }
            prefs(ctx).edit().remove(KEY_MC_TIME).remove(KEY_MC_LABEL).apply();
            CoverOverlayService.refreshClockOverlay();
            Log.i(TAG, "AI Morning Call cancelled");
            return "예약된 AI 모닝콜을 취소했습니다.";
        } catch (Exception e) {
            return "모닝콜 취소 중 오류가 발생했습니다.";
        }
    }

    public static void clearStoredMorningCall(Context ctx) {
        prefs(ctx).edit().remove(KEY_MC_TIME).remove(KEY_MC_LABEL).apply();
        CoverOverlayService.refreshClockOverlay();
    }

    public static String getScheduledMorningCallSummary(Context ctx) {
        long ts = prefs(ctx).getLong(KEY_MC_TIME, 0L);
        if (ts <= System.currentTimeMillis()) return "";
        String lbl = prefs(ctx).getString(KEY_MC_LABEL, "알람");
        boolean isMc = lbl.contains("모닝콜") || lbl.contains("기상");
        String icon = isMc ? "☀️ " : "⏰ ";
        long diffSec = Math.max(1L, (ts - System.currentTimeMillis()) / 1000L);
        if (diffSec < 3600L) {
            String whenStr = new SimpleDateFormat("a h:mm:ss", Locale.KOREAN).format(new Date(ts));
            return icon + whenStr + (isMc ? " 모닝콜" : " 알람");
        }
        String whenStr = new SimpleDateFormat("M/d a h:mm", Locale.KOREAN).format(new Date(ts));
        return icon + whenStr + " (" + lbl + ")";
    }

    /**
     * Parses natural Korean voice requests for Groq / Gemini Free / Offline engines so
     * alarms, timers, and AI morning calls actually execute instead of being hallucinated by text LLMs!
     * Returns a natural Korean reply if executed, or null if not an alarm/timer command.
     */
    public static String tryHandleKoreanVoiceCommand(Context ctx, String rawText) {
        if (rawText == null) return null;
        String text = rawText.trim();
        if (text.isEmpty()) return null;

        boolean mentionsMorningCall = text.contains("모닝콜") || text.contains("깨워");
        boolean mentionsTimer = text.contains("타이머") || text.contains("카운트다운");
        boolean mentionsAlarm = text.contains("알람") || text.contains("알림");
        if (!mentionsMorningCall && !mentionsTimer && !mentionsAlarm) return null;

        if ((text.contains("취소") || text.contains("꺼") || text.contains("삭제") || text.contains("해제") || text.contains("중지"))) {
            if (mentionsTimer) return cancelTimer(ctx);
            if (mentionsMorningCall || mentionsAlarm) return cancelMorningCall(ctx);
        }

        // Pattern 1: Relative duration ("30초 뒤", "1분 30초 후", "3분 타이머", "10분 뒤에 알람")
        int relSeconds = parseRelativeSeconds(text);
        if (relSeconds > 0) {
            if (mentionsTimer && !mentionsMorningCall) {
                setStockTimer(ctx, relSeconds, "타이머");
                return formatDurationKorean(relSeconds) + " 타이머를 바로 시작했어요!";
            }
            // Relative "30초 뒤 알람" or "1분 뒤 모닝콜" -> exact alarm with proper label!
            String kind = mentionsMorningCall ? "모닝콜" : "알람";
            scheduleMorningCallInSeconds(ctx, relSeconds, kind);
            return formatDurationKorean(relSeconds) + " 뒤에 울리도록 " + kind + "을 예약했어요!";
        }

        // Pattern 2: Clock time ("오전 7시 반", "아침 7시 30분", "오후 3시", "19시 20분")
        int[] hm = parseClockHourMinute(text);
        if (hm != null) {
            int h = hm[0];
            int m = hm[1];
            String hmStr = String.format(Locale.KOREAN, "%d시 %s", h, m == 0 ? "" : (m + "분")).trim();
            if (mentionsMorningCall) {
                scheduleMorningCall(ctx, h, m, "모닝콜");
                return hmStr + "에 캐릭터 AI 모닝콜을 예약했어요! 화면에 표시해 둘게요.";
            } else {
                setStockAlarm(ctx, h, m, "알람");
                // Also arm AI Morning Call if user asked to wake up
                return hmStr + "에 삼성 시계 알람을 맞춰 뒀어요!";
            }
        }
        return null;
    }

    private static int parseRelativeSeconds(String text) {
        int total = 0;
        Matcher mh = Pattern.compile("(\\d+)\\s*시간").matcher(text);
        if (mh.find()) total += Integer.parseInt(mh.group(1)) * 3600;
        Matcher mm = Pattern.compile("(\\d+)\\s*분").matcher(text);
        if (mm.find()) total += Integer.parseInt(mm.group(1)) * 60;
        Matcher ms = Pattern.compile("(\\d+)\\s*초").matcher(text);
        if (ms.find()) total += Integer.parseInt(ms.group(1));
        if (total == 0 && text.contains("반")) {
            if (text.contains("한 시간 반") || text.contains("1시간 반")) total = 5400;
        }
        // Only treat as relative if NOT a clock time ("7시 30분") unless "뒤/후/타이머" is present
        boolean hasClockHour = Pattern.compile("\\d+\\s*시(?!간)").matcher(text).find();
        if (hasClockHour && !text.contains("뒤") && !text.contains("후") && !text.contains("타이머")) {
            return 0;
        }
        return total;
    }

    private static int[] parseClockHourMinute(String text) {
        Matcher m = Pattern.compile("(\\d{1,2})\\s*시(?!간)(?:\\s*(\\d{1,2})\\s*분)?").matcher(text);
        if (!m.find()) return null;
        int hour = Integer.parseInt(m.group(1));
        int min = (m.group(2) != null) ? Integer.parseInt(m.group(2)) : 0;
        if (min == 0 && text.contains("시 반")) min = 30;
        boolean pm = text.contains("오후") || text.contains("저녁") || text.contains("밤");
        boolean am = text.contains("오전") || text.contains("아침") || text.contains("새벽");
        if (pm && hour >= 1 && hour <= 11) hour += 12;
        if (am && hour == 12) hour = 0;
        if (hour < 0 || hour > 23 || min < 0 || min > 59) return null;
        return new int[]{hour, min};
    }

    private static PendingIntent buildMorningCallPendingIntent(Context ctx, String label) {
        Intent i = new Intent(ctx.getApplicationContext(), MorningCallReceiver.class);
        i.putExtra(MorningCallReceiver.EXTRA_LABEL, label);
        return PendingIntent.getBroadcast(
                ctx.getApplicationContext(),
                REQ_MORNING_CALL,
                i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static String formatDurationKorean(int totalSec) {
        int h = totalSec / 3600;
        int m = (totalSec % 3600) / 60;
        int s = totalSec % 60;
        StringBuilder sb = new StringBuilder();
        if (h > 0) sb.append(h).append("시간 ");
        if (m > 0) sb.append(m).append("분 ");
        if (s > 0 || sb.length() == 0) sb.append(s).append("초");
        return sb.toString().trim();
    }
}
