package io.github.lifetimeline;

import android.os.SystemClock;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.ProviderException;
import java.security.spec.MGF1ParameterSpec;

import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;

import okhttp3.HttpUrl;
import org.json.JSONException;
import org.json.JSONObject;

final class CalendarUsbSetup {
    private static final String PROVIDER = "AndroidKeyStore";
    private final String alias;
    private final String prefix;
    private static final long TIMEOUT_MS = 5 * 60_000L;
    private static final int CIPHERTEXT_BYTES = 384;
    private final Path directory;
    private long deadline;

    CalendarUsbSetup(Path directory) {
        this(directory, "calendar");
    }

    CalendarUsbSetup(Path directory, String purpose) {
        this.directory = directory;
        prefix = purpose + "-usb-";
        alias = "life-timeline-" + purpose + "-usb";
    }

    synchronized boolean begin() {
        cancel();
        if (directory == null) return false;
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, PROVIDER);
            generator.initialize(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(CIPHERTEXT_BYTES * 8)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build());
            byte[] publicKey = generator.generateKeyPair().getPublic().getEncoded();
            Path staged = Files.createTempFile(directory, ".calendar-usb-", ".der");
            try {
                Files.write(staged, publicKey);
                WalkMigration.makeUsbReadable(staged);
                Files.move(staged, directory.resolve(prefix + "key.der"), StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(staged);
            }
            deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
            return true;
        } catch (IOException | GeneralSecurityException | ProviderException unavailable) {
            cancel();
            return false;
        }
    }

    synchronized String poll(CalendarAccountStore accounts) {
        return pollAccount(accounts::save);
    }

    synchronized String pollAccount(java.util.function.Predicate<CalendarAccountStore.Account> save) {
        if (deadline == 0 || SystemClock.elapsedRealtime() >= deadline) {
            cancel();
            return "expired";
        }
        Path incoming = directory.resolve(prefix + "account.bin");
        if (!Files.isRegularFile(incoming)) return "waiting";
        try {
            if (Files.size(incoming) != CIPHERTEXT_BYTES) return "error";
            byte[] encrypted = Files.readAllBytes(incoming);
            var key = keyStore().getKey(alias, null);
            if (!(key instanceof PrivateKey privateKey)) return "error";
            Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
            cipher.init(Cipher.DECRYPT_MODE, privateKey,
                    new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT));
            var json = new JSONObject(new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8));
            var url = HttpUrl.get(json.getString("server"));
            String username = json.getString("username");
            String token = json.getString("token");
            if (!url.isHttps() || !url.encodedUsername().isEmpty() || !url.encodedPassword().isEmpty()
                    || !url.encodedPath().equals("/") || url.query() != null || url.fragment() != null
                    || username.isBlank() || username.contains(":") || token.isBlank()) return "error";
            String server = url.toString().substring(0, url.toString().length() - 1);
            return save.test(new CalendarAccountStore.Account(server, username, token)) ? "connected" : "error";
        } catch (IOException | GeneralSecurityException | JSONException | IllegalArgumentException | ProviderException invalid) {
            return "error";
        } finally {
            cancel();
        }
    }

    synchronized void cancel() {
        deadline = 0;
        if (directory == null) return;
        try {
            Files.deleteIfExists(directory.resolve(prefix + "key.der"));
            Files.deleteIfExists(directory.resolve(prefix + "account.bin"));
            keyStore().deleteEntry(alias);
        } catch (IOException | GeneralSecurityException | ProviderException unavailable) {
            // An unused key from an earlier session is replaced during the next setup.
        }
    }

    private static KeyStore keyStore() throws IOException, GeneralSecurityException {
        var store = KeyStore.getInstance(PROVIDER);
        store.load(null);
        return store;
    }
}
