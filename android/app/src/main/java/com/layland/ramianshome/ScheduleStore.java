package com.layland.ramianshome;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

final class ScheduleStore {
    static final String QUEUED = "실행 대기 중";
    static final String RUNNING = "실행 중";
    static final String CONFIRMED = "반영 확인";
    static final long GRACE = 5 * 60_000L;

    private ScheduleStore() {}

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("device_schedules", Context.MODE_PRIVATE);
    }

    private static List<DeviceSchedule> read(Context context) {
        List<DeviceSchedule> result = new ArrayList<>();
        try {
            JSONArray items = new JSONArray(prefs(context).getString("items", "[]"));
            for (int i = 0; i < items.length(); i++) {
                JSONObject row = items.optJSONObject(i);
                if (row == null) continue;
                try {
                    result.add(DeviceSchedule.parse(row));
                } catch (Exception ignored) {
                    // A malformed record must not block the other schedules.
                }
            }
        } catch (Exception ignored) {
            // Recover a missing or unreadable list as empty.
        }
        return result;
    }

    private static void write(Context context, List<DeviceSchedule> values) {
        JSONArray items = new JSONArray();
        try {
            for (DeviceSchedule item : values) items.put(item.json());
        } catch (Exception error) {
            throw new IllegalStateException("Could not encode schedules", error);
        }
        if (!prefs(context).edit().putString("items", items.toString()).commit()) {
            throw new IllegalStateException("Could not save schedules");
        }
    }

    static synchronized int newId(Context context) {
        SharedPreferences preferences = prefs(context);
        int id = preferences.getInt("id", 1000);
        if (!preferences.edit().putInt("id", id + 1).commit()) {
            throw new IllegalStateException("Could not allocate schedule");
        }
        return id;
    }

    static synchronized List<DeviceSchedule> list(Context context, String owner) {
        List<DeviceSchedule> items = read(context);
        items.removeIf(entry -> !entry.owner.equals(owner));
        return items;
    }

    static synchronized void expireUnconfirmed(Context context, String owner, long now) {
        List<DeviceSchedule> items = read(context);
        boolean changed = false;
        for (DeviceSchedule item : items) {
            if (!item.owner.equals(owner) || now - item.lastAt <= GRACE) continue;
            if (QUEUED.equals(item.result) || RUNNING.equals(item.result)) {
                item.result = "제시간에 실행을 확인할 수 없어요";
                changed = true;
            }
        }
        if (changed) write(context, items);
    }

    static synchronized void put(Context context, DeviceSchedule value) {
        List<DeviceSchedule> items = read(context);
        items.removeIf(item -> item.id == value.id);
        items.add(value);
        write(context, items);
    }

    static synchronized void delete(Context context, int id) {
        List<DeviceSchedule> items = read(context);
        items.removeIf(item -> item.id == id);
        write(context, items);
    }

    static synchronized boolean inProgress(Context context, int id, long when) {
        for (DeviceSchedule item : read(context)) {
            if (item.id == id && item.lastAt == when) return RUNNING.equals(item.result);
        }
        return false;
    }

    static synchronized void setEnabled(Context context, int id, boolean enable) {
        List<DeviceSchedule> items = read(context);
        for (DeviceSchedule item : items) {
            if (item.id != id) continue;
            item.nextAt = enable ? item.nextAfter(System.currentTimeMillis()) : 0;
            if (!enable && (QUEUED.equals(item.result) || RUNNING.equals(item.result))) {
                item.result = "예약을 중지했어요";
            }
            write(context, items);
            return;
        }
    }

    static synchronized List<DeviceSchedule> claimDue(Context context, String owner, long now) {
        List<DeviceSchedule> items = read(context);
        List<DeviceSchedule> runs = new ArrayList<>();
        List<DeviceSchedule> skipped = new ArrayList<>();
        boolean changed = false;
        for (DeviceSchedule item : items) {
            if (!item.owner.equals(owner) || !item.enabled() || item.nextAt > now) continue;
            changed = true;
            item.lastAt = item.nextAt;
            item.nextAt = item.days == 0 ? 0 : item.nextAfter(now);
            if (now - item.lastAt > GRACE) {
                item.result = "예약 시간이 지나 건너뛰었어요";
                skipped.add(item);
            } else {
                item.result = QUEUED;
                runs.add(item);
            }
        }
        if (changed) write(context, items);
        for (DeviceSchedule item : skipped) ScheduleNotifications.post(context, item);
        return runs;
    }

    static synchronized DeviceSchedule begin(Context context, int id, long when) {
        List<DeviceSchedule> items = read(context);
        for (DeviceSchedule item : items) {
            if (item.id != id || item.lastAt != when || !QUEUED.equals(item.result)) continue;
            item.result = RUNNING;
            write(context, items);
            return item;
        }
        return null;
    }

    static synchronized void finish(Context context, int id, long when, String result) {
        List<DeviceSchedule> items = read(context);
        for (DeviceSchedule item : items) {
            if (item.id == id && item.lastAt == when
                    && (RUNNING.equals(item.result) || QUEUED.equals(item.result))) {
                item.result = result;
                write(context, items);
                ScheduleNotifications.post(context, item);
                return;
            }
        }
    }

    static synchronized void reset(Context context, String owner, boolean reboot, boolean clockChanged) {
        List<DeviceSchedule> items = read(context);
        long now = System.currentTimeMillis();
        boolean changed = false;
        for (DeviceSchedule item : items) {
            if (!item.owner.equals(owner)) continue;
            if (reboot && (QUEUED.equals(item.result) || RUNNING.equals(item.result))) {
                item.result = "휴대폰 재시작으로 결과를 확인할 수 없어요";
                changed = true;
            }
            if (item.enabled() && (reboot && item.nextAt <= now
                    || clockChanged && item.days != 0)) {
                if (item.nextAt <= now) {
                    item.lastAt = item.nextAt;
                    item.result = "예약 시간이 지나 건너뛰었어요";
                }
                item.nextAt = item.days == 0 ? 0 : item.nextAfter(now);
                changed = true;
            }
        }
        if (changed) write(context, items);
    }
}
