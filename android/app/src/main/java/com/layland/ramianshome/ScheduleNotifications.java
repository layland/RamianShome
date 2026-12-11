package com.layland.ramianshome;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

final class ScheduleNotifications {
    static final String OPEN_SCHEDULES = "com.layland.ramianshome.OPEN_SCHEDULES";
    static final String CHANNEL = "schedule_results";
    private static final String TAG = "schedule_result";

    private ScheduleNotifications() {}

    static boolean enabled(Context context) {
        if (Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return false;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
        return manager.areNotificationsEnabled()
                && (channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE);
    }

    static void post(Context context, DeviceSchedule schedule) {
        if (!enabled(context)) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "예약 결과",
                NotificationManager.IMPORTANCE_HIGH));
        Intent open = new Intent(context, MainActivity.class).setAction(OPEN_SCHEDULES)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent target = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE);
        boolean confirmed = ScheduleStore.CONFIRMED.equals(schedule.result);
        String title = DeviceNames.get(context, schedule.owner, schedule.device) + " · " + schedule.actionLabel();
        String result = confirmed ? "예약한 동작이 실행됐어요." : schedule.result;
        String details = DeviceSchedule.dateLabel(schedule.lastAt) + " · " + result;
        Notification notification = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(title)
                .setContentText(details)
                .setStyle(new Notification.BigTextStyle().bigText(details))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(target)
                .setAutoCancel(true)
                .build();
        try {
            manager.notify(TAG, schedule.id, notification);
        } catch (SecurityException ignored) {
            // The permission can change after the result has been saved.
        }
    }
}
