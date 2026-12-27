package io.github.batterypulse.capture;

import android.app.job.JobParameters;
import android.app.job.JobService;

public class AutoCaptureJob extends JobService {

    @Override
    public boolean onStartJob(JobParameters params) {
        // If a manual capture is running, it covers this one.
        return CaptureRunner.start(this, true, () -> jobFinished(params, false));
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        boolean turnedOff = AutoCapture.intervalMin(this) <= 0;
        CaptureRunner.stopAuto(this, turnedOff ? null : "Android stopped the capture before it finished.");
        return false;
    }
}
