package com.dyahn.flipcover;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Zero-API-key real-time weather lookup for ANY Korean (시/구/동/읍/면/역) or global location
 * using Open-Meteo Geocoding + OpenStreetMap Nominatim fallback + Open-Meteo Forecast API.
 */
public final class CharmWeatherTools {
    private static final String TAG = "CharmWeatherTools";
    private static volatile String cachedCoverWeather = "";
    private static volatile long cachedCoverWeatherAtMs = 0L;
    private static volatile boolean coverWeatherFetching = false;

    public interface WeatherCallback {
        void onWeatherUpdated(String brief);
    }

    public static String getCachedCoverWeather() {
        return cachedCoverWeather;
    }

    public static void refreshCoverWeatherAsync(String location, WeatherCallback cb) {
        long now = System.currentTimeMillis();
        if (!cachedCoverWeather.isEmpty() && (now - cachedCoverWeatherAtMs < 20 * 60 * 1000L)) {
            if (cb != null) cb.onWeatherUpdated(cachedCoverWeather);
            return;
        }
        if (coverWeatherFetching) return;
        coverWeatherFetching = true;
        final String loc = (location != null && !location.trim().isEmpty()) ? location.trim() : "서울";
        new Thread(() -> {
            try {
                GeoPoint geo = resolveLocation(loc);
                if (geo == null) return;
                String url = String.format(Locale.US,
                        "https://api.open-meteo.com/v1/forecast?latitude=%.5f&longitude=%.5f"
                                + "&current=temperature_2m,weather_code&timezone=auto",
                        geo.lat, geo.lon);
                String resp = httpGet(url);
                if (resp == null || resp.isEmpty()) return;
                JSONObject cur = new JSONObject(resp).optJSONObject("current");
                if (cur == null) return;
                double temp = cur.optDouble("temperature_2m", Double.NaN);
                int code = cur.optInt("weather_code", 0);
                if (!Double.isNaN(temp)) {
                    String brief = weatherCodeToEmoji(code) + " "
                            + String.format(Locale.KOREAN, "%.0f° ", temp)
                            + weatherCodeToKorean(code);
                    cachedCoverWeather = brief;
                    cachedCoverWeatherAtMs = System.currentTimeMillis();
                    if (cb != null) cb.onWeatherUpdated(brief);
                }
            } catch (Exception e) {
                Log.w(TAG, "refreshCoverWeatherAsync failed", e);
            } finally {
                coverWeatherFetching = false;
            }
        }, "FlipCharm-CoverWeather").start();
    }

    private static String weatherCodeToEmoji(int code) {
        if (code == 0) return "☀️";
        if (code <= 2) return "🌤";
        if (code == 3) return "☁️";
        if (code == 45 || code == 48) return "🌫";
        if (code >= 51 && code <= 67) return "🌧";
        if (code >= 71 && code <= 77) return "❄️";
        if (code >= 80 && code <= 82) return "🌦";
        if (code >= 85 && code <= 86) return "🌨";
        if (code >= 95) return "⛈";
        return "🌤";
    }

    private static final class GeoPoint {
        final double lat;
        final double lon;
        final String label;

        GeoPoint(double lat, double lon, String label) {
            this.lat = lat;
            this.lon = lon;
            this.label = label;
        }
    }

