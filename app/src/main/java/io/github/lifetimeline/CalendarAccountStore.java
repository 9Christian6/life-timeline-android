package io.github.lifetimeline;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class CalendarAccountStore {
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "life-timeline-calendar";
    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final String ACCOUNT = "account";
    private static final String IV = "iv";

    record Account(String server, String username, String token) {
        JSONObject publicDetails() {
            return TimelineLibrary.object("server", server, "username", username);
        }
    }

    private final SharedPreferences preferences;
    private Account cached;

    CalendarAccountStore(Context context) {
        preferences = context.getSharedPreferences("calendar-account", Context.MODE_PRIVATE);
    }

    synchronized Account load() {
        if (cached != null) return cached;
        String encrypted = preferences.getString(ACCOUNT, null);
        String iv = preferences.getString(IV, null);
        if (encrypted == null || iv == null) return null;
        try {
            SecretKey key = keyStore().getKey(KEY_ALIAS, null) instanceof SecretKey saved ? saved : null;
            if (key == null) return null;
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
            String json = new String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), StandardCharsets.UTF_8);
            JSONObject fields = new JSONObject(json);
            cached = new Account(fields.getString("server"), fields.getString("username"), fields.getString("token"));
            return cached;
        } catch (GeneralSecurityException | IOException | JSONException | IllegalArgumentException unavailable) {
            return null;
        }
    }

    synchronized boolean save(Account account) {
        try {
            var storedKey = keyStore().getKey(KEY_ALIAS, null);
            SecretKey key;
            if (storedKey instanceof SecretKey saved) {
                key = saved;
            } else {
                KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
                generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build());
                key = generator.generateKey();
            }
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] data = TimelineLibrary.object("server", account.server(), "username", account.username(),
                    "token", account.token()).toString().getBytes(StandardCharsets.UTF_8);
            if (!preferences.edit()
                    .putString(ACCOUNT, Base64.encodeToString(cipher.doFinal(data), Base64.NO_WRAP))
                    .putString(IV, Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                    .commit()) return false;
            cached = account;
            return true;
        } catch (GeneralSecurityException | IOException | java.security.ProviderException unavailable) {
            return false;
        }
    }

    synchronized boolean clear() {
        if (!preferences.edit().clear().commit()) return false;
        cached = null;
        return true;
    }

    private static KeyStore keyStore() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(KEYSTORE);
        store.load(null);
        return store;
    }
}
