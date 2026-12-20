package club.midlife.rb1speed;

import android.app.job.*;
import android.content.*;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.*;
import android.os.*;
import android.util.Base64;
import org.json.*;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.concurrent.ThreadLocalRandom;

/** Bounded persisted jobs upload through a selected Wi-Fi network, even with the screen off. */
public final class UploadJob extends JobService {
    private static final UploadSchedule SCHEDULE = new UploadSchedule();
    private volatile boolean cancelled;
    private volatile HttpURLConnection uploading;
    private int activeId;
    private long checkedAt;
    private boolean lastAllowed;

    private static UploadSchedule.Jobs jobs(Context context) {
        final JobScheduler scheduler = (JobScheduler)context.getSystemService(JOB_SCHEDULER_SERVICE);
        final ComponentName component = new ComponentName(context, UploadJob.class);
        return new UploadSchedule.Jobs() {
            public boolean pending(int id) { return scheduler.getPendingJob(id) != null; }
            public boolean post(int id, long latencyMs) {
                JobInfo.Builder job = new JobInfo.Builder(id, component)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                    .setRequiresBatteryNotLow(true).setPersisted(true);
                if (id == UploadSchedule.PERIODIC) job.setPeriodic(15 * 60 * 1000L);
                else job.setMinimumLatency(latencyMs).setBackoffCriteria(60000, JobInfo.BACKOFF_POLICY_EXPONENTIAL);
                return scheduler.schedule(job.build()) == JobScheduler.RESULT_SUCCESS;
            }
        };
    }
    static void schedule(Context context, boolean now) { SCHEDULE.request(jobs(context), now); }
    static Network wifi(Context context) {
        ConnectivityManager manager = (ConnectivityManager)context.getSystemService(CONNECTIVITY_SERVICE);
        for (Network network : manager.getAllNetworks()) if (eligible(manager.getNetworkCapabilities(network))) return network;
        return null;
    }
    private static boolean eligible(NetworkCapabilities c) {
        return c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }
    static void powerChanged(Context context, boolean plugged) {
        SharedPreferences p = context.getSharedPreferences("dashcam", 0);
        if (p.contains("uploadWasPlugged") && p.getBoolean("uploadWasPlugged", false) == plugged &&
            (plugged || p.getLong("uploadDeadline", 0) != 0)) return;
        SharedPreferences.Editor edit = p.edit();
        if (!plugged && (p.getBoolean("uploadWasPlugged", false) || p.getLong("uploadDeadline", 0) == 0))
            edit.putLong("uploadDeadline", System.currentTimeMillis() + DashcamPolicy.BATTERY_BUDGET_MS);
        edit.putBoolean("uploadWasPlugged", plugged).commit();
    }
    private void status(String text) { getSharedPreferences("dashcam", 0).edit().putString("uploadStatus", text).apply(); }
    private boolean allowed(Network network) {
        if (cancelled) return false;
        long elapsed = SystemClock.elapsedRealtime();
        if (elapsed - checkedAt < 1000) return lastAllowed;
        checkedAt = elapsed; lastAllowed = false;
        ConnectivityManager manager = (ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
        Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        boolean plugged = battery != null && battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        int level = battery == null ? 0 : battery.getIntExtra(BatteryManager.EXTRA_LEVEL, 0);
        int scale = battery == null ? 100 : battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        powerChanged(this, plugged);
        if (battery != null && battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) >= 450) return false;
        if (Build.VERSION.SDK_INT >= 29 && ((PowerManager)getSystemService(POWER_SERVICE)).getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE) return false;
        lastAllowed = DashcamPolicy.uploadAllowed(eligible(manager.getNetworkCapabilities(network)), plugged, scale > 0 ? level * 100 / scale : 0,
            System.currentTimeMillis(), getSharedPreferences("dashcam", 0).getLong("uploadDeadline", 0));
        return lastAllowed;
    }
    @Override public boolean onStartJob(final JobParameters params) {
        if (!SCHEDULE.start(params.getJobId())) return false;
        activeId = params.getJobId();
        cancelled = false; checkedAt = -1000; lastAllowed = false;
        final long started = SystemClock.elapsedRealtime();
        new Thread(new Runnable() { public void run() {
            boolean retry = false, yielded = false;
            try {
                ClipAssembler.enqueue(getApplicationContext(), true);
                runUploads(started);
            } catch (UploadBatch.Yield e) {
                status("Batch finished · resuming from saved parts");
                yielded = true;
            } catch (UploadBatch.Paused e) {
                if (!cancelled) status("Paused for Wi-Fi, battery or temperature · completed parts retained");
                retry = true;
            } catch (UploadBatch.Retryable e) {
                if (!cancelled) status("Transfer interrupted · Android will retry from saved parts");
                retry = true;
            } catch (Exception e) {
                boolean unauthorized = e instanceof DeviceAuth.ApiError && ((DeviceAuth.ApiError)e).status == 401;
                if (!cancelled) status(unauthorized ? "Pairing expired or revoked; pair this phone again"
                    : "Upload paused · will retry (" + e.getClass().getSimpleName() + ")");
                retry = !unauthorized;
            } finally {
                if (cancelled) status("Android paused the upload · completed parts retained");
                finishOnMainThread(params, yielded, retry);
            }
        }}, "dashcam-upload").start();
        return true;
    }
    private void finishOnMainThread(final JobParameters params, final boolean yielded, final boolean retry) {
        // Serialize with onStopJob. Android already owns the retry after a stop.
        new Handler(Looper.getMainLooper()).post(new Runnable() { public void run() {
            activeId = 0;
            boolean scheduled = SCHEDULE.finish(jobs(UploadJob.this), yielded, cancelled || retry);
            if (!cancelled) jobFinished(params, retry || !scheduled);
        }});
    }
    @Override public boolean onStopJob(JobParameters params) {
        if (activeId != params.getJobId()) return false;
        cancelled = true;
        HttpURLConnection c = uploading;
        if (c != null) c.disconnect();
        return true;
    }
    private void runUploads(long started) throws Exception {
        final Network network = wifi(this);
        if (network == null) { status("Waiting for unmetered Wi-Fi"); return; }
        final DeviceAuth auth = DeviceAuth.get(this);
        if (!auth.paired()) { status("Pair the phone to enable cloud copies"); return; }
        final UploadBatch batch = new UploadBatch(started) {
            long elapsed() { return SystemClock.elapsedRealtime(); }
            void checkSafety() throws Paused {
                if (!allowed(network)) throw new Paused();
            }
            void backoff(int attempt) throws InterruptedException {
                status("Transfer interrupted · checking saved parts before retry");
                long delay = 1000L << attempt;
                Thread.sleep(delay + ThreadLocalRandom.current().nextLong(delay));
            }
        };
        ClipStore store = ClipStore.get(this);
        for (JSONObject clip : store.clips()) {
            final String id = clip.optString("id"), path = "/v1/clips/" + id;
            if (!"READY".equals(clip.optString("state")) || !store.lease(id)) continue;
            try {
                if (clip.optInt("verified") != 0) {
                    if (clip.optInt("protected") != 0 && clip.optInt("remoteProtected") == 0) {
                        batch.beforeWork();
                        JSONObject protection = auth.api(network, path + "/protect", "POST", new JSONObject());
                        if (protection.optBoolean("verified")) store.remoteProtected(id); else store.unverified(id);
                    } continue;
                }
                batch.beforeWork();
                final File file = new File(clip.getString("path"));
                final JSONArray hashes = clip.has("hashes") ? new JSONArray(clip.getString("hashes")) : hashes(file, network);
                if (!clip.has("hashes")) store.hashes(id, hashes.toString());
                batch.beforeWork();
                auth.api(network, "/v1/clips", "POST", new JSONObject().put("id", id).put("size", file.length())
                    .put("startedAt", clip.getLong("started")).put("protected", clip.optInt("protected") != 0).put("partHashes", hashes));
                batch.transfer(new UploadBatch.Clip() {
                    public boolean[] uploaded() throws Exception {
                        JSONObject remote = auth.api(network, path + "/upload", "POST", new JSONObject());
                        if (remote.optBoolean("verified")) return null;
                        return acknowledged(remote.getJSONArray("parts"), hashes, file.length());
                    }
                    public void put(int number) throws Exception {
                        JSONObject signed = auth.api(network, path + "/parts/sign", "POST", new JSONObject().put("partNumber", number));
                        batch.beforeWork();
                        status("Uploading clip " + id.substring(0, 8) + " · part " + number + "/" + hashes.length());
                        upload(batch, network, file, (number - 1) * DashcamPolicy.PART_BYTES, signed);
                    }
                    public void complete() throws Exception {
                        JSONObject completion = new JSONObject().put("preview", preview(file));
                        batch.checkSafety();
                        JSONObject result = auth.api(network, path + "/complete", "POST", completion);
                        if (!result.optBoolean("verified")) throw new IOException("Remote copy not verified");
                    }
                });
                // Re-read protection: an incident may be saved while this file uploads.
                JSONObject latest = store.clip(id);
                if (latest != null && latest.optInt("protected") != 0) {
                    batch.checkSafety();
                    JSONObject protection = auth.api(network, path + "/protect", "POST", new JSONObject());
                    if (!protection.optBoolean("verified")) { store.unverified(id); continue; }
                    store.remoteProtected(id);
                }
                store.verified(id); status("Last cloud copy verified: " + id.substring(0, 8));
            } finally { store.release(id); }
        }
    }
    static boolean[] acknowledged(JSONArray parts, JSONArray hashes, long size) throws JSONException {
        boolean[] done = new boolean[hashes.length()];
        for (int j = 0; j < parts.length(); j++) {
            JSONObject part = parts.getJSONObject(j);
            int index = part.getInt("number") - 1;
            if (index < 0 || index >= done.length) continue;
            long length = Math.min(DashcamPolicy.PART_BYTES, size - index * DashcamPolicy.PART_BYTES);
            done[index] = length == part.optLong("size", -1) && hashes.getString(index).equals(part.optString("checksum"));
        }
        return done;
    }
    // Decode one sync frame locally. An unavailable codec or oversized preview
    // should never make a verified cloud copy depend on thumbnail generation.
    private static String preview(File file) {
        MediaMetadataRetriever retriever = null;
        Bitmap frame = null;
        try {
            retriever = new MediaMetadataRetriever();
            retriever.setDataSource(file.getAbsolutePath());
            if (Build.VERSION.SDK_INT >= 27) {
                frame = retriever.getScaledFrameAtTime(1000000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 256, 144);
            } else {
                frame = retriever.getFrameAtTime(1000000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if (frame != null) {
                    float scale = Math.min(256f / frame.getWidth(), 144f / frame.getHeight());
                    Bitmap scaled = Bitmap.createScaledBitmap(frame, Math.max(1, Math.round(frame.getWidth() * scale)),
                        Math.max(1, Math.round(frame.getHeight() * scale)), true);
                    if (scaled != frame) frame.recycle();
                    frame = scaled;
                }
            }
            if (frame == null) return null;
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            for (int quality : new int[]{60, 35}) {
                bytes.reset();
                if (frame.compress(Bitmap.CompressFormat.JPEG, quality, bytes) && bytes.size() <= 8192)
                    return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP);
            }
        } catch (RuntimeException ignored) {
            // Leave the preview absent, as on older phones.
        } finally {
            if (frame != null) frame.recycle();
            if (retriever != null) try { retriever.release(); } catch (Exception ignored) {}
        }
        return null;
    }
    private JSONArray hashes(File file, Network network) throws Exception {
        JSONArray hashes = new JSONArray(); byte[] buffer = new byte[65536];
        try (InputStream input = new FileInputStream(file)) {
            long left = file.length();
            while (left > 0) {
                MessageDigest digest = MessageDigest.getInstance("SHA-256"); long part = Math.min(left, DashcamPolicy.PART_BYTES);
                while (part > 0) {
                    if (!allowed(network)) throw new UploadBatch.Paused();
                    int n = input.read(buffer, 0, (int)Math.min(part, buffer.length)); if (n < 0) throw new EOFException();
                    digest.update(buffer, 0, n); part -= n; left -= n;
                }
                hashes.put(Base64.encodeToString(digest.digest(), Base64.NO_WRAP));
            }
        } return hashes;
    }
    private void upload(UploadBatch batch, Network network, File file, long offset, JSONObject signed) throws Exception {
        URL url = new URL(signed.getString("url"));
        if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null || url.getRef() != null ||
            (url.getPort() != -1 && url.getPort() != 443) ||
            !url.getHost().matches("[a-z0-9-]+[.]s3([.][a-z0-9-]+)?[.]amazonaws[.]com"))
            throw new IOException("Unexpected storage endpoint");
        long length = signed.getLong("length");
        if (length <= 0 || length != Math.min(DashcamPolicy.PART_BYTES, file.length() - offset))
            throw new IOException("Unexpected part length");
        String checksum = signed.getString("checksum");
        int status;
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            input.seek(offset);
            try {
                status = put(batch, network, url, input, length, checksum);
            } catch (IOException e) {
                batch.checkSafety();
                if (e instanceof EOFException || e instanceof javax.net.ssl.SSLHandshakeException) throw e;
                throw new UploadBatch.Retryable(e);
            }
        }
        if (status >= 200 && status < 300) return;
        IOException error = new IOException("Storage upload returned " + status);
        // S3 reports an incomplete body or a request timeout as 400. Refresh an
        // expired signed URL (403) through the authenticated API on the next attempt.
        if (status == 400 || status == 403 || status == 408 || status == 429 || status >= 500)
            throw new UploadBatch.Retryable(error);
        throw error;
    }
    private int put(UploadBatch batch, Network network, URL url, RandomAccessFile input, long remaining, String checksum)
            throws IOException, UploadBatch.Paused {
        HttpURLConnection connection = (HttpURLConnection)network.openConnection(url);
        uploading = connection;
        try {
            batch.checkSafety();
            connection.setConnectTimeout(15000); connection.setReadTimeout(20000); connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("PUT"); connection.setDoOutput(true);
            connection.setRequestProperty("x-amz-checksum-sha256", checksum);
            connection.setFixedLengthStreamingMode(remaining);
            try (OutputStream output = connection.getOutputStream()) {
                batch.writePart(input, output, remaining);
            }
            return connection.getResponseCode();
        } finally { uploading = null; connection.disconnect(); }
    }
}
