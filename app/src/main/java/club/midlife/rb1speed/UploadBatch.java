package club.midlife.rb1speed;

import java.io.*;

/** The job budget is a soft limit. Network, power, heat and OS stops are hard limits. */
abstract class UploadBatch {
    static final long WINDOW_MS = 7 * 60 * 1000L;
    static final class Yield extends Exception {}
    static final class Paused extends Exception {}
    static final class Retryable extends IOException {
        Retryable(IOException cause) { super(cause); }
    }
    interface Clip {
        // Reconcile with the server before each attempt. Null means already verified.
        boolean[] uploaded() throws Exception;
        void put(int partNumber) throws Exception;
        void complete() throws Exception;
    }

    private final long deadline;
    UploadBatch(long started) { deadline = started + WINDOW_MS; }
    abstract long elapsed();
    abstract void checkSafety() throws Paused;
    abstract void backoff(int attempt) throws InterruptedException;

    void beforeWork() throws Paused, Yield {
        checkSafety();
        if (elapsed() >= deadline) throw new Yield();
    }

    // Only a hard stop may interrupt an in-flight PUT. Discarding a partial
    // request costs up to 32 MiB even if S3 already received most of its bytes.
    void writePart(RandomAccessFile input, OutputStream output, long remaining) throws IOException, Paused {
        byte[] buffer = new byte[65536];
        while (remaining > 0) {
            checkSafety();
            int n = input.read(buffer, 0, (int)Math.min(buffer.length, remaining));
            if (n < 0) throw new EOFException();
            output.write(buffer, 0, n);
            remaining -= n;
        }
    }

    void transfer(Clip clip) throws Exception {
        for (int attempt = 0; ; attempt++) {
            beforeWork();
            try {
                boolean[] uploaded = clip.uploaded();
                if (uploaded == null) return;
                for (int i = 0; i < uploaded.length; i++) {
                    if (uploaded[i]) continue;
                    beforeWork();
                    clip.put(i + 1);
                }
                // Even if the final PUT crossed the soft limit, finish this clip.
                checkSafety();
                clip.complete();
                return;
            } catch (Retryable e) {
                if (attempt >= 2) throw e;
                beforeWork();
                backoff(attempt);
            }
        }
    }
}
