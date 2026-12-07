package com.layland.ramianshome;

import android.app.AlertDialog;
import android.content.Context;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.TimePicker;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

final class ScheduleEditor {
    static final String[] DAYS = {"월", "화", "수", "목", "금", "토", "일"};

    interface Saved {
        void save(SHome.Device device, String action, int temperature, int hour, int minute, int days);
    }

    private ScheduleEditor() {}

    static void open(Context context, List<SHome.Device> devices, DeviceSchedule previous, Saved save) {
        int space = Math.round(20 * context.getResources().getDisplayMetrics().density);
        LinearLayout fields = new LinearLayout(context);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(space, space / 2, space, space / 2);

        List<String> names = new ArrayList<>();
        int selected = 0;
        for (int i = 0; i < devices.size(); i++) {
            SHome.Device device = devices.get(i);
            names.add(device.name + (device.heating ? " · 난방" : " · 조명"));
            if (previous != null && sameDevice(device, previous.device)) selected = i;
        }
        Spinner deviceSelection = new Spinner(context);
        boolean singleDevice = devices.size() == 1;
        deviceSelection.setAdapter(adapter(context, names.toArray(new String[0])));
        deviceSelection.setSelection(selected);
        if (!singleDevice) {
            label(fields, "기기");
            fields.addView(deviceSelection);
        }

        Spinner actionSelection = new Spinner(context);
        label(fields, "동작");
        fields.addView(actionSelection);
        NumberPicker degrees = new NumberPicker(context);
        degrees.setMinValue(5);
        degrees.setMaxValue(40);
        degrees.setWrapSelectorWheel(false);
        degrees.setDescendantFocusability(NumberPicker.FOCUS_BLOCK_DESCENDANTS);
        fields.addView(degrees);
        int[] lastDevice = {-1};
        Selection.Handler configureActions = position -> {
            if (lastDevice[0] == position) return;
            SHome.Device device = devices.get(position);
            actionSelection.setAdapter(adapter(context, device.heating
                    ? new String[]{"켜기", "끄기", "희망 온도 설정"}
                    : new String[]{"켜기", "끄기"}));
            degrees.setMinValue(device.minimum());
            int preferred = device.target == null ? 22 : (int) Math.round(device.target);
            if (lastDevice[0] == -1 && previous != null) {
                if (previous.action.equals("off")) actionSelection.setSelection(1);
                if (previous.action.equals("temperature") && device.heating) {
                    actionSelection.setSelection(2);
                    preferred = previous.temperature;
                }
            }
            degrees.setValue(Math.max(device.minimum(), Math.min(40, preferred)));
            degrees.setVisibility(actionSelection.getSelectedItemPosition() == 2 ? View.VISIBLE : View.GONE);
            lastDevice[0] = position;
        };
        configureActions.selected(selected);
        if (!singleDevice) deviceSelection.setOnItemSelectedListener(new Selection(configureActions));
        actionSelection.setOnItemSelectedListener(new Selection(position ->
                degrees.setVisibility(position == 2 ? View.VISIBLE : View.GONE)));

        label(fields, "시간");
        TimePicker time = new TimePicker(context);
        time.setIs24HourView(true);
        LocalTime soon = LocalTime.now().plusMinutes(5);
        time.setHour(previous == null ? soon.getHour() : previous.hour);
        time.setMinute(previous == null ? soon.getMinute() : previous.minute);
        fields.addView(time);
        label(fields, "반복 요일 (선택하지 않으면 한 번)");
        CheckBox[] weekdays = new CheckBox[DAYS.length];
        for (int offset = 0; offset < DAYS.length; offset += 4) {
            LinearLayout row = new LinearLayout(context);
            for (int i = offset; i < Math.min(offset + 4, DAYS.length); i++) {
                weekdays[i] = new CheckBox(context);
                weekdays[i].setText(DAYS[i]);
                weekdays[i].setContentDescription(DAYS[i] + "요일 반복");
                weekdays[i].setChecked(previous != null && (previous.days & (1 << i)) != 0);
                row.addView(weekdays[i], new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            }
            fields.addView(row);
        }
        ScrollView content = new ScrollView(context);
        content.addView(fields);
        String title = (singleDevice ? devices.get(0).name + " " : "")
                + (previous == null ? "예약 추가" : "예약 수정");
        AlertDialog sheet = new AlertDialog.Builder(context).setTitle(title)
                .setView(content).setNegativeButton("취소", null)
                .setPositiveButton("저장", (dialog, which) -> {
                    int days = 0;
                    for (int i = 0; i < weekdays.length; i++) {
                        if (weekdays[i].isChecked()) days |= 1 << i;
                    }
                    int action = actionSelection.getSelectedItemPosition();
                    int position = singleDevice ? 0 : deviceSelection.getSelectedItemPosition();
                    if (position < 0) return;
                    save.save(devices.get(position),
                            action == 2 ? "temperature" : action == 1 ? "off" : "on",
                            degrees.getValue(), time.getHour(), time.getMinute(), days);
                }).create();
        MainActivity.showSheet(sheet);
    }

    private static ArrayAdapter<String> adapter(Context context, String[] values) {
        ArrayAdapter<String> adapter = new ArrayAdapter<>(context, android.R.layout.simple_spinner_item, values);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        return adapter;
    }

    private static void label(LinearLayout fields, String name) {
        TextView title = new TextView(fields.getContext());
        title.setText(name);
        title.setTextSize(14);
        fields.addView(title);
    }

    static boolean sameDevice(SHome.Device a, SHome.Device b) {
        return a.type.equals(b.type) && a.parent.equals(b.parent) && a.address.equals(b.address);
    }

    private static final class Selection implements AdapterView.OnItemSelectedListener {
        interface Handler { void selected(int position); }
        private final Handler handler;
        Selection(Handler handler) { this.handler = handler; }
        @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
            handler.selected(position);
        }
        @Override public void onNothingSelected(AdapterView<?> parent) {}
    }
}
