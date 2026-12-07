package com.layland.ramianshome;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.PersistableBundle;

public final class ScheduleAlarm extends BroadcastReceiver {
    private static final String FIRE = "com.layland.ramianshome.RUN_SCHEDULES";

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        String owner = ScheduleAccount.activeOwner(context);
        if (!FIRE.equals(action)) {
            boolean reboot = Intent.ACTION_BOOT_COMPLETED.equals(action);
            boolean clock = Intent.ACTION_TIMEZONE_CHANGED.equals(action)
                    || Intent.ACTION_TIME_CHANGED.equals(action);
            ScheduleStore.reset(context, owner, reboot, clock);
        }
        dispatch(context, FIRE.equals(action) && exactAvailable(context));
    }

    static boolean exactAvailable(Context context) {
        AlarmManager alarm = context.getSystemService(AlarmManager.class);
        return Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms();
    }

    private static PendingIntent pending(Context context) {
        return PendingIntent.getBroadcast(context, 0, new Intent(context, ScheduleAlarm.class)
                .setAction(FIRE), PendingIntent.FLAG_IMMUTABLE);
    }

    static void plan(Context context) {
        AlarmManager alarm = context.getSystemService(AlarmManager.class);
        PendingIntent pending = pending(context);
        String owner = ScheduleAccount.activeOwner(context);
        long next = Long.MAX_VALUE;
        if (!owner.isEmpty()) {
            for (DeviceSchedule item : ScheduleStore.list(context, owner)) {
                if (item.enabled()) next = Math.min(next, item.nextAt);
            }
        }
        if (next == Long.MAX_VALUE) {
            alarm.cancel(pending);
            return;
        }
        if (exactAvailable(context)) {
            try {
                alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending);
                return;
            } catch (SecurityException ignored) {
                // Permission can be revoked between checking and setting the alarm.
            }
        }
        alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending);
    }

    static void cancelJob(Context context, int id) {
        context.getSystemService(JobScheduler.class).cancel(id);
    }

    static void disconnect(Context context) {
        String owner = ScheduleAccount.activeOwner(context);
        ScheduleAccount.clear(context);
        for (DeviceSchedule entry : ScheduleStore.list(context, owner)) {
            cancelJob(context, entry.id);
            if (entry.enabled()) entry.nextAt = 0;
            if (ScheduleStore.QUEUED.equals(entry.result) || ScheduleStore.RUNNING.equals(entry.result)) {
                entry.result = "sHome 연결을 해제했어요";
            }
            ScheduleStore.put(context, entry);
        }
        plan(context);
    }

    private static void dispatch(Context context, boolean canStartForeground) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        long now = System.currentTimeMillis();
        String owner = ScheduleAccount.activeOwner(context);
        if (!owner.isEmpty()) {
            for (DeviceSchedule item : ScheduleStore.claimDue(context, owner, now)) {
                boolean foreground = canStartForeground && ScheduleExecutionService.start(context, item);
                PersistableBundle extras = new PersistableBundle();
                extras.putLong("when", item.lastAt);
                try {
                    JobInfo job = new JobInfo.Builder(item.id, new ComponentName(context, ScheduleJob.class))
                            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                            .setMinimumLatency(foreground ? 5_000 : 0)
                            .setOverrideDeadline(Math.max(1, ScheduleStore.GRACE - (now - item.lastAt)))
                            .setExtras(extras).build();
                    if (jobs.schedule(job) == JobScheduler.RESULT_SUCCESS) continue;
                } catch (RuntimeException ignored) {
                    // Report system scheduling failures in the same place as command failures.
                }
                if (!foreground) {
                    ScheduleStore.finish(context, item.id, item.lastAt, "안드로이드가 실행을 예약하지 못했어요");
                }
            }
        }
        plan(context);
    }
}
