package com.transistorsoft.tsbackgroundfetch;

import android.annotation.TargetApi;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import android.util.Log;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Created by chris on 2018-01-11.
 */

public class BackgroundFetch {
    public static final String TAG = "TSBackgroundFetch";

    public static final String ACTION_CONFIGURE = "configure";
    public static final String ACTION_START     = "start";
    public static final String ACTION_STOP      = "stop";
    public static final String ACTION_FINISH    = "finish";
    public static final String ACTION_STATUS    = "status";
    public static final String ACTION_FORCE_RELOAD = TAG + "-forceReload";

    public static final String EVENT_FETCH      = ".event.BACKGROUND_FETCH";

    // (WO-015) iOS's UIBackgroundRefreshStatus values.  Android answers DENIED or AVAILABLE, never RESTRICTED: status().
    public static final int STATUS_RESTRICTED = 0;
    public static final int STATUS_DENIED = 1;
    public static final int STATUS_AVAILABLE = 2;

    private static volatile BackgroundFetch mInstance = null;

    private static ExecutorService sThreadPool;

    private static Handler uiHandler;

    @SuppressWarnings({"WeakerAccess"})
    public static Handler getUiHandler() {
        if (uiHandler == null) {
            uiHandler = new Handler(Looper.getMainLooper());
        }
        return uiHandler;
    }

    @SuppressWarnings({"WeakerAccess"})
    public static ExecutorService getThreadPool() {
        if (sThreadPool == null) {
            sThreadPool = Executors.newCachedThreadPool();
        }
        return sThreadPool;
    }

    @SuppressWarnings({"WeakerAccess"})
    public static BackgroundFetch getInstance(Context context) {
        if (mInstance == null) {
            mInstance = getInstanceSynchronized(context.getApplicationContext());
        }
        return mInstance;
    }

    private static synchronized BackgroundFetch getInstanceSynchronized(Context context) {
        if (mInstance == null) mInstance = new BackgroundFetch(context.getApplicationContext());
        return mInstance;
    }

    private Context mContext;
    private BackgroundFetch.Callback mFetchCallback;

    private final Map<String, BackgroundFetchConfig> mConfig = new HashMap<>();

    private BackgroundFetch(Context context) {
        mContext = context;
        // Start Lifecycle Observer to be notified when app enters background.
        getUiHandler().post(LifecycleManager.getInstance());
    }

    @SuppressWarnings({"unused"})
    public void configure(BackgroundFetchConfig config, BackgroundFetch.Callback callback) {
        Log.d(TAG, "- " + ACTION_CONFIGURE);
        mFetchCallback = callback;

        synchronized (mConfig) {
            if (mConfig.containsKey(config.getTaskId())) {
                // Developer called `.configure` again.  Re-configure the plugin by re-scheduling the fetch task.
                BackgroundFetchConfig existing = mConfig.get(config.getTaskId());
                Log.d(TAG, "Re-configured existing task");
                BGTask.reschedule(mContext, existing, config);
                config.save(mContext);
                mConfig.put(config.getTaskId(), config);
                return;
            } else {
                mConfig.put(config.getTaskId(), config);
            }
        }
        start(config.getTaskId());
    }

    void onBoot() {
        BackgroundFetchConfig.load(mContext, new BackgroundFetchConfig.OnLoadCallback() {
            @Override public void onLoad(List<BackgroundFetchConfig> result) {
                for (BackgroundFetchConfig config : result) {
                    if (!config.getStartOnBoot() || config.getStopOnTerminate()) {
                        config.destroy(mContext);
                        continue;
                    }
                    synchronized (mConfig) {
                        mConfig.put(config.getTaskId(), config);
                    }
                    if ((android.os.Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) || config.getForceAlarmManager()) {
                        if (config.isFetchTask()) {
                            start(config.getTaskId());
                        } else {
                            scheduleTask(config);
                        }
                    }
                }
            }
        });
    }

    @SuppressWarnings({"WeakerAccess"})
    @TargetApi(21)
    public void start(String fetchTaskId) {
        Log.d(TAG, "- " + ACTION_START);

        BGTask task = BGTask.getTask(fetchTaskId);
        if (task != null) {
            Log.e(TAG, "[" + TAG + " start] Task " + fetchTaskId + " already registered");
            return;
        }
        registerTask(fetchTaskId);
    }

    @SuppressWarnings({"WeakerAccess"})
    public void stop(String taskId) {
        String msg = "- " + ACTION_STOP;
        if (taskId != null) {
            msg += ": " + taskId;
        }
        Log.d(TAG, msg);

        if (taskId == null) {
            mFetchCallback = null;
            synchronized (mConfig) {
                for (BackgroundFetchConfig config : mConfig.values()) {
                    BGTask task = BGTask.getTask(config.getTaskId());
                    if (task != null) {
                        task.finish();
                    }
                    BGTask.cancel(mContext, config.getTaskId(), config.getJobId());
                    config.destroy(mContext);
                }
                BGTask.clear();
                mConfig.clear();
            }
        } else {
            BGTask task = BGTask.getTask(taskId);
            if (task != null) {
                task.finish();
            }
            BackgroundFetchConfig config = getConfig(taskId);
            if (config != null) {
                BGTask.cancel(mContext, config.getTaskId(), config.getJobId());
                config.destroy(mContext);
                synchronized (mConfig) {
                    mConfig.remove(taskId);
                }
            }
        }
    }

