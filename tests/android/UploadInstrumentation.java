package club.midlife.rb1speed;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.os.*;
import java.util.Arrays;
import org.json.*;

/** Checks real Android part metadata and isolated scheduler registrations without a camera or account. */
public final class UploadInstrumentation extends Instrumentation {
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            exercise(getTargetContext());
            result.putString("stream", "Upload integration: all checks passed\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable e) {
            result.putString("stream", "Upload integration failed: " + android.util.Log.getStackTraceString(e));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private static void check(boolean value, String reason) { if (!value) throw new AssertionError(reason); }
    private static JSONObject part(int number, String checksum, long size) throws Exception {
        return new JSONObject().put("number", number).put("checksum", checksum).put("size", size);
    }
    private void exercise(Context app) throws Exception {
        long length = DashcamPolicy.PART_BYTES;
        JSONArray hashes = new JSONArray().put("first").put("second").put("third").put("last");
        JSONArray parts = new JSONArray().put(part(4, "last", 17)).put(part(1, "first", length))
            .put(part(2, "different", length)).put(part(3, "third", length - 1)).put(part(5, "unknown", length));
        check(Arrays.equals(UploadJob.acknowledged(parts, hashes, 3 * length + 17),
            new boolean[]{true, false, false, true}), "part number, checksum and size must agree before skipping a PUT");

        // Leave the app's actual jobs untouched. Separate namespaces require Android 14.
        if (Build.VERSION.SDK_INT < 34) return;
        final JobScheduler jobs = app.getSystemService(JobScheduler.class).forNamespace("rb1-upload-checks");
        Context isolated = new ContextWrapper(app) {
            @Override public Object getSystemService(String name) {
                return JOB_SCHEDULER_SERVICE.equals(name) ? jobs : super.getSystemService(name);
            }
        };
        try {
            UploadJob.schedule(isolated, false);
            JobInfo fallback = jobs.getPendingJob(UploadSchedule.PERIODIC);
            JobInfo batch = jobs.getPendingJob(UploadSchedule.NORMAL);
            check(fallback != null && fallback.isPeriodic() && fallback.getIntervalMillis() == 900000L,
                "periodic fallback missing");
            check(batch != null && !batch.isPeriodic() && batch.getMinLatencyMillis() == 30000, "one-shot missing");
            for (JobInfo job : new JobInfo[]{fallback, batch}) {
                check(job.isPersisted() && job.isRequireBatteryNotLow() &&
                    job.getNetworkType() == JobInfo.NETWORK_TYPE_UNMETERED, "upload constraints missing");
            }
            PersistableBundle marker = new PersistableBundle();
            marker.putBoolean("original", true);
            jobs.schedule(new JobInfo.Builder(UploadSchedule.PERIODIC, new ComponentName(app, UploadJob.class))
                .setPeriodic(900000L).setRequiresDeviceIdle(true).setExtras(marker).build());
            UploadJob.schedule(isolated, false);
            check(jobs.getPendingJob(UploadSchedule.PERIODIC).getExtras().getBoolean("original"),
                "repeated schedule replaced periodic job");
            check(jobs.getAllPendingJobs().size() == 2, "repeated schedule duplicated work");
        } finally { jobs.cancelAll(); }
    }
}
