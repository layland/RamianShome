package com.layland.ramianshome;

import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import static com.layland.ramianshome.MainActivity.CARD;
import static com.layland.ramianshome.MainActivity.INK;
import static com.layland.ramianshome.MainActivity.MUTED;
import static com.layland.ramianshome.MainActivity.SOFT;

final class ScheduleEditor {
    static final String[] DAYS = {"월", "화", "수", "목", "금", "토", "일"};
    private static final int DAILY = (1 << DAYS.length) - 1;
    private static final String[] ACTIONS = {"켜기", "끄기", "온도 설정"};

    interface Saved {
        void save(SHome.Device device, String action, int temperature, int hour, int minute, int days);
    }

    private final MainActivity activity;
    private final List<SHome.Device> devices;
    private int selected;
    private int action;
    private int temperature;
    private LocalTime time;
    private int days;
    private Button deviceButton;
    private Button timeButton;
    private final Button[] actions = new Button[ACTIONS.length];
    private final Button[] weekdays = new Button[DAYS.length];
    private Button daily;
    private LinearLayout temperatureRow;
    private TextView temperatureValue;
    private Button cooler;
    private Button warmer;

    private ScheduleEditor(MainActivity activity, List<SHome.Device> devices, DeviceSchedule previous) {
        this.activity = activity;
        this.devices = devices;
        time = LocalTime.now().plusMinutes(5);
        if (previous != null) {
            for (int i = 0; i < devices.size(); i++) {
                if (sameDevice(devices.get(i), previous.device)) selected = i;
            }
            time = LocalTime.of(previous.hour, previous.minute);
            days = previous.days;
            if (previous.action.equals("off")) action = 1;
            if (previous.action.equals("temperature") && device().heating) action = 2;
        }
        SHome.Device device = device();
        int preferred = action == 2 ? previous.temperature : defaultTemperature(device);
        temperature = Math.max(device.minimum(), Math.min(40, preferred));
    }

    static void open(MainActivity activity, List<SHome.Device> devices, DeviceSchedule previous, Saved save) {
        if (previous != null && devices.stream().noneMatch(device -> sameDevice(device, previous.device))) {
            devices = new ArrayList<>(devices);
            devices.add(previous.device);
        }
        if (devices.isEmpty()) return;
        new ScheduleEditor(activity, devices, previous).show(previous == null, save);
    }

