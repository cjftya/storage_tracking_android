package com.core.storagetracking.service;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.core.storagetracking.R;
import com.core.storagetracking.ui.MainActivity;

/** Starts only in response to the visible UI; never restarts a lost scan automatically. */
public final class ScanForegroundService extends Service {
    private static final String START = "scan.START";
    private static final String CANCEL = "scan.CANCEL";
    private static final String RUN_ID = "runId";
    private static final String CHANNEL = "storage_scan";
    private static final int ONGOING_ID = 101;
    private static final int FINISHED_ID = 102;
    private final ScanSession session = ScanSession.process();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private NotificationManager notifications;
    private PowerManager.WakeLock wakeLock;
    private int activeId = -1;
    private boolean foreground;

    public static void launch(Context context, int id) {
        Intent intent = new Intent(context, ScanForegroundService.class)
                .setAction(START).putExtra(RUN_ID, id);
        ContextCompat.startForegroundService(context, intent);
    }

    @Override public void onCreate() {
        super.onCreate();
        notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(
                CHANNEL, getString(R.string.scan_notification_channel), NotificationManager.IMPORTANCE_LOW));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            finishService();
            return START_NOT_STICKY;
        }
        int id = intent.getIntExtra(RUN_ID, -1);
        if (CANCEL.equals(intent.getAction())) {
            session.cancel(id);
            if (!foreground) stopSelf(startId);
            return START_NOT_STICKY;
        }
        ScanSession.Run run = session.current();
        if (!START.equals(intent.getAction())) {
            if (!foreground) stopSelf(startId);
            return START_NOT_STICKY;
        }
        // Even a superseded startForegroundService request must promote promptly.
        try {
            Notification notification = runningNotification(run);
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(ONGOING_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(ONGOING_ID, notification);
            }
            foreground = true;
            if (run == null) {
                finishService();
                return START_NOT_STICKY;
            }
            if (run.id == id && run.isPending()) {
                activeId = id;
                notifications.cancel(FINISHED_ID);
                acquireWakeLock();
                session.start(id);
            }
        } catch (RuntimeException e) {
            session.fail(id, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            if (activeId == id) session.cancel(id);
            finishService();
            return START_NOT_STICKY;
        }
        handler.removeCallbacks(poll);
        handler.post(poll);
        return START_NOT_STICKY;
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            ScanSession.Run run = session.current();
            if (run == null) {
                finishService();
                return;
            }
            if (run.isPending()) {
                // A newer start request is queued on the main thread.
                handler.postDelayed(this, 250);
                return;
            }
            if (run.id != activeId) {
                finishService();
                return;
            }
            if (run.isFinished()) {
                postFinished(run);
                finishService();
                return;
            }
            notifyIfAllowed(ONGOING_ID, runningNotification(run));
            handler.postDelayed(this, 1000);
        }
    };

    private PendingIntent openApp() {
        Intent intent = new Intent(this, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification runningNotification(ScanSession.Run run) {
        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_search)
                .setContentTitle(getString(R.string.scan_notification_running))
                .setContentText(getString(R.string.scan_notification_count, run == null ? 0L : run.filesScanned()))
                .setContentIntent(openApp())
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setProgress(0, 0, true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE);
        if (run != null && !run.isCancelRequested()) {
            Intent cancel = new Intent(this, ScanForegroundService.class)
                    .setAction(CANCEL).putExtra(RUN_ID, run.id);
            PendingIntent action = PendingIntent.getService(this, run.id, cancel,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            builder.addAction(0, getString(R.string.scan_notification_cancel), action);
        } else if (run != null) {
            builder.setContentTitle(getString(R.string.status_cancelling));
        }
        return builder.build();
    }

    private void postFinished(ScanSession.Run run) {
        int title = run.failed() ? R.string.scan_notification_failed
                : run.cancelled() ? R.string.scan_notification_cancelled
                : run.partial() ? R.string.scan_notification_partial
                : R.string.scan_notification_complete;
        Notification notification = new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_search)
                .setContentTitle(getString(title))
                .setContentText(getString(R.string.scan_notification_count, run.filesScanned()))
                .setContentIntent(openApp())
                .setAutoCancel(true)
                .build();
        notifyIfAllowed(FINISHED_ID, notification);
    }

    private void notifyIfAllowed(int id, Notification notification) {
        if (Build.VERSION.SDK_INT >= 33
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) return;
        notifications.notify(id, notification);
    }

    private void acquireWakeLock() {
        if (wakeLock == null) {
            PowerManager manager = getSystemService(PowerManager.class);
            wakeLock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StorageTracking:Scan");
            wakeLock.setReferenceCounted(false);
        }
        if (!wakeLock.isHeld()) wakeLock.acquire(6 * 60 * 60 * 1000L);
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
    }

    private void finishService() {
        handler.removeCallbacks(poll);
        releaseWakeLock();
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE);
        foreground = false;
        activeId = -1;
        stopSelf();
    }

    @Override public void onTimeout(int startId, int fgsType) {
        ScanSession.Run run = session.current();
        if (run != null) {
            if (run.isPending()) session.fail(run.id, getString(R.string.scan_notification_timeout));
            else session.cancel(run.id);
            notifyIfAllowed(FINISHED_ID, new NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_menu_search)
                    .setContentTitle(getString(R.string.scan_notification_timeout))
                    .setContentIntent(openApp()).setAutoCancel(true).build());
        }
        finishService();
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(poll);
        if (activeId != -1) session.cancel(activeId);
        releaseWakeLock();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
