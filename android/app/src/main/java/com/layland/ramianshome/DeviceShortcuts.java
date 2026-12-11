package com.layland.ramianshome;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.os.Bundle;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

public final class DeviceShortcuts {
    private static final String EXTRA_ID = "device_shortcut_id";
    private static final String OPEN = "com.layland.ramianshome.OPEN_DEVICE_SHORTCUT";
    // Both activities run on the main thread. An external intent cannot set this value.
    private static String pending;

    private DeviceShortcuts() {}

    static final class Action {
        final String label;
        final int deviceIndex;
        final boolean heating;
        final boolean on;

        Action(String label, int deviceIndex, boolean heating, boolean on) {
            this.label = label;
            this.deviceIndex = deviceIndex;
            this.heating = heating;
            this.on = on;
        }
    }

    static Map<String, Action> actions(String owner, List<SHome.Device> devices,
                                       Function<SHome.Device, String> nameOf) {
        Map<String, Action> actions = new LinkedHashMap<>();
        if (owner.isEmpty()) return actions;
        for (int i = 0; i < devices.size(); i++) {
            SHome.Device device = devices.get(i);
            String name = nameOf.apply(device);
            actions.put(deviceId(owner, device, true),
                    new Action(deviceLabel(device, name, true), i, device.heating, true));
            actions.put(deviceId(owner, device, false),
                    new Action(deviceLabel(device, name, false), i, device.heating, false));
        }
        if (devices.stream().anyMatch(device -> !device.heating)) {
            actions.put(id(owner, "lights-off"), new Action("일괄 소등", -1, false, false));
        }
        if (devices.stream().anyMatch(device -> device.heating)) {
            actions.put(id(owner, "heating-off"), new Action("난방 전체 끄기", -1, true, false));
        }
        return actions;
    }

    private static String id(String owner, String key) {
        return UUID.nameUUIDFromBytes((owner + "|" + key).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static String deviceId(String owner, SHome.Device device, boolean on) {
        return id(owner, "device|" + device.key() + (on ? "|on" : "|off"));
    }

    private static String deviceLabel(SHome.Device device, String name, boolean on) {
        if (device.heating && !name.endsWith("난방")) name += " 난방";
        if (!device.heating && !name.contains("조명") && !name.contains("전등")) name += " 조명";
        return name + (on ? " 켜기" : " 끄기");
    }

    static void updateName(Context context, String owner, SHome.Device device) {
        ShortcutManager manager = context.getSystemService(ShortcutManager.class);
        if (manager == null) return;
        String name = DeviceNames.get(context, owner, device);
        List<ShortcutInfo> updates = new ArrayList<>();
        for (boolean on : new boolean[]{true, false}) {
            updates.add(new ShortcutInfo.Builder(context, deviceId(owner, device, on))
                    .setShortLabel(deviceLabel(device, name, on)).build());
        }
        try {
            manager.updateShortcuts(updates);
        } catch (IllegalStateException | IllegalArgumentException shortcutUnavailable) {
            // The next full device refresh can update the system's labels.
        }
    }

    static void publish(Context context, String owner, List<SHome.Device> devices) {
        ShortcutManager manager = context.getSystemService(ShortcutManager.class);
        if (manager == null) return;
        Map<String, Action> actions = actions(owner, devices, device -> DeviceNames.get(context, owner, device));
        try {
            if (actions.isEmpty()) {
                manager.removeAllDynamicShortcuts();
                return;
            }
            int limit = manager.getMaxShortcutCountPerActivity();
            ComponentName launcher = new ComponentName(context, MainActivity.class);
            Map<String, CharSequence> labels = new LinkedHashMap<>();
            List<ShortcutInfo> shortcuts = new ArrayList<>();
            for (Map.Entry<String, Action> entry : actions.entrySet()) {
                if (shortcuts.size() >= limit) break;
                String shortcutId = entry.getKey();
                Action action = entry.getValue();
                labels.put(shortcutId, action.label);
                shortcuts.add(new ShortcutInfo.Builder(context, shortcutId)
                        .setActivity(launcher)
                        .setShortLabel(action.label)
                        .setIcon(Icon.createWithResource(context, android.R.drawable.ic_lock_power_off))
                        .setRank(shortcuts.size())
                        .setIntent(new Intent(context, LaunchActivity.class)
                                .setAction(Intent.ACTION_VIEW).putExtra(EXTRA_ID, shortcutId))
                        .build());
            }
            Map<String, CharSequence> published = new LinkedHashMap<>();
            for (ShortcutInfo shortcut : manager.getDynamicShortcuts()) {
                published.put(shortcut.getId(), shortcut.getShortLabel().toString());
            }
            if (!labels.equals(published)) manager.setDynamicShortcuts(shortcuts);
        } catch (IllegalStateException | IllegalArgumentException shortcutUnavailable) {
            // An unavailable system shortcut service must not block the app's own controls.
        }
    }

    static String take(Intent intent) {
        if (!OPEN.equals(intent.getAction())) return null;
        String shortcutId = pending;
        pending = null;
        return shortcutId;
    }

    public static final class LaunchActivity extends Activity {
        @Override protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            String shortcutId = getIntent().getStringExtra(EXTRA_ID);
            if (savedInstanceState == null && Intent.ACTION_VIEW.equals(getIntent().getAction())
                    && shortcutId != null) {
                pending = shortcutId;
                startActivity(new Intent(this, MainActivity.class).setAction(OPEN)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            }
            finish();
        }
    }
}