    private void show(boolean adding, Saved save) {
        String title = adding ? "예약 추가" : "예약 수정";
        LinearLayout panel = activity.column(0);
        panel.setBackground(activity.background(CARD, 24));
        TextView heading = activity.text(title, 24, INK, true);
        heading.setPadding(activity.dp(20), activity.dp(18), activity.dp(20), activity.dp(8));
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        activity.add(panel, heading, 0);

        LinearLayout fields = activity.column(20);
        fields.setPadding(activity.dp(20), 0, activity.dp(20), activity.dp(12));
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(fields);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, -2, 1));

        timeButton = activity.button("", false, view -> new TimePickerDialog(activity, (picker, hour, minute) -> {
            time = LocalTime.of(hour, minute);
            updateTime();
        }, time.getHour(), time.getMinute(), false).show());
        timeButton.setTextSize(36);
        timeButton.setFontFeatureSettings("tnum");
        timeButton.setMinHeight(activity.dp(68));
        timeButton.setMinimumHeight(activity.dp(68));
        label(fields, "실행 시간", 0);
        activity.add(fields, timeButton, 6);

        label(fields, "기기", 16);
        if (devices.size() == 1) {
            activity.add(fields, activity.text(deviceName(device()), 17, INK, true), 4);
        } else {
            deviceButton = activity.button("", false, view -> chooseDevice());
            activity.add(fields, deviceButton, 6);
        }

        label(fields, "동작", 16);
        LinearLayout choices = new LinearLayout(activity);
        for (int i = 0; i < actions.length; i++) {
            final int value = i;
            actions[i] = activity.button(ACTIONS[i], false, view -> {
                action = value;
                updateFields();
            });
            addChoice(choices, actions[i]);
        }
        activity.add(fields, choices, 6);

        temperatureRow = new LinearLayout(activity);
        temperatureRow.setGravity(Gravity.CENTER_VERTICAL);
        cooler = activity.button("−", false, view -> changeTemperature(-1));
        cooler.setContentDescription("희망 온도 낮추기");
        temperatureRow.addView(cooler, activity.dp(48), -2);
        temperatureValue = activity.text("", 22, INK, true);
        temperatureValue.setGravity(Gravity.CENTER);
        temperatureValue.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        temperatureRow.addView(temperatureValue, new LinearLayout.LayoutParams(0, -2, 1));
        warmer = activity.button("+", false, view -> changeTemperature(1));
        warmer.setContentDescription("희망 온도 높이기");
        temperatureRow.addView(warmer, activity.dp(48), -2);
        activity.add(fields, temperatureRow, 8);

        label(fields, "반복 요일", 16);
        TextView frequency = activity.text("", 13, MUTED, false);
        frequency.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        activity.add(fields, frequency, 2);
        int width = activity.getResources().getConfiguration().screenWidthDp;
        float fontScale = activity.getResources().getConfiguration().fontScale;
        int columns = width >= 480 && fontScale <= 1.15f ? DAYS.length + 1 : 4;
        daily = activity.button("매일", false, view -> {
            days = days == DAILY ? 0 : DAILY;
            updateDays(frequency);
        });
        daily.setPadding(activity.dp(4), 0, activity.dp(4), 0);
        for (int start = 0; start < DAYS.length; start += columns) {
            LinearLayout row = new LinearLayout(activity);
            for (int i = start; i < Math.min(start + columns, DAYS.length); i++) {
                final int index = i;
                Button day = activity.button(DAYS[i], false, view -> {
                    days ^= 1 << index;
                    updateDays(frequency);
                });
                day.setContentDescription(DAYS[i] + "요일 반복");
                day.setPadding(activity.dp(4), 0, activity.dp(4), 0);
                weekdays[i] = day;
                addChoice(row, day);
            }
            if (start + columns >= DAYS.length) addChoice(row, daily);
            activity.add(fields, row, 6);
        }

        AlertDialog sheet = new AlertDialog.Builder(activity).setView(panel).create();
        LinearLayout footer = new LinearLayout(activity);
        footer.setPadding(activity.dp(20), activity.dp(8), activity.dp(20), activity.dp(16));
        addChoice(footer, activity.button("취소", false, view -> sheet.dismiss()));
        addChoice(footer, activity.button("저장", true, view -> {
            sheet.dismiss();
            save.save(device(), action == 2 ? "temperature" : action == 1 ? "off" : "on",
                    temperature, time.getHour(), time.getMinute(), days);
        }));
        activity.add(panel, footer, 0);
        updateTime();
        updateFields();
        updateDays(frequency);
        MainActivity.showSheet(sheet);
        if (sheet.getWindow() != null) {
            sheet.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            sheet.getWindow().setTitle(title);
            sheet.getWindow().setLayout(Math.min(activity.getResources().getDisplayMetrics().widthPixels,
                    activity.dp(520)), -2);
        }
    }

    private void chooseDevice() {
        String[] names = new String[devices.size()];
        for (int i = 0; i < names.length; i++) names[i] = deviceName(devices.get(i));
        new AlertDialog.Builder(activity).setTitle("예약할 기기")
                .setSingleChoiceItems(names, selected, (dialog, which) -> {
                    if (selected != which) {
                        selected = which;
                        action = 0;
                        temperature = defaultTemperature(device());
                        updateFields();
                    }
                    dialog.dismiss();
                }).setNegativeButton("취소", null).show();
    }

    private void updateTime() {
        String value = DeviceSchedule.timeLabel(time);
        timeButton.setText(value);
        timeButton.setContentDescription("실행 시간 " + value + ", 변경");
    }

    private void updateFields() {
        if (deviceButton != null) {
            String name = deviceName(device());
            deviceButton.setText(name);
            deviceButton.setContentDescription("예약 기기 " + name + ", 변경");
        }
        for (int i = 0; i < actions.length; i++) {
            actions[i].setVisibility(i == 2 && !device().heating ? View.GONE : View.VISIBLE);
            markSelected(actions[i], i == action);
        }
        temperatureRow.setVisibility(action == 2 ? View.VISIBLE : View.GONE);
        changeTemperature(0);
    }

    private void changeTemperature(int delta) {
        int minimum = device().minimum();
        temperature = Math.max(minimum, Math.min(40, temperature + delta));
        temperatureValue.setText(temperature + "°C");
        cooler.setEnabled(temperature > minimum);
        warmer.setEnabled(temperature < 40);
    }

    private void updateDays(TextView frequency) {
        for (int i = 0; i < weekdays.length; i++) {
            markSelected(weekdays[i], (days & (1 << i)) != 0);
        }
        markSelected(daily, days == DAILY);
        frequency.setText(frequency(days));
    }

    private void markSelected(Button button, boolean selected) {
        button.setSelected(selected);
        button.setTextColor(selected ? Color.WHITE : INK);
        button.setBackgroundTintList(ColorStateList.valueOf(selected ? activity.primaryColor() : SOFT));
        if (Build.VERSION.SDK_INT >= 30) button.setStateDescription(selected ? "선택됨" : "선택 안 됨");
    }

    private void addChoice(LinearLayout row, View button) {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -2, 1);
        if (row.getChildCount() > 0) size.setMarginStart(activity.dp(8));
        row.addView(button, size);
    }

    private void label(LinearLayout fields, String value, int top) {
        activity.add(fields, activity.text(value, 14, MUTED, true), top);
    }

    private SHome.Device device() {
        return devices.get(selected);
    }

    private String deviceName(SHome.Device device) {
        return activity.deviceName(device) + (device.heating ? " · 난방" : " · 조명");
    }

    private static int defaultTemperature(SHome.Device device) {
        return device.target == null ? 22 : (int) Math.round(device.target);
    }

    static String frequency(int days) {
        if (days == 0) return "한 번";
        if (days == DAILY) return "매일";
        if (days == 31) return "평일";
        if (days == 96) return "주말";
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < DAYS.length; i++) {
            if ((days & (1 << i)) == 0) continue;
            if (names.length() > 0) names.append(" · ");
            names.append(DAYS[i]);
        }
        return names.toString();
    }

    static boolean sameDevice(SHome.Device a, SHome.Device b) {
        return a.type.equals(b.type) && a.parent.equals(b.parent) && a.address.equals(b.address);
    }
}
