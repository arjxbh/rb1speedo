package club.midlife.rb1speed;

import java.io.*;
import java.util.*;
import static club.midlife.rb1speed.UploadSchedule.*;

public final class UploadTest {
    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }

    private static final class Jobs implements UploadSchedule.Jobs {
        final Map<Integer,Long> queued = new HashMap<Integer,Long>();
        int running;
        boolean reject;
        public boolean pending(int id) { return queued.containsKey(id); }
        public boolean post(int id, long delay) {
            check(running != id, "rescheduled the running job " + id);
            check(!pending(id), "replaced a pending job " + id);
            if (reject) return false;
            queued.put(id, delay);
            return true;
        }
    }
    private static void scheduling() {
        Jobs jobs = new Jobs();
        UploadSchedule schedule = new UploadSchedule();
        schedule.request(jobs, false);
        schedule.request(jobs, false);
        check(jobs.pending(PERIODIC) && jobs.queued.get(NORMAL) == 30000, "one fallback and one delayed upload");
        jobs.queued.clear();
        jobs.running = PERIODIC;
        check(schedule.start(PERIODIC), "watchdog starts");
        schedule.request(jobs, false);
        schedule.request(jobs, true);
        check(jobs.queued.isEmpty(), "assembler and manual requests must not interrupt a running periodic upload");
        check(!schedule.start(NORMAL), "overlap must not start two workers");
        check(schedule.finish(jobs, false, false) && jobs.pending(NORMAL), "coalesced work must not be lost");
        for (int id : new int[]{ NORMAL, NEXT, NORMAL, NEXT }) {
            jobs.running = id;
            check(jobs.queued.remove(id) != null && schedule.start(id), "continuation missing");
            check(schedule.finish(jobs, true, false) && jobs.queued.size() == 1, "yield schedules one new batch");
        }
        jobs.running = NORMAL;
        jobs.queued.clear();
        check(schedule.start(NORMAL), "one-off starts");
        schedule.request(jobs, true);
        check(schedule.finish(jobs, false, true) && jobs.queued.size() == 1 && jobs.pending(PERIODIC),
            "Android owns the retry after a stop or network failure");
        jobs.running = 0;
        schedule.request(jobs, false);
        schedule.request(jobs, true);
        schedule.request(jobs, true);
        check(jobs.queued.get(NEXT) == 0, "manual request can bypass an existing delayed job safely");
        jobs.queued.remove(NORMAL);
        schedule.request(jobs, true);
        check(jobs.queued.get(NORMAL) == 0, "manual request can bypass a delayed continuation");
        jobs.queued.clear();
        jobs.reject = true;
        check(schedule.start(NEXT) && !schedule.finish(jobs, true, false), "rejected handoff needs OS retry");
        check(schedule.start(PERIODIC) && schedule.finish(jobs, false, false), "an idle run does not schedule more work");
    }

    private static final class Batch extends UploadBatch {
        long now;
        boolean safe = true;
        int waits;
        Batch() { super(0); }
        long elapsed() { return now; }
        void checkSafety() throws Paused { if (!safe) throw new Paused(); }
        void backoff(int attempt) { check(waits++ == attempt, "wrong retry delay"); }
    }
    private static class Clip implements UploadBatch.Clip {
        final boolean[] saved;
        final List<Integer> puts = new ArrayList<Integer>();
        int lists, completed;
        Clip(int count) { saved = new boolean[count]; }
        public boolean[] uploaded() { lists++; return completed > 0 ? null : saved.clone(); }
        public void put(int part) throws Exception { puts.add(part); saved[part - 1] = true; }
        public void complete() {
            for (boolean part : saved) check(part, "attempted to complete with a missing part");
            completed++;
        }
    }

    private static void boundaries() throws Exception {
        final Batch batch = new Batch();
        batch.now = UploadBatch.WINDOW_MS - 1;
        final byte[] data = new byte[131083];
        new Random(1).nextBytes(data);
        File file = File.createTempFile("upload-test-", ".bin");
        try (final RandomAccessFile input = new RandomAccessFile(file, "rw")) {
            input.write(data);
            input.seek(0);
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream() {
                public void write(byte[] buffer, int offset, int count) {
                    super.write(buffer, offset, count);
                    batch.now += 10;
                }
            };
            Clip slow = new Clip(2) {
                public void put(int number) throws Exception {
                    batch.writePart(input, bytes, data.length);
                    super.put(number);
                }
            };
            try { batch.transfer(slow); throw new AssertionError("began another part past deadline"); }
            catch (UploadBatch.Yield expected) {}
            check(Arrays.equals(data, bytes.toByteArray()) && slow.puts.equals(Arrays.asList(1)) && slow.completed == 0,
                "the seven-minute limit must not truncate the in-flight part");
            input.seek(0);
            new Batch().transfer(slow);
            check(slow.puts.equals(Arrays.asList(1, 2)) && slow.completed == 1, "resume skips the first part");
            batch.now = 0;
            input.seek(0);
            ByteArrayOutputStream heat = new ByteArrayOutputStream() {
                public void write(byte[] buffer, int offset, int count) {
                    super.write(buffer, offset, count);
                    batch.safe = false;
                }
            };
            try { batch.writePart(input, heat, data.length); throw new AssertionError("ignored hard stop"); }
            catch (UploadBatch.Paused expected) {}
            check(heat.size() > 0 && heat.size() < data.length, "hard stops still interrupt a PUT");
        } finally { check(file.delete(), "fixture cleanup"); }

        final Batch last = new Batch();
        Clip one = new Clip(1) {
            public void put(int n) throws Exception { super.put(n); last.now = UploadBatch.WINDOW_MS; }
        };
        last.transfer(one);
        check(one.completed == 1, "verify a finished clip even if the last part crossed the deadline");
        try { last.beforeWork(); throw new AssertionError("started another clip past deadline"); }
        catch (UploadBatch.Yield expected) {}
    }

    private static void recovery() throws Exception {
        Batch batch = new Batch();
        Clip clip = new Clip(4) {
            public void put(int number) throws Exception {
                if (lists == 1) {
                    puts.add(number);
                    throw new UploadBatch.Retryable(new IOException("request timeout"));
                }
                super.put(number);
                if (lists == 2) throw new UploadBatch.Retryable(new IOException("response lost"));
            }
        };
        clip.saved[0] = clip.saved[1] = true;
        batch.transfer(clip);
        check(clip.puts.equals(Arrays.asList(3, 3, 4)) && clip.lists == 3 && batch.waits == 2 && clip.completed == 1,
            "refresh the list after failure, retry only missing parts");
        batch.transfer(clip);
        check(clip.completed == 1 && clip.puts.size() == 3, "verified upload must not be repeated");

        Clip offline = new Clip(1) {
            public void put(int n) throws Exception { throw new UploadBatch.Retryable(new IOException()); }
        };
        Batch failures = new Batch();
        try { failures.transfer(offline); throw new AssertionError("silently failed"); }
        catch (UploadBatch.Retryable expected) {}
        check(failures.waits == 2 && offline.lists == 3 && offline.completed == 0, "cap in-job retries");
        Clip permanent = new Clip(1) {
            public void put(int n) throws Exception { throw new IOException("bad destination"); }
        };
        try { new Batch().transfer(permanent); throw new AssertionError("ignored bad destination"); }
        catch (IOException expected) {}
        check(permanent.lists == 1 && permanent.completed == 0, "do not loop on non-transient errors");
    }

    public static void main(String[] args) throws Exception {
        scheduling();
        boundaries();
        recovery();
        System.out.println("Upload scheduling and resumable transfers: all checks passed");
    }
}
