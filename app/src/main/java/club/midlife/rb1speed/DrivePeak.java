package club.midlife.rb1speed;

/** Speed and distance for the current drive. Unknown GPS never proves that the vehicle has stopped. */
public final class DrivePeak {
    public static final long END_AFTER_MS = 3 * 60 * 1000L;
    private boolean powered, active;
    private double maximum = -1;
    private long parkedSince = -1, previous = -1;
    private int revision;
    private double miles, lastMph;
    private long measuredMs, lastFix = -1;

    public void power(boolean plugged) {
        if (powered == plugged) return;
        powered = plugged;
        if (plugged) parkedSince = -1;
        revision++;
    }
    public void observe(double mph, boolean freshLive, long now) {
        observe(mph, freshLive, now, now);
    }
    public double observe(double mph, boolean freshLive, long now, long fixMs) {
        double addedMiles = 0;
        long oldParked = parkedSince;
        if (previous >= 0 && (now < previous || now - previous >= SpeedReading.MAX_AGE_MS)) parkedSince = -1;
        previous = now;
        if (!freshLive || !Double.isFinite(mph) || mph < 0) {
            parkedSince = -1;
            lastFix = -1;
        }
        else {
            if (!active && mph > DriveSession.MOVING_MPH) {
                active = true; maximum = mph; revision++;
            }
            if (active) {
                // Integrate once per distinct fix. The dashboard may repaint many times between fixes.
                if (fixMs != lastFix) {
                    long interval = fixMs - lastFix;
                    if (lastFix >= 0 && interval > 0 && interval < SpeedReading.MAX_AGE_MS) {
                        addedMiles = (lastMph + mph) * 0.5 * interval / 3600000.0;
                        miles += addedMiles;
                        measuredMs += interval;
                        revision++;
                    }
                    lastFix = fixMs;
                    lastMph = mph;
                }
                if (mph > maximum) { maximum = mph; revision++; }
                if (!powered && mph <= DriveSession.MOVING_MPH) {
                    if (parkedSince < 0) parkedSince = now;
                    if (now - parkedSince >= END_AFTER_MS) {
                        active = false; maximum = -1; miles = 0; measuredMs = 0; lastFix = -1; parkedSince = -1; revision++;
                    }
                } else parkedSince = -1;
            }
        }
        if (oldParked != parkedSince) revision++;
        return addedMiles;
    }
    public double maximumMph() { return maximum; }
    public double distanceMiles() { return miles; }
    public long measuredMs() { return measuredMs; }
    public double averageMph() { return measuredMs > 0 ? miles * 3600000.0 / measuredMs : -1; }
    public boolean active() { return active; }
    public int revision() { return revision; }
    public void restore(double maximum, boolean active) {
        restore(maximum, active, 0, 0);
    }
    public void restore(double maximum, boolean active, double miles, long measuredMs) {
        // Fresh stationary fixes must establish any pending end timer after recreation.
        this.active = active && Double.isFinite(maximum) && maximum >= 0;
        this.maximum = this.active ? maximum : -1;
        boolean validTotals = this.active && Double.isFinite(miles) && miles >= 0 && measuredMs > 0;
        this.miles = validTotals ? miles : 0;
        this.measuredMs = validTotals ? measuredMs : 0;
        lastFix = -1;
        parkedSince = -1; previous = -1; revision++;
    }
}
