package com.layland.ramianshome;

import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.CookieManager;
import java.net.HttpURLConnection;
import java.net.HttpCookie;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class SHome {
    private static final String CLOUD = "https://shome-api.samsung-ihp.com/";
    private static final String MHPS = "v18/mhps/auth/";
    private static final String DEVICE = "device/";
    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("uuuuMMddHHmmss", Locale.ROOT);
    private static final String[][] MHPS_TYPES = {
            {"light", "jm"}, {"dimming", "dm"}, {"sensitive_light", "sjm"},
            {"boiler/bl", "bl"}, {"boiler/br", "br"}
    };
    private final CookieManager cookies = new CookieManager();
    private String token;
    private String wallpad;
    private String home;
    private boolean mhps;
    private Map<String, String> deviceInventory;
    private List<Device> devicePreview;

    static class Failure extends Exception {
        final int status;
        final long retryAfterSeconds;
        Failure(String message, int status) {
            this(message, status, 0);
        }
        Failure(String message, int status, long retryAfterSeconds) {
            super(message);
            this.status = status;
            this.retryAfterSeconds = retryAfterSeconds;
        }
    }

    private static long retryAfterSeconds(String header) {
        if (header != null) {
            String value = header.trim();
            try {
                return Math.max(1, Math.min(Integer.MAX_VALUE, Long.parseLong(value)));
            } catch (NumberFormatException ignored) {
                try {
                    long millis = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                            .toInstant().toEpochMilli() - System.currentTimeMillis();
                    return Math.max(1, Math.min(Integer.MAX_VALUE, (millis + 999) / 1000));
                } catch (DateTimeParseException ignoredDate) {
                    // Providers may omit Retry-After or send a format we do not recognize.
                }
            }
        }
        return 60;
    }

    static final class Device {
        final String type, address, parent, name;
        final boolean heating;
        final Boolean on;
        final Double current, target;

        Device(String type, String address, String parent, String name, Boolean on,
               Double current, Double target) {
            this.type = type;
            this.address = address;
            this.parent = parent;
            this.name = name;
            this.heating = type.startsWith("boiler/") || type.equals("heater");
            this.on = on;
            this.current = current;
            this.target = target;
        }

        int minimum() { return type.equals("boiler/br") ? 10 : 5; }

        String key() { return type + "|" + parent + "|" + address; }

        Device withoutState() {
            return new Device(type, address, parent, name, null, null, null);
        }
    }

    static final class DeviceList {
        final List<Device> devices;
        final boolean partial;
        DeviceList(List<Device> devices, boolean partial) {
            this.devices = devices;
            this.partial = partial;
        }
    }

    static final class BulkOff {
        final List<Device> devices;
        final int total, off;
        final boolean partial;
        final Failure blocked;

        BulkOff(List<Device> devices, int total, int off, boolean partial, Failure blocked) {
            this.devices = devices;
            this.total = total;
            this.off = off;
            this.partial = partial;
            this.blocked = blocked;
        }
    }

    private static Map<String, Device> indexedDevices(List<Device> devices) {
        Map<String, Device> indexed = new LinkedHashMap<>();
        for (Device device : devices) {
            indexed.put(device.key(), device);
        }
        return indexed;
    }

    private static int offCount(Map<String, Device> all, Map<String, Device> readings, boolean heating) {
        int count = 0;
        for (Map.Entry<String, Device> entry : all.entrySet()) {
            Device actual = readings.get(entry.getKey());
            if (entry.getValue().heating == heating && actual != null && Boolean.FALSE.equals(actual.on)) {
                count++;
            }
        }
        return count;
    }

    private static boolean blocksBatch(Failure error) {
        return error.status == 401 || error.status == 403 || error.status == 429;
    }

    BulkOff turnOff(DeviceList initial, boolean heating) throws Exception {
        Map<String, Device> all = indexedDevices(initial.devices);
        Map<String, Device> readings = indexedDevices(initial.devices);
        boolean sent = false;
        boolean partial = initial.partial;
        Failure blocked = null;
        for (Device device : all.values()) {
            if (device.heating != heating || Boolean.FALSE.equals(device.on)) continue;
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            sent = true;
            try {
                sendCommand(device, false, null);
            } catch (Failure error) {
                if (blocksBatch(error)) {
                    blocked = error;
                    break;
                }
            } catch (InterruptedException stopped) {
                throw stopped;
            } catch (Exception ignored) {
                // A failed response can still follow a delivered command. Read back the device.
            }
        }
        if (sent && blocked == null) {
            boolean readback = false;
            for (int wait : new int[]{1200, 2400}) {
                Thread.sleep(wait);
                try {
                    DeviceList latest = devices();
                    readings = indexedDevices(latest.devices);
                    all.putAll(readings);
                    partial = initial.partial || latest.partial;
                    readback = true;
                    if (offCount(all, readings, heating) == targetCount(all, heating)) break;
                } catch (Failure error) {
                    if (blocksBatch(error)) {
                        blocked = error;
                        break;
                    }
                } catch (InterruptedException stopped) {
                    throw stopped;
                } catch (Exception ignored) {
                    // A second read can confirm commands after a transient error.
                }
            }
            if (!readback) partial = true;
        }
        return new BulkOff(new ArrayList<>(all.values()), targetCount(all, heating),
                offCount(all, readings, heating), partial, blocked);
    }

    private static int targetCount(Map<String, Device> devices, boolean heating) {
        return (int) devices.values().stream().filter(device -> device.heating == heating).count();
    }

    static List<JSONObject> rows(JSONObject source, String key) {
        List<JSONObject> items = new ArrayList<>();
        JSONArray array = source.optJSONArray(key);
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item != null) items.add(item);
            }
        }
        return items;
    }

    static String field(JSONObject object, String key) {
        return object.isNull(key) ? "" : object.optString(key, "").trim();
    }

    static Double number(JSONObject object, String key) {
        try {
            double value = Double.parseDouble(field(object, key).replace(",", ""));
            return Double.isFinite(value) ? value : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String id(String value) {
        return value.matches("[A-Za-z0-9_-]{1,128}") ? value : "";
    }

    private static Boolean power(JSONObject object, String key) {
        String value = field(object, key).toLowerCase(Locale.ROOT);
        if (value.equals("1") || value.equals("on") || value.equals("true")) return true;
        if (value.equals("0") || value.equals("off") || value.equals("false")) return false;
        return null;
    }

    private static String digest(String value) throws Exception {
        byte[] bytes = MessageDigest.getInstance("SHA-512")
                .digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder result = new StringBuilder();
        for (byte b : bytes) result.append(String.format(Locale.ROOT, "%02x", b & 255));
        return result.toString();
    }

    static Map<String, String> query(String... entries) {
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) result.put(entries[i], entries[i + 1]);
        return result;
    }

    private JSONObject request(String method, String path, Map<String, String> values,
                               String... signingArgs) throws Exception {
        values.put("createDate", ZonedDateTime.now(ZoneId.of("UTC")).format(TIMESTAMP));
        String signed = "IHRESTAPI" + String.join("", signingArgs) + String.join("", values.values());
        values.put("hashData", digest(signed));
        StringBuilder url = new StringBuilder(CLOUD).append(path).append('?');
        for (Map.Entry<String, String> entry : values.entrySet()) {
            url.append(entry.getKey()).append('=')
                    .append(URLEncoder.encode(entry.getValue(), "UTF-8")).append('&');
        }
        URI uri = URI.create(url.substring(0, url.length() - 1));
        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        try {
            connection.setRequestMethod(method);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(9000);
            connection.setReadTimeout(10000);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Accept-Language", "ko");
            connection.setRequestProperty("X-OS-TYPE", "ANDROID");
            connection.setRequestProperty("X-OS-VERSION", Build.VERSION.RELEASE);
            connection.setRequestProperty("X-DEVICE-MODEL", Build.MODEL);
            if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
            if (path.equals("v18/users/checkAppVersion")) {
                connection.setRequestProperty("Authorization", "Bearer");
            }
            for (Map.Entry<String, List<String>> header : cookies.get(uri, Collections.emptyMap()).entrySet()) {
                connection.setRequestProperty(header.getKey(), String.join("; ", header.getValue()));
            }
            if (method.equals("PUT")) {
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(0);
                connection.getOutputStream().close();
            }
            int status = connection.getResponseCode();
            cookies.put(uri, connection.getHeaderFields());
            if (status == 401 && token == null) {
                throw new Failure("sHome 아이디와 비밀번호를 확인해 주세요.", status);
            }
            if (status == 401) {
                throw new Failure("로그인이 만료됐어요. 다시 로그인해 주세요.", status);
            }
            if (status == 403) {
                throw new Failure("이 작업을 할 수 있는 권한이 없어요.", status);
            }
            if (status == 429) {
                throw new Failure("지금은 sHome이 요청을 받지 않아요.", status,
                        retryAfterSeconds(connection.getHeaderField("Retry-After")));
            }
            if (status < 200 || status >= 300) {
                throw new Failure("sHome이 요청을 처리하지 못했어요. 잠시 뒤 다시 시도해 주세요.", status);
            }
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + count > 1024 * 1024) {
                        throw new Failure("sHome에서 정보를 불러오지 못했어요.", 502);
                    }
                    output.write(buffer, 0, count);
                }
                String body = output.toString("UTF-8");
                return body.trim().isEmpty() ? new JSONObject() : new JSONObject(body);
            }
        } finally {
            connection.disconnect();
        }
    }

    boolean isMhps() { return mhps; }

    boolean hasToken(String expected) {
        return token != null && token.equals(expected);
    }

    JSONObject session() throws Exception {
        JSONObject result = new JSONObject()
                .put("token", token).put("wallpad", wallpad).put("home", home).put("mhps", mhps);
        if (deviceInventory != null) result.put("deviceInventory", new JSONObject(deviceInventory));
        if (devicePreview != null) {
            JSONArray preview = new JSONArray();
            for (Device device : devicePreview) {
                preview.put(new JSONObject().put("type", device.type).put("address", device.address)
                        .put("parent", device.parent).put("name", device.name));
            }
            result.put("devicePreview", preview);
        }
        JSONArray stored = new JSONArray();
        for (HttpCookie cookie : cookies.getCookieStore().getCookies()) {
            stored.put(new JSONObject().put("name", cookie.getName()).put("value", cookie.getValue())
                    .put("domain", cookie.getDomain()).put("path", cookie.getPath())
                    .put("secure", cookie.getSecure()));
        }
        return result.put("cookies", stored);
    }

    static SHome restore(JSONObject saved) throws Exception {
        SHome client = new SHome();
        client.token = saved.getString("token");
        client.wallpad = id(field(saved, "wallpad"));
        client.home = id(field(saved, "home"));
        client.mhps = saved.optBoolean("mhps");
        JSONObject inventory = saved.optJSONObject("deviceInventory");
        if (inventory != null) {
            client.deviceInventory = new LinkedHashMap<>();
            for (Iterator<String> keys = inventory.keys(); keys.hasNext();) {
                String key = keys.next();
                client.deviceInventory.put(key, field(inventory, key));
            }
        }
        if (saved.optJSONArray("devicePreview") != null) {
            client.devicePreview = new ArrayList<>();
            for (JSONObject entry : rows(saved, "devicePreview")) {
                String address = id(field(entry, "address"));
                if (address.isEmpty()) continue;
                client.devicePreview.add(new Device(field(entry, "type"), address,
                        id(field(entry, "parent")), field(entry, "name"), null, null, null));
            }
        }
        for (JSONObject entry : rows(saved, "cookies")) {
            HttpCookie cookie = new HttpCookie(entry.getString("name"), entry.getString("value"));
            cookie.setVersion(0);
            if (!field(entry, "domain").isEmpty()) cookie.setDomain(entry.getString("domain"));
            if (!field(entry, "path").isEmpty()) cookie.setPath(entry.getString("path"));
            cookie.setSecure(entry.optBoolean("secure"));
            client.cookies.getCookieStore().add(URI.create(CLOUD), cookie);
        }
        return client;
    }

    void login(String user, String password, String installationId) throws Exception {
        token = null;
        deviceInventory = null;
        devicePreview = null;
        cookies.getCookieStore().removeAll();
        try {
            request("GET", "v18/users/checkAppVersion",
                    query("appName", "SHOME", "osType", "ANDROID", "currentVersion", "30148"));
        } catch (Failure failed) {
            if (failed.status == 429) throw failed;
        }
        JSONObject response = request("PUT", "v18/users/login", query(
                "userId", user, "password", digest(password), "mobileDeviceIdno", installationId,
                "appRegstId", "", "language", "KOR"));
        String access = field(response, "accessToken");
        if (access.isEmpty()) {
            int lock = response.optInt("loginLimitTimeCeil", 0);
            int result = response.optInt("result", -1);
            if (lock > 0 || result == 1 || result == 2) {
                throw new Failure("sHome 로그인이 제한되었어요.", 401,
                        lock > 0 ? lock * 60L : 600L);
            }
            if (result == 4) {
                throw new Failure("sHome에 등록할 수 있는 휴대폰 수를 초과했어요. 공식 앱에서 등록 기기를 확인해 주세요.", 401);
            }
            if (result == 5) {
                throw new Failure("sHome 계정을 다시 확인해야 해요. 공식 앱에서 로그인 또는 비밀번호 재설정을 확인해 주세요.", 401);
            }
            throw new Failure("sHome 로그인에 실패했어요. 공식 앱의 아이디와 비밀번호를 확인해 주세요.", 401);
        }
        token = access;
        wallpad = id(field(response, "ihdId"));
        home = id(field(response, "homeId"));
        String protocol = field(response, "isMhpsUser");
        mhps = protocol.equals("1") || protocol.equalsIgnoreCase("true");
    }

    private JSONObject getMhps(String path, String... args) throws Exception {
        return request("GET", MHPS + path, query(), args);
    }

    DeviceList devices() throws Exception {
        return devices(false);
    }

    DeviceList devices(boolean refreshInventory) throws Exception {
        DeviceList result = mhps ? mhpsDevices(refreshInventory) : legacyDevices(refreshInventory);
        if (!result.partial) {
            devicePreview = new ArrayList<>(result.devices.size());
            for (Device device : result.devices) devicePreview.add(device.withoutState());
        }
        return result;
    }

    List<Device> cachedDevices() {
        if (devicePreview != null) return Collections.unmodifiableList(devicePreview);
        if (!mhps || deviceInventory == null) return Collections.emptyList();
        // Older sessions contain inventory names but not the last device rows.
        List<Device> preview = new ArrayList<>();
        JSONObject unknownState = new JSONObject();
        for (String[] type : MHPS_TYPES) {
            String prefix = type[1];
            for (Map.Entry<String, String> entry : deviceInventory.entrySet()) {
                if (!entry.getKey().startsWith(prefix)) continue;
                String address = id(entry.getKey().substring(prefix.length()));
                if (!address.isEmpty()) preview.add(mhpsDevice(type[0], address, entry.getValue(), unknownState));
            }
        }
        return preview;
    }

    private DeviceList mhpsDevices(boolean refreshInventory) throws Exception {
        if (refreshInventory || deviceInventory == null) {
            Map<String, String> inventory = new LinkedHashMap<>();
            for (JSONObject item : rows(getMhps(DEVICE + "all_list"), "deviceList")) {
                String name = field(item, "name");
                inventory.put(field(item, "id"), name.isEmpty() ? field(item, "location") : name);
            }
            deviceInventory = inventory;
        }
        List<String[]> relevant = new ArrayList<>();
        for (String[] type : MHPS_TYPES) {
            if (deviceInventory.keySet().stream().anyMatch(key -> key.startsWith(type[1]))) {
                relevant.add(type);
            }
        }
        if (relevant.isEmpty()) relevant.addAll(Arrays.asList(MHPS_TYPES));
        List<Device> result = new ArrayList<>();
        Exception last = null;
        int scanned = 0;
        for (String[] type : relevant) {
            try {
                for (JSONObject item : rows(getMhps(DEVICE + type[0] + "/all_state"), "deviceList")) {
                    String address = id(field(item, "address"));
                    if (address.isEmpty()) continue;
                    String name = deviceInventory.getOrDefault(type[1] + address, "");
                    result.add(mhpsDevice(type[0], address, name, item));
                }
                scanned++;
            } catch (Exception failed) {
                stopOnLimit(failed);
                last = failed;
            }
        }
        if (scanned == 0 && last != null) throw last;
        return new DeviceList(result, last != null);
    }

    private static final class LegacyInventory {
        final Map<String, String> parents;
        final boolean partial;

        LegacyInventory(Map<String, String> parents, boolean partial) {
            this.parents = parents;
            this.partial = partial;
        }
    }

    private LegacyInventory readLegacyInventory() throws Exception {
        if (wallpad.isEmpty()) throw new Failure("월패드 정보를 받지 못했어요.", 502);
        Map<String, String> parents = new LinkedHashMap<>();
        boolean partial = false;
        int offset = 0;
        while (offset < 120) {
            JSONObject page;
            try {
                Map<String, String> query = offset == 0 ? query()
                        : query("offset", Integer.toString(offset), "limit", "3");
                page = request("GET", "v16/settings/" + wallpad + "/devices/", query, wallpad);
            } catch (Exception failed) {
                stopOnLimit(failed);
                if (offset == 0) throw failed;
                partial = true;
                break;
            }
            List<JSONObject> items = rows(page, "deviceList");
            for (JSONObject item : items) {
                String model = field(item, "thngModelTypeId");
                String parent = id(field(item, "thngId"));
                if (parent.isEmpty()) continue;
                if (model.equals("TD00000069")) parents.put(parent, "light");
                if (model.equals("TD00000075")) parents.put(parent, "heater");
            }
            offset += items.size();
            JSONObject pagination = page.optJSONObject("pagination");
            if (pagination == null || offset >= pagination.optInt("total", 0)) break;
            if (items.isEmpty() || offset >= 120) {
                partial = true;
                break;
            }
        }
        return new LegacyInventory(parents, partial);
    }

    private DeviceList legacyDevices(boolean refreshInventory) throws Exception {
        LegacyInventory inventory = refreshInventory || deviceInventory == null
                ? readLegacyInventory() : new LegacyInventory(deviceInventory, false);
        if (!inventory.partial) deviceInventory = inventory.parents;
        List<Device> result = new ArrayList<>();
        Exception last = null;
        int scanned = 0;
        for (Map.Entry<String, String> entry : inventory.parents.entrySet()) {
            try {
                for (JSONObject item : legacyState(entry.getValue(), entry.getKey())) {
                    String address = id(field(item, "deviceId"));
                    if (!address.isEmpty()) {
                        result.add(legacyDevice(entry.getValue(), entry.getKey(), address, item));
                    }
                }
                scanned++;
            } catch (Exception failed) {
                stopOnLimit(failed);
                last = failed;
            }
        }
        if (scanned == 0 && last != null) throw last;
        return new DeviceList(result, inventory.partial || last != null);
    }

    private List<JSONObject> legacyState(String type, String parent) throws Exception {
        return rows(request("GET", "v18/settings/" + type + "/" + parent, query(), parent),
                "deviceInfoList");
    }

    private Device mhpsDevice(String type, String address, String name, JSONObject item) {
        boolean heat = type.startsWith("boiler/");
        Boolean on = power(item, type.equals("boiler/bl") ? "powerRoom" : "power");
        if (on == null && (type.equals("dimming") || type.equals("sensitive_light"))) {
            Double level = number(item, "level");
            if (level != null) on = level > 0;
        }
        if (name.isEmpty()) name = (heat ? "난방 " : "조명 ") + address;
        return new Device(type, address, "", name, on,
                number(item, "heatingRoom"), number(item, "heatingDesireRoom"));
    }

    private Device legacyDevice(String type, String parent, String address, JSONObject item) {
        boolean heat = type.equals("heater");
        String name = field(item, "nickname");
        if (name.isEmpty()) name = (heat ? "난방 " : "조명 ") + address;
        Double status = number(item, "deviceStatus");
        Boolean on = power(item, "deviceStatus");
        if (status != null) on = status != 0;
        return new Device(type, address, parent, name, on,
                number(item, "currentTemp"), number(item, "setTemp"));
    }

    private static void stopOnLimit(Exception e) throws Exception {
        if (e instanceof Failure && (((Failure) e).status == 401 || ((Failure) e).status == 429)) throw e;
    }

    private JSONObject mhpsState(Device device, String expected) throws Exception {
        String path = DEVICE + device.type;
        JSONObject item;
        try {
            item = getMhps(path + "/" + device.address + "/state", device.address);
        } catch (Exception e) {
            stopOnLimit(e);
            if (!device.heating) throw e;
            item = new JSONObject();
        }
        if (device.heating && field(item, expected).isEmpty()) {
            for (JSONObject candidate : rows(getMhps(path + "/all_state"), "deviceList")) {
                if (field(candidate, "address").equals(device.address)) return candidate;
            }
        }
        return item;
    }

    void checkScheduledDevice(Device device) throws Exception {
        if (mhps == !device.parent.isEmpty()) {
            throw new Failure("기기 정보가 변경됐어요. 기존 예약을 확인해 주세요.", 422);
        }
        if (mhps) {
            String field = device.type.equals("boiler/bl") ? "powerRoom" : "power";
            JSONObject result = mhpsState(device, field);
            if (power(result, field) != null || number(result, "level") != null) return;
        } else {
            for (JSONObject item : legacyState(device.type, device.parent)) {
                if (field(item, "deviceId").equals(device.address)) return;
            }
        }
        throw new Failure("등록한 기기 상태를 읽지 못했어요.", 502);
    }

    private void sendCommand(Device device, Boolean on, Double temperature) throws Exception {
        if (temperature != null && (!device.heating ||
                temperature < device.minimum() || temperature > 40 || temperature % 1 != 0)) {
            throw new Failure("이 기기의 희망 온도를 1°C 단위로 선택해 주세요.", 422);
        }
        String degrees = temperature == null ? "" : Integer.toString(temperature.intValue());
        if (mhps) {
            String address = device.address;
            String path = DEVICE + device.type + "/" + address;
            if (temperature != null) {
                getMhps(path + "/one_function/heatingdesireroom/" + degrees,
                        address, "heatingdesireroom", degrees);
            } else {
                String setting = Boolean.TRUE.equals(on) ? "1" : "0";
                if (device.type.equals("boiler/bl")) {
                    JSONObject state = mhpsState(device, "powerWater");
                    Boolean water = power(state, "powerWater");
                    if (water == null && (!field(state, "powerWater").isEmpty()
                            || power(state, "powerRoom") == null)) {
                        throw new Failure("난방 또는 온수 상태를 읽을 수 없어 전원을 변경하지 않았어요.", 502);
                    }
                    String waterSetting = Boolean.TRUE.equals(water) ? "1" : "0";
                    getMhps(path + "/power/" + setting + "/" + waterSetting,
                            address, setting, waterSetting);
                } else {
                    getMhps(path + "/power/" + setting, address, setting);
                }
            }
        } else {
            String operation = temperature == null ? "on-off" : "temperature";
            String setting = temperature == null ? (Boolean.TRUE.equals(on) ? "ON" : "OFF")
                    : degrees;
            request("PUT", "v18/settings/" + device.type + "/" + device.parent + "/"
                    + device.address + "/" + operation, query("state", setting),
                    device.parent, device.address);
        }
    }

    static final class CommandResult {
        final Device observed;
        final boolean confirmed;
        final Failure readFailure;

        CommandResult(Device observed, boolean confirmed, Failure readFailure) {
            this.observed = observed;
            this.confirmed = confirmed;
            this.readFailure = readFailure;
        }
    }

    Device command(Device device, Boolean on, Double temperature) throws Exception {
        CommandResult result = commandWithState(device, on, temperature);
        if (result.readFailure != null) throw result.readFailure;
        return result.confirmed ? result.observed : null;
    }

    CommandResult commandWithState(Device device, Boolean on, Double temperature) throws Exception {
        sendCommand(device, on, temperature);
        Device lastKnown = null;
        for (int wait : new int[]{1200, 2400}) {
            Thread.sleep(wait);
            try {
                Device actual = null;
                if (mhps) {
                    String key = temperature != null ? "heatingDesireRoom"
                            : device.type.equals("boiler/bl") ? "powerRoom" : "power";
                    actual = mhpsDevice(device.type, device.address, device.name, mhpsState(device, key));
                } else {
                    for (JSONObject item : legacyState(device.type, device.parent)) {
                        if (field(item, "deviceId").equals(device.address)) {
                            actual = legacyDevice(device.type, device.parent, device.address, item);
                            break;
                        }
                    }
                }
                if (actual == null || (temperature == null ? actual.on == null : actual.target == null)) continue;
                lastKnown = actual;
                if (temperature == null ? on.equals(actual.on) : temperature.equals(actual.target)) {
                    return new CommandResult(lastKnown, true, null);
                }
            } catch (InterruptedException stopped) {
                throw stopped;
            } catch (Exception failed) {
                if (failed instanceof Failure) {
                    Failure failure = (Failure) failed;
                    if (failure.status == 401 || failure.status == 429) {
                        return new CommandResult(lastKnown, false, failure);
                    }
                }
            }
        }
        return new CommandResult(lastKnown, false, null);
    }

    JSONObject homeMode() throws Exception {
        return mhps ? getMhps("homemode/list_and_state") : new JSONObject();
    }

    static Map<String, String> homeModeOptions(JSONObject modes) {
        Map<String, String> options = new LinkedHashMap<>();
        if (modes == null) return options;
        for (JSONObject item : rows(modes, "modeList")) {
            String code = id(field(item, "code"));
            String name = field(item, "name");
            if (!code.isEmpty() && !name.isEmpty()) options.putIfAbsent(code, name);
        }
        return options;
    }

    JSONObject changeHomeMode(JSONObject available, String code) throws Exception {
        if (!mhps || !homeModeOptions(available).containsKey(code)) {
            throw new Failure("선택한 홈모드를 사용할 수 없어요. 새로고침을 눌러 주세요.", 422);
        }
        if (code.equals(field(available, "state"))) return available;
        getMhps("homemode/check_and_control/" + code, code);
        JSONObject latest = null;
        for (int delay : new int[]{1000, 1800}) {
            Thread.sleep(delay);
            try {
                JSONObject snapshot = homeMode();
                if (field(snapshot, "state").isEmpty()) continue;
                if (homeModeOptions(snapshot).isEmpty()) {
                    snapshot.put("modeList", available.optJSONArray("modeList"));
                }
                latest = snapshot;
                if (code.equals(field(snapshot, "state"))) break;
            } catch (InterruptedException stopped) {
                throw stopped;
            } catch (Exception failure) {
                stopOnLimit(failure);
            }
        }
        return latest;
    }

    JSONObject energy() throws Exception {
        if (mhps) return getMhps("contents/norems/energy/towmond");
        if (home.isEmpty()) return new JSONObject();
        LocalDate date = LocalDate.now(ZoneId.of("Asia/Seoul"));
        String year = String.valueOf(date.getYear());
        String month = String.valueOf(date.getMonthValue());
        return request("GET", "v18/complex/" + home + "/energy-amount/" + year + "/" + month,
                query(), home, year, month);
    }

    JSONObject expenses() throws Exception {
        return mhps ? getMhps("contents/expense/towmond") : new JSONObject();
    }
}
