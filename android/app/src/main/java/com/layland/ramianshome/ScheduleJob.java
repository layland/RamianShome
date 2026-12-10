package com.layland.ramianshome;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;
import android.net.ConnectivityManager;

import java.text.NumberFormat;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class ScheduleJob extends JobService {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<Integer, Future<?>> running = new HashMap<>();

    @Override public boolean onStartJob(JobParameters params) {
        int id = params.getJobId();
        long when = params.getExtras().getLong("when");
        running.put(id, worker.submit(() -> {
            runOccurrence(this, id, when);
            new android.os.Handler(getMainLooper()).post(() -> {
                if (running.remove(id) != null) jobFinished(params, false);
            });
        }));
        return true;
    }

    static synchronized void runOccurrence(Context context, int id, long when) {
        if (Thread.currentThread().isInterrupted()) return;
        DeviceSchedule schedule = ScheduleStore.begin(context, id, when);
        if (schedule == null) return;
        String result;
        try {
            result = execute(context, schedule);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            result = "실행이 중단됐어요";
        } catch (SHome.Failure error) {
            result = error.getMessage();
        } catch (Exception error) {
            result = "sHome에 연결하지 못했어요";
        }
        ScheduleStore.finish(context, id, when, result);
    }

    private static String execute(Context context, DeviceSchedule schedule) throws Exception {
        if (System.currentTimeMillis() - schedule.lastAt > ScheduleStore.GRACE) {
            return "예약 시간이 지나 건너뛰었어요";
        }
        if (context.getSystemService(ConnectivityManager.class).getActiveNetwork() == null) {
            return "인터넷 연결이 없어 실행하지 못했어요";
        }
        ScheduleAccount.Connection account = ScheduleAccount.read(context, schedule.owner);
        if (account == null) return "예약용 sHome 연결이 필요해요";
        SHome client = account.restore();
        try {
            client.checkScheduledDevice(schedule.device);
        } catch (SHome.Failure failure) {
            if (failure.status != 401) throw failure;
            client = account.reconnect(context, client);
            client.checkScheduledDevice(schedule.device);
        }
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (!ScheduleAccount.stillConnected(context, account)) return "sHome 연결이 해제됐어요";
        if (!ScheduleStore.inProgress(context, schedule.id, schedule.lastAt)) return "예약을 중지했어요";
        boolean temperature = schedule.action.equals("temperature");
        SHome.CommandResult result = client.commandWithState(schedule.device,
                temperature ? null : schedule.action.equals("on"),
                temperature ? (double) schedule.temperature : null);
        return resultMessage(schedule, result);
    }

    static String resultMessage(DeviceSchedule schedule, SHome.CommandResult result) {
        if (schedule.action.equals("temperature")) {
            if (result.observed == null) return "온도 변경을 요청했지만, 바뀌었는지 알 수 없어요.";
            NumberFormat degrees = NumberFormat.getNumberInstance(Locale.KOREA);
            degrees.setMaximumFractionDigits(2);
            String value = degrees.format(result.observed.target) + "°C";
            return result.confirmed ? "희망 온도가 " + value + "로 바뀌었어요."
                    : "온도 변경을 요청했지만, 마지막으로 확인한 희망 온도는 " + value + "였어요.";
        }
        boolean on = schedule.action.equals("on");
        if (result.observed == null) {
            return on ? "켜기 요청을 보냈지만, 켜졌는지 알 수 없어요."
                    : "끄기 요청을 보냈지만, 꺼졌는지 알 수 없어요.";
        }
        if (result.confirmed) return on ? "켜졌어요." : "꺼졌어요.";
        return on ? "켜기 요청을 보냈지만, 마지막으로 확인했을 때는 꺼져 있었어요."
                : "끄기 요청을 보냈지만, 마지막으로 확인했을 때는 켜져 있었어요.";
    }

    @Override public boolean onStopJob(JobParameters params) {
        Future<?> work = running.remove(params.getJobId());
        if (work != null) work.cancel(true);
        return false;
    }

    @Override public void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
