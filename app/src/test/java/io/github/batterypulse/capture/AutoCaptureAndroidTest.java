package io.github.batterypulse.capture;

import android.app.AlarmManager;
import android.app.Application;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlarmManager.ScheduledAlarm;
import org.robolectric.shadows.ShadowDialog;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.batterypulse.MainActivity;
import io.github.batterypulse.R;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})
public class AutoCaptureAndroidTest {

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
    }

    private List<ScheduledAlarm> alarms() {
        return shadowOf(app.getSystemService(AlarmManager.class)).getScheduledAlarms();
    }

    private JobInfo job() {
        return app.getSystemService(JobScheduler.class).getPendingJob(AutoCapture.JOB_ID);
    }

    private void runAutoCapture() throws Exception {
        AtomicBoolean done = new AtomicBoolean();
        assertTrue(CaptureRunner.start(app, true, () -> done.set(true)));
        assertFalse("one capture at a time", CaptureRunner.start(app, false, null));
        for (int i = 0; i < 300 && !done.get(); i++) {
            Thread.sleep(50);
            shadowOf(Looper.getMainLooper()).idle();
        }
        assertTrue(done.get());
    }

    @Test
    public void isOffUntilConfigured() {
        AutoCapture.arm(app);
        assertTrue(alarms().isEmpty());
    }

    @Test
    public void wakesThePhoneOnlyWhenAllowed() {
        AutoCapture.configure(app, 60, false);
        assertEquals(1, alarms().size());
        assertEquals(AlarmManager.ELAPSED_REALTIME, alarms().get(0).getType());

        AutoCapture.configure(app, 60, true);
        assertEquals(1, alarms().size());
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, alarms().get(0).getType());
    }

    @Test
    public void dueAlarmStartsAJobAndSetsTheNextAlarm() {
        AutoCapture.configure(app, 15, false);
        app.getSystemService(AlarmManager.class).cancel(alarms().get(0).operation);
        assertTrue(alarms().isEmpty());

        new AutoCaptureReceiver().onReceive(app, new Intent(AutoCaptureReceiver.ACTION_DUE));
        assertNotNull(job());
        assertFalse("a deadline could wake the phone", job().getMaxExecutionDelayMillis() > 0);
        assertEquals(1, alarms().size());

        AutoCapture.configure(app, 0, false);
        assertNull(job());
        assertTrue(alarms().isEmpty());
        new AutoCaptureReceiver().onReceive(app, new Intent(AutoCaptureReceiver.ACTION_DUE));
        assertNull(job());
    }

    @Test
    public void rebootSetsTheAlarmAgain() {
        AutoCapture.configure(app, 30, false);
        app.getSystemService(AlarmManager.class).cancel(alarms().get(0).operation);
        new AutoCaptureReceiver().onReceive(app, new Intent(Intent.ACTION_BOOT_COMPLETED));
        assertEquals(1, alarms().size());
    }

    @Test
    public void failedAutoCaptureIsLoggedAndShown() throws Exception {
        new CaptureLog(app).clear();
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        TextView banner = activity.findViewById(R.id.tvLastFailure);
        assertEquals(View.GONE, banner.getVisibility());

        runAutoCapture();
        CaptureLog.Failure failure = new CaptureLog(app).latestFailure();
        assertTrue(failure.auto);
        assertTrue(failure.message, failure.message.contains("No collector ready"));
        assertEquals(View.VISIBLE, banner.getVisibility());
        assertTrue(activity.findViewById(R.id.btnCapture).isEnabled());
        activity.finish();
    }

    @Test
    public void manualCaptureWithoutACollectorIsLogged() {
        new CaptureLog(app).clear();
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        activity.findViewById(R.id.btnCapture).performClick();
        assertFalse(new CaptureLog(app).latestFailure().auto);
        activity.finish();
    }

    @Test
    public void dialogSavesTheInterval() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        shadowOf(activity).clickMenuItem(R.id.action_auto_capture);
        shadowOf(Looper.getMainLooper()).idle();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        dialog.getListView().performItemClick(dialog.getListView(), 3, 3);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(60, AutoCapture.intervalMin(app));
        assertFalse(AutoCapture.mayWakePhone(app));
        assertEquals(1, alarms().size());
        activity.finish();
    }
}
