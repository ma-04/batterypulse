package io.github.batterypulse;

import android.app.Application;
import android.content.Context;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.github.batterypulse.storage.SnapshotStore;

public class BatteryPulseApp extends Application {

    private static final ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BatteryPulse-IO");
        t.setDaemon(true);
        return t;
    });

    private static SnapshotStore snapshotStore;

    @Override
    public void onCreate() {
        super.onCreate();
    }

    public static ExecutorService getIoExecutor() {
        return IO_EXECUTOR;
    }

    public static synchronized SnapshotStore getSnapshotStore(Context context) {
        if (snapshotStore == null) {
            Context appCtx = context.getApplicationContext();
            snapshotStore = new SnapshotStore(appCtx != null ? appCtx : context);
        }
        return snapshotStore;
    }
}
