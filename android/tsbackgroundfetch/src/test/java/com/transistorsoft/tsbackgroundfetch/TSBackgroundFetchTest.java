package com.transistorsoft.tsbackgroundfetch;

import android.app.ActivityManager;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import android.os.PersistableBundle;

import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class TSBackgroundFetchTest {

    private Context mContext;

    @Before
    public void setUp() throws Exception {
        mContext = RuntimeEnvironment.getApplication();
        BGTask.clear();
        // Reset singletons — static fields persist within a Robolectric test class.
        resetSingleton(BackgroundFetch.class, "mInstance");
        resetSingleton(LifecycleManager.class, "sInstance");
    }

    @After
    public void tearDown() throws Exception {
        BGTask.clear();
        resetSingleton(BackgroundFetch.class, "mInstance");
        resetSingleton(LifecycleManager.class, "sInstance");
    }

    private static void resetSingleton(Class<?> clazz, String fieldName) throws Exception {
        Field field = clazz.getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(null, null);
    }

    // =========================================================================
    //  BGTask — finish guard
    // =========================================================================

    @Test
    public void testFinishCallsCompletionHandlerOnce() {
        AtomicInteger finishCount = new AtomicInteger(0);
        FetchJobService.CompletionHandler handler = finishCount::incrementAndGet;

        BGTask task = new BGTask(mContext, "test.task", handler, 100);

        task.finish();
        task.finish();
        task.finish();

        assertEquals("CompletionHandler should fire exactly once", 1, finishCount.get());
    }

    @Test
    public void testFinishPreventsTimeoutCallback() {
        AtomicInteger finishCount = new AtomicInteger(0);
        FetchJobService.CompletionHandler handler = finishCount::incrementAndGet;

        BGTask task = new BGTask(mContext, "test.task", handler, 100);
        task.finish();

        // Fire the timeout directly — should be a no-op since already finished.
        task.onTimeout(mContext);

        assertFalse("Timed-out flag should remain false after finish", task.getTimedOut());
        assertEquals("CompletionHandler should fire exactly once", 1, finishCount.get());
    }

    @Test
    public void testTimeoutSetsFlag() {
        AtomicInteger finishCount = new AtomicInteger(0);
        FetchJobService.CompletionHandler handler = finishCount::incrementAndGet;

        BGTask task = new BGTask(mContext, "test.task", handler, 101);
        BGTask.addTask(task);

        // Fire timeout directly.
        task.onTimeout(mContext);
        assertTrue("Timed-out flag should be true", task.getTimedOut());
    }

    @Test
    public void testFinishAfterTimeoutStillFiresCompletionHandler() {
        AtomicInteger finishCount = new AtomicInteger(0);
        FetchJobService.CompletionHandler handler = finishCount::incrementAndGet;

        BGTask task = new BGTask(mContext, "test.task", handler, 101);
        BGTask.addTask(task);

        // Timeout first, then plugin calls finish (normal flow).
        task.onTimeout(mContext);
        assertTrue(task.getTimedOut());

        task.finish();
        assertEquals("CompletionHandler should fire exactly once from finish()", 1, finishCount.get());
    }

    @Test
    public void testDoubleTimeoutIsNoOp() {
        AtomicInteger finishCount = new AtomicInteger(0);
        FetchJobService.CompletionHandler handler = finishCount::incrementAndGet;

        BGTask task = new BGTask(mContext, "test.task", handler, 101);
        BGTask.addTask(task);

        task.onTimeout(mContext);
        // After timeout, plugin calls finish, which sets mFinished.
        task.finish();

        // Second timeout — should be blocked by mFinished.
        task.onTimeout(mContext);

        assertEquals("CompletionHandler should fire exactly once", 1, finishCount.get());
    }

    // =========================================================================
    //  BGTask — multiple completion handlers
    // =========================================================================

    @Test
    public void testMultipleCompletionHandlers() {
        AtomicInteger count1 = new AtomicInteger(0);
        AtomicInteger count2 = new AtomicInteger(0);

        FetchJobService.CompletionHandler handler1 = count1::incrementAndGet;
        FetchJobService.CompletionHandler handler2 = count2::incrementAndGet;

        BGTask task = new BGTask(mContext, "multi.handler", handler1, 200);
        task.setCompletionHandler(handler2);

        task.finish();

        assertEquals("Handler 1 should fire once", 1, count1.get());
        assertEquals("Handler 2 should fire once", 1, count2.get());
    }

    @Test
    public void testMultipleCompletionHandlersNotFiredTwice() {
        AtomicInteger count1 = new AtomicInteger(0);
        AtomicInteger count2 = new AtomicInteger(0);

        BGTask task = new BGTask(mContext, "multi.handler", count1::incrementAndGet, 200);
        task.setCompletionHandler(count2::incrementAndGet);

        task.finish();
        task.finish();

        assertEquals(1, count1.get());
        assertEquals(1, count2.get());
    }

    // =========================================================================
    //  BGTask — static task list management
    // =========================================================================

    @Test
    public void testAddAndGetTask() {
        FetchJobService.CompletionHandler noop = () -> {};
        BGTask task = new BGTask(mContext, "list.test", noop, 300);
        BGTask.addTask(task);

        BGTask found = BGTask.getTask("list.test");
        assertNotNull("Should find task by ID", found);
        assertEquals("list.test", found.getTaskId());
    }

    @Test
    public void testGetTaskReturnsNullForUnknown() {
        assertNull("Should return null for unknown taskId", BGTask.getTask("nonexistent"));
    }

    @Test
    public void testRemoveTask() {
        FetchJobService.CompletionHandler noop = () -> {};
        BGTask task = new BGTask(mContext, "remove.test", noop, 301);
        BGTask.addTask(task);

        BGTask.removeTask("remove.test");
        assertNull("Task should be removed", BGTask.getTask("remove.test"));
    }

    @Test
    public void testFinishRemovesTask() {
        FetchJobService.CompletionHandler noop = () -> {};
        BGTask task = new BGTask(mContext, "finish.remove", noop, 302);
        BGTask.addTask(task);

        task.finish();
        assertNull("finish() should remove task from list", BGTask.getTask("finish.remove"));
    }

    @Test
    public void testRemoveTaskIgnoresUnknown() {
        // Should not throw.
        BGTask.removeTask("nonexistent");
    }

    @Test
    public void testClear() {
        FetchJobService.CompletionHandler noop = () -> {};
        BGTask.addTask(new BGTask(mContext, "clear.1", noop, 400));
        BGTask.addTask(new BGTask(mContext, "clear.2", noop, 401));

        BGTask.clear();

        assertNull(BGTask.getTask("clear.1"));
        assertNull(BGTask.getTask("clear.2"));
    }

    @Test
    public void testTaskIdMatchingIsCaseInsensitive() {
        FetchJobService.CompletionHandler noop = () -> {};
        BGTask task = new BGTask(mContext, "com.transistorsoft.Fetch", noop, 500);
        BGTask.addTask(task);

        assertNotNull(BGTask.getTask("com.transistorsoft.fetch"));
        assertNotNull(BGTask.getTask("COM.TRANSISTORSOFT.FETCH"));
    }

    // =========================================================================
    //  BackgroundFetchConfig — Builder
    // =========================================================================

    @Test
    public void testConfigBuilderDefaults() {
        BackgroundFetchConfig config = new BackgroundFetchConfig.Builder()
                .setTaskId("default.test")
                .setIsFetchTask(true)
                .build();

        assertEquals("default.test", config.getTaskId());
        assertEquals(15, config.getMinimumFetchInterval());
        assertTrue(config.getStopOnTerminate());
        assertFalse(config.getStartOnBoot());
        assertFalse(config.getRequiresCharging());
        assertFalse(config.getRequiresDeviceIdle());
        assertFalse(config.getRequiresBatteryNotLow());
        assertFalse(config.getRequiresStorageNotLow());
        assertFalse(config.getForceAlarmManager());
        assertTrue("Fetch task should be periodic", config.getPeriodic());
        assertTrue(config.isFetchTask());
    }

    @Test
    public void testConfigBuilderCustomValues() {
        BackgroundFetchConfig config = new BackgroundFetchConfig.Builder()
                .setTaskId("custom.test")
                .setIsFetchTask(false)
                .setMinimumFetchInterval(30)
                .setDelay(60000)
                .setPeriodic(true)
                .setStopOnTerminate(false)
                .setStartOnBoot(true)
                .setRequiresCharging(true)
                .setRequiresDeviceIdle(true)
                .setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true)
                .setForceAlarmManager(true)
                .setJobService("com.example.HeadlessTask")
                .build();

        assertEquals("custom.test", config.getTaskId());
        assertFalse(config.isFetchTask());
        assertEquals(30, config.getMinimumFetchInterval());
        assertEquals(60000, config.getDelay());
        assertTrue(config.getPeriodic());
        assertFalse(config.getStopOnTerminate());
        assertTrue(config.getStartOnBoot());
        assertTrue(config.getRequiresCharging());
        assertTrue(config.getRequiresDeviceIdle());
        assertTrue(config.getRequiresBatteryNotLow());
        assertTrue(config.getRequiresStorageNotLow());
        assertTrue(config.getForceAlarmManager());
        assertEquals("com.example.HeadlessTask", config.getJobService());
    }

    @Test
    public void testConfigValidationForcesStopOnTerminateWithoutJobService() {
        BackgroundFetchConfig config = new BackgroundFetchConfig.Builder()
                .setTaskId("validate.test")
                .setStopOnTerminate(false)
                .setStartOnBoot(true)
                .build();

        // Without a jobService, stopOnTerminate must be forced true and startOnBoot forced false.
        assertTrue("stopOnTerminate should be forced true without jobService", config.getStopOnTerminate());
        assertFalse("startOnBoot should be forced false without jobService", config.getStartOnBoot());
    }

    @Test
    public void testConfigValidationAllowsStopOnTerminateFalseWithJobService() {
        BackgroundFetchConfig config = new BackgroundFetchConfig.Builder()
                .setTaskId("validate.js.test")
                .setStopOnTerminate(false)
                .setStartOnBoot(true)
                .setJobService("com.example.HeadlessTask")
                .build();

        assertFalse(config.getStopOnTerminate());
        assertTrue(config.getStartOnBoot());
    }

    @Test
    public void testGetPeriodicTrueForFetchTask() {
        BackgroundFetchConfig config = new BackgroundFetchConfig.Builder()
                .setTaskId("periodic.fetch")
                .setIsFetchTask(true)
                .setPeriodic(false)
                .build();

        // Fetch tasks are always periodic regardless of setPeriodic value.
        assertTrue("Fetch tasks should always be periodic", config.getPeriodic());
    }

    @Test
    public void testGetJobIdUsesHashCodeForNonFetchTasks() {
        BackgroundFetchConfig config = new BackgroundFetchConfig.Builder()
                .setTaskId("com.example.task")
                .setIsFetchTask(false)
                .build();

        assertEquals("com.example.task".hashCode(), config.getJobId());
    }

    @Test
    public void testGetJobIdUsesFetchJobIdForFetchTasks() {
        BackgroundFetchConfig config = new BackgroundFetchConfig.Builder()
                .setTaskId("com.transistorsoft.fetch")
                .setIsFetchTask(true)
                .build();

        assertEquals(BackgroundFetchConfig.FETCH_JOB_ID, config.getJobId());
    }

    @Test
    public void testGetJobIdReturnsZeroForForceAlarmManager() {
        BackgroundFetchConfig config = new BackgroundFetchConfig.Builder()
                .setTaskId("alarm.test")
                .setForceAlarmManager(true)
                .build();

        assertEquals(0, config.getJobId());
    }

    // =========================================================================
    //  BackgroundFetchConfig — SharedPreferences persistence
    // =========================================================================

    @Test
    public void testConfigSaveAndLoad() {
        BackgroundFetchConfig original = new BackgroundFetchConfig.Builder()
                .setTaskId("persist.test")
                .setIsFetchTask(false)
                .setMinimumFetchInterval(30)
                .setDelay(5000)
                .setPeriodic(true)
                .setStopOnTerminate(false)
                .setStartOnBoot(true)
                .setRequiresCharging(true)
                .setForceAlarmManager(true)
                .setJobService("com.example.HeadlessTask")
                .build();

        original.save(mContext);

        // Load from SharedPreferences into a fresh Builder.
        BackgroundFetchConfig loaded = new BackgroundFetchConfig.Builder().load(mContext, "persist.test");

        assertEquals(original.getTaskId(), loaded.getTaskId());
        assertEquals(original.isFetchTask(), loaded.isFetchTask());
        assertEquals(original.getMinimumFetchInterval(), loaded.getMinimumFetchInterval());
        assertEquals(original.getDelay(), loaded.getDelay());
        assertEquals(original.getPeriodic(), loaded.getPeriodic());
        assertEquals(original.getStopOnTerminate(), loaded.getStopOnTerminate());
        assertEquals(original.getStartOnBoot(), loaded.getStartOnBoot());
        assertEquals(original.getRequiresCharging(), loaded.getRequiresCharging());
        assertEquals(original.getForceAlarmManager(), loaded.getForceAlarmManager());
        assertEquals(original.getJobService(), loaded.getJobService());
    }

    @Test
    public void testConfigDestroyRemovesTaskFromSet() {
        BackgroundFetchConfig config = new BackgroundFetchConfig.Builder()
                .setTaskId("destroy.test")
                .setIsFetchTask(false)
                .build();

        config.save(mContext);

        SharedPreferences prefs = mContext.getSharedPreferences(BackgroundFetch.TAG, 0);
        assertTrue(prefs.getStringSet("tasks", null).contains("destroy.test"));

        config.destroy(mContext);

        assertFalse(prefs.getStringSet("tasks", null).contains("destroy.test"));
    }

    @Test
    public void testConfigDestroyClearsPrefsForFetchTasks() {
        // This was Bug 4 — fetch task prefs were leaked on destroy.
        BackgroundFetchConfig config = new BackgroundFetchConfig.Builder()
                .setTaskId("fetch.destroy.test")
                .setIsFetchTask(true)
                .setMinimumFetchInterval(15)
                .build();

        config.save(mContext);

        SharedPreferences taskPrefs = mContext.getSharedPreferences(
                BackgroundFetch.TAG + ":fetch.destroy.test", 0);
        assertTrue(taskPrefs.contains(BackgroundFetchConfig.FIELD_TASK_ID));

        config.destroy(mContext);

        assertFalse("Fetch task prefs should be cleared on destroy",
                taskPrefs.contains(BackgroundFetchConfig.FIELD_TASK_ID));
    }

    @Test
    public void testConfigDestroyClearsPrefsForScheduledTasks() {
        BackgroundFetchConfig config = new BackgroundFetchConfig.Builder()
                .setTaskId("scheduled.destroy.test")
                .setIsFetchTask(false)
                .setDelay(5000)
                .setJobService("com.example.HeadlessTask")
                .build();

        config.save(mContext);

        SharedPreferences taskPrefs = mContext.getSharedPreferences(
                BackgroundFetch.TAG + ":scheduled.destroy.test", 0);
        assertTrue(taskPrefs.contains(BackgroundFetchConfig.FIELD_TASK_ID));

        config.destroy(mContext);

        assertFalse("Scheduled task prefs should be cleared on destroy",
                taskPrefs.contains(BackgroundFetchConfig.FIELD_TASK_ID));
    }

    // =========================================================================
    //  BackgroundFetch — configure / stop
    //  Note: configure/start/stop are synchronous. Do NOT idle the looper —
    //  LifecycleManager's ProcessLifecycleOwner registration is not available
    //  in unit tests.
    // =========================================================================

    @Test
    public void testConfigureSetsCallback() {
        BackgroundFetch adapter = BackgroundFetch.getInstance(mContext);
        BackgroundFetch.Callback callback = new BackgroundFetch.Callback() {
            @Override public void onFetch(String taskId) {}
            @Override public void onTimeout(String taskId) {}
        };

        adapter.configure(
            new BackgroundFetchConfig.Builder()
                .setTaskId("cb.test")
                .setIsFetchTask(true)
                .setMinimumFetchInterval(15)
                .build(),
            callback
        );

        assertSame(callback, adapter.getFetchCallback());
    }

    @Test
    public void testStopAllNullsCallback() {
        BackgroundFetch adapter = BackgroundFetch.getInstance(mContext);
        adapter.configure(
            new BackgroundFetchConfig.Builder()
                .setTaskId("stop.all.test")
                .setIsFetchTask(true)
                .setMinimumFetchInterval(15)
                .build(),
            new BackgroundFetch.Callback() {
                @Override public void onFetch(String taskId) {}
                @Override public void onTimeout(String taskId) {}
            }
        );

        assertNotNull(adapter.getFetchCallback());

        adapter.stop(null);

        assertNull("stop(null) should clear the fetch callback", adapter.getFetchCallback());
    }

    @Test
    public void testStopSingleTaskLeavesCallback() {
        BackgroundFetch adapter = BackgroundFetch.getInstance(mContext);
        BackgroundFetch.Callback callback = new BackgroundFetch.Callback() {
            @Override public void onFetch(String taskId) {}
            @Override public void onTimeout(String taskId) {}
        };

        adapter.configure(
            new BackgroundFetchConfig.Builder()
                .setTaskId("stop.single.test")
                .setIsFetchTask(true)
                .setMinimumFetchInterval(15)
                .build(),
            callback
        );

        adapter.stop("stop.single.test");

        assertSame("stop(taskId) should NOT clear the fetch callback", callback, adapter.getFetchCallback());
    }

    @Test
    public void testReconfigurePersistsNewConfig() {
        // Bug 5 — re-configure path didn't call config.save().
        BackgroundFetch adapter = BackgroundFetch.getInstance(mContext);
        BackgroundFetch.Callback callback = new BackgroundFetch.Callback() {
            @Override public void onFetch(String taskId) {}
            @Override public void onTimeout(String taskId) {}
        };

        // First configure.
        adapter.configure(
            new BackgroundFetchConfig.Builder()
                .setTaskId("reconfig.test")
                .setIsFetchTask(true)
                .setMinimumFetchInterval(15)
                .build(),
            callback
        );

        // Re-configure with different interval.
        adapter.configure(
            new BackgroundFetchConfig.Builder()
                .setTaskId("reconfig.test")
                .setIsFetchTask(true)
                .setMinimumFetchInterval(30)
                .build(),
            callback
        );

        // Load from SharedPreferences — should reflect the updated value.
        BackgroundFetchConfig loaded = new BackgroundFetchConfig.Builder().load(mContext, "reconfig.test");
        assertEquals("Re-configured interval should be persisted", 30, loaded.getMinimumFetchInterval());
    }

    @Test
    public void testStopAllClearsMConfig() {
        BackgroundFetch adapter = BackgroundFetch.getInstance(mContext);
        BackgroundFetch.Callback callback = new BackgroundFetch.Callback() {
            @Override public void onFetch(String taskId) {}
            @Override public void onTimeout(String taskId) {}
        };

        adapter.configure(
            new BackgroundFetchConfig.Builder()
                .setTaskId("clear.config.test")
                .setIsFetchTask(true)
                .setMinimumFetchInterval(15)
                .build(),
            callback
        );

        assertNotNull(adapter.getConfig("clear.config.test"));

        adapter.stop(null);

        assertNull("stop(null) should clear all configs", adapter.getConfig("clear.config.test"));
    }

    @Test
    public void testStopSingleTaskRemovesConfig() {
        BackgroundFetch adapter = BackgroundFetch.getInstance(mContext);
        BackgroundFetch.Callback callback = new BackgroundFetch.Callback() {
            @Override public void onFetch(String taskId) {}
            @Override public void onTimeout(String taskId) {}
        };

        adapter.configure(
            new BackgroundFetchConfig.Builder()
                .setTaskId("remove.config.test")
                .setIsFetchTask(true)
                .setMinimumFetchInterval(15)
                .build(),
            callback
        );

        adapter.stop("remove.config.test");

        assertNull("stop(taskId) should remove that config", adapter.getConfig("remove.config.test"));
    }

    // =========================================================================
    //  status() — the user's background restriction (WO-015)
    // =========================================================================

    @Test
    public void testWO015StatusAvailableWhenNotRestricted() {
        BackgroundFetch adapter = BackgroundFetch.getInstance(mContext);
        assertEquals(BackgroundFetch.STATUS_AVAILABLE, adapter.status());
    }

    @Test
    public void testWO015StatusDeniedWhenBackgroundRestricted() {
        restrictBackground(true);
        BackgroundFetch adapter = BackgroundFetch.getInstance(mContext);
        assertEquals(BackgroundFetch.STATUS_DENIED, adapter.status());
    }

    @Test
    @Config(sdk = 27)
    public void testWO015StatusAvailableBeforeApi28() {
        // isBackgroundRestricted() is API 28: below it status() must not call it, restricted or not.
        restrictBackground(true);
        BackgroundFetch adapter = BackgroundFetch.getInstance(mContext);
        assertEquals(BackgroundFetch.STATUS_AVAILABLE, adapter.status());
    }

    @Test
    public void testWO015ConfigureSchedulesWhileRestricted() {
        // Android holds a restricted app's jobs once its uid is idle; the SDK still schedules them.
        restrictBackground(true);
        BackgroundFetch adapter = BackgroundFetch.getInstance(mContext);
        adapter.configure(
            new BackgroundFetchConfig.Builder()
                .setTaskId("restricted.test")
                .setIsFetchTask(true)
                .setMinimumFetchInterval(15)
                .build(),
            new BackgroundFetch.Callback() {
                @Override public void onFetch(String taskId) {}
                @Override public void onTimeout(String taskId) {}
            }
        );

        JobScheduler jobScheduler = (JobScheduler) mContext.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        assertNotNull("configure() schedules the fetch job for a restricted app",
            jobScheduler.getPendingJob(BackgroundFetchConfig.FETCH_JOB_ID));
        assertEquals(BackgroundFetch.STATUS_DENIED, adapter.status());
    }

    @Test
    @Config(sdk = 28)
    public void testWO015StatusDeniedAtApi28WhenRestricted() {
        // (WO-015) Catches a guard written SDK_INT > P: API 28 itself would then answer AVAILABLE.
        assertEquals("the sandbox runs API 28", 28, android.os.Build.VERSION.SDK_INT);
        restrictBackground(true);
        BackgroundFetch adapter = BackgroundFetch.getInstance(mContext);
        assertEquals(BackgroundFetch.STATUS_DENIED, adapter.status());
    }

    @Test
    public void testWO015StatusFollowsRestrictionOnSameInstance() {
        // (WO-015) Catches a status() that caches its first answer: the restriction can be lifted, and set again.
        BackgroundFetch adapter = BackgroundFetch.getInstance(mContext);
        restrictBackground(true);
        assertEquals("restricted", BackgroundFetch.STATUS_DENIED, adapter.status());

        restrictBackground(false);
        assertSame("getInstance() keeps the same adapter", adapter, BackgroundFetch.getInstance(mContext));
        assertEquals("lifted", BackgroundFetch.STATUS_AVAILABLE, adapter.status());

        restrictBackground(true);
        assertEquals("restricted again", BackgroundFetch.STATUS_DENIED, adapter.status());
    }

    @Test
    public void testWO015StatusAvailableWithoutActivityManager() {
        // (WO-015) Catches a status() without its null check, which would throw NullPointerException here.
        shadowOf(RuntimeEnvironment.getApplication()).removeSystemService(Context.ACTIVITY_SERVICE);
        assertNull("the adapter's context has no ActivityManager",
            mContext.getApplicationContext().getSystemService(Context.ACTIVITY_SERVICE));
        BackgroundFetch adapter = BackgroundFetch.getInstance(mContext);
        assertEquals(BackgroundFetch.STATUS_AVAILABLE, adapter.status());
    }

    private void restrictBackground(boolean restricted) {
        ActivityManager activityManager = (ActivityManager) mContext.getSystemService(Context.ACTIVITY_SERVICE);
        shadowOf(activityManager).setBackgroundRestricted(restricted);
    }

    // =========================================================================
    //  JobScheduler's stop and the run's BGTask (WO-016)
    //  A run is delivered through onFetch, as FetchJobService.onStartJob delivers it, with a completion handler
    //  that counts finishes.  The stop is FetchJobService.onStopJob itself (Robolectric's ShadowJobService takes its
    //  jobFinished).  The timer is BGTask's own, fired by advancing the main looper.
    // =========================================================================

    private static final String WO016_TASK = "wo016.task";

    private final AtomicInteger mWO016Fetches = new AtomicInteger(0);
    private final AtomicInteger mWO016Timeouts = new AtomicInteger(0);

    /** A foreground app, configured for WO016_TASK: a periodic task, so a finish leaves its config. */
    private BackgroundFetch wo016Configure() {
        BackgroundFetch adapter = BackgroundFetch.getInstance(mContext);
        // The constructor posts LifecycleManager's registration with ProcessLifecycleOwner: advancing the looper
        // would run it, and an onCreate from ProcessLifecycleOwner would make the app headless.
        BackgroundFetch.getUiHandler().removeCallbacks(LifecycleManager.getInstance());
        LifecycleManager.getInstance().setHeadless(false);
        adapter.configure(
            new BackgroundFetchConfig.Builder()
                .setTaskId(WO016_TASK)
                .setIsFetchTask(true)
                .setMinimumFetchInterval(15)
                .build(),
            new BackgroundFetch.Callback() {
                @Override public void onFetch(String taskId) { mWO016Fetches.incrementAndGet(); }
                @Override public void onTimeout(String taskId) { mWO016Timeouts.incrementAndGet(); }
            }
        );
        return adapter;
    }

    private BGTask wo016Run(AtomicInteger finishes) {
        return new BGTask(mContext, WO016_TASK, finishes::incrementAndGet, BackgroundFetchConfig.FETCH_JOB_ID);
    }

    /** JobScheduler stops the job running WO016_TASK's run. */
    private void wo016Stop() {
        PersistableBundle extras = new PersistableBundle();
        extras.putString(BackgroundFetchConfig.FIELD_TASK_ID, WO016_TASK);
        JobParameters params = mock(JobParameters.class);
        when(params.getExtras()).thenReturn(extras);
        FetchJobService service = Robolectric.setupService(FetchJobService.class);
        assertTrue("onStopJob still asks JobScheduler for a reschedule", service.onStopJob(params));
    }

    private static void wo016Advance(long ms) {
        shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS);
    }

    @Test
    public void testWO016StopThenTimerDeliversOneTimeout() {
        // The measured order (restricted-settle-android, React Native): the stop, then the run's own timer.
        BackgroundFetch adapter = wo016Configure();
        AtomicInteger finishes = new AtomicInteger(0);
        BGTask task = wo016Run(finishes);
        adapter.onFetch(task);
        assertEquals(1, mWO016Fetches.get());

        wo016Advance(28000);  // the capture's stop came 28.4 s after the delivery
        wo016Stop();
        assertEquals("the stop's timeout", 1, mWO016Timeouts.get());
        assertSame("the stopped run stays listed, for the app's finish", task, BGTask.getTask(WO016_TASK));

        wo016Advance(BGTask.MAX_TIME);
        assertFalse("still in the foreground", LifecycleManager.getInstance().isHeadless());
        assertEquals("one timeout per run", 1, mWO016Timeouts.get());
        // (WO-017) Not past FINISH_GRACE_TIME after the stop's timeout: the SDK then ends the run.
        assertEquals("the SDK's finish", 1, finishes.get());
        assertNull(BGTask.getTask(WO016_TASK));
    }

    @Test
    public void testWO016TimerThenStopDeliversOneTimeout() {
        // The mirror order: the run's own timer, then JobScheduler stops the job.
        BackgroundFetch adapter = wo016Configure();
        AtomicInteger finishes = new AtomicInteger(0);
        BGTask task = wo016Run(finishes);
        adapter.onFetch(task);

        wo016Advance(BGTask.MAX_TIME);
        assertFalse("still in the foreground", LifecycleManager.getInstance().isHeadless());
        assertEquals("the timer's timeout", 1, mWO016Timeouts.get());

        wo016Stop();
        assertEquals("one timeout per run", 1, mWO016Timeouts.get());
        assertSame(task, BGTask.getTask(WO016_TASK));
        assertEquals(0, finishes.get());
    }

    @Test
    public void testWO016NewRunReleasesOlderTask() {
        // Run A is stopped and never finished; then B, the job's next run, arrives.
        BackgroundFetch adapter = wo016Configure();
        AtomicInteger finishesA = new AtomicInteger(0);
        AtomicInteger finishesB = new AtomicInteger(0);
        BGTask a = wo016Run(finishesA);
        adapter.onFetch(a);
        wo016Stop();

        BGTask b = wo016Run(finishesB);
        adapter.onFetch(b);
        int finishesAAtB = finishesA.get();
        BGTask listed = BGTask.getTask(WO016_TASK);
        adapter.finish(WO016_TASK);

        String listedName = (listed == b) ? "B" : (listed == a) ? "A" : String.valueOf(listed);
        assertEquals("A is released when B arrives, and the app's finish ends B",
            "A at B=1 A=1 B=1 listed=B",
            "A at B=" + finishesAAtB + " A=" + finishesA.get() + " B=" + finishesB.get() + " listed=" + listedName);
        assertEquals(2, mWO016Fetches.get());
        assertNull("nothing left listed", BGTask.getTask(WO016_TASK));
    }

    @Test
    public void testWO016FinishAfterStopRunsLateHandler() {
        // A completion handler added after the stop, as React Native's HeadlessTask adds its end handler after
        // onTimeout returns, runs on the app's finish.
        BackgroundFetch adapter = wo016Configure();
        AtomicInteger finishes = new AtomicInteger(0);
        AtomicInteger late = new AtomicInteger(0);
        BGTask task = wo016Run(finishes);
        adapter.onFetch(task);
        wo016Stop();
        task.setCompletionHandler(late::incrementAndGet);

        adapter.finish(WO016_TASK);
        assertEquals(1, finishes.get());
        assertEquals("the handler added after the stop", 1, late.get());
        assertNull(BGTask.getTask(WO016_TASK));
    }

    @Test
    public void testWO016TimerOnlyDeliversOneTimeout() {
        // No stop: one timeout at MAX_TIME, and nothing re-arms the timer.  (WO-017) The SDK ends the run
        // FINISH_GRACE_TIME after the timeout, so the app's later finish adds nothing.
        BackgroundFetch adapter = wo016Configure();
        AtomicInteger finishes = new AtomicInteger(0);
        adapter.onFetch(wo016Run(finishes));

        wo016Advance(BGTask.MAX_TIME - 1);
        assertEquals("not before MAX_TIME", 0, mWO016Timeouts.get());
        wo016Advance(1);
        assertFalse("still in the foreground", LifecycleManager.getInstance().isHeadless());
        assertEquals(1, mWO016Timeouts.get());
        wo016Advance(BGTask.MAX_TIME);
        assertEquals(1, mWO016Timeouts.get());

        adapter.finish(WO016_TASK);
        assertEquals(1, finishes.get());
        assertNull(BGTask.getTask(WO016_TASK));
    }

    // =========================================================================
    //  The SDK ends a run that the app has not finished after its timeout (WO-017)
    //  A WebView page frozen in the background holds the app's finish, and on Capacitor's default bridge the timeout
    //  itself, until the app is opened again.  WO-016's foreground app, run and stop, from above.
    // =========================================================================

    @Test
    public void testWO017TimeoutEndsUnfinishedRun() {
        BackgroundFetch adapter = wo016Configure();
        AtomicInteger finishes = new AtomicInteger(0);
        BGTask task = wo016Run(finishes);
        adapter.onFetch(task);

        wo016Advance(BGTask.MAX_TIME);
        assertFalse("still in the foreground", LifecycleManager.getInstance().isHeadless());
        assertEquals("the timer's timeout", 1, mWO016Timeouts.get());

        wo016Advance(BGTask.FINISH_GRACE_TIME - 1);
        assertSame("listed through the grace, for the app's finish", task, BGTask.getTask(WO016_TASK));
        assertEquals(0, finishes.get());

        wo016Advance(1);
        assertEquals("the SDK's finish", 1, finishes.get());
        assertNull(BGTask.getTask(WO016_TASK));

        adapter.finish(WO016_TASK);
        assertEquals("the app's late finish adds nothing", 1, finishes.get());
        assertEquals("one timeout per run", 1, mWO016Timeouts.get());
        assertNotNull("a periodic task keeps its config", adapter.getConfig(WO016_TASK));
    }

    @Test
    public void testWO017StopInsideGraceStillEndsRun() {
        // JobScheduler stops the job inside the grace that followed the timer's timeout: the stop hands no second
        // timeout (WO-016), and the grace still ends the run.
        BackgroundFetch adapter = wo016Configure();
        AtomicInteger finishes = new AtomicInteger(0);
        adapter.onFetch(wo016Run(finishes));

        wo016Advance(BGTask.MAX_TIME + BGTask.FINISH_GRACE_TIME / 2);
        wo016Stop();
        assertEquals("one timeout per run", 1, mWO016Timeouts.get());
        assertEquals(0, finishes.get());

        wo016Advance(BGTask.FINISH_GRACE_TIME);
        assertEquals("the SDK's finish", 1, finishes.get());
        assertNull(BGTask.getTask(WO016_TASK));
    }

    @Test
    public void testWO017AppFinishInsideGraceEndsRunOnce() {
        BackgroundFetch adapter = wo016Configure();
        AtomicInteger finishes = new AtomicInteger(0);
        adapter.onFetch(wo016Run(finishes));

        wo016Advance(BGTask.MAX_TIME + BGTask.FINISH_GRACE_TIME - 1);
        adapter.finish(WO016_TASK);
        wo016Advance(BGTask.FINISH_GRACE_TIME);
        assertEquals(1, finishes.get());
        assertNull(BGTask.getTask(WO016_TASK));
    }

    @Test
    public void testWO017GraceEndsOnlyItsOwnRun() {
        // Run A times out, then leaves the list unfinished (BGTask.clear(), as stop() calls it); B, a newer run of the
        // same taskId, is listed when A's grace runs out.  The SDK's finish(taskId) would end B: A's grace leaves it.
        BackgroundFetch adapter = wo016Configure();
        AtomicInteger finishesA = new AtomicInteger(0);
        AtomicInteger finishesB = new AtomicInteger(0);
        adapter.onFetch(wo016Run(finishesA));
        wo016Advance(BGTask.MAX_TIME);
        BGTask.clear();

        BGTask b = wo016Run(finishesB);
        adapter.onFetch(b);
        wo016Advance(BGTask.FINISH_GRACE_TIME);
        assertEquals("A at its grace", 0, finishesA.get());
        assertEquals("B at A's grace", 0, finishesB.get());
        assertSame(b, BGTask.getTask(WO016_TASK));
    }

    // =========================================================================
    //  BGTask — toMap / toJson
    // =========================================================================

    @Test
    public void testToMap() {
        FetchJobService.CompletionHandler noop = () -> {};
        BGTask task = new BGTask(mContext, "map.test", noop, 600);

        java.util.Map<String, Object> map = task.toMap();
        assertEquals("map.test", map.get("taskId"));
        assertEquals(false, map.get("timeout"));
    }

    @Test
    public void testToJson() throws org.json.JSONException {
        FetchJobService.CompletionHandler noop = () -> {};
        BGTask task = new BGTask(mContext, "json.test", noop, 601);

        org.json.JSONObject json = task.toJson();
        assertEquals("json.test", json.getString("taskId"));
        assertFalse(json.getBoolean("timeout"));
    }

    @Test
    public void testToMapAfterTimeout() {
        FetchJobService.CompletionHandler noop = () -> {};
        BGTask task = new BGTask(mContext, "map.timeout", noop, 602);
        BGTask.addTask(task);

        task.onTimeout(mContext);

        java.util.Map<String, Object> map = task.toMap();
        assertEquals(true, map.get("timeout"));
    }
}
