package com.layland.ramianshome;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class ScheduleAccount {
    private static final String KEY = "ramianshome.schedule.aes";
    private static final String RETRY_AT = "login_retry_at";
    private static final Object REAUTH = new Object();

    private ScheduleAccount() {}

    static String owner(String username) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256")
                .digest(("ramianshome:" + username).getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(hash, Base64.NO_WRAP);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("schedule_account", Context.MODE_PRIVATE);
    }

    static String storedOwner(Context context) {
        return prefs(context).getString("owner", "");
    }

    static String activeOwner(Context context) {
        // Older records were created only for schedules.
        return prefs(context).getBoolean("schedules", true) ? storedOwner(context) : "";
    }

    static boolean available(Context context, String owner) {
        return !owner.isEmpty() && owner.equals(activeOwner(context));
    }

    static boolean needsLogin(Context context, String owner) {
        return available(context, owner) && prefs(context).getBoolean("needs_login", false);
    }

    static synchronized void clear(Context context) {
        prefs(context).edit().clear().commit();
    }

    static synchronized void connect(Context context, String owner, String username,
                                     String password, String device, SHome client,
                                     boolean enableSchedules) throws Exception {
        JSONObject data = new JSONObject().put("session", client.session());
        if (enableSchedules) {
            data.put("username", username).put("password", password).put("device", device);
        }
        save(context, owner, UUID.randomUUID().toString(), data);
        prefs(context).edit().remove("needs_login").commit();
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEY)) return (SecretKey) store.getKey(KEY, null);
        if (!create) throw new IllegalStateException("Schedule key missing");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }

    private static void save(Context context, String owner, String generation, JSONObject data) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(true));
        cipher.updateAAD((owner + generation).getBytes(StandardCharsets.UTF_8));
        byte[] encrypted = cipher.doFinal(data.toString().getBytes(StandardCharsets.UTF_8));
        if (!prefs(context).edit().putString("owner", owner).putString("generation", generation)
                .putBoolean("schedules", data.has("password"))
                .putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                .putString("data", Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit()) {
            throw new IllegalStateException("Could not store schedule account");
        }
    }

    static synchronized Connection read(Context context, String owner) throws Exception {
        if (owner.isEmpty() || !owner.equals(storedOwner(context))) return null;
        SharedPreferences prefs = prefs(context);
        String generation = prefs.getString("generation", "");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128,
                Base64.decode(prefs.getString("iv", ""), Base64.NO_WRAP)));
        cipher.updateAAD((owner + generation).getBytes(StandardCharsets.UTF_8));
        byte[] plain = cipher.doFinal(Base64.decode(prefs.getString("data", ""), Base64.NO_WRAP));
        return new Connection(owner, generation, new JSONObject(new String(plain, StandardCharsets.UTF_8)));
    }

    static synchronized boolean stillConnected(Context context, Connection connection) {
        return connection.owner.equals(storedOwner(context))
                && connection.generation.equals(prefs(context).getString("generation", ""));
    }

    static synchronized void saveSession(Context context, Connection connection, SHome client) throws Exception {
        if (!stillConnected(context, connection)) return;
        connection.data.put("session", client.session());
        save(context, connection.owner, connection.generation, connection.data);
    }

    static synchronized void rememberCookies(Context context, String owner, SHome client) throws Exception {
        Connection saved = read(context, owner);
        if (saved == null) return;
        JSONObject previous = saved.data.getJSONObject("session");
        if (client.hasToken(previous.getString("token"))
                && !client.session().toString().equals(previous.toString())) {
            saveSession(context, saved, client);
        }
    }

    static final class SignInRequired extends SHome.Failure {
        SignInRequired() {
            super("sHome 로그인 세션이 만료됐어요. 다시 로그인해 주세요.", 401);
        }
    }

    static final class Connection {
        final String owner, generation;
        private final JSONObject data;
        private Connection(String owner, String generation, JSONObject data) {
            this.owner = owner;
            this.generation = generation;
            this.data = data;
        }

        SHome restore() throws Exception { return SHome.restore(data.getJSONObject("session")); }

        SHome reconnect(Context context, SHome rejected) throws Exception {
            synchronized (REAUTH) {
                Connection latest = read(context, owner);
                if (latest == null || !generation.equals(latest.generation)) throw new SignInRequired();
                if (!rejected.hasToken(latest.data.getJSONObject("session").getString("token"))) {
                    return latest.restore();
                }
                return latest.reconnectCurrent(context);
            }
        }

        private SHome reconnectCurrent(Context context) throws Exception {
            SharedPreferences installation = context.getSharedPreferences("installation", Context.MODE_PRIVATE);
            if (!data.has("password") || needsLogin(context, owner) || !stillConnected(context, this)) {
                throw new SignInRequired();
            }
            long remaining = installation.getLong(RETRY_AT, 0) - System.currentTimeMillis();
            if (remaining > 0) {
                throw new SHome.Failure("sHome 로그인이 제한되었어요.", 429, (remaining + 999) / 1000);
            }
            SHome updated = new SHome();
            try {
                updated.login(data.getString("username"), data.getString("password"), data.getString("device"));
            } catch (SHome.Failure failed) {
                long wait = failed.retryAfterSeconds;
                if (wait == 0 && failed.status == 401) {
                    synchronized (ScheduleAccount.class) {
                        if (stillConnected(context, this)) {
                            prefs(context).edit().putBoolean("needs_login", true).apply();
                        }
                    }
                    throw new SignInRequired();
                }
                if (wait > 0) {
                    installation.edit().putLong(RETRY_AT, System.currentTimeMillis() + wait * 1000).apply();
                }
                throw failed;
            }
            saveSession(context, this, updated);
            return updated;
        }
    }
}
