package com.layland.ramianshome;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ScheduleExecutionService extends Service {
    private static final String CHANNEL = "scheduled_controls";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private int pending;
    private int lastStart;

    static boolean start(Context context, DeviceSchedule item) {
        try {
            context.startForegroundService(new Intent(context, ScheduleExecutionService.class)
                    .putExtra("id", item.id).putExtra("when", item.lastAt));
            return true;
        } catch (RuntimeException denied) {
            return false;
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "예약 실행",
                NotificationManager.IMPORTANCE_LOW));
        try {
            startForeground(21, new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setContentTitle("우리집 예약을 실행 중이에요")
                    .setOnlyAlertOnce(true).build());
        } catch (RuntimeException denied) {
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        int schedule = intent.getIntExtra("id", -1);
        long when = intent.getLongExtra("when", 0);
        pending++;
        lastStart = startId;
        worker.submit(() -> {
            try {
                ScheduleJob.runOccurrence(this, schedule, when);
            } finally {
                new Handler(getMainLooper()).post(() -> {
                    if (--pending == 0) {
                        stopForeground(STOP_FOREGROUND_REMOVE);
                        stopSelfResult(lastStart);
                    }
                });
            }
        });
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
