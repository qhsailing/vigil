package com.vigil.app;

import android.app.job.JobParameters;
import android.app.job.JobService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Zero-background, content-triggered {@link JobService} that wakes only when
 * {@code Settings.System.MILLET_NO_RESTRICT_APP} changes (or for a single backoff/boot check)
 * while the optional HyperOS GMS freeze guard is enabled.
 */
public final class GmsGuardJobService extends JobService {
    private record ActiveJob(long generation, AtomicBoolean stopped) { }

    private final ConcurrentHashMap<Integer, ActiveJob> activeJobs = new ConcurrentHashMap<>();

    @Override public boolean onStartJob(JobParameters params) {
        if (params == null) return false;
        if (!GmsFreezeGuard.isEnabled(this) || !GmsFreezeGuard.isHyperOsDevice()) {
            GmsFreezeGuard.setEnabled(this, false);
            return false;
        }
        int jobId = params.getJobId();
        long generation = GmsFreezeGuard.currentGeneration();
        AtomicBoolean stopped = new AtomicBoolean(false);
        ActiveJob current = new ActiveJob(generation, stopped);
        ActiveJob previous = activeJobs.put(jobId, current);
        if (previous != null) {
            previous.stopped().set(true);
        }
        GmsFreezeGuard.handleJobStart(this, params, generation, stopped, () -> activeJobs.remove(jobId, current));
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (params == null) return false;
        ActiveJob active = activeJobs.remove(params.getJobId());
        long generation = active != null ? active.generation() : GmsFreezeGuard.currentGeneration();
        if (active != null) {
            active.stopped().set(true);
        }
        return GmsFreezeGuard.handleJobStop(this, params, generation);
    }
}
