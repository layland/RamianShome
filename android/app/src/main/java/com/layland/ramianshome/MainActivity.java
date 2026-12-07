package com.layland.ramianshome;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Build;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.security.SecureRandom;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int BACKGROUND = 0xfff2f3ed;
    private static final int CARD = 0xfffffefa;
    private static final int INK = 0xff202b22;
    private static final int MUTED = 0xff536153;
    private static final int GREEN = 0xff273e2e;
    private static final int LIME = 0xffe5edcc;
    private static final int ERROR = 0xff8e3c31;
    private static final int MATCH = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    private static final String RETRY_AT = "login_retry_at";
    private static final String[] SECTIONS = {"기기", "홈모드", "에너지", "관리비"};
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<SHome.Device> devices = new ArrayList<>();
    private final JSONObject[] data = new JSONObject[4];
    private SHome client;
    private LinearLayout root;
    private LinearLayout content;
    private TextView status;
    private int page;
    private boolean busy;
    private boolean devicesLoaded;

    private interface Job<T> { T run() throws Exception; }
    private interface Done<T> { void accept(T result); }

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(BACKGROUND);
        getWindow().setNavigationBarColor(BACKGROUND);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        render();
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable background(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private LinearLayout column(int padding) {
        LinearLayout result = new LinearLayout(this);
        result.setOrientation(LinearLayout.VERTICAL);
        result.setPadding(dp(padding), dp(padding), dp(padding), dp(padding));
        return result;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView result = new TextView(this);
        result.setText(value);
        result.setTextSize(size);
        result.setTextColor(color);
        if (bold) result.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        result.setLineSpacing(dp(2), 1);
        return result;
    }

    private Button button(String label, boolean primary, View.OnClickListener action) {
        Button result = new Button(this);
        result.setText(label);
        result.setTextSize(14);
        result.setTextColor(primary ? Color.WHITE : INK);
        result.setAllCaps(false);
        result.setMinHeight(dp(48));
        result.setMinimumHeight(dp(48));
        result.setPadding(dp(10), 0, dp(10), 0);
        result.setBackground(background(primary ? GREEN : LIME, 13));
        result.setEnabled(!busy);
        result.setOnClickListener(view -> { if (!busy) action.onClick(view); });
        return result;
    }

    private void render() {
        root = column(0);
        root.setBackgroundColor(BACKGROUND);
        if (Build.VERSION.SDK_INT >= 35) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets space = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(space.left, space.top, space.right, space.bottom);
                return insets;
            });
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = column(20);
        scroll.addView(content, MATCH, WRAP);
        root.addView(scroll, MATCH, MATCH);
        setContentView(root);
        header();
        status = text("", 14, MUTED, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        add(content, status, 12);
        if (client == null) renderLogin();
        else renderDashboard();
    }

    private void add(LinearLayout parent, View view, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH, WRAP);
        params.topMargin = dp(top);
        parent.addView(view, params);
    }

    private LinearLayout card(LinearLayout parent, int top) {
        LinearLayout card = column(17);
        card.setBackground(background(CARD, 18));
        add(parent, card, top);
        return card;
    }

    private void header() {
        LinearLayout heading = column(18);
        heading.setBackground(background(GREEN, 20));
        content.addView(heading, MATCH, WRAP);
        add(heading, text("직방 sHome", 13, LIME, true), 0);
        add(heading, text("우리집", 30, Color.WHITE, true), 5);
        add(heading, text(client == null ? "조명과 난방을 한 화면에서" :
                client.isMhps() ? "MHPS 세대 연결됨" : "레거시 세대 연결됨",
                14, LIME, false), 5);
    }

    private EditText input(String hint, int type) {
        EditText value = new EditText(this);
        value.setTextSize(16);
        value.setHint(hint);
        value.setTextColor(INK);
        value.setSingleLine(true);
        value.setInputType(type);
        value.setPadding(dp(13), dp(12), dp(13), dp(12));
        value.setBackground(background(BACKGROUND, 12));
        value.setBackgroundTintList(ColorStateList.valueOf(BACKGROUND));
        return value;
    }

    private void renderLogin() {
        LinearLayout panel = card(content, 10);
        add(panel, text("우리집 연결하기", 22, INK, true), 0);
        add(panel, text("기존 직방 sHome 계정으로 로그인하세요.", 14, MUTED, false), 5);
        EditText account = input("sHome 아이디", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        account.setAutofillHints(View.AUTOFILL_HINT_USERNAME);
        EditText password = input("sHome 비밀번호", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setAutofillHints(View.AUTOFILL_HINT_PASSWORD);
        add(panel, account, 16);
        add(panel, password, 9);
        add(panel, button("sHome 연결", true, view -> {
            long remaining = preferences().getLong(RETRY_AT, 0) - System.currentTimeMillis();
            if (remaining > 0) {
                message("로그인을 다시 시도하려면 " + waitTime((remaining + 999) / 1000)
                        + "을 기다려 주세요.", true);
                return;
            }
            String username = account.getText().toString().trim();
            String secret = password.getText().toString();
            if (username.isEmpty() || secret.isEmpty()) {
                message("아이디와 비밀번호를 입력해 주세요.", true);
                return;
            }
            password.setText("");
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(password.getWindowToken(), 0);
            run("sHome에 연결하는 중…", () -> {
                SHome candidate = new SHome();
                candidate.login(username, secret, installationId());
                return candidate;
            }, connected -> {
                preferences().edit().remove(RETRY_AT).apply();
                client = connected;
                page = 0;
                render();
                refresh();
            });
        }), 14);
        add(panel, text("계정 비밀번호는 앱에 저장하지 않습니다.", 12, MUTED, false), 12);
    }

    private SharedPreferences preferences() {
        return getSharedPreferences("installation", MODE_PRIVATE);
    }

    private String installationId() {
        SharedPreferences preferences = preferences();
        String existing = preferences.getString("device_id", "");
        if (existing.matches("[0-9a-f]{16}")) return existing;
        byte[] bytes = new byte[8];
        new SecureRandom().nextBytes(bytes);
        StringBuilder id = new StringBuilder();
        for (byte b : bytes) id.append(String.format(Locale.ROOT, "%02x", b & 255));
        preferences.edit().putString("device_id", id.toString()).apply();
        return id.toString();
    }

    private void renderDashboard() {
        LinearLayout tabs = new LinearLayout(this);
        for (int i = 0; i < SECTIONS.length; i++) {
            final int next = i;
            Button tab = button(SECTIONS[i], page == i, view -> {
                page = next;
                render();
                if (page == 0 ? !devicesLoaded : data[page] == null) refresh();
            });
            tab.setSelected(page == i);
            LinearLayout.LayoutParams dims = new LinearLayout.LayoutParams(0, WRAP, 1);
            dims.rightMargin = i == SECTIONS.length - 1 ? 0 : dp(5);
            tabs.addView(tab, dims);
        }
        add(content, tabs, 12);
        if (page == 0) renderDevices();
        if (page == 1) renderHomeMode();
        if (page == 2) renderEnergy();
        if (page == 3) renderExpenses();
        LinearLayout tools = new LinearLayout(this);
        tools.setGravity(Gravity.END);
        tools.addView(button("새로고침", false, view -> refresh()));
        LinearLayout.LayoutParams logout = new LinearLayout.LayoutParams(WRAP, WRAP);
        logout.leftMargin = dp(8);
        tools.addView(button("연결 해제", false, view -> logout()), logout);
        add(content, tools, 16);
    }

    private void logout() {
        client = null;
        devices.clear();
        devicesLoaded = false;
        for (int i = 0; i < data.length; i++) data[i] = null;
        render();
    }

    private void refresh() {
        if (busy || client == null) return;
        final int selected = page;
        final SHome connection = client;
        if (selected == 0) {
            run("조명과 난방 상태를 읽고 있어요.", connection::devices, result -> {
                devicesLoaded = true;
                devices.clear();
                devices.addAll(result.devices);
                render();
                if (result.partial) message("일부 기기를 읽지 못했어요. 다시 조회할 수 있습니다.", true);
            });
            return;
        }
        run(SECTIONS[selected] + " 정보를 읽고 있어요.", () -> {
            if (selected == 1) return connection.homeMode();
            if (selected == 2) return connection.energy();
            return connection.expenses();
        }, value -> {
            data[selected] = value;
            render();
        });
    }

    private <T> void run(String starting, Job<T> job, Done<T> done) {
        if (busy) return;
        busy = true;
        boolean loggingIn = client == null;
        message(starting, false);
        worker.submit(() -> {
            try {
                T result = job.run();
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    busy = false;
                    done.accept(result);
                });
            } catch (Exception error) {
                if (loggingIn && error instanceof SHome.Failure) {
                    SHome.Failure failure = (SHome.Failure) error;
                    long seconds = failure.retryAfterSeconds;
                    if (seconds == 0 && failure.status == 401) seconds = 20;
                    if (seconds > 0) {
                        long deadline = System.currentTimeMillis() + seconds * 1000;
                        preferences().edit().putLong(RETRY_AT, deadline).apply();
                    }
                }
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    busy = false;
                    if (error instanceof SHome.Failure) {
                        SHome.Failure failure = (SHome.Failure) error;
                        String hint = failure.retryAfterSeconds == 0 ? ""
                                : " 약 " + waitTime(failure.retryAfterSeconds) + " 뒤에 다시 시도해 주세요.";
                        message(failure.getMessage() + hint, true);
                    } else {
                        message("sHome에 연결하지 못했어요. 잠시 후 다시 시도해 주세요.", true);
                    }
                });
            }
        });
    }

    private void message(String value, boolean error) {
        status.setText(value);
        status.setTextColor(error ? ERROR : MUTED);
        status.setVisibility(View.VISIBLE);
    }

    private static String waitTime(long seconds) {
        return seconds >= 60 ? ((seconds + 59) / 60) + "분" : seconds + "초";
    }

    private void renderDevices() {
        if (devices.isEmpty()) {
            add(card(content, 13), text(devicesLoaded ? "조회된 조명이나 난방 기기가 없어요."
                    : "기기 목록을 조회해 주세요.", 15, MUTED, false), 0);
        }
        for (boolean heating : new boolean[]{false, true}) {
            if (devices.stream().noneMatch(device -> device.heating == heating)) continue;
            add(content, text(heating ? "난방" : "조명", 20, INK, true), 18);
            for (int index = 0; index < devices.size(); index++) {
                SHome.Device device = devices.get(index);
                if (device.heating == heating) renderDevice(index, device);
            }
        }
    }

    private void renderDevice(int index, SHome.Device device) {
        LinearLayout card = card(content, 8);
        add(card, text(device.name, 18, INK, true), 0);
        String state = device.on == null ? "전원 상태 확인 안 됨" : device.on ? "켜짐" : "꺼짐";
        if (device.heating && device.current != null) state += " · 현재 " + amount(device.current, "°C");
        add(card, text(state, 14, MUTED, false), 4);
        LinearLayout controls = new LinearLayout(this);
        if (device.on == null || !device.on) {
            controls.addView(button("켜기", true, view -> control(index, device, true, null)));
        }
        if (device.on == null || device.on) {
            controls.addView(button("끄기", false, view -> control(index, device, false, null)));
        }
        add(card, controls, 9);
        if (device.heating) {
            LinearLayout setting = new LinearLayout(this);
            setting.setGravity(Gravity.CENTER_VERTICAL);
            EditText temperature = input("희망 온도", InputType.TYPE_CLASS_NUMBER);
            temperature.setContentDescription(device.name + " 희망 온도");
            if (device.target != null) temperature.setText(String.valueOf(device.target.intValue()));
            setting.addView(temperature, new LinearLayout.LayoutParams(0, WRAP, 1));
            Button save = button("온도 적용", false, view -> {
                try {
                    int degrees = Integer.parseInt(temperature.getText().toString());
                    if (degrees < device.minimum() || degrees > 40) throw new NumberFormatException();
                    control(index, device, null, degrees);
                } catch (NumberFormatException ignored) {
                    message(device.minimum() + "~40°C 사이의 온도를 입력해 주세요.", true);
                }
            });
            LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(WRAP, WRAP);
            saveParams.leftMargin = dp(8);
            setting.addView(save, saveParams);
            add(card, setting, 9);
        }
    }

    private void control(int index, SHome.Device device, Boolean on, Integer temperature) {
        SHome connection = client;
        run(device.name + " 상태를 확인하고 있어요.", () -> connection.command(device, on, temperature),
                confirmed -> {
                    if (confirmed != null) {
                        devices.set(index, confirmed);
                        render();
                        message(device.name + " · sHome에서 반영을 확인했어요.", false);
                    } else {
                        message(device.name + " · 명령 반영을 확인하지 못했어요. 새로고침하거나 월패드를 확인해 주세요.", true);
                    }
                });
    }

    private void renderHomeMode() {
        LinearLayout panel = card(content, 15);
        add(panel, text("현재 홈모드", 20, INK, true), 0);
        JSONObject info = data[1];
        if (info == null) return;
        String state = SHome.field(info, "state");
        String name = "";
        for (JSONObject option : SHome.rows(info, "modeList")) {
            if (SHome.field(option, "code").equals(state)) name = SHome.field(option, "name");
        }
        add(panel, text(name.isEmpty() ? "이 세대에서 홈모드 상태를 받지 못했어요." : name,
                name.isEmpty() ? 15 : 27, INK, !name.isEmpty()), 7);
    }

    private static String amount(double amount, String unit) {
        NumberFormat formatter = NumberFormat.getNumberInstance(Locale.KOREA);
        formatter.setMaximumFractionDigits(2);
        return formatter.format(amount) + (unit.isEmpty() ? "" : " " + unit);
    }

    private static JSONObject latest(List<JSONObject> items, boolean legacy) {
        if (items.isEmpty()) return new JSONObject();
        JSONObject result = legacy ? items.get(0) : items.get(items.size() - 1);
        for (JSONObject candidate : items) {
            if (periodValue(candidate, legacy) > periodValue(result, legacy)) result = candidate;
        }
        return result;
    }

    private static int periodValue(JSONObject row, boolean legacy) {
        int year = row.optInt(legacy ? "search_year" : "year", 0);
        int month = row.optInt(legacy ? "search_month" : "month", 0);
        return year > 0 && month >= 1 && month <= 12 ? year * 100 + month : 0;
    }

    private static String period(JSONObject row, boolean legacy) {
        int value = periodValue(row, legacy);
        return value == 0 ? "" : value / 100 + "년 " + value % 100 + "월";
    }

    private void renderEnergy() {
        JSONObject results = data[2];
        if (results == null) return;
        final String[] labels = {"전기", "수도", "가스", "난방", "온수"};
        final String[] keys = {"electric", "water", "gas", "heating", "hotwater"};
        final String[] units = {"kWh", "㎥", "㎥", "㎥", "㎥"};
        boolean showLegacy = !client.isMhps();
        boolean shown = false;
        if (showLegacy) {
            JSONObject month = latest(SHome.rows(results, "data"), true);
            for (int i = 0; i < labels.length; i++) {
                Double value = SHome.number(month, keys[i] + "_amount");
                String unit = SHome.field(results, keys[i] + "_unit");
                if (value != null) {
                    shown = true;
                    row(labels[i] + " 사용량", amount(value, unit.isEmpty() ? units[i] : unit), period(month, true));
                }
            }
        } else {
            for (JSONObject entry : SHome.rows(results, "energyList")) {
                int index = entry.optInt("energyType", 0) - 1;
                if (index < 0 || index >= labels.length) continue;
                JSONObject month = latest(SHome.rows(entry, "monthList"), false);
                Double value = SHome.number(month, "usageAmount");
                if (value != null) {
                    shown = true;
                    row(labels[index] + " 사용량", amount(value, units[index]), period(month, false));
                }
            }
        }
        if (!shown) row("에너지 사용량", "조회할 데이터가 없어요.", "");
    }

    private void renderExpenses() {
        JSONObject results = data[3];
        if (results == null) return;
        JSONObject month = latest(SHome.rows(results, "monthList"), false);
        List<JSONObject> fees = SHome.rows(month, "feeList");
        if (fees.isEmpty()) {
            row("관리비", "이 세대에서 조회할 관리비 내역이 없어요.", "");
            return;
        }
        String billing = period(month, false);
        if (!billing.isEmpty()) add(content, text(billing + " 관리비", 20, INK, true), 15);
        for (JSONObject fee : fees) {
            String name = SHome.field(fee, "name");
            Double value = SHome.number(fee, "value");
            if (!name.isEmpty() && value != null) row(name, amount(value, "원"), "");
        }
    }

    private void row(String title, String value, String detail) {
        LinearLayout panel = card(content, 9);
        add(panel, text(title, 15, MUTED, true), 0);
        add(panel, text(value, 20, INK, true), 4);
        if (!detail.isEmpty()) add(panel, text(detail, 13, MUTED, false), 3);
    }
}