    public static String getWeather(String rawLocation, int daysAhead) {
        String loc = (rawLocation != null && !rawLocation.trim().isEmpty())
                ? rawLocation.trim() : "서울";
        int offset = Math.max(0, Math.min(2, daysAhead));

        try {
            GeoPoint geo = resolveLocation(loc);
            if (geo == null) {
                return "'" + loc + "' 지역의 위치 좌표를 찾지 못했습니다. 가까운 시나 구 이름으로 다시 물어봐 주세요.";
            }

            String forecastUrl = String.format(Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.5f&longitude=%.5f"
                            + "&current=temperature_2m,relative_humidity_2m,apparent_temperature,precipitation,weather_code,wind_speed_10m"
                            + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"
                            + "&timezone=auto&forecast_days=3",
                    geo.lat, geo.lon);

            String resp = httpGet(forecastUrl);
            if (resp == null || resp.isEmpty()) {
                return geo.label + " 날씨 서버 응답이 지연되고 있습니다. 잠시 후 다시 시도해 주세요.";
            }

            JSONObject root = new JSONObject(resp);
            JSONObject cur = root.optJSONObject("current");
            JSONObject daily = root.optJSONObject("daily");

            if (offset == 0 && cur != null) {
                double temp = cur.optDouble("temperature_2m", Double.NaN);
                double feels = cur.optDouble("apparent_temperature", Double.NaN);
                int humidity = cur.optInt("relative_humidity_2m", -1);
                int wcode = cur.optInt("weather_code", -1);
                double wind = cur.optDouble("wind_speed_10m", Double.NaN);

                StringBuilder sb = new StringBuilder();
                sb.append(geo.label).append(" 현재 날씨는 ").append(weatherCodeToKorean(wcode));
                if (!Double.isNaN(temp)) {
                    sb.append(", 기온 ").append(String.format(Locale.KOREAN, "%.1f도", temp));
                }
                if (!Double.isNaN(feels)) {
                    sb.append("(체감 ").append(String.format(Locale.KOREAN, "%.1f도", feels)).append(")");
                }
                if (humidity >= 0) {
                    sb.append(", 습도 ").append(humidity).append("%");
                }
                if (!Double.isNaN(wind)) {
                    sb.append(", 풍속 ").append(String.format(Locale.KOREAN, "%.1fkm/h", wind));
                }
                if (daily != null) {
                    JSONArray mins = daily.optJSONArray("temperature_2m_min");
                    JSONArray maxs = daily.optJSONArray("temperature_2m_max");
                    JSONArray probs = daily.optJSONArray("precipitation_probability_max");
                    if (mins != null && maxs != null && mins.length() > 0 && maxs.length() > 0) {
                        sb.append(". 오늘 최저 ")
                                .append(String.format(Locale.KOREAN, "%.0f도", mins.optDouble(0)))
                                .append(", 최고 ")
                                .append(String.format(Locale.KOREAN, "%.0f도", maxs.optDouble(0)));
                    }
                    if (probs != null && probs.length() > 0) {
                        sb.append(", 강수확률 ").append(probs.optInt(0, 0)).append("%");
                    }
                }
                sb.append("입니다.");
                return sb.toString();
            }

            if (daily != null) {
                JSONArray codes = daily.optJSONArray("weather_code");
                JSONArray mins = daily.optJSONArray("temperature_2m_min");
                JSONArray maxs = daily.optJSONArray("temperature_2m_max");
                JSONArray probs = daily.optJSONArray("precipitation_probability_max");
                String dayLabel = (offset == 1) ? "내일" : "모레";
                if (codes != null && codes.length() > offset) {
                    String cond = weatherCodeToKorean(codes.optInt(offset, -1));
                    double mn = (mins != null && mins.length() > offset) ? mins.optDouble(offset, 0) : 0;
                    double mx = (maxs != null && maxs.length() > offset) ? maxs.optDouble(offset, 0) : 0;
                    int prob = (probs != null && probs.length() > offset) ? probs.optInt(offset, 0) : 0;
                    return String.format(Locale.KOREAN,
                            "%s %s 날씨는 %s, 최저 %.0f도, 최고 %.0f도, 강수확률 %d%%입니다.",
                            geo.label, dayLabel, cond, mn, mx, prob);
                }
            }

            return geo.label + " 날씨 정보를 불러오지 못했습니다.";
        } catch (Exception e) {
            Log.e(TAG, "getWeather failed for " + loc, e);
            return loc + " 날씨 조회 중 네트워크 오류가 발생했습니다.";
        }
    }

