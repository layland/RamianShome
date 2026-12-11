package com.layland.ramianshome;

import android.content.Context;
import android.content.SharedPreferences;

final class DeviceNames {
    private DeviceNames() {}

    static String get(Context context, String owner, SHome.Device device) {
        if (owner.isEmpty()) return device.name;
        return preferences(context).getString(key(owner, device), device.name);
    }

    static void set(Context context, String owner, SHome.Device device, String name) {
        if (owner.isEmpty()) return;
        SharedPreferences.Editor editor = preferences(context).edit();
        String key = key(owner, device);
        if (name.isEmpty() || name.equals(device.name)) editor.remove(key);
        else editor.putString(key, name);
        editor.apply();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("device_names", Context.MODE_PRIVATE);
    }

    private static String key(String owner, SHome.Device device) {
        return owner + "|" + device.key();
    }
}
