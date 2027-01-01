package club.midlife.rb1speed;

import java.time.LocalDate;

enum MaintenanceItem {
    OIL("Oil change"), AIR("Air filter"), CABIN("Cabin filter", 1), ROTATION("Tire rotation"),
    TRANSMISSION("Transmission fluid"), COOLANT("Coolant"), BRAKE("Brake fluid", 2), PRESSURE("Tire pressure");

    final String title;
    final int years;
    MaintenanceItem(String title) { this(title, 0); }
    MaintenanceItem(String title, int years) { this.title = title; this.years = years; }
    boolean distanceBased() { return years == 0 && this != PRESSURE; }

    String previewDetails() {
        if (this == PRESSURE) return "Demo preview · A seasonal temperature swing triggers a reminder to check cold tire pressures.";
        if (distanceBased()) return "Demo preview · This light comes on when the odometer reaches the service interval you set for " + title.toLowerCase(java.util.Locale.US) + ".";
        return "Demo preview · This light comes on " + (years == 1 ? "one year" : "two years") + " after the last service.";
    }

    static final double KM_PER_MILE = 1.609344;
    static boolean mileageDue(double odometer, double serviced, double interval) {
        return interval > 0 && odometer >= serviced + interval;
    }
    LocalDate nextDate(LocalDate serviced) { return serviced.plusYears(years); }

    static boolean temperatureSwing(double prior, double latest) {
        return Double.isFinite(prior) && Double.isFinite(latest) && Math.abs(prior - latest) >= 10;
    }
}