    private static GeoPoint resolveLocation(String query) {
        // 1. Try Open-Meteo Geocoding first (very fast for cities/districts)
        GeoPoint gp = queryOpenMeteoGeo(query);
        if (gp != null) return gp;

        // 2. Fallback to OpenStreetMap Nominatim (handles every Korean 구/동/읍/면/역/랜드마크!)
        gp = queryNominatim(query);
        if (gp != null) return gp;

        // 3. If multi-word Korean address (e.g. "경기도 성남시 분당구 정자동"), try shorter tokens
        String[] parts = query.split("\\s+");
        if (parts.length > 1) {
            gp = queryNominatim(parts[parts.length - 1]);
            if (gp != null) return gp;
            gp = queryOpenMeteoGeo(parts[0]);
            if (gp != null) return gp;
        }
        return null;
    }

    private static GeoPoint queryOpenMeteoGeo(String q) {
        try {
            String enc = URLEncoder.encode(q, "UTF-8");
            String url = "https://geocoding-api.open-meteo.com/v1/search?name="
                    + enc + "&count=5&language=ko&format=json";
            String resp = httpGet(url);
            if (resp == null || resp.isEmpty()) return null;
            JSONObject obj = new JSONObject(resp);
            JSONArray arr = obj.optJSONArray("results");
            if (arr == null || arr.length() == 0) return null;

            // Prefer South Korea (KR) result when Korean characters are in query
            boolean hasHangul = containsHangul(q);
            JSONObject best = arr.getJSONObject(0);
            if (hasHangul) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject item = arr.getJSONObject(i);
                    if ("KR".equalsIgnoreCase(item.optString("country_code", ""))) {
                        best = item;
                        break;
                    }
                }
            }
            double lat = best.getDouble("latitude");
            double lon = best.getDouble("longitude");
            String name = best.optString("name", q);
            return new GeoPoint(lat, lon, name);
        } catch (Exception e) {
            Log.w(TAG, "Open-Meteo geo failed for " + q, e);
            return null;
        }
    }

    private static GeoPoint queryNominatim(String q) {
        try {
            String enc = URLEncoder.encode(q, "UTF-8");
            String url = "https://nominatim.openstreetmap.org/search?q="
                    + enc + "&format=json&limit=1&accept-language=ko";
            String resp = httpGet(url);
            if (resp == null || resp.isEmpty()) return null;
            JSONArray arr = new JSONArray(resp);
            if (arr.length() == 0) return null;
            JSONObject best = arr.getJSONObject(0);
            double lat = Double.parseDouble(best.getString("lat"));
            double lon = Double.parseDouble(best.getString("lon"));
            String name = best.optString("name", q);
            if (name.isEmpty()) name = q;
            return new GeoPoint(lat, lon, name);
        } catch (Exception e) {
            Log.w(TAG, "Nominatim geo failed for " + q, e);
            return null;
        }
    }

    private static boolean containsHangul(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0xAC00 && c <= 0xD7A3) return true;
        }
        return false;
    }

    private static String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(4500);
            conn.setRequestProperty("User-Agent", "FlipCharm/8.0 (Android)");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
                return sb.toString();
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String weatherCodeToKorean(int code) {
        switch (code) {
            case 0: return "맑음";
            case 1: return "대체로 맑음";
            case 2: return "구름 조금";
            case 3: return "흐림";
            case 45:
            case 48: return "안개";
            case 51:
            case 53:
            case 55: return "이슬비";
            case 56:
            case 57: return "진눈깨비";
            case 61: return "약한 비";
            case 63: return "비";
            case 65: return "강한 비";
            case 66:
            case 67: return "어는 비";
            case 71: return "약한 눈";
            case 73: return "눈";
            case 75: return "강한 눈";
            case 77: return "싸락눈";
            case 80:
            case 81:
            case 82: return "소나기";
            case 85:
            case 86: return "눈보라";
            case 95:
            case 96:
            case 99: return "뇌우";
            default: return "맑음";
        }
    }
}
