package com.transistorsoft.tsbackgroundfetch;

import android.annotation.TargetApi;
import android.app.job.JobParameters;
import android.app.job.JobService;
import android.os.Build;
import android.os.PersistableBundle;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * Created by chris on 2018-01-11.
 */
@TargetApi(21)
public class FetchJobService extends JobService {

    // Queue of recently run jobs.
    private static final List<ExecutedJob> sExecutedJobs = new ArrayList<>();

    @Override
    public boolean onStartJob(final JobParameters params) {
        PersistableBundle extras = params.getExtras();
        long scheduleAt = extras.getLong("scheduled_at");
        long dt = System.currentTimeMillis() - scheduleAt;
        // Scheduled < 1s ago?  Ignore.
        if (dt < 1000) {
            // JobScheduler always immediately fires an initial event on Periodic jobs -- We IGNORE these.
            jobFinished(params, false);
            return false;
        }

        final String taskId = extras.getString(BackgroundFetchConfig.FIELD_TASK_ID);

        // Is this a duplicate event?
        // JobScheduler has a bug in Android N that causes duplicate Jobs to fire within a few milliseconds.
        // We keep a Queue of the last 5 tasks so we can see if this task has executed in the last 5000ms.
        synchronized (sExecutedJobs) {
            for (ExecutedJob job : sExecutedJobs) {
                if (job.isDuplicate(taskId)) {
                    Log.d(BackgroundFetch.TAG, "- Caught duplicate Job " + taskId + ": [IGNORED]");
                    jobFinished(params, false);
                    return false;
                }
            }
            // Not found?  Add this task to the Queue.
            sExecutedJobs.add(new ExecutedJob(taskId));
            if (sExecutedJobs.size() > 5) {
                sExecutedJobs.remove(0);
            }
        }
        // Good to go:  Execute the task.
        CompletionHandler completionHandler = () -> {
            Log.d(BackgroundFetch.TAG, "- jobFinished");
            jobFinished(params, false);
        };
        BGTask task = new BGTask(this, taskId, completionHandler, params.getJobId());
        BackgroundFetch.getInstance(getApplicationContext()).onFetch(task);

        return true;
    }

    @Override
    public boolean onStopJob(final JobParameters params) {
        PersistableBundle extras = params.getExtras();
        final String taskId = extras.getString(BackgroundFetchConfig.FIELD_TASK_ID);

        // (WO-016) Which run JobScheduler stopped and, from API 31, why (JobParameters.STOP_REASON_*).
        String msg = "- onStopJob: " + taskId;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            msg += " (stopReason: " + params.getStopReason() + ")";
        }
        Log.d(BackgroundFetch.TAG, msg);

        BGTask task = BGTask.getTask(taskId);
        if (task != null) {
            // (WO-019) `true`, below, has JobScheduler run this job again, and that run needs the task's config: a
            // finish(taskId) before it, in the app's onTimeout or the SDK's grace, must not end a one-shot.
            BackgroundFetch.getInstance(getApplicationContext()).markRetryPending(taskId);
            // (WO-016) The stop's timeout is the run's last, so its own 60 s timer must not hand the app another.
            // The task stays listed and unfinished: the app is still handling this timeout, and its finish(taskId)
            // must find it, with any completion handler added since.
            task.cancelTimeout();
            task.onTimeout(getApplicationContext());
        }
        jobFinished(params, false);
        return true;
    }

    public interface CompletionHandler {
        void finish();
    }

    private static class ExecutedJob {
        private static final long OFFSET_TIME = 5000L;

        private final String mTaskId;
        private final long mTimestamp;

        ExecutedJob(String taskId) {
            mTaskId = taskId;
            mTimestamp = System.currentTimeMillis();
        }

        boolean isDuplicate(String taskId) {
            if (!taskId.equalsIgnoreCase(mTaskId)) {
                return false;
            }
            long dt = System.currentTimeMillis() - mTimestamp;
            return (dt < OFFSET_TIME);
        }

        @Override
        public String toString() {
            return "[LastJob taskId: " + mTaskId + ", timestamp: " + mTimestamp + "]";
        }
    }
}
