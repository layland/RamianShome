package com.layland.ramianshome;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.provider.Settings;
import android.text.InputType;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.TextUtils;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONObject;

import java.security.SecureRandom;
import java.text.NumberFormat;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int BACKGROUND = 0xfffaf7f2;
    static final int CARD = 0xffffffff;
    static final int INK = 0xff292633;
    static final int MUTED = 0xff5f596a;
    static final int SOFT = 0xfff0ebf5;
    private static final int SELECTED_SURFACE = 0xffe8dcf5;
    private static final int OUTLINE = 0xffe6dfe9;
    private static final int CONTROL_OUTLINE = 0xff796981;
    private static final int RIPPLE = 0x262f2440;
    private static final int POWER_ON = 0xff087349;
    private static final int POWER_OFF = 0xff49566e;
    private static final int POWER_UNKNOWN = 0xff81551f;
    private static final int UNKNOWN_SURFACE = 0xfff6e8d5;
    private static final int ACTIVE_CARD = 0xffcdefd9;
    private static final int ACTIVE_OUTLINE = 0xff86ba9f;
    private static final int ACTIVE_ICON = 0xffb8e4c7;
    private static final int TOUCH_SIZE = 48;
    private static final int CONTROL_GAP = 8;
    private static final int CARD_GAP = 12;
    private static final int SCREEN_GUTTER = 16;
    private static final int ERROR = 0xff8e3c31;
    private static final int ERROR_BACKGROUND = 0xfff8ebe7;
    private static final int MATCH = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    private static final String RETRY_AT = "login_retry_at";
    private static final String ASKED_SCHEDULE_NOTIFICATIONS = "asked_schedule_notifications";
    private static final int SCHEDULE_NOTIFICATION_PERMISSION = 9;
    private static final int HOME = 0;
    private static final int HOME_MODE = 1;
    private static final int ENERGY = 2;
    private static final int EXPENSES = 3;
    private static final int SCHEDULES = 4;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<SHome.Device> devices = new ArrayList<>();
    private final JSONObject[] data = new JSONObject[4];
    private SHome client;
    private String owner = "";
    private LinearLayout root;
    private LinearLayout content;
    private ScrollView scroll;
    private TextView status;
    private Button homeModeChip;
    private int page;
    private int infoPage = ENERGY;
    private boolean busy;
    private boolean devicesLoaded;
    private String pendingShortcut;

    private interface Job<T> { T run() throws Exception; }
    private interface Done<T> { void accept(T result); }

    private static final class DeviceRefresh {
        final SHome client;
        final SHome.DeviceList result;

        DeviceRefresh(SHome client, SHome.DeviceList result) {
            this.client = client;
            this.result = result;
        }
    }

    private static final class ModeChange {
        final JSONObject mode;
        final SHome.DeviceList devices;

        ModeChange(JSONObject mode, SHome.DeviceList devices) {
            this.mode = mode;
            this.devices = devices;
        }
    }

    private static final class BulkRefresh {
        final SHome client;
        final SHome.BulkOff result;

        BulkRefresh(SHome client, SHome.BulkOff result) {
            this.client = client;
            this.result = result;
        }
    }

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pendingShortcut = DeviceShortcuts.take(getIntent());
        if (ScheduleNotifications.OPEN_SCHEDULES.equals(getIntent().getAction())) page = SCHEDULES;
        getWindow().setStatusBarColor(BACKGROUND);
        getWindow().setNavigationBarColor(BACKGROUND);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        render();
        String savedOwner = ScheduleAccount.storedOwner(this);
        if (!savedOwner.isEmpty()) {
            run("저장된 로그인 정보를 확인하고 있어요.", () -> {
                ScheduleAccount.Connection account = ScheduleAccount.read(this, savedOwner);
                return account == null ? null : account.restore();
            }, saved -> {
                if (saved == null) {
                    render();
                    return;
                }
                client = saved;
                owner = savedOwner;
                devices.addAll(saved.cachedDevices());
                ScheduleAlarm.plan(this);
                render();
                if (pendingShortcut == null) refresh();
                if (ScheduleStore.list(this, owner).stream().anyMatch(MainActivity::activeSchedule)) {
                    enableScheduleNotifications(true);
                }
            });
        }
        runPendingShortcut();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String shortcut = DeviceShortcuts.take(intent);
        if (shortcut != null) {
            pendingShortcut = shortcut;
            runPendingShortcut();
            return;
        }
        if (!ScheduleNotifications.OPEN_SCHEDULES.equals(intent.getAction())) return;
        page = SCHEDULES;
        if (client != null && !busy) render();
    }

    @Override protected void onResume() {
        super.onResume();
        if (client != null && page == SCHEDULES && !busy) {
            ScheduleAlarm.plan(this);
            render();
        }
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (client != null && !busy) render();
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    int primaryColor() {
        return getColor(R.color.app_accent);
    }

    GradientDrawable background(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private GradientDrawable surface(int color, int outline, int radius) {
        GradientDrawable shape = background(color, radius);
        shape.setStroke(dp(1), outline);
        return shape;
    }

    private GradientDrawable deviceSurface(boolean on) {
        return surface(on ? ACTIVE_CARD : CARD, on ? ACTIVE_OUTLINE : OUTLINE, 22);
    }

    LinearLayout column(int padding) {
        LinearLayout result = new LinearLayout(this);
        result.setOrientation(LinearLayout.VERTICAL);
        result.setPadding(dp(padding), dp(padding), dp(padding), dp(padding));
        return result;
    }

    TextView text(String value, int size, int color, boolean bold) {
        TextView result = new TextView(this);
        result.setText(value);
        result.setTextSize(size);
        result.setTextColor(color);
        if (bold) result.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        result.setLineSpacing(dp(2), 1);
        return result;
    }

    Button button(String label, boolean primary, View.OnClickListener action) {
        Button result = new Button(this);
        result.setText(label);
        result.setTextSize(14);
        result.setTextColor(primary ? Color.WHITE : INK);
        result.setAllCaps(false);
        result.setMinHeight(dp(TOUCH_SIZE));
        result.setMinimumHeight(dp(TOUCH_SIZE));
        result.setPadding(dp(10), 0, dp(10), 0);
        result.setStateListAnimator(null);
        result.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),
                background(primary ? primaryColor() : SOFT, 16), null));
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
        header();
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        content = column(SCREEN_GUTTER);
        if (client != null && page == HOME) {
            content.setPadding(dp(SCREEN_GUTTER), dp(8), dp(SCREEN_GUTTER), dp(16));
        }
        scroll.addView(content, MATCH, WRAP);
        root.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 1));
        if (client == null) {
            renderLogin();
        } else {
            renderDashboard();
        }
        status = text("", 14, INK, false);
        status.setPadding(dp(14), dp(10), dp(14), dp(10));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        LinearLayout.LayoutParams statusPosition = new LinearLayout.LayoutParams(MATCH, WRAP);
        statusPosition.setMargins(dp(16), dp(6), dp(16), dp(8));
        root.addView(status, statusPosition);
        if (client != null) renderNavigation();
        setContentView(root);
    }

    void add(LinearLayout parent, View view, int top) {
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
        LinearLayout heading = new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.setPadding(dp(20), dp(10), dp(12), dp(8));
        String label = client == null || page == HOME ? "우리집" : page == SCHEDULES ? "예약" : "정보";
        TextView title = text(label, 30, INK, true);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        heading.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1));
        homeModeChip = null;
        if (client != null) {
            if (page == HOME && client.isMhps()) {
                homeModeChip = button("", false, view -> chooseHomeMode());
                homeModeChip.setTextSize(13);
                homeModeChip.setTextColor(primaryColor());
                homeModeChip.setSingleLine(true);
                homeModeChip.setMinimumWidth(0);
                homeModeChip.setMinWidth(0);
                homeModeChip.setMaxWidth(dp(112));
                homeModeChip.setEllipsize(TextUtils.TruncateAt.END);
                homeModeChip.setCompoundDrawablePadding(dp(4));
                homeModeChip.setCompoundDrawablesRelative(null, null,
                        new ControlIcon(ControlIcon.CHEVRON_DOWN, primaryColor(), dp(14)), null);
                heading.addView(homeModeChip, WRAP, WRAP);
                updateHomeModeChip();
            }
            heading.addView(toolbarButton("새로고침", ControlIcon.REFRESH, () -> refresh(null, true)));
            heading.addView(toolbarButton("더보기", ControlIcon.MORE, this::showSettings));
        }
        root.addView(heading, MATCH, WRAP);
    }

    private View toolbarButton(String label, int icon, Runnable action) {
        return iconButton(label, icon, INK, Color.TRANSPARENT, action);
    }

    private void showSettings() {
        List<String> labels = new ArrayList<>();
        List<Runnable> options = new ArrayList<>();
        if (page == HOME && !devices.isEmpty()) {
            labels.add("기기 이름 변경");
            options.add(this::chooseDeviceName);
        }
        labels.add("다시 로그인");
        options.add(this::openLogin);
        labels.add("연결 해제");
        options.add(() -> new AlertDialog.Builder(this).setTitle("sHome 연결을 해제할까요?")
                .setNegativeButton("취소", null)
                .setPositiveButton("연결 해제", (confirm, choice) -> logout())
                .show());
        new AlertDialog.Builder(this).setItems(labels.toArray(new String[0]),
                (dialog, which) -> options.get(which).run()).show();
    }

    String deviceName(SHome.Device device) {
        return DeviceNames.get(this, owner, device);
    }

    private TextView editableDeviceName(SHome.Device device) {
        String label = deviceName(device);
        TextView name = text(label, 17, INK, true);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setContentDescription(label + ", 이름 변경");
        name.setOnClickListener(view -> {
            if (!busy) editDeviceName(device);
        });
        return name;
    }

    private void chooseDeviceName() {
        List<SHome.Device> choices = new ArrayList<>(devices);
        String[] labels = choices.stream().map(device ->
                deviceName(device) + (device.heating ? " · 난방" : " · 조명")).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle("기기 이름 변경")
                .setItems(labels, (dialog, which) -> editDeviceName(choices.get(which))).show();
    }

    private void editDeviceName(SHome.Device device) {
        String account = owner;
        String current = deviceName(device);
        EditText field = input("기기 이름", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setText(current);
        field.selectAll();
        LinearLayout panel = column(20);
        add(panel, field, 0);
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("기기 이름 변경").setView(panel)
                .setNegativeButton("취소", null)
                .setPositiveButton("저장", null);
        if (!current.equals(device.name)) {
            builder.setNeutralButton("기본 이름", (dialog, which) -> saveDeviceName(account, device, ""));
        }
        AlertDialog dialog = builder.create();
        field.requestFocus();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = field.getText().toString().trim();
            if (name.isEmpty()) {
                field.setError("이름을 입력해 주세요.");
                return;
            }
            dialog.dismiss();
            saveDeviceName(account, device, name);
        });
    }

    private void saveDeviceName(String account, SHome.Device device, String name) {
        if (client == null || !account.equals(owner)) return;
        DeviceNames.set(this, owner, device, name);
        DeviceShortcuts.updateName(this, owner, device);
        renderPreservingScroll();
    }

    private ImageButton iconButton(String label, int icon, int foreground, int fill, Runnable action) {
        ImageButton control = new ImageButton(this);
        control.setContentDescription(label);
        control.setTooltipText(label);
        control.setStateListAnimator(null);
        control.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),
                new InsetDrawable(background(fill, 13), dp(4)),
                new InsetDrawable(background(Color.WHITE, 13), dp(4))));
        control.setImageDrawable(new ControlIcon(icon, foreground, dp(22)));
        control.setPadding(0, 0, 0, 0);
        control.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        control.setOnClickListener(view -> { if (!busy) action.run(); });
        control.setLayoutParams(new LinearLayout.LayoutParams(dp(TOUCH_SIZE), dp(TOUCH_SIZE)));
        return control;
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
        add(panel, text("직방 sHome 로그인", 22, INK, true), 0);
        EditText account = input("sHome 아이디", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        account.setAutofillHints(View.AUTOFILL_HINT_USERNAME);
        EditText password = input("sHome 비밀번호", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setAutofillHints(View.AUTOFILL_HINT_PASSWORD);
        add(panel, account, 16);
        add(panel, password, 9);
        CheckBox scheduleAccess = new CheckBox(this);
        scheduleAccess.setText("자동 재로그인·예약용 계정 정보 암호화 저장");
        scheduleAccess.setChecked(!ScheduleAccount.activeOwner(this).isEmpty());
        add(panel, scheduleAccess, 6);
        add(panel, button("로그인", true, view -> {
            long remaining = preferences().getLong(RETRY_AT, 0) - System.currentTimeMillis();
            if (remaining > 0) {
                message(waitTime((remaining + 999) / 1000) + " 뒤에 다시 로그인해 주세요.", true);
                return;
            }
            String username = account.getText().toString().trim();
            String secret = password.getText().toString();
            if (username.isEmpty() || secret.isEmpty()) {
                message("아이디와 비밀번호를 입력해 주세요.", true);
                return;
            }
            password.setText("");
            boolean keepScheduleAccess = scheduleAccess.isChecked();
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(password.getWindowToken(), 0);
            run("sHome에 로그인하고 있어요.", () -> {
                SHome candidate = new SHome();
                String installation = installationId();
                candidate.login(username, secret, installation);
                String accountScope = ScheduleAccount.owner(username);
                String previous = ScheduleAccount.activeOwner(this);
                if (!previous.isEmpty() && (!keepScheduleAccess || !accountScope.equals(previous))) {
                    ScheduleAlarm.disconnect(this);
                }
                try {
                    ScheduleAccount.connect(this, accountScope, username, secret,
                            installation, candidate, keepScheduleAccess);
                    ScheduleAlarm.plan(this);
                } catch (Exception storageError) {
                    ScheduleAlarm.disconnect(this);
                }
                return candidate;
            }, connected -> {
                preferences().edit().remove(RETRY_AT).apply();
                client = connected;
                try {
                    owner = ScheduleAccount.owner(username);
                } catch (Exception unavailable) {
                    owner = "";
                }
                page = 0;
                render();
                refresh();
            });
        }), 14);
        if (!ScheduleAccount.activeOwner(this).isEmpty()) {
            add(panel, button("예약 연결 해제", false, view -> logout()), 8);
        }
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
        if (page == HOME) renderDevices();
        else if (page == SCHEDULES) renderSchedules();
        else renderInformation();
    }

    private void renderNavigation() {
        View divider = new View(this);
        divider.setBackgroundColor(OUTLINE);
        root.addView(divider, MATCH, dp(1));
        LinearLayout tabs = new LinearLayout(this);
        tabs.setPadding(dp(SCREEN_GUTTER), dp(4), dp(SCREEN_GUTTER), dp(4));
        tabs.setBackgroundColor(CARD);
        int[] routes = {HOME, SCHEDULES, infoPage};
        int[] icons = {ControlIcon.HOME, ControlIcon.CLOCK, ControlIcon.BILL};
        String[] labels = {"우리집", "예약", "정보"};
        for (int i = 0; i < routes.length; i++) {
            final int next = routes[i];
            boolean selected = page == next;
            Button tab = button(labels[i], false, view -> showPage(next));
            tab.setSelected(selected);
            tab.setTextSize(12);
            tab.setTextColor(selected ? primaryColor() : MUTED);
            tab.setTypeface(Typeface.DEFAULT, selected ? Typeface.BOLD : Typeface.NORMAL);
            tab.setPadding(dp(2), dp(4), dp(2), dp(4));
            tab.setCompoundDrawablePadding(dp(2));
            GradientDrawable indicator = background(selected ? SELECTED_SURFACE : Color.TRANSPARENT, 16);
            indicator.setSize(dp(56), dp(28));
            LayerDrawable tabIcon = new LayerDrawable(new Drawable[]{
                    indicator, new ControlIcon(icons[i], selected ? primaryColor() : MUTED, dp(20))});
            tabIcon.setLayerSize(1, dp(20), dp(20));
            tabIcon.setLayerGravity(1, Gravity.CENTER);
            tab.setCompoundDrawablesWithIntrinsicBounds(null, tabIcon, null, null);
            tab.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),
                    background(CARD, 18), null));
            LinearLayout.LayoutParams dims = new LinearLayout.LayoutParams(0, WRAP, 1);
            dims.rightMargin = i == routes.length - 1 ? 0 : dp(3);
            tabs.addView(tab, dims);
        }
        root.addView(tabs, MATCH, WRAP);
    }

    private void showPage(int next) {
        if (page == next) return;
        page = next;
        if (page == ENERGY || page == EXPENSES) infoPage = page;
        render();
        if (page != SCHEDULES && (page == HOME ? !devicesLoaded : data[page] == null)) refresh();
    }

    private void renderInformation() {
        LinearLayout choices = new LinearLayout(this);
        for (int route : new int[]{ENERGY, EXPENSES}) {
            Button option = button(route == ENERGY ? "에너지" : "관리비", page == route,
                    view -> showPage(route));
            option.setSelected(page == route);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, WRAP, 1);
            if (route == EXPENSES) params.leftMargin = dp(6);
            choices.addView(option, params);
        }
        add(content, choices, 0);
        if (page == ENERGY) renderEnergy();
        else renderExpenses();
    }

    private void logout() {
        ScheduleAlarm.disconnect(this);
        openLogin();
    }

    private void openLogin() {
        client = null;
        owner = "";
        devices.clear();
        devicesLoaded = false;
        DeviceShortcuts.publish(this, "", devices);
        for (int i = 0; i < data.length; i++) data[i] = null;
        render();
    }

    private void refresh() {
        refresh(null, false);
    }

    private void runPendingShortcut() {
        if (busy || pendingShortcut == null) return;
        String shortcut = pendingShortcut;
        pendingShortcut = null;
        if (client == null) {
            message("sHome에 로그인한 뒤 바로가기를 다시 실행해 주세요.", true);
            return;
        }
        page = HOME;
        render();
        refresh(shortcut, false);
    }

    private void refresh(String shortcut, boolean refreshInventory) {
        if (busy || client == null) return;
        if (page == SCHEDULES) {
            render();
            return;
        }
        final int selected = page;
        final SHome connection = client;
        if (selected == HOME) {
            final String accountOwner = owner;
            run("조명과 난방 상태를 확인하고 있어요.",
                    () -> readDevices(connection, accountOwner, refreshInventory), refreshed -> {
                client = refreshed.client;
                SHome.DeviceList result = refreshed.result;
                updateDevices(result.devices, result.partial);
                render();
                if (shortcut != null) {
                    runShortcut(shortcut, result);
                    refreshHomeMode(refreshed.client);
                    return;
                }
                if (result.partial) message("일부 기기의 상태를 확인하지 못했어요. 새로고침을 눌러 주세요.", true);
                else if (!accountOwner.equals(ScheduleAccount.storedOwner(this))) {
                    message("이 기기에 로그인 상태를 저장하지 못했어요.", true);
                }
                refreshHomeMode(refreshed.client);
            });
            return;
        }
        String section = selected == ENERGY ? "에너지" : "관리비";
        run(section + " 정보를 불러오고 있어요.", () -> {
            if (selected == ENERGY) return connection.energy();
            return connection.expenses();
        }, value -> {
            data[selected] = value;
            render();
        });
    }

    private void updateDevices(List<SHome.Device> updated, boolean partial) {
        devicesLoaded = true;
        devices.clear();
        devices.addAll(updated);
        if (!partial) DeviceShortcuts.publish(this, owner, devices);
    }

    private void runShortcut(String shortcut, SHome.DeviceList current) {
        DeviceShortcuts.Action action = DeviceShortcuts.actions(owner, devices, this::deviceName).get(shortcut);
        if (action == null) {
            message(current.partial ? "기기 상태를 불러오지 못했어요. 바로가기를 다시 실행해 주세요."
                    : "이 바로가기의 기기를 찾을 수 없어요. 루틴에서 동작을 다시 선택해 주세요.", true);
            return;
        }
        if (action.deviceIndex < 0) {
            turnOffAll(action.heating, current);
            return;
        }
        SHome.Device device = devices.get(action.deviceIndex);
        if (Boolean.valueOf(action.on).equals(device.on)) {
            message(action.label + " · 이미 " + (action.on ? "켜져 있어요." : "꺼져 있어요."), false);
            return;
        }
        control(action.deviceIndex, device, action.on, null);
    }

    private void refreshHomeMode(SHome connection) {
        if (!connection.isMhps()) return;
        worker.submit(() -> {
            try {
                JSONObject result = connection.homeMode();
                runOnUiThread(() -> {
                    if (isDestroyed() || client != connection) return;
                    data[HOME_MODE] = result;
                    updateHomeModeChip();
                });
            } catch (Exception ignored) {
                // The optional home mode cannot block device controls.
            }
        });
    }

    private DeviceRefresh readDevices(SHome connection, String accountOwner, boolean refreshInventory) throws Exception {
        DeviceRefresh refreshed;
        try {
            refreshed = new DeviceRefresh(connection, connection.devices(refreshInventory));
        } catch (SHome.Failure rejected) {
            if (rejected.status != 401) throw rejected;
            ScheduleAccount.Connection saved = ScheduleAccount.read(this, accountOwner);
            if (saved == null) throw new ScheduleAccount.SignInRequired();
            SHome renewed = saved.reconnect(this, connection);
            try {
                refreshed = new DeviceRefresh(renewed, renewed.devices(refreshInventory));
            } catch (SHome.Failure expired) {
                if (expired.status == 401) throw new ScheduleAccount.SignInRequired();
                throw expired;
            }
        }
        try {
            ScheduleAccount.rememberSession(this, accountOwner, refreshed.client);
        } catch (Exception storageError) {
            // A valid live response can still be used if local storage is unavailable.
        }
        return refreshed;
    }

    private void renderSchedules() {
        boolean needsLogin = ScheduleAccount.needsLogin(this, owner);
        if (!ScheduleAccount.available(this, owner) || needsLogin) {
            LinearLayout notice = card(content, 0);
            add(notice, text(needsLogin ? "예약 연결을 다시 확인해 주세요" : "예약 연결이 필요해요",
                    18, INK, true), 0);
            add(notice, text(needsLogin ? "sHome에 다시 로그인하면 예약을 이어서 실행할 수 있어요."
                    : "다시 로그인할 때 자동 재로그인·예약용 계정 정보 암호화 저장을 선택해 주세요.",
                    14, MUTED, false), 7);
            add(notice, button("다시 로그인", true, view -> openLogin()), 10);
            if (!needsLogin) return;
        }
        if (!ScheduleAlarm.exactAvailable(this) && Build.VERSION.SDK_INT >= 31) {
            LinearLayout notice = card(content, 0);
            add(notice, text("정확한 알람 권한이 없으면 예약이 늦어질 수 있어요.", 14, MUTED, false), 0);
            add(notice, button("알람 권한 설정", false, view -> {
                try {
                    startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                            Uri.parse("package:" + getPackageName())));
                } catch (RuntimeException unsupported) {
                    message("휴대폰 설정에서 우리집 앱의 알람 및 리마인더 권한을 확인해 주세요.", true);
                }
            }), 8);
        }
        if (!ScheduleNotifications.enabled(this)) {
            add(content, button("예약 결과 알림 켜기", false,
                    view -> enableScheduleNotifications(false)), 12);
        }
        add(content, button("+  예약 추가", true, view -> editSchedule(null)), 12);
        ScheduleStore.expireUnconfirmed(this, owner, System.currentTimeMillis());
        List<DeviceSchedule> schedules = ScheduleStore.list(this, owner);
        if (schedules.isEmpty()) {
            add(card(content, 12), text("등록한 예약이 없어요.", 16, MUTED, false), 0);
            return;
        }
        for (DeviceSchedule schedule : schedules) {
            renderScheduleCard(content, schedule, () -> editSchedule(schedule), null);
        }
    }

    private void enableScheduleNotifications(boolean automatic) {
        if (ScheduleNotifications.enabled(this)) return;
        String permission = Manifest.permission.POST_NOTIFICATIONS;
        boolean asked = preferences().getBoolean(ASKED_SCHEDULE_NOTIFICATIONS, false);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED
                && (!asked || !automatic && shouldShowRequestPermissionRationale(permission))) {
            preferences().edit().putBoolean(ASKED_SCHEDULE_NOTIFICATIONS, true).apply();
            requestPermissions(new String[]{permission}, SCHEDULE_NOTIFICATION_PERMISSION);
        } else if (!automatic) {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == SCHEDULE_NOTIFICATION_PERMISSION && client != null && page == SCHEDULES && !busy) {
            renderPreservingScroll();
        }
    }

    private void renderScheduleCard(LinearLayout parent, DeviceSchedule schedule, Runnable edit,
                                    AlertDialog deviceSheet) {
        boolean active = activeSchedule(schedule);
        LinearLayout panel = column(16);
        panel.setBackground(surface(CARD, OUTLINE, 22));
        add(parent, panel, CARD_GAP);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        String time = DeviceSchedule.timeLabel(LocalTime.of(schedule.hour, schedule.minute));
        TextView clock = text(time, 30, INK, true);
        clock.setFontFeatureSettings("tnum");
        top.addView(clock, new LinearLayout.LayoutParams(0, WRAP, 1));
        Switch enabled = new Switch(this);
        enabled.setText(active ? "사용 중" : "중지됨");
        enabled.setTextColor(active ? primaryColor() : MUTED);
        enabled.setTextSize(13);
        enabled.setSwitchPadding(dp(8));
        enabled.setMinimumHeight(dp(TOUCH_SIZE));
        enabled.setContentDescription(deviceName(schedule.device) + " " + time + " 예약");
        enabled.setChecked(active);
        enabled.setThumbTintList(new ColorStateList(new int[][]{
                {android.R.attr.state_checked}, {}}, new int[]{primaryColor(), MUTED}));
        enabled.setTrackTintList(new ColorStateList(new int[][]{
                {android.R.attr.state_checked}, {}}, new int[]{SELECTED_SURFACE, OUTLINE}));
        enabled.setOnCheckedChangeListener((control, checked) -> {
            if (deviceSheet != null) deviceSheet.dismiss();
            toggleSchedule(schedule);
        });
        top.addView(enabled, WRAP, WRAP);
        add(panel, top, 0);

        add(panel, text(deviceName(schedule.device) + " · " + schedule.actionLabel(), 17, INK, true), 2);
        String details = ScheduleEditor.frequency(schedule.days);
        if (schedule.enabled()) details += "  ·  다음 " + DeviceSchedule.dateLabel(schedule.nextAt);
        add(panel, text(details, 14, MUTED, false), 4);
        if (schedule.lastAt != 0 && !schedule.result.isEmpty()) {
            add(panel, text(DeviceSchedule.dateLabel(schedule.lastAt) + "  " + schedule.result, 13, MUTED, false), 4);
        }

        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        controls.addView(button("수정", false, view -> {
            if (deviceSheet != null) deviceSheet.dismiss();
            edit.run();
        }), WRAP, WRAP);
        buttonWithGap(controls, iconButton(deviceName(schedule.device) + " " + time + " 예약 더보기",
                ControlIcon.MORE, MUTED, Color.TRANSPARENT, () ->
                new AlertDialog.Builder(this).setTitle(deviceName(schedule.device) + " " + time)
                        .setItems(new String[]{"예약 삭제"}, (menu, which) -> {
                            if (deviceSheet != null) deviceSheet.dismiss();
                            deleteSchedule(schedule);
                        }).show()));
        add(panel, controls, 8);
    }

    private static boolean activeSchedule(DeviceSchedule schedule) {
        return schedule.enabled() || ScheduleStore.QUEUED.equals(schedule.result)
                || ScheduleStore.RUNNING.equals(schedule.result);
    }

    private void toggleSchedule(DeviceSchedule schedule) {
        boolean pause = activeSchedule(schedule);
        ScheduleStore.setEnabled(this, schedule.id, !pause);
        if (pause) ScheduleAlarm.cancelJob(this, schedule.id);
        ScheduleAlarm.plan(this);
        renderPreservingScroll();
    }

    private void deleteSchedule(DeviceSchedule schedule) {
        new AlertDialog.Builder(this).setTitle("예약을 삭제할까요?").setNegativeButton("취소", null)
                .setPositiveButton("삭제", (dialog, which) -> {
                    ScheduleStore.delete(this, schedule.id);
                    ScheduleAlarm.cancelJob(this, schedule.id);
                    ScheduleAlarm.plan(this);
                    renderPreservingScroll();
                }).show();
    }

    private void openDeviceSchedules(SHome.Device device) {
        if (!ScheduleAccount.available(this, owner) || ScheduleAccount.needsLogin(this, owner)) {
            new AlertDialog.Builder(this).setTitle("예약 연결")
                    .setMessage("다시 로그인할 때 자동 재로그인·예약용 계정 정보 암호화 저장을 선택해 주세요.")
                    .setNegativeButton("취소", null)
                    .setPositiveButton("다시 로그인", (dialog, which) -> openLogin()).show();
            return;
        }
        List<SHome.Device> selected = Collections.singletonList(device);
        List<DeviceSchedule> schedules = ScheduleStore.list(this, owner);
        schedules.removeIf(schedule -> !ScheduleEditor.sameDevice(schedule.device, device));
        if (schedules.isEmpty()) {
            editSchedule(null, selected);
            return;
        }
        LinearLayout items = column(16);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(items);
        AlertDialog sheet = new AlertDialog.Builder(this).setTitle(deviceName(device) + " 예약")
                .setView(scroll).setNegativeButton("닫기", null).create();
        add(items, button("+  예약 추가", true, view -> {
            sheet.dismiss();
            editSchedule(null, selected);
        }), 0);
        for (DeviceSchedule schedule : schedules) {
            renderScheduleCard(items, schedule, () -> editSchedule(schedule, selected), sheet);
        }
        showSheet(sheet);
    }

    private void editSchedule(DeviceSchedule previous) {
        if (devices.isEmpty()) {
            SHome connection = client;
            String accountOwner = owner;
            run("예약할 수 있는 기기를 찾고 있어요.", () -> readDevices(connection, accountOwner, false), refreshed -> {
                client = refreshed.client;
                SHome.DeviceList result = refreshed.result;
                updateDevices(result.devices, result.partial);
                if (devices.isEmpty()) message("예약할 조명이나 난방 기기가 없어요.", true);
                else editSchedule(previous);
            });
            return;
        }
        editSchedule(previous, devices);
    }

    private void editSchedule(DeviceSchedule previous, List<SHome.Device> choices) {
        ScheduleEditor.open(this, choices, previous, (device, action, temperature, hour, minute, days) -> {
            int id = previous == null ? ScheduleStore.newId(this) : previous.id;
            DeviceSchedule schedule = new DeviceSchedule(id, owner, device, hour, minute, days, action, temperature);
            if (previous == null || previous.enabled()) {
                schedule.nextAt = schedule.nextAfter(System.currentTimeMillis());
            }
            if (previous != null) {
                schedule.lastAt = previous.lastAt;
                schedule.result = ScheduleStore.QUEUED.equals(previous.result)
                        || ScheduleStore.RUNNING.equals(previous.result) ? "예약을 수정했어요" : previous.result;
            }
            ScheduleStore.put(this, schedule);
            if (previous != null) ScheduleAlarm.cancelJob(this, id);
            ScheduleAlarm.plan(this);
            renderPreservingScroll();
            String next = schedule.enabled() ? " 다음 실행은 " + DeviceSchedule.dateLabel(schedule.nextAt) + "이에요." : "";
            message("예약을 저장했어요." + next, false);
            enableScheduleNotifications(true);
        });
    }

    private void renderPreservingScroll() {
        int offset = scroll.getScrollY();
        render();
        ScrollView updated = scroll;
        updated.post(() -> updated.scrollTo(0, offset));
    }

    static void showSheet(AlertDialog dialog) {
        dialog.show();
        android.view.Window window = dialog.getWindow();
        if (window != null) {
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(MATCH, WRAP);
        }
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
                    status.setVisibility(View.GONE);
                    done.accept(result);
                    runPendingShortcut();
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
                    if (error instanceof ScheduleAccount.SignInRequired) {
                        openLogin();
                        message(error.getMessage(), true);
                    } else if (error instanceof SHome.Failure) {
                        SHome.Failure failure = (SHome.Failure) error;
                        message(failureMessage(failure), true);
                    } else {
                        message("sHome에 연결하지 못했어요. 잠시 후 다시 시도해 주세요.", true);
                    }
                    runPendingShortcut();
                });
            }
        });
    }

    private void message(String value, boolean error) {
        status.setText(value);
        status.setTextColor(error ? ERROR : INK);
        status.setBackground(background(error ? ERROR_BACKGROUND : SOFT, 14));
        status.setVisibility(View.VISIBLE);
    }

    private static String failureMessage(SHome.Failure failure) {
        String hint = failure.retryAfterSeconds == 0 ? ""
                : " 약 " + waitTime(failure.retryAfterSeconds) + " 뒤에 다시 시도해 주세요.";
        return failure.getMessage() + hint;
    }

    private static String waitTime(long seconds) {
        return seconds >= 60 ? ((seconds + 59) / 60) + "분" : seconds + "초";
    }

    private void renderDevices() {
        if (devices.isEmpty()) {
            if (devicesLoaded) {
                add(card(content, 13), text("조회된 조명이나 난방 기기가 없어요.", 15, MUTED, false), 0);
            }
            return;
        }
        List<Integer> lights = new ArrayList<>();
        List<Integer> heating = new ArrayList<>();
        List<DeviceSchedule> schedules = ScheduleStore.list(this, owner);
        for (int index = 0; index < devices.size(); index++) {
            (devices.get(index).heating ? heating : lights).add(index);
        }
        if (!lights.isEmpty()) {
            sectionTitle("조명", lights, false, 0);
            int columns = getResources().getConfiguration().screenWidthDp >= 360
                    && getResources().getConfiguration().fontScale <= 1.15f && lights.size() > 1 ? 2 : 1;
            for (int offset = 0; offset < lights.size(); offset += columns) {
                LinearLayout row = new LinearLayout(this);
                for (int column = 0; column < columns; column++) {
                    int position = offset + column;
                    View tile = position < lights.size() ? lightTile(lights.get(position), schedules) : new View(this);
                    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, MATCH, 1);
                    if (column > 0) params.setMarginStart(dp(CARD_GAP));
                    row.addView(tile, params);
                }
                add(content, row, CARD_GAP);
            }
        }
        if (!heating.isEmpty()) {
            sectionTitle("난방", heating, true, lights.isEmpty() ? 0 : 24);
            for (int index : heating) renderHeating(index, schedules);
        }
    }

    private void sectionTitle(String title, List<Integer> indices, boolean heating, int top) {
        LinearLayout section = new LinearLayout(this);
        section.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout identity = column(0);
        TextView heading = text(title, 22, INK, true);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        add(identity, heading, 0);
        long active = indices.stream().filter(index -> Boolean.TRUE.equals(devices.get(index).on)).count();
        String summary = active > 0 ? active + "개 켜짐" : indices.stream()
                .allMatch(index -> Boolean.FALSE.equals(devices.get(index).on)) ? "모두 꺼짐" : "상태 확인 필요";
        add(identity, text(summary, 13, active > 0 ? POWER_ON : MUTED, true), 0);
        section.addView(identity, new LinearLayout.LayoutParams(0, WRAP, 1));
        Button off = button(heating ? "난방 전체 끄기" : "일괄소등", false, view -> turnOffAll(heating));
        off.setTextSize(13);
        off.setPadding(dp(12), dp(6), dp(12), dp(6));
        off.setMaxWidth(dp(152));
        off.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),
                surface(CARD, CONTROL_OUTLINE, 16), null));
        LinearLayout.LayoutParams action = new LinearLayout.LayoutParams(WRAP, WRAP);
        action.setMarginStart(dp(CONTROL_GAP));
        section.addView(off, action);
        add(content, section, top);
    }

    private void turnOffAll(boolean heating) {
        turnOffAll(heating, null);
    }

    private void turnOffAll(boolean heating, SHome.DeviceList current) {
        SHome connection = client;
        String accountOwner = owner;
        String group = heating ? "난방" : "조명";
        run(group + "을 끄고 상태를 확인하고 있어요.", () -> {
            DeviceRefresh refreshed = current == null ? readDevices(connection, accountOwner, false)
                    : new DeviceRefresh(connection, current);
            return new BulkRefresh(refreshed.client, refreshed.client.turnOff(refreshed.result, heating));
        }, refreshed -> {
            client = refreshed.client;
            SHome.BulkOff result = refreshed.result;
            updateDevices(result.devices, result.partial);
            renderPreservingScroll();
            if (result.blocked != null || result.partial || result.off != result.total) {
                String summary = result.off == 0
                        ? group + "이 꺼졌는지 확인하지 못했어요."
                        : group + " " + result.off + "개가 꺼진 것을 확인했어요.";
                if (result.off > 0 && result.total > result.off) {
                    summary += " 나머지 " + (result.total - result.off) + "개는 확인하지 못했어요.";
                }
                if (result.blocked != null) {
                    summary += "\n" + failureMessage(result.blocked);
                } else if (result.partial && result.off > 0 && result.total == result.off) {
                    summary += " 그 밖의 기기는 확인하지 못했어요.";
                }
                message(summary, true);
            } else if (result.total == 0) {
                message(group + " 기기를 찾지 못했어요.", false);
            } else {
                message(group + " " + result.total + "개가 모두 꺼졌어요.", false);
            }
        });
    }

    private View lightTile(int index, List<DeviceSchedule> schedules) {
        SHome.Device device = devices.get(index);
        boolean on = Boolean.TRUE.equals(device.on);
        LinearLayout tile = column(0);
        tile.setPadding(dp(16), dp(14), dp(12), dp(10));
        tile.setBackground(deviceSurface(on));
        LinearLayout heading = new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        ImageView symbol = new ImageView(this);
        symbol.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        symbol.setImageDrawable(new ControlIcon(ControlIcon.BULB, powerColor(device.on), dp(19)));
        symbol.setScaleType(ImageView.ScaleType.CENTER);
        symbol.setBackground(background(device.on == null ? UNKNOWN_SURFACE : on ? ACTIVE_ICON : SOFT, 10));
        LinearLayout.LayoutParams symbolSize = new LinearLayout.LayoutParams(dp(36), dp(36));
        symbolSize.setMarginEnd(dp(8));
        heading.addView(symbol, symbolSize);
        LinearLayout identity = column(0);
        TextView name = editableDeviceName(device);
        add(identity, name, 0);
        add(identity, powerStatus(device), 1);
        heading.addView(identity, new LinearLayout.LayoutParams(0, WRAP, 1));
        add(tile, heading, 0);
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        actions.addView(powerButton(index, device));
        buttonWithGap(actions, scheduleIcon(device, schedules));
        add(tile, actions, CONTROL_GAP);
        return tile;
    }

    private static String powerLabel(SHome.Device device) {
        return device.on == null ? "상태 확인 안 됨" : device.on ? "켜짐" : "꺼짐";
    }

    private static int powerColor(Boolean on) {
        if (on == null) return POWER_UNKNOWN;
        return on ? POWER_ON : POWER_OFF;
    }

    private TextView powerStatus(SHome.Device device) {
        boolean on = Boolean.TRUE.equals(device.on);
        int color = powerColor(device.on);
        TextView label = text(powerLabel(device), 13, color, true);
        if (device.on != null) {
            label.setCompoundDrawablesRelative(new ControlIcon(on ? ControlIcon.STATE_ON : ControlIcon.STATE_OFF,
                    color, dp(10)), null, null, null);
            label.setCompoundDrawablePadding(dp(4));
        }
        return label;
    }

    private void buttonWithGap(LinearLayout row, View button) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(TOUCH_SIZE), dp(TOUCH_SIZE));
        params.setMarginStart(dp(CONTROL_GAP));
        row.addView(button, params);
    }

    private View powerButton(int index, SHome.Device device) {
        boolean on = Boolean.TRUE.equals(device.on);
        String action = device.on == null ? "전원 선택" : on ? "끄기" : "켜기";
        ImageButton control = iconButton(deviceName(device) + " " + powerLabel(device) + ", " + action,
                device.on == null ? ControlIcon.HELP : ControlIcon.POWER,
                device.on == null ? POWER_UNKNOWN : Color.WHITE,
                device.on == null ? UNKNOWN_SURFACE : powerColor(device.on), () -> {
                    if (device.on == null) {
                        new AlertDialog.Builder(this).setTitle(deviceName(device) + " 전원")
                                .setItems(new String[]{"켜기", "끄기"},
                                        (dialog, which) -> control(index, device, which == 0, null)).show();
                    } else {
                        control(index, device, !on, null);
                    }
                });
        control.setSelected(on);
        return control;
    }

    private View scheduleIcon(SHome.Device device, List<DeviceSchedule> schedules) {
        boolean active = schedules.stream().anyMatch(schedule -> activeSchedule(schedule)
                && ScheduleEditor.sameDevice(schedule.device, device));
        return iconButton(deviceName(device) + (active ? " 예약 있음, 예약 열기" : " 예약"),
                ControlIcon.CLOCK, active ? primaryColor() : MUTED,
                active ? SELECTED_SURFACE : Color.TRANSPARENT,
                () -> openDeviceSchedules(device));
    }

    private void renderHeating(int index, List<DeviceSchedule> schedules) {
        SHome.Device device = devices.get(index);
        boolean on = Boolean.TRUE.equals(device.on);
        LinearLayout panel = column(0);
        panel.setMinimumHeight(dp(80));
        panel.setPadding(dp(16), dp(10), dp(10), dp(10));
        panel.setGravity(Gravity.CENTER_VERTICAL);
        panel.setBackground(deviceSurface(on));
        add(content, panel, CARD_GAP);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout identity = column(0);
        TextView name = editableDeviceName(device);
        add(identity, name, 0);
        add(identity, powerStatus(device), 2);
        top.addView(identity, new LinearLayout.LayoutParams(0, WRAP, 1));
        float fontScale = getResources().getConfiguration().fontScale;
        int width = getResources().getConfiguration().screenWidthDp;
        boolean stacked = width < 360 || fontScale > 1.15f;
        LinearLayout current = column(0);
        TextView currentLabel = text("현재", 12, MUTED, false);
        currentLabel.setGravity(Gravity.CENTER);
        add(current, currentLabel, 0);
        String reading = device.current == null ? "—" : amount(device.current, "") + "°";
        TextView currentValue = text(reading, 22, INK, true);
        currentValue.setGravity(Gravity.CENTER);
        currentValue.setFontFeatureSettings("tnum");
        currentValue.setContentDescription(deviceName(device) + " 현재 온도 " + reading);
        add(current, currentValue, 0);
        LinearLayout temperatures = stacked ? new LinearLayout(this) : top;
        temperatures.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams currentSize = new LinearLayout.LayoutParams(WRAP, WRAP);
        currentSize.setMarginStart(dp(stacked ? 0 : CONTROL_GAP));
        currentSize.setMarginEnd(dp(CONTROL_GAP));
        current.setMinimumWidth(dp(46));
        temperatures.addView(current, currentSize);
        temperatures.addView(temperatureButton(index, device), WRAP, WRAP);
        buttonWithGap(top, powerButton(index, device));
        buttonWithGap(top, scheduleIcon(device, schedules));
        add(panel, top, 0);
        if (stacked) {
            add(panel, temperatures, 8);
        }
    }

    private View temperatureButton(int index, SHome.Device device) {
        String value = device.target == null ? "—" : amount(device.target, "") + "°";
        Button target = button("", false, view -> openTemperature(index, device));
        SpannableString label = new SpannableString("희망\n" + value);
        label.setSpan(new RelativeSizeSpan(0.86f), 0, 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        label.setSpan(new RelativeSizeSpan(1.36f), 3, label.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        label.setSpan(new StyleSpan(Typeface.BOLD), 3, label.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        target.setText(label);
        target.setFontFeatureSettings("tnum");
        target.setPadding(dp(8), dp(4), dp(8), dp(4));
        target.setSingleLine(false);
        target.setMaxLines(2);
        target.setMinWidth(dp(64));
        target.setMinimumWidth(dp(64));
        target.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),
                surface(CARD, CONTROL_OUTLINE, 14), null));
        target.setContentDescription(deviceName(device) + " 희망 온도 " + value + ", 조절");
        return target;
    }

    private void openTemperature(int index, SHome.Device device) {
        LinearLayout content = column(16);
        AlertDialog sheet = new AlertDialog.Builder(this).setTitle(deviceName(device) + " 희망 온도")
                .setView(content).setNegativeButton("닫기", null).create();
        if (device.current != null) {
            add(content, text("현재 " + amount(device.current, "°C"), 15, MUTED, false), 0);
        }
        add(content, temperatureControl(index, device, sheet::dismiss), 8);
        showSheet(sheet);
    }

    private View temperatureControl(int index, SHome.Device device, Runnable onApply) {
        LinearLayout stepper = new LinearLayout(this);
        double actual = device.target == null ? -1 : device.target;
        int minimum = device.minimum();
        int maximum = 40;
        double baseline = actual >= 0 ? actual : device.current == null ? 22 : device.current;
        int start = Math.max(minimum, Math.min(maximum, (int) Math.round(baseline)));
        int[] draft = {-1};
        ImageButton apply = iconButton(deviceName(device) + " 희망 온도 적용", ControlIcon.CHECK,
                Color.WHITE, primaryColor(), () -> {
                    onApply.run();
                    control(index, device, null, (double) draft[0]);
                });
        ImageButton minus = iconButton(deviceName(device) + " 희망 온도 낮추기", ControlIcon.MINUS,
                INK, SOFT, () -> {});
        ImageButton plus = iconButton(deviceName(device) + " 희망 온도 높이기", ControlIcon.PLUS,
                INK, SOFT, () -> {});
        Button value = button("", false, view -> {});
        value.setPadding(dp(4), 0, dp(4), 0);
        value.setMinWidth(dp(48));
        value.setMinimumWidth(dp(48));
        value.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        Runnable update = () -> {
            double display = draft[0] < 0 ? actual : draft[0];
            String reading = display < 0 ? "" : amount(display, "");
            value.setText(reading.isEmpty() ? "—" : reading + "°");
            value.setContentDescription(deviceName(device) + " 희망 온도 선택, "
                    + (reading.isEmpty() ? "미설정" : reading + "도"));
            minus.setEnabled(display < 0 || display > minimum);
            plus.setEnabled(display < 0 || display < maximum);
            apply.setVisibility(draft[0] >= minimum && draft[0] <= maximum && draft[0] != actual
                    ? View.VISIBLE : View.GONE);
        };
        minus.setOnClickListener(view -> {
            if (busy) return;
            double display = draft[0] >= 0 ? draft[0] : actual >= 0 ? actual : start;
            draft[0] = Math.max(minimum, Math.min(maximum, (int) Math.ceil(display) - 1));
            update.run();
        });
        plus.setOnClickListener(view -> {
            if (busy) return;
            double display = draft[0] >= 0 ? draft[0] : actual >= 0 ? actual : start;
            draft[0] = Math.max(minimum, Math.min(maximum, (int) Math.floor(display) + 1));
            update.run();
        });
        value.setOnClickListener(view -> {
            if (busy) return;
            NumberPicker picker = new NumberPicker(this);
            picker.setMinValue(minimum);
            picker.setMaxValue(maximum);
            picker.setFormatter(degree -> amount(degree, "") + "°");
            picker.setWrapSelectorWheel(false);
            picker.setValue(draft[0] < 0 ? start : draft[0]);
            picker.setDescendantFocusability(NumberPicker.FOCUS_BLOCK_DESCENDANTS);
            AlertDialog sheet = new AlertDialog.Builder(this).setTitle("희망 온도").setView(picker)
                    .setNegativeButton("취소", null)
                    .setPositiveButton("선택", (dialog, which) -> {
                        draft[0] = picker.getValue();
                        update.run();
                    }).create();
            showSheet(sheet);
        });
        stepper.addView(minus);
        LinearLayout.LayoutParams middle = new LinearLayout.LayoutParams(WRAP, WRAP);
        middle.setMargins(dp(2), 0, dp(2), 0);
        stepper.addView(value, middle);
        stepper.addView(plus);
        LinearLayout.LayoutParams applySize = new LinearLayout.LayoutParams(dp(48), dp(48));
        applySize.leftMargin = dp(2);
        stepper.addView(apply, applySize);
        update.run();
        return stepper;
    }

    private void control(int index, SHome.Device device, Boolean on, Double temperature) {
        SHome connection = client;
        String label = deviceName(device);
        String name = device.heating && !label.endsWith("난방") ? label + " 난방" : label;
        String change = temperature != null ? "희망 온도 변경"
                : Boolean.TRUE.equals(on) ? "켜기" : "끄기";
        run(name + " " + change + " 요청을 보내고 있어요.", () -> connection.command(device, on, temperature),
                confirmed -> {
                    if (confirmed != null) {
                        devices.set(index, confirmed);
                        renderPreservingScroll();
                        String result = temperature != null ? " 희망 온도를 " + amount(temperature, "°C") + "로 설정했어요."
                                : Boolean.TRUE.equals(on) ? " 켜졌어요." : " 꺼졌어요.";
                        message(name + result, false);
                    } else {
                        message(name + " 상태가 바뀌었는지 확인하지 못했어요. 새로고침을 눌러 주세요.", true);
                    }
                });
    }

    private void updateHomeModeChip() {
        if (homeModeChip == null) return;
        JSONObject info = data[HOME_MODE];
        Map<String, String> options = SHome.homeModeOptions(info);
        String name = options.get(info == null ? "" : SHome.field(info, "state"));
        homeModeChip.setVisibility(options.isEmpty() ? View.GONE : View.VISIBLE);
        name = name == null ? "홈모드" : homeModeLabel(name);
        homeModeChip.setText(name);
        homeModeChip.setContentDescription(name.equals("홈모드") ? "홈모드 변경" : "현재 " + name + ", 홈모드 변경");
    }

    private void chooseHomeMode() {
        JSONObject info = data[HOME_MODE];
        Map<String, String> options = SHome.homeModeOptions(info);
        if (options.isEmpty() || info == null) return;
        List<String> codes = new ArrayList<>(options.keySet());
        String[] labels = options.values().stream().map(MainActivity::homeModeLabel).toArray(String[]::new);
        int current = codes.indexOf(SHome.field(info, "state"));
        AlertDialog chooser = new AlertDialog.Builder(this)
                .setTitle("홈모드 변경")
                .setSingleChoiceItems(labels, current, (dialog, which) ->
                        ((AlertDialog) dialog).getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(which != current))
                .setNegativeButton("취소", null)
                .setPositiveButton("변경", (dialog, which) -> {
                    int choice = ((AlertDialog) dialog).getListView().getCheckedItemPosition();
                    if (choice >= 0 && choice != current) changeHomeMode(info, codes.get(choice), labels[choice]);
                }).create();
        showSheet(chooser);
        chooser.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
    }

    private static String homeModeLabel(String name) {
        return name.equals("외출방범") || name.equals("외출 방범") ? "외출" : name;
    }

    private void changeHomeMode(JSONObject available, String code, String label) {
        SHome connection = client;
        run("홈모드를 변경하고 있어요.", () -> {
            JSONObject actual = connection.changeHomeMode(available, code);
            SHome.DeviceList updated = null;
            if (actual != null && code.equals(SHome.field(actual, "state"))) {
                try {
                    updated = connection.devices();
                } catch (InterruptedException stopped) {
                    throw stopped;
                } catch (Exception ignored) {
                    // Home mode was confirmed. A device refresh can be attempted separately.
                }
            }
            return new ModeChange(actual, updated);
        }, result -> {
            if (result.mode != null) {
                data[HOME_MODE] = result.mode;
                updateHomeModeChip();
            }
            if (result.mode == null || !code.equals(SHome.field(result.mode, "state"))) {
                message(label + " 모드로 바뀌었는지 확인하지 못했어요. 새로고침을 눌러 주세요.", true);
                return;
            }
            if (result.devices != null && !result.devices.partial) {
                updateDevices(result.devices.devices, false);
                renderPreservingScroll();
            }
            String note = result.devices == null || result.devices.partial
                    ? " 기기 상태는 새로고침을 눌러 확인해 주세요." : "";
            message(label + " 모드로 바뀌었어요." + note, false);
        });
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
