package com.layland.ramianshome;

import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

final class DeviceSchedule {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("a h:mm", Locale.KOREA);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("M월 d일 a h:mm", Locale.KOREA);
    final int id;
    final String owner;
    final SHome.Device device;
    final int hour, minute, days, temperature;
    final String action;
    long nextAt, lastAt;
    String result = "";

    DeviceSchedule(int id, String owner, SHome.Device device, int hour, int minute,
                   int days, String action, int temperature) {
        this.id = id;
        this.owner = owner;
        this.device = device;
        this.hour = hour;
        this.minute = minute;
        this.days = days;
        this.action = action;
        this.temperature = temperature;
    }

    boolean enabled() { return nextAt > 0; }

    static String timeLabel(LocalTime time) {
        return time.format(CLOCK);
    }

    static String dateLabel(long timestamp) {
        return Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()).format(DATE);
    }

    long nextAfter(long millis) {
        ZoneId zone = ZoneId.systemDefault();
        ZonedDateTime now = Instant.ofEpochMilli(millis).atZone(zone);
        LocalTime time = LocalTime.of(hour, minute);
        for (int offset = 0; offset <= 7; offset++) {
            LocalDate date = now.toLocalDate().plusDays(offset);
            int index = date.getDayOfWeek().getValue() - 1;
            if (days != 0 && (days & (1 << index)) == 0) continue;
            long candidate = date.atTime(time).atZone(zone).toInstant().toEpochMilli();
            if (candidate > millis) return candidate;
        }
        throw new IllegalStateException("No matching schedule time");
    }

    String actionLabel() {
        if (action.equals("temperature")) return "희망 온도 " + temperature + "°C";
        return action.equals("on") ? "켜기" : "끄기";
    }

    JSONObject json() throws Exception {
        return new JSONObject().put("id", id).put("owner", owner)
                .put("type", device.type).put("address", device.address)
                .put("parent", device.parent).put("name", device.name)
                .put("hour", hour).put("minute", minute).put("days", days)
                .put("action", action).put("temperature", temperature)
                .put("nextAt", nextAt).put("lastAt", lastAt).put("result", result);
    }

    static DeviceSchedule parse(JSONObject row) throws Exception {
        SHome.Device device = new SHome.Device(row.getString("type"), row.getString("address"),
                row.getString("parent"), row.getString("name"), null, null, null);
        DeviceSchedule entry = new DeviceSchedule(row.getInt("id"), row.getString("owner"), device,
                row.getInt("hour"), row.getInt("minute"), row.getInt("days"),
                row.getString("action"), row.getInt("temperature"));
        entry.nextAt = row.optLong("nextAt");
        entry.lastAt = row.optLong("lastAt");
        entry.result = row.optString("result");
        return entry;
    }
}
