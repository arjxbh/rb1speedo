package club.midlife.rb1speed;

/** One periodic fallback and at most one worker. Never replace a running job. */
final class UploadSchedule {
    static final int NORMAL = 82, PERIODIC = 83, NEXT = 84;
    interface Jobs {
        boolean pending(int id);
        boolean post(int id, long latencyMs);
    }

    private int running;
    private boolean requested;

    synchronized void request(Jobs jobs, boolean now) {
        if (running != PERIODIC && !jobs.pending(PERIODIC)) jobs.post(PERIODIC, 0);
        if (running != 0) {
            requested = true;
            return;
        }
        // A manual request can bypass backoff on either one-shot ID without replacing it.
        boolean next = jobs.pending(NEXT);
        if (!now && next) return;
        if (!jobs.pending(NORMAL)) jobs.post(NORMAL, now ? 0 : 30000);
        else if (now && !next) jobs.post(NEXT, 0);
    }

    synchronized boolean start(int id) {
        if (running != 0) {
            requested = true;
            return false;
        }
        running = id;
        requested = false;
        return true;
    }

    // A clean yield must not accumulate exponential failure backoff. Android can still
    // be finishing this job, so use the other one-shot ID for the next batch.
    synchronized boolean finish(Jobs jobs, boolean yielded, boolean stoppedOrFailed) {
        try {
            if (stoppedOrFailed || !(yielded || requested)) return true;
            int next = running == NORMAL ? NEXT : NORMAL;
            return jobs.pending(next) || jobs.post(next, 5000);
        } finally {
            running = 0;
            requested = false;
        }
    }
}
