package club.midlife.rb1speed;

import java.time.LocalDate;

public final class MaintenanceTest {
    private static void check(boolean result) { if (!result) throw new AssertionError(); }
    public static void main(String[] args) {
        int distanceItems = 0;
        for (MaintenanceItem item : MaintenanceItem.values()) if (item.distanceBased()) distanceItems++;
        check(distanceItems == 5 && MaintenanceItem.values().length == 8);
        check(!MaintenanceItem.mileageDue(5000, 0, 0));
        check(!MaintenanceItem.mileageDue(5999, 1000, 5000));
        check(MaintenanceItem.mileageDue(6000, 1000, 5000));
        check(!MaintenanceItem.mileageDue(6000, 6000, 5000));
        DrivePeak trip = new DrivePeak();
        check(trip.observe(60, true, 1000, 1000) == 0);
        double miles = trip.observe(60, true, 2000, 2000);
        check(Math.abs(miles - 1.0 / 60) < 1e-9 && trip.observe(60, true, 2033, 2000) == 0);
        check(trip.observe(60, false, 2100, 2000) == 0 && trip.observe(60, true, 2300, 2300) == 0);
        LocalDate leap = LocalDate.of(2024, 2, 29);
        check(MaintenanceItem.CABIN.nextDate(leap).equals(LocalDate.of(2025, 2, 28)));
        check(MaintenanceItem.BRAKE.nextDate(leap).equals(LocalDate.of(2026, 2, 28)));
        check(MaintenanceItem.temperatureSwing(17, 7) && MaintenanceItem.temperatureSwing(-2, 8));
        check(!MaintenanceItem.temperatureSwing(16.9, 7) && !MaintenanceItem.temperatureSwing(Double.NaN, 7));
        System.out.println("Maintenance reminders: all checks passed");
    }
}
