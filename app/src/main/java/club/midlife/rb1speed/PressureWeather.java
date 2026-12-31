package club.midlife.rb1speed;

import android.location.Location;
import android.os.Handler;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Locale;

/** Optional local forecast. Only a rounded location is sent, at most once per successful day. */
final class PressureWeather {
    private final Handler main;
    private long retryAt;
    PressureWeather(Handler main) { this.main = main; }

    void check(final Maintenance state, Location fix) {
        long now = SystemClock.elapsedRealtime();
        if (now < retryAt || !state.configured() || !state.prefs.getBoolean("weather", false)) return;
        final long today = LocalDate.now(ZoneOffset.UTC).toEpochDay();
        if (state.prefs.getLong("weatherDay", -1) == today) return;
        retryAt = now + 30 * 60 * 1000L;
        final long checked = state.prefs.getLong("pressureChecked", -1);
        final String url = String.format(Locale.US, "https://api.open-meteo.com/v1/forecast?latitude=%.1f&longitude=%.1f&daily=temperature_2m_mean&past_days=7&forecast_days=1&timezone=GMT",
            fix.getLatitude(), fix.getLongitude());
        new Thread(new Runnable() { public void run() {
            try {
                final boolean swing = swing(url, today, checked);
                main.post(new Runnable() { public void run() {
                    if (!state.prefs.getBoolean("weather", false) || checked != state.prefs.getLong("pressureChecked", -1)) return;
                    android.content.SharedPreferences.Editor edit = state.prefs.edit().putLong("weatherDay", today);
                    if (swing) edit.putBoolean("pressureDue", true);
                    edit.apply();
                }});
            } catch (Exception unavailable) { /* Keep the last reminder and retry on a later fix. */ }
        }}, "maintenance-weather").start();
    }

    private static boolean swing(String address, long today, long checked) throws Exception {
        HttpURLConnection connection = (HttpURLConnection)new URL(address).openConnection();
        connection.setConnectTimeout(8000); connection.setReadTimeout(8000);
        connection.setInstanceFollowRedirects(false);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), "UTF-8"))) {
            StringBuilder body = new StringBuilder();
            char[] buffer = new char[1024];
            int n;
            while ((n = reader.read(buffer)) != -1) {
                body.append(buffer, 0, n);
                if (body.length() > 32768) throw new java.io.IOException("Unexpected weather response");
            }
            JSONObject daily = new JSONObject(body.toString()).getJSONObject("daily");
            JSONArray dates = daily.getJSONArray("time"), temps = daily.getJSONArray("temperature_2m_mean");
            int last = dates.length() - 1;
            if (last < 1 || dates.length() != temps.length() || LocalDate.parse(dates.getString(last)).toEpochDay() != today
                    || !Double.isFinite(temps.optDouble(last))) throw new java.io.IOException("Incomplete weather data");
            for (int i = 0; i < last; i++) {
                long day = LocalDate.parse(dates.getString(i)).toEpochDay();
                if (day >= checked && day >= today - 7 && day < today &&
                        MaintenanceItem.temperatureSwing(temps.optDouble(i), temps.getDouble(last))) return true;
            }
            return false;
        } finally { connection.disconnect(); }
    }
}
