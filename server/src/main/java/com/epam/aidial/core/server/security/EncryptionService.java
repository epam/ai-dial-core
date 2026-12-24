package com.epam.aidial.core.server.security;

import com.epam.aidial.core.storage.util.Base58;
import io.vertx.core.json.JsonObject;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.spec.KeySpec;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

@Slf4j
public class EncryptionService {

    private static final String TRANSFORMATION = "AES/CBC/PKCS5Padding";
    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private final SecretKey key;
    private final Map<String, SecretKey> hmacKeys = new ConcurrentHashMap<>();
    private final IvParameterSpec iv = new IvParameterSpec(
            new byte[]{25, -13, -25, -119, -42, 117, -118, -128, -101, 20, -103, -81, -48, -23, -54, -113});

    public EncryptionService(JsonObject settings) {
        if (settings.containsKey("password") || settings.containsKey("salt")) {
            log.error("The encryption properties `password` and `salt` are obsolete and shouldn't be used any longer. Please use `secret` and `key` instead.");
            throw new IllegalArgumentException("Unsupported encryption properties");
        }
        this.key = getSecretKey(settings.getString("secret"), settings.getString("key"));
    }

    /**
     * Returns the HMAC-SHA256 of {@code value} under a key derived from the encryption settings for {@code purpose}.
     * A different purpose gives an unrelated key, and none of them is the AES key.
     */
    public byte[] hmac(String purpose, String value) {
        SecretKey purposeKey = hmacKeys.computeIfAbsent(purpose, label -> deriveHmacKey(key, label));
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(purposeKey);
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static SecretKey deriveHmacKey(SecretKey source, String label) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(source.getEncoded(), HMAC_ALGORITHM));
            return new SecretKeySpec(mac.doFinal(label.getBytes(StandardCharsets.UTF_8)), HMAC_ALGORITHM);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static SecretKey getSecretKey(String secret, String key) {
        Objects.requireNonNull(secret, "Encryption secret is not set");
        Objects.requireNonNull(key, "Encryption key is not set");
        try {
            SecretKeyFactory secretKeyFactory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            KeySpec spec = new PBEKeySpec(secret.toCharArray(), key.getBytes(), 3000, 256);
            return new SecretKeySpec(secretKeyFactory.generateSecret(spec).getEncoded(), "AES");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public String encrypt(String value) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, iv);
            return Base58.encode(cipher.doFinal(value.getBytes()));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Nullable
    public String decrypt(String value) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, iv);
            return new String(cipher.doFinal(Base58.decode(value)));
        } catch (Exception e) {
            log.info("Failed to decrypt value {}: {}", value, e.getClass().getSimpleName());
            return null;
        }
    }
}
