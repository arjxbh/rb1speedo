package club.midlife.rb1speed;

import android.content.Context;
import android.content.SharedPreferences;
import java.time.LocalDate;
import java.util.Locale;

final class Maintenance {
    final SharedPreferences prefs;
    Maintenance(Context context) { prefs = context.getSharedPreferences("drivePeak", 0); }

    boolean configured() { return prefs.contains("odometer"); }
    boolean km() { return prefs.getBoolean("km", false); }
    String unit() { return km() ? "km" : "mi"; }
    double display(double miles) { return km() ? miles * MaintenanceItem.KM_PER_MILE : miles; }
    double miles(double value) { return km() ? value / MaintenanceItem.KM_PER_MILE : value; }
    String format(double miles) { return String.format(Locale.US, "%,.1f %s", display(miles), unit()); }
    double number(String key) { return Double.longBitsToDouble(prefs.getLong(key, 0)); }
    double odometer() { return number("odometer"); }
    double interval(MaintenanceItem item) { return number(item.name() + ".interval"); }
    double serviced(MaintenanceItem item) { return number(item.name() + ".service"); }

    void odometer(double miles) {
        SharedPreferences.Editor edit = prefs.edit().putLong("odometer", Double.doubleToLongBits(miles));
        if (!configured()) edit.putLong("startDay", LocalDate.now().toEpochDay());
        edit.apply();
    }

    void service(MaintenanceItem item, double interval, double serviced) {
        prefs.edit().putLong(item.name() + ".interval", Double.doubleToLongBits(interval))
            .putLong(item.name() + ".service", Double.doubleToLongBits(serviced)).apply();
    }

    LocalDate serviceDay(MaintenanceItem item) {
        return LocalDate.ofEpochDay(prefs.getLong(item.name() + ".day", prefs.getLong("startDay", 0)));
    }
    void serviceDay(MaintenanceItem item, LocalDate day) {
        prefs.edit().putLong(item.name() + ".day", day.toEpochDay()).apply();
    }
    boolean due(MaintenanceItem item, LocalDate today) {
        if (!configured()) return false;
        if (item == MaintenanceItem.PRESSURE)
            return prefs.getBoolean("weather", false) && prefs.getBoolean("pressureDue", false);
        if (item.distanceBased()) return MaintenanceItem.mileageDue(odometer(), serviced(item), interval(item));
        return !today.isBefore(item.nextDate(serviceDay(item)));
    }
    String details(MaintenanceItem item) {
        if (item == MaintenanceItem.PRESSURE) {
            if (!prefs.getBoolean("weather", false)) return "Weather reminders are off.";
            if (prefs.getBoolean("pressureDue", false))
                return "Local daily average temperatures shifted by at least 10°C (18°F) within a week. Check cold tire pressures against the vehicle placard.";
            return prefs.contains("weatherDay") ? "Last weather check: " + LocalDate.ofEpochDay(prefs.getLong("weatherDay", 0))
                : "Waiting for a GPS fix and internet access to check local weather.";
        }
        if (item.distanceBased()) {
            if (interval(item) <= 0) return "Set a service interval.";
            double next = serviced(item) + interval(item);
            if (Math.abs(next - odometer()) < 0.000001) return "Due now at " + format(next);
            return "Due at " + format(next) + " · " + format(Math.abs(next - odometer()))
                + (next > odometer() ? " remaining" : " overdue");
        }
        return "Due " + item.nextDate(serviceDay(item)) + " · every " + (item.years == 1 ? "year" : "2 years");
    }
}