    @SuppressWarnings({"WeakerAccess"})
    public void scheduleTask(BackgroundFetchConfig config) {
        synchronized (mConfig) {
            if (mConfig.containsKey(config.getTaskId())) {
                BackgroundFetchConfig existing = mConfig.get(config.getTaskId());
                BGTask existingTask = BGTask.getTask(config.getTaskId());
                if (existingTask != null) {
                    existingTask.finish();
                }
                BGTask.cancel(mContext, existing.getTaskId(), existing.getJobId());
            }
            config.save(mContext);
            mConfig.put(config.getTaskId(), config);
        }
        registerTask(config.getTaskId());
    }

    @SuppressWarnings({"WeakerAccess"})
    public void finish(String taskId) {
        Log.d(TAG, "- " + ACTION_FINISH + ": " + taskId);

        BGTask task = BGTask.getTask(taskId);
        if (task != null) {
            task.finish();
        }

        BackgroundFetchConfig config = getConfig(taskId);

        if ((config != null) && !config.getPeriodic()) {
            config.destroy(mContext);
            synchronized (mConfig) {
                mConfig.remove(taskId);
            }
        }
    }

    // (WO-015) DENIED when the user has restricted the app's background activity (Settings' "Restricted" battery use,
    // the app-op RUN_ANY_IN_BACKGROUND): Android then holds its jobs and alarms once the app's uid is idle, about a
    // minute after it leaves the foreground.  The user can lift it, so it is never RESTRICTED.
    // isBackgroundRestricted() is API 28; minSdk is 19.
    public int status() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ActivityManager activityManager = (ActivityManager) mContext.getSystemService(Context.ACTIVITY_SERVICE);
            if (activityManager != null && activityManager.isBackgroundRestricted()) {
                return STATUS_DENIED;
            }
        }
        return STATUS_AVAILABLE;
    }

    BackgroundFetch.Callback getFetchCallback() {
        return mFetchCallback;
    }

    void onFetch(final BGTask task) {
        // (WO-016) A run of this taskId still listed is over: JobScheduler never runs one job twice at once, and an
        // alarm run's wake lock lapsed at MAX_TIME + 4 s.  Release it, or the app's finish(taskId) would find it
        // instead of this run.  BGTask.finish(), not finish(taskId), which would end a one-shot's config.
        BGTask previous = BGTask.getTask(task.getTaskId());
        if (previous != null) {
            Log.d(TAG, "- Releasing the previous run, never finished: " + task.getTaskId());
            previous.finish();
        }
        BGTask.addTask(task);
        Log.d(TAG, "- Background Fetch event received: " + task.getTaskId());
        synchronized (mConfig) {
            if (mConfig.isEmpty()) {
                BackgroundFetchConfig.load(mContext, new BackgroundFetchConfig.OnLoadCallback() {
                    @Override
                    public void onLoad(List<BackgroundFetchConfig> result) {
                        synchronized (mConfig) {
                            for (BackgroundFetchConfig config : result) {
                                mConfig.put(config.getTaskId(), config);
                            }
                        }
                        doFetch(task);
                    }
                });

                return;
            }
        }
        doFetch(task);
    }

    private void registerTask(String taskId) {
        BackgroundFetchConfig config = getConfig(taskId);

        if (config == null) {
            Log.e(TAG, "- registerTask failed to find BackgroundFetchConfig for taskId " + taskId);
            return;
        }
        config.save(mContext);

        String msg = "- registerTask: " + taskId;
        if (!config.getForceAlarmManager()) {
            msg += " (jobId: " + config.getJobId() + ")";
        }
        Log.d(TAG, msg);

        BGTask.schedule(mContext, config);
    }

    private void doFetch(BGTask task) {
        BackgroundFetchConfig config = getConfig(task.getTaskId());

        if (config == null) {
            BGTask.cancel(mContext, task.getTaskId(), task.getJobId());
            return;
        }

        if (!LifecycleManager.getInstance().isHeadless()) {
            if (mFetchCallback != null) {
                mFetchCallback.onFetch(task.getTaskId());
            }
        } else if (config.getStopOnTerminate()) {
            Log.d(TAG, "- Stopping on terminate");
            stop(task.getTaskId());
        } else if (config.getJobService() != null) {
            try {
                task.fireHeadlessEvent(mContext, config);
            } catch (BGTask.Error e) {
                Log.e(TAG, "Headless task error: " + e.getMessage());
                e.printStackTrace();
            }
        } else {
            // {stopOnTerminate: false, forceReload: false} with no Headless JobService??  Don't know what else to do here but stop
            Log.w(TAG, "- BackgroundFetch event has occurred while app is terminated but there's no jobService configured to handle the event.  BackgroundFetch will terminate.");
            finish(task.getTaskId());
            stop(task.getTaskId());
        }
    }

    BackgroundFetchConfig getConfig(String taskId) {
        synchronized (mConfig) {
            return (mConfig.containsKey(taskId)) ? mConfig.get(taskId) : null;
        }
    }

    /**
     * @interface BackgroundFetch.Callback
     */
    public interface Callback {
        void onFetch(String taskId);
        void onTimeout(String taskId);
    }
}
