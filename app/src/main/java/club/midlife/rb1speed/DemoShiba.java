package club.midlife.rb1speed;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.widget.ImageView;

/** Pixel animation for the 40 dp Demo companion, advanced by the dashboard ticker. */
final class DemoShiba extends ImageView {
    private enum Pose {
        SIT("Seated Shiba Inu"), EAR("Shiba Inu lifting one ear"), TILT("Shiba Inu tilting its head"),
        CRUISE("Shiba Inu cruising"), BLINK("Shiba Inu blinking"), WAG("Shiba Inu wagging its tail"),
        PERK("Alert Shiba Inu perking its ears"), LEAN("Shiba Inu leaning into a turn"),
        FOLLOW(LEAN.description), TURN("Shiba Inu turning to curl up"), TUCK("Shiba Inu tucking its nose"),
        SLEEP("Sleeping Shiba Inu");

        final String description;
        Pose(String description) { this.description = description; }
    }

    private final BitmapDrawable[] frames = new BitmapDrawable[Pose.values().length];
    private Pose current;
    private boolean warningActive;
    private long perkUntil;

    DemoShiba(Context context) {
        super(context);
        setTag("demo-shiba");
        setScaleType(ScaleType.FIT_CENTER);
        setVisibility(GONE);
    }

    void update(boolean demo, long elapsed, boolean warning) {
        if (!demo) {
            if (current != null) setVisibility(GONE);
            current = null;
            warningActive = false;
            perkUntil = 0;
            return;
        }
        if (warning && !warningActive) perkUntil = elapsed + 650;
        warningActive = warning;
        Pose next = elapsed < perkUntil ? Pose.PERK : previewPose(elapsed);
        if (next == current) return;
        current = next;
        if (frames[next.ordinal()] == null) loadFrames();
        setImageDrawable(frames[next.ordinal()]);
        setContentDescription(next.description);
        setVisibility(VISIBLE);
    }

    private static Pose previewPose(long elapsed) {
        long phase = elapsed % 16000;
        if (phase < 200) return Pose.EAR;
        if (phase < 1050) return Pose.TILT;
        if (phase < 1550) return Pose.SIT;
        if ((phase >= 2400 && phase < 2570) || (phase >= 10600 && phase < 10770)) return Pose.BLINK;
        if (phase >= 3300 && phase < 3560) return Pose.WAG;
        if (phase >= 7200 && phase < 8700) {
            if (phase < 7390) return Pose.LEAN;
            return phase < 8510 ? Pose.FOLLOW : Pose.WAG;
        }
        if (phase >= 12000 && phase < 12320) return Pose.TURN;
        if (phase >= 12320 && phase < 12600) return Pose.TUCK;
        if (phase >= 12600) return Pose.SLEEP;
        return Pose.CRUISE;
    }

    private Bitmap sprite(String name) {
        int id = getResources().getIdentifier(name, "drawable", getContext().getPackageName());
        return BitmapFactory.decodeResource(getResources(), id);
    }

    private void loadFrames() {
        Bitmap sit = sprite("shiba_sit"), tilt = sprite("shiba_tilt"), sleep = sprite("shiba_sleep");
        for (Pose pose : Pose.values()) {
            Bitmap pixels;
            switch (pose) {
                case TILT: pixels = tilt; break;
                case SLEEP: pixels = sleep; break;
                case TUCK:
                case TURN: pixels = turningFrame(pose == Pose.TURN ? tilt : sleep, pose == Pose.TURN); break;
                default: pixels = seatedFrame(sit, pose);
            }
            BitmapDrawable drawable = new BitmapDrawable(getResources(), pixels);
            drawable.setFilterBitmap(false);
            frames[pose.ordinal()] = drawable;
        }
    }

    // Squash and face back over the shoulder, then lower into the existing sleeping silhouette.
    private static Bitmap turningFrame(Bitmap source, boolean upright) {
        int width = upright ? 27 : 34, height = upright ? 31 : 37;
        Bitmap frame = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int sx = x * 40 / width;
                frame.setPixel((40 - width) / 2 + x, 38 - height + y,
                    source.getPixel(upright ? 39 - sx : sx, y * 38 / height));
            }
        }
        return frame;
    }

    // Work on the original sprite grid so eyes, ears and tail can move independently of the paws.
    private static Bitmap seatedFrame(Bitmap sit, Pose pose) {
        Bitmap frame = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888);
        boolean resting = pose == Pose.CRUISE || pose == Pose.WAG || pose == Pose.BLINK;
        for (int y = 0; y < 40; y++) {
            for (int x = 0; x < 40; x++) {
                int color = sit.getPixel(x, y);
                if (Color.alpha(color) == 0) continue;
                int dx = 0, dy = 0;
                if (y < 10 && pose != Pose.PERK && (pose != Pose.EAR || x < 15))
                    dy = (10 - y) / 3;
                if (resting && color == 0xff282423 && y >= 12 && y <= 13) {
                    if (pose == Pose.BLINK || (x >= 16 && y == 12)) color = 0xffdc9858;
                }
                if (pose == Pose.BLINK && y == 14 && (x == 6 || x == 7 || x == 16 || x == 17))
                    color = 0xff583729;
                boolean tail = x >= 28 && y >= 13 && y <= 29 && x >= 28 + Math.max(0, y - 22) / 2;
                if ((pose == Pose.LEAN || pose == Pose.FOLLOW) && !tail)
                    dx = Math.min(3, Math.max(0, (32 - y) / 4));
                if ((pose == Pose.FOLLOW || pose == Pose.WAG) && tail)
                    dx = -Math.min(2, (30 - y) / 5);
                frame.setPixel(x + dx, y + dy, color);
            }
        }
        return frame;
    }
}
