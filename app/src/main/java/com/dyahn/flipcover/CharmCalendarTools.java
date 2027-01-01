package com.dyahn.flipcover;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CalendarContract;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * Queries Android CalendarContract.Instances (handles recurring events cleanly)
 * for voice schedule briefings and smart AI morning calls.
 */
public final class CharmCalendarTools {
    private static final String TAG = "CharmCalendarTools";

    public static String getScheduleForDayOffset(Context ctx, int daysAhead) {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return "캘린더 권한이 아직 허용되지 않았어요. FlipCharm 앱 설정 탭에서 캘린더 권한을 허용해 주세요.";
        }
        int offset = Math.max(-1, Math.min(14, daysAhead));
        Calendar start = Calendar.getInstance();
        start.add(Calendar.DAY_OF_YEAR, offset);
        start.set(Calendar.HOUR_OF_DAY, 0);
        start.set(Calendar.MINUTE, 0);
        start.set(Calendar.SECOND, 0);
        start.set(Calendar.MILLISECOND, 0);

        Calendar end = (Calendar) start.clone();
        end.set(Calendar.HOUR_OF_DAY, 23);
        end.set(Calendar.MINUTE, 59);
        end.set(Calendar.SECOND, 59);
        end.set(Calendar.MILLISECOND, 999);

        String dayLabel = (offset == 0) ? "오늘"
                : (offset == 1 ? "내일"
                : new SimpleDateFormat("M월 d일(E)", Locale.KOREAN).format(start.getTime()));

        String[] projection = new String[]{
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.ALL_DAY
        };
        Uri.Builder ub = CalendarContract.Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(ub, start.getTimeInMillis());
        ContentUris.appendId(ub, end.getTimeInMillis());

        StringBuilder sb = new StringBuilder();
        int count = 0;
        SimpleDateFormat timeFmt = new SimpleDateFormat("a h시 m분", Locale.KOREAN);

        try (Cursor cur = ctx.getContentResolver().query(
                ub.build(), projection, null, null, CalendarContract.Instances.DTSTART + " ASC")) {
            if (cur != null && cur.moveToFirst()) {
                do {
                    String title = cur.getString(0);
                    long begin = cur.getLong(1);
                    int allDay = cur.getInt(2);
                    if (title == null || title.trim().isEmpty()) continue;
                    if (count > 0) sb.append(", ");
                    if (allDay == 1) {
                        sb.append("종일 '").append(title.trim()).append("'");
                    } else {
                        sb.append(timeFmt.format(new Date(begin))).append(" '").append(title.trim()).append("'");
                    }
                    count++;
                } while (cur.moveToNext() && count < 8);
            }
        } catch (Exception e) {
            Log.e(TAG, "Calendar query failed", e);
            return "캘린더를 읽는 중 오류가 발생했습니다.";
        }

        if (count == 0) {
            return dayLabel + " 등록된 일정이 없습니다.";
        }
        return dayLabel + " 일정은 총 " + count + "개입니다: " + sb;
    }

    public static String getBriefTodayScheduleOrEmpty(Context ctx) {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return "";
        }
        String res = getScheduleForDayOffset(ctx, 0);
        if (res.contains("없습니다") || res.contains("오류") || res.contains("권한")) return "";
        return res;
    }
}
